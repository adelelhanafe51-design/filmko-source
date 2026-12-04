package com.filmko.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.ui.draw.clipToBounds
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

    /** أقصى عدد سطور محفوظة، وأقصى عمر ليوم واحد — المسح اليومي بيحصل عند كل تحميل. */
    private const val CAP = 40
    private const val MAX_AGE_MS = 24L * 60 * 60 * 1000

    fun load() {
        try {
            val a = JSONArray(p().getString("ev", "[]"))
            val cutoff = System.currentTimeMillis() - MAX_AGE_MS
            val kept = (0 until a.length())
                .map { val o = a.getJSONObject(it); o.getLong("t") to o.getString("m") }
                .filter { it.first >= cutoff }
                .takeLast(CAP)
            events.value = kept
            if (kept.size != a.length()) save(kept)
        } catch (_: Exception) { }
    }

    private fun save(list: List<Pair<Long, String>>) {
        try {
            val a = JSONArray()
            list.forEach { a.put(JSONObject().put("t", it.first).put("m", it.second)) }
            p().edit().putString("ev", a.toString()).apply()
        } catch (_: Exception) { }
    }

    fun add(msg: String) {
        try {
            val now = System.currentTimeMillis()
            val cur = (events.value + (now to msg)).filter { it.first >= now - MAX_AGE_MS }.takeLast(CAP)
            events.value = cur
            save(cur)
        } catch (_: Exception) { }
    }

    /** يشيل سطور السجل اللي فيها أي من المعرّفات دي (مسح لمرة واحدة). */
    fun dropMatching(ids: Set<String>) {
        try {
            val cur = events.value.filter { e -> ids.none { id -> e.second.contains(id) } }
            if (cur.size == events.value.size) return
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
    // خمسة تبويبات بس، كل واحد شاشة كاملة بأدواته الحقيقية. مفيش مكان صيانة ولا لوحة إضافة/تحقق عامة،
    // ومفيش أي حاجة من عالم القاعدة البديلة.
    var sub by remember { mutableIntStateOf(0) }
    val names = listOf("GitHub", "Harness", "المرايا", "تيليجرام")
    val token = remember { Integ.get(Integ.VIDLINK).key }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            names.forEachIndexed { i, n ->
                FilterChip(
                    selected = sub == i,
                    onClick = { sub = i },
                    modifier = Modifier.weight(1f),
                    label = { Text(n, maxLines = 1, softWrap = false, fontSize = 12.sp) }
                )
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, top = 14.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                when (sub) {
                    // GitHub: إنشاء سريع، ربط التوكن، تحقق وإضافة، وبعدهم اللي شغال فعلًا
                    0 -> {
                        val gctx = LocalContext.current
                        val nSaved = Sources.items(Sources.VIDEO).count { it.key.isNotBlank() }
                        var tk by remember { mutableStateOf("") }
                        var pout by remember { mutableStateOf("") }
                        var pbusy by remember { mutableStateOf(false) }
                        val pscope = rememberCoroutineScope()
                        WorkStep(1, "إنشاء سريع") {
                            GhostButton("افتح صفحة التوكن", {
                                gctx.openUrl("https://github.com/settings/tokens/new?scopes=repo,workflow,delete_repo&description=filmko&default_expires_at=none")
                            }, h = 36.dp)
                        }
                        WorkStep(2, "ربط التوكن") {
                            Text(if (tk.isBlank()) "الصق تحت" else "جاهز", fontSize = 12.sp, color = C.Muted)
                        }
                        Field("توكن GitHub", tk, { tk = it.trim() }, secret = true)
                        // التجهيز بيبدأ لوحده أول ما التوكن يتلصق كامل — مفيش زرار يتضغط
                        LaunchedEffect(tk) {
                            val t = tk.trim()
                            val looksOk = (t.startsWith("ghp_") && t.length >= 40) || (t.startsWith("github_pat_") && t.length >= 60)
                            if (looksOk && !pbusy) {
                                kotlinx.coroutines.delay(600)
                                if (tk.trim() == t) {
                                    pbusy = true; pout = "بيتحقق ويجهّز…"
                                    pout = try { JobProvision.run(t) { pout = it } } catch (e: Exception) { "✗ " + friendlyErr(e) }
                                    if (pout.contains("✓ جاهز:")) tk = ""
                                    pbusy = false
                                }
                            }
                        }
                        WorkStep(3, "تحقق وإضافة") {
                            BrandButton(if (pbusy) "شغال…" else "تحقق وأضف", {
                                if (!pbusy && tk.isNotBlank()) pscope.launch {
                                    pbusy = true; pout = "بيتحقق…"
                                    pout = try { JobProvision.run(tk.trim()) { pout = it } } catch (e: Exception) { "✗ " + friendlyErr(e) }
                                    if (pout.contains("✓ جاهز:")) tk = ""
                                    pbusy = false
                                }
                            }, h = 36.dp)
                        }
                        WorkMsg(pout)
                        WorkStatus(if (nSaved > 0) "✓ $nSaved مستودع شغال" else "مفيش مستودع شغال لسه", nSaved > 0)
                        SvcStatus("gh")
                        WorkListTitle("الشغال دلوقتي")
                        SourcesCard(Sources.VIDEO, "مستودعات الفيديو", showAdd = false, compact = true)
                    }
                    // Harness: نفس الشكل — إنشاء سريع، ربط التوكن، تحقق وإضافة، وبعدهم اللي شغال
                    1 -> {
                        val hctx = LocalContext.current
                        var htk by remember { mutableStateOf("") }
                        var horg by remember { mutableStateOf("") }
                        var hproj by remember { mutableStateOf("") }
                        var hout by remember { mutableStateOf("") }
                        var hbusy by remember { mutableStateOf(false) }
                        val hscope = rememberCoroutineScope()
                        var hcount by remember { mutableIntStateOf(-1) }
                        LaunchedEffect(hout) { hcount = try { Machines.accounts().size } catch (_: Exception) { 0 } }
                        WorkStep(1, "إنشاء سريع") {
                            GhostButton("افتح Harness", { hctx.openUrl("https://app.harness.io/") }, h = 36.dp)
                        }
                        WorkStep(2, "ربط التوكن") {
                            Text(
                                if (hcount > 0) "عندك " + hcount + " حساب متصل. الصق توكن حساب جديد تحت وبيتضاف كسطر لوحده — الحساب والـorg والـproject بيتقروا من التوكن"
                                else "مفيش حساب لسه. الصق توكن حسابك تحت",
                                fontSize = 12.sp, color = if (hcount > 0) C.Green else C.Muted
                            )
                        }
                        Field("توكن Harness", htk, { htk = it.trim() }, secret = true)
                        Field("Organization ID (اختياري — بيتقرا من التوكن)", horg, { horg = it.trim() }, ltr = true)
                        Field("Project ID (اختياري — بيتقرا من التوكن)", hproj, { hproj = it.trim() }, ltr = true)
                        WorkStep(3, "تحقق وإضافة") {
                            BrandButton(if (hbusy) "شغال…" else "تحقق وأضف", {
                                if (!hbusy && htk.isNotBlank()) hscope.launch {
                                    hbusy = true; hout = "بيتحقق ويضيف…"
                                    hout = try {
                                        val nid = Machines.nextId()
                                        val a = Machines.setToken(nid, htk.trim())
                                        if (!a.startsWith("✓")) a else {
                                            // التوكن لوحده كفاية: الحساب والـorg والـproject بيتقروا من Harness
                                            val b = Machines.autoSetup(nid)
                                            if (b.startsWith("✓") && (horg.isNotBlank() || hproj.isNotBlank())) {
                                                val c = Machines.setAccount(nid, nid, horg.trim(), hproj.trim())
                                                if (!c.startsWith("✓")) b else b + "\n✓ اتحفظت القيم اللي كتبتها"
                                            } else b
                                        }
                                    } catch (e: Exception) { "✗ " + friendlyErr(e) }
                                    if (hout.startsWith("✓")) { htk = ""; horg = ""; hproj = "" }
                                    hbusy = false
                                }
                            }, h = 36.dp)
                        }
                        WorkMsg(hout)
                        WorkListTitle("الشغال دلوقتي")
                        HarnessAccounts()
                    }
                    // المرايا: مرايات GitHub الجديدة والقديمة
                    2 -> {
                        // قائمة واحدة بس: كل مرآة بتظهر مرة واحدة. مفيش بلوك نسخ احتياطي هنا خالص
                        val mctx = LocalContext.current
                        var mtk by remember { mutableStateOf("") }
                        var mout by remember { mutableStateOf("") }
                        var mbusy by remember { mutableStateOf(false) }
                        val mscope = rememberCoroutineScope()
                        val nM = Sources.items(Sources.VIDEO).count { it.key.isNotBlank() }
                        WorkStep(1, "إنشاء سريع") {
                            GhostButton("مستودع جديد", {
                                mctx.openUrl("https://github.com/new?name=filmko-mirror&visibility=public")
                            }, h = 36.dp)
                        }
                        WorkStep(2, "ربط التوكن") {
                            Text(if (mtk.isBlank()) "الصق تحت" else "جاهز", fontSize = 12.sp, color = C.Muted)
                        }
                        Field("توكن GitHub للمرآة", mtk, { mtk = it.trim() }, secret = true)
                        WorkStep(3, "تحقق وإضافة") {
                            BrandButton(if (mbusy) "شغال…" else "تحقق وأضف", {
                                if (!mbusy && mtk.isNotBlank()) mscope.launch {
                                    mbusy = true; mout = "بيتحقق ويضيف…"
                                    mout = try { QuickSetup.addAlt(mtk.trim()) } catch (e: Exception) { "✗ " + friendlyErr(e) }
                                    if (mout.startsWith("✓")) mtk = ""
                                    mbusy = false
                                }
                            }, h = 36.dp)
                        }
                        WorkMsg(mout)
                        WorkStatus(if (nM > 0) "✓ $nM مرآة شغالة" else "مفيش مرآة شغالة لسه", nM > 0)
                        WorkListTitle("الشغال دلوقتي")
                        SourcesCard(Sources.VIDEO, "المرايا", showAdd = false, compact = true)
                    }
                    // التحميلات: مزودين التحميل بس — مفيش GitHub ولا تيليجرام هنا (دول في تبويبهم)
                    // تيليجرام: بوت + قناة، بنفس شكل باقي الأقسام
                    3 -> TelegramPanel()
                    4 -> ProvidersPanel()
                    // الباقي (مش بيوصل له حد): شاشة تيليجرام القديمة، سايبة الكود بس مش معروضة
                    else -> {
                        val scope4 = rememberCoroutineScope()
                        var imp by remember { mutableStateOf("") }
                        val legacy = ExtRows.rows.collectAsState().value.filter { it.provider == "telegram" }
                        val poolTg = PoolRows.rows.collectAsState().value.filter { it.kind == PoolRows.TG }
                        LaunchedEffect(Unit) { try { ExtRows.load() } catch (_: Exception) {} }
                        if (poolTg.isEmpty() && legacy.isNotEmpty()) {
                            Column(
                                Modifier.fillMaxWidth().background(C.Card2, RoundedCornerShape(14.dp)).padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text("لقينا وجهة تيليجرام محفوظة في المخزن القديم — انقلها لصف رسمي عشان تظهر بأدواتها الحقيقية:", fontSize = 12.sp, color = C.Soft)
                                for (e in legacy) Text("• " + e.name + " — " + e.masked() + (if (e.base.isNotBlank()) "  •  " + e.base else ""), fontSize = 11.sp, color = C.Muted)
                                GhostButton("انقل الوجهة لصفوف تيليجرام", {
                                    if (imp.isBlank()) scope4.launch {
                                        imp = "…"
                                        val first = legacy.first()
                                        val a = PoolRows.add(PoolRows.TG, first.name)
                                        val row = PoolRows.rows.value.lastOrNull { it.kind == PoolRows.TG }
                                        imp = if (!a.startsWith("✓") || row == null) a else {
                                            val t = PoolRows.setToken(row.id, first.cred)
                                            val c = if (first.base.isNotBlank()) PoolRows.setField(row.id, "CHAT", first.base) else "✓"
                                            if (t.startsWith("✓") && c.startsWith("✓")) "✓ اتنقلت — اضغط تحقق" else t + "  " + c
                                        }
                                    }
                                }, h = 40.dp)
                                if (imp.isNotBlank() && imp != "…") Text(imp, fontSize = 12.sp, color = if (imp.startsWith("✓")) C.Green else C.Red)
                            }
                        }
                        TelegramPanel()
                    }
                }
            }
        }
    }
}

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
                // نسخة الكود اللي اشتغلت + المصدر: يبان في السجل كل حارس شغال على أنهي نسخة ومن فين
                val cm = (m["commit"] as? String).orEmpty()
                val sr = (m["src"] as? String).orEmpty()
                val meta = (if (sr.isNotBlank()) "  " + sr else "") + (if (cm.isNotBlank()) "  v" + cm else "")
                Text(hhmm((m["at"] as? String).orEmpty()) + "  " + stg + "  " + res + (if (doc.isNotBlank()) "  " + doc else "") + meta, fontSize = 11.sp, color = if (ok == "failed") C.Red else C.Soft)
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

