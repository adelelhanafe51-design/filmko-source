package com.filmko.app

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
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
 * والتطبيق مش بيحلها ولا بيتخطاها. بعد ما يدوس "خلصت" الجلسة (الكوكيز) بتتحفظ
 * والتهيئة تكمل لوحدها.
 */
class SolveActivity : Activity() {
    private val hits = java.util.Collections.synchronizedList(mutableListOf<String>())
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = intent.getStringExtra("url").orEmpty()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.BLACK) }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(24, 16, 24, 16)
        }
        val tv = TextView(this).apply {
            text = "لو الصفحة طلبت «أنا إنسان» أو كابتشا: اعملها بنفسك هنا، وبعدين دوس خلصت"; setTextColor(Color.WHITE); textSize = 13f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btn = Button(this).apply { text = "خلصت" }
        bar.addView(tv); bar.addView(btn)
        val wv = WebView(this)
        wv.settings.javaScriptEnabled = true
        wv.settings.domStorageEnabled = true
        try { CookieManager.getInstance().setAcceptCookie(true); CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true) } catch (_: Throwable) {}
        // بنسجّل أي رابط تحميل/ستريم يوصله المستخدم بنفسه في الجلسة دي، عشان التهيئة تكمّل بيه
        wv.webViewClient = object : WebViewClient() {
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
        wv.setDownloadListener { url, _, _, _, _ ->
            val u = try { url ?: "" } catch (_: Throwable) { "" }
            if (u.isNotBlank()) synchronized(hits) { if (!hits.contains(u)) hits.add(u) }
        }
        root.addView(bar, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        root.addView(wv, ViewGroup.LayoutParams.MATCH_PARENT, 0)
        (wv.layoutParams as LinearLayout.LayoutParams).weight = 1f
        setContentView(root)
        btn.setOnClickListener {
            val got = synchronized(hits) { hits.toList() }
            try {
                Repo.prefs.edit()
                    .putString("solved_links", got.joinToString("\n"))
                    .putLong("solved_at", System.currentTimeMillis())
                    .apply()
            } catch (_: Throwable) {}
            try { CookieManager.getInstance().flush() } catch (_: Throwable) {}
            finish()
        }
        if (url.startsWith("http")) wv.loadUrl(url)
    }
}
