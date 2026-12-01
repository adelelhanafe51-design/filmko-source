package com.filmko.app

import android.content.Context
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.Query
import kotlinx.coroutines.tasks.await

/**
 * نتائج التهيئة الدائمة.
 * الوظيفة نفسها بتتمسح بعد ما تخلص، فالنتيجة بتتكتب هنا الأول في مجموعة results، ومحدش بيمسحها.
 * السجل في «التهيئة» بيقرا من هنا newest-first.
 */
data class PrepResult(
    val id: String = "",
    val jobId: String = "",
    val name: String = "",
    val kind: String = "movie",
    val season: Int = 0,
    val episode: Int = 0,
    val quality: Int = 0,
    val url: String = "",
    val host: String = "",
    val at: Long = 0L,
) {
    val title: String
        get() = when {
            kind == "series" && episode > 0 -> "$name — الحلقة $episode"
            kind == "series" && season > 0 -> "$name — موسم $season"
            else -> name
        }
    val sub: String
        get() = listOfNotNull(
            if (quality > 0) "${quality}p" else null,
            host.takeIf { it.isNotBlank() },
        ).joinToString(" · ")
}

object PrepResults {
    const val COL = "results"

    private fun newId(): String = "r" + System.currentTimeMillis().toString(36) +
        Integer.toHexString((Math.random() * 0xFFFF).toInt())

    fun hostOf(u: String): String = try {
        java.net.URI(u).host ?: ""
    } catch (_: Throwable) { "" }

    /** بيكتب النتيجة قبل أي حذف. بيرجّع الـid. */
    suspend fun write(
        jobId: String,
        name: String,
        kind: String,
        season: Int,
        episode: Int,
        quality: Int,
        url: String,
    ): String {
        val id = newId()
        Repo.db.collection(COL).document(id).set(
            mapOf(
                "jobId" to jobId,
                "name" to name,
                "kind" to kind,
                "season" to season,
                "episode" to episode,
                "quality" to quality,
                "url" to url,
                "host" to hostOf(url),
                "at" to System.currentTimeMillis(),
            )
        ).await()
        return id
    }

    fun query(): Query = Repo.db.collection(COL).orderBy("at", Query.Direction.DESCENDING).limit(60)

    fun of(id: String, d: Map<String, Any?>): PrepResult = PrepResult(
        id = id,
        jobId = (d["jobId"] as? String).orEmpty(),
        name = (d["name"] as? String).orEmpty(),
        kind = (d["kind"] as? String).orEmpty().ifBlank { "movie" },
        season = (d["season"] as? Number)?.toInt() ?: 0,
        episode = (d["episode"] as? Number)?.toInt() ?: 0,
        quality = (d["quality"] as? Number)?.toInt() ?: 0,
        url = (d["url"] as? String).orEmpty(),
        host = (d["host"] as? String).orEmpty(),
        at = (d["at"] as? Number)?.toLong() ?: 0L,
    )
}

/** مفتاح تشغيل/إيقاف القسم كله. الخدمة بتحترمه، والواجهة كمان. */
object PrepSwitch {
    private const val P = "prep"
    private const val K = "on"

    fun on(ctx: Context): Boolean = ctx.getSharedPreferences(P, Context.MODE_PRIVATE).getBoolean(K, false)

    fun set(ctx: Context, v: Boolean) {
        ctx.getSharedPreferences(P, Context.MODE_PRIVATE).edit().putBoolean(K, v).apply()
        if (v) PrepQueueService.start(ctx) else PrepQueueService.stop(ctx)
    }
}

/** حالة الخدمة الظاهرة في الإشعار، عشان يبان إنها شغالة فعلًا */
object PrepState {
    @Volatile var line: String = ""
    @Volatile var running: Boolean = false
}

internal fun prepNow(): Long = System.currentTimeMillis()

internal fun prepJobId(): String = "p" + System.currentTimeMillis().toString(36) +
    Integer.toHexString((Math.random() * 0xFFF).toInt())

/** بيمسح الوظيفة بعد ما النتيجة اتكتبت — النتيجة هي اللي بتفضل */
internal suspend fun prepDeleteJob(jobId: String) {
    try { Repo.db.collection("prepjobs").document(jobId).delete().await() } catch (_: Throwable) {}
}

@Suppress("unused")
internal fun prepFieldDelete(): Any = FieldValue.delete()
