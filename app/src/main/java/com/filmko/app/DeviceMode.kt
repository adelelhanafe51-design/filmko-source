package com.filmko.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.google.firebase.firestore.FieldValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

/**
 * وضع الجهاز المخصص: الجهاز يفضل شغال وياخد مهام التهيئة اللي محتاجة متصفح.
 * بيفتح صفحة الموقع في WebView حقيقي (محرك كروم اللي على الموبايل، نفس آي بي الجهاز)،
 * بيسيب تحدي الحماية يعدي طبيعي بالـJS، وبعدين يدّي HTML النهائي لنفس محللات DeviceHunt.
 * ممنوع أي تخطي: كابتشا أو تحدي بشري = يتسجل ونقف على المهمة دي.
 */
object DeviceMode {
    const val KEY = "device_mode_on"

    /** الافتراضي مقفول. مفيش أي حاجة بتشتغل غير لما المفتاح في «تهيئة الروابط» يتفتح. */
    fun isOn(): Boolean = try { Repo.prefs.getBoolean(KEY, false) } catch (_: Throwable) { false }

    /** سطر حالة ظاهر في شاشة التهيئة: كل خطوة وأي فشل بوضوح */
    val status = kotlinx.coroutines.flow.MutableStateFlow("لسه ما بدأش")
    private val started = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * تشغيل تلقائي بالترتيب: الإعدادات من السيرفر ← فك المفاتيح ← صلاحية الأدمن ← تشغيل الخدمة.
     * أي فشل يتسجل في status وتتكرر المحاولة بعد دقيقة من غير أي ضغطة.
     */
    fun autoStart(ctx: Context) {
        if (!started.compareAndSet(false, true)) return
        kotlinx.coroutines.GlobalScope.launch(Dispatchers.IO) {
            var running = false
            while (true) {
                try {
                    if (!isOn()) { status.value = "مقفول من المفتاح"; if (running) { stop(ctx); running = false } }
                    else if (running) { status.value = "شغال" }
                    else {
                        status.value = "1/4 بقرا الإعدادات من السيرفر"
                        val okCfg = withTimeoutOrNull(15_000L) { Sources.loadAll(); Integ.loadAll(); true } ?: false
                        if (!okCfg) status.value = "فشل قراءة الإعدادات من السيرفر، محاولة تانية بعد دقيقة"
                        else {
                            status.value = "2/4 بفك المفاتيح المشفرة"
                            if (Integ.get(Integ.VIDLINK).key.isBlank()) status.value = "فشل فك المفاتيح (vidlink فاضي)، محاولة تانية بعد دقيقة"
                            else if (!Repo.isAdmin.value) status.value = "3/4 مستني دخول الأدمن، محاولة تانية بعد دقيقة"
                            else {
                                status.value = "4/4 بشغّل الوضع"
                                withContext(Dispatchers.Main) { start(ctx) }
                                running = true
                                status.value = "شغال"
                            }
                        }
                    }
                } catch (e: Throwable) {
                    status.value = "فشل: ${e.message?.take(60)}، محاولة تانية بعد دقيقة"
                }
                delay(if (running) 60_000L else 60_000L)
            }
        }
    }

    fun setOn(ctx: Context, on: Boolean) {
        try { Repo.prefs.edit().putBoolean(KEY, on).apply() } catch (_: Throwable) {}
        if (on) start(ctx) else stop(ctx)
    }

    fun start(ctx: Context) {
        try { ContextCompat.startForegroundService(ctx, Intent(ctx, DeviceModeService::class.java)) } catch (_: Throwable) {}
    }

    fun stop(ctx: Context) {
        try { ctx.stopService(Intent(ctx, DeviceModeService::class.java)) } catch (_: Throwable) {}
    }

    /** المفتاح بيتقفل: الخدمة تقف، الإشعار يتمسح، والقنوات تتشال. مفيش حاجة فاضلة شغالة. */
    fun killAll(ctx: Context) {
        try { Repo.prefs.edit().putBoolean(KEY, false).apply() } catch (_: Throwable) {}
        stop(ctx)
        try {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
            nm.cancel(4407); nm.cancel(4408)
            nm.deleteNotificationChannel("device_mode"); nm.deleteNotificationChannel("device_ask")
        } catch (_: Throwable) {}
    }
}

/** عرض صفحة في WebView حقيقي وترجيع HTML بعد ما تستقر. واحد في المرة عشان الذاكرة. */
object WebRender {
    data class Out(val html: String?, val challenged: Boolean, val captcha: Boolean)

