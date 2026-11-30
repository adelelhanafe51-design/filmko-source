@file:OptIn(ExperimentalMaterial3Api::class)

package com.filmko.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

// =====================================================================
//  واجهة المصادر المتعددة (داخل التواصل وربط)
//  كل خدمة: قائمة مصادر، كل مصدر له اسم ومفتاح وإعداد واختبار وحذف وترتيب
// =====================================================================

private fun svcHint(svc: String): String = when (svc) {
    Sources.VIDEO -> "الفيديو بيتجهز على GitHub. كل مصدر = مستودع + توكن. الترتيب بيحدد الأولوية."
    Sources.DOWNLOAD -> "عناوين التحميل البديلة. لو الأول وقع، بيجرب اللي بعده."
    else -> "أماكن النسخ الاحتياطي. كل نسخة بتتحفظ في كل المصادر المفعّلة، فلو مكان وقع الباقي بيفضل فيه النسخة."
}

private fun extraLabel(svc: String): String =
    if (svc == Sources.VIDEO || svc == Sources.BACKUP) "المستودع (user/repo) — اتركه فاضي ويتعمل تلقائي" else "عنوان المصدر (URL)"

private fun svcCreateUrl(svc: String): Pair<String, String>? = when (svc) {
    Sources.VIDEO -> "افتح صفحة التوكن" to "https://github.com/settings/tokens/new?scopes=repo,workflow&description=filmko"
    Sources.BACKUP -> "افتح صفحة التوكن" to "https://github.com/settings/tokens/new?scopes=repo&description=filmko-backup"
    else -> null
}

@Composable
fun SourcesPanel() {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("مصادر متعددة", fontWeight = FontWeight.Bold, fontSize = 16.sp)
        Text(
            "كل خدمة ليها قائمة مصادر بالترتيب. لو الأول وقع، التطبيق بيحوّل للي بعده لوحده، وبيرجع للأول لما يهدا.",
            color = C.Muted, fontSize = 12.sp
        )
        Sources.SERVICES.forEach { (svc, title) -> SourcesCard(svc, title) }
    }
}

@Composable
fun SourcesCard(svc: String, title: String, showAdd: Boolean = true) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val chains by Sources.chains.collectAsState()
    val c = chains[svc] ?: Sources.Chain(emptyList(), 1, 0)
    val xk = Sources.extraKey(svc)
    val create = svcCreateUrl(svc)

    var adding by remember { mutableStateOf(false) }
    var nName by remember { mutableStateOf("") }
    var nKey by remember { mutableStateOf("") }
    var nExtra by remember { mutableStateOf("") }
    var nBusy by remember { mutableStateOf(false) }
    var nMsg by remember { mutableStateOf("") }
    val nVals = remember { mutableStateMapOf<String, String>() }

    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(C.Card)
            .border(1.dp, C.Border, RoundedCornerShape(14.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(title, fontWeight = FontWeight.Bold, fontSize = 15.sp)
        Text(svcHint(svc), color = C.Muted, fontSize = 11.sp)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("تدوير المصدر كل", fontSize = 12.sp)
            listOf(1, 2).forEach { n ->
                FilterChip(
                    selected = c.rotateEvery == n,
                    onClick = { scope.launch { Sources.setRotate(svc, n) } },
                    label = { Text("$n") }
                )
            }
            Text("عملية", fontSize = 12.sp)
        }

        if (c.items.isEmpty()) Text("مفيش مصادر لسه. اضغط (+ إضافة مصدر) وابدأ بأول واحد.", color = C.Muted, fontSize = 12.sp)
        c.items.forEachIndexed { i, s ->
            SourceRow(svc, i, s)
        }

        if (create != null) {
            GhostButton(create.first, { ctx.openUrl(create.second) }, h = 38.dp)
        }

        if (!showAdd) { /* الإضافة بزر «إضافة وتحقق» فوق */ } else if (!adding) {
            BrandButton("+ إضافة مصدر", { adding = true }, h = 38.dp)
        } else {
            Text("مصدر جديد", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            Text("الصق التوكن بس: الاسم بيتجاب من الحساب، والمستودع بيتعمل ويتسجّل ويتحقق لوحده.", color = C.Muted, fontSize = 11.sp)
            Field("المفتاح / التوكن", nKey, { nKey = it.trim() }, secret = true)
            var advAdd by remember { mutableStateOf(false) }
            androidx.compose.material3.TextButton(onClick = { advAdd = !advAdd }) { Text(if (advAdd) "إخفاء المتقدم" else "متقدم (اسم ومستودع يدوي)", color = C.Muted, fontSize = 12.sp) }
            if (advAdd) {
                Field("اسم المصدر (اختياري — بيتجاب تلقائي)", nName, { nName = it })
                Field(
                    extraLabel(svc),
                    nExtra, { nExtra = it.trim() }, keyboard = KeyboardType.Uri
                )
                Sources.extraFields(svc).forEach { (k, label) ->
                    Field(label, nVals[k].orEmpty(), { nVals[k] = it.trim() }, secret = k == "password")
                }
            }
            if (nMsg.isNotBlank()) Text(nMsg, fontSize = 12.sp, color = if (nMsg.startsWith("✗")) C.Red else C.Muted)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BrandButton(if (nBusy) "شغال…" else "إضافة", {
                    if (!nBusy && nKey.isNotBlank()) scope.launch {
                        nBusy = true; nMsg = "بيتحقق ويجهّز كل حاجة لوحده…"
                        try {
                            nMsg = if ((svc == Sources.VIDEO || svc == Sources.BACKUP) && nExtra.isBlank()) {
                                if (svc == Sources.VIDEO) QuickSetup.addAlt(nKey)
                                else CloudBackup.createAndLink(nName.trim(), nKey, "")
                            } else {
                                Sources.add(svc, nName, nKey, nVals.toMap() + (xk to nExtra))
                                "✓ تمت الإضافة"
                            }
                        } catch (e: Exception) {
                            nMsg = "✗ " + friendlyErr(e)
                        }
                        if (nMsg.startsWith("✓")) { nName = ""; nKey = ""; nExtra = ""; nVals.clear(); adding = false; ctx.toast("تمت الإضافة") }
                        nBusy = false
                    }
                }, h = 38.dp)
                GhostButton("إلغاء", { adding = false; nMsg = "" }, h = 38.dp)
            }
        }
    }
}

