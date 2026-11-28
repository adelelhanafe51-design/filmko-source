@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.filmko.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import coil.compose.AsyncImage
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ======================= تسجيل الدخول =======================
@Composable
fun AdminLoginDialog(onDismiss: () -> Unit, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    val p = Repo.prefs
    var pin by remember { mutableStateOf("") }
    var np by remember { mutableStateOf("") }
    var np2 by remember { mutableStateOf("") }
    var err by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var stage by remember { mutableIntStateOf(0) }
    var emergency by remember { mutableStateOf(false) }
    if (emergency) EmergencyDialog { emergency = false }

    AlertDialog(
        onDismissRequest = { if (stage == 0 && !busy) onDismiss() },
        title = { Text(if (stage == 0) "دخول الإدارة" else "اختر رقمًا سريًا جديدًا") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (stage == 0) {
                    Field("الرقم السري", pin, { pin = it.filter(Char::isDigit).take(6) }, keyboard = KeyboardType.NumberPassword, secret = true)
                } else {
                    Text("لأسباب أمنية يجب تغيير الرقم الافتراضي إلى رقم من 6 أرقام.", fontSize = 13.sp, color = C.Muted)
                    Field("الرقم الجديد (6 أرقام)", np, { np = it.filter(Char::isDigit).take(6) }, keyboard = KeyboardType.NumberPassword, secret = true)
                    Field("تأكيد الرقم", np2, { np2 = it.filter(Char::isDigit).take(6) }, keyboard = KeyboardType.NumberPassword, secret = true)
                }
                if (err.isNotEmpty()) Text(err, color = C.Red, fontSize = 13.sp)
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                scope.launch {
                    err = ""
                    busy = true
                    if (stage == 0) {
                        val lock = p.getLong("lockUntil", 0L)
                        val now = System.currentTimeMillis()
                        if (now < lock) {
                            err = "محاولات كثيرة. حاول بعد ${(lock - now) / 60000 + 1} دقيقة."
                        } else {
                            try {
                                Repo.adminLogin(pin)
                                p.edit().putInt("fails", 0).apply()
                                if (Repo.mustChange()) stage = 1 else onDone()
                            } catch (e: FirebaseNetworkException) {
                                err = "لا يوجد اتصال بالإنترنت."
                            } catch (e: Exception) {
                                val f = p.getInt("fails", 0) + 1
                                if (f >= 5) {
                                    p.edit().putLong("lockUntil", now + 5 * 60_000L).putInt("fails", 0).apply()
                                    err = "تم قفل الدخول 5 دقائق."
                                } else {
                                    p.edit().putInt("fails", f).apply()
                                    err = "الرقم غير صحيح."
                                }
                            }
                        }
                    } else {
                        if (np.length != 6) err = "يجب أن يكون الرقم 6 أرقام."
                        else if (np != np2) err = "الرقمان غير متطابقين."
                        else if (np == "246800" || np == "123456" || np == "000000") err = "اختر رقمًا أصعب."
                        else try {
                            Repo.changePin(np)
                            onDone()
                        } catch (e: Exception) {
                            err = "تعذر تغيير الرقم. حاول مرة أخرى."
                        }
                    }
                    busy = false
                }
            }) { Text(if (stage == 0) "دخول" else "حفظ ودخول") }
        },
        dismissButton = {
            if (stage == 0) Row {
                TextButton(onClick = { emergency = true }) { Text("طوارئ") }
                TextButton(onClick = onDismiss) { Text("إلغاء") }
            }
            else TextButton(onClick = { Repo.adminLogout(); onDismiss() }) { Text("خروج") }
        }
    )
}

// ======================= الشاشة الرئيسية للإدارة =======================
@Composable
fun AdminScreen(nav: Nav) {
    val isAdmin by Repo.isAdmin.collectAsState()
    var sel by remember { mutableIntStateOf(-1) }   // -1 = صفحة الإعداد الرئيسية
    var sub by remember { mutableIntStateOf(0) }
    LaunchedEffect(isAdmin) { if (!isAdmin) nav.pop() else AutoPilot.start() }

    // أزرار الصفحة الرئيسية للأدمن (بدل زر "متقدم")
    val chips = listOf(
        "المحتوى" to listOf("المحتوى"),
        "الصفحة الرئيسية" to listOf("الصفحة الرئيسية"),
        "البلاغات والدعم والأجهزة" to listOf("سجل الأجهزة", "البلاغات", "الدعم"),
        "QR" to listOf("QR"),
        "الإعلانات" to listOf("إعلان المشغل"),
        "المهام" to listOf("المهام"),
        "النسخ الاحتياطي والاستعادة" to listOf("النسخ الاحتياطي")
    )

    Column(Modifier.fillMaxSize()) {
        TopBar("لوحة الإدارة", nav.pop) {
            TextButton(onClick = { Repo.adminLogout() }) { Text("خروج") }
        }
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            chips.forEachIndexed { i, g ->
                FilterChip(selected = sel == i, onClick = { if (sel == i) sel = -1 else { sel = i; sub = 0 } }, label = { Text(g.first) })
            }
        }
        if (sel >= 0 && chips[sel].second.size > 1) {
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                chips[sel].second.forEachIndexed { i, n ->
                    FilterChip(selected = sub == i, onClick = { sub = i }, label = { Text(n) })
                }
            }
        }
        when (sel * 10 + sub) {
            0 -> ContentTab(nav)
            10 -> HomeCtlTab()
            20 -> UsersTab { id -> ChatAdmin.target.value = id; sel = 2; sub = 2 }
            21 -> ReportsTab(nav)
            22 -> ChatAdminTab()
            30 -> QrTab(nav)
            40 -> AdsTab()
            50 -> TasksTab()
            60 -> BackupTab()
            else -> UnifiedTab()
        }
    }
}

