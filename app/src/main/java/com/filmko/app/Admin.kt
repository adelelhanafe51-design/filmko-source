@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.filmko.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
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
    var sel by remember { mutableIntStateOf(0) }   // يفتح على المحتوى
    var sub by remember { mutableIntStateOf(0) }
    LaunchedEffect(isAdmin) { if (!isAdmin) nav.pop() else AutoPilot.start() }
    // بعد دخول الأدمن: حمّل كل حاجة وافحص الصحة لوحدك (من غير شاشات)، وكرّر كل 3 ساعات طول ما الشاشة مفتوحة
    LaunchedEffect(isAdmin) {
        if (isAdmin) {
            try { Integ.loadAll() } catch (_: Exception) {}
            @Suppress("OPT_IN_USAGE") kotlinx.coroutines.GlobalScope.launch { try { JobAuto.start() } catch (_: Exception) {} }
            while (true) { Storage.check(); kotlinx.coroutines.delay(3 * 3600_000L) }
        }
    }

    val chips = listOf(
        "المحتوى" to listOf("المحتوى", "QR"),
        "المهام" to listOf("المهام"),
        "السجل" to listOf("السجل"),
        "نظامي" to listOf("نظامي"),
        "الإعلانات" to listOf("زر ادعمنا"),
        "البلاغات" to listOf("البلاغات", "الدعم", "الأجهزة")
    )

    Column(Modifier.fillMaxSize()) {
        TopBar("لوحة الإدارة", nav.pop) {
            TextButton(onClick = { Repo.adminLogout() }) { Text("خروج") }
        }
        SysBar()
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            chips.forEachIndexed { i, g ->
                FilterChip(selected = sel == i, onClick = { sel = i; sub = 0 }, label = { Text(g.first) })
            }
        }
        if (chips[sel].second.size > 1) {
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                chips[sel].second.forEachIndexed { i, n ->
                    FilterChip(selected = sub == i, onClick = { sub = i }, label = { Text(n) })
                }
            }
        }
        Box(Modifier.fillMaxWidth().weight(1f)) { when (sel * 10 + sub) {
            0 -> ContentTab(nav)
            1 -> QrTab(nav)
            10 -> TasksTab()
            20 -> LogTab()
            30 -> SystemV2()
            40 -> AdsTab()
            50 -> ReportsTab(nav) { id -> ChatAdmin.target.value = id; sel = 5; sub = 1 }
            51 -> ChatAdminTab()
            52 -> UsersTab { id -> ChatAdmin.target.value = id; sel = 5; sub = 1 }
            else -> ContentTab(nav)
        } }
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
        ) { Text("+ إضافة فيلم / مسلسل", fontWeight = FontWeight.Bold) }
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
fun ReportsTab(nav: Nav, onMsg: (String) -> Unit = {}) {
    val rows by remember { Repo.rows("reports", "createdAt", 200) }.collectAsState(initial = emptyList())
    var filter by remember { mutableStateOf("all") }
    var q by remember { mutableStateOf("") }
    val shown = remember(rows, filter, q) {
        (if (filter == "all") rows else rows.filter { it.second["status"] == filter })
            .filter { q.isBlank() || ((it.second["supportId"] as? String).orEmpty() + " " + (it.second["titleName"] as? String).orEmpty()).contains(q.trim(), true) }
    }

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
        Field("بحث برقم الدعم أو اسم العمل", q, { q = it }, Modifier.padding(horizontal = 12.dp))
        LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (shown.isEmpty()) item { Text("لا توجد بلاغات", color = C.Muted) }
            items(shown, key = { it.first }) { r -> ReportCard(r.first, r.second, nav, onMsg) }
        }
    }
}

