package com.filmko.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import org.json.JSONObject

/**
 * تبويب واحد للربط والنسخ: أساسي + بديل لكل خدمة، والتطبيق بيجهّز كل حاجة بنفسه من الحقول الخمسة.
 * كله حسابات إنت مالكها، والأسرار بتتحط في الحقول دي بس وبتتخزن كأسرار مشفّرة على GitHub.
 */
object AutoSetup {
    private val B62 = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"

    /** كلمة سر تشفير النسخ: لو مفيش، التطبيق يولّد واحدة عشوائية ويحفظها على الجهاز (وتنسخها من الزر وتحفظها في مكان آمن) */
    fun ensurePass(): String {
        Vault.savedPass()?.let { return String(it) }
        val r = java.security.SecureRandom()
        val p = (1..24).map { B62[r.nextInt(B62.length)] }.joinToString("")
        Vault.setPass(p)
        return p
    }

    private suspend fun ensureRepo(tok: String, login: String, name: String, priv: Boolean): String? {
        val h = mapOf("Authorization" to "Bearer $tok", "Accept" to "application/vnd.github+json")
        val g = Http.call("GET", "https://api.github.com/repos/$login/$name", h)
        if (g.code == 200) return "$login/$name"
        if (g.code != 404) return null
        val c = Http.call("POST", "https://api.github.com/user/repos", h, JSONObject().put("name", name).put("private", priv).put("auto_init", true).toString())
        return if (c.code == 201) "$login/$name" else null
    }

