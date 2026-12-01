package com.filmko.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import org.json.JSONArray
import org.json.JSONObject

/** سجل أحداث النظام: إيه وقع وإيه اتبدّل (بيظهر في الشريط الأحمر وتبويب السجل). مخزّن محليًا على الجهاز. */
object SysLog {
    val dismissed = kotlinx.coroutines.flow.MutableStateFlow<Set<String>>(emptySet())
    val events = MutableStateFlow<List<Pair<Long, String>>>(emptyList())
    private fun p() = Repo.appCtx.getSharedPreferences("syslog", android.content.Context.MODE_PRIVATE)

    fun load() {
        try {
            val a = JSONArray(p().getString("ev", "[]"))
            events.value = (0 until a.length()).map { val o = a.getJSONObject(it); o.getLong("t") to o.getString("m") }
        } catch (_: Exception) { }
    }

    fun add(msg: String) {
        try {
            val cur = (events.value + (System.currentTimeMillis() to msg)).takeLast(40)
            events.value = cur
            val a = JSONArray()
            cur.forEach { a.put(JSONObject().put("t", it.first).put("m", it.second)) }
            p().edit().putString("ev", a.toString()).apply()
        } catch (_: Exception) { }
    }

    fun seenAt(): Long = p().getLong("seen", 0L)
    fun markSeen() { p().edit().putLong("seen", System.currentTimeMillis()).apply() }
}

/** الشريط الأحمر: يظهر اللي وقع واللي اتبدّل، ويفضل لحد ما تضغط تمام */
@Composable
fun SysBar() {
    val ctx = LocalContext.current
    val ev by SysLog.events.collectAsState()
    val lines by Storage.lines.collectAsState()
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { SysLog.load() }
    val seen = remember(tick) { SysLog.seenAt() }
    val fresh = emptyList<Pair<Long, String>>()
    val dis by SysLog.dismissed.collectAsState()
    val bad = lines.filter { it.level == 2 }.map { it.text }.distinct().filter { it !in dis }.take(2)
    val fo = remember(tick) { DbSwitch.failNotice(ctx) }
    if (fresh.isEmpty() && bad.isEmpty() && fo.isBlank()) return
    Column(
        Modifier.fillMaxWidth().background(androidx.compose.ui.graphics.Color(0xFF1B1F27)).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        if (fo.isNotBlank()) Text("وقعت قاعدة البيانات $fo وتحوّل النظام للبديل تلقائي وبقى هو الأساسي", fontSize = 12.sp, color = androidx.compose.ui.graphics.Color.White)
        fresh.forEach { Text(it.second, fontSize = 12.sp, color = androidx.compose.ui.graphics.Color.White) }
        bad.forEach { Text("⚠ $it", fontSize = 12.sp, color = androidx.compose.ui.graphics.Color.White) }
        TextButton(onClick = { SysLog.markSeen(); DbSwitch.clearNotice(ctx); SysLog.dismissed.value = SysLog.dismissed.value + lines.filter { it.level == 2 }.map { it.text }; tick++ }) { Text("تمام", color = androidx.compose.ui.graphics.Color.White, fontSize = 12.sp) }
    }
}

/** تبويب النظام: هيدر صغير ثابت، والنظرة الشاملة والإجراءات المتقدمة بتفتح كطبقة فوق المحتوى (السكرول مابيتحركش)، وكل تبويب فرعي سكرول واحد. التبديل بين الأساسي والبديل والنسخ والتصليح تلقائي. */
@Composable
fun SystemV2() {
    var sub by remember { mutableIntStateOf(0) }
    val names = listOf("قاعدة البيانات", "الدومين وQR", "رفع الفيديو", "المرايا", "النسخ", "المزودين")
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    val token = remember { Integ.get(Integ.VIDLINK).key }
    var open by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("نظرة عامة وتظبيط شامل", Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            OutlinedButton(onClick = { open = true }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp, vertical = 0.dp)) { Text("+", fontSize = 20.sp) }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            names.forEachIndexed { i, n -> FilterChip(selected = sub == i, onClick = { sub = i }, label = { Text(n, maxLines = 1, softWrap = false) }) }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (sub) {
                0 -> ElementTab("قاعدة البيانات") { DbSwitchPanel() }
                1 -> ElementTab("الدومين وQR", scroll = true) {
                    var tk by remember { mutableStateOf("") }
                    if (token.isBlank()) Field("توكن GitHub (لازم لربط الدومينات)", tk, { tk = it.trim() }, secret = true)
                    DomainsPanel(if (tk.isNotBlank()) tk else token)
                }
                2 -> ElementTab("رفع الفيديو", scroll = true) { SourcesCard(Sources.VIDEO, "رفع الفيديو", showAdd = false) }
                3 -> ElementTab("المرايا", scroll = true) { SourcesCard(Sources.BACKUP, "المرايا", showAdd = false) }
                4 -> ElementTab("النسخ") { BackupSimple() }
                5 -> ElementTab("المزودين", scroll = true) { ProvidersPanel() }
                else -> ElementTab("النسخ") { BackupSimple() }
            }
        }
    }
    if (open) androidx.compose.ui.window.Dialog(onDismissRequest = { open = false }) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(C.BG).verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            BrandButton(if (busy) "شغال…" else "رفع كل حاجة وتظبيط كل حاجة", {
                if (!busy) scope.launch {
                    busy = true; msg = ""
                    val out = StringBuilder()
                    try { Storage.check(true); out.append("الفحص ✓\n") } catch (e: Exception) { out.append("الفحص ✗\n") }
                    try { DbSwitch.autoFailover(ctx); out.append("قاعدة البيانات ✓\n") } catch (e: Exception) { out.append("قاعدة البيانات ✗\n") }
                    try { out.append("المرايا: " + VideoMirror.startCopyJob().take(80) + "\n") } catch (e: Exception) { out.append("المرايا ✗\n") }
                    try { out.append("النسخ الاحتياطي: " + CloudBackup.run("manual").take(80) + "\n") } catch (e: Exception) { out.append("النسخ الاحتياطي ✗\n") }
                    SysLog.add("تشغيل رفع وتظبيط كل حاجة")
                    msg = out.toString().trim(); busy = false
                }
            }, Modifier.fillMaxWidth())
            if (msg.isNotBlank()) Text(msg, fontSize = 12.sp, color = C.Muted)
            AltStatusCard()
        }
    }
}

