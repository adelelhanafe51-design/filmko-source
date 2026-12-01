package com.filmko.app

import android.app.Activity
import android.graphics.Color
import android.net.http.SslError
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/**
 * صفحة بيفتحها المستخدم بنفسه لما موقع يطلب كابتشا. المستخدم هو اللي يحلها،
 * والتطبيق مش بيحلها ولا بيتخطاها ومش بيتحايل على أي حماية: نفس الـUA ونفس الإعدادات.
 *
 * كل حاجة بتحصل بتتكتب في لوج حقيقي (prepjobs/{job}.solveDiag في Firestore + prefs:solve_diag):
 * الرابط اللي وصل، طلب مباشر بكوده وأول 200 حرف من الـbody، عنوان الصفحة ونصها،
 * الـnavigator.userAgent، وأي خطأ تحميل أو HTTP أو SSL. عشان السبب يبقى في اللوج مش في صورة.
 *
 * لو الرابط جاي من صفحة فيلم قبله، الصفحة دي بتتفتح الأول في نفس الـWebView وبعدها البوابة
 * (نفس الجلسة والكوكيز والـreferer الطبيعي) — مش البوابة على طول.
 */
class SolveActivity : Activity() {
    private val hits = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val h = Handler(Looper.getMainLooper())
    private var wv: WebView? = null
    private var status: TextView? = null
    private var urlLine: TextView? = null
    private var target = ""
    private var refUrl = ""
    private var jobId = ""
    private var stage = 0
    private var lastPush = 0L
    private val diag = StringBuilder()
    @Volatile private var done = false

    /** إشارة إن التحقق عدّى: توكن مليان، أو href حقيقي، أو لينك اتلقط. مفيش أي تخمين. */
    private val PROBE = """(function(){try{
var tok='';
try{var e=document.querySelector('input[name="cf-turnstile-response"]');if(e)tok=e.value||'';}catch(e){}
try{if(!tok&&window.turnstile&&window.turnstile.getResponse){tok=window.turnstile.getResponse()||'';}}catch(e){}
if(tok&&tok.length>10)return '1';
var b=document.querySelector('a.downloadbtn');
if(b){var x=b.href||'';if(x.indexOf('http')===0&&x.indexOf('freex2line')<0)return '1';}
var a=document.querySelector('a[href^="http"][href*="bysetayico"],a[href^="http"][href*=".mp4"]');
if(a)return '1';
return '0';}catch(e){return '0'}})()"""

    /** السكربتات: اللي اتحمّل واللي فشل، وهل jQuery والبلجن اللي الصفحة مستنياها موجودين */
    private val SCRIPTS = """(function(){try{
var out=[];var ss=document.scripts||[];
for(var i=0;i<ss.length;i++){if(ss[i].src)out.push(ss[i].src);}
var bad=[];
try{var es=performance.getEntriesByType('resource')||[];
for(var j=0;j<es.length;j++){var e=es[j];var n=e.name||'';
if(/\.js(\?|$)/.test(n)&&(!e.transferSize||e.transferSize===0)&&e.duration>0)bad.push(n);}}catch(e){}
var jq=(typeof window.jQuery);
var cd='no-jq';
try{if(window.jQuery&&window.jQuery.fn)cd=(typeof window.jQuery.fn.countdown360);}catch(e){}
return 'scripts:'+out.length+'|fail:'+bad.slice(0,4).join(',')+'|jq:'+jq+'|countdown360:'+cd;}catch(e){return 'ERR';}})()"""

    /** عنوان الصفحة + أول 600 حرف من نصها + UA الحقيقي اللي الموقع شايفه */
    private val SNAP = """(function(){try{
var t=document.title||'';
var b=document.body?(document.body.innerText||''):'';
b=b.replace(/\s+/g,' ').slice(0,600);
var ua=(navigator.userAgent||'');
return t+'||'+b+'||'+ua;}catch(e){return 'ERR||'+(e&&e.message?e.message:'')+'||';}})()"""

