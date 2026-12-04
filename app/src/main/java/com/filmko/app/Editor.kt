@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.filmko.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

// ---------- أدوات الشبكة لجلب البيانات من TMDB ----------
suspend fun httpGet(u: String): String = withContext(Dispatchers.IO) {
    val c = URL(u).openConnection() as HttpURLConnection
    c.connectTimeout = 10_000
    c.readTimeout = 15_000
    try {
        c.inputStream.bufferedReader().readText()
    } finally {
        c.disconnect()
    }
}

private fun JSONArray?.names(key: String = "name", max: Int = 50): List<String> {
    if (this == null) return emptyList()
    val out = mutableListOf<String>()
    for (i in 0 until minOf(length(), max)) out.add(optJSONObject(i)?.optString(key).orEmpty())
    return out.filter { it.isNotBlank() }
}

private const val IMG = "https://image.tmdb.org/t/p/w500"

private val LINK_KEYS: List<Pair<String, String>> = QUALITIES.flatMap {
    listOf("play${it.key}" to "رابط تشغيل ${it.label}", "dl${it.key}" to "رابط تحميل ${it.label}")
}

private fun pushNotice(titleId: String, name: String, poster: String) {
    Repo.db.collection("announce").document("latest").set(
        hashMapOf<String, Any>("id" to System.currentTimeMillis().toString(), "titleId" to titleId, "name" to name,
            "poster" to poster, "body" to "وصلت إضافة جديدة إلى Filmko")
    )
    Repo.db.collection("notifications").add(
        hashMapOf<String, Any>(
            "titleId" to titleId, "name" to name, "poster" to poster,
            "body" to "وصلت إضافة جديدة إلى Filmko", "createdAt" to System.currentTimeMillis()
        )
    )
}