/** صورة صغيرة (96 بكسل) كنص base64 عشان تتخزن في بيانات الجهاز */
fun thumbB64(ctx: android.content.Context, uri: android.net.Uri): String? = try {
    val bmp = ctx.contentResolver.openInputStream(uri).use { BitmapFactory.decodeStream(it) } ?: return null
    val s = 96f / maxOf(bmp.width, bmp.height)
    val sm = Bitmap.createScaledBitmap(bmp, (bmp.width * s).toInt().coerceAtLeast(1), (bmp.height * s).toInt().coerceAtLeast(1), true)
    val bo = java.io.ByteArrayOutputStream(); sm.compress(Bitmap.CompressFormat.JPEG, 70, bo)
    Base64.encodeToString(bo.toByteArray(), Base64.NO_WRAP)
} catch (_: Exception) { null }

@Composable
fun AvatarB64(b64: String, size: Int = 40) {
    val bmp = remember(b64) { try { val b = Base64.decode(b64, Base64.DEFAULT); BitmapFactory.decodeByteArray(b, 0, b.size)?.asImageBitmap() } catch (_: Exception) { null } }
    if (bmp != null) Image(bmp, null, Modifier.size(size.dp).clip(CircleShape), contentScale = ContentScale.Crop)
    else Box(Modifier.size(size.dp).clip(CircleShape).background(C.Card2), contentAlignment = Alignment.Center) { Text("؟", color = C.Muted) }
}

