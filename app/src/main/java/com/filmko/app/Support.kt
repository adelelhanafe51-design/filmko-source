package com.filmko.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.telephony.TelephonyManager
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.Locale

/**
 * زر «ادعمنا» (بديل كل طرق الإعلانات القديمة).
 *  - بيفتح رابط الدعم لما المستخدم يضغط بنفسه بس، ومفيش أي فتح تلقائي.
 *  - المكافأة بتتمنح بمجرد الضغط (مفيش طريقة نعرف بيها إن الإعلان اتشاف لحد آخره): ساعات بدون عرض طلب الدعم.
 *  - سقف: مرة كل 4 ساعات للمستخدم، مش في أول تشغيل، ومش وسط المشاهدة (بيظهر عند ضغط التحميل أو قبل التشغيل بس).
 *  - رابطين بالتبديل حسب الدولة (من لغة الجهاز / شريحة الاتصال، بدون موقع).
 * الأدمن بيضيف الرابط ويفعّله بس: كل الباقي تلقائي بقيم افتراضية.
 */
object Support {
    val cfg = MutableStateFlow<Map<String, Any?>>(emptyMap())
    class Req(val go: () -> Unit, val mid: Boolean = false, val dl: Boolean = false)
    val req = MutableStateFlow<Req?>(null)
    @Volatile private var watching = false

    private fun gapMs(): Long = ((cfg.value["gapMin"] as? Number)?.toLong() ?: 30L).coerceIn(0L, 1440L) * 60_000L
    private fun titleGapMs(): Long = ((cfg.value["titleHrs"] as? Number)?.toLong() ?: 12L).coerceIn(0L, 168L) * 3600_000L
    @Suppress("unused") const val GAP_MS = 30 * 60_000L           // أقل فاصل بين طلبين
    const val REWARD_MS = 3 * 3600_000L     // مدة «بدون طلب دعم» بعد الضغط

    fun watch() {
        if (watching) return
        watching = true
        Repo.db.collection("config").document("support").addSnapshotListener { s, _ -> cfg.value = s?.data?.let { Seal.open("support", it) } ?: emptyMap() }
    }

    /** دولة الجهاز (حرفين كبار) من شريحة الاتصال ثم لغة الجهاز. مفيش موقع. */
    fun country(ctx: Context): String {
        val tm = try { ctx.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager } catch (_: Exception) { null }
        val sim = try { tm?.simCountryIso ?: tm?.networkCountryIso } catch (_: Exception) { null }.orEmpty()
        return sim.ifBlank { Locale.getDefault().country }.uppercase(Locale.US)
    }

    /** الرابط المناسب: الأول اللي دولته متطابقة، وإلا أول رابط من غير دول. */
    fun link(ctx: Context): String {
        val l = (cfg.value["links"] as? List<*>).orEmpty().mapNotNull { it as? Map<*, *> }
        val c = country(ctx)
        fun urlOf(m: Map<*, *>) = (m["url"] as? String).orEmpty().trim()
        fun cs(m: Map<*, *>) = (m["countries"] as? String).orEmpty().uppercase(Locale.US).split(',', ' ', ';').filter { it.length == 2 }
        val withUrl = l.filter { urlOf(it).startsWith("http") }
        return withUrl.firstOrNull { c in cs(it) }?.let { urlOf(it) }
            ?: withUrl.firstOrNull { cs(it).isEmpty() }?.let { urlOf(it) }
            ?: withUrl.firstOrNull()?.let { urlOf(it) }.orEmpty()
    }

    private fun p() = Repo.prefs
    private fun firstRunOk(): Boolean {
        val now = System.currentTimeMillis()
        if (p().getLong("sup_first", 0L) == 0L) { p().edit().putLong("sup_first", now).apply(); return false }
        return now - p().getLong("sup_first", now) >= 24 * 3600_000L   // مش في أول يوم
    }

    private fun log(m: String) { try { android.util.Log.i("FilmkoAd", m) } catch (_: Throwable) {} }

