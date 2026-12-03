package com.filmko.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import org.json.JSONObject

/**
 * موزّع الشرائح (Route A): الفيلم بيتقسم شرائح زمنية، وكل شريحة بتتنفذ على ماكينة Harness من أي توكن مفعّل.
 * - كل التوكنات المفعّلة بتشتغل في نفس الوقت، ومسارين لكل توكن.
 * - الشريحة اللي في الطابور (Queued...) = مستنية مش فاشلة، وبتفضل ماسكة مسارها.
 * - الشريحة اللي تفشل بيتنقل نصيبها لتوكن تاني، مرتين بحد أقصى. توكن واحد بس = بيكمّل الفيلم لوحده.
 * - المخرجات: كل تنفيذ بيرفع seg-<q>-<idx>.mp4 و done-<idx>.txt (و dur.txt مرة واحدة) على إصدار part-<VID>،
 *   وبعدها fetch.yml بوضع parts بيستنى العلامات ويجمع بـ-c copy ويكمّل تشفير ونشر زي ما هو.
 * - المدة: أول شريحة بتقيسها بـffprobe على الماكينة وتكتب dur.txt، والتطبيق بيخطط باقي الشرائح منها.
 *   مفيش تنفيذ زيادة ومفيش تخمين.
 */
object Dispatch {

    /** ١٠ دقايق للشريحة: كل تنفيذ فيه ~٣٠ ثانية تركيب أدوات، فالأقل عددًا أسرع */
    const val SLICE_SEC = 600L

    /** نفس شرط fetch.yml: أقل من ٢٠ دقيقة مبيتقسمش (USE_SEG) */
    const val MIN_SEG_SEC = 1200L

    /** سلّم الجودات الافتراضي: نفس اللي بيتحط في خط الأنابيب عند الفحص */
    const val LADDER = "1080,720,480,360,240"

    private const val MAX_TRIES = 2
    private const val POLL_MS = 15_000L
    private const val MAX_WAIT_MS = 90 * 60_000L

    /** آخر تقسيم اتعمل بنجاح: التطبيق بيبعت الرقمين دول لخط الأنابيب عشان مايعملش إصدار جديد يمسح الشرائح */
    @Volatile var lastNseg: Int = 0
    @Volatile var lastSegq: String = ""

    /** len = 0 يعني الشريحة الأخيرة بتاخد لآخر الفيلم */
    class Slice(val idx: Int, val start: Long, val len: Long)

    /** الفيلم يستاهل التقسيم ولا لأ — نفس شرط الوركفلو بالحرف */
    fun qualifies(durationSec: Long, ladder: String): Boolean =
        durationSec >= MIN_SEG_SEC && ladder.isNotBlank()

    fun plan(durationSec: Long): List<Slice> {
        if (durationSec <= 0) return emptyList()
        val n = ((durationSec + SLICE_SEC - 1) / SLICE_SEC).toInt().coerceIn(1, 60)
        return (0 until n).map { i ->
            Slice(i, i * SLICE_SEC, if (i == n - 1) 0L else SLICE_SEC)
        }
    }

    class Lane(val name: String, val c: Harness.Ctx)

    suspend fun lanes(): List<Lane> {
        val out = ArrayList<Lane>()
        // كل حسابات Harness المسجلة، مش حساب واحد: الشغل بيتوزع على كل حساب مفعّل
        for (r in Machines.accounts()) {
            if (!r.on || !r.hasToken) continue
            val s = Machines.svc("harness") ?: continue
            val c = Machines.ctx(r.id) ?: continue
            repeat(s.perAccount.coerceAtLeast(1)) { out.add(Lane("${s.name} #${out.size + 1}", c)) }
        }
        return out
    }

    // ------------------------------------------------------------------ إصدار الشرائح على GitHub

    private fun ghHdr(t: String) = mapOf("Authorization" to "Bearer $t", "Accept" to "application/vnd.github+json")