suspend fun deleteTitle(id: String) {
    val ref = Repo.db.collection("titles").document(id)
    for (d in ref.collection("episodes").get().await().documents) d.reference.delete().await()
    ref.delete().await()
}

fun sectionLabel(s: String) = SECTIONS.firstOrNull { it.first == s }?.second ?: s

@Composable
fun ContentTab(nav: Nav) {
    val all by Repo.titles.collectAsState()
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    var q by remember { mutableStateOf("") }
    var del by remember { mutableStateOf<Title?>(null) }
    var qrFor by remember { mutableStateOf<Title?>(null) }
    val list = remember(all, q) { all.filter { q.isBlank() || it.name.contains(q, true) } }

    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            onClick = { nav.push(Screen.Editor(null)) }, modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = C.Green, contentColor = Color.Black)
        ) { Text("＋ إضافة فيلم / مسلسل", fontWeight = FontWeight.Bold) }
        Field("بحث في المحتوى", q, { q = it })
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(list, key = { it.id }) { t ->
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(C.Card).padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AsyncImage(
                        model = t.poster.ifBlank { null }, contentDescription = null,
                        contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                        modifier = Modifier.size(40.dp, 60.dp).clip(RoundedCornerShape(6.dp)).background(C.Card2)
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(t.name, maxLines = 1, fontWeight = FontWeight.SemiBold)
                        Text(
                            sectionLabel(t.section) + " • " + if (t.published) "منشور" else "مسودة",
                            color = if (t.published) C.Muted else C.Red, fontSize = 12.sp
                        )
                    }
                    if (t.isSeries) TextButton(onClick = { nav.push(Screen.EpMgr(t.id)) }) { Text("الحلقات") }
                    TextButton(onClick = { qrFor = t }) { Text("QR", fontWeight = FontWeight.Bold) }
                    IconButton(onClick = { nav.push(Screen.Editor(t.id)) }) { Icon(Icons.Default.Edit, "تعديل") }
                    IconButton(onClick = { del = t }) { Icon(Icons.Default.Delete, "حذف", tint = C.Red) }
                }
            }
        }
    }
    qrFor?.let { QrDialog(it) { qrFor = null } }
    del?.let { d ->
        AlertDialog(
            onDismissRequest = { del = null },
            title = { Text("حذف \"${d.name}\"؟") },
            text = { Text("سيتم حذف العمل وكل حلقاته نهائيًا.") },
            confirmButton = {
                TextButton(onClick = {
                    del = null
                    scope.launch {
                        try { deleteTitle(d.id); ctx.toast("تم الحذف") } catch (e: Exception) { ctx.toast("تعذر الحذف") }
                    }
                }) { Text("حذف", color = C.Red) }
            },
            dismissButton = { TextButton(onClick = { del = null }) { Text("إلغاء") } }
        )
    }
}

// ======================= البلاغات =======================
@Composable
fun ReportsTab(nav: Nav) {
    val rows by remember { Repo.rows("reports", "createdAt", 200) }.collectAsState(initial = emptyList())
    var filter by remember { mutableStateOf("all") }
    val shown = remember(rows, filter) { if (filter == "all") rows else rows.filter { it.second["status"] == filter } }

    Column(Modifier.fillMaxSize()) {
        FlowRow(
            Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            FilterChip(selected = filter == "all", onClick = { filter = "all" }, label = { Text("الكل (${rows.size})") })
            STATUSES.forEach { (k, n) ->
                FilterChip(selected = filter == k, onClick = { filter = k }, label = { Text("$n (${rows.count { it.second["status"] == k }})") })
            }
        }
        LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (shown.isEmpty()) item { Text("لا توجد بلاغات", color = C.Muted) }
            items(shown, key = { it.first }) { r -> ReportCard(r.first, r.second, nav) }
        }
    }
}

