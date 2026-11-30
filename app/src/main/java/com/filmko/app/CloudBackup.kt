package com.filmko.app

import com.google.firebase.Timestamp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

// =====================================================================
//  النسخ السحابي: مستودع GitHub خاص (filmko-backup) بنفس توكن VidLink
//  - كل النسخ مشفرة بكلمة سر تكتبها أنت (AES-256-GCM + PBKDF2)
//  - كل نسخة ملف جديد بتاريخه، وGitHub نفسه بيحفظ التاريخ كله
//  - ما بيتنزلش حاجة على الهاتف: الرفع والاستعادة بيتموا من الشبكة مباشرة
// =====================================================================

object Vault {
    private const val ITER = 200_000
    private const val SALT = 16
    private const val IV = 12
    private val rnd = SecureRandom()

    private fun key(pass: CharArray, salt: ByteArray): SecretKeySpec {
        val spec = PBEKeySpec(pass, salt, ITER, 256)
        val k = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        return SecretKeySpec(k, "AES")
    }

    // النتيجة نص base64 (ASCII) فيه salt + iv + البيانات المشفرة
    fun encrypt(plain: ByteArray, pass: CharArray): String {
        val salt = ByteArray(SALT).also { rnd.nextBytes(it) }
        val iv = ByteArray(IV).also { rnd.nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key(pass, salt), GCMParameterSpec(128, iv))
        val ct = c.doFinal(plain)
        return android.util.Base64.encodeToString(salt + iv + ct, android.util.Base64.NO_WRAP)
    }

    // لو كلمة السر غلط بيرمي استثناء (AEADBadTagException)
    fun decrypt(text: String, pass: CharArray): ByteArray {
        val all = android.util.Base64.decode(text.trim(), android.util.Base64.NO_WRAP)
        val salt = all.copyOfRange(0, SALT)
        val iv = all.copyOfRange(SALT, SALT + IV)
        val ct = all.copyOfRange(SALT + IV, all.size)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(pass, salt), GCMParameterSpec(128, iv))
        return c.doFinal(ct)
    }

    // كلمة السر بتتحفظ على الجهاز عشان النسخ التلقائي يشتغل من غير ما تكتبها كل مرة
    fun savedPass(): CharArray? =
        Repo.prefs.getString("cloud_pass", null)?.takeIf { it.isNotBlank() }?.toCharArray()

    fun setPass(p: String) {
        Repo.prefs.edit().putString("cloud_pass", p).apply()
        // نسخة في secrets/bkpass (للأدمن بس) عشان إعادة التثبيت ما تطلبهاش تاني
        if (Repo.isAdmin.value) kotlinx.coroutines.GlobalScope.launch(Dispatchers.IO) {
            try { Repo.db.collection("secrets").document("bkpass").set(mapOf("p" to p)).await() } catch (_: Exception) {}
        }
    }

    /** بعد دخول الأدمن: لو مفيش كلمة سر على الجهاز، هاتها من السحابة (secrets/bkpass، قراءة الأدمن بس) */
    suspend fun pullPass(): Boolean {
        if (savedPass() != null) return true
        if (!Repo.isAdmin.value) return false
        return try {
            val d = kotlinx.coroutines.withTimeoutOrNull(15_000L) { Repo.db.collection("secrets").document("bkpass").get().await() }
            val p = d?.getString("p").orEmpty()
            if (p.isNotBlank()) { Repo.prefs.edit().putString("cloud_pass", p).apply(); true } else false
        } catch (_: Exception) { false }
    }
}

object CloudBackup {
    private const val REPO = "filmko-backup"
    private const val LAST_KEY = "cloud_last"
    private const val GAP_DAY = 24 * 3600_000L
    private const val GAP_FAIL = 3600_000L
    private val COLLECTIONS = listOf("config", "secrets", "vkeys", "vmirrors", "announce")   // التايتلات والحلقات بتتعمل بشكل منفصل

    val msg = MutableStateFlow("")
    @Volatile private var busy = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // ------------------------------------------------ تحويل بيانات Firestore <-> JSON
    private fun toJ(v: Any?): Any? = when (v) {
        null -> JSONObject.NULL
        is Timestamp -> JSONObject().put("__ts", v.toDate().time)
        is Map<*, *> -> JSONObject().also { o -> v.forEach { (k, x) -> o.put(k.toString(), toJ(x)) } }
        is List<*> -> JSONArray().also { a -> v.forEach { a.put(toJ(it)) } }
        else -> v
    }

    private fun fromJ(v: Any?): Any? = when (v) {
        null, JSONObject.NULL -> null
        is JSONObject -> if (v.length() == 1 && v.has("__ts")) Timestamp(Date(v.getLong("__ts")))
        else {
            val m = HashMap<String, Any?>()
            v.keys().forEach { k -> m[k] = fromJ(v.get(k)) }
            m
        }
        is JSONArray -> (0 until v.length()).map { fromJ(v.get(it)) }
        else -> v
    }