// ======================= محرر الفيلم / المسلسل =======================
@Composable
fun EditorScreen(id: String?, nav: Nav) {
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val all by Repo.titles.collectAsState()
    val existing = remember(id) { all.firstOrNull { it.id == id } }

    var type by remember { mutableStateOf(existing?.type ?: "movie") }
    var origin by remember { mutableStateOf(existing?.section?.substringBefore("_")?.ifBlank { "ar" } ?: "ar") }
    val f = remember {
        mutableStateMapOf<String, String>().apply {
            existing?.let { e ->
                put("name", e.name); put("poster", e.poster); put("main", e.links.main)
                QUALITIES.forEach { q ->
                    put("play${q.key}", e.links.play[q.key].orEmpty()); put("dl${q.key}", e.links.dl[q.key].orEmpty())
                }
                put("year", e.year)
                put("rating", if (e.rating > 0) e.rating.toString() else "")
                put("story", e.story); put("cast", e.cast.joinToString("، "))
                put("country", e.country); put("language", e.language); put("genre", e.genre)
                put("quality", e.quality); put("seasons", if (e.seasons > 0) e.seasons.toString() else "")
            }
        }
    }
    val linkInit = remember { f.toMap() }
    var results by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var savedId by remember { mutableStateOf(id) }

    fun g(k: String) = f[k].orEmpty()

    suspend fun save(publish: Boolean): String? {
        if (g("name").isBlank()) { ctx.toast("اكتب اسم العمل أولًا"); return null }
        // تقييم تلقائي: لو الخانة فاضية يجيبه من TMDB بأول نتيجة بحث بالاسم
        if ((g("rating").toDoubleOrNull() ?: 0.0) <= 0.0) {
            try {
                val key = Tmdb.serverKey()
                if (key.isNotBlank()) {
                    val kind = if (type == "series") "tv" else "movie"
                    val txt = httpGet(
                        "https://api.themoviedb.org/3/search/$kind?api_key=$key&language=ar&query=" +
                            URLEncoder.encode(g("name").trim(), "UTF-8")
                    )
                    val v = JSONObject(txt).optJSONArray("results")?.optJSONObject(0)?.optDouble("vote_average", 0.0) ?: 0.0
                    if (v > 0.0) f["rating"] = String.format(Locale.US, "%.1f", v)
                }
            } catch (e: Exception) {
            }
        }
        val docId = savedId ?: Repo.db.collection("titles").document().id
        val ex = all.firstOrNull { it.id == docId } ?: existing
        val wasPub = ex?.published == true
        // شارة الجودة: بتتحدد من أعلى جودة منشورة فعلاً للعمل (مش من TMDb) —
        // ولو لسه مفيش جودات منشورة بتفضل زي ما هي وبتتحدّث لوحدها بعد النشر.
        if (g("quality").isBlank()) {
            val have = (ex?.links?.play?.keys ?: emptySet<String>()) + (ex?.links?.dl?.keys ?: emptySet<String>())
            val label = when {
                have.any { it == "4k" || it == "2160" } -> "4K"
                have.any { it == "1440" } -> "1440p QHD"
                have.any { it == "1080" } -> "1080p Full HD"
                have.any { it == "720" } -> "720p HD"
                have.any { it == "480" } -> "480p SD"
                else -> ex?.quality.orEmpty()
            }
            if (label.isNotBlank()) f["quality"] = label
        }
        val data = hashMapOf<String, Any>(
            "type" to type, "section" to "${origin}_$type",
            "name" to g("name").trim(), "poster" to g("poster").trim(), "main" to g("main").trim(),
            "year" to g("year").trim(), "rd" to (if (g("rd").take(4) == g("year").trim()) g("rd").take(10) else ""), "rating" to (g("rating").toDoubleOrNull() ?: 0.0),
            "story" to g("story").trim(),
            "cast" to g("cast").split(',', '،').map { it.trim() }.filter { it.isNotEmpty() },
            "country" to g("country").trim(), "language" to g("language").trim(), "genre" to g("genre").trim(),
            "quality" to g("quality").trim(), "seasons" to (g("seasons").toIntOrNull() ?: 0),
            "published" to publish,
            "qrOff" to (ex?.qrOff == true), "dlOff" to (ex?.dlOff == true),
            "createdAt" to (if (publish && !wasPub) System.currentTimeMillis() else ex?.createdAt ?: System.currentTimeMillis())
        )
        // روابط ما اتغيّرتش في الشاشة دي ما نكتبش فوقها: النشر التلقائي ممكن يكون كتب روابط أحدث وإنت فاتح التعديل
        val live = Repo.db.collection("titles").document(docId).get().await().data ?: emptyMap()
        val keys = listOf("main") + LINK_KEYS.map { it.first }
        keys.forEach { k ->
            val now = g(k).trim()
            val unchanged = now == linkInit[k].orEmpty().trim()
            val cur = (live[k] as? String).orEmpty()
            data[k] = if (unchanged && cur.isNotBlank()) cur else now
        }
        // المسلسل: الروابط على مستوى الحلقات، فنحافظ على أي روابط قديمة بدل ما نمسحها
        Repo.db.collection("titles").document(docId).set(data).await()
        savedId = docId
        if (publish && !wasPub) pushNotice(docId, g("name").trim(), g("poster").trim())
        return docId
    }

    fun search() {
        scope.launch {
            busy = true
            try {
                val key = Tmdb.serverKey()
                if (key.isBlank()) { ctx.toast("أضف مفتاح TMDB من تبويب الإعدادات"); return@launch }
                if (g("name").isBlank()) { ctx.toast("اكتب اسم العمل للبحث"); return@launch }
                val kind = if (type == "series") "tv" else "movie"
                val txt = httpGet(
                    "https://api.themoviedb.org/3/search/$kind?api_key=$key&language=ar&query=" +
                        URLEncoder.encode(g("name").trim(), "UTF-8")
                )
                val arr = JSONObject(txt).optJSONArray("results") ?: JSONArray()
                val enById = HashMap<Int, JSONObject>()
                try {
                    val et = httpGet(
                        "https://api.themoviedb.org/3/search/$kind?api_key=$key&language=en-US&query=" +
                            URLEncoder.encode(g("name").trim(), "UTF-8")
                    )
                    val ea = JSONObject(et).optJSONArray("results") ?: JSONArray()
                    for (i in 0 until ea.length()) ea.getJSONObject(i).let { enById[it.optInt("id")] = it }
                } catch (e: Exception) { }
                results = (0 until minOf(arr.length(), 6)).map {
                    val o = arr.getJSONObject(it)
                    if (o.optString("original_language") != "ar") enById[o.optInt("id")] ?: o else o
                }
                if (results.isEmpty()) ctx.toast("لا توجد نتائج")
            } catch (e: Exception) {
                ctx.toast("تعذر جلب البيانات")
            } finally { busy = false }
        }
    }

    fun pick(o: JSONObject) {
        results = emptyList()
        scope.launch {
            busy = true
            try {
                val key = Tmdb.serverKey()
                val tv = type == "series"
                val kind = if (tv) "tv" else "movie"
                                val d = JSONObject(
                    httpGet("https://api.themoviedb.org/3/$kind/${o.getInt("id")}?api_key=$key&language=ar&append_to_response=credits")
                )
                // الاسم المعروض: الأصلي دايمًا — ولو عربي متسوّق بالإنجليزي (المعرب ترجمة) يعرض الإنجليزي
                val oT = d.optString(if (tv) "original_name" else "original_title")
                val lT = d.optString(if (tv) "name" else "title")
                var nm = oT.ifBlank { lT }
                var pp = d.optString("poster_path")
                if (d.optString("original_language") == "ar" && oT.isNotBlank() && lT.isNotBlank() && oT != lT) {
                    try {
                        val en = JSONObject(httpGet("https://api.themoviedb.org/3/$kind/${o.getInt("id")}?api_key=$key&language=en-US"))
                        en.optString(if (tv) "name" else "title").takeIf { it.isNotBlank() }?.let { nm = it }
                    } catch (e: Exception) { }
                }
                if (d.optString("original_language") != "ar") {
                    try {
                        val en = JSONObject(httpGet("https://api.themoviedb.org/3/$kind/${o.getInt("id")}?api_key=$key&language=en-US"))
                        en.optString("poster_path").takeIf { it.isNotBlank() && it != "null" }?.let { pp = it }
                    } catch (e: Exception) { }
                }
                f["name"] = nm.ifBlank { g("name") }
                pp.takeIf { it.isNotBlank() && it != "null" }?.let { f["poster"] = IMG + it }
                f["story"] = d.optString("overview")
                f["rating"] = String.format(Locale.US, "%.1f", d.optDouble("vote_average", 0.0))
                f["year"] = d.optString(if (tv) "first_air_date" else "release_date").take(4)
                f["rd"] = d.optString(if (tv) "first_air_date" else "release_date").take(10)
                f["genre"] = d.optJSONArray("genres").names().joinToString("، ")
                f["country"] = d.optJSONArray("production_countries").names().firstOrNull() ?: ""
                f["language"] = d.optString("original_language")
                f["cast"] = d.optJSONObject("credits")?.optJSONArray("cast").names(max = 8).joinToString("، ")
                if (tv) f["seasons"] = d.optInt("number_of_seasons", 0).toString()
                ctx.toast("تم جلب البيانات — راجعها قبل النشر")
            } catch (e: Exception) {
                ctx.toast("تعذر جلب التفاصيل")
            } finally { busy = false }
        }
    }

    Column(Modifier.fillMaxSize()) {
        TopBar(if (id == null) "إضافة جديد" else "تعديل", nav.pop)
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = type == "movie", onClick = { type = "movie" }, label = { Text("فيلم") })
                FilterChip(selected = type == "series", onClick = { type = "series" }, label = { Text("مسلسل") })
                Spacer(Modifier.weight(1f))
                FilterChip(selected = origin == "ar", onClick = { origin = "ar" }, label = { Text("عربي") })
                FilterChip(selected = origin == "fo", onClick = { origin = "fo" }, label = { Text("أجنبي") })
            }
            Field("الاسم", g("name"), { f["name"] = it })
            OutlinedButton(onClick = { search() }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                Text(if (busy) "جارٍ الجلب..." else "جلب البيانات تلقائيًا بالاسم")
            }
            Field("رابط البوستر", g("poster"), { f["poster"] = it }, keyboard = KeyboardType.Uri, ltr = true)
            if (type == "series") {
                // روابط المسلسل بتتحفظ على كل حلقة (مش على المسلسل نفسه): المهام بتكتبها تلقائيًا في الحلقات
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(C.Card2).padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text("روابط المسلسل موجودة داخل كل حلقة", fontWeight = FontWeight.SemiBold)
                    Text("المهام بتكتب روابط التشغيل والتحميل لكل حلقة لوحدها، شوفها أو عدّلها من الحلقات.", color = C.Muted, fontSize = 12.sp)
                    if (savedId != null) OutlinedButton(onClick = { nav.push(Screen.EpMgr(savedId!!)) }, modifier = Modifier.fillMaxWidth()) { Text("فتح الحلقات") }
                }
            } else {
                Field("رابط الفيديو الأساسي", g("main"), { f["main"] = it }, keyboard = KeyboardType.Uri)
                LINK_KEYS.forEach { (k, label) -> Field(label, g(k), { f[k] = it }, keyboard = KeyboardType.Uri) }
            }
            Field("سنة الإنتاج", g("year"), { f["year"] = it.filter(Char::isDigit).take(4) }, keyboard = KeyboardType.Number)
            Field("التقييم (من 10)", g("rating"), { f["rating"] = it }, keyboard = KeyboardType.Decimal)
            Field("القصة", g("story"), { f["story"] = it }, lines = 4)
            Field("الممثلون (افصل بينهم بفاصلة)", g("cast"), { f["cast"] = it }, lines = 2)
            Field("الدولة", g("country"), { f["country"] = it })
            Field("اللغة", g("language"), { f["language"] = it })
            Field("التصنيف", g("genre"), { f["genre"] = it })
            Field("شارة الجودة (FHD / HD ...)", g("quality"), { f["quality"] = it })
            if (type == "series") Field("عدد المواسم", g("seasons"), { f["seasons"] = it.filter(Char::isDigit) }, keyboard = KeyboardType.Number)
            Spacer(Modifier.height(4.dp))
        }
        Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                scope.launch {
                    try { if (save(false) != null) ctx.toast("تم الحفظ كمسودة") } catch (e: Exception) { ctx.toast("تعذر الحفظ") }
                }
            }, modifier = Modifier.weight(1f)) { Text("حفظ") }
            OutlinedButton(onClick = {
                scope.launch {
                    try {
                        val keep = (all.firstOrNull { it.id == savedId } ?: existing)?.published == true
                        val sid = save(keep)
                        if (sid != null) nav.push(Screen.Details(sid))
                    } catch (e: Exception) { ctx.toast("تعذرت المعاينة") }
                }
            }, modifier = Modifier.weight(1f)) { Text("معاينة") }
            Button(
                onClick = {
                    scope.launch {
                        try {
                            if (save(true) != null) { ctx.toast("تم النشر"); nav.pop() }
                        } catch (e: Exception) { ctx.toast("تعذر النشر") }
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = C.Green, contentColor = Color.Black),
                modifier = Modifier.weight(1f)
            ) { Text("نشر", fontWeight = FontWeight.Bold) }
        }
    }

    if (results.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { results = emptyList() },
            title = { Text("اختر النتيجة الصحيحة") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    results.forEach { o ->
                        val n = o.optString("title").ifBlank { o.optString("name") }
                        val y = o.optString("release_date").ifBlank { o.optString("first_air_date") }.take(4)
                        TextButton(onClick = { pick(o) }, modifier = Modifier.fillMaxWidth()) { Text("$n  ($y)") }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { results = emptyList() }) { Text("إلغاء") } }
        )
    }
}

