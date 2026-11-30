package com.filmko.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

private val WARN = Color(0xFFFFC857)

private fun copyTxt(ctx: Context, text: String) {
    try {
        (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("filmko", text))
        ctx.toast("اتنسخ")
    } catch (_: Throwable) { ctx.toast("تعذر النسخ") }
}

/** شريط رسائل الحارس: المشاكل المهمة بس (اتحلّت لوحدها أو محتاجة حاجة منك) */
@Composable
fun GuardBanner() {
    val ns by SysGuard.notices.collectAsState()
    var hidden by remember { mutableStateOf("") }
    val bad = ns.filter { it.level == 2 }
    val sig = bad.joinToString("|") { it.text }
    if (bad.isEmpty() || sig == hidden) return
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).background(C.Card, RoundedCornerShape(12.dp)).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        for (n in bad.take(2)) Text("⚠ " + n.text, fontSize = 12.sp, color = C.Red)
        if (bad.size > 2) Text("و${bad.size - 2} رسائل تانية في النظام ← الحالة", fontSize = 11.sp, color = C.Muted)
        TextButton(onClick = { hidden = sig }) { Text("تمام", fontSize = 12.sp) }
    }
}

@Composable
private fun PointCard(p: SysGuard.Pt) {
    val col = when (p.level) { 0 -> C.Green; 1 -> WARN; else -> C.Red }
    val mark = when (p.level) { 0 -> "✓ سليم"; 1 -> "⚠ تنبيه"; else -> "✗ مشكلة" }
    Column(
        Modifier.fillMaxWidth().background(C.Card, RoundedCornerShape(14.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(p.title, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = C.Soft)
            Text(mark, color = col, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
        if (p.usedFor.isNotBlank()) Text("بيستخدم في: " + p.usedFor, color = C.Muted, fontSize = 11.sp)
        Text("الحالي: " + p.current, color = C.Soft, fontSize = 12.sp)
        Text("البديل: " + p.alt, color = C.Soft, fontSize = 12.sp)
        if (p.note.isNotBlank()) Text(p.note, color = col, fontSize = 12.sp)
    }
}

@Composable
private fun FormBox(title: String, open: Boolean, onToggle: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(C.Card, RoundedCornerShape(14.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        GhostButton((if (open) "▲ " else "▼ ") + title, onToggle, Modifier.fillMaxWidth())
        if (open) content()
    }
}

@Composable
private fun MsgText(msg: String) {
    if (msg.isNotBlank()) Text(msg, fontSize = 12.sp, color = if (msg.startsWith("✓")) C.Green else if (msg.startsWith("✗")) C.Red else C.Soft)
}

@Composable
private fun FirebaseForm() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    Text("اعمل مشروع Firebase جديد (Firestore + Authentication ← Anonymous)، نزّل google-services.json، والصق محتواه هنا. التطبيق بيتحقق ويضيفه بديل ويحوّل له لوحده لو الأساسي وقع.", color = C.Muted, fontSize = 12.sp)
    GhostButton("إنشاء سريع: فتح Firebase", { ctx.openUrl("https://console.firebase.google.com/") }, Modifier.fillMaxWidth())
    Field("محتوى google-services.json", text, { text = it }, lines = 5)
    BrandButton(if (busy) "جاري التحقق…" else "تحقق وإضافة كبديل", {
        if (!busy) {
            busy = true
            scope.launch {
                msg = try { SysAdd.firebase(ctx, text) } catch (e: Exception) { "✗ " + (e.message ?: "تعذر") }
                if (msg.startsWith("✓")) text = ""
                busy = false
            }
        }
    }, Modifier.fillMaxWidth(), enabled = !busy)
    MsgText(msg)
}

@Composable
private fun TokenForm() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var svc by remember { mutableStateOf(Sources.VIDEO) }
    var name by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var repo by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    Text("اعمل توكن classic بصلاحيات repo وworkflow، والصقه هنا. التطبيق بيتحقق منه وبيضيفه بديل، ولو الأساسي وقع بيتبدّل لوحده.", color = C.Muted, fontSize = 12.sp)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (svc == Sources.VIDEO) BrandButton("رفع الأفلام", { svc = Sources.VIDEO }, Modifier.weight(1f)) else GhostButton("رفع الأفلام", { svc = Sources.VIDEO }, Modifier.weight(1f))
        if (svc == Sources.BACKUP) BrandButton("نسخ احتياطي", { svc = Sources.BACKUP }, Modifier.weight(1f)) else GhostButton("نسخ احتياطي", { svc = Sources.BACKUP }, Modifier.weight(1f))
    }
    GhostButton("إنشاء سريع: فتح صفحة التوكن", { ctx.openUrl("https://github.com/settings/tokens/new?scopes=repo,workflow&description=filmko") }, Modifier.fillMaxWidth())
    GhostButton("نسخ الصلاحيات المطلوبة", { copyTxt(ctx, "repo, workflow") }, Modifier.fillMaxWidth())
    Field("اسم البديل (اختياري)", name, { name = it })
    Field("التوكن", token, { token = it.trim() }, secret = true)
    if (svc == Sources.VIDEO) Field("المستودع owner/repo (فاضي = نفس الأساسي)", repo, { repo = it.trim() })
    BrandButton(if (busy) "جاري التحقق…" else "تحقق وإضافة كبديل", {
        if (!busy) {
            busy = true
            scope.launch {
                msg = try { SysAdd.token(svc, name, token, repo) } catch (e: Exception) { "✗ " + (e.message ?: "تعذر") }
                if (msg.startsWith("✓")) { token = ""; name = ""; repo = "" }
                busy = false
            }
        }
    }, Modifier.fillMaxWidth(), enabled = !busy)
    MsgText(msg)
}

@Composable
private fun DomainForm() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var host by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    Text("اكتب الدومين (مثال: go.example.com). التطبيق بيجهّز موقعه على GitHub Pages، وبعدها انسخ سجلات الـDNS والصقها عند مزوّد الدومين (Cloudflare أو غيره) واضغط تحقق. الدومين بيتضاف بديل، والحارس بيبدّل له لوحده لو الحالي وقع.", color = C.Muted, fontSize = 12.sp)
    Field("الدومين", host, { host = it.trim() })
    BrandButton(if (busy) "جاري التنفيذ…" else "تحقق وإضافة", {
        if (!busy) { busy = true; scope.launch { msg = try { SysAdd.domain(host) } catch (e: Exception) { "✗ " + (e.message ?: "تعذر") }; busy = false } }
    }, Modifier.fillMaxWidth(), enabled = !busy)
    GhostButton("نسخ سجلات DNS", {
        val h = Domains.normalize(host)
        val d = Domains.list().firstOrNull { it.host == h }
        if (d == null) ctx.toast("ضيف الدومين الأول") else copyTxt(ctx, Domains.dnsRecordsText(d))
    }, Modifier.fillMaxWidth())
    GhostButton("تحقق من الدومين", {
        if (!busy) { busy = true; scope.launch { msg = try { SysAdd.domainCheck(host) } catch (e: Exception) { "✗ " + (e.message ?: "تعذر") }; busy = false } }
    }, Modifier.fillMaxWidth(), enabled = !busy)
    MsgText(msg)
}

