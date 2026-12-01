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

    /** الافتراضي مفعّل لو مفيش إعداد محفوظ. المفتاح في شاشة التهيئة يقدر يطفيه. */
    fun isOn(): Boolean = try { Repo.prefs.getBoolean(KEY, true) } catch (_: Throwable) { true }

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
                            else if (!Repo.isAdmin.value) {
                                // استرجاع تلقائي لجلسة الإدارة المحفوظة على الجهاز: مفيش أي خطوة يدوية
                                val why = Repo.restoreAdmin()
                                if (why == null) status.value = "4/4 بشغّل الوضع"
                                else status.value = "الوضع مستني تفعيل الإدارة مرة واحدة على الجهاز: $why"
                            }
                            if (Repo.isAdmin.value) {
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
}

/** عرض صفحة في WebView حقيقي. جلسة واحدة لكل مهمة: WebView واحد من أول البحث لآخر حلقة. */
/** طابور المهام: مهمة واحدة في المرة، والتانية تستنى دورها (مفيش مهمتين على نفس الجلسة) */
object WebQueue {
    private val gate = Mutex()
    suspend fun <T> run(block: suspend () -> T): T = gate.withLock { block() }
}

/**
 * جلسة عرض واحدة لمهمة واحدة: WebView خاص بيها بكوكيز وتخزين مستمرين على القرص.
 * مفيش حالة مشتركة بين المهام: كل مهمة بتفتح جلستها وتقفلها في الاخر.
 */
class WebSession(ctx: Context) {
    data class Out(val html: String?, val challenged: Boolean, val captcha: Boolean, val finalUrl: String?, val nav: List<String> = emptyList(), val how: String = "", val links: List<String> = emptyList())

    private val app: Context = ctx.applicationContext
    private var wv: WebView? = null
    private var hops: Int = 0
    // كل رابط فيديو الپلاير نفسه طلبه (jetload/vk/reva) — الـHTML لوحده مبيبقاش فيه
    private val hits = mutableListOf<String>()
    val id: String = "s" + System.currentTimeMillis().toString(36)
    // سطر لكل خطوة جوه البوابة، عشان اللوج يقولنا فشلت فين بالظبط
    val steps = mutableListOf<String>()
    private var t0 = 0L
    private var consoleSeen = 0
    // آخر صفحة وقفت عليها البوابة ونصّها، عشان المستند يحمل الدليل من أول تشغيل
    @Volatile var gateHtml: String? = null
    @Volatile var gateUrl: String? = null
    /** الصفحة اللي قبل البوابة (صفحة الفيلم) — البوابة بتتفتح بعدها في نفس الجلسة، مش على طول */
    @Volatile var gateRef: String? = null
    /** آخر /watching/?token= عدّت في الجلسة — بيتحفظ للمهمة عشان المرة الجاية تبدأ منه على طول */
    @Volatile var tokenUrl: String? = null
    /** الرابط اللي البوابة اتفتحت بيه (loadon/?link=) — هو اللي يتحفظ، مش الصفحة اللي وقفت عليها */
    @Volatile var gateEntryUrl: String? = null
    /** الموقع طلب تحقق بشري: بننبّه المستخدم يعمله بنفسه في نفس الجلسة */
    var onNeedUser: ((String) -> Unit)? = null

    private fun note(m: String) {
        val el = if (t0 == 0L) 0L else (System.currentTimeMillis() - t0) / 1000
        val s = "بوابة +" + el + "ث: " + m
        steps.add(s)
        try { android.util.Log.i("FilmkoGate", s) } catch (_: Throwable) {}
    }

    fun hopCount(): Int = hops

    suspend fun open() { withContext(Dispatchers.Main) { if (wv == null) wv = make() } }

    suspend fun close() { withContext(Dispatchers.Main) { closeLocked() } }
    /** رجوع في نفس التاب — من غير إعادة تحميل ولا تاب جديد */
    suspend fun back() = withContext(Dispatchers.Main) { try { if (wv?.canGoBack() == true) wv?.goBack() } catch (_: Throwable) {} }

    /**
     * جلسة جديدة لكل حلقة/مهمة: بنقفل الـWebView وبنمسح كل كوكيز المتصفح ومساحة التخزين
     * قبل ما الصفحة تفتح، فالتوكن اللي الموقع بيديه بيتولد للحلقة دي بس، والانتظار بتاعها هي.
     * الكاش مش بنمسحه: مش محتاجينه وبيبطّأ.
     */
    suspend fun freshSession() = withContext(Dispatchers.Main) {
        closeLocked()
        try { android.webkit.CookieManager.getInstance().removeAllCookies(null) } catch (_: Throwable) {}
        try { android.webkit.CookieManager.getInstance().flush() } catch (_: Throwable) {}
        try { android.webkit.WebStorage.getInstance().deleteAllData() } catch (_: Throwable) {}
    }

    private fun make(): WebView? {
        val w = try { WebView(app) } catch (_: Throwable) { return null }
        try {
            val s = w.settings
            s.javaScriptEnabled = true
            s.domStorageEnabled = true
            s.databaseEnabled = true
            s.loadsImagesAutomatically = false
            s.blockNetworkImage = true
            s.cacheMode = android.webkit.WebSettings.LOAD_DEFAULT
            s.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        } catch (_: Throwable) {}
        try {
            val cm = android.webkit.CookieManager.getInstance()
            cm.setAcceptCookie(true)
            cm.setAcceptThirdPartyCookies(w, true)
        } catch (_: Throwable) {}
        // البوابة بتفتح أحيانًا في نافذة/تاب جديد: بنسمح بيها وبنرجّعها لنفس الـWebView
        try {
            w.settings.setSupportMultipleWindows(true)
            w.settings.javaScriptCanOpenWindowsAutomatically = true
        } catch (_: Throwable) {}
        // أي رابط تحميل مباشر الـWebView بيطلبه بنفسه (زرار عليه download أو ملف بيفتح في المتصفح)
        try {
            w.setDownloadListener { url, _, _, _, _ ->
                val u = try { url ?: "" } catch (_: Throwable) { "" }
                if (u.isNotBlank()) {
                    note("رابط تحميل مباشر: " + u.take(120))
                    synchronized(hits) { if (!hits.contains(u)) hits.add(u) }
                }
            }
        } catch (_: Throwable) {}
        try {
            w.webChromeClient = object : android.webkit.WebChromeClient() {
                override fun onConsoleMessage(m: android.webkit.ConsoleMessage?): Boolean {
                    try {
                        val t = (m?.message() ?: "").take(180)
                        if (t.isNotBlank() && consoleSeen < 15) { consoleSeen++; note("console: " + t) }
                    } catch (_: Throwable) {}
                    return true
                }

                override fun onCreateWindow(view: android.webkit.WebView?, isDialog: Boolean, isUserGesture: Boolean, resultMsg: android.os.Message?): Boolean {
                    val tr = try { resultMsg?.obj as? android.webkit.WebView.WebViewTransport } catch (_: Throwable) { null } ?: return false
                    val tmp = try { android.webkit.WebView(app) } catch (_: Throwable) { null } ?: return false
                    tmp.webViewClient = object : android.webkit.WebViewClient() {
                        private fun go(u: String?) {
                            val x = u ?: return
                            note("نافذة جديدة: " + x.take(120))
                            synchronized(hits) { if (!hits.contains(x)) hits.add(x) }
                            try { w.loadUrl(x) } catch (_: Throwable) {}
                        }
                        override fun shouldOverrideUrlLoading(v: android.webkit.WebView?, req: android.webkit.WebResourceRequest?): Boolean { go(req?.url?.toString()); return true }
                        @Suppress("DEPRECATION")
                        override fun shouldOverrideUrlLoading(v: android.webkit.WebView?, u: String?): Boolean { go(u); return true }
                    }
                    tr.webView = tmp
                    try { resultMsg?.sendToTarget() } catch (_: Throwable) { return false }
                    return true
                }
            }
        } catch (_: Throwable) {}
        return w
    }

