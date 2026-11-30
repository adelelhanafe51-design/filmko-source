package com.filmko.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

// قسم المرايا والرفع: بيعرض الحالي والبدائل ويتحقق منهم. التحويل التلقائي بيحصل في الـworkflows.
@Composable
fun MirrorSection() {
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf("") }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("المرايا والرفع", fontWeight = FontWeight.Bold, fontSize = 16.sp)
        Text(
            "الحالي: المستودع الأساسي. البدائل: مرآة الفيديو (حساب GitHub تاني)، ومخزن الكائنات، ونقاط الرفع المخصصة. " +
                "لو الحالي وقع، التشغيل بيكمّل من البدائل لوحده. لو مفيش بديل مضبوط، حط بديل جديد.",
            color = C.Muted, fontSize = 12.sp
        )
        BrandButton("تحقق من الحالة", {
            scope.launch {
                text = "جاري الفحص…"
                text = try { VideoMirror.overview() } catch (e: Exception) { "✗ " + (e.message ?: "تعذر الفحص") }
            }
        }, Modifier.fillMaxWidth())
        if (text.isNotBlank()) Text(text, fontSize = 12.sp, color = C.Soft)
    }
}

// قسم التحويل والتشفير: بيتحقق من التوكن وحالة التشفير
@Composable
fun ConvertSection() {
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf("") }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("التحويل والتشفير", fontWeight = FontWeight.Bold, fontSize = 16.sp)
        Text(
            "التحويل بيشتغل على GitHub، والتشفير بيحمي الفيديو قبل الرفع. " +
                "التحقق بيقرا صلاحيات التوكن وحالة التشفير من غير ما يغيّر حاجة.",
            color = C.Muted, fontSize = 12.sp
        )
        BrandButton("تحقق من التوكن", {
            scope.launch { text = "جاري الفحص…"; text = try { FlkAdmin.checkToken() } catch (e: Exception) { "✗ " + (e.message ?: "تعذر") } }
        }, Modifier.fillMaxWidth())
        BrandButton("حالة التشفير", {
            scope.launch { text = "جاري الفحص…"; text = try { FlkAdmin.status() } catch (e: Exception) { "✗ " + (e.message ?: "تعذر") } }
        }, Modifier.fillMaxWidth())
        if (text.isNotBlank()) Text(text, fontSize = 12.sp, color = C.Soft)
    }
}
