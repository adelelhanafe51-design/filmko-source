package com.filmko.app

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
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

private fun providerLabel(p: String) = when (p) {
    "telegram" -> "تيليجرام"
    "github" -> "GitHub"
    "hf" -> "Hugging Face"
    "pixeldrain" -> "Pixeldrain"
    "kdrive" -> "kDrive"
    "pcloud" -> "pCloud"
    "cloudinary" -> "Cloudinary"
    else -> p
}

/**
 * أماكن التحميل الخارجية: كل صف بيتم كتابته في secrets/exttargets بالعقد اللي الـ workflow بيقراه،
 * فالصف اللي بيتضاف هنا بيبقى مكان حقيقي في التشغيل اللي بعده — مش شاشة بس.
 */
@Composable
fun ExtCard(
    providers: List<String> = ExtRows.PROVIDERS,
    title: String = "أماكن التحميل",
    hint: String = "الأماكن اللي الفيلم بيتحفظ فيها. كل صف مفعّل بياخد الملف في نفس الوقت — مفيش أساسي ومفيش احتياطي. التحقق بيعمل كتابة حقيقية وقراءة ومسح قبل ما الصف يبقى أخضر."
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val rows by ExtRows.rows.collectAsState()
    val busy by ExtRows.busy.collectAsState()
    var msg by remember { mutableStateOf("") }
    var tick by remember { mutableIntStateOf(0) }
    var provider by remember { mutableStateOf(providers.firstOrNull() ?: "hf") }
    var tgName by remember { mutableStateOf("") }

    LaunchedEffect(tick) { ExtRows.load() }

    Column(Modifier.fillMaxWidth().padding(2.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(title, color = C.Soft, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
        Text(hint, fontSize = 12.sp, color = C.Muted)

        val mine = rows.filter { it.provider in providers }
        if (mine.isEmpty()) Text("مفيش مزود محفوظ لسه. اختار المزود من تحت واضغط إنشاء سريع.", fontSize = 12.sp, color = C.Muted)

        for (r in mine) {
            var edit by remember(tick, r.name, r.ready) { mutableStateOf(!r.ready) }
            var delAsk by remember(tick, r.name) { mutableStateOf(false) }
            var cred by remember(tick, r.name) { mutableStateOf("") }
            var base by remember(tick, r.name) { mutableStateOf(r.base) }

            Column(
                Modifier.fillMaxWidth().background(C.Card2, RoundedCornerShape(14.dp)).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("${providerLabel(r.provider)} — ${r.name}", color = C.Soft, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                        Text(
                            when {
                                !r.ready -> "ناقص بيانات"
                                r.on -> "شغال — بياخد الملف"
                                else -> "متوقف"
                            },
                            color = if (!r.ready) C.Muted else if (r.on) C.Green else C.Muted, fontSize = 12.sp
                        )
                        Text(r.masked() + (if (r.base.isNotBlank()) "  •  ${r.base}" else ""), fontSize = 11.sp, color = C.Muted)
                    }
                    Switch(
                        checked = r.on && r.ready,
                        enabled = r.ready && !busy,
                        onCheckedChange = { v -> scope.launch { msg = "…"; msg = ExtRows.setOn(r.name, v); tick++ } }
                    )
                }

                if (r.provider == "github") {
                    Text(
                        "الملفات في مستودع GitHub بتتشفّر، بس أي حد يقدر ينزّلها، وحساب GitHub ممكن يتوقف. خد ده في الحسبان قبل ما تعتمد عليه.",
                        fontSize = 11.sp, color = C.Muted
                    )
                }

                if (edit) {
                    if (r.provider == "telegram") {
                        Field("توكن البوت (أو توكنات مفصولة بفاصلة)", cred, { cred = it.trim() }, secret = true, ltr = true)
                        Field("chat id (سيبه فاضي والتطبيق هيلاقيه لوحده)", base, { base = it.trim() }, ltr = true)
                    } else if (r.provider == "github") {
                        Field("التوكن (Contents: write)", cred, { cred = it.trim() }, secret = true, ltr = true)
                        Field("owner/repo (مستودع عام)", base, { base = it.trim() }, ltr = true)
                    } else {
                        Field("cred", cred, { cred = it.trim() }, secret = true, ltr = true)
                        Field("base", base, { base = it.trim() }, ltr = true)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        BrandButton("حفظ", {
                            scope.launch {
                                msg = "…"
                                msg = if (r.provider == "github") ExtRows.saveGithub(r.name, cred, base)
                                else ExtRows.setFields(r.name, if (cred.isBlank()) r.cred else cred, base)
                                if (msg.startsWith("✓")) { cred = ""; edit = false }
                                tick++
                            }
                        }, h = 40.dp, enabled = !busy)
                        if (r.ready) GhostButton("إلغاء", { edit = false }, h = 40.dp)
                    }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        GhostButton("تحقق", {
                            scope.launch { msg = "…"; msg = ExtRows.verify(r.name); tick++ }
                        }, h = 38.dp, enabled = !busy)
                        GhostButton("تغيير", { edit = true }, h = 38.dp)
                        GhostButton(if (delAsk) "تأكيد الحذف" else "حذف", {
                            if (!delAsk) delAsk = true else scope.launch {
                                msg = "…"; msg = ExtRows.remove(r.name); delAsk = false; tick++
                            }
                        }, h = 38.dp, enabled = !busy)
                    }
                }

                if (r.provider == "telegram") {
                    val toks = ExtRows.tokensOf(r.cred)
                    var bots by remember(tick, r.name, r.cred) { mutableStateOf<List<ExtRows.Bot>>(emptyList()) }
                    var newTok by remember(tick, r.name) { mutableStateOf("") }
                    var editIdx by remember(tick, r.name) { mutableIntStateOf(-1) }
                    var editTok by remember(tick, r.name) { mutableStateOf("") }
                    LaunchedEffect(tick, r.name, r.cred) { bots = if (toks.isEmpty()) emptyList() else ExtRows.bots(r.name) }

                    Text(
                        if (toks.isEmpty()) "مفيش بوت في الصف — ضيف أول توكن تحت."
                        else "الصف فيه ${toks.size} بوت. الأجزاء بتتقسم عليهم بالترتيب: الجزء 1 على بوت 1، الجزء 2 على بوت 2، ولما يخلصوا بيرجعوا من الأول — وكلهم بيرفعوا في نفس الوقت.",
                        fontSize = 11.sp, color = C.Muted
                    )
                    for (b in bots) {
                        Column(
                            Modifier.fillMaxWidth().background(C.Card2, RoundedCornerShape(10.dp)).padding(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        "بوت ${b.i + 1}" + (if (b.username.isNotBlank()) " — @${b.username}" else ""),
                                        fontSize = 12.sp, color = if (b.ok) C.Soft else C.Red
                                    )
                                    Text(b.note + "  •  " + b.masked(), fontSize = 11.sp, color = C.Muted)
                                }
                                if (editIdx != b.i) {
                                    GhostButton("تعديل", { editIdx = b.i; editTok = "" }, h = 34.dp, enabled = !busy)
                                    GhostButton("شيل", {
                                        scope.launch { msg = "…"; msg = ExtRows.removeBot(r.name, b.i); editIdx = -1; tick++ }
                                    }, h = 34.dp, enabled = !busy)
                                }
                            }
                            if (editIdx == b.i) {
                                Field("التوكن الجديد لبوت ${b.i + 1}", editTok, { editTok = it.trim() }, secret = true, ltr = true)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    BrandButton("حفظ التوكن", {
                                        scope.launch {
                                            msg = "…"; msg = ExtRows.setBot(r.name, b.i, editTok)
                                            if (msg.startsWith("✓")) { editIdx = -1; tick++ }
                                        }
                                    }, h = 38.dp, enabled = !busy)
                                    GhostButton("إلغاء", { editIdx = -1 }, h = 38.dp)
                                }
                            }
                        }
                    }
                    Field("توكن بوت جديد (123456789:AA…)", newTok, { newTok = it.trim() }, secret = true, ltr = true)
                    BrandButton("إضافة بوت", {
                        scope.launch {
                            msg = "…"; msg = ExtRows.addBot(r.name, newTok)
                            if (msg.startsWith("✓")) { newTok = ""; tick++ }
                        }
                    }, h = 38.dp, enabled = !busy && newTok.isNotBlank())

                    if (tgName.isNotBlank()) {
                        Text("البوت: @$tgName", fontSize = 12.sp, color = C.Green)
                        GhostButton("افتح البوت في تيليجرام", {
                            try {
                                ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://t.me/$tgName")))
                            } catch (_: Exception) { msg = "✗ مفيش متصفح" }
                        }, h = 38.dp)
                        Text(
                            "اعمل قناة، ضيف @$tgName أدمن بصلاحية نشر، ابعت رسالة واحدة فيها، وبعدها اضغط تحقق.",
                            fontSize = 11.sp, color = C.Muted
                        )
                    }
                    GhostButton("اقرأ اسم البوت", {
                        scope.launch {
                            val n = ExtRows.botName(r.name)
                            if (n.startsWith("✗")) msg = n else { tgName = n; msg = "✓ البوت @$n" }
                        }
                    }, h = 36.dp, enabled = !busy && r.cred.isNotBlank())
                    val two = ExtRows.partsFor(2L * 1024 * 1024 * 1024)
                    Text(
                        "حد الرسالة ${ExtRows.maxMb()} ميجا: فيلم 2 جيجا = $two رسالة. الفيلم بيتقسم بنفس تقسيم الـ workflow، والعدد بييجي منه مش من التطبيق.",
                        fontSize = 11.sp, color = C.Muted
                    )
                }
            }
        }

        Text("إضافة مزود", fontSize = 12.sp, color = C.Muted)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                providers.forEach { p ->
                    FilterChip(selected = provider == p, onClick = { provider = p }, label = { Text(providerLabel(p), maxLines = 1, softWrap = false) })
                }
        }
        GhostButton("إنشاء سريع", {
            scope.launch { msg = "…"; msg = ExtRows.add(provider); tick++ }
        }, h = 40.dp, enabled = !busy)

        Text(
            if (mine.isEmpty()) "مفيش مزود محفوظ" else "${mine.count { it.on && it.ready }} من ${mine.size} مفعّل — كلهم بياخدوا الملف في نفس الوقت",
            fontSize = 11.sp, color = C.Muted
        )
        if (msg.isNotBlank() && msg != "…")
            Text(msg, fontSize = 12.sp, color = if (msg.startsWith("✓")) C.Green else if (msg.startsWith("✗")) C.Red else C.Muted)
    }
}