    // قفل الجلسة في آخر المهمة بس. مفيش مسح كوكيز ولا كاش ولا تخزين: الجلسة بتتستخدم تاني بعد إعادة التشغيل
    private fun closeLocked() {
        val w = wv ?: return
        wv = null
        try { w.stopLoading() } catch (_: Throwable) {}
        try { android.webkit.CookieManager.getInstance().flush() } catch (_: Throwable) {}
        try { w.destroy() } catch (_: Throwable) {}
    }

    suspend fun render(url: String, settleMs: Long = 15000, maxMs: Long = 60000, click: Boolean = false): Out = withContext(Dispatchers.Main) {
        var cur = wv
        if (cur == null) { cur = make(); wv = cur }
        val web = cur
        if (web == null) return@withContext Out(null, false, false, null)
        hops += 1
        val nav = mutableListOf(url)
        suspendCoroutine<Out> { cont ->
            var done = false
            var landed = url
            val finish: (Out) -> Unit = { o ->
                if (!done) {
                    done = true
                    try { web.stopLoading() } catch (_: Throwable) {}
                    try { android.webkit.CookieManager.getInstance().flush() } catch (_: Throwable) {}
                    cont.resume(o)
                }
            }
            try {
                web.webViewClient = object : WebViewClient() {
                    override fun onPageStarted(view: WebView?, u: String?, fav: android.graphics.Bitmap?) {
                        if (!u.isNullOrBlank()) { landed = u; if (nav.lastOrNull() != u) nav.add(u) }
                    }
                    override fun onPageFinished(view: WebView?, u: String?) {
                        if (!u.isNullOrBlank()) landed = u
                        Handler(Looper.getMainLooper()).postDelayed({ grab(web, url, { landed }, nav, finish) }, settleMs)
                    }
                    override fun onReceivedError(view: WebView?, r: WebResourceRequest?, e: WebResourceError?) {}
                    override fun shouldInterceptRequest(view: WebView?, req: WebResourceRequest?): android.webkit.WebResourceResponse? {
                        val u = try { req?.url?.toString() ?: "" } catch (_: Throwable) { "" }
                        if (u.isNotBlank()) {
                            val x = u.lowercase()
                            if (x.contains(".mp4") || x.contains("jetload") || x.contains("vk.com/video") || x.contains("vk.ru/video") || x.contains("vkuser") || x.contains("reva.") || x.contains("/api/videos/stream") || x.contains("bysetayico")) {
                                synchronized(hits) { if (!hits.contains(u)) hits.add(u) }
                            }
                        }
                        return null
                    }
                }
                Handler(Looper.getMainLooper()).postDelayed({ finish(Out(null, false, false, landed)) }, maxMs)
                if (click) {
                    // مسار الزائر: بنضغط على اللينك اللي الموقع نفسه عرضه بدل ما نفتحه إحنا
                    web.evaluateJavascript(clickHrefScript(url)) { }
                    // لو الضغط ما نطّرش صفحة خلال 8 ثواني: بنقولها بصراحة، مفيش فتح مباشر بديل
                    Handler(Looper.getMainLooper()).postDelayed({
                        if (!done && nav.size <= 1) finish(Out(null, false, false, url, nav, "click-none"))
                    }, 8000)
                } else web.loadUrl(url)
            } catch (_: Throwable) { finish(Out(null, false, false, landed)) }
        }
    }

    /** تنقّل بالضغط على نتيجة بحث الموقع جوه الجلسة نفسها (زي زائر)، مفيش فتح مباشر للرابط */
    suspend fun renderClick(href: String, settleMs: Long = 15000, maxMs: Long = 60000): Out =
        render(href, settleMs, maxMs, click = true)

    private fun clickHrefScript(href: String): String {
        val q = org.json.JSONObject.quote(href)
        return "(function(){try{var w=" + q + ";var t=w.replace(/\\/+$/,'');var as=document.querySelectorAll('a[href]');" +
            "for(var i=0;i<as.length;i++){var a=as[i];var h=(a.href||'').replace(/\\/+$/,'');" +
            "if(h===t){try{a.setAttribute('target','_self');}catch(e){}try{a.scrollIntoView({block:'center'});}catch(e){}a.click();return 'ok'}}return ''}catch(e){return ''}})()"
    }

    private suspend fun js(code: String): String = withContext(Dispatchers.Main) {
        val w = wv ?: return@withContext ""
        suspendCoroutine<String> { cont ->
            try { w.evaluateJavascript(code) { raw -> cont.resume(decodeJs(raw)) } } catch (_: Throwable) { cont.resume("") }
        }
    }

    private suspend fun currentUrl(): String = withContext(Dispatchers.Main) {
        try { wv?.url ?: "" } catch (_: Throwable) { "" }
    }

    private suspend fun clickText(txt: String): Boolean {
        val q = org.json.JSONObject.quote(txt)
        val out = js("(function(){try{var t=" + q + ";var e=document.querySelectorAll('a,button,[role=button]');" +
            "for(var i=0;i<e.length;i++){var s=((e[i].innerText||e[i].textContent||'')+'').trim();" +
            "if(s.indexOf(t)>=0){e[i].click();return 'ok'}}return ''}catch(x){return ''}})()")
        return out == "ok"
    }

