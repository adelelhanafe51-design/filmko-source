package com.filmko.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale

// =====================================================================
//  التواصل وربط: قلب الإدارة
//  - يفحص كل وصلة (إنترنت، قاعدة البيانات، TMDb، الذكاء الاصطناعي، VidLink/GitHub، الوضع التلقائي، النسخ)
//  - يشرح كل مشكلة بالعربي ويعرض خطوات الحل ورابط يفتح الخانة المعنية مباشرة
//  - نسخ احتياطي تلقائي عند أي فشل، واستعادة آمنة للمفاتيح من النسخة المحفوظة
//  - لا يعدّل أي شيء في الشاشات الحالية، ولا يحذف بيانات
// =====================================================================

object Hub {
    enum class Lvl { OK, WARN, FAIL }

    data class Check(
        val id: String,
        val title: String,
        val lvl: Lvl,
        val msg: String,
        val fix: List<String> = emptyList(),
        val target: String = ""      // اسم الشاشة اللي زر "افتح الإعداد" يروح لها
    )

    data class Report(val at: Long, val checks: List<Check>) {
        val problems: List<Check> get() = checks.filter { it.lvl != Lvl.OK }
    }

    val report = MutableStateFlow<Report?>(null)
    val running = MutableStateFlow(false)

    private const val LOG_KEY = "hub_log"
    private const val BK_KEY = "hub_last_bk"
    private const val PILOT_KEY = "pilot_jobs"
    private const val AUTO_BK_GAP = 10 * 60_000L
    private val ALL_IDS = listOf(Integ.TMDB, Integ.GEMINI, Integ.OPENAI, Integ.ANTHROPIC, Integ.VIDLINK, Integ.PILOT)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var lastAuto = 0L

    // ------------------------------------------------ شرح الأخطاء بالعربي
    fun explain(e: Throwable): String {
        val m = e.message ?: e.javaClass.simpleName
        return when {
            m.contains("PERMISSION", true) -> "قاعدة البيانات رافضة الطلب: قواعد Firestore مانعة القراءة/الكتابة لهذا الحساب"
            m.contains("UNAVAILABLE", true) || m.contains("network", true) || m.contains("resolve", true) ->
                "مفيش اتصال بسيرفر قاعدة البيانات"
            m.contains("API key", true) || m.contains("API_KEY", true) ->
                "مفتاح Firebase غلط أو ملف google-services.json مش مظبوط"
            else -> "خطأ غير متوقع: " + m.take(160)
        }
    }

    fun fmt(t: Long): String = SimpleDateFormat("dd/MM HH:mm", Locale.US).format(t)

    // ------------------------------------------------ سجل الأحداث (محلي، آخر 100 حدث)
    fun log(area: String, msg: String, sync: Boolean = false) {
        try {
            val old = JSONArray(Repo.prefs.getString(LOG_KEY, "[]").orEmpty())
            val n = JSONArray()
            for (i in maxOf(0, old.length() - 99) until old.length()) n.put(old.get(i))
            n.put(JSONObject().put("t", System.currentTimeMillis()).put("a", area).put("m", msg.take(300)))
            val ed = Repo.prefs.edit().putString(LOG_KEY, n.toString())
            if (sync) ed.commit() else ed.apply()
        } catch (e: Exception) {
        }
    }

    // الأحدث أولًا
    fun logs(): List<Pair<Long, String>> = try {
        val a = JSONArray(Repo.prefs.getString(LOG_KEY, "[]").orEmpty())
        (a.length() - 1 downTo 0).map { i ->
            val o = a.getJSONObject(i)
            Pair(o.optLong("t"), o.optString("a") + ": " + o.optString("m"))
        }
    } catch (e: Exception) {
        emptyList()
    }

