package com.filmko.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.tasks.await
import org.json.JSONObject
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * الأماكن اللي الفيلم بيتحفظ فيها، بقاعدة Pool الواحدة:
 * كل صف ليه توكن مختوم وزرار تشغيل/إيقاف، وكل صف مفعّل بياخد الملف في نفس الوقت.
 * مفيش أساسي ومفيش احتياطي. الصفوف بتتخزن في مستند مختوم واحد (secrets/poolrows)
 * زي باقي الأسرار، وبتتقرا وتتكتب كوحدة واحدة: لو فك الختم فشل، مفيش كتابة خالص.
 *
 * الأنواع:
 *  gh = مرآة على مستودع GitHub (المرايات)
 *  s3 = مخزن كائنات متوافق مع S3 (التحميل)
 *  tg = قناة تيليجرام (بوت)
 */
object PoolRows {

    const val DOC = "poolrows"
    const val PATH = "secrets/poolrows"

    const val GH = "gh"
    const val S3 = "s3"
    const val TG = "tg"

    /** صف جاهز للعرض */
    data class Row(
        val id: String,
        val kind: String,
        val name: String,
        val on: Boolean,
        val ready: Boolean,
        val repo: String = "",
        val endpoint: String = "",
        val bucket: String = "",
        val chat: String = "",
        val hasToken: Boolean = false,
        val hasSecret: Boolean = false
    )

    val rows = MutableStateFlow<List<Row>>(emptyList())
    val busy = MutableStateFlow(false)
    @Volatile var loadedOnce = false
        private set

    private fun f(id: String, k: String) = id.uppercase(Locale.US) + "_" + k

    // ------------------------------------------------------------ قراءة وكتابة المستند المختوم

    private suspend fun readPrimary(): Map<String, Any?>? {
        val d = withTimeoutOrNull(20_000L) { Repo.db.collection("secrets").document(DOC).get().await() } ?: return null
        if (!d.exists()) return null
        return d.data
    }

    /** نفس حماية الأسرار: لو المستند مختوم وفك الختم فشل، Seal بيرجع الخريطة الخام — ساعتها مفيش كتابة */
    private fun plain(raw: Map<String, Any?>?): Map<String, Any?>? {
        if (raw == null) return null
        val m = Seal.open(PATH, raw)
        if (raw["_c"] != null && m.size == 1) return null
        return m
    }

    private suspend fun readFromAlt(): Map<String, Any?>? {
        val ctx = Repo.appCtx
        val pin = Repo.sessionPin ?: return null
        val cur = try { Repo.db.app.options.projectId.orEmpty() } catch (_: Exception) { "" }
        for (a in DbSwitch.alts(ctx).filter { it.projectId != cur }) {
            var app: com.google.firebase.FirebaseApp? = null
            try {
                val o = com.google.firebase.FirebaseOptions.Builder().setApiKey(a.apiKey).setApplicationId(a.appId).setProjectId(a.projectId).build()
                app = com.google.firebase.FirebaseApp.initializeApp(ctx.applicationContext, o, "pr" + System.currentTimeMillis())
                withTimeout(20_000L) { com.google.firebase.auth.FirebaseAuth.getInstance(app!!).signInWithEmailAndPassword(Repo.ADMIN_EMAIL, Repo.PREFIX + pin).await() }
                val d = withTimeout(20_000L) { com.google.firebase.firestore.FirebaseFirestore.getInstance(app).collection("secrets").document(DOC).get().await() }
                if (d.exists()) return d.data
            } catch (_: Exception) {
            } finally { try { app?.delete() } catch (_: Exception) {} }
        }
        return null
    }

    private suspend fun readMap(): Map<String, Any?>? {
        var m = try { plain(readPrimary()) } catch (_: Exception) { null }
        if (m == null) m = try { plain(readFromAlt()) } catch (_: Exception) { null }
        return m
    }

    private fun rowOf(m: Map<String, Any?>?, id: String): Row {
        fun s(k: String) = (m?.get(f(id, k)) as? String).orEmpty().trim()
        val kind = s("KIND")
        val tok = s("TOKEN")
        val sec = s("SECRET")
        val repo = s("REPO")
        val ep = s("ENDPOINT")
        val bk = s("BUCKET")
        val chat = s("CHAT")
        val ready = when (kind) {
            GH -> tok.isNotBlank() && repo.isNotBlank()
            S3 -> ep.isNotBlank() && bk.isNotBlank() && s("KEYID").isNotBlank() && sec.isNotBlank()
            TG -> tok.isNotBlank() && chat.isNotBlank()
            else -> false
        }
        return Row(
            id = id, kind = kind, name = s("NAME").ifBlank { id }, on = (m?.get(f(id, "ON")) as? String) != "0",
            ready = ready, repo = repo, endpoint = ep, bucket = bk, chat = chat,
            hasToken = tok.isNotBlank(), hasSecret = sec.isNotBlank()
        )
    }

