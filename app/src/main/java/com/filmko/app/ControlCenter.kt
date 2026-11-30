package com.filmko.app

import android.content.Intent
import android.net.Uri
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
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

// =====================================================================
//  مركز التحكم
//  - كل خدمة (بيانات، ذكاء اصطناعي، فيديو، نسخ...) ليها بدائل: الجاهز + اللي تضيفه بنفسك
//  - كل بديل/إجراء له شرح بسيط وزر "نفّذ"
//  - أزرار سريعة جاهزة
//  - لو مفيش نت: الإجراء بيتحفظ ويتنفذ لوحده أول ما النت يرجع (والإدارة مفتوحة)
//  - البدائل اللي تضيفها بتتحفظ في secrets/cc_alts فتدخل تلقائيًا في النسخ السحابي
// =====================================================================

object CC {
    data class Custom(val id: String, val svc: String, val name: String, val url: String, val note: String, val on: Boolean)

    class Quick(val id: String, val title: String, val why: String, val queue: Boolean, val run: suspend () -> String)

    // بديل جاهز: cfgId = اسم المفتاح في Integ (أو bk_fs / bk_cloud / rules)
    class Builtin(val id: String, val name: String, val why: String)

    class Svc(val id: String, val title: String, val why: String, val builtins: List<Builtin>)

    val customs = MutableStateFlow<List<Custom>>(emptyList())
    val results = MutableStateFlow<Map<String, String>>(emptyMap())
    val busy = MutableStateFlow<Set<String>>(emptySet())

    private const val QUEUE = "cc_queue"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val services = listOf(
        Svc(
            "meta", "بيانات الأفلام",
            "بيجيب البوستر والقصة والتصنيف تلقائي. لو مصدر وقع بيكمل اللي بعده.",
            listOf(
                Builtin(Integ.TMDB, "TMDb", "المصدر الأساسي للبيانات"),
                Builtin("rules", "قواعد التصنيف", "شغالة دايمًا من غير نت ولا مفتاح")
            )
        ),
        Svc(
            "ai", "الذكاء الاصطناعي",
            "بيكمّل البيانات الناقصة. فعّل أي عدد منهم؛ لو الأول تعطل بينتقل للتالي.",
            listOf(
                Builtin(Integ.GEMINI, "Gemini", "مجاني غالبًا"),
                Builtin(Integ.OPENAI, "OpenAI / متوافق", "أي خدمة متوافقة مع OpenAI"),
                Builtin(Integ.ANTHROPIC, "Claude", "نموذج Anthropic")
            )
        ),
        Svc(
            "video", "رفع وتحويل الفيديو",
            "بيبعت الفيديو يتحوّل لجودات على GitHub، فتقدر تقفل الهاتف.",
            listOf(Builtin(Integ.VIDLINK, "VidLink (GitHub)", "الربط الحالي بالتحويل"))
        ),
        Svc(
            "backup", "النسخ الاحتياطي",
            "كل نسخة بتتحفظ على السحابة مش على الجهاز، فمفيش حاجة بتقل الهاتف.",
            listOf(
                Builtin("bk_fs", "نسخة داخل قاعدة البيانات", "للمفاتيح والإعدادات، سريعة"),
                Builtin("bk_cloud", "نسخة GitHub مشفرة", "كاملة (أفلام + حلقات + إعدادات) بكلمة سر")
            )
        ),
        Svc("other", "حاجة جديدة", "أي خدمة أو رابط أو بديل تحب تضيفه وتجربه وتفتحه من هنا.", emptyList())
    )

    // ------------------------------------------------ إجراءات سريعة
    val quick: List<Quick> = listOf(
        Quick("q_check", "فحص كل الوصلات", "بيفحص النت وقاعدة البيانات والمفاتيح ويقولك المشكلة فين.", false) {
            Hub.runAll(auto = false)
            "✓ بدأ الفحص. النتيجة في تبويب (التواصل وربط)"
        },
        Quick("q_repair", "إصلاح شامل", "بيفحص ويصلّح اللي وقع من النسخ المحفوظة ويعمل نسخة سحابية.", false) {
            Hub.fullRepair(cloud = true)
            "✓ بدأ الإصلاح. تابع النتيجة في (التواصل وربط)"
        },
        Quick("q_bk_fs", "نسخة احتياطية الآن", "بيحفظ المفاتيح والإعدادات والسجل في قاعدة البيانات.", true) {
            if (Hub.backupNow("يدوي من مركز التحكم")) "✓ اتحفظت النسخة" else "✗ فشل الحفظ. جرّب فحص الكل"
        },
        Quick("q_bk_cloud", "نسخة سحابية كاملة الآن", "بيرفع كل شيء مشفر على مستودع GitHub الخاص. محتاج كلمة سر النسخ.", true) {
            CloudBackup.run("يدوي من مركز التحكم")
        },
        Quick("q_retry", "إعادة الحلقات الفاشلة", "بيعيد محاولة أي فيلم أو حلقة فشلت في الوضع التلقائي.", true) {
            var n = 0
            for (j in AutoPilot.jobs.value) if (j.items.any { it.state == "error" }) { AutoPilot.retry(j.id); n++ }
            if (n == 0) "✓ مفيش حاجة فاشلة" else "✓ اتعادت المحاولة في $n مهمة"
        },
        Quick("q_restore", "استرجاع المفاتيح المحفوظة", "لو مفتاح اتعطل بيرجّع آخر نسخة شغالة لكل الربط.", false) {
            var n = 0
            for (id in listOf(Integ.TMDB, Integ.GEMINI, Integ.OPENAI, Integ.ANTHROPIC, Integ.VIDLINK)) {
                if (Integ.restore(id) != null) n++
            }
            if (n == 0) "✗ مفيش نسخ محفوظة لسه" else "✓ اتسترجع $n من المفاتيح"
        }
    )

