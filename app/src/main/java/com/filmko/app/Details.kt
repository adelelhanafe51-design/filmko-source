@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.filmko.app

import kotlinx.coroutines.launch
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.layout.widthIn
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import kotlinx.coroutines.tasks.await
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import coil.compose.AsyncImage
import coil.request.ImageRequest

@Composable
fun InfoChip(label: String, value: String) {
    if (value.isBlank()) return
    Column(
        Modifier.clip(RoundedCornerShape(10.dp)).background(C.Card2)
            .border(1.dp, C.Border, RoundedCornerShape(10.dp)).padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Text(label, fontSize = 10.sp, color = C.Muted)
        Text(value, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun DetailsScreen(id: String, nav: Nav) {
    val all by Repo.titles.collectAsState()
    val t = all.firstOrNull { it.id == id }
    if (t == null) {
        Column(Modifier.fillMaxSize()) {
            TopBar("", nav.pop)
            Loading()
        }
    } else DetailsBody(t, all, nav)
}

@Composable
fun DetailsBody(t: Title, all: List<Title>, nav: Nav) {
    val eps by remember(t.id) { Repo.episodes(t.id) }.collectAsState(initial = emptyList())
    var seasonSel by remember { mutableStateOf<Int?>(null) }
    var report by remember { mutableStateOf(false) }
    val seasons = remember(eps) { eps.map { it.season }.distinct().sorted() }
    val season = seasonSel ?: seasons.firstOrNull() ?: 1
    // بوستر الموسم المختار من TMDb — مش بوستر المسلسل متكرر لكل موسم
    val seasonPoster = remember(t.seasonPosters, season) { t.seasonPosters[season.toString()].orEmpty() }
    val coverPoster = seasonPoster.ifBlank { t.poster }
    val similar = remember(all, t.id) { all.filter { it.published && it.section == t.section && it.id != t.id }.byRelease().take(12) }
    val lastId = remember(t.id) { Repo.lastEp(t.id) }
    val now = System.currentTimeMillis()
    val ctx = LocalContext.current
    val si = rememberScreenInfo()

    LaunchedEffect(t.id) { Stats.view(t) }

    // الحلقات اللي مستندها من غير لينكات (429 أو لسه): بنجيب خريطة المرايا من /cat/k مرة واحدة (ملف واحد للعمل كله)
    var catEps by remember(t.id) { mutableStateOf<Map<String, Links>>(emptyMap()) }
    LaunchedEffect(t.id, eps) {
        if (eps.any { it.links.isEmpty() }) catEps = try { Cat.allLinks(t.id, eps.map { it.id }) } catch (_: Throwable) { emptyMap() }
    }

    // تحميل أول جزء من الفيديو مسبقًا ليبدأ التشغيل فورًا عند الضغط على تشغيل
    LaunchedEffect(t.id, eps, lastId) {
        val l = if (!t.isSeries) t.links
        else (eps.firstOrNull { it.id == lastId } ?: eps.firstOrNull())?.links
        val u = if (l == null) "" else l.main.ifBlank { l.play.values.firstOrNull().orEmpty() }
        if (u.isNotBlank()) Warmup.prefetch(ctx, u)
    }

    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        TopBar(t.name, nav.pop) {
            IconButton(onClick = { report = true }) {
                Icon(FIcons.Alert, contentDescription = "إبلاغ", tint = C.Muted, modifier = Modifier.size(24.dp))
            }
        }
        LazyColumn(
            modifier = Modifier.widthIn(max = si.maxContent).fillMaxWidth(),
            contentPadding = PaddingValues(if (si.tv) 28.dp else 14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                Box(Modifier.fillMaxWidth()) {
                Box(Modifier.matchParentSize().clip(RoundedCornerShape(18.dp))) {
                    AsyncImage(
                        model = ImageRequest.Builder(LocalContext.current).data(coverPoster.ifBlank { null }).size(24, 36).crossfade(false).build(),
                        contentDescription = null, contentScale = ContentScale.Crop, filterQuality = androidx.compose.ui.graphics.FilterQuality.Low,
                        modifier = Modifier.fillMaxSize().alpha(0.35f)
                    )
                    Box(Modifier.matchParentSize().background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color.Transparent, C.BG))))
                }
                Column(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 6.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val dctx = LocalContext.current
                    AsyncImage(
                        model = ImageRequest.Builder(dctx).data(coverPoster.ifBlank { null }).size(Perf.detailW(dctx), Perf.detailH(dctx)).crossfade(false).build(),
                        contentDescription = t.name, contentScale = ContentScale.Crop,
                        modifier = Modifier.width(if (si.wide) 170.dp else 118.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(12.dp)).background(C.Card)
                    )
                    Text(t.name, fontSize = 20.sp, fontWeight = FontWeight.Black, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    Text(listOf(t.year, t.quality, t.genre).filter { it.isNotBlank() }.joinToString(" · "), color = C.Muted, fontSize = 13.sp)
                    if (t.rating > 0) ImdbBadge(t.rating)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        val playLabel = if (!t.isSeries) "تشغيل" else if (lastId != null && eps.any { it.id == lastId }) "متابعة المشاهدة" else "تشغيل"
                        val playEp = if (!t.isSeries) null else if (lastId != null && eps.any { it.id == lastId }) lastId else eps.firstOrNull()?.id
                        if (!t.isSeries || playEp != null) BrandButton(playLabel, { run { Support.gate(ctx, t.id) { nav.push(Screen.Play(t.id, playEp)) } } }, Modifier.weight(1f), icon = FIcons.Play, h = 50.dp)
                    }
                }
                }
            }
            item {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    InfoChip("النوع", if (t.isSeries) "مسلسل" else "فيلم")
                    InfoChip("الجودة", t.quality)
                    InfoChip("سنة الإنتاج", t.year)
                    InfoChip("الدولة", t.country)
                    InfoChip("اللغة", t.language)
                    InfoChip("التصنيف", t.genre)
                    if (t.isSeries) InfoChip("المواسم", (if (t.seasons > 0) t.seasons else seasons.size).toString())
                }
            }
            if (t.story.isNotBlank()) item {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("القصة", fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    Text(t.story, color = Color(0xFFCCCCCC), lineHeight = 22.sp)
                }
            }
            if (t.cast.isNotEmpty()) item {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("الممثلون", fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        t.cast.forEachIndexed { i, n -> CastChip(n, t.castIds.getOrNull(i) ?: 0L) { nav.push(Screen.Actor(n, t.castIds.getOrNull(i) ?: 0L)) } }
                    }
                }
            }
            if (t.isSeries && seasons.isNotEmpty()) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("المواسم", fontSize = 17.sp, fontWeight = FontWeight.Bold)
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            seasons.forEach { s ->
                                QChip("الموسم $s", s == season) { seasonSel = s }
                            }
                        }
                    }
                }
                items(eps.filter { it.season == season }, key = { it.id }) { e ->
                    // حلقه من غير أي لينك تشغيل: تتعلم "لسه هتنزل" والضغط عليها ميفتحش اللاعب
                    val el = if (!e.links.isEmpty()) e.links else (catEps[e.id] ?: e.links)
                    val soon = el.isEmpty()
                    Row(
                        Modifier.fillMaxWidth().tvFocus(RoundedCornerShape(12.dp)).clip(RoundedCornerShape(12.dp)).background(C.Card)
                            .clickable { if (!soon) run { Support.gate(ctx, t.id) { nav.push(Screen.Play(t.id, e.id)) } } }.padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val ectx = LocalContext.current
                        AsyncImage(
                            model = ImageRequest.Builder(ectx).data(e.thumb.ifBlank { t.poster }.ifBlank { null }).size(Perf.thumbW(ectx), Perf.thumbH(ectx)).crossfade(false).build(),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.width(96.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).background(C.Card2)
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text("الحلقة ${e.number}", fontWeight = FontWeight.Bold)
                            if (e.name.isNotBlank()) Text(e.name, color = C.Muted, fontSize = 12.sp, maxLines = 1)
                            if (soon) {
                                Spacer(Modifier.height(4.dp))
                                SoonPill()
                            }
                        }
                        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (now - e.createdAt < 7L * 24 * 3600 * 1000) NewPill()
                            if (e.quality.isNotBlank()) Pill(e.quality, C.Border)
                        }
                    }
                }
            }
            if (similar.isNotEmpty()) item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("أعمال مشابهة", fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(similar, key = { it.id }) { s ->
                            Box(Modifier.width(120.dp)) { TitleCard(s) { nav.push(Screen.Details(s.id)) } }
                        }
                    }
                }
            }
        }
    }
    if (report) ReportDialog(t, null) { report = false }
}

