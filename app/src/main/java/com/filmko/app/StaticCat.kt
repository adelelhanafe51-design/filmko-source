package com.filmko.app

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * الفهرس الثابت على الـCDN: نسخة من الكتالوج بتتقرا من غير أي قراءة Firestore.
 * الترتيب المتفق عليه (عادل 6:22): Firestore أولاً، وده احتياطي بس لما Firestore يفشل أو يتأخر
 * أو يرجع 429 — وبعد أول 429 الجلسة كلها تكمل على الثابت (Repo.fsDown).
 * نفس صيغة الختم "1.1.<b64>" والـAAD هو معرّف المنشور، فبينفك بنفس Seal من غير أي مفتاح جديد.
 */
object StaticCat {
    const val BASE = "https://filmko-main.web.app/cat/"
    private const val TTL = 60_000L

    private val lock = Any()
    @Volatile private var cached: List<Title>? = null
    @Volatile private var cachedAt = 0L
    private val epCache = java.util.concurrent.ConcurrentHashMap<String, List<Episode>>()
    private val epMiss: MutableSet<String> = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())

    private fun get(u: String, t: Int = 3000): String? {
        var c: HttpURLConnection? = null
        return try {
            c = (URL(u).openConnection() as HttpURLConnection).apply {
                connectTimeout = t
                readTimeout = t
                requestMethod = "GET"
                useCaches = true
                setRequestProperty("Accept", "application/json")
            }
            if (c.responseCode != 200) null else c.inputStream.bufferedReader().use { it.readText() }
        } catch (_: Throwable) {
            null
        } finally {
            try { c?.disconnect() } catch (_: Throwable) {}
        }
    }

    private fun jsonToMap(o: JSONObject): Map<String, Any?> {
        val m = HashMap<String, Any?>()
        val it = o.keys()
        while (it.hasNext()) { val k = it.next(); m[k] = o.opt(k) }
        return m
    }

    /** الكتالوج الثابت (كاش في الذاكرة دقيقة). null معناها الملف مش موجود أو مش مفهوم. */
    fun titles(): List<Title>? {
        cached?.let { if (System.currentTimeMillis() - cachedAt < TTL) return it }
        synchronized(lock) {
            cached?.let { if (System.currentTimeMillis() - cachedAt < TTL) return it }
            val body = get(BASE + "index.json") ?: return cached
            val arr = try { JSONObject(body).optJSONArray("titles") } catch (_: Throwable) { null } ?: return cached
            val out = ArrayList<Title>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id")
                val d = o.optJSONObject("d") ?: continue
                if (id.isEmpty()) continue
                val m = try { Seal.open(id, jsonToMap(d)) } catch (_: Throwable) { null } ?: continue
                m.toTitle(id)?.let { t -> if (t.published) out.add(t) }
            }
            if (out.isEmpty()) return cached
            cached = out
            cachedAt = System.currentTimeMillis()
            return out
        }
    }

    /** حلقات العمل من /cat/e/<id>.json. null معناها الملف لسه مش موجود (بنسجّلها عشان ما نطلبهاش كل مرة). */
    fun episodes(id: String): List<Episode>? {
        epCache[id]?.let { return it }
        if (epMiss.contains(id)) return null
        val body = get(BASE + "e/" + id + ".json") ?: run { epMiss.add(id); return null }
        val arr = try { JSONObject(body).optJSONArray("eps") } catch (_: Throwable) { null } ?: run { epMiss.add(id); return null }
        val out = ArrayList<Episode>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val eid = o.optString("id")
            if (eid.isEmpty()) continue
            val m = jsonToMap(o).toMutableMap()
            m.remove("id")
            out.add(
                Episode(
                    id = eid,
                    season = (m["season"] as? Number)?.toInt() ?: 0,
                    number = (m["number"] as? Number)?.toInt() ?: 0,
                    name = (m["name"] as? String) ?: "",
                    thumb = (m["thumb"] as? String) ?: "",
                    quality = (m["quality"] as? String) ?: "",
                    createdAt = (m["createdAt"] as? Number)?.toLong() ?: 0L,
                    links = m.toLinks()
                )
            )
        }
        out.sortWith(compareBy({ it.season }, { it.number }))
        epCache[id] = out
        return out
    }
}
