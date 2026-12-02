package com.filmko.app

import kotlinx.coroutines.tasks.await

/**
 * أرقام الـ QR المختصرة: https://<الموقع>/<رقم>.jpg
 *
 * الرقم واحد لكل عنوان، بيتحط في حقل no على وثيقة العنوان مرة واحدة وبيفضل زي ما هو للأبد،
 * وخط النشر هو اللي بيديه الرقم. التطبيق ما بيخترعش أرقام: بيثبّت الرقم القديم (qn) في no،
 * وبينسخ no في qn كمان لأن الصفحة المنشورة لحد دلوقتي بتدوّر بحقل qn — بالطريقة دي الكود
 * المطبوع بيوصل لنفس الفيلم قبل أي نشر جديد للصفحة.
 *
 * مفيش أي ملف بيتكتب لكل عنوان: الصفحة بتقرا الرقم من العنوان وبتدوّر على العنوان في قاعدة
 * البيانات وقت الزيارة، فالرقم ما بيشاورش أبدًا على ملف ناقص.
 */
object QrNo {
    /**
     * يثبّت الأرقام من غير ما يخترع ولا رقم جديد. بيرجع (اتثبتوا، اتزامنوا مع الصفحة).
     */
    suspend fun normalize(): Pair<Int, Int> {
        val titles = Repo.db.collection("titles")
        val all = titles.get().await().documents
        var pinned = 0
        var synced = 0
        for (d in all) {
            val no = (d.get("no") as? Number)?.toLong() ?: 0L
            val qn = (d.get("qn") as? Number)?.toLong() ?: 0L
            val n = if (no > 0L) no else qn
            if (n <= 0L) continue
            val ref = titles.document(d.id)
            if (no != n) {
                if (runCatching { ref.update("no", n).await() }.isSuccess) pinned++
            }
            if (qn != n) {
                if (runCatching { ref.update("qn", n).await() }.isSuccess) synced++
            }
        }
        return pinned to synced
    }

    /** رابط الكود: https://<الموقع>/<رقم>.jpg — نفس الشكل اللي الصفحة بتقراه */
    fun link(site: String, no: Long): String {
        val b = site.trim().trimEnd('/')
        return if (b.isBlank() || no <= 0L) "" else "$b/$no.jpg"
    }
}
