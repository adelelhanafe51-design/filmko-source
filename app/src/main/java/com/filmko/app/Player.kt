@file:OptIn(ExperimentalMaterial3Api::class, androidx.media3.common.util.UnstableApi::class)

package com.filmko.app

import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.focusable
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.foundation.border
import android.Manifest
import android.app.Activity
import android.app.DownloadManager
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private fun mediaItemFor(url: String, kind: Kind): MediaItem {
    val b = MediaItem.Builder().setUri(url)
    when (kind) {
        Kind.HLS -> b.setMimeType(MimeTypes.APPLICATION_M3U8)
        Kind.DASH -> b.setMimeType(MimeTypes.APPLICATION_MPD)
        Kind.SS -> b.setMimeType(MimeTypes.APPLICATION_SS)
        Kind.DIRECT -> if (Flk.isFlk(url)) b.setMimeType(MimeTypes.VIDEO_MP4)
        else -> {}
    }
    return b.build()
}

private fun firstLink(l: Links): String = l.main.ifBlank { l.play.values.firstOrNull().orEmpty() }

@Composable
fun PlayScreen(id: String, epId: String?, nav: Nav) {
    val all by Repo.titles.collectAsState()
    val eps by remember(id) { Repo.episodes(id) }.collectAsState(initial = emptyList())
    val t = all.firstOrNull { it.id == id }
    val ep = eps.firstOrNull { it.id == epId }
    if (t == null || (epId != null && ep == null)) {
        Column(Modifier.fillMaxSize()) { TopBar("", nav.pop); Loading() }
    } else {
        val cfgNow by Repo.appCfg.collectAsState()
        val adm by Repo.isAdmin.collectAsState()
        if (cfgNow.isNotEmpty() && Ctl.playOff && !adm) {
            Column(Modifier.fillMaxSize()) {
                TopBar(t.name, nav.pop)
                androidx.compose.material3.Text("التشغيل متوقف مؤقتًا. جرّب بعد قليل.", Modifier.padding(24.dp))
            }
        } else PlayerBody(t, ep, eps, nav)
    }
}

