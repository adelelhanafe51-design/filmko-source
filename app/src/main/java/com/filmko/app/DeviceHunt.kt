package com.filmko.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * بحث التهيئة على الجهاز: نفس منطق link_hunter.py بس من موبايل المستخدم، فطلباته
 * بتعدي كزيارة متصفح عادية والمواقع اللي بتبلوك آي بي السيرفرات بترد هنا.
 * بيكتب state=found في prepjob (نفس عقد الـhunter) والسيرفر يكمل التحقق والكارت والدورة.
 * ممنوع تجاوز حماية: لو الموقع رجّع تحدي بنسجله بوضوح ونتخطاه.
 */
object DeviceHunt {
    data class Link(val u: String, val q: Int, val s: Int, val e: Int)

    /** حالة المهمة الواحدة: مصدر الصفحات + اللوج. مش حالة عامة، عشان مهمتين ما يتلخبطوش. */
    /** نتيجة مسار البوابة: اللينكات المباشرة (لو ظهرت) + آخر صفحة بوابة اتقرت (HTML والرابط) */
    class GateResult(val links: List<String>, val html: String = "", val url: String = "")

    class Ctx(val render: (suspend (String) -> Rendered)?, val log: MutableList<String>, val gate: (suspend (String) -> GateResult)? = null,
              val onPage: ((String, String, String) -> Unit)? = null,
              val click: (suspend (String) -> Rendered)? = null) {
        @Volatile var note: String = ""
    }

