package com.filmko.app

import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.scale
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.firebase.firestore.Query
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.asExecutor
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.GlobalScope

private fun JSONObject.toMap(): Map<String, Any?> = keys().asSequence().associateWith { get(it) }

/**
 * دعم الادمن: محادثة بين المدير والمساعد (للمدير فقط).
 * العادي: Firestore adminsupport/main (+ msgs). الطوارئ: ملف على مستودع GitHub خاص (من غير Firebase).
 * مفيش أسرار في الرسائل، والتشخيص بيتبعت بضغطة المدير بس، والرسائل بتتمسح بعد 14 يوم.
 */
object SupportChat {
    class Att(val name: String, val mime: String, val size: Long, val path: String)
    class Msg(val id: String, val from: String, val text: String, val at: Long, val diag: Boolean, val atts: List<Att> = emptyList(), val card: Map<String, Any?>? = null, val confirm: String = "")

    const val MAX_IMG = 450_000          // صورة بعد الضغط
    const val MAX_FILE = 5L * 1024 * 1024 // ملف عادي
    const val MAX_VIDEO = 15L * 1024 * 1024 // فيديو قصير
    const val MAX_ATT = 4

    fun attMap(a: Att) = mapOf("n" to a.name, "t" to a.mime, "s" to a.size, "p" to a.path)
    @Suppress("UNCHECKED_CAST")
    fun attsOf(m: Map<String, Any?>): List<Att> = (m["att"] as? List<Map<String, Any?>>).orEmpty().map {
        Att((it["n"] as? String).orEmpty(), (it["t"] as? String).orEmpty(), (it["s"] as? Number)?.toLong() ?: 0L, (it["p"] as? String).orEmpty())
    }