    // ------------------------------------------------ GitHub
    private fun hdrs(raw: Boolean = false): Map<String, String> {
        val tok = VidLink.cfg().key.trim()
        val accept = if (raw) "application/vnd.github.raw" else "application/vnd.github+json"
        return mapOf("Authorization" to "Bearer $tok", "Accept" to accept)
    }

    // يجيب اسم المستودع (ينشئه لو مش موجود) ويفتكره على الجهاز
    private suspend fun repoFull(): String? {
        val tok = VidLink.cfg().key.trim()
        if (tok.isBlank()) return null
        Repo.prefs.getString("cloud_repo", null)?.let { return it }
        val login = VidLink.login(tok) ?: return null
        val full = "$login/$REPO"
        val r = Http.call("GET", "https://api.github.com/repos/$full", hdrs())
        val ok = if (r.code == 200) {
            true
        } else if (r.code == 404) {
            val body = JSONObject().put("name", REPO).put("private", true).put("auto_init", true).toString()
            Http.call("POST", "https://api.github.com/user/repos", hdrs(), body).code in 200..299
        } else {
            false
        }
        if (!ok) return null
        Repo.prefs.edit().putString("cloud_repo", full).apply()
        return full
    }

    // ------------------------------------------------ لقطة كاملة
    private suspend fun snapshot(): JSONObject {
        val db = Repo.db
        val root = JSONObject().put("v", 1).put("at", System.currentTimeMillis())

        val titles = JSONArray()
        val ts = withTimeoutOrNull(120_000L) { db.collection("titles").get().await() }
            ?: throw IOException("السيرفر ما ردش على قراءة الأفلام")
        for (d in ts.documents) {
            val eps = JSONArray()
            for (e in d.reference.collection("episodes").get().await().documents) {
                eps.put(JSONObject().put("id", e.id).put("data", toJ(e.data)))
            }
            titles.put(JSONObject().put("id", d.id).put("data", toJ(d.data)).put("episodes", eps))
        }
        root.put("titles", titles)

        for (c in COLLECTIONS) {
            val arr = JSONArray()
            for (d in db.collection(c).get().await().documents) {
                arr.put(JSONObject().put("id", d.id).put("data", toJ(d.data)))
            }
            root.put(c, arr)
        }
        root.put("pilot", Repo.prefs.getString("pilot_jobs", "[]").orEmpty())
        root.put("log", Repo.prefs.getString("hub_log", "[]").orEmpty())
        return root
    }

    // ------------------------------------------------ الرفع: نسخة مشفرة لكل مصدر نسخ احتياطي مفعّل
    suspend fun run(reason: String): String {
        val pass = Vault.savedPass() ?: return "✗ اكتب كلمة سر النسخ الأول وادّيها حفظ"
        val targets = Sources.items(Sources.BACKUP).filter { it.enabled && it.key.isNotBlank() }
        if (targets.isEmpty()) return "✗ ضيف مصدر نسخ احتياطي واحد على الأقل من (التواصل وربط)"
        return try {
            val snap = snapshot()
            // نسخ تزايدي: لو البيانات ما اتغيرتش من آخر نسخة ناجحة في التشغيل التلقائي، ما نرفعش حاجة (يوفر نت وبطارية)
            val sig = java.security.MessageDigest.getInstance("SHA-256").digest(snap.apply { remove("at") }.toString().toByteArray()).joinToString("") { "%02x".format(it) }
            if (reason == "تلقائي" && sig == Repo.prefs.getString("cloud_sig", "")) {
                Repo.prefs.edit().putString("cloud_status", fmtDate(System.currentTimeMillis()) + " • مفيش تغيير من آخر نسخة، ما اترفعش حاجة").apply()
                return "✓ مفيش تغيير من آخر نسخة"
            }
            snap.put("at", System.currentTimeMillis())
            val enc = Vault.encrypt(snap.toString().toByteArray(Charsets.UTF_8), pass)
            val name = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".enc"
            val content = android.util.Base64.encodeToString(enc.toByteArray(Charsets.US_ASCII), android.util.Base64.NO_WRAP)
            val ok = ArrayList<String>()
            val bad = ArrayList<String>()
            for (s in targets) {
                val err = putTo(s, name, content, reason)
                Sources.mark(Sources.BACKUP, s.id, err == null)
                if (err == null) ok.add(s.name) else bad.add("${s.name}: $err")
            }
            if (ok.isNotEmpty()) Repo.prefs.edit().putLong(LAST_KEY, System.currentTimeMillis()).apply()
            Hub.log("cloud", "نسخة سحابية $name: نجح ${ok.size} من ${targets.size}" + if (bad.isNotEmpty()) " • فشل: ${bad.joinToString("؛ ")}" else "")
            if (ok.isNotEmpty() && bad.isEmpty()) Repo.prefs.edit().putString("cloud_sig", sig).apply()
            recordResult(ok.size, bad.size, name, bad)
            val bkMsg = when {
                ok.isEmpty() -> "✗ فشلت كل أماكن النسخ: " + bad.joinToString(" • ")
                bad.isEmpty() -> "✓ اتحفظت النسخة في ${ok.size} مكان: $name"
                else -> "⚠ اتحفظت في ${ok.size} من ${targets.size}. الفاشل: " + bad.joinToString(" • ")
            }
            bkMsg
        } catch (e: Exception) {
            Hub.log("cloud", "فشل النسخ السحابي: " + Hub.explain(e))
            recordResult(0, 1, "", listOf(Hub.explain(e)))
            "✗ " + Hub.explain(e)
        }
    }

