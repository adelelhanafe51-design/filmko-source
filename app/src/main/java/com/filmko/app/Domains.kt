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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// دومين مسجّل: كل دومين له موقع صغير خاص بيه على GitHub Pages (مستودع مستقل).
// ده بيخلي أكتر من دومين يشتغلوا في نفس الوقت، فالدومين القديم يفضل شغال حتى لو غيرت الجديد أو التوكن.
data class Dom(
    val host: String,
    val owner: String,
    val repo: String,
    val added: Long,
    val ok: Boolean,
    val checked: Long
)

object Domains {
    private fun cfg(): Map<String, Any?> = Repo.appCfg.value

    fun list(): List<Dom> = (cfg()["domains"] as? List<*>).orEmpty().mapNotNull { m ->
        val x = m as? Map<*, *> ?: return@mapNotNull null
        val h = x["host"]?.toString().orEmpty()
        if (h.isBlank()) null else Dom(
            h, x["owner"]?.toString().orEmpty(), x["repo"]?.toString().orEmpty(),
            (x["added"] as? Number)?.toLong() ?: 0L, x["ok"] == true, (x["checked"] as? Number)?.toLong() ?: 0L
        )
    }

    fun active(): String = (cfg()["domainActive"] as? String).orEmpty().trim().lowercase()

    // الدومين المعتمد للـ QR، بس لو متأكد إنه شغال. غير كده يرجّع null والـ QR يرجع للرابط الأساسي (ما يتكسرش أبدًا)
    fun activeBase(): String? {
        val a = active()
        if (a.isBlank()) return null
        val d = list().firstOrNull { it.host == a } ?: return null
        return if (d.ok) "https://${d.host}" else null
    }

    fun log(): List<String> = (cfg()["domainLog"] as? List<*>).orEmpty().map { it.toString() }

    private fun toMap(d: Dom): Map<String, Any> = mapOf(
        "host" to d.host, "owner" to d.owner, "repo" to d.repo,
        "added" to d.added, "ok" to d.ok, "checked" to d.checked
    )