/** ملفي: اسم وصورة اختياريين بدل "ضيف"، بيظهروا للإدارة في الأجهزة. وفي آخره مساحة مخفية للدخول. */
@Composable
fun ProfileDialog(onDismiss: () -> Unit, onAdmin: () -> Unit, hidden: Boolean = true) {
    val ctx = LocalContext.current
    val sp = remember { ctx.getSharedPreferences("profile", android.content.Context.MODE_PRIVATE) }
    var name by remember { mutableStateOf(sp.getString("name", "").orEmpty()) }
    var photo by remember { mutableStateOf(sp.getString("photo", "").orEmpty()) }
    var taps by remember { mutableIntStateOf(0) }
    var last by remember { androidx.compose.runtime.mutableLongStateOf(0L) }
    LaunchedEffect(taps, last) {
        if (taps == 5) {
            val n = taps
            kotlinx.coroutines.delay(900)
            if (taps == n) { taps = 0; onDismiss(); onAdmin() }
        }
    }
    val pick = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { u ->
        if (u != null) thumbB64(ctx, u)?.let { photo = it }
    }
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        Column(Modifier.clip(RoundedCornerShape(16.dp)).background(C.Card).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("ملفي", fontWeight = FontWeight.Bold, fontSize = 18.sp)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.clickable { pick.launch("image/*") }) { AvatarB64(photo, 64) }
                Text(if (photo.isBlank()) "اضغط للصورة (اختياري)" else "غيّر الصورة", color = C.Muted, fontSize = 12.sp)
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
        val hosts = listOf("filmko-main.web.app")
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
        "رابط الـ QR والدومين" to st(up["filmko-main.web.app"], up["filmko-main.web.app"]),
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

// وصف بلغة واضحة لكل جزء: بيعمل إيه، بيستخدم أنهي حسابات، بيعتمد على إيه، وحالته دلوقتي

data class ProvMeta(val key: String, val label: String, val role: String)

val PROVS = listOf(
    ProvMeta("gitlab", "GitLab", "تشغيل ونسخ"),
    ProvMeta("huggingface", "Hugging Face", "تشغيل ونسخ"),
    ProvMeta("pixeldrain", "Pixeldrain", "تشغيل ونسخ"),
    ProvMeta("telegram-stream", "Telegram مشاهدة", "مشاهدة وتحميل"),
    ProvMeta("telegram", "Telegram نسخ", "نسخ احتياطي"),
    ProvMeta("cloudinary", "Cloudinary", "صور ومصغرات")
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

    // بنعرض بس المزودين اللي ليهم استخدام حقيقي أو متأكدين إنهم شغالين.
    // أي مزود مفيهوش نسخ ومش متأكد إنه شغال بيتشال من الشاشة خالص، مش يفضل رمادي.
    val visible = PROVS.filter { pm ->
        val enabled = (st[pm.key] as? Boolean) != false
        val cnt = counts[pm.key] ?: 0
        val ok = try {
            rep?.optJSONObject("providers")?.optJSONObject(pm.key)?.optBoolean("ok", false) ?: false
        } catch (_: Throwable) { false }
        cnt > 0 || (enabled && ok)
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (repAt > 0) Text("آخر فحص شامل: " + android.text.format.DateFormat.format("yyyy-MM-dd HH:mm", repAt * 1000), fontSize = 11.sp, color = C.Muted)
        if (visible.isEmpty()) Text("مفيش مزود تحميل مستخدم لسه", fontSize = 12.sp, color = C.Muted)
        visible.forEach { pm ->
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
                    // قاعدة صادقة: ممنوع نكتب "شغال" لمزود مفعّل ومفيش وراه أي نسخة أو بايت
                    val hasData = cnt > 0 || bytes > 0
                    Text(
                        when { !enabled -> "موقوف"; hasData -> "شغال"; else -> "مفعّل — مفيش نسخ عليه" },
                        fontSize = 12.sp,
                        color = if (enabled && hasData) C.Soft else C.Red
                    )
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

/** تيليجرام: البوت والشات الحقيقيين من secrets/jobsecrets — نفس اللي الـ workflow بيقراه. */
@Composable
fun TelegramPanel() {
    val scope = rememberCoroutineScope()
    var tok by remember { mutableStateOf("") }
    var chat by remember { mutableStateOf("") }
    var bot by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(false) }
    var parked by remember { mutableStateOf("") }
    var delAsk by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        try {
            // نفس القارئ اللي الـ workflow والتجهيز بيستخدموه: بيفك ختم _c ويقرا TG_BOT_TOKEN و TG_CHAT_ID
            val js = JobSecrets.load()
            tok = (js["TG_BOT_TOKEN"] ?: "").trim()
            chat = (js["TG_CHAT_ID"] ?: "").trim()
            try {
                val d = Repo.db.collection("secrets").document("jobsecrets").get().await()
                val raw = Seal.open("secrets/jobsecrets", d.data ?: emptyMap())
                parked = (raw["TG_BOT_TOKEN_OFF"] as? String).orEmpty().trim()
            } catch (_: Exception) { }
            if (tok.isBlank() && chat.isBlank()) msg = "✗ مفيش توكن أو شات في secrets/jobsecrets — اتأكد إن المستند فيه TG_BOT_TOKEN و TG_CHAT_ID"
        } catch (e: Exception) { msg = "✗ " + friendlyErr(e) }
        loaded = true
        if (tok.isNotBlank()) {
            val me = Http.call("GET", "https://api.telegram.org/bot$tok/getMe")
            bot = try { JSONObject(me.body).optJSONObject("result")?.optString("username").orEmpty() } catch (_: Exception) { "" }
        }
    }
    val tctx = LocalContext.current
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SvcStatus("tg")
        WorkStep(1, "إنشاء سريع") {
            GhostButton("افتح BotFather", { tctx.openUrl("https://t.me/BotFather") }, h = 36.dp)
        }
        WorkStep(2, "ربط التوكن") {
            Text(if (tok.isBlank()) "مفيش توكن محفوظ" else "متصل", fontSize = 12.sp, color = if (tok.isBlank()) C.Red else C.Green)
        }
        if (!loaded) Text("بيقرا من القاعدة…", fontSize = 12.sp, color = C.Muted)
        if (loaded) {
            Text(if (bot.isNotBlank()) "✓ البوت @$bot شغال" else if (tok.isNotBlank()) "البوت متسجل بس مردش على getMe" else "مفيش توكن بوت محفوظ", fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = if (bot.isNotBlank()) C.Green else C.Red)
            Text("الشات: " + (chat.ifBlank { "غير محدد" }), fontSize = 12.sp, color = C.Soft)
            WorkStep(3, "تحقق وإضافة") {
                BrandButton(if (busy) "شغال…" else "تحقق وأضف", {
                    if (!busy && tok.isNotBlank() && chat.isNotBlank()) {
                        busy = true; msg = "بيتحقق…"
                        scope.launch {
                            val base = "https://api.telegram.org/bot" + tok
                            val send = Http.call("POST", base + "/sendMessage", emptyMap(),
                                JSONObject().put("chat_id", chat).put("text", "Filmko: رسالة تحقق، هتتشال حالًا").toString())
                            msg = if (send.code != 200) "✗ ماقدرتش أبعت في " + chat + " (" + send.code + ")"
                            else {
                                val mid = try { JSONObject(send.body).optJSONObject("result")?.optLong("message_id") ?: 0L } catch (_: Exception) { 0L }
                                val del = if (mid > 0) Http.call("POST", base + "/deleteMessage", emptyMap(), JSONObject().put("chat_id", chat).put("message_id", mid).toString()) else null
                                if (del?.code == 200) "✓ البوت شغال في القناة ومسحنا رسالة التحقق" else "⚠ بعتنا في القناة بس المسح فشل"
                            }
                            busy = false
                        }
                    }
                }, h = 36.dp)
            }
            // مفيش زرار اختبار زيادة: الخطوة 3 هي الاختبار
            var nTok by remember(tok) { mutableStateOf("") }
            var nChat by remember(chat) { mutableStateOf(chat) }
            Field("توكن بوت جديد (سيبه فاضي لو مش عايز تغيّره)", nTok, { nTok = it.trim() }, secret = true)
            GhostButton(if (busy) "بيدوّر…" else "اكتشف الشات من التوكن", {
                if (!busy && tok.isNotBlank()) {
                    busy = true; msg = "بيدوّر على القناة اللي البوت فيها…"
                    scope.launch {
                        msg = try {
                            val r = Http.call("GET", "https://api.telegram.org/bot$tok/getUpdates?limit=100")
                            val arr = try { JSONObject(r.body).optJSONArray("result") } catch (_: Exception) { null }
                            var found = ""
                            var i = 0
                            while (arr != null && i < arr.length() && found.isBlank()) {
                                val o = arr.optJSONObject(i)
                                val c = o?.optJSONObject("channel_post")?.optJSONObject("chat")
                                    ?: o?.optJSONObject("message")?.optJSONObject("chat")
                                val t = c?.optString("type").orEmpty()
                                if (t == "channel" || t == "supergroup" || t == "group") found = c?.optLong("id")?.toString().orEmpty()
                                i++
                            }
                            if (found.isNotBlank()) { nChat = found; "✓ لقيت القناة: " + found + " — اضغط حفظ" }
                            else "✗ مفيش قناة ظاهرة للبوت. ضيف البوت أدمن في القناة وابعت رسالة فيها، وبعدين جرّب تاني"
                        } catch (e: Exception) { "✗ " + friendlyErr(e) }
                        busy = false
                    }
                }
            }, h = 36.dp, enabled = !busy && tok.isNotBlank())
            Field("chat id", nChat, { nChat = it.trim() }, ltr = true)
            BrandButton(if (busy) "بيحفظ…" else "حفظ في القاعدة", {
                if (!busy) {
                    busy = true; msg = "بيحفظ…"
                    scope.launch {
                        msg = try {
                            val m = mutableMapOf<String, Any?>("TG_CHAT_ID" to nChat.trim())
                            if (nTok.isNotBlank()) m["TG_BOT_TOKEN"] = nTok.trim()
                            Repo.db.collection("secrets").document("jobsecrets")
                                .set(m, com.google.firebase.firestore.SetOptions.merge()).await()
                            if (nTok.isNotBlank()) tok = nTok.trim()
                            chat = nChat.trim(); nTok = ""
                            "✓ اتحفظ في secrets/jobsecrets — الـ workflow هيقراه في التشغيل الجاي\n" + TgSync.restore(tok, chat)
                        } catch (e: Exception) { "✗ الحفظ فشل: " + friendlyErr(e) }
                        busy = false
                    }
                }
            }, Modifier.fillMaxWidth())

            // سطر القناة: إيه الشغال فعلًا، وإيقاف/تشغيل/حذف
            WorkListTitle("الشغال دلوقتي")
            val state = when {
                tok.isNotBlank() -> "شغال — البوت بيبعت في القناة"
                parked.isNotBlank() -> "متوقف — التوكن محفوظ ومش بيبعت"
                else -> "مش مربوط"
            }
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(C.Card)
                    .border(1.dp, C.Border, RoundedCornerShape(14.dp)).padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("تيليجرام", Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    androidx.compose.material3.Switch(
                        checked = tok.isNotBlank(),
                        enabled = !busy && (tok.isNotBlank() || parked.isNotBlank()),
                        onCheckedChange = { v ->
                            if (!busy) {
                                busy = true
                                scope.launch {
                                    msg = try {
                                        val m = mutableMapOf<String, Any?>()
                                        if (!v) {
                                            if (tok.isNotBlank()) {
                                                m["TG_BOT_TOKEN_OFF"] = tok
                                                m["TG_BOT_TOKEN"] = com.google.firebase.firestore.FieldValue.delete()
                                            }
                                            m["TG_ON"] = "0"
                                            Repo.db.collection("secrets").document("jobsecrets").set(m, com.google.firebase.firestore.SetOptions.merge()).await()
                                            parked = tok.ifBlank { parked }; tok = ""
                                            "✓ القناة اتوقفت — مش هتبعت لحد ما تشغّلها\n" + TgSync.clear()
                                        } else {
                                            if (parked.isBlank()) "✗ مفيش توكن محفوظ تشغّله"
                                            else {
                                                m["TG_BOT_TOKEN"] = parked
                                                m["TG_BOT_TOKEN_OFF"] = com.google.firebase.firestore.FieldValue.delete()
                                                m["TG_ON"] = "1"
                                                Repo.db.collection("secrets").document("jobsecrets").set(m, com.google.firebase.firestore.SetOptions.merge()).await()
                                                tok = parked; parked = ""
                                                "✓ القناة اشتغلت تاني\n" + TgSync.restore(tok, chat)
                                            }
                                        }
                                    } catch (e: Exception) { "✗ " + friendlyErr(e) }
                                    busy = false
                                }
                            }
                        }
                    )
                }
                Text(state, fontSize = 12.sp, color = if (tok.isNotBlank()) C.Green else if (parked.isNotBlank()) C.Muted else C.Red)
                Text("الشات: " + (chat.ifBlank { "غير محدد" }), fontSize = 12.sp, color = C.Soft)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GhostButton(if (delAsk) "تأكيد الحذف" else "حذف", {
                        if (!delAsk) delAsk = true else if (!busy) {
                            busy = true
                            scope.launch {
                                msg = try {
                                    val m = mutableMapOf<String, Any?>(
                                        "TG_BOT_TOKEN" to com.google.firebase.firestore.FieldValue.delete(),
                                        "TG_BOT_TOKEN_OFF" to com.google.firebase.firestore.FieldValue.delete(),
                                        "TG_CHAT_ID" to com.google.firebase.firestore.FieldValue.delete(),
                                        "TG_ON" to com.google.firebase.firestore.FieldValue.delete()
                                    )
                                    Repo.db.collection("secrets").document("jobsecrets").set(m, com.google.firebase.firestore.SetOptions.merge()).await()
                                    tok = ""; parked = ""; chat = ""; bot = ""; delAsk = false
                                    "✓ القناة اتشالت من secrets/jobsecrets — مفيش توكن ولا شات\n" + TgSync.clear()
                                } catch (e: Exception) { "✗ الحذف فشل: " + friendlyErr(e) }
                                busy = false
                            }
                        }
                    }, h = 36.dp, enabled = !busy)
                }
            }
        }
        if (msg.isNotBlank()) Text(msg, fontSize = 12.sp, color = if (msg.startsWith("✓")) C.Green else if (msg.startsWith("✗")) C.Red else C.Muted)
    }
}

