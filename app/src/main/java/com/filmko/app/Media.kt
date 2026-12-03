@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.filmko.app

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

// ======================= الشبكة =======================
object Net {
    const val UA = "Mozilla/5.0 (Linux; Android 12; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) " +
        "Chrome/124.0.0.0 Mobile Safari/537.36"

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .build()
    }
}

// ======================= أنواع الروابط =======================
enum class Kind { HLS, DASH, SS, DIRECT, WEB, UNKNOWN }

object Media {
    private val EXT = setOf(
        "mp4", "m4v", "mov", "mkv", "webm", "3gp", "ts", "flv", "avi", "ogv", "mpg", "mpeg", "wmv",
        "mp3", "m4a", "aac", "ogg", "oga", "wav", "flac", "opus", "flk"
    )

    private fun driveDirect(id: String) =
        "https://drive.usercontent.google.com/download?id=$id&export=download&confirm=t"

    // تحويل الروابط الشائعة (درايف/دروب بوكس/جيت هب) إلى رابط مباشر
    fun normalize(raw: String): String {
        var u = raw.trim().replace(" ", "%20")
        if (u.isEmpty()) return u
        if (u.startsWith("//")) u = "https:$u"
        if (!u.contains("://")) u = "https://$u"
        val low = u.lowercase(Locale.US)
        if (low.contains("drive.google.com") || low.contains("docs.google.com/uc")) {
            Regex("/file/d/([\\w-]+)").find(u)?.let { return driveDirect(it.groupValues[1]) }
            Regex("[?&]id=([\\w-]+)").find(u)?.let { return driveDirect(it.groupValues[1]) }
        }
        if (low.contains("://www.dropbox.com") || low.contains("://dropbox.com")) {
            u = u.replace("://www.dropbox.com", "://dl.dropboxusercontent.com")
                .replace("://dropbox.com", "://dl.dropboxusercontent.com")
                .replace("?dl=0", "?").replace("&dl=0", "").trimEnd('?')
            return u
        }
        Regex("^https://github\\.com/([^/]+/[^/]+)/blob/(.+)$").find(u)?.let {
            return "https://raw.githubusercontent.com/${it.groupValues[1]}/${it.groupValues[2]}"
        }
        return u
    }

    // رابط يوتيوب -> صفحة تضمين
    fun youtubeEmbed(url: String): String? {
        val m = Regex("(?:youtube\\.com/(?:watch\\?(?:.*&)?v=|embed/|shorts/)|youtu\\.be/)([\\w-]{6,})").find(url)
            ?: return null
        return "https://www.youtube.com/embed/${m.groupValues[1]}?autoplay=1&playsinline=1&rel=0"
    }

    // تصنيف سريع حسب الرابط فقط (بدون شبكة)
    fun kindOf(url: String): Kind {
        val low = url.lowercase(Locale.US)
        if (youtubeEmbed(url) != null) return Kind.WEB
        val path = (Uri.parse(url).path ?: "").lowercase(Locale.US)
        return when {
            low.contains(".m3u8") -> Kind.HLS
            low.contains(".mpd") -> Kind.DASH
            low.contains(".ism/manifest") || low.contains(".isml/manifest") -> Kind.SS
            low.startsWith("rtsp://") || low.startsWith("rtmp://") -> Kind.DIRECT
            EXT.contains(path.substringAfterLast('.', "")) -> Kind.DIRECT
            else -> Kind.UNKNOWN
        }
    }

    // فحص سريع للرابط الغامض: يحدد هل هو بث HLS/DASH أو فيديو مباشر أو صفحة ويب
    suspend fun probe(url: String): Kind = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder().url(url).header("Range", "bytes=0-2047").header("Accept", "*/*").build()
            Net.client.newCall(req).execute().use { r ->
                if (!r.isSuccessful) {
                    Kind.DIRECT
                } else {
                    val ct = r.header("Content-Type").orEmpty().lowercase(Locale.US)
                    val fin = r.request.url.toString().lowercase(Locale.US)
                    if (ct.contains("mpegurl") || fin.contains(".m3u8")) Kind.HLS
                    else if (ct.contains("dash+xml") || fin.contains(".mpd")) Kind.DASH
                    else if (ct.startsWith("video/") || ct.startsWith("audio/")) Kind.DIRECT
                    else {
                        val head = try { r.peekBody(512).string().trimStart().lowercase(Locale.US) } catch (e: Exception) { "" }
                        if (head.startsWith("#extm3u")) Kind.HLS
                        else if (head.contains("<mpd")) Kind.DASH
                        else if (ct.contains("text/html") || head.startsWith("<!doctype html") || head.startsWith("<html")) Kind.WEB
                        else Kind.DIRECT
                    }
                }
            }
        } catch (e: Exception) {
            Kind.DIRECT
        }
    }
}

