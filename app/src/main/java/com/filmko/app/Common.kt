@file:OptIn(ExperimentalMaterial3Api::class)

package com.filmko.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object C {
    val BG = Color(0xFF101217)
    val Card = Color(0xFF181B22)
    val Card2 = Color(0xFF1F232B)
    val Border = Color(0xFF2A2F39)
    // تم التحويل للأبيض والأسود (لا أخضر في التطبيق)
    // أبيض مُهدّأ: رمادي فاتح مريح للعين بدل الأبيض الفاقع
    val Soft = Color(0xFFE6E6E6)
    val Green = Color(0xFFE8D5A8)
    val GreenLight = Color(0xFFF2E4C0)
    val GreenDeep = Color(0xFFB9A676)
    val GreenTint = Color(0xFF2A2518)
    val GreenGlow = Color(0x30E8D5A8)
    val Ink = Color(0xFF000000)
    // تدرّج لون الموقع: يُستخدم في كل مكان بدل الأخضر المسطح
    val BrandBrush = Brush.linearGradient(listOf(GreenLight, Green, GreenDeep))
    val Silver = Color(0xFFC4C7CD)
    val Muted = Color(0xFF9AA0AA)
    val Red = Color(0xFFFF6B6B)
}

@Composable
fun FilmkoTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = C.Green, onPrimary = Color.Black,
            background = C.BG, surface = C.Card, onSurface = C.Soft, onBackground = C.Soft,
            secondary = C.Silver, surfaceVariant = C.Card2, outline = C.Border,
            secondaryContainer = C.GreenTint, onSecondaryContainer = C.Green
        )
    ) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
            Surface(Modifier.fillMaxSize(), color = C.BG) { content() }
        }
    }
}

@Composable
fun Field(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier.fillMaxWidth(),
    lines: Int = 1,
    keyboard: KeyboardType = KeyboardType.Text,
    secret: Boolean = false,
    ltr: Boolean = false
) {
    // ltr: خانة رابط. بتتعرض من الشمال لليمين عشان الرابط يبان من أوله مش من آخره
    val body: @Composable () -> Unit = {
        OutlinedTextField(
            value = value,
            onValueChange = onChange,
            label = { Text(label) },
            modifier = modifier,
            singleLine = lines == 1,
            minLines = lines,
            maxLines = if (lines == 1) 1 else 10,
            keyboardOptions = KeyboardOptions(keyboardType = keyboard),
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
            shape = RoundedCornerShape(12.dp)
        )
    }
    if (ltr) androidx.compose.runtime.CompositionLocalProvider(
        androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr
    ) { body() } else body()
}

@Composable
fun Pill(text: String, bg: Color = Color(0xCC000000), fg: Color = C.Soft, modifier: Modifier = Modifier) {
    Text(
        text, color = fg, fontSize = 10.sp, fontWeight = FontWeight.Bold,
        modifier = modifier.background(bg, RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 2.dp)
    )
}

@Composable
fun NewPill(modifier: Modifier = Modifier) {
    Text(
        "NEW", color = C.Ink, fontSize = 10.sp, fontWeight = FontWeight.Black,
        modifier = modifier.background(C.BrandBrush, RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 2.dp)
    )
}

// بادج "لسه هتنزل": pill مدور بتدرج ذهبي خفيف وحدود رفيعه ونقطه صغيره قبله.
// بيتحط تحت اسم الحلقه، والضغط عليه (أو على الحلقه) ميفتحش اللاعب.
val SoonGoldA = Color(0xFFD9C08A)
val SoonGoldB = Color(0xFFC2A768)

@Composable
fun SoonPill(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(Brush.linearGradient(listOf(SoonGoldA.copy(alpha = 0.20f), SoonGoldB.copy(alpha = 0.14f))), RoundedCornerShape(50))
            .border(0.8.dp, SoonGoldA.copy(alpha = 0.38f), RoundedCornerShape(50))
            .padding(horizontal = 8.dp, vertical = 2.5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(Modifier.size(4.dp).clip(CircleShape).background(SoonGoldA))
        Text("لسه هتنزل", color = SoonGoldA, fontSize = 10.5.sp, fontWeight = FontWeight.Medium)
    }
}

