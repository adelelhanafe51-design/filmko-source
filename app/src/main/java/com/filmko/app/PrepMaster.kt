package com.filmko.app

import android.app.NotificationManager
import android.content.Context

/**
 * مفتاح واحد للقسم كله: طابور التهيئة + البحث في الخلفية + إشعاراته.
 * مفتوح: الاتنين شغالين والبحث بيمشي لوحده من غير أي لمسة.
 * مقفول: الخدمتين بيقفوا، الإشعارات تتمسح وقنواتها تتشال، ومفيش أي حاجة مجدولة تفصل وتشتغل تاني.
 */
object PrepMaster {
    const val KEY = "prep_master_on"

    fun on(ctx: Context): Boolean = try { Repo.prefs.getBoolean(KEY, false) } catch (_: Throwable) { false }

    fun set(ctx: Context, v: Boolean) {
        try { Repo.prefs.edit().putBoolean(KEY, v).apply() } catch (_: Throwable) {}
        if (v) {
            PrepSwitch.set(ctx, true)
            DeviceMode.setOn(ctx, true)
        } else {
            try { PrepSwitch.set(ctx, false) } catch (_: Throwable) {}
            try { DeviceMode.killAll(ctx) } catch (_: Throwable) {}
            try {
                val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.cancel(4411)
                nm.deleteNotificationChannel("prep_q")
            } catch (_: Throwable) {}
        }
    }
}