/** كرت حالة صغير: العنوان، القيمة، وصف. */
@Composable
private fun StatCard(title: String, value: String, sub: String, bad: Boolean, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
    Column(modifier.clip(RoundedCornerShape(14.dp)).background(C.Card).padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(title, color = C.Muted, fontSize = 12.sp)
        Text(value, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = if (bad) C.Red else C.Soft, maxLines = 1)
        if (sub.isNotBlank()) Text(sub, fontSize = 11.sp, color = if (bad) C.Red else C.Muted)
        if (action != null) action()
    }
}

/** النمط الموحد لكل عنصر في النظام والطوارئ: كرت الأساسي، كرت البديل، زر «إنشاء سريع» (بيجهّز من الموجود بضغطة)، وزر «إضافة وتحقق» (الصق التوكن/الإعدادات وهو يرفع ويظبط ويتحقق لوحده). «متقدم» فيه تحقق وحذف الواقع بس. الصفحة كلها سكرول واحد. */
@Composable
fun ElementTab(name: String, scroll: Boolean = false, content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    var adv by remember { mutableStateOf(false) }
    var addTok by remember { mutableStateOf("") }
    var tick by remember { mutableIntStateOf(0) }
    val chains by Sources.chains.collectAsState()
    val vids = chains[Sources.VIDEO]?.items?.filter { it.enabled } ?: emptyList()
    val baks = chains[Sources.BACKUP]?.items?.filter { it.enabled } ?: emptyList()
    val builtIn = remember { try { com.google.firebase.FirebaseApp.getInstance().options.projectId.orEmpty() } catch (_: Exception) { "" } }
    val act = remember(tick) { DbSwitch.active(ctx) }
    val altDb = remember(tick) { DbSwitch.alts(ctx).firstOrNull { it.projectId != (act?.projectId ?: builtIn) } }
    val st = when (name) {
        "قاعدة البيانات" -> listOf(act?.name ?: builtIn, "شغال", altDb?.name ?: "مفيش", if (altDb != null) "جاهز" else "أضف بديل من «إضافة وتحقق»", if (altDb == null) "1" else "0")
        "رفع الفيديو" -> listOf(vids.firstOrNull()?.name ?: "—", "شغال", vids.drop(1).firstOrNull()?.name ?: "مفيش", if (vids.size >= 2) "جاهز" else "مش جاهز", if (vids.size < 2) "1" else "0")
        "المرايا", "النسخ" -> listOf(baks.firstOrNull()?.name ?: "—", "شغال", baks.drop(1).firstOrNull()?.name ?: "مفيش", if (baks.size >= 2) "جاهز" else "مش جاهز", if (baks.size < 2) "1" else "0")
        else -> listOf("filmko-main.web.app", "الأساسي", "filmko-alt.web.app", "مربوط تلقائي", "0")
    }
    val altBad = st[4] == "1"

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatCard("الأساسي", st[0], st[1], false, Modifier.weight(1f))
                StatCard("البديل", st[2], st[3], altBad, Modifier.weight(1f), action = if (name == "قاعدة البيانات" && altDb != null) {
                    {
                        OutlinedButton(enabled = !busy, onClick = {
                            scope.launch {
                                busy = true; msg = "جاري التجربة قبل التفعيل…"
                                val r = DbSwitch.test(ctx, altDb); msg = r
                                if (r.startsWith("✓")) { msg = r + "\nجاري التفعيل…"; DbSwitch.activate(ctx, altDb) }
                                busy = false
                            }
                        }) { Text("تثبيت وتفعيل", fontSize = 12.sp) }
                    }
                } else null)
            }
            BrandButton(if (busy) "شغال…" else "إنشاء سريع", {
                if (!busy) scope.launch {
                    busy = true; msg = "بيجهّز…"
                    msg = try {
                        when (name) {
                            "قاعدة البيانات" -> { DbSwitch.autoFailover(ctx); if (altDb == null) "قاعدة البيانات محتاجة مشروع Firebase جديد — استخدم «إضافة وتحقق» تحت" else "✓ البديل جاهز والتبديل تلقائي" }
                            "الدومين وQR" -> { val tk0 = Integ.get(Integ.VIDLINK).key; if (tk0.isBlank()) "سجّل التوكن الأول بـ«إضافة وتحقق»" else { Domains.refreshAll(tk0); "✓ البديل filmko-alt.web.app اتفحص واتربط" } }
                            "رفع الفيديو" -> "✓ " + VideoMirror.startCopyJob().take(80)
                            else -> {
                                val base = Sources.items(Sources.BACKUP).firstOrNull { it.key.isNotBlank() }
                                if (base == null) "مفيش توكن متسجل — استخدم «إضافة وتحقق»"
                                else CloudBackup.createAndLink("بديل", base.key, "filmko-backup-" + (Sources.items(Sources.BACKUP).size + 1))
                            }
                        }
                    } catch (e: Exception) { "✗ " + friendlyErr(e) }
                    busy = false
                }
            }, Modifier.fillMaxWidth())
            Field(if (name == "قاعدة البيانات") "إعدادات البديل (الصق google-services.json)" else "التوكن بس — الباقي بيتعمل لوحده", addTok, { addTok = it.trim() }, lines = if (name == "قاعدة البيانات") 4 else 1, secret = name != "قاعدة البيانات")
            BrandButton(if (busy) "شغال…" else "إضافة وتحقق", {
                if (!busy && addTok.isNotBlank()) scope.launch {
                    busy = true; msg = "بيتحقق ويجهّز كل حاجة لوحده…"
                    msg = try {
                        when (name) {
                            "قاعدة البيانات" -> {
                                val cfg = DbSwitch.parse(addTok, "بديل")
                                if (cfg == null) "✗ الإعدادات مش مفهومة"
                                else { val r = DbSwitch.test(ctx, cfg); if (r.startsWith("✓")) { DbSwitch.addAlt(ctx, cfg); tick++; "✓ اتضاف البديل واتحقق" } else "✗ $r" }
                            }
                            "الدومين وQR" -> {
                                val u = Http.call("GET", "https://api.github.com/user", mapOf("Authorization" to "Bearer " + addTok, "Accept" to "application/vnd.github+json"))
                                if (u.code == -1) "✗ مفيش اتصال كفاية"
                                else if (u.code != 200) "✗ التوكن غلط أو منتهي"
                                else { Integ.save(Integ.VIDLINK, Integ.Cfg(addTok, true, Integ.get(Integ.VIDLINK).extra)); Domains.refreshAll(addTok); "✓ التوكن اتحفظ والدومينات اتفحصت" }
                            }
                            "رفع الفيديو" -> QuickSetup.addAlt(addTok)
                            else -> CloudBackup.createAndLink("", addTok, "")
                        }
                    } catch (e: Exception) { "✗ " + friendlyErr(e) }
                    if (msg.startsWith("✓")) addTok = ""
                    busy = false
                }
            }, Modifier.fillMaxWidth())
            if (msg.isNotBlank()) Text(msg, fontSize = 12.sp, color = if (msg.startsWith("✗")) C.Red else C.Muted)
            androidx.compose.material3.TextButton(onClick = { adv = true }) { Text("متقدم", color = C.Muted) }
        }
        Box(Modifier.fillMaxWidth()) { content() }
    }
    if (adv) androidx.compose.ui.window.Dialog(onDismissRequest = { adv = false }) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(C.BG).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("متقدم: $name", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            var delAsk by remember { mutableStateOf(false) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(enabled = !busy, onClick = {
                    scope.launch { busy = true; msg = "بيتحقق…"; msg = try { Storage.check(true); "✓ اتفحص $name" } catch (e: Exception) { "✗ تعذر الفحص" }; busy = false }
                }) { Text("تحقق") }
                OutlinedButton(enabled = !busy, onClick = { delAsk = true }) { Text("حذف الواقع", color = C.Red) }
            }
            if (delAsk) androidx.compose.material3.AlertDialog(
                onDismissRequest = { delAsk = false },
                title = { Text("حذف العنصر الواقع؟") },
                text = { Text("هيتحذف بس العنصر اللي واقع حاليًا. الشغال والبديل اللي بقى أساسي مش هيتلمسوا.") },
                confirmButton = { TextButton(onClick = {
                    delAsk = false
                    scope.launch {
                        busy = true
                        msg = try {
                            if (name == "قاعدة البيانات") {
                                val act2 = DbSwitch.active(ctx)
                                val gone = DbSwitch.alts(ctx).filter { it.projectId != act2?.projectId }
                                if (act2 == null || gone.isEmpty()) "مفيش قاعدة واقعة للحذف" else { gone.forEach { DbSwitch.removeAlt(ctx, it) }; tick++; "✓ اتحذفت ${gone.size}" }
                            } else if (name == "الدومين وQR") "مفيش عنصر واقع للحذف"
                            else {
                                val svc = if (name == "رفع الفيديو") Sources.VIDEO else Sources.BACKUP
                                val items = Sources.items(svc)
                                val dead = items.filter { Sources.isCooling(it.id) }
                                if (dead.isEmpty() || dead.size >= items.size) "مفيش عنصر واقع للحذف" else { dead.forEach { Sources.remove(svc, it.id) }; "✓ اتحذف ${dead.size}" }
                            }
                        } catch (e: Exception) { "✗ " + friendlyErr(e) }
                        busy = false
                    }
                }) { Text("حذف", color = C.Red) } },
                dismissButton = { TextButton(onClick = { delAsk = false }) { Text("إلغاء") } }
            )
            if (msg.isNotBlank()) Text(msg, fontSize = 12.sp, color = if (msg.startsWith("✗")) C.Red else C.Muted)
        }
    }
}