    private suspend fun save(list: List<Dom>, active: String, line: String?) {
        val logs = if (line.isNullOrBlank()) log() else {
            val t = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())
            (log() + "$t  $line").takeLast(60)
        }
        val data = mapOf<String, Any>(
            "domains" to list.map { toMap(it) },
            "domainActive" to active,
            "domainLog" to logs
        )
        Repo.db.collection("config").document("app").set(data, SetOptions.merge()).await()
    }

    fun normalize(s: String): String {
        var h = s.trim().lowercase().removePrefix("https://").removePrefix("http://")
        h = h.substringBefore('/').substringBefore('?').substringBefore(':')
        return h.trim('.')
    }

    fun valid(h: String): Boolean =
        Regex("^([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,}$").matches(h) && h.length <= 253 && !h.endsWith("github.io")

    // دومين رئيسي (apex) ولا فرعي: بيحدد نوع إعداد الـ DNS
    fun isApex(h: String): Boolean {
        val p = h.split('.')
        val sld = setOf("com", "co", "net", "org", "gov", "edu", "ac")
        val base = if (p.size >= 3 && p[p.size - 2] in sld && p.last().length == 2) 3 else 2
        return p.size <= base
    }

    fun dnsHelp(d: Dom): String =
        if (isApex(d.host))
            "في إعدادات الـ DNS للدومين ${d.host} ضيف 4 سجلات من نوع A بالقيم:\n185.199.108.153\n185.199.109.153\n185.199.110.153\n185.199.111.153"
        else
            "في إعدادات الـ DNS ضيف سجل CNAME: الاسم ${d.host.substringBefore('.')} والقيمة ${d.owner.lowercase()}.github.io"

    // السجلات بالشكل اللي بتتحط في موقع الدومين: النوع | الاسم | القيمة (كل سطر سجل)
    fun dnsRecordsText(d: Dom): String =
        if (isApex(d.host)) listOf("185.199.108.153", "185.199.109.153", "185.199.110.153", "185.199.111.153")
            .joinToString("\n") { "A | @ | $it" }
        else "CNAME | ${d.host.substringBefore('.')} | ${d.owner.lowercase()}.github.io"

    private fun hdr(tok: String) = mapOf("Authorization" to "Bearer $tok", "Accept" to "application/vnd.github+json")

    private fun b64(b: ByteArray) = android.util.Base64.encodeToString(b, android.util.Base64.NO_WRAP)

    private suspend fun putFile(repo: String, tok: String, path: String, text: String): Boolean {
        val api = "https://api.github.com/repos/$repo/contents/$path"
        repeat(5) { i ->
            val cur = Http.call("GET", "$api?ref=main", hdr(tok))
            val sha = if (cur.code == 200) try { JSONObject(cur.body).optString("sha") } catch (e: Exception) { "" } else ""
            val body = JSONObject().put("message", "filmko: $path").put("content", b64(text.toByteArray(Charsets.UTF_8))).put("branch", "main")
            if (sha.isNotBlank()) body.put("sha", sha)
            val r = Http.call("PUT", api, hdr(tok), body.toString())
            QuickLog.add("رفع $path: ${r.code}")
            if (r.code == 200 || r.code == 201) return true
            if (i < 4) delay(1500)   // المستودع الجديد ممكن ياخد ثواني لحد ما يجهز
        }
        return false
    }

    private fun apkUrl(): String {
        val c = (cfg()["apkUrl"] as? String).orEmpty().trim()
        val b = Share.baseSite()
        return if (c.isNotBlank()) c else if (b.isNotBlank()) "$b/filmko.apk" else ""   // فاضي = الصفحة تنزّل من نفس موقعها
    }

    // صفحة التحميل لدومين معيّن: الرابط المعتمد ثم نفس الموقع ثم مرايا (باقي الدومينات + الرابط الأساسي)
    private fun buildPage(host: String): String? {
        val page = try {
            Repo.appCtx.assets.open("site_get.html").bufferedReader().use { it.readText() }
        } catch (e: Exception) { return null }
        val mirrors = (list().filter { it.host != host }.map { "https://${it.host}" } + listOf(Share.baseSite()))
            .filter { it.isNotBlank() }.distinct()
        return page
            .replace("const APK_PRIMARY = \"\";", "const APK_PRIMARY = ${JSONObject.quote(apkUrl())};")
            .replace("const APK_EXTRA = [];", "const APK_EXTRA = ${org.json.JSONArray(((cfg()["apkUrls"] as? List<*>).orEmpty()).map { it.toString() })};")
            .replace("const MIRRORS = [];", "const MIRRORS = ${org.json.JSONArray(mirrors)};")
    }

    // تحديث تلقائي: أي دومين صفحته قديمة أو الإعدادات اتغيرت (رابط APK، دومين جديد…) يتحدّث لوحده.
    // بنرفع بس لو المحتوى اتغيّر (بصمة محفوظة)، فمفيش commits فاضية.
    suspend fun refreshAll(tok: String): Int {
        if (tok.isBlank()) return 0
        val old = (cfg()["pageHashes"] as? Map<*, *>).orEmpty()
        val now = HashMap<String, Any>()
        var n = 0
        for (d in list()) {
            val html = buildPage(d.host) ?: continue
            val h = html.hashCode().toString()
            now[d.host] = h
            if (old[d.host]?.toString() == h) continue
            val full = "${d.owner}/${d.repo}"
            if (putFile(full, tok, "get.html", html) && putFile(full, tok, "index.html", html)) n++ else now.remove(d.host)
        }
        if (now != old) Repo.db.collection("config").document("app").set(mapOf<String, Any>("pageHashes" to now), SetOptions.merge()).await()
        if (n > 0) QuickLog.add("تحديث صفحات الدومينات: $n")
        return n
    }

    // إضافة دومين: ينشئ موقعه الخاص ويفعّل Pages. بعدها لازم تضبط الـ DNS عند مزوّد الدومين
    suspend fun add(raw: String, tok: String): String {
        val host = normalize(raw)
        if (!valid(host)) return "✗ اسم الدومين غير صحيح (مثال: go.example.com)"
        if (list().any { it.host == host }) return "✗ الدومين ده موجود في السجل"
        if (tok.isBlank()) return "✗ اربط توكن GitHub الأول (الزر اللي فوق)"
        val h = hdr(tok)
        val u = Http.call("GET", "https://api.github.com/user", h)
        if (u.code == -1) return "✗ لا يوجد اتصال بالإنترنت"
        if (u.code != 200) return "✗ التوكن غلط أو منتهي (${u.code})"
        val owner = try { JSONObject(u.body).optString("login") } catch (e: Exception) { "" }
        if (owner.isBlank()) return "✗ تعذر قراءة اسم الحساب"
        val name = "filmko-site-" + host.replace('.', '-').take(60)
        val full = "$owner/$name"

        QuickLog.add("دومين $host: تجهيز الموقع $name…")
        val rr = Http.call("GET", "https://api.github.com/repos/$full", h)
        if (rr.code == 404) {
            val body = JSONObject().put("name", name).put("private", false).put("auto_init", true).put("description", "filmko site $host")
            val c = Http.call("POST", "https://api.github.com/user/repos", h, body.toString())
            QuickLog.add("إنشاء المستودع: ${c.code}")
            if (c.code != 201) return "✗ تعذر إنشاء مستودع الموقع (${c.code})"
        } else if (rr.code != 200) return "✗ تعذر فحص المستودع (${rr.code})"

        val fixed = buildPage(host) ?: return "✗ ملف الصفحة غير موجود داخل التطبيق"
        if (!putFile(full, tok, "get.html", fixed)) return "✗ تعذر رفع صفحة الدومين"
        if (!putFile(full, tok, "index.html", fixed)) return "✗ تعذر رفع index.html"
        if (!putFile(full, tok, "CNAME", host)) return "✗ تعذر رفع ملف CNAME"

        val src = JSONObject().put("branch", "main").put("path", "/")
        val p1 = Http.call("POST", "https://api.github.com/repos/$full/pages", h, JSONObject().put("source", src).toString())
        QuickLog.add("تفعيل Pages: ${p1.code}")
        val p2 = Http.call("PUT", "https://api.github.com/repos/$full/pages", h, JSONObject().put("cname", host).put("source", src).toString())
        QuickLog.add("ربط الدومين بـ Pages: ${p2.code}")

        val d = Dom(host, owner, name, System.currentTimeMillis(), false, 0L)
        save(list() + d, active(), "إضافة دومين $host (مستودع $full)")
        return "✓ اتجهز موقع $host.\n" + dnsHelp(d) + "\nبعد ما تضبط الـ DNS اضغط «تحقق». ممكن ياخد من دقايق لحد ساعة."
    }

    // ربط كامل بضغطة واحدة: يضيف الدومين لو مش موجود، يجهّز موقعه، يستنى الـ DNS ويتحقق منه، ويعتمده للـ QR.
    // لو الـ DNS لسه مش جاهز بيكمل يتحقق تلقائيًا لحد ~4 دقايق، ولو لسه بعدها بيوضّح اللي ناقص بدون ما يمسح حاجة.
    suspend fun connect(raw: String, tok: String, onStep: (String) -> Unit = {}): String {
        val host = normalize(raw)
        if (!valid(host)) return "✗ اسم الدومين غير صحيح (مثال: go.example.com)"
        if (tok.isBlank()) return "✗ اربط توكن GitHub الأول"
        if (list().none { it.host == host }) {
            onStep("تجهيز موقع $host…")
            val a = add(host, tok)
            if (!a.startsWith("✓")) return a
        }
        val attempts = 12
        for (i in 1..attempts) {
            onStep("التحقق ${i}/$attempts…")
            check(host, tok)
            if (list().firstOrNull { it.host == host }?.ok == true) break
            if (i < attempts) delay(20_000L)
        }
        val d = list().firstOrNull { it.host == host } ?: return "✗ الدومين اتشال من السجل"
        if (!d.ok) {
            return "… $host لسه مش شغال. الـ DNS محتاج وقت (ممكن ساعة).\n" + dnsHelp(d) +
                "\nاضغط «تحقق وربط» تاني بعد شوية. مفيش حاجة هتتمسح."
        }
        setActive(host)
        refreshAll(tok)
        return "✓ $host اتربط واتعتمد للـ QR الجديد."
    }

    // فحص: هل الدومين بيفتح صفحة فيلمكو فعلًا على https؟
    suspend fun check(host: String, tok: String): String {
        val d = list().firstOrNull { it.host == host } ?: return "✗ الدومين مش في السجل"
        val r = Http.call("GET", "https://$host/get.html")
        val good = r.code == 200 && r.body.contains("filmko")
        if (good && !d.ok && tok.isNotBlank()) {
            // نفعّل إجبار https بمجرد ما الشهادة تجهز (لو فشل مش مشكلة)
            val rr = Http.call("PUT", "https://api.github.com/repos/${d.owner}/${d.repo}/pages", hdr(tok), JSONObject().put("https_enforced", true).toString())
            QuickLog.add("إجبار https: ${rr.code}")
        }
        val msg = when {
            good -> "✓ $host شغال"
            r.code == -1 -> {
                val h = Http.call("GET", "http://$host/get.html")
                if (h.code == 200 && h.body.contains("filmko")) "… $host شغال على http والشهادة لسه بتتجهز" else "✗ $host لسه مش بيفتح (الـ DNS محتاج وقت أو مش مضبوط)"
            }
            else -> "✗ $host رد بكود ${r.code} (الـ DNS غالبًا مش مضبوط أو لسه بيتحدث)"
        }
        if (good != d.ok) {
            save(list().map { if (it.host == host) it.copy(ok = good, checked = System.currentTimeMillis()) else it }, active(), msg)
        }
        QuickLog.add(msg)
        return msg
    }

    // اعتماد دومين للـ QR الجديد. الـ QR القديم المطبوع/المحفوظ بيفضل شغال على دومينه القديم
    suspend fun setActive(host: String): String {
        if (host.isNotBlank()) {
            val d = list().firstOrNull { it.host == host } ?: return "✗ الدومين مش في السجل"
            if (!d.ok) return "✗ اضغط «تحقق» الأول. الدومين لازم يكون شغال قبل ما يتعتمد للـ QR"
        }
        save(list(), host, if (host.isBlank()) "رجوع للرابط الأساسي في الـ QR" else "اعتماد $host للـ QR الجديد")
        return if (host.isBlank()) "✓ الـ QR الجديد بيستخدم الرابط الأساسي" else "✓ الـ QR الجديد بيستخدم $host"
    }

    // حذف من السجل فقط: موقع الدومين على GitHub بيفضل، فالـ QR القديم يفضل شغال
    suspend fun remove(host: String): String {
        val nl = list().filterNot { it.host == host }
        save(nl, if (active() == host) "" else active(), "حذف $host من السجل (الموقع على GitHub لسه موجود)")
        return "✓ اتشال $host من السجل"
    }
}

