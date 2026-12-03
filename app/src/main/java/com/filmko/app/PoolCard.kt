package com.filmko.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/**
 * شاشة واحدة لكل أنواع الأماكن (مرايات GitHub، مخازن التحميل، قناة تيليجرام).
 * نفس قاعدة Pool: كل صف مفعّل بياخد الملف في نفس الوقت، والتحكم الوحيد هو التفعيل.
 */
@Composable
fun PoolCard(kind: String, title: String, hint: String, addLabel: String) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val rows by PoolRows.rows.collectAsState()
    val busy by PoolRows.busy.collectAsState()
    var msg by remember { mutableStateOf("") }
    var tick by remember { mutableIntStateOf(0) }
    var tgName by remember { mutableStateOf("") }

    LaunchedEffect(kind, tick) {
        if (!PoolRows.loadedOnce || tick > 0) PoolRows.load(kind)
    }

    Column(Modifier.fillMaxWidth().padding(2.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(title, color = C.Soft, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
        Text(hint, fontSize = 12.sp, color = C.Muted)

        val mine = rows.filter { it.kind == kind }
        if (mine.isEmpty()) {
            Text("مفيش أماكن لسه. اضغط «$addLabel» وتابع الخطوات.", fontSize = 12.sp, color = C.Muted)
        }

        for (r in mine) {
            var edit by remember(tick, r.id, r.ready) { mutableStateOf(!r.ready) }
            var delAsk by remember(tick, r.id) { mutableStateOf(false) }
            var tok by remember(tick, r.id) { mutableStateOf("") }
            var repo by remember(tick, r.id) { mutableStateOf(r.repo) }
            var ep by remember(tick, r.id) { mutableStateOf(r.endpoint) }
            var bk by remember(tick, r.id) { mutableStateOf(r.bucket) }
            var kid by remember(tick, r.id) { mutableStateOf("") }
            var sec by remember(tick, r.id) { mutableStateOf("") }
            var pub by remember(tick, r.id) { mutableStateOf("") }

            Column(
                Modifier.fillMaxWidth().background(C.Card2, RoundedCornerShape(14.dp)).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(r.name, color = C.Soft, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                        Text(
                            when {
                                !r.ready -> "ناقص بيانات"
                                r.on -> "شغال — بياخد الملف"
                                else -> "متوقف"
                            },
                            color = if (!r.ready) C.Muted else if (r.on) C.Green else C.Muted, fontSize = 12.sp
                        )
                        if (r.kind == PoolRows.TG && r.chat.isNotBlank())
                            Text("القناة: ${r.chat}", fontSize = 11.sp, color = C.Muted)
                        if (r.kind == PoolRows.GH && r.repo.isNotBlank())
                            Text(r.repo, fontSize = 11.sp, color = C.Muted)
                        if (r.kind == PoolRows.S3 && r.bucket.isNotBlank())
                            Text("${r.bucket} — ${r.endpoint}", fontSize = 11.sp, color = C.Muted)
                    }
                    Switch(
                        checked = r.on && r.ready,
                        enabled = r.ready && !busy,
                        onCheckedChange = { v -> scope.launch { msg = "…"; msg = PoolRows.setOn(r.id, v); tick++ } }
                    )
                }

                if (edit) {
                    when (r.kind) {
                        PoolRows.GH -> {
                            Field("المستودع (owner/repo)", repo, { repo = it.trim() }, ltr = true)
                            Field("التوكن (Contents: write)", tok, { tok = it.trim() }, secret = true, ltr = true)
                        }
                        PoolRows.S3 -> {
                            Field("عنوان المخزن (https://...)", ep, { ep = it.trim() }, ltr = true)
                            Field("اسم المخزن (bucket)", bk, { bk = it.trim() }, ltr = true)
                            Field("Key ID", kid, { kid = it.trim() }, secret = true, ltr = true)
                            Field("Secret", sec, { sec = it.trim() }, secret = true, ltr = true)
                            Field("الرابط العام (اختياري)", pub, { pub = it.trim() }, ltr = true)
                        }
                        PoolRows.TG -> Field("توكن البوت (من BotFather)", tok, { tok = it.trim() }, secret = true, ltr = true)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        BrandButton("حفظ", {
                            scope.launch {
                                msg = "…"
                                if (r.kind == PoolRows.GH) {
                                    if (repo.isNotBlank()) PoolRows.setField(r.id, "REPO", repo)
                                }
                                if (r.kind == PoolRows.S3) {
                                    if (ep.isNotBlank()) PoolRows.setField(r.id, "ENDPOINT", ep)
                                    if (bk.isNotBlank()) PoolRows.setField(r.id, "BUCKET", bk)
                                    if (kid.isNotBlank()) PoolRows.setField(r.id, "KEYID", kid)
                                    if (sec.isNotBlank()) PoolRows.setField(r.id, "SECRET", sec)
                                    if (pub.isNotBlank()) PoolRows.setField(r.id, "PUBLIC", pub)
                                }
                                msg = if (tok.isNotBlank()) PoolRows.setToken(r.id, tok) else "✓ اتحفظ"
                                if (msg.startsWith("✓")) { tok = ""; kid = ""; sec = ""; edit = false }
                                tick++
                            }
                        }, h = 40.dp, enabled = !busy)
                        if (r.ready) GhostButton("إلغاء", { edit = false }, h = 40.dp)
                    }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        GhostButton("تحقق", {
                            scope.launch {
                                msg = "…"
                                msg = PoolRows.verify(r.id)
                                tick++
                            }
                        }, h = 38.dp, enabled = !busy)
                        GhostButton("تغيير", { edit = true }, h = 38.dp)
                        GhostButton(if (delAsk) "تأكيد الحذف" else "حذف", {
                            if (!delAsk) delAsk = true else scope.launch {
                                msg = "…"; msg = PoolRows.remove(r.id); delAsk = false; tick++
                            }
                        }, h = 38.dp, enabled = !busy)
                    }
                }

                if (r.kind == PoolRows.TG && r.ready) {
                    if (tgName.isNotBlank()) {
                        Text("البوت: @$tgName", fontSize = 12.sp, color = C.Green)
                        GhostButton("افتح البوت في تيليجرام", {
                            try {
                                ctx.startActivity(
                                    android.content.Intent(
                                        android.content.Intent.ACTION_VIEW,
                                        android.net.Uri.parse("https://t.me/$tgName")
                                    )
                                )
                            } catch (_: Exception) { msg = "✗ مفيش متصفح" }
                        }, h = 38.dp)
                        Text(
                            "اعمل قناة جديدة، ضيف البوت @$tgName فيها أدمن بصلاحية نشر، وابعت رسالة واحدة في القناة. بعدها اضغط تحقق وهو هيلاقي القناة لوحده.",
                            fontSize = 11.sp, color = C.Muted
                        )
                    }
                    GhostButton("احفظ في المستودع (الأسرار اللي الـ workflow بيقراها)", {
                        scope.launch { msg = "…"; msg = PoolRows.saveTelegramSecrets() }
                    }, h = 38.dp, enabled = !busy)
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GhostButton(addLabel, {
                scope.launch {
                    msg = "…"
                    msg = PoolRows.add(kind)
                    if (kind == PoolRows.TG) {
                        val fresh = PoolRows.rows.value.firstOrNull { it.kind == kind && !it.ready }
                        if (fresh != null) tgName = ""
                    }
                    tick++
                }
            }, h = 40.dp, enabled = !busy)
        }

        if (kind == PoolRows.TG && msg.startsWith("✓") && tgName.isBlank()) {
            GhostButton("اقرأ اسم البوت", {
                scope.launch {
                    val id = PoolRows.rows.value.firstOrNull { it.kind == kind && it.hasToken }?.id
                    if (id == null) msg = "✗ مفيش توكن محفوظ" else {
                        val n = PoolRows.botName(id)
                        if (n.startsWith("✗")) msg = n else { tgName = n; msg = "✓ البوت @$n" }
                    }
                }
            }, h = 38.dp)
        }

        val s = PoolRows.summary(kind)
        Text(s, fontSize = 11.sp, color = C.Muted)
        if (msg.isNotBlank() && msg != "…")
            Text(msg, fontSize = 12.sp, color = if (msg.startsWith("✓")) C.Green else if (msg.startsWith("✗")) C.Red else C.Muted)
    }
}