    suspend fun run(tok1: String, tok2: String, sa: String, altGs: String, altSa: String, s3: String, dav: String, log: (String) -> Unit): String {
        val out = StringBuilder()
        fun say(s: String) { out.append(s).append('\n'); log(out.toString().trim()) }
        if (tok1.isBlank() && tok2.isBlank() && sa.isBlank() && altGs.isBlank() && altSa.isBlank() && s3.isBlank() && dav.isBlank()) return "✗ اكتب حاجة في حقل واحد على الأقل"
        ensurePass()
        // 1) GitHub الأساسي: مستودع الفيديو + التشفير (بيتفعّل لوحده) + نسخ احتياطي
        val stored = VidLink.cfg().key.trim()
        if (tok1.isBlank() && stored.isNotBlank()) say("تحديث ملفات الربط: " + QuickSetup.run(stored).lines().last().take(160))
        if (tok1.isNotBlank()) {
            say("الأساسي: " + QuickSetup.run(tok1).lines().joinToString(" | ").take(300))
            say("نسخ احتياطي (الأساسي): " + CloudBackup.createAndLink("GitHub أساسي", tok1, "").lines().last())
        }
        // 2) حسابات GitHub البديلة (واحد أو أكتر، توكن في كل سطر): مرآة فيديو مشفّرة + نسخ احتياطي لكل واحد + نسخ الفيديوهات القديمة
        val altToks = tok2.lines().map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val mirrorLines = ArrayList<String>()
        val mirrorOk = ArrayList<Pair<String, String>>()
        val ptokForCheck = (if (tok1.isNotBlank()) tok1 else VidLink.cfg().key).trim()
        val primaryLogin = if (ptokForCheck.isNotBlank()) VidLink.login(ptokForCheck) else null
        val seen = HashSet<String>().apply { primaryLogin?.let { add(it.lowercase()) } }
        for ((i, t) in altToks.withIndex()) {
            val l = VidLink.login(t)
            if (l == null) { say("بديل ${i + 1}: ✗ التوكن غلط أو مش شغال"); continue }
            if (!seen.add(l.lowercase())) { say("بديل ${i + 1}: ✗ نفس حساب تاني متضاف (لازم حسابات مختلفة)"); continue }
            val mr = ensureRepo(t, l, "filmko-mirror", false)
            if (mr == null) { say("بديل ${i + 1} ($l): ✗ تعذر إنشاء مستودع المرآة"); continue }
            mirrorLines.add("$mr=$t"); mirrorOk.add(mr to t)
            say("بديل ${i + 1} ($l): نسخ احتياطي: " + CloudBackup.createAndLink("GitHub بديل ${i + 1}", t, "").lines().last())
        }
        if (mirrorLines.isNotEmpty()) {
            val ptok = ptokForCheck; val prepo = VidLink.repo()
            if (ptok.isBlank() || prepo.isBlank()) say("المرايا: ✗ اربط الأساسي الأول (التوكن الأول)")
            else {
                val ok = CloudBackup.setRepoSecret(Sources.Src("vid", "video", ptok, emptyMap(), true), prepo, "MIRROR_REPOS", mirrorLines.joinToString("\n"))
                say("مرايا الفيديو (${mirrorLines.size}): " + if (ok) "✓ كل فيديو جديد بيتشفّر وبيتنسخ على كلهم، والتطبيق يبدّل تلقائيًا" else "✗ تعذر ضبط السر")
                if (ok) Repo.prefs.edit().putBoolean("vm_repo", true).apply()
                if (ok) say("نسخ الفيديوهات القديمة: " + VideoMirror.startCopyJob().take(120))
            }
        }
        // مخزن S3/R2/B2 (5 أسطر: العنوان، اسم البوكت، Key ID، Secret، الرابط العام) وWebDAV (سطر لكل نقطة)
        if (s3.isNotBlank()) {
            val l = s3.lines().map { it.trim() }.filter { it.isNotEmpty() }
            say("المخزن: " + if (l.size < 5) "✗ لازم 5 أسطر (العنوان، البوكت، Key ID، Secret، الرابط العام)" else VideoMirror.configureObject(l[0], l[1], l[2], l[3], l[4]).take(200))
        }
        if (dav.isNotBlank()) say("WebDAV: " + VideoMirror.configureCustom(dav).take(200))
        // مراقبة السعة في السحابة: workflow يومي يقيس كل هدف تخزين ويعلّم الممتلئ (والرفع الجديد بيتخطاه)
        run {
            val ptok = ptokForCheck; val prepo = VidLink.repo()
            if (ptok.isNotBlank() && prepo.indexOf('/') > 0) {
                val yml = try { Repo.appCtx.assets.open("storage_usage.yml").bufferedReader().use { it.readText() } } catch (_: Exception) { "" }
                if (yml.isNotBlank() && FlkAdmin.putFile(prepo, ptok, ".github/workflows/storage_usage.yml", yml, "filmko: storage usage workflow")) {
                    val r = Http.call("POST", "https://api.github.com/repos/$prepo/actions/workflows/storage_usage.yml/dispatches", mapOf("Authorization" to "Bearer $ptok", "Accept" to "application/vnd.github+json"), JSONObject().put("ref", "main").toString())
                    say("مراقبة السعة: " + if (r.code in 200..299) "✓ شغالة (يومي، وبتتحدّث الحالة بعد دقيقة)" else "✗ تعذر التشغيل (${r.code})")
                } else say("مراقبة السعة: ✗ تعذر التركيب")
            }
        }
        // التطبيق على صفحة التحميل والدومينات: workflow سحابي ينشر الـAPK على كل مستودعاتك (مفيش رفع من الجهاز)
        run {
            val ptok = ptokForCheck; val prepo = VidLink.repo()
            if (ptok.isNotBlank() && prepo.indexOf('/') > 0) {
                if (AppPublish.install(prepo, ptok)) {
                    say("نشر التطبيق: " + AppPublish.register(listOf(prepo) + mirrorOk.map { it.first }, ptok))
                    say("خطوة أخيرة من الكمبيوتر: github.com/$prepo ← Actions ← publish-apk ← Run workflow، والصق رابط الـAPK. التنزيل والنشر بيحصلوا في السحابة.")
                } else say("نشر التطبيق: ✗ تعذر تركيب الـworkflow")
            }
        }
        // 3) Firebase: أسرار النسخ السحابي + نشر القواعد (على الأساسي والبديل) + إضافة البديل داخل التطبيق
        if (sa.isNotBlank()) {
            say("أسرار Firebase: " + CloudBackup.configureSecrets(sa.trim(), altSa.trim()).lines().joinToString(" | ").take(300))
            say("القواعد: " + CloudBackup.publishRules().take(160))
        }
        if (altGs.isNotBlank()) {
            val cfg = DbSwitch.parse(altGs, "")
            if (cfg == null) say("Firebase البديل: ✗ الملف مش google-services.json صحيح")
            else {
                val t = DbSwitch.test(Repo.appCtx, cfg)
                if (t.startsWith("✓")) { DbSwitch.addAlt(Repo.appCtx, cfg); say("Firebase البديل: ✓ اتضاف (${cfg.projectId}) وبيتحوّل له تلقائيًا لو الأساسي وقع") }
                else say("Firebase البديل: " + t)
            }
        }
        return out.toString().trim()
    }
}