@Composable
fun ReportCard(id: String, m: Map<String, Any?>, nav: Nav, onMsg: (String) -> Unit = {}) {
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
        if (s("supportId").isNotBlank()) Text("رقم الدعم: ${s("supportId")}", fontSize = 12.sp, color = C.Silver)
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
            if (s("uid").isNotBlank()) OutlinedButton(onClick = { onMsg(s("uid")) }) { Text("رد برسالة") }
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
    var photoFor by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        histFor?.let { UserHistoryDialog(it) { histFor = null } }
        photoFor?.let { b64 ->
            androidx.compose.ui.window.Dialog(onDismissRequest = { photoFor = null }) {
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(C.Card).padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    AvatarB64(b64, 260)
                    Spacer(Modifier.height(12.dp))
                    TextButton(onClick = { photoFor = null }) { Text("إغلاق") }
                }
            }
        }
        Text("الأجهزة المسجلة: ${rows.size} • المحظورون: ${rows.count { it.second["banned"] == true }}", color = C.Muted)
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(rows, key = { it.first }) { (id, m) ->
                val banned = m["banned"] == true
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(C.Card).padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val ph = (m["photo"] as? String).orEmpty()
                    Box(Modifier.clickable(enabled = ph.isNotBlank()) { photoFor = ph }) { AvatarB64(ph, 40) }
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text((m["name"] as? String).orEmpty().ifBlank { "ضيف" }, fontWeight = FontWeight.Bold)
                        val seen = (m["lastSeen"] as? Number)?.toLong() ?: 0L
                        val days = if (seen > 0) (System.currentTimeMillis() - seen) / 86_400_000L else -1L
                        val st = when { days < 0 -> "لسه ما ظهرش"; days < 2 -> "نشط"; days < 14 -> "غائب $days يوم"; else -> "غالبًا اتحذف ($days يوم)" }
                        val dev = (m["device"] as? String).orEmpty()
                        Text((if (dev.isBlank()) "" else "$dev • ") + st + (if (seen > 0) " • " + fmtDate(seen) else ""), fontSize = 12.sp, color = C.Muted)
                        Text(id.take(10), fontSize = 11.sp, color = C.Muted)
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { histFor = id }) { Text("السجل") }
                    TextButton(onClick = { onMsg(id) }) { Text("رسالة") }
                    val cb = m["chatBanned"] == true
                    TextButton(onClick = {
                        scope.launch {
                            try { Repo.db.collection("users").document(id).update("chatBanned", !cb).await(); ctx.toast(if (!cb) "اتوقفت المحادثة" else "اتفعلت المحادثة") } catch (e: Exception) { ctx.toast("تعذر التنفيذ") }
                        }
                    }) { Text(if (cb) "فك حظر الشات" else "حظر الشات", color = if (cb) C.Green else C.Red) }
                    TextButton(onClick = {
                        scope.launch {
                            try { Repo.db.collection("users").document(id).update("banned", !banned).await() } catch (e: Exception) { ctx.toast("تعذر التنفيذ") }
                        }
                    }) { Text(if (banned) "فك حظر الجهاز" else "حظر الجهاز", color = if (banned) C.Green else C.Red) }
                }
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
    val sc by Support.cfg.collectAsState()
    val links = (sc["links"] as? List<*>).orEmpty().mapNotNull { it as? Map<*, *> }
    var en by remember(sc) { mutableStateOf(sc["enabled"] == true) }
    var u1 by remember(sc) { mutableStateOf((links.getOrNull(0)?.get("url") as? String).orEmpty()) }
    var c1 by remember(sc) { mutableStateOf((links.getOrNull(0)?.get("countries") as? String).orEmpty()) }
    var u2 by remember(sc) { mutableStateOf((links.getOrNull(1)?.get("url") as? String).orEmpty()) }
    var c2 by remember(sc) { mutableStateOf((links.getOrNull(1)?.get("countries") as? String).orEmpty()) }
    var gapMin by remember(sc) { mutableStateOf(((sc["gapMin"] as? Number)?.toInt() ?: 30).toString()) }
    var titleHrs by remember(sc) { mutableStateOf(((sc["titleHrs"] as? Number)?.toInt() ?: 12).toString()) }
    var adSecs by remember(sc) { mutableStateOf(((sc["adSecs"] as? Number)?.toInt() ?: 5).toString()) }
    val card = Modifier.fillMaxWidth().background(C.Card, androidx.compose.foundation.shape.RoundedCornerShape(14.dp)).padding(12.dp)
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("زر «ادعمنا»", fontWeight = FontWeight.Bold, fontSize = 19.sp)
        Text(
            "ضيف رابط (أو رابطين) وفعّله، والتغيير بيسري فورًا من غير تحديث. بيظهر كارت «متابعة» قبل التشغيل وفي منتصف الفيلم وقبل التحميل، وبعدها الإعلان بيتفتح جوه التطبيق ويقفل لوحده، والمشاهد بيكمل. مفيش ضغط إجباري.",
            color = C.Muted, fontSize = 13.sp
        )
        Column(card, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("مفعّل", Modifier.weight(1f)); Switch(checked = en, onCheckedChange = { en = it })
            }
            Field("الرابط الأول", u1, { u1 = it.trim() })
            Field("الرابط الثاني (اختياري)", u2, { u2 = it.trim() })
            Field("أقل فاصل بين إعلانين لنفس المستخدم (بالدقايق، للتجربة اكتب 1)", gapMin, { gapMin = it.filter { c -> c.isDigit() }.take(4) })
            Field("فاصل نفس العنوان (بالساعات، للتجربة اكتب 0)", titleHrs, { titleHrs = it.filter { c -> c.isDigit() }.take(3) })
            Field("ثواني الإعلان قبل زر الإغلاق (2 إلى 15)", adSecs, { adSecs = it.filter { c -> c.isDigit() }.take(2) })
            Text(
                "لو الجهاز في دولة من القايمة بيتفتح الرابط بتاعها، وإلا أول رابط من غير دول. الدولة من شريحة الاتصال أو لغة الجهاز، بدون موقع.",
                color = C.Muted, fontSize = 12.sp
            )
            BrandButton("حفظ", {
                scope.launch {
                    try {
                        fun okUrl(x: String): Boolean = try { val u = java.net.URI(x); (u.scheme == "https" || u.scheme == "http") && !u.host.isNullOrBlank() && !x.contains(' ') } catch (_: Exception) { false }
                        if (u1.isBlank() && en) { ctx.toast("اكتب الرابط الأول (https://...)"); return@launch }
                        if (u1.isNotBlank() && !okUrl(u1)) { ctx.toast("الرابط الأول مش صحيح: لازم يبدأ بـ https:// وبدون مسافات"); return@launch }
                        if (u2.isNotBlank() && !okUrl(u2)) { ctx.toast("الرابط الثاني مش صحيح: لازم يبدأ بـ https:// وبدون مسافات"); return@launch }
                        val l = mutableListOf<Map<String, Any?>>()
                        if (u1.isNotBlank()) l.add(mapOf("url" to u1, "countries" to c1.trim()))
                        if (u2.isNotBlank()) l.add(mapOf("url" to u2, "countries" to c2.trim()))
                        val sealed = Seal.seal("support", mapOf("enabled" to en, "links" to l, "gapMin" to (gapMin.toIntOrNull() ?: 30).coerceIn(0, 1440), "titleHrs" to (titleHrs.toIntOrNull() ?: 12).coerceIn(0, 168), "adSecs" to (adSecs.toIntOrNull() ?: 5).coerceIn(2, 15))) ?: throw IllegalStateException("no key")
                        Repo.db.collection("config").document("support").set(mapOf("_c" to sealed)).await()
                        ctx.toast("تم الحفظ")
                    } catch (e: Exception) { ctx.toast("تعذر الحفظ") }
                }
            }, Modifier.fillMaxWidth())
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
fun SettingsTab() {
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val cfg by Repo.appCfg.collectAsState()
    var privacy by remember { mutableStateOf(false) }

    var tgOn by remember(cfg) { mutableStateOf(cfg["telegramEnabled"] == true) }
    var tgUrl by remember(cfg) { mutableStateOf((cfg["telegramUrl"] as? String).orEmpty()) }
    var tmdb by remember { mutableStateOf("") }
    var np by remember { mutableStateOf("") }
    var np2 by remember { mutableStateOf("") }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        HorizontalDivider(color = C.Border)
        // رابط هادي للخصوصية (اتشال من الصفحه الرئيسيه)
        Text(
            "الخصوصية وإحصاءات الاستخدام", fontSize = 12.sp, color = C.Muted,
            modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { privacy = true }.padding(vertical = 4.dp)
        )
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
                    val blob = Seal.seal("secrets/tmdb", mapOf("key" to tmdb))
                    if (blob == null) { ctx.toast("مفتاح التشفير مش موجود في البناء"); return@launch }
                    Repo.db.collection("secrets").document("tmdb").set(mapOf("_c" to blob)).await()
                    tmdb = ""
                    ctx.toast("تم حفظ المفتاح (مشفَّر)")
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
    if (privacy) PrivacyDialog { privacy = false }
}

// نافذه الخصوصيه من الإعدادات (نفس محتوى الصفحه الرئيسيه قبل كده)
@Composable
private fun SettingsPrivacyDialogHost(on: Boolean, close: () -> Unit) { if (on) PrivacyDialog(close) }
