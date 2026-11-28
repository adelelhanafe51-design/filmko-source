package com.filmko.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

// شاشة "التواصل وربط" داخل الأدمن
// onOpen(name): name = content | reports | users | settings | integrations
@Composable
fun ConnectHubScreen(onOpen: (String) -> Unit) {
    val rep by Hub.report.collectAsState()
    val busy by Hub.running.collectAsState()
    val cloudMsg by CloudBackup.msg.collectAsState()
    val logs = remember(rep, cloudMsg) { Hub.logs().take(25) }
    var pw by remember { mutableStateOf(Vault.savedPass()?.let { String(it) }.orEmpty()) }
    var askRestore by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        Integ.loadAll()
        Sources.loadAll()
        if (Hub.report.value == null) Hub.runAll()
    }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("التواصل وربط", style = MaterialTheme.typography.headlineSmall)

            // مصادر متعددة لكل خدمة (رفع، تحميل، قاعدة بيانات، نسخ)
            SourcesPanel()

            val r = rep
            Text(
                when {
                    busy -> "جاري الشغل..."
                    r == null -> "لسه مفيش فحص"
                    r.problems.isEmpty() -> "✓ كل الوصلات شغالة"
                    else -> "⚠ فيه ${r.problems.size} مشكلة محتاجة حل"
                }
            )

            // زر الطوارئ: فحص + إصلاح + نسخة سحابية في ضغطة واحدة
            Button(
                onClick = { Hub.fullRepair(cloud = true) },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth()
            ) { Text("🛟 الإصلاح الشامل: فحص + إصلاح + نسخة سحابية") }

            Text("اختصارات سريعة", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { onOpen("content") }) { Text("المحتوى") }
                OutlinedButton(onClick = { onOpen("reports") }) { Text("البلاغات") }
                OutlinedButton(onClick = { onOpen("users") }) { Text("المستخدمون") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { onOpen("settings") }) { Text("الإعدادات") }
                OutlinedButton(onClick = { onOpen("integrations") }) { Text("التكاملات") }
                OutlinedButton(onClick = { Hub.runAll() }, enabled = !busy) { Text("فحص الكل") }
            }

            // النسخ السحابي
            Text("النسخ السحابي (GitHub خاص)", style = MaterialTheme.typography.titleMedium)
            Text("بيتحفظ كل يوم لوحده في مستودع filmko-backup. كلمة السر لازم تكون مكتوبة عندك في مكان آمن، لأن من غيرها النسخة مش هتتفتح.")
            OutlinedTextField(
                value = pw,
                onValueChange = { pw = it },
                label = { Text("كلمة سر النسخ") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    Vault.setPass(pw)
                    CloudBackup.msg.value = if (pw.isBlank()) "✗ اكتب كلمة السر" else "✓ اتحفظت كلمة السر على الجهاز"
                }) { Text("حفظ كلمة السر") }
                Button(onClick = { CloudBackup.manual() }, enabled = !busy) { Text("نسخ سحابي الآن") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { askRestore = true }) { Text("استعادة من آخر نسخة") }
            }
            if (askRestore) {
                Text("الاستعادة هتكتب فوق البيانات الحالية. متأكد؟")
                Button(onClick = {
                    askRestore = false
                    CloudBackup.manualRestore(pw)
                }) { Text("أيوه، استعيد") }
            }
            cloudMsg.takeIf { it.isNotBlank() }?.let { Text(it) }

            // الفحص
            Text("الحالة", style = MaterialTheme.typography.titleMedium)
            r?.checks?.forEach { c ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text("${iconOf(c.lvl)} ${c.title}", style = MaterialTheme.typography.titleMedium)
                        Text(c.msg)
                        if (c.lvl != Hub.Lvl.OK) {
                            c.fix.forEachIndexed { i, s -> Text("${i + 1}. $s") }
                            if (c.target.isNotBlank()) {
                                OutlinedButton(onClick = { onOpen(c.target) }) { Text("افتح الإعداد") }
                            }
                        }
                    }
                }
            }

            Text("سجل الأحداث", style = MaterialTheme.typography.titleMedium)
            logs.forEach { (t, s) -> Text("${Hub.fmt(t)}  $s") }
        }
    }
}

private fun iconOf(l: Hub.Lvl): String = when (l) {
    Hub.Lvl.OK -> "✓"
    Hub.Lvl.WARN -> "⚠"
    Hub.Lvl.FAIL -> "✗"
}
