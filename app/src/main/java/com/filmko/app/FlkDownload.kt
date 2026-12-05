package com.filmko.app

import android.app.DownloadManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

// =====================================================================
//  تحميل الفيديو المشفّر: بيتنزّل ويتفك في نفس اللحظة (تدفق واحد، من غير ملف وسيط ولا إعادة معالجة)
//  والناتج في مجلد التنزيلات فيديو mp4 عادي يتفتح بأي مشغل.
//  لو النت قطع بيكمّل تلقائيًا من آخر نقطة (Range) بدل ما يبدأ من الأول.
// =====================================================================
object FlkDl {
    private const val MIN_ID = 1_000_000_000_000L   // معرّفات DownloadManager صغيرة؛ بتاعتنا من وقت النظام

    class St(@Volatile var status: Int = DownloadManager.STATUS_PENDING) {
        @Volatile var done = 0L
        @Volatile var total = 0L
    }

    private class FatalIo(m: String) : IOException(m)

    private val states = ConcurrentHashMap<Long, St>()

    private const val SEG = 8L * 1024 * 1024   // حجم كل جزء متوازي
    private const val PAR = 6                  // عدد الأجزاء اللي بتنزل في نفس الوقت

    /** الحجم الكلي الحقيقي من Content-Range (مش من طول النافذة اللي الووركر بيرجّعها). 0 لو مش معروف. */
    private fun probeTotal(cands: List<String>): Long {
        for (u in cands) {
            try {
                val r = Request.Builder().url(u).header("User-Agent", Net.UA).header("Range", "bytes=0-0").build()
                Net.client.newCall(r).execute().use { resp ->
                    if (resp.code == 206) {
                        val t = resp.header("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: 0L
                        if (t > 0) return t
                    }
                }
            } catch (_: Exception) {
            }
        }
        return 0L
    }

    /** جزء واحد [start..end]: Range + فك التشفير على الموضع الصح + كتابة على نفس الموضع في الملف. بيكمّل من آخر بايت لو الاتصال وقع، وبيبدّل المرايا. */
    private fun fetchSeg(ch: FileChannel, cands: List<String>, master: ByteArray, name: String, start: Long, end: Long,
                         done: AtomicLong, stop: AtomicBoolean, startCi: Int) {
        var attempt = 0
        var ci = startCi
        var got = 0L
        val need = end - start + 1
        val buf = ByteArray(128 * 1024)
        while (!stop.get()) {
            try {
                val url = cands[ci % cands.size]
                val b = Request.Builder().url(url).header("User-Agent", Net.UA).header("Range", "bytes=${start + got}-$end")
                Net.client.newCall(b.build()).execute().use { resp ->
                    if (resp.code != 206) {
                        if (resp.code in 400..499) Storage.markBad(url)
                        throw IOException("http ${resp.code}")
                    }
                    val body = resp.body ?: throw IOException("empty")
                    val cipher = Flk.cipherAt(master, name, start + got)
                    val inp = body.byteStream()
                    while (got < need) {
                        if (stop.get()) throw IOException("stopped")
                        val n = inp.read(buf, 0, minOf(buf.size.toLong(), need - got).toInt())
                        if (n < 0) break
                        Flk.apply(cipher, buf, 0, n)
                        val bb = ByteBuffer.wrap(buf, 0, n)
                        var w = 0L
                        while (bb.hasRemaining()) w += ch.write(bb, start + got + w)
                        got += n
                        done.addAndGet(n.toLong())
                    }
                }
                if (got >= need) return
                throw IOException("short")
            } catch (e: IOException) {
                if (stop.get()) throw e
                if (++attempt > 6 + cands.size * 2) throw e
                ci++
                Thread.sleep(minOf(8000L, 500L * attempt))
            }
        }
        throw IOException("stopped")
    }

    /** تحميل متوازي: PAR أجزاء في نفس الوقت، كل جزء بيتنزل ويتفك ويتكتب في مكانه. أي جزء بيفشل بيتعاد (ومرايا تانية) قبل ما التحميل كله يفشل. */
    private fun runParallel(ch: FileChannel, st: St, cands: List<String>, master: ByteArray, name: String, total: Long,
                            onProgress: (Long, Long) -> Unit) {
        st.total = total
        val segs = ((total + SEG - 1) / SEG).toInt()
        val next = AtomicInteger(0)
        val done = AtomicLong(0)
        val stop = AtomicBoolean(false)
        val workers = minOf(PAR, segs)
        val pool = Executors.newFixedThreadPool(workers)
        val futs = ArrayList<Future<*>>()
        for (w in 0 until workers) {
            futs.add(pool.submit(Runnable {
                while (!stop.get()) {
                    val i = next.getAndIncrement()
                    if (i >= segs) break
                    val s0 = i * SEG
                    val e0 = minOf(total, s0 + SEG) - 1
                    try {
                        fetchSeg(ch, cands, master, name, s0, e0, done, stop, w)
                    } catch (x: Exception) {
                        stop.set(true)
                        throw x
                    }
                }
            }))
        }
        try {
            var last = 0L
            while (futs.any { !it.isDone }) {
                Thread.sleep(250)
                st.done = done.get()
                val now = System.nanoTime()
                if (now - last > 800_000_000L) {
                    last = now
                    onProgress(st.done, total)
                }
            }
            for (f in futs) f.get()
        } finally {
            stop.set(true)
            pool.shutdownNow()
        }
        st.done = done.get()
        onProgress(st.done, total)
        if (st.done < total) throw IOException("short")
    }

    fun isOurs(id: Long) = id >= MIN_ID

    // سجل التحميلات المكتملة (بيشتغل على كل إصدارات أندرويد، بما فيها اللي قبل 10 اللي مفيهاش MediaStore.Downloads للاستعلام)
    data class Rec(val name: String, val path: String?, val uri: String?, val size: Long)

    @Synchronized fun records(): List<Rec> = try {
        val a = org.json.JSONArray(Repo.prefs.getString("flk_dl_list", "[]"))
        (0 until a.length()).map { i -> a.getJSONObject(i).let { o ->
            Rec(o.optString("n"), o.optString("p").ifBlank { null }, o.optString("u").ifBlank { null }, o.optLong("s")) } }
    } catch (_: Exception) { emptyList() }

    @Synchronized private fun saveRecs(l: List<Rec>) {
        val a = org.json.JSONArray()
        l.forEach { r -> a.put(org.json.JSONObject().put("n", r.name).put("p", r.path ?: "").put("u", r.uri ?: "").put("s", r.size)) }
        Repo.prefs.edit().putString("flk_dl_list", a.toString()).apply()
    }

    fun addRec(r: Rec) = saveRecs(records().filter { it.name != r.name || it.uri != r.uri || it.path != r.path } + r)
    fun removeRec(r: Rec) = saveRecs(records().filter { !(it.name == r.name && it.uri == r.uri && it.path == r.path) })

    fun recExists(ctx: Context, r: Rec): Boolean {
        if (r.path != null) return File(r.path).exists()
        val u = r.uri ?: return false
        return try { ctx.contentResolver.openFileDescriptor(Uri.parse(u), "r")?.close(); true } catch (_: Exception) { false }
    }

    /** مسح من التطبيق = مسح الملف الحقيقي من فولدر التنزيلات (الملفات اللي التطبيق نفسه نزّلها بس). */
    fun deleteRec(ctx: Context, r: Rec) {
        try {
            if (r.path != null) { File(r.path).delete(); r.uri?.let { try { ctx.contentResolver.delete(Uri.parse(it), null, null) } catch (_: Exception) {} } }
            else r.uri?.let { ctx.contentResolver.delete(Uri.parse(it), null, null) }
        } catch (_: Exception) {}
        removeRec(r)
    }

    fun start(ctx: Context, url: String, name: String, title: String): Long {
        var nid = System.currentTimeMillis()
        while (states.containsKey(nid)) nid++
        states[nid] = St()
        try {
            val i = Intent(ctx, FlkDownloadService::class.java)
                .putExtra("id", nid).putExtra("url", url).putExtra("name", name).putExtra("title", title)
            ContextCompat.startForegroundService(ctx, i)
        } catch (e: Exception) {
            states.remove(nid)
            throw e
        }
        return nid
    }

    private fun exists(ctx: Context, id: Long): Boolean {
        val path = Repo.prefs.getString("flkpath_$id", null)
        if (path != null) return File(path).exists()
        val u = Repo.prefs.getString("flkuri_$id", null) ?: return false
        return try {
            ctx.contentResolver.openFileDescriptor(Uri.parse(u), "r")?.close()
            true
        } catch (e: Exception) {
            false
        }
    }

    fun info(ctx: Context, id: Long): Downloads.Info? {
        val s = states[id]
        if (s != null) return Downloads.Info(s.status, s.done, s.total)
        // التحميل خلص في جلسة سابقة: نتأكد إن الملف لسه موجود
        return if (exists(ctx, id)) Downloads.Info(DownloadManager.STATUS_SUCCESSFUL, 1L, 1L) else null
    }

    fun uri(ctx: Context, id: Long): Uri? {
        if (!exists(ctx, id)) return null
        return Repo.prefs.getString("flkuri_$id", null)?.let { Uri.parse(it) }
    }

    private fun uniqueFile(dir: File, name: String): File {
        var f = File(dir, name)
        if (!f.exists()) return f
        val base = name.substringBeforeLast('.', name)
        val ext = name.substringAfterLast('.', "")
        var n = 1
        while (f.exists()) {
            f = File(dir, if (ext.isEmpty()) "$base ($n)" else "$base ($n).$ext")
            n++
        }
        return f
    }

    // بيرجّع true لو خلص. بيتنادى من خيط خلفية.
    fun run(ctx: Context, id: Long, url: String, name: String, onProgress: (Long, Long) -> Unit): Boolean {
        val st = states[id] ?: return false
        TStart.begin()
        st.status = DownloadManager.STATUS_RUNNING
        val res = ctx.contentResolver
        var outUri: Uri? = null
        var outFile: File? = null
        try {
            val ref = Flk.ref(url) ?: throw FatalIo("bad url")
            val master = Flk.keySync(ref.id) ?: throw FatalIo("no key")

            val out: FileOutputStream
            if (Build.VERSION.SDK_INT >= 29) {
                val cv = ContentValues()
                cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                cv.put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                cv.put(MediaStore.MediaColumns.IS_PENDING, 1)
                val u = res.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv) ?: throw FatalIo("insert")
                outUri = u
                val pfd = res.openFileDescriptor(u, "rw") ?: throw FatalIo("open")
                out = java.io.FileOutputStream(pfd.fileDescriptor)
            } else {
                val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                dir.mkdirs()
                val f = uniqueFile(dir, name)
                outFile = f
                out = FileOutputStream(f)
            }

            out.use { o ->
                val buf = ByteArray(256 * 1024)
                var attempt = 0
                var last = 0L
                val cands = Storage.byLatency(Flk.srcs(url) + Flk.mirrorsSync(ref.id, ref.name))
                var ci = 0
                TStart.markReq()
                val ptotal = probeTotal(cands)
                if (ptotal > 0) TStart.markByte()
                if (ptotal > 0) { st.total = ptotal; onProgress(0L, ptotal) }   // النسبة تبان من أول لحظة وعلى أي حجم
                if (ptotal > SEG * 2) {
                    runParallel(out.channel, st, cands, master, ref.name, ptotal, onProgress)
                } else while (true) {
                    try {
                        val b = Request.Builder().url(cands[ci % cands.size]).header("User-Agent", Net.UA)
                        if (st.done > 0) b.header("Range", "bytes=${st.done}-")
                        Net.client.newCall(b.build()).execute().use { resp ->
                            if (resp.code in 400..499) { Storage.markBad(cands[ci % cands.size]); throw FatalIo("http ${resp.code}") }
                            if (!resp.isSuccessful) throw IOException("http ${resp.code}")
                            if (st.done > 0 && resp.code != 206) throw IOException("no range")
                            val body = resp.body ?: throw IOException("empty")
                            val len = body.contentLength()
                            if (len > 0) st.total = st.done + len
                            resp.header("Content-Range")?.substringAfter('/')?.toLongOrNull()?.let { if (it > 0) st.total = it }
                            st.status = DownloadManager.STATUS_RUNNING
                            val cipher = Flk.cipherAt(master, ref.name, st.done)
                            val inp = body.byteStream()
                            while (true) {
                                val n = inp.read(buf)
                                if (n < 0) break
                                Flk.apply(cipher, buf, 0, n)
                                o.write(buf, 0, n)
                                st.done += n
                                val now = System.nanoTime()
                                if (now - last > 800_000_000L) {
                                    last = now
                                    onProgress(st.done, st.total)
                                }
                            }
                        }
                        if (st.total > 0 && st.done < st.total) throw IOException("short")
                        break
                    } catch (e: IOException) {
                        if ((e is FatalIo && cands.size <= 1) || ++attempt > 8 + cands.size * 2) throw e
                        if (e is FatalIo && cands.size > 1) { ci++; continue }   // رابط ميت (4xx): على طول للتالي من غير انتظار
                        if (attempt >= 2 && cands.size > 1) ci++
                        st.status = DownloadManager.STATUS_PAUSED
                        Thread.sleep(minOf(30_000L, 2_000L * attempt))
                    }
                }
            }

            // تثبيت الملف النهائي
            var finalUri: Uri? = null
            val uu = outUri
            if (uu != null) {
                val cv2 = ContentValues()
                cv2.put(MediaStore.MediaColumns.IS_PENDING, 0)
                res.update(uu, cv2, null, null)
                finalUri = uu
            } else {
                val f = outFile
                if (f != null) {
                    val latch = CountDownLatch(1)
                    var scanned: Uri? = null
                    MediaScannerConnection.scanFile(ctx, arrayOf(f.absolutePath), arrayOf("video/mp4")) { _, u ->
                        scanned = u
                        latch.countDown()
                    }
                    latch.await(5, TimeUnit.SECONDS)
                    finalUri = scanned
                    Repo.prefs.edit().putString("flkpath_$id", f.absolutePath).apply()
                }
            }
            if (finalUri != null) Repo.prefs.edit().putString("flkuri_$id", finalUri.toString()).apply()
            try { addRec(Rec(name, outFile?.absolutePath, finalUri?.toString(), if (st.total > 0) st.total else st.done)) } catch (_: Exception) {}
            st.status = DownloadManager.STATUS_SUCCESSFUL
            return true
        } catch (e: Exception) {
            try {
                outUri?.let { res.delete(it, null, null) }
                outFile?.delete()
            } catch (x: Exception) {
            }
            st.status = DownloadManager.STATUS_FAILED
            return false
        }
    }
}

class FlkDownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val active = AtomicInteger(0)
    @Volatile private var lastStart = 0

    override fun onBind(intent: Intent?): IBinder? = null

    private fun nm(): NotificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun channel() {
        if (Build.VERSION.SDK_INT >= 26) {
            nm().createNotificationChannel(NotificationChannel(CH, "تحميل الفيديو", NotificationManager.IMPORTANCE_LOW))
        }
    }

    private fun progressNote(title: String, done: Long, total: Long): Notification {
        val pct = if (total > 0) ((done * 100) / total).toInt().coerceIn(0, 100) else 0
        return NotificationCompat.Builder(this, CH)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(if (total > 0) "$pct%" else "جاري التحميل…")
            .setProgress(100, pct, total <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun startFg(title: String) {
        val n = progressNote(title, 0, 0)
        if (Build.VERSION.SDK_INT >= 29) startForeground(FG_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(FG_ID, n)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        channel()
        lastStart = startId
        val id = intent?.getLongExtra("id", -1L) ?: -1L
        val url = intent?.getStringExtra("url").orEmpty()
        val name = intent?.getStringExtra("name").orEmpty().ifBlank { "video.mp4" }
        val title = intent?.getStringExtra("title").orEmpty().ifBlank { "Filmko" }
        startFg(title)
        if (id < 0L || url.isBlank()) {
            if (active.get() == 0) stopSelf(startId)
            return START_NOT_STICKY
        }
        active.incrementAndGet()
        scope.launch {
            val ok = try {
                FlkDl.run(this@FlkDownloadService, id, url, name) { d, t -> nm().notify(FG_ID, progressNote(title, d, t)) }
            } catch (e: Throwable) {
                false
            }
            if (active.decrementAndGet() == 0) {
                stopFg()
                stopSelf(lastStart)   // يتجاهل لو وصل أمر تحميل أحدث في نفس اللحظة
            }
            val done = NotificationCompat.Builder(this@FlkDownloadService, CH)
                .setSmallIcon(if (ok) android.R.drawable.stat_sys_download_done else android.R.drawable.stat_notify_error)
                .setContentTitle(title)
                .setContentText(if (ok) "تم التحميل — الملف في مجلد التنزيلات" else "فشل التحميل")
                .setAutoCancel(true)
                .build()
            nm().notify(((id % 900_000L).toInt()) + 100, done)
        }
        return START_NOT_STICKY
    }

    @Suppress("DEPRECATION")
    private fun stopFg() {
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE) else stopForeground(true)
    }

    private companion object {
        const val CH = "filmko_dl"
        const val FG_ID = 4177
    }
}
