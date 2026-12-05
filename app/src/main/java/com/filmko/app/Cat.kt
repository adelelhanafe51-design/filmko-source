package com.filmko.app

import org.json.JSONObject

/**
 * كتالوج ساكن (filmko-main.web.app/cat) — بديل لما فايرستور يرد 429 أو يرجع فاضي.
 * نفس صيغة الختم بتاعة المستندات ("_c")، فبنفكها بـSeal.open بنفس معرّف الوثيقة.
 */
object Cat {
    private fun base(): String {
        val b = (Repo.appCfg.value["catBase"] as? String)?.takeIf { it.isNotBlank() }
            ?: "https://filmko-main.web.app/cat/"
        return if (b.endsWith("/")) b else "$b/"
    }

    private fun str(m: Map<String, Any?>, k: String): String = (m[k] as? String) ?: ""
    private fun num(m: Map<String, Any?>, k: String): Long = (m[k] as? Number)?.toLong() ?: 0L
    private fun mapOfJson(o: JSONObject): Map<String, Any?> {
        val m = HashMap<String, Any?>()
        val it = o.keys()
        while (it.hasNext()) { val k = it.next(); m[k] = o.opt(k) }
        return m
    }

    /** كل العناوين المنشورة من الفهرس الساكن */
    suspend fun titles(): List<Title> = try {
        val j = JSONObject(httpGet(base() + "index.json"))
        val arr = j.optJSONArray("titles") ?: return emptyList()
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("id")
            if (id.isBlank()) return@mapNotNull null
            val d = o.optJSONObject("d") ?: JSONObject()
            titleOf(id, Seal.open(id, mapOfJson(d)))
        }
    } catch (_: Throwable) { emptyList() }

    /** حلقات مسلسل من ملفه الساكن /cat/e/<id>.json */
    suspend fun episodes(titleId: String): List<Episode> = try {
        val j = JSONObject(httpGet(base() + "e/" + titleId + ".json"))
        val arr = j.optJSONArray("eps") ?: return emptyList()
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("id").ifBlank { "$titleId-$i" }
            episodeOf(id, Seal.open(id, mapOfJson(o)))
        }.sortedWith(compareBy({ it.season }, { it.number }))
    } catch (_: Throwable) { emptyList() }

    private fun titleOf(id: String, m: Map<String, Any?>): Title? = Title(
        id = id,
        type = str(m, "type").ifEmpty { "movie" },
        section = str(m, "section"),
        name = str(m, "name"),
        poster = str(m, "poster"),
        year = str(m, "year"),
        rd = str(m, "rd"),
        rating = (m["rating"] as? Number)?.toDouble() ?: 0.0,
        story = str(m, "story"),
        cast = (m["cast"] as? List<*>)?.map { it.toString() } ?: emptyList(),
        castIds = (m["castIds"] as? List<*>)?.mapNotNull { (it as? Number)?.toLong() } ?: emptyList(),
        country = str(m, "country"),
        language = str(m, "language"),
        genre = str(m, "genre"),
        quality = str(m, "quality"),
        seasons = num(m, "seasons").toInt(),
        seasonPosters = (m["sp"] as? Map<*, *>)?.mapNotNull { (k, v) -> (v as? String)?.takeIf { it.isNotBlank() }?.let { k.toString() to it } }?.toMap() ?: emptyMap(),
        createdAt = num(m, "createdAt"),
        published = true,
        links = m.toLinks(),
        qrOff = m["qrOff"] == true,
        dlOff = m["dlOff"] == true,
        qn = num(m, "qn")
    )

    private fun episodeOf(id: String, m: Map<String, Any?>): Episode? = Episode(
        id = id,
        season = num(m, "season").toInt(),
        number = num(m, "number").toInt(),
        name = str(m, "name"),
        thumb = str(m, "thumb"),
        quality = str(m, "quality"),
        createdAt = num(m, "createdAt"),
        links = m.toLinks()
    )
}
