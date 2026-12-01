@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.filmko.app

import android.net.Uri
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.common.C
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

// =====================================================================
//  أجزاء تليجرام
//  - الملف الكبير بيتقسم على تليجرام لأجزاء 18MB، والمرجع في القاعدة بيبقى:
//        tg://<chat>/<n>:<file_id1>,<file_id2>,...
//  - الووركر بيحل المرجع ويرجّع إما تحويل (302) لملف واحد، أو JSON: {"parts":[urls],"sizes":[bytes],"n":k}
//  - هنا بنقرا الملف كأنه ملف واحد: أي موضع (position) بيتحوّل للجزء الصح + إزاحة جوّاه،
//    والقفز (seek) بين الأجزاء بيشتغل من غير ما المشاهد يحس.
// =====================================================================
object TgParts {
    private const val TTL = 40 * 60_000L          // لينكات تليجرام نفسها صالحة حوالي ساعة
    private const val MAX_CACHE = 32

    class Res(val parts: List<String>, val sizes: LongArray) {
        val total: Long = sizes.sum()
    }

    private val memo = ConcurrentHashMap<String, Pair<Long, Res>>()
    private val noRedirect by lazy {
        Net.client.newBuilder().followRedirects(false).followSslRedirects(false).build()
    }

    /** رابط حل مرجع tg:// من الووركر (مش رابط الملف نفسه) */
    fun isResolve(u: Uri): Boolean {
        val r = u.getQueryParameter("ref") ?: return false
        return r.startsWith("tg://") && (u.host ?: "").contains("workers.dev")
    }

    fun forget(ref: String) { memo.remove(ref) }

    /** حجم الجزء اللي بيكتبه ext_lib.sh (split -b 18874368) */
    const val PART = 18_874_368L

    /**
     * حل المرجع. بيرجّع أجزاء بأحجامها، أو null لو المرجع مش صالح.
     * - مرجع متعدد الأجزاء tg://<chat>/<n>:<fid1>,<fid2>,... : بنحل كل جزء لوحده من الووركر
     *   (الووركر الحالي بيرد 302 لكل file_id)، وحجم الجزء الأخير بيتقاس بـHEAD، والباقي بحجم ثابت.
     * - غير كده: طلب واحد زي الأول (302 لملف واحد، أو JSON لو الووركر بقى بيرجّعه).
     */
    fun resolve(resolveUrl: String): Res? {
        val u = Uri.parse(resolveUrl)
        val ref = u.getQueryParameter("ref") ?: return null
        val now = System.currentTimeMillis()
        memo[ref]?.let { if (now - it.first < TTL) return it.second }
        val res = multiRef(ref, u.getQueryParameter("t") ?: "") ?: singleUrl(resolveUrl)
        if (res != null) {
            if (memo.size > MAX_CACHE) memo.clear()
            memo[ref] = now to res
        }
        return res
    }

    private fun b64(s: String): String = java.net.URLEncoder.encode(s, "UTF-8")

    private fun workerUrl(ref: String, tok: String): String =
        Flk.RESOLVER + b64(ref) + "&t=" + b64(tok)

    /** مرجع متعدد الأجزاء: كل جزء بيتحل لوحده، والحجم الكلي = ثابت × (n-1) + حجم الأخير */
    private fun multiRef(ref: String, tok: String): Res? {
        val seg = ref.substringAfterLast('/')
        val m = Regex("^(\\d+):(.+)$").find(seg) ?: return null
        val n = m.groupValues[1].toIntOrNull() ?: return null
        val fids = m.groupValues[2].split(",").map { it.trim() }.filter { it.isNotEmpty() }
        if (n < 2 || fids.size < 2) return null
        val chat = ref.removePrefix("tg://").substringBefore('/')
        val urls = fids.map { workerUrl("tg://" + chat + "/" + it, tok) }
        // حجم الجزء الأخير: نحل رابطه ثم HEAD عليه
        val lastUrl = try {
            val req = Request.Builder().url(urls.last()).header("User-Agent", Net.UA).get().build()
            noRedirect.newCall(req).execute().use { r ->
                if (r.code in 300..399) r.header("Location") else null
            }
        } catch (e: Exception) { null } ?: return null
        val lastSize = headSize(lastUrl)
        if (lastSize <= 0) return null
        val sizes = LongArray(urls.size) { i -> if (i == urls.size - 1) lastSize else PART }
        return Res(urls, sizes)
    }