    // ---- حالة النسخ والتنبيهات
    fun lastOk(): Long = Repo.prefs.getLong(LAST_KEY, 0L)
    fun lastStatus(): String = Repo.prefs.getString("cloud_status", "").orEmpty()
    fun gapHours(): Int = Repo.prefs.getInt("cloud_gap_h", 24)
    fun setGapHours(h: Int) { Repo.prefs.edit().putInt("cloud_gap_h", h).apply() }

    private fun recordResult(ok: Int, bad: Int, name: String, errs: List<String>) {
        val prevBad = Repo.prefs.getBoolean("cloud_was_bad", false)
        val st = if (ok == 0) "فشل كل الأماكن" else if (bad > 0) "نجح $ok وفشل $bad" else "نجح في $ok"
        Repo.prefs.edit().putString("cloud_status", fmtDate(System.currentTimeMillis()) + " • " + st + (if (name.isNotBlank()) " • $name" else ""))
            .putBoolean("cloud_was_bad", bad > 0).apply()
        if (bad > 0) alert("تنبيه: النسخ الاحتياطي فيه مشكلة", st + ": " + errs.joinToString("؛ ").take(160))
        else if (prevBad) alert("النسخ الاحتياطي رجع يشتغل", "نجحت النسخة في كل الأماكن")
    }

    private fun alert(title: String, body: String) {
        try {
            val c = Repo.appCtx
            if (android.os.Build.VERSION.SDK_INT >= 33 && c.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) return
            val pi = android.app.PendingIntent.getActivity(c, 0, android.content.Intent(c, MainActivity::class.java), android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
            val n = androidx.core.app.NotificationCompat.Builder(c, "filmko").setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle(title).setContentText(body).setStyle(androidx.core.app.NotificationCompat.BigTextStyle().bigText(body))
                .setContentIntent(pi).setAutoCancel(true).build()
            (c.getSystemService(android.content.Context.NOTIFICATION_SERVICE) as android.app.NotificationManager).notify(7002, n)
        } catch (_: Exception) {}
    }

    // نسخ من الجهاز (اختياري، مقفول افتراضيًا): الأساس هو النسخ السحابي إلى السحابي من GitHub Actions
    fun deviceAuto(): Boolean = Repo.prefs.getBoolean("cloud_dev_auto", false)
    fun setDeviceAuto(b: Boolean) { Repo.prefs.edit().putBoolean("cloud_dev_auto", b).apply() }

    fun due(): Boolean {
        if (!deviceAuto()) return false
        if (Vault.savedPass() == null) return false
        val gap = if (Repo.prefs.getBoolean("cloud_was_bad", false)) GAP_FAIL else gapHours() * 3600_000L
        return System.currentTimeMillis() - Repo.prefs.getLong("cloud_try", 0L) >= gap
    }

    /** من الخلفية (بعد دخول الإدارة): ينسخ لو الميعاد جه */
    suspend fun runIfDue() {
        if (!due() || busy) return
        // خفيف على الجهاز والنت: واي فاي (مش داتا الموبايل) وبطارية مش ضعيفة، وإلا نأجّل للدورة الجاية
        val c = Repo.appCtx
        val cm = c.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        if (cm.isActiveNetworkMetered) return
        val bm = c.getSystemService(android.content.Context.BATTERY_SERVICE) as android.os.BatteryManager
        val pct = bm.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val charging = (c.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))?.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        if (pct in 1..29 && !charging) return
        busy = true
        try {
            Repo.prefs.edit().putLong("cloud_try", System.currentTimeMillis()).apply()
            Sources.loadAll()
            if (Sources.items(Sources.BACKUP).none { it.enabled && it.key.isNotBlank() }) return
            msg.value = run("تلقائي")
        } finally { busy = false }
    }

    // ---- النسخ السحابي إلى السحابي (GitHub Actions): تثبيت الملفات ومراقبة الحالة
    private fun asset(n: String) = Repo.appCtx.assets.open(n).bufferedReader().use { it.readText() }

    private suspend fun putFile(s: Sources.Src, repo: String, path: String, text: String): Boolean {
        val api = "https://api.github.com/repos/$repo/contents/$path"
        val cur = Http.call("GET", api, authH(s))
        val sha = if (cur.code == 200) try { JSONObject(cur.body).optString("sha") } catch (_: Exception) { "" } else ""
        val b = JSONObject().put("message", "filmko backup setup").put("content", android.util.Base64.encodeToString(text.toByteArray(), android.util.Base64.NO_WRAP))
        if (sha.isNotBlank()) b.put("sha", sha)
        return Http.call("PUT", api, authH(s), b.toString()).code in 200..299
    }

