package com.filmko.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

// أيقونات احترافية مرسومة داخل التطبيق (بدون أي مكتبات إضافية)
object FIcons {
    private fun base(name: String) = ImageVector.Builder(
        name = name, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f
    )

    // مثلث تشغيل بزوايا مستديرة
    val Play: ImageVector by lazy {
        base("play").apply {
            path(
                fill = SolidColor(Color.Black), stroke = SolidColor(Color.Black), strokeLineWidth = 2.2f,
                strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(8f, 5.6f); lineTo(18.6f, 12f); lineTo(8f, 18.4f); close()
            }
        }.build()
    }

    val Pause: ImageVector by lazy {
        base("pause").apply {
            path(
                fill = SolidColor(Color.Black), stroke = SolidColor(Color.Black), strokeLineWidth = 1.6f,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(6.8f, 5f); lineTo(10f, 5f); lineTo(10f, 19f); lineTo(6.8f, 19f); close()
                moveTo(14f, 5f); lineTo(17.2f, 5f); lineTo(17.2f, 19f); lineTo(14f, 19f); close()
            }
        }.build()
    }

    val Download: ImageVector by lazy {
        base("download").apply {
            path(
                stroke = SolidColor(Color.Black), strokeLineWidth = 2.2f,
                strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(12f, 4f); lineTo(12f, 15f)
                moveTo(7.5f, 10.8f); lineTo(12f, 15.3f); lineTo(16.5f, 10.8f)
                moveTo(5f, 19.5f); lineTo(19f, 19.5f)
            }
        }.build()
    }

    val Check: ImageVector by lazy {
        base("check").apply {
            path(
                stroke = SolidColor(Color.Black), strokeLineWidth = 2.6f,
                strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(5f, 12.5f); lineTo(10f, 17.5f); lineTo(19f, 7f)
            }
        }.build()
    }

    // دائرة تحذير
    val Alert: ImageVector by lazy {
        base("alert").apply {
            path(
                stroke = SolidColor(Color.Black), strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(12f, 3f)
                curveTo(16.97f, 3f, 21f, 7.03f, 21f, 12f)
                curveTo(21f, 16.97f, 16.97f, 21f, 12f, 21f)
                curveTo(7.03f, 21f, 3f, 16.97f, 3f, 12f)
                curveTo(3f, 7.03f, 7.03f, 3f, 12f, 3f)
                close()
                moveTo(12f, 7.6f); lineTo(12f, 12.6f)
                moveTo(12f, 16.2f); lineTo(12.01f, 16.2f)
            }
        }.build()
    }

    val Refresh: ImageVector by lazy {
        base("refresh").apply {
            path(
                stroke = SolidColor(Color.Black), strokeLineWidth = 2.2f,
                strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(19.5f, 12f)
                curveTo(19.5f, 16.14f, 16.14f, 19.5f, 12f, 19.5f)
                curveTo(7.86f, 19.5f, 4.5f, 16.14f, 4.5f, 12f)
                curveTo(4.5f, 7.86f, 7.86f, 4.5f, 12f, 4.5f)
                curveTo(14.3f, 4.5f, 16.3f, 5.5f, 17.7f, 7.1f)
                moveTo(18f, 3.5f); lineTo(18f, 7.5f); lineTo(14f, 7.5f)
            }
        }.build()
    }

    // رجوع/تقديم (سهم دائري؛ الرقم 10 يُرسم كنص فوقه)
    private fun seek(name: String, forward: Boolean): ImageVector = base(name).apply {
        fun x(v: Float) = if (forward) v else 24f - v
        path(
            stroke = SolidColor(Color.Black), strokeLineWidth = 2.1f,
            strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(x(19.5f), 13f)
            curveTo(x(19.5f), 17.14f, x(16.14f), 20.5f, x(12f), 20.5f)
            curveTo(x(7.86f), 20.5f, x(4.5f), 17.14f, x(4.5f), 13f)
            curveTo(x(4.5f), 8.86f, x(7.86f), 5.5f, x(12f), 5.5f)
            lineTo(x(17f), 5.5f)
            moveTo(x(14.4f), 2.6f); lineTo(x(17.4f), 5.5f); lineTo(x(14.4f), 8.4f)
        }
    }.build()

    val Back10: ImageVector by lazy { seek("back10", false) }
    val Fwd10: ImageVector by lazy { seek("fwd10", true) }

    val Settings: ImageVector by lazy {
        base("settings").apply {
            path(
                stroke = SolidColor(Color.Black), strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(4f, 7f); lineTo(20f, 7f)
                moveTo(4f, 12f); lineTo(20f, 12f)
                moveTo(4f, 17f); lineTo(20f, 17f)
            }
            path(fill = SolidColor(Color.Black), pathFillType = PathFillType.NonZero) {
                moveTo(9f, 4.8f); curveTo(10.2f, 4.8f, 11.2f, 5.8f, 11.2f, 7f)
                curveTo(11.2f, 8.2f, 10.2f, 9.2f, 9f, 9.2f)
                curveTo(7.8f, 9.2f, 6.8f, 8.2f, 6.8f, 7f)
                curveTo(6.8f, 5.8f, 7.8f, 4.8f, 9f, 4.8f); close()
                moveTo(15f, 9.8f); curveTo(16.2f, 9.8f, 17.2f, 10.8f, 17.2f, 12f)
                curveTo(17.2f, 13.2f, 16.2f, 14.2f, 15f, 14.2f)
                curveTo(13.8f, 14.2f, 12.8f, 13.2f, 12.8f, 12f)
                curveTo(12.8f, 10.8f, 13.8f, 9.8f, 15f, 9.8f); close()
                moveTo(9f, 14.8f); curveTo(10.2f, 14.8f, 11.2f, 15.8f, 11.2f, 17f)
                curveTo(11.2f, 18.2f, 10.2f, 19.2f, 9f, 19.2f)
                curveTo(7.8f, 19.2f, 6.8f, 18.2f, 6.8f, 17f)
                curveTo(6.8f, 15.8f, 7.8f, 14.8f, 9f, 14.8f); close()
            }
        }.build()
    }

