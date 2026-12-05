@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.filmko.app

import android.net.Uri
import android.util.Base64
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.google.android.gms.tasks.Tasks
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

// =====================================================================
//  تشفير الفيديو (صيغة FLK1)
//  - الملف على GitHub: AES-256-CTR، نفس حجم الأصل بالظبط (بدون ترويسة ولا زيادة).
//  - لكل فيديو مفتاح رئيسي عشوائي K (32 بايت). مفتاح كل ملف وIV بيتشتقوا من K واسم الملف:
//        fileKey = HMAC-SHA256(K, "k|" + name)       iv = HMAC-SHA256(K, "i|" + name)[0..16]
//  - K مش موجود على GitHub إطلاقًا: بيتغلّف بمفتاح عام RSA-3072 (OAEP/SHA-256) ومفتاحه الخاص
//    محفوظ عند المدير فقط، والمدير بينشر K في مستند vkeys/{id} اللي بيقراه التطبيق بعد تسجيل الدخول.
//  - CTR بيسمح بالقفز لأي مكان (تقديم/تأخير) بنفس السرعة، وبيشتغل بتسريع العتاد (AES-NI / ARMv8).
// =====================================================================
object Flk {
    class Ref(val id: String, val name: String)

    private val RX = Regex("""/releases/download/v-([a-z0-9]+)/([A-Za-z0-9._-]+)\.flk$""")
    private val keys = ConcurrentHashMap<String, ByteArray>()

    // رابط محايد: flk://<id>/<name>.flk (من غير أي شكل GitHub). بنقبله جنب الشكل القديم.
    private val RXN = Regex("""^flk://([a-z0-9]+)/([A-Za-z0-9._-]+)\.flk$""")

    /** المصادر الفعلية للتشغيل/التحميل: الرابط نفسه لو http، وإلا (رابط محايد) المرايا بس. */
    fun srcs(url: String): List<String> = if (url.startsWith("http", true)) listOf(url) else emptyList()

    fun ref(url: String): Ref? {
        RXN.find(url)?.let { return Ref(it.groupValues[1], it.groupValues[2]) }
        val p = try { Uri.parse(url).path } catch (e: Exception) { null } ?: return null
        val m = RX.find(p) ?: return null
        return Ref(m.groupValues[1], m.groupValues[2])
    }

    fun isFlk(url: String): Boolean = ref(url) != null

    // روابط المرايا (نفس الملف المشفر على أماكن تانية): من قاعدة البيانات vmirrors/{id}
    // مرجع غير مباشر (tg:// kd:// mf://) بيتحل من الووركر: التوكنات على السيرفر بس، مش في التطبيق ولا القاعدة
    const val RESOLVER = "https://filmko-cron.maser0000000.workers.dev/resolve?ref="

    // الووركر بيتحقق إن الطالب مستخدم مسجل (دخول مجهول Firebase) قبل ما يحل أي مرجع
    @Volatile private var idTok: String = ""
    @Volatile private var idTokAt: Long = 0L
    fun refreshTok() {
        Thread {
            try {
                val u = Repo.auth.currentUser ?: return@Thread
                idTok = Tasks.await(u.getIdToken(false), 5, TimeUnit.SECONDS).token ?: ""
                idTokAt = System.currentTimeMillis()
            } catch (_: Throwable) {}
        }.start()
    }
    private fun tok(): String {
        if (idTok.isNotBlank() && System.currentTimeMillis() - idTokAt < 50 * 60_000L) return idTok
        refreshTok()
        return idTok // لو فاضي هيفضل فاضي: الحل يرفض والمشغل يكمل على مزود تاني
    }

    fun direct(u: String): String =
        if (u.startsWith("http")) u
        else if (u.startsWith("tg://") || u.startsWith("kd://") || u.startsWith("mf://")) {
            val t = tok()
            if (t.isBlank()) "" else RESOLVER + java.net.URLEncoder.encode(u, "UTF-8") + "&t=" + java.net.URLEncoder.encode(t, "UTF-8")
        } else ""

