package com.filmko.app

import android.content.Context
import com.google.firebase.firestore.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

/**
 * الحارس: فحص سريع (أقل من دقيقة) لكل نقطة في النظام، وتبديل تلقائي للبديل لما الحالي يقع، ورسالة واضحة بالمطلوب.
 * بيشتغل طول ما لوحة الإدارة مفتوحة (كل 60 ثانية). مفيش فحص من الخلفية والتطبيق مقفول (أندرويد/GitHub مش بيسمحوا بأقل من 5 دقايق).
 * مبيسجّلش ولا بيعرض أي توكن أو مفتاح: أسماء وعمليات بس.
 */
object SysGuard {
    /** level: 0 سليم، 1 تنبيه، 2 مشكلة */
    data class Pt(val key: String, val title: String, val usedFor: String, val current: String, val alt: String, val level: Int, val note: String)
    data class Notice(val at: Long, val key: String, val level: Int, val text: String)

    val points = MutableStateFlow<List<Pt>>(emptyList())
    val notices = MutableStateFlow<List<Notice>>(emptyList())
    val lastRun = MutableStateFlow(0L)
    val running = MutableStateFlow(false)

    private val busy = AtomicBoolean(false)
    private val seen = HashMap<String, String>()
    private var runs = 0
    private var fbDeadStreak = 0

    private fun report(p: Pt) {
        val sig = p.level.toString() + "|" + p.note
        val old = seen[p.key]
        if (old == sig) return
        seen[p.key] = sig
        if (p.level >= 1) {
            ChangeLog.add("الحارس", p.title, p.note)
            notices.value = (notices.value.filterNot { it.key == p.key } + Notice(System.currentTimeMillis(), p.key, p.level, p.note)).takeLast(30)
        } else {
            if (old != null && !old.startsWith("0|")) ChangeLog.add("الحارس", p.title, "رجع سليم: " + p.note)
            notices.value = notices.value.filterNot { it.key == p.key }
        }
    }

    private suspend fun guarded(key: String, title: String, ms: Long = 25_000L, f: suspend () -> Pt): Pt =
        try {
            withTimeoutOrNull(ms) { f() } ?: Pt(key, title, "", "—", "—", 1, "الفحص اتأخر، هيتعاد بعد دقيقة")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Pt(key, title, "", "—", "—", 1, "الفحص وقف: " + (e.message ?: "").take(80))
        }

    suspend fun fastCheck() {
        if (!busy.compareAndSet(false, true)) return
        running.value = true
        try {
            runs++
            val net = Http.call("GET", "https://www.google.com/generate_204").code in 200..399
            if (!net) {
                report(Pt("net", "الاتصال", "", "—", "—", 1, "مفيش اتصال بالنت: الفحص موقوف لحد ما يرجع"))
                return
            }
            report(Pt("net", "الاتصال", "", "شغال", "—", 0, "الاتصال شغال"))
            val res = coroutineScope {
                listOf(
                    async { guarded("fb", "قاعدة البيانات (Firebase)", 70_000L) { checkFirebase() } },
                    async { guarded("tok_video", "توكن GitHub: رفع الأفلام", 40_000L) { checkTokens(Sources.VIDEO, "توكن GitHub: رفع الأفلام", "رفع الأفلام وتشغيل الـworkflows") } },
                    async { guarded("tok_backup", "توكن GitHub: النسخ الاحتياطي", 40_000L) { checkTokens(Sources.BACKUP, "توكن GitHub: النسخ الاحتياطي", "النسخ الاحتياطي المشفّر") } },
                    async { guarded("domain", "دومين الـQR", 40_000L) { checkDomain() } },
                    async { guarded("mirror", "المرايا والرفع") { checkMirror() } },
                    async { guarded("enc", "التحويل والتشفير") { checkEnc() } },
                    async { guarded("gmail", "حسابات Gmail") { checkGmail() } }
                ).awaitAll()
            }
            points.value = res
            res.forEach { report(it) }
            lastRun.value = System.currentTimeMillis()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
        } finally {
            running.value = false
            busy.set(false)
        }
    }