// ======================= إدارة الحلقات =======================
@Composable
fun EpisodesScreen(id: String, nav: Nav) {
    val all by Repo.titles.collectAsState()
    val t = all.firstOrNull { it.id == id }
    val eps by remember(id) { Repo.episodes(id) }.collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    var editing by remember { mutableStateOf<Episode?>(null) }
    var adding by remember { mutableStateOf(false) }
    var del by remember { mutableStateOf<Episode?>(null) }

    if (t == null) { Loading(); return }

    Column(Modifier.fillMaxSize()) {
        TopBar("حلقات: ${t.name}", nav.pop)
        Button(
            onClick = { adding = true },
            colors = ButtonDefaults.buttonColors(containerColor = C.Green, contentColor = Color.Black),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)
        ) { Text("+ إضافة حلقة", fontWeight = FontWeight.Bold) }
        LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(eps, key = { it.id }) { e ->
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(C.Card).padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("الموسم ${e.season} • الحلقة ${e.number}", fontWeight = FontWeight.SemiBold)
                        if (e.name.isNotBlank()) Text(e.name, color = C.Muted, fontSize = 12.sp, maxLines = 1)
                    }
                    TextButton(onClick = { editing = e }) { Text("تعديل") }
                    TextButton(onClick = { del = e }) { Text("حذف", color = C.Red) }
                }
            }
        }
    }

    if (adding || editing != null) {
        EpisodeDialog(t, editing, eps) { adding = false; editing = null }
    }
    del?.let { d ->
        AlertDialog(
            onDismissRequest = { del = null },
            title = { Text("حذف الحلقة ${d.number}؟") },
            confirmButton = {
                TextButton(onClick = {
                    del = null
                    scope.launch {
                        try {
                            Repo.db.collection("titles").document(t.id).collection("episodes").document(d.id).delete().await()
                        } catch (e: Exception) { ctx.toast("تعذر الحذف") }
                    }
                }) { Text("حذف", color = C.Red) }
            },
            dismissButton = { TextButton(onClick = { del = null }) { Text("إلغاء") } }
        )
    }
}

