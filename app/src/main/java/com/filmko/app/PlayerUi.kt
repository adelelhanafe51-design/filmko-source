package com.filmko.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

@Stable
class PlayerUi {
    var pos by mutableLongStateOf(0L)
    var dur by mutableLongStateOf(0L)
    var buffered by mutableLongStateOf(0L)
    var wantPlay by mutableStateOf(true)
    var buffering by mutableStateOf(true)
    var firstFrame by mutableStateOf(false)
}

class DlUi(val phase: Int, val progress: Float, val text: String) // phase: 0 جاهز، 1 جارٍ، 2 تم، 3 فشل

fun fmtTime(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, sec)
    else String.format(Locale.US, "%02d:%02d", m, sec)
}

private val Ink = Color(0xFF000000)

// ======================= شريط التقدم =======================
@Composable
fun SeekBar(
    pos: Long, dur: Long, buffered: Long,
    onTouch: () -> Unit, onSeek: (Long) -> Unit, modifier: Modifier = Modifier
) {
    var width by remember { mutableIntStateOf(1) }
    var drag by remember { mutableStateOf<Float?>(null) }
    val frac = drag ?: if (dur > 0) (pos.toFloat() / dur).coerceIn(0f, 1f) else 0f
    val bufFrac = if (dur > 0) (buffered.toFloat() / dur).coerceIn(0f, 1f) else 0f
    Box(
        modifier.height(32.dp).onSizeChanged { width = maxOf(it.width, 1) }
            .pointerInput(dur) {
                detectTapGestures(onTap = { o ->
                    if (dur > 0) {
                        onTouch()
                        onSeek(((o.x / width) * dur).toLong().coerceIn(0L, dur))
                    }
                })
            }
            .pointerInput(dur) {
                detectHorizontalDragGestures(
                    onDragStart = { o -> onTouch(); drag = (o.x / width).coerceIn(0f, 1f) },
                    onDragEnd = {
                        val f = drag
                        if (f != null && dur > 0) onSeek((f * dur).toLong())
                        drag = null
                    },
                    onDragCancel = { drag = null },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        onTouch()
                        drag = (change.position.x / width).coerceIn(0f, 1f)
                    }
                )
            },
        contentAlignment = Alignment.CenterStart
    ) {
        Canvas(Modifier.fillMaxWidth().height(32.dp)) {
            val cy = size.height / 2f
            val h = 4.dp.toPx()
            val r = CornerRadius(h / 2f, h / 2f)
            val top = Offset(0f, cy - h / 2f)
            drawRoundRect(Color(0x33FFFFFF), top, Size(size.width, h), r)
            drawRoundRect(Color(0x59FFFFFF), top, Size(size.width * bufFrac, h), r)
            if (frac > 0f) drawRoundRect(C.BrandBrush, top, Size(size.width * frac, h), r)
            val cx = size.width * frac
            drawCircle(C.GreenGlow, radius = 12.dp.toPx(), center = Offset(cx, cy))
            drawCircle(C.Green, radius = 6.dp.toPx(), center = Offset(cx, cy))
        }
    }
}

// ======================= أزرار التحكم =======================
@Composable
private fun CtlIcon(icon: ImageVector, desc: String, onClick: () -> Unit, size: Int = 40, tint: Color = C.Soft) {
    Box(
        Modifier.size(size.dp).clip(CircleShape).clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) { Icon(icon, desc, tint = tint, modifier = Modifier.size((size * 0.6f).dp)) }
}

@Composable
private fun SeekBtn(icon: ImageVector, desc: String, onClick: () -> Unit) {
    Box(
        Modifier.size(52.dp).clip(CircleShape).background(Color(0x40000000)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, desc, tint = C.Soft, modifier = Modifier.size(34.dp))
        Text("10", color = C.Soft, fontSize = 9.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 3.dp))
    }
}

@Composable
fun PlayerControls(
    visible: Boolean,
    ui: PlayerUi,
    title: String,
    immersive: Boolean,
    qualities: List<Pair<String, String>>,
    quality: String,
    menuOpen: Boolean,
    onMenu: (Boolean) -> Unit,
    onQuality: (String) -> Unit,
    onPlayPause: () -> Unit,
    onBack10: () -> Unit,
    onFwd10: () -> Unit,
    onSeek: (Long) -> Unit,
    onTouch: () -> Unit,
    onFullscreen: () -> Unit
) {
    AnimatedVisibility(visible = visible, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(listOf(Color(0xB3000000), Color(0x1A000000), Color(0xCC000000)))
            )
        ) {
            if (immersive && title.isNotBlank()) {
                Text(
                    title, color = C.Soft, fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1,
                    modifier = Modifier.align(Alignment.TopStart).padding(start = 20.dp, top = 14.dp, end = 20.dp)
                )
            }
            Row(
                Modifier.align(Alignment.Center),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(28.dp)
            ) {
                SeekBtn(FIcons.Back10, "رجوع 10 ثوانٍ", onBack10)
                if (ui.buffering && ui.wantPlay) {
                    Spacer(Modifier.size(64.dp))
                } else {
                    Box(
                        Modifier.size(64.dp).clip(CircleShape).background(C.BrandBrush).clickable(onClick = onPlayPause),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            if (ui.wantPlay) FIcons.Pause else FIcons.Play,
                            if (ui.wantPlay) "إيقاف" else "تشغيل", tint = Ink, modifier = Modifier.size(34.dp)
                        )
                    }
                }
                SeekBtn(FIcons.Fwd10, "تقديم 10 ثوانٍ", onFwd10)
            }
            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp)
            ) {
                SeekBar(ui.pos, ui.dur, ui.buffered, onTouch, onSeek, Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        fmtTime(ui.pos) + "  /  " + fmtTime(ui.dur),
                        color = Color(0xFFE8E8E8), fontSize = 12.sp, fontWeight = FontWeight.Medium
                    )
                    Spacer(Modifier.weight(1f))
                    if (qualities.size > 1) {
                        Box {
                            CtlIcon(FIcons.Settings, "الجودة", { onMenu(true) })
                            DropdownMenu(
                                expanded = menuOpen, onDismissRequest = { onMenu(false) },
                                modifier = Modifier.background(C.Card)
                            ) {
                                qualities.forEach { (k, label) ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                label,
                                                color = if (k == quality) C.Green else C.Soft,
                                                fontWeight = if (k == quality) FontWeight.Bold else FontWeight.Normal
                                            )
                                        },
                                        trailingIcon = {
                                            if (k == quality) Icon(FIcons.Check, null, tint = C.Green, modifier = Modifier.size(18.dp))
                                        },
                                        onClick = { onMenu(false); onQuality(k) }
                                    )
                                }
                            }
                        }
                    }
                    CtlIcon(if (immersive) FIcons.FullscreenExit else FIcons.Fullscreen, "ملء الشاشة", onFullscreen)
                }
            }
        }
    }
}

