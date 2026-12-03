package com.filmko.app

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier

sealed class Screen {
    data object Home : Screen()
    data class Details(val id: String) : Screen()
    data class Play(val id: String, val ep: String?) : Screen()
    data class Actor(val name: String, val id: Long = 0L) : Screen()
    data class Web(val url: String) : Screen()
    data object Admin : Screen()
    data class Editor(val id: String?) : Screen()
    data class EpMgr(val id: String) : Screen()
    data object Chat : Screen()
    data object Account : Screen()
    data object Downloads : Screen()
    data object Sections : Screen()
}

class Nav(val push: (Screen) -> Unit, val pop: () -> Unit, val replace: (Screen) -> Unit)

class MainActivity : ComponentActivity() {
    private val notifPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        val startId = intent?.getStringExtra("titleId")
        DeferredLink.fromIntent(intent)?.let { DeepLink.pending.value = it }
        setContent { FilmkoTheme { App(startId); CrashDialog() } }
        if (PrepMaster.on(applicationContext)) DeviceMode.autoStart(applicationContext) else PrepMaster.set(applicationContext, false)
        // بوابة النشر: تشغيل البحث فعليًا على الجهاز/المحاكي (adb am start --es huntSelfTest "اسم") وطباعة النتيجة في logcat بوسم HUNT_SELFTEST — بيثبت إن DeviceHunt بيشتغل على الـAPI ده من غير كراش
        intent?.getStringExtra("huntSelfTest")?.takeIf { it.isNotBlank() }?.let { q ->
            kotlinx.coroutines.GlobalScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                val log = mutableListOf<String>()
                try {
                    val r = DeviceHunt.hunt(listOf(q), "series", listOf("https://cimanow.cc" to "", "https://cimamix.net" to ""), log)
                    android.util.Log.i("HUNT_SELFTEST", "DONE links=${r.size} log=${log.joinToString(" | ").take(400)}")
                } catch (t: Throwable) {
                    android.util.Log.e("HUNT_SELFTEST", "CRASH ${t.javaClass.simpleName}: ${t.message}")
                }
            }
        }
        // قياس صامت لزمن البدء البارد (من غير أي عرض في الواجهة): أول إطار، ثم ظهور المحتوى
        val t0 = if (android.os.Build.VERSION.SDK_INT >= 24) android.os.Process.getStartElapsedRealtime() else android.os.SystemClock.elapsedRealtime()
        val sp = getSharedPreferences("filmko", MODE_PRIVATE)
        window.decorView.post {
            val first = android.os.SystemClock.elapsedRealtime() - t0
            kotlinx.coroutines.GlobalScope.launch {
                try {
                    withTimeoutOrNull(30_000L) { Repo.loaded.first { it } }
                    val full = android.os.SystemClock.elapsedRealtime() - t0
                    reportFullyDrawn()
                    sp.edit().putLong("cold_first_ms", first).putLong("cold_full_ms", full).apply()
                    DevLog.event("cold_start", "first=${first}ms full=${full}ms")
                } catch (_: Throwable) {}
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        DeferredLink.fromIntent(intent)?.let { DeepLink.pending.value = it }
    }

    override fun onStart() { super.onStart(); try { DevLog.sessionStart() } catch (_: Throwable) { } }
    override fun onStop() { super.onStop(); try { DevLog.sessionEnd() } catch (_: Throwable) { } }


    // الحافظة لا تُقرأ إلا والنافذة في المقدمة (أندرويد 10+)
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) DeferredLink.fromClipboardOnce(this)?.let { DeepLink.pending.value = it }
    }
}

