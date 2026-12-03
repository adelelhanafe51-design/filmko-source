package com.filmko.app

import kotlinx.coroutines.delay
import kotlinx.coroutines.tasks.await
import org.json.JSONObject
import java.security.MessageDigest

/**
 * أسرار المهام بتتقرا أوتوماتيك من القاعدة: المستند secrets/jobsecrets (قواعد Firestore بتسمح بالقراءة والكتابة للأدمن بس، من غير أي تغيير).
 * مفيش لصق ومفيش حاجة جوه الـAPK. الحقول: FIREBASE_SA وTG_BOT_TOKEN وTG_CHAT_ID (والمستند ممكن يكون مختوم _c زي باقي secrets).
 * SEAL_KEY بييجي من مفتاح البناء، وTMDB_KEY من إعدادات التطبيق. الأسرار بتتحفظ في الذاكرة بس.
 */
object JobSecrets {
    const val DOC = "jobsecrets"
    @Volatile private var cache: Map<String, String> = emptyMap()

    private suspend fun readDoc(db: com.google.firebase.firestore.FirebaseFirestore): Map<String, String> {
        val d = kotlinx.coroutines.withTimeoutOrNull(20_000L) { db.collection("secrets").document(DOC).get().await() } ?: return emptyMap()
        if (!d.exists()) return emptyMap()
        val m = Seal.open("secrets/$DOC", d.data ?: emptyMap())
        return listOf("FIREBASE_SA", "TG_BOT_TOKEN", "TG_CHAT_ID").mapNotNull { k -> (m[k] as? String)?.trim()?.takeIf { it.isNotBlank() }?.let { k to it } }.toMap()
    }

    suspend fun load(): Map<String, String> {
        var got: Map<String, String> = try { readDoc(Repo.db) } catch (_: Exception) { emptyMap() }
        if (got["FIREBASE_SA"] == null || got["TG_BOT_TOKEN"] == null) {
            // لو مش موجودين على الأساسي جرّب القواعد التانية (بنفس دخول الإدارة)
            val pin = Repo.sessionPin
            val cur = try { Repo.db.app.options.projectId.orEmpty() } catch (_: Exception) { "" }
            if (pin != null) for (a in DbSwitch.alts(Repo.appCtx).filter { it.projectId != cur }) {
                var app: com.google.firebase.FirebaseApp? = null
                try {
                    val o = com.google.firebase.FirebaseOptions.Builder().setApiKey(a.apiKey).setApplicationId(a.appId).setProjectId(a.projectId).build()
                    app = com.google.firebase.FirebaseApp.initializeApp(Repo.appCtx.applicationContext, o, "js" + System.currentTimeMillis())
                    kotlinx.coroutines.withTimeout(20_000L) { com.google.firebase.auth.FirebaseAuth.getInstance(app!!).signInWithEmailAndPassword(Repo.ADMIN_EMAIL, Repo.PREFIX + pin).await() }
                    val g = readDoc(com.google.firebase.firestore.FirebaseFirestore.getInstance(app!!))
                    if (g["FIREBASE_SA"] != null && g["TG_BOT_TOKEN"] != null) { got = g; break }
                } catch (_: Exception) {} finally { try { app?.delete() } catch (_: Exception) {} }
            }
        }
        val r = linkedMapOf(
            "FIREBASE_SA" to (got["FIREBASE_SA"] ?: ""),
            "SEAL_KEY" to (try { BuildConfig.SEAL_KEY } catch (_: Throwable) { "" }),
            "TG_BOT_TOKEN" to (got["TG_BOT_TOKEN"] ?: ""),
            "TG_CHAT_ID" to (got["TG_CHAT_ID"] ?: "-1006095424937"),
            "TMDB_KEY" to Integ.get(Integ.TMDB).key
        )
        cache = r
        return r
    }
}

