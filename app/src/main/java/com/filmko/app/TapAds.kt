package com.filmko.app

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.annotation.SuppressLint
import android.graphics.Color as AColor
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.viewinterop.AndroidView
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * إعلان اللمس: بعد عدد معيّن من ضغطات المستخدم (وبشروط الفاصل والحد اليومي والجلسة)
 * يظهر شريط إعلان واضح أسفل الشاشة. الرابط لا يُفتح إلا لما المستخدم يضغط "فتح" بنفسه،
 * وزر الإغلاق ظاهر من أول لحظة. الإعدادات من لوحة الإدارة ← الإعلانات.
 */
object TapAds {
    class TapAd(val label: String, val url: String)

    val cfg = MutableStateFlow<Map<String, Any?>>(emptyMap())
    val pending = MutableStateFlow<TapAd?>(null)
    // لوحة الإعلان الداخلية (متصفح التطبيق نفسه) — رابط الإعلان الجاري عرضه
    val web = MutableStateFlow<String?>(null)

    // يضبطها الـ Host: لا نعدّ ضغطات ولا نعرض إعلانًا أثناء المشغّل ولوحة الإدارة
    @Volatile var suppressed = false

    private var taps = 0
    private var sessionShown = 0
    private var rr = 0
    private var downX = 0f
    private var downY = 0f
    private var downT = 0L

    private fun num(k: String, d: Int): Int = (cfg.value[k] as? Number)?.toInt() ?: d
    private val dayFmt by lazy { SimpleDateFormat("yyyyMMdd", Locale.US) }
    private var todayAt = 0L
    private var todayStr = ""
    // التاريخ بيتحسب مرة كل دقيقة بس (مش مع كل ضغطة) لتخفيف الحمل
    private fun today(): String {
        val n = System.currentTimeMillis()
        if (n - todayAt > 60_000L || todayStr.isEmpty()) { todayStr = dayFmt.format(Date(n)); todayAt = n }
        return todayStr
    }
    private fun dayCount(): Int =
        if (Repo.prefs.getString("tapDay", "") == today()) Repo.prefs.getInt("tapCnt", 0) else 0

    // ===== تشفير روابط الإعلانات (AES-256-GCM) =====
    // الروابط بتتخزن في config/tapAd مشفّرة (urlsEnc) والمفتاح في vkeys/tapad زي مفاتيح الفيديو،
    // فالرابط الحقيقي مش ظاهر في إعدادات الإعلان ولا في لقطات قاعدة البيانات.
    val key = MutableStateFlow<ByteArray?>(null)