@Composable
fun UnifiedTab() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var tok1 by remember { mutableStateOf("") }
    var tok2 by remember { mutableStateOf("") }
    var sa by remember { mutableStateOf("") }
    var altGs by remember { mutableStateOf("") }
    var s3 by remember { mutableStateOf("") }
    var dav by remember { mutableStateOf("") }
    var altSa by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("جاري الفحص…") }
    var ghLive by remember { mutableStateOf("") }
    var tick by remember { mutableStateOf(0) }
    var storage by remember { mutableStateOf("") }

    LaunchedEffect(tick) {
        val vl = Integ.get(Integ.VIDLINK)
        ghLive = if (vl.key.isBlank()) "• GitHub الأساسي: غير مربوط" else {
            val r = Http.call("GET", "https://api.github.com/user", mapOf("Authorization" to "Bearer ${vl.key.trim()}", "Accept" to "application/vnd.github+json"))
            when {
                r.code == 200 -> "• GitHub الأساسي: مربوط ✓ (" + (try { JSONObject(r.body).optString("login") } catch (_: Exception) { "" }) + ")"
                r.code == -1 -> "• GitHub الأساسي: لا يوجد اتصال للفحص"
                else -> "• GitHub الأساسي: التوكن المحفوظ مش شغال ✗"
            }
        }
        status = try { VideoMirror.overview() } catch (_: Exception) { "تعذر قراءة الحالة" }
        storage = try {
            val rp = VidLink.repo()
            if (rp.indexOf('/') < 1) "" else {
                val r = Http.call("GET", "https://github.com/$rp/releases/download/status/storage-status.json")
                if (r.code != 200) "• السعة: لسه ما اتقاسش" else {
                    val j = JSONObject(r.body); val t = j.getJSONObject("targets")
                    val sb = StringBuilder(if (j.optBoolean("allFull")) "⚠ كل أماكن التخزين قربت تمتلى: ضيف مكان جديد\n" else "")
                    for (k in t.keys()) { val o = t.getJSONObject(k)
                        sb.append("• ").append(k).append(": ").append(String.format(java.util.Locale.US, "%.1f / %.0f GB", o.getLong("used") / 1073741824.0, o.getLong("cap") / 1073741824.0)).append(if (o.optBoolean("full")) "  ⚠ قرب يمتلي" else "").append("\n") }
                    sb.toString().trim()
                }
            }
        } catch (_: Exception) { "" }
    }
    val enc = if (FlkAdmin.enabled()) "• تشفير الفيديو: شغال ✓" else "• تشفير الفيديو: لسه (بيتفعّل لوحده بعد ربط GitHub الأساسي)"
    val alts = DbSwitch.alts(ctx)

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("الربط والنسخ", fontWeight = FontWeight.Bold, fontSize = 19.sp)
        Text("املا الخانات واضغط الزر. الباقي (تشفير، نسخ، بديل) تلقائي. الأسرار هنا بس.", color = C.Muted, fontSize = 12.sp)

        Column(Modifier.fillMaxWidth().background(C.Card, RoundedCornerShape(12.dp)).border(1.dp, C.Border, RoundedCornerShape(12.dp)).padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("الحالة", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            Text(ghLive, fontSize = 12.sp)
            Text(enc, fontSize = 12.sp)
            Text(status, fontSize = 12.sp, color = C.Soft)
            if (storage.isNotBlank()) Text(storage, fontSize = 12.sp, color = if (storage.contains("⚠")) C.Red else C.Soft)
            OutlinedButton(onClick = { tick++ }, modifier = Modifier.fillMaxWidth()) { Text("تحديث الحالة") }
        }

        var fo by remember { mutableStateOf(DbSwitch.failNotice(ctx)) }
        if (fo.isNotBlank()) Column(Modifier.fillMaxWidth().background(C.Card, RoundedCornerShape(12.dp)).border(1.dp, C.Red, RoundedCornerShape(12.dp)).padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("⚠ قاعدة Firebase الأساسية ($fo) وقعت، والتطبيق حوّل للبديل تلقائيًا.", fontSize = 13.sp)
            Text("ضيف بديل جديد دلوقتي (الحقل google-services.json تحت) وبعدها تقدر تحذف المشروع القديم من Firebase.", fontSize = 12.sp, color = C.Muted)
            OutlinedButton(onClick = { DbSwitch.clearNotice(ctx); fo = "" }, modifier = Modifier.fillMaxWidth()) { Text("تمام، فهمت") }
        }
        if (ghLive.contains("✗")) Text("⚠ توكن GitHub الأساسي مش شغال. اعمل توكن جديد (الزر تحت) أو انقل للبديل بإدخال توكن حساب بديل واضغط «جهّز كل حاجة».", color = C.Red, fontSize = 12.sp)
        val gh = "https://github.com/settings/tokens/new?scopes=repo,workflow&description=filmko"
        val sav = "https://console.firebase.google.com/project/_/settings/serviceaccounts/adminsdk"
        val gen = "https://console.firebase.google.com/project/_/settings/general"
        @Composable
        fun Row5(label: String, v: String, set: (String) -> Unit, url: String, lines: Int = 1) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Field(label, v, set, modifier = Modifier.weight(1f), lines = lines, secret = true)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    OutlinedButton(onClick = { ctx.openUrl(url) }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp)) { Text("إنشاء", fontSize = 12.sp) }
                    OutlinedButton(onClick = { if (v.isNotBlank()) Share.copy(ctx, v) }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp)) { Text("نسخ", fontSize = 12.sp) }
                }
            }
        }
        Row5("1) توكن GitHub الأساسي", tok1, { tok1 = it }, gh)
        Row5("2) توكنات GitHub البديلة (حساب لكل سطر، واحد أو أكتر)", tok2, { tok2 = it }, gh, 3)
        Row5("3) Firebase الأساسي: service account JSON", sa, { sa = it }, sav, 3)
        Row5("4) Firebase البديل: service account JSON", altSa, { altSa = it }, sav, 3)
        Row5("5) Firebase البديل: google-services.json", altGs, { altGs = it }, gen, 3)
        Text("تخزين إضافي (اختياري)", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
        Row5("6) مخزن R2/B2/S3: 5 أسطر (عنوان، بوكت، Key ID، Secret، رابط عام)", s3, { s3 = it }, "https://dash.cloudflare.com/?to=/:account/r2/overview", 5)
        Row5("7) WebDAV/PUT: سطر لكل نقطة (رابط|توثيق|رابط عام)", dav, { dav = it }, "https://secure.backblaze.com/b2_buckets.htm", 2)

        OutlinedButton(enabled = !busy, onClick = {
            busy = true; msg = "جاري التجهيز… (ممكن ياخد دقايق)"
            scope.launch {
                msg = try { AutoSetup.run(tok1, tok2, sa, altGs, altSa, s3, dav) { msg = it } } catch (e: Exception) { "✗ " + e.message.orEmpty().take(120) }
                if (!msg.contains("✗")) { tok1 = ""; tok2 = ""; sa = ""; altSa = ""; altGs = ""; s3 = ""; dav = "" }
                busy = false; tick++
            }
        }, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text("جهّز كل حاجة", fontWeight = FontWeight.Bold) }
        if (msg.isNotBlank()) Text(msg, fontSize = 12.sp, color = if (msg.contains("✗")) C.Red else C.Silver)

        OutlinedButton(onClick = { Share.copy(ctx, AutoSetup.ensurePass()) }, modifier = Modifier.fillMaxWidth()) { Text("نسخ كلمة سر التشفير (احفظها: بدونها مفيش استرجاع)") }

        if (alts.isNotEmpty()) {
            Text("Firebase البديل", fontWeight = FontWeight.Bold)
            alts.forEach { a ->
                OutlinedButton(enabled = !busy, onClick = {
                    busy = true; scope.launch { val t = DbSwitch.test(ctx, a); if (t.startsWith("✓")) DbSwitch.activate(ctx, a) else { msg = t; busy = false } }
                }, modifier = Modifier.fillMaxWidth()) { Text("اجعل ${a.projectId} هو الأساسي الآن (إعادة تشغيل)") }
            }
            Text("لو الأساسي وقع، التطبيق بيحوّل للبديل لوحده. الزر ده لو عايز تحوّل بنفسك.", color = C.Muted, fontSize = 11.sp)
        }

        Spacer(Modifier.height(24.dp))
    }
}
