package com.filmko.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * تبويب «شغل»: نفس الشكل في كل قسم من الخمسة.
 * خطوتين أو تلاتة فوق (إنشاء سريع، ربط التوكن، تحقق وإضافة)، وبعدهم قائمة اللي شغال فعلًا.
 * مفيش شرح ولا فقرات ولا أزرار زيادة: كل حاجة إما خطوة أو صف في القائمة.
 */
@Composable
fun WorkStep(n: Int, title: String, action: @Composable RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(C.Card)
            .border(1.dp, C.Border, RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text("$n", color = C.Muted, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        Text(title, Modifier.weight(1f), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        action()
    }
}

/** عنوان صغير للقائمة اللي تحت الخطوات */
@Composable
fun WorkListTitle(text: String) {
    Text(text, fontWeight = FontWeight.Bold, fontSize = 15.sp, modifier = Modifier.padding(top = 6.dp))
}

/** سطر حالة واحد قصير، مش فقرة */
@Composable
fun WorkStatus(text: String, ok: Boolean) {
    if (text.isNotBlank()) Text(text, fontSize = 12.sp, color = if (ok) C.Green else C.Red)
}

@Composable
fun WorkMsg(text: String) {
    if (text.isNotBlank() && text != "…") Text(
        text, fontSize = 12.sp,
        color = if (text.startsWith("✓")) C.Green else if (text.startsWith("✗")) C.Red else C.Muted
    )
}

@Composable
fun WorkColumn(content: @Composable ColumnScopeAlias.() -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
}

typealias ColumnScopeAlias = androidx.compose.foundation.layout.ColumnScope