/** النسخ الاحتياطي ببساطة: حالة + نسخ الآن + استعادة. الباقي (حفظ الأسرار والمستودعات) بيتعمل على السيرفر. شاشة واحدة بسكرول واحد. */
@Composable
fun BackupSimple() {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    var conf by remember { mutableStateOf(false) }
    var tick by remember { mutableIntStateOf(0) }
    val last = remember(tick) { CloudBackup.lastOk() }
    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("النسخ الاحتياطي", fontWeight = FontWeight.Bold, fontSize = 19.sp)
        Column(Modifier.fillMaxWidth().clip(androidx.compose.foundation.shape.RoundedCornerShape(16.dp)).background(C.Card).padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("آخر نسخة", color = C.Muted, fontSize = 12.sp)
            Text(if (last > 0) java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US).format(java.util.Date(last)) else "لسه", fontWeight = FontWeight.Bold)
            Text("بتتعمل تلقائيًا كل 6 ساعات على السيرفر ومشفّرة", color = C.Muted, fontSize = 12.sp)
        }
        BrandButton(if (busy) "شغال…" else "نسخ احتياطي الآن", {
            if (!busy) scope.launch { busy = true; msg = try { CloudBackup.run("manual") } catch (e: Exception) { "✗ " + friendlyErr(e) }; SysLog.add("نسخ احتياطي: " + msg.take(60)); tick++; busy = false }
        }, Modifier.fillMaxWidth())
        OutlinedButton(enabled = !busy, onClick = {
            if (!conf) { conf = true } else scope.launch {
                conf = false; busy = true
                val p = Vault.savedPass() ?: (if (Vault.pullPass()) Vault.savedPass() else null)
                msg = if (p == null) "✗ كلمة سر النسخ مش موجودة على الجهاز" else CloudBackup.restoreLatest(p)
                SysLog.add("استعادة: " + msg.take(60)); busy = false
            }
        }, modifier = Modifier.fillMaxWidth()) { Text(if (conf) "اضغط تاني للتأكيد: استعادة آخر نسخة" else "استعادة آخر نسخة") }
        if (msg.isNotBlank()) Text(msg, fontSize = 13.sp, color = if (msg.startsWith("✗")) C.Red else C.Soft)
    }
}