    /** يرفع backup.js وpackage.json والـ workflow لمستودع النسخ (لازم توكن بصلاحية repo + workflow) */
    suspend fun installCloudJob(s: Sources.Src): String {
        val repo = resolveRepo(s) ?: return "✗ التوكن غلط"
        val g = Http.call("GET", "https://api.github.com/repos/$repo", authH(s))
        if (g.code == 404) {
            val body = JSONObject().put("name", repo.substringAfter('/')).put("private", true).put("auto_init", true).toString()
            if (Http.call("POST", "https://api.github.com/user/repos", authH(s), body).code !in 200..299) return "✗ تعذر إنشاء المستودع"
        } else if (g.code != 200) return "✗ المستودع مش متاح (${g.code})"
        val ok = putFile(s, repo, "backup.js", asset("bk_backup.js")) && putFile(s, repo, "package.json", asset("bk_package.json")) &&
            putFile(s, repo, ".github/workflows/backup.yml", asset("bk_backup.yml")) &&
            putFile(s, repo, "bk_rules.js", asset("bk_rules.js")) && putFile(s, repo, "firestore.rules", asset("firestore.rules")) &&
            putFile(s, repo, "sys_watch.js", asset("sys_watch.js")) && putFile(s, repo, ".github/workflows/sys_watch.yml", asset("sys_watch.yml"))
        return if (ok) "✓ اتثبتت الملفات في $repo. فاضل تضيف الأسرار (FIREBASE_SERVICE_ACCOUNT وBACKUP_PASSPHRASE) في Settings ← Secrets and variables ← Actions"
        else "✗ تعذر رفع الملفات (التوكن محتاج صلاحية repo و workflow)"
    }


    /** يثبّت الحارس السحابي (sys_watch) في مستودع النسخ: السكربت + الـ workflow + القواعد المعتمدة اللي بيقارن بيها */
    suspend fun installSysWatch(s: Sources.Src): String {
        val repo = resolveRepo(s) ?: return "✗ التوكن غلط"
        if (Http.call("GET", "https://api.github.com/repos/$repo", authH(s)).code != 200) return "✗ مستودع النسخ مش متاح، ثبّته من النسخ الاحتياطي الأول"
        val ok = putFile(s, repo, "package.json", asset("bk_package.json")) && putFile(s, repo, "firestore.rules", asset("firestore.rules")) &&
            putFile(s, repo, "sys_watch.js", asset("sys_watch.js")) && putFile(s, repo, ".github/workflows/sys_watch.yml", asset("sys_watch.yml"))
        return if (ok) "✓ اتثبّت الحارس السحابي في $repo" else "✗ تعذر رفع ملفات الحارس (التوكن محتاج صلاحية repo و workflow)"
    }

    /** يشغّل الحارس السحابي فورًا (من غير ما يستنى الجدولة) */
    suspend fun dispatchSysWatch(s: Sources.Src): Boolean {
        val repo = resolveRepo(s) ?: return false
        return Http.call("POST", "https://api.github.com/repos/$repo/actions/workflows/sys_watch.yml/dispatches", authH(s), JSONObject().put("ref", "main").toString()).code in 200..299
    }

    /** هل السر ده مضبوط على مستودع النسخ؟ (بيرجّع الاسم بس، مش القيمة) */
    suspend fun hasSecret(s: Sources.Src, name: String): Boolean {
        val repo = resolveRepo(s) ?: return false
        return Http.call("GET", "https://api.github.com/repos/$repo/actions/secrets/$name", authH(s)).code == 200
    }


    /** تحقق: هل التوكن شغال، ولأي حساب، وبأنهي صلاحيات */
    suspend fun verifyToken(token: String): String {
        val r = Http.call("GET", "https://api.github.com/user", mapOf("Authorization" to "Bearer ${token.trim()}", "Accept" to "application/vnd.github+json"))
        if (r.code == 401) return "✗ التوكن غلط أو منتهي"
        if (r.code != 200) return "✗ تعذر التحقق (${r.code})"
        val login = try { JSONObject(r.body).optString("login") } catch (_: Exception) { "" }
        val sc = r.scopes
        val warn = if (sc.isNotBlank() && !(sc.contains("repo") && sc.contains("workflow"))) "\n⚠ الصلاحيات المرصودة: $sc. لازم repo و workflow." else if (sc.isBlank()) "\n(توكن دقيق: تأكد إنه فيه Contents وWorkflows وAdministration read/write على المستودعات)" else ""
        return "✓ التوكن شغال للحساب $login$warn"
    }