    // ------------------------------------------------ تنفيذ مع طابور للنت المقطوع
    private suspend fun offline(): Boolean = Http.call("GET", "https://api.github.com/zen").code == -1

    private fun queued(): MutableList<String> =
        Repo.prefs.getString(QUEUE, "").orEmpty().split(",").filter { it.isNotBlank() }.toMutableList()

    private fun enqueue(id: String) {
        val q = queued()
        if (id !in q) q.add(id)
        Repo.prefs.edit().putString(QUEUE, q.joinToString(",")).apply()
    }

    private fun dequeue(id: String) {
        val q = queued()
        q.remove(id)
        Repo.prefs.edit().putString(QUEUE, q.joinToString(",")).apply()
    }

    fun pendingCount(): Int = queued().size

    fun exec(id: String, queueId: String? = null, act: suspend () -> String) {
        if (id in busy.value) return
        busy.value = busy.value + id
        scope.launch {
            val r = try {
                withTimeoutOrNull(180_000L) { act() } ?: "✗ انتهت المهلة"
            } catch (e: Exception) {
                "✗ " + Hub.explain(e)
            }
            val out = if (queueId != null && r.startsWith("✗") && offline()) {
                enqueue(queueId)
                "⏳ مفيش نت. اتحفظ وهيتنفذ لوحده أول ما النت يرجع"
            } else {
                if (queueId != null && r.startsWith("✓")) dequeue(queueId)
                r
            }
            results.value = results.value + (id to out)
            busy.value = busy.value - id
        }
    }

    fun runQuick(id: String) {
        val q = quick.firstOrNull { it.id == id } ?: return
        exec(q.id, if (q.queue) q.id else null, q.run)
    }

    // بيتنادى كل فترة وقت ما الإدارة مفتوحة
    suspend fun drainQueue() {
        val q = queued()
        if (q.isEmpty() || offline()) return
        for (id in q) runQuick(id)
    }

    // ------------------------------------------------ البدائل الجاهزة
    suspend fun testBuiltin(id: String): String {
        return when (id) {
            "rules" -> "✓ شغالة دايمًا"
            "bk_fs" -> if (Hub.backupNow("تجربة")) "✓ النسخة اتحفظت" else "✗ فشل الحفظ"
            "bk_cloud" -> CloudBackup.run("تجربة")
            Integ.TMDB -> Integ.get(id).key.trim().let { if (it.isBlank()) "✗ مفيش مفتاح" else Tmdb.test(it) }
            Integ.VIDLINK -> if (VidLink.cfg().key.isBlank()) "✗ مفيش توكن" else VidLink.test(VidLink.cfg())
            else -> if (Integ.get(id).key.isBlank()) "✗ مفيش مفتاح" else Ai.test(id, Integ.get(id))
        }
    }

    fun toggleBuiltin(id: String) {
        scope.launch {
            val c = Integ.get(id)
            Integ.save(id, Integ.Cfg(c.key, !c.enabled, c.extra))
        }
    }

    // ------------------------------------------------ البدائل اللي بتضيفها
    suspend fun load() {
        try {
            val d = withTimeoutOrNull(15_000L) { Repo.db.collection("secrets").document("cc_alts").get().await() }
            val raw = d?.getString("json").orEmpty()
            if (raw.isBlank()) return
            val a = JSONArray(raw)
            customs.value = (0 until a.length()).map {
                val o = a.getJSONObject(it)
                Custom(o.optString("id"), o.optString("svc"), o.optString("name"), o.optString("url"), o.optString("note"), o.optBoolean("on", true))
            }
        } catch (e: Exception) {
            Hub.log("cc", "تعذر تحميل البدائل: " + Hub.explain(e))
        }
    }

    private fun persist(list: List<Custom>) {
        customs.value = list
        scope.launch {
            try {
                val a = JSONArray()
                for (c in list) a.put(JSONObject().put("id", c.id).put("svc", c.svc).put("name", c.name).put("url", c.url).put("note", c.note).put("on", c.on))
                withTimeoutOrNull(15_000L) { Repo.db.collection("secrets").document("cc_alts").set(mapOf("json" to a.toString())).await() }
            } catch (e: Exception) {
                Hub.log("cc", "تعذر حفظ البدائل: " + Hub.explain(e))
            }
        }
    }

