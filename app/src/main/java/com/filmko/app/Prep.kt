package com.filmko.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import org.json.JSONObject

/**
 * «التهيئة».
 * اللوحة هي مسار v28 اللي اتجرب على تليفونه: متصفح حقيقي، دوسة «تحميل»، ضغطة مطوّلة 900ms على يمين
 * زرار 1080p في «فائق السرعة»، واللينك بيتاخد بالشكل (mp4/vk) مش بنص ثابت. مفيش jetload خالص.
 * حوالين اللوحة: مفتاح تشغيل/إيقاف، طابور في الخلفية، ونتائج دائمة في results بتفضل بعد ما الوظيفة تتمسح.
 */
@Composable
fun PrepPanel() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val ui = remember { Handler(Looper.getMainLooper()) }
    var logText by remember { mutableStateOf("") }
    var site by remember { mutableStateOf("https://cimanow.cc") }
    var name by remember { mutableStateOf("") }
    var series by remember { mutableStateOf(false) }
    var episode by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var on by remember { mutableStateOf(PrepMaster.on(ctx)) }
    var showSettings by remember { mutableStateOf(false) }
    var links by remember { mutableStateOf<List<String>>(emptyList()) }
    val rows = remember { mutableStateOf<List<PrepResult>>(emptyList()) }

    fun log(s: String) {
        ui.post { logText = (logText + s + "\n").takeLast(6000) }
    }

    fun copy(u: String) {
        try {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("الرابط", u))
        } catch (_: Throwable) {}
        ctx.toast("تم النسخ ✓")
    }

    DisposableEffect(Unit) {
        val reg = PrepResults.query().addSnapshotListener { snap, _ ->
            if (snap != null) {
                rows.value = snap.documents.map { PrepResults.of(it.id, it.data ?: mapOf()) }
            }
        }
        onDispose { try { reg.remove() } catch (_: Throwable) {} }
    }

    val web = remember {
        PrepWeb(ctx) { s -> ui.post { logText = (logText + s + "\n").takeLast(6000) } }
    }

    fun kick(workflow: String, body: JSONObject? = null) {
        val repo = VidLink.repo(); val tok = VidLink.cfg().key.trim()
        if (repo.isBlank() || tok.isBlank()) { log("الدورة مش هتتبعت: إعدادات GitHub ناقصة"); return }
        scope.launch {
            try {
                Http.call("POST", "https://api.github.com/repos/$repo/actions/workflows/$workflow/dispatches",
                    mapOf("Authorization" to "Bearer $tok", "Accept" to "application/vnd.github+json"),
                    (body ?: JSONObject().put("ref", "main")).toString())
                log("الدورة اتبعتت: $workflow")
            } catch (e: Throwable) { log("الدورة ما اتبعتتش: " + (e.message ?: "").take(60)) }
        }
    }

    /** يبعت اللينك اللي اتلقى للدورة (نفس عقد prepjobs القديم) */
    fun kickPrep(found: List<String>) {
        if (found.isEmpty()) { ctx.toast("مفيش لينك يتبعت"); return }
        scope.launch {
            try {
                val jid = prepJobId()
                Repo.db.collection("prepjobs").document(jid).set(
                    mapOf(
                        "state" to "searching",
                        "name" to name.trim(),
                        "site" to site.trim(),
                        "kind" to if (series) "series" else "movie",
                        "episode" to (episode.toIntOrNull() ?: 0),
                        "links" to found,
                        "created" to prepNow(),
                        "approvedAt" to prepNow(),
                    )
                ).await()
                log("المهمة $jid اتكتبت في prepjobs — ببعت الدورة")
                kick("ext_watch.yml")
            } catch (e: Throwable) {
                log("مش قادر أكتب المهمة: " + (e.message ?: "").take(60))
            }
        }
    }

    fun hunt() {
        if (busy) return
        if (name.isBlank()) { ctx.toast("اكتب الاسم"); return }
        busy = true
        links = emptyList()
        val jid = prepJobId()
        val got = ArrayList<String>()
        PrepHunt.onLink = { u -> ui.post { got.add(u) } }
        scope.launch {
            // وظيفة في الطابور: لو الشاشة اتقفلت، الخدمة تكمّل
            try {
                Repo.db.collection("prepjobs").document(jid).set(
                    mapOf(
                        "state" to "searching",
                        "panel" to true,
                        "name" to name.trim(),
                        "site" to site.trim(),
                        "kind" to if (series) "series" else "movie",
                        "episode" to (episode.toIntOrNull() ?: 0),
                        "attempts" to 0L,
                        "stage" to "ui",
                        "created" to prepNow(),
                    )
                ).await()
            } catch (_: Throwable) {}
            try {
                val all = PrepHunt.run(web, site.trim(), listOf(name.trim())) { s -> log(s) }
                val shown = PrepHunt.pick(all)
                val urls = ((if (shown.isNotEmpty()) shown else all).map { it.url } + got)
                    .filter { it.isNotBlank() }.distinct()
                links = urls
                if (urls.isEmpty()) {
                    log("مفيش لينك اتلقى — الخدمة هتحاول تاني في الخلفية")
                } else {
                    var n = 0
                    for (u in urls.take(5)) {
                        val q = all.firstOrNull { it.url == u }?.q ?: 0
                        try {
                            PrepResults.write(jid, name.trim(), if (series) "series" else "movie",
                                0, (episode.toIntOrNull() ?: 0), q, u)
                            n++
                        } catch (_: Throwable) {}
                    }
                    log("النتيجة: $n اتكتبت في results")
                    if (n > 0) prepDeleteJob(jid)
                }
            } catch (e: Throwable) {
                log("وقف: " + (e.message ?: "").take(80))
            }
            PrepHunt.onLink = {}
            busy = false
        }
    }

    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {

        // الطابور ماشي على جلسة الإدارة، مش على توكن مخزّن على الجهاز
        Text(
            "الطابور بيمشي وانت داخل إدارة. بعد إعادة تشغيل الموبايل بيستنى لحد ما تفتح لوحة الإدارة مرة، وبعدها بيكمل لوحده.",
            fontSize = 11.sp, color = C.Muted
        )

        // المفتاح
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(C.Card).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("تشغيل التهيئة", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = C.Soft, modifier = Modifier.weight(1f))
                Switch(checked = on, onCheckedChange = { v ->
                    on = v
                    PrepMaster.set(ctx, v)
                    log(if (v) "المفتاح اتفتح — الطابور والبحث شغالين في الخلفية" else "المفتاح اتقفل — الخدمتين وقفوا والإشعارات اتمسحت")
                })
            }
            Text(
                if (!on) "مقفول — مفيش أي حاجة شغالة ولا مجدولة"
                else "الطابور: " + (if (PrepState.running) (if (PrepState.line.isNotBlank()) PrepState.line else "شغال") else "بيبدأ") +
                    " — البحث: " + DeviceMode.status.collectAsState().value,
                fontSize = 11.sp, color = C.Muted
            )
            TextButton(onClick = { showSettings = !showSettings }) {
                Text(if (showSettings) "إخفاء إعدادات الخلفية" else "إعدادات الخلفية (سامسونج)")
            }
            if (showSettings) PrepBgSettings(ctx)
        }

        // المدخلات
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(C.Card).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("طلب جديد", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = C.Soft)
            OutlinedTextField(value = site, onValueChange = { site = it }, label = { Text("الموقع") },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("اسم الفيلم أو المسلسل") },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { series = false }) {
                    Text("فيلم", fontWeight = if (!series) FontWeight.Bold else FontWeight.Normal)
                }
                TextButton(onClick = { series = true }) {
                    Text("مسلسل", fontWeight = if (series) FontWeight.Bold else FontWeight.Normal)
                }
                if (series) {
                    OutlinedTextField(
                        value = episode, onValueChange = { episode = it.filter { c -> c.isDigit() }.take(4) },
                        label = { Text("الحلقة") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = { hunt() }, enabled = !busy && on) {
                    Text(if (busy) "شغال…" else "هات اللينك")
                }
                TextButton(onClick = { kickPrep(links) }, enabled = links.isNotEmpty()) { Text("كمّل للدورة") }
            }
            if (!on) Text("شغّل المفتاح الأول", fontSize = 11.sp, color = C.Muted)
        }

        // اللوحة (v28)
        Box(Modifier.fillMaxWidth().height(340.dp)) {
            AndroidView(factory = { web.create() }, modifier = Modifier.fillMaxSize())
        }

        Text(logText.takeLast(1500), fontSize = 11.sp, color = C.Muted)

        // السجل الدائم
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(C.Card).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text("النتائج", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = C.Soft)
            if (rows.value.isEmpty()) Text("لسه مفيش نتايج", fontSize = 11.sp, color = C.Muted)
            rows.value.take(40).forEach { r ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(r.title, fontSize = 13.sp, color = C.Soft)
                        if (r.sub.isNotBlank()) Text(r.sub, fontSize = 11.sp, color = C.Muted)
                        Text(r.url, fontSize = 10.sp, color = C.Muted)
                    }
                    TextButton(onClick = { copy(r.url) }) { Text("نسخ") }
                }
            }
        }
    }
}