    private suspend fun clickSelector(sel: String): Boolean {
        val q = org.json.JSONObject.quote(sel)
        val out = js("(function(){try{var a=document.querySelector(" + q + ");if(a){a.click();return 'ok'}return ''}catch(x){return ''}})()")
        return out == "ok"
    }

    private val TXTJS = "(function(){try{return (document.body.innerText||'').replace(/\\s+/g,' ').slice(0,160)}catch(e){return ''}})()"

    /** حالة زرار التحميل + عدّاد الصفحة: href، target، النص، مقفول؟، الثواني المتبقية */
    private val CDJS = """(function(){try{
var b=document.querySelector('a.downloadbtn');
if(!b)return '';
var href=b.href||'';var tgt=b.target||'';var tx=((b.innerText||b.textContent||'')+'').trim().slice(0,40);
var dis=false;var pe='';
try{dis=b.hasAttribute('disabled')||b.getAttribute('aria-disabled')==='true'||b.hasAttribute('hidden');}catch(e){}
try{var cs=window.getComputedStyle(b);pe=(cs.pointerEvents||'');if((cs.display||'')==='none'||(cs.visibility||'')==='hidden')dis=true;}catch(e){}
var cd=0;
try{var all=document.querySelectorAll('[id*=count],[class*=count],[id*=timer],[class*=timer],[id*=wait],[class*=wait]');
for(var i=0;i<all.length;i++){var t=((all[i].innerText||all[i].textContent||'')+'');var m=t.match(/\d{1,3}/);if(m){var v=parseInt(m[0],10);if(v>cd&&v<=300)cd=v;}}}catch(e){}
if(cd===0){try{var t2=((document.body.innerText||'')+'').slice(0,500);var mm=t2.match(/(\d{1,3})\s*(ث|sec|second)/i);if(mm){var v2=parseInt(mm[1],10);if(v2<=300)cd=v2;}}catch(e){}}
return href+'\u0001'+tgt+'\u0001'+tx+'\u0001'+((dis||pe==='none')?'1':'0')+'\u0001'+cd;
}catch(e){return ''}})()"""

    /** صفحة /watching/?token=: التوكن + أي أثر لرابط bysetayico في الصفحة */
    private val WATCHJS = """(function(){try{
var h=(document.documentElement.outerHTML||'');
var inPage='';
try{var m=h.match(/https?:\/\/[^\s"'<>]*bysetayico[^\s"'<>]*/i);if(m)inPage=m[0];}catch(e){}
var dl='';
try{var as=document.querySelectorAll('a');for(var i=0;i<as.length;i++){var x=(as[i].getAttribute('href')||'');if(x.indexOf('bysetayico')>=0){dl=as[i].href||x;break;}}}catch(e){}
var tok='';
try{var q=(location.search||'');var t=q.match(/[?&]token=([^&]+)/);if(t)tok=t[1];}catch(e){}
if(!tok){try{var m2=h.match(/[?&]token=([A-Za-z0-9_\-]{6,})/);if(m2)tok=m2[1];}catch(e){}}
return inPage+'\u0001'+tok+'\u0001'+dl;
}catch(e){return ''}})()"""

    /** مراقبة window.open قبل أي كليك: بنسجّل أي رابط النافذة الجديدة حاولت تفتحه */
    private val OPENJS = """(function(){try{
if(window.__flkOpen)return 'ok';
window.__flkOpen=1;window.__flkOpened=[];
var o=window.open;
window.open=function(u,n,f){try{if(u)window.__flkOpened.push(String(u));}catch(e){}
try{return o.call(window,u,n,f);}catch(e){return null;}};
return 'ok';}catch(e){return 'err'}})()"""

    /** جاهزية البوابة: زرار تحميل حقيقي، أو توكن Turnstile مليان. مفيش تخمين. */
    private val GATEJS = """(function(){try{
var b=document.querySelector('a.downloadbtn');
if(b&&b.href&&b.href.indexOf('http')===0)return 'btn';
var t='';
try{var e=document.querySelector('input[name="cf-turnstile-response"]');if(e)t=e.value||'';}catch(e){}
try{if(!t&&window.turnstile&&window.turnstile.getResponse)t=window.turnstile.getResponse()||'';}catch(e){}
if(t&&t.length>10)return 'tok';
return '0';}catch(e){return '0'}})()"""

    /** جرد السكربتات: كل .js واتحمّل ولا لأ + هل jQuery والبلجن موجودين */
    private val SCRIPTSJS = """(function(){try{
var out=[];
try{var es=performance.getEntriesByType('resource')||[];
for(var j=0;j<es.length;j++){var e=es[j];var n=e.name||'';
if(/\.js(\?|$)/.test(n)){out.push(n.split('/').pop().slice(0,40)+'='+(e.transferSize||0)+'/'+Math.round(e.duration||0));}}}catch(e){}
var jq=(typeof window.jQuery);
var cd='no-jq';
try{if(window.jQuery&&window.jQuery.fn)cd=(typeof window.jQuery.fn.countdown360);}catch(e){}
return 'jq:'+jq+'|countdown360:'+cd+'|'+out.slice(0,8).join(', ');}catch(e){return 'ERR';}})()"""

    private val HUMANJS = """(function(){try{
var t=((document.body.innerText||'')+'').toLowerCase();
var u=(location.href||'').toLowerCase();
if(t.indexOf('confirm you are human')>=0)return '1';
if(t.indexOf('i am human')>=0)return '1';
if(t.indexOf('not a robot')>=0)return '1';
if(t.indexOf('human')>=0&&t.indexOf('confirm')>=0)return '1';
var gateTxt=(t.indexOf('رابط المشاهدة')>=0)||(t.indexOf('سيتم اظهار')>=0)||(t.indexOf('سيتم إظهار')>=0);
var ts=false;
try{var el=document.querySelector('input[name="cf-turnstile-response"],[data-turnstile-cdata],.cf-turnstile,iframe[src*="challenges.cloudflare.com"]');
if(el){var r=el.getBoundingClientRect();ts=(r.width>0&&r.height>0);}}catch(e){}
if(window.CimaTurnstile!==undefined)ts=true;
if(gateTxt||ts)return '1';
if((u.indexOf('redirectingfree')>=0||u.indexOf('href.li')>=0)&&t.length<600)return '1';
return '0';}catch(e){return '0'}})()"""

    private val HTMLJS = """(function(){try{return document.documentElement.outerHTML}catch(e){return ''}})()"""

    private val DRAINJS = """(function(){try{var a=window.__flkOpened||[];window.__flkOpened=[];return a.join('\n');}catch(e){return ''}})()"""

    suspend fun load(u: String) { withContext(Dispatchers.Main) { try { wv?.loadUrl(u) } catch (_: Throwable) {} } }