    /** يجهّز مرفق: الصور بتتصغّر وتتضغط، الباقي بحدود حجم. بيرجع (اسم، نوع، بايتات) أو سبب الرفض */
    fun prepare(ctx: android.content.Context, uri: android.net.Uri): Triple<String, String, ByteArray>? {
        val cr = ctx.contentResolver
        val mime = cr.getType(uri).orEmpty().ifBlank { "application/octet-stream" }
        var name = "file"
        try { cr.query(uri, null, null, null, null)?.use { c -> if (c.moveToFirst()) { val i = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME); if (i >= 0) name = c.getString(i) ?: name } } } catch (_: Exception) {}
        if (mime.startsWith("image/") && mime != "image/gif") {
            val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            cr.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it, null, o) }
            var sample = 1
            while (maxOf(o.outWidth, o.outHeight) / sample > 3200) sample *= 2
            val o2 = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
            var bmp = cr.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it, null, o2) } ?: return null
            val mx = maxOf(bmp.width, bmp.height)
            if (mx > 1600) { val f = 1600f / mx; bmp = android.graphics.Bitmap.createScaledBitmap(bmp, (bmp.width * f).toInt(), (bmp.height * f).toInt(), true) }
            var q = 80
            var out: ByteArray
            do {
                val bo = java.io.ByteArrayOutputStream(); bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, q, bo); out = bo.toByteArray(); q -= 10
            } while (out.size > MAX_IMG && q >= 30)
            if (out.size > MAX_IMG * 2) return null
            return Triple(name.substringBeforeLast('.') + ".jpg", "image/jpeg", out)
        }
        val limit = if (mime.startsWith("video/")) MAX_VIDEO else MAX_FILE
        val data = cr.openInputStream(uri)?.use { it.readBytes() } ?: return null
        if (data.size > limit) return null
        return Triple(name, mime, data)
    }

    /** رفع مرفق مختوم لمستودع الدعم الخاص (بدون تخزين مدفوع). بيرجع Att أو null */
    suspend fun upload(name: String, mime: String, data: ByteArray): Att? {
        val path = "att/" + java.lang.Long.toString(System.currentTimeMillis(), 36) + java.lang.Long.toString(java.security.SecureRandom().nextLong() ushr 40, 36) + ".bin"
        val sealed = Seal.sealBytes(path, data) ?: run { err.value = "مفتاح التشفير غير متاح"; return null }
        val req = JSONObject().put("message", "att").put("content", android.util.Base64.encodeToString(sealed, android.util.Base64.NO_WRAP))
        val r = Http.call("PUT", "https://api.github.com/repos/$REPO/contents/$path", hdr(), req.toString())
        if (r.code !in 200..299) { err.value = "تعذر رفع المرفق (${r.code})"; return null }
        return Att(name, mime, data.size.toLong(), path)
    }

    private val bmpCache = java.util.concurrent.ConcurrentHashMap<String, android.graphics.Bitmap>()
    suspend fun loadImage(a: Att): android.graphics.Bitmap? {
        bmpCache[a.path]?.let { return it }
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val rq = okhttp3.Request.Builder().url("https://api.github.com/repos/$REPO/contents/${a.path}")
                    .header("Authorization", "Bearer ${tok()}").header("Accept", "application/vnd.github.raw").build()
                val raw = Net.client.newCall(rq).execute().use { r -> if (r.isSuccessful) r.body?.bytes() else null } ?: return@withContext null
                val plain = Seal.openBytes(a.path, raw) ?: return@withContext null
                val b = android.graphics.BitmapFactory.decodeByteArray(plain, 0, plain.size) ?: return@withContext null
                if (bmpCache.size > 30) bmpCache.clear()
                bmpCache[a.path] = b; b
            } catch (_: Exception) { null }
        }
    }
    suspend fun deleteAtt(path: String) {
        try {
            val g = Http.call("GET", "https://api.github.com/repos/$REPO/contents/$path", hdr())
            val sh = JSONObject(g.body).optString("sha")
            if (sh.isNotBlank()) Http.call("DELETE", "https://api.github.com/repos/$REPO/contents/$path", hdr(), JSONObject().put("message", "expire").put("sha", sh).toString())
        } catch (_: Exception) {}
    }

    const val REPO = "maser0000000-cell/filmko-support"
    private const val FILE = "support/main.json"
    private const val KEEP_MS = 14L * 24 * 3600_000L
    val msgs = MutableStateFlow<List<Msg>>(emptyList())
    val err = MutableStateFlow("")

    private val STRONG = Regex("(ghp_|github_pat_|AIza|sk-|xox[bp]-|AKIA)[A-Za-z0-9_\\-]{10,}")
    private val KV = Regex("(?i)(password|passwd|كلمة\\s*(ال)?سر|token|توكن|api[_ -]?key)\\s*[:=]\\s*\\S+")
    private val LONG = Regex("[A-Za-z0-9+/=_\\-]{40,}")
    private val URLRE = Regex("(https?://|magnet:\\?|flk://)\\S+")
    // روابط التحميل العادية بتعدّي (اسم ملف طويل مش سر). المفاتيح بالنمط لسه بتتمنع
    private fun noUrls(s: String) = URLRE.replace(s, " ")
    fun looksSecret(s: String) = STRONG.containsMatchIn(s) || KV.containsMatchIn(noUrls(s)) || LONG.containsMatchIn(noUrls(s))
    fun redact(s: String): String { var r = STRONG.replace(s, "[محجوب]"); r = r.split(URLRE.toPattern()).let { r }; return r }

    private fun tok(): String {
        val t = try { VidLink.cfg().key.trim() } catch (_: Throwable) { "" }
        if (t.isNotBlank()) { Repo.prefs.edit().putString("sp_tok", t).apply(); return t }
        return Repo.prefs.getString("sp_tok", "").orEmpty()
    }
    fun setTok(t: String) = Repo.prefs.edit().putString("sp_tok", t.trim()).apply()
    fun hasTok() = tok().isNotBlank()

    // ---------------- التشخيص (بضغطة المدير فقط، بدون أسرار)
    suspend fun diagnostics(ctx: android.content.Context, emergency: Boolean): String {
        val b = StringBuilder()
        b.append("الإصدار: ").append(BuildConfig.VERSION_NAME).append(" (").append(BuildConfig.VERSION_CODE).append(")\n")
        b.append("الجهاز: ").append(android.os.Build.MODEL).append(" / أندرويد ").append(android.os.Build.VERSION.RELEASE).append("\n")
        b.append("وضع الطوارئ: ").append(if (emergency) "نعم" else "لا").append("\n")
        val cr = CrashLog.last(ctx)
        b.append("آخر عطل: ").append(if (cr.isBlank()) "لا يوجد" else redact(cr.take(1200))).append("\n")
        if (GhStore.lastErr.isNotBlank()) b.append("آخر خطأ قاعدة: ").append(redact(GhStore.lastErr.take(200))).append("\n")
        try {
            val js = AutoPilot.jobs.value
            b.append("المهام: ").append(js.size).append("\n")
            val st = AutoPilot.pjStatus.value
            js.take(15).forEach { j ->
                val bad = j.items.filter { it.state == "error" || st[it.id]?.get("state") == "failed" }
                b.append("- ").append(j.title.ifBlank { j.query }.take(40)).append(": ").append(j.items.count { it.state == "published" || it.state == "linked" })
                    .append("/").append(j.items.size)
                bad.forEach { x ->
                    val m = st[x.id]
                    b.append(" | فشل ").append(m?.get("stage") ?: "").append(" ").append(m?.get("reason") ?: "").append(" ")
                        .append(redact(((m?.get("reasonAr") as? String) ?: x.err).take(120)))
                }
                b.append("\n")
            }
        } catch (_: Throwable) {}
        if (!emergency) try {
            val rs = Repo.db.collection("reports").orderBy("createdAt", Query.Direction.DESCENDING).limit(5).get().await()
            if (!rs.isEmpty) b.append("آخر البلاغات:\n")
            rs.documents.forEach { d ->
                b.append("- ").append(d.getString("supportId") ?: "-").append(" ").append(d.getString("reason") ?: "").append(" / ")
                    .append((d.getString("titleName") ?: "").take(30)).append(" [").append(d.getString("status") ?: "").append("]\n")
            }
        } catch (_: Throwable) {}
        return b.toString().take(3500)
    }

    // ---------------- إشعار المشاكل: بيتحسب محليًا وبيتنشر في المحادثة مرة واحدة لكل مجموعة مشاكل (بدون تكرار)
    suspend fun problems(ctx: android.content.Context, emergency: Boolean): List<String> {
        val out = ArrayList<String>()
        try {
            // عناصر قديمة: مهمة ليها فيلم اتمسح خلاص (مفيش عنوان بنفس المعرّف) بتتشال من القايمة بدل ما تفضل بتنبّه
            if (Repo.loaded.value && Repo.titles.value.isNotEmpty()) {
                val ids = Repo.titles.value.map { it.id }.toSet()
                AutoPilot.jobs.value.filter { j -> j.titleId.isNotBlank() && j.titleId !in ids && j.items.none { it.state == "published" || it.state == "linked" } }
                    .forEach { AutoPilot.remove(it.id) }
            }
            val st = AutoPilot.pjStatus.value
            val failed = st.values.count { it["state"] == "failed" }
            val errJs = AutoPilot.jobs.value.filter { j -> j.items.any { it.state == "error" } }
            if (failed > 0) out.add("$failed عنصر فشل في خط الأنابيب")
            if (errJs.isNotEmpty()) {
                val j = errJs.first()
                out.add("مهمة «" + j.title.ifBlank { j.query }.take(30) + "» فيها خطأ: " + (j.items.firstOrNull { it.state == "error" }?.err.orEmpty().take(60)) + if (errJs.size > 1) " (+${errJs.size - 1})" else "")
            }
        } catch (_: Throwable) {}
        if (CrashLog.last(ctx).isNotBlank()) out.add("فيه عطل مسجّل على الجهاز")
        if (!emergency) try {
            val n = Repo.db.collection("reports").whereEqualTo("status", "new").limit(50).get().await().size()
            if (n > 0) out.add("$n بلاغ جديد من المستخدمين")
        } catch (_: Throwable) {}
        return out
    }
    suspend fun postNotice(ctx: android.content.Context, emergency: Boolean, list: List<String>) {
        if (list.isEmpty()) return
        val h = list.joinToString("|").hashCode().toString() + ":" + (System.currentTimeMillis() / 86_400_000L)
        if (Repo.prefs.getString("sp_notice", "") == h) return   // اتنشر بالفعل النهارده
        val text = "⚠️ تنبيه تلقائي:\n" + list.joinToString("\n") { "• $it" }
        val ok = try { if (emergency) sendGh(text, false, emptyList(), "system") else { sendFs(text, false, emptyList(), "system"); true } } catch (_: Exception) { false }
        if (ok) { Repo.prefs.edit().putString("sp_notice", h).apply(); AutoPilot.pruneDead() }   // بعد ما التنبيه اتنشر مرة، المهام الميتة بتتشال لوحدها
    }

    // ---------------- الذاكرة الدائمة (مشفّرة، منفصلة عن الرسائل ولا بتتمسح بعد 14 يوم)
    class Mem(val id: String, val at: Long, val tag: String, val title: String, val text: String, val key: String)
    val mem = MutableStateFlow<List<Mem>>(emptyList())
    private var memReg: com.google.firebase.firestore.ListenerRegistration? = null
    fun listenMem() {
        if (memReg != null) return
        memReg = Repo.db.collection("adminsupport").document("main").collection("mem").orderBy("at", Query.Direction.DESCENDING).limit(500)
            .addSnapshotListener(kotlinx.coroutines.Dispatchers.IO.asExecutor()) { qs, _ ->
                mem.value = qs?.documents?.map { d ->
                    val m = Seal.open(d.id, d.data ?: emptyMap())
                    Mem(d.id, (d.get("at") as? Number)?.toLong() ?: 0L, (m["tag"] as? String).orEmpty(), (m["title"] as? String).orEmpty(), (m["text"] as? String).orEmpty(), (m["key"] as? String).orEmpty())
                }.orEmpty()
            }
    }
    /** ملاحظة يدوية من المدير */
    suspend fun addNote(title: String, text: String) {
        val ref = Repo.db.collection("adminsupport").document("main").collection("mem").document()
        val sealed = Seal.seal(ref.id, mapOf("tag" to "ملاحظة", "title" to title, "text" to text, "key" to "")) ?: throw IllegalStateException("no key")
        ref.set(mapOf("at" to System.currentTimeMillis(), "_c" to sealed)).await()
    }

    // ---------------- Firestore (العادي)
    private var reg: com.google.firebase.firestore.ListenerRegistration? = null
    val offline = MutableStateFlow(false)
    /** قراءة مباشرة من السيرفر (مش الكاش) عشان نتأكد إن اللي على الشاشة هو اللي على السيرفر */
    suspend fun refreshFromServer() {
        try {
            val qs = Repo.db.collection("adminsupport").document("main").collection("msgs").orderBy("at").limitToLast(200)
                .get(com.google.firebase.firestore.Source.SERVER).await()
            val l = qs.documents.map { d ->
                val m = Seal.open(d.id, d.data ?: emptyMap())
                Msg(d.id, (m["from"] as? String).orEmpty(), (m["text"] as? String).orEmpty(), (m["at"] as? Number)?.toLong() ?: 0L, m["diag"] == true, attsOf(m), m["card"] as? Map<String, Any?>, (m["confirm"] as? String).orEmpty())
            }
            msgs.value = l; offline.value = false; err.value = ""
        } catch (_: Throwable) { offline.value = true }
    }
    fun listen() {
        if (reg != null) return
        reg = Repo.db.collection("adminsupport").document("main").collection("msgs").orderBy("at").limitToLast(200)
            .addSnapshotListener(kotlinx.coroutines.Dispatchers.IO.asExecutor(), com.google.firebase.firestore.MetadataChanges.INCLUDE) { qs, e ->
                if (e != null) { offline.value = true; reg?.remove(); reg = null; kotlinx.coroutines.GlobalScope.launch { kotlinx.coroutines.delay(6000); listen() }; return@addSnapshotListener }
                offline.value = qs?.metadata?.isFromCache == true
                if (!offline.value) err.value = ""
                val l = qs?.documents?.filter { !it.metadata.hasPendingWrites() }?.map { d ->   // الرسالة اللي لسه ما السيرفر قبلهاش تظهر كمعلّقة بس، مش كمبعوتة
                    val m = Seal.open(d.id, d.data ?: emptyMap())
                    Msg(d.id, (m["from"] as? String).orEmpty(), (m["text"] as? String).orEmpty(), (m["at"] as? Number)?.toLong() ?: 0L, m["diag"] == true, attsOf(m), m["card"] as? Map<String, Any?>, (m["confirm"] as? String).orEmpty())
                }.orEmpty()
                msgs.value = l
                prune(l)
            }
    }
    private fun prune(l: List<Msg>) {
        val cut = System.currentTimeMillis() - KEEP_MS
        l.filter { it.at in 1 until cut }.forEach {
            try { Repo.db.collection("adminsupport").document("main").collection("msgs").document(it.id).delete() } catch (_: Throwable) {}
            it.atts.forEach { a -> kotlinx.coroutines.GlobalScope.launch { deleteAtt(a.path) } }
        }
    }
    // ---------------- طابور الإرسال: رسالة نصية ماتبعتتش بتتحفظ على الجهاز وتتبعت لوحدها أول ما الاتصال يرجع
    private const val QK = "sp_queue"
    private val qLock = Any()
    fun queueAdd(text: String, diag: Boolean) = synchronized(qLock) {
        val a = try { JSONArray(Repo.prefs.getString(QK, "[]")) } catch (_: Exception) { JSONArray() }
        a.put(JSONObject().put("t", text).put("d", diag).put("at", System.currentTimeMillis()))
        Repo.prefs.edit().putString(QK, a.toString()).apply()
    }
    fun queueTexts(): List<String> = synchronized(qLock) { try { val a = JSONArray(Repo.prefs.getString(QK, "[]")); (0 until a.length()).map { a.getJSONObject(it).optString("t") } } catch (_: Exception) { emptyList() } }
    fun queueSize(): Int = synchronized(qLock) { try { JSONArray(Repo.prefs.getString(QK, "[]")).length() } catch (_: Exception) { 0 } }
    /** يبعت الطابور بالترتيب. بيرجّع النصوص اللي اتبعتت. بيقف عند أول فشل. */
    suspend fun flushQueue(emergency: Boolean): List<String> {
        val sent = ArrayList<String>()
        while (true) {
            val first = synchronized(qLock) { try { JSONArray(Repo.prefs.getString(QK, "[]")).optJSONObject(0) } catch (_: Exception) { null } } ?: break
            val body = first.optString("t"); val dg = first.optBoolean("d")
            val ok = try {
                try {
                    kotlinx.coroutines.withTimeout(20_000L) {
                        if (emergency) Rest.send(body, dg) else {
                            val id = sendFs(body, dg)
                            if (link.containsMatchIn(body)) push("match", id)
                            true
                        }
                    }
                } catch (_: Throwable) { !emergency && Rest.useAuthToken() && Rest.send(body, dg) }   // نفس الرسالة عبر HTTPS لو القناة العادية مقفولة
            } catch (_: Throwable) { false }
            if (!ok) break
            synchronized(qLock) {
                val a = try { JSONArray(Repo.prefs.getString(QK, "[]")) } catch (_: Exception) { JSONArray() }
                val n = JSONArray(); for (i in 1 until a.length()) n.put(a.get(i))
                Repo.prefs.edit().putString(QK, n.toString()).apply()
            }
            sent.add(body)
        }
        return sent
    }

    suspend fun sendFs(text: String, diag: Boolean, atts: List<Att> = emptyList(), from: String = "admin", confirm: String = ""): String {
        val col = Repo.db.collection("adminsupport").document("main")
        val now = System.currentTimeMillis()
        val ref = col.collection("msgs").document()
        val sealed = Seal.seal(ref.id, mapOf("from" to from, "text" to text, "diag" to diag, "att" to atts.map { attMap(it) }, "confirm" to confirm)) ?: throw IllegalStateException("no key")
        ref.set(mapOf("from" to from, "at" to now, "_c" to sealed)).await()
        col.set(mapOf("status" to "new", "updated" to now), com.google.firebase.firestore.SetOptions.merge()).await()
        return ref.id
    }

    // ---------------- الدفع الفوري: طلب صغير واحد يشغّل workflow المطابقة/التأكيد (من غير ما نستنى فحص كل 5 دقايق)
    // التوكن الحالي (secrets/vidlink، للمدير فقط). لو اتبدّل بتوكن ضيق بعدين يتغيّر هنا بس.
    private const val INTAKE_WF = "support_intake.yml"
    private fun dispatchToken(): String = try { VidLink.cfg().key.trim() } catch (_: Throwable) { "" }
    private fun dispatchRepo(): String = try { VidLink.repo() } catch (_: Throwable) { "" }
    val link = Regex("(https?://|magnet:\\?|flk://)\\S+")
    /** kind = match | confirm. بيتبعت معرّف الرسالة بس (مفيش أي محتوى). فشله مش مشكلة: فحصي الدوري بيلتقطها */
    suspend fun push(kind: String, msgId: String): Boolean {
        val t = dispatchToken(); val r = dispatchRepo()
        if (t.isBlank() || r.isBlank() || msgId.isBlank()) return false
        val body = JSONObject().put("ref", "main").put("inputs", JSONObject().put("kind", kind).put("msg_id", msgId))
        val res = Http.call("POST", "https://api.github.com/repos/$r/actions/workflows/$INTAKE_WF/dispatches",
            mapOf("Authorization" to "Bearer $t", "Accept" to "application/vnd.github+json"), body.toString())
        return res.code in 200..299
    }

    // ---------------- الطوارئ بدون توكن: دخول Firebase Auth بالرقم السري عبر REST، وقراءة/كتابة نفس مستندات المحادثة المختومة
    object Rest {
        @Volatile var pass: String = ""            // في الذاكرة بس، مش بيتخزن
        @Volatile var ext: String = ""            // توكن دخول Firebase الحالي (لما اتصال gRPC مقفول والـHTTPS شغال)
        @Volatile private var idTok = ""
        @Volatile private var exp = 0L
        private fun opts() = DbSwitch.app(Repo.appCtx).options
        private fun base() = "https://firestore.googleapis.com/v1/projects/${opts().projectId}/databases/(default)/documents/"
        fun ready() = ext.isNotBlank() || (idTok.isNotBlank() && System.currentTimeMillis() < exp)
        suspend fun useAuthToken(): Boolean {
            ext = try { Repo.auth.currentUser?.getIdToken(false)?.await()?.token.orEmpty() } catch (_: Throwable) { "" }
            return ext.isNotBlank()
        }
        suspend fun signIn(pin: String): Boolean {
            if (pin.isBlank()) return false
            val body = JSONObject().put("email", Repo.ADMIN_EMAIL).put("password", Repo.PREFIX + pin.trim()).put("returnSecureToken", true).toString()
            val r = Http.call("POST", "https://identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=" + opts().apiKey, emptyMap(), body)
            if (r.code !in 200..299) { err.value = if (r.code == -1) "مفيش اتصال بالإنترنت" else "الرقم السري غلط أو الدخول مش متاح (${r.code})"; return false }
            val o = JSONObject(r.body)
            idTok = o.optString("idToken"); exp = System.currentTimeMillis() + (o.optString("expiresIn", "3600").toLongOrNull() ?: 3600L) * 1000L - 120_000L
            pass = pin.trim(); err.value = ""
            return idTok.isNotBlank()
        }
        private fun h() = mapOf("Authorization" to "Bearer ${if (ext.isNotBlank()) ext else idTok}")
        suspend fun load(): Boolean {
            if (!ready() && !signIn(pass)) return Cf.load(pass)   // Firebase مش متاح: القناة الثالثة (Cloudflare)
            val r = Http.call("GET", base() + "adminsupport/main/msgs?pageSize=200&orderBy=at%20desc", h())
            if (r.code !in 200..299) { if (r.code == 401 || r.code == 403) { exp = 0L; ext = "" }; return Cf.load(pass) }
            val docs = JSONObject(r.body).optJSONArray("documents") ?: JSONArray()
            val out = (0 until docs.length()).map { i ->
                val d = docs.getJSONObject(i); val f = d.optJSONObject("fields") ?: JSONObject()
                val id = d.optString("name").substringAfterLast('/')
                val data = hashMapOf<String, Any?>("_c" to f.optJSONObject("_c")?.optString("stringValue").orEmpty())
                val m = Seal.open(id, data)
                Msg(id, (m["from"] as? String).orEmpty(), (m["text"] as? String).orEmpty(), f.optJSONObject("at")?.optString("integerValue")?.toLongOrNull() ?: 0L,
                    m["diag"] == true, attsOf(m), m["card"] as? Map<String, Any?>, (m["confirm"] as? String).orEmpty())
            }.sortedBy { it.at }
            msgs.value = out; err.value = ""; return true
        }
        suspend fun send(text: String, diag: Boolean): Boolean {
            if (!ready() && !signIn(pass)) return Cf.send(pass, text, diag)
            val id = "m" + java.lang.Long.toString(System.currentTimeMillis(), 36) + java.lang.Long.toString(java.util.concurrent.ThreadLocalRandom.current().nextLong() ushr 30, 36)
            val now = System.currentTimeMillis()
            val sealed = Seal.seal(id, mapOf("from" to "admin", "text" to text, "diag" to diag, "att" to emptyList<Any>(), "confirm" to "")) ?: run { err.value = "مفتاح التشفير غير متاح"; return false }
            val doc = JSONObject().put("fields", JSONObject().put("from", JSONObject().put("stringValue", "admin")).put("at", JSONObject().put("integerValue", now.toString())).put("_c", JSONObject().put("stringValue", sealed)))
            val r = Http.call("POST", base() + "adminsupport/main/msgs?documentId=$id", h(), doc.toString())
            if (r.code !in 200..299) return Cf.send(pass, text, diag)
            val st = JSONObject().put("fields", JSONObject().put("status", JSONObject().put("stringValue", "new")).put("updated", JSONObject().put("integerValue", now.toString())))
            Http.call("PATCH", base() + "adminsupport/main?updateMask.fieldPaths=status&updateMask.fieldPaths=updated", h(), st.toString())
            load(); return true
        }
    }

    // ---------------- GitHub (الطوارئ، قديم: بيحتاج توكن، مش مستخدم في الشاشة)
    private fun hdr() = mapOf("Authorization" to "Bearer ${tok()}", "Accept" to "application/vnd.github+json")
    private var sha = ""
    suspend fun loadGh(): Boolean {
        val r = Http.call("GET", "https://api.github.com/repos/$REPO/contents/$FILE", hdr())
        if (r.code == 404) { sha = ""; msgs.value = emptyList(); return true }
        if (r.code !in 200..299) { err.value = "تعذر الاتصال بمستودع الدعم (${r.code})"; return false }
        return try {
            val o = JSONObject(r.body); sha = o.optString("sha")
            val raw = String(android.util.Base64.decode(o.optString("content").replace("\n", ""), android.util.Base64.DEFAULT), Charsets.UTF_8)
            val ob = JSONObject(raw)
            val a = if (ob.has("_c")) {
                @Suppress("UNCHECKED_CAST")
                ((Seal.open(FILE, mapOf("_c" to ob.optString("_c")))["msgs"] as? List<Map<String, Any?>>).orEmpty())
                    .let { l -> JSONArray(l.map { JSONObject(it) }) }
            } else JSONArray()
            msgs.value = (0 until a.length()).map { i -> a.getJSONObject(i).let { m ->
                val aa = m.optJSONArray("att") ?: JSONArray()
                Msg("g$i", m.optString("from"), m.optString("text"), m.optLong("at"), m.optBoolean("diag"),
                    (0 until aa.length()).map { k -> aa.getJSONObject(k).let { x -> Att(x.optString("n"), x.optString("t"), x.optLong("s"), x.optString("p")) } })
            } }
            err.value = ""; true
        } catch (_: Exception) { err.value = "ملف الدعم تالف"; false }
    }
    suspend fun sendGh(text: String, diag: Boolean, atts: List<Att> = emptyList(), from: String = "admin"): Boolean {
        if (!loadGh() && err.value.contains("(")) return false
        val now = System.currentTimeMillis()
        val keep = msgs.value.filter { it.at >= now - KEEP_MS } + Msg("", from, text, now, diag, atts)
        val a = JSONArray(); keep.forEach { a.put(JSONObject().put("from", it.from).put("text", it.text).put("at", it.at).put("diag", it.diag).put("att", JSONArray(it.atts.map { x -> JSONObject(attMap(x)) }))) }
        val sealed = Seal.seal(FILE, mapOf("msgs" to (0 until a.length()).map { a.getJSONObject(it).let { o -> mapOf("from" to o.optString("from"), "text" to o.optString("text"), "at" to o.optLong("at"), "diag" to o.optBoolean("diag"),
                "att" to (o.optJSONArray("att")?.let { aa -> (0 until aa.length()).map { k -> aa.getJSONObject(k).toMap() } } ?: emptyList<Map<String, Any?>>())) } }))
            ?: run { err.value = "مفتاح التشفير غير متاح"; return false }
        val body = JSONObject().put("status", "new").put("updated", now).put("_c", sealed).toString()
        val req = JSONObject().put("message", "support").put("content", android.util.Base64.encodeToString(body.toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP))
        if (sha.isNotBlank()) req.put("sha", sha)
        val r = Http.call("PUT", "https://api.github.com/repos/$REPO/contents/$FILE", hdr(), req.toString())
        if (r.code !in 200..299) { err.value = "تعذر الإرسال (${r.code})"; return false }
        loadGh(); return true
    }
}