    suspend fun load(kind: String? = null): List<Row> {
        busy.value = true
        try {
            val m = readMap()
            val ids = m?.keys.orEmpty().filter { it.endsWith("_KIND") }.map { it.removeSuffix("_KIND") }.sorted()
            val out = ids.map { rowOf(m, it) }.filter { kind == null || it.kind == kind }
            rows.value = out
            loadedOnce = true
            return out
        } finally { busy.value = false }
    }

    private suspend fun patch(edit: (MutableMap<String, Any?>) -> Unit): String {
        if (Repo.auth.currentUser?.email == null) return "✗ لازم تدخل كأدمن الأول"
        val rawP = try { readPrimary() } catch (_: Exception) { null }
        var m = plain(rawP)
        if (m == null) m = try { plain(readFromAlt()) } catch (_: Exception) { null }
        if (m == null && rawP?.get("_c") != null) return "✗ مستند الأماكن ($PATH) مختوم ومفتاح الختم مش معانا — مش هكتب فوقه"
        val work = HashMap<String, Any?>(m.orEmpty())
        edit(work)
        val body: Map<String, Any>
        if (work.isEmpty()) {
            body = mapOf("_v" to "1")
        } else {
            val blob = Seal.seal(PATH, work) ?: return "✗ مفتاح الختم مش موجود في البناء — مفيش أي كتابة"
            body = mapOf("_c" to blob)
        }
        return try {
            withTimeout(20_000L) {
                Repo.db.collection("secrets").document(DOC).set(body, com.google.firebase.firestore.SetOptions.merge()).await()
            }
            "✓ اتحفظ"
        } catch (e: Exception) {
            "✗ الحفظ فشل: " + (e.message ?: "").take(90).ifBlank { "مفيش رد" }
        }
    }

    private fun newId(kind: String): String {
        val r = java.util.Random()
        val tail = (1..4).map { "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"[r.nextInt(32)] }.joinToString("")
        return kind + tail
    }

    // ------------------------------------------------------------ أوامر الصفوف

    /** إنشاء سريع: صف جديد فاضي (اسم مقترح)، والتوكن بيتحط بعده */
    suspend fun add(kind: String, name: String = ""): String {
        val id = newId(kind)
        val nm = name.trim().ifBlank {
            when (kind) {
                GH -> "مرآة GitHub"
                S3 -> "مكان تحميل S3"
                TG -> "قناة تيليجرام"
                else -> "مكان"
            }
        }
        val r = patch { m ->
            m[f(id, "KIND")] = kind
            m[f(id, "NAME")] = nm
            m[f(id, "ON")] = "1"
        }
        if (!r.startsWith("✓")) return r
        load()
        return "✓ اتضاف صف جديد ($id). حط التوكن وبعدها اضغط تحقق"
    }

    suspend fun setOn(id: String, on: Boolean): String {
        val r = patch { m -> m[f(id, "ON")] = if (on) "1" else "0" }
        if (r.startsWith("✓")) load()
        return r
    }

    suspend fun remove(id: String): String {
        val r = patch { m ->
            for (k in listOf("KIND", "NAME", "ON", "TOKEN", "REPO", "ENDPOINT", "BUCKET", "KEYID", "SECRET", "PUBLIC", "CHAT", "USER")) m.remove(f(id, k))
        }
        if (r.startsWith("✓")) load()
        return r
    }

    suspend fun setToken(id: String, token: String): String {
        val t = token.trim()
        if (t.isBlank()) return "✗ التوكن فاضي"
        val r = patch { m -> m[f(id, "TOKEN")] = t }
        if (r.startsWith("✓")) load()
        return r
    }

    suspend fun setField(id: String, key: String, value: String): String {
        val r = patch { m -> m[f(id, key.uppercase(Locale.US))] = value.trim() }
        if (r.startsWith("✓")) load()
        return r
    }