    // ---------------------------------------------------------------- Firebase
    private suspend fun checkFirebase(): Pt {
        val ctx = Repo.appCtx
        val title = "قاعدة البيانات (Firebase)"
        val used = "كل بيانات التطبيق: الأفلام والمستخدمين والشات والإعدادات"
        val cur = Repo.db.app.options.projectId.orEmpty()
        val alts = DbSwitch.alts(ctx)
        val altTxt = if (alts.isEmpty()) "مفيش" else alts.joinToString("، ") { it.projectId }
        val fo = DbSwitch.failNotice(ctx)
        if (fo.isNotBlank())
            return Pt("fb", title, used, cur, altTxt, 2, "الأساسي ($fo) وقع واتحوّل التطبيق للبديل ($cur) تلقائي. ضيف قاعدة بديلة جديدة من «تحقق وإضافة» تحت وهتبقى هي البديل")
        var dead = false
        var denied = false
        val r = try {
            withTimeoutOrNull(10_000L) { Repo.db.collection("config").document("app").get(Source.SERVER).await() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e.message.orEmpty().contains("PERMISSION_DENIED", true)) denied = true else dead = true
            null
        }
        if (r == null && !denied) dead = true
        if (denied) return Pt("fb", title, used, cur, altTxt, 1, "القراءة مرفوضة من القواعد: انشر firestore.rules من Firebase Console")
        if (dead) {
            fbDeadStreak++
            if (fbDeadStreak >= 2 && alts.isNotEmpty()) {
                // مرتين ورا بعض: نجرّب التحويل التلقائي (بيتحقق من البديل قبل التفعيل ويعيد تشغيل التطبيق)
                try { ctx.getSharedPreferences("dbsw", Context.MODE_PRIVATE).edit().remove("fo_last").apply() } catch (_: Throwable) {}
                DbSwitch.autoFailover(ctx)
            }
            return Pt("fb", title, used, cur, altTxt, 2,
                if (alts.isEmpty()) "الأساسي ($cur) مش بيرد ومفيش بديل: ضيف قاعدة بديلة من «تحقق وإضافة»"
                else "الأساسي ($cur) مش بيرد: الحارس بيجرّب البديل ويحوّل لوحده")
        }
        fbDeadStreak = 0
        return if (alts.isEmpty()) Pt("fb", title, used, cur, "مفيش", 1, "مفيش قاعدة بديلة: ضيف واحدة (إنشاء سريع ← تحقق وإضافة)")
        else Pt("fb", title, used, cur, altTxt, 0, "الأساسي شغال والبدائل جاهزة (${alts.size})")
    }

    // ---------------------------------------------------------------- توكنات GitHub
    private suspend fun checkTokens(svc: String, title: String, used: String): Pt {
        val key = "tok_$svc"
        val items = Sources.items(svc).filter { it.enabled && it.key.isNotBlank() }
        if (items.isEmpty()) return Pt(key, title, used, "مفيش", "مفيش", 1, "مفيش توكن مضاف: ضيف توكن من «تحقق وإضافة» تحت")
        val codes = coroutineScope {
            items.map { s ->
                async { s to Http.call("GET", "https://api.github.com/user", mapOf("Authorization" to "Bearer ${s.key.trim()}", "Accept" to "application/vnd.github+json")).code }
            }.awaitAll()
        }
        for ((s, c) in codes) { if (c == 200) Sources.mark(svc, s.id, true) else if (c == 401) Sources.mark(svc, s.id, false) }
        val firstDead = codes.first().second == 401
        val alive = codes.drop(1).filter { it.second == 200 }.map { it.first }
        var switchedTo = ""
        val oldFirst = items.first().name
        if (firstDead && alive.isNotEmpty()) {
            val to = alive.first()
            var guard = 0
            while (guard < 12) {
                val idx = Sources.items(svc).indexOfFirst { it.id == to.id }
                if (idx <= 0) break
                Sources.move(svc, to.id, -1)
                guard++
            }
            switchedTo = to.name
            ChangeLog.add("الحارس", title, "التوكن الأساسي ($oldFirst) وقع واتبدّل تلقائي بـ ($switchedTo)")
        }
        val now = Sources.items(svc).filter { it.enabled && it.key.isNotBlank() }
        val cur = now.firstOrNull()?.name ?: oldFirst
        val altTxt = now.drop(1).joinToString("، ") { it.name }.ifBlank { "مفيش" }
        val deadNames = codes.filter { it.second == 401 }.map { it.first.name }
        return when {
            switchedTo.isNotBlank() ->
                Pt(key, title, used, cur, altTxt, 2, "الأساسي ($oldFirst) وقع واتبدّل تلقائي بـ ($switchedTo). امسح القديم من التوكنات وضيف بديل جديد (إنشاء سريع ← تحقق وإضافة)")
            firstDead && alive.isEmpty() ->
                Pt(key, title, used, cur, altTxt, 2, "كل التوكنات واقعة: اعمل توكن جديد (إنشاء سريع) وضيفه")
            deadNames.isNotEmpty() ->
                Pt(key, title, used, cur, altTxt, 1, "توكن بديل واقع (${deadNames.joinToString("، ")}): امسحه وضيف بديل جديد")
            now.size == 1 ->
                Pt(key, title, used, cur, "مفيش", 1, "مفيش توكن بديل: ضيف واحد (إنشاء سريع ← تحقق وإضافة)")
            else -> Pt(key, title, used, cur, altTxt, 0, "الأساسي والبدائل سليمة")
        }
    }