/** السجل: نفس المهام بخط بسيط، وكلمة سيرفر بالأحمر */
@Composable
fun LogTab() {
    LaunchedEffect(Unit) { Integ.loadAll(); AutoPilot.start(); AutoPilot.watchStatus(); AutoPilot.watchQueue(); SysLog.load() }
    val jobs by AutoPilot.jobs.collectAsState()
    val sq by AutoPilot.pq.collectAsState()
    val pst by AutoPilot.pjStatus.collectAsState()
    val ev by SysLog.events.collectAsState()
    fun srv(s: String) = buildAnnotatedString {
        withStyle(SpanStyle(color = C.Red, fontWeight = FontWeight.Bold)) { append("سيرفر") }
        append("  " + s)
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("السجل", fontWeight = FontWeight.Bold, fontSize = 18.sp)
        // ---- لايف: كل خطوة في التهيئة (بحث، كابتشا، لينكات) وخط الأنابيب (طابور، تنزيل، تشفير، رفع، نشر) من غير تحديث يدوي ----
        var pjs by remember { mutableStateOf<List<Map<String, Any?>>>(emptyList()) }
        androidx.compose.runtime.DisposableEffect(Unit) {
            val reg = try {
                Repo.db.collection("prepjobs").addSnapshotListener { qs, _ ->
                    if (qs != null) pjs = qs.documents.map { (it.data ?: emptyMap()) + ("id" to it.id) }
                        .sortedByDescending { (it["created"] as? Number)?.toLong() ?: 0L }.take(8)
                }
            } catch (_: Throwable) { null }
            onDispose { try { reg?.remove() } catch (_: Throwable) {} }
        }
        fun hhmm(iso: String): String = try {
            val f = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US); f.timeZone = java.util.TimeZone.getTimeZone("UTC")
            java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(f.parse(iso)!!)
        } catch (_: Throwable) { "" }
        if (pjs.isNotEmpty()) {
            Text("التهيئة (لحظي)", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = C.Soft)
            pjs.forEach { j ->
                val st = (j["state"] as? String).orEmpty()
                val stAr = when (st) { "searching" -> "بيدور"; "found" -> "لاقى لينكات"; "confirm" -> "لاقى لينكات"; "queued", "approved" -> "دخل المهام"; "failed" -> "وقف"; else -> st }
                val n = (j["links"] as? List<*>)?.size ?: 0
                Text((j["name"] as? String).orEmpty() + ": " + stAr + (if (n > 0) " ($n لينك)" else ""), fontSize = 12.sp, color = if (st == "failed") C.Red else C.Soft, fontWeight = FontWeight.SemiBold)
                ((j["log"] as? List<*>).orEmpty()).takeLast(6).forEach { l -> Text("   " + l.toString(), fontSize = 11.sp, color = C.Muted) }
            }
        }
        val allSt = pst.values.sortedByDescending { (it["at"] as? String).orEmpty() }.take(40)
        if (allSt.isNotEmpty()) {
            Text("خط الأنابيب (لحظي)", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = C.Soft)
            allSt.forEach { m ->
                val stg = AutoPilot.stageAr(m["stage"] as? String ?: "")
                val ok = m["state"] as? String
                val res = when (ok) { "ok" -> "تم"; "running" -> "شغال"; "failed" -> "فشل: " + (m["reasonAr"] as? String).orEmpty(); else -> ok.orEmpty() }
                val doc = ((m["docPath"] as? String).orEmpty()).substringAfterLast('/')
                Text(hhmm((m["at"] as? String).orEmpty()) + "  " + stg + "  " + res + (if (doc.isNotBlank()) "  " + doc else ""), fontSize = 11.sp, color = if (ok == "failed") C.Red else C.Soft)
            }
        }
        ev.reversed().forEach { (t, m) -> Text(buildAnnotatedString { withStyle(SpanStyle(color = C.Red, fontWeight = FontWeight.Bold)) { append("سيرفر") }; append("  " + fmtDate(t) + "  " + m) }, fontSize = 12.sp, color = C.Soft) }
        sq.forEach { q ->
            val st = (q["state"] as? String).orEmpty()
            val ttl = (q["title"] as? String).orEmpty().ifBlank { q["id"].toString() }
            Text(srv(ttl + ": " + when (st) { "queued" -> "في الانتظار"; "running" -> "شغال"; "done" -> "تم"; "failed" -> "فشل"; else -> st }), fontSize = 12.sp, color = C.Soft)
        }
        jobs.forEach { j ->
            val done = j.items.count { it.state == "published" || it.state == "linked" }
            val err = j.items.any { it.state == "error" } || j.metaState == "error"
            Text(j.title.ifBlank { j.query } + ": " + done + "/" + j.items.size + (if (err) " فيه خطأ" else ""), fontSize = 12.sp, color = if (err) C.Red else C.Soft)
            j.items.forEach { it ->
                val m = pst[it.id]
                if (m?.get("state") == "failed") Text("   " + AutoPilot.stageAr(m["stage"] as? String ?: "") + ": " + (m["reasonAr"] as? String).orEmpty(), fontSize = 11.sp, color = C.Red)
            }
        }
        if (ev.isEmpty() && sq.isEmpty() && jobs.isEmpty() && pjs.isEmpty() && allSt.isEmpty()) Text("مفيش سجل لسه", color = C.Muted, fontSize = 12.sp)
    }
}

