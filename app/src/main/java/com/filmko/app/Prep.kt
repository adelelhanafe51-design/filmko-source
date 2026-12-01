package com.filmko.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import org.json.JSONObject

/**
 * قسم التهيئة: لوحة اللينك.
 * متصفح حقيقي جوه التطبيق يفتح الموقع، يدوس «تحميل»، يستنى قسم التحميل، بضغطة مطوّلة على يمين زرار
 * الجودة 1080p في «فائق السرعة» ياخد اللي الموقع بينسخه، ويختار اللينك بالشكل (mp4 / vk) — من غير أي
 * مطابقة نص ثابت. مفيش jetload خالص.
 * تحت اللوحة: زر صغير «كمّل للدورة» بيكتب مهمة في prepjobs ويبعت الدورة زي الأول.
 */
@Composable
fun PrepPanel() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val ui = remember { Handler(Looper.getMainLooper()) }
    val logState = remember { mutableStateOf("") }
    var site by remember { mutableStateOf("https://cimanow.cc") }
    var name by remember { mutableStateOf("") }
    var links by remember { mutableStateOf<List<String>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }

    fun log(s: String) {
        ui.post { logState.value = (logState.value + s + "\n").takeLast(8000) }
    }

    fun copy(u: String) {
        try {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("الرابط", u))
        } catch (_: Throwable) {}
        ctx.toast("تم النسخ ✓")
        log("تم النسخ ✓ — الرابط بقى في الحافظة")
    }

    val web = remember {
        PrepWeb(ctx) { s -> ui.post { logState.value = (logState.value + s + "\n").takeLast(8000) } }
    }

    fun kick(workflow: String, body: JSONObject? = null) {
        val repo = VidLink.repo(); val tok = VidLink.cfg().key.trim()
        if (repo.isBlank() || tok.isBlank()) { log("الدورة مش هتتبعت: إعدادات GitHub ناقصة"); return }
        scope.launch {
            try {
                Http.call("POST", "https://api.github.com/repos/$repo/actions/workflows/$workflow/dispatches",
                    mapOf("Authorization" to "Bearer $tok", "Accept" to "application/vnd.github+json"),
                    (body ?: JSONObject().put("ref", "main")).toString())
                log("الدورة اتبعتت: $workflow")
            } catch (e: Throwable) { log("الدورة ما اتبعتتش: " + (e.message ?: "").take(60)) }
        }
    }

    fun kickPrep() {
        if (busy) return
        busy = true
        scope.launch {
            try {
                val jid = "p" + System.currentTimeMillis().toString(36)
                Repo.db.collection("prepjobs").document(jid).set(mapOf(
                    "state" to "searching",
                    "name" to name.trim(),
                    "site" to site.trim(),
                    "links" to links,
                    "created" to System.currentTimeMillis(),
                    "approvedAt" to System.currentTimeMillis(),
                )).await()
                log("المهمة $jid اتكتبت في prepjobs — ببعت الدورة")
                kick("ext_watch.yml")
            } catch (e: Throwable) {
                log("مش قادر أكتب المهمة: " + (e.message ?: "").take(60))
            }
            busy = false
        }
    }

    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {

        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(C.Card).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("لوحة اللينك", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = C.Soft)
            Text("بتفتح الموقع، تدوس تحميل، وتضغط مطوّل على زرار الجودة عشان تاخد اللينك اللي الموقع بينسخه.", fontSize = 11.sp, color = C.Muted)
            OutlinedTextField(
                value = site, onValueChange = { site = it },
                label = { Text("الموقع") }, singleLine = true, modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = name, onValueChange = { name = it },
                label = { Text("اسم الفيلم") }, singleLine = true, modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = {
                    if (busy) return@Button
                    if (name.isBlank()) { ctx.toast("اكتب اسم الفيلم"); return@Button }
                    busy = true
                    links = emptyList()
                    PrepHunt.onLink = { u -> ui.post { copy(u) } }
                    scope.launch {
                        try {
                            val all = PrepHunt.run(web, site, listOf(name)) { s -> log(s) }
                            val shown = PrepHunt.pick(all)
                            val got = (if (shown.isNotEmpty()) shown else all).map { it.url }.filter { it.isNotBlank() }
                            links = got
                            log(if (got.isEmpty()) "مفيش لينك اتلقى" else "النتيجة: " + got.size + " لينك")
                        } catch (e: Throwable) {
                            log("وقف: " + (e.message ?: "").take(80))
                        }
                        busy = false
                    }
                }, enabled = !busy) { Text(if (busy) "شغال…" else "هات اللينك") }
                TextButton(onClick = { kickPrep() }, enabled = !busy) { Text("كمّل للدورة") }
            }
            links.forEach { u ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(u, fontSize = 11.sp, color = C.Soft, modifier = Modifier.weight(1f))
                    TextButton(onClick = { copy(u) }) { Text("نسخ") }
                }
            }
        }

        Box(Modifier.fillMaxWidth().height(360.dp)) {
            AndroidView(factory = { web.create() }, modifier = Modifier.fillMaxSize())
        }

        Text(logState.value.takeLast(2500), fontSize = 11.sp, color = C.Muted)
    }
}