    // ---- المسار الثابت أولاً (قرار عادل 5:55) ----
    // ملف واحد على الـCDN فيه المرايا والمفتاح مع بعض: {"vm":{file:[urls]},"vk":{"k":base64}}
    // طلب واحد بدل قراءتين Firestore على المسار الحرج، والفايرستور احتياطي بس بعد فشل أو مهلة.
    const val STATIC_K = "https://filmko-main.web.app/cat/k/"
    class StaticDoc(val vm: org.json.JSONObject?, val key: ByteArray?)
    private val staticCache = ConcurrentHashMap<String, StaticDoc>()
    private val staticFail = java.util.Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    fun staticDoc(id: String): StaticDoc? {
        staticCache[id]?.let { return it }
        if (staticFail.contains(id)) return null
        var c: java.net.HttpURLConnection? = null
        return try {
            c = (java.net.URL(STATIC_K + id + ".json").openConnection() as java.net.HttpURLConnection).apply {
                connectTimeout = 2500
                readTimeout = 2500
                requestMethod = "GET"
                useCaches = true
                setRequestProperty("Accept", "application/json")
            }
            if (c.responseCode != 200) {
                staticFail.add(id)
                null
            } else {
                val body = c.inputStream.bufferedReader().use { it.readText() }
                val j = org.json.JSONObject(body)
                val vm = j.optJSONObject("vm")
                val ks = j.optJSONObject("vk")?.optString("k").orEmpty()
                val kb = if (ks.isNotEmpty()) Base64.decode(ks, Base64.NO_WRAP) else null
                val d = StaticDoc(vm, if (kb != null && kb.size == 32) kb else null)
                if (d.vm != null || d.key != null) staticCache[id] = d else staticFail.add(id)
                d
            }
        } catch (e: Exception) {
            null
        } finally {
            try { c?.disconnect() } catch (_: Exception) {}
        }
    }

    fun mirrors(id: String, name: String): List<String> {
        // كاش بس: ممنوع أي شبكة هنا (بتتنادى من الواجهة على الخيط الرئيسي) - الجلب في mirrorsSync/keySync
        staticCache[id]?.vm?.optJSONArray(name.replace(Regex("[^A-Za-z0-9]"), "_"))?.let { arr ->
            val r = (0 until arr.length()).mapNotNull { i -> arr.optString(i).takeIf { it.isNotBlank() }?.let(::direct)?.takeIf { u -> u.isNotBlank() } }
            if (r.isNotEmpty()) return r
        }
        val d = GhStore.doc("vmirrors/$id")
        val l = d.get(name.replace(Regex("[^A-Za-z0-9]"), "_")) as? List<*> ?: return emptyList()
        return l.mapNotNull { (it as? String)?.let(::direct)?.takeIf { u -> u.isNotBlank() } }
    }

    /** نفس mirrors لكن بيقرا من السيرفر وقت التشغيل (من خيط خلفية بس) بدل الكاش اللي ممكن يكون فاضي أو قديم. لو النت وقع بيرجع للكاش. */
    fun mirrorsSync(id: String, name: String): List<String> {
        val k = name.replace(Regex("[^A-Za-z0-9]"), "_")
        // فايرستور أولاً (عادل 6:22) بمهلة 1.5 ثانية، والملف الثابت احتياطي بعدها
        if (!Repo.fsDown) {
            try {
                val s = Tasks.await(Repo.db.collection("vmirrors").document(id).get(), 1500, TimeUnit.MILLISECONDS)
                val l = s.get(k) as? List<*>
                if (l != null) {
                    val r = l.mapNotNull { (it as? String)?.let(::direct)?.takeIf { u -> u.isNotBlank() } }
                    if (r.isNotEmpty()) return r
                }
            } catch (e: Exception) { Repo.noteErr(e) }
        }
        // الثابت: طلب واحد على الـCDN (المفتاح بيتخزن من نفس الرد في keySync)
        staticDoc(id)?.vm?.optJSONArray(k)?.let { arr ->
            val r = (0 until arr.length()).mapNotNull { i -> arr.optString(i).takeIf { it.isNotBlank() }?.let(::direct)?.takeIf { u -> u.isNotBlank() } }
            if (r.isNotEmpty()) return r
        }
        if (Repo.fsDown) return emptyList()
        try {
            val s = Tasks.await(Repo.db.collection("vmirrors").document(id).get(), 8, TimeUnit.SECONDS)
            val l = s.get(k) as? List<*>
            if (l != null) {
                val r = l.mapNotNull { (it as? String)?.let(::direct)?.takeIf { u -> u.isNotBlank() } }
                if (r.isNotEmpty()) return r
            }
        } catch (e: Exception) { Repo.noteErr(e) }
        return mirrors(id, name)
    }

