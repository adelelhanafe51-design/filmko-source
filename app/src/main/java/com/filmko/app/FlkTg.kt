package com.filmko.app

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/**
 * مراجع تلجرام متعددة الأجزاء: tg://<chat>/m:<manifest fid>
 *
 * الفيديو الكبير بيتقسم لأجزاء أصغر من 19MB، كل جزء رسالة مستند في القناة، وفي الآخر بيان JSON صغير
 * فيه قائمة الأجزاء (file_id + الحجم + البصمة). هنا بنقرا البيان من الووركر ونرجّع الأجزاء جاهزة،
 * والـ FlkDataSource بيقراها ورا بعض كأنها ملف واحد فالمشغل بيشوف تدفق واحد.
 */
object FlkTg {
    class Part(val i: Int, val url: String, val size: Long)
    class Man(val name: String, val size: Long, val parts: List<Part>)

    private val cache = ConcurrentHashMap<String, Man>()

    fun load(ref: String): Man? {
        cache[ref]?.let { return it }
        val t = Flk.userToken()
        if (t.isBlank()) return null
        val u = Flk.PARTS + URLEncoder.encode(ref, "UTF-8") + "&t=" + URLEncoder.encode(t, "UTF-8")
        val o = try { get(u) } catch (_: Exception) { null } ?: return null
        val a = o.optJSONArray("parts") ?: return null
        val l = ArrayList<Part>(a.length())
        for (i in 0 until a.length()) {
            val p = a.optJSONObject(i) ?: continue
            val url = p.optString("url")
            val sz = p.optLong("size", 0L)
            if (url.isBlank() || sz <= 0L) return null
            l.add(Part(p.optInt("i", i), url, sz))
        }
        if (l.isEmpty()) return null
        var sum = 0L
        for (p in l) sum += p.size
        val m = Man(o.optString("name"), o.optLong("size", sum), l)
        cache[ref] = m
        return m
    }

    private fun get(u: String): JSONObject? {
        val c = URL(u).openConnection() as HttpURLConnection
        c.connectTimeout = 15000
        c.readTimeout = 20000
        c.setRequestProperty("Accept", "application/json")
        try {
            if (c.responseCode != 200) return null
            return JSONObject(c.inputStream.readBytes().toString(Charsets.UTF_8))
        } finally {
            try { c.disconnect() } catch (_: Exception) {}
        }
    }
}
