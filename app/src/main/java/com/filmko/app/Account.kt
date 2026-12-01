package com.filmko.app

import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** ألوان التصميم الجديد: رمادي داكن وبيج واحد */
object D {
    val Bg = Color(0xFF101217)
    val Card = Color(0xFF181B22)
    val Line = Color(0xFF262A33)
    val Beige = Color(0xFFE8D5A8)
    val Text = Color(0xFFF2F2F2)
    val Dim = Color(0xFF9AA0AA)
}

/** إعدادات خفيفة بتتحفظ على الجهاز */
object UserPrefs {
    private fun p() = Repo.appCtx.getSharedPreferences("userprefs", android.content.Context.MODE_PRIVATE)
    var dataSaver: Boolean
        get() = Perf.lowData(Repo.appCtx)
        set(v) { Perf.setLowData(Repo.appCtx, v) }
    /** auto, 1080, 720, 480, 360 */
    var quality: String
        get() = p().getString("play_quality", "auto") ?: "auto"
        set(v) { p().edit().putString("play_quality", v).apply() }
}

private fun rowIcon(k: String): androidx.compose.ui.graphics.vector.ImageVector = when (k) {
    "⬇" -> FIcons.Download
    "∿" -> androidx.compose.material.icons.Icons.Default.Star
    "▭" -> FIcons.Settings
    "✉" -> androidx.compose.material.icons.Icons.Default.Email
    "ⓘ" -> androidx.compose.material.icons.Icons.Default.Info
    "▦" -> androidx.compose.material.icons.Icons.Default.Menu
    else -> androidx.compose.material.icons.Icons.Default.List
}

@Composable
private fun Row3(title: String, sub: String, icon: String, onClick: (() -> Unit)? = null, trailing: (@Composable () -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(D.Line), contentAlignment = Alignment.Center) { androidx.compose.material3.Icon(rowIcon(icon), contentDescription = null, tint = D.Beige, modifier = Modifier.size(22.dp)) }
        Spacer(Modifier.size(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = D.Text, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            if (sub.isNotBlank()) Text(sub, color = D.Dim, fontSize = 12.sp)
        }
        if (trailing != null) trailing() else if (onClick != null) androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Default.KeyboardArrowLeft, contentDescription = null, tint = D.Dim, modifier = Modifier.size(22.dp))
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Text(title, color = D.Dim, fontSize = 13.sp, modifier = Modifier.padding(start = 6.dp, top = 14.dp, bottom = 6.dp))
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(D.Card)) { content() }
}

@Composable
fun AccountScreen(nav: Nav) {
    val ctx = LocalContext.current
    val admin by Repo.isAdmin.collectAsState()
    var name by remember { mutableStateOf(ctx.getSharedPreferences("profile", android.content.Context.MODE_PRIVATE).getString("name", "").orEmpty()) }
    var profile by remember { mutableStateOf(false) }
    var saver by remember { mutableStateOf(UserPrefs.dataSaver) }
    var qual by remember { mutableStateOf(UserPrefs.quality) }
    var qDlg by remember { mutableStateOf(false) }
    var about by remember { mutableStateOf(false) }
    var login by remember { mutableStateOf(false) }
    var taps by remember { mutableIntStateOf(0) }
    var last by remember { mutableLongStateOf(0L) }
    LaunchedEffect(taps, last) {
        if (taps == 5 || taps == 6) {
            val n = taps
            kotlinx.coroutines.delay(900)
            if (taps == n) { taps = 0; if (n == 5) login = true else Rescue.show.value = true }
        }
    }
    val photo = remember(profile) { ctx.getSharedPreferences("profile", android.content.Context.MODE_PRIVATE).getString("photo", "").orEmpty() }
    var showPhoto by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(D.Bg).padding(16.dp)) {
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
        Row(Modifier.padding(top = 18.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Default.ArrowBack, contentDescription = "رجوع", tint = D.Text, modifier = Modifier.size(28.dp).clickable { nav.pop() })
            Spacer(Modifier.size(12.dp))
            Text("حسابي", color = D.Text, fontWeight = FontWeight.Black, fontSize = 26.sp)
        }
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(D.Card).clickable { profile = true }.padding(18.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (photo.isNotBlank()) Box(Modifier.clickable { showPhoto = true }) { AvatarB64(photo, 64) } else Box(Modifier.size(64.dp).clip(CircleShape).background(Color(0xFF3A3326)), contentAlignment = Alignment.Center) {
                Text((name.ifBlank { "ضيف" }).take(1), color = D.Beige, fontWeight = FontWeight.Black, fontSize = 28.sp)
            }
            Spacer(Modifier.size(14.dp))
            Column {
                Text(name.ifBlank { "ضيف" }, color = D.Text, fontWeight = FontWeight.Bold, fontSize = 20.sp)
                Text("الجهاز: Android · الإصدار " + BuildConfig.VERSION_NAME, color = D.Dim, fontSize = 13.sp)
            }
        }
        if (showPhoto && photo.isNotBlank()) AvatarFullView(photo) { showPhoto = false }
        Section("المحتوى") {
            Row3("الأقسام", "تصفح الأفلام والمسلسلات حسب القسم", "▦", { nav.push(Screen.Sections) })
            Row3("التحميلات", "الأفلام اللي نزّلتها على الجهاز", "⬇", { nav.push(Screen.Downloads) })
        }
        Section("التشغيل والبيانات") {
            Row3("توفير البيانات", "صور أخف وجودة تلقائية أقل", "∿", null) {
                Switch(checked = saver, onCheckedChange = { saver = it; UserPrefs.dataSaver = it })
            }
            Row3("جودة التشغيل", when (qual) { "auto" -> "تلقائي حسب سرعة النت"; else -> qual + "p" }, "▭", { qDlg = true })
        }
        Section("المساعدة") {
            Row3("الدعم والمحادثة", "ابعت مشكلتك وهيترد عليك", "✉", { nav.push(Screen.Chat) })
            Row3("التحديثات", "نسخة " + BuildConfig.VERSION_NAME, "⬇", { Updater.check(ctx, Repo.appCfg.value, true); ctx.toast("بنتأكد من التحديثات") })
            Row3("عن سيما ناو", "", "ⓘ", { about = true })
        }
        if (admin) Section("للمدير فقط") { Row3("لوحة التحكم", "إضافة الأفلام والإعلانات والإحصائيات", "≡", { nav.push(Screen.Admin) }) }
        Spacer(Modifier.height(16.dp))
    }
    // منطقة مخفية تمامًا مثبتة أسفل الشاشة: بدون نص أو علامة. 5 ضغطات للإدارة و6 للطوارئ
    Box(Modifier.fillMaxWidth().height(48.dp).clickable(indication = null, interactionSource = remember { MutableInteractionSource() }) {
        val now = System.currentTimeMillis(); if (now - last > 2000) taps = 0; last = now; taps++
    })
    }
    if (profile) ProfileDialog(onDismiss = { profile = false; name = ctx.getSharedPreferences("profile", android.content.Context.MODE_PRIVATE).getString("name", "").orEmpty() }, onAdmin = {}, onRescue = {}, hidden = false)
    if (about) AlertDialog(onDismissRequest = { about = false }, confirmButton = { TextButton(onClick = { about = false }) { Text("تمام") } },
        title = { Text("سيما ناو") }, text = { Text("الإصدار " + BuildConfig.VERSION_NAME) })
    if (qDlg) AlertDialog(onDismissRequest = { qDlg = false }, confirmButton = {}, title = { Text("جودة التشغيل") }, text = {
        Column {
            listOf("auto" to "تلقائي حسب سرعة النت", "1080" to "1080p", "720" to "720p", "480" to "480p", "360" to "360p").forEach { (k, v) ->
                TextButton(onClick = { qual = k; UserPrefs.quality = k; qDlg = false }) { Text((if (qual == k) "● " else "○ ") + v) }
            }
        }
    })
    if (login) AdminLoginDialog(onDismiss = { login = false }, onDone = { login = false; nav.push(Screen.Admin) })
}