@Composable
fun App(startId: String?) {
    val stack = remember {
        mutableStateListOf<Screen>(Screen.Home).apply {
            if (!startId.isNullOrBlank()) add(Screen.Details(startId))
        }
    }
    val banned by Repo.banned.collectAsState()
    val consent by Stats.consent.collectAsState()
    val nav = remember {
        Nav(
            push = { stack.add(it) },
            pop = { if (stack.size > 1) stack.removeAt(stack.lastIndex) },
            replace = { stack[stack.lastIndex] = it }
        )
    }
    BackHandler(enabled = stack.size > 1) { nav.pop() }
    val curScreen = stack.last()
    LaunchedEffect(curScreen) {
        DevLog.screen(when (curScreen) {
            is Screen.Home -> "الرئيسية"; is Screen.Details -> "تفاصيل عمل"; is Screen.Play -> "المشغّل"
            is Screen.Actor -> "ممثل"; is Screen.Web -> "صفحة ويب"; else -> "أخرى"
        })
    }

    // فتح منشور من QR (تثبيت ثم مشاهدة).
    // المهم: العملية بتتشغّل في scope مستقل عن مفتاح الـLaunchedEffect. قبل كده كان تصفير
    // pending (وهو المفتاح) بيلغي الكوروتين عند أول delay، فالمنشور ما كانش بيفتح على فتح بارد.
    val pend by DeepLink.pending.collectAsState()
    val linkCtx = androidx.compose.ui.platform.LocalContext.current
    val linkScope = androidx.compose.runtime.rememberCoroutineScope()
    LaunchedEffect(pend) {
        val id = pend ?: return@LaunchedEffect
        DeepLink.pending.value = null
        if (Ctl.qrOff) return@LaunchedEffect
        linkScope.launch {
            // لينك مرقّم: https://<host>/3 أو /3.jpg — الرقم هو qn، وبنحوّله لمعرّف العمل
            val tid = if (id.startsWith("qn:")) {
                val n = id.removePrefix("qn:").toLongOrNull() ?: -1L
                val got = Repo.byQn(n)
                if (got == null) { linkCtx.toast("مفيش فيلم بالرقم $n"); return@launch }
                got
            } else id
            Repo.ensureTitle(tid)
            // نستنى المنشور يظهر (لحد 8 ثواني): قائمة العناوين بتتحمّل بعد فتح التطبيق بشوية
            var found = Repo.titles.value.any { it.id == tid }
            var waited = 0
            while (!found && waited < 16) { delay(500); waited++; found = Repo.titles.value.any { it.id == tid } }
            // ما نرجعش بالسكوت: لو المنشور مش موجود نقول للمستخدم
            if (!found) { linkCtx.toast("المنشور مش موجود أو اتحذف"); return@launch }
            // كل اللينكات (رقم أو توكن) بتوصل لشاشة العمل وفيها زرار التشغيل — مفيش تشغيل تلقائي
            val top = stack.lastOrNull()
            if (!(top is Screen.Details && top.id == tid)) stack.add(Screen.Details(tid))
        }
    }
    val cfgNow by Repo.appCfg.collectAsState()
    val adminNow by Repo.isAdmin.collectAsState()
    val loadErr by Repo.loadError.collectAsState()
    val loadedNow by Repo.loaded.collectAsState()
    // فشل التحميل: خطأ صريح من Firestore، أو مفيش ولا بيان بعد 20 ثانية
    var slow by remember { mutableStateOf(false) }
    var attempt by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    var adminDlg by remember { mutableStateOf(false) }
    LaunchedEffect(loadedNow, attempt) {
        slow = false
        if (!loadedNow) { delay(20_000); if (!Repo.loaded.value) slow = true }
    }
    val loadFailed = !loadedNow && (loadErr || slow)

    // تحديث صفحات الدومينات تلقائيًا أول ما الإدارة تدخل (من غير ما تفتح لوحة الدومينات)
    LaunchedEffect(adminNow, cfgNow) {
        if (!adminNow || cfgNow.isEmpty()) return@LaunchedEffect
        try { Domains.refreshAll(Integ.get(Integ.VIDLINK).key) } catch (e: Exception) { }
    }

    // انتهاء جلسة الإدارة بعد 30 دقيقة بلا نشاط
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000)
            if (Repo.isAdmin.value && System.currentTimeMillis() - Repo.lastActivity > 30 * 60_000L) {
                Repo.adminLogout()
                while (stack.size > 1) stack.removeAt(stack.lastIndex)
            }
        }
    }

    // الإدارة تدخل من أي شاشة عطل. بعد النجاح نخلي الجلسة تعدّي الحظر والصيانة وتفتح لوحة الإدارة.
    // النافذة بتفضل ظاهرة (adminDlg) لحد ما تخلص، حتى بعد نجاح الدخول، عشان خطوة تغيير الرقم الافتراضي ما تتقطعش.
    val atFailure = !adminNow || adminDlg
    val openAdmin = { adminDlg = true }
    if (atFailure && !banned && cfgNow.isNotEmpty() && Ctl.maintenance) {
        FailureScreen(Ctl.maintenanceMsg(), onRetry = null, onAdminOpen = openAdmin)
    } else if (atFailure && banned) {
        FailureScreen("تم حظر هذا الجهاز من استخدام التطبيق", onRetry = null, onAdminOpen = openAdmin)
    } else if (atFailure && loadFailed) {
        FailureScreen("تعذر تحميل المحتوى. تأكد من الاتصال بالإنترنت وحاول مرة أخرى.",
            onRetry = { Repo.loadError.value = false; attempt++; Repo.startTitles() }, onAdminOpen = openAdmin)
    } else {
        val s = stack.last()
        val holder = rememberSaveableStateHolder()
        val railOn = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp >= 720 && (s is Screen.Home || s is Screen.Account || s is Screen.Downloads || s is Screen.Sections)
        androidx.compose.foundation.layout.Row(Modifier.fillMaxSize()) {
        androidx.compose.foundation.layout.Column(Modifier.weight(1f).fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth().pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    awaitPointerEvent(PointerEventPass.Initial)
                    Repo.lastActivity = System.currentTimeMillis()
                }
            }
        }) {
        holder.SaveableStateProvider(key = "${stack.size}:$s") {
            when (s) {
                is Screen.Home -> HomeScreen(nav)
                is Screen.Details -> DetailsScreen(s.id, nav)
                is Screen.Play -> PlayScreen(s.id, s.ep, nav)
                is Screen.Actor -> ActorScreen(s.name, s.id, nav)
                is Screen.Web -> WebScreen(s.url, nav)
                is Screen.Admin -> AdminScreen(nav)
                is Screen.Editor -> EditorScreen(s.id, nav)
                is Screen.EpMgr -> EpisodesScreen(s.id, nav)
                is Screen.Chat -> ChatScreen(nav)
                is Screen.Account -> AccountScreen(nav)
                is Screen.Downloads -> DownloadsScreen(nav)
                is Screen.Sections -> SectionsScreen(nav)
            }
        }
        ChatOverlay(nav, s, Modifier.align(Alignment.TopCenter))
        }
        SupportHost()
        UpdateHost(stack.last() is Screen.Home)
        }
        }
    }
    if (adminDlg) AdminLoginDialog(
        onDismiss = { adminDlg = false },
        onDone = { adminDlg = false; if (stack.last() != Screen.Admin) stack.add(Screen.Admin) }
    )
}
