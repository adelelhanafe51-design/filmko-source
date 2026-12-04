package com.filmko.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.Locale

// =====================================================================
//  توافق وتكامل — النواة: الشبكة + حفظ المفاتيح + TMDb + الذكاء الاصطناعي + VidLink
//  لا يوجد هنا أي تعديل على عمل VidLink نفسه: نفس واجهات GitHub ونفس أسماء الملفات
// =====================================================================

private fun JSONObject.s(k: String): String = if (isNull(k)) "" else optString(k)

// ---------------------------------------------------------------- HTTP
object Http {
    class Res(val code: Int, val body: String, val scopes: String = "")

    // code = -1 يعني: لا يوجد اتصال / انتهت المهلة
    suspend fun call(
        method: String,
        url: String,
        headers: Map<String, String> = emptyMap(),
        json: String? = null
    ): Res = withContext(Dispatchers.IO) {
        try {
            val b = Request.Builder().url(url)
            for ((k, v) in headers) b.header(k, v)
            val body = json?.toRequestBody("application/json; charset=utf-8".toMediaType())
            when (method) {
                "GET" -> b.get()
                "DELETE" -> b.delete()
                else -> b.method(method, body ?: "".toRequestBody(null))
            }
            Net.client.newCall(b.build()).execute().use { r ->
                Res(r.code, r.body?.string().orEmpty(), r.header("x-oauth-scopes").orEmpty())
            }
        } catch (e: Exception) {
            Res(-1, e.message.orEmpty())
        }
    }
}

// ---------------------------------------------------------------- المفاتيح (مجموعة secrets: للمدير فقط)
object Integ {
    const val TMDB = "tmdb"            // نفس المستند القديم، فالمفتاح المحفوظ سابقًا يستمر
    const val GEMINI = "gemini"
    const val OPENAI = "openai"
    const val ANTHROPIC = "anthropic"
    const val VIDLINK = "vidlink"
    const val PILOT = "pilot"
    const val ENC = "enc"              // تشفير الفيديو: key = المفتاح الخاص (للمدير فقط)، extra.pub = العام

    class Cfg(
        val key: String = "",
        val enabled: Boolean = false,
        val extra: Map<String, String> = emptyMap()
    ) {
        val ready: Boolean get() = enabled && key.isNotBlank()
        fun x(k: String, d: String = ""): String = extra[k]?.takeIf { it.isNotBlank() } ?: d
        fun flag(k: String, d: Boolean): Boolean = extra[k]?.let { it == "1" } ?: d
    }

    private val IDS = listOf(TMDB, GEMINI, OPENAI, ANTHROPIC, VIDLINK, PILOT, ENC)

    val cfgs = MutableStateFlow<Map<String, Cfg>>(emptyMap())

    fun defaultPilot() = Cfg(
        "", true,
        mapOf("publish" to "1", "incomplete" to "1", "direct" to "1")
    )

    fun get(id: String): Cfg = cfgs.value[id] ?: if (id == PILOT) defaultPilot() else Cfg()

    private fun parse(id: String, d0: Map<String, Any?>): Cfg {
        // الوثيقة ممكن تكون مختومة "_c" (AAD = مسار الوثيقة) أو نص عادي قديم
        val d = Seal.open("secrets/$id", d0)
        val key = (d["key"] as? String).orEmpty()
        val en = (d["enabled"] as? Boolean) ?: key.isNotBlank()
        val ex = HashMap<String, String>()
        for ((k, v) in d) {
            if (k == "key" || k == "enabled" || k == "savedAt") continue
            when (v) {
                is String -> ex[k] = v
                is Boolean -> ex[k] = if (v) "1" else "0"
                is Number -> ex[k] = v.toString()
            }
        }
        return Cfg(key, en, ex)
    }

    suspend fun loadAll() {
        val m = HashMap<String, Cfg>()
        for (id in IDS) {
            try {
                val d = withTimeoutOrNull(15_000L) { Repo.db.collection("secrets").document(id).get().await() }
                if (d != null && d.exists()) m[id] = parse(id, d.data ?: emptyMap())
            } catch (e: Exception) {
            }
        }
        if (m.isNotEmpty()) cfgs.value = cfgs.value + m
    }

    private fun toMap(c: Cfg): HashMap<String, Any> {
        val m = HashMap<String, Any>()
        m["key"] = c.key
        m["enabled"] = c.enabled
        for ((k, v) in c.extra) m[k] = v
        return m
    }

    suspend fun save(id: String, c: Cfg) {
        cfgs.value = cfgs.value + (id to c)
        val blob = Seal.seal("secrets/$id", toMap(c))
        val body = if (blob != null) mapOf("_c" to blob) else toMap(c)
        withTimeoutOrNull(15_000L) { Repo.db.collection("secrets").document(id).set(body).await() }
    }

