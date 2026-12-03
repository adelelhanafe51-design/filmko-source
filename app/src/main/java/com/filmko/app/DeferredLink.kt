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

    /** رقم صحيح = رقم العمل (qn). معرّف الوثيقة حروف وأرقام ومستحيل يكون كله أرقام، فمفيش تعارض. */
    private fun norm(id: String?): String? = id?.let { v -> if (v.isNotEmpty() && v.all { it.isDigit() }) "qn:" + v else v }

    fun fromIntent(i: Intent?): String? {
        val d = i?.data ?: return null
        val id = d.lastPathSegment?.filter { it.isLetterOrDigit() }?.takeIf { it.isNotEmpty() && it != "home" }
        return when {
            d.scheme == "filmko" -> norm(id)
            // App Links: https://<host>/w/<id> — نفس المعرّف من غير أي intent://
            (d.scheme == "https" || d.scheme == "http") &&
                d.pathSegments?.size == 2 && d.pathSegments[0] == "w" -> norm(id)
            // App Links: https://<host>/<رقم> أو /<رقم>.jpg — الرقم هو qn بتاع العمل
            (d.scheme == "https" || d.scheme == "http") && d.pathSegments?.size == 1 -> {
                val seg = d.pathSegments[0].removeSuffix(".jpg")
                if (seg.isNotEmpty() && seg.all { it.isDigit() }) "qn:" + seg else null
            }
            else -> null
        }
    }

    // نحاول لحد 3 مرات (مش مرة واحدة بس): لو الحافظة كانت مش متاحة أول مرة ما نخسرش الفيلم
    fun fromClipboardOnce(ctx: Context): String? {
        val sp = ctx.getSharedPreferences("deferred", Context.MODE_PRIVATE)
        if (sp.getBoolean("done", false)) return null
        val tries = sp.getInt("tries", 0) + 1
        return try {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val t = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty()
            val id = norm(re.find(t)?.groupValues?.get(1))
            if (id != null) {
                if (Build.VERSION.SDK_INT >= 28) cm.clearPrimaryClip()
                // بنحفظ آخر توكن قريبناه، عشان لو الحافظة اتغيّرت بعد كده ما نضيّعش الفيلم
                sp.edit().putBoolean("done", true).putString("last", id).putLong("lastAt", System.currentTimeMillis()).apply()
                id
            } else {
                // مفيش توكن في الحافظة: أول تشغيل بس بنكمّل بآخر توكن محفوظ (لو موجود)
                val stored = sp.getString("last", null)
                val fresh = System.currentTimeMillis() - sp.getLong("lastAt", 0L) < 30L * 24 * 3600_000L
                val used = sp.getBoolean("stored_used", false)
                sp.edit().putInt("tries", tries).putBoolean("done", tries >= 3).apply()
                if (stored != null && fresh && !used) { sp.edit().putBoolean("stored_used", true).apply(); stored } else null
            }
        } catch (e: Exception) {
            sp.edit().putInt("tries", tries).putBoolean("done", tries >= 3).apply()
            null
        }
    }
}