    /** الطريقة القديمة: طلب واحد على رابط الووركر — 302 لملف واحد، أو JSON بأجزاء */
    private fun singleUrl(resolveUrl: String): Res? {
        val req = Request.Builder().url(resolveUrl).header("User-Agent", Net.UA).get().build()
        return try {
            noRedirect.newCall(req).execute().use { r ->
                when {
                    r.code in 300..399 -> r.header("Location")?.takeIf { it.isNotBlank() }?.let { single(it) }
                    r.code == 200 -> {
                        val body = r.body?.string() ?: ""
                        if (body.trimStart().startsWith("{")) multi(body) else null
                    }
                    else -> null
                }
            }
        } catch (e: Exception) { null }
    }

    private fun single(url: String): Res? = try {
        Res(listOf(url), longArrayOf(headSize(url)))
    } catch (e: Exception) { null }

    private fun multi(body: String): Res? {
        return try {
            val j = JSONObject(body)
            val pa = j.optJSONArray("parts") ?: return null
            val parts = (0 until pa.length()).map { pa.getString(it) }
            if (parts.isEmpty()) return null
            val sa = j.optJSONArray("sizes")
            val sizes = LongArray(parts.size) { i ->
                val v = sa?.optLong(i, -1L) ?: -1L
                if (v > 0) v else headSize(parts[i])
            }
            if (sizes.any { it <= 0 }) null else Res(parts, sizes)
        } catch (e: Exception) { null }
    }

    private fun headSize(url: String): Long = try {
        val req = Request.Builder().url(url).header("User-Agent", Net.UA).head().build()
        noRedirect.newCall(req).execute().use { r ->
            r.header("Content-Length")?.toLongOrNull() ?: -1L
        }
    } catch (e: Exception) { -1L }
}

/** مصدر بيانات بيركّب أجزاء تليجرام في مسار واحد متصل. أي رابط تاني بيعدّي للداخل زي ما هو. */
class TgDataSource(private val inner: DataSource) : DataSource {
    private var res: TgParts.Res? = null
    private var idx = 0
    private var posInPart = 0L
    private var remaining = 0L
    private var opened = false

    override fun addTransferListener(transferListener: TransferListener) {
        inner.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        res = null; idx = 0; posInPart = 0L; remaining = 0L; opened = false
        if (!TgParts.isResolve(dataSpec.uri)) return inner.open(dataSpec)
        val r = TgParts.resolve(dataSpec.uri.toString()) ?: throw IOException("tg: resolve failed")
        if (r.parts.size < 2) return inner.open(dataSpec)   // ملف واحد: التحويل بيتكفّل بيه
        val start = dataSpec.position.coerceAtLeast(0L)
        if (r.total in 1 until start) throw IOException("tg: position past end")
        res = r
        val want = if (dataSpec.length == C.LENGTH_UNSET.toLong()) r.total - start else dataSpec.length
        remaining = want
        var i = 0
        var acc = 0L
        while (i < r.parts.size && acc + r.sizes[i] <= start) { acc += r.sizes[i]; i++ }
        if (i >= r.parts.size) throw IOException("tg: part not found")
        idx = i; posInPart = start - acc
        openPart(dataSpec, posInPart, minOf(remaining, r.sizes[idx] - posInPart))
        opened = true
        return remaining
    }

    private fun openPart(base: DataSpec, off: Long, len: Long) {
        val r = res ?: return
        inner.open(
            base.buildUpon()
                .setUri(Uri.parse(r.parts[idx]))
                .setPosition(off)
                .setLength(if (len > 0) len else C.LENGTH_UNSET.toLong())
                .build()
        )
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val r = res ?: return inner.read(buffer, offset, length)
        if (remaining <= 0) return C.RESULT_END_OF_INPUT
        while (true) {
            val n = inner.read(buffer, offset, minOf(length.toLong(), remaining).toInt())
            if (n > 0) {
                remaining -= n
                return n
            }
            // خلص الجزء الحالي: نكمّل من اللي بعده من غير ما نرجّع -1 للمشغل
            if (idx + 1 >= r.parts.size || remaining <= 0) return C.RESULT_END_OF_INPUT
            idx++
            try { inner.close() } catch (_: Exception) {}
            openPart(DataSpec.Builder().setUri(Uri.parse(r.parts[idx])).build(), 0L, minOf(remaining, r.sizes[idx]))
        }
    }

    override fun getUri(): Uri? = inner.uri

    override fun getResponseHeaders(): Map<String, List<String>> = inner.responseHeaders

    override fun close() {
        res = null; opened = false; remaining = 0L
        inner.close()
    }
}

class TgDataSourceFactory(private val upstream: DataSource.Factory) : DataSource.Factory {
    override fun createDataSource(): DataSource = TgDataSource(upstream.createDataSource())
}