    // نسخة احتياطية لآخر إعداد ناجح (يُستعاد بضغطة لو تعطل الأساسي)
    suspend fun backup(id: String, c: Cfg) {
        try {
            val m = toMap(c)
            m["savedAt"] = System.currentTimeMillis()
            val blob = Seal.seal("secrets/${id}_bk", m)
            withTimeoutOrNull(15_000L) { Repo.db.collection("secrets").document(id + "_bk").set(if (blob != null) mapOf("_c" to blob) else m).await() }
        } catch (e: Exception) {
        }
    }

    suspend fun restore(id: String): Cfg? {
        return try {
            val d = withTimeoutOrNull(15_000L) { Repo.db.collection("secrets").document(id + "_bk").get().await() }
            if (d == null || !d.exists()) null
            else {
                val c = parse(id, d.data ?: emptyMap())
                save(id, c)
                c
            }
        } catch (e: Exception) {
            null
        }
    }
}

// ---------------------------------------------------------------- بيانات العمل
data class Meta(
    val name: String = "",
    val poster: String = "",
    val story: String = "",
    val genre: String = "",
    val year: String = "",
    val rd: String = "",
    val country: String = "",
    val language: String = "",
    val rating: Double = 0.0,
    val cast: List<String> = emptyList(),
    val seasons: Int = 0,
    val tmdbId: Long = 0L,
    val section: String = ""
) {
    val complete: Boolean get() = poster.isNotBlank() && story.isNotBlank()
}

// قواعد التصنيف بدون ذكاء اصطناعي: لغة/نوع العمل -> أقرب قسم موجود فعلًا في SECTIONS
fun guessSection(m: Meta, type: String, fallback: String): String {
    fun norm(s: String) = s.replace("أ", "ا").replace("إ", "ا").replace("آ", "ا")
        .replace("ى", "ي").replace("ة", "ه")

    fun typeOk(label: String): Boolean {
        val n = norm(label)
        val hasS = n.contains("مسلسل")
        val hasM = n.contains("فيلم") || n.contains("افلام")
        return if (type == "series") !hasM || hasS else !hasS || hasM
    }

    val g = norm(m.genre)
    val l = norm(m.language)
    val wants = ArrayList<List<String>>()
    if (g.contains("انيميشن") || g.contains("رسوم")) wants.add(listOf("كرتون", "انمي", "انيميشن", "اطفال"))
    if (g.contains("وثائق")) wants.add(listOf("وثائق"))
    when {
        l.contains("عربي") -> wants.add(listOf("عرب", "مصر"))
        l.contains("هندي") -> wants.add(listOf("هند"))
        l.contains("تركي") -> wants.add(listOf("ترك"))
        l.contains("كوري") -> wants.add(listOf("كور", "اسيو"))
        l.contains("ياباني") -> wants.add(listOf("انمي", "ياباني", "اسيو"))
        l.isNotBlank() -> wants.add(listOf("اجنب"))
    }
    for (w in wants) {
        val hit = SECTIONS.firstOrNull { s -> typeOk(s.second) && w.any { norm(s.second).contains(it) } }
        if (hit != null) return hit.first
    }
    if (SECTIONS.any { it.first == fallback }) return fallback
    return SECTIONS.firstOrNull { typeOk(it.second) }?.first ?: SECTIONS.firstOrNull()?.first.orEmpty()
}

// ---------------------------------------------------------------- TMDb
fun hasArabic(s: String): Boolean = s.any { it in '\u0600'..'\u06FF' }

object Tmdb {
    class Hit(val id: Long, val type: String, val title: String, val year: String, val poster: String)

    private fun build(key: String, path: String, lang: String, q: String): Pair<String, Map<String, String>> {
        val k = key.trim()
        val v4 = k.length > 40 || k.startsWith("eyJ")
        val u = "https://api.themoviedb.org/3/$path?language=$lang$q" + if (v4) "" else "&api_key=$k"
        return u to (if (v4) mapOf("Authorization" to "Bearer $k") else emptyMap())
    }

    // يرمي IOException عند انقطاع الاتصال، ويرجع null عند خطأ من الخدمة
    private suspend fun getJson(path: String, q: String = "", lang: String = "ar", key: String = ""): JSONObject? {
        val (u, h) = build(key.ifBlank { Integ.get(Integ.TMDB).key }, path, lang, q)
        val r = Http.call("GET", u, h)
        if (r.code == -1) throw IOException("offline")
        if (r.code != 200) return null
        return try { JSONObject(r.body) } catch (e: Exception) { null }
    }

    /** مفتاح TMDb من secrets/tmdb — يقرأ النص العادي (القديم) أو المختوم "_c" (الجديد) */
    suspend fun serverKey(): String {
        val d = try { Repo.db.collection("secrets").document("tmdb").get().await() } catch (_: Throwable) { return "" }
        val m = d.data ?: return ""
        val o = Seal.open("secrets/tmdb", m)
        return ((o["key"] as? String) ?: (o["api_key"] as? String) ?: "").trim()
    }

