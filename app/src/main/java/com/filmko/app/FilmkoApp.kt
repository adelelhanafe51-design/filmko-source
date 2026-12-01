package com.filmko.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.google.firebase.messaging.FirebaseMessaging

class FilmkoApp : Application(), ImageLoaderFactory {
    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel("filmko", "Filmko", NotificationManager.IMPORTANCE_DEFAULT)
            )
        }
        Repo.init(this)
        // استرجاع جلسة الإدارة من الجلسة المحفوظة (خيط خلفي، مش على الـmain): من غير أي خطوة يدوية
        Thread { try { Repo.restoreAdmin() } catch (_: Throwable) {} }.start()
        sweepTemp()
        // شغل مش لازم قبل أول شاشة: متأخر 20 ثانية عشان دقيقة ما بعد التثبيت تفضل ناعمة (مسار QR -> فيلم)
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            Thread {
                try { FirebaseMessaging.getInstance().subscribeToTopic("all") } catch (_: Throwable) {}
                try { BgSchedule.ensure(this) } catch (_: Throwable) {}
            }.start()
        }, 20_000L)
    }

    /** تنظيف ذاتي: أي ملفات مؤقتة أو أجزاء ناقصة فضت ورا تشغيل أو تحميل اتقطع بتتمسح من كاش التطبيق بعد 6 ساعات من آخر لمسة. الكاشات المُدارة (posters, media_cache) ليها حدودها الخاصة ومابتتلمسش. */
    private fun sweepTemp() {
        Thread {
            try {
                val cut = System.currentTimeMillis() - 6 * 3600_000L
                val skip = setOf("posters", "media_cache")
                fun sweep(dir: java.io.File) {
                    dir.listFiles()?.forEach { f ->
                        if (f.isDirectory) { if (f.name !in skip) sweep(f); if (f.listFiles()?.isEmpty() == true && f.name !in skip) f.delete() }
                        else if (f.lastModified() < cut && (f.name.endsWith(".tmp") || f.name.endsWith(".part") || f.name.startsWith("flk_") || f.name.startsWith("care_") || f.name.startsWith("upd_"))) f.delete()
                    }
                }
                sweep(cacheDir); sweep(filesDir)
            } catch (_: Throwable) {}
        }.start()
    }

    // كاش الصور مضبوط حسب قوة الجهاز. RGB_565 على الأجهزة الضعيفة بيقلل نص الذاكرة المستخدمة للصور
    override fun newImageLoader(): ImageLoader {
        val low = Perf.isLowEnd(this)
        return ImageLoader.Builder(this)
            .memoryCache { MemoryCache.Builder(this).maxSizePercent(if (low) 0.08 else 0.15).build() }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("posters"))
                    .maxSizeBytes(if (low) 40L shl 20 else 80L shl 20)
                    .build()
            }
            .allowRgb565(low)
            .crossfade(false)
            .build()
    }
}