    private fun markers(s: String): String {
        val x = s.lowercase()
        val out = mutableListOf<String>()
        if (x.contains("just a moment")) out.add("Just a moment")
        if (x.contains("attention required")) out.add("Attention Required")
        if (x.contains("enable javascript")) out.add("Enable JavaScript")
        if (x.contains("checking your browser")) out.add("Checking your browser")
        if (x.contains("verify you are human") || x.contains("are you human")) out.add("verify you are human")
        if (x.contains("cloudflare") || x.contains("cf-chl") || x.contains("cf_chl")) out.add("Cloudflare")
        if (x.contains("access denied") || x.contains("forbidden")) out.add("Access denied")
        if (x.contains("403")) out.add("403")
        return out.joinToString("+")
    }

    /** اللوج: على الشاشة + في prefs + في مستند المهمة في Firestore */
    private fun d(s: String) {
        val line = s.take(400)
        try { android.util.Log.i("FilmkoSolve", line) } catch (_: Throwable) {}
        diag.append(line).append('\n')
        try { Repo.prefs.edit().putString("solve_diag", diag.toString().takeLast(4000)).apply() } catch (_: Throwable) {}
        status?.text = line
        push(false)
    }

    /** دفع اللوج لمستند المهمة: أقدم قيمة بتتحفظ، والكتابة بmerge، وبعدها قراءة تأكيد */
    private fun push(force: Boolean) {
        val j = jobId
        if (j.isBlank()) return
        val now = System.currentTimeMillis()
        if (!force && now - lastPush < 2000) return
        lastPush = now
        val all = diag.toString()
        val txt = if (all.length <= 4000) all else all.take(2000) + "\n…\n" + all.takeLast(2000)
        try {
            val ref = Repo.db.collection("prepjobs").document(j)
            ref.get().addOnCompleteListener { t ->
                try {
                    val old = t.result?.getString("solveDiag").orEmpty()
                    if (old.isNotBlank()) Repo.prefs.edit().putString("solve_diag_old", old).apply()
                    ref.set(mapOf("solveDiag" to txt, "solveAt" to now),
                        com.google.firebase.firestore.SetOptions.merge())
                        .addOnCompleteListener { w ->
                            val ok = w.isSuccessful
                            try { Repo.prefs.edit().putString("solve_push", if (ok) "ok " + now else "fail " + (w.exception?.message ?: "")).apply() } catch (_: Throwable) {}
                        }
                } catch (_: Throwable) {}
            }
        } catch (_: Throwable) {}
    }