    fun newKey(): ByteArray = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }

    fun encrypt(plain: String, k: ByteArray): String {
        val iv = ByteArray(12).also { java.security.SecureRandom().nextBytes(it) }
        val c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        c.init(javax.crypto.Cipher.ENCRYPT_MODE, javax.crypto.spec.SecretKeySpec(k, "AES"), javax.crypto.spec.GCMParameterSpec(128, iv))
        return android.util.Base64.encodeToString(iv + c.doFinal(plain.toByteArray(Charsets.UTF_8)), android.util.Base64.NO_WRAP)
    }

    fun decrypt(enc: String, k: ByteArray): String? = try {
        val all = android.util.Base64.decode(enc, android.util.Base64.NO_WRAP)
        val c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        c.init(javax.crypto.Cipher.DECRYPT_MODE, javax.crypto.spec.SecretKeySpec(k, "AES"), javax.crypto.spec.GCMParameterSpec(128, all.copyOfRange(0, 12)))
        String(c.doFinal(all, 12, all.size - 12), Charsets.UTF_8)
    } catch (_: Throwable) { null }

    // نص الروابط الصريح: من النسخة المشفرة لو موجودة، وإلا من الحقل القديم
    fun rawUrls(): String {
        val enc = (cfg.value["urlsEnc"] as? String).orEmpty()
        if (enc.isNotEmpty()) { val k = key.value; return if (k != null) decrypt(enc, k).orEmpty() else "" }
        return (cfg.value["urls"] as? String).orEmpty()
    }

    private var urlsSrc: String? = null
    private var urlsCache: List<String> = emptyList()
    fun urls(): List<String> {
        val src = rawUrls()
        if (src != urlsSrc) {
            urlsCache = src.lines().map { it.trim() }.filter { it.startsWith("https://") || it.startsWith("http://") }
            urlsSrc = src
        }
        return urlsCache
    }

    // السماح بالإعلان داخل المشغّل (اختياري من لوحة الإدارة، الافتراضي لأ)
    fun inPlayer(): Boolean = cfg.value["inPlayer"] == true

    fun showSecs(): Int = num("showSecs", 8).coerceIn(4, 30)

    // يُستدعى من MainActivity.dispatchTouchEvent
    fun onTouch(ev: MotionEvent, act: Activity) {
        if (!LEGACY_TAP) return   // نظام ضغطات Direct Link اتشال من الواجهة: الإعلانات للمشغّل والتحميل بس
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = ev.x; downY = ev.y; downT = ev.eventTime }
            MotionEvent.ACTION_UP -> {
                val moved = Math.hypot((ev.x - downX).toDouble(), (ev.y - downY).toDouble())
                // ضغطة حقيقية فقط (مش تمرير أو سحب)
                if (moved < 24 && ev.eventTime - downT < 350) onTap(act)
            }
        }
    }

    private fun ready(): Boolean {
        if (Ctl.adsOff || suppressed) return false
        val c = cfg.value
        if (c["enabled"] != true || urls().isEmpty()) return false
        val now = System.currentTimeMillis()
        val st = (c["startAt"] as? Number)?.toLong() ?: 0L
        val en = (c["endAt"] as? Number)?.toLong() ?: 0L
        if (st > 0 && now < st) return false
        if (en > 0 && now > en) return false
        val maxDay = num("maxPerDay", 6)
        if (maxDay > 0 && dayCount() >= maxDay) return false
        val maxSes = num("maxPerSession", 3)
        if (maxSes > 0 && sessionShown >= maxSes) return false
        val gap = gapMs()
        if (now - Repo.prefs.getLong("tapLast", 0L) < gap) return false
        return true
    }

    // الفاصل بين إعلانين بالثواني. 0 = مع كل ضغطة (فيه حد أمان 1.2 ثانية بس عشان ما يتفتحش مرتين من ضغطة واحدة
    // أو أثناء رجوع التطبيق). يقرأ الإعدادات القديمة بالدقائق لو الجديدة مش موجودة
    private fun gapMs(): Long {
        val s = (cfg.value["cooldownSecs"] as? Number)?.toLong() ?: (num("cooldownMin", 1) * 60L)
        return maxOf(s.coerceAtLeast(0L) * 1000L, 1_200L)
    }

    private fun isAuto(): Boolean = cfg.value["mode"] == "auto"

    fun closeSecs(): Int = num("closeSecs", 5).coerceIn(2, 30)

    // فتح مباشر (Direct Link): ضغطة واحدة تكفي والفاصل الزمني هو اللي بينظّم.
    // الإعلان بيظهر في لوحة من تحت التطبيق جوه متصفح التطبيق نفسه (WebView) من غير ما المستخدم يخرج،
    // وبيتقفل تلقائي بعد closeSecs ثانية (الافتراضي 5) ويتفرّغ من الذاكرة. المستخدم يقدر يقفله بنفسه في أي وقت.
    private fun fireAuto(@Suppress("UNUSED_PARAMETER") act: Activity, url: String) {
        web.value = url
        shown()
        Repo.prefs.edit().putInt("tapOpen", Repo.prefs.getInt("tapOpen", 0) + 1).apply()
    }

    private fun onTap(act: Activity) {
        if (pending.value != null || web.value != null || !ready()) return
        taps++
        if (taps < (if (isAuto()) 1 else num("everyTaps", 20).coerceAtLeast(5))) return
        val list = urls()
        if (list.isEmpty()) return
        taps = 0
        val url = list[rr++ % list.size]
        if (isAuto()) { fireAuto(act, url); return }
        pending.value = TapAd((cfg.value["label"] as? String).orEmpty().trim(), url)
    }

    fun shown() {
        DevLog.bump("adTap"); DevLog.event("ad", "تبويب إعلان")
        sessionShown++
        val p = Repo.prefs
        p.edit().putString("tapDay", today()).putInt("tapCnt", dayCount() + 1)
            .putLong("tapLast", System.currentTimeMillis())
            .putInt("tapImp", p.getInt("tapImp", 0) + 1).apply()
    }

    fun clicked() {
        DevLog.bump("adTapClick")
        Repo.prefs.edit().putInt("tapClk", Repo.prefs.getInt("tapClk", 0) + 1).apply()
        pending.value = null
    }

    // ===== بوابة الإعلان قبل التشغيل/التحميل (ظاهرة للمستخدم دائمًا، وبتتقفل بزر الإغلاق) =====
    class Gate(val url: String, val go: () -> Unit)
    val gateReq = MutableStateFlow<Gate?>(null)
    @Volatile private var gateLast = 0L
    private const val LEGACY_TAP = false
    fun gate(go: () -> Unit) {
        if (!LEGACY_TAP) { go(); return }
        val c = cfg.value
        val list = urls()
        val cool = ((c["gateCoolSecs"] as? Number)?.toLong() ?: 60L).coerceAtLeast(0L) * 1000L
        val now = System.currentTimeMillis()
        if (c["gate"] != true || list.isEmpty() || Ctl.adsOff || Repo.isAdmin.value || now - gateLast < cool || gateReq.value != null) { go(); return }
        gateLast = now
        DevLog.bump("adGate"); DevLog.event("ad", "بوابة: فُتح")
        gateReq.value = Gate(list[rr++ % list.size], go)
    }
    fun gateClose() {
        val g = gateReq.value ?: return
        gateReq.value = null
        DevLog.bump("adGateClose"); DevLog.bump("adUnlock")
        DevLog.event("ad", "بوابة: أُغلق")
        DevLog.event("ad", "بوابة: تم فتح التشغيل/التحميل")
        g.go()
    }

    fun dismiss() { pending.value = null; web.value = null }

    fun statsText(): String {
        val imp = Repo.prefs.getInt("tapImp", 0)
        val clk = Repo.prefs.getInt("tapClk", 0)
        val ctr = if (imp > 0) clk * 100 / imp else 0
        val auto = Repo.prefs.getInt("tapOpen", 0)
        return "على هذا الجهاز: ظهر $imp مرة • فُتح بضغطة المستخدم $clk • فتح تلقائي $auto • نسبة الفتح $ctr%"
    }
}