    /** كل رابط حاولت النافذة الجديدة تفتحه: يتسجل ويتضاف للمرشحين */
    private suspend fun drainOpened() {
        val raw = js(DRAINJS)
        if (raw.isBlank()) return
        for (x in raw.split("\n")) {
            val u = x.trim()
            if (u.isEmpty()) continue
            note("window.open: " + u.take(120))
            synchronized(hits) { if (!hits.contains(u)) hits.add(u) }
        }
    }

    /** رابط bysetayico من التوكن. الترتيب: href الزرار ← أثر في الصفحة ← شكل شفناه في نفس الجلسة. مفيش تخمين. */
    private fun buildBy(tok: String, inPage: String, dl: String): String {
        if (dl.startsWith("http")) return dl
        if (inPage.startsWith("http")) return inPage
        if (tok.isBlank()) return ""
        val seen = synchronized(hits) { hits.toList() }.firstOrNull { it.contains("bysetayico") }
        if (seen != null) {
            return if (seen.contains("token=")) seen.replace(Regex("token=[^&]*"), "token=" + tok)
            else seen + (if (seen.contains("?")) "&" else "?") + "token=" + tok
        }
        return ""
    }

    /** مسار /watching/?token= صريح: التوكن ← رابط bysetayico ← عدّاد الصفحة الجديدة */
    private suspend fun watchStep() {
        val p = js(WATCHJS).split('\u0001')
        val inPage = p.getOrNull(0).orEmpty().trim()
        val tok = p.getOrNull(1).orEmpty().trim()
        val dl = p.getOrNull(2).orEmpty().trim()
        if (inPage.isNotBlank()) note("bysetayico في الصفحة: " + inPage.take(110))
        if (tok.isBlank()) note("توكن watching: مش موجود لا في الرابط ولا في الصفحة")
        else note("توكن watching: " + tok.take(70))
        val built = buildBy(tok, inPage, dl)
        if (built.isBlank()) {
            note("bysetayico: الشكل مش في الصفحة — هستنى الزرار بدل ما أخمّن رابط")
        } else {
            note("bysetayico مبني: " + built.take(120))
            load(built)
            delay(2500)
            val cd = js(CDJS).split('\u0001').getOrNull(4).orEmpty().toIntOrNull() ?: 0
            note("عدّاد bysetayico: " + cd + "ث")
        }
        // الپيلز: بنقراها كل ~ثانية لحد ما تلاقي روابط حقيقية — الموقع بيخفيها وبيوريها لحظة.
        // بيتسجل كل اللي شفناه، بس المهمة بتاخد أعلى جودة بس (1080p، ولو مش موجودة اللي بعدها)
        val seenPills = LinkedHashMap<String, String>()   // لينك ← جودة
        for (round in 0 until 25) {
            val raw = try { js(PILLJS) } catch (_: Throwable) { "" }
            if (raw.isNotBlank()) {
                for (line in raw.split("\n")) {
                    val q = line.substringBefore("||").trim()
                    val u = line.substringAfter("||", "").trim()
                    if (!u.startsWith("http")) continue
                    if (!seenPills.containsKey(u)) {
                        seenPills[u] = q
                        note("پيل " + q + ": " + u.take(130))
                    }
                }
            }
            if (seenPills.size >= 4) break
            delay(800)
        }
        note("پيلز صفحة التحميل: " + seenPills.size + " رابط")
        if (seenPills.isNotEmpty()) {
            val rank = mapOf("1080p" to 4, "720p" to 3, "480p" to 2, "360p" to 1)
            val top = seenPills.values.map { rank[it] ?: 0 }.maxOrNull() ?: 0
            val best = seenPills.filterValues { (rank[it] ?: 0) == top }.keys.toList()
            if (top > 0) {
                for (u in best) synchronized(hits) { if (!hits.contains(u)) hits.add(0, u) }
                note("أعلى جودة: " + seenPills[best[0]] + " — المهمة بتاخد " + best.size + " لينك بيها بس (" + best[0].take(110) + ")")
            } else {
                // مفيش جودة معروفة: بناخد اللي اتقرا زي ما هو
                for (u in seenPills.keys) synchronized(hits) { if (!hits.contains(u)) hits.add(0, u) }
                note("مفيش جودة معروفة على الپيلز — اتبعت " + seenPills.size + " لينك زي ما هو")
            }
        }
        if (tok.isNotBlank()) {
            val origin = try { java.net.URI(currentUrl()).let { it.scheme + "://" + it.host } } catch (_: Throwable) { "" }
            if (origin.isNotBlank()) {
                val cand = origin + "/api/videos/stream/" + tok
                note("مرشح مشتق: " + cand.take(120))
                synchronized(hits) { if (!hits.contains(cand)) hits.add(cand) }
            }
        }
    }

    /**
     * پيلز صفحة التحميل: كل زرار جودة (1080p/720p/480p/360p) وهدفه الحقيقي،
     * وكمان أي لينك سيرفر مكتوب في سكربتات الصفحة (vk / forafile / frdl / listeamed).
     * الموقع بيحوّل الـhref لـjavascript:void(0) بعد التحميل، فالقراية بتتكرر لحد ما اللينك يبان.
     */
    private val PILLJS = """(function(){
function cut(x){var r='';for(var i=0;i<x.length;i++){var c=x.charCodeAt(i);if(c===34||c===39||c===60||c===62||c===32||c===92||c===10||c===9)break;r+=x.charAt(i);}return r;}
var out=[];var seen={};
function add(t,h){if(!h||h.indexOf('http')!==0||seen[h])return;seen[h]=1;out.push(t+'||'+h);}
var qs=['1080p','720p','480p','360p'];
var as=document.querySelectorAll('a');
for(var i=0;i<as.length;i++){var a=as[i];var t=(a.textContent||'').replace(/[ \n\t]+/g,' ').trim();
 for(var j=0;j<qs.length;j++){if(t.indexOf(qs[j])===0){add(qs[j],a.getAttribute('href')||'');}}}
var keys=['vk.com/s/v1/doc/','forafile.com/','frdl.io/','listeamed.net/','listeamed.com/'];
var sc=document.querySelectorAll('script');
for(var k=0;k<sc.length;k++){var s=sc[k].textContent||'';if(s.length>400000)continue;
 var parts=s.split('http');
 for(var m=1;m<parts.length;m++){var u='http'+cut(parts[m]);
  for(var n=0;n<keys.length;n++){if(u.indexOf(keys[n])>=0){add(keys[n],u);}}}}
return out.join('\n');})()"""

