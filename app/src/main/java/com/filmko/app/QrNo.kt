package com.filmko.app

import kotlinx.coroutines.tasks.await

/**
 * أرقام الـ QR المختصرة: https://<الموقع>/<رقم>
 *
 * الرقم بيتحط على وثيقة العنوان مرة واحدة (حقل no) وبيبني صفحة صغيرة <رقم>/index.html
 * على كل دومين، الصفحة دي بتحوّل الزائر لـ /?id=<id>&go=1 — يعني الرقم بيحمل المعرّف بس،
 * واللينكات بتتحل وقت الزيارة، فالكود المطبوع ما بيقدمش أبدًا لو النسخة اتنقلت لمزود تاني.
 */
object QrNo {
    private val COUNTER = arrayOf("hub", "qrno")

    /** أول رقم جديد للعناوين اللي لسه من غير رقم. بيرجع عدد اللي اتاخد. */
    suspend fun assign(ids: List<String>): Int {
        if (ids.isEmpty()) return 0
        val cref = Repo.db.collection(COUNTER[0]).document(COUNTER[1])
        var n = 0
        Repo.db.runTransaction { tx ->
            n = 0
            var last = tx.get(cref).getLong("last") ?: 0L
            for (id in ids) {
                last += 1
                tx.update(Repo.db.collection("titles").document(id), "no", last)
                n++
            }
            tx.set(cref, mapOf("last" to last))
        }.await()
        return n
    }

    /** صفحة التحويل: صغيرة، ثابتة، وبتشتغل على أي استضافة ملفات ساكنة */
    fun page(id: String): String {
        val u = "/?id=" + java.net.URLEncoder.encode(id, "UTF-8") + "&go=1"
        return """<!doctype html><html lang="ar" dir="rtl"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>سيما ناو</title>
<meta http-equiv="refresh" content="0;url=$u">
<script>location.replace("$u");</script>
</head><body style="background:#0b1220;color:#e8eef7;font-family:system-ui,sans-serif;padding:28px;text-align:center">
<p>بتحويلك لصفحة الفيلم…</p>
<p><a style="color:#7cc4ff" href="$u">اضغط هنا لو ما اتحولتش</a></p>
</body></html>
"""
    }

    /**
     * يكتب <رقم>/index.html على كل دومين متسجل. بيرجع (نجح، فشل) — وكل دومين بيتحسب لوحده
     * عشان دومين واقع ما يمنعش الباقي.
     */
    suspend fun publish(tok: String, entries: List<Pair<Long, String>>): Pair<Int, Int> {
        if (tok.isBlank() || entries.isEmpty()) return 0 to 0
        var ok = 0; var bad = 0
        for (d in Domains.list()) {
            val full = "${d.owner}/${d.repo}"
            for ((no, id) in entries) {
                val done = try { Domains.putFile(full, tok, "$no/index.html", page(id)) } catch (_: Throwable) { false }
                if (done) ok++ else bad++
            }
        }
        return ok to bad
    }
}