    // ---------------------------------------------------------------- دومين الـQR
    private suspend fun checkDomain(): Pt {
        val key = "domain"; val title = "دومين الـQR"
        val used = "روابط الـQR والرابط القصير اللي بتفتح صفحة التحميل"
        val list = Domains.list()
        val act = Domains.active()
        val names = list.joinToString("، ") { it.host }.ifBlank { "مفيش" }
        if (list.isEmpty())
            return Pt(key, title, used, "الرابط الأساسي", "مفيش", 1, "مفيش دومين بديل: الـQR شغال على الرابط الأساسي. ضيف دومين من «تحقق وإضافة»")
        if (act.isBlank())
            return Pt(key, title, used, "الرابط الأساسي", names, 0, "الـQR على الرابط الأساسي والدومينات المضافة (${list.size}) جاهزة كبدائل")
        val alt = list.filter { it.host != act }.joinToString("، ") { it.host }.ifBlank { "مفيش" }
        var curOk = list.firstOrNull { it.host == act }?.ok == true
        if (runs % 5 == 1 || !curOk) {
            curOk = Domains.check(act, "").startsWith("✓")
        }
        if (curOk) return Pt(key, title, used, act, alt, if (alt == "مفيش") 1 else 0,
            if (alt == "مفيش") "مفيش دومين بديل: ضيف واحد من «تحقق وإضافة»" else "الدومين الحالي شغال والبدائل جاهزة")
        for (d in list.filter { it.host != act }) {
            if (Domains.check(d.host, "").startsWith("✓")) {
                delay(1500)
                var r = Domains.setActive(d.host)
                if (r.startsWith("✗")) { delay(2500); r = Domains.setActive(d.host) }
                if (r.startsWith("✓")) {
                    ChangeLog.add("الحارس", title, "الدومين ($act) وقع واتبدّل تلقائي بـ (${d.host})")
                    return Pt(key, title, used, d.host, act, 2, "الدومين ($act) وقع واتبدّل تلقائي بـ (${d.host}). امسح القديم وضيف دومين بديل جديد")
                }
            }
        }
        return Pt(key, title, used, act, alt, 2, "الدومين ($act) مش بيفتح ومفيش بديل شغال. الـQR بيرجع للرابط الأساسي لحد ما يرجع (مش هيتكسر). ضيف دومين بديل")
    }

    // ---------------------------------------------------------------- المرايا والرفع
    private fun checkMirror(): Pt {
        val p = Repo.prefs
        val names = ArrayList<String>()
        if (p.getBoolean("vm_repo", false)) names.add("مرآة GitHub (حساب تاني)")
        if (p.getBoolean("vm_obj", false)) names.add("مخزن كائنات")
        if (p.getBoolean("vm_custom", false)) names.add("نقاط رفع مخصصة")
        val deadHosts = Storage.providers.value.filter { it.status == "dead" }.map { it.host }.filter { it.isNotBlank() }.distinct()
        val used = "تخزين الأفلام المشفّرة والتشغيل منها لو الأساسي وقع"
        val alt = if (names.isEmpty()) "مفيش" else names.joinToString("، ")
        return when {
            names.isEmpty() -> Pt("mirror", "المرايا والرفع", used, "المستودع الأساسي", "مفيش", 1, "مفيش مكان رفع بديل: ضيف مرآة من «تحقق وإضافة»")
            deadHosts.isNotEmpty() -> Pt("mirror", "المرايا والرفع", used, "المستودع الأساسي", alt, 1, "مزوّد واقع (${deadHosts.joinToString("، ")}): السيرفر بيصلّحه، والتشغيل بيكمل من المرايا")
            else -> Pt("mirror", "المرايا والرفع", used, "المستودع الأساسي", alt, 0, "المرايا مضبوطة والتشغيل بيبدّل لوحده")
        }
    }

    private fun checkEnc(): Pt {
        val on = try { FlkAdmin.enabled() } catch (_: Throwable) { false }
        val used = "تحويل الجودات وتشفير الأفلام (AES-256) قبل الرفع"
        return if (on) Pt("enc", "التحويل والتشفير", used, "شغال", "—", 0, "التشفير مفعّل")
        else Pt("enc", "التحويل والتشفير", used, "غير مفعّل", "—", 1, "التشفير مش مفعّل: فعّله من «التحويل والتشفير»")
    }