    /** صفحة التحقق البشري («Confirm you are human» / «I am human» / redirectingfree) */
    private suspend fun isHumanCheck(): Boolean = js(HUMANJS) == "1"

    /** مستنية الصفحة تبقى جاهزة فعلًا (readyState + فيها نص) قبل أي كليك — مش بس ما نستنى وقت */
    private suspend fun awaitReady(maxMs: Long = 8000): Boolean {
        val end = System.currentTimeMillis() + maxMs
        while (System.currentTimeMillis() < end) {
            val r = js("(function(){try{return (document.readyState||'')+'|'+((document.body&&document.body.innerText)?document.body.innerText.length:0)}catch(e){return 'x|0'}})()")
            val st = r.substringBefore('|')
            val n = r.substringAfter('|').toIntOrNull() ?: 0
            if (st == "complete" && n > 40) return true
            delay(400)
        }
        return false
    }

    suspend fun gateFlow(pageUrl: String, maxMs: Long = 120_000): Out {
        t0 = System.currentTimeMillis()
        steps.clear()
        gateEntryUrl = pageUrl
        note("رابط البوابة الكامل: " + pageUrl.take(400))
        note("بداية على " + pageUrl.take(90))
        // تسخين الجلسة: الموقع بيرجّع اللينك العميق للرئيسية لو الجلسة عمرها ما فتحت الموقع نفسه.
        // بنفتح الجذر الأول ونستنى شوية، وبعدين نروح للّينك العميق — زي أي زائر عادي.
        val warmRoot = if (pageUrl.contains("://"))
            pageUrl.substringBefore("://") + "://" + pageUrl.substringAfter("://").substringBefore("/") + "/" else ""
        if (warmRoot.isNotBlank() && warmRoot.trimEnd('/') != pageUrl.trimEnd('/')) {
            load(warmRoot)
            delay(1600)
            note("تسخين الجلسة: فتحت " + warmRoot.take(60) + " الأول — الصفحة دلوقتي: " + currentUrl().take(60))
        }
        val first = render(pageUrl, settleMs = 3500, maxMs = 30_000)
        val landed0 = first.finalUrl ?: pageUrl
        note("الصفحة: " + landed0.take(90) + " — " + (first.html?.length ?: 0) + " حرف" +
            (if (first.challenged) " — تحدي" else "") + (if (first.captcha) " — كابتشا" else "") +
            (if (warmRoot.isNotBlank() && landed0.trimEnd('/') == warmRoot.trimEnd('/')) " — رجعت للرئيسية"
             else if (warmRoot.isNotBlank()) " — اللينك العميق فتح صح" else ""))
        if (first.challenged || first.captcha) return first
        if (awaitReady()) note("الصفحة جاهزة (readyState complete وفيها نص) — هبدأ أتعامل معاها") else note("الصفحة مش جاهزة بعد 8ث — هكمل بحرص من غير كليك أعمى")
        try { val inv = js(SCRIPTSJS); if (inv.isNotBlank()) note("سكربتات: " + inv.take(400)) } catch (_: Throwable) {}
        val wo = js(OPENJS)
        note("مراقبة window.open: " + (if (wo == "ok") "اتعملت" else "فشلت: " + wo.take(30)))
        // المسار اللي بيثبت يدوي عنده بالحرف: ضغط «شاهد وحمل الان» → استنى العد والتوكن →
        // رجوع لصفحة الفيلم في نفس التاب (من غير قفل) → ضغط تاني → المرة دي بتعدّي واللينكات بتظهر.
        val w1 = clickText("شاهد وحمل") || clickText("شاهد و حمل") || clickText("مشاهدة")
        note("كليك شاهد وحمل (1): " + (if (w1) "اتعمل" else "الزرار مش موجود في الصفحة"))
        delay(2000)
        drainOpened()
        note("بعد الكليك الأول الصفحة بقت: " + currentUrl().take(120))
        // الصفحة بتفضل مفتوحة زي ما هي وهو مستني: لحد 60 ثانية مراقبة كل ثانية، ومفيش حكم بالفشل قبلها
        val gStart = System.currentTimeMillis()
        var gateState = "0"
        while (System.currentTimeMillis() - gStart < 60_000L) {
            gateState = try { js(GATEJS) } catch (_: Throwable) { "0" }
            if (gateState != "0") break
            delay(1000)
        }
        note("انتظار البوابة: " + ((System.currentTimeMillis() - gStart) / 1000) + "ث — الحالة: " +
            (if (gateState == "btn") "زرار التحميل ظهر" else if (gateState == "tok") "توكن Turnstile اتولد" else "لسه مفيش زرار ولا توكن"))
        // رجوع لصفحة الفيلم في نفس التاب — من غير تاب جديد ولا إعادة تحميل من الأول
        var backOk = false
        try { back(); backOk = true } catch (_: Throwable) { backOk = false }
        delay(1500)
        note("رجعت لصفحة الفيلم: " + (if (backOk) "رجوع" else "مفيش رجوع") + " — " + currentUrl().take(120))
        val w2 = clickText("شاهد وحمل") || clickText("شاهد و حمل") || clickText("مشاهدة")
        note("كليك شاهد وحمل (2): " + (if (w2) "اتعمل" else "الزرار مش موجود"))
        delay(2000)
        drainOpened()
        note("بعد الكليك التاني الصفحة بقت: " + currentUrl().take(120))
        // نفس الصبر بعد الكليك التاني: 60 ثانية مراقبة كل ثانية قبل أي حكم
        val gStart2 = System.currentTimeMillis()
        var gateState2 = "0"
        while (System.currentTimeMillis() - gStart2 < 60_000L) {
            gateState2 = try { js(GATEJS) } catch (_: Throwable) { "0" }
            if (gateState2 != "0") break
            val got2 = synchronized(hits) { hits.toList() }
            if (got2.isNotEmpty()) break
            delay(1000)
        }
        note("انتظار بعد الكليك التاني: " + ((System.currentTimeMillis() - gStart2) / 1000) + "ث — الحالة: " +
            (if (gateState2 == "btn") "زرار التحميل ظهر" else if (gateState2 == "tok") "توكن اتولد" else "لسه مفيش"))
        // بعد العد التنازلي بتظهر صفحة فيها زرار أحمر «مشاهدة وتحميل» — بندوسه في نفس التاب
        val ptxt = try { js(TXTJS) } catch (_: Throwable) { "" }
        if (ptxt.contains("سيتم اظهار") || ptxt.contains("سيتم إظهار")) note("دي صفحة العد الصح — النص: " + ptxt.take(90))
        val w3 = clickText("مشاهدة وتحميل") || clickText("مشاهدة و تحميل") || clickText("مشاهده وتحميل")
        note("كليك مشاهدة وتحميل: " + (if (w3) "اتعمل" else "الزرار مش موجود"))
        if (w3) { delay(2500); drainOpened(); note("بعد كليك مشاهدة وتحميل الصفحة بقت: " + currentUrl().take(140)) }
        var deadlineAt = System.currentTimeMillis() + maxMs
        var lastUrl = ""
        var lastHref = ""
        var lastBtn = ""
        var sameClicks = 0
        var clicks = 0
        var downs = 0
        var lastDirectHref = ""
        var fails = 0
        var waitedAt = 0L
        var pageSince = System.currentTimeMillis()
        var cdLogged = -1
        var humanAsked = false
        var forceHuman = false
        var humanAt = 0L
        val watched = mutableSetOf<String>()
        while (System.currentTimeMillis() < deadlineAt) {
            val got0 = synchronized(hits) { hits.toList() }
            val st0 = got0.firstOrNull { it.contains("/api/videos/stream") }
            if (st0 != null) {
                note("اتمسك لينك الستريم: " + st0.take(120))
                return Out(first.html, false, false, currentUrl(), first.nav, "gate", got0)
            }
            val cur = currentUrl()
            if (cur != lastUrl) {
                if (lastUrl.startsWith("http") && lastUrl != cur) gateRef = lastUrl
                lastUrl = cur
                lastBtn = ""
                sameClicks = 0
                waitedAt = 0L
                pageSince = System.currentTimeMillis()
                cdLogged = -1
                note("الصفحة بقت: " + cur.take(100))
                note("نص الصفحة: " + js(TXTJS).take(150))
                if (cur.contains("/watching/")) tokenUrl = cur
                if (cur.contains("/watching/") && watched.add(cur)) watchStep()
            }
            // تحقق بشري = ممنوع أي كليك أو تخطي: بنعرض الصفحة للمستخدم ونستنى «خلصت»
            if (forceHuman || isHumanCheck()) {
                if (!humanAsked) {
                    humanAsked = true
                    humanAt = System.currentTimeMillis()
                    note("تحقق بشري: الصفحة بتطلب تحقق (Turnstile/أنا إنسان) — وقفت الكليك وبستنى المستخدم على " + cur.take(80))
                    try { Repo.prefs.edit().putString("solved_links", "").apply() } catch (_: Throwable) {}
                    try { Repo.prefs.edit().putString("solve_ref", gateRef.orEmpty()).apply() } catch (_: Throwable) {}
                    try { onNeedUser?.invoke(cur) } catch (_: Throwable) {}
                    deadlineAt = maxOf(deadlineAt, System.currentTimeMillis() + 300_000L)
                }
                val solved = try { Repo.prefs.getLong("solved_at", 0L) } catch (_: Throwable) { 0L }
                if (solved > humanAt) {
                    val gotUser = try { Repo.prefs.getString("solved_links", "") ?: "" } catch (_: Throwable) { "" }
                    val us = gotUser.split("\n").map { it.trim() }.filter { it.startsWith("http") }
                    if (us.isNotEmpty()) {
                        for (u in us) synchronized(hits) { if (!hits.contains(u)) hits.add(u) }
                        note("من جلسة المستخدم: " + us.size + " رابط — أول واحد " + us[0].take(110))
                        return Out(first.html, false, false, cur, first.nav, "gate-user", synchronized(hits) { hits.toList() })
                    }
                    note("خلص التحقق ومفيش رابط في جلسته — بعيد تحميل الصفحة في جلستنا: " + cur.take(80))
                    load(cur)
                    delay(4000)
                    humanAsked = false
                    forceHuman = false
                    waitedAt = 0L
                } else delay(2000)
                continue
            }
            val bi = js(CDJS)
            val parts = bi.split('\u0001')
            val href = parts.getOrNull(0).orEmpty()
            val target = parts.getOrNull(1).orEmpty()
            val btxt = parts.getOrNull(2).orEmpty()
            val blocked = parts.getOrNull(3).orEmpty() == "1"
            val cd = parts.getOrNull(4).orEmpty().toIntOrNull() ?: 0
            val httpHref = href.startsWith("http")
            if (bi.isNotBlank()) {
                if (cd != cdLogged) { cdLogged = cd; note("عدّاد: " + cd + "ث") }
                val sig = href + "|" + blocked + "|" + target
                if (sig != lastBtn) {
                    lastBtn = sig
                    note("الزرار: href=" + href.take(90) + " target=" + target + " text=" + btxt +
                        (if (blocked) " — مقفول" else "") + (if (httpHref) "" else " — href مش http"))
                }
                if (blocked) {
                    // 1) ممنوع نكليك والزرار مقفول أو الـhref مش رابط حقيقي: نستنى الرقم اللي الصفحة بتقوله
                    if (waitedAt == 0L) waitedAt = System.currentTimeMillis()
                    if (cd > 0) {
                        val wsec = minOf(cd, 20)
                        note("استنى " + wsec + "ث (عدّاد الصفحة " + cd + "ث" + (if (blocked) "، الزرار مقفول" else "") + ")")
                        delay(wsec * 1000L)
                    } else if (System.currentTimeMillis() - waitedAt >= 20_000L) {
                        fails++
                        note("فشل استراتيجية رقم " + fails + ": الزرار مش جاهز بعد 20ث (مقفول=" + blocked + " href=" + href.take(60) + ")")
                        if (fails >= 2) { note("وقفت: استراتيجيتين فشلوا على " + cur.take(90)); break }
                        waitedAt = System.currentTimeMillis()
                    } else delay(2000)
                    continue
                }
                // 2) الزرار جاهز: نفتح الـhref الحقيقي في نفس الجلسة قبل أي كليك
                if (httpHref && href != lastDirectHref && !href.contains("freex2line")) {
                    lastDirectHref = href
                    note("استراتيجية 1: فتح href مباشرة في نفس الجلسة: " + href.take(110))
                    load(href)
                    delay(3500)
                    drainOpened()
                    continue
                }
                // 3) الزرار مش جاهز (javascript:void(0) أو من غير href حقيقي أو عدّاد شغال): ممنوع كليك
                val deadHref = href.isBlank() || href.startsWith("javascript")
                if (deadHref || cd > 0) {
                    if (waitedAt == 0L) waitedAt = System.currentTimeMillis()
                    if (cd > 0) {
                        val wsec = minOf(cd, 20)
                        note("استنى " + wsec + "ث (الزرار مش جاهز، عدّاد " + cd + "ث)")
                        delay(wsec * 1000L)
                    } else if (System.currentTimeMillis() - waitedAt >= 20_000L) {
                        if (!humanAsked && !forceHuman) {
                            note("الزرار فضل " + (if (deadHref) "javascript:void(0)" else "من غير href") + " 20ث — بفتح الصفحة للمستخدم يعمل التحقق بنفسه")
                            forceHuman = true
                        } else {
                            fails++
                            note("فشل استراتيجية رقم " + fails + ": الزرار مش جاهز بعد 20ث على " + cur.take(70))
                            if (fails >= 2) { note("وقفت: استراتيجيتين فشلوا على " + cur.take(90)); break }
                            waitedAt = System.currentTimeMillis()
                        }
                    } else delay(3000)
                    continue
                }
                if (clicks >= 4) {
                    fails++
                    note("فشل استراتيجية رقم " + fails + ": عدد الكليكات وصل " + clicks + " على نفس الزرار")
                    if (fails >= 2) { note("وقفت: استراتيجيتين فشلوا على " + cur.take(90)); break }
                    waitedAt = System.currentTimeMillis()
                    continue
                }
                if (clickSelector("a.downloadbtn")) {
                    clicks++
                    if (href == lastHref) sameClicks++ else { sameClicks = 1; lastHref = href }
                    note("كليك a.downloadbtn رقم " + clicks + " (نفس href " + sameClicks + " مرة)")
                    delay(2500)
                    drainOpened()
                    if (sameClicks >= 3) {
                        fails++
                        note("استراتيجية فاشلة رقم " + fails + ": الكليك على نفس href مش بيعمل أي حاجة")
                        if (fails >= 2) { note("وقفت: استراتيجيتين فشلوا على " + cur.take(90)); break }
                    }
                    continue
                }
            } else if (System.currentTimeMillis() - pageSince >= 20_000L) {
                // 5) الزرار مش ظهر خلال 20 ثانية على الصفحة = استراتيجية فاشلة
                fails++
                note("فشل استراتيجية رقم " + fails + ": الزرار مش ظهر خلال 20ث على " + cur.take(70))
                if (fails >= 2) { note("وقفت: استراتيجيتين فشلوا على " + cur.take(90)); break }
                pageSince = System.currentTimeMillis()
                if (clickText("مشاهدة وتحميل") || clickText("مشاهدة و تحميل") || clickText("مشاهده وتحميل"))
                    note("إعادة كليك مشاهدة وتحميل بعد فشل")
                else if (clickText("شاهد وحمل") || clickText("شاهد و حمل")) note("إعادة كليك شاهد وحمل بعد فشل")
                delay(2000)
                continue
            }
            if (clicks > 0 && downs < 3) {
                if (clickText("Download") || clickText("تحميل") || clickSelector("a[href*='bysetayico']")) {
                    downs++
                    note("كليك Download رقم " + downs + " على " + currentUrl().take(90))
                    delay(2500)
                    drainOpened()
                    continue
                }
            }
            if (clicks == 0) {
                if (clickText("شاهد وحمل") || clickText("شاهد و حمل")) note("إعادة كليك شاهد وحمل — لسه مفيش downloadbtn")
            }
            delay(2500)
        }
        gateUrl = currentUrl()
        gateHtml = js(HTMLJS)
        note("صفحة البوابة محفوظة: " + (gateHtml?.length ?: 0) + " حرف على " + (gateUrl ?: "").take(90))
        val got = synchronized(hits) { hits.toList() }
        note("انتهى: downloadbtn " + clicks + "، Download " + downs + "، استراتيجيات فاشلة " + fails + "، طلبات مرشحة " + got.size)
        for (h in got.takeLast(6)) note("مرشح: " + h.take(110))
        if (got.isEmpty()) note("مفيش أي طلب على /api/videos/stream أو bysetayico أو mp4 — البوابة عمرها ما فتحت")
        return Out(first.html, false, false, currentUrl(), first.nav, "gate-timeout", got)
    }

