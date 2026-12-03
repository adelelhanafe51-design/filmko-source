package com.filmko.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/**
 * القاعدة الواحدة لكل مكان فيه توكن (GitHub، مكاين الترميز، وأي قسم تاني):
 * كل حساب مفعّل بيشارك في نفس الوقت وبكامل طاقته. مفيش أساسي ومفيش احتياطي ومفيش تهدئة —
 * التحكم الوحيد هو زرار التشغيل/الإيقاف: مفعّل = بيشارك، متوقف = بره.
 * المهمة بتتقسم على كل المفعّل بالتوازي، ولو واحد وقع نصيبه بيتوزع على الباقي.
 */
object Pool {

    /** عقدة واحدة: حساب/مصدر، وslots = كام شريحة بتتشغل في نفس الوقت عليه */
    class Node(val id: String, val label: String, val slots: Int = 1)

    /** المسارات = كل عقدة متكررة بعدد مساراتها */
    fun lanes(nodes: List<Node>): List<Node> =
        nodes.flatMap { n -> List(n.slots.coerceAtLeast(1)) { n } }

    /** قسمة الشغل بالعدل على المسارات، والباقي على آخر مسار */
    fun split(total: Long, parts: Int): List<Pair<Long, Long>> {
        if (parts <= 0 || total <= 0) return emptyList()
        val base = total / parts
        val out = ArrayList<Pair<Long, Long>>(parts)
        var s = 0L
        for (i in 0 until parts) {
            val len = if (i == parts - 1) total - s else base
            out.add(s to len)
            s += len
        }
        return out
    }

    class Result(val ok: Int, val failed: Int, val lines: List<String>) {
        val text: String get() = lines.joinToString("\n")
        val clean: Boolean get() = failed == 0
    }

    /**
     * يشغّل الشغل على كل المسارات بالتوازي، ولو مسار وقع شغله بيتقسم على المسارات اللي نجحت
     * ويتعاد توزيعه عليها. بيرجع ملخص باللي حصل.
     */
    suspend fun run(
        total: Long,
        nodes: List<Node>,
        onLog: (String) -> Unit = {},
        worker: suspend (Node, Pair<Long, Long>) -> Boolean
    ): Result = coroutineScope {
        if (nodes.isEmpty()) return@coroutineScope Result(0, 0, listOf("✗ مفيش حساب مفعّل"))
        if (total <= 0) return@coroutineScope Result(0, 0, listOf("✗ مدة غلط"))
        val ls = lanes(nodes)
        val segs = split(total, ls.size)
        val done = ArrayList<Int>()
        val failed = ArrayList<Pair<Long, Long>>()
        val jobs = ls.mapIndexed { i, n ->
            async(Dispatchers.IO) {
                val ok = try { worker(n, segs[i]) } catch (_: Exception) { false }
                synchronized(done) { if (ok) done.add(i) else failed.add(segs[i]) }
                ok
            }
        }
        jobs.forEach { it.await() }
        val lines = ArrayList<String>()
        lines.add("✓ خلص على ${done.size} من ${ls.size} مسار")
        var stillFailed = 0
        if (failed.isNotEmpty()) {
            val good = ls.filterIndexed { i, _ -> done.contains(i) }
            if (good.isEmpty()) {
                lines.add("✗ كل المسارات وقعت — مفيش إعادة توزيع")
                stillFailed = failed.size
            } else {
                lines.add("إعادة توزيع ${failed.size} شريحة على ${good.size} مسار")
                var k = 0
                for (seg in failed) {
                    val n = good[k % good.size]; k++
                    val ok = try { worker(n, seg) } catch (_: Exception) { false }
                    if (ok) lines.add("✓ شريحة ${seg.first}-${seg.first + seg.second} خلصت على ${n.label}")
                    else { stillFailed++; lines.add("✗ شريحة ${seg.first}-${seg.first + seg.second} وقعت تاني على ${n.label}") }
                }
            }
        }
        lines.forEach(onLog)
        Result(done.size, stillFailed, lines)
    }
}