private data class ActorInfo(val name: String, val photo: String, val bio: String, val birth: String, val place: String, val death: String)

@Composable
fun ActorScreen(name: String, id: Long, nav: Nav) {
    val si = rememberScreenInfo()
    val all by Repo.titles.collectAsState()
    val list = remember(all, name) { all.filter { it.published && it.cast.contains(name) }.byRelease() }
    // بروفايل الممثل من مستند actors/<id> (بيتكتب من السيرفر). تحميل مرة واحدة خارج خيط الواجهة، ومتخزن محليا من Firestore
    var info by remember(id) { mutableStateOf<ActorInfo?>(null) }
    LaunchedEffect(id) { if (id > 0) info = ActorRepo.info(id, name) }
    Column(Modifier.fillMaxSize()) {
        TopBar(info?.name ?: name, nav.pop)
        // الكارت بيتحط فوق العناصر بعد التحميل، فنرجّع الصفحة لأولها كل ما يظهر
        val gridState = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
        LaunchedEffect(info != null) { gridState.scrollToItem(0) }
        LazyVerticalGrid(
            state = gridState,
            columns = GridCells.Adaptive(si.cell), contentPadding = PaddingValues(si.pad),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            info?.let { a ->
                item(key = "profile", span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) { ActorCard(a) }
                if (list.isNotEmpty()) item(key = "worksTitle", span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
                    Text("الأعمال", fontSize = 17.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp))
                }
            }
            items(list, key = { it.id }) { t -> TitleCard(t) { nav.push(Screen.Details(t.id)) } }
        }
    }
}

