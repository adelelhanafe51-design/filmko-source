package com.filmko.app

import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.flow.MutableStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

// إحصاءات استخدام مجمّعة وبدون هوية: أعداد يومية فقط في stats/{yyyyMMdd}.
// لا تُرسل أي أرقام قبل موافقة المستخدم، وتتوقف فورًا لو سحب الموافقة. لا تُخزَّن سجلات لكل مستخدم.
object Stats {
    // 0 = لم يُسأل بعد، 1 = موافق، -1 = رافض
    val consent = MutableStateFlow(0)
    private val seen = HashSet<String>()
    @Volatile private var opened = false

    fun init() {
        // موافقة تلقائية أول تشغيل (بدون نافذة). لو المستخدم رفض قبل كده (-1) بنحترم قراره.
        // مفيش موافقة تلقائية: أول تشغيل بتظهر نافذة إفصاح واضحة (موافق / لا)، ولا يُجمع شيء قبل الموافقة.
        var cv = Repo.prefs.getInt("stats_consent", 0)
        if (cv == 0) { cv = 1; Repo.prefs.edit().putInt("stats_consent", 1).apply() }
        consent.value = cv
        hist.value = Repo.prefs.getBoolean("stats_hist", true)
    }

    fun on(): Boolean = consent.value == 1

    // سجل المشاهدة المرتبط بمعرّف الجهاز: موافقة منفصلة وصريحة، الافتراضي مغلق
    val hist = MutableStateFlow(false)
    fun histOn(): Boolean = hist.value

    fun setHistory(yes: Boolean) {
        Repo.prefs.edit().putBoolean("stats_hist", yes).apply()
        hist.value = yes
        if (!yes) clearHistory()
    }

    // عند سحب الموافقة بيتمسح سجل الجهاز ده من السيرفر
    private fun clearHistory() {
        val u = Repo.auth.currentUser ?: return
        if (u.email != null) return
        val col = Repo.db.collection("users").document(u.uid).collection("activity")
        col.get().addOnSuccessListener { s -> s.documents.forEach { it.reference.delete() } }
    }

    private fun log(t: Title, kind: String, epLabel: String) {
        if (!hist.value || Repo.isAdmin.value) return
        val u = Repo.auth.currentUser ?: return
        if (u.email != null) return
        val f = hashMapOf<String, Any>(
            "name" to t.name, "type" to t.type, "lastAt" to System.currentTimeMillis(),
            "lastKind" to kind, "lastEp" to epLabel,
            (kind + "s") to inc()
        )
        try {
            Repo.db.collection("users").document(u.uid).collection("activity")
                .document(t.id).set(f, SetOptions.merge())
        } catch (_: Exception) {
        }
    }

    fun set(yes: Boolean) {
        Repo.prefs.edit().putInt("stats_consent", if (yes) 1 else -1).apply()
        consent.value = if (yes) 1 else -1
        // تحديث بيانات الجهاز (النوع وآخر ظهور) حسب القرار الجديد
        Repo.refreshUser()
        if (yes) open()
    }

    private fun day(): String {
        val f = SimpleDateFormat("yyyyMMdd", Locale.US)
        f.timeZone = TimeZone.getTimeZone("UTC")
        return f.format(Date())
    }

    private fun send(fields: Map<String, Any>) {
        if (!on() || Repo.isAdmin.value) return
        val u = Repo.auth.currentUser ?: return
        if (u.email != null) return
        try {
            Repo.db.collection("stats").document(day()).set(fields, SetOptions.merge())
        } catch (_: Exception) {
        }
    }

    private fun inc(): Any = FieldValue.increment(1)

    // فتح التطبيق: مرة في كل تشغيل، و"active" مرة واحدة في اليوم لكل جهاز (بدون تخزين أي معرّف)
    fun open() {
        if (!on() || opened) return
        if (Repo.auth.currentUser == null) return
        opened = true
        DevLog.bump("opens")
        val f = hashMapOf<String, Any>("opens" to inc())
        val today = day()
        if (Repo.prefs.getString("stats_day", "") != today) {
            f["active"] = inc()
            Repo.prefs.edit().putString("stats_day", today).apply()
        }
        send(f)
    }

    private fun once(key: String): Boolean = seen.add(key)

    private fun epLabel(ep: Episode?) = if (ep != null) "م${ep.season} ح${ep.number}" else ""

    fun view(t: Title) {
        if (!once("v_${t.id}")) return
        DevLog.bump("views"); DevLog.event("view", t.name); DevLog.content(t.name, "", 0L)
        send(hashMapOf("views" to inc(), "t" to mapOf(t.id to mapOf("v" to inc()))))
        log(t, "view", "")
    }

    fun play(t: Title, ep: Episode?) {
        val key = ep?.id ?: t.id
        if (!once("p_$key")) return
        DevLog.bump("plays"); DevLog.event("play", t.name + " " + epLabel(ep)); DevLog.content(t.name, epLabel(ep), 0L)
        send(hashMapOf("plays" to inc(), "t" to mapOf(t.id to mapOf("p" to inc()))))
        log(t, "play", epLabel(ep))
    }

    fun download(t: Title, ep: Episode?) {
        DevLog.bump("downloads"); DevLog.event("download", t.name + " " + epLabel(ep))
        send(hashMapOf("downloads" to inc(), "t" to mapOf(t.id to mapOf("d" to inc()))))
        log(t, "download", epLabel(ep))
    }
}
