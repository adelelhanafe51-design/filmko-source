package com.filmko.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

// =====================================================================
//  تبويب "النظام": دمج "التواصل وربط" + "مركز التحكم" في مكان واحد
//   1) الحالة والفحص: فحص كل الوصلات + الإصلاح الشامل + النسخ السحابي  (ConnectHubScreen)
//   2) البدائل والإجراءات: بديل لكل خدمة + أزرار سريعة              (ControlCenterScreen)
//   3) السجل والروابط: كل عطل حصل + سببه + الحل + روابط جاهزة لتغيير/إنشاء أي مفتاح
// =====================================================================

private val SYS_SECTIONS = listOf("الحالة والفحص", "البدائل والإجراءات", "السجل والروابط")

@Composable
fun SystemScreen(onOpen: (String) -> Unit) {
    // قسم النظام بقى: الحالة والفحص + النسخ السحابي بالكلمة السرية بس.
    // الإجراءات والبدائل وسجل الأعطال اتشالوا من الواجهة (الكود نفسه لسه موجود).
    Column(Modifier.fillMaxSize()) {
        ConnectHubScreen(onOpen = onOpen)
    }
}

// السبب + الحل لكل نوع عطل (بالعربي)
private fun adviseFor(msg: String): Pair<String, String> {
    val m = msg.lowercase()
    return when {
        "outofmemory" in m ->
            Pair("الذاكرة خلصت (غالبًا صور أو فيديو تقيل على موبايل ضعيف).", "اقفل التطبيقات اللي في الخلفية وافتح التطبيق تاني. لو اتكرر ابعت السجل للمطوّر.")
        "permission_denied" in m || "missing or insufficient" in m ->
            Pair("قواعد Firestore رافضة الطلب.", "افتح رابط (قواعد Firestore) تحت وتأكد إن ملف firestore.rules منشور.")
        "api key" in m || "api_key" in m || "401" in m || "403" in m || "unauthorized" in m ->
            Pair("مفتاح خدمة غلط أو منتهي.", "اعمل مفتاح جديد من الرابط الجاهز تحت، وحطه في (توافق وتكامل). التطبيق هيستخدم البديل لحد ما تغيّره.")
        "429" in m || "quota" in m || "rate" in m ->
            Pair("الحصة المجانية للخدمة خلصت أو الطلبات كتير.", "مفيش حاجة تعملها: بيحوّل للبديل ويرجع لوحده. أو فعّل بديل تاني من (البدائل والإجراءات).")
        "unavailable" in m || "unknownhost" in m || "timeout" in m || "network" in m || "resolve" in m ->
            Pair("مفيش نت أو السيرفر مش بيرد.", "اتأكد من الإنترنت. التطبيق بيعيد المحاولة لوحده والإجراءات بتتنفذ أول ما النت يرجع.")
        "nullpointer" in m || "illegalstate" in m || "indexoutofbounds" in m || "classcast" in m || "nosuch" in m ->
            Pair("خطأ برمجي في التطبيق.", "اضغط (نسخ كل السجل) وابعته للمطوّر، وهيتصلح في التحديث الجاي.")
        else ->
            Pair("سبب غير معروف.", "اضغط (نسخ كل السجل) وابعته للمطوّر.")
    }
}

private fun copyText(ctx: Context, label: String, text: String) {
    try {
        (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
            .setPrimaryClip(ClipData.newPlainText(label, text))
        ctx.toast("اتنسخ")
    } catch (e: Throwable) {
        ctx.toast("تعذر النسخ")
    }
}

private fun openUrl(ctx: Context, url: String) {
    try {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: Throwable) {
        ctx.toast("تعذر فتح الرابط")
    }
}

private val QUICK_LINKS = listOf(
    Pair("TMDb: مفتاح جديد", "https://www.themoviedb.org/settings/api"),
    Pair("Gemini: مفتاح جديد", "https://aistudio.google.com/app/apikey"),
    Pair("OpenAI: مفتاح جديد", "https://platform.openai.com/api-keys"),
    Pair("Anthropic: مفتاح جديد", "https://console.anthropic.com/settings/keys"),
    Pair("GitHub: توكن جديد (VidLink / النسخ)", "https://github.com/settings/tokens/new?scopes=repo,workflow&description=filmko"),
    Pair("GitHub: مستودعاتي", "https://github.com?tab=repositories"),
    Pair("Firebase: لوحة المشروع", "https://console.firebase.google.com/project/filmko-8df79"),
    Pair("Firebase: قواعد Firestore", "https://console.firebase.google.com/project/filmko-8df79/firestore/rules"),
    Pair("Firebase: المستخدمون (Auth)", "https://console.firebase.google.com/project/filmko-8df79/authentication/users")
)

@Composable
fun FaultLogScreen() {
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    val logs = remember(tick) { Hub.logs() }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("سجل الأعطال", style = MaterialTheme.typography.headlineSmall)
            Text("كل عطل حصل (توقف التطبيق، خدمة وقعت، فشل نسخ...) بالوقت والسبب والحل. آخر 100 حدث.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { tick++ }) { Text("تحديث") }
                OutlinedButton(onClick = {
                    copyText(ctx, "filmko-log", logs.joinToString("\n") { "${Hub.fmt(it.first)}  ${it.second}" })
                }) { Text("نسخ كل السجل") }
            }

            if (logs.isEmpty()) Text("✓ مفيش أعطال متسجلة.")
            logs.forEach { (t, s) ->
                val bad = s.startsWith("crash") || s.contains("✗") || s.contains("فشل") || s.contains("fail", true) || s.contains("error", true)
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("${if (bad) "⚠" else "•"} ${Hub.fmt(t)}", style = MaterialTheme.typography.labelMedium)
                        Text(s)
                        if (bad) {
                            val a = adviseFor(s)
                            Text("السبب: ${a.first}")
                            Text("الحل: ${a.second}")
                        }
                    }
                }
            }

            Text("روابط جاهزة (لتغيير أو إنشاء أي مفتاح/خدمة)", style = MaterialTheme.typography.titleMedium)
            QUICK_LINKS.forEach { (label, url) ->
                OutlinedButton(onClick = { openUrl(ctx, url) }, modifier = Modifier.fillMaxWidth()) { Text(label) }
            }
        }
    }
}
