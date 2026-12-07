package com.filmko.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * المصادر: خانة توكن واحدة وزر «تحقق وأضف».
 *
 * النوع بيتعرف من التوكن نفسه بفحص حقيقي على الـAPI، ومش من شكل التوكن — توكن GitHub الكلاسيكي
 * وتوكن Cloudflare الاتنين 40 حرف، فالشكل مش بيفرّق. الاسم والمستودع و account id بيتجيبوا من رد
 * نفس الفحص، مش مكتوبين بالإيد.
 *
 * مكان الحفظ:
 *  - GitHub و Hugging Face → secrets/exttargets، وهو نفس المستند اللي الـworkflow بيقراه فعلاً.
 *  - Cloudflare والسيرفر → secrets/infra، مستند جديد. الـworkflow الحالي مش بيقراه،
 *    فإضافة صف هناك مش بتلمس أي نشر شغال.
 */
object Accts {

    const val DOC = "infra"
    const val PATH = "secrets/infra"

    class Row(val kind: String, val name: String, val cred: String, val base: String) {
        fun masked(): String = when {
            cred.isBlank() -> "—"
            cred.length <= 9 -> "••••"
            else -> cred.take(4) + "…" + cred.takeLast(3)
        }
        val label: String get() = when (kind) {
            "cloudflare" -> "Cloudflare"
            "server" -> "سيرفر"
            "hf" -> "Hugging Face"
            "github" -> "GitHub"
            else -> kind
        }
    }

    val rows = MutableStateFlow<List<Row>>(emptyList())
    val busy = MutableStateFlow(false)

    // ------------------------------------------------------------ القراءة والحفظ

    private suspend fun readDoc(): Map<String, Any?>? {
        val d = withTimeoutOrNull(20_000L) { Repo.db.collection("secrets").document(DOC).get().await() } ?: return null
        if (!d.exists()) return null
        return d.data
    }

