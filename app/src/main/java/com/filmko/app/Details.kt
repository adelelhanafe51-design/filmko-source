@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.filmko.app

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
    val similar = remember(all, t.id) { all.filter { it.published && it.section == t.section && it.id != t.id }.byRelease().take(12) }
    val lastId = remember(t.id) { Repo.lastEp(t.id) }
    val now = System.currentTimeMillis()
    val ctx = LocalContext.current
    val si = rememberScreenInfo()

    LaunchedEffect(t.id) { Stats.view(t) }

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
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    val dctx = LocalContext.current
                    AsyncImage(
                        model = ImageRequest.Builder(dctx).data(t.poster.ifBlank { null }).size(Perf.detailW(dctx), Perf.detailH(dctx)).crossfade(false).build(),
                        contentDescription = t.name, contentScale = ContentScale.Crop,
                        modifier = Modifier.width(if (si.wide) 200.dp else 130.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(14.dp)).background(C.Card)
                    )
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(t.name, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                        if (t.rating > 0) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                ImdbBadge(t.rating)
                            }
                            BrandBar((t.rating / 10.0).toFloat(), Modifier.fillMaxWidth())
                        }
                        if (!t.isSeries) {
                            BrandButton("تشغيل", { TapAds.gate { nav.push(Screen.Play(t.id, null)) } }, icon = FIcons.Play, h = 46.dp)
                        } else if (lastId != null && eps.any { it.id == lastId }) {
                            // كمّل من آخر حلقة وصل لها
                            BrandButton("متابعة المشاهدة", { TapAds.gate { nav.push(Screen.Play(t.id, lastId)) } }, icon = FIcons.Play, h = 46.dp)
                        } else if (eps.isNotEmpty()) {
                            // أول مرة: تشغيل أول حلقة من أول موسم مباشرة من فوق (eps مرتبة بالموسم ثم الحلقة)
                            BrandButton("تشغيل", { TapAds.gate { nav.push(Screen.Play(t.id, eps.first().id)) } }, icon = FIcons.Play, h = 46.dp)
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
                        t.cast.forEach { n -> TagChip(n) { nav.push(Screen.Actor(n)) } }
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
                    Row(
                        Modifier.fillMaxWidth().tvFocus(RoundedCornerShape(12.dp)).clip(RoundedCornerShape(12.dp)).background(C.Card)
                            .clickable { TapAds.gate { nav.push(Screen.Play(t.id, e.id)) } }.padding(8.dp),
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

@Composable
fun ActorScreen(name: String, nav: Nav) {
    val si = rememberScreenInfo()
    val all by Repo.titles.collectAsState()
    val list = remember(all, name) { all.filter { it.published && it.cast.contains(name) }.byRelease() }
    Column(Modifier.fillMaxSize()) {
        TopBar(name, nav.pop)
        LazyVerticalGrid(
            columns = GridCells.Adaptive(si.cell), contentPadding = PaddingValues(si.pad),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(list, key = { it.id }) { t -> TitleCard(t) { nav.push(Screen.Details(t.id)) } }
        }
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