    suspend fun test(key: String): String {
        return try {
            if (getJson("configuration", key = key) != null) "✓ مفتاح TMDb شغال" else "✗ المفتاح غير صحيح"
        } catch (e: IOException) {
            "✗ لا يوجد اتصال بالإنترنت"
        }
    }

    suspend fun search(type: String, query: String): List<Hit>? {
        val kind = if (type == "series") "tv" else "movie"
        // الفيلم العربي (لغته الأصلية عربي) -> اسم وبوستر عربي، أي فيلم أجنبي -> اسم وبوستر إنجليزي حتى لو البحث بالعربي
        val q = "&query=" + URLEncoder.encode(query, "UTF-8")
        val j = getJson("search/$kind", q, lang = "ar") ?: return null
        val en = try { getJson("search/$kind", q, lang = "en-US") } catch (e: IOException) { null }
        val enById = HashMap<Long, JSONObject>()
        en?.optJSONArray("results")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let { enById[it.optLong("id")] = it } }
        val arr = j.optJSONArray("results") ?: return emptyList()
        val out = ArrayList<Hit>()
        for (i in 0 until minOf(arr.length(), 8)) {
            var o = arr.optJSONObject(i) ?: continue
            val arO = o
            if (o.s("original_language") != "ar") enById[o.optLong("id")]?.let { o = it }
            val origT = o.s(if (kind == "tv") "original_name" else "original_title")
            val locT = arO.s(if (kind == "tv") "name" else "title")
            val enT = enById[o.optLong("id")]?.s(if (kind == "tv") "name" else "title").orEmpty()
            // عربي متسوّق باسم إنجليزي: المعرب ترجمة (مش الاسم) -> الإنجليزي
            val title = if (o.s("original_language") == "ar" && origT.isNotBlank() && locT.isNotBlank() && origT != locT) enT.ifBlank { origT } else origT.ifBlank { locT }
            val date = o.s(if (kind == "tv") "first_air_date" else "release_date")
            val pp = o.s("poster_path")
            out.add(Hit(o.optLong("id"), type, title, date.take(4), if (pp.isNotBlank()) "https://image.tmdb.org/t/p/w500$pp" else ""))
        }
        return out
    }

    private val LANGS = mapOf(
        "ar" to "العربية", "en" to "الإنجليزية", "hi" to "الهندية", "tr" to "التركية", "ko" to "الكورية",
        "ja" to "اليابانية", "fr" to "الفرنسية", "es" to "الإسبانية", "de" to "الألمانية", "it" to "الإيطالية",
        "zh" to "الصينية", "ru" to "الروسية", "pt" to "البرتغالية", "fa" to "الفارسية", "ur" to "الأردية"
    )

    private fun countryAr(code: String): String =
        try { Locale("", code).getDisplayCountry(Locale("ar")).ifBlank { code } } catch (e: Exception) { code }

    suspend fun details(type: String, id: Long, english: Boolean = false): Meta? {
        val tv = type == "series"
        val kind = if (tv) "tv" else "movie"
        val j = getJson("$kind/$id", "&append_to_response=credits") ?: return null
        var story = j.s("overview")
        if (story.isBlank()) {
            story = try { getJson("$kind/$id", lang = "en")?.s("overview").orEmpty() } catch (e: IOException) { "" }
        }
        val genres = ArrayList<String>()
        j.optJSONArray("genres")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.s("name")?.takeIf { it.isNotBlank() }?.let { genres.add(it) } }
        val codes = ArrayList<String>()
        if (tv) j.optJSONArray("origin_country")?.let { a -> for (i in 0 until a.length()) codes.add(a.optString(i)) }
        else j.optJSONArray("production_countries")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.s("iso_3166_1")?.let { codes.add(it) } }
        val cast = ArrayList<String>()
        j.optJSONObject("credits")?.optJSONArray("cast")?.let { a ->
            for (i in 0 until minOf(a.length(), 10)) a.optJSONObject(i)?.s("name")?.takeIf { it.isNotBlank() }?.let { cast.add(it) }
        }
        var pp = j.s("poster_path")
        // الاسم المعروض: الأصلي دايمًا، ولو عربي متسوّق باسم إنجليزي (المعرب ترجمة) يعرض الإنجليزي
        val origT = j.s(if (tv) "original_name" else "original_title")
        val locT = j.s(if (tv) "name" else "title")
        var title = origT.ifBlank { locT }
        if (j.s("original_language") == "ar" && origT.isNotBlank() && locT.isNotBlank() && origT != locT) {
            val en = try { getJson("$kind/$id", lang = "en-US") } catch (e: IOException) { null }
            en?.s(if (tv) "name" else "title")?.takeIf { it.isNotBlank() }?.let { title = it }
        }
        if (english || j.s("original_language") != "ar") {
            // الأجنبي: البوستر الأصلي (en-US) — القصة وباقي البيانات تفضل بالعربي
            val en = try { getJson("$kind/$id", lang = "en-US") } catch (e: IOException) { null }
            if (en != null) {
                en.s("poster_path").takeIf { it.isNotBlank() }?.let { pp = it }
            }
        }
        val date = j.s(if (tv) "first_air_date" else "release_date")
        val lc = j.s("original_language")
        return Meta(
            name = title,
            poster = if (pp.isNotBlank()) "https://image.tmdb.org/t/p/w500$pp" else "",
            story = story,
            genre = genres.joinToString("، "),
            year = date.take(4), rd = date.take(10),
            country = codes.filter { it.isNotBlank() }.take(2).joinToString("، ") { countryAr(it) },
            language = LANGS[lc] ?: lc,
            rating = Math.round(j.optDouble("vote_average", 0.0) * 10) / 10.0,
            cast = cast,
            seasons = if (tv) j.optInt("number_of_seasons", 0) else 0,
            tmdbId = id
        )
    }
}