    /**
     * التطبيق هو اللي بيعمل إصدار part-<VID> قبل أول رفع (وضع parts في الوركفلو مابيعملوش).
     * بيرجّع رقم الإصدار اللي بيتحط في GH_REL_ID، أو "" لو فشل.
     */
    suspend fun ensureRelease(repo: String, token: String, tag: String): String {
        val body = JSONObject().put("tag_name", tag).put("name", tag)
            .put("body", "temporary: parallel slices (auto-deleted)").put("prerelease", true).toString()
        val r = Http.call("POST", "https://api.github.com/repos/$repo/releases", ghHdr(token), body)
        if (r.code in 200..299) return try { JSONObject(r.body).optLong("id").toString() } catch (_: Exception) { "" }
        if (r.code == 422) {   // موجود بالفعل: نقراه
            val g = Http.call("GET", "https://api.github.com/repos/$repo/releases/tags/$tag", ghHdr(token))
            if (g.code in 200..299) return try { JSONObject(g.body).optLong("id").toString() } catch (_: Exception) { "" }
        }
        return ""
    }

    /** مدة الفيلم اللي الماكينة كتبتها في dur.txt على إصدار الشرائح (0 = لسه) */
    suspend fun readDur(repo: String, token: String, tag: String): Long {
        val g = Http.call("GET", "https://api.github.com/repos/$repo/releases/tags/$tag", ghHdr(token))
        if (g.code !in 200..299) return 0
        val arr = try { JSONObject(g.body).optJSONArray("assets") } catch (_: Exception) { null } ?: return 0
        for (i in 0 until arr.length()) {
            val a = arr.optJSONObject(i) ?: continue
            if (a.optString("name") != "dur.txt") continue
            val url = a.optString("url")
            if (url.isBlank()) continue
            val d = Http.call("GET", url, mapOf("Authorization" to "Bearer $token", "Accept" to "application/octet-stream"))
            if (d.code in 200..299) return d.body.trim().toLongOrNull() ?: 0
        }
        return 0
    }

    /** حسابات Harness الموقوفة = الاحتياطي: مابتشاركش، وبتشتغل بس لما المفعّلين يقعوا */
    suspend fun reserveLanes(): List<Lane> {
        val out = ArrayList<Lane>()
        for (r in Machines.accounts()) {
            if (r.on || !r.hasToken) continue
            val s = Machines.svc("harness") ?: continue
            val c = Machines.ctx(r.id) ?: continue
            repeat(s.perAccount.coerceAtLeast(1)) { out.add(Lane("${s.name} احتياطي #${out.size + 1}", c)) }
        }
        return out
    }

    class Outcome(val ok: Int, val failed: Int, val text: String)

    class Pass(val ok: Int, val bad: List<Int>, val text: String)