    /** إنشاء وربط: يتحقق، يعمل المستودع الخاص لو مش موجود، يركّب ملفات النسخ السحابي، يضيفه كمكان حفظ، وينسخ فيه آخر نسخة من الأماكن التانية */
    suspend fun createAndLink(name: String, token: String, repoIn: String): String {
        val v = verifyToken(token)
        if (!v.startsWith("✓")) return v
        val login = VidLink.login(token.trim()) ?: return "✗ التوكن غلط"
        val repo = if (repoIn.indexOf('/') >= 1) repoIn else "$login/${repoIn.ifBlank { REPO }}"
        val existing = Sources.items(Sources.BACKUP).firstOrNull { it.key.trim() == token.trim() && it.extra["repo"].orEmpty() == repo }
        val src = existing ?: Sources.add(Sources.BACKUP, name.ifBlank { login }, token.trim(), mapOf("repo" to repo))
        val inst = installCloudJob(src)
        val sb = StringBuilder(v).append("\n").append(inst)
        // النسخة الأولى بتتعمل من السحابة (الـworkflow بيعمل نسخته من Firestore لوحده)، من غير نسخ من الجهاز
        return sb.toString()
    }

    /** ينسخ آخر نسخة (بكل أجزائها) من أي مكان تاني شغال لمكان جديد، من غير فك تشفير */
    private suspend fun replicateTo(dst: Sources.Src, dstRepo: String): String {
        for (s in Sources.items(Sources.BACKUP).filter { it.enabled && it.key.isNotBlank() && it.id != dst.id }) {
            val repo = resolveRepo(s) ?: continue
            val list = Http.call("GET", "https://api.github.com/repos/$repo/contents/backups", authH(s))
            if (list.code != 200) continue
            val arr = try { JSONArray(list.body) } catch (_: Exception) { continue }
            val names = (0 until arr.length()).map { arr.getJSONObject(it).optString("name") }.filter { it.endsWith(".enc") }
            val baseOf = { n: String -> n.replace(Regex("\\.p\\d{3}\\.enc$"), "").removeSuffix(".enc") }
            val latestBase = names.map(baseOf).maxOrNull() ?: continue
            val files = names.filter { baseOf(it) == latestBase }.sorted()
            var n = 0
            for (f in files) {
                val raw = Http.call("GET", "https://api.github.com/repos/$repo/contents/backups/$f", authH(s, raw = true))
                if (raw.code != 200) return "⚠ تعذر نسخ آخر نسخة من ${s.name}"
                if (!putTo2(dst, dstRepo, "backups/$f", raw.body)) return "⚠ تعذر نسخ آخر نسخة للمكان الجديد"
                n++
            }
            return "✓ اتنسخت آخر نسخة ($n ملف) من ${s.name} للمكان الجديد"
        }
        return "(مفيش نسخ قديمة تتنسخ لسه)"
    }

    private suspend fun putTo2(s: Sources.Src, repo: String, path: String, text: String): Boolean = putFile(s, repo, path, text)


    /** يضبط سر مستودع GitHub Actions: بيجيب المفتاح العام للمستودع ويقفل القيمة (sealed box) قبل ما تتبعت */
    suspend fun setRepoSecret(s: Sources.Src, repo: String, name: String, value: String): Boolean {
        val pk = Http.call("GET", "https://api.github.com/repos/$repo/actions/secrets/public-key", authH(s))
        if (pk.code != 200) return false
        val o = try { JSONObject(pk.body) } catch (_: Exception) { return false }
        val keyBytes = try { android.util.Base64.decode(o.optString("key"), android.util.Base64.DEFAULT) } catch (_: Exception) { return false }
        if (keyBytes.size != 32) return false
        val enc = android.util.Base64.encodeToString(SealedBox.seal(value.toByteArray(Charsets.UTF_8), keyBytes), android.util.Base64.NO_WRAP)
        val body = JSONObject().put("encrypted_value", enc).put("key_id", o.optString("key_id")).toString()
        return Http.call("PUT", "https://api.github.com/repos/$repo/actions/secrets/$name", authH(s), body).code in 200..299
    }

    /** يضبط FIREBASE_SERVICE_ACCOUNT وBACKUP_PASSPHRASE (من كلمة السر المحفوظة على الجهاز) في كل مكان مفعّل، ويشغّل نسخة تجريبية */
    suspend fun configureSecrets(serviceAccountJson: String, altJson: String = ""): String {
        try { val j = JSONObject(serviceAccountJson); if (j.optString("type") != "service_account" || j.optString("private_key").isBlank()) return "✗ ده مش ملف حساب خدمة صحيح" } catch (_: Exception) { return "✗ الـ JSON غلط" }
        if (altJson.isNotBlank()) try { val j = JSONObject(altJson); if (j.optString("type") != "service_account") return "✗ ملف القاعدة البديلة مش حساب خدمة صحيح" } catch (_: Exception) { return "✗ JSON القاعدة البديلة غلط" }
        val pass = Vault.savedPass() ?: return "✗ احفظ كلمة سر التشفير الأول"
        val dests = Sources.items(Sources.BACKUP).filter { it.enabled && it.key.isNotBlank() }
        if (dests.isEmpty()) return "✗ ضيف مكان حفظ الأول"
        val out = StringBuilder()
        for (d in dests) {
            val repo = resolveRepo(d) ?: run { out.append("✗ ${d.name}: التوكن غلط\n"); null } ?: continue
            val a = setRepoSecret(d, repo, "FIREBASE_SERVICE_ACCOUNT", serviceAccountJson)
            val b = setRepoSecret(d, repo, "BACKUP_PASSPHRASE", String(pass)) && (altJson.isBlank() || setRepoSecret(d, repo, "ALT_FIREBASE_SERVICE_ACCOUNT", altJson))
            val run = if (a && b) Http.call("POST", "https://api.github.com/repos/$repo/actions/workflows/backup.yml/dispatches", authH(d), JSONObject().put("ref", "main").put("inputs", JSONObject().put("force", "true")).toString()).code in 200..299 else false
            out.append(if (a && b) "✓ $repo: اتضبطت الأسرار" + (if (run) " واتشغّلت نسخة تجريبية" else " (تعذر تشغيل النسخة التجريبية، شغّلها من Actions)") else "✗ $repo: تعذر ضبط الأسرار (التوكن محتاج صلاحية repo)").append("\n")
        }
        return out.toString().trim()
    }