    private fun showUrl(u: String) {
        val short = try { java.net.URI(u).let { (it.host ?: "") + (it.path ?: "") + (if ((it.query ?: "").isNotEmpty()) "?…" else "") } } catch (_: Throwable) { u }
        urlLine?.text = "الصفحة: " + short.take(120)
        try { Repo.prefs.edit().putString("solve_url", u).apply() } catch (_: Throwable) {}
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val fromExtra = intent?.getStringExtra("url").orEmpty().ifBlank { intent?.dataString.orEmpty() }
        val fromPrefs = try { Repo.prefs.getString("solve_url", "").orEmpty() } catch (_: Throwable) { "" }
        target = fromExtra.ifBlank { fromPrefs }
        refUrl = intent?.getStringExtra("ref").orEmpty().ifBlank {
            try { Repo.prefs.getString("solve_ref", "").orEmpty() } catch (_: Throwable) { "" }
        }
        jobId = intent?.getStringExtra("job").orEmpty().ifBlank {
            try { Repo.prefs.getString("solve_job", "").orEmpty() } catch (_: Throwable) { "" }
        }
        diag.setLength(0)
        try { Repo.prefs.edit().putString("solve_diag", "").apply() } catch (_: Throwable) {}

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.BLACK) }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(24, 16, 24, 16)
        }
        val tv = TextView(this).apply {
            text = "لو الصفحة طلبت «أنا إنسان» أو كابتشا: اعملها بنفسك هنا. أول ما تعدّي، التهيئة بتكمل لوحدها."
            setTextColor(Color.WHITE); textSize = 13f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btn = Button(this).apply { text = "خلصت" }
        val re = Button(this).apply { text = "إعادة" }
        bar.addView(tv); bar.addView(re); bar.addView(btn)
        val st = TextView(this).apply {
            text = "مستني التحقق…"; setTextColor(Color.parseColor("#9AD0A0")); textSize = 12f; setPadding(24, 6, 24, 4)
        }
        status = st
        val ul = TextView(this).apply {
            text = "الصفحة: —"; setTextColor(Color.parseColor("#9AA5B1")); textSize = 10f; setPadding(24, 0, 24, 8)
        }
        urlLine = ul

        val w = WebView(this)
        wv = w
        try {
            val s = w.settings
            s.javaScriptEnabled = true
            s.domStorageEnabled = true
            s.databaseEnabled = true
            s.loadsImagesAutomatically = true
            s.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            s.useWideViewPort = true
            s.loadWithOverviewMode = true
            s.builtInZoomControls = true
            s.displayZoomControls = false
            s.cacheMode = android.webkit.WebSettings.LOAD_DEFAULT
            s.mediaPlaybackRequiresUserGesture = false
        } catch (_: Throwable) {}
        try { CookieManager.getInstance().setAcceptCookie(true); CookieManager.getInstance().setAcceptThirdPartyCookies(w, true) } catch (_: Throwable) {}
        d("إعدادات: JS=" + w.settings.javaScriptEnabled + " DOM=" + w.settings.domStorageEnabled +
            " thirdPartyCookies=" + (try { CookieManager.getInstance().acceptThirdPartyCookies(w) } catch (_: Throwable) { false }) +
            " UA=" + w.settings.userAgentString.orEmpty().take(160))
        w.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView?, req: WebResourceRequest?): WebResourceResponse? {
                val u = try { req?.url?.toString() ?: "" } catch (_: Throwable) { "" }
                if (u.isNotBlank()) {
                    val x = u.lowercase()
                    if (x.contains(".mp4") || x.contains("/api/videos/stream") || x.contains("bysetayico") || x.contains("cimanowtv.com/uploads")) {
                        synchronized(hits) { if (!hits.contains(u)) hits.add(u) }
                    }
                }
                return null
            }

            override fun onPageStarted(view: WebView?, u: String?, fav: android.graphics.Bitmap?) {
                if (!u.isNullOrBlank()) { showUrl(u); d("بدأ التحميل: " + u.take(160)) }
            }

            override fun onPageFinished(view: WebView?, u: String?) {
                if (u.isNullOrBlank()) return
                showUrl(u)
                try {
                    view?.evaluateJavascript(SNAP) { raw ->
                        val v = (raw ?: "").trim().trim('"')
                        val parts = v.split("||")
                        val title = parts.getOrNull(0)?.trim().orEmpty()
                        val body = parts.getOrNull(1)?.trim().orEmpty()
                        val ua = parts.getOrNull(2)?.trim().orEmpty()
                        d("خلص التحميل: «" + title.take(60) + "» — نص " + body.length + " حرف")
                        if (ua.isNotBlank()) d("navigator.userAgent: " + ua.take(200))
                        if (body.isNotBlank()) d("نص الصفحة: " + body.take(400))
                        val mk = markers(title + " " + body)
                        if (mk.isNotBlank()) d("الصفحة دي رد الموقع نفسه: " + mk)
                        if (body.length < 20 && mk.isBlank()) d("نص شبه فاضي — الموقع رد صفحة من غير محتوى")
                        try {
                            view?.evaluateJavascript(SCRIPTS) { raw2 ->
                                val v2 = (raw2 ?: "").trim().trim('"')
                                if (v2.isNotBlank()) d("سكربتات: " + v2.take(300))
                            }
                        } catch (_: Throwable) {}
                        // المرحلة الأولى (صفحة الفيلم) خلصت: نروح للبوابة في نفس الجلسة
                        if (stage == 0 && target.isNotBlank() && target != u) {
                            stage = 1
                            d("هروح للبوابة في نفس الجلسة بعد الصفحة اللي قبلها")
                            h.postDelayed({ try { w.loadUrl(target) } catch (_: Throwable) {} }, 1200)
                        }
                        push(false)
                    }
                } catch (_: Throwable) { d("خلص التحميل: " + u.take(120)) }
            }

            override fun onReceivedError(view: WebView?, req: WebResourceRequest?, err: WebResourceError?) {
                val u = try { req?.url?.toString() ?: "" } catch (_: Throwable) { "" }
                val desc = try { err?.description?.toString() ?: "" } catch (_: Throwable) { "" }
                val code = try { err?.errorCode ?: 0 } catch (_: Throwable) { 0 }
                if (req?.isForMainFrame == true || u == target) d("خطأ تحميل " + code + ": " + desc + " — " + u.take(120))
            }

            @Deprecated("old")
            override fun onReceivedError(view: WebView?, code: Int, desc: String?, failingUrl: String?) {
                d("خطأ تحميل " + code + ": " + (desc ?: "") + " — " + (failingUrl ?: "").take(120))
            }

            override fun onReceivedHttpError(view: WebView?, req: WebResourceRequest?, res: WebResourceResponse?) {
                val u = try { req?.url?.toString() ?: "" } catch (_: Throwable) { "" }
                val code = try { res?.statusCode ?: 0 } catch (_: Throwable) { 0 }
                if (req?.isForMainFrame == true || u == target) d("HTTP " + code + " على " + u.take(120))
            }

            override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, err: SslError?) {
                d("شهادة SSL مرفوضة: " + (try { err?.primaryError ?: 0 } catch (_: Throwable) { 0 }) + " — " + (try { err?.url ?: "" } catch (_: Throwable) { "" }).take(100))
                try { handler?.cancel() } catch (_: Throwable) {}
            }
        }
        try {
            w.webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(m: ConsoleMessage?): Boolean {
                    try {
                        val t = (m?.message() ?: "").take(120)
                        if (t.isNotBlank()) d("console: " + t)
                    } catch (_: Throwable) {}
                    return true
                }
            }
        } catch (_: Throwable) {}
        w.setDownloadListener { url2, _, _, _, _ ->
            val u = try { url2 ?: "" } catch (_: Throwable) { "" }
            if (u.isNotBlank()) synchronized(hits) { if (!hits.contains(u)) hits.add(u) }
        }
        root.addView(bar, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        root.addView(st, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        root.addView(ul, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0)
        lp.weight = 1f
        root.addView(w, lp)
        setContentView(root)
        try { w.setKeepScreenOn(true) } catch (_: Throwable) {}
        btn.setOnClickListener {
            if (done) return@setOnClickListener
            done = true
            save(synchronized(hits) { hits.toList() })
            d("خلصت يدوي — اللوج اتحفظ")
            push(true)
            finish()
        }
        re.setOnClickListener {
            val t = target
            if (t.isBlank()) d("مفيش رابط أعيده — الرابط مش وصل") else { d("إعادة تحميل: " + t.take(120)); try { w.loadUrl(t) } catch (_: Throwable) {} }
        }
        if (target.isBlank()) {
            d("الرابط مش وصل — مفيش url في الطلب ولا في prefs:solve_url")
        } else {
            // الـbase64 بيتلوث لما الـ+ يبقى مسافة (بيحصل لما الرابط يعدي من getUrl أو نسخ/لصق):
            // بنرجّعها %2B قبل الفتح، وبنسجّل الرابط الخام زي ما وصل عشان يبان في اللوج
            d("الرابط الخام: " + target.take(300))
            if (target.contains(" ")) {
                target = target.replace(" ", "%2B")
                d("فيه مسافات في الرابط — رجّعت الـ+ كـ%2B: " + target.take(300))
            }
            // قاعدة الـloadon: الـbase64 لازم يوصل سليم — + مش مسافة، وpadding كامل
            if (target.contains("/loadon/?link=")) {
                val pre = target.substringBefore("/loadon/?link=") + "/loadon/?link="
                val tail0 = target.substringAfter("/loadon/?link=")
                val b = tail0.substringBefore("&").replace(" ", "+").trim()
                val rest = if (tail0.contains("&")) "&" + tail0.substringAfter("&") else ""
                val pad = if (b.length % 4 == 0) b else b + "=".repeat(4 - b.length % 4)
                val fixed = pre + pad + rest
                if (fixed != target) { d("تصليح قاعدة الـloadon: + بدل المسافة وpadding — " + fixed.take(300)); target = fixed }
                else d("قاعدة الـloadon سليمة (طول " + b.length + "، padding كامل)")
            }
            showUrl(target)
            d("المطلوب: " + target.take(300))
            if (refUrl.isNotBlank() && refUrl != target) {
                stage = 0
                d("الصفحة اللي قبل البوابة هتفتح الأول: " + refUrl.take(160))
                try { w.loadUrl(refUrl) } catch (_: Throwable) { d("loadUrl وقع على صفحة الفيلم") }
            } else {
                stage = 1
                d("هفتح البوابة على طول (مفيش صفحة قبلها)")
                try { w.loadUrl(target) } catch (_: Throwable) { d("loadUrl وقع: " + target.take(100)) }
            }
            directGet(target)
        }
        watch()
    }

    /** طلب مباشر بره الـWebView: الكود الحقيقي وأول 200 حرف من الـbody — دليل في اللوج */
    private fun directGet(u: String) {
        Thread {
            try {
                val r = kotlinx.coroutines.runBlocking {
                    Http.call("GET", u, mapOf(
                        "User-Agent" to "Mozilla/5.0 (Linux; Android 8.0.0; SM-J600F) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36",
                        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
                        "Accept-Language" to "ar,en-US;q=0.9,en;q=0.8"
                    ))
                }
                val body = r.body.replace(Regex("\\s+"), " ").take(200)
                h.post {
                    d("طلب مباشر: كود " + r.code + " — " + body)
                    val mk = markers(r.body.take(3000))
                    if (mk.isNotBlank()) d("نفس الرد في الطلب المباشر: " + mk)
                }
            } catch (e: Throwable) {
                h.post { d("طلب مباشر وقع: " + (e.message ?: "").take(120)) }
            }
        }.start()
    }

    private fun save(links: List<String>) {
        try {
            Repo.prefs.edit()
                .putString("solved_links", links.joinToString("\n"))
                .putLong("solved_at", System.currentTimeMillis())
                .apply()
        } catch (_: Throwable) {}
        try { CookieManager.getInstance().flush() } catch (_: Throwable) {}
    }

    private fun autoFinish(links: List<String>) {
        if (done) return
        done = true
        save(links)
        status?.text = "التحقق عدّى ✓ — التهيئة بتكمل لوحدها"
        d("التحقق عدّى — رابط اتلقط: " + links.firstOrNull().orEmpty().take(120))
        push(true)
        h.postDelayed({ try { finish() } catch (_: Throwable) {} }, 1000)
    }

    /** فاحص كل 0.7 ثانية: أول إشارة إن التحقق عدّى بتقفل الصفحة وتكمّل التهيئة */
    private fun watch() {
        val runner = object : Runnable {
            override fun run() {
                if (done) return
                val got = synchronized(hits) { hits.toList() }
                if (got.isNotEmpty()) { autoFinish(got); return }
                val web = wv
                if (web == null) { h.postDelayed(this, 1500); return }
                try {
                    web.evaluateJavascript(PROBE) { raw ->
                        if (done) return@evaluateJavascript
                        val v = (raw ?: "").trim().trim('"')
                        if (v == "1") autoFinish(synchronized(hits) { hits.toList() })
                        else h.postDelayed(this, 700)
                    }
                } catch (_: Throwable) { h.postDelayed(this, 1500) }
            }
        }
        h.postDelayed(runner, 1200)
    }

    override fun onDestroy() {
        try { h.removeCallbacksAndMessages(null) } catch (_: Throwable) {}
        try { push(true) } catch (_: Throwable) {}
        try { wv?.destroy() } catch (_: Throwable) {}
        super.onDestroy()
    }
}
