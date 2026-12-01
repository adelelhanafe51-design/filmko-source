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
 * والتطبيق مش بيحلها ولا بيتخطاها. أول ما التحقق يعدّي فعلاً (توكن Turnstile،
 * أو href حقيقي لزرار التحميل، أو لينك اتلقط من الجلسة) بنحفظ اللحظة والكوكيز،
 * والتهيئة تكمل لوحدها من نفس النقطة من غير ما ترجع من الأول.
 *
 * كل حاجة بتحصل في الصفحة بتتكتب على الشاشة وفي prefs "solve_diag": الرابط اللي
 * وصل، بداية التحميل، نهايته وطوله، أي خطأ تحميل أو HTTP أو SSL. صفحة بيضا من
 * غير سبب مكتوب مش بتعدّي تاني.
 */
class SolveActivity : Activity() {
    private val hits = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val h = Handler(Looper.getMainLooper())
    private var wv: WebView? = null
    private var status: TextView? = null
    private var urlLine: TextView? = null
    private var target = ""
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

    /** آخر خطوة على الشاشة + في الـprefs، عشان الصورة نفسها تقول السبب */
    private fun d(s: String) {
        val line = s.take(300)
        try { android.util.Log.i("FilmkoSolve", line) } catch (_: Throwable) {}
        diag.append(line).append('\n')
        val all = diag.toString()
        try { Repo.prefs.edit().putString("solve_diag", all.takeLast(4000)).apply() } catch (_: Throwable) {}
        status?.text = line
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
        // بنسجّل أي رابط تحميل/ستريم يوصله المستخدم بنفسه في الجلسة دي، عشان التهيئة تكمّل بيه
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
                    view?.evaluateJavascript("(function(){try{return (document.title||'')+' | '+(document.body?document.body.innerText.length:0);}catch(e){return '? | ?';}})()") { raw ->
                        val v = (raw ?: "").trim().trim('"')
                        val parts = v.split("|")
                        val title = parts.getOrNull(0)?.trim().orEmpty()
                        val len = parts.getOrNull(1)?.trim().orEmpty()
                        d("خلص التحميل: «" + title.take(40) + "» — نص " + len + " حرف")
                        if ((len.toIntOrNull() ?: 0) < 20) d("الصفحة فاضية فعلاً: الموقع رد صفحة شبه بيضا — مفيش حاجة تتحل هنا")
                    }
                } catch (_: Throwable) { d("خلص التحميل: " + u.take(120)) }
            }

            override fun onReceivedError(view: WebView?, req: WebResourceRequest?, err: WebResourceError?) {
                val u = try { req?.url?.toString() ?: "" } catch (_: Throwable) { "" }
                val desc = try { err?.description?.toString() ?: "" } catch (_: Throwable) { "" }
                val code = try { err?.errorCode ?: 0 } catch (_: Throwable) { 0 }
                if (u.isBlank() || u == target || (req?.isForMainFrame == true)) d("خطأ تحميل " + code + ": " + desc + " — " + u.take(120))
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
        // الزرار اليدوي: خطة بديلة لو الإشارة اتأخرت
        btn.setOnClickListener {
            if (done) return@setOnClickListener
            done = true
            save(synchronized(hits) { hits.toList() })
            finish()
        }
        re.setOnClickListener {
            val t = target
            if (t.isBlank()) d("مفيش رابط أعيده — الرابط مش وصل") else { d("إعادة تحميل: " + t.take(120)); try { w.loadUrl(t) } catch (_: Throwable) {} }
        }
        if (target.isBlank()) {
            d("الرابط مش وصل — مفيش url في الطلب ولا في prefs:solve_url")
        } else {
            showUrl(target)
            d("هفتح: " + target.take(160))
            try { w.loadUrl(target) } catch (_: Throwable) { d("loadUrl وقع: " + target.take(100)) }
        }
        watch()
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
        try { wv?.destroy() } catch (_: Throwable) {}
        super.onDestroy()
    }
}
