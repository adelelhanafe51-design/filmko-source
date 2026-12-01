package com.filmko.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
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

    private val VIDRX by lazy { Regex("""https?://[^\s"'<>]+?\.(?:mp4|m3u8)(?:\?[^\s"'<>]*)?""", RegexOption.IGNORE_CASE) }
    private val QRX by lazy { Regex("""(1080|720|480|360|240)\s*p?""", RegexOption.IGNORE_CASE) }
    private val ARX by lazy { Regex("""<a[^>]+href=["']([^"']+)["'][^>]*>(.*?)</a>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)) }
    private val TAGRX by lazy { Regex("<[^>]+>") }
    private val ALTRX by lazy { Regex("""alt=["']([^"']+)["']""") }
    private val SUBRX by lazy { Regex("(حلقه|حلقة|episode|ep\b|مشاهده|مشاهدة|watch|تحميل|download)", RegexOption.IGNORE_CASE) }
    private val SUBHRX by lazy { Regex("/(episode|ep|watch|download)[/-]", RegexOption.IGNORE_CASE) }
    private val SEARX by lazy { Regex("""(?:موسم|season)\s*(\d+)""", RegexOption.IGNORE_CASE) }
    private val EPRX by lazy { Regex("""(?:حلقه|حلقة|episode|ep)\s*(\d+)""", RegexOption.IGNORE_CASE) }
    private val HARAKAT by lazy { Regex("[ً-ْٰ]") }
    private val UDDG by lazy { Regex("""uddg=([^&"]+)""") }
    private val METAREF by lazy { listOf(
        Regex("""<meta[^>]+http-equiv=["']?refresh["']?[^>]*content=["'][^"']*url=([^"'>]+)""", RegexOption.IGNORE_CASE),
        Regex("""<meta[^>]+content=["'][^"']*url=([^"'>]+)["'][^>]*http-equiv=["']?refresh""", RegexOption.IGNORE_CASE)) }
    private val JSREPL by lazy { Regex("""location\.replace\(\s*["']([^"']+)["']""") }
    private val JSLOC by lazy { Regex("""(?:window\.)?location(?:\.href)?\s*=\s*["']([^"']+)["']""") }
    private val IFRAMERX by lazy { Regex("""<iframe[^>]+src=["']([^"']+)["']""", RegexOption.IGNORE_CASE) }
    private val PLAYERISH by lazy { Regex("(embed|player|watch|video|play|stream|/v/|/e/)", RegexOption.IGNORE_CASE) }
    private val CONTLBL by lazy { Regex("(متابعة|استمرار|استمر|اضغط هنا|تخطي|تجاوز|اضغط للمشاهده|اضغط للمشاهدة|continue|click here|skip|proceed|go to)", RegexOption.IGNORE_CASE) }
    private val CHALLENGE = listOf("just a moment", "cf-chl", "cf-turnstile", "challenge-platform", "attention required", "verify you are human")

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

    private class Page(val url: String, val html: String, val challenged: Boolean)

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
        IFRAMERX.findAll(p.html).mapNotNull { resolveHop(p.url, it.groupValues[1]) }
            .firstOrNull { PLAYERISH.containsMatchIn(it) }?.let { return it }
        if (p.html.length < 40000) {
            val cont = anchors(p.url, p.html).filter { CONTLBL.containsMatchIn(it.second) }
            if (cont.size == 1) return cont[0].first
        }
        return null
    }

    private fun get(u: String, tries: Int = 2): Page? {
        var page = fetchOnce(u, tries) ?: return null
        val seen = mutableSetOf(page.url)
        var hops = 0
        while (hops < 4 && !page.challenged) {
            val next = hopTarget(page) ?: break
            if (!seen.add(next)) break
            val np = fetchOnce(next, 1) ?: break
            page = np
            hops++
        }
        return page
    }

    private fun fetchOnce(u: String, tries: Int = 2): Page? {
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

    private fun searchUrls(base: String, pat: String, q: String): List<String> {
        val b = base.trimEnd('/')
        val eq = URLEncoder.encode(q, "UTF-8")
        val pats = mutableListOf<String>()
        if (pat.isNotBlank()) pats.add(pat)
        pats += listOf("{b}/?s={q}", "{b}/search/{q}", "{b}/?search={q}", "{b}/search?q={q}")
        return pats.map { it.replace("{b}", b).replace("{q}", eq) }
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

    private suspend fun huntSite(site: String, pat: String, name: String, log: MutableList<String>): List<Link> {
        val found = mutableListOf<Link>()
        for (su in searchUrls(site, pat, name)) {
            val p = get(su)
            if (p == null) { log.add("search fail $su"); continue }
            if (p.challenged) { log.add("تحدي حماية على $site — اتخطّى"); return emptyList() }
            val cands = anchors(p.url, p.html).filter { (h, l) -> isMatch(l, h, name) }
            if (cands.isEmpty()) { log.add("no match on $su"); continue }
            val page = get(cands[0].first, tries = 1)
            if (page == null) { log.add("title page fail $site"); continue }
            if (page.challenged) { log.add("صفحة العنوان محمية على $site"); return emptyList() }
            for (v in VIDRX.findAll(page.html)) found.add(Link(v.value, qualityOf(v.value), 0, 0))
            val subs = anchors(page.url, page.html)
                .filter { (h, l) -> SUBRX.containsMatchIn(l) || SUBHRX.containsMatchIn(h) }
            // كل الحلقات/الأجزاء، على دفعات متوازية عشان السرعة
            for (chunk in subs.take(120).chunked(8)) {
                val pages = coroutineScope {
                    chunk.map { (h, _) ->
                        async(Dispatchers.IO) { get(h, tries = 1)?.takeUnless { it.challenged }?.html ?: "" }
                    }.awaitAll()
                }
                for (i in pages.indices) {
                    val html = pages[i]
                    if (html.isBlank()) continue
                    val l = chunk[i].second
                    val sNo = SEARX.find(l)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                    val eNo = EPRX.find(l)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                    for (v in VIDRX.findAll(html)) found.add(Link(v.value, qualityOf(v.value), sNo, eNo))
                }
            }
            if (found.isNotEmpty()) { log.add("site $site: ${found.size} links"); break }
        }
        val seen = mutableSetOf<String>(); val out = mutableListOf<Link>()
        for (f in found.sortedByDescending { it.q }) if (seen.add(f.u)) out.add(f)
        return out
    }

    /** الحل الأخير: بحث ويب خفيف من الجهاز يلاقي صفحة المحتوى ويستخرج منها، ضمن نفس الحدود. */
    private suspend fun webFallback(name: String, kind: String, log: MutableList<String>): List<Link> {
        val tag = if (kind == "series") "مسلسل" else "فيلم"
        val p = get("https://html.duckduckgo.com/html/?q=" + URLEncoder.encode("$tag $name مشاهدة", "UTF-8"), tries = 1)
        if (p == null || p.challenged) { log.add("بحث الويب مش متاح دلوقتي"); return emptyList() }
        val urls = UDDG.findAll(p.html).mapNotNull {
            try { URLDecoder.decode(it.groupValues[1], "UTF-8") } catch (_: Exception) { null }
        }.distinct().take(8).toList()
        val found = mutableListOf<Link>()
        for (u in urls) {
            if (!isMatch("", u, name)) continue
            val page = get(u, tries = 1) ?: continue
            if (page.challenged) { log.add("نتيجة ويب محمية — اتخطّت"); continue }
            for (v in VIDRX.findAll(page.html)) found.add(Link(v.value, qualityOf(v.value), 0, 0))
            val subs = anchors(page.url, page.html)
                .filter { (h, l) -> SUBRX.containsMatchIn(l) || SUBHRX.containsMatchIn(h) }
            for (chunk in subs.take(120).chunked(8)) {
                val pages = coroutineScope {
                    chunk.map { (h, _) ->
                        async(Dispatchers.IO) { get(h, tries = 1)?.takeUnless { it.challenged }?.html ?: "" }
                    }.awaitAll()
                }
                for (i in pages.indices) {
                    val html = pages[i]
                    if (html.isBlank()) continue
                    val l = chunk[i].second
                    val sNo = SEARX.find(l)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                    val eNo = EPRX.find(l)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                    for (v in VIDRX.findAll(html)) found.add(Link(v.value, qualityOf(v.value), sNo, eNo))
                }
            }
            if (found.isNotEmpty()) { log.add("web fallback: ${found.size} links"); break }
        }
        return found
    }

    /** يدور في كل المواقع المفعلة ويدمج النتايج — أعلى جودة تكسب. لو مفيش حاجة: بحث الويب. */
    suspend fun hunt(name: String, kind: String, sites: List<Pair<String, String>>, log: MutableList<String>): List<Link> =
        withContext(Dispatchers.IO) {
            val all = mutableListOf<Link>()
            for ((u, pat) in sites) {
                if (u.isBlank()) continue
                all += huntSite(u, pat, name, log)
            }
            val seen = mutableSetOf<String>(); val merged = mutableListOf<Link>()
            for (f in all.sortedByDescending { it.q }) if (seen.add(f.u)) merged.add(f)
            if (merged.isEmpty()) merged += webFallback(name, kind, log)
            merged.take(200)
        }
}
