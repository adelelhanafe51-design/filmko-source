package com.filmko.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// عناصر واجهة المحادثة (خفيفة: مفيش حسابات تقيلة وقت الرسم)
object ChatUi {
    private val hmF = ThreadLocal.withInitial { SimpleDateFormat("HH:mm", Locale.US) }
    private val dayF = ThreadLocal.withInitial { SimpleDateFormat("yyyy/MM/dd", Locale.US) }
    fun hm(ms: Long): String = hmF.get()!!.format(Date(ms))
    fun day(ms: Long): String = dayF.get()!!.format(Date(ms))
    fun dayLabel(ms: Long): String {
        val d = day(ms); val now = System.currentTimeMillis()
        return when (d) { day(now) -> "النهارده"; day(now - 86_400_000L) -> "امبارح"; else -> d }
    }
}

@Composable
fun ChatHeader(title: String, sub: String, onBack: (() -> Unit)?, trailing: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().background(C.Card).padding(horizontal = 6.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع") }
        else Spacer(Modifier.width(10.dp))
        Box(Modifier.size(38.dp).clip(CircleShape).background(C.Green), contentAlignment = Alignment.Center) {
            Text("F", color = C.Ink, fontWeight = FontWeight.Bold, fontSize = 16.sp)
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Bold, fontSize = 16.sp, maxLines = 1)
            Text(sub, color = C.Muted, fontSize = 11.sp, maxLines = 1)
        }
        trailing()
    }
}

@Composable
fun DayChip(text: String) {
    Box(Modifier.fillMaxWidth().padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
        Text(text, color = C.Muted, fontSize = 11.sp, modifier = Modifier.background(C.Card, RoundedCornerShape(10.dp)).padding(horizontal = 10.dp, vertical = 3.dp))
    }
}

@Composable
fun ChatInputBar(text: String, onText: (String) -> Unit, canSend: Boolean, busy: Boolean, onSend: () -> Unit, onAttach: (() -> Unit)?) {
    Row(Modifier.fillMaxWidth().background(C.Card).padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (onAttach != null) IconButton(onClick = onAttach, modifier = Modifier.size(44.dp)) { Text("+", fontSize = 22.sp) }
        OutlinedTextField(
            value = text, onValueChange = onText, modifier = Modifier.weight(1f), maxLines = 4,
            placeholder = { Text("اكتب رسالتك", color = C.Muted, fontSize = 14.sp) },
            shape = RoundedCornerShape(24.dp),
            colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = C.Silver, unfocusedBorderColor = C.Border, cursorColor = C.Silver)
        )
        Box(Modifier.size(46.dp).clip(CircleShape).background(if (canSend && !busy) C.Green else C.Card2), contentAlignment = Alignment.Center) {
            IconButton(onClick = { if (canSend && !busy) onSend() }, modifier = Modifier.size(46.dp)) {
                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "إرسال", tint = if (canSend && !busy) C.Ink else C.Muted)
            }
        }
    }
}