/** شريط التنقل السفلي */
@Composable
fun BottomNav(cur: Screen, nav: Nav) {
    val items = listOf(
        Triple("الرئيسية", "⌂", Screen.Home as Screen),
        Triple("الأقسام", "▦", Screen.Sections as Screen),
        Triple("التحميلات", "⬇", Screen.Downloads as Screen),
        Triple("حسابي", "☺", Screen.Account as Screen)
    )
    Row(Modifier.fillMaxWidth().background(D.Card).padding(vertical = 8.dp), horizontalArrangement = Arrangement.SpaceAround) {
        items.forEach { (t, ic, s) ->
            val on = cur == s
            Column(Modifier.clickable { if (!on) nav.replace(s) }.padding(horizontal = 12.dp, vertical = 2.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                val ctx = androidx.compose.ui.platform.LocalContext.current
                val ph = if (s == Screen.Account) androidx.compose.runtime.remember(cur) { ctx.getSharedPreferences("profile", android.content.Context.MODE_PRIVATE).getString("photo", "").orEmpty() } else ""
                if (ph.isNotBlank()) Box(Modifier.size(24.dp).then(Modifier).let { it }.then(androidx.compose.ui.Modifier).border(if (on) 2.dp else 0.dp, D.Beige, androidx.compose.foundation.shape.CircleShape).padding(if (on) 2.dp else 0.dp)) { AvatarB64(ph, 24) }
                else Text(ic, color = if (on) D.Beige else D.Dim, fontSize = 20.sp)
                Text(t, color = if (on) D.Beige else D.Dim, fontSize = 11.sp)
            }
        }
    }
}


/** شريط جانبي للتابلت والشاشات العريضة */
@Composable
fun NavRail(cur: Screen, nav: Nav) {
    val items = listOf(
        Triple("الرئيسية", "⌂", Screen.Home as Screen),
        Triple("الأقسام", "▦", Screen.Sections as Screen),
        Triple("التحميلات", "⬇", Screen.Downloads as Screen),
        Triple("حسابي", "☺", Screen.Account as Screen)
    )
    Column(Modifier.fillMaxHeight().width(84.dp).background(D.Card).padding(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterVertically), horizontalAlignment = Alignment.CenterHorizontally) {
        items.forEach { (t, ic, s) ->
            val on = cur == s
            Column(Modifier.clickable { if (!on) nav.replace(s) }.padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(ic, color = if (on) D.Beige else D.Dim, fontSize = 22.sp)
                Text(t, color = if (on) D.Beige else D.Dim, fontSize = 11.sp)
            }
        }
    }
}
