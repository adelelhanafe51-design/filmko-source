package com.filmko.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

// =====================================================================
//  قسم "النسخ الاحتياطي" في لوحة الإدارة
//  نسخة مشفّرة (AES-256-GCM + PBKDF2) من قاعدة البيانات (الأعمال والحلقات وروابط ومفاتيح الفيديو والإعدادات والأسرار)
//  على مستودعات GitHub الخاصة بحساباتك أنت. كلمة السر عندك على الجهاز بس.
//  لا تشمل ملفات الفيديو نفسها (حجمها كبير)، لكن بتشمل روابطها ومفاتيح فك تشفيرها.
// =====================================================================
@Composable
fun BackupTab() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val cloudMsg by CloudBackup.msg.collectAsState()
    val chains by Sources.chains.collectAsState()
    var pw by remember { mutableStateOf("") }
    var tick by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    var list by remember { mutableStateOf<List<CloudBackup.BItem>?>(null) }
    var confirm by remember { mutableStateOf<CloudBackup.BItem?>(null) }
    var dName by remember { mutableStateOf("") }
    var dTok by remember { mutableStateOf("") }
    var dRepo by remember { mutableStateOf("") }
    var passTick by remember { mutableStateOf(0) }
    val dests = chains[Sources.BACKUP]?.items.orEmpty()
    val gap = remember(tick) { CloudBackup.gapHours() }
    androidx.compose.runtime.LaunchedEffect(Unit) { Sources.loadAll(); passTick++ }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("النسخ الاحتياطي", fontWeight = FontWeight.Bold, fontSize = 19.sp)
        androidx.compose.runtime.LaunchedEffect(Unit) { try { GhStore.watch("hub/backup_run") } catch (_: Throwable) {} }
        val br = remember(tick) { GhStore.doc("hub/backup_run") }
        val brAt = br.getLong("at") ?: 0L
        if (brAt > 0) Text("نسخة السيرفر (filmko-backup، كل 6 ساعات): " + (if (br.getBoolean("ok") == true) "نجحت" else "فشلت " + (br.getString("err").orEmpty())) + " • " + fmtDate(brAt) + (br.getString("name").orEmpty().let { if (it.isBlank()) "" else " • $it" }), color = C.Soft, fontSize = 13.sp)
        else Text("نسخة السيرفر (filmko-backup): لسه مفيش تشغيل مسجّل", color = C.Muted, fontSize = 13.sp)
        Text("آخر نسخة من التطبيق: " + (CloudBackup.lastOk().takeIf { it > 0 }?.let { fmtDate(it) } ?: "لسه مفيش") + "\nآخر محاولة: " + CloudBackup.lastStatus().ifBlank { "—" },
            color = C.Muted, fontSize = 13.sp)

        Text("1) كلمة سر التشفير", fontWeight = FontWeight.Bold)
        Field("كلمة السر (بتتحفظ في قاعدتك للأدمن بس)", pw, { pw = it }, secret = true)
        OutlinedButton(onClick = {
            if (pw.length < 8) msg = "✗ كلمة السر لازم 8 حروف على الأقل" else { Vault.setPass(pw); msg = "✓ اتحفظت على الجهاز. اكتبها في ورقة عندك: من غيرها النسخ مش بتتفتح" }
        }) { Text("حفظ كلمة السر") }
        Text(if (passTick >= 0 && Vault.savedPass() != null) "✓ كلمة السر محفوظة (على الجهاز ونسخة في السحابة للأدمن بس)" else "⚠ لسه ما حطيتش كلمة سر", fontSize = 12.sp, color = C.Muted)

        Text("2) أماكن الحفظ (حسابات GitHub بتاعتك)", fontWeight = FontWeight.Bold)
        Text("كل مكان = توكن GitHub (صلاحية repo) + اسم مستودع خاص (user/اسم) أو سيبه فاضي ويتعمل تلقائي باسم filmko-backup. فيه نسخة من الأماكن دي على الجهاز، فالاستعادة تشتغل حتى لو قاعدة البيانات ضاعت.", color = C.Muted, fontSize = 12.sp)
        dests.forEach { d ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text(d.name + " • " + d.extra["repo"].orEmpty().ifBlank { "تلقائي" } + if (d.enabled) "" else " (موقوف)", Modifier.weight(1f), fontSize = 13.sp)
                TextButton(onClick = { scope.launch { Sources.update(Sources.BACKUP, d.copy(enabled = !d.enabled)); tick++ } }) { Text(if (d.enabled) "إيقاف" else "تشغيل") }
                TextButton(onClick = { scope.launch { Sources.remove(Sources.BACKUP, d.id); tick++ } }) { Text("حذف", color = C.Red) }
            }
        }
        Field("اسم المكان", dName, { dName = it })
        Field("توكن GitHub", dTok, { dTok = it.trim() }, secret = true)
        Field("المستودع (user/repo) اختياري", dRepo, { dRepo = it.trim() })
        if (dTok.isNotBlank()) {
            val prev = (if (dRepo.contains("/")) dRepo else "(حسابك)/" + dRepo.ifBlank { "filmko-backup" })
            Text("هيتعمل لما تضغط «إنشاء وربط»:\n• مستودع خاص: $prev (لو مش موجود)\n• ملفات: backup.js وpackage.json و.github/workflows/backup.yml\n• هيتضاف كمكان حفظ" + (if (dests.isNotEmpty()) "\n• هيتنسخ له آخر نسخة من الأماكن التانية (${dests.size})" else ""), fontSize = 12.sp, color = C.Soft)
        }
        dests.forEach { d ->
            val rp = d.extra["repo"].orEmpty()
            if (rp.contains("/")) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val open = { u: String -> try { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(u)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) { } }
                TextButton(onClick = { open("https://github.com/$rp/settings/secrets/actions") }) { Text("فتح الأسرار: $rp", fontSize = 11.sp) }
                TextButton(onClick = { open("https://github.com/$rp/actions") }) { Text("فتح Actions", fontSize = 11.sp) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled = !busy, onClick = { scope.launch { busy = true; msg = "جاري التحقق…"; msg = CloudBackup.verifyToken(dTok); busy = false } }, modifier = Modifier.weight(1f)) { Text("تحقق من التوكن") }
            OutlinedButton(enabled = !busy && dTok.isNotBlank(), onClick = { scope.launch { busy = true; msg = "جاري الإنشاء والربط…"; msg = CloudBackup.createAndLink(dName, dTok, dRepo); if (msg.contains("✓ اتثبتت")) { dName = ""; dTok = ""; dRepo = "" }; tick++; busy = false } }, modifier = Modifier.weight(1f)) { Text("إنشاء وربط") }
        }
        OutlinedButton(onClick = {
            if (dTok.isBlank()) msg = "✗ اكتب التوكن" else scope.launch {
                Sources.add(Sources.BACKUP, dName, dTok, mapOf("repo" to dRepo)); dName = ""; dTok = ""; dRepo = ""; tick++; msg = "✓ اتضاف مكان حفظ"
            }
        }) { Text("إضافة مكان") }

        Text("3) النسخ السحابي إلى السحابي (الأساسي، من غير الهاتف)", fontWeight = FontWeight.Bold)
        Text("بيشتغل على GitHub Actions كل 6 ساعات: بيقرأ Firestore ويعمل نسخة مشفرة في مستودعك (تزايدي: لو مفيش تغيير مابيرفعش). التطبيق بس يجهّز ويراقب ويستعيد.", color = C.Muted, fontSize = 12.sp)
        dests.firstOrNull { it.enabled }?.let { d0 ->
            OutlinedButton(enabled = !busy, onClick = { scope.launch { busy = true; msg = "جاري التثبيت…"; msg = CloudBackup.installCloudJob(d0); busy = false } }, modifier = Modifier.fillMaxWidth()) { Text("تثبيت ملفات النسخ السحابي في ${d0.name}") }
        }
        var states by remember { mutableStateOf<List<CloudBackup.CloudState>>(emptyList()) }
        OutlinedButton(enabled = !busy, onClick = { scope.launch { busy = true; states = CloudBackup.cloudStates(); if (states.isEmpty()) msg = "✗ مفيش أماكن نسخ"; busy = false } }, modifier = Modifier.fillMaxWidth()) { Text("فحص حالة النسخ السحابي") }
        states.forEach { st -> Text((if (st.ok == true) "✓ " else if (st.ok == false) "✗ " else "⚠ ") + st.where + ": " + st.text, fontSize = 12.sp, color = if (st.ok == true) C.Soft else C.Red) }
        var vmObj by remember { mutableStateOf(listOf("", "", "", "", "")) }
        Text("مخزن كائنات تملكه (Cloudflare R2 / Backblaze B2 / S3): اختياري، مرآة تالتة مشفّرة", fontWeight = FontWeight.Bold)
        listOf("العنوان endpoint (https://...)", "اسم الـ bucket", "Access key ID", "Secret access key", "الرابط العام للـ bucket (https://...)").forEachIndexed { i, lbl ->
            Field(lbl, vmObj[i], { v -> vmObj = vmObj.toMutableList().also { it[i] = v } }, secret = (i == 3))
        }
        OutlinedButton(enabled = !busy && vmObj.all { it.isNotBlank() }, onClick = { scope.launch { busy = true; msg = "جاري الضبط…"; msg = VideoMirror.configureObject(vmObj[0], vmObj[1], vmObj[2], vmObj[3], vmObj[4]); if (msg.startsWith("✓")) vmObj = listOf("", "", "", "", ""); busy = false } }, modifier = Modifier.fillMaxWidth()) { Text("ضبط مخزن الكائنات") }
        var vmCustom by remember { mutableStateOf("") }
        Text("نقاط رفع مخصصة تملكها (WebDAV أو سيرفر يقبل PUT): سطر لكل نقطة https://رفع|توثيق|https://رابط-عام", fontWeight = FontWeight.Bold)
        Field("النقاط (التوثيق: توكن أو user:password أو فاضي)", vmCustom, { vmCustom = it }, lines = 3, secret = true)
        OutlinedButton(enabled = !busy && vmCustom.isNotBlank(), onClick = { scope.launch { busy = true; msg = "جاري الضبط…"; msg = VideoMirror.configureCustom(vmCustom); if (msg.startsWith("✓")) vmCustom = ""; busy = false } }, modifier = Modifier.fillMaxWidth()) { Text("ضبط النقاط المخصصة") }
        OutlinedButton(enabled = !busy, onClick = { scope.launch { busy = true; msg = "جاري التشغيل…"; msg = VideoMirror.startCopyJob(); busy = false } }, modifier = Modifier.fillMaxWidth()) { Text("نسخ الفيديوهات القديمة للمرايا") }
        OutlinedButton(enabled = !busy, onClick = { scope.launch { busy = true; msg = "جاري التحديث…"; msg = FlkAdmin.refreshAllMirrors(); busy = false } }, modifier = Modifier.fillMaxWidth()) { Text("تحديث روابط المرايا في التطبيق") }
        OutlinedButton(enabled = !busy, onClick = { scope.launch { busy = true; msg = "جاري الفحص…"; msg = VideoMirror.overview(); busy = false } }, modifier = Modifier.fillMaxWidth()) { Text("حالة كل المرايا والبدائل") }
        Text("أزرار إنشاء التوكنات (بتفتح الصفحة الرسمية، والصق الناتج في الحقل المناسب)", fontWeight = FontWeight.Bold)
        val tctx = androidx.compose.ui.platform.LocalContext.current
        OutlinedButton(onClick = { tctx.openUrl("https://github.com/settings/tokens/new?scopes=repo,workflow&description=filmko") }, modifier = Modifier.fillMaxWidth()) { Text("توكن GitHub (repo + workflow محددين مسبقًا)") }
        OutlinedButton(onClick = { tctx.openUrl("https://gitlab.com/-/user_settings/personal_access_tokens?name=filmko&scopes=api") }, modifier = Modifier.fillMaxWidth()) { Text("توكن GitLab (api محدد مسبقًا)") }
        OutlinedButton(onClick = { tctx.openUrl("https://console.firebase.google.com/") }, modifier = Modifier.fillMaxWidth()) { Text("حساب خدمة Firebase: افتح المشروع ← إعدادات ← Service accounts ← Generate new private key") }
        Text("قواعد Firestore (نشر تلقائي + تحقق)", fontWeight = FontWeight.Bold)
        var showRules by remember { mutableStateOf(false) }
        OutlinedButton(onClick = { showRules = !showRules }, modifier = Modifier.fillMaxWidth()) { Text(if (showRules) "إخفاء المعاينة" else "معاينة القواعد اللي هتتنشر") }
        if (showRules) Text(CloudBackup.rulesPreview().take(2500), fontSize = 10.sp, color = C.Muted)
        OutlinedButton(enabled = !busy, onClick = { scope.launch { busy = true; msg = "جاري الرفع والتشغيل…"; msg = CloudBackup.publishRules(); busy = false } }, modifier = Modifier.fillMaxWidth()) { Text("نشر القواعد (بحساب الخدمة المدخل فوق)") }
        OutlinedButton(enabled = !busy, onClick = { scope.launch { busy = true; msg = CloudBackup.rulesStatus(); busy = false } }, modifier = Modifier.fillMaxWidth()) { Text("تحقق من النشر") }
        Text("4) مرآة ملفات الفيديو (مخزن ثاني بحساب تاني تملكه)", fontWeight = FontWeight.Bold)
        Text("كل فيديو بعد التشفير بيتنسخ تلقائيًا على مستودع GitHub ثاني في حساب مختلف، والتطبيق يبدّل له تلقائيًا لو الأساسي وقع. الفيديو بيترفع مشفّر (AES-256). ملفات mp4 مضغوطة أصلًا فمفيش ضغط إضافي ليه فايدة. مفيش أي استضافة مجهولة. للتغيير: اكتب مستودع وتوكن جديدين واضغط ضبط.", color = C.Muted, fontSize = 12.sp)
        var vmRepo by remember { mutableStateOf("") }
        var vmTok by remember { mutableStateOf("") }
        Field("المستودع الثاني (owner/repo)", vmRepo, { vmRepo = it })
        Field("توكن الحساب الثاني (repo)", vmTok, { vmTok = it }, secret = true)
        OutlinedButton(enabled = !busy && vmRepo.isNotBlank() && vmTok.isNotBlank(), onClick = { scope.launch { busy = true; msg = "جاري الفحص والضبط…"; msg = VideoMirror.configure(vmRepo, vmTok); if (msg.startsWith("✓")) vmTok = ""; busy = false } }, modifier = Modifier.fillMaxWidth()) { Text("ضبط مرآة الفيديو") }
        var saJson by remember { mutableStateOf("") }
        Text("ضبط أسرار المستودع تلقائيًا", fontWeight = FontWeight.Bold)
        Field("محتوى ملف حساب الخدمة (JSON)", saJson, { saJson = it }, secret = true)
        var altJson by remember { mutableStateOf("") }
        Field("ملف حساب الخدمة لقاعدة Firebase بديلة (اختياري: نسخ مباشر للقاعدة التانية)", altJson, { altJson = it }, secret = true)
        OutlinedButton(enabled = !busy && saJson.isNotBlank(), onClick = { scope.launch { busy = true; msg = "جاري ضبط الأسرار…"; msg = CloudBackup.configureSecrets(saJson.trim(), altJson.trim()); if (msg.startsWith("✓")) { saJson = ""; altJson = "" }; busy = false } }, modifier = Modifier.fillMaxWidth()) { Text("ضبط الأسرار وتشغيل نسخة تجريبية") }
        Text("الأسرار المطلوبة في GitHub (إنت بتكتبها بنفسك هناك): FIREBASE_SERVICE_ACCOUNT (ملف مفتاح حساب الخدمة) وBACKUP_PASSPHRASE (نفس كلمة السر اللي فوق). اختياري: EXTRA_GITHUB_REPOS وEXTRA_GITHUB_TOKEN وGITLAB_PROJECT وGITLAB_TOKEN لأماكن إضافية. فشل النسخ بيوصلك إيميل من GitHub وإشعار من التطبيق (فحص خفيف كل 6 ساعات).", color = C.Muted, fontSize = 12.sp)

        Text("نسخ من الجهاز (اختياري)", fontWeight = FontWeight.Bold)
        var devAuto by remember { mutableStateOf(CloudBackup.deviceAuto()) }
        FilterChip(selected = devAuto, onClick = { devAuto = !devAuto; CloudBackup.setDeviceAuto(devAuto) }, label = { Text(if (devAuto) "نسخ تلقائي من الجهاز: شغال (واي فاي فقط)" else "نسخ تلقائي من الجهاز: مقفول") })
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(1, 6, 12, 24).forEach { h ->
                FilterChip(selected = gap == h, onClick = { CloudBackup.setGapHours(h); tick++ }, label = { Text(if (h == 1) "كل ساعة" else "كل $h ساعة") })
            }
        }
        Text("بيشتغل لوحده في الخلفية بدون تدخل (يحتاج تفعيل «الخلفية» برقمك السري من تبويب التحكم). لو فشلت نسخة بيجرب تاني كل ساعة، وبيطلعلك إشعار بالفشل وإشعار لما يرجع يشتغل.", color = C.Muted, fontSize = 12.sp)

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BrandButton("نسخ احتياطي الآن", { CloudBackup.manual(); msg = "" }, Modifier.weight(1f))
        }

        Text("4) الاستعادة", fontWeight = FontWeight.Bold)
        OutlinedButton(enabled = !busy, onClick = {
            scope.launch { busy = true; msg = "جاري قراءة النسخ…"; list = try { CloudBackup.listBackups() } catch (e: Exception) { emptyList() }; msg = if (list.isNullOrEmpty()) "✗ مفيش نسخ أو التوكنات غلط" else ""; busy = false }
        }) { Text("عرض كل النسخ") }
        list?.take(30)?.forEach { it0 ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text(it0.name.removeSuffix(".enc") + " • " + it0.src.name, Modifier.weight(1f), fontSize = 12.sp)
                TextButton(enabled = !busy, onClick = { confirm = it0 }) { Text("استعادة") }
            }
        }
        confirm?.let { c ->
            Text("الاستعادة هتكتب فوق البيانات الحالية بنسخة ${c.name.removeSuffix(".enc")}. اكتب كلمة السر فوق (أو اتحفظت) وأكّد.", color = C.Red, fontSize = 13.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BrandButton("أيوه، استعيد", {
                    val p = if (pw.isNotBlank()) pw.toCharArray() else Vault.savedPass()
                    confirm = null
                    if (p == null) msg = "✗ اكتب كلمة السر" else scope.launch { busy = true; msg = "جاري الاستعادة…"; msg = CloudBackup.restoreItem(c, p); busy = false }
                }, Modifier.weight(1f))
                OutlinedButton(onClick = { confirm = null }) { Text("إلغاء") }
            }
        }
        (msg.ifBlank { cloudMsg }).takeIf { it.isNotBlank() }?.let { Text(it, fontSize = 13.sp, color = if (it.startsWith("✗")) C.Red else C.Soft) }

        Text("شرح وحدود", fontWeight = FontWeight.Bold, fontSize = 16.sp)
        Text(BK_GUIDE, fontSize = 13.sp, color = C.Soft)
    }
}

const val BK_GUIDE = """• بيتنسخ: كل الأعمال والحلقات (بروابط الفيديو)، مفاتيح فك تشفير الفيديو والمرايا، الإعدادات، الأسرار والمفاتيح المحفوظة، مصادر الربط.
• ما بيتنسخش: ملفات الفيديو نفسها (بتفضل على الاستضافة اللي مرفوعة عليها)، وبيانات أجهزة المستخدمين والمحادثات والإحصاءات.
• التشفير: AES-256-GCM بمفتاح مشتق من كلمة سرك (PBKDF2). كلمة السر على جهازك بس. لو ضاعت مفيش طريقة لفتح النسخ.
• لو قاعدة Firebase اتحظرت أو ضاعت: اعمل قاعدة جديدة من تبويب «قاعدة البيانات» وفعّلها، وبعدين ارجع هنا واضغط «عرض كل النسخ» واستعد أحدث نسخة.
• الاستعادة بتكتب فوق نفس المستندات. لو فيه أعمال جديدة بعد النسخة وما اتحذفتش، بتفضل زي ما هي."""