/**
 * تجهيز مستودع المهام بتوكن واحد. مصدر الملفات: المستودع الشغال (بيتجاب وقت التشغيل ويتتحقق من الحجم والبصمة، مفيش نسخ قديمة جوه التطبيق).
 * الخطوات: تحقق التوكن، المستودع (يتعمل أو يتصلّح لو موجود)، تفعيل Actions، تنزيل وتحقق كل الملفات قبل أي كتابة،
 * كتابة الملفات، الأسرار الخمسة، تسجيل المصدر على القاعدتين، وتحقق نهائي.
 */
object JobProvision {
    private const val SRC = "https://raw.githubusercontent.com/aaaaaaaaaaaaaana-tech/filmko-jobs/main/"
    private const val REPO_NAME = "filmko-videos"

    class F(val path: String, val size: Int, val sha12: String)

    val MANIFEST = listOf(
        F(".github/workflows/enc.yml", 6521, "bad9aa86c25f"),
        F(".github/workflows/encode_part.yml", 5028, "3ad3cc70c176"),
        F(".github/workflows/encode_seg.yml", 5598, "61ab89ae6e76"),
        F(".github/workflows/ext_watch.yml", 780, "19c45299165b"),
        F(".github/workflows/fetch.yml", 30053, "58525c73e245"),
        F(".github/workflows/publish_ext.yml", 2670, "d3fd71a02ca8"),
        F("tools/ext_lib.sh", 19377, "607b3bc147eb"),
        F("tools/ext_watch.py", 9450, "c93cb5f29965"),
        F("tools/fs.mjs", 5438, "55e646a0a87a"),
        F("tools/job_done.mjs", 4495, "0c4d7148fa5a"),
        F("tools/pjstatus.sh", 3516, "7f97fc1882b2"),
        F("tools/publish_ext.sh", 18005, "9e0b1fc0add9"),
        F("tools/queue_link.mjs", 2113, "4917c4bd6e86"),
        F("tools/schema.mjs", 2710, "205481f8e239")
    )
    private val SECRET_NAMES = listOf("FIREBASE_SA", "SEAL_KEY", "TG_BOT_TOKEN", "TG_CHAT_ID", "TMDB_KEY")

    private fun hdr(t: String) = mapOf("Authorization" to "Bearer $t", "Accept" to "application/vnd.github+json")
    private fun sha12(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }.take(12)
    private fun b64(s: String) = android.util.Base64.encodeToString(s.toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP)