@Composable
fun ReportCard(id: String, m: Map<String, Any?>, nav: Nav) {
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    fun s(k: String) = (m[k] as? String).orEmpty()
    var reply by remember(id) { mutableStateOf(s("adminReply")) }
    val status = s("status")
    val tid = s("titleId")
    val col = Repo.db.collection("reports").document(id)

    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(C.Card)
            .border(1.dp, C.Border, RoundedCornerShape(14.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Pill(STATUSES.firstOrNull { it.first == status }?.second ?: status, if (status == "new") C.Red else C.Border)
            Spacer(Modifier.weight(1f))
            Text(fmtDate((m["createdAt"] as? Number)?.toLong() ?: 0L), color = C.Muted, fontSize = 11.sp)
        }
        Text(s("reason"), fontWeight = FontWeight.Bold)
        if (s("note").isNotBlank()) Text(s("note"), color = Color(0xFFCCCCCC), fontSize = 13.sp)
        Text(
            "العمل: ${s("titleName")} (${if (s("type") == "series") "مسلسل" else "فيلم"}) • ${sectionLabel(s("section"))}" +
                if (s("episodeLabel").isNotBlank()) " • ${s("episodeLabel")}" else "",
            fontSize = 12.sp, color = C.Muted
        )
        Text("المعرّف: $tid", fontSize = 11.sp, color = C.Muted)
        if (s("link").isNotBlank()) Text("الرابط: ${s("link")}", fontSize = 11.sp, color = C.Muted, maxLines = 2)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            STATUSES.forEach { (k, n) ->
                FilterChip(selected = status == k, onClick = {
                    scope.launch { try { col.update("status", k).await() } catch (e: Exception) { ctx.toast("تعذر التحديث") } }
                }, label = { Text(n) })
            }
        }
        Field("الرد / الإجراء المتخذ", reply, { reply = it }, lines = 2)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                scope.launch {
                    try {
                        col.update(mapOf("adminReply" to reply, "status" to if (status == "new") "review" else status)).await()
                        ctx.toast("تم حفظ الرد")
                    } catch (e: Exception) { ctx.toast("تعذر الحفظ") }
                }
            }) { Text("حفظ الرد") }
            if (tid.isNotBlank()) OutlinedButton(onClick = { nav.push(Screen.Details(tid)) }) { Text("فتح المحتوى") }
            TextButton(onClick = {
                scope.launch { try { col.delete().await() } catch (e: Exception) { ctx.toast("تعذر الحذف") } }
            }) { Text("حذف", color = C.Red) }
        }
    }
}

// ======================= المستخدمون =======================
@Composable
fun UsersTab(onMsg: (String) -> Unit = {}) {
    val rows by remember { Repo.rows("users", "lastSeen", 200) }.collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    var histFor by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        histFor?.let { UserHistoryDialog(it) { histFor = null } }
        Text("الأجهزة المسجلة: ${rows.size} • المحظورون: ${rows.count { it.second["banned"] == true }}", color = C.Muted)
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(rows, key = { it.first }) { (id, m) ->
                val banned = m["banned"] == true
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(C.Card).padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text((m["device"] as? String).orEmpty().ifBlank { "جهاز غير معروف" }, fontWeight = FontWeight.SemiBold)
                        val seen = (m["lastSeen"] as? Number)?.toLong() ?: 0L
                        val days = if (seen > 0) (System.currentTimeMillis() - seen) / 86_400_000L else -1L
                        val st = when { days < 0 -> "—"; days < 2 -> "🟢 نشط"; days < 14 -> "🟡 غائب $days يوم"; else -> "🔴 غالبًا حُذف ($days يوم)" }
                        Text("آخر ظهور: " + fmtDate(seen) + " • " + st, fontSize = 12.sp, color = C.Muted)
                        Text("ID: ${id.take(8)}", fontSize = 11.sp, color = C.Muted)
                    }
                    TextButton(onClick = { histFor = id }) { Text("السجل") }
                    TextButton(onClick = { onMsg(id) }) { Text("رسالة") }
                    TextButton(onClick = {
                        scope.launch {
                            try {
                                Repo.db.collection("users").document(id).update("banned", !banned).await()
                            } catch (e: Exception) { ctx.toast("تعذر التنفيذ") }
                        }
                    }) { Text(if (banned) "إلغاء الحظر" else "حظر", color = if (banned) C.Green else C.Red) }
                }
            }
        }
    }
}

// ======================= الإعدادات =======================
private fun dateStr(ms: Long?): String =
    if (ms == null || ms <= 0) "" else SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(ms))