    // يُستدعى من خيوط الخلفية فقط (تحميل / مشغل / تسخين). المفتاح بيتخزّن في الذاكرة طول عمر العملية،
    // وFirestore نفسه بيحتفظ بنسخة محلية فبيشتغل حتى لو النت قطع بعد أول مرة.
    fun keySync(id: String): ByteArray? {
        keys[id]?.let { return it }
        // فايرستور أولاً (عادل 6:22) بمهلة 1.5 ثانية
        if (!Repo.fsDown) {
            try {
                val snap = Tasks.await(Repo.db.collection("vkeys").document(id).get(), 1500, TimeUnit.MILLISECONDS)
                val k = snap.getString("k")?.let { Base64.decode(it, Base64.NO_WRAP) }
                if (k != null && k.size == 32) { keys[id] = k; return k }
            } catch (e: Exception) { Repo.noteErr(e) }
        }
        // الثابت: نفس الملف اللي فيه المرايا، من غير أي قراءة Firestore
        staticDoc(id)?.key?.let { keys[id] = it; return it }
        if (Repo.fsDown) return null
        return try {
            val snap = Tasks.await(Repo.db.collection("vkeys").document(id).get(), 20, TimeUnit.SECONDS)
            val k = snap.getString("k")?.let { Base64.decode(it, Base64.NO_WRAP) }
            if (k != null && k.size == 32) {
                keys[id] = k
                k
            } else null
        } catch (e: Exception) {
            Repo.noteErr(e)
            null
        }
    }

    private fun hmac(k: ByteArray, s: String): ByteArray {
        val m = Mac.getInstance("HmacSHA256")
        m.init(SecretKeySpec(k, "HmacSHA256"))
        return m.doFinal(s.toByteArray(Charsets.UTF_8))
    }

    // شفرة جاهزة لفك الملف ابتداءً من موضع pos (بدون قراءة اللي قبله)
    fun cipherAt(master: ByteArray, name: String, pos: Long): Cipher {
        val fk = hmac(master, "k|$name")
        val iv = hmac(master, "i|$name").copyOf(16)
        var blk = pos / 16
        var i = 15
        while (i >= 0 && blk != 0L) {
            val s = (iv[i].toInt() and 0xFF) + (blk and 0xFFL).toInt()
            iv[i] = s.toByte()
            blk = (blk ushr 8) + (s ushr 8).toLong()
            i--
        }
        val c = Cipher.getInstance("AES/CTR/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(fk, "AES"), IvParameterSpec(iv))
        val off = (pos % 16).toInt()
        if (off > 0) c.update(ByteArray(off))
        return c
    }

    // فك في نفس المصفوفة (CTR: التشفير والفك نفس العملية). لو الشفرة رجّعت أقل من المطلوب نوقف بدل ما نفسد الفيديو بصمت.
    fun apply(c: Cipher, b: ByteArray, off: Int, n: Int) {
        val out = c.update(b, off, n, b, off)
        if (out != n) throw IOException("flk: cipher short ($out/$n)")
    }

    // لفك مجال صغير (التسخين المسبق). لو مفيش مفتاح يرجّع null.
    fun decryptRange(url: String, pos: Long, data: ByteArray): ByteArray? {
        val r = ref(url) ?: return data
        val k = keySync(r.id) ?: return null
        val c = cipherAt(k, r.name, pos)
        apply(c, data, 0, data.size)
        return data
    }
}

// مصدر بيانات بيلفّ الكاش/الشبكة: الكاش على القرص بيفضل مشفّر، والفك بيحصل في الذاكرة فقط وقت القراءة.
class FlkDataSource(private val upstream: DataSource) : DataSource {
    private var cipher: Cipher? = null
    // حالة التبديل أثناء التشغيل: المصدر الحالي (0 = الأساسي) والموضع المقروء
    private var spec: DataSpec? = null
    private var fref: Flk.Ref? = null
    private var fmaster: ByteArray? = null
    private var consumed = 0L
    private var curIdx = 0
    private var switches = 0
    private var slowHits = 0
    private var cands: List<String> = emptyList()