@Composable
fun PlayerBody(t: Title, ep: Episode?, eps: List<Episode>, nav: Nav) {
    val ctx = LocalContext.current
    val wmCfg by Repo.appCfg.collectAsState()
    val activity = ctx as Activity
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val land = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val si = rememberScreenInfo()
    val tv = si.tv
    val rootFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    val links = ep?.links ?: t.links
    val key = ep?.id ?: t.id

    var quality by remember(key) {
        mutableStateOf(
            if (links.main.isNotBlank()) "main"
            else QUALITIES.firstOrNull { links.play.containsKey(it.key) }?.key ?: "main"
        )
    }
    var full by remember { mutableStateOf(false) }
    var errMsg by remember { mutableStateOf("") }
    var errCode by remember { mutableStateOf("") }
    var retry by remember { mutableIntStateOf(0) }
    var controls by remember { mutableStateOf(true) }
    var touch by remember { mutableIntStateOf(0) }
    var menuOpen by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf(false) }
    var autoNext by remember { mutableStateOf(Repo.autoNext) }
    val ui = remember { PlayerUi() }
    val autoRetries = remember { intArrayOf(0) }
    val prefetchedNext = remember { booleanArrayOf(false) }

    // إعلان المشغل (ظاهر، بعدّاد وزر تخطي) — يتحكم فيه المدير من الإعدادات
    val sessionStart = remember { System.currentTimeMillis() }
    val preDue = remember { Repo.playerAdDue(true, 0L) }
    var adShow by remember { mutableStateOf(preDue) }
    var adTotal by remember { mutableIntStateOf(Repo.playerAdSeconds()) }
    var adLeft by remember { mutableIntStateOf(Repo.playerAdSeconds()) }
    var adSkip by remember { mutableIntStateOf(Repo.playerAdSkipAfter()) }
    var webReady by remember { mutableStateOf(false) }
    val coverImg = (ep?.thumb?.takeIf { it.isNotBlank() } ?: t.poster)

    androidx.compose.runtime.LaunchedEffect(key) { Stats.play(t, ep) }

    val idx = eps.indexOfFirst { it.id == ep?.id }
    val prev = if (ep != null) eps.getOrNull(idx - 1) else null
    val next = if (ep != null) eps.getOrNull(idx + 1) else null
    val nextState = rememberUpdatedState(next)
    val autoState = rememberUpdatedState(autoNext)

    val rawUrl = if (quality == "main") firstLink(links) else links.play[quality].orEmpty()
    val url = remember(rawUrl) { Media.normalize(rawUrl) }
    var kind by remember(url) { mutableStateOf(if (url.isBlank()) Kind.UNKNOWN else Media.kindOf(url)) }
    val urlNow by rememberUpdatedState(url)

    val immersive = full || land || tv

    val exo = remember {
        val low = Perf.isLowEnd(ctx)
        val tracks = androidx.media3.exoplayer.trackselection.DefaultTrackSelector(ctx).also { sel ->
            // على الأجهزة الضعيفة ما نفكش 4K/1080 (ده سبب التقطيع والكراش)
            if (low) sel.parameters = sel.buildUponParameters().setMaxVideoSize(1280, 720).build()
        }
        ExoPlayer.Builder(ctx)
            .setTrackSelector(tracks)
            .setMediaSourceFactory(DefaultMediaSourceFactory(MediaStack.playFactory(ctx)))
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(
                        if (low) 8_000 else 15_000,
                        if (low) 25_000 else 60_000,
                        1_000, 3_000
                    )
                    .setTargetBufferBytes(if (low) 12 shl 20 else DefaultLoadControl.DEFAULT_TARGET_BUFFER_BYTES)
                    .setPrioritizeTimeOverSizeThresholds(true)
                    .build()
            )
            .setHandleAudioBecomingNoisy(true)
            .build()
            .also { it.setAudioAttributes(AudioAttributes.DEFAULT, true) }
    }

    // تسخين مسبق لبدء فوري
    LaunchedEffect(rawUrl) { if (rawUrl.isNotBlank()) Warmup.prefetch(ctx, rawUrl) }

    // رابط غامض: فحص سريع لتحديد النوع (بث / فيديو مباشر / صفحة ويب)
    LaunchedEffect(url) {
        if (url.isNotBlank() && kind == Kind.UNKNOWN) kind = Media.probe(url)
    }

    // تشغيل تلقائي فور جاهزية الرابط
    LaunchedEffect(url, kind, retry) {
        if (url.isBlank()) return@LaunchedEffect
        if (kind == Kind.WEB) {
            exo.stop()
            exo.clearMediaItems()
            return@LaunchedEffect
        }
        if (kind == Kind.UNKNOWN) return@LaunchedEffect
        errMsg = ""
        errCode = ""
        val pos = if (exo.mediaItemCount > 0) exo.currentPosition else Repo.getPos(key)
        exo.setMediaItem(mediaItemFor(url, kind), pos.coerceAtLeast(0L))
        exo.prepare()
        exo.playWhenReady = !adShow
    }

    LaunchedEffect(adShow) {
        if (!adShow) return@LaunchedEffect
        Repo.playerAdShown()
        exo.pause()
        while (adLeft > 0) {
            delay(1000)
            adLeft--
        }
        adShow = false
        exo.play()
    }

    // إعلان أثناء المشاهدة كل عدد دقائق يحدده المدير
    LaunchedEffect(exo) {
        while (true) {
            delay(5000)
            if (!adShow && (exo.isPlaying || kind == Kind.WEB) && Repo.playerAdDue(false, sessionStart)) {
                adTotal = Repo.playerAdSeconds()
                adLeft = adTotal
                adSkip = Repo.playerAdSkipAfter()
                adShow = true
            }
        }
    }

    LaunchedEffect(key) { if (ep != null) Repo.setLastEp(t.id, ep.id) }

    // حفظ موضع المشاهدة
    LaunchedEffect(exo) {
        while (true) {
            delay(5000)
            if (exo.isPlaying) { Repo.setPos(key, exo.currentPosition); DevLog.content(t.name, if (ep != null) "م${ep.season} ح${ep.number}" else "", exo.currentPosition) }
        }
    }

    // تحديث واجهة المشغل
    LaunchedEffect(exo) {
        while (true) {
            val d = exo.duration
            val p = exo.currentPosition
            ui.pos = p
            ui.dur = if (d > 0) d else 0L
            ui.buffered = exo.bufferedPosition
            val n = nextState.value
            if (n != null && !prefetchedNext[0] && d > 0 && p > d * 0.6) {
                prefetchedNext[0] = true
                val u = firstLink(n.links)
                if (u.isNotBlank()) Warmup.prefetch(ctx, u)
            }
            // أسرع لما الأدوات ظاهرة، وأهدى لما تكون مخفية (توفير CPU وبطارية)
            delay(if (controls) 250L else 800L)
        }
    }

    // إخفاء أدوات التحكم تلقائيًا
    LaunchedEffect(controls, ui.wantPlay, ui.firstFrame, touch, menuOpen) {
        if (controls && ui.wantPlay && ui.firstFrame && !menuOpen) {
            delay(3500)
            controls = false
        }
    }

    DisposableEffect(exo) {
        val l = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                ui.buffering = state == Player.STATE_BUFFERING
                if (state == Player.STATE_READY) {
                    errMsg = ""
                    errCode = ""
                    autoRetries[0] = 0
                }
                if (state == Player.STATE_ENDED) {
                    Repo.setPos(key, 0)
                    controls = true
                    val n = nextState.value
                    if (autoState.value && n != null) nav.replace(Screen.Play(t.id, n.id))
                }
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                ui.wantPlay = playWhenReady
            }

            override fun onRenderedFirstFrame() {
                ui.firstFrame = true
            }

            override fun onPlayerError(error: PlaybackException) {
                ui.buffering = false
                val code = error.errorCode
                if (code == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                    exo.seekToDefaultPosition()
                    exo.prepare()
                    return
                }
                val netErr = code == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                    code == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
                    code == PlaybackException.ERROR_CODE_IO_UNSPECIFIED
                if (netErr && autoRetries[0] < 2) {
                    autoRetries[0]++
                    scope.launch { delay(1200); retry++ }
                    return
                }
                val parseErr = code == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
                    code == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
                    code == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
                if (parseErr) {
                    // قد يكون الرابط صفحة ويب وليس ملف فيديو
                    scope.launch {
                        val k = Media.probe(urlNow)
                        if (k == Kind.WEB) kind = Kind.WEB
                        else {
                            errCode = error.errorCodeName.removePrefix("ERROR_CODE_")
                            errMsg = "تعذر تشغيل الفيديو. جرّب جودة أخرى أو أعد المحاولة."
                            controls = true
                        }
                    }
                    return
                }
                errCode = error.errorCodeName.removePrefix("ERROR_CODE_")
                errMsg = if (netErr) "تحقق من اتصال الإنترنت ثم أعد المحاولة."
                else "تعذر تشغيل الفيديو. جرّب جودة أخرى أو أعد المحاولة."
                controls = true
            }
        }
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_STOP) exo.pause() }
        exo.addListener(l)
        lifecycle.addObserver(obs)
        onDispose {
            if (exo.playbackState != Player.STATE_ENDED) Repo.setPos(key, exo.currentPosition)
            lifecycle.removeObserver(obs)
            exo.removeListener(l)
            exo.release()
        }
    }

    // ملء الشاشة: القفل الأفقي بزر الملء فقط، والتدوير اليدوي يجعل العرض غامرًا بدون قفل
    LaunchedEffect(full) {
        if (full) activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }
    LaunchedEffect(immersive) {
        val w = activity.window
        val c = WindowInsetsControllerCompat(w, w.decorView)
        if (immersive) {
            c.hide(WindowInsetsCompat.Type.systemBars())
            c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } else {
            c.show(WindowInsetsCompat.Type.systemBars())
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            val w = activity.window
            WindowInsetsControllerCompat(w, w.decorView).show(WindowInsetsCompat.Type.systemBars())
        }
    }

    fun exitFull() {
        full = false
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        scope.launch {
            delay(2500)
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    fun toggleFull() {
        if (tv) return
        if (immersive) exitFull() else full = true
    }
    BackHandler(enabled = immersive && !tv) { toggleFull() }

    // التلفزيون: الريموت يتحكم لما الأدوات مخفية، ولما تظهر ننقل الفوكس بين الأزرار عادي
    LaunchedEffect(tv) { if (tv) runCatching { rootFocus.requestFocus() } }
    LaunchedEffect(controls) { if (tv && !controls) runCatching { rootFocus.requestFocus() } }

    fun seekBy(ms: Long) {
        val d = exo.duration
        val target = (exo.currentPosition + ms).coerceAtLeast(0L)
        exo.seekTo(if (d > 0) target.coerceAtMost(d) else target)
    }

    val quals = remember(links) {
        buildList<Pair<String, String>> {
            if (links.main.isNotBlank()) add("main" to "الأساسي")
            QUALITIES.filter { links.play.containsKey(it.key) }.forEach { add(it.key to it.label) }
        }
    }

    Column(
        Modifier.fillMaxSize().background(Color.Black)
            .focusRequester(rootFocus).focusable()
            .onPreviewKeyEvent { ev ->
                if (!tv || ev.type != KeyEventType.KeyDown || controls || adShow || kind == Kind.WEB) false
                else when (ev.key) {
                    Key.DirectionLeft -> { seekBy(-10_000L); controls = true; touch++; true }
                    Key.DirectionRight -> { seekBy(10_000L); controls = true; touch++; true }
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.MediaPlayPause -> {
                        if (exo.isPlaying) exo.pause() else exo.play()
                        controls = true; touch++; true
                    }
                    Key.DirectionUp, Key.DirectionDown -> { controls = true; touch++; false }
                    else -> false
                }
            },
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (!immersive) {
            TopBar(t.name, nav.pop) {
                IconButton(onClick = { report = true }) {
                    Icon(FIcons.Alert, "إبلاغ", tint = C.Muted, modifier = Modifier.size(24.dp))
                }
            }
        }

        // المشغل نفسه دائمًا بترتيب من اليسار لليمين (شريط التقدم)
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Box(
                if (immersive) Modifier.fillMaxSize().background(Color.Black)
                else Modifier.widthIn(max = si.maxContent).fillMaxWidth().aspectRatio(16f / 9f).background(Color.Black)
            ) {
                if (kind == Kind.WEB && url.isNotBlank()) {
                    EmbedView(
                        url, Modifier.fillMaxSize(), paused = adShow,
                        onLoaded = { webReady = true }
                    ) { fs -> if (fs) full = true else exitFull() }
                    if (!webReady) PosterCover(coverImg, Modifier.fillMaxSize())
                    if (adShow) {
                        PlayerAdOverlay(
                            label = Repo.playerAdLabel(), left = adLeft, total = adTotal, skipAfter = adSkip,
                            url = Repo.playerAdUrl(),
                            onSkip = { adLeft = 0 }
                        )
                    }
                } else {
                    AndroidView(
                        factory = { c ->
                            PlayerView(c).apply {
                                this.player = exo
                                useController = false
                                keepScreenOn = true
                                setDefaultArtwork(null)
                                setShutterBackgroundColor(android.graphics.Color.BLACK)
                                setKeepContentOnPlayerReset(true)
                            }
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                    if (!ui.firstFrame) PosterCover(coverImg, Modifier.fillMaxSize())
                    // طبقة اللمس: نقرة = إظهار/إخفاء، نقرتان = تقديم/رجوع 10 ثوانٍ
                    Box(
                        Modifier.fillMaxSize().pointerInput(Unit) {
                            detectTapGestures(
                                onTap = { controls = !controls; touch++ },
                                onDoubleTap = { o ->
                                    if (o.x < size.width / 2f) seekBy(-10_000L) else seekBy(10_000L)
                                    controls = true
                                    touch++
                                }
                            )
                        }
                    )
                    if (ui.buffering && ui.wantPlay && errMsg.isEmpty()) {
                        CircularProgressIndicator(
                            Modifier.align(Alignment.Center).size(46.dp), color = C.Green, strokeWidth = 3.dp
                        )
                    }
                    if (wmCfg.isNotEmpty() && Ctl.watermark && !Ctl.qrOff && !t.qrOff) {
                        PlayerWatermark(t.id, Modifier.align(Alignment.BottomEnd), qn = t.qn)
                    }
                    PlayerControls(
                        visible = controls,
                        ui = ui,
                        title = t.name,
                        immersive = immersive,
                        qualities = quals,
                        quality = quality,
                        menuOpen = menuOpen,
                        onMenu = { menuOpen = it },
                        onQuality = { quality = it },
                        onPlayPause = {
                            touch++
                            if (errMsg.isNotEmpty()) retry++
                            else if (exo.playWhenReady && exo.playbackState != Player.STATE_ENDED) exo.pause()
                            else {
                                if (exo.playbackState == Player.STATE_ENDED) exo.seekTo(0L)
                                exo.play()
                            }
                        },
                        onBack10 = { touch++; seekBy(-10_000L) },
                        onFwd10 = { touch++; seekBy(10_000L) },
                        onSeek = { exo.seekTo(it) },
                        onTouch = { touch++ },
                        onFullscreen = { toggleFull() }
                    )
                    if (adShow) {
                        PlayerAdOverlay(
                            label = Repo.playerAdLabel(), left = adLeft, total = adTotal, skipAfter = adSkip,
                            url = Repo.playerAdUrl(),
                            onSkip = { adLeft = 0 }
                        )
                    }
                    if (immersive && errMsg.isNotEmpty()) {
                        ErrorBanner(
                            errMsg, errCode, { errMsg = ""; retry++ },
                            Modifier.align(Alignment.BottomCenter).padding(16.dp)
                        )
                    }
                }
            }
        }

        if (!immersive) {
            LazyColumn(
                Modifier.widthIn(max = si.maxContent).fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    Column {
                        Text(t.name, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        if (ep != null) Text(
                            "الموسم ${ep.season} • الحلقة ${ep.number}" + if (ep.name.isNotBlank()) " • ${ep.name}" else "",
                            color = C.Muted, fontSize = 13.sp
                        )
                    }
                }
                if (errMsg.isNotEmpty()) item {
                    ErrorBanner(errMsg, errCode, { errMsg = ""; retry++ })
                }
                // اختيار الجودة موجود داخل المشغل (قائمة الإعدادات) فمفيش أزرار تحته
                if (ep != null) item {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                            GhostButton(
                                "الحلقة السابقة", { prev?.let { nav.replace(Screen.Play(t.id, it.id)) } },
                                modifier = Modifier.weight(1f), enabled = prev != null
                            )
                            BrandButton(
                                "الحلقة التالية", { next?.let { nav.replace(Screen.Play(t.id, it.id)) } },
                                modifier = Modifier.weight(1f), enabled = next != null
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("الانتقال التلقائي للحلقة التالية", modifier = Modifier.weight(1f), fontSize = 14.sp)
                            Switch(checked = autoNext, onCheckedChange = { autoNext = it; Repo.autoNext = it })
                        }
                    }
                }
                val dls = QUALITIES.filter { links.dl.containsKey(it.key) }
                if (dls.isNotEmpty()) {
                    item { Text("خيارات التحميل", fontWeight = FontWeight.Bold, fontSize = 17.sp) }
                    items(dls, key = { it.key }) { q ->
                        DownloadItem(t, ep, q, links.dl[q.key].orEmpty())
                    }
                }
            }
        }
    }
    if (report) ReportDialog(t, ep) { report = false }
}

@Composable
private fun PlayerAdOverlay(
    label: String, left: Int, total: Int, skipAfter: Int,
    url: String, onSkip: () -> Unit, modifier: Modifier = Modifier
) {
    val elapsed = total - left
    val canSkip = elapsed >= skipAfter
    Box(modifier.fillMaxSize().background(Color.Black)) {
        // صفحة الإعلان تظهر داخل المشغل تلقائيًا، بدون ما المستخدم يضغط
        if (url.isNotBlank()) {
            EmbedView(url, Modifier.fillMaxSize(), paused = false, onFullscreen = { })
        }
        Text(
            "إعلان", color = C.Soft, fontSize = 11.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.align(Alignment.TopStart).padding(12.dp)
                .background(Color.Black, RoundedCornerShape(6.dp))
                .border(1.dp, C.Soft, RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 3.dp)
        )
        Row(Modifier.align(Alignment.BottomEnd).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("$left", color = C.Muted, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(10.dp))
            if (canSkip) BrandButton("تخطي", onSkip, h = 38.dp)
            else GhostButton("تخطي بعد ${skipAfter - elapsed}", {}, enabled = false, h = 38.dp)
        }
        Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp).background(Color(0x33FFFFFF))) {
            Box(
                Modifier.fillMaxWidth((elapsed.toFloat() / total.coerceAtLeast(1)).coerceIn(0f, 1f))
                    .height(3.dp).background(C.Soft)
            )
        }
    }
}