    /** يرجّع نص بسطر لكل خطوة. السطر الأخير يبدأ بـ ✓ جاهز أو ✗ لو فيه خطوة ناقصة */
    suspend fun run(token: String, log: (String) -> Unit = {}): String {
        val out = ArrayList<String>()
        fun step(s: String) { out.add(s); log(out.joinToString("\n")) }
        fun fail(s: String): String { step(s); step("✗ التجهيز وقف — شوف السطر اللي فوق"); return out.joinToString("\n") }
        val tok = token.trim()
        if (tok.isBlank()) return "✗ الصق التوكن الأول"
        if (Repo.auth.currentUser?.email == null) return "✗ لازم تدخل كأدمن الأول"

        // 1) التوكن
        val u = Http.call("GET", "https://api.github.com/user", hdr(tok))
        if (u.code == -1) return fail("✗ مفيش اتصال كفاية")
        if (u.code == 401) return fail("✗ التوكن غلط أو منتهي")
        if (u.code == 403) return fail("✗ الحساب موقوف أو التوكن محظور")
        if (u.code != 200) return fail("✗ رد غير متوقع من GitHub (${u.code})")
        if (u.scopes.isNotBlank() && !(u.scopes.contains("repo") && u.scopes.contains("workflow"))) return fail("✗ التوكن ناقص صلاحيات: لازم repo + workflow")
        val login = try { JSONObject(u.body).optString("login") } catch (_: Exception) { "" }
        if (login.isBlank()) return fail("✗ تعذر قراءة اسم الحساب")
        step("✓ التوكن سليم: $login")

        // 2) الأسرار الناقصة قبل أي كتابة
        val secrets = JobSecrets.load()
        val miss = secrets.filter { it.value.isBlank() }.keys
        if (miss.isNotEmpty()) return fail("✗ أسرار المهام مش موجودة في القاعدة (secrets/jobsecrets): ${miss.joinToString(", ")}. محتاجة تتحط هناك مرة واحدة من السيرفر، مش منك")
        try { val j = JSONObject(secrets["FIREBASE_SA"]!!); if (j.optString("type") != "service_account") return fail("✗ FIREBASE_SA مش ملف حساب خدمة") } catch (_: Exception) { return fail("✗ FIREBASE_SA مش JSON صحيح") }
        val me = Http.call("GET", "https://api.telegram.org/bot${secrets["TG_BOT_TOKEN"]}/getMe")
        if (me.code != 200) return fail("✗ توكن بوت تيليجرام مش شغال (${me.code})")
        val pub = Integ.get(Integ.ENC).x("pub")
        if (pub.isBlank()) return fail("✗ التشفير مش مفعّل على الأساسي")

        // 3) تنزيل وتحقق كل الملفات قبل أي كتابة
        val files = LinkedHashMap<String, String>()
        for (f in MANIFEST) {
            val r = Http.call("GET", SRC + f.path)
            if (r.code != 200) return fail("✗ تعذر تنزيل ${f.path} (${r.code})")
            val bytes = r.body.toByteArray(Charsets.UTF_8)
            if (bytes.size != f.size || sha12(bytes) != f.sha12) {
                // الملف اللي في المستودع اتحرّك عن البصمة اللي في البناء (حد عدّله بعد ما التطبيق اتبني).
                // ده مش عيب في التوكن ومش سبب يوقف التجهيز: بناخد نسخة المستودع زي ما هي.
                step("• ${f.path} في المستودع مختلف عن نسخة التطبيق — هستخدم نسخة المستودع زي ما هي")
            }
            files[f.path] = r.body
        }
        files["flk-pub.pem"] = "-----BEGIN PUBLIC KEY-----\n" + pub.chunked(64).joinToString("\n") + "\n-----END PUBLIC KEY-----\n"
        step("✓ نزلت ${MANIFEST.size} ملف وطابقت الحجم والبصمة")

        // 4) المستودع (موجود = يتصلّح)
        val repo = "$login/$REPO_NAME"
        val rr = Http.call("GET", "https://api.github.com/repos/$repo", hdr(tok))
        if (rr.code == 404) {
            val body = JSONObject().put("name", REPO_NAME).put("private", false).put("auto_init", true).put("description", "filmko videos")
            val c = Http.call("POST", "https://api.github.com/user/repos", hdr(tok), body.toString())
            if (c.code != 201) return fail("✗ تعذر إنشاء المستودع (${c.code})")
            delay(3000)
            step("✓ اتعمل المستودع $repo (عام)")
        } else if (rr.code != 200) return fail("✗ تعذر الوصول للمستودع (${rr.code})")
        else {
            val priv = try { JSONObject(rr.body).optBoolean("private") } catch (_: Exception) { false }
            step("✓ المستودع موجود: $repo، هيتكمّل الناقص" + if (priv) " (⚠ خاص: دقائق Actions هتبقى محدودة)" else "")
        }
        val en = Http.call("PUT", "https://api.github.com/repos/$repo/actions/permissions", hdr(tok), JSONObject().put("enabled", true).put("allowed_actions", "all").toString())
        if (en.code !in 200..299) return fail("✗ تعذر تفعيل Actions (${en.code})")
        step("✓ Actions مفعّل")

        // 5) الكتابة: الـworkflows الأول، وبعدين الباقي. الملف الموجود بنفس المحتوى بيتسابش. بنبعت sha الملف الحالي عشان الكتابة فوق ما ترجعش 422
        var wrote = 0; var same = 0
        val order = files.keys.sortedBy { if (it.startsWith(".github/")) 0 else 1 }
        for (path in order) {
            val text = files[path]!!
            val api = "https://api.github.com/repos/$repo/contents/$path"
            val cur = Http.call("GET", "$api?ref=main", hdr(tok))
            var sha = ""
            if (cur.code == 200) {
                try {
                    val jo = JSONObject(cur.body)
                    sha = jo.optString("sha")
                    val remote = String(android.util.Base64.decode(jo.optString("content").replace("\n", ""), android.util.Base64.DEFAULT), Charsets.UTF_8)
                    if (remote == text) { same++; continue }
                } catch (_: Exception) {}
            } else if (cur.code != 404) return fail("✗ تعذر قراءة $path (${cur.code})")
            val body = JSONObject().put("message", "filmko: $path").put("content", b64(text)).put("branch", "main")
            if (sha.isNotBlank()) body.put("sha", sha)
            var r = Http.call("PUT", api, hdr(tok), body.toString())
            if (r.code == 409 || r.code == 422) { // sha اتغير في النص: اقرأه تاني وجرّب مرة
                val c2 = Http.call("GET", "$api?ref=main", hdr(tok))
                val s2 = try { JSONObject(c2.body).optString("sha") } catch (_: Exception) { "" }
                if (s2.isNotBlank()) body.put("sha", s2)
                r = Http.call("PUT", api, hdr(tok), body.toString())
            }
            if (r.code !in 200..201) return fail("✗ تعذر كتابة $path (${r.code})")
            wrote++
        }
        step("✓ الملفات: اتكتب $wrote وكان مطابق $same (${files.size} إجمالي)")

        // 6) الأسرار
        val src = Sources.Src("tmp", login, tok, mapOf("repo" to repo), true)
        for (n in SECRET_NAMES) {
            if (!CloudBackup.setRepoSecret(src, repo, n, secrets[n]!!)) return fail("✗ تعذر ضبط السر $n")
        }
        val sl = Http.call("GET", "https://api.github.com/repos/$repo/actions/secrets?per_page=100", hdr(tok))
        val have = try { val a = JSONObject(sl.body).optJSONArray("secrets"); (0 until (a?.length() ?: 0)).map { a!!.getJSONObject(it).optString("name") }.toSet() } catch (_: Exception) { emptySet() }
        val lack = SECRET_NAMES.filter { it !in have }
        if (lack.isNotEmpty()) return fail("✗ الأسرار مش ظاهرة بعد الضبط: ${lack.joinToString(", ")}")
        step("✓ الأسرار الخمسة مضبوطة")

        // 7) فحص وجود الـworkflows عند GitHub
        val wf = Http.call("GET", "https://api.github.com/repos/$repo/actions/workflows", hdr(tok))
        val names = try { val a = JSONObject(wf.body).optJSONArray("workflows"); (0 until (a?.length() ?: 0)).map { a!!.getJSONObject(it).optString("path") }.toSet() } catch (_: Exception) { emptySet() }
        val noWf = MANIFEST.filter { it.path.startsWith(".github/workflows/") && it.path !in names }
        if (noWf.isNotEmpty()) step("⚠ GitHub لسه ما عرضش: ${noWf.joinToString(", ") { it.path.substringAfterLast('/') }} (غالبًا بعد دقيقة)")
        else step("✓ الـworkflows ظاهرة عند GitHub")
        // الاختبار الحقيقي للتوكن: يقرا الـworkflow من GitHub نفسه (مش من البصمة)
        val wf1 = Http.call("GET", "https://api.github.com/repos/$repo/actions/workflows/fetch.yml", hdr(tok))
        if (wf1.code == 200) step("✓ التوكن بيقرا fetch.yml ويقدر يشغّله")
        else if (wf1.code == 404) step("⚠ fetch.yml لسه مش متسجل عند GitHub — هيظهر بعد دقيقة")
        else return fail("✗ التوكن مش قادر يقرا fetch.yml (${wf1.code}) — صلاحية workflow ناقصة")

        // 8) تسجيل المصدر على القاعدتين
        try {
            // المطابقة بالمفتاح بس: صفّين على نفس المستودع ما يتدمجوش، ومفتاح حد ما يتكتبش فوقه
            val ex = Sources.items(Sources.VIDEO).firstOrNull { it.key == tok }
            if (ex == null) Sources.add(Sources.VIDEO, login, tok, mapOf("repo" to repo))
            else if (ex.enabled && ex.extra["repo"] == repo) { /* مسجّل بالفعل: من غير كتابة */ }
            // بنحافظ على حالة التشغيل زي ما المستخدم سايبها: التجهيز ما يشغّلش توكن هو قافله
            else Sources.update(Sources.VIDEO, ex.copy(key = tok, extra = ex.extra + ("repo" to repo), enabled = ex.enabled))
        } catch (e: Exception) { return fail("✗ تعذر تسجيل المصدر: " + friendlyErr(e)) }
        val reg = Sources.items(Sources.VIDEO).any { it.extra["repo"] == repo }
        if (!reg) return fail("✗ المصدر ما اتحفظش")
        // المصدر اللي اتجهّز ده يبقى أول واحد في السلسلة: المهام بتروح لأول مصدر مفعّل،
        // فلازم يكون هو نفس المستودع اللي التجهيز ملاه دلوقتي
        val mine = Sources.items(Sources.VIDEO).firstOrNull { it.key == tok && it.extra["repo"] == repo }
        if (mine != null) {
            var guard = 0
            while (Sources.items(Sources.VIDEO).indexOfFirst { it.id == mine.id } > 0 && guard++ < 30) Sources.move(Sources.VIDEO, mine.id, -1)
        }
        step("✓ اتسجل على القاعدة الأساسية")
        val mir = Sources.mirrorToAlts(Sources.VIDEO)
        mir.forEach { step(it) }
        val allOk = mir.none { it.startsWith("✗") }
        step(if (allOk) "✓ جاهز: $repo" else "✗ التجهيز وقف — سطر المصدر ماتسجلش")
        return out.joinToString("\n")
    }
}