    /** يبدّل لمصدر تاني من نفس الموضع (نفس المفتاح). false لو مفيش بديل أو استنفدنا المحاولات */
    private fun switchSource(): Boolean {
        val sp = spec ?: return false; val r = fref ?: return false; val mk = fmaster ?: return false
        if (cands.size < 2 || switches >= cands.size * 2) return false
        switches++
        val pos = sp.position + consumed
        for (step in 1 until cands.size) {
            val i = (curIdx + step) % cands.size
            try {
                try { upstream.close() } catch (_: Exception) {}
                val len = if (sp.length == androidx.media3.common.C.LENGTH_UNSET.toLong()) sp.length else sp.length - consumed
                upstream.open(sp.buildUpon().setUri(Uri.parse(cands[i])).setPosition(pos).setLength(len).setKey(sp.key ?: sp.uri.toString()).build())
                cipher = Flk.cipherAt(mk, r.name, pos)
                curIdx = i; slowHits = 0
                return true
            } catch (_: Exception) { }
        }
        return false
    }

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val r = Flk.ref(dataSpec.uri.toString())
        if (r == null) {
            cipher = null
            return upstream.open(dataSpec)
        }
        val master = Flk.keySync(r.id) ?: throw IOException("flk: no key")
        spec = dataSpec; fref = r; fmaster = master; consumed = 0L; curIdx = 0; switches = 0; slowHits = 0
        cands = Storage.byLatency(Flk.srcs(dataSpec.uri.toString()) + Flk.mirrorsSync(r.id, r.name))
        val len = try {
            upstream.open(if (cands.first() == dataSpec.uri.toString()) dataSpec else dataSpec.buildUpon().setUri(Uri.parse(cands.first())).setKey(dataSpec.key ?: dataSpec.uri.toString()).build())
        } catch (e: IOException) {
            Storage.markBad(cands.first())
            // المصدر الأول وقع أو بطيء: جرّب باقي الروابط بالترتيب (نفس المفتاح)
            var opened = -1L
            curIdx = 0
            for (m in cands.drop(1)) {
                try {
                    try { upstream.close() } catch (_: Exception) {}
                    opened = upstream.open(dataSpec.buildUpon().setUri(Uri.parse(m)).setKey(dataSpec.key ?: dataSpec.uri.toString()).build())
                    curIdx = cands.indexOf(m).coerceAtLeast(0)
                    break
                } catch (e2: IOException) {
                }
            }
            if (opened == -1L) throw e
            opened
        }
        try {
            cipher = Flk.cipherAt(master, r.name, dataSpec.position)
        } catch (e: Exception) {
            upstream.close()
            throw IOException("flk: cipher init", e)
        }
        return len
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val t0 = android.os.SystemClock.elapsedRealtime()
        val n = try {
            upstream.read(buffer, offset, length)
        } catch (e: IOException) {
            // انقطاع أثناء التشغيل: بدّل لمصدر تاني من نفس الموضع من غير ما المشاهد يلاحظ
            if (cipher != null && switchSource()) return read(buffer, offset, length)
            throw e
        }
        val c = cipher
        if (n > 0 && c != null) {
            Flk.apply(c, buffer, offset, n)
            consumed += n
            // قراءة بطيئة جدًا (أكتر من 6 ثواني للقراءة الواحدة) مرتين ورا بعض: جرّب مصدر أسرع للقراءات الجاية
            if (android.os.SystemClock.elapsedRealtime() - t0 > 6000L) { if (++slowHits >= 2) switchSource() } else slowHits = 0
        }
        return n
    }

    override fun getUri(): Uri? = upstream.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() {
        cipher = null
        upstream.close()
    }
}

class FlkDataSourceFactory(private val upstream: DataSource.Factory) : DataSource.Factory {
    override fun createDataSource(): DataSource = FlkDataSource(upstream.createDataSource())
}
