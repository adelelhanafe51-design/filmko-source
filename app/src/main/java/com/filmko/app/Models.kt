package com.filmko.app

import com.google.firebase.firestore.DocumentSnapshot
import java.util.Calendar

data class Quality(val key: String, val label: String, val device: String, val emoji: String)

val QUALITIES = listOf(
    Quality("144", "144p", "الهاتف (توفير باقة)", "📱"),
    Quality("240", "240p", "الهاتف (توفير باقة)", "📱"),
    Quality("360", "360p", "الهاتف", "📱"),
    Quality("480", "480p", "الهاتف", "📱"),
    Quality("720", "720p HD", "الهاتف والتابلت", "📱"),
    Quality("1080", "1080p Full HD", "الكمبيوتر", "💻"),
    Quality("1440", "1440p 2K", "الشاشات الكبيرة", "🖥️"),
    Quality("4k", "4K Ultra HD", "التلفزيون والشاشات الكبيرة", "📺")
)

val SECTIONS = listOf(
    "ar_movie" to "أفلام عربية",
    "fo_movie" to "أفلام أجنبية",
    "ar_series" to "مسلسلات عربية",
    "fo_series" to "مسلسلات أجنبية"
)

val STATUSES = listOf("new" to "جديد", "review" to "قيد المراجعة", "done" to "تم الحل", "rejected" to "مرفوض")

data class Links(
    val main: String = "",
    val play: Map<String, String> = emptyMap(),
    val dl: Map<String, String> = emptyMap()
)

data class Title(
    val id: String,
    val type: String,
    val section: String,
    val name: String,
    val poster: String,
    val year: String,
    val rd: String = "",             // تاريخ الإصدار الكامل yyyy-MM-dd (لو متاح)
    val rating: Double,
    val story: String,
    val cast: List<String>,
    val castIds: List<Long> = emptyList(),
    val country: String,
    val language: String,
    val genre: String,
    val quality: String,
    val seasons: Int,
    val seasonPosters: Map<String, String> = emptyMap(),   // بوستر أصلي لكل موسم من TMDb (sp)
    val createdAt: Long,
    val published: Boolean,
    val links: Links,
    val qrOff: Boolean = false,
    val dlOff: Boolean = false,
    val qn: Long = 0L
) {
    val isSeries: Boolean get() = type == "series"
}

data class Episode(
    val id: String,
    val season: Int,
    val number: Int,
    val name: String,
    val thumb: String,
    val quality: String,
    val createdAt: Long,
    val links: Links
)

private fun Map<String, Any?>.s(k: String): String = (this[k] as? String) ?: ""
private fun Map<String, Any?>.n(k: String): Long = (this[k] as? Number)?.toLong() ?: 0L

internal fun Map<String, Any?>.toLinks(): Links {
    val p = mutableMapOf<String, String>()
    val d = mutableMapOf<String, String>()
    for (q in QUALITIES) {
        s("play${q.key}").trim().takeIf { it.isNotEmpty() }?.let { p[q.key] = it }
        s("dl${q.key}").trim().takeIf { it.isNotEmpty() }?.let { d[q.key] = it }
    }
    return Links(s("main").trim(), p, d)
}

fun DocumentSnapshot.toTitle(): Title? {
    val d = data ?: return null
    return d.toTitle(id)
}

/** نفس البناء من خريطة جاهزة: الفهرس الثابت بيفكها بنفس Seal، فالمنشور بيطلع واحد في الحالتين. */
internal fun Map<String, Any?>.toTitle(id: String): Title? {
    val m: Map<String, Any?> = Seal.open(id, this)
    return Title(
        id = id,
        type = m.s("type").ifEmpty { "movie" },
        section = m.s("section"),
        name = m.s("name"),
        poster = m.s("poster"),
        year = m.s("year"),
        rd = m.s("rd"),
        rating = (m["rating"] as? Number)?.toDouble() ?: 0.0,
        story = m.s("story"),
        cast = (m["cast"] as? List<*>)?.map { it.toString() } ?: emptyList(),
        castIds = (m["castIds"] as? List<*>)?.mapNotNull { (it as? Number)?.toLong() } ?: emptyList(),
        country = m.s("country"),
        language = m.s("language"),
        genre = m.s("genre"),
        quality = m.s("quality"),
        seasons = m.n("seasons").toInt(),
        seasonPosters = (m["sp"] as? Map<*, *>)?.mapNotNull { (k, v) -> (v as? String)?.takeIf { it.isNotBlank() }?.let { k.toString() to it } }?.toMap() ?: emptyMap(),
        createdAt = m.n("createdAt"),
        published = m["published"] != false,
        links = m.toLinks(),
        qrOff = m["qrOff"] == true,
        dlOff = m["dlOff"] == true,
        qn = m.n("qn")
    )
}

fun DocumentSnapshot.toEpisode(): Episode? {
    val d = data ?: return null
    return d.toEpisode(id)
}

/** نفس البناء من خريطة جاهزة: حلقات الملف الثابت بتتفك بنفس Seal كأنها مستند Firestore. */
internal fun Map<String, Any?>.toEpisode(id: String): Episode {
    val m: Map<String, Any?> = Seal.open(id, this)
    return Episode(
        id = id,
        season = m.n("season").toInt(),
        number = m.n("number").toInt(),
        name = m.s("name"),
        thumb = m.s("thumb"),
        quality = m.s("quality"),
        createdAt = m.n("createdAt"),
        links = m.toLinks()
    )
}

// ترتيب العرض: الأحدث في تاريخ (سنة) العمل أولًا، ولو نفس السنة فالأحدث نشرًا.
// عمل قديم يتنشر النهارده يتحط بعد الأحدث منه، وعمل جديد يتنشر يطلع في الأول.
// لو السنة فاضية بنستخدم سنة النشر عشان العمل ما يغرقش في آخر القائمة.
fun Title.releaseYear(): Int {
    val y = year.trim().take(4).toIntOrNull()
    if (y != null && y in 1888..2200) return y
    return if (createdAt > 0) Calendar.getInstance().apply { timeInMillis = createdAt }.get(Calendar.YEAR) else 0
}

fun List<Title>.byRelease(): List<Title> =
    sortedWith(compareByDescending<Title> { it.releaseKey() }.thenByDescending { it.createdAt })

// مفتاح الترتيب: تاريخ الإصدار الكامل لو موجود (ويتوافق مع السنة)، وإلا بداية السنة
fun Title.releaseKey(): String {
    val y = releaseYear()
    val d = rd.trim()
    return if (d.length >= 10 && d.take(4).toIntOrNull() == y) d.take(10) else String.format(java.util.Locale.US, "%04d-01-01", y)
}
