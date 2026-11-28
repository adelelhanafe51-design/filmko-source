package com.filmko.app

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow

// فتح منشور معيّن من QR، بغض النظر عن الدومين (أو من غير دومين):
//  1) التطبيق مثبّت: الصفحة تفتح filmko://w/ID مباشرة
//  2) أول تشغيل بعد التثبيت: الصفحة تكون نسخت filmko://w/ID في الحافظة قبل التحميل، فنقرأه هنا
// المعرّف (ID) هو الأساس مش الرابط، عشان كده أي دومين قديم أو جديد أو github.io يشتغل بنفس الطريقة.
object DeepLink { val pending = MutableStateFlow<String?>(null) }

object DeferredLink {
    private val re = Regex("filmko://w/([a-z0-9]+)", RegexOption.IGNORE_CASE)

    fun fromIntent(i: Intent?): String? {
        val d = i?.data ?: return null
        if (d.scheme != "filmko") return null
        return d.lastPathSegment?.filter { it.isLetterOrDigit() }?.takeIf { it.isNotEmpty() && it != "home" }
    }

    // نحاول لحد 3 مرات (مش مرة واحدة بس): لو الحافظة كانت مش متاحة أول مرة ما نخسرش الفيلم
    fun fromClipboardOnce(ctx: Context): String? {
        val sp = ctx.getSharedPreferences("deferred", Context.MODE_PRIVATE)
        if (sp.getBoolean("done", false)) return null
        val tries = sp.getInt("tries", 0) + 1
        return try {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val t = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty()
            val id = re.find(t)?.groupValues?.get(1)
            if (id != null) {
                if (Build.VERSION.SDK_INT >= 28) cm.clearPrimaryClip()
                sp.edit().putBoolean("done", true).apply()
            } else sp.edit().putInt("tries", tries).putBoolean("done", tries >= 3).apply()
            id
        } catch (e: Exception) {
            sp.edit().putInt("tries", tries).putBoolean("done", tries >= 3).apply()
            null
        }
    }
}