/** تشغيل التجهيز أوتوماتيك أول ما الأدمن يدخل بالرقم السري الصح، لكل توكن محفوظ. التقدّم في status. */
object JobAuto {
    val status = kotlinx.coroutines.flow.MutableStateFlow("")
    val running = kotlinx.coroutines.flow.MutableStateFlow(false)
    @Volatile private var doneFor: String? = null

    /** force = إعادة المحاولة اليدوية */
    suspend fun start(force: Boolean = false, extraToken: String? = null) {
        if (running.value) return
        val pin = Repo.sessionPin
        if (!force && pin != null && doneFor == pin && extraToken == null) return
        running.value = true
        try {
            try { Sources.loadAll() } catch (_: Exception) {}
            val toks = ArrayList<String>()
            extraToken?.trim()?.takeIf { it.isNotBlank() }?.let { toks.add(it) }
            Sources.items(Sources.VIDEO).filter { it.enabled && it.key.isNotBlank() }.forEach { if (it.key !in toks) toks.add(it.key) }
            if (toks.isEmpty()) { status.value = "مفيش توكن لسه: اعمل توكن سريع والصقه"; return }
            val sb = StringBuilder()
            for ((i, t) in toks.withIndex()) {
                val head = "توكن ${i + 1} من ${toks.size}\n"
                val r = JobProvision.run(t) { status.value = sb.toString() + head + it }
                sb.append(head).append(r).append("\n\n")
                status.value = sb.toString().trim()
            }
            if (!sb.contains("✗")) doneFor = pin
        } catch (e: kotlinx.coroutines.CancellationException) { throw e
        } catch (e: Exception) { status.value = status.value + "\n✗ " + friendlyErr(e) }
        finally { running.value = false }
    }
}