// ---------------------------------------------------------------- الذكاء الاصطناعي (جمناي / OpenAI-متوافق / Claude)
object Ai {
    val ORDER = listOf(Integ.GEMINI, Integ.OPENAI, Integ.ANTHROPIC)

    val DEFAULT_MODEL = mapOf(
        Integ.GEMINI to "gemini-2.0-flash",
        Integ.OPENAI to "gpt-4o-mini",
        Integ.ANTHROPIC to "claude-haiku-5-5"
    )
    const val DEFAULT_OPENAI_BASE = "https://api.openai.com/v1"

    fun ready(): List<String> = ORDER.filter { Integ.get(it).ready }

    // يرجع نص الرد، أو null عند فشل الخدمة، ويرمي IOException عند انقطاع الاتصال
    suspend fun callOne(id: String, c: Integ.Cfg, system: String, prompt: String): String? {
        val model = c.x("model", DEFAULT_MODEL[id].orEmpty())
        val key = c.key.trim()
        val res: Http.Res
        when (id) {
            Integ.GEMINI -> {
                val body = JSONObject()
                    .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
                    .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
                    .put("generationConfig", JSONObject().put("temperature", 0.2))
                res = Http.call(
                    "POST", "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent",
                    mapOf("x-goog-api-key" to key), body.toString()
                )
            }
            Integ.OPENAI -> {
                val base = c.x("base", DEFAULT_OPENAI_BASE).trimEnd('/')
                val body = JSONObject().put("model", model).put("temperature", 0.2).put(
                    "messages", JSONArray()
                        .put(JSONObject().put("role", "system").put("content", system))
                        .put(JSONObject().put("role", "user").put("content", prompt))
                )
                res = Http.call("POST", "$base/chat/completions", mapOf("Authorization" to "Bearer $key"), body.toString())
            }
            else -> {
                val body = JSONObject().put("model", model).put("max_tokens", 1024).put("system", system).put(
                    "messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt))
                )
                res = Http.call(
                    "POST", "https://api.anthropic.com/v1/messages",
                    mapOf("x-api-key" to key, "anthropic-version" to "2023-06-01"), body.toString()
                )
            }
        }
        if (res.code == -1) throw IOException("offline")
        if (res.code != 200) return null
        return try {
            val j = JSONObject(res.body)
            when (id) {
                Integ.GEMINI -> j.getJSONArray("candidates").getJSONObject(0).getJSONObject("content")
                    .getJSONArray("parts").getJSONObject(0).getString("text")
                Integ.OPENAI -> j.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
                else -> j.getJSONArray("content").getJSONObject(0).getString("text")
            }
        } catch (e: Exception) {
            null
        }
    }

    suspend fun test(id: String, c: Integ.Cfg): String {
        return try {
            val r = callOne(id, c, "Reply with the single word OK.", "ping")
            if (r != null) "✓ النموذج شغال" else "✗ المفتاح أو اسم النموذج غير صحيح"
        } catch (e: IOException) {
            "✗ لا يوجد اتصال بالإنترنت"
        }
    }

    // يجرّب المزوّدين المفعّلين بالترتيب: لو الأول تعطل ينتقل للتالي تلقائيًا
    suspend fun ask(system: String, prompt: String): String? {
        var offline = false
        for (id in ready()) {
            try {
                val r = callOne(id, Integ.get(id), system, prompt)
                if (!r.isNullOrBlank()) return r
            } catch (e: IOException) {
                offline = true
            }
        }
        if (offline) throw IOException("offline")
        return null
    }

    private fun extractJson(t: String): JSONObject? {
        val a = t.indexOf('{')
        val b = t.lastIndexOf('}')
        if (a < 0 || b <= a) return null
        return try { JSONObject(t.substring(a, b + 1)) } catch (e: Exception) { null }
    }

