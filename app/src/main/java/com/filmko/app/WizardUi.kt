@file:OptIn(ExperimentalMaterial3Api::class)

package com.filmko.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// =====================================================================
//  معالج إنشاء مشروع Firebase التاني، جوه التطبيق
//  كل خطوة: شرح + زر يفتح الصفحة الصح + زر ينسخ الكود/القيمة الجاهزة + مربع تأشير
// =====================================================================

private const val FB = "https://console.firebase.google.com"

private fun projUrl(pid: String, path: String): String =
    if (pid.isBlank()) FB else "$FB/project/$pid$path"

private fun rulesText(email: String): String {
    val mail = email.ifBlank { "backup@gmail.com" }
    return """
rules_version = '2';
service cloud.firestore {
  match /databases/{database}/documents {
    match /{document=**} {
      allow read, write: if request.auth != null
        && request.auth.token.email == '$mail';
    }
  }
}
""".trimIndent()
}

private class WizStep(
    val title: String,
    val text: String,
    val url: ((String) -> String)?,
    val copyLabel: String?,
    val copyValue: ((String, String) -> String)?
)

private fun wizSteps(): List<WizStep> = listOf(
    WizStep(
        "1) أنشئ المشروع",
        "اكتب اسم زي filmko-backup. ممكن تقفل Google Analytics، واضغط Create project.",
        { FB }, null, null
    ),
    WizStep(
        "2) فعّل تسجيل الدخول بالإيميل",
        "من Build ← Authentication اضغط Get started، وفعّل Email/Password واضغط Save.",
        { pid -> projUrl(pid, "/authentication/providers") }, null, null
    ),
    WizStep(
        "3) أضف حساب المدير",
        "في Authentication ← Users اضغط Add user. اكتب إيميل تملكه وكلمة سر قوية، واحفظهم عندك.",
        { pid -> projUrl(pid, "/authentication/users") }, null, null
    ),
    WizStep(
        "4) أنشئ قاعدة Firestore",
        "من Build ← Firestore Database اضغط Create database، اختار Production mode، واختار أقرب منطقة ليك.",
        { pid -> projUrl(pid, "/firestore") }, null, null
    ),
    WizStep(
        "5) القواعد (Rules)",
        "اضغط نسخ الكود، وروح تبويب Rules، امسح الموجود والصق، واضغط Publish.",
        { pid -> projUrl(pid, "/firestore/rules") },
        "نسخ كود القواعد",
        { _, email -> rulesText(email) }
    ),
    WizStep(
        "6) رقم المشروع",
        "من ⚙ Project settings انسخ Project ID، واكتبه فوق في الحقل.",
        { pid -> projUrl(pid, "/settings/general") },
        "نسخ Project ID",
        { pid, _ -> pid }
    ),
    WizStep(
        "7) تطبيق Android",
        "تحت Your apps اضغط Add app ← Android. اكتب Package name = com.filmko.app. بعد التسجيل انسخ App ID (بيبدأ بـ 1:).",
        { pid -> projUrl(pid, "/settings/general") },
        "نسخ اسم الحزمة",
        { _, _ -> "com.filmko.app" }
    ),
    WizStep(
        "8) مفتاح الـ API",
        "اضغط Download google-services.json، افتحه بمحرر نصوص، وانسخ القيمة اللي جنب \"current_key\".",
        null, null, null
    )
)

private fun Context.copyForWizard(label: String, text: String) {
    try {
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
            .setPrimaryClip(ClipData.newPlainText(label, text))
        toast("اتنسخ")
    } catch (e: Throwable) {
        toast("تعذر النسخ")
    }
}

@Composable
fun FirebaseWizard() {
    val ctx = LocalContext.current
    var pid by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    val done = remember { mutableStateMapOf<Int, Boolean>() }
    val steps = remember { wizSteps() }

    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(C.Card2).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("الخطوات داخل التطبيق", fontWeight = FontWeight.Bold, fontSize = 14.sp)
        Text(
            "اكتب Project ID والإيميل مرة واحدة هنا، وكل زرار هيفتح الصفحة الصح أو ينسخ الكود جاهز.",
            color = C.Muted, fontSize = 11.sp
        )
        Field("Project ID", pid, { pid = it.trim() })
        Field("إيميل حساب المدير (من الخطوة 3)", email, { email = it.trim() }, keyboard = KeyboardType.Email)

        steps.forEachIndexed { i, st ->
            val cl = st.copyLabel
            val cv = st.copyValue
            val u = st.url
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = done[i] == true, onCheckedChange = { done[i] = it })
                    Text(st.title, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                }
                Text(st.text, color = C.Muted, fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (u != null) GhostButton("افتح الصفحة", { ctx.openUrl(u(pid)) }, h = 36.dp)
                    if (cl != null && cv != null) {
                        GhostButton(cl, { ctx.copyForWizard(cl, cv(pid, email)) }, h = 36.dp)
                    }
                }
            }
        }
        Text(
            "لما تخلص الخطوات كلها، اقفل الخطوات واملأ حقول المصدر، واضغط اختبار.",
            color = C.Muted, fontSize = 11.sp
        )
    }
}