    /** يشغّل مجموعة شرائح على مجموعة مسارات محددة */
    private suspend fun pass(
        slices: List<Slice>,
        ls: List<Lane>,
        onLog: (String) -> Unit,
        tag: String
    ): Pass = coroutineScope {
        if (slices.isEmpty() || ls.isEmpty()) return@coroutineScope Pass(0, slices.map { it.idx }, "✗ مفيش مسارات")
        val queue = ArrayDeque(slices.map { it to 0 })
        val okIdx = ArrayList<Int>()
        val badIdx = ArrayList<Int>()
        val lock = Any()
        fun take(): Pair<Slice, Int>? = synchronized(lock) { queue.removeFirstOrNull() }
        val workers = ls.map { lane ->
            async(Dispatchers.IO) {
                while (true) {
                    val (sl, tries) = take() ?: break
                    val uuid = try {
                        Harness.runSegment(lane.c, src = lastSrc, sl.start, sl.len, lastLadder, lastRepo, lastRel, sl.idx)
                    } catch (_: Exception) { "" }
                    if (uuid.isBlank() || uuid.startsWith("err:") || uuid == "offline") {
                        if (tries < MAX_TRIES) synchronized(lock) { queue.addLast(sl to tries + 1) }
                        else synchronized(lock) { badIdx.add(sl.idx) }
                        continue
                    }
                    var waited = 0L
                    var done = false
                    while (waited < MAX_WAIT_MS) {
                        val p = try { Harness.poll(lane.c, uuid) } catch (_: Exception) { Harness.Poll("error", "") }
                        if (p.ok) { done = true; break }
                        if (p.dead) break
                        delay(POLL_MS); waited += POLL_MS
                    }
                    if (done) synchronized(lock) { okIdx.add(sl.idx) }
                    else if (tries < MAX_TRIES) synchronized(lock) { queue.addLast(sl to tries + 1) }
                    else synchronized(lock) { badIdx.add(sl.idx) }
                }
            }
        }
        workers.forEach { it.await() }
        val t = "✓ $tag: ${okIdx.size} من ${slices.size} على ${ls.size} مسار" +
            (if (badIdx.isNotEmpty()) " — فشل: " + badIdx.sorted().joinToString(", ") else "")
        onLog(t)
        Pass(okIdx.size, badIdx.sorted(), t)
    }

    /**
     * يشغّل شرائح محددة على كل المسارات المتاحة. بيرجع عدد الناجح والفاشل.
     */
    @Volatile private var lastSrc = ""
    @Volatile private var lastLadder = ""
    @Volatile private var lastRepo = ""
    @Volatile private var lastRel = ""

    suspend fun run(
        src: String,
        slices: List<Slice>,
        ladder: String,
        repo: String,
        relId: String,
        onLog: (String) -> Unit = {}
    ): Outcome = coroutineScope {
        lastSrc = src; lastLadder = ladder; lastRepo = repo; lastRel = relId
        if (slices.isEmpty()) return@coroutineScope Outcome(0, 0, "✗ مفيش شرائح")
        val ls = lanes()
        if (ls.isEmpty()) {
            // مفيش حساب مفعّل: الاحتياطي بس هو اللي بيشيل الشغل
            val rv = reserveLanes()
            if (rv.isEmpty()) return@coroutineScope Outcome(0, slices.size, "✗ مفيش ماكينة مفعّلة ولا احتياطي")
            val o = pass(slices, rv, onLog, "احتياطي")
            return@coroutineScope Outcome(o.ok, o.bad.size, o.text)
        }
        val queue = ArrayDeque(slices.map { it to 0 })
        val okIdx = ArrayList<Int>()
        val badIdx = ArrayList<Int>()
        val lock = Any()

        fun take(): Pair<Slice, Int>? = synchronized(lock) { queue.removeFirstOrNull() }

        val workers = ls.map { lane ->
            async(Dispatchers.IO) {
                while (true) {
                    val (sl, tries) = take() ?: break
                    val uuid = try {
                        Harness.runSegment(lane.c, src, sl.start, sl.len, ladder, repo, relId, sl.idx)
                    } catch (_: Exception) { "" }
                    if (uuid.isBlank() || uuid.startsWith("err:") || uuid == "offline") {
                        if (tries < MAX_TRIES) synchronized(lock) { queue.addLast(sl to tries + 1) }
                        else synchronized(lock) { badIdx.add(sl.idx) }
                        continue
                    }
                    var waited = 0L
                    var done = false
                    while (waited < MAX_WAIT_MS) {
                        val p = try { Harness.poll(lane.c, uuid) } catch (_: Exception) { Harness.Poll("error", "") }
                        if (p.ok) { done = true; break }
                        if (p.dead) break
                        // Queued* = مستنية (وبتتحسب على مسار الحساب) — مابنعملش حاجة، بنستنى
                        delay(POLL_MS); waited += POLL_MS
                    }
                    if (done) synchronized(lock) { okIdx.add(sl.idx) }
                    else if (tries < MAX_TRIES) synchronized(lock) { queue.addLast(sl to tries + 1) }
                    else synchronized(lock) { badIdx.add(sl.idx) }
                }
            }
        }
        workers.forEach { it.await() }

        var stillBad = badIdx.toList()
        var extra = ""
        if (stillBad.isNotEmpty()) {
            val rv = reserveLanes()
            if (rv.isNotEmpty()) {
                val sl = stillBad.sorted().mapNotNull { i -> slices.firstOrNull { it.idx == i } }
                onLog("الحسابات المفعّلة فشلت في " + stillBad.size + " شريحة — بنجرّب الاحتياطي (" + rv.size + " مسار)")
                val o = pass(sl, rv, onLog, "احتياطي")
                stillBad = o.bad
                okIdx.addAll(sl.map { it.idx }.toSet() - o.bad.toSet())
                extra = "\nاتحوّلت للاحتياطي: " + o.text
            }
        }

        val text = buildString {
            append("✓ شرائح خلصت: ${okIdx.size} من ${slices.size} على ${ls.size} مسار")
            if (stillBad.isNotEmpty()) append("\n✗ شرائح فشلت: " + stillBad.sorted().joinToString(", "))
            if (extra.isNotBlank()) append(extra)
        }
        onLog(text)
        Outcome(okIdx.size, stillBad.size, text)
    }

