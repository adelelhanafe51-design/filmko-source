package com.filmko.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.sp

/** يسجّل سبب أي توقف مفاجئ، ويعرضه في أول فتح بعده عشان نعرف المشكلة بالظبط (نسخ وإرسال). */
object CrashLog {
    private const val P = "crashlog"

    fun install(app: Context) {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val sw = java.io.StringWriter()
                e.printStackTrace(java.io.PrintWriter(sw))
                app.getSharedPreferences(P, Context.MODE_PRIVATE).edit()
                    .putString("last", "thread=${t.name}\n$sw".take(6000)).commit()
            } catch (_: Throwable) { }
            prev?.uncaughtException(t, e)
        }
    }

    fun last(ctx: Context): String = ctx.getSharedPreferences(P, Context.MODE_PRIVATE).getString("last", "").orEmpty()
    fun clear(ctx: Context) { ctx.getSharedPreferences(P, Context.MODE_PRIVATE).edit().remove("last").apply() }
}

@Composable
fun CrashDialog() {
    val ctx = LocalContext.current
    var txt by remember { mutableStateOf(CrashLog.last(ctx)) }
    if (txt.isBlank()) return
    AlertDialog(
        onDismissRequest = { CrashLog.clear(ctx); txt = "" },
        title = { Text("حصل توقف في المرة اللي فاتت") },
        text = { Text(txt.take(1200), fontSize = 11.sp) },
        confirmButton = {
            TextButton(onClick = {
                (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                    .setPrimaryClip(ClipData.newPlainText("crash", txt))
                ctx.toast("اتنسخ — ابعته للمطوّر")
            }) { Text("نسخ الخطأ") }
        },
        dismissButton = { TextButton(onClick = { CrashLog.clear(ctx); txt = "" }) { Text("إغلاق") } }
    )
}