// ======================= رسالة الخطأ (بلون الموقع، تحذيرية) =======================
@Composable
fun ErrorBanner(msg: String, code: String, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(16.dp)
    Row(
        modifier.fillMaxWidth().clip(shape)
            .background(Brush.horizontalGradient(listOf(C.GreenTint, Color(0xFF141414))))
            .border(1.dp, C.GreenDeep.copy(alpha = 0.55f), shape).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(40.dp).background(C.GreenGlow, CircleShape), contentAlignment = Alignment.Center) {
            Icon(FIcons.Alert, null, tint = C.Green, modifier = Modifier.size(24.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(msg, color = C.Soft, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, lineHeight = 19.sp)
            if (code.isNotBlank()) Text(code, color = C.Muted, fontSize = 10.sp)
        }
        Spacer(Modifier.width(10.dp))
        Box(
            Modifier.size(40.dp).clip(CircleShape).background(C.BrandBrush).clickable(onClick = onRetry),
            contentAlignment = Alignment.Center
        ) { Icon(FIcons.Refresh, "إعادة المحاولة", tint = Ink, modifier = Modifier.size(22.dp)) }
    }
}

// ======================= شريحة الجودة =======================
@Composable
fun QChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        Modifier.tvFocus(shape).clip(shape)
            .then(
                if (selected) Modifier.background(C.BrandBrush)
                else Modifier.background(C.Card2).border(1.dp, C.Border, shape)
            )
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = if (selected) Ink else C.Soft, fontWeight = FontWeight.Bold, fontSize = 13.sp)
    }
}

// ======================= صف التحميل =======================
// زر أبيض/أسود بحافة نيون بلون الموقع (بدون تدرّج أخضر)
@Composable
private fun NeonButton(text: String, onClick: () -> Unit, icon: ImageVector? = null, h: Dp = 40.dp) {
    val shape = RoundedCornerShape(h / 2.8f)
    Row(
        Modifier.height(h).clip(shape).background(Color.Black)
            .border(1.dp, C.Green, shape).clickable(onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text, color = C.Soft, fontWeight = FontWeight.Bold, fontSize = 14.sp)
        if (icon != null) {
            Spacer(Modifier.width(6.dp))
            Icon(icon, null, tint = C.Soft, modifier = Modifier.size(18.dp))
        }
    }
}

// أيقونة الجهاز حسب الجودة
private fun deviceFor(label: String): ImageVector = when {
    label.contains("144") || label.contains("240") || label.contains("360") || label.contains("480") -> FIcons.PhoneDevice
    label.contains("720") -> FIcons.TabletDevice
    label.contains("1080") || label.contains("1440") -> FIcons.DesktopDevice
    else -> FIcons.TvDevice
}

@Composable
fun DownloadRow(q: Quality, st: DlUi, onStart: () -> Unit, onOpen: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(Color(0xFF0B0B0B)).border(1.dp, C.Border, shape).padding(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)).background(Color.Black)
                    .border(1.5.dp, C.Green, RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    if (st.phase == 2) FIcons.Check else deviceFor(q.label), null,
                    tint = C.Soft, modifier = Modifier.size(26.dp)
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(q.label, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Text(
                    when (st.phase) {
                        1 -> "جارٍ التحميل… " + st.text
                        2 -> "تم الحفظ في مجلد التنزيلات"
                        3 -> "فشل التحميل"
                        else -> q.device
                    },
                    color = if (st.phase == 3) C.Red else C.Muted, fontSize = 12.sp
                )
            }
            when (st.phase) {
                1 -> Text(st.text, color = C.Soft, fontWeight = FontWeight.Bold)
                2 -> NeonButton("فتح", onOpen)
                3 -> NeonButton("إعادة", onStart, icon = FIcons.Refresh)
                else -> NeonButton("تحميل", onStart, icon = FIcons.Download)
            }
        }
        if (st.phase == 1) {
            Spacer(Modifier.height(10.dp))
            if (st.progress > 0f) {
                LinearProgressIndicator(
                    progress = { st.progress }, color = C.Soft, trackColor = C.Border,
                    modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp))
                )
            } else {
                LinearProgressIndicator(
                    color = C.Soft, trackColor = C.Border,
                    modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp))
                )
            }
        }
    }
}
