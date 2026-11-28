package com.filmko.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import org.json.JSONObject

// =====================================================================
//  دومين مجاني (subdomain) من خدمة الدومينات المجانية (freedomains/worker.js)
//  الخطوات: يفحص الاسم ← يحجزه (CNAME إلى حساب GitHub Pages بتاعك) ← Domains.connect
//  بيجهّز الموقع ويستنى الشهادة ويعتمده للـ QR. الشهادة مجانية من GitHub Pages (Let's Encrypt).
//  رابط الخدمة بيتخزّن في config/app تحت المفتاح fdApi.
// =====================================================================
object FreeDom {
    fun api(): String = (Repo.appCfg.value["fdApi"] as? String).orEmpty().trim().trimEnd('/')

    fun clean(s: String): String = s.trim().lowercase().filter { it.isLetterOrDigit() && it.code < 128 || it == '-' }.trim('-').take(40)

    suspend fun check(name: String): String {
        val a = api()
        if (a.isBlank()) return "✗ اضبط رابط خدمة الدومينات الأول"
        val r = Http.call("GET", "$a/api/check?name=$name")
        if (r.code == -1) return "✗ لا يوجد اتصال بالخدمة"
        return try {
            val j = JSONObject(r.body)
            if (j.optBoolean("available")) "✓ ${j.optString("host")} متاح" else "✗ " + j.optString("reason", "غير متاح")
        } catch (e: Exception) { "✗ رد غير مفهوم (${r.code})" }
    }

    // يحجز الاسم ثم يربطه كاملًا. مفتاح الإدارة بيظهر مرة واحدة بس (للحذف لاحقًا من الموقع).
    suspend fun claim(name: String, tok: String, onStep: (String) -> Unit): String {
        val a = api()
        if (a.isBlank()) return "✗ اضبط رابط خدمة الدومينات الأول"
        if (tok.isBlank()) return "✗ اربط توكن GitHub الأول"
        val u = Http.call("GET", "https://api.github.com/user", mapOf("Authorization" to "Bearer $tok", "Accept" to "application/vnd.github+json"))
        if (u.code != 200) return "✗ التوكن غلط أو منتهي (${u.code})"
        val owner = try { JSONObject(u.body).optString("login") } catch (e: Exception) { "" }
        if (owner.isBlank()) return "✗ تعذر قراءة اسم حساب GitHub"
        onStep("حجز $name…")
        val body = JSONObject().put("name", name).put("target", "${owner.lowercase()}.github.io").toString()
        val r = Http.call("POST", "$a/api/claim", json = body)
        val j = try { JSONObject(r.body) } catch (e: Exception) { null }
        if (r.code == -1 || j == null) return "✗ تعذر الاتصال بالخدمة"
        if (!j.optBoolean("ok")) return "✗ " + j.optString("error", "رفضت الخدمة الحجز (${r.code})")
        val host = j.optString("host")
        val key = j.optString("manageKey")
        QuickLog.add("حجز دومين مجاني: $host")
        onStep("تجهيز الموقع والشهادة…")
        val res = Domains.connect(host, tok, onStep)
        return res + if (key.isNotBlank()) "\nمفتاح إدارة الدومين (احتفظ بيه، مش هيظهر تاني): $key" else ""
    }
}

@Composable
fun FreeDomainPanel(savedToken: String) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val cfg by Repo.appCfg.collectAsState()
    val api = remember(cfg) { FreeDom.api() }
    var apiIn by remember(api) { mutableStateOf(api) }
    var name by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }

    Column(
        Modifier.fillMaxWidth().background(C.Card, RoundedCornerShape(12.dp)).border(1.dp, C.Border, RoundedCornerShape(12.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text("دومين مجاني + شهادة SSL مجانية", fontWeight = FontWeight.Bold, fontSize = 15.sp)
        Text("اختار اسم، والتطبيق يحجزه ويربطه ويعتمده للـ QR تلقائيًا. الشهادة بتتفعّل لوحدها.", color = C.Muted, fontSize = 12.sp)
        Field("رابط خدمة الدومينات (https://…workers.dev)", apiIn, { apiIn = it.trim() })
        OutlinedButton(onClick = {
            scope.launch {
                try {
                    Repo.db.collection("config").document("app")
                        .set(mapOf<String, Any>("fdApi" to apiIn.trim().trimEnd('/')), SetOptions.merge()).await()
                    ctx.toast("تم الحفظ")
                } catch (e: Exception) { ctx.toast("تعذر الحفظ") }
            }
        }) { Text("حفظ الرابط", fontSize = 12.sp) }
        if (api.isNotBlank()) {
            Field("الاسم المطلوب (حروف إنجليزي وأرقام و -)", name, { name = FreeDom.clean(it) })
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(enabled = !busy && name.length >= 3, onClick = {
                    busy = true
                    scope.launch { msg = try { FreeDom.check(name) } catch (e: Exception) { "✗ " + (e.message ?: "خطأ") }; busy = false }
                }) { Text("هل متاح؟") }
                Button(enabled = !busy && name.length >= 3, onClick = {
                    busy = true; msg = "جاري الحجز…"
                    scope.launch {
                        msg = try { FreeDom.claim(name, savedToken) { s -> msg = s } } catch (e: Exception) { "✗ " + (e.message ?: "خطأ") }
                        QuickLog.add(msg.lineSequence().first())
                        if (msg.startsWith("✓")) name = ""
                        busy = false
                    }
                }, modifier = Modifier.weight(1f)) { Text(if (busy) "…" else "احجز واربط") }
            }
        }
        if (msg.isNotBlank()) Text(msg, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp))
    }
}