    private fun grab(web: WebView, want: String, landed: () -> String, nav: List<String>, done: (Out) -> Unit, tries: Int = 0) {
        try {
            web.evaluateJavascript("(function(){try{return document.documentElement.outerHTML}catch(e){return ''}})()") { raw ->
                val html = decodeJs(raw)
                val low = html.take(120000).lowercase()
                val ch = CHALLENGE.any { it in low }
                val cap = CAPTCHA.any { it in low }
                // صفحة فاضية مش حكم: بنستنى 3 ثواني ونعيد القراءة مرتين قبل ما نقول فاضية
                if (html.trim().length < 200 && !ch && !cap && tries < 2) {
                    note("إعادة قراءة الصفحة (محاولة " + (tries + 1) + ") — رجعت فاضية على " + want.take(70))
                    Handler(Looper.getMainLooper()).postDelayed({ grab(web, want, landed, nav, done, tries + 1) }, 3000)
                    return@evaluateJavascript
                }
                val fin = landed().ifBlank { try { web.url ?: want } catch (_: Throwable) { want } }
                val how = try { DeviceHunt.redirectKind(html, fin, want) } catch (_: Throwable) { "" }
                val got = synchronized(hits) { hits.toList() }
                done(Out(if (ch) null else html, ch, cap, fin, nav.toList(), how, got))
            }
        } catch (_: Throwable) { done(Out(null, false, false, landed())) }
    }

