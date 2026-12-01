package com.filmko.app

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.CookieManager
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
 */
class SolveActivity : Activity() {
    private val hits = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val h = Handler(Looper.getMainLooper())
    private var wv: WebView? = null
    private var status: TextView? = null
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = intent.getStringExtra("url").orEmpty()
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
        bar.addView(tv); bar.addView(btn)
        val st = TextView(this).apply {
            text = "مستني التحقق…"; setTextColor(Color.parseColor("#9AD0A0")); textSize = 12f; setPadding(24, 6, 24, 10)
        }
        status = st
        val w = WebView(this)
        wv = w
        w.settings.javaScriptEnabled = true
        w.settings.domStorageEnabled = true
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
        }
        w.setDownloadListener { url2, _, _, _, _ ->
            val u = try { url2 ?: "" } catch (_: Throwable) { "" }
            if (u.isNotBlank()) synchronized(hits) { if (!hits.contains(u)) hits.add(u) }
        }
        root.addView(bar, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        root.addView(st, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        root.addView(w, ViewGroup.LayoutParams.MATCH_PARENT, 0)
        (w.layoutParams as LinearLayout.LayoutParams).weight = 1f
        setContentView(root)
        // الزرار اليدوي: خطة بديلة لو الإشارة اتأخرت
        btn.setOnClickListener {
            if (done) return@setOnClickListener
            done = true
            save(synchronized(hits) { hits.toList() })
            finish()
        }
        if (url.startsWith("http")) w.loadUrl(url)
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