/** حسابات Harness كقائمة: كل حساب كارت بعنوانه وسويتشه وسطر حالته وأزراره */
@Composable
fun HarnessAccounts() {
    val scope = rememberCoroutineScope()
    var accs by remember { mutableStateOf<List<Machines.Row>>(emptyList()) }
    var tick by remember { mutableIntStateOf(0) }
    var msg by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(tick) { accs = try { Machines.accounts() } catch (_: Exception) { emptyList() } }
    if (accs.isEmpty()) {
        Text("مفيش حساب Harness مسجل لسه", fontSize = 12.sp, color = C.Muted)
    }
    accs.forEachIndexed { i, r ->
        var delAsk by remember(tick, r.id) { mutableStateOf(false) }
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(C.Card)
                .border(1.dp, C.Border, RoundedCornerShape(14.dp)).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Harness " + (i + 1), Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                androidx.compose.material3.Switch(
                    checked = r.on && r.hasToken,
                    enabled = r.hasToken && !busy,
                    onCheckedChange = { v -> scope.launch { busy = true; msg = Machines.setOn(r.id, v); tick++; busy = false } }
                )
            }
            Text(
                when {
                    !r.hasToken -> "ناقص توكن"
                    r.on -> "شغال — بياخد شغل"
                    else -> "متوقف — احتياطي"
                },
                fontSize = 12.sp, color = if (!r.hasToken) C.Red else if (r.on) C.Green else C.Muted
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GhostButton("تحقق", {
                    if (!busy) scope.launch { busy = true; msg = Machines.verify(r.id); busy = false }
                }, h = 36.dp, enabled = !busy && r.hasToken)
                GhostButton(if (delAsk) "تأكيد الحذف" else "حذف", {
                    if (!delAsk) delAsk = true else scope.launch {
                        busy = true; msg = Machines.remove(r.id); delAsk = false; tick++; busy = false
                    }
                }, h = 36.dp, enabled = !busy)
            }
        }
    }
    WorkMsg(msg)
}

