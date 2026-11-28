package com.filmko.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * مدخل الإدارة وقت الأعطال (صيانة / جهاز محظور / فشل تحميل).
 * - مخفي: 5 ضغطات خلال ثواني على أيقونة باهتة في الزاوية، نفس طريقة الرئيسية.
 * - مفيش باب خلفي: بيفتح نفس نافذة الرقم السري (Firebase Auth) وفيها القفل بعد 5 محاولات غلط.
 * - النافذة نفسها بتتعرض من App (مش من هنا) عشان تفضل شغالة لحد ما تخلص خطوة تغيير الرقم الافتراضي.
 */
@Composable
fun SecretAdminCorner(onOpen: () -> Unit, modifier: Modifier = Modifier) {
    var taps by remember { mutableIntStateOf(0) }
    var last by remember { mutableLongStateOf(0L) }
    LaunchedEffect(taps, last) {
        if (taps == 5 || taps == 6) {
            val n = taps
            delay(900)
            if (taps == n) { taps = 0; if (n == 5) onOpen() else Rescue.show.value = true }
        }
    }
    Box(
        modifier.statusBarsPadding().padding(8.dp).size(44.dp)
            .clickable(indication = null, interactionSource = remember { MutableInteractionSource() }) {
                val now = System.currentTimeMillis()
                if (now - last > 2000) taps = 0
                last = now
                taps++
            },
        contentAlignment = Alignment.Center
    ) {
        androidx.compose.material3.Icon(
            Icons.Default.Info, contentDescription = null,
            tint = Color(0x33FFFFFF), modifier = Modifier.size(16.dp)
        )
    }
}

/** شاشة عطل موحّدة: رسالة + (إعادة المحاولة اختياري) + مدخل الإدارة المخفي. */
@Composable
fun FailureScreen(message: String, onRetry: (() -> Unit)?, onAdminOpen: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            Modifier.padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(message, textAlign = TextAlign.Center)
            if (onRetry != null) Button(onClick = onRetry) { Text("إعادة المحاولة") }
        }
        SecretAdminCorner(onOpen = onAdminOpen, modifier = Modifier.align(Alignment.TopEnd))
    }
}
