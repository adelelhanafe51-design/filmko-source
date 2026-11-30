package com.filmko.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// حسابات Gmail: الأساسي والبديل. بنحفظ العناوين بس (من غير باسوردات)، والإنشاء بإيدك.
// مش بنعمل حسابات تلقائي: جوجل بتطلب تحقق بالموبايل والهوية، ومحاولات تلقائية بتتقفل.
@Composable
fun GmailSection() {
    val ctx = LocalContext.current
    var main by remember { mutableStateOf(Repo.prefs.getString("gm_main", "").orEmpty()) }
    var alt by remember { mutableStateOf(Repo.prefs.getString("gm_alt", "").orEmpty()) }
    var msg by remember { mutableStateOf("") }

    fun save() {
        Repo.prefs.edit().putString("gm_main", main.trim()).putString("gm_alt", alt.trim()).apply()
        ChangeLog.add("Gmail", "حفظ", "تحديث عناوين الأساسي والبديل")
        msg = "✓ اتحفظ"
    }

    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("حسابات Gmail", fontWeight = FontWeight.Bold, fontSize = 16.sp)
        Text(
            "هنا بتسجّل عنوان الحساب الأساسي والبديل. الإنشاء نفسه بيتم من صفحة جوجل الرسمية، والتطبيق مش بيعمل حسابات لوحده.",
            color = C.Muted, fontSize = 12.sp
        )
        GhostButton("فتح صفحة إنشاء حساب Gmail", { ctx.openUrl("https://accounts.google.com/signup") }, Modifier.fillMaxWidth())
        Field("الحساب الأساسي (بريد Gmail)", main, { main = it.trim() })
        Field("الحساب البديل (بريد Gmail)", alt, { alt = it.trim() })
        BrandButton("حفظ", { save() }, Modifier.fillMaxWidth())
        BrandButton("تبديل: البديل يبقى الأساسي", {
            val t = main; main = alt; alt = t
            ChangeLog.add("Gmail", "تبديل", "الأساسي والبديل")
            save()
        }, Modifier.fillMaxWidth())
        if (msg.isNotBlank()) Text(msg, color = C.Soft, fontSize = 12.sp)
    }
}
