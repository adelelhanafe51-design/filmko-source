package com.filmko.app

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.google.android.gms.tasks.Tasks
import androidx.work.CoroutineWorker
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.security.KeyStore
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

// =====================================================================
//  التشغيل في الخلفية: بعد إضافة مهمة تقدر تقفل التطبيق والنت.
//  أول ما النت يرجع، النظام يشغّل العامل: يدخل بالرقم السري المحفوظ (مشفّر بمفتاح الجهاز)،
//  يكمل المهام (متابعة GitHub ← كتابة الروابط ← النشر)، ثم يخرج.
// =====================================================================
object BgAuth {
    private const val ALIAS = "filmko_bg"
    private fun sp(ctx: Context) = ctx.getSharedPreferences("bg", Context.MODE_PRIVATE)

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build()
        )
        return g.generateKey()
    }

    fun save(ctx: Context, pin: String) {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        val ct = c.doFinal(pin.toByteArray())
        val v = Base64.encodeToString(c.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(ct, Base64.NO_WRAP)
        sp(ctx).edit().putString("v", v).remove("err").apply()
    }

    fun pin(ctx: Context): String? = try {
        val v = sp(ctx).getString("v", null) ?: return null
        val iv = Base64.decode(v.substringBefore(':'), Base64.NO_WRAP)
        val ct = Base64.decode(v.substringAfter(':'), Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
        String(c.doFinal(ct))
    } catch (e: Exception) { null }

    fun clear(ctx: Context) { sp(ctx).edit().remove("v").apply() }
    fun err(ctx: Context): String = sp(ctx).getString("err", "").orEmpty()
    fun setErr(ctx: Context, m: String) { sp(ctx).edit().putString("err", m).apply() }
    fun lastRun(ctx: Context): Long = sp(ctx).getLong("last", 0L)
    fun markRun(ctx: Context) { sp(ctx).edit().putLong("last", System.currentTimeMillis()).apply() }
}

object BgSchedule {
    private fun cons() = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    fun ensure(ctx: Context) {
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(
            "filmko-bg", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<BgWorker>(15, TimeUnit.MINUTES).setConstraints(cons()).build()
        )
    }

    fun soon(ctx: Context, minutes: Long = 2) {
        if (BgAuth.pin(ctx) == null) return
        ensure(ctx)
        WorkManager.getInstance(ctx).enqueueUniqueWork(
            "filmko-bg-soon", ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<BgWorker>().setInitialDelay(minutes, TimeUnit.MINUTES).setConstraints(cons()).build()
        )
    }

    fun cancel(ctx: Context) {
        WorkManager.getInstance(ctx).cancelUniqueWork("filmko-bg")
        WorkManager.getInstance(ctx).cancelUniqueWork("filmko-bg-soon")
    }
}

class BgWorker(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    override suspend fun doWork(): Result {
        val c = applicationContext
        Announce.check(c)
        DbSwitch.checkPointer(c)
        CloudBackup.monitor()
        if (Repo.isAdmin.value) return Result.success()          // جلسة مفتوحة في التطبيق تتولى الأمر
        val pin = BgAuth.pin(c) ?: return Result.success()
        AutoPilot.reload()
        val needPilot = AutoPilot.hasPending()
        val needBk = CloudBackup.due()
        if (!needPilot && !needBk) return Result.success()
        try {
            Repo.adminLogin(pin)
        } catch (e: Exception) {
            BgAuth.setErr(c, "تعذر الدخول بالرقم المحفوظ. لو غيّرت الرقم السري، احفظه من جديد في تبويب التحكم.")
            return Result.success()
        }
        try {
            if (needPilot) { AutoPilot.runOnce(); BgAuth.markRun(c) }
            if (needBk) CloudBackup.runIfDue()
        } finally {
            Repo.adminLogout()
        }
        if (AutoPilot.hasPending()) BgSchedule.soon(c, 2)
        return Result.success()
    }
}

// إشعارات بدون Firebase: العامل الدوري (كل 15 دقيقة) يقرأ آخر إعلان من الملف العام ويعرضه مرة واحدة
object Announce {
    fun check(c: Context) {
        try {
            val d = Tasks.await(Repo.db.collection("announce").document("latest").get(), 20, java.util.concurrent.TimeUnit.SECONDS).data ?: return
            val id = d["id"] as? String ?: return
            val sp = c.getSharedPreferences("bg", Context.MODE_PRIVATE)
            val seen = sp.getString("ann", null)
            sp.edit().putString("ann", id).apply()
            if (seen == null || seen == id) return
            if (Build.VERSION.SDK_INT >= 33 && c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
            val pi = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val n = NotificationCompat.Builder(c, "filmko")
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle((d["name"] as? String).orEmpty().ifBlank { "Filmko" })
                .setContentText((d["body"] as? String).orEmpty())
                .setContentIntent(pi).setAutoCancel(true).build()
            (c.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager).notify(7001, n)
        } catch (_: Exception) {}
    }
}