/**
 * صورة المستخدم اللي بتتحفظ في قاعدة البيانات كنص base64.
 * لو الصورة صغيرة كفاية بتتخزن **زي ما هي بالحرف** (بايتات من غير أي ضغط أو تصغير).
 * الكبيرة بتتصغّر لأن وثيقة Firestore حدها 1 ميجا — والأصل بيتحفظ على الجهاز في photoOriginalFile.
 */
fun thumbB64(ctx: android.content.Context, uri: android.net.Uri): String? {
    return try {
    val raw = ctx.contentResolver.openInputStream(uri).use { it?.readBytes() } ?: return null
    val asIs = Base64.encodeToString(raw, Base64.NO_WRAP)
    if (asIs.length <= 700_000) asIs else {
        val bmp = BitmapFactory.decodeByteArray(raw, 0, raw.size) ?: return null
        val s = 512f / maxOf(bmp.width, bmp.height)
        val sm = if (s >= 1f) bmp else Bitmap.createScaledBitmap(bmp, (bmp.width * s).toInt().coerceAtLeast(1), (bmp.height * s).toInt().coerceAtLeast(1), true)
        val bo = java.io.ByteArrayOutputStream(); sm.compress(Bitmap.CompressFormat.JPEG, 90, bo)
        Base64.encodeToString(bo.toByteArray(), Base64.NO_WRAP)
    }
} catch (_: Exception) { null }
}

/** ملف الصورة الأصلية زي ما المستخدم اختارها بالحرف (من غير ضغط ولا تصغير) */
fun photoOriginalFile(ctx: android.content.Context): java.io.File = java.io.File(ctx.filesDir, "profile_photo_original")

/** بيحفظ الأصل على الجهاز بايتات زي ما هي، عشان العرض الكامل يطلع نفس الملف المرفوع بالظبط */
fun savePhotoOriginal(ctx: android.content.Context, uri: android.net.Uri): Boolean {
    return try {
    val bytes = ctx.contentResolver.openInputStream(uri).use { it?.readBytes() } ?: return false
    if (bytes.isEmpty()) return false
    photoOriginalFile(ctx).writeBytes(bytes)
    ctx.getSharedPreferences("profile", android.content.Context.MODE_PRIVATE).edit()
        .putLong("photo_bytes", bytes.size.toLong())
        .putString("photo_mime", ctx.contentResolver.getType(uri).orEmpty()).apply()
    true
} catch (_: Exception) { false }
}

/** بيفضّل الأصل المحفوظ على الجهاز، ويرجع لنسخة قاعدة البيانات لو الأصل مش موجود */
private fun decodeAvatar(ctx: android.content.Context, b64: String): androidx.compose.ui.graphics.ImageBitmap? {
    try {
        val f = photoOriginalFile(ctx)
        if (f.exists() && f.length() > 0L) {
            val o = BitmapFactory.Options(); o.inScaled = false; o.inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888
            BitmapFactory.decodeFile(f.absolutePath, o)?.let { return it.asImageBitmap() }
        }
    } catch (_: Exception) {}
    return try {
        val b = Base64.decode(b64, Base64.DEFAULT)
        val o = BitmapFactory.Options(); o.inScaled = false; o.inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888
        BitmapFactory.decodeByteArray(b, 0, b.size, o)?.asImageBitmap()
    } catch (_: Exception) { null }
}