    /** معاينة قواعد Firestore اللي هتتنشر */
    fun rulesPreview(): String = asset("firestore.rules")

    /** حالة آخر نشر للقواعد والتحقق منها (من backups/rules-status.json) */
    suspend fun rulesStatus(): String {
        val d = Sources.items(Sources.BACKUP).firstOrNull { it.enabled && it.key.isNotBlank() } ?: return "✗ ضيف مكان حفظ الأول"
        val repo = resolveRepo(d) ?: return "✗ التوكن غلط"
        val r = Http.call("GET", "https://api.github.com/repos/$repo/contents/backups/rules-status.json", authH(d, raw = true))
        if (r.code != 200) return "⚠ لسه ما اتنشرتش (شغّل نشر القواعد، واستنى دقيقة)"
        return try {
            val o = JSONObject(r.body)
            if (o.optBoolean("ok")) "✓ القواعد منشورة وتم التحقق منها (مطابقة للملف) على مشروع ${o.optString("project")}"
            else "✗ فشل النشر أو التحقق: ${o.optString("err")}"
        } catch (_: Exception) { "✗ تعذر قراءة النتيجة" }
    }

    /** يرفع آخر نسخة من الملفات ويشغّل الـ workflow (اللي بينشر القواعد ثم يتحقق منها) */
    suspend fun publishRules(): String {
        val d = Sources.items(Sources.BACKUP).firstOrNull { it.enabled && it.key.isNotBlank() } ?: return "✗ ضيف مكان حفظ الأول"
        val repo = resolveRepo(d) ?: return "✗ التوكن غلط"
        val up = installCloudJob(d)
        if (!up.startsWith("✓")) return up
        val run = Http.call("POST", "https://api.github.com/repos/$repo/actions/workflows/backup.yml/dispatches", authH(d), JSONObject().put("ref", "main").put("inputs", JSONObject().put("force", "false")).toString())
        return if (run.code in 200..299) "تم رفع القواعد وتشغيل النشر على $repo. استنى دقيقة واضغط «تحقق من النشر»." else "✗ تعذر تشغيل الـ workflow (${run.code})"
    }

    data class CloudState(val where: String, val ok: Boolean?, val at: Long, val text: String)

    /** حالة النسخ السحابي من backups/status.json في كل مكان */
    suspend fun cloudStates(): List<CloudState> {
        val out = ArrayList<CloudState>()
        for (s in Sources.items(Sources.BACKUP).filter { it.enabled && it.key.isNotBlank() }) {
            val repo = resolveRepo(s) ?: continue
            val r = Http.call("GET", "https://api.github.com/repos/$repo/contents/backups/status.json", authH(s, raw = true))
            if (r.code != 200) { out.add(CloudState(repo, null, 0, "مفيش status.json: النسخ السحابي لسه ما اشتغلش")); continue }
            try {
                val o = JSONObject(r.body)
                val ok = o.optBoolean("ok", false)
                val up = o.optLong("lastUpload", 0L)
                out.add(CloudState(repo, ok, o.optLong("at", 0L),
                    (if (ok) "تمام" else "فشل: " + o.optString("err")) + " • آخر فحص " + fmtDate(o.optLong("at", 0L)) + (if (up > 0) " • آخر نسخة جديدة " + fmtDate(up) else "")))
            } catch (_: Exception) { out.add(CloudState(repo, null, 0, "status.json مش مفهوم")) }
        }
        return out
    }

    /** مراقبة خفيفة (طلب صغير كل 6 ساعات): تنبيه لو النسخ السحابي فشل أو سكت أكتر من 14 ساعة */
    suspend fun monitor() {
        if (BgAuth.pin(Repo.appCtx) == null) return   // مش جهاز الإدارة: مفيش فحص
        val now = System.currentTimeMillis()
        if (now - Repo.prefs.getLong("cloud_mon", 0L) < 6 * 3600_000L) return
        Repo.prefs.edit().putLong("cloud_mon", now).apply()
        try {
            Sources.loadAll()
            val st = cloudStates()
            val bad = st.filter { it.ok == false || (it.ok == true && now - it.at > 14 * 3600_000L) }
            if (bad.isNotEmpty()) alert("تنبيه: النسخ السحابي فيه مشكلة", bad.joinToString("\n") { it.where + ": " + it.text }.take(300))
        } catch (_: Exception) {}
    }