// زر بلون الموقع (تدرّج) مع أيقونة اختيارية
@Composable
fun BrandButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    h: Dp = 44.dp,
    enabled: Boolean = true
) {
    val shape = RoundedCornerShape(h / 2.8f)
    Row(
        modifier.height(h).tvFocus(shape).clip(shape)
            .background(if (enabled) C.BrandBrush else Brush.linearGradient(listOf(C.Border, C.Border)))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        if (icon != null) {
            Icon(icon, null, tint = if (enabled) C.Ink else C.Muted, modifier = Modifier.size(h * 0.5f))
            Spacer(Modifier.width(8.dp))
        }
        Text(text, color = if (enabled) C.Ink else C.Muted, fontWeight = FontWeight.Bold, fontSize = 14.sp)
    }
}

// زر ثانوي بحدود
@Composable
fun GhostButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, h: Dp = 44.dp) {
    val shape = RoundedCornerShape(h / 2.8f)
    Row(
        modifier.height(h).tvFocus(shape).clip(shape).background(C.Card2).border(1.dp, C.Border, shape)
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        Text(text, color = if (enabled) C.Soft else C.Muted, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
    }
}

// شارة IMDb بلون الموقع
@Composable
fun ImdbBadge(r: Double) {
    Text(
        "IMDb " + String.format(Locale.US, "%.1f", r), color = C.Ink, fontWeight = FontWeight.Black, fontSize = 13.sp,
        modifier = Modifier.background(C.BrandBrush, RoundedCornerShape(50)).padding(horizontal = 12.dp, vertical = 4.dp)
    )
}

// شريط تقدّم بلون الموقع
@Composable
fun BrandBar(frac: Float, modifier: Modifier = Modifier) {
    Box(modifier.height(5.dp).clip(RoundedCornerShape(3.dp)).background(C.Border)) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(frac.coerceIn(0f, 1f)).background(C.BrandBrush))
    }
}

// شريحة خيار (ممثل / وسم)
@Composable
fun TagChip(text: String, onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Text(
        text, fontSize = 13.sp,
        modifier = Modifier.tvFocus(shape).clip(shape).background(C.Card2).border(1.dp, C.Border, shape)
            .clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp)
    )
}

@Composable
fun RatingCircle(r: Double, size: Dp = 36.dp) {
    Box(
        Modifier.size(size).background(Color(0xCC000000), CircleShape).border(2.dp, C.BrandBrush, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Text(
            String.format(Locale.US, "%.1f", r), color = C.Soft,
            fontSize = (size.value / 3.2f).sp, fontWeight = FontWeight.Bold
        )
    }
}

@Composable
fun TopBar(title: String, onBack: () -> Unit, actions: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع") }
        Text(title, fontWeight = FontWeight.Bold, fontSize = 18.sp, modifier = Modifier.weight(1f), maxLines = 1)
        actions()
    }
}

@Composable
fun Loading() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = C.Green) }
}

fun Context.openUrl(url: String) {
    try {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: Exception) {
        Toast.makeText(this, "تعذر فتح الرابط", Toast.LENGTH_SHORT).show()
    }
}

fun Context.toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

fun fmtDate(ms: Long): String = SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.US).format(Date(ms))

@Composable
fun ReportDialog(t: Title, ep: Episode?, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val reasons = listOf(
        "الفيديو لا يعمل", "الجودة سيئة أو الصوت غير متزامن",
        "المحتوى خاطئ أو مختلف عن الوصف", "مخالفة حقوق النشر", "أخرى"
    )
    var sel by remember { mutableIntStateOf(0) }
    var note by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("إبلاغ عن مشكلة") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                reasons.forEachIndexed { i, r ->
                    Row(Modifier.fillMaxWidth().clickable { sel = i }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = sel == i, onClick = { sel = i })
                        Text(r)
                    }
                }
                Field("تفاصيل إضافية (اختياري)", note, { note = it }, lines = 2)
                Text("رقم الدعم: ${Repo.supportId()} (بيتبعت مع البلاغ علشان نقدر نرد عليك)", color = C.Muted, fontSize = 12.sp)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                Repo.submitReport(t, ep, reasons[sel], note) { ok ->
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        ctx.toast(if (ok) "تم إرسال البلاغ، شكرًا لك" else "تعذر إرسال البلاغ، تأكد من الاتصال وحاول تاني")
                    }
                }
                onDismiss()
            }) { Text("إرسال") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("إلغاء") } }
    )
}