    // يكمّل الخانات الناقصة فقط ولا يكتب فوق بيانات TMDb الموجودة
    suspend fun enrich(type: String, title: String, known: Meta): Meta? {
        val sections = SECTIONS.joinToString("\n") { "${it.first} = ${it.second}" }
        val kj = JSONObject()
            .put("name", known.name).put("story", known.story).put("genre", known.genre).put("year", known.year)
            .put("country", known.country).put("language", known.language).put("cast", JSONArray(known.cast))
        val system = "You fill metadata for an Arabic movie/series streaming catalog. " +
            "Answer with ONE JSON object only, no markdown, no extra text."
        val prompt = "type=${if (type == "series") "series" else "movie"}\nuser_title=\"$title\"\nknown=$kj\n\n" +
            "Return JSON with keys: name, story, genre, country, language, year, cast (array of up to 8 names), section.\n" +
            "Rules: write Arabic. Keep non-empty known values unless clearly wrong. Never invent facts; use \"\" or [] when unsure. " +
            "story = 2-3 Arabic sentences, no spoilers. year = 4 digits or \"\". " +
            "section must be exactly one of these keys (left side):\n$sections"
        val txt = ask(system, prompt) ?: return null
        val j = extractJson(txt) ?: return null
        val cast = ArrayList<String>()
        j.optJSONArray("cast")?.let { a -> for (i in 0 until minOf(a.length(), 8)) a.optString(i).takeIf { it.isNotBlank() }?.let { cast.add(it) } }
        val sec = j.s("section")
        return known.copy(
            name = known.name.ifBlank { j.s("name") },
            story = known.story.ifBlank { j.s("story") },
            genre = known.genre.ifBlank { j.s("genre") },
            country = known.country.ifBlank { j.s("country") },
            language = known.language.ifBlank { j.s("language") },
            year = known.year.ifBlank { j.s("year").take(4) },
            cast = if (known.cast.isEmpty()) cast else known.cast,
            section = if (SECTIONS.any { it.first == sec }) sec else ""
        )
    }
}

// ---------------------------------------------------------------- VidLink (نفس منطق التطبيق الأصلي بدون أي تغيير)
object VidLink {
    class Status(val state: String, val qs: List<Int> = emptyList(), val legacy: Boolean = false, val err: String = "", val enc: Boolean = false)
    class LinkSet(val main: String, val play: Map<String, String>, val dl: Map<String, String>, val label: String)

    // المصدر الأساسي من مصادر الفيديو، ولو مفيش يرجع للإعداد القديم
    fun cfg() = Sources.activeCfg(Sources.VIDEO) ?: Integ.get(Integ.VIDLINK)
    fun repo(): String = cfg().x("repo")

    /** يشغّل workflow على المستودع فورًا (نفس توكن الرفع). بيرجع true لو GitHub قبل الطلب (204) */
    suspend fun dispatch(wf: String, inputs: Map<String, String>): Boolean = try {
        val j = JSONObject()
        for ((k, v) in inputs) j.put(k, v)
        gh("/actions/workflows/$wf/dispatches", "POST", JSONObject().put("ref", "main").put("inputs", j).toString()).code == 204
    } catch (e: Exception) { false }

    private fun hdr(tok: String = cfg().key.trim()) =
        mapOf("Authorization" to "Bearer $tok", "Accept" to "application/vnd.github+json")

    // الطلبات بتتم على نفس المستودع (repo()) بـتوكن من المجموعة المفعّلة، و401 معناها الحساب ده بره
    // فبيتحوّل الطلب لحساب تاني. 403 مش بنبدّل عليها: غالبًا صلاحية ناقصة مش توكن ميت.
    private suspend fun gh(path: String, method: String = "GET", json: String? = null): Http.Res {
        val r = repo()
        val url = "https://api.github.com/repos/$r$path"
        // نفس قاعدة الـPool: كل التوكنات المفعّلة بتشارك. الطلب بيتعمل باللي عليه الدور،
        // ولو الحساب رفض (401) الطلب بيتحوّل فورًا لحساب تاني من غير تهدئة ولا ترتيب أساسي
        val order = Sources.retryOrder(Sources.VIDEO)
        if (order.isEmpty()) return Http.call(method, url, hdr(), json)
        var last: Http.Res? = null
        for (s in order) {
            val res = Http.call(method, url, hdr(s.key.trim()), json)
            if (res.code == 401) { last = res; continue }
            return res
        }
        return last ?: Http.call(method, url, hdr(), json)
    }

    fun mkId(): String {
        val r = (1..3).map { "abcdefghijklmnopqrstuvwxyz0123456789"[(Math.random() * 36).toInt()] }.joinToString("")
        return java.lang.Long.toString(System.currentTimeMillis(), 36) + r
    }

