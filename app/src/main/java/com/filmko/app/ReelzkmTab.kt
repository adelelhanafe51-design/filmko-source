package com.filmko.app

import android.app.Activity
import android.content.ContextWrapper
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import app.reelzkm.panel.ReelzkmScreen

/**
 * تاب ريلزكم: نفس شاشة تطبيق ريلزكم زي ما هي (نفس الكود، نفس المتصفح، نفس مسار الموقع والنسخ)،
 * بتتحط جوه اللوحة كـ View حقيقي — مش زرار بيفتحها ومش إعادة بناء.
 */
@Composable
fun ReelzkmTab() {
    val ctx = LocalContext.current
    val act = remember(ctx) {
        generateSequence(ctx as android.content.Context?) { (it as? ContextWrapper)?.baseContext }
            .filterIsInstance<Activity>().firstOrNull()
    }
    if (act == null) {
        Text("الشاشة دي محتاجة تتفتح جوه التطبيق", modifier = Modifier.fillMaxSize())
        return
    }
    val screen = remember(act) { ReelzkmScreen(act) }
    DisposableEffect(act) { onDispose { screen.dispose() } }
    AndroidView(factory = { screen.build() }, modifier = Modifier.fillMaxSize())
}
