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
        val j = JSONObject(quick(base() + "index.json"))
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
        val j = JSONObject(quick(base() + "e/" + titleId + ".json"))
        val arr = j.optJSONArray("eps") ?: return emptyList()
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("id").ifBlank { "$titleId-$i" }
            episodeOf(id, Seal.open(id, mapOfJson(o)))
        }.sortedWith(compareBy({ it.season }, { it.number }))
    } catch (_: Throwable) { emptyList() }

    /** مهلة قصيرة (1.5 ث): فشل سريع أهم من الانتظار — مفيش تعليق للمستخدم */
    private suspend fun quick(u: String): String = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val c = java.net.URL(u).openConnection() as java.net.HttpURLConnection
        c.connectTimeout = 1500
        c.readTimeout = 1500
        c.useCaches = false
        try {
            c.inputStream.bufferedReader().readText()
        } finally {
            c.disconnect()
        }
    }

    /** إعدادات التطبيق من /cat/app.json (latestCode/minCode/notesAr…) — تتقرا قبل فايرستور */
    suspend fun appCfg(): Map<String, Any?> = try {
        val j = JSONObject(quick(base() + "app.json"))
        j.optJSONObject("cfg")?.let { mapOfJson(it) } ?: emptyMap()
    } catch (_: Throwable) { emptyMap() }

    private val TID = Regex("^(ak[a-z0-9]{10})(?:s[0-9]{2}e[0-9]{3})$")

    /**
     * خريطة المرايا والمفاتيح: /cat/k/<id>.json وبعده /cat/m/<id>.json.
     * الصيغة: vm: "<itemId>_<quality>" -> [روابط]. بنحوّلها لنفس شكل Links بتاع المستند.
     */
    suspend fun links(id: String): Links = try {
        val tid = TID.find(id)?.groupValues?.get(1) ?: id
        var body: String? = null
        for (p in listOf("k/", "m/")) {
            val b = try { quick(base() + p + tid + ".json") } catch (_: Throwable) { null }
            if (!b.isNullOrBlank() && b.trimStart().startsWith("{")) { body = b; break }
        }
        val vm = body?.let { JSONObject(it).optJSONObject("vm") } ?: return Links()
        val play = LinkedHashMap<String, String>()
        val dl = LinkedHashMap<String, String>()
        val keys = vm.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            if (!k.startsWith(id + "_")) continue
            val q = k.removePrefix(id + "_")
            val arr = vm.optJSONArray(k) ?: continue
            val first = (0 until arr.length()).map { arr.optString(it) }.firstOrNull { s ->
                s.startsWith("https://") || s.startsWith("tg://") || s.startsWith("kd://") || s.startsWith("mf://") || s.startsWith("flk://")
            } ?: continue
            play[q] = first
            dl[q] = first
        }
        Links("", play, dl)
    } catch (_: Throwable) { Links() }

    /** كل لينكات عمل واحد من ملف واحد (/cat/k/<titleId>.json أو m) — id -> Links، لمجموعة حلقات مرة واحدة */
    suspend fun allLinks(titleId: String, ids: List<String>): Map<String, Links> = try {
        var body: String? = null
        for (p in listOf("k/", "m/")) {
            val b = try { quick(base() + p + titleId + ".json") } catch (_: Throwable) { null }
            if (!b.isNullOrBlank() && b.trimStart().startsWith("{")) { body = b; break }
        }
        val vm = body?.let { JSONObject(it).optJSONObject("vm") } ?: return emptyMap()
        val out = HashMap<String, Links>()
        for (id in ids) {
            val play = LinkedHashMap<String, String>()
            val dl = LinkedHashMap<String, String>()
            val keys = vm.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                if (!k.startsWith(id + "_")) continue
                val q = k.removePrefix(id + "_")
                val arr = vm.optJSONArray(k) ?: continue
                val first = (0 until arr.length()).map { arr.optString(it) }.firstOrNull { s ->
                    s.startsWith("https://") || s.startsWith("tg://") || s.startsWith("kd://") || s.startsWith("mf://") || s.startsWith("flk://")
                } ?: continue
                play[q] = first
                dl[q] = first
            }
            if (play.isNotEmpty()) out[id] = Links("", play, dl)
        }
        out
    } catch (_: Throwable) { emptyMap() }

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

    // ---------- 167: قراءة متزامنة للمرايا والمفاتيح من الملفات الساكنة (بدون فايرستور) ----------
    /** قراءة نص متزامنة (بتتنادى من خيوط خلفية: التشغيل/التحميل) */
    fun rawSync(path: String, ms: Int = 4000): String? = try {
        val c = java.net.URL(base() + path).openConnection() as java.net.HttpURLConnection
        c.connectTimeout = ms
        c.readTimeout = ms
        c.useCaches = false
        try {
            val t = c.inputStream.bufferedReader().readText()
            if (t.trimStart().startsWith("{")) t else null
        } finally { c.disconnect() }
    } catch (_: Throwable) { null }

    private fun tidOf(id: String): String = TID.find(id)?.groupValues?.get(1) ?: id

    /** مستند المرايا/المفاتيح الساكن: /cat/k/<tid>.json وبعده /cat/m/<tid>.json */
    fun vmSync(id: String): JSONObject? {
        val tid = tidOf(id)
        for (p in listOf("k/", "m/")) {
            val b = rawSync(p + tid + ".json") ?: continue
            try { return JSONObject(b) } catch (_: Throwable) {}
        }
        return null
    }

    /** مفتاح الفيديو (32 بايت) للعنصر: vks.<id> الأول (لكل فيديو مفتاحه)، وبعده vk.k لو ده عنوان مفرد */
    fun keySync(id: String): ByteArray? = try {
        val j = vmSync(id)
        val perItem = j?.optJSONObject("vks")?.optString(id).orEmpty()
        val single = j?.optJSONObject("vk")?.optString("k").orEmpty()
        val k = perItem.ifBlank { if (tidOf(id) == id) single else "" }
        if (k.isBlank()) null else android.util.Base64.decode(k, android.util.Base64.NO_WRAP).takeIf { it.size == 32 }
    } catch (_: Throwable) { null }

    /** روابط المرايا لعنصر واحد: مفتاح <id>_<quality> (وبعده الشكل القديم بالشرطة) */
    fun mirrorsSync(id: String, name: String): List<String> {
        val vm = vmSync(id)?.optJSONObject("vm") ?: return emptyList()
        val plain = name.replace(Regex("[^A-Za-z0-9]"), "_")
        val out = ArrayList<String>()
        for (k in listOf(id + "_" + plain, id + "-" + plain, plain, id + "_" + name)) {
            val a = vm.optJSONArray(k) ?: continue
            for (i in 0 until a.length()) {
                val v = a.optString(i)
                if (v.startsWith("https://") || v.startsWith("tg://") || v.startsWith("kd://") || v.startsWith("mf://")) out.add(v)
            }
            if (out.isNotEmpty()) break
        }
        return out
    }
}