    /** سبب القرار بالظبط: ok أو سبب التخطي — بيتسجل في اللوج لكل ضغطة */
    fun why(ctx: Context): String {
        if (cfg.value["enabled"] != true) return "disabled"
        if (link(ctx).isBlank()) return "nolink"
        if (Ctl.adsOff) return "adsoff"
        val now = System.currentTimeMillis()
        val left = gapMs() - (now - p().getLong("sup_last", 0L))
        if (left > 0) return "gap_" + (left / 1000) + "s"
        return "ok"
    }

    fun due(ctx: Context): Boolean = why(ctx) == "ok"

    /** يشتغل عند ضغط التحميل أو التشغيل. لو مش وقته بيكمل علطول من غير أي نافذة. */
    const val TITLE_GAP_MS = 12 * 3600_000L  // نفس العنوان: مرة لكل مرحلة كل 12 ساعة
    private fun titleOk(kind: String, titleId: String): Boolean =
        System.currentTimeMillis() - p().getLong("sup_${kind}_$titleId", 0L) >= titleGapMs()

    /** عند فتح العنوان (تشغيل أو تحميل). مرة لكل عنوان كل 12 ساعة. المتابعة تشتغل دايمًا. */
    fun gate(ctx: Context, titleId: String = "", dl: Boolean = false, go: () -> Unit) {
        val w = why(ctx)
        if (w != "ok") { log("gate dl=" + dl + " skip=" + w); go(); return }
        if (req.value != null) { log("gate dl=" + dl + " skip=busy"); go(); return }
        if (titleId.isNotEmpty() && !titleOk("s", titleId)) { log("gate dl=" + dl + " skip=title_gap"); go(); return }
        log("gate dl=" + dl + " FIRED title=" + titleId.take(20))
        p().edit().putLong("sup_last", System.currentTimeMillis()).putLong("sup_s_$titleId", System.currentTimeMillis()).apply()
        DevLog.bump("supportShown")
        req.value = Req(go, dl = dl)
    }

    fun secs(key: String, def: Int): Int = ((cfg.value[key] as? Number)?.toInt() ?: def).coerceIn(2, 15)

    /** منتصف الفيلم: يرجّع true لو عرض البطاقة (المشغل يكون وقف، و go بتكمّله). مرة لكل عنوان كل 12 ساعة. */
    fun midGate(ctx: Context, titleId: String, go: () -> Unit): Boolean {
        val w = why(ctx)
        if (w != "ok") { log("mid skip=" + w); return false }
        if (req.value != null) { log("mid skip=busy"); return false }
        if (!titleOk("m", titleId)) { log("mid skip=title_gap"); return false }
        log("mid FIRED title=" + titleId.take(20))
        p().edit().putLong("sup_last", System.currentTimeMillis()).putLong("sup_m_$titleId", System.currentTimeMillis()).apply()
        DevLog.bump("supportShownMid")
        req.value = Req(go, mid = true)
        return true
    }

    fun noteFail() { DevLog.bump("adFail") }
    fun noteShown() { DevLog.bump("adInterstitial") }

    fun open(ctx: Context) {
        val u = link(ctx)
        if (u.isBlank()) return
        p().edit().putLong("sup_until", System.currentTimeMillis() + REWARD_MS).apply()
        DevLog.bump("supportTap")
        try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) { }
    }
}