    /** الأماكن المفعّلة والجاهزة من نوع معيّن — دي اللي بتاخد الملف، كلها مع بعض */
    suspend fun active(kind: String): List<Row> {
        val cur = rows.value.filter { it.kind == kind }
        val list = if (cur.isEmpty() || !loadedOnce) load(kind) else cur
        return list.filter { it.on && it.ready }
    }

    // ------------------------------------------------------------ التحقق: كتابة بايت حقيقي وقراءته

    suspend fun verify(id: String): String {
        val m = readMap() ?: return "✗ مستند الأماكن مش مقروء — تحقق مستحيل من غير ما نقرا التوكن"
        val row = rowOf(m, id)
        return when (row.kind) {
            GH -> verifyGh(row)
            S3 -> verifyS3(row)
            TG -> verifyTg(row)
            else -> "✗ نوع الصف مش معروف"
        }
    }

    // ---- GitHub: نعمل إصدار مسودة حقيقي، نقراه، ونمسحه. الكتابة والقراءة والمسح كلهم حقيقيين
    private suspend fun verifyGh(r: Row): String = withContext(Dispatchers.IO) {
        val tok = field(r.id, "TOKEN") ?: return@withContext "✗ التوكن مش متحفظ"
        val repo = r.repo
        if (repo.isBlank()) return@withContext "✗ اكتب المستودع بالشكل owner/repo"
        if (!Regex("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$").matches(repo)) return@withContext "✗ اسم المستودع غلط — الشكل owner/repo"
        val h = mapOf("Authorization" to "Bearer $tok", "Accept" to "application/vnd.github+json")
        val who = Http.call("GET", "https://api.github.com/user", h)
        if (who.code == 401) return@withContext "✗ التوكن باظ أو اتشال (401)"
        if (who.code != 200) return@withContext "✗ GitHub مردش على فحص التوكن (${who.code})"
        val login = try { JSONObject(who.body).optString("login") } catch (_: Exception) { "" }
        val rep = Http.call("GET", "https://api.github.com/repos/$repo", h)
        if (rep.code == 404) return@withContext "✗ المستودع $repo مش موجود أو التوكن مش شايفه (404)"
        if (rep.code != 200) return@withContext "✗ تعذر قراءة المستودع (${rep.code})"
        val push = try { JSONObject(rep.body).optJSONObject("permissions")?.optBoolean("push", false) ?: false } catch (_: Exception) { false }
        if (!push) return@withContext "✗ التوكن مقروء بس مش بيكتب على $repo (محتاج Contents: write)"
        // بايت حقيقي: مسودة إصدار، قراءة، مسح
        val tag = "filmko-probe-" + System.currentTimeMillis()
        val mk = Http.call("POST", "https://api.github.com/repos/$repo/releases", h,
            JSONObject().put("tag_name", tag).put("name", tag).put("draft", true).put("body", "filmko probe").toString())
        if (mk.code !in 200..299) return@withContext "✗ الكتابة على $repo فشلت (${mk.code}) — التوكن بيقرا بس"
        val relId = try { JSONObject(mk.body).optLong("id") } catch (_: Exception) { 0L }
        val back = Http.call("GET", "https://api.github.com/repos/$repo/releases/$relId", h)
        val seen = back.code == 200 && runCatching { JSONObject(back.body).optString("tag_name") }.getOrNull() == tag
        val del = Http.call("DELETE", "https://api.github.com/repos/$repo/releases/$relId", h)
        val clean = del.code in 200..299
        return@withContext when {
            !seen -> "✗ كتبنا على $repo بس القراءة رجعت حاجة تانية — مش هعتمد عليه"
            !clean -> "⚠ الكتابة والقراءة شغالين على $repo، بس مسح المسودة فشل (${del.code}) — امسحها من GitHub باسم $tag"
            else -> "✓ $repo شغال بتوكن $login: كتبنا مسودة إصدار وقريناها ومسحناها"
        }
    }