    private fun decodeJs(raw: String?): String {
        if (raw.isNullOrBlank() || raw == "null") return ""
        return try { org.json.JSONTokener(raw).nextValue() as? String ?: "" } catch (_: Throwable) { "" }
    }

    companion object {
        private val CHALLENGE = listOf(
            "just a moment", "cf-chl", "challenge-platform", "attention required",
            "verify you are human", "checking your browser", "ddos protection"
        )
        private val CAPTCHA = listOf("g-recaptcha", "hcaptcha.com", "cf-turnstile", "recaptcha/api", "captcha-container")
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
            // الرابط بالظبط اللي اتحدّى — مش جذر الموقع
            val exact = if (url.startsWith("http")) url else try { java.net.URI(url).let { it.scheme + "://" + it.host + "/" } } catch (_: Throwable) { url }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel("device_ask", "محتاج تدخلك", NotificationManager.IMPORTANCE_HIGH))
            try { Repo.prefs.edit().putString("solve_url", exact).apply() } catch (_: Throwable) {}
            val i = Intent(this, SolveActivity::class.java).putExtra("url", exact).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try { startActivity(i) } catch (_: Throwable) {}
            val flags = android.app.PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) android.app.PendingIntent.FLAG_IMMUTABLE else 0)
            val pi = android.app.PendingIntent.getActivity(this, 7, i, flags)
            nm.notify(4408, NotificationCompat.Builder(this, "device_ask")
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentTitle("الموقع طلب تحقق بشري")
                .setContentText("افتح الصفحة واعمل التحقق بنفسك (أنا إنسان / كابتشا)، وأول ما تعدّي التهيئة بتكمل لوحدها")
                .setAutoCancel(true).setContentIntent(pi).setPriority(NotificationCompat.PRIORITY_HIGH).build())
        } catch (_: Throwable) {}
    }

    private suspend fun tick() {
        if (!busy.compareAndSet(false, true)) return
        try {
            val qs = Repo.db.collection("prepjobs").whereEqualTo("state", "searching").get().await()
            for (d in qs.documents) {
                val site = (d.getString("needsBrowser") ?: "").trim()
                if (site.isBlank()) continue
                val names = listOfNotNull(d.getString("name"), d.getString("title"), d.getString("otitle"), d.getString("atitle"))
                    .map { it.trim() }.filter { it.isNotBlank() }.distinct()
                if (names.isEmpty()) continue
                val log = TimedLog()
                var dbg = ""
                val searchDbg = mutableListOf<String>()
                val searchUrls = mutableListOf<String>()
                val putSearch: (MutableMap<String, Any>) -> Unit = { m ->
                    if (searchDbg.isNotEmpty()) { m["searchHtml"] = searchDbg[0]; m["searchUrl"] = searchUrls[0] }
                    if (searchDbg.size > 1) { m["searchHtml2"] = searchDbg[1]; m["searchUrl2"] = searchUrls[1] }
                }
                var gateDbg = ""
                var gateUrl = ""
                val found = try {
                    WebQueue.run {
                        val ses = WebSession(this@DeviceModeService)
                        ses.onNeedUser = { u -> askUser(u) }
                        try {
                            ses.open()
                            log.add("جلسة واحدة ${ses.id} — من أول البحث لآخر صفحة")
                            withTimeoutOrNull(600_000) {
                                DeviceHunt.hunt(names, d.getString("kind") ?: "", listOf(site to ""), log, { url: String ->
                                    val r = ses.render(url)
                                    log.add("جلسة ${ses.id} خطوة ${ses.hopCount()}: ${url.take(60)} ← ${(r.finalUrl ?: url).take(60)}")
                                    if (r.nav.size > 2) log.add("تنقل (${r.nav.size}): " + r.nav.drop(1).joinToString(" → ") { it.take(70) })
                                    if (r.how.isNotBlank() && r.how != "none") log.add("نوع التحويل: ${r.how}")
                                    if (r.captcha && r.html.isNullOrBlank()) { log.add("كابتشا على $url — محتاج تدخل، وقفت"); askUser(r.finalUrl ?: url) }
                                    else if (r.challenged) { log.add("تحدي حماية على $url — لسه واقف"); askUser(r.finalUrl ?: url) }
                                    else if (r.captcha) log.add("الصفحة فيها كود كابتشا والمحتوى موجود — مش تحدي")
                                    else if (r.html.isNullOrBlank()) log.add("جلسة الجهاز رجّعت صفحة فاضية على $url")
                                    if (!r.html.isNullOrBlank()) {
                                        // صفحة العنوان هي آخر صفحة حقيقية قبل البوابة: مش الرئيسية ولا feed ولا sitemap
                                        val pu = (r.finalUrl ?: url)
                                        val path = pu.substringAfter("://", "").substringAfter("/", "")
                                        if (dbg.isEmpty() && path.trim('/').isNotBlank() && !pu.contains("/feed") && !pu.contains("sitemap")) dbg = DeviceHunt.capHtml(r.html)
                                    }
                                    if (r.links.isNotEmpty()) log.add("شبكة الجلسة: ${r.links.size} رابط لحد دلوقتي")
                                    DeviceHunt.Rendered(r.html, r.challenged, r.captcha, r.finalUrl, r.nav, r.how, r.links)
                                }, { u: String ->
                                    val g = ses.gateFlow(u)
                                    for (x in ses.steps) log.add(x); ses.steps.clear()
                                    if (gateDbg.isEmpty() && !ses.gateHtml.isNullOrBlank()) {
                                        gateDbg = DeviceHunt.capHtml(ses.gateHtml)
                                        gateUrl = ses.gateUrl.orEmpty()
                                        log.add("صفحة البوابة اتحفظت: " + gateDbg.length + " حرف على " + gateUrl.take(80))
                                    }
                                    DeviceHunt.GateResult(g.links, ses.gateHtml.orEmpty(), ses.gateUrl.orEmpty())
                                }, onPage = { kind2, pu2, ph2 ->
                                    if (kind2 == "title") {
                                        if (dbg.isEmpty()) dbg = DeviceHunt.capHtml(ph2)
                                    } else if (searchDbg.size < 2) {
                                        // كل محاولة بحث بتتحفظ لوحدها مع اللينك اللي كانت عليه — عشان أصل أي لينك يبقى معروف
                                        searchDbg.add(DeviceHunt.capHtml(ph2, 40_000))
                                        searchUrls.add(pu2)
                                        log.add("صفحة بحث " + searchDbg.size + ": " + pu2.take(90) + " — " + ph2.length + " حرف")
                                    }
                                })
                            }
                        } finally { try { ses.close() } catch (_: Throwable) {} }
                    }
                } catch (_: Throwable) { null }
                if (found.isNullOrEmpty()) {
                    val upd = mutableMapOf<String, Any>("log" to log.takeLast(300))
                    if (dbg.isNotBlank()) upd["dbgHtml"] = dbg
                    putSearch(upd)
                    if (gateDbg.isNotBlank()) { upd["gateHtml"] = gateDbg; upd["gateUrl"] = gateUrl }
                    if (log.any { it.contains("رجّعت الرئيسية") }) {
                        upd["state"] = "needs-session"
                        upd["needsSession"] = true
                    }
                    try { d.reference.update(upd).await() } catch (_: Throwable) {}
                    continue
                }
                val verified = try { DeviceHunt.verifyOnDevice(found, log) } catch (_: Throwable) { emptyList() }
                if (verified.isEmpty()) {
                    try {
                        d.reference.update(mapOf(
                            "log" to (log.takeLast(19) + tlStamp("لاقى ${found.size} لينك بس ولا واحد رد من الجهاز")),
                            "gateHtml" to gateDbg,
                            "gateUrl" to gateUrl,
                        )).await()
                    } catch (_: Throwable) {}
                    continue
                }
                try {
                    d.reference.update(mapOf(
                        "state" to "found",
                        "links" to verified.take(1000).map { mapOf("u" to it.u, "q" to it.q, "s" to it.s, "e" to it.e) },
                        "dv" to true,
                        "needsBrowser" to FieldValue.delete(),
                        "log" to log.takeLast(300),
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