// ======================= الكاش + مصدر البيانات =======================
object MediaStack {
    @Volatile private var cache: SimpleCache? = null

    fun cache(ctx: Context): SimpleCache {
        cache?.let { return it }
        synchronized(this) {
            cache?.let { return it }
            val c = SimpleCache(
                File(ctx.applicationContext.cacheDir, "media_cache"),
                LeastRecentlyUsedCacheEvictor((if (Perf.isLowEnd(ctx)) 150L else 400L) * 1024 * 1024),
                StandaloneDatabaseProvider(ctx.applicationContext)
            )
            cache = c
            return c
        }
    }

    fun factory(ctx: Context): CacheDataSource.Factory {
        val http = OkHttpDataSource.Factory(Net.client).setUserAgent(Net.UA)
        return CacheDataSource.Factory()
            .setCache(cache(ctx))
            .setUpstreamDataSourceFactory(http)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    // للمشغل: نفس المصنع + فك تشفير ملفات .flk (أي رابط تاني بيعدّي زي ما هو بدون أي تأثير)
    // فيلم مقسوم على أكتر من بوت تلجرام: TgDataSource بيوصل الأجزاء كملف واحد، وغير كده نفس المسار القديم
    fun playFactory(ctx: Context): androidx.media3.datasource.DataSource.Factory = TgDataSourceFactory(FlkDataSourceFactory(factory(ctx)))
}

// ======================= التسخين المسبق (بدء فوري للتشغيل) =======================
object Warmup {
    private val exec = Executors.newSingleThreadExecutor()
    private val seen = ConcurrentHashMap<String, Boolean>()
    private const val HEAD_EXTRA = 1_500_000L
    private const val CAP = 20L * 1024 * 1024

    fun prefetch(ctx: Context, rawUrl: String) {
        val url = Media.normalize(rawUrl)
        if (url.isBlank()) return
        val k = Media.kindOf(url)
        if (k != Kind.DIRECT && k != Kind.UNKNOWN) return
        if (seen.putIfAbsent(url, true) != null) return
        val app = ctx.applicationContext
        exec.execute {
            try {
                run(app, url)
            } catch (t: Throwable) {
                seen.remove(url)
            }
        }
    }

    private fun u32(b: ByteArray, o: Int): Long =
        ((b[o].toLong() and 0xFF) shl 24) or ((b[o + 1].toLong() and 0xFF) shl 16) or
            ((b[o + 2].toLong() and 0xFF) shl 8) or (b[o + 3].toLong() and 0xFF)

    private fun u64(b: ByteArray, o: Int): Long = (u32(b, o) shl 32) or u32(b, o + 4)

    // يقرأ مجالًا صغيرًا؛ يرجع null إن لم يدعم الخادم المجالات
    private fun fetchRange(url: String, start: Long, end: Long): Pair<ByteArray, Long>? {
        val req = Request.Builder().url(url).header("Range", "bytes=$start-$end").header("Accept", "*/*").build()
        Net.client.newCall(req).execute().use { r ->
            if (r.code != 206) return null
            val ct = r.header("Content-Type").orEmpty().lowercase(Locale.US)
            if (ct.contains("html") || ct.contains("mpegurl") || ct.contains("xml")) return null
            val total = r.header("Content-Range").orEmpty().substringAfterLast('/', "").trim().toLongOrNull() ?: -1L
            val raw = r.body?.bytes() ?: return null
            val body = if (Flk.isFlk(url)) (Flk.decryptRange(url, start, raw) ?: return null) else raw
            return Pair(body, total)
        }
    }