    private val CHALLENGE = listOf(
        "just a moment", "cf-chl", "challenge-platform", "attention required",
        "verify you are human", "checking your browser", "ddos protection"
    )
    private val CAPTCHA = listOf("g-recaptcha", "hcaptcha.com", "cf-turnstile", "recaptcha/api", "captcha-container")

    private val lock = Mutex()

    suspend fun render(ctx: Context, url: String, settleMs: Long = 7000, maxMs: Long = 30000): Out = lock.withLock {
        withContext(Dispatchers.Main) {
            suspendCoroutine<Out> { cont ->
                val app = ctx.applicationContext
                val wv = try { WebView(app) } catch (_: Throwable) { null }
                if (wv == null) { cont.resume(Out(null, false, false)); return@suspendCoroutine }
                var done = false
                val finish: (Out) -> Unit = { o ->
                    if (!done) {
                        done = true
                        try { wv.stopLoading() } catch (_: Throwable) {}
                        try { wv.loadUrl("about:blank") } catch (_: Throwable) {}
                        // تنضيف كامل بعد كل مهمة: كاش، فورمات، تاريخ، كوكيز، وبعدين destroy
                        try { wv.clearCache(true) } catch (_: Throwable) {}
                        try { wv.clearFormData() } catch (_: Throwable) {}
                        try { wv.clearHistory() } catch (_: Throwable) {}
                        try { android.webkit.WebStorage.getInstance().deleteAllData() } catch (_: Throwable) {}
                        try { val keep = (System.currentTimeMillis() - Repo.prefs.getLong("solved_at", 0L)) < 12L * 3600_000L; if (!keep) android.webkit.CookieManager.getInstance().removeAllCookies(null); android.webkit.CookieManager.getInstance().flush() } catch (_: Throwable) {}
                        try { wv.destroy() } catch (_: Throwable) {}
                        cont.resume(o)
                    }
                }
                try {
                    val s = wv.settings
                    s.javaScriptEnabled = true
                    s.domStorageEnabled = true
                    s.loadsImagesAutomatically = false
                    s.blockNetworkImage = true
                    wv.webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView?, u: String?) {
                            Handler(Looper.getMainLooper()).postDelayed({ grab(wv, finish) }, settleMs)
                        }
                        override fun onReceivedError(view: WebView?, r: WebResourceRequest?, e: WebResourceError?) {}
                    }
                    Handler(Looper.getMainLooper()).postDelayed({ finish(Out(null, false, false)) }, maxMs)
                    wv.loadUrl(url)
                } catch (_: Throwable) { finish(Out(null, false, false)) }
            }
        }
    }

    private fun grab(wv: WebView, done: (Out) -> Unit) {
        try {
            wv.evaluateJavascript("(function(){try{return document.documentElement.outerHTML}catch(e){return ''}})()") { raw ->
                val html = decodeJs(raw)
                val low = html.take(120000).lowercase()
                val ch = CHALLENGE.any { it in low }
                val cap = CAPTCHA.any { it in low }
                done(Out(if (ch || cap) null else html, ch, cap))
            }
        } catch (_: Throwable) { done(Out(null, false, false)) }
    }

    private fun decodeJs(raw: String?): String {
        if (raw.isNullOrBlank() || raw == "null") return ""
        return try { org.json.JSONTokener(raw).nextValue() as? String ?: "" } catch (_: Throwable) { "" }
    }
}