@Composable
private fun SourceRow(svc: String, index: Int, s: Sources.Src) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val xk = Sources.extraKey(svc)

    var name by remember(s) { mutableStateOf(s.name) }
    var key by remember(s) { mutableStateOf(s.key) }
    var extra by remember(s) { mutableStateOf(s.extra[xk].orEmpty()) }
    val vals = remember(s) { mutableStateMapOf<String, String>().apply { putAll(s.extra) } }
    var msg by remember(s) { mutableStateOf("") }
    var busy by remember(s) { mutableStateOf(false) }

    fun build(): Sources.Src = s.copy(
        name = name.trim().ifBlank { s.name },
        key = key.trim(),
        extra = HashMap(vals).apply { put(xk, extra.trim()) }
    )

    val cooling = Sources.isCooling(s.id)
    val statusTxt = when {
        !s.enabled -> "متوقف"
        cooling -> "وقع مؤقتًا"
        else -> "شغال"
    }
    val ok = s.enabled && !cooling

    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(C.Card2).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${index + 1}. ${s.name.ifBlank { "بدون اسم" }}", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
            Text(statusTxt, color = if (ok) C.Silver else C.Red, fontSize = 12.sp)
            Spacer(Modifier.width(8.dp))
            Switch(checked = s.enabled, onCheckedChange = { en ->
                scope.launch { Sources.update(svc, s.copy(enabled = en)) }
            })
        }
        var edit by remember(s) { mutableStateOf(false) }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            GhostButton("▲", { scope.launch { Sources.move(svc, s.id, -1) } }, h = 38.dp)
            GhostButton("▼", { scope.launch { Sources.move(svc, s.id, 1) } }, h = 38.dp)
            GhostButton(if (edit) "إخفاء" else "تعديل", { edit = !edit }, h = 38.dp)
        }
        if (edit) {
        Field("اسم المصدر", name, { name = it })
        Field("المفتاح / التوكن", key, { key = it.trim() }, secret = true)
        Field(
            extraLabel(svc),
            extra, { extra = it.trim() }, keyboard = KeyboardType.Uri
        )
        Sources.extraFields(svc).forEach { (k, label) ->
            Field(label, vals[k].orEmpty(), { vals[k] = it.trim() }, secret = k == "password")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            GhostButton("لصق", {
                val t = ctx.clipText()
                if (t.isBlank()) ctx.toast("الحافظة فارغة") else key = t
            }, h = 38.dp)
        }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            BrandButton("حفظ", {
                scope.launch {
                    try { Sources.update(svc, build()); ctx.toast("تم الحفظ") }
                    catch (e: Exception) { ctx.toast("تعذر الحفظ") }
                }
            }, h = 38.dp, enabled = !busy)
            GhostButton("اختبار", {
                scope.launch {
                    busy = true
                    msg = "جاري الاختبار…"
                    msg = try { Sources.probe(svc, build()) } catch (e: Exception) { "✗ خطأ غير متوقع" }
                    busy = false
                }
            }, h = 38.dp, enabled = !busy)
            GhostButton("حذف", {
                scope.launch {
                    try { Sources.remove(svc, s.id); ctx.toast("اتحذف المصدر") }
                    catch (e: Exception) { ctx.toast("تعذر الحذف") }
                }
            }, h = 38.dp)
        }
        if (msg.isNotBlank()) Text(msg, color = if (msg.startsWith("✓")) C.Silver else C.Red, fontSize = 12.sp)
    }
}