private fun parseDate(s: String, endOfDay: Boolean): Long {
    if (s.isBlank()) return 0L
    return try {
        val t = SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(s.trim())?.time ?: 0L
        if (endOfDay && t > 0) t + 24 * 3600_000L - 1 else t
    } catch (e: Exception) { 0L }
}

@Composable
fun AdsTab() {
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val pad by Repo.playerAd.collectAsState()
    var paEn by remember(pad) { mutableStateOf(pad["enabled"] == true) }
    var paLabel by remember(pad) { mutableStateOf((pad["label"] as? String).orEmpty()) }
    var paUrl by remember(pad) { mutableStateOf((pad["url"] as? String).orEmpty()) }
    var paPre by remember(pad) { mutableStateOf(pad["preroll"] == true) }
    var paEvery by remember(pad) { mutableStateOf(((pad["everyMinutes"] as? Number)?.toInt() ?: 0).toString()) }
    var paSecs by remember(pad) { mutableStateOf(((pad["seconds"] as? Number)?.toInt() ?: 10).toString()) }
    var paSkip by remember(pad) { mutableStateOf(((pad["skipAfter"] as? Number)?.toInt() ?: 5).toString()) }
    var paMax by remember(pad) { mutableStateOf(((pad["maxPerDay"] as? Number)?.toInt() ?: 10).toString()) }
    val tap by TapAds.cfg.collectAsState()
    var tEn by remember(tap) { mutableStateOf(tap["enabled"] == true) }
    var tLabel by remember(tap) { mutableStateOf((tap["label"] as? String).orEmpty()) }
    val tKey by TapAds.key.collectAsState()
    var tUrls by remember(tap, tKey) { mutableStateOf(TapAds.rawUrls()) }
    var tTaps by remember(tap) { mutableStateOf(((tap["everyTaps"] as? Number)?.toInt() ?: 20).toString()) }
    var tCool by remember(tap) { mutableStateOf(((tap["cooldownSecs"] as? Number)?.toInt() ?: (((tap["cooldownMin"] as? Number)?.toInt() ?: 1) * 60)).toString()) }
    var tAuto by remember(tap) { mutableStateOf(tap["mode"] == "auto") }
    var tBack by remember(tap) { mutableStateOf(tap["returnToApp"] != false) }
    var tClose by remember(tap) { mutableStateOf(((tap["closeSecs"] as? Number)?.toInt() ?: 5).toString()) }
    var tGate by remember(tap) { mutableStateOf(tap["gate"] == true) }
    var tGateCool by remember(tap) { mutableStateOf(((tap["gateCoolSecs"] as? Number)?.toInt() ?: 60).toString()) }
    var tPlayer by remember(tap) { mutableStateOf(tap["inPlayer"] == true) }
    var tDay by remember(tap) { mutableStateOf(((tap["maxPerDay"] as? Number)?.toInt() ?: 6).toString()) }
    var tSes by remember(tap) { mutableStateOf(((tap["maxPerSession"] as? Number)?.toInt() ?: 3).toString()) }
    var tSecs by remember(tap) { mutableStateOf(((tap["showSecs"] as? Number)?.toInt() ?: 8).toString()) }
    var tStart by remember(tap) { mutableStateOf(dateStr((tap["startAt"] as? Number)?.toLong())) }
    var tEnd by remember(tap) { mutableStateOf(dateStr((tap["endAt"] as? Number)?.toLong())) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("الإعلانات", fontWeight = FontWeight.Bold, fontSize = 19.sp)
        Text("الإعلانات بتظهر داخل المشغّل بس، ومفيش إعلانات في الصفحة الرئيسية. الفيديو بيقف أثناء الإعلان ويكمل بعد العدّاد أو التخطي.", color = C.Muted, fontSize = 12.sp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("تفعيل إعلان المشغل", Modifier.weight(1f))
            Switch(checked = paEn, onCheckedChange = { paEn = it })
        }
        Field("نص التنبيه للمستخدم (مثال: إعلان — سيبدأ الفيديو بعد قليل)", paLabel, { paLabel = it })
        Field("رابط الإعلان", paUrl, { paUrl = it }, keyboard = KeyboardType.Uri)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("يظهر قبل بدء الفيديو", Modifier.weight(1f))
            Switch(checked = paPre, onCheckedChange = { paPre = it })
        }
        Field("يظهر أثناء المشاهدة كل (دقائق) — 0 لإيقافه", paEvery, { paEvery = it.filter(Char::isDigit) }, keyboard = KeyboardType.Number)
        Field("مدة الإعلان (ثوانٍ)", paSecs, { paSecs = it.filter(Char::isDigit) }, keyboard = KeyboardType.Number)
        Field("يمكن التخطي بعد (ثوانٍ)", paSkip, { paSkip = it.filter(Char::isDigit) }, keyboard = KeyboardType.Number)
        Field("أقصى عدد مرات يوميًا لكل مستخدم", paMax, { paMax = it.filter(Char::isDigit) }, keyboard = KeyboardType.Number)
        BrandButton("حفظ الإعلانات", {
            scope.launch {
                try {
                    Repo.db.collection("config").document("playerAd").set(
                        mapOf(
                            "enabled" to paEn, "label" to paLabel.trim(), "url" to paUrl.trim(),
                            "preroll" to paPre, "everyMinutes" to (paEvery.toIntOrNull() ?: 0),
                            "seconds" to (paSecs.toIntOrNull() ?: 10), "skipAfter" to (paSkip.toIntOrNull() ?: 5),
                            "maxPerDay" to (paMax.toIntOrNull() ?: 10)
                        )
                    ).await()
                    ctx.toast("تم حفظ الإعلانات")
                } catch (e: Exception) { ctx.toast("تعذر الحفظ") }
            }
        }, Modifier.fillMaxWidth())
        HorizontalDivider(color = C.Border)
        Text("نظام الإعلانات Direct Link (بالضغطات)", fontWeight = FontWeight.Bold, fontSize = 17.sp)
        Text("الوضع التلقائي: أي ضغطة في التطبيق تفتح رابط الإعلان في المتصفح في لوحة من تحت التطبيق جوه متصفح التطبيق نفسه (مفيش خروج لأي تطبيق تاني) وتتقفل تلقائي بعد الثواني اللي تحددها، بفاصل ثواني تحدده. الوضع العادي: شريط إعلان ظاهر بزر فتح وإغلاق. الاتنين ما بيشتغلوش داخل المشغّل ولا لوحة الإدارة، وما فيهمش WebView فمفيش تأثير على الأداء. ملاحظة: غلق صفحة الإعلان القديمة مش متاح من التطبيق لأنها في المتصفح.", color = C.Muted, fontSize = 12.sp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("فتح تلقائي مع أي ضغطة (Direct Link)", Modifier.weight(1f))
            Switch(checked = tAuto, onCheckedChange = { tAuto = it })
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("إغلاق نافذة الإعلان تلقائيًا", Modifier.weight(1f))
            Switch(checked = tBack, onCheckedChange = { tBack = it })
        }
        Field("إغلاق النافذة تلقائيًا بعد (ثوانٍ، 2 إلى 30)", tClose, { tClose = it.filter(Char::isDigit) }, keyboard = KeyboardType.Number)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("تفعيل إعلان اللمس", Modifier.weight(1f))
            Switch(checked = tEn, onCheckedChange = { tEn = it })
        }
        Field("نص الإعلان", tLabel, { tLabel = it })
        Field("روابط الإعلانات (رابط في كل سطر — بالتناوب)", tUrls, { tUrls = it }, lines = 4, keyboard = KeyboardType.Uri)
        Field("الوضع العادي فقط: يظهر بعد كم ضغطة (أقل قيمة 5)", tTaps, { tTaps = it.filter(Char::isDigit) }, keyboard = KeyboardType.Number)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("يعمل داخل المشغّل (أثناء مشاهدة الفيديو) كمان", Modifier.weight(1f))
            Switch(checked = tPlayer, onCheckedChange = { tPlayer = it })
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("بوابة إعلان قبل التشغيل والتحميل (شاشة ظاهرة يقفلها المستخدم بنفسه)", Modifier.weight(1f))
            Switch(checked = tGate, onCheckedChange = { tGate = it })
        }
        Field("الفاصل بين بوابتين (ثوانٍ — 0 = كل مرة)", tGateCool, { tGateCool = it.filter(Char::isDigit) }, keyboard = KeyboardType.Number)
        BrandButton("ضبط سريع: إعلان مع كل ضغطة", {
            tAuto = true; tEn = true; tCool = "0"; tDay = "0"; tSes = "0"
            ctx.toast("تم الضبط. اضغط حفظ إعلان اللمس")
        }, Modifier.fillMaxWidth())
        Field("الفاصل بين إعلان وإعلان (ثوانٍ — 0 = مع كل ضغطة)", tCool, { tCool = it.filter(Char::isDigit) }, keyboard = KeyboardType.Number)
        Field("أقصى عدد يوميًا لكل مستخدم (0 = بلا حد)", tDay, { tDay = it.filter(Char::isDigit) }, keyboard = KeyboardType.Number)
        Field("أقصى عدد في الجلسة الواحدة (0 = بلا حد)", tSes, { tSes = it.filter(Char::isDigit) }, keyboard = KeyboardType.Number)
        Field("مدة بقاء الشريط (ثوانٍ، 4 إلى 30)", tSecs, { tSecs = it.filter(Char::isDigit) }, keyboard = KeyboardType.Number)
        Field("يبدأ من (yyyy-MM-dd) — اختياري", tStart, { tStart = it })
        Field("ينتهي في (yyyy-MM-dd) — اختياري", tEnd, { tEnd = it })
        Text(TapAds.statsText(), color = C.Muted, fontSize = 12.sp)
        BrandButton("حفظ إعلان اللمس", {
            scope.launch {
                try {
                    // مفتاح التشفير: موجود في vkeys/tapad أو بيتولّد أول مرة
                    val kk = TapAds.key.value ?: TapAds.newKey().also {
                        Repo.db.collection("vkeys").document("tapad")
                            .set(mapOf("k" to android.util.Base64.encodeToString(it, android.util.Base64.NO_WRAP))).await()
                        TapAds.key.value = it
                    }
                    val urlsEnc = TapAds.encrypt(tUrls.trim(), kk)
                    Repo.db.collection("config").document("tapAd").set(
                        mapOf(
                            "enabled" to tEn, "label" to tLabel.trim(), "urls" to "", "urlsEnc" to urlsEnc,
                            "everyTaps" to (tTaps.toIntOrNull() ?: 20).coerceAtLeast(5),
                            "cooldownSecs" to (tCool.toIntOrNull() ?: 60).coerceAtLeast(0),
                            "inPlayer" to tPlayer, "gate" to tGate, "gateCoolSecs" to (tGateCool.toIntOrNull() ?: 60).coerceAtLeast(0),
                            "mode" to (if (tAuto) "auto" else "bar"), "returnToApp" to tBack, "closeSecs" to (tClose.toIntOrNull() ?: 5).coerceIn(2, 30),
                            "maxPerDay" to (tDay.toIntOrNull() ?: 6),
                            "maxPerSession" to (tSes.toIntOrNull() ?: 3),
                            "showSecs" to (tSecs.toIntOrNull() ?: 8).coerceIn(4, 30),
                            "startAt" to parseDate(tStart, false), "endAt" to parseDate(tEnd, true)
                        )
                    ).await()
                    ctx.toast("تم حفظ إعلان اللمس")
                } catch (e: Exception) { ctx.toast("تعذر الحفظ") }
            }
        }, Modifier.fillMaxWidth())
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
fun SettingsTab() {
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val ads by Repo.ads.collectAsState()
    val cfg by Repo.appCfg.collectAsState()

    var en by remember(ads) { mutableStateOf(ads["enabled"] == true) }
    var url by remember(ads) { mutableStateOf((ads["url"] as? String).orEmpty()) }
    var adName by remember(ads) { mutableStateOf((ads["title"] as? String).orEmpty()) }
    var start by remember(ads) { mutableStateOf(dateStr((ads["startAt"] as? Number)?.toLong())) }
    var end by remember(ads) { mutableStateOf(dateStr((ads["endAt"] as? Number)?.toLong())) }
    var max by remember(ads) { mutableStateOf(((ads["maxPerDay"] as? Number)?.toInt() ?: 3).toString()) }
    var every by remember(ads) { mutableStateOf(((ads["everyMinutes"] as? Number)?.toInt() ?: 30).toString()) }

    val pad by Repo.playerAd.collectAsState()
    var paEn by remember(pad) { mutableStateOf(pad["enabled"] == true) }
    var paLabel by remember(pad) { mutableStateOf((pad["label"] as? String).orEmpty()) }
    var paUrl by remember(pad) { mutableStateOf((pad["url"] as? String).orEmpty()) }
    var paPre by remember(pad) { mutableStateOf(pad["preroll"] == true) }
    var paEvery by remember(pad) { mutableStateOf(((pad["everyMinutes"] as? Number)?.toInt() ?: 0).toString()) }
    var paSecs by remember(pad) { mutableStateOf(((pad["seconds"] as? Number)?.toInt() ?: 10).toString()) }
    var paSkip by remember(pad) { mutableStateOf(((pad["skipAfter"] as? Number)?.toInt() ?: 5).toString()) }
    var paMax by remember(pad) { mutableStateOf(((pad["maxPerDay"] as? Number)?.toInt() ?: 10).toString()) }

    val pop by Repo.popupAd.collectAsState()
    var popEn by remember(pop) { mutableStateOf(pop["enabled"] == true) }
    var popLabel by remember(pop) { mutableStateOf((pop["label"] as? String).orEmpty()) }
    var popUrl by remember(pop) { mutableStateOf((pop["url"] as? String).orEmpty()) }
    var popEvery by remember(pop) { mutableStateOf(((pop["everySeconds"] as? Number)?.toInt() ?: 60).toString()) }
    var popClose by remember(pop) { mutableStateOf(((pop["closeAfter"] as? Number)?.toInt() ?: 5).toString()) }
    var popMax by remember(pop) { mutableStateOf(((pop["maxPerSession"] as? Number)?.toInt() ?: 5).toString()) }

    var tgOn by remember(cfg) { mutableStateOf(cfg["telegramEnabled"] == true) }
    var tgUrl by remember(cfg) { mutableStateOf((cfg["telegramUrl"] as? String).orEmpty()) }
    var tmdb by remember { mutableStateOf("") }
    var np by remember { mutableStateOf("") }
    var np2 by remember { mutableStateOf("") }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("الإعلانات (Direct Link)", fontWeight = FontWeight.Bold, fontSize = 17.sp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("تفعيل الإعلان", Modifier.weight(1f))
            Switch(checked = en, onCheckedChange = { en = it })
        }
        Field("اسم الإعلان (يظهر للمستخدم)", adName, { adName = it })
        Field("رابط الإعلان / الحملة", url, { url = it }, keyboard = KeyboardType.Uri)
        Field("يبدأ من (yyyy-MM-dd) — اختياري", start, { start = it })
        Field("ينتهي في (yyyy-MM-dd) — اختياري", end, { end = it })
        Field("أقصى عدد مرات يوميًا", max, { max = it.filter(Char::isDigit) }, keyboard = KeyboardType.Number)
        Field("أقل فاصل بين إعلانين (بالدقائق)", every, { every = it.filter(Char::isDigit) }, keyboard = KeyboardType.Number)
        Button(onClick = {
            scope.launch {
                try {
                    Repo.db.collection("config").document("ads").set(
                        mapOf(
                            "enabled" to en, "url" to url.trim(), "title" to adName.trim(),
                            "startAt" to parseDate(start, false), "endAt" to parseDate(end, true),
                            "maxPerDay" to (max.toIntOrNull() ?: 3), "everyMinutes" to (every.toIntOrNull() ?: 30)
                        )
                    ).await()
                    ctx.toast("تم حفظ إعدادات الإعلان")
                } catch (e: Exception) { ctx.toast("تعذر الحفظ") }
            }
        }) { Text("حفظ الإعلان") }

        HorizontalDivider(color = C.Border)
        Text("إعلان المشغل (عدّاد + زر تخطي)", fontWeight = FontWeight.Bold, fontSize = 17.sp)
        Text("يظهر داخل المشغل بوضوح للمستخدم، ويتوقف الفيديو أثناءه ثم يكمل بعد العدّاد أو التخطي.", color = C.Muted, fontSize = 12.sp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("تفعيل إعلان المشغل", Modifier.weight(1f))
            Switch(checked = paEn, onCheckedChange = { paEn = it })
        }
        Field("نص التنبيه للمستخدم (مثال: إعلان — سيبدأ الفيديو بعد قليل)", paLabel, { paLabel = it })
        Field("رابط الإعلان", paUrl, { paUrl = it }, keyboard = KeyboardType.Uri)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("يظهر قبل بدء الفيديو", Modifier.weight(1f))
            Switch(checked = paPre, onCheckedChange = { paPre = it })
        }
        Field("يظهر أثناء المشاهدة كل (دقائق) — 0 لإيقافه", paEvery, { paEvery = it.filter(Char::isDigit) }, keyboard = KeyboardType.Number)
        Field("مدة الإعلان (ثوانٍ)", paSecs, { paSecs = it.filter(Char::isDigit) }, keyboard = KeyboardType.Number)
        Field("يمكن التخطي بعد (ثوانٍ)", paSkip, { paSkip = it.filter(Char::isDigit) }, keyboard = KeyboardType.Number)
        Field("أقصى عدد مرات يوميًا لكل مستخدم", paMax, { paMax = it.filter(Char::isDigit) }, keyboard = KeyboardType.Number)
        Button(onClick = {
            scope.launch {
                try {
                    Repo.db.collection("config").document("playerAd").set(
                        mapOf(
                            "enabled" to paEn, "label" to paLabel.trim(), "url" to paUrl.trim(),
                            "preroll" to paPre, "everyMinutes" to (paEvery.toIntOrNull() ?: 0),
                            "seconds" to (paSecs.toIntOrNull() ?: 10), "skipAfter" to (paSkip.toIntOrNull() ?: 5),
                            "maxPerDay" to (paMax.toIntOrNull() ?: 10)
                        )
                    ).await()
                    ctx.toast("تم حفظ إعلان المشغل")
                } catch (e: Exception) { ctx.toast("تعذر الحفظ") }
            }
        }) { Text("حفظ إعلان المشغل") }

        HorizontalDivider(color = C.Border)
        Text("إعلان منبثق في الموقع", fontWeight = FontWeight.Bold, fontSize = 17.sp)
        Text("يظهر بشكل منبثق في الصفحة الرئيسية كل عدد ثوانٍ تحدده، ولا يفتح أي رابط إلا لما المستخدم يضغط زر الفتح بنفسه.", color = C.Muted, fontSize = 12.sp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("تفعيل الإعلان المنبثق", Modifier.weight(1f))
            Switch(checked = popEn, onCheckedChange = { popEn = it })
        }
        Field("نص الإعلان", popLabel, { popLabel = it })
        Field("رابط الإعلان", popUrl, { popUrl = it }, keyboard = KeyboardType.Uri)
        Field("يظهر كل (ثواني) — أقل قيمة 15", popEvery, { popEvery = it.filter(Char::isDigit) }, keyboard = KeyboardType.Number)
        Field("زر الإغلاق يظهر بعد (ثواني)", popClose, { popClose = it.filter(Char::isDigit) }, keyboard = KeyboardType.Number)
        Field("أقصى عدد مرات في الجلسة الواحدة", popMax, { popMax = it.filter(Char::isDigit) }, keyboard = KeyboardType.Number)
        Button(onClick = {
            scope.launch {
                try {
                    Repo.db.collection("config").document("popupAd").set(
                        mapOf(
                            "enabled" to popEn, "label" to popLabel.trim(), "url" to popUrl.trim(),
                            "everySeconds" to (popEvery.toIntOrNull() ?: 60).coerceAtLeast(15),
                            "closeAfter" to (popClose.toIntOrNull() ?: 5),
                            "maxPerSession" to (popMax.toIntOrNull() ?: 5)
                        )
                    ).await()
                    ctx.toast("تم حفظ الإعلان المنبثق")
                } catch (e: Exception) { ctx.toast("تعذر الحفظ") }
            }
        }) { Text("حفظ الإعلان المنبثق") }

        HorizontalDivider(color = C.Border)
        Text("زر تيليجرام العائم", fontWeight = FontWeight.Bold, fontSize = 17.sp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("إظهار الزر", Modifier.weight(1f))
            Switch(checked = tgOn, onCheckedChange = { tgOn = it })
        }
        Field("رابط القناة", tgUrl, { tgUrl = it }, keyboard = KeyboardType.Uri)
        Button(onClick = {
            scope.launch {
                try {
                    Repo.db.collection("config").document("app")
                        .set(mapOf("telegramEnabled" to tgOn, "telegramUrl" to tgUrl.trim()), SetOptions.merge()).await()
                    ctx.toast("تم الحفظ")
                } catch (e: Exception) { ctx.toast("تعذر الحفظ") }
            }
        }) { Text("حفظ") }

        HorizontalDivider(color = C.Border)
        Text("جلب البيانات التلقائي (TMDB)", fontWeight = FontWeight.Bold, fontSize = 17.sp)
        Text("ضع مفتاح TMDB API هنا مرة واحدة. يُحفظ في مكان يقرأه المدير فقط.", color = C.Muted, fontSize = 12.sp)
        Field("مفتاح TMDB", tmdb, { tmdb = it.trim() }, secret = true)
        Button(onClick = {
            if (tmdb.isBlank()) return@Button
            scope.launch {
                try {
                    Repo.db.collection("secrets").document("tmdb").set(mapOf("key" to tmdb)).await()
                    tmdb = ""
                    ctx.toast("تم حفظ المفتاح")
                } catch (e: Exception) { ctx.toast("تعذر الحفظ") }
            }
        }) { Text("حفظ المفتاح") }

        HorizontalDivider(color = C.Border)
        Text("تغيير الرقم السري", fontWeight = FontWeight.Bold, fontSize = 17.sp)
        Field("الرقم الجديد (6 أرقام)", np, { np = it.filter(Char::isDigit).take(6) }, keyboard = KeyboardType.NumberPassword, secret = true)
        Field("تأكيد الرقم", np2, { np2 = it.filter(Char::isDigit).take(6) }, keyboard = KeyboardType.NumberPassword, secret = true)
        Button(onClick = {
            if (np.length != 6 || np != np2) { ctx.toast("6 أرقام متطابقة مطلوبة"); return@Button }
            scope.launch {
                try {
                    Repo.changePin(np)
                    np = ""; np2 = ""
                    ctx.toast("تم تغيير الرقم")
                } catch (e: Exception) { ctx.toast("سجّل الدخول من جديد ثم أعد المحاولة") }
            }
        }) { Text("تغيير الرقم") }
        Spacer(Modifier.height(24.dp))
    }
}