    private val EXTRA_PART = Regex("\\.p(?!001)\\d{3}\\.enc$")
    private val FIRST_PART = Regex("\\.p001\\.enc$")

    /** ينزّل نسخة، ولو متقسمة لأجزاء (NAME.p001.enc ...) بيجمّعها بالترتيب */
    private suspend fun download(src: Sources.Src, repo: String, name: String): Pair<Int, String> {
        val first = Http.call("GET", "https://api.github.com/repos/$repo/contents/backups/$name", authH(src, raw = true))
        if (first.code != 200 || !FIRST_PART.containsMatchIn(name)) return first.code to first.body
        val sb = StringBuilder(first.body)
        var i = 2
        while (i < 100000) {
            val n = name.replace(FIRST_PART, ".p" + i.toString().padStart(3, '0') + ".enc")
            val r = Http.call("GET", "https://api.github.com/repos/$repo/contents/backups/$n", authH(src, raw = true))
            if (r.code == 404) break
            if (r.code != 200) return r.code to ""
            sb.append(r.body); i++
        }
        return 200 to sb.toString()
    }

    data class BItem(val src: Sources.Src, val repo: String, val name: String)

    /** كل النسخ المتاحة في كل المصادر (الأحدث أولًا) */
    suspend fun listBackups(): List<BItem> {
        val out = ArrayList<BItem>()
        for (s in Sources.items(Sources.BACKUP).filter { it.enabled && it.key.isNotBlank() }) {
            val repo = resolveRepo(s) ?: continue
            val list = Http.call("GET", "https://api.github.com/repos/$repo/contents/backups", authH(s))
            if (list.code != 200) continue
            val arr = try { JSONArray(list.body) } catch (e: Exception) { continue }
            for (i in 0 until arr.length()) {
                val n = arr.getJSONObject(i).optString("name")
                if (n.endsWith(".enc") && !EXTRA_PART.containsMatchIn(n)) out.add(BItem(s, repo, n))
            }
        }
        return out.sortedByDescending { it.name }
    }

    /** يستعيد نسخة معيّنة بالاسم. أي نسخة تالفة أو كلمة سر غلط: رسالة واضحة ومفيش كتابة فوق البيانات */
    suspend fun restoreItem(it: BItem, pass: CharArray): String {
        val raw = download(it.src, it.repo, it.name).let { p -> object { val code = p.first; val body = p.second } }
        if (raw.code != 200) return "✗ تعذر تنزيل النسخة (${raw.code})"
        val root = try { JSONObject(String(Vault.decrypt(raw.body, pass), Charsets.UTF_8)) } catch (e: Exception) { return "✗ كلمة السر غلط أو النسخة تالفة" }
        return try {
            applySnapshot(root)
            Hub.log("cloud", "استعادة نسخة: ${it.name}")
            "✓ اتستعادت نسخة ${it.name}. اقفل التطبيق وافتحه تاني"
        } catch (e: Exception) { "✗ " + Hub.explain(e) }
    }

    // يرفع الملف لمصدر واحد. بيرجّع null لو نجح، أو سبب الفشل
    private suspend fun putTo(s: Sources.Src, name: String, content: String, reason: String): String? {
        val h = mapOf("Authorization" to "Bearer ${s.key.trim()}", "Accept" to "application/vnd.github+json")
        var repo = s.extra["repo"].orEmpty()
        if (repo.indexOf('/') < 1) {
            val login = VidLink.login(s.key.trim()) ?: return "التوكن غلط أو منتهي"
            repo = "$login/$REPO"
        }
        val g = Http.call("GET", "https://api.github.com/repos/$repo", h)
        if (g.code == -1) return "مفيش اتصال"
        if (g.code == 404) {
            val body = JSONObject().put("name", repo.substringAfter('/')).put("private", true).put("auto_init", true).toString()
            if (Http.call("POST", "https://api.github.com/user/repos", h, body).code !in 200..299) return "تعذر إنشاء المستودع"
        } else if (g.code != 200) return "المستودع مش متاح (${g.code})"
        val body = JSONObject().put("message", "backup $name ($reason)").put("content", content).toString()
        val r = Http.call("PUT", "https://api.github.com/repos/$repo/contents/backups/$name", h, body)
        return if (r.code in 200..299) null else "GitHub رفض (${r.code})"
    }

    // تلقائي: مرة كل 24 ساعة، أو مرة كل ساعة لو فيه فشل
    fun autoIfDue(failed: Boolean) {
        if (!deviceAuto()) return   // النسخ بيتم في السحابة (GitHub Action) مش على الجهاز
        if (busy) return
        val gap = if (failed) GAP_FAIL else GAP_DAY
        if (System.currentTimeMillis() - Repo.prefs.getLong(LAST_KEY, 0L) < gap) return
        if (Vault.savedPass() == null || Sources.items(Sources.BACKUP).none { it.enabled && it.key.isNotBlank() }) return
        busy = true
        scope.launch {
            try { msg.value = run(if (failed) "بعد فشل" else "يومي") } finally { busy = false }
        }
    }

