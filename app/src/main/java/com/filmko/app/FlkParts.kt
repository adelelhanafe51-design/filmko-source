@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.filmko.app

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.google.android.gms.tasks.Tasks
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher

// =====================================================================
//  فيلم مقسوم على أكتر من بوت تلجرام: التطبيق بيقراه كملف واحد متصل.
//  البايبلاين بيكتب في vmirrors/{id} حقل "<name>__parts" = ["<size>|<ref>", ...] بالترتيب،
//  وكل جزء بيتحل لوحده عن طريق الووركر (نفس /resolve الموجود)، فمفيش أي تغيير على السيرفر.
//  القراءة بتوصل الأجزاء ورا بعض من غير ملف وسيط، وفك التشفير شغّال على طول الملف المتصل
//  (CTR: الموضع بيتحسب على الإجمالي، فالقفز لأي مكان بيفتح الجزء الصح من غير قراءة اللي قبله).
// =====================================================================
object FlkParts {
    class P(val size: Long, val ref: String) {
        @Volatile var url: String = Flk.direct(ref)
        fun ok() = url.isNotBlank()
    }

    private val cache = ConcurrentHashMap<String, List<P>>()

    fun field(name: String) = name.replace(Regex("[^A-Za-z0-9]"), "_") + "__parts"

    private fun parse(l: List<*>?): List<P> {
        if (l == null) return emptyList()
        val out = ArrayList<P>(l.size)
        for (e in l) {
            val s = (e as? String) ?: continue
            val i = s.indexOf('|')
            if (i <= 0) continue
            val sz = s.substring(0, i).trim().toLongOrNull() ?: continue
            val ref = s.substring(i + 1).trim()
            if (sz <= 0 || ref.isBlank()) continue
            out.add(P(sz, ref))
        }
        return out
    }

    /** أجزاء الفيديو بالترتيب. كاش في الذاكرة، وقراءة من السيرفر على خيط خلفي فقط. */
    fun loadSync(id: String, name: String): List<P> {
        val k = "$id|$name"
        cache[k]?.let { return it }
        // أسماء الحقول مش متطابقة في كل الكتابات القديمة: بندوّر بالشكلين (بالامتداد ومن غيره)
        val base = name.removeSuffix(".flk")
        val cands = linkedSetOf(field(name), field(base), base.replace('-', '_') + "__parts")
        try {
            val s = Tasks.await(Repo.db.collection("vmirrors").document(id).get(), 8, TimeUnit.SECONDS)
            for (f in cands) {
                val l = parse(s.get(f) as? List<*>)
                if (l.isNotEmpty()) { cache[k] = l; return l }
            }
        } catch (_: Exception) {}
        return emptyList()
    }

    fun total(parts: List<P>): Long {
        var t = 0L
        for (p in parts) t += p.size
        return t
    }

    /** موضع في الملف المتصل -> (رقم الجزء، الموضع جواه) */
    fun indexAt(parts: List<P>, pos: Long): Pair<Int, Long> {
        var p = pos.coerceAtLeast(0L)
        for (i in parts.indices) {
            if (p < parts[i].size) return i to p
            p -= parts[i].size
        }
        val last = parts.size - 1
        return last to parts[last].size
    }
}

// مصدر بيانات بيقرا الأجزاء كملف واحد. لو الفيديو مش مقسوم بيرجع لمصدر التحميل العادي.
class FlkAutoDataSource(private val upstream: DataSource) : DataSource {
    private var partsDs: FlkPartsDataSource? = null
    private var plain: FlkDataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val r = Flk.ref(dataSpec.uri.toString())
        val ps = if (r != null) FlkParts.loadSync(r.id, r.name) else emptyList()
        return if (ps.isNotEmpty()) {
            val d = FlkPartsDataSource(upstream, ps, r!!)
            partsDs = d
            d.open(dataSpec)
        } else {
            val d = FlkDataSource(upstream)
            plain = d
            d.open(dataSpec)
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        partsDs?.read(buffer, offset, length) ?: plain?.read(buffer, offset, length) ?: -1

    override fun getUri(): Uri? = partsDs?.uri ?: plain?.uri
    override fun getResponseHeaders(): Map<String, List<String>> =
        partsDs?.responseHeaders ?: plain?.responseHeaders ?: emptyMap()

    override fun close() {
        try { partsDs?.close() } catch (_: Exception) {}
        try { plain?.close() } catch (_: Exception) {}
        partsDs = null; plain = null
        upstream.close()
    }
}

class FlkPartsDataSource(
    private val upstream: DataSource,
    private val parts: List<FlkParts.P>,
    private val r: Flk.Ref
) : DataSource {
    private var idx = 0
    private var inPart = 0L
    private var curLen = 0L
    private var cipher: Cipher? = null
    private var total = 0L

    private fun openPart(i: Int, off: Long) {
        if (i >= parts.size) throw IOException("flk: part $i out of range")
        val p = parts[i]
        if (!p.ok()) throw IOException("flk: part ${i + 1} has no link")
        try { upstream.close() } catch (_: Exception) {}
        idx = i; inPart = off
        val len = p.size - off
        val got = try {
            upstream.open(DataSpec.Builder().setUri(Uri.parse(p.url)).setPosition(off).setLength(len).setKey(p.url).build())
        } catch (e: IOException) {
            throw IOException("flk: part ${i + 1} failed", e)
        }
        curLen = if (got > 0) got else len
    }

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val mk = Flk.keySync(r.id) ?: throw IOException("flk: no key")
        total = FlkParts.total(parts)
        val pos = dataSpec.position.coerceIn(0L, total)
        val (i, off) = FlkParts.indexAt(parts, pos)
        cipher = Flk.cipherAt(mk, r.name, pos)
        openPart(i, off)
        val left = total - pos
        val want = if (dataSpec.length == C.LENGTH_UNSET.toLong()) left else minOf(dataSpec.length, left)
        return want
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        var filled = 0
        while (filled < length) {
            if (inPart >= curLen) {
                if (idx + 1 >= parts.size) break
                openPart(idx + 1, 0L)
            }
            val want = minOf(length - filled, (curLen - inPart).toInt())
            if (want <= 0) break
            val n = try {
                upstream.read(buffer, offset + filled, want)
            } catch (e: IOException) {
                // جزء وقع في النص: جرّب الجزء اللي بعده من أوله بدل ما نقف للمشاهد
                if (idx + 1 < parts.size) { openPart(idx + 1, 0L); continue } else throw e
            }
            if (n < 0) {
                if (idx + 1 < parts.size) { openPart(idx + 1, 0L); continue } else break
            }
            if (n > 0) {
                cipher?.let { Flk.apply(it, buffer, offset + filled, n) }
                filled += n; inPart += n
            }
        }
        return if (filled == 0) C.RESULT_END_OF_INPUT else filled
    }

    override fun getUri(): Uri? = upstream.uri
    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() {
        cipher = null
        upstream.close()
    }
}