@Composable
private fun ActorCard(a: ActorInfo) {
    val shape = RoundedCornerShape(18.dp)
    var more by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().clip(shape).background(C.Card).border(1.dp, C.Border, shape).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.Top) {
            if (a.photo.isNotBlank()) {
                val ph = RoundedCornerShape(14.dp)
                AsyncImage(
                    model = ImageRequest.Builder(LocalContext.current).data(a.photo).crossfade(true).size(420, 630).build(),
                    contentDescription = a.name, contentScale = ContentScale.Crop,
                    modifier = Modifier.width(112.dp).aspectRatio(2f / 3f).clip(ph).background(C.Card2).border(1.dp, C.Border, ph)
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(a.name, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                if (a.birth.isNotBlank()) Text("تاريخ الميلاد: " + a.birth, fontSize = 13.sp, color = C.Soft)
                if (a.place.isNotBlank()) Text("مكان الميلاد: " + a.place, fontSize = 13.sp, color = C.Soft)
                if (a.death.isNotBlank()) Text("تاريخ الوفاة: " + a.death, fontSize = 13.sp, color = C.Soft)
            }
        }
        if (a.bio.isNotBlank()) Text(
            a.bio, color = Color(0xFFCCCCCC), lineHeight = 22.sp, fontSize = 14.sp,
            maxLines = if (more) Int.MAX_VALUE else 5, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.clickable { more = !more }
        )
    }
}

@Composable
fun WebScreen(url: String, nav: Nav) {
    Column(Modifier.fillMaxSize()) {
        TopBar("متصفح Filmko", nav.pop)
        AndroidView(
            factory = { c ->
                WebView(c).apply {
                    settings.javaScriptEnabled = true
                    webViewClient = WebViewClient()
                    loadUrl(url)
                }
            },
            modifier = Modifier.weight(1f).fillMaxWidth()
        )
    }
}


private object ActorPhotos {
    suspend fun get(id: Long): String = ActorRepo.info(id, "")?.photo.orEmpty()
}