class DeviceModeService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val busy = AtomicBoolean(false)
    private val CH = "device_mode"
    private val FG_ID = 4407

    override fun onBind(intent: Intent?): IBinder? = null

    private fun channel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(NotificationChannel(CH, "وضع الجهاز المخصص", NotificationManager.IMPORTANCE_MIN).apply { setShowBadge(false); lockscreenVisibility = Notification.VISIBILITY_SECRET })
        }
    }

    private fun note(text: String): Notification = NotificationCompat.Builder(this, CH)
        .setSmallIcon(android.R.drawable.stat_notify_sync)
        .setContentTitle("وضع الجهاز المخصص")
        .setContentText(text)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setSilent(true)
        .setPriority(NotificationCompat.PRIORITY_MIN)
        .setVisibility(NotificationCompat.VISIBILITY_SECRET)
        .build()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        channel()
        val n = note("شغال")
        if (Build.VERSION.SDK_INT >= 29) startForeground(FG_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(FG_ID, n)
        scope.launch { loop() }
        return START_STICKY
    }

    override fun onDestroy() {
        try { scope.cancel() } catch (_: Throwable) {}
        super.onDestroy()
    }

    private suspend fun loop() {
        while (scope.isActive) {
            try { tick() } catch (_: Throwable) {}
            delay(20_000)
        }
    }

    private fun nm(): NotificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private var lastAsk = 0L
    /** إشعار للمستخدم يفتح الصفحة ويحلها بنفسه. مرة كل 30 دقيقة بالكتير. التطبيق مش بيحل ولا بيتخطى. */
    private fun askUser(url: String) {
        val now = System.currentTimeMillis()
        if (now - lastAsk < 30 * 60_000L) return
        lastAsk = now
        try {
            val host = try { java.net.URI(url).let { it.scheme + "://" + it.host + "/" } } catch (_: Throwable) { url }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel("device_ask", "محتاج تدخلك", NotificationManager.IMPORTANCE_HIGH))
            val i = Intent(this, SolveActivity::class.java).putExtra("url", host).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val flags = android.app.PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) android.app.PendingIntent.FLAG_IMMUTABLE else 0)
            val pi = android.app.PendingIntent.getActivity(this, 7, i, flags)
            nm.notify(4408, NotificationCompat.Builder(this, "device_ask")
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentTitle("الموقع طلب كابتشا")
                .setContentText("افتح الصفحة وحلها بنفسك مرة، والتهيئة تكمل لوحدها")
                .setAutoCancel(true).setContentIntent(pi).setPriority(NotificationCompat.PRIORITY_HIGH).build())
        } catch (_: Throwable) {}
    }

    private suspend fun tick() {
        if (!busy.compareAndSet(false, true)) return
        try {
            if (!AdminSession.ensure()) { android.util.Log.w("devmode", "مفيش جلسة إدارة — قراءة prepjobs اتأجلت"); return }
            val qs = Repo.db.collection("prepjobs").whereEqualTo("state", "searching").get().await()
            for (d in qs.documents) {
                val site = (d.getString("needsBrowser") ?: "").trim()
                if (site.isBlank()) continue
                val names = listOfNotNull(d.getString("name"), d.getString("title"), d.getString("otitle"), d.getString("atitle"))
                    .map { it.trim() }.filter { it.isNotBlank() }.distinct()
                if (names.isEmpty()) continue
                val log = TimedLog()
                DeviceHunt.renderer = { url: String ->
                    val r = WebRender.render(this@DeviceModeService, url)
                    when {
                        r.captcha -> { log.add("كابتشا على $url — محتاج تدخل، وقفت"); askUser(url); null }
                        r.challenged -> { log.add("تحدي حماية على $url — لسه واقف"); askUser(url); null }
                        else -> r.html
                    }
                }
                val found = try {
                    withTimeoutOrNull(180_000) {
                        DeviceHunt.hunt(names, d.getString("kind") ?: "", listOf(site to ""), log)
                    }
                } finally {
                    DeviceHunt.renderer = null
                }
                if (found.isNullOrEmpty()) {
                    try { d.reference.update(mapOf("log" to log.takeLast(20))).await() } catch (_: Throwable) {}
                    continue
                }
                val verified = try { DeviceHunt.verifyOnDevice(found, log) } catch (_: Throwable) { emptyList() }
                if (verified.isEmpty()) {
                    try {
                        d.reference.update(mapOf("log" to (log.takeLast(19) + tlStamp("لاقى ${found.size} لينك بس ولا واحد رد من الجهاز")))).await()
                    } catch (_: Throwable) {}
                    continue
                }
                try {
                    d.reference.update(mapOf(
                        "state" to "found",
                        "links" to verified.take(1000).map { mapOf("u" to it.u, "q" to it.q, "s" to it.s, "e" to it.e) },
                        "dv" to true,
                        "needsBrowser" to FieldValue.delete(),
                        "log" to log.takeLast(20),
                        "foundAt" to System.currentTimeMillis(),
                    )).await()
                } catch (_: Throwable) {}
            }
        } finally { busy.set(false) }
    }
}


/** سطر لوج بوقته (HH:mm:ss بتوقيت الجهاز) عشان السجل اللحظي يعرض كل خطوة بوقتها */
fun tlStamp(t: String): String = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date()) + "  " + t

class TimedLog : java.util.ArrayList<String>() {
    override fun add(element: String): Boolean = super.add(tlStamp(element))
}