private suspend fun full0(body: String, dg: Boolean, ctx: android.content.Context, emergency: Boolean): String =
    if (dg) body + "\n\n--- تشخيص ---\n" + SupportChat.diagnostics(ctx, emergency) else body

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun SupportChatScreen(emergency: Boolean = false, onBack: (() -> Unit)? = null) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val l by SupportChat.msgs.collectAsState()
    val err by SupportChat.err.collectAsState()
    var text by remember { mutableStateOf("") }
    var withDiag by remember { mutableStateOf(false) }
    var tokIn by remember { mutableStateOf("") }
    var hasTok by remember { mutableStateOf(!emergency || SupportChat.Rest.ready()) }
    var busy by remember { mutableStateOf(false) }
    val pending = remember { androidx.compose.runtime.mutableStateListOf<String>().also { it.addAll(SupportChat.queueTexts()) } }
    // إعادة إرسال الطابور تلقائيًا كل 15 ثانية طول ما الشاشة مفتوحة
    androidx.compose.runtime.LaunchedEffect(emergency) {
        var tick = 0
        while (true) {
            // قراءة مباشرة من السيرفر كل 45 ثانية: لو فشلت القناة العادية بنعلّم offline وبنكمّل على HTTPS
            if (!emergency && tick++ % 3 == 0) { try { kotlinx.coroutines.withTimeout(10_000L) { SupportChat.refreshFromServer() } } catch (_: Throwable) { SupportChat.offline.value = true } }
            if (SupportChat.offline.value && !emergency) { try { if (SupportChat.Rest.useAuthToken() && SupportChat.Rest.load()) SupportChat.offline.value = false } catch (_: Throwable) {} }
            if (SupportChat.queueSize() > 0) {
                val sent = try { SupportChat.flushQueue(emergency) } catch (_: Throwable) { emptyList() }
                if (sent.isNotEmpty()) { pending.clear(); pending.addAll(SupportChat.queueTexts()); SupportChat.err.value = ""; ctx.toast("اتبعتت الرسائل المحفوظة") }
            }
            kotlinx.coroutines.delay(15_000L)
        }
    }
    val picked = remember { androidx.compose.runtime.mutableStateListOf<Triple<String, String, ByteArray>>() }
    val picker = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetMultipleContents()) { uris ->
        scope.launch {
            for (u in uris) {
                if (picked.size >= SupportChat.MAX_ATT) { ctx.toast("الحد الأقصى ${SupportChat.MAX_ATT} مرفقات"); break }
                val p = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { try { SupportChat.prepare(ctx, u) } catch (_: Throwable) { null } }
                if (p == null) ctx.toast("مرفق كبير أو غير مدعوم (صور حتى 450KB بعد الضغط، ملفات 5MB، فيديو 15MB)") else picked.add(p)
            }
        }
    }
    LaunchedEffect(emergency, hasTok) {
        if (!emergency) { SupportChat.listen() }
        else {
            if (!hasTok && SupportChat.Rest.pass.isNotBlank() && (SupportChat.Rest.signIn(SupportChat.Rest.pass) || Cf.unlock(SupportChat.Rest.pass))) hasTok = true
            if (!hasTok) SupportChat.err.value = ""   // محاولة دخول صامتة: لا نعرض أي خطأ
            if (hasTok) { while (true) { SupportChat.Rest.load(); kotlinx.coroutines.delay(10_000L) } }
        }
    }
    var view by remember { mutableIntStateOf(0) }
    var notice by remember { mutableStateOf<List<String>>(emptyList()) }
    val jobsNow by AutoPilot.jobs.collectAsState()
    val pjNow by AutoPilot.pjStatus.collectAsState()
    LaunchedEffect(emergency, hasTok, jobsNow, pjNow) {
        if (!hasTok) return@LaunchedEffect
        notice = SupportChat.problems(ctx, emergency)
        if (!emergency) SupportChat.postNotice(ctx, emergency, notice)
    }
    LaunchedEffect(emergency) { if (!emergency) SupportChat.listenMem() }
    val offline by SupportChat.offline.collectAsState()
    LaunchedEffect(emergency) { if (!emergency) { while (true) { SupportChat.refreshFromServer(); kotlinx.coroutines.delay(20_000) } } }
    if (view == 1 && !emergency) {
        val ml by SupportChat.mem.collectAsState()
        var q by remember { mutableStateOf("") }
        var nt by remember { mutableStateOf("") }
        val shownM = ml.filter { q.isBlank() || (it.title + " " + it.text + " " + it.tag + " " + it.key).contains(q.trim(), true) }
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ChatHeader("ذاكرة الدعم (${ml.size})", "مشفّرة، بدون أسرار", { view = 0 })
            Box(Modifier.padding(horizontal = 12.dp)) { Field("بحث في الذاكرة", q, { q = it }) }
            Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { Field("ملاحظة جديدة (بدون أسرار)", nt, { nt = it }) }
                androidx.compose.material3.OutlinedButton(onClick = {
                    if (nt.isBlank()) return@OutlinedButton
                    if (SupportChat.looksSecret(nt)) { ctx.toast("شكلها فيها سر، شيله"); return@OutlinedButton }
                    val t = nt.trim(); nt = ""
                    scope.launch { try { SupportChat.addNote(t.take(60), t) } catch (_: Exception) { ctx.toast("تعذر الحفظ") } }
                }) { Text("حفظ") }
            }
            LazyColumn(Modifier.weight(1f).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (shownM.isEmpty()) item { Text("لا توجد عناصر", color = C.Muted) }
                items(shownM, key = { it.id }) { e ->
                    Column(Modifier.fillMaxWidth().background(C.Card, RoundedCornerShape(12.dp)).padding(10.dp)) {
                        Row { Text(e.title, Modifier.weight(1f), fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, fontSize = 14.sp); Pill(e.tag) }
                        if (e.text.isNotBlank()) Text(e.text, fontSize = 13.sp)
                        Text(fmtDate(e.at), color = C.Muted, fontSize = 10.sp)
                    }
                }
            }
        }
        return
    }
    val ver = "نسخة " + BuildConfig.VERSION_NAME
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val rev = remember(l) { l.reversed() }
    var noticeOpen by remember { mutableStateOf(false) }
    var hiddenKey by remember { mutableStateOf(Repo.prefs.getString("sp_nhide", "").orEmpty()) }
    val noticeKey = notice.joinToString("|")
    LaunchedEffect(rev.size, pending.size) { if (rev.isNotEmpty() || pending.isNotEmpty()) try { listState.animateScrollToItem(0) } catch (_: Throwable) {} }
    Column(Modifier.fillMaxSize()) {
        ChatHeader(if (emergency) "دعم الادمن (طوارئ)" else "دعم الادمن", "الرد عادةً خلال 5 إلى 10 دقايق • $ver", onBack) {
            if (!emergency) androidx.compose.material3.TextButton(onClick = { view = 1 }) { Text("الذاكرة", fontSize = 13.sp) }
        }
        if (emergency && !hasTok) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("ادخل رقم الإدارة السري (مش توكن). مش بيتخزن، وبيفضل في الذاكرة أثناء الجلسة بس.", color = C.Muted, fontSize = 12.sp)
                Field("رقم الإدارة السري", tokIn, { tokIn = it }, secret = true)
                BrandButton("دخول", { scope.launch { if (SupportChat.Rest.signIn(tokIn) || Cf.unlock(tokIn)) { SupportChat.Rest.pass = tokIn.trim(); SupportChat.err.value = ""; tokIn = ""; hasTok = true } } }, Modifier.fillMaxWidth())
                if (err.isNotBlank()) Text(err, color = C.Red, fontSize = 12.sp)
            }
            return@Column
        }
        if (notice.isNotEmpty() && noticeKey != hiddenKey) Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp).background(C.Card2, RoundedCornerShape(12.dp))
            .clickable { noticeOpen = !noticeOpen }.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Text("⚠ " + (if (noticeOpen) notice.joinToString("\n") else notice.first() + if (notice.size > 1) "  (+${notice.size - 1})" else ""), color = C.Red, fontSize = 12.sp, maxLines = if (noticeOpen) 8 else 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            if (noticeOpen) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                androidx.compose.material3.TextButton(onClick = { hiddenKey = noticeKey; Repo.prefs.edit().putString("sp_nhide", noticeKey).apply(); noticeOpen = false }) { Text("إخفاء", fontSize = 12.sp) }
                androidx.compose.material3.TextButton(onClick = {
                    AutoPilot.jobs.value.filter { j -> j.items.any { it.state == "error" } && j.items.none { it.state == "published" || it.state == "linked" } }.forEach { AutoPilot.remove(it.id) }
                    noticeOpen = false
                }) { Text("حذف المهام الفاشلة", fontSize = 12.sp) }
            }
        }
        if (err.isNotBlank() && emergency) Text(err, color = C.Red, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 12.dp))
        // لا بانرات اتصال: الشات يشتغل بصمت
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp), reverseLayout = true) {
            items(pending.reversed(), key = { "p" + it.hashCode() + pending.indexOf(it) }) { p ->
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                    Column(Modifier.widthIn(max = 300.dp).background(C.Green.copy(alpha = 0.45f), RoundedCornerShape(topStart = 4.dp, topEnd = 16.dp, bottomStart = 16.dp, bottomEnd = 16.dp)).padding(horizontal = 12.dp, vertical = 8.dp)) {
                        Text(p, fontSize = 14.sp, color = C.Ink); Text("جاري الإرسال…", color = C.Ink.copy(alpha = 0.6f), fontSize = 10.sp)
                    }
                }
            }
            itemsIndexed(rev, key = { _, it -> it.id + it.at }) { i, m ->
                val showDay = i == rev.lastIndex || ChatUi.day(rev[i + 1].at) != ChatUi.day(m.at)
                Column(Modifier.fillMaxWidth()) {
                    if (showDay) DayChip(ChatUi.dayLabel(m.at))
                    if (m.from == "system") {
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Text(m.text.replace("\n", "  "), color = C.Muted, fontSize = 11.sp, maxLines = 3, modifier = Modifier.widthIn(max = 320.dp).background(C.Card, RoundedCornerShape(10.dp)).padding(horizontal = 10.dp, vertical = 6.dp))
                        }
                    } else {
                        val me = m.from == "admin"
                        val shape = if (me) RoundedCornerShape(topStart = 4.dp, topEnd = 16.dp, bottomStart = 16.dp, bottomEnd = 16.dp) else RoundedCornerShape(topStart = 16.dp, topEnd = 4.dp, bottomStart = 16.dp, bottomEnd = 16.dp)
                        val fg = if (me) C.Ink else androidx.compose.ui.graphics.Color.White
                        Box(Modifier.fillMaxWidth(), contentAlignment = if (me) Alignment.CenterStart else Alignment.CenterEnd) {
                            Column(Modifier.widthIn(max = 300.dp).background(if (me) C.Green else C.Card2, shape).padding(horizontal = 12.dp, vertical = 8.dp)) {
                                m.atts.forEach { a ->
                                    if (a.mime.startsWith("image/")) {
                                        var bmp by remember(a.path) { mutableStateOf<android.graphics.Bitmap?>(null) }
                                        LaunchedEffect(a.path) { bmp = SupportChat.loadImage(a) }
                                        val b = bmp
                                        if (b != null) androidx.compose.foundation.Image(b.asImageBitmap(), a.name, Modifier.fillMaxWidth().heightIn(max = 240.dp).clip(RoundedCornerShape(8.dp)), contentScale = androidx.compose.ui.layout.ContentScale.Fit)
                                        else Text("🖼 ${a.name}", color = fg.copy(alpha = 0.7f), fontSize = 12.sp)
                                    } else Text((if (a.mime.startsWith("video/")) "🎬 " else "📎 ") + a.name + " (" + (a.size / 1024) + " KB)", fontSize = 12.sp, color = fg.copy(alpha = 0.8f))
                                    Spacer(Modifier.height(4.dp))
                                }
                                m.card?.let { cd -> MatchCard(cd, confirmed = l.any { x -> x.confirm.startsWith((cd["cid"] as? String).orEmpty() + "|") }, onPick = { tid, typ, ttl ->
                                    scope.launch {
                                        try {
                                            val cid = (cd["cid"] as? String).orEmpty()
                                            val id = SupportChat.sendFs("✓ تأكيد: $ttl", false, emptyList(), "admin", cid + "|" + tid + "|" + typ)
                                            if (!SupportChat.push("confirm", id)) ctx.toast("تعذر التشغيل الفوري، هيبدأ خلال دقايق")
                                        } catch (_: Exception) { ctx.toast("تعذر التأكيد") }
                                    }
                                })}
                                if (m.text.isNotBlank()) Text(m.text, fontSize = 14.sp, color = fg)
                                Text((if (m.diag) "مع تشخيص • " else "") + ChatUi.hm(m.at), color = fg.copy(alpha = 0.55f), fontSize = 10.sp, modifier = Modifier.align(Alignment.End))
                            }
                        }
                    }
                }
            }
        }
        if (picked.isNotEmpty()) androidx.compose.foundation.layout.FlowRow(Modifier.padding(horizontal = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            picked.forEachIndexed { i, p ->
                androidx.compose.material3.AssistChip(onClick = { picked.removeAt(i) }, label = { Text(p.first.take(18) + " ✕", fontSize = 11.sp) })
            }
        }
        Row(Modifier.fillMaxWidth().background(C.Card).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("إرفاق التشخيص (إصدار، آخر عطل، حالة المهام، آخر البلاغات)", Modifier.weight(1f), fontSize = 11.sp, color = C.Muted, maxLines = 1)
            Switch(checked = withDiag, onCheckedChange = { withDiag = it }, modifier = Modifier.scale(0.8f))
        }
        ChatInputBar(text, { text = it }, canSend = text.isNotBlank() || picked.isNotEmpty(), busy = busy, onAttach = if (emergency) null else ({ picker.launch("*/*") }), onSend = {
            if (busy || (text.isBlank() && picked.isEmpty())) return@ChatInputBar
            if (SupportChat.looksSecret(text)) { ctx.toast("الرسالة شكلها فيها مفتاح أو كلمة سر. شيلها وابعتها بالطريقة الآمنة"); return@ChatInputBar }
            busy = true
            val shown = text.trim().ifBlank { "📎 ${picked.size} مرفق" }; val dg = withDiag
            val files = picked.toList(); val body = text.trim()
            pending.add(shown); text = ""; withDiag = false; picked.clear()   // ظهور فوري قبل التأكيد
            scope.launch {
                var ok = false
                try {
                    val full = if (dg) body + "\n\n--- تشخيص ---\n" + SupportChat.diagnostics(ctx, emergency) else body
                    val ups = files.map { f -> SupportChat.upload(f.first, f.second, f.third) ?: throw IllegalStateException("upload") }
                    ok = if (emergency) kotlinx.coroutines.withTimeout(25_000L) { SupportChat.Rest.send(full, dg) } else {
                        val id = kotlinx.coroutines.withTimeout(25_000L) { SupportChat.sendFs(full, dg, ups) }
                        // تأكيد استلام فوري (مرة كل 3 دقايق على الأكتر)، الرد الكامل بييجي بعد كده
                        val nowMs = System.currentTimeMillis()
                        if (nowMs - Repo.prefs.getLong("sp_ack", 0L) > 180_000L) { Repo.prefs.edit().putLong("sp_ack", nowMs).apply(); try { SupportChat.sendFs("✓ وصلت رسالتك. هرد عليك خلال دقايق.", false, emptyList(), "system") } catch (_: Exception) {} }
                        if (SupportChat.link.containsMatchIn(body)) { if (!SupportChat.push("match", id)) ctx.toast("تعذر التشغيل الفوري، هيتعالج خلال دقايق") }
                        else if (Regex("(حالة|فين|وصل|خلص|لسه|status|progress)", RegexOption.IGNORE_CASE).containsMatchIn(body)) SupportChat.push("status", id)
                        true
                    }
                } catch (e: Exception) { }
                if (!ok && !emergency && files.isEmpty() && body.isNotBlank()) ok = try { SupportChat.Rest.useAuthToken() && SupportChat.Rest.send(full0(body, dg, ctx, emergency), dg) } catch (_: Throwable) { false }
                if (ok) pending.remove(shown)
                if (!ok && files.isEmpty() && body.isNotBlank()) {
                    SupportChat.queueAdd(full0(body, dg, ctx, emergency), dg)   // اتحفظت وهتتبعت لوحدها
                    // بصمت: الرسالة في الطابور وتتبعت لوحدها
                } else {
                    pending.remove(shown)
                    if (!ok) { text = body; picked.addAll(files); ctx.toast("الرسالة فيها مرفقات ومتبعتتش. اتحفظت عندك، جرّب تاني") }
                }
                busy = false
            }
        })
    }
}