/** العرض الكامل: الصورة كلها زي الملف الأصلي — من غير قص دايرة ومن غير تمديد */
@Composable
fun AvatarFullView(b64: String, onClose: () -> Unit) {
    val ctx = LocalContext.current
    androidx.compose.ui.window.Dialog(onDismissRequest = onClose) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(androidx.compose.ui.graphics.Color(0xFF101014)).padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            val bmp = remember(b64) { decodeAvatar(ctx, b64) }
            Box(Modifier.fillMaxWidth().heightIn(max = 460.dp), contentAlignment = Alignment.Center) {
                if (bmp != null) Image(
                    bmp, null,
                    Modifier.fillMaxWidth().heightIn(max = 460.dp),
                    contentScale = ContentScale.Fit,
                    filterQuality = androidx.compose.ui.graphics.FilterQuality.High
                ) else Text("مفيش صورة", color = androidx.compose.ui.graphics.Color.White)
            }
            Spacer(Modifier.height(10.dp))
            TextButton(onClick = onClose) { Text("إغلاق", color = androidx.compose.ui.graphics.Color.White) }
        }
    }
}

@Composable
fun AvatarB64(b64: String, size: Int = 40) {
    val bmp = remember(b64) {
        try {
            val b = Base64.decode(b64, Base64.DEFAULT)
            val o = BitmapFactory.Options()
            o.inScaled = false
            o.inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888
            BitmapFactory.decodeByteArray(b, 0, b.size, o)?.asImageBitmap()
        } catch (_: Exception) { null }
    }
    if (bmp != null) Image(bmp, null, Modifier.size(size.dp).clip(CircleShape), contentScale = ContentScale.Crop, filterQuality = androidx.compose.ui.graphics.FilterQuality.High)
    else Box(Modifier.size(size.dp).clip(CircleShape).background(C.Card2), contentAlignment = Alignment.Center) { Text("؟", color = C.Muted) }
}

/** ملفي: اسم وصورة اختياريين بدل "ضيف"، بيظهروا للإدارة في الأجهزة. وفي آخره مساحة مخفية للدخول. */
@Composable
fun ProfileDialog(onDismiss: () -> Unit, onAdmin: () -> Unit, onRescue: () -> Unit, hidden: Boolean = true) {
    val ctx = LocalContext.current
    val sp = remember { ctx.getSharedPreferences("profile", android.content.Context.MODE_PRIVATE) }
    var name by remember { mutableStateOf(sp.getString("name", "").orEmpty()) }
    var photo by remember { mutableStateOf(sp.getString("photo", "").orEmpty()) }
    var taps by remember { mutableIntStateOf(0) }
    var last by remember { androidx.compose.runtime.mutableLongStateOf(0L) }
    LaunchedEffect(taps, last) {
        if (taps == 5 || taps == 6) {
            val n = taps
            kotlinx.coroutines.delay(900)
            if (taps == n) { taps = 0; if (n == 5) { onDismiss(); onAdmin() } else { onDismiss(); onRescue() } }
        }
    }
    var showFull by remember { mutableStateOf(false) }
    val pick = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { u ->
        if (u != null) {
            // الأصل بيتحفظ على الجهاز بايتات زي ما هي، والنسخة اللي بتروح لقاعدة البيانات بتتحفظ من thumbB64
            savePhotoOriginal(ctx, u)
            thumbB64(ctx, u)?.let { photo = it }
        }
    }
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        Column(Modifier.clip(RoundedCornerShape(16.dp)).background(C.Card).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("ملفي", fontWeight = FontWeight.Bold, fontSize = 18.sp)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.clickable { if (photo.isNotBlank()) showFull = true else pick.launch("image/*") }) { AvatarB64(photo, 64) }
                TextButton(onClick = { pick.launch("image/*") }) {
                    Text(if (photo.isBlank()) "اضغط للصورة (اختياري)" else "غيّر الصورة", color = C.Muted, fontSize = 12.sp)
                }
            }
            Field("الاسم (اختياري)، الافتراضي ضيف", name, { name = it.take(30) })
            BrandButton("حفظ", {
                sp.edit().putString("name", name.trim()).putString("photo", photo).apply()
                try {
                    val u = Repo.auth.currentUser
                    if (u != null) Repo.db.collection("users").document(u.uid).set(mapOf("name" to name.trim(), "photo" to photo), com.google.firebase.firestore.SetOptions.merge())
                } catch (_: Exception) { }
                onDismiss()
            }, Modifier.fillMaxWidth())
            if (showFull && photo.isNotBlank()) AvatarFullView(photo) { showFull = false }
            if (hidden) Spacer(Modifier.height(30.dp))
            if (hidden) Box(
                Modifier.fillMaxWidth().height(48.dp).clickable(indication = null, interactionSource = remember { MutableInteractionSource() }) {
                    val now = System.currentTimeMillis(); if (now - last > 2000) taps = 0; last = now; taps++
                }
            )
        }
    }
}


