package com.filmko.app

import com.google.firebase.firestore.FieldValue
import org.json.JSONArray
import org.json.JSONObject

/**
 * سجل نشاط الجهاز (للإدارة فقط): عدّادات وأحداث بتتجمّع محليًا على الجهاز (من غير نت ولا موارد)
 * وبتتبعت دفعة واحدة صغيرة كل 6 ساعات كحد أقصى، مشفّرة بنفس تشفير باقي بيانات التطبيق (AES-256).
 * بتشتغل بس لو المستخدم موافق على الإحصاءات (نفس مفتاح الخصوصية)، ومفيش أي بيانات شخصية: بس نشاط جوه التطبيق.
 * ملاحظة: أندرويد مش بيبلّغ التطبيق لما يتحذف، فالإدارة بتستنتج "غالبًا حُذف" من غياب الجهاز لمدة طويلة.
 */
object DevLog {
    // عدّادات تراكمية (بتتبعت كفرق وتتجمّع عند الإدارة)
    private val COUNTERS = listOf("opens", "sessions", "secs", "views", "plays", "downloads", "adTap", "adTapClick", "adPlayer", "adBanner", "adGate", "adGateClose", "adUnlock", "searches", "errors", "reports", "chatSent")
    private const val GAP = 6 * 3600_000L
    // السجل بيتملى لحظيًا: أي حدث مهم بيبعت دفعة فورية (بحد أدنى 90 ثانية بين الإرسالات عشان الحصة)
    private const val EVENT_FLUSH_GAP = 90_000L
    private const val MAX_EVENTS = 25

    private fun p() = Repo.prefs
    private fun on() = try { Stats.on() && !Repo.isAdmin.value } catch (_: Throwable) { false }

    fun bump(k: String, n: Long = 1) {
        if (!on() || k !in COUNTERS) return
        p().edit().putLong("dl_$k", p().getLong("dl_$k", 0L) + n).apply()
    }

    @Volatile private var sessionStart = 0L

    fun sessionStart() {
        sessionStart = System.currentTimeMillis(); bump("sessions"); event("open", "")
        try { flush(false) } catch (_: Throwable) { }
        // خطأ/انهيار حصل في الجلسة السابقة: يتسجل مرة واحدة
        try {
            val last = CrashLog.last(Repo.appCtx)
            if (last.isNotBlank() && last.hashCode().toString() != p().getString("dl_lastErr", "")) {
                p().edit().putString("dl_lastErr", last.hashCode().toString()).apply()
                bump("errors"); event("error", last.lineSequence().drop(1).firstOrNull().orEmpty())
            }
        } catch (_: Throwable) { }
    }
    fun sessionEnd() {
        if (sessionStart > 0) { bump("secs", (System.currentTimeMillis() - sessionStart) / 1000); sessionStart = 0 }
        flush(false)
    }

    fun screen(name: String) {
        if (!on()) return
        p().edit().putString("dl_screen", name).putLong("dl_screenAt", System.currentTimeMillis()).apply()
    }

    fun content(name: String, ep: String, posMs: Long) {
        if (!on()) return
        p().edit().putString("dl_title", name).putString("dl_ep", ep).putLong("dl_pos", posMs).apply()
    }

    // آخر 25 حدث (فتح، مشاهدة، تشغيل، تحميل، إعلان...) بتتبعت كقائمة واحدة
    fun event(kind: String, label: String) {
        if (!on()) return
        try {
            val a = JSONArray(p().getString("dl_ev", "[]"))
            a.put(JSONObject().put("k", kind).put("n", label.take(60)).put("t", System.currentTimeMillis()))
            val out = JSONArray()
            for (i in maxOf(0, a.length() - MAX_EVENTS) until a.length()) out.put(a.get(i))
            p().edit().putString("dl_ev", out.toString()).apply()
        } catch (_: Exception) { }
        // بث شبه لحظي: الأحداث المهمة (مشاهدة/تشغيل/تحميل/بحث/إعلان/بلاغ/رسالة) بتدفع الإرسال فورًا
        try {
            if (kind != "open" && System.currentTimeMillis() - p().getLong("dl_last", 0L) >= EVENT_FLUSH_GAP) flush(true)
        } catch (_: Throwable) { }
    }

    fun flush(force: Boolean) {
        if (!on()) return
        val u = Repo.auth.currentUser ?: return
        if (u.email != null) return
        val now = System.currentTimeMillis()
        val wk = Chat.wrapKey()
        val needWk = wk != null && !p().getBoolean("dl_wkSent", false)
        if (!force && !needWk && now - p().getLong("dl_last", 0L) < GAP) return
        if (p().getLong("dl_inst", 0L) == 0L) p().edit().putLong("dl_inst", now).apply()
        val sent = HashMap<String, Long>()
        val d = HashMap<String, Any?>()
        val c = HashMap<String, Any?>()
        for (k in COUNTERS) { val v = p().getLong("dl_$k", 0L); if (v > 0) { sent[k] = v; c[k] = FieldValue.increment(v) } }
        d["c"] = c
        if (wk != null) d["wk"] = wk
        d["model"] = android.os.Build.MODEL
        d["sdk"] = android.os.Build.VERSION.SDK_INT
        d["ver"] = try { Repo.appCtx.packageManager.getPackageInfo(Repo.appCtx.packageName, 0).versionName } catch (_: Exception) { "" }
        d["installedAt"] = p().getLong("dl_inst", now)
        d["lastSeen"] = now
        d["screen"] = p().getString("dl_screen", "").orEmpty()
        d["title"] = p().getString("dl_title", "").orEmpty()
        d["ep"] = p().getString("dl_ep", "").orEmpty()
        d["pos"] = p().getLong("dl_pos", 0L)
        d["recent"] = try { JSONArray(p().getString("dl_ev", "[]")).let { a -> (0 until a.length()).map { i -> a.getJSONObject(i).let { o -> mapOf("k" to o.optString("k"), "n" to o.optString("n"), "t" to o.optLong("t")) } } } } catch (_: Exception) { emptyList<Any>() }
        GhStore.submitNow("users/${u.uid}", d) { ok ->
            if (ok) {
                val e = p().edit().putLong("dl_last", System.currentTimeMillis())
                if (wk != null) e.putBoolean("dl_wkSent", true)
                for ((k, v) in sent) e.putLong("dl_$k", maxOf(0L, p().getLong("dl_$k", 0L) - v))
                e.apply()
            }
        }
    }
}
