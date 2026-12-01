@file:OptIn(ExperimentalMaterial3Api::class)

package com.filmko.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.delay
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest

@Composable
fun HomeScreen(nav: Nav, startSel: Int = -1) {
    val ctx = LocalContext.current
    val si = rememberScreenInfo()
    val all by Repo.titles.collectAsState()
    val loaded by Repo.loaded.collectAsState()
    val cfg by Repo.appCfg.collectAsState()
    // -1 = الرئيسية (الأقسام الأربعة)، 0..3 = عرض قسم واحد كامل
    var sel by rememberSaveable { mutableStateOf(startSel) }
    var q by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(q) { if (q.trim().length >= 2) { kotlinx.coroutines.delay(1500); DevLog.bump("searches"); DevLog.event("search", q.trim().take(30)) } }
    var login by remember { mutableStateOf(false) }
    var profile by remember { mutableStateOf(false) }
    var taps by remember { mutableIntStateOf(0) }
    var lastTap by remember { mutableLongStateOf(0L) }
    // 5 ضغطات بالظبط (من غير سادسة خلال لحظة) = دخول الإدارة القديم زي ما هو
    LaunchedEffect(taps, lastTap) {
        if (taps == 5) {
            delay(900)
            if (taps == 5) {
                taps = 0
                login = true
            }
        } else if (taps == 6) {
            delay(900)
            if (taps == 6) { taps = 0; Rescue.show.value = true }
        }
    }
    var privacy by remember { mutableStateOf(false) }


    val hidden = remember(cfg) { Ctl.hiddenSections() }
    val pub = remember(all, hidden) { all.filter { it.published && it.section !in hidden } }
    LaunchedEffect(hidden) {
        if (sel >= 0 && SECTIONS[sel].first in hidden) sel = -1
    }
    val kw = q.trim()
    // الترتيب مرة واحدة فقط لما البيانات تتغير: الأحدث إنتاجًا أولًا
    val sorted = remember(pub) { pub.byRelease() }
    val o = remember(cfg) { HomeOpts(cfg) }
    var lowData by remember { mutableStateOf(Perf.lowData(ctx)) }
    val lite = remember(cfg, loaded, lowData) { Perf.lite(ctx, o.perf) }
    val offline by Repo.fromCache.collectAsState()
    val slides = remember(sorted, o, hidden) { o.slides(sorted, hidden) }
    val list = remember(sorted, sel, kw) {
        if (kw.isNotEmpty()) sorted.filter { t -> t.name.contains(kw, true) || t.cast.any { it.contains(kw, true) } }
        else if (sel >= 0) sorted.filter { it.section == SECTIONS[sel].first }
        else emptyList()
    }
    val rows = remember(sorted, hidden, o) {
        SECTIONS.mapIndexedNotNull { i, s ->
            if (s.first in hidden) null
            else sorted.filter { it.section == s.first }.take(o.rowCount).takeIf { it.isNotEmpty() }?.let { Triple(i, s.second, it) }
        }
    }
    val showRows = kw.isEmpty() && sel < 0
    // زر الرجوع: من قسم كامل أو من البحث يرجّع للرئيسية بدل ما يقفل الشاشة
    BackHandler(enabled = sel >= 0 || kw.isNotEmpty()) { if (kw.isNotEmpty()) q = "" else sel = -1 }
    // الرجوع للرئيسية ينهي جلسة الإدارة — بس مش على جهاز مخصص (وضع الجهاز شغال)
    androidx.compose.runtime.LaunchedEffect(Unit) {
        if (Repo.isAdmin.value && !DeviceMode.isOn()) Repo.adminLogout()
    }
    val tg = (cfg["telegramUrl"] as? String).orEmpty()
    val tgOn = cfg["telegramEnabled"] == true && tg.isNotBlank()

    Box(Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(si.cell),
            contentPadding = PaddingValues(si.pad),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("سيما", fontSize = 28.sp, fontWeight = FontWeight.Black)
                        Spacer(Modifier.width(6.dp))
                        Text("ناو", fontSize = 28.sp, fontWeight = FontWeight.Black, color = C.Green)
                        Spacer(Modifier.weight(1f))
                        val pctx = LocalContext.current
                        val pph = remember { pctx.getSharedPreferences("profile", android.content.Context.MODE_PRIVATE) }
                        val pphoto = pph.getString("photo", "").orEmpty()
                        val pname = pph.getString("name", "").orEmpty()
                        Box(Modifier.size(36.dp).clip(androidx.compose.foundation.shape.CircleShape).clickable { nav.push(Screen.Account) }, contentAlignment = Alignment.Center) {
                            if (pphoto.isNotBlank()) AvatarB64(pphoto, 36)
                            else if (pname.isNotBlank()) Box(Modifier.fillMaxSize().background(Color(0xFF3A3326)), contentAlignment = Alignment.Center) { Text(pname.take(1), color = C.Green, fontWeight = FontWeight.Black, fontSize = 16.sp) }
                            else Icon(Icons.Default.Person, contentDescription = "حسابي", tint = Color(0xAAFFFFFF), modifier = Modifier.size(26.dp))
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    if (o.search) OutlinedTextField(
                        value = q, onValueChange = { q = it },
                        placeholder = { Text("ابحث عن فيلم أو مسلسل أو ممثل...") },
                        leadingIcon = { Icon(Icons.Default.Search, null) },
                        trailingIcon = {
                            if (q.isNotEmpty()) Icon(Icons.Default.Close, null, Modifier.clickable { q = "" })
                        },
                        singleLine = true, shape = RoundedCornerShape(28.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(10.dp))
                    if (o.chips) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        QChip("الرئيسية", sel < 0 && kw.isEmpty()) { sel = -1; q = "" }
                        SECTIONS.forEachIndexed { i, s ->
                            if (s.first !in hidden) QChip(s.second, sel == i && kw.isEmpty()) { sel = i; q = "" }
                        }
                    }
                }
            }
            if (loaded && (if (showRows) (if (o.rows) rows.isEmpty() else slides.isEmpty()) else list.isEmpty())) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Text("لا يوجد محتوى هنا بعد", color = C.Muted, modifier = Modifier.padding(24.dp))
                }
            }
            // أثناء التحميل: هياكل رمادية بدل الشاشة الفاضية
            if (!loaded && all.isEmpty()) {
                if (o.slider) item(span = { GridItemSpan(maxLineSpan) }) { HeroSkeleton() }
                items(6) { SkeletonCard() }
            }
            if (showRows && o.slider && slides.isNotEmpty()) {
                item(key = "hero", span = { GridItemSpan(maxLineSpan) }, contentType = "hero") { HeroSlider(slides, o, lite, nav) }
            }
            if (showRows && !o.rows) {
            } else if (showRows) {
                // الأقسام الأربعة: صف أفقي لكل قسم (LazyRow: بيرسم اللي على الشاشة بس)
                rows.forEach { (i, label, rowList) ->
                    item(key = "sec_$i", span = { GridItemSpan(maxLineSpan) }, contentType = "section") {
                        Column {
                            Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.width(4.dp).height(18.dp).clip(RoundedCornerShape(2.dp)).background(C.BrandBrush))
                                Spacer(Modifier.width(8.dp))
                                Text(label, fontSize = 17.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                                Text(
                                    "عرض الكل", fontSize = 12.sp, color = C.Muted,
                                    modifier = Modifier.tvFocus(RoundedCornerShape(8.dp)).clip(RoundedCornerShape(8.dp))
                                        .clickable { sel = i }.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                items(rowList, key = { it.id }, contentType = { "card" }) { t ->
                                    Box(Modifier.width(if (si.tv) 160.dp else if (si.wide) 140.dp else 118.dp)) {
                                        TitleCard(t) { nav.push(Screen.Details(t.id)) }
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                items(list, key = { it.id }, contentType = { "card" }) { t -> TitleCard(t) { nav.push(Screen.Details(t.id)) } }
            }
            if (all.size >= Repo.limit && kw.isEmpty() && (sel >= 0 || showRows)) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    TextButton(onClick = { Repo.loadMore() }, modifier = Modifier.fillMaxWidth()) { Text("عرض المزيد") }
                }
            }
            if (o.privacy) item(span = { GridItemSpan(maxLineSpan) }) {
                TextButton(onClick = { privacy = true }, modifier = Modifier.fillMaxWidth()) {
                    Text("الخصوصية وإحصاءات الاستخدام", fontSize = 14.sp, color = C.Muted)
                }
            }
        }
        if (tgOn) {
            Box(
                Modifier.align(Alignment.BottomStart).padding(16.dp).size(46.dp)
                    .clip(CircleShape).background(Color(0x99141414))
                    .border(1.dp, C.GreenDeep.copy(alpha = 0.6f), CircleShape)
                    .clickable { ctx.openUrl(tg) },
                contentAlignment = Alignment.Center
            ) { Icon(FIcons.Telegram, "تيليجرام", tint = C.Green, modifier = Modifier.size(24.dp)) }
        }
    }
    if (privacy) PrivacyDialog { privacy = false }
    if (profile) ProfileDialog(onDismiss = { profile = false }, onAdmin = { login = true }, onRescue = { Rescue.show.value = true })
    if (login) AdminLoginDialog(onDismiss = { login = false }, onDone = { login = false; nav.push(Screen.Admin) })
}

@Composable
fun TitleCard(t: Title, onClick: () -> Unit) {
    val ctx = LocalContext.current
    val isNew = remember(t.createdAt) { System.currentTimeMillis() - t.createdAt < 7L * 24 * 3600 * 1000 }
    Column(Modifier.tvFocus(RoundedCornerShape(14.dp)).clickable(onClick = onClick)) {
        Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(14.dp)).background(C.Card)) {
            AsyncImage(
                model = ImageRequest.Builder(ctx).data(t.poster.ifBlank { null }).size(Perf.posterW(ctx), Perf.posterH(ctx)).crossfade(false).build(),
                contentDescription = t.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()
            )
            // شارات صغيرة وخفيفة في الأركان بحيث لا تغطي وجوه البوستر
            if (isNew) Pill("NEW", bg = Color(0x99000000), fg = C.Soft, modifier = Modifier.align(Alignment.TopStart).padding(5.dp))
            if (t.rating > 0) Pill(String.format(java.util.Locale.US, "%.1f", t.rating.toDouble()), bg = Color(0x99000000), fg = C.Soft, modifier = Modifier.align(Alignment.TopEnd).padding(5.dp))
            if (t.quality.isNotBlank()) Pill(t.quality.substringBefore(' '), bg = Color(0x99000000), fg = C.Soft, modifier = Modifier.align(Alignment.BottomStart).padding(5.dp))
            Pill(if (t.isSeries) "مسلسل" else "فيلم", bg = Color(0x99000000), fg = C.Soft, modifier = Modifier.align(Alignment.BottomEnd).padding(5.dp))
        }
        Text(t.name, maxLines = 1, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp, start = 2.dp, end = 2.dp))
    }
}

// هيكل رمادي أثناء تحميل المحتوى (بيظهر بس لحد ما البيانات توصل)
@Composable
fun SkeletonCard() {
    Column {
        Box(
            Modifier.fillMaxWidth().aspectRatio(2f / 3f)
                .clip(RoundedCornerShape(14.dp)).background(C.Card)
        )
        Box(
            Modifier.padding(top = 6.dp, start = 2.dp).fillMaxWidth(0.6f)
                .height(12.dp).clip(RoundedCornerShape(6.dp)).background(C.Card)
        )
    }
}


@Composable
fun SectionsScreen(nav: Nav) {
    var pick by rememberSaveable { mutableStateOf(-1) }
    if (pick >= 0) {
        BackHandler { pick = -1 }
        HomeScreen(nav, pick)
        return
    }
    val all by Repo.titles.collectAsState()
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("الأقسام", fontSize = 24.sp, fontWeight = FontWeight.Black)
        SECTIONS.forEachIndexed { i, s ->
            val n = all.count { it.published && it.section == s.first }
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(C.Card).clickable { pick = i }.padding(18.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(s.second, fontSize = 17.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Text("$n", color = C.Muted, fontSize = 14.sp)
            }
        }
    }
}