    // نفس pickUrl في vidlink: رابط/ماجنت/هاش/نطاق بدون http
    fun pickUrl(t0: String): String {
        val t = t0.trim()
        Regex("""(magnet:\?[^\s]+|(?:https?|ftps?)://[^\s"'<>]+)""", RegexOption.IGNORE_CASE).find(t)?.let { m ->
            val v = m.groupValues[1]
            // ماجنت: نشيل اسم العرض (dn=) عشان اسم العمل ما يظهر في سجل GitHub، والتحميل بيشتغل من غيره
            return if (v.startsWith("magnet:", true)) v.replace(Regex("([?&])dn=[^&]*&?", RegexOption.IGNORE_CASE), "\$1").trimEnd('&')
            else v.trimEnd(')', ']', '}', '>', '.', ',', ';')
        }
        if (Regex("^[0-9a-fA-F]{40}$").matches(t)) return "magnet:?xt=urn:btih:$t"
        Regex("""^((?:www\.)?[a-z0-9-]+(?:\.[a-z0-9-]+)+/[^\s"'<>]+)$""", RegexOption.IGNORE_CASE).find(t)?.let {
            return "https://" + it.groupValues[1]
        }
        return ""
    }

    suspend fun login(token: String): String? {
        val r = Http.call("GET", "https://api.github.com/user", hdr(token.trim()))
        if (r.code != 200) return null
        return try { JSONObject(r.body).s("login").ifBlank { null } } catch (e: Exception) { null }
    }

    suspend fun test(c: Integ.Cfg): String {
        val r = Http.call("GET", "https://api.github.com/user", hdr(c.key.trim()))
        if (r.code == -1) return "✗ لا يوجد اتصال بالإنترنت"
        if (r.code != 200) return "✗ التوكن غير صحيح أو منتهي"
        val sc = r.scopes
        if (sc.isNotBlank() && !(sc.contains("repo") && sc.contains("workflow"))) return "✗ التوكن ناقص صلاحيات: لازم repo + workflow"
        val repo = c.x("repo")
        if (repo.indexOf('/') < 1) return "✗ اكتب المستودع بصيغة user/repo"
        val rr = Http.call("GET", "https://api.github.com/repos/$repo", hdr(c.key.trim()))
        if (rr.code == 404) return "✗ المستودع غير موجود: اضغط «ربط وتشغيل كل حاجة» في النشر التلقائي"
        if (rr.code != 200) return "✗ تعذر الوصول للمستودع (${rr.code})"
        val wf = Http.call("GET", "https://api.github.com/repos/$repo/actions/workflows/fetch.yml", hdr(c.key.trim()))
        if (wf.code != 200) return "✗ ملف fetch.yml غير موجود: اضغط «ربط وتشغيل كل حاجة» في النشر التلقائي"
        return "✓ VidLink جاهز ($repo)"
    }

    // يطابق vidlink.exists + send
    suspend fun send(id: String, src: String, name: String, parts: Boolean = false, nseg: Int = 0, segq: String = ""): String {
        val rr = gh("/actions/workflows/fetch.yml/runs?per_page=40")
        if (rr.code == -1) return "offline"
        if (rr.code == 200) {
            val arr = try { JSONObject(rr.body).optJSONArray("workflow_runs") } catch (e: Exception) { null }
            if (arr != null) for (i in 0 until arr.length()) {
                if (arr.optJSONObject(i)?.s("display_title") == "fetch $id") return "exists"
            }
        }
        syncWorkflow()
        val ins = JSONObject().put("url", src).put("id", id)
        // parts=1 معناها الشرائح اترفعت خلاص من ماكينات Harness: خط الأنابيب يقراها زي ما هي
        // وميعملش إصدار جديد ولا يمسح اللي موجود. من غيرها السلوك القديم بالحرف.
        if (parts && nseg > 0 && segq.isNotBlank()) {
            ins.put("parts", "1").put("nseg", nseg.toString()).put("segq", segq)
        }
        val body = JSONObject().put("ref", "main").put("inputs", ins)
        val r = gh("/actions/workflows/fetch.yml/dispatches", "POST", body.toString())
        return when (r.code) {
            204 -> "ok"
            -1 -> "offline"
            401, 403, 404 -> "auth"
            else -> "err:خطأ من GitHub (${r.code})"
        }
    }

