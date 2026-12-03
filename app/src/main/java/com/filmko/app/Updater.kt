package com.filmko.app

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/**
 * تحديث مهم بدون تحميل يدوي:
 *  - الإعدادات في config/app: latestCode, latestName, important, notesAr, apkUrl, apkSha256, apkSize, certSha256.
 *  - بيتحمّل في الخلفية (وايفاي/شبكة غير محدودة، أو بالبيانات لو المستخدم وافق)، وبيتحقق من الحجم وSHA-256
 *    وشهادة التوقيع (لازم تساوي الشهادة المثبّتة في الكود) واسم الحزمة والإصدار قبل ما يعرض «تثبيت».
 *  - الأندرويد بيطلب ضغطة المستخدم في شاشة التثبيت (مفيش تثبيت صامت لتطبيق خارج المتجر).
 *  - مش أول ما التطبيق يفتح: بعد 60 ثانية ومن الرئيسية بس. «لاحقًا» = إخفاء 3 أيام، وبعد 3 مرات 7 أيام.
 */
object Updater {
    /** SHA-256 لشهادة توقيع Filmko (معلومة عامة، مش سر). */
    const val PIN = "59b4ce7c7b5c230472888e229ec6eaf92e1a5ef60e6156b3a70d83458bdff117"
    const val OPEN_DELAY_MS = 60_000L
    const val RECHECK_MS = 6 * 3600_000L
    const val LATER_MS = 3 * 24 * 3600_000L
    const val LATER_LONG_MS = 7 * 24 * 3600_000L

    class Ready(val code: Int, val name: String, val notes: String, val file: File, val size: Long)
    class Pending(val code: Int, val name: String, val notes: String, val size: Long, val cfg: Map<String, Any?>)

    val ready = MutableStateFlow<Ready?>(null)
    /** تحديث مهم موجود لكن مستني موافقة على تحميله بالبيانات */
    val needData = MutableStateFlow<Pending?>(null)
    val needAllow = MutableStateFlow(false)
    val status = MutableStateFlow("")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val busy = AtomicBoolean(false)
    private fun p() = Repo.prefs