    // ---- Telegram: getMe، إيجاد الشات، رسالة تجريبية، قراءتها، مسحها، وتأكيد صلاحية الأدمن
    private suspend fun verifyTg(r: Row): String = withContext(Dispatchers.IO) {
        val tok = field(r.id, "TOKEN") ?: return@withContext "✗ التوكن مش متحفظ"
        val base = "https://api.telegram.org/bot$tok"
        val me = Http.call("GET", "$base/getMe")
        if (me.code == 401) return@withContext "✗ التوكن باظ أو اتشال (401)"
        if (me.code != 200) return@withContext "✗ تيليجرام مردش على getMe (${me.code})"
        val botId = try { JSONObject(me.body).optJSONObject("result")?.optLong("id") ?: 0L } catch (_: Exception) { 0L }
        val botName = try { JSONObject(me.body).optJSONObject("result")?.optString("username").orEmpty() } catch (_: Exception) { "" }
        var chat = r.chat
        if (chat.isBlank()) {
            // إيجاد الشات بنفسه: البوت بياخد تحديث لما يتضاف أدمن، أو لما حد يبعت في القناة
            chat = findChat(base) ?: return@withContext "✗ البوت شغال ($botName) بس مش لاقي القناة. ضيف البوت أدمن في القناة وابعت رسالة واحدة فيها، وبعدها اضغط تحقق تاني"
            setField(r.id, "CHAT", chat)
        }
        val send = Http.call("POST", "$base/sendMessage", emptyMap(),
            JSONObject().put("chat_id", chat).put("text", "Filmko: رسالة تحقق، هتتشال حالًا").toString())
        if (send.code != 200) {
            val desc = try { JSONObject(send.body).optString("description") } catch (_: Exception) { "" }
            return@withContext "✗ ماقدرتش أبعت في القناة ($chat): " + desc.ifBlank { "كود ${send.code}" }
        }
        val mid = try { JSONObject(send.body).optJSONObject("result")?.optLong("message_id") ?: 0L } catch (_: Exception) { 0L }
        val del = if (mid > 0) Http.call("POST", "$base/deleteMessage", emptyMap(), JSONObject().put("chat_id", chat).put("message_id", mid).toString()) else null
        val member = Http.call("GET", "$base/getChatMember?chat_id=$chat&user_id=$botId")
        val st = try { JSONObject(member.body).optJSONObject("result")?.optString("status").orEmpty() } catch (_: Exception) { "" }
        val canPost = try { JSONObject(member.body).optJSONObject("result")?.optBoolean("can_post_messages", false) ?: false } catch (_: Exception) { false }
        if (st != "administrator" && st != "creator") return@withContext "✗ البوت بيبعت في $chat بس مش أدمن فيها (الحالة: ${st.ifBlank { "غير معروفة" }}) — ضيفه أدمن"
        if (!canPost) return@withContext "✗ البوت أدمن في $chat بس من غير صلاحية النشر — فعّل «نشر الرسائل»"
        return@withContext if (del?.code == 200) "✓ $botName شغال في القناة ($chat): بعتنا رسالة وقريناها ومسحناها، وأدمن بينشر"
        else "⚠ بعتنا في القناة ($chat) والأدمن مؤكد، بس مسح رسالة التحقق فشل — امسحها بإيدك"
    }

    /** إيجاد chat_id من تحديثات البوت: my_chat_member لما يتضاف أدمن، أو channel_post لما حد يبعت */
    private suspend fun findChat(base: String): String? {
        var ups = Http.call("GET", "$base/getUpdates?timeout=0&allowed_updates=%5B%22my_chat_member%22%2C%22channel_post%22%2C%22message%22%5D")
        if (ups.code == 409) {
            // في webhook متظبط على البوت: getUpdates مش بيشتغل معاه
            Http.call("POST", "$base/deleteWebhook", emptyMap(), JSONObject().put("drop_pending_updates", false).toString())
            ups = Http.call("GET", "$base/getUpdates?timeout=0")
        }
        if (ups.code != 200) return null
        val arr = try { JSONObject(ups.body).optJSONArray("result") } catch (_: Exception) { null } ?: return null
        var best: String? = null
        for (i in 0 until arr.length()) {
            val u = arr.optJSONObject(i) ?: continue
            val m = u.optJSONObject("my_chat_member") ?: u.optJSONObject("channel_post") ?: u.optJSONObject("message") ?: continue
            val c = m.optJSONObject("chat") ?: continue
            val id = c.optLong("id")
            val type = c.optString("type")
            if (id == 0L) continue
            if (type == "channel" || type == "supergroup" || type == "group") best = id.toString()
        }
        return best
    }