@Composable
fun SupportHost() {
    val r by Support.req.collectAsState()
    val cur = r ?: return
    androidx.compose.runtime.LaunchedEffect(cur) {
        try { android.util.Log.i("FilmkoAd", "host show dl=" + cur.dl + " mid=" + cur.mid) } catch (_: Throwable) {}
    }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var phase by androidx.compose.runtime.remember(cur) { androidx.compose.runtime.mutableStateOf(1) } // الإعلان فورًا جوه التطبيق
    val adSecs = Support.secs("adSecs", 5)
    val total = adSecs
    var left by androidx.compose.runtime.remember(cur) { androidx.compose.runtime.mutableStateOf(adSecs) }
    var shown by androidx.compose.runtime.remember(cur) { androidx.compose.runtime.mutableStateOf(false) }
    val url = remember(cur) { Support.link(ctx) }
    var entered by androidx.compose.runtime.remember(cur) { androidx.compose.runtime.mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(cur) { entered = true }
    var closing by androidx.compose.runtime.remember(cur) { androidx.compose.runtime.mutableStateOf(false) }
    fun finish() { if (Support.req.value === cur) { Support.req.value = null; cur.go() } }
    // الإغلاق بحركة قصيرة (تلاشي + تصغير) وبعدها بس يتنفّذ التشغيل/التحميل ويتدمّر الـWebView
    fun done() { closing = true }
    androidx.compose.runtime.LaunchedEffect(closing) { if (closing) { kotlinx.coroutines.delay(260); finish() } }
    val clAlpha by androidx.compose.animation.core.animateFloatAsState(if (closing) 0f else if (entered) 1f else 0f, androidx.compose.animation.core.tween(240), label = "adAlpha")
    val clScale by androidx.compose.animation.core.animateFloatAsState(if (closing) 0.92f else if (entered) 1f else 0.85f, androidx.compose.animation.core.spring(dampingRatio = 0.6f, stiffness = 300f), label = "adScale")
    var tries by androidx.compose.runtime.remember(cur) { androidx.compose.runtime.mutableStateOf(0) }
    var failed by androidx.compose.runtime.remember(cur) { androidx.compose.runtime.mutableStateOf(false) }
    val wv = androidx.compose.runtime.remember(cur) { arrayOfNulls<android.webkit.WebView>(1) }
    // الإعلان لازم يتحمّل ويظهر فعلًا، وبعدها العد الكامل. لو فشل: محاولة تانية، ولو فشل برضه (رابط ميت / مفيش نت) نعدّي المشاهد بعد مهلة أطول.
    androidx.compose.runtime.LaunchedEffect(cur) {
        if (url.isBlank()) { done(); return@LaunchedEffect }
        // سقف صارم: الإعلان مايقدرش يعلّق التطبيق. لو الرابط ميت أو مش بيفتح، بعد 20 ثانية بنعدّي المشاهد عادي
        val until = System.currentTimeMillis() + 20_000L
        var w = 0
        while (!shown && System.currentTimeMillis() < until) {
            kotlinx.coroutines.delay(1000); w++
            if ((failed || w >= 8) && tries < 2) {
                tries++; failed = false; w = 0
                kotlinx.coroutines.delay(minOf(4_000L, 1_500L * tries))
                wv[0]?.loadUrl(url)
            }
        }
        if (!shown) { Support.noteFail(); done(); return@LaunchedEffect }
        while (left > -3) { kotlinx.coroutines.delay(1000); left -= 1 }
        Support.noteShown(); done()
    }
    val noBack = androidx.compose.ui.window.DialogProperties(
        dismissOnBackPress = false, dismissOnClickOutside = false, usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    androidx.compose.ui.window.Dialog(onDismissRequest = { }, properties = noBack) {
        if (phase == 0) {
            androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().graphicsLayer { alpha = clAlpha }.background(androidx.compose.ui.graphics.Color(0xCC000000)), contentAlignment = androidx.compose.ui.Alignment.Center) {
                Column(
                    Modifier.widthIn(max = 400.dp).fillMaxWidth(0.88f)
                        .heightIn(max = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp.dp * 0.92f)
                        .background(C.Card, androidx.compose.foundation.shape.RoundedCornerShape(24.dp))
                        .verticalScroll(androidx.compose.foundation.rememberScrollState())
                        .padding(if (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp < 420) 14.dp else 22.dp),
                    horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(if (cur.mid) "استراحة قصيرة" else "قبل ما نبدأ", fontWeight = FontWeight.Bold, fontSize = 20.sp)
                    Text("Filmko مجاني بفضل دعمكم. إعلان قصير وبعدها تكمّل.", color = C.Muted, fontSize = 13.sp,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    Button(
                        onClick = { if (url.isBlank()) done() else phase = 1 },
                        modifier = Modifier.fillMaxWidth().height(50.dp), colors = ButtonDefaults.buttonColors()
                    ) { Text(if (cur.dl) "متابعة التحميل" else if (cur.mid) "متابعة المشاهدة" else "كمّل", fontWeight = FontWeight.Bold) }
                }
            }
        } else {
            androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().graphicsLayer { alpha = clAlpha }.background(androidx.compose.ui.graphics.Color(0xE6000000)), contentAlignment = androidx.compose.ui.Alignment.Center) {
              androidx.compose.foundation.layout.Box(
                Modifier.widthIn(max = 340.dp).fillMaxWidth(0.68f).fillMaxHeight(0.55f).graphicsLayer { scaleX = clScale; scaleY = clScale }
                    .clip(androidx.compose.foundation.shape.RoundedCornerShape(20.dp)).background(C.Card).border(1.5.dp, C.BrandBrush, androidx.compose.foundation.shape.RoundedCornerShape(20.dp))
              ) {
                androidx.compose.ui.viewinterop.AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { c ->
                        android.webkit.WebView(c).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                            settings.loadWithOverviewMode = true; settings.useWideViewPort = true
                            settings.javaScriptCanOpenWindowsAutomatically = false
                            setBackgroundColor(android.graphics.Color.parseColor("#161616"))
                            webViewClient = object : android.webkit.WebViewClient() {
                                // داخل الإطار بس: ما نسيبش الصفحة تفتح تطبيقات أو روابط خارجية
                                override fun onPageFinished(v: android.webkit.WebView?, u: String?) { if (!failed) shown = true }
                                override fun onReceivedError(v: android.webkit.WebView?, rq: android.webkit.WebResourceRequest?, e: android.webkit.WebResourceError?) { if (rq?.isForMainFrame == true) failed = true }
                                override fun shouldOverrideUrlLoading(v: android.webkit.WebView?, rq: android.webkit.WebResourceRequest?): Boolean =
                                    rq?.url?.scheme?.startsWith("http") != true
                            }
                            wv[0] = this
                            loadUrl(url)
                        }
                    },
                    onRelease = { w -> w.stopLoading(); w.postDelayed({ w.destroy() }, 600L) }
                )
                if (shown && total > 0) androidx.compose.material3.LinearProgressIndicator(progress = { (1f - (left.coerceAtLeast(0).toFloat() / total)).coerceIn(0f, 1f) }, modifier = Modifier.align(androidx.compose.ui.Alignment.BottomCenter).fillMaxWidth().height(4.dp), color = C.Green, trackColor = C.Border)
                if (!shown) androidx.compose.material3.CircularProgressIndicator(Modifier.align(androidx.compose.ui.Alignment.Center).size(34.dp), color = androidx.compose.ui.graphics.Color.White, strokeWidth = 3.dp)
                androidx.compose.foundation.layout.Box(Modifier.align(androidx.compose.ui.Alignment.TopEnd).padding(10.dp)) {
                    if (left > 0) Text("$left", color = androidx.compose.ui.graphics.Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp,
                        modifier = Modifier.background(androidx.compose.ui.graphics.Color(0x99000000), androidx.compose.foundation.shape.CircleShape).padding(horizontal = 14.dp, vertical = 8.dp))
                    else Text("✕", color = androidx.compose.ui.graphics.Color.White, fontWeight = FontWeight.Bold, fontSize = 20.sp,
                        modifier = Modifier.background(androidx.compose.ui.graphics.Color(0x99000000), androidx.compose.foundation.shape.CircleShape)
                            .androidx_click { Support.noteShown(); done() }.padding(horizontal = 14.dp, vertical = 8.dp))
                }
              }
            }
        }
    }
}

private fun Modifier.androidx_click(f: () -> Unit): Modifier = this.clickable(onClick = f)