    // لو التطبيق وقع: يسجل السبب قبل ما يقفل
    fun installCrashGuard() {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            log("crash", "${e.javaClass.simpleName}: ${(e.message ?: "").take(200)}", sync = true)
            prev?.uncaughtException(t, e)
        }
    }

    // ------------------------------------------------ الفحوصات
    private suspend fun netCheck(): Check {
        val r = Http.call("GET", "https://api.github.com/zen")
        return if (r.code == -1) Check(
            "net", "الإنترنت", Lvl.FAIL, "لا يوجد اتصال أو الشبكة بتحجب الوصول",
            listOf("اتأكد إن الواي فاي أو الداتا شغالة", "لو وضع توفير البيانات شغال اقفله", "جرّب تفتح موقع في المتصفح")
        ) else Check("net", "الإنترنت", Lvl.OK, "متصل")
    }

    private suspend fun fsCheck(): Check {
        val fix = listOf(
            "افتح Firebase Console ثم Firestore ثم Rules",
            "اتأكد إن الحساب اللي داخل أدمن (Repo.isAdmin)",
            "بعد التعديل اضغط 'فحص الكل'"
        )
        return try {
            val d = withTimeoutOrNull(10_000L) { Repo.db.collection("secrets").document(Integ.PILOT).get().await() }
            when {
                d == null -> Check("fs", "قاعدة البيانات", Lvl.FAIL, "انتهت المهلة بدون رد من السيرفر", fix)
                !Repo.isAdmin.value -> Check("fs", "قاعدة البيانات", Lvl.WARN, "متصلة، بس الحساب ده مش أدمن", fix)
                else -> Check("fs", "قاعدة البيانات", Lvl.OK, "متصلة وبتقرأ وتكتب")
            }
        } catch (e: Exception) {
            Check("fs", "قاعدة البيانات", Lvl.FAIL, explain(e), fix)
        }
    }

    private suspend fun tmdbCheck(): Check {
        val c = Integ.get(Integ.TMDB)
        val target = "integrations"
        if (c.key.isBlank()) return Check(
            "tmdb", "TMDb", Lvl.WARN, "مفتاح TMDb مش مضاف",
            listOf("ادخل شاشة التكاملات", "حط مفتاح TMDb", "اضغط اختبار"), target
        )
        val m = try { Tmdb.test(c.key.trim()) } catch (e: Exception) { "✗ " + explain(e) }
        return if (m.startsWith("✓")) Check("tmdb", "TMDb", Lvl.OK, m)
        else Check(
            "tmdb", "TMDb", Lvl.FAIL, m.removePrefix("✗ ").trim(),
            listOf("اتأكد إن المفتاح منسوخ كامل من موقع TMDb", "لو المشكلة مستمرة اضغط 'إصلاح تلقائي' لاستعادة النسخة المحفوظة"),
            target
        )
    }

    private suspend fun aiCheck(): Check {
        val target = "integrations"
        val ready = Ai.ready()
        if (ready.isEmpty()) return Check(
            "ai", "الذكاء الاصطناعي", Lvl.WARN, "مفيش مزوّد مفعّل (Gemini أو OpenAI أو Anthropic)",
            listOf("فعّل مزوّد واحد على الأقل", "حط مفتاحه واضغط اختبار"), target
        )
        var okOne = false
        val errs = ArrayList<String>()
        for (id in ready) {
            val m = try { Ai.test(id, Integ.get(id)) } catch (e: Exception) { "✗ " + explain(e) }
            if (m.startsWith("✓")) okOne = true else errs += "$id: " + m.removePrefix("✗ ").take(120)
        }
        return if (okOne) Check("ai", "الذكاء الاصطناعي", Lvl.OK, "شغال (${ready.size} مزوّد مفعّل)")
        else Check(
            "ai", "الذكاء الاصطناعي", Lvl.FAIL, errs.joinToString("\n"),
            listOf("اتأكد إن المفتاح صح وعنده رصيد أو حصة", "جرّب مزوّد تاني من التكاملات", "اضغط 'إصلاح تلقائي'"), target
        )
    }

    private suspend fun ghCheck(): Check {
        val c = VidLink.cfg()
        val target = "integrations"
        if (c.key.isBlank()) return Check(
            "gh", "VidLink / GitHub", Lvl.WARN, "مش مربوط بعد",
            listOf("ادخل شاشة VidLink", "حط توكن GitHub واسم المستودع user/repo", "اضغط اختبار"), target
        )
        val m = try { VidLink.test(c) } catch (e: Exception) { "✗ " + explain(e) }
        return if (m.startsWith("✓")) Check("gh", "VidLink / GitHub", Lvl.OK, m)
        else Check(
            "gh", "VidLink / GitHub", Lvl.FAIL, m.removePrefix("✗ ").trim(),
            listOf(
                "لو التوكن: اعمله جديد بصلاحيات repo + workflow",
                "لو المستودع: اتأكد إن الاسم user/repo ومفيش مسافات",
                "لو ملف fetch.yml ناقص: اضغط «ربط وتشغيل كل حاجة» في النشر التلقائي"
            ), target
        )
    }

    private fun pilotCheck(): Check {
        val jobs = AutoPilot.jobs.value
        val bad = jobs.flatMap { j -> j.items.filter { it.state == "error" } }
        if (bad.isEmpty()) return Check("pilot", "الوضع التلقائي", Lvl.OK, "${jobs.size} مهمة من غير أخطاء")
        val sample = bad.take(3).joinToString("؛ ") { "${it.name}: ${it.err.take(60)}" }
        return Check(
            "pilot", "الوضع التلقائي", Lvl.WARN, "${bad.size} حلقة/فيلم فيها خطأ: $sample",
            listOf(
                "اضغط 'إصلاح تلقائي' وهيعيد المحاولة لوحده",
                "لو فضل يفشل: غيّر الرابط من شاشة المهمة نفسها"
            ), "pilot"
        )
    }

    private fun bkCheck(): Check {
        val t = Repo.prefs.getLong(BK_KEY, 0L)
        if (t == 0L) return Check(
            "bk", "النسخ الاحتياطي", Lvl.WARN, "مفيش نسخة احتياطية لسه",
            listOf("اضغط 'نسخ احتياطي' دلوقتي")
        )
        val hours = (System.currentTimeMillis() - t) / 3_600_000L
        return if (hours >= 24) Check(
            "bk", "النسخ الاحتياطي", Lvl.WARN, "آخر نسخة من $hours ساعة",
            listOf("اضغط 'نسخ احتياطي' دلوقتي")
        ) else Check("bk", "النسخ الاحتياطي", Lvl.OK, "آخر نسخة: ${fmt(t)}")
    }

    // ------------------------------------------------ تشغيل الفحص
    fun runAll(auto: Boolean = true) {
        if (running.value) return
        running.value = true
        scope.launch {
            try {
                val parallel = coroutineScope {
                    listOf(
                        async { netCheck() }, async { fsCheck() }, async { tmdbCheck() },
                        async { aiCheck() }, async { ghCheck() }
                    ).map { it.await() }
                }
                val list = parallel + listOf(pilotCheck(), bkCheck())
                report.value = Report(System.currentTimeMillis(), list)
                val fails = list.filter { it.lvl == Lvl.FAIL }
                fails.forEach { log(it.id, it.msg) }
                if (auto) {
                    if (fails.isNotEmpty()) autoBackup(fails.joinToString("، ") { it.title })
                    CloudBackup.autoIfDue(fails.isNotEmpty())
                }
            } catch (e: Exception) {
                log("hub", "فشل الفحص: " + explain(e))
            } finally {
                running.value = false
            }
        }
    }

    // ------------------------------------------------ النسخ الاحتياطي
    // المفاتيح بتتنسخ في secrets/{id}_bk (نفس نظام Integ)، والمستند hub/backup فيه الحالة + السجل + الوضع التلقائي
    // بدون ما يخزن أي مفتاح كنص هنا
    suspend fun backupNow(reason: String): Boolean {
        return try {
            for (id in ALL_IDS) Integ.backup(id, Integ.get(id))
            val now = System.currentTimeMillis()
            val cfgMap = HashMap<String, Any>()
            for (id in ALL_IDS) {
                val c = Integ.get(id)
                cfgMap[id] = mapOf("enabled" to c.enabled, "hasKey" to c.key.isNotBlank(), "repo" to c.x("repo"))
            }
            val data = hashMapOf<String, Any>(
                "at" to now,
                "reason" to reason,
                "pilot" to Repo.prefs.getString(PILOT_KEY, "[]").orEmpty(),
                "log" to Repo.prefs.getString(LOG_KEY, "[]").orEmpty(),
                "cfg" to cfgMap
            )
            val ref = Repo.db.collection("hub").document("backup")
            // نحتفظ بنسخة سابقة واحدة كاحتياط للاحتياط
            withTimeoutOrNull(10_000L) { ref.get().await() }?.data?.let { old ->
                withTimeoutOrNull(10_000L) { Repo.db.collection("hub").document("backup_prev").set(old).await() }
            }
            withTimeoutOrNull(10_000L) { ref.set(data).await(); true } ?: return false
            Repo.prefs.edit().putLong(BK_KEY, now).apply()
            log("bk", "نسخة احتياطية: $reason")
            true
        } catch (e: Exception) {
            log("bk", "فشل النسخ: " + explain(e))
            false
        }
    }

    fun manualBackup() {
        scope.launch { backupNow("يدوي") }
    }

    // تلقائي: مرة كل 10 دقايق على الأكثر حتى لو فيه أخطاء كتير
    fun autoBackup(reason: String) {
        val now = System.currentTimeMillis()
        if (now - lastAuto < AUTO_BK_GAP) return
        lastAuto = now
        scope.launch { backupNow("تلقائي بسبب: $reason") }
    }

    // ------------------------------------------------ الإصلاح الآمن
    // مش بيمسح حاجة: بيعيد محاولة الحلقات الفاشلة، ولو مفتاح فشل اختباره بيستعيد نسخته المحفوظة ويختبره تاني
    fun autoHeal() = fullRepair(cloud = false)

    // الإصلاح الشامل: يعيد الحلقات، يختبر المفاتيح، يستعيد اللي وقع، وبعدين نسخة سحابية
    fun fullRepair(cloud: Boolean = true) {
        if (running.value) return
        running.value = true
        scope.launch {
            try {
                for (j in AutoPilot.jobs.value) {
                    if (j.items.any { it.state == "error" }) AutoPilot.retry(j.id)
                }
                log("hub", "إعادة محاولة الحلقات الفاشلة")
                healKey(Integ.TMDB) { Tmdb.test(Integ.get(Integ.TMDB).key.trim()).startsWith("✓") }
                healKey(Integ.VIDLINK) { VidLink.test(VidLink.cfg()).startsWith("✓") }
                for (id in listOf(Integ.GEMINI, Integ.OPENAI, Integ.ANTHROPIC)) {
                    if (Integ.get(id).ready) healKey(id) { Ai.test(id, Integ.get(id)).startsWith("✓") }
                }
            } catch (e: Exception) {
                log("hub", "فشل الإصلاح: " + explain(e))
            } finally {
                running.value = false
            }
            if (cloud) CloudBackup.msg.value = CloudBackup.run("إصلاح شامل")
            runAll(auto = false)
        }
    }

    private suspend fun healKey(id: String, test: suspend () -> Boolean) {
        if (test()) return
        if (Integ.restore(id) == null) {
            log("hub", "مفيش نسخة احتياطية لـ $id")
            return
        }
        log("hub", if (test()) "استعادة $id من النسخة المحفوظة ونجحت" else "استعادة $id بس الاختبار لسه فاشل")
    }
}
