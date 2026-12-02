package com.filmko.app

import android.app.NotificationManager
import android.content.Context

/**
 * وضع الجهاز المخصص اتشال من التطبيق خلاص (الخدمة والمفتاح والإشعار).
 * أول فتح بعد التحديث بيمسح إشعار النسخة القديمة وقنواته، ويقفل المفتاح المحفوظ،
 * عشان مايفضلش حاجة شغالة من التحديث اللي قبله.
 */
object LegacyDeviceModeCleanup {
    private val IDS = intArrayOf(4407, 4408)
    private val CHANNELS = listOf("device_mode", "device_ask")

    fun run(ctx: Context) {
        try { Repo.prefs.edit().putBoolean("device_mode_on", false).apply() } catch (_: Throwable) {}
        try {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            for (id in IDS) { try { nm.cancel(id) } catch (_: Throwable) {} }
            for (ch in CHANNELS) { try { nm.deleteNotificationChannel(ch) } catch (_: Throwable) {} }
        } catch (_: Throwable) {}
    }
}