    private fun run(ctx: Context, url: String) {
        // الملف المشفّر: لو المفتاح مش متاح (أوفلاين/غير مسجّل) مفيش تسخين
        Flk.ref(url)?.let { if (Flk.keySync(it.id) == null) return }
        val first = fetchRange(url, 0, 65535) ?: return
        var buf = first.first
        var bufStart = 0L
        val total = first.second
        var pos = 0L
        var moovStart = -1L
        var moovEnd = -1L
        var mdatSeen = false
        var tries = 0
        while (tries < 8) {
            tries++
            if (pos < bufStart || (pos - bufStart).toInt() + 16 > buf.size) {
                val h = fetchRange(url, pos, pos + 15) ?: break
                buf = h.first
                bufStart = pos
            }
            val o = (pos - bufStart).toInt()
            if (o < 0 || o + 8 > buf.size) break
            var size = u32(buf, o)
            val type = String(buf, o + 4, 4, Charsets.ISO_8859_1)
            if (size == 1L && o + 16 <= buf.size) size = u64(buf, o + 8)
            if (size == 0L && total > 0) size = total - pos
            if (size < 8) break
            if (type == "moov") {
                moovStart = pos
                moovEnd = pos + size
                break
            }
            if (type == "mdat") mdatSeen = true
            pos += size
            if (total in 1..pos) break
        }

        val ranges = ArrayList<Pair<Long, Long>>()
        if (moovStart >= 0 && !mdatSeen) {
            var end = moovEnd + HEAD_EXTRA
            if (total > 0 && end > total) end = total
            if (end > CAP) end = CAP
            ranges.add(Pair(0L, end))
        } else if (moovStart >= 0 && mdatSeen && moovEnd - moovStart <= CAP) {
            ranges.add(Pair(0L, minOf(HEAD_EXTRA, if (total > 0) total else HEAD_EXTRA)))
            ranges.add(Pair(moovStart, if (total > 0) minOf(moovEnd, total) else moovEnd))
        } else {
            ranges.add(Pair(0L, minOf(HEAD_EXTRA, if (total > 0) total else HEAD_EXTRA)))
        }

        val factory = MediaStack.factory(ctx)
        for ((s, e) in ranges) {
            if (e <= s) continue
            val spec = DataSpec.Builder().setUri(url).setPosition(s).setLength(e - s).build()
            CacheWriter(factory.createDataSource(), spec, null, null).cache()
        }
    }
}

// ======================= التحميل داخل التطبيق =======================
object Downloads {
    class Info(val status: Int, val done: Long, val total: Long)

    private fun mimeFor(ext: String) = when (ext) {
        "mkv" -> "video/x-matroska"
        "webm" -> "video/webm"
        "mov" -> "video/quicktime"
        "3gp" -> "video/3gpp"
        "mp3" -> "audio/mpeg"
        else -> "video/mp4"
    }

    fun fileName(title: String, label: String, url: String): String {
        val ext = (Uri.parse(url).path ?: "").substringAfterLast('.', "").lowercase(Locale.US)
            .let { if (it in setOf("mp4", "mkv", "webm", "mov", "3gp", "mp3")) it else "mp4" }
        val base = "$title - $label".replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().take(90)
        return "$base.$ext"
    }

    fun enqueue(ctx: Context, url: String, name: String, title: String): Long {
        if (Flk.isFlk(url)) return FlkDl.start(ctx, url, name, title)
        val dm = ctx.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val ext = name.substringAfterLast('.', "mp4")
        val req = DownloadManager.Request(Uri.parse(url))
            .setTitle(title)
            .setDescription("Filmko")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setAllowedOverMetered(true)
            .setAllowedOverRoaming(true)
            .setMimeType(mimeFor(ext))
            .addRequestHeader("User-Agent", Net.UA)
            .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
        return dm.enqueue(req)
    }

    fun query(ctx: Context, id: Long): Info? {
        if (FlkDl.isOurs(id)) return FlkDl.info(ctx, id)
        val dm = ctx.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val c = dm.query(DownloadManager.Query().setFilterById(id)) ?: return null
        c.use {
            if (!it.moveToFirst()) return null
            val st = it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
            val done = it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
            val tot = it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
            return Info(st, done, tot)
        }
    }

    fun uriOf(ctx: Context, id: Long): Uri? {
        if (FlkDl.isOurs(id)) return FlkDl.uri(ctx, id)
        val dm = ctx.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        return dm.getUriForDownloadedFile(id)
    }
}