/** بروفايل الممثل: الأول من الكاش المحلي، بعدين HTTPS REST (بيشتغل حتى لو قناة Firestore العادية مقفولة)، وآخر حاجة SDK. */
private object ActorRepo {
    private val mem = java.util.concurrent.ConcurrentHashMap<Long, ActorInfo>()
    private fun key(id: Long) = "actor_$id"
    private fun prefetch(u: String) { if (u.isNotBlank()) try { val c = Repo.appCtx; coil.Coil.imageLoader(c).enqueue(ImageRequest.Builder(c).data(u).size(84, 84).build()) } catch (_: Throwable) {} }
    suspend fun info(id: Long, fallbackName: String): ActorInfo? {
        if (id <= 0) return null
        mem[id]?.let { return it }
        // كاش محلي (يظهر فورًا)
        val cached = try { Repo.prefs.getString(key(id), null)?.let { org.json.JSONObject(it) } } catch (_: Throwable) { null }
        val local = cached?.let { ActorInfo(it.optString("n", fallbackName), it.optString("p"), it.optString("b"), it.optString("d"), it.optString("l"), it.optString("x")) }
        if (local != null && local.photo.isNotBlank()) {   // فورًا من الكاش، والتحديث في الخلفية
            mem[id] = local
            kotlinx.coroutines.GlobalScope.launch { try { (rest(id, fallbackName) ?: sdk(id, fallbackName))?.let { f -> mem[id] = f; Repo.prefs.edit().putString(key(id), org.json.JSONObject().put("n", f.name).put("p", f.photo).put("b", f.bio).put("d", f.birth).put("l", f.place).put("x", f.death).toString()).apply() } } catch (_: Throwable) {} }
            prefetch(local.photo); return local
        }
        val fresh = try { rest(id, fallbackName) ?: sdk(id, fallbackName) } catch (_: Throwable) { null }
        val r = fresh ?: local
        if (fresh != null) {
            prefetch(fresh.photo)
            mem[id] = fresh
            try { Repo.prefs.edit().putString(key(id), org.json.JSONObject().put("n", fresh.name).put("p", fresh.photo).put("b", fresh.bio).put("d", fresh.birth).put("l", fresh.place).put("x", fresh.death).toString()).apply() } catch (_: Throwable) {}
        }
        return r
    }
    private suspend fun rest(id: Long, nm: String): ActorInfo? {
        val o = DbSwitch.app(Repo.appCtx).options
        val res = Http.call("GET", "https://firestore.googleapis.com/v1/projects/${o.projectId}/databases/(default)/documents/actors/$id?key=${o.apiKey}", emptyMap())
        if (res.code != 200) return null
        val f = org.json.JSONObject(res.body).optJSONObject("fields") ?: return null
        fun g(k: String) = f.optJSONObject(k)?.optString("stringValue").orEmpty()
        return ActorInfo(g("name").ifBlank { nm }, g("photo"), g("bio"), g("birth"), g("place"), g("death"))
    }
    private suspend fun sdk(id: Long, nm: String): ActorInfo? {
        val d = kotlinx.coroutines.withTimeoutOrNull(8000L) { Repo.db.collection("actors").document(id.toString()).get().await() } ?: return null
        if (!d.exists()) return null
        return ActorInfo(d.getString("name") ?: nm, d.getString("photo") ?: "", d.getString("bio") ?: "", d.getString("birth") ?: "", d.getString("place") ?: "", d.getString("death") ?: "")
    }
}

/** شريحة ممثل: صورة دائرية صغيرة (تتحمل كسول ومتخزنة) قبل الاسم، وبديلها الحرف الأول. */
@Composable
private fun CastChip(name: String, id: Long, onClick: () -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    val photo by androidx.compose.runtime.produceState("", id) { value = ActorPhotos.get(id) }
    Row(
        Modifier.clip(shape).background(C.Card2).border(1.dp, C.Border, shape)
            .clickable(onClick = onClick).padding(start = 4.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(28.dp).clip(androidx.compose.foundation.shape.CircleShape).background(C.Card), contentAlignment = Alignment.Center) {
            if (photo.isBlank()) { val a by androidx.compose.animation.core.rememberInfiniteTransition(label = "sh").animateFloat(0.25f, 0.6f, androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(700), androidx.compose.animation.core.RepeatMode.Reverse), label = "sha"); Box(Modifier.fillMaxSize().background(C.Border.copy(alpha = a))) }
            Text(name.trim().take(1), fontSize = 13.sp, color = C.Muted)
            if (photo.isNotBlank()) AsyncImage(
                model = ImageRequest.Builder(LocalContext.current).data(photo).size(84, 84).crossfade(true).build(),
                contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()
            )
        }
        Text(name, fontSize = 13.sp)
    }
}