    // يحدّث fetch.yml في المستودع تلقائيًا لو نسخته أقدم من اللي جوه التطبيق (عشان الجودات الجديدة تشتغل من غير تدخل)
    private var wfSynced = false
    private suspend fun syncWorkflow() {
        if (wfSynced) return
        try {
            val mine = Repo.appCtx.assets.open("fetch.yml").bufferedReader().use { it.readText() }
            val api = "/contents/.github/workflows/fetch.yml"
            val cur = gh("$api?ref=main")
            var sha = ""
            if (cur.code == 200) {
                val jo = JSONObject(cur.body)
                sha = jo.optString("sha")
                val remote = String(android.util.Base64.decode(jo.optString("content").replace("\n", ""), android.util.Base64.DEFAULT), Charsets.UTF_8)
                if (remote == mine) { wfSynced = true; return }
                // ما نكتبش نسخة أقدم فوق نسخة أحدث (ده اللي كان بيرجّع التحويل المتسلسل البطيء)
                fun ver(t: String) = Regex("filmko-wf:\\s*(\\d+)").find(t.take(200))?.groupValues?.get(1)?.toIntOrNull() ?: 0
                if (ver(remote) >= ver(mine)) { wfSynced = true; return }
            } else if (cur.code != 404) return
            val body = JSONObject().put("message", "filmko: update fetch workflow").put("branch", "main")
                .put("content", android.util.Base64.encodeToString(mine.toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP))
            if (sha.isNotBlank()) body.put("sha", sha)
            val r = gh(api, "PUT", body.toString())
            if (r.code == 200 || r.code == 201) wfSynced = true
        } catch (e: Exception) { }
    }