    // طائرة ورقية (تيليجرام) بخطوط ناعمة
    val Telegram: ImageVector by lazy {
        base("telegram").apply {
            path(
                stroke = SolidColor(Color.Black), strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(21f, 4f); lineTo(3f, 11f); lineTo(9.5f, 13.5f); lineTo(12.5f, 20f); close()
                moveTo(9.5f, 13.5f); lineTo(21f, 4f)
            }
        }.build()
    }

    val Fullscreen: ImageVector by lazy {
        base("fullscreen").apply {
            path(
                stroke = SolidColor(Color.Black), strokeLineWidth = 2.2f,
                strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(4f, 9f); lineTo(4f, 4f); lineTo(9f, 4f)
                moveTo(15f, 4f); lineTo(20f, 4f); lineTo(20f, 9f)
                moveTo(20f, 15f); lineTo(20f, 20f); lineTo(15f, 20f)
                moveTo(9f, 20f); lineTo(4f, 20f); lineTo(4f, 15f)
            }
        }.build()
    }

    val FullscreenExit: ImageVector by lazy {
        base("fullscreen_exit").apply {
            path(
                stroke = SolidColor(Color.Black), strokeLineWidth = 2.2f,
                strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(9f, 4f); lineTo(9f, 9f); lineTo(4f, 9f)
                moveTo(20f, 9f); lineTo(15f, 9f); lineTo(15f, 4f)
                moveTo(15f, 20f); lineTo(15f, 15f); lineTo(20f, 15f)
                moveTo(4f, 15f); lineTo(9f, 15f); lineTo(9f, 20f)
            }
        }.build()
    }

    // أيقونات أجهزة بخطوط نيون (تتلون بلون الـtint)
    private fun deviceIcon(name: String, draw: androidx.compose.ui.graphics.vector.PathBuilder.() -> Unit): ImageVector =
        base(name).apply {
            path(
                stroke = SolidColor(Color.Black), strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round
            ) { draw() }
        }.build()

    val PhoneDevice: ImageVector by lazy {
        deviceIcon("phone_device") {
            moveTo(9.5f, 2.5f); lineTo(14.5f, 2.5f); curveTo(15.6f, 2.5f, 16.5f, 3.4f, 16.5f, 4.5f)
            lineTo(16.5f, 19.5f); curveTo(16.5f, 20.6f, 15.6f, 21.5f, 14.5f, 21.5f); lineTo(9.5f, 21.5f)
            curveTo(8.4f, 21.5f, 7.5f, 20.6f, 7.5f, 19.5f); lineTo(7.5f, 4.5f); curveTo(7.5f, 3.4f, 8.4f, 2.5f, 9.5f, 2.5f)
            close()
            moveTo(10.5f, 18.5f); lineTo(13.5f, 18.5f)
        }
    }

    val TabletDevice: ImageVector by lazy {
        deviceIcon("tablet_device") {
            moveTo(7f, 3f); lineTo(17f, 3f); curveTo(18.1f, 3f, 19f, 3.9f, 19f, 5f); lineTo(19f, 19f)
            curveTo(19f, 20.1f, 18.1f, 21f, 17f, 21f); lineTo(7f, 21f); curveTo(5.9f, 21f, 5f, 20.1f, 5f, 19f)
            lineTo(5f, 5f); curveTo(5f, 3.9f, 5.9f, 3f, 7f, 3f)
            close()
            moveTo(10.5f, 18f); lineTo(13.5f, 18f)
        }
    }

    val DesktopDevice: ImageVector by lazy {
        deviceIcon("desktop_device") {
            moveTo(5f, 4f); lineTo(19f, 4f); curveTo(20.1f, 4f, 21f, 4.9f, 21f, 6f); lineTo(21f, 15f)
            curveTo(21f, 16.1f, 20.1f, 17f, 19f, 17f); lineTo(5f, 17f); curveTo(3.9f, 17f, 3f, 16.1f, 3f, 15f)
            lineTo(3f, 6f); curveTo(3f, 4.9f, 3.9f, 4f, 5f, 4f)
            close()
            moveTo(8f, 20.5f); lineTo(16f, 20.5f); moveTo(12f, 17f); lineTo(12f, 20.5f)
        }
    }

    val TvDevice: ImageVector by lazy {
        deviceIcon("tv_device") {
            moveTo(3f, 5f); lineTo(21f, 5f); curveTo(21.6f, 5f, 22f, 5.4f, 22f, 6f); lineTo(22f, 16f)
            curveTo(22f, 16.6f, 21.6f, 17f, 21f, 17f); lineTo(3f, 17f); curveTo(2.4f, 17f, 2f, 16.6f, 2f, 16f)
            lineTo(2f, 6f); curveTo(2f, 5.4f, 2.4f, 5f, 3f, 5f)
            close()
            moveTo(8f, 21f); lineTo(16f, 21f)
        }
    }
}
