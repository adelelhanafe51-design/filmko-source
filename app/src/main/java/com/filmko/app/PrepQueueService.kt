package com.filmko.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * طابور التهيئة في الخلفية.
 * بياخد الوظائف من prepjobs (state=searching) اللي الواجهة كتبتها، بيجرّبها بمتصفح غير مربوط بنافذة،
 * ولو طلّع لينك بيكتب النتيجة في results الأول وبعدين بيمسح الوظيفة.
 * لو مقدرش (المتصفح المخفي مش بيوصل للزرار)، بيعلّم الوظيفة needs_screen وبينبّه إن الشاشة مطلوبة.
 * بيقف لما المفتاح يتقفل.
 */
class PrepQueueService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val CH = "prep_q"
    private val FG_ID = 4411
    @Volatile private var busy = false

    override fun onBind(intent: Intent?) = null

    private fun note(text: String): Notification {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CH) == null) {
                nm.createNotificationChannel(NotificationChannel(CH, "تهيئة في الخلفية", NotificationManager.IMPORTANCE_MIN).apply {
                    setShowBadge(false)
                    lockscreenVisibility = Notification.VISIBILITY_SECRET
                })
            }
        }
        val pi = PendingIntent.getActivity(
            this, 11, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CH)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("التهيئة شغالة")
            .setContentText(text.take(90))
            .setContentIntent(pi)
            .setOngoing(true).setOnlyAlertOnce(true).setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .build()
    }

    private fun push(text: String) {
        PrepState.line = text
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(FG_ID, note(text))
        } catch (_: Throwable) {}
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (Build.VERSION.SDK_INT >= 29) startForeground(FG_ID, note("بتبدأ"), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(FG_ID, note("بتبدأ"))
        PrepState.running = true
        push("شغالة")
        scope.launch {
            while (PrepSwitch.on(this@PrepQueueService)) {
                try { tick() } catch (_: Throwable) {}
                delay(25_000)
            }
            PrepState.running = false
            push("واقفة")
            try { stopForeground(true) } catch (_: Throwable) {}
            stopSelf()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        PrepState.running = false
        try { scope.cancel() } catch (_: Throwable) {}
        super.onDestroy()
    }

    private fun stamp(): String = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())

    private suspend fun tick() {
        if (busy) return
        if (!PrepSwitch.on(this)) return
        val now = prepNow()
        val jobs = try {
            // prepjobs مقفول على غير الأدمن: نتأكد من الجلسة الأول، ولو مفيش نقول السبب بدل ما نبلعه
            if (!AdminSession.ensure()) { android.util.Log.w("prep", "مفيش جلسة إدارة — قراءة prepjobs اتأجلت"); return }
            Repo.db.collection("prepjobs").whereEqualTo("state", "searching").limit(6).get().await().documents
        } catch (_: Throwable) { emptyList() }
        if (jobs.isEmpty()) { push("مفيش طلبات — مستنية"); return }
        busy = true
        try {
            for (d in jobs) {
                if (!PrepSwitch.on(this)) break
                val attempts = (d.getLong("attempts") ?: 0L).toInt()
                val next = d.getLong("nextTryAt") ?: 0L
                if (attempts >= 4) continue
                if (next > now) continue
                val name = (d.getString("name") ?: d.getString("title") ?: "").trim()
                val site = (d.getString("site") ?: "").trim().ifBlank { "https://cimanow.cc" }
                if (name.isBlank()) continue
                val kind = (d.getString("kind") ?: "movie").trim()
                val episode = (d.getLong("episode") ?: 0L).toInt()
                val season = (d.getLong("season") ?: 0L).toInt()
                push("بتحاول: $name")
                val found = attempt(site, name)
                if (found.isEmpty()) {
                    try {
                        d.reference.update(
                            mapOf(
                                "attempts" to attempts + 1,
                                "lastTryAt" to prepNow(),
                                "nextTryAt" to prepNow() + (attempts + 1) * 180_000L,
                                "stage" to "needs_screen",
                                "log" to "${stamp()} الخلفية جرّبت «$name» ومطلّعتش لينك — افتح التهيئة والشاشة مفتوحة",
                            )
                        ).await()
                    } catch (_: Throwable) {}
                    notifyNeedsScreen(name)
                    continue
                }
                // النتيجة الأول، والحذف بعدها
                var wrote = 0
                for (f in found.take(5)) {
                    try {
                        PrepResults.write(d.id, name, kind, season, episode, f.q, f.url)
                        wrote++
                    } catch (_: Throwable) {}
                }
                if (wrote > 0) {
                    try { d.reference.update(mapOf("stage" to "done", "state" to "done", "log" to "${stamp()} $wrote نتيجة اتكتبت في results")).await() } catch (_: Throwable) {}
                    prepDeleteJob(d.id)
                    push("خلصت «$name» — $wrote نتيجة")
                    notifyDone(name, wrote)
                }
            }
        } finally { busy = false }
    }

    /** محاولة بمتصفح غير مربوط بنافذة، بمقاس شاشة، من غير أي Activity */
    private suspend fun attempt(site: String, name: String): List<Found> {
        val app = applicationContext
        val dm = resources.displayMetrics
        val wpx = (412 * dm.density).toInt()
        val hpx = (900 * dm.density).toInt()
        val web = PrepWeb(app) { /* سجل الخلفية مش بيتعرض */ }
        val wv: WebView = try { web.create() } catch (_: Throwable) { return emptyList() }
        try {
            try {
                wv.layoutParams = ViewGroup.LayoutParams(wpx, hpx)
                wv.measure(
                    View.MeasureSpec.makeMeasureSpec(wpx, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(hpx, View.MeasureSpec.EXACTLY)
                )
                wv.layout(0, 0, wpx, hpx)
            } catch (_: Throwable) {}
            val all = withTimeoutOrNull(240_000) {
                PrepHunt.run(web, site, listOf(name)) { }
            } ?: emptyList()
            if (all.isEmpty()) return emptyList()
            val picked = PrepHunt.pick(all)
            return if (picked.isNotEmpty()) picked else all
        } catch (_: Throwable) {
            return emptyList()
        } finally {
            try { web.closeAllPopups() } catch (_: Throwable) {}
            try { wv.stopLoading(); wv.loadUrl("about:blank"); wv.destroy() } catch (_: Throwable) {}
        }
    }

    private fun notify(id: Int, title: String, body: String) {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel("prep_ask") == null) {
                nm.createNotificationChannel(NotificationChannel("prep_ask", "التهيئة", NotificationManager.IMPORTANCE_DEFAULT))
            }
            val pi = PendingIntent.getActivity(
                this, 12, Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            nm.notify(id, NotificationCompat.Builder(this, "prep_ask")
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentTitle(title).setContentText(body.take(120))
                .setContentIntent(pi).setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT).build())
        } catch (_: Throwable) {}
    }

    private fun notifyNeedsScreen(name: String) =
        notify(4412, "محتاجة الشاشة", "«$name»: افتح التهيئة وسيبها مفتوحة شوية")

    private fun notifyDone(name: String, n: Int) =
        notify(4413, "الرابط جاهز", "«$name» — $n نتيجة في السجل")

    companion object {
        fun start(ctx: Context) {
            try {
                ContextCompat.startForegroundService(ctx, Intent(ctx, PrepQueueService::class.java))
            } catch (_: Throwable) {}
        }

        fun stop(ctx: Context) {
            try { ctx.stopService(Intent(ctx, PrepQueueService::class.java)) } catch (_: Throwable) {}
        }
    }
}