    // يطابق vidlink.check + applyRel
    suspend fun check(id: String): Status {
        val r = gh("/releases/tags/v-$id")
        if (r.code == -1) return Status("offline")
        if (r.code == 401 || r.code == 403) return Status("auth")
        var rel: JSONObject? = null
        if (r.code == 200) rel = try { JSONObject(r.body) } catch (e: Exception) { null }
        val rr = gh("/actions/workflows/fetch.yml/runs?per_page=40")
        if (rr.code == -1) return Status("offline")
        var ok = false
        var run: JSONObject? = null
        if (rr.code == 200) {
            ok = true
            val arr = try { JSONObject(rr.body).optJSONArray("workflow_runs") } catch (e: Exception) { null }
            if (arr != null) for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                if (o.s("display_title") == "fetch $id") { run = o; break }
            }
        }
        if (rel != null) {
            val fin = if (run != null) (run.s("status") == "completed" && run.s("conclusion") == "success") else ok
            if (fin) {
                val qs = ArrayList<Int>()
                var legacy = false
                val fqs = ArrayList<Int>()
                var flegacy = false
                var hasKey = false
                val re = Regex("^" + Regex.escape(id) + "-(\\d+)\\.mp4$")
                val reF = Regex("^" + Regex.escape(id) + "-(\\d+)\\.flk$")
                val assets = rel.optJSONArray("assets")
                if (assets != null) for (i in 0 until assets.length()) {
                    val a = assets.optJSONObject(i) ?: continue
                    if (a.s("state") != "uploaded") continue
                    val n = a.s("name")
                    val m = re.find(n)
                    val mf = reF.find(n)
                    if (m != null) qs.add(m.groupValues[1].toInt())
                    else if (n == "$id.mp4") legacy = true
                    else if (mf != null) fqs.add(mf.groupValues[1].toInt())
                    else if (n == "$id.flk") flegacy = true
                    else if (n == "$id.key") hasKey = true
                }
                if (FlkAdmin.enabled()) {
                    // مشفّر وجاهز: ملفات flk + مفتاح الفيديو
                    if (hasKey && fqs.isNotEmpty()) return Status("ready", fqs.sorted(), false, enc = true)
                    if (hasKey && flegacy) return Status("ready", emptyList(), true, enc = true)
                    // فيه نسخة عادية لسه ما اتشفرتش: شغّل/تابع التشفير على GitHub
                    if (qs.isNotEmpty() || legacy) return encStep(id)
                } else {
                    if (qs.isNotEmpty()) return Status("ready", qs.sorted())
                    if (legacy) return Status("ready", emptyList(), true)
                    // تشفير اتعمل قبل كده لكن مفعّل دلوقتي لا: ما نقدرش نربط ملفات مشفرة
                    if ((fqs.isNotEmpty() || flegacy) && hasKey) return Status("ready", fqs.sorted(), flegacy && fqs.isEmpty(), enc = true)
                }
            }
        }
        if (run != null) {
            if (run.s("status") == "completed") {
                if (run.s("conclusion") != "success") return Status("error", err = "فشل التحميل: الرابط منتهي أو محمي أو مربوط بجهازك (جرّب رابط تاني)")
            } else if (run.s("status") == "in_progress") return Status("running")
        }
        return Status("queue")
    }

    // ------------------------------------------------ التشفير على GitHub (workflow اسمه enc.yml)
    private val encRetry: MutableSet<String> = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())
    private val encDone = java.util.concurrent.ConcurrentHashMap<String, Int>()

    // "إعادة المحاولة" من المدير بتسمح بإعادة تشغيل تشفير فشل قبل كده
    fun allowEncRetry(id: String) { encRetry.add(id); encDone.remove(id); encAuto.remove(id) }

    // إعادة تشغيل تلقائية لو التشفير فشل (مرتين كحد أقصى) قبل ما نبلّغ بخطأ نهائي
    private val encAuto = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private val encAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private suspend fun encStep(id: String): Status {
        val rr = gh("/actions/workflows/enc.yml/runs?per_page=30")
        if (rr.code == -1) return Status("offline")
        var run: JSONObject? = null
        if (rr.code == 200) {
            val arr = try { JSONObject(rr.body).optJSONArray("workflow_runs") } catch (e: Exception) { null }
            if (arr != null) for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                if (o.s("display_title").contains(id)) { run = o; break }
            }
        }
        if (run != null) {
            if (run.s("status") != "completed") return Status("encrypting")
            if (run.s("conclusion") == "success") {
                // انتهى بنجاح لكن الملفات لسه مش ظاهرة: نديها كام دورة ثم نبلّغ
                val n = (encDone[id] ?: 0) + 1
                encDone[id] = n
                return if (n < 4) Status("encrypting")
                else Status("error", err = "انتهى التشفير لكن الملفات المشفرة مش موجودة: راجع Actions في المستودع")
            }
            // لسه ما عدّتش مهلة التشغيل الأخير: ننتظر ظهور التشغيل الجديد بدل ما نعدّه فشل
            if ((System.currentTimeMillis() - (encAt[id] ?: 0L)) < 120_000L) return Status("encrypting")
            val tries = encAuto[id] ?: 0
            if (!encRetry.remove(id) && tries >= 2) {
                return Status("error", err = "فشل التشفير على GitHub بعد إعادة المحاولة تلقائيًا: راجع تبويب Actions في المستودع ثم اضغط إعادة المحاولة")
            }
            if (tries < 2) encAuto[id] = tries + 1
        }
        val body = JSONObject().put("ref", "main").put("inputs", JSONObject().put("id", id))
        val d = gh("/actions/workflows/enc.yml/dispatches", "POST", body.toString())
        return when (d.code) {
            204 -> { encAt[id] = System.currentTimeMillis(); Status("encrypting") }
            -1 -> Status("offline")
            401, 403, 404 -> Status("error", err = "ملف التشفير enc.yml مش موجود في المستودع: فعّل التشفير من توافق وتكامل")
            else -> Status("error", err = "تعذر تشغيل التشفير (${d.code})")
        }
    }

    private fun qKey(q: Int): String? {
        // أقرب مستوى: أي ارتفاع غير قياسي (مثلًا 816 أو 540) يتصنّف على أقرب جودة بدل ما يتحسب 4K بالغلط
        val tag = when { q <= 180 -> "144"; q <= 300 -> "240"; q <= 400 -> "360"; q <= 600 -> "480"; q <= 800 -> "720"; q <= 1200 -> "1080"; q <= 1800 -> "1440"; else -> "4k" }
        return QUALITIES.firstOrNull { it.key.equals(tag, true) }?.key
    }

    private fun qLabel(q: Int): String = QUALITIES.firstOrNull { it.key == qKey(q) }?.label ?: (if (q >= 2160) "4K" else "${q}p")

    // روابط المشاهدة والتحميل لكل جودة متاحة (نفس صيغة vidlink: v-ID / ID-Q.mp4 وصفحة w.html)
    fun linkSet(repo: String, it: PItem, direct: Boolean): LinkSet {
        val owner = repo.substringBefore('/')
        val name = repo.substringAfter('/')
        val base = "https://github.com/$repo/releases/download/v-${it.id}"
        val page = "https://${owner.lowercase(Locale.US)}.github.io/$name/w.html?v=${it.id}"
        // المشفّر دايمًا رابط مباشر (.flk): ما يتفتحش إلا من التطبيق
        val ext = if (it.enc) "flk" else "mp4"
        val dir = direct || it.enc
        if (it.legacy || it.qs.isEmpty()) {
            val u = "$base/${it.id}.$ext"
            return LinkSet(if (dir) u else page, emptyMap(), emptyMap(), "")
        }
        val play = LinkedHashMap<String, String>()
        val dl = LinkedHashMap<String, String>()
        for (q in it.qs) {
            val k = qKey(q) ?: continue
            dl[k] = "$base/${it.id}-$q.$ext"
            play[k] = if (dir) "$base/${it.id}-$q.$ext" else "$page&q=$q"
        }
        val best = it.qs.filter { q -> q <= 1080 }.maxOrNull() ?: it.qs.minOrNull() ?: 0
        val top = it.qs.maxOrNull() ?: 0
        val mainKey = qKey(best)
        val main = (if (mainKey != null) play[mainKey] else null) ?: play.values.firstOrNull().orEmpty()
        return LinkSet(main, play, dl, qLabel(top))
    }
}