    fun add(svc: String, name: String, url: String, note: String) {
        if (name.isBlank()) return
        val id = System.currentTimeMillis().toString(36)
        persist(customs.value + Custom(id, svc, name.trim(), url.trim(), note.trim(), true))
    }

    fun remove(id: String) = persist(customs.value.filter { it.id != id })

    fun toggle(id: String) = persist(customs.value.map { if (it.id == id) it.copy(on = !it.on) else it })

    suspend fun testCustom(c: Custom): String {
        if (c.url.isBlank()) return "ℹ مفيش رابط للتجربة"
        if (!c.url.startsWith("http")) return "✗ الرابط لازم يبدأ بـ http أو https"
        val r = Http.call("GET", c.url)
        return when {
            r.code == -1 -> "✗ مفيش اتصال بالرابط ده"
            r.code in 200..399 -> "✓ شغال (${r.code})"
            else -> "✗ الرابط رد بخطأ ${r.code}"
        }
    }
}

// =====================================================================
//  الشاشة
// =====================================================================
@Composable
fun ControlCenterScreen(onOpen: (String) -> Unit) {
    val customs by CC.customs.collectAsState()
    val res by CC.results.collectAsState()
    val busy by CC.busy.collectAsState()
    val cfgs by Integ.cfgs.collectAsState()
    val ctx = LocalContext.current

    LaunchedEffect(Unit) {
        CC.load()
        while (true) {
            CC.drainQueue()
            delay(20_000L)
        }
    }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("مركز التحكم", style = MaterialTheme.typography.headlineSmall)
            Text("كل حاجة هنا ليها شرح وزر تنفيذ، وتقدر تضيف بدائل جديدة. لو النت قطع الإجراء بيتحفظ ويتنفذ لوحده.")
            val pend = CC.pendingCount()
            if (pend > 0) Text("⏳ فيه $pend إجراء مستني النت")

            Text("أزرار سريعة", style = MaterialTheme.typography.titleMedium)
            CC.quick.forEach { q ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(q.title, style = MaterialTheme.typography.titleSmall)
                        Text(q.why)
                        Button(onClick = { CC.runQuick(q.id) }, enabled = q.id !in busy) {
                            Text(if (q.id in busy) "جاري التنفيذ..." else "نفّذ")
                        }
                        res[q.id]?.let { Text(it) }
                    }
                }
            }

            CC.services.forEach { s ->
                Text(s.title, style = MaterialTheme.typography.titleMedium)
                Text(s.why)

                s.builtins.forEach { b ->
                    val c = cfgs[b.id] ?: Integ.get(b.id)
                    val isCfg = b.id in listOf(Integ.TMDB, Integ.GEMINI, Integ.OPENAI, Integ.ANTHROPIC, Integ.VIDLINK)
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                                Text(b.name, style = MaterialTheme.typography.titleSmall)
                                if (isCfg) Switch(checked = c.enabled, onCheckedChange = { CC.toggleBuiltin(b.id) })
                            }
                            Text(b.why)
                            if (isCfg && c.key.isBlank()) Text("⚠ مفيش مفتاح. ضيفه من تبويب (توافق وتكامل)")
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = { CC.exec(b.id) { CC.testBuiltin(b.id) } }, enabled = b.id !in busy) {
                                    Text(if (b.id in busy) "جاري..." else "نفّذ / جرّب")
                                }
                                if (isCfg) OutlinedButton(onClick = { onOpen("integrations") }) { Text("افتح الإعداد") }
                            }
                            res[b.id]?.let { Text(it) }
                        }
                    }
                }

                customs.filter { it.svc == s.id }.forEach { c ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                                Text("${c.name} (بديل مضاف)", style = MaterialTheme.typography.titleSmall)
                                Switch(checked = c.on, onCheckedChange = { CC.toggle(c.id) })
                            }
                            if (c.note.isNotBlank()) Text(c.note)
                            if (c.url.isNotBlank()) Text(c.url)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = { CC.exec(c.id) { CC.testCustom(c) } }, enabled = c.id !in busy) {
                                    Text(if (c.id in busy) "جاري..." else "نفّذ / جرّب")
                                }
                                if (c.url.startsWith("http")) OutlinedButton(onClick = {
                                    try {
                                        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(c.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                    } catch (e: Exception) {
                                    }
                                }) { Text("فتح") }
                                TextButton(onClick = { CC.remove(c.id) }) { Text("حذف") }
                            }
                            res[c.id]?.let { Text(it) }
                        }
                    }
                }

                AddAlt(s.id)
            }
        }
    }
}

@Composable
private fun AddAlt(svc: String) {
    var open by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    if (!open) {
        OutlinedButton(onClick = { open = true }) { Text("+ أضف بديل جديد") }
        return
    }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("الاسم") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = url, onValueChange = { url = it }, label = { Text("الرابط (اختياري)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = note, onValueChange = { note = it }, label = { Text("شرح بسيط (اختياري)") }, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    CC.add(svc, name, url, note)
                    name = ""; url = ""; note = ""; open = false
                }, enabled = name.isNotBlank()) { Text("حفظ") }
                TextButton(onClick = { open = false }) { Text("إلغاء") }
            }
        }
    }
}
