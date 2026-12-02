package com.filmko.app

import kotlinx.coroutines.tasks.await

/**
 * أرقام الـ QR المختصرة: https://<الموقع>/<رقم>.jpg
 *
 * الرقم واحد لكل عنوان، بيتحط في حقل no على وثيقة العنوان مرة واحدة وبيفضل زي ما هو للأبد.
 * العنوان اللي ليه qn من النسخ القديمة بياخد نفس الرقم في no (مش رقم جديد)، عشان أي كود
 * اتطبع أو اتشارك قبل كده يفضل بيوصل لنفس الفيلم.
 *
 * مفيش أي ملف بيتكتب لكل عنوان: الصفحة بتقرا الرقم من العنوان وبتدوّر على العنوان في قاعدة
 * البيانات وقت الزيارة، فالرقم ما بيشاورش أبدًا على ملف ناقص.
 */
object QrNo {
    private const val COL = "hub"
    private const val DOC = "qrno"

    /**
     * يثبّت الأرقام: (اتثبت من qn، أرقام جديدة). المعاملة واحدة عشان جهازين ما ياخدوش نفس الرقم.
     */
    suspend fun normalize(): Pair<Int, Int> {
        val titles = Repo.db.collection("titles")
        val all = titles.get().await().documents
        val adopt = ArrayList<Pair<String, Long>>()
        val need = ArrayList<String>()
        for (d in all) {
            val no = (d.get("no") as? Number)?.toLong() ?: 0L
            if (no > 0L) continue
            val qn = (d.get("qn") as? Number)?.toLong() ?: 0L
            if (qn > 0L) adopt.add(d.id to qn) else need.add(d.id)
        }
        var adopted = 0
        for ((id, n) in adopt) {
            val done = runCatching { titles.document(id).update("no", n).await() }.isSuccess
            if (done) adopted++
        }
        var fresh = 0
        if (need.isNotEmpty()) {
            val cref = Repo.db.collection(COL).document(DOC)
            Repo.db.runTransaction { tx ->
                fresh = 0
                var last = (tx.get(cref).get("last") as? Number)?.toLong() ?: 0L
                if (last <= 0L) {
                    // بذرة مرة واحدة: أكبر رقم مستخدم فعليًا في العناوين
                    for (d in all) {
                        val a = (d.get("no") as? Number)?.toLong() ?: 0L
                        val b = (d.get("qn") as? Number)?.toLong() ?: 0L
                        val m = if (a > b) a else b
                        if (m > last) last = m
                    }
                }
                for (id in need) {
                    last += 1
                    tx.update(titles.document(id), "no", last)
                    fresh++
                }
                tx.set(cref, mapOf("last" to last))
            }.await()
        }
        return adopted to fresh
    }

    /** رابط الكود: https://<الموقع>/<رقم>.jpg — نفس الشكل اللي الصفحة بتقراه */
    fun link(site: String, no: Long): String {
        val b = site.trim().trimEnd('/')
        return if (b.isBlank() || no <= 0L) "" else "$b/$no.jpg"
    }
}