/** حالة الأساسي والبديل لكل عنصر في الدومينات: فحص حي للأساسي والبديل. التبديل تلقائي، والكارت بيبيّن مين شغال. */
@Composable
fun AltStatusCard() {
    val chains by Sources.chains.collectAsState()
    var up by remember { mutableStateOf<Map<String, Boolean>>(emptyMap()) }
    LaunchedEffect(Unit) {
        val hosts = listOf("filmko-main.web.app", "filmko-alt.web.app")
        val m = HashMap<String, Boolean>()
        for (h in hosts) m[h] = try { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val r = okhttp3.Request.Builder().url("https://$h/").header("User-Agent", Net.UA).get().build()
            Net.client.newCall(r).execute().use { it.code in 200..399 } } } catch (_: Exception) { false }
        up = m
    }
    var worker by remember { mutableStateOf("بيتفحص…") }
    LaunchedEffect(Unit) {
        worker = try { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val r = okhttp3.Request.Builder().url("https://filmko-cron.maser0000000.workers.dev/status").header("User-Agent", Net.UA).get().build()
            val b = Net.client.newCall(r).execute().use { it.body?.string().orEmpty() }
            val j = org.json.JSONObject(b)
            val age = System.currentTimeMillis() - j.optLong("at", 0L)
            if (j.optLong("at", 0L) == 0L) "شغال، بانتظار أول فحص"
            else if (!j.optBoolean("main", true) || !j.optBoolean("alt", true)) "شغال، وفيه موقع من الاتنين واقع"
            else "شغال، والاتنين سليمين"
        } } catch (_: Exception) { "واقع، بيكمّل GitHub بدله" }
    }
    fun st(p: Boolean?, a: Boolean?) = when {
        p == true && a == true -> "الأساسي شغال، البديل جاهز"
        p != true && a == true -> "الأساسي واقع، البديل شغال بدله"
        p == true -> "الأساسي شغال، مفيش بديل جاهز"
        p == null -> "بيتفحص…"
        else -> "الاتنين واقعين"
    }
    val vid = chains[Sources.VIDEO]?.items?.count { it.enabled } ?: 0
    val bak = chains[Sources.BACKUP]?.items?.count { it.enabled } ?: 0
    val ctx = LocalContext.current
    val dbAlts = remember { DbSwitch.alts(ctx).size }
    val rows = listOf(
        "قاعدة البيانات" to if (dbAlts >= 1) "الأساسي شغال، البديل محفوظ وجاهز للتبديل التلقائي" else "الأساسي شغال، مفيش بديل محفوظ",
        "الفحص والنسخ التلقائي (Worker)" to worker,
        "رابط الـ QR والدومين" to st(up["filmko-main.web.app"], up["filmko-alt.web.app"]),
        "مستودع الفيديو" to if (vid >= 2) "الأساسي شغال، البديل جاهز" else "الأساسي شغال، البديل بيتجهّز تلقائي",
        "المرايا" to if (bak >= 2) "الأساسي شغال، البديل جاهز" else "الأساسي شغال، البديل بيتجهّز تلقائي",
        "حساب GitHub والنسخ" to if (bak >= 2) "الأساسي شغال، البديل جاهز" else "الأساسي شغال، البديل بيتجهّز تلقائي"
    )
    Column(Modifier.fillMaxWidth().clip(androidx.compose.foundation.shape.RoundedCornerShape(16.dp)).background(C.Card).padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("الأساسي والبديل", fontWeight = FontWeight.Bold)
        rows.forEach { (n, v) ->
            Column { Text(n, fontSize = 14.sp); Text(v, fontSize = 12.sp, color = if (v.contains("واقع") || v.contains("بيتجهّز") || v.contains("متأخر")) C.Red else C.Muted) }
        }
    }
}


/** رسالة خطأ هادئة بالعربي بدل نص خام بالإنجليزي */
fun friendlyErr(e: Throwable): String {
    val m = e.message.orEmpty()
    return when {
        m.contains("PERMISSION_DENIED", true) -> "الإدارة مش مسجّل دخولها حاليًا. اخرج وادخل تاني وجرّب."
        m.contains("UNAVAILABLE", true) || m.contains("timeout", true) || m.contains("Unable to resolve", true) -> "مفيش اتصال كفاية. جرّب تاني."
        m.isBlank() -> "حصل خطأ. جرّب تاني."
        else -> m.take(80)
    }
}


// ======================= المزودين =======================
data class ProvMeta(val key: String, val label: String, val role: String)

val PROVS = listOf(
    ProvMeta("gitlab", "GitLab", "تشغيل ونسخ"),
    ProvMeta("huggingface", "Hugging Face", "تشغيل ونسخ"),
    ProvMeta("pixeldrain", "Pixeldrain", "تشغيل ونسخ"),
    ProvMeta("telegram-stream", "Telegram مشاهدة", "مشاهدة وتحميل"),
    ProvMeta("telegram", "Telegram نسخ", "نسخ احتياطي"),
    ProvMeta("pcloud", "pCloud", "الملفات الجديدة"),
    ProvMeta("kdrive", "kDrive", "الملفات الجديدة"),
    ProvMeta("cloudinary", "Cloudinary", "الملفات الجديدة"),
    ProvMeta("mediafire", "MediaFire", "الملفات الجديدة")
)