/** إعدادات الخلفية: استثناء البطارية + تعليمات سامسونج + لينكات الإعدادات */
@Composable
private fun PrepBgSettings(ctx: Context) {
    val pm = ctx.packageManager
    val pkg = ctx.packageName
    fun open(i: Intent) { try { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Throwable) { ctx.toast("مش قادر أفتح الإعداد") } }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val exempt = try {
            (pm.getPackageInfo(pkg, 0).applicationInfo?.let { true } == true) &&
                run {
                    val p = ctx.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
                    p.isIgnoringBatteryOptimizations(pkg)
                }
        } catch (_: Throwable) { false }
        Text(if (exempt) "البطارية: مستثنى ✓" else "البطارية: لسه محتاج استثناء", fontSize = 12.sp, color = C.Soft)
        if (!exempt) {
            TextButton(onClick = {
                open(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$pkg")))
            }) { Text("اسمح بالتشغيل في الخلفية") }
        }
        TextButton(onClick = {
            open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg")))
        }) { Text("إعدادات التطبيق (البطارية)") }
        TextButton(onClick = { open(Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS)) }) { Text("موفّر البطارية") }
        Text(
            "على سامسونج: الإعدادات ← العناية بالجهاز ← البطارية ← حدود استخدام الخلفية: شيل التطبيق من «التطبيقات النائمة» " +
                "وضيفه في «التطبيقات اللي مش بتنم»، وخلي «البطارية» على «بلا قيود».",
            fontSize = 11.sp, color = C.Muted
        )
    }
}