    private val VIDRX by lazy { Regex("""https?://[^\s"'<>]+?\.(?:mp4)(?:\?[^\s"'<>]*)?""", RegexOption.IGNORE_CASE) }
    // نمط لينك التحميل اللي اتلقى بإيد المستخدم: .../uploads/...mp4?dl=1 على نطاق cimanowtv، حتى لو الصفحة كاتباه بشرطات مهروبة أو من غير بروتوكول
    private val REVARX by lazy { Regex("""(?:https?:)?//[A-Za-z0-9.-]*cimanowtv\.com/uploads/[^\s"'<>\\]+?\.mp4(?:\?[^\s"'<>\\]*)?""", RegexOption.IGNORE_CASE) }
    private val ITEMRX by lazy { Regex("""<item>(.*?)</item>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)) }
    private val TTLRX by lazy { Regex("""<title>\s*(?:<!\[CDATA\[)?(.*?)(?:\]\]>)?\s*</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)) }
    private val LINKRX by lazy { Regex("""<link>\s*(?:<!\[CDATA\[)?\s*(https?://[^<\s\]]+)""", RegexOption.IGNORE_CASE) }
    private val LOCRX by lazy { Regex("""<loc>\s*(https?://[^<\s]+)\s*</loc>""", RegexOption.IGNORE_CASE) }
    private val QRX by lazy { Regex("""(1080|720|480|360|240)\s*p?""", RegexOption.IGNORE_CASE) }
    private val ARX by lazy { Regex("""<a[^>]+href=["']([^"']+)["'][^>]*>(.*?)</a>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)) }
    private val TAGRX by lazy { Regex("<[^>]+>") }
    private val ALTRX by lazy { Regex("""alt=["']([^"']+)["']""") }
    private val SUBRX by lazy { Regex("(حلقه|حلقة|episode|ep\b|مشاهده|مشاهدة|شاهد|watch|تحميل|download|موسم|season|جزء|part\b)", RegexOption.IGNORE_CASE) }
    private val SUBHRX by lazy { Regex("/(episode|ep|watch|download)[/-]", RegexOption.IGNORE_CASE) }
    private val SEARX by lazy { Regex("""(?:موسم|season)\s*(\d+)""", RegexOption.IGNORE_CASE) }
    private val EPRX by lazy { Regex("""(?:حلقه|حلقة|episode|ep)\s*(\d+)""", RegexOption.IGNORE_CASE) }
    private val HARAKAT by lazy { Regex("[ً-ْٰ]") }
    private val METAREF by lazy { listOf(
        Regex("""<meta[^>]+http-equiv=["']?refresh["']?[^>]*content=["'][^"']*url=([^"'>]+)""", RegexOption.IGNORE_CASE),
        Regex("""<meta[^>]+content=["'][^"']*url=([^"'>]+)["'][^>]*http-equiv=["']?refresh""", RegexOption.IGNORE_CASE)) }
    private val JSREPL by lazy { Regex("""location\.replace\(\s*["']([^"']+)["']""") }
    private val JSLOC by lazy { Regex("""(?:window\.)?location(?:\.href)?\s*=\s*["']([^"']+)["']""") }
    private val CONTLBL by lazy { Regex("(متابعة|استمرار|استمر|اضغط هنا|تخطي|تجاوز|اضغط للمشاهده|اضغط للمشاهدة|continue|click here|skip|proceed|go to)", RegexOption.IGNORE_CASE) }
    private val CHALLENGE = listOf("just a moment", "cf-chl", "cf-turnstile", "challenge-platform", "attention required", "verify you are human")
    private val FORMRX by lazy { Regex("""<form[^>]+action=["']([^"']+)["']""", RegexOption.IGNORE_CASE) }
    private val INPRX by lazy { Regex("""<input[^>]+name=["'](q|s|search|query|keyword|keys)["']""", RegexOption.IGNORE_CASE) }
    // رابط البوابة اللي على صفحة العنوان: loadon/?link=<base64> وبيفك لرابط /watching/
    private val LOADONRX by lazy { Regex("""freex2line\.online/loadon/\?link=([^"'<>\s&]+)""", RegexOption.IGNORE_CASE) }
    // نفس الرابط بس مطلق (بالهوست كامل) — ده اللي بيتفتح بالحرف زي ما الزرار بينتجه
    private val LOADONABS by lazy { Regex("""https?://[^\s"'<>]*?freex2line\.online/loadon/\?link=[^\s"'<>&]+""", RegexOption.IGNORE_CASE) }
    // مدخل سيرفر jetload: jetload.top/Jetloadon4/?link=<base64> — الباراميتر بيفك لرابط mp4 مباشر على CDN
    private val JETRX by lazy { Regex("""https?://[A-Za-z0-9.-]*jetload\.[a-z]{2,6}/[^\s"'<>]*?[?&]link=([A-Za-z0-9_\-=%]+)""", RegexOption.IGNORE_CASE) }
    private val JETANY by lazy { Regex("""https?://[A-Za-z0-9.-]*jetload\.[a-z]{2,6}/[^\s"'<>\\]+""", RegexOption.IGNORE_CASE) }
    // سيرفر vk: vk.com/video… أو vk.ru/doc… (زي اللي بيطلع من الجهاز)
    private val VKRX by lazy { Regex("""https?://(?:vk\.(?:com|ru)|vkvideo\.ru)/(?:video|doc)[^\s"'<>\\]*""", RegexOption.IGNORE_CASE) }
    // صفحة تالية محتملة على نفس الموقع (هدف زرار التحميل المخفي أو رابط مشاهدة)
    private val HOPRX by lazy { Regex("""https?://[A-Za-z0-9.-]*cimanow[A-Za-z0-9.-]*/[^\s"'<>\\]*""", RegexOption.IGNORE_CASE) }
    private const val MIN_BYTES = 5_000_000L
    private const val MIN_MS = 60_000L
    private const val UA = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    private val ABSURLRX by lazy { Regex("""https?://[^\s"'<>\\]+""", RegexOption.IGNORE_CASE) }
    private val SIGNRX by lazy { Regex("""/(signin|sign-in|login|log-in|auth)(/|[?#]|$)""", RegexOption.IGNORE_CASE) }

    private fun norm(s: String): String {
        var t = HARAKAT.replace(s, "")
        t = t.replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا').replace('ة', 'ه').replace('ى', 'ي')
        // بدون regex: (?U) مش مدعوم في ICU بتاع أندرويد 8 — حرف بحرف أضمن
        val sb = StringBuilder(t.length)
        for (ch in t) sb.append(if (Character.isLetterOrDigit(ch) || ch.isWhitespace()) ch.lowercase() else ' ')
        return sb.toString()
    }

    private fun words(s: String): Set<String> =
        norm(s).split(Regex("\\s+")).filter { it.isNotBlank() }.toSet()

    private fun sim(a: String, b: String): Double {
        val x = words(a); val y = words(b)
        if (x.isEmpty() || y.isEmpty()) return 0.0
        return x.intersect(y).size.toDouble() / x.union(y).size
    }

    private fun isMatch(label: String, href: String, name: String): Boolean {
        if (sim(label, name) >= 0.5) return true
        val want = words(name)
        if (want.isEmpty()) return false
        val slug = try { URLDecoder.decode(URL(href).path ?: "", "UTF-8") } catch (_: Exception) { href }
        val have = words(label + " " + slug.replace('-', ' ').replace('/', ' '))
        return want.intersect(have).size.toDouble() / want.size >= 0.7
    }

    /**
     * يقصّ صفحة HTML عشان تدخل في مستند Firestore (الحد 1MB): أول 40 ألف حرف
     * + كل مقطع حوالين علامة لينك (تحميل/download/mp4/بوابة) لحد السقف.
     */
    fun capHtml(html: String?, limit: Int = 150_000): String {
        val h = html ?: return ""
        if (h.isBlank()) return ""
        if (h.length <= limit) return h
        val marks = listOf("download", "تحميل", ".mp4", "downloadbtn", "freex2line", "watching", "bysetayico", "cimanowtv", "uploads/", "api/videos")
        val low = h.lowercase()
        val sb = StringBuilder(h.take(40_000))
        var endOfLast = 40_000
        for (m in marks) {
            var i = low.indexOf(m)
            var n = 0
            while (i >= 0 && n < 20 && sb.length < limit) {
                val at = i.coerceIn(0, (h.length - 1).coerceAtLeast(0))
                val st = (at - 2000).coerceAtLeast(0)
                val en = (at + 2000).coerceAtMost(h.length)
                if (st >= endOfLast) {
                    sb.append("\n<!-- مقطع -->\n")
                    sb.append(h.substring(st, en))
                    endOfLast = en
                }
                i = low.indexOf(m, i + 1)
                n++
            }
        }
        return if (sb.length <= limit) sb.toString() else sb.substring(0, limit)
    }

    /** نتيجة جلسة الجهاز: HTML + حالة الحماية + الرابط النهائي اللي الصفحة استقرت عليه */
    class Rendered(val html: String?, val challenged: Boolean, val captcha: Boolean, val finalUrl: String?,
                   val nav: List<String> = emptyList(), val how: String = "", val links: List<String> = emptyList())

    /** نوع التحويل من الرابط المطلوب للرابط اللي استقر عليه: ميتا في الصفحة، جافاسكربت، ولا 30x من السيرفر */
    fun redirectKind(html: String, landed: String, want: String): String {
        if (landed.isBlank() || want.isBlank() || landed.trimEnd('/') == want.trimEnd('/')) return "none"
        val key = landed.substringAfter("://").trimEnd('/').substringAfter('/').take(20)
        if (key.isBlank()) return "30x"
        try {
            for (rx in METAREF) for (m in rx.findAll(html)) if (m.groupValues[1].contains(key)) return "meta"
            for (m in JSREPL.findAll(html)) if (m.groupValues[1].contains(key)) return "js"
            for (m in JSLOC.findAll(html)) if (m.groupValues[1].contains(key)) return "js"
        } catch (_: Throwable) {}
        return "30x"
    }



    private class Page(val url: String, val html: String, val challenged: Boolean, val links: List<String> = emptyList())

    /** ترتيب السيرفرات المتفق عليه: jetload، vk، وبعدهم Filesunny-play، Bysetayico، Streamhls، Forafile، Frdl */
    fun srvRank(u: String): Int {
        val x = u.lowercase()
        return when {
            x.contains("jetload") -> 0
            x.contains("vk.com") || x.contains("vk.ru") || x.contains("vkuser") || x.contains("vkvideo") -> 1
            x.contains("filesunny") -> 2
            x.contains("bysetayico") -> 3
            x.contains("streamhls") -> 4
            x.contains("forafile") -> 5
            x.contains("frdl") -> 6
            x.contains("reva.") -> 7
            else -> 8
        }
    }

    private fun resolveHop(from: String, raw: String): String? {
        val t = raw.trim().replace("&amp;", "&")
        if (t.startsWith("javascript:", true) || t.startsWith("#")) return null
        return try { URL(URL(from), t).toString().takeIf { it.startsWith("http") } } catch (_: Exception) { null }
    }

    // الصفحات الوسيطة: meta refresh، تحويل JS، iframe مشغّل، أو زرار "متابعة" وحيد
    private fun hopTarget(p: Page): String? {
        for (rx in METAREF) rx.find(p.html)?.let { return resolveHop(p.url, it.groupValues[1]) }
        if (VIDRX.find(p.html) != null) return null  // فيها محتوى فعلي، وقف هنا
        JSREPL.find(p.html)?.let { return resolveHop(p.url, it.groupValues[1]) }
        if (p.html.length < 40000) JSLOC.find(p.html)?.let { return resolveHop(p.url, it.groupValues[1]) }
        // مفيش تتبع لـiframe المشغّل: لينكات المشاهدة/الستريم ممنوعة، التحميل بس
        if (p.html.length < 40000) {
            val cont = anchors(p.url, p.html).filter { CONTLBL.containsMatchIn(it.second) }
            if (cont.size == 1) return cont[0].first
        }
        return null
    }

    private suspend fun get(u: String, tries: Int = 2, c: Ctx): Page? {
        var page = fetchOnce(u, tries, c) ?: return null
        val harvested = page.links.toMutableList()
        val seen = mutableSetOf(page.url)
        var hops = 0
        while (hops < 4 && !page.challenged) {
            val next = hopTarget(page) ?: break
            if (!seen.add(next)) break
            if (SIGNRX.containsMatchIn(next)) { c.log.add("اتخطّى هوب لتسجيل الدخول: ${next.take(60)}"); break }
            val np = fetchOnce(next, 1, c) ?: break
            for (l in np.links) if (!harvested.contains(l)) harvested.add(l)
            page = np
            hops++
        }
        return Page(page.url, page.html, page.challenged, harvested.distinct())
    }

    private fun isCimanow(u: String): Boolean = try {
        val hh = URL(u).host.lowercase()
        hh.contains("cimanow") || hh.contains("cimamix")
    } catch (_: Exception) { false }

    private fun isRootUrl(u: String): Boolean = try {
        val x = URL(u)
        (x.path.isNullOrBlank() || x.path == "/") && x.query.isNullOrBlank()
    } catch (_: Exception) { true }

    /** سيرفرات الصفحة بترتيبها: لينك + وسم السيرفر. jetload بيفك base64 لرابط mp4 مباشر لو ينفع */
    private fun serversOf(html: String): List<Pair<String, String>> {
        val seen = mutableSetOf<String>()
        val out = mutableListOf<Pair<String, String>>()
        fun add(u0: String, srv: String) {
            val u = u0.trim().replace("&amp;", "&").trimEnd('.', ',', ')', ']')
            if (u.length < 12 || !u.startsWith("http")) return
            if (seen.add(u)) out.add(u to srv)
        }
        for (m in JETRX.findAll(html)) {
            val raw = m.groupValues[1].replace("&amp;", "&")
            val dec = try { URLDecoder.decode(raw, "UTF-8") } catch (_: Throwable) { raw }
            val direct = b64http(dec).ifBlank { b64http(raw) }
            if (direct.isNotBlank() && VIDRX.containsMatchIn(direct)) add(direct, "jetload") else add(m.value, "jetload")
        }
        for (m in JETANY.findAll(html)) add(m.value, "jetload")
        for (m in VKRX.findAll(html)) add(m.value, "vk")
        for (u in revaLinks(html)) add(u, "reva")
        for (m in VIDRX.findAll(html)) add(m.value, "direct")
        return out
    }

    /** اسم السيرفر من اللينك، للّوج بس */
    private fun srvName(u: String): String {
        val x = u.lowercase()
        return when {
            x.contains("jetload") -> "jetload"
            x.contains("vk.com") || x.contains("vk.ru") || x.contains("vkuser") || x.contains("vkvideo") -> "vk"
            x.contains("filesunny") -> "Filesunny-play"
            x.contains("bysetayico") -> "Bysetayico"
            x.contains("streamhls") -> "Streamhls"
            x.contains("forafile") -> "Forafile"
            x.contains("frdl") -> "Frdl"
            x.contains("reva.") -> "reva"
            else -> "direct"
        }
    }

    /** كود الرد والنوع والحجم قبل أي قرار — دليل في اللوج لكل سيرفر */
    private fun headInfo(u: String): Triple<Int, String, Long> {
        try {
            val c = URL(u).openConnection() as HttpURLConnection
            c.connectTimeout = 8_000
            c.readTimeout = 8_000
            c.instanceFollowRedirects = true
            c.setRequestProperty("User-Agent", UA)
            c.setRequestProperty("Range", "bytes=0-0")
            val code = c.responseCode
            val ct = c.contentType ?: ""
            val len = c.getHeaderField("Content-Range")?.substringAfter("/", "")?.toLongOrNull()
                ?: c.contentLengthLong
            c.disconnect()
            return Triple(code, ct, len)
        } catch (_: Throwable) { return Triple(-1, "", 0L) }
    }

    /** سرعة لينك من الجهاز: نزّل نافذة صغيرة منه واقيس الوقت — بيرجّع (بايت/ثانية، بايت، مللي) */
    private fun speedOf(u: String, bytes: Int = 3_000_000, maxMs: Int = 10_000): Triple<Long, Long, Long> {
        val t0 = System.currentTimeMillis()
        var got = 0L
        try {
            val c = URL(u).openConnection() as HttpURLConnection
            c.connectTimeout = 8_000
            c.readTimeout = maxMs
            c.instanceFollowRedirects = true
            c.setRequestProperty("User-Agent", UA)
            c.setRequestProperty("Range", "bytes=0-" + (bytes - 1))
            val code = c.responseCode
            if (code in 200..299 || code == 206) {
                val buf = ByteArray(64 * 1024)
                try {
                    c.inputStream.use { ins ->
                        while (got < bytes && System.currentTimeMillis() - t0 <= maxMs) {
                            val n = ins.read(buf)
                            if (n <= 0) break
                            got += n
                        }
                    }
                } catch (_: Throwable) {}
            }
            c.disconnect()
        } catch (_: Throwable) {}
        val ms = (System.currentTimeMillis() - t0).coerceAtLeast(1)
        return Triple(if (got > 0) got * 1000 / ms else 0L, got, ms)
    }

    /**
     * لينك يصلح للجلب من السيرفر: ملف مباشر (mp4) أو vk doc أو jetload.
     * صفحات زي forafile وfrdl وlisteamed مش ملفات — مرحلة الجلب بتقع عليها، فمش بتدخل المنافسة.
     */
    fun usableForFetch(u: String): Boolean {
        val x = u.lowercase()
        if (x.contains("forafile.") || x.contains("frdl.io/") || x.contains("listeamed.")) return false
        if (x.contains(".mp4")) return true
        if (x.contains("vk.com/s/v1/doc/") || x.contains("vk.ru/doc") || x.contains("vk.com/doc")) return true
        if (x.contains("jetload.")) return true
        return false
    }

    /** بيقيس سرعة التلات سيرفرات من نفس الجهاز ويرجّع الأسرع بس — اللي بيتحفظ للفيلم */
    fun pickFastest(links: List<Link>, log: MutableList<String>): Link? {
        val usable = links.filter { usableForFetch(it.u) }
        val dropped = links.size - usable.size
        if (dropped > 0) log.add("استبعدت " + dropped + " لينك صفحة مش ملف (forafile/frdl/listeamed) — مش هيتجاب من السيرفر")
        if (usable.isEmpty()) {
            if (links.isNotEmpty()) log.add("مفيش لينك ملف مباشر في اللي اتلقى — كلهم صفحات. مش هيتحفظ حاجة.")
            return null
        }
        // الجودة الأول: 1080p، ولو مش موجودة 720 ثم 480 ثم 360 — وبعدها ترتيب السيرفرات المتفق عليه
        val levels = usable.map { it.q }.distinct().sortedDescending()
        for (q in levels) {
            val tier = usable.filter { it.q == q }
            log.add("مستوى الجودة " + (if (q > 0) q.toString() + "p" else "غير محدد") + ": " + tier.size + " لينك")
            val groups = tier.groupBy { srvName(it.u) }.toList().sortedBy { (_, g) -> srvRank(g.first().u) }
            for ((label, group) in groups) {
                if (group.isEmpty()) continue
                var best: Link? = null
                var bestBps = -1L
                for (l in group.take(3)) {
                    val (hcode, hct, hlen) = headInfo(l.u)
                    log.add("سيرفر " + label + " " + (if (l.q > 0) l.q.toString() + "p" else "?") + ": كود " + hcode + " — " +
                        hct.take(30) + " — " + (hlen / 1048576L) + " ميجا")
                    val (bps, got, ms) = speedOf(l.u)
                    val mbs = bps / 1_000_000.0
                    log.add("سرعة " + srvName(l.u) + ": " + String.format(java.util.Locale.US, "%.2f", mbs) + " ميجا/ث — " + got + " بايت في " + ms + " مللي")
                    if (got > 0 && bps > bestBps) { bestBps = bps; best = l }
                }
                if (best != null) {
                    log.add("الفايز من " + label + " (" + (if (q > 0) q.toString() + "p" else "?") + "): " + srvName(best.u) + " — بيتحفظ هو بس")
                    return best
                }
                log.add(label + ": مفيش لينك رد بملف في المستوى ده — بنجرّب اللي بعده")
            }
        }
        log.add("مفيش لينك ملف شغال في السيرفرات المتاحة")
        return null
    }

    /** تحقق الجهاز قبل قبول أي لينك: الحجم من Content-Range/Length والمدة من الميديا نفسها. بيرجّع سبب الرفض أو null */
    private fun probeDevice(u: String): String? {
        var size = 0L
        try {
            val c = URL(u).openConnection() as HttpURLConnection
            c.connectTimeout = 10_000
            c.readTimeout = 15_000
            c.instanceFollowRedirects = true
            c.setRequestProperty("User-Agent", UA)
            c.setRequestProperty("Range", "bytes=0-1")
            val code = c.responseCode
            if (code !in 200..299 && code != 206) { c.disconnect(); return "رد $code" }
            val cr = c.getHeaderField("Content-Range")
            val cl = c.getHeaderField("Content-Length")
            size = when {
                cr != null && cr.contains("/") -> cr.substringAfter("/").trim().toLongOrNull() ?: 0L
                cl != null -> cl.toLongOrNull() ?: 0L
                else -> 0L
            }
            c.disconnect()
        } catch (t: Throwable) { return "شبكة: ${t.message?.take(40)}" }
        if (size <= 0) return "الحجم مش معروف"
        if (size < MIN_BYTES) return "الحجم صغير ($size بايت)"
        var dur = 0L
        try {
            val mmr = android.media.MediaMetadataRetriever()
            try {
                mmr.setDataSource(u, emptyMap<String, String>())
                dur = mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            } finally { try { mmr.release() } catch (_: Throwable) {} }
        } catch (_: Throwable) {}
        if (dur <= 0) return "المدة مش مقروءة"
        if (dur < MIN_MS) return "المدة قصيرة (${dur / 1000}ث)"
        return null
    }

    /** سلسلة السيرفرات على الجهاز: jetload ثم vk ثم reva ثم mp4 مباشر — أول واحد بيعدّي تحقق الحجم والمدة */
    private suspend fun chainFrom(html: String, pageUrl: String, c: Ctx): List<Link> {
        var cands = serversOf(html)
        if (cands.isEmpty()) {
            c.log.add("مفيش سيرفر على ${pageUrl.take(60)} — بدوّر على الصفحة اللي بعدها")
            for (m in HOPRX.findAll(html).take(2)) {
                val hop = m.value.replace("&amp;", "&")
                if (hop.trimEnd('/') == pageUrl.trimEnd('/')) continue
                val hp = get(hop, 1, c) ?: continue
                if (hp.challenged || hp.html.isBlank()) continue
                cands = serversOf(hp.html)
                if (cands.isNotEmpty()) { c.log.add("سيرفرات من ${hop.take(70)} (${hp.html.length} حرف)"); break }
            }
        }
        if (cands.isEmpty()) return emptyList()
        c.log.add("سلسلة السيرفرات: " + cands.joinToString(" ") { it.second })
        for ((u, srv) in cands.sortedBy { srvRank(it.first) }) {
            var direct = u
            if (!VIDRX.containsMatchIn(direct)) {
                // مدخل سيرفر (jetload/vk): بنفتحه على الجهاز ونستخرج منه الـmp4
                val pg = get(u, 1, c)
                val h2 = pg?.html.orEmpty()
                val inner = VIDRX.find(h2)?.value ?: serversOf(h2).firstOrNull { VIDRX.containsMatchIn(it.first) }?.first ?: ""
                if (inner.isBlank()) { c.log.add("سيرفر $srv: مفيش mp4 جوه ${u.take(60)}"); continue }
                direct = inner
            }
            val why = probeDevice(direct)
            if (why != null) { c.log.add("سيرفر $srv مرفوض: $why — ${direct.take(70)}"); continue }
            c.log.add("سيرفر $srv عدّى تحقق الجهاز: ${direct.take(90)}")
            return listOf(Link(direct, qualityOf(direct), 0, 0))
        }
        return emptyList()
    }

    /** بيفتح نتيجة البحث بالضغط عليها جوه الجلسة، وبيرجّع الصفحة اللي الصفحة استقرت عليها فعلاً */
    private suspend fun clickResult(href: String, c: Ctx): Page? {
        val o = try { c.click?.invoke(href) } catch (_: Throwable) { null } ?: return null
        val landed = o.finalUrl ?: href
        c.log.add("المسار: جذر → بحث الموقع → ضغط النتيجة → " + landed.take(90))
        if (o.nav.size > 1) c.log.add("تنقل الضغط (${o.nav.size}): " + o.nav.joinToString(" → ") { it.take(60) })
        if (o.how.isNotBlank()) c.log.add("نوع التحويل بعد الضغط: ${o.how}")
        val html = o.html
        if (html.isNullOrBlank()) return Page(landed, "", o.challenged || o.captcha, o.links)
        val low = html.take(60000).lowercase()
        val ch = (o.challenged || o.captcha || CHALLENGE.any { it in low }) && html.length < 100_000
        return Page(landed, html, ch, o.links)
    }

    private suspend fun fetchOnce(u: String, tries: Int = 2, c: Ctx): Page? {
        val rr = c.render
        if (rr != null) {
            val o = try { rr(u) } catch (_: Throwable) { null }
            val got = o?.links ?: emptyList()
            val html = o?.html
            if (!html.isNullOrBlank()) {
                val low = html.take(60000).lowercase()
                val ch = CHALLENGE.any { it in low } && html.length < 100_000
                return Page(o?.finalUrl ?: u, html, ch)
            }
            if (o != null && (o.challenged || o.captcha)) return Page(o.finalUrl ?: u, "", true, got)
            // جلسة الجهاز هي المسار الوحيد على cimanow: مفيش رجوع لطلب شبكة من غير جلسة
            if (isCimanow(u)) {
                c.note = "جلسة الجهاز رجّعت صفحة فاضية على ${u.take(70)} — مفيش رجوع لطلب شبكة"
                return null
            }
        }
        repeat(tries) {
            try {
                val c = URL(u).openConnection() as HttpURLConnection
                c.connectTimeout = 8_000
                c.readTimeout = 12_000
                c.instanceFollowRedirects = true
                c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36")
                c.setRequestProperty("Accept", "text/html,application/xhtml+xml,*/*")
                c.setRequestProperty("Accept-Language", "ar,en;q=0.8")
                val code = c.responseCode
                val body = try {
                    (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty()
                } catch (_: Exception) { "" }
                val finalUrl = c.url?.toString() ?: u
                c.disconnect()
                if (body.isBlank()) return@repeat
                val low = body.take(60000).lowercase()
                if (CHALLENGE.any { it in low } && body.length < 100_000) return Page(finalUrl, body, true)
                if (code in 200..399) return Page(finalUrl, body, false)
            } catch (_: Exception) {}
        }
        return null
    }

    /** صيغ البحث: فورم الموقع نفسه الأول، وبعدها الصيغ الاحتياطية */
    private suspend fun searchUrlsLive(base: String, pat: String, q: String, c: Ctx): List<String> {
        val out = mutableListOf<String>()
        try {
            val home = get(base.trimEnd('/') + "/", 1, c)
            val action = home?.let { FORMRX.find(it.html)?.groupValues?.get(1) }?.trim().orEmpty()
            val fname = home?.let { INPRX.find(it.html)?.groupValues?.get(1) }?.trim().orEmpty()
            if (action.isNotBlank() && fname.isNotBlank()) {
                val a = resolveHop(base, action) ?: action
                if (a.startsWith("http")) {
                    val eq = URLEncoder.encode(q, "UTF-8")
                    out.add(if (a.contains("?")) "$a&$fname=$eq" else "$a?$fname=$eq")
                    c.log.add("بحث بفورم الموقع: ${a.take(60)} ($fname)")
                }
            }
        } catch (_: Throwable) {}
        out.addAll(searchUrls(base, pat, q))
        return out.distinct()
    }

    private fun searchUrls(base: String, pat: String, q: String): List<String> {
        val b = base.trimEnd('/')
        val eq = URLEncoder.encode(q, "UTF-8")
        val pats = mutableListOf<String>()
        if (pat.isNotBlank()) pats.add(pat)
        pats += listOf("{b}/?s={q}", "{b}/search/{q}", "{b}/?search={q}", "{b}/search?q={q}")
        return pats.map { it.replace("{b}", b).replace("{q}", eq) }
    }

    /** slug مطبَّع: حروف وأرقام بس، أي حاجة تانية بقت شرطة */
    private fun slugOf(s: String): String {
        val t = norm(s)
        val sb = StringBuilder(t.length)
        for (ch in t) { if (Character.isLetterOrDigit(ch)) sb.append(ch) else sb.append('-') }
        var out = sb.toString()
        while (out.contains("--")) out = out.replace("--", "-")
        return out.trim('-')
    }

    /** مطابقة بالـslug: اسم الفيلم مقابل slug الرابط، السنة بتتشال من المقارنة */
    private fun slugMatch(name: String, href: String): Boolean {
        val dec = try { URLDecoder.decode(href, "UTF-8") } catch (_: Throwable) { href }
        val h = slugOf(dec)
        if (h.isBlank()) return false
        val toks = slugOf(name).split('-').filter { it.length >= 3 && it.any { c -> !c.isDigit() } }
        if (toks.isEmpty()) return false
        val hit = toks.count { h.contains(it) }
        if (toks.size == 1) return hit == 1
        return hit >= toks.size - 1 && hit >= 2
    }

    /** كل روابط الصفحة نفسها (مش بس الـa) بنفس النطاق، ومطابقة بالـslug */
    private fun slugScan(html: String, name: String, base: String): String {
        val host = try { URL(base).host } catch (_: Exception) { "" }
        for (m in ABSURLRX.findAll(html)) {
            val u = m.value.trimEnd('.', ',', ')', ']')
            val h = try { URL(u).host } catch (_: Exception) { null } ?: ""
            if (host.isNotBlank() && h != host) continue
            if (slugMatch(name, u)) return u
        }
        return ""
    }

    private fun b64http(s: String): String {
        val t = s.trim().trim('"', '\'')
        if (t.length < 8) return ""
        val padded = if (t.length % 4 == 0) t else t + "=".repeat(4 - t.length % 4)
        val flags = intArrayOf(android.util.Base64.DEFAULT, android.util.Base64.URL_SAFE, android.util.Base64.NO_WRAP, android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP)
        for (fl in flags) {
            try {
                val out = String(android.util.Base64.decode(padded, fl), Charsets.UTF_8).trim()
                if (out.startsWith("http")) return out
            } catch (_: Throwable) {}
        }
        return ""
    }

    /** رابط البوابة: loadon?link=<base64> في صفحة العنوان بيتفك لرابط /watching/ */
    fun gateEntry(html: String, pageUrl: String): String {
        // البوابة بتشتغل من رابط loadon/?link=<base64> اللي زرار «شاهد وحمل الان» بينتجه،
        // مش من فك الـbase64 وفتح /watching/ على طول: الفتح المباشر بيرجّع صفحة المقال
        // المجردة (blog-post.html) ومبيوصلش لزرار التحميل — حتى في Chrome.
        val abs = LOADONABS.find(html)?.value?.replace("&amp;", "&")?.trim()
        if (!abs.isNullOrBlank()) return abs
        val m = LOADONRX.find(html) ?: return pageUrl
        val raw = m.groupValues[1].replace("&amp;", "&").trim()
        if (raw.isBlank()) return pageUrl
        val host = try { java.net.URI(pageUrl).let { (it.scheme ?: "https") + "://" + (it.host ?: "rm.freex2line.online") } } catch (_: Throwable) { "https://rm.freex2line.online" }
        return host + "/loadon/?link=" + raw
    }

    private fun anchors(pageUrl: String, html: String): List<Pair<String, String>> {
        val base = try { URL(pageUrl) } catch (_: Exception) { return emptyList() }
        val out = mutableListOf<Pair<String, String>>()
        for (m in ARX.findAll(html)) {
            val inner = m.groupValues[2]
            val label = (TAGRX.replace(inner, " ") + " " +
                ALTRX.findAll(inner).joinToString(" ") { it.groupValues[1] }).trim()
            val href = try { URL(base, m.groupValues[1]).toString() } catch (_: Exception) { continue }
            if (href.startsWith("http")) out.add(href to label)
        }
        return out
    }

    private fun qualityOf(v: String) = QRX.find(v)?.groupValues?.get(1)?.toIntOrNull() ?: 0

    /** لينكات نمط لينكات mp4 تحت uploads على cimanowtv: بعد فك الشرطات المهروبة وإضافة https للي من غير بروتوكول. إضافة بس جنب VIDRX. */
    private fun revaLinks(html: String): List<String> {
        val flat = html.replace("\\/", "/")
        return REVARX.findAll(flat).map { m -> val v = m.value; if (v.startsWith("//")) "https:" + v else v }.distinct().toList()
    }

    /** احتياطي: لو صفحة البحث ما رجعتش روابط بوست مفيدة، نقرا /feed/ و sitemap.xml ونفتح البوست المطابق زي العادي. */
    private suspend fun feedFallback(site: String, name: String, c: Ctx): List<Link> {
        val b = site.trimEnd('/')
        val cands = mutableListOf<Pair<String, String>>()
        val feed = get("$b/feed/", 1, c)
        if (feed != null && !feed.challenged) {
            for (im in ITEMRX.findAll(feed.html)) {
                val body = im.groupValues[1]
                val t = TTLRX.find(body)?.groupValues?.get(1).orEmpty()
                val l = LINKRX.find(body)?.groupValues?.get(1).orEmpty()
                if (l.isNotBlank()) cands.add(l to t)
            }
        }
        val sm = get("$b/sitemap.xml", 1, c)
        if (sm != null && !sm.challenged) {
            val locs = LOCRX.findAll(sm.html).map { it.groupValues[1] }.toList()
            for (l in locs) if (!l.endsWith(".xml", true)) cands.add(l to "")
            for (sub in locs.filter { it.endsWith(".xml", true) }.take(3)) {
                val sp = get(sub, 1, c) ?: continue
                if (sp.challenged) continue
                for (m in LOCRX.findAll(sp.html)) { val l = m.groupValues[1]; if (!l.endsWith(".xml", true)) cands.add(l to "") }
            }
        }
        val hits = cands.filter { (h, l) -> isMatch(l, h, name) }.distinctBy { it.first }.take(3)
        val out = mutableListOf<Link>()
        for ((h, _) in hits) {
            val pg = get(h, 1, c) ?: continue
            if (pg.challenged) continue
            extractFrom(pg.url, pg.html, 0, 0, out, c)
            if (out.isNotEmpty()) break
        }
        c.log.add("feed/sitemap: ${cands.size} رابط، ${hits.size} مطابق، ${out.size} لينك")
        return out
    }

    // استخراج الفيديوهات من صفحة: كل روابط الحلقات/المواسم من غير أي سقف، ولو لقى صفحة فهرس موسم بينزل فيها مستوى كمان
    private suspend fun extractFrom(pageUrl: String, html: String, depth: Int, sHint: Int, found: MutableList<Link>, c: Ctx) {
        for (v in VIDRX.findAll(html)) found.add(Link(v.value, qualityOf(v.value), sHint, 0))
        for (u in revaLinks(html)) if (found.none { it.u == u }) found.add(Link(u, qualityOf(u), sHint, 0))
        if (depth >= 2) return
        val subs = anchors(pageUrl, html)
            // صفحات البوابة نفسها مش صفحات محتوى: البوابة بتتمشى في مسارها المستقل
            .filter { (h, l) -> (SUBRX.containsMatchIn(l) || SUBHRX.containsMatchIn(h)) && !h.contains("freex2line") && !h.contains("/watching/") }
            .distinctBy { it.first }
        for (chunk in subs.chunked(8)) {
            val pages = coroutineScope {
                chunk.map { (h, _) ->
                    async(Dispatchers.IO) { get(h, tries = 1, c)?.takeUnless { it.challenged }?.html ?: "" }
                }.awaitAll()
            }
            for (i in pages.indices) {
                val h2 = pages[i]
                if (h2.isBlank()) continue
                val l = chunk[i].second
                val sNo = SEARX.find(l)?.groupValues?.get(1)?.toIntOrNull() ?: sHint
                val eNo = EPRX.find(l)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                val before = found.size
                for (v in VIDRX.findAll(h2)) found.add(Link(v.value, qualityOf(v.value), sNo, eNo))
                for (u in revaLinks(h2)) if (found.none { it.u == u }) found.add(Link(u, qualityOf(u), sNo, eNo))
                if (found.size == before) extractFrom(chunk[i].first, h2, depth + 1, sNo, found, c)
            }
        }
    }

    private suspend fun huntSite(site: String, pat: String, names: List<String>, c: Ctx): List<Link> {
        // محاولتين بحث بالكتير: الاسم الإنجليزي الأول بفورم الموقع، وبعدها صيغة احتياطية واحدة
        val first = names.firstOrNull() ?: return emptyList()
        val second = names.drop(1).firstOrNull { it.isNotBlank() && it != first } ?: first
        val form = try { searchUrlsLive(site, pat, first, c).firstOrNull() } catch (_: Throwable) { null }
        val fb = searchUrls(site, pat, second).firstOrNull()
        val pairs = mutableListOf<Pair<String, String>>()
        if (form != null) pairs.add(first to form)
        if (fb != null && fb != form) pairs.add(second to fb)
        if (pairs.isEmpty()) return emptyList()
        c.log.add("محاولات البحث على $site: ${pairs.size} بس (الحد 2)")
        return huntSiteAs(site, pairs, c)
    }

    private suspend fun huntSiteAs(site: String, pairs: List<Pair<String, String>>, c: Ctx): List<Link> {
        val found = mutableListOf<Link>()
        var n = 0
        // تمهيد الزيارة: جذر الموقع الأول، وقفة قصيرة، وبعد كده البحث — الجلسة بتبقى زي زائر عادي
        val root = (if (site.contains("://")) site else "https://" + site).trimEnd('/') + "/"
        try {
            c.render?.invoke(root)
            delay(1200)
            c.log.add("تمهيد الزيارة: فتحت $root واستنيت 1.2ث قبل البحث")
        } catch (_: Throwable) {}
        for ((name, su) in pairs) {
            if (n > 0) { c.log.add("فاصل 8 ثواني قبل المحاولة التانية — مش هنضرب الموقع"); delay(8000) }
            n++
            if (n == 1) delay(800)
            val p = get(su, 2, c)
            if (p == null) { c.log.add("search fail $su"); continue }
            try { c.onPage?.invoke("search", p.url, p.html) } catch (_: Throwable) {}
            if (p.challenged) { c.log.add("تحدي حماية على $site — اتخطّى"); return emptyList() }
            if (!isRootUrl(su) && isRootUrl(p.url)) {
                c.log.add("الصفحة المطلوبة ${su.take(70)} رجّعت الرئيسية ${p.url.take(70)} — الجلسة مش مكمّلة")
                c.note = "needs-session"
                continue
            }
            val cands = anchors(p.url, p.html).filter { (h, l) -> isMatch(l, h, name) || slugMatch(name, h) }
            val want = cands.firstOrNull()?.first ?: ""
            if (want.isBlank()) {
                // مفيش نتيجة من بحث الموقع نفسه: مش هبني رابط فيلم من عندي (المسار لازم يبقى زي الزائر)
                c.log.add("بحث الموقع على $su مجابش نتيجة مطابقة (${p.html.length} حرف) — مش هفتح رابط مُخمّن"); continue
            }
            c.log.add("نتيجة بحث الموقع: " + want.take(100))
            delay(900)   // وقفة قبل صفحة الفيلم: تنقّل طبيعي مش ضرب متتابع
            // مسار الزائر: ضغط على النتيجة جوه الجلسة نفسها. لو مفيش ضغط متاح (مسار قديم) بنفتح الرابط زي الأول
            val page = if (c.click != null) clickResult(want, c) else get(want, tries = 1, c)
            if (page == null) { c.log.add("title page fail $site"); continue }
            if (page.challenged) { c.log.add("صفحة العنوان محمية على $site"); return emptyList() }
            if (!isRootUrl(want) && isRootUrl(page.url)) {
                c.log.add("صفحة الفيلم اللي وصلتلها بالضغط رجّعت الرئيسية ${page.url.take(70)} — الجلسة مش مكمّلة")
                c.note = "needs-session"
                break
            }
            // صفحة العنوان نفسها بتتحفظ هنا (المكان اللي الـHTML فيه فعلاً) قبل أي استخراج
            try { c.onPage?.invoke("title", page.url, page.html) } catch (_: Throwable) {}
            // أهم مصدر: اللينكات اللي الپلاير نفسه طلبها (jetload/vk/reva) — بتتجمع من شبكة الـWebView
            for (u in page.links) if (found.none { it.u == u }) found.add(Link(u, qualityOf(u), 0, 0))
            if (page.links.isNotEmpty()) c.log.add("شبكة الپلاير: ${page.links.size} رابط على ${page.url.take(60)}")
            extractFrom(page.url, page.html, 0, 0, found, c)
            if (found.isNotEmpty()) { c.log.add("site $site: ${found.size} links"); break }
            c.log.add("صفحة العنوان ${page.url.take(70)} (${page.html.length} حرف): مفيش لينكات اتستخرجت منها")
            val g = c.gate
            if (g != null) {
                val gurl = gateEntry(page.html, page.url)
                if (gurl != page.url) c.log.add("رابط البوابة (loadon) بالحرف: " + gurl.take(400))
                delay(900)   // وقفة قبل البوابة
                c.log.add("بمشي مسار البوابة على ${gurl.take(60)}")
                // المسار اليدوي اللي بيثبت: البوابة بتتفتح من زرار صفحة الفيلم نفسه — فبنبعت صفحة الفيلم
                // لخطوة البوابة (وهي بتضغط، تستنى، ترجع، تضغط تاني)، ورابط loadon بيتسجّل للدليل والكارت
                val gr = try { g(page.url) } catch (t: Throwable) { c.log.add("البوابة فشلت: ${t.message?.take(50)}"); GateResult(emptyList()) }
                val extra = gr.links
                if (extra.isNotEmpty()) {
                    for (u in extra) if (found.none { it.u == u }) found.add(Link(u, qualityOf(u), 0, 0))
                    c.log.add("البوابة رجّعت ${extra.size} رابط مباشر")
                    break
                }
                c.log.add("البوابة ملقيتش لينك مباشر — بمشي سلسلة السيرفرات على الجهاز")
                // سلسلة السيرفرات: jetload ← vk ← reva ← mp4 مباشر، كلها من الجهاز، وتحقق حجم+مدة قبل القبول
                val chain = try { chainFrom(gr.html.ifBlank { page.html }, gr.url.ifBlank { gurl }, c) } catch (t: Throwable) { c.log.add("السلسلة فشلت: ${t.message?.take(50)}"); emptyList() }
                if (chain.isNotEmpty()) { found += chain; break }
                c.log.add("السلسلة ما لقيتش سيرفر بيعدّي التحقق")
            }
        }
        if (found.isEmpty()) found += feedFallback(site, pairs.first().first, c)
        val seen = mutableSetOf<String>(); val out = mutableListOf<Link>()
        for (f in found.sortedWith(compareBy({ srvRank(it.u) }, { -it.q }))) if (seen.add(f.u)) out.add(f)
        return out
    }

    /** التحقق من لينك واحد على الجهاز نفسه: نفس الآي بي اللي اتولدت منه التوكنات الموقّعة. */
    private fun aliveOnDevice(u: String): Boolean {
        return try {
            val c = URL(u).openConnection() as HttpURLConnection
            c.connectTimeout = 8_000
            c.readTimeout = 10_000
            c.instanceFollowRedirects = true
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36")
            c.setRequestProperty("Range", "bytes=0-1")
            val code = c.responseCode
            c.disconnect()
            code in 200..399
        } catch (_: Exception) { false }
    }

    /** التحقق من اللينكات من الجهاز نفسه قبل ما تتبعت للسيرفر — التوكنات الموقّعة مربوطة بآي بي الجهاز، فأي فحص من السيرفر بيرجّع 403 حتى لو اللينك شغال. */
    suspend fun verifyOnDevice(links: List<Link>, log: MutableList<String>): List<Link> = withContext(Dispatchers.IO) {
        val cap = links.take(40)
        val out = coroutineScope { cap.map { l -> async { if (aliveOnDevice(l.u)) l else null } }.awaitAll().filterNotNull() }
        log.add("تحقق الجهاز: ${out.size}/${cap.size} شغال")
        out
    }

    /** يدور في مواقع قايمة التهيئة بس ويدمج النتايج — أعلى جودة تكسب. مفيش أي بحث ويب خارجي: لو المواقع مرجّعتش حاجة بنقول كده صريح. */
    suspend fun hunt(names: List<String>, kind: String, sites: List<Pair<String, String>>, log: MutableList<String>,
                    render: (suspend (String) -> Rendered)? = null,
                    gate: (suspend (String) -> GateResult)? = null,
                    onPage: ((String, String, String) -> Unit)? = null,
                    click: (suspend (String) -> Rendered)? = null): List<Link> =
        withContext(Dispatchers.IO) {
            val c = Ctx(render, log, gate, onPage, click)
            val all = mutableListOf<Link>()
            for ((u, pat) in sites) {
                if (u.isBlank()) continue
                all += huntSite(u, pat, names, c)
            }
            val seen = mutableSetOf<String>(); val merged = mutableListOf<Link>()
            for (f in all.sortedByDescending { it.q }) if (seen.add(f.u)) merged.add(f)
            // فيلم: بنقيس سرعة أول تلات لينكات من نفس الجهاز وبنحفظ الأسرع بس. مسلسل: كله.
            if (kind == "movie") {
                val one = pickFastest(merged, log)
                if (one != null) listOf(one) else emptyList()
            } else merged.take(1000)
        }
}