    fun manual() {
        if (busy) return
        busy = true
        scope.launch {
            try { msg.value = "جاري الرفع..."; msg.value = run("يدوي") } finally { busy = false }
        }
    }

    // ------------------------------------------------ الاستعادة
    fun authH(s: Sources.Src, raw: Boolean = false): Map<String, String> = mapOf(
        "Authorization" to "Bearer ${s.key.trim()}",
        "Accept" to if (raw) "application/vnd.github.raw" else "application/vnd.github+json"
    )

    // المستودع بتاع المصدر: لو متكتب بيستخدمه، لو لأ بيجيبه من التوكن
    suspend fun resolveRepo(s: Sources.Src): String? {
        val r = s.extra["repo"].orEmpty()
        if (r.indexOf('/') >= 1) return r
        val login = VidLink.login(s.key.trim()) ?: return null
        return "$login/$REPO"
    }

    // يقرأ آخر نسخة من كل مصدر نسخ احتياطي، ويستعيد الأحدث بينهم (لو مصدر وقع، الباقي بيكمّل)
    suspend fun restoreLatest(pass: CharArray): String {
        val targets = Sources.items(Sources.BACKUP).filter { it.enabled && it.key.isNotBlank() }
        if (targets.isEmpty()) return "✗ ضيف مصدر نسخ احتياطي الأول من (التواصل وربط)"

        var best: Pair<Sources.Src, String>? = null
        val repos = HashMap<String, String>()
        for (s in targets) {
            val repo = resolveRepo(s) ?: continue
            repos[s.id] = repo
            val list = Http.call("GET", "https://api.github.com/repos/$repo/contents/backups", authH(s))
            if (list.code != 200) continue
            val arr = try { JSONArray(list.body) } catch (e: Exception) { continue }
            var latest = ""
            for (i in 0 until arr.length()) {
                val n = arr.getJSONObject(i).optString("name")
                if (n.endsWith(".enc") && !EXTRA_PART.containsMatchIn(n) && n > latest) latest = n
            }
            val cur = best
            if (latest.isNotEmpty() && (cur == null || latest > cur.second)) best = s to latest
        }
        val found = best ?: return "✗ مفيش نسخ في أي مصدر، أو التوكنات غلط"
        val (src, latest) = found
        val repo = repos[src.id] ?: return "✗ تعذر الوصول للمستودع"
        val raw = download(src, repo, latest).let { p -> object { val code = p.first; val body = p.second } }
        if (raw.code != 200) return "✗ تعذر تنزيل النسخة (${raw.code})"
        val root = try {
            JSONObject(String(Vault.decrypt(raw.body, pass), Charsets.UTF_8))
        } catch (e: Exception) {
            return "✗ كلمة السر غلط أو النسخة تالفة"
        }
        return try {
            applySnapshot(root)
            Hub.log("cloud", "استعادة نسخة: $latest")
            "✓ اتستعادت نسخة $latest. اقفل التطبيق وافتحه تاني عشان كل حاجة تتحمل"
        } catch (e: Exception) {
            Hub.log("cloud", "فشل الاستعادة: " + Hub.explain(e))
            "✗ " + Hub.explain(e)
        }
    }

    fun manualRestore(pass: String) {
        if (busy) return
        busy = true
        scope.launch {
            try { msg.value = "جاري الاستعادة..."; msg.value = restoreLatest(pass.toCharArray()) } finally { busy = false }
        }
    }

    private suspend fun applySnapshot(root: JSONObject) {
        val db = Repo.db
        val titles = root.optJSONArray("titles") ?: JSONArray()
        for (i in 0 until titles.length()) {
            val t = titles.getJSONObject(i)
            val id = t.getString("id")
            @Suppress("UNCHECKED_CAST")
            val data = fromJ(t.get("data")) as? Map<String, Any?> ?: continue
            db.collection("titles").document(id).set(data).await()
            val eps = t.optJSONArray("episodes") ?: JSONArray()
            for (k in 0 until eps.length()) {
                val e = eps.getJSONObject(k)
                @Suppress("UNCHECKED_CAST")
                val ed = fromJ(e.get("data")) as? Map<String, Any?> ?: continue
                db.collection("titles").document(id).collection("episodes").document(e.getString("id")).set(ed).await()
            }
        }
        for (c in COLLECTIONS) {
            val arr = root.optJSONArray(c) ?: continue
            for (i in 0 until arr.length()) {
                val d = arr.getJSONObject(i)
                @Suppress("UNCHECKED_CAST")
                val data = fromJ(d.get("data")) as? Map<String, Any?> ?: continue
                db.collection(c).document(d.getString("id")).set(data).await()
            }
        }
        root.optString("pilot").takeIf { it.isNotBlank() }?.let {
            Repo.prefs.edit().putString("pilot_jobs", it).apply()
        }
        Integ.loadAll()
    }
}
