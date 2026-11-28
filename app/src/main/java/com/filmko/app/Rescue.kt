package com.filmko.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.MutableStateFlow

/** شاشة الإنقاذ المخفية: 6 ضغطات على نفس مكان دخول الإدارة. فيها ملخص "أعمل إيه لو حاجة وقعت" ودخول الطوارئ. من غير أي سر. */
object Rescue { val show = MutableStateFlow(false) }

private val RESCUE_TEXT = listOf(
    "الأدمن مش بيفتح" to "لو اتقفل بعد غلط متكرر: استنى 5 دقايق. لو نسيت الرقم: ابعتلي وأنا أرجّعه من Firebase Console (مش من التطبيق).",
    "Firebase الأساسي وقع" to "التطبيق بيحوّل لوحده للقاعدة البديلة (filmko-alt) وبيظهرلك تنبيه في الأدمن. مفيش حاجة تعملها غير إنك تبلّغني عشان أجهّز بديل جديد. لو الأدمن مش بيدخل خالص: «دخول الطوارئ» تحت.",
    "الأفلام مش بتشتغل أو روابط ميتة" to "التطبيق بيجرّب النسخ التانية لوحده (GitHub، المرآة، GitLab، Pixeldrain، Hugging Face، pCloud) والسيرفر بيفحص وبيعيد النسخ. لو جالك تنبيه إن النسخ أقل من 2 وفضل بعد كام ساعة: بلّغني.",
    "GitHub واقع أو التوكن بايظ" to "المشاهدة والتحميل بيكملوا من النسخ التانية. الرفع والمهام الجديدة بتقف لحد توكن جديد: اعمل توكن classic (repo + workflow) وحطه في الخزنة بتاعتك، وبلّغني.",
    "حساب خدمة اتقفل" to "السيرفر بيكتشف ده وبينسخ الأفلام من النسخ السليمة للخدمات التانية ويحدّث الروابط. متعملش حاجة، إلا لو بلّغك إنه معرفش يرجّع نسختين.",
    "جهاز جديد أو بعد تثبيت التطبيق" to "ادخل الأدمن بالرقم السري، والإعدادات والأماكن وكلمة سر النسخ بتتحمّل لوحدها من السحابة.",
    "آخر حل" to "اضغط «دخول الطوارئ» تحت (كلمة سر الطوارئ أو رقم الإدارة): فيها تغيير قاعدة البيانات واستعادة آخر نسخة."
)

@Composable
fun RescueDialog(onDismiss: () -> Unit) {
    var emergency by remember { mutableStateOf(false) }
    if (emergency) { EmergencyDialog { emergency = false }; return }
    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
    ) {
        androidx.compose.material3.Surface(Modifier.fillMaxSize(), color = C.BG) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text("لو حاجة وقعت", Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    TextButton(onClick = onDismiss) { Text("إغلاق") }
                }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    for ((t, b) in RESCUE_TEXT) {
                        Text(t, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        Text(b, fontSize = 13.sp, color = C.Muted)
                    }
                }
                BrandButton("دخول الطوارئ", { emergency = true }, Modifier.fillMaxWidth().padding(14.dp))
            }
        }
    }
}
