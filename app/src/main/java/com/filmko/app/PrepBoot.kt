package com.filmko.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * بعد ما الجهاز يقوم من جديد: لو مفتاح التهيئة مفتوح، الخدمة ترجع تشتغل لوحدها
 * من غير ما يفتح التطبيق.
 */
class PrepBootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        try {
            if (PrepSwitch.on(ctx)) PrepQueueService.start(ctx)
        } catch (_: Throwable) {}
    }
}