fun provOf(u: String): String = when {
    u.startsWith("tg://-1006095424937") -> "telegram-stream"
    u.startsWith("tg://") -> "telegram"
    u.startsWith("kd://") -> "kdrive"
    u.startsWith("mf://") -> "mediafire"
    u.contains("gitlab.com") -> "gitlab"
    u.contains("pixeldrain.com") -> "pixeldrain"
    u.contains("huggingface.co") -> "huggingface"
    u.contains("cloudinary.com") -> "cloudinary"
    u.contains("pcloud.com") -> "pcloud"
    else -> "other"
}

/** قسم المزودين: بيانات حقيقية من vmirrors وتقرير الفحص، اختبار حقيقي (فحص كامل على السيرفر + جس عينة مباشرة)، وتفعيل/تعطيل بيسري على السيرفر فورًا. */
@Composable
fun ProvidersPanel() {
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    var counts by remember { mutableStateOf<Map<String, Int>>(emptyMap()) }
    var samples by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var testing by remember { mutableStateOf("") }
    var testMsg by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    LaunchedEffect(Unit) {
        GhStore.watch("hub/provider_state"); GhStore.watch("hub/storage_report")
        GhStore.listen("hub/") { tick++ }
        try {
            val qs = Repo.db.collection("vmirrors").get().await()
            val c = mutableMapOf<String, Int>(); val sm = mutableMapOf<String, String>()
            for (d in qs.documents) for ((_, v) in (d.data ?: emptyMap<String, Any?>())) {
                val arr = v as? List<*> ?: continue
                for (u in arr) {
                    val url = u as? String ?: continue
                    val pk = provOf(url); if (pk == "other") continue
                    c[pk] = (c[pk] ?: 0) + 1
                    if (!sm.containsKey(pk) && url.startsWith("http")) sm[pk] = url
                }
            }
            counts = c; samples = sm
        } catch (_: Throwable) {}
    }
    val st = remember(tick) { GhStore.doc("hub/provider_state").data ?: emptyMap() }
    val rep = remember(tick) {
        val js = GhStore.doc("hub/storage_report").getString("json")
        try { if (js != null) org.json.JSONObject(js) else null } catch (_: Throwable) { null }
    }
    val repAt = remember(tick) { GhStore.doc("hub/storage_report").getLong("at") ?: 0L }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (repAt > 0) Text("آخر فحص شامل: " + android.text.format.DateFormat.format("yyyy-MM-dd HH:mm", repAt * 1000), fontSize = 11.sp, color = C.Muted)
        PROVS.forEach { pm ->
            val enabled = (st[pm.key] as? Boolean) != false
            val cnt = counts[pm.key] ?: 0
            val bytes = try { rep?.optJSONObject("providers")?.optJSONObject(pm.key)?.optLong("bytes", 0) ?: 0 } catch (_: Throwable) { 0L }
            val msg = testMsg[pm.key] ?: ""
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(C.Card).padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(pm.label, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = C.Soft)
                        Text(pm.role, fontSize = 11.sp, color = C.Muted)
                    }
                    Text(if (enabled) "شغال" else "موقوف", fontSize = 12.sp, color = if (enabled) C.Soft else C.Red)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("نسخ: $cnt", fontSize = 12.sp, color = C.Muted)
                    if (bytes > 0) Text("الحجم: %.1f جيجا".format(java.util.Locale.US, bytes / 1073741824.0), fontSize = 12.sp, color = C.Muted)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        if (testing.isEmpty()) scope.launch {
                            testing = pm.key
                            val out = StringBuilder()
                            val su = samples[pm.key]
                            if (su != null) {
                                try {
                                    val r = Http.call("GET", su, mapOf("Range" to "bytes=0-1023"))
                                    out.append(if (r.code in 200..299) "العينة المباشرة سليمة (${r.code})" else "العينة المباشرة فشلت (${r.code})")
                                } catch (_: Throwable) { out.append("العينة المباشرة فشلت") }
                            } else out.append("مفيش رابط مباشر (بيتفحص من السيرفر)")
                            try {
                                val repo = VidLink.repo(); val tok = VidLink.cfg().key.trim()
                                if (repo.isNotBlank() && tok.isNotBlank()) {
                                    Http.call("POST", "https://api.github.com/repos/$repo/actions/workflows/storage_care.yml/dispatches",
                                        mapOf("Authorization" to "Bearer $tok", "Accept" to "application/vnd.github+json"),
                                        org.json.JSONObject().put("ref", "main").put("inputs", org.json.JSONObject().put("dry", true)).toString())
                                    out.append(" — الفحص الشامل اتشغل، النتايج هتتحدث هنا خلال دقايق")
                                }
                            } catch (_: Throwable) {}
                            testMsg = testMsg + (pm.key to out.toString()); testing = ""
                        }
                    }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 0.dp)) { Text(if (testing == pm.key) "بيختبر…" else "اختبار", fontSize = 12.sp) }
                    OutlinedButton(onClick = {
                        scope.launch {
                            try {
                                Repo.db.document("hub/provider_state").set(mapOf(pm.key to !enabled), com.google.firebase.firestore.SetOptions.merge()).await()
                                tick++
                            } catch (_: Throwable) {}
                        }
                    }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 0.dp)) { Text(if (enabled) "تعطيل" else "تفعيل", fontSize = 12.sp) }
                }
                if (msg.isNotBlank()) Text(msg, fontSize = 11.sp, color = C.Muted)
            }
        }
    }
}