@Composable
fun TapAdHost(suppress: Boolean, modifier: Modifier = Modifier) {
    val ad by TapAds.pending.collectAsState()
    val webUrl by TapAds.web.collectAsState()
    val ctx = LocalContext.current
    SideEffect { TapAds.suppressed = suppress }
    LaunchedEffect(suppress) { if (suppress) TapAds.dismiss() }
    if (webUrl != null && !suppress) {
        TapAdSheet(webUrl!!, modifier)
        return
    }
    val gt by TapAds.gateReq.collectAsState()
    gt?.let { GateDialog(it.url) }
    val cur = ad ?: return
    var left by remember(cur) { mutableIntStateOf(TapAds.showSecs()) }
    LaunchedEffect(cur) {
        TapAds.shown()
        while (left > 0) { delay(1000); left-- }
        TapAds.dismiss()
    }
    Row(
        modifier.navigationBarsPadding().padding(12.dp).fillMaxWidth()
            .background(C.Card2, RoundedCornerShape(14.dp))
            .border(1.dp, C.Border, RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Pill("إعلان")
        Spacer(Modifier.width(8.dp))
        Text(
            cur.label.ifBlank { "إعلان ممول" }, color = C.Soft, fontSize = 13.sp,
            fontWeight = FontWeight.Bold, maxLines = 2, modifier = Modifier.weight(1f)
        )
        Spacer(Modifier.width(8.dp))
        BrandButton("فتح", { ctx.openUrl(cur.url); TapAds.clicked() }, h = 36.dp)
        Spacer(Modifier.width(8.dp))
        Text(
            "✕", color = C.Muted, fontSize = 18.sp,
            modifier = Modifier.clickable { TapAds.dismiss() }.padding(8.dp)
        )
    }
}

/** لوحة الإعلان من تحت التطبيق: WebView داخلي بارتفاع 60% من الشاشة، شغّال على كل إصدارات أندرويد. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun TapAdSheet(url: String, modifier: Modifier) {
    val autoClose = TapAds.cfg.value["returnToApp"] != false
    var left by remember(url) { mutableIntStateOf(TapAds.closeSecs()) }
    var expanded by remember(url) { mutableStateOf(false) }
    // العدّاد شغّال وهي مصغّرة بس؛ لو المستخدم كبّرها بتفضل لحد ما يقفلها هو
    LaunchedEffect(url, expanded) {
        if (autoClose && !expanded) {
            while (left > 0) { delay(1000); left-- }
            TapAds.dismiss()
        }
    }
    BackHandler { TapAds.dismiss() }
    val full = (LocalConfiguration.current.screenHeightDp * 0.5f).dp
    val h = if (expanded) full else 130.dp
    // تبويب ملتصق تحت التطبيق: مصغّر (شريط + إطلالة على صفحة الإعلان) وبالضغط عليه يتكبّر. التطبيق فوقه شغّال عادي.
    run {
        Column(
            modifier.fillMaxWidth().height(h).navigationBarsPadding()
                .background(C.Card2)
                .border(1.dp, C.Border)
        ) {
            Row(
                Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Pill("إعلان")
                Spacer(Modifier.width(8.dp))
                Text(
                    when {
                        expanded -> "اضغط لتصغير التبويب"
                        autoClose -> "اضغط لتكبير الإعلان • يُغلق بعد $left ثانية"
                        else -> "اضغط لتكبير الإعلان"
                    },
                    color = C.Soft, fontSize = 13.sp, modifier = Modifier.weight(1f)
                )
                Text(
                    "✕", color = C.Muted, fontSize = 20.sp,
                    modifier = Modifier.clickable { TapAds.dismiss() }.padding(10.dp)
                )
            }
            AndroidView(
                modifier = Modifier.fillMaxWidth().weight(1f),
                factory = { c ->
                    WebView(c).apply {
                        setBackgroundColor(AColor.WHITE)
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.javaScriptCanOpenWindowsAutomatically = false
                        settings.setSupportMultipleWindows(false)
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        webViewClient = object : WebViewClient() {
                            // كل الروابط تفضل جوه اللوحة؛ أي رابط تطبيق خارجي (intent:// وغيره) يتتجاهل
                            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                                val sc = r.url.scheme ?: return true
                                return !(sc == "http" || sc == "https")
                            }
                        }
                        loadUrl(url)
                    }
                },
                onRelease = { w ->
                    try { w.stopLoading(); w.loadUrl("about:blank"); w.removeAllViews(); w.destroy() } catch (_: Throwable) { }
                }
            )
        }
    }
}

/** بوابة الإعلان: شاشة ظاهرة فيها صفحة الإعلان داخل التطبيق، وزر الإغلاق ظاهر من أول لحظة. بعد الإغلاق يتفتح التشغيل/التحميل. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun GateDialog(url: String) {
    androidx.compose.ui.window.Dialog(
        onDismissRequest = { TapAds.gateClose() },
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, dismissOnBackPress = true, dismissOnClickOutside = false)
    ) {
        Column(Modifier.fillMaxSize().background(C.Card2)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Pill("إعلان")
                Spacer(Modifier.width(8.dp))
                Text("اقفل الإعلان للمتابعة", color = C.Soft, fontSize = 13.sp, modifier = Modifier.weight(1f))
                Text("✕ إغلاق ومتابعة", color = C.Soft, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.clickable { TapAds.gateClose() }.padding(10.dp))
            }
            AndroidView(
                modifier = Modifier.fillMaxWidth().weight(1f),
                factory = { c ->
                    WebView(c).apply {
                        setBackgroundColor(AColor.WHITE)
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.javaScriptCanOpenWindowsAutomatically = false
                        settings.setSupportMultipleWindows(false)
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                                val sc = r.url.scheme ?: return true
                                return !(sc == "http" || sc == "https")
                            }
                        }
                        loadUrl(url)
                    }
                },
                onRelease = { w -> try { w.stopLoading(); w.loadUrl("about:blank"); w.removeAllViews(); w.destroy() } catch (_: Throwable) { } }
            )
        }
    }
}
