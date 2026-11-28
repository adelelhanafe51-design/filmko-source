package com.filmko.app

import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import androidx.compose.foundation.border
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Shape
import androidx.compose.foundation.shape.RoundedCornerShape

// معلومات الجهاز: موبايل / تابلت / تلفزيون
object Dev {
    fun isTv(ctx: Context): Boolean {
        val um = ctx.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
        return um?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
            ctx.packageManager.hasSystemFeature("android.software.leanback")
    }
}

class ScreenInfo(val tv: Boolean, val widthDp: Int) {
    val wide: Boolean get() = tv || widthDp >= 600
    // أصغر عرض لكارت العمل في الشبكة
    val cell: Dp get() = when {
        tv -> 190.dp
        widthDp >= 840 -> 180.dp
        widthDp >= 600 -> 165.dp
        else -> 150.dp
    }
    // هامش الشاشة (التلفزيون أكبر عشان الـ overscan)
    val pad: Dp get() = when {
        tv -> 48.dp
        widthDp >= 600 -> 20.dp
        else -> 12.dp
    }
    // أقصى عرض للمحتوى المقروء (تفاصيل/مشغّل) على الشاشات العريضة
    val maxContent: Dp get() = when {
        tv -> 1100.dp
        widthDp >= 840 -> 900.dp
        else -> Dp.Unspecified
    }
}

@Composable
fun rememberScreenInfo(): ScreenInfo {
    val ctx = LocalContext.current
    val w = LocalConfiguration.current.screenWidthDp
    val tv = remember { Dev.isTv(ctx) }
    return ScreenInfo(tv, w)
}

// حافة تظهر على العنصر المُركَّز عليه بالريموت/الكيبورد. تتحط قبل .clickable
fun Modifier.tvFocus(shape: Shape = RoundedCornerShape(12.dp)): Modifier = composed {
    var f by remember { mutableStateOf(false) }
    this.onFocusChanged { f = it.hasFocus || it.isFocused }
        .then(if (f) Modifier.border(3.dp, C.Green, shape) else Modifier)
}