    /**
     * المسار الكامل: إصدار مؤقت، أول شريحتين (أي فيلم مؤهّل ≥ ٢٠ دقيقة ففيه شريحتين على الأقل)،
     * قراءة المدة من dur.txt، ثم باقي الشرائح. بيرجع ملخص أو سبب الفشل.
     */
    suspend fun runFilm(
        src: String,
        ladder: String,
        vid: String,
        onLog: (String) -> Unit = {}
    ): String = coroutineScope {
        val v = Sources.activeCfg(Sources.VIDEO) ?: return@coroutineScope "✗ مفيش مصدر GitHub مفعّل"
        val repo = v.x("repo")
        val token = v.key.trim()
        if (repo.isBlank() || token.isBlank()) return@coroutineScope "✗ مصدر GitHub ناقص المستودع أو التوكن"
        val tag = "part-$vid"
        val rel = ensureRelease(repo, token, tag)
        if (rel.isBlank()) return@coroutineScope "✗ مش قادر أعمل إصدار الشرائح $tag"

        // الموجة الأولى: شريحتين، أي فيلم مؤهّل فيه على الأقل شريحتين
        val first = listOf(Slice(0, 0L, SLICE_SEC), Slice(1, SLICE_SEC, 0L))
        val w1 = run(src, first, ladder, repo, rel, onLog)
        if (w1.ok == 0) return@coroutineScope "✗ الشرائح الأولى فشلت: ${w1.text}"

        var dur = 0L
        var waited = 0L
        while (dur <= 0 && waited < 5 * 60_000L) {
            dur = readDur(repo, token, tag)
            if (dur <= 0) { delay(POLL_MS); waited += POLL_MS }
        }
        if (dur <= 0) return@coroutineScope "✗ مدة الفيلم مش وصلت من الماكينة — مابنكملش بتخمين"
        if (!qualifies(dur, ladder)) return@coroutineScope "✗ الفيلم ($dur ثانية) مابيتقسمش — لازم مسار GitHub العادي"

        lastNseg = plan(dur).size
        lastSegq = ladder
        val rest = plan(dur).drop(2)
        if (rest.isEmpty()) return@coroutineScope "✓ خلص: ${dur}ث، شرائح ${first.size} — ${w1.text}"
        val w2 = run(src, rest, ladder, repo, rel, onLog)
        val total = w1.ok + w2.ok
        val failed = w1.failed + w2.failed
        "✓ مدة ${dur}ث، شرائح نجحت $total وفشلت $failed على ${lanes().size} مسار"
    }
}