@Composable
private fun MirrorForm() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var repo by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    Text("مرآة للأفلام المشفّرة على حساب GitHub تاني بتاعك (مستودع + توكن بصلاحية repo). التطبيق بيتحقق وبيضيفها، والتشغيل بيبدّل لها لوحده لو الأساسي وقع.", color = C.Muted, fontSize = 12.sp)
    GhostButton("إنشاء سريع: مستودع جديد", { ctx.openUrl("https://github.com/new") }, Modifier.fillMaxWidth())
    Field("المستودع owner/repo", repo, { repo = it.trim() })
    Field("التوكن", token, { token = it.trim() }, secret = true)
    BrandButton(if (busy) "جاري التحقق…" else "تحقق وإضافة", {
        if (!busy) {
            busy = true
            scope.launch {
                msg = try { SysAdd.mirror(repo, token) } catch (e: Exception) { "✗ " + (e.message ?: "تعذر") }
                if (msg.startsWith("✓")) token = ""
                busy = false
            }
        }
    }, Modifier.fillMaxWidth(), enabled = !busy)
    MsgText(msg)
}

/** النظام ← الحالة: كل نقطة (الحالي، البديل، بيستخدم في إيه) + رسائل الحارس + نماذج «تحقق وإضافة» */
@Composable
fun SysOverview() {
    val scope = rememberCoroutineScope()
    val pts by SysGuard.points.collectAsState()
    val notices by SysGuard.notices.collectAsState()
    val last by SysGuard.lastRun.collectAsState()
    val running by SysGuard.running.collectAsState()
    var open by remember { mutableStateOf("") }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("حالة النظام", fontWeight = FontWeight.Bold, fontSize = 16.sp)
        Text("الفحص تلقائي كل دقيقة طول ما لوحة الإدارة مفتوحة. لو حاجة وقعت الحارس بيبدّل للبديل لوحده وبيكتبلك المطلوب. كل حاجة بتتسجل في «السجل الكامل».", color = C.Muted, fontSize = 12.sp)
        BrandButton(if (running) "جاري الفحص…" else "فحص الآن", { scope.launch { SysGuard.fastCheck() } }, Modifier.fillMaxWidth(), enabled = !running)
        if (last > 0) Text("آخر فحص: " + fmtDate(last), color = C.Muted, fontSize = 11.sp)
        else Text("لسه مفيش فحص، ثواني…", color = C.Muted, fontSize = 11.sp)
        CloudCard()

        val todo = notices.filter { it.level >= 1 }.sortedByDescending { it.level }
        if (todo.isNotEmpty()) {
            Text("رسائل الحارس", fontWeight = FontWeight.Bold, fontSize = 14.sp)
            for (n in todo) Text((if (n.level == 2) "✗ " else "⚠ ") + n.text, color = if (n.level == 2) C.Red else WARN, fontSize = 12.sp)
        }
        for (p in pts) PointCard(p)

        Text("تحقق وإضافة (بديل جديد)", fontWeight = FontWeight.Bold, fontSize = 14.sp)
        FormBox("قاعدة Firebase", open == "fb", { open = if (open == "fb") "" else "fb" }) { FirebaseForm() }
        FormBox("توكن GitHub", open == "tok", { open = if (open == "tok") "" else "tok" }) { TokenForm() }
        FormBox("دومين الـQR", open == "dom", { open = if (open == "dom") "" else "dom" }) { DomainForm() }
        FormBox("مرآة الرفع", open == "mir", { open = if (open == "mir") "" else "mir" }) { MirrorForm() }
    }
}