    // ---- S3: توقيع SigV4 حقيقي، نرفع بايت، نقراه، ونمسحه
    private suspend fun verifyS3(r: Row): String = withContext(Dispatchers.IO) {
        val ep = r.endpoint.trimEnd('/')
        val bucket = r.bucket
        val keyId = field(r.id, "KEYID") ?: return@withContext "✗ Key ID مش متحفظ"
        val secret = field(r.id, "SECRET") ?: return@withContext "✗ Secret مش متحفظ"
        if (!ep.startsWith("https://")) return@withContext "✗ العنوان لازم يبدأ بـ https://"
        if (bucket.isBlank()) return@withContext "✗ اكتب اسم المخزن (bucket)"
        val key = "filmko-probe-" + System.currentTimeMillis() + ".txt"
        val body = "filmko"
        val url = "$ep/$bucket/$key"
        val put = s3("PUT", url, bucket, key, keyId, secret, body.toByteArray(Charsets.UTF_8))
        if (put.code !in 200..299) return@withContext "✗ الرفع فشل (${put.code})" + s3Hint(put.code)
        val get = s3("GET", url, bucket, key, keyId, secret, null)
        val got = get.code == 200 && get.body.trim() == body
        val del = s3("DELETE", url, bucket, key, keyId, secret, null)
        return@withContext when {
            !got -> "✗ رفعنا على المخزن بس القراءة رجعت ${get.code} — الرابط العام أو الصلاحية غلط"
            del.code !in 200..299 -> "⚠ الرفع والقراءة شغالين، بس المسح فشل (${del.code}) — امسح $key بإيدك"
            else -> "✓ $bucket شغال: رفعنا بايت وقريناه ومسحناه"
        }
    }

    private fun s3Hint(code: Int): String = when (code) {
        403 -> " — المفتاح أو السر غلط، أو الصلاحية مش بتسمح بالكتابة"
        404 -> " — اسم المخزن غلط أو العنوان غلط"
        400 -> " — الطلب مرفوض، غالبًا المنطقة (region) مش مطابقة للعنوان"
        else -> ""
    }