    fun installedCode(ctx: Context): Int = try {
        val i = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) i.longVersionCode.toInt() else @Suppress("DEPRECATION") i.versionCode
    } catch (_: Exception) { Int.MAX_VALUE }

    private fun dir(ctx: Context) = File(ctx.filesDir, "updates").also { it.mkdirs() }
    private fun metered(ctx: Context) = try { (ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).isActiveNetworkMetered } catch (_: Exception) { true }

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { s -> val buf = ByteArray(64 * 1024); while (true) { val n = s.read(buf); if (n < 0) break; md.update(buf, 0, n) } }
        return hex(md.digest())
    }

    /** يتحقق من الملف كامل. بيرجع null لو سليم، أو سبب الرفض. */
    @Suppress("DEPRECATION")
    /** روابط التنزيل: إعدادات التطبيق أولًا، وبعدها filmko.apk على موقعنا. الشهادة المثبّتة هي الضمان. */
    fun candidateUrls(cfg: Map<String, Any?>): List<String> {
        val out = ArrayList<String>()
        val a = str(cfg, "apkUrl"); if (a.startsWith("https://")) out.add(a)
        val b = str(cfg, "apkUrl2"); if (b.startsWith("https://")) out.add(b)
        val site = try { Share.baseSite().trim().trimEnd('/') } catch (_: Throwable) { "" }
        if (site.startsWith("https://")) out.add(site + "/filmko.apk")
        return out.distinct()
    }

    /** فيه حاجة قابلة للتثبيت ورا شاشة التحديث؟ لو لأ، مفيش شاشة إجبارية */
    fun canInstall(cfg: Map<String, Any?>): Boolean = candidateUrls(cfg).isNotEmpty()

    fun verify(ctx: Context, f: File, code: Int, size: Long, sha: String, cert: String): String? {
        if (!f.exists()) return "no file"
        if (size > 0 && f.length() != size) return "size"
        if (sha.isNotBlank() && !sha256(f).equals(sha, true)) return "sha"
        val pm = ctx.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val info = pm.getPackageArchiveInfo(f.absolutePath, flags) ?: return "parse"
        if (info.packageName != ctx.packageName) return "package"
        val vc = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode.toInt() else info.versionCode
        if (vc != code || vc <= installedCode(ctx)) return "version"
        val sigs = if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners else info.signatures
        if (sigs == null || sigs.isEmpty()) return "nosig"
        val ok = sigs.all { hex(MessageDigest.getInstance("SHA-256").digest(it.toByteArray())) == PIN }
        if (!ok) return "cert"
        if (cert.isNotBlank() && !cert.replace(":", "").equals(PIN, true)) return "certcfg"
        return null
    }

    private fun str(m: Map<String, Any?>, k: String) = (m[k] as? String).orEmpty().trim()
    private fun num(m: Map<String, Any?>, k: String) = (m[k] as? Number)?.toLong() ?: 0L

    private fun clean(ctx: Context, keep: File?) {
        dir(ctx).listFiles()?.forEach { if (keep == null || it.absolutePath != keep.absolutePath) it.delete() }
    }

    /** بيتنادى بعد 60 ثانية من فتح التطبيق، وبعد كل تغيير في الإعدادات. بيخرج بسرعة لو مفيش تحديث مهم. */
    fun check(ctx: Context, cfg: Map<String, Any?>, allowData: Boolean = false) {
        val code = num(cfg, "latestCode").toInt()
        val cur = installedCode(ctx)
        // إشارة تنظيف عن بُعد: config/app.cleanupJobsAt (وقت بالمللي ثانية). بتتطبق مرة لكل قيمة جديدة
        val cu = num(cfg, "cleanupJobsAt")
        if (cu > p().getLong("cleanup_done", 0L)) { try { AutoPilot.pruneDead() } catch (_: Throwable) {}; p().edit().putLong("cleanup_done", cu).apply() }
        if ((cfg["important"] != true && num(cfg, "minCode") <= cur) || code <= cur) {
            if (ready.value != null || needData.value != null) { ready.value = null; needData.value = null }
            if (code <= cur) clean(ctx, null)
            return
        }
        val url = str(cfg, "apkUrl"); val sha0 = str(cfg, "apkSha256"); val size = num(cfg, "apkSize")
        val sha = if (sha0.length == 64 && sha0.all { it in "0123456789abcdefABCDEF" }) sha0 else ""
        val urls = candidateUrls(cfg)
        if (urls.isEmpty()) return
        val file = File(dir(ctx), "filmko-$code.apk")
        if (ready.value?.code == code) return
        val now = System.currentTimeMillis()
        if (!allowData && file.exists().not() && now - p().getLong("upd_chk", 0L) < RECHECK_MS && p().getInt("upd_chk_code", 0) == code) return
        if (!busy.compareAndSet(false, true)) return
        scope.launch {
            try {
                p().edit().putLong("upd_chk", System.currentTimeMillis()).putInt("upd_chk_code", code).apply()
                clean(ctx, file)
                val name = str(cfg, "latestName").ifBlank { "" }
                val notes = str(cfg, "notesAr")
                // لو الملف جاهز وسليم من قبل، نعرضه علطول
                if (file.exists() && file.length() > 0 && verify(ctx, file, code, size, sha, str(cfg, "certSha256")) == null) {
                    ready.value = Ready(code, name, notes, file, file.length()); needData.value = null; return@launch
                }
                if (metered(ctx) && !allowData && !p().getBoolean("upd_data", false)) {
                    needData.value = Pending(code, name, notes, size, cfg); return@launch
                }
                needData.value = null
                // رابط احتياطي: لو الرابط الأساسي وقع نجرّب apkUrl2 من الإعدادات. مفيش أي رابط GitHub
                // ثابت في الكود: التنزيل بيجي من الروابط اللي في الإعدادات بس، والتحقق بالـ SHA والشهادة
                // بيمنع أي ملف غلط.
                var got = false
                for (u in urls) {
                    try {
                        download(ctx, u, file, size)
                        if (verify(ctx, file, code, size, sha, str(cfg, "certSha256")) == null) { got = true; break }
                        file.delete()
                    } catch (_: Throwable) { file.delete() }
                }
                if (!got) throw java.io.IOException("all update urls failed")
                val why = verify(ctx, file, code, size, sha, str(cfg, "certSha256"))
                if (why == null) { ready.value = Ready(code, name, notes, file, file.length()); DevLog.bump("updReady") }
                else { file.delete(); status.value = "verify:$why"; DevLog.bump("updRejected") }
            } catch (_: Throwable) {
                status.value = "download failed"   // نحاول تاني بعد 6 ساعات، من غير أي إزعاج
            } finally { busy.set(false) }
        }
    }

    fun allowDataOnce(ctx: Context) {
        val pd = needData.value ?: return
        p().edit().putBoolean("upd_data", true).apply()
        check(ctx, pd.cfg, allowData = true)
    }

    private fun download(ctx: Context, url: String, file: File, expected: Long) {
        val part = File(file.absolutePath + ".part")
        var have = if (part.exists()) part.length() else 0L
        if (expected > 0 && have > expected) { part.delete(); have = 0 }
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000; c.readTimeout = 30_000; c.instanceFollowRedirects = true
        if (have > 0) c.setRequestProperty("Range", "bytes=$have-")
        val rc = c.responseCode
        if (rc !in 200..206) throw RuntimeException("http $rc")
        if (rc == 200) { have = 0; part.delete() }
        RandomAccessFile(part, "rw").use { raf ->
            raf.seek(have)
            c.inputStream.use { s -> val buf = ByteArray(64 * 1024); while (true) { val n = s.read(buf); if (n < 0) break; raf.write(buf, 0, n) } }
        }
        file.delete()
        if (!part.renameTo(file)) throw RuntimeException("rename")
    }

    // ---- التثبيت ----
    fun install(ctx: Context): Boolean {
        val r = ready.value ?: return false
        if (Build.VERSION.SDK_INT >= 26 && !ctx.packageManager.canRequestPackageInstalls()) {
            needAllow.value = true
            try { ctx.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + ctx.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) { }
            return false
        }
        needAllow.value = false
        // نتأكد تاني قبل التثبيت إن الملف ما اتغيّرش
        val cfg = Repo.appCfg.value
        if (verify(ctx, r.file, r.code, num(cfg, "apkSize"), str(cfg, "apkSha256"), str(cfg, "certSha256")) != null) {
            r.file.delete(); ready.value = null; return false
        }
        return try {
            val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".updates", r.file)
            ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
            DevLog.bump("updInstallTap"); true
        } catch (_: Exception) { false }
    }

    // ---- الإخفاء ----
    private fun cooled(code: Int) = System.currentTimeMillis() >= p().getLong("upd_next", 0L) || p().getInt("upd_next_code", 0) != code
    fun later(code: Int) {
        val n = (if (p().getInt("upd_dis_code", 0) == code) p().getInt("upd_dis", 0) else 0) + 1
        val gap = if (n >= 3) LATER_LONG_MS else LATER_MS
        p().edit().putInt("upd_dis_code", code).putInt("upd_dis", n).putInt("upd_next_code", code)
            .putLong("upd_next", System.currentTimeMillis() + gap).apply()
    }
    fun canShow(code: Int) = cooled(code)
}