@Composable
fun EpisodeDialog(t: Title, ep: Episode?, eps: List<Episode>, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val lastSeason = eps.maxOfOrNull { it.season } ?: 1
    val lastNum = eps.filter { it.season == lastSeason }.maxOfOrNull { it.number } ?: 0
    val f = remember {
        mutableStateMapOf<String, String>().apply {
            put("season", (ep?.season ?: lastSeason).toString())
            put("number", (ep?.number ?: (lastNum + 1)).toString())
            put("name", ep?.name.orEmpty()); put("thumb", ep?.thumb.orEmpty())
            put("quality", ep?.quality.orEmpty()); put("main", ep?.links?.main.orEmpty())
            QUALITIES.forEach { q ->
                put("play${q.key}", ep?.links?.play?.get(q.key).orEmpty())
                put("dl${q.key}", ep?.links?.dl?.get(q.key).orEmpty())
            }
        }
    }
    var send by remember { mutableStateOf(ep == null) }
    fun g(k: String) = f[k].orEmpty()

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxWidth().padding(12.dp), shape = RoundedCornerShape(18.dp), color = C.Card) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (ep == null) "حلقة جديدة" else "تعديل الحلقة", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Field("رقم الموسم", g("season"), { f["season"] = it.filter(Char::isDigit) }, Modifier.weight(1f), keyboard = KeyboardType.Number)
                    Field("رقم الحلقة", g("number"), { f["number"] = it.filter(Char::isDigit) }, Modifier.weight(1f), keyboard = KeyboardType.Number)
                }
                Field("اسم الحلقة", g("name"), { f["name"] = it })
                Field("صورة مصغرة (رابط)", g("thumb"), { f["thumb"] = it }, keyboard = KeyboardType.Uri)
                Field("شارة الجودة", g("quality"), { f["quality"] = it })
                Field("رابط تشغيل الحلقة", g("main"), { f["main"] = it }, keyboard = KeyboardType.Uri)
                LINK_KEYS.forEach { (k, label) -> Field(label, g(k), { f[k] = it }, keyboard = KeyboardType.Uri) }
                if (ep == null) Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = send, onCheckedChange = { send = it })
                    Text("إرسال إشعار للمستخدمين")
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            val s = g("season").toIntOrNull() ?: 0
                            val n = g("number").toIntOrNull() ?: 0
                            if (s <= 0 || n <= 0) { ctx.toast("رقم الموسم والحلقة مطلوبان"); return@Button }
                            scope.launch {
                                try {
                                    val col = Repo.db.collection("titles").document(t.id).collection("episodes")
                                    val eid = ep?.id ?: col.document().id
                                    val data = hashMapOf<String, Any>(
                                        "season" to s, "number" to n, "name" to g("name").trim(),
                                        "thumb" to g("thumb").trim(), "quality" to g("quality").trim(),
                                        "main" to g("main").trim(),
                                        "createdAt" to (ep?.createdAt ?: System.currentTimeMillis())
                                    )
                                    LINK_KEYS.forEach { (k, _) -> data[k] = g(k).trim() }
                                    col.document(eid).set(data).await()
                                    Repo.db.collection("titles").document(t.id).update("seasons", maxOf(s, t.seasons)).await()
                                    if (ep == null && send) {
                                        pushNotice(t.id, "${t.name} - الموسم $s الحلقة $n", g("thumb").ifBlank { t.poster })
                                    }
                                    ctx.toast("تم الحفظ")
                                    onClose()
                                } catch (e: Exception) { ctx.toast("تعذر الحفظ") }
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = C.Green, contentColor = Color.Black),
                        modifier = Modifier.weight(1f)
                    ) { Text(if (ep == null) "نشر الحلقة" else "حفظ", fontWeight = FontWeight.Bold) }
                    OutlinedButton(onClick = onClose, modifier = Modifier.weight(1f)) { Text("إلغاء") }
                }
            }
        }
    }
}
