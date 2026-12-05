package com.filmko.app

import android.app.ActivityManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build

// =====================================================================
//  الأداء: بنكتشف الجهاز الضعيف والنت الضعيف، والإعدادات بتتضبط على أساسهم
//  الوضع الخفيف (lite) = جهاز ضعيف أو نت بطيء أو اختيار الإدارة
//  الجهاز القوي بياخد نفس الجودة الكاملة زي قبل كده
// =====================================================================
object Perf {
    @Volatile private var cached: Boolean? = null
    @Volatile private var netAt = 0L
    @Volatile private var netSlow = false

    fun isLowEnd(ctx: Context): Boolean {
        cached?.let { return it }
        val am = ctx.applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        // ضعيف: رام قليلة، أو أندرويد 6 وما قبله برام محدودة، أو معالج بنواتين أو أقل
        val low = am == null || am.isLowRamDevice || am.memoryClass <= 192 ||
            (Build.VERSION.SDK_INT <= 23 && am.memoryClass <= 256) ||
            Runtime.getRuntime().availableProcessors() <= 2
        cached = low
        return low
    }

    // نت ضعيف: سرعة تنزيل أقل من ~1.5 ميجابت. بنعيد الفحص كل 10 ثواني بس (رخيص جدًا)
    // توفير البيانات: اختيار المستخدم من الشاشة الرئيسية. بيجبر الوضع الخفيف والصور الصغيرة
    fun lowData(ctx: Context): Boolean = try { ctx.applicationContext.getSharedPreferences("filmko", Context.MODE_PRIVATE).getBoolean("low_data", false) } catch (e: Exception) { false }
    fun setLowData(ctx: Context, b: Boolean) { ctx.applicationContext.getSharedPreferences("filmko", Context.MODE_PRIVATE).edit().putBoolean("low_data", b).apply(); netAt = 0L }

    fun slowNet(ctx: Context): Boolean {
        if (lowData(ctx)) return true
        val now = System.currentTimeMillis()
        if (now - netAt < 10_000L) return netSlow
        netAt = now
        netSlow = try {
            val cm = ctx.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val caps = cm.getNetworkCapabilities(cm.activeNetwork)
            caps != null && caps.linkDownstreamBandwidthKbps in 1..1500
        } catch (e: Exception) { false }
        return netSlow
    }

    // mode من لوحة الإدارة: auto (تلقائي) / on (دايمًا خفيف) / off (دايمًا كامل)
    fun lite(ctx: Context, mode: String = "auto"): Boolean = when (mode) {
        "on" -> true
        "off" -> false
        else -> isLowEnd(ctx) || slowNet(ctx)
    }

    // أبعاد البوستر: أصغر على الأجهزة الضعيفة أو النت البطيء لتقليل الذاكرة والبيانات
    /** رابط بوستر بحجم مناسب للصف (TMDB): w200 على الأجهزة الضعيفة، w300 غير كده. */
    fun posterUrl(ctx: Context, u: String): String {
        if (u.isBlank()) return u
        val w = if (isLowEnd(ctx) || slowNet(ctx)) "w200" else "w300"
        return u.replace("/w500/", "/$w/").replace("/w780/", "/$w/")
    }
    fun posterW(ctx: Context): Int = if (isLowEnd(ctx) || slowNet(ctx)) 240 else 360
    fun posterH(ctx: Context): Int = if (isLowEnd(ctx) || slowNet(ctx)) 360 else 540

    // أحجام صور التفاصيل والحلقات والغلاف: الأجهزة القوية بتاخد جودة أعلى، الضعيفة حجم أصغر بنفس الشكل تقريبًا
    fun detailW(ctx: Context): Int = if (isLowEnd(ctx)) 360 else 600
    fun detailH(ctx: Context): Int = if (isLowEnd(ctx)) 540 else 900
    fun thumbW(ctx: Context): Int = if (isLowEnd(ctx)) 288 else 400
    fun thumbH(ctx: Context): Int = if (isLowEnd(ctx)) 162 else 225
    fun coverW(ctx: Context): Int = if (isLowEnd(ctx)) 540 else 900
    fun coverH(ctx: Context): Int = if (isLowEnd(ctx)) 810 else 1350
}