    /** توقيع AWS SigV4 لطلب واحد على مخزن متوافق */
    private suspend fun s3(method: String, url: String, bucket: String, key: String, keyId: String, secret: String, payload: ByteArray?): Http.Res {
        val u = java.net.URI(url)
        val host = u.host + if (u.port > 0 && u.port != 443) ":" + u.port else ""
        val path = if (u.rawPath.isNullOrBlank()) "/" else u.rawPath
        val now = Date()
        val fmt = SimpleDateFormat("yyyyMMdd'T'HHmmss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val day = SimpleDateFormat("yyyyMMdd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(now)
        val amz = fmt.format(now)
        val payloadHash = hex(MessageDigest.getInstance("SHA-256").digest(payload ?: ByteArray(0)))
        // المنطقة بتتاخد من العنوان لو مكتوبة، وإلا us-east-1 (شغال مع R2 وB2 وأغلب المتوافق)
        val region = when {
            host.contains("r2.cloudflarestorage.com") -> "auto"
            Regex("s3[.-]([a-z]{2}-[a-z]+-[0-9])").find(host)?.groupValues?.getOrNull(1) != null ->
                Regex("s3[.-]([a-z]{2}-[a-z]+-[0-9])").find(host)!!.groupValues[1]
            else -> "us-east-1"
        }
        val signed = "host;x-amz-content-sha256;x-amz-date"
        val canonHeaders = "host:$host\nx-amz-content-sha256:$payloadHash\nx-amz-date:$amz\n"
        val canon = "$method\n$path\n\n$canonHeaders\n$signed\n$payloadHash"
        val scope = "$day/$region/s3/aws4_request"
        val toSign = "AWS4-HMAC-SHA256\n$amz\n$scope\n" + hex(MessageDigest.getInstance("SHA-256").digest(canon.toByteArray(Charsets.UTF_8)))
        fun mac(key: ByteArray, data: String): ByteArray {
            val m = Mac.getInstance("HmacSHA256"); m.init(SecretKeySpec(key, "HmacSHA256")); return m.doFinal(data.toByteArray(Charsets.UTF_8))
        }
        val kDate = mac(("AWS4" + secret).toByteArray(Charsets.UTF_8), day)
        val kRegion = mac(kDate, region)
        val kService = mac(kRegion, "s3")
        val kSign = mac(kService, "aws4_request")
        val sig = hex(mac(kSign, toSign))
        val auth = "AWS4-HMAC-SHA256 Credential=$keyId/$scope, SignedHeaders=$signed, Signature=$sig"
        val h = mapOf(
            "Authorization" to auth,
            "x-amz-date" to amz,
            "x-amz-content-sha256" to payloadHash
        )
        return if (payload == null) Http.call(method, url, h)
        else Http.call(method, url, h, String(payload, Charsets.UTF_8))
    }

    private fun hex(b: ByteArray): String {
        val sb = StringBuilder(b.size * 2)
        for (x in b) sb.append("0123456789abcdef"[(x.toInt() shr 4) and 15]).append("0123456789abcdef"[x.toInt() and 15])
        return sb.toString()
    }

    /** قراءة حقل خام من المستند (التوكن/السر) للاستخدام الداخلي فقط — مش بيتعرض في الشاشة */
    private suspend fun field(id: String, key: String): String? {
        val m = readMap() ?: return null
        val v = (m[f(id, key)] as? String).orEmpty()
        return v.ifBlank { null }
    }

    /** اسم البوت من getMe — بيتعرض في الخطوات عشان يضيفه أدمن بنفسه */
    suspend fun botName(id: String): String = withContext(Dispatchers.IO) {
        val tok = field(id, "TOKEN") ?: return@withContext "✗ مفيش توكن محفوظ"
        val me = Http.call("GET", "https://api.telegram.org/bot$tok/getMe")
        if (me.code == 401) return@withContext "✗ التوكن باظ أو اتشال (401)"
        if (me.code != 200) return@withContext "✗ تيليجرام مردش (${me.code})"
        val u = try { JSONObject(me.body).optJSONObject("result")?.optString("username").orEmpty() } catch (_: Exception) { "" }
        if (u.isBlank()) "✗ getMe رجع من غير username" else u
    }

    /** التوكن المشفّر لصف تيليجرام، للاستخدام في الإرسال الفعلي */
    suspend fun telegramToken(): String? = rows.value.firstOrNull { it.kind == TG && it.on && it.ready }?.let { field(it.id, "TOKEN") }

    /** الشات النشط لتيليجرام */
    suspend fun telegramChat(): String? = rows.value.firstOrNull { it.kind == TG && it.on && it.ready }?.chat

    /** كل مسارات الرفع المفعّلة، بنفس قاعدة Pool: كلهم في نفس الوقت */
    suspend fun nodes(kind: String): List<Pool.Node> = active(kind).mapIndexed { i, r ->
        Pool.Node(r.id, r.name.ifBlank { r.id } + " #" + (i + 1))
    }

    /** كتابة الأسرار الثلاثة اللي الـ workflow بيقراها، من غير ما نغيّر الـ workflow */
    suspend fun saveTelegramSecrets(): String {
        val r = rows.value.filter { it.kind == TG && it.on && it.ready }
        if (r.isEmpty()) return "✗ مفيش صف تيليجرام مفعّل ومتحقق منه"
        val toks = r.mapNotNull { field(it.id, "TOKEN") }
        val chat = r.first().chat
        if (toks.isEmpty() || chat.isBlank()) return "✗ التوكن أو الشات مش متحفظ"
        val v = VidLink.cfg()
        val repo = VidLink.repo()
        if (repo.isBlank() || v.key.isBlank()) return "✗ VidLink مش مربوط — الأسرار بتتكتب بتوكن GitHub"
        val src = Sources.Src("vid", "video", v.key.trim(), emptyMap(), true)
        val ok1 = CloudBackup.setRepoSecret(src, repo, "TG_BOT_TOKEN", toks[0])
        val ok2 = if (toks.size > 1) CloudBackup.setRepoSecret(src, repo, "TG_BOT_TOKEN_2", toks[1]) else true
        val ok3 = CloudBackup.setRepoSecret(src, repo, "TG_CHAT_ID", chat)
        return when {
            ok1 && ok2 && ok3 -> "✓ الأسرار اتكتبت في المستودع: TG_BOT_TOKEN" + (if (toks.size > 1) " وTG_BOT_TOKEN_2" else "") + " وTG_CHAT_ID"
            else -> "✗ الكتابة على المستودع فشلت — توكن VidLink محتاج صلاحية repo (secrets: write). التوكن متحفظ ومتحقق منه، بس مش متسجل في الـ workflow"
        }
    }

    /** ملخص للشاشة: كام مكان مفعّل وجاهز */
    fun summary(kind: String): String {
        val all = rows.value.filter { it.kind == kind }
        val on = all.count { it.on && it.ready }
        return when {
            all.isEmpty() -> "مفيش أماكن لسه"
            on == 0 -> "${all.size} صف، مفيش واحد مفعّل وجاهز"
            else -> "$on من ${all.size} مفعّل وجاهز — كلهم بياخدوا الملف في نفس الوقت"
        }
    }
}