/** النافذة: من تحت، هادية، بس للتحديث المهم الجاهز، وبعد 60 ثانية من فتح التطبيق ومن الرئيسية. */
@Composable
fun UpdateHost(onHome: Boolean) {
    val ctx = LocalContext.current
    val cfg by Repo.appCfg.collectAsState()
    var armed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(Updater.OPEN_DELAY_MS); armed = true }
    LaunchedEffect(armed, cfg) { if (armed || ((cfg["minCode"] as? Number)?.toInt() ?: 0) > Updater.installedCode(ctx)) Updater.check(ctx, cfg) }
    val rd by Updater.ready.collectAsState()
    val nd by Updater.needData.collectAsState()
    val allow by Updater.needAllow.collectAsState()
    var hidden by remember { mutableStateOf(false) }
    val code = rd?.code ?: nd?.code ?: return
    // حد أدنى إجباري: لو النسخة المثبّتة أقدم من minCode، الشاشة بتطلع من أي صفحة وما فيهاش «لاحقًا»
    val force = (((cfg["minCode"] as? Number)?.toInt() ?: 0) > Updater.installedCode(ctx)) && Updater.canInstall(cfg)
    if (!force && (!armed || !onHome || hidden || !Updater.canShow(code) || Repo.isAdmin.value)) return   // الإجباري بيظهر للأدمن كمان
    Dialog(onDismissRequest = { if (!force) { Updater.later(code); hidden = true } }, properties = androidx.compose.ui.window.DialogProperties(dismissOnBackPress = !force, dismissOnClickOutside = !force)) {
        (LocalView.current.parent as? DialogWindowProvider)?.window?.let { w -> w.setGravity(Gravity.BOTTOM); w.setDimAmount(0.45f) }
        Column(
            Modifier.fillMaxWidth().background(C.Card, RoundedCornerShape(22.dp)).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            val r = rd
            Text(if (r != null) "تحديث مهم جاهز للتثبيت" else "تحديث مهم متاح", fontWeight = FontWeight.Bold, fontSize = 18.sp)
            val name = r?.name ?: nd?.name.orEmpty()
            val notes = r?.notes ?: nd?.notes.orEmpty()
            if (name.isNotBlank()) Text("الإصدار $name", color = C.Muted, fontSize = 12.sp)
            if (notes.isNotBlank()) Text(notes, fontSize = 14.sp)
            if (r != null) {
                if (allow) Text("لازم تسمح لـ Filmko بتثبيت التحديثات من الإعدادات اللي اتفتحت، وبعدين ارجع واضغط «تثبيت الآن».", color = C.Muted, fontSize = 12.sp)
                Text("الأندرويد هيطلب منك تأكيد التثبيت بنفسك.", color = C.Muted, fontSize = 12.sp)
                Button(onClick = { Updater.install(ctx) }, modifier = Modifier.fillMaxWidth().height(48.dp), colors = ButtonDefaults.buttonColors()) { Text("تثبيت الآن") }
            } else {
                val mb = ((nd?.size ?: 0L) / 1_048_576L).coerceAtLeast(1)
                Text("هيتحمّل تلقائيًا لما تكون على واي فاي. لو عايز دلوقتي بالبيانات (حوالي $mb ميجا):", color = C.Muted, fontSize = 12.sp)
                Button(onClick = { Updater.allowDataOnce(ctx); hidden = true }, modifier = Modifier.fillMaxWidth().height(48.dp), colors = ButtonDefaults.buttonColors()) { Text("حمّل بالبيانات") }
            }
            if (force) Text("لازم تحدّث التطبيق عشان تكمّل.", color = C.Muted, fontSize = 12.sp)
            else TextButton(onClick = { Updater.later(code); hidden = true }, modifier = Modifier.fillMaxWidth()) { Text("لاحقًا", color = C.Muted) }
        }
    }
}