// ======================= صفحات الويب / التضمين (يوتيوب وغيره) =======================
@Composable
fun EmbedView(
    url: String, modifier: Modifier = Modifier, paused: Boolean = false,
    onLoaded: () -> Unit = {}, onFullscreen: (Boolean) -> Unit
) {
    val pausedNow by rememberUpdatedState(paused)
    val pauseJs = "(function(){document.querySelectorAll('video').forEach(function(v){if(!v.paused){v.dataset.fkPaused='1';v.pause();}});})();"
    val resumeJs = "(function(){document.querySelectorAll('video').forEach(function(v){if(v.dataset.fkPaused){delete v.dataset.fkPaused;v.play();}});})();"
    var custom by remember { mutableStateOf<View?>(null) }
    var cb by remember { mutableStateOf<WebChromeClient.CustomViewCallback?>(null) }
    val ref = remember { arrayOfNulls<WebView>(1) }
    val owner = LocalLifecycleOwner.current

    BackHandler(enabled = custom != null) { cb?.onCustomViewHidden() }

    // إعلان المشغل يوقف الفيديو داخل الصفحة، وبعده يكمل من نفس المكان
    LaunchedEffect(paused) {
        if (paused) ref[0]?.evaluateJavascript(pauseJs, null)
        else {
            ref[0]?.evaluateJavascript(resumeJs, null)
            ref[0]?.evaluateJavascript(AUTOPLAY_JS, null)
        }
    }
    DisposableEffect(owner) {
        val ob = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_PAUSE) ref[0]?.onPause()
            if (e == Lifecycle.Event.ON_RESUME) ref[0]?.onResume()
        }
        owner.lifecycle.addObserver(ob)
        onDispose {
            owner.lifecycle.removeObserver(ob)
            ref[0]?.let { w ->
                w.stopLoading()
                w.destroy()
            }
            ref[0] = null
        }
    }

    Box(modifier) {
        AndroidView(
            factory = { c ->
                WebView(c).apply {
                    ref[0] = this
                    setBackgroundColor(android.graphics.Color.BLACK)
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.mediaPlaybackRequiresUserGesture = false
                    settings.loadWithOverviewMode = true
                    settings.useWideViewPort = true
                    settings.userAgentString = Net.UA
                    webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView?, u: String?) {
                            if (pausedNow) view?.evaluateJavascript(pauseJs, null)
                            else view?.evaluateJavascript(AUTOPLAY_JS, null)
                            onLoaded()
                        }
                    }
                    webChromeClient = object : WebChromeClient() {
                        override fun onShowCustomView(view: View?, callback: WebChromeClient.CustomViewCallback?) {
                            if (view == null) return
                            custom = view
                            cb = callback
                            onFullscreen(true)
                        }

                        override fun onHideCustomView() {
                            custom = null
                            cb = null
                            onFullscreen(false)
                        }
                    }
                    if (url.contains("youtube.com")) loadUrl(url, mapOf("Referer" to "https://com.filmko.app"))
                    else loadUrl(url)
                }
            },
            modifier = Modifier.fillMaxSize()
        )
        val v = custom
        if (v != null) {
            AndroidView(
                factory = { c ->
                    FrameLayout(c).apply {
                        setBackgroundColor(android.graphics.Color.BLACK)
                        (v.parent as? ViewGroup)?.removeView(v)
                        addView(v, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                    }
                },
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

// ======================= التحميل داخل التطبيق =======================
private fun fmtBytes(b: Long): String =
    if (b >= 1024L * 1024L) String.format(java.util.Locale.US, "%.1f MB", b / 1048576.0)
    else String.format(java.util.Locale.US, "%d KB", b / 1024L)

@Composable
fun DownloadItem(t: Title, ep: Episode?, q: Quality, rawUrl: String) {
    val ctx = LocalContext.current
    val dlKey = "dl_" + (ep?.id ?: t.id) + "_" + q.key
    var id by remember(dlKey) { mutableLongStateOf(Repo.prefs.getLong(dlKey, -1L)) }
    var st by remember(dlKey) { mutableStateOf(DlUi(0, 0f, "")) }

    fun doStart() {
        if ((Ctl.dlOff || t.dlOff) && !Repo.isAdmin.value) { ctx.toast("التحميل متوقف مؤقتًا"); return }
        val url = Media.normalize(rawUrl)
        if (url.isBlank()) return
        if (Media.kindOf(url) == Kind.WEB) {
            ctx.openUrl(url)
            return
        }
        val title = if (ep != null) "${t.name} م${ep.season} ح${ep.number}" else t.name
        try {
            val nid = Downloads.enqueue(ctx, url, Downloads.fileName(title, q.label, url), title)
            Repo.prefs.edit().putLong(dlKey, nid).apply()
            id = nid
            st = DlUi(1, 0f, "")
            Stats.download(t, ep)
            ctx.toast("بدأ التحميل")
        } catch (e: Exception) {
            st = DlUi(3, 0f, "")
        }
    }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) doStart() else ctx.toast("يلزم إذن التخزين لحفظ الفيديو")
    }

    LaunchedEffect(id) {
        if (id < 0L) return@LaunchedEffect
        while (true) {
            val info = Downloads.query(ctx, id)
            if (info == null) {
                // أُلغي التحميل أو حُذف من النظام
                Repo.prefs.edit().remove(dlKey).apply()
                id = -1L
                st = DlUi(0, 0f, "")
                break
            }
            if (info.status == DownloadManager.STATUS_SUCCESSFUL) {
                st = DlUi(2, 1f, "")
                break
            }
            if (info.status == DownloadManager.STATUS_FAILED) {
                st = DlUi(3, 0f, "")
                break
            }
            val waiting = info.status == DownloadManager.STATUS_PENDING || info.status == DownloadManager.STATUS_PAUSED
            val p = if (info.total > 0L) (info.done.toFloat() / info.total).coerceIn(0f, 1f) else 0f
            val label = when {
                waiting && info.done == 0L -> "بانتظار الشبكة"
                info.total > 0L -> "${(p * 100).toInt()}%"
                else -> fmtBytes(info.done)
            }
            st = DlUi(1, p, label)
            delay(700)
        }
    }

    DownloadRow(
        q, st,
        onStart = {
            val needPerm = Build.VERSION.SDK_INT <= 28 &&
                ContextCompat.checkSelfPermission(ctx, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
            TapAds.gate { if (needPerm) permLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE) else doStart() }
        },
        onOpen = {
            try {
                val uri = Downloads.uriOf(ctx, id)
                if (uri == null) throw IllegalStateException("missing")
                ctx.startActivity(
                    Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/*")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (e: Exception) {
                // الملف حُذف من الهاتف: نسمح بالتحميل من جديد
                Repo.prefs.edit().remove(dlKey).apply()
                id = -1L
                st = DlUi(0, 0f, "")
                ctx.toast("الملف غير موجود، يمكنك تحميله من جديد")
            }
        }
    )
}

// صورة البوستر تظل ظاهرة لحد أول إطار فيديو (المشغل الأول) أو تحميل الصفحة (المشغل الثاني)
@Composable
fun PosterCover(poster: String, modifier: Modifier = Modifier) {
    Box(modifier.background(Color.Black)) {
        if (poster.isNotBlank()) {
            val cctx = LocalContext.current
            coil.compose.AsyncImage(
                model = coil.request.ImageRequest.Builder(cctx).data(poster).size(Perf.coverW(cctx), Perf.coverH(cctx)).crossfade(false).build(),
                contentDescription = null,
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
        Box(
            Modifier.fillMaxSize().background(
                androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color(0x66000000), Color(0xCC000000)))
            )
        )
        CircularProgressIndicator(
            Modifier.align(Alignment.Center).size(40.dp), color = C.Soft, strokeWidth = 3.dp
        )
    }
}

// يشغّل فيديو الصفحة تلقائيًا (ويضغط زر التشغيل الظاهر لو الصفحة محتاجاه)
private val AUTOPLAY_JS = """
(function(){
  var tries = 0;
  function go(){
    var v = document.querySelector('video');
    if (v && !v.paused) return;
    if (v) { var p = v.play(); if (p && p.catch) p.catch(function(){}); }
    var sels = ['.vjs-big-play-button', '.jw-display-icon-container', '.plyr__control--overlaid', '.play-button', '[aria-label="Play"]', '[aria-label="play"]'];
    for (var i = 0; i < sels.length; i++) { var b = document.querySelector(sels[i]); if (b) { b.click(); break; } }
    tries++;
    if (tries < 6) setTimeout(go, 1000);
  }
  go();
})();
""".trimIndent()