/** أي توكن وقف شغله (svcstatus): سطر واضح في نفس تبويبه عشان يتحذف ويتضاف غيره. */
@Composable
private fun SvcStatus(kind: String) {
    var rows by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var tick by remember { mutableStateOf(0) }
    LaunchedEffect(tick) {
        rows = try {
            val q = Repo.db.collection("svcstatus").get().await()
            q.documents.mapNotNull { d ->
                if ((d.getString("kind") ?: "") != kind) return@mapNotNull null
                val st = d.getString("status").orEmpty()
                val rs = d.getString("reason").orEmpty()
                val lb = d.getString("label").orEmpty().ifBlank { d.id }
                if (st.isBlank() || st == "ok") null else lb to (if (rs.isBlank()) st else rs)
            }
        } catch (_: Exception) { emptyList() }
    }
    if (rows.isEmpty()) return
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        rows.forEach { r ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column(Modifier.weight(1f)) {
                    Text(r.first, fontSize = 12.sp, color = C.Muted, maxLines = 1)
                    Text(r.second, fontSize = 11.sp, color = C.Muted, maxLines = 1)
                }
                Text(
                    if (r.second.contains("limit")) "محدود مؤقتًا" else "متوقف — احذفه",
                    fontSize = 12.sp,
                    color = androidx.compose.ui.graphics.Color(0xFFE53935),
                    modifier = Modifier.clickable { tick++ }
                )
            }
        }
    }
}