    private fun parse(raw: Map<String, Any?>?): List<Row> {
        if (raw == null) return emptyList()
        val m = Seal.open(PATH, raw)
        if (raw["_c"] != null && m.size == 1) return emptyList()
        val payload = (m["_p"] as? String).orEmpty()
        if (payload.isBlank()) return emptyList()
        val arr = try { JSONObject(payload).optJSONArray("rows") } catch (_: Exception) { null } ?: return emptyList()
        val out = ArrayList<Row>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(Row(o.optString("kind"), o.optString("name"), o.optString("cred"), o.optString("base")))
        }
        return out
    }

    suspend fun load(): List<Row> {
        busy.value = true
        try {
            val list = try { parse(readDoc()) } catch (_: Exception) { emptyList() }
            rows.value = list
            return list
        } finally { busy.value = false }
    }

    private suspend fun save(list: List<Row>): String {
        if (Repo.auth.currentUser?.email == null) return "✗ لازم تدخل كأدمن الأول"
        for (r in list) {
            if (r.name.length !in 1..32) return "✗ الاسم لازم من 1 لـ32 حرف"
            if (!Regex("^[A-Za-z0-9_.-]+$").matches(r.name)) return "✗ الاسم: حروف إنجليزية وأرقام و_ و- و. بس"
            for (v in listOf(r.cred, r.base)) {
                if (v.contains("\n") || v.contains("\r")) return "✗ ممنوع سطر جديد في أي حقل"
            }
        }
        val arr = JSONArray()
        for (r in list) arr.put(
            JSONObject().put("kind", r.kind).put("name", r.name).put("cred", r.cred).put("base", r.base)
        )
        val payload = JSONObject().put("v", 1).put("rows", arr).toString()
        val blob = Seal.seal(PATH, mapOf("_p" to payload)) ?: return "✗ مفتاح الختم مش موجود في البناء — مفيش كتابة"
        return try {
            withTimeout(20_000L) {
                Repo.db.collection("secrets").document(DOC)
                    .set(mapOf("_c" to blob), com.google.firebase.firestore.SetOptions.merge()).await()
            }
            rows.value = list
            "✓ اتحفظ"
        } catch (e: Exception) {
            "✗ الحفظ فشل: " + (e.message ?: "").take(90).ifBlank { "مفيش رد" }
        }
    }

    suspend fun remove(name: String): String = save(rows.value.filterNot { it.name == name })

    // ------------------------------------------------------------ التحقق والإضافة

    private fun clean(s: String) = s.replace(Regex("[^A-Za-z0-9_-]"), "-").trim('-').take(32).ifBlank { "acct" }

    /** تحقق وأضف: النوع بيتعرف من رد الـAPI نفسه */
    suspend fun add(tokenIn: String, ipIn: String, sshIn: String): String = withContext(Dispatchers.IO) {
        val token = tokenIn.trim()
        val ip = ipIn.trim()
        val ssh = sshIn.trim()
        if (token.isBlank()) {
            if (ip.isBlank() || ssh.isBlank()) return@withContext "✗ حط توكن، أو IP ومفتاح SSH للسيرفر"
            if (!Regex("^[0-9a-fA-F:.]+$").matches(ip)) return@withContext "✗ الـIP مش بالشكل الصح"
            if (!ssh.contains("PRIVATE KEY")) return@withContext "✗ المفتاح لازم يكون مفتاح SSH خاص كامل (يبدأ بـ -----BEGIN ... PRIVATE KEY-----)"
            val name = clean(ip.replace(':', '-').replace('.', '-'))
            return@withContext save(rows.value + Row("server", name, ssh, ip))
        }
        if (token.length < 20) return@withContext "✗ التوكن قصير — اتأكد إنك نسخته كامل"
        if (!Regex("^[A-Za-z0-9_.:\\-]+$").matches(token)) return@withContext "✗ التوكن فيه حروف مش مسموحة (مسافة أو سطر جديد؟)"

        gh(token)?.let { return@withContext it }
        hf(token)?.let { return@withContext it }
        cf(token)?.let { return@withContext it }
        "✗ مش معروف: GitHub رفضه، Hugging Face رفضه، Cloudflare رفضه. لو التوكن صح اتأكد إنه لسه شغال ومش منتهي"
    }

    // ---- GitHub: التوكن → الحساب → مستودع فيلمكو (بيتعمل لو مش موجود) → صف في exttargets
    private suspend fun gh(token: String): String? {
        val h = mapOf("Authorization" to "Bearer $token", "Accept" to "application/vnd.github+json")
        val who = Http.call("GET", "https://api.github.com/user", h)
        if (who.code != 200) return null
        val login = try { JSONObject(who.body).optString("login") } catch (_: Exception) { "" }
        if (login.isBlank()) return null
        val repoName = "filmko-videos"
        val full = "$login/$repoName"
        var code = Http.call("GET", "https://api.github.com/repos/$full", h).code
        var created = false
        if (code == 404) {
            val body = JSONObject().put("name", repoName).put("private", false)
                .put("auto_init", true).put("description", "filmko video storage").toString()
            val c = Http.call("POST", "https://api.github.com/user/repos", h, body)
            if (c.code == 201 || c.code == 200) { created = true; code = 200 }
            else return "✗ التوكن شغال على $login بس مش قادر يعمل المستودع (${c.code}) — محتاج صلاحية repo كاملة"
        }
        if (code != 200) return "✗ GitHub قبل التوكن ($login) بس المستودع $full مش متاح (${code})"
        val rep = try { JSONObject(Http.call("GET", "https://api.github.com/repos/$full", h).body) } catch (_: Exception) { null }
        val push = rep?.optJSONObject("permissions")?.optBoolean("push", false) ?: false
        if (!push) return "✗ التوكن بيقرا $full بس مش بيكتب فيه (محتاج Contents: write)"
        if (rep?.optBoolean("private", false) == true) return "✗ المستودع $full خاص — لازم يكون عام عشان روابط التحميل تشتغل"
        val res = ExtRows.upsert("github", clean(login), token, full)
        if (!res.startsWith("✓")) return res
        return "✓ GitHub: $login — $full" + (if (created) " (اتعمل دلوقتي)" else "")
    }

    // ---- Hugging Face: التوكن → الحساب → مستودع فيلمكو → صف في exttargets
    private suspend fun hf(token: String): String? {
        val h = mapOf("Authorization" to "Bearer $token")
        val who = Http.call("GET", "https://huggingface.co/api/whoami-v2", h)
        if (who.code != 200) return null
        val j = try { JSONObject(who.body) } catch (_: Exception) { return null }
        val name = j.optString("name").ifBlank { j.optString("preferredUsername") }
        if (name.isBlank()) return null
        val repo = "filmko-videos"
        val full = "$name/$repo"
        val mk = Http.call(
            "POST", "https://huggingface.co/api/repos/create", h,
            JSONObject().put("type", "dataset").put("name", repo).put("private", false).toString()
        )
        val exists = mk.code == 200 || mk.code == 201 || mk.code == 409
        if (!exists) return "✗ Hugging Face قبل التوكن ($name) بس مش قادر يعمل المستودع (${mk.code})"
        val res = ExtRows.upsert("hf", clean(name), token, full)
        if (!res.startsWith("✓")) return res
        return "✓ Hugging Face: $name — $full" + (if (mk.code == 409) "" else " (اتعمل دلوقتي)")
    }

    // ---- Cloudflare: التوكن → الحساب و account id → secrets/infra
    private suspend fun cf(token: String): String? {
        val h = mapOf("Authorization" to "Bearer $token", "Content-Type" to "application/json")
        val v = Http.call("GET", "https://api.cloudflare.com/client/v4/user/tokens/verify", h)
        if (v.code != 200) return null
        val ok = try { JSONObject(v.body).optBoolean("success", false) } catch (_: Exception) { false }
        if (!ok) return null
        val acc = Http.call("GET", "https://api.cloudflare.com/client/v4/accounts", h)
        val j = try { JSONObject(acc.body) } catch (_: Exception) { null }
        val first = j?.optJSONArray("result")?.optJSONObject(0)
        val id = first?.optString("id").orEmpty()
        val accName = first?.optString("name").orEmpty().ifBlank { "cloudflare" }
        if (id.isBlank()) return "✗ Cloudflare قبل التوكن بس مش شايف أي حساب — التوكن محتاج صلاحية Account: Read"
        val res = save(rows.value.filterNot { it.kind == "cloudflare" && it.base == id } + Row("cloudflare", clean(accName), token, id))
        if (!res.startsWith("✓")) return res
        return "✓ Cloudflare: $accName — account $id"
    }
}

