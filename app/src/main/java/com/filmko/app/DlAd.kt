package com.filmko.app

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow

/** إعلان التحميل: نافذة صغيرة بنفس شكل إعلان المشغّل ونفس طريقة الإغلاق (عدّاد + تخطي بعد ثواني)، وبعدها يبدأ التحميل. الإعدادات في config/dlAd. */
object DlAd {
    val cfg = MutableStateFlow<Map<String, Any?>>(emptyMap())
    class Req(val go: () -> Unit)
    val req = MutableStateFlow<Req?>(null)
    @Volatile private var watching = false

    fun watch() {
        if (watching) return
        watching = true
        Repo.db.collection("config").document("dlAd").addSnapshotListener { s, _ -> cfg.value = s?.data ?: emptyMap() }
    }
    private fun num(k: String, d: Int) = (cfg.value[k] as? Number)?.toInt() ?: d
    fun seconds() = num("seconds", 8).coerceIn(3, 60)
    fun skipAfter() = num("skipAfter", 4).coerceIn(0, seconds())
    fun label() = (cfg.value["label"] as? String).orEmpty().trim()
    fun url() = (cfg.value["url"] as? String).orEmpty().trim()

    private fun dayOk(): Boolean {
        val max = num("maxPerDay", 10)
        if (max <= 0) return true
        val d = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).format(java.util.Date())
        val p = Repo.prefs
        val n = if (p.getString("dlad_day", "") == d) p.getInt("dlad_n", 0) else 0
        if (n >= max) return false
        p.edit().putString("dlad_day", d).putInt("dlad_n", n + 1).apply()
        return true
    }

    fun gate(go: () -> Unit) {
        if (cfg.value["enabled"] != true || url().isBlank() || Ctl.adsOff || Repo.isAdmin.value || req.value != null || !dayOk()) { go(); return }
        DevLog.bump("adGate")
        req.value = Req(go)
    }
}

@Composable
fun DlAdHost() {
    val r by DlAd.req.collectAsState()
    val cur = r ?: return
    val total = remember(cur) { DlAd.seconds() }
    val skip = remember(cur) { DlAd.skipAfter() }
    var left by remember(cur) { mutableIntStateOf(total) }
    fun done() { if (DlAd.req.value === cur) { DlAd.req.value = null; cur.go() } }
    LaunchedEffect(cur) {
        while (left > 0) { delay(1000); left-- }
        done()
    }
    val h = (LocalConfiguration.current.screenHeightDp * 0.45f).dp
    androidx.compose.ui.window.Dialog(
        onDismissRequest = { },
        properties = androidx.compose.ui.window.DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false)
    ) {
        Box(Modifier.fillMaxWidth().height(h).clip(RoundedCornerShape(16.dp))) {
            PlayerAdOverlay(label = DlAd.label(), left = left, total = total, skipAfter = skip, url = DlAd.url(), onSkip = { done() })
        }
    }
}