@Composable
fun DomainsPanel(savedToken: String) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val cfg by Repo.appCfg.collectAsState()
    var input by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    val doms = remember(cfg) { Domains.list() }
    val act = remember(cfg) { Domains.active() }
    val logs = remember(cfg) { Domains.log() }

    // نعيد فحص الدومينات أول ما اللوحة تتفتح عشان الحالة تفضل صادقة (الـ QR مش بيستخدم دومين وقع)
    LaunchedEffect(Unit) {
        for (d in Domains.list()) {
            try { Domains.check(d.host, savedToken) } catch (e: Exception) { }
        }
        try { Domains.refreshAll(savedToken) } catch (e: Exception) { }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        HorizontalDivider(color = C.Border)
        Text("الدومين وروابط الـ QR", fontWeight = FontWeight.Bold, fontSize = 17.sp)
        Text(
            "ضيف دومين رئيسي أو فرعي. كل دومين له موقعه الخاص، فالدومين القديم يفضل شغال حتى لو غيرت الدومين أو التوكن. " +
                "لو مفيش دومين معتمد، الـ QR بيفضل على الرابط الأساسي زي ما هو.",
            color = C.Muted, fontSize = 12.sp
        )

        // الربط الحالي
        // تحديث دوري: الحالة دي بتتقرا من إعدادات مش مراقَبة، فبنعيد الرسم كل 3 ثواني عشان ما تفضلش قديمة
        var statusTick by androidx.compose.runtime.remember { androidx.compose.runtime.mutableIntStateOf(0) }
        androidx.compose.runtime.LaunchedEffect(Unit) { var last = ""; while (true) { kotlinx.coroutines.delay(5000L); val now = Integ.get(Integ.VIDLINK).let { it.key.hashCode().toString() + it.extra.toString() }; if (now != last) { last = now; statusTick++ } } }
        @Suppress("UNUSED_EXPRESSION") statusTick
        val vl = Integ.get(Integ.VIDLINK)
        val repo = vl.extra["repo"].orEmpty()
        Column(
            Modifier.fillMaxWidth().background(C.Card, RoundedCornerShape(12.dp)).border(1.dp, C.Border, RoundedCornerShape(12.dp)).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text("أدوات الربط الحالية", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            // فحص حي للتوكن: مش بنعرض ✓ إلا لو GitHub قبل التوكن فعلًا
            var live by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf("") }
            val liveScope = androidx.compose.runtime.rememberCoroutineScope()
            androidx.compose.runtime.LaunchedEffect(vl.key, vl.enabled) {
                live = if (vl.key.isBlank()) "none" else {
                    val r = Http.call("GET", "https://api.github.com/user", mapOf("Authorization" to "Bearer ${vl.key.trim()}", "Accept" to "application/vnd.github+json"))
                    when {
                        r.code == 200 -> "ok:" + (try { org.json.JSONObject(r.body).optString("login") } catch (_: Exception) { "" })
                        r.code == -1 -> "offline"
                        else -> "bad"
                    }
                }
            }
            val liveOk = live.startsWith("ok:")
            Text("• حساب GitHub والتوكن: " + when {
                live == "" -> "جاري الفحص…"
                live == "none" -> "غير مربوط"
                liveOk -> "مربوط ✓ (حساب " + live.removePrefix("ok:") + ")"
                live == "offline" -> "لا يوجد اتصال للفحص"
                else -> "التوكن المحفوظ مش شغال ✗"
            }, fontSize = 12.sp)
            if (liveOk && repo.isNotBlank()) Text("• مستودع الفيديو: $repo", fontSize = 12.sp)
            if (live != "none" && live != "") OutlinedButton(onClick = {
                liveScope.launch { try { Integ.save(Integ.VIDLINK, Integ.Cfg("", false, emptyMap())); live = "none" } catch (_: Exception) {} }
            }, modifier = Modifier.fillMaxWidth()) { Text("إلغاء ربط GitHub (يمسح التوكن المحفوظ من التطبيق)") }
            Text("• تشفير الفيديو: " + if (FlkAdmin.enabled()) "شغال ✓" else "غير مفعّل", fontSize = 12.sp)
            Text("• الرابط الأساسي للـ QR: " + Share.baseSite().ifBlank { "غير محدد" }, fontSize = 12.sp)
            Text("• رابط الـ QR الجديد دلوقتي: " + Share.postLink("ID").ifBlank { "غير متاح" }, fontSize = 12.sp, color = C.Soft)
            var encMsg by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf("") }
            var encBusy by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
            val encScope = androidx.compose.runtime.rememberCoroutineScope()
            if (!FlkAdmin.enabled()) OutlinedButton(enabled = !encBusy && liveOk, onClick = {
                encBusy = true; encMsg = "جاري التفعيل…"
                encScope.launch { encMsg = try { FlkAdmin.setup() } catch (e: Exception) { "✗ " + e.message.orEmpty().take(80) }; encBusy = false }
            }, modifier = Modifier.fillMaxWidth()) { Text("تفعيل تشفير الفيديو (محتاج توكن repo + workflow)") }
            if (encMsg.isNotBlank()) Text(encMsg, fontSize = 12.sp, color = if (encMsg.startsWith("✗")) C.Red else C.Soft)
        }

        // إضافة / تغيير دومين
        OutlinedTextField(
            value = input, onValueChange = { input = it }, singleLine = true,
            label = { Text("دومين (مثال: go.example.com)") },
            modifier = Modifier.fillMaxWidth()
        )
        Button(
            enabled = !busy && input.isNotBlank(),
            onClick = {
                busy = true; msg = "جاري الربط… ممكن ياخد دقايق"
                scope.launch {
                    msg = try { Domains.connect(input, savedToken) { s -> msg = s } } catch (e: Exception) { "✗ " + (e.message ?: "خطأ") }
                    QuickLog.add(msg.lineSequence().first())
                    if (msg.startsWith("✓")) input = ""
                    busy = false
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text("تحقق وربط تلقائي") }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(onClick = { input = ctx.clipText().trim() }) { Text("لصق") }
            Button(
                enabled = !busy && input.isNotBlank(),
                onClick = {
                    busy = true; msg = "جاري التجهيز…"
                    scope.launch {
                        msg = try { Domains.add(input, savedToken) } catch (e: Exception) { "✗ " + (e.message ?: "خطأ") }
                        QuickLog.add(msg.lineSequence().first())
                        if (msg.startsWith("✓")) input = ""
                        busy = false
                    }
                },
                modifier = Modifier.weight(1f)
            ) { Text(if (busy) "…" else "إضافة دومين جديد") }
        }
        Text("لتغيير الدومين: ضيف الجديد واعتمده. القديم بيفضل في السجل وشغال.", color = C.Muted, fontSize = 11.sp)
        if (msg.isNotBlank()) Text(msg, fontSize = 12.sp)

        // سجل الدومينات
        if (doms.isEmpty()) Text("مفيش دومينات مضافة. الـ QR على الرابط الأساسي.", color = C.Muted, fontSize = 12.sp)
        doms.forEach { d ->
            val isAct = d.host == act
            Column(
                Modifier.fillMaxWidth().background(C.Card, RoundedCornerShape(12.dp)).border(1.dp, if (isAct) C.Soft else C.Border, RoundedCornerShape(12.dp)).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(d.host, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Text(
                    (if (d.ok) "شغال ✓" else "لسه مش شغال") + (if (isAct) "  •  معتمد للـ QR الجديد" else if (d.ok) "  •  قديم/احتياطي" else ""),
                    fontSize = 12.sp, color = C.Muted
                )
                if (!d.ok) {
                    Text("السجلات اللي تضيفها في موقع الدومين:", fontSize = 12.sp, color = C.Soft)
                    Text(Domains.dnsRecordsText(d), fontSize = 12.sp, color = C.Soft)
                    OutlinedButton(enabled = !busy, onClick = {
                        copyDns(ctx, Domains.dnsRecordsText(d))
                        msg = "✓ اتنسخت السجلات. الصقها في موقع الدومين، وبعدين اضغط «تحقق وتفعيل»."
                    }) { Text("نسخ السجلات", fontSize = 12.sp) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(enabled = !busy, onClick = {
                        busy = true
                        scope.launch {
                            msg = try { if (d.ok) Domains.check(d.host, savedToken) else Domains.connect(d.host, savedToken) { st -> msg = st } }
                                catch (e: Exception) { "✗ " + (e.message ?: "خطأ") }
                            busy = false
                        }
                    }) { Text(if (d.ok) "تحقق" else "تحقق وتفعيل", fontSize = 12.sp) }
                    if (isAct) {
                        OutlinedButton(enabled = !busy, onClick = {
                            busy = true
                            scope.launch { msg = try { Domains.setActive("") } catch (e: Exception) { "✗ تعذر الحفظ" }; busy = false }
                        }) { Text("إلغاء الاعتماد", fontSize = 12.sp) }
                    } else {
                        OutlinedButton(enabled = !busy, onClick = {
                            busy = true
                            scope.launch { msg = try { Domains.setActive(d.host) } catch (e: Exception) { "✗ تعذر الحفظ" }; busy = false }
                        }) { Text("اعتماد للـ QR", fontSize = 12.sp) }
                    }
                    OutlinedButton(enabled = !busy, onClick = {
                        busy = true
                        scope.launch { msg = try { Domains.remove(d.host) } catch (e: Exception) { "✗ تعذر الحذف" }; busy = false }
                    }) { Text("حذف", fontSize = 12.sp) }
                }
            }
        }

        if (logs.isNotEmpty()) {
            Text("سجل الدومينات", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            logs.asReversed().take(15).forEach { Text(it, fontSize = 11.sp, color = C.Muted) }
        }
    }
}

// نسخ السجلات للحافظة
private fun copyDns(ctx: android.content.Context, text: String) {
    (ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
        .setPrimaryClip(android.content.ClipData.newPlainText("dns", text))
}