@Composable
fun SourcesTab() {
    val scope = rememberCoroutineScope()
    var token by remember { mutableStateOf("") }
    var ip by remember { mutableStateOf("") }
    var ssh by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val ext by ExtRows.rows.collectAsState()
    val inf by Accts.rows.collectAsState()
    LaunchedEffect(Unit) { try { Accts.load() } catch (_: Exception) {}; try { ExtRows.load() } catch (_: Exception) {} }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box2 {
            Text("المصادر", fontWeight = FontWeight.Bold, fontSize = 16.sp)
            Text(
                "توكن واحد لكل حساب. النوع بيتعرف من التوكن نفسه بفحص حقيقي، والاسم والمستودع بيتجيبوا من نفس التوكن.",
                fontSize = 12.sp, color = C.Muted
            )
            Field("التوكن (GitHub أو Hugging Face أو Cloudflare)", token, { token = it; msg = "" }, secret = true, ltr = true)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                BrandButton(if (busy) "بيتحقق…" else "تحقق وأضف", {
                    if (!busy) scope.launch {
                        busy = true; msg = ""
                        msg = try { Accts.add(token, "", "") } catch (e: Exception) { "✗ " + (e.message ?: "فشل").take(80) }
                        if (msg.startsWith("✓")) token = ""
                        busy = false
                    }
                }, h = 40.dp, enabled = !busy && token.isNotBlank())
                GhostButton("مسح", { token = ""; msg = "" }, h = 40.dp)
            }
            if (msg.isNotBlank()) Text(msg, fontSize = 12.sp, color = if (msg.startsWith("✓")) C.Green else C.Red)
        }

        Box2 {
            Text("سيرفر SSH", fontWeight = FontWeight.Bold, fontSize = 15.sp)
            Text("الفحص الحقيقي للسيرفر بيحصل من الـworker مش من التطبيق — هنا بيتحفظ ويتسجل بس.", fontSize = 12.sp, color = C.Muted)
            Field("IP", ip, { ip = it }, ltr = true)
            Field("مفتاح SSH", ssh, { ssh = it }, lines = 4, ltr = true)
            GhostButton("أضف السيرفر", {
                scope.launch {
                    busy = true; msg = ""
                    msg = try { Accts.add("", ip, ssh) } catch (e: Exception) { "✗ " + (e.message ?: "فشل").take(80) }
                    if (msg.startsWith("✓")) { ip = ""; ssh = "" }
                    busy = false
                }
            }, h = 38.dp, enabled = !busy && ip.isNotBlank() && ssh.isNotBlank())
            if (msg.isNotBlank()) Text(msg, fontSize = 12.sp, color = if (msg.startsWith("✓")) C.Green else C.Red)
        }

        val gh = ext.filter { it.provider == "github" || it.provider == "hf" }
        Box2 {
            Text("الحسابات المضافة", fontWeight = FontWeight.Bold, fontSize = 15.sp)
            if (gh.isEmpty() && inf.isEmpty()) Text("لسه مفيش حساب متضاف", fontSize = 12.sp, color = C.Muted)
            gh.forEach { r ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text((if (r.provider == "hf") "Hugging Face" else "GitHub") + " · " + r.name, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text(r.base + "   " + r.masked(), fontSize = 11.sp, color = C.Muted)
                    }
                    Text("حذف", fontSize = 12.sp, color = C.Red,
                        modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable {
                            scope.launch { msg = ExtRows.remove(r.name) }
                        }.padding(horizontal = 10.dp, vertical = 6.dp))
                }
            }
            inf.forEach { r ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(r.label + " · " + r.name, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text(r.base + "   " + r.masked(), fontSize = 11.sp, color = C.Muted)
                    }
                    Text("حذف", fontSize = 12.sp, color = C.Red,
                        modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable {
                            scope.launch { msg = Accts.remove(r.name) }
                        }.padding(horizontal = 10.dp, vertical = 6.dp))
                }
            }
        }
    }
}