@Composable
private fun MatchCard(cd: Map<String, Any?>, confirmed: Boolean, onPick: (Long, String, String) -> Unit) {
    fun s(m: Map<String, Any?>, k: String) = (m[k] as? String).orEmpty()
    fun n(m: Map<String, Any?>, k: String) = (m[k] as? Number)?.toLong() ?: 0L
    @Suppress("UNCHECKED_CAST")
    val alts = (cd["alts"] as? List<Map<String, Any?>>).orEmpty()
    val all = listOf(cd) + alts
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        all.take(3).forEachIndexed { i, m ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                if (s(m, "poster").isNotBlank()) coil.compose.AsyncImage(
                    model = s(m, "poster"), contentDescription = null,
                    modifier = Modifier.width(64.dp).height(96.dp).clip(RoundedCornerShape(8.dp)),
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop
                )
                Column(Modifier.weight(1f)) {
                    Text(s(m, "title"), fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, fontSize = 14.sp)
                    Text((if (s(m, "type") == "tv" || s(m, "type") == "series") "مسلسل" else "فيلم") + " • " + s(m, "year"), color = C.Muted, fontSize = 12.sp)
                    if (!confirmed) androidx.compose.material3.TextButton(onClick = { onPick(n(m, "tmdbId"), s(m, "type"), s(m, "title")) }) {
                        Text(if (i == 0) "تأكيد" else "ده هو", color = C.Green)
                    }
                }
            }
        }
        if (confirmed) Text("تم التأكيد، جاري التنفيذ", color = C.Green, fontSize = 12.sp)
    }
}