    private fun checkGmail(): Pt {
        val a = Repo.prefs.getString("gm_main", "").orEmpty()
        val b = Repo.prefs.getString("gm_alt", "").orEmpty()
        val used = "حسابات الخدمات (GitHub وFirebase وغيرهم)"
        return if (a.isBlank()) Pt("gmail", "حسابات Gmail", used, "مفيش", if (b.isBlank()) "مفيش" else b, 0, "مفيش حساب مسجّل (اختياري)")
        else Pt("gmail", "حسابات Gmail", used, a, if (b.isBlank()) "مفيش" else b, if (b.isBlank()) 1 else 0, if (b.isBlank()) "مفيش حساب بديل: سجّل واحد من قسم Gmail" else "الأساسي والبديل مسجّلين")
    }
}

/** تحقق وإضافة: كل دالة بتتحقق الأول وبعدين بتضيف كبديل (من غير ما تغيّر الأساسي). بترجّع رسالة بالعربي. */
object SysAdd {
    private fun hdr(tok: String) = mapOf("Authorization" to "Bearer $tok", "Accept" to "application/vnd.github+json")

    suspend fun firebase(ctx: Context, text: String): String {
        if (text.isBlank()) return "✗ الصق محتوى google-services.json"
        val cfg = DbSwitch.parse(text, "بديل " + (DbSwitch.alts(ctx).size + 1)) ?: return "✗ الملف مش مفهوم: الصق google-services.json كامل"
        if (DbSwitch.alts(ctx).any { it.projectId == cfg.projectId }) return "✗ القاعدة دي مضافة قبل كده"
        if (cfg.projectId == Repo.db.app.options.projectId) return "✗ دي القاعدة الشغالة حاليًا: ضيف مشروع تاني"
        val r = DbSwitch.test(ctx, cfg)
        if (!r.startsWith("✓")) return r
        DbSwitch.addAlt(ctx, cfg)
        DbSwitch.clearNotice(ctx)
        SysGuard.fastCheck()
        return "✓ ${cfg.projectId} اتضافت بديل. لو الأساسية وقعت التطبيق بيحوّل ليها لوحده."
    }

    suspend fun token(svc: String, name: String, token: String, repo: String): String {
        val tok = token.trim()
        if (tok.isBlank()) return "✗ الصق التوكن"
        val u = Http.call("GET", "https://api.github.com/user", hdr(tok))
        if (u.code == -1) return "✗ مفيش اتصال"
        if (u.code != 200) return "✗ التوكن غلط أو منتهي (${u.code})"
        if (u.scopes.isNotBlank()) {
            val sc = u.scopes.split(",").map { it.trim() }
            if ("repo" !in sc) return "✗ التوكن ناقصه صلاحية repo"
            if (svc == Sources.VIDEO && "workflow" !in sc) return "✗ التوكن ناقصه صلاحية workflow (محتاجها لتشغيل الأفلام)"
        }
        if (Sources.items(svc).any { it.key.trim() == tok }) return "✗ التوكن ده مضاف قبل كده"
        val extra = HashMap<String, String>()
        if (svc == Sources.VIDEO) {
            val rp = repo.trim().removePrefix("https://github.com/").trim('/').ifBlank { Sources.items(svc).firstOrNull()?.extra?.get("repo").orEmpty() }
            if (!Regex("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$").matches(rp)) return "✗ اكتب المستودع بالشكل owner/repo"
            val r = Http.call("GET", "https://api.github.com/repos/$rp", hdr(tok))
            if (r.code != 200) return "✗ المستودع مش موجود أو التوكن مش واصله (${r.code})"
            val push = try { org.json.JSONObject(r.body).optJSONObject("permissions")?.optBoolean("push", false) ?: false } catch (_: Exception) { false }
            if (!push) return "✗ التوكن ما عندوش صلاحية الكتابة على المستودع ده"
            extra["repo"] = rp
        }
        val s = Sources.add(svc, name.ifBlank { "بديل" }, tok, extra)
        SysGuard.fastCheck()
        return "✓ ${s.name} اتضاف بديل. لو الأساسي وقع الحارس بيبدّل لوحده."
    }

    suspend fun domain(raw: String): String {
        val tok = VidLink.cfg().key.trim()
        val r = Domains.add(raw, tok)
        SysGuard.fastCheck()
        return r
    }

    suspend fun domainCheck(raw: String): String {
        val tok = VidLink.cfg().key.trim()
        val r = Domains.check(Domains.normalize(raw), tok)
        SysGuard.fastCheck()
        return r
    }

    suspend fun mirror(repo: String, token: String): String {
        val r = VideoMirror.configure(repo, token)
        SysGuard.fastCheck()
        return r
    }
}
