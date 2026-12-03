package com.filmko.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// سجل العمليات (يتخزن في الذاكرة لآخر 200 سطر)
object QuickLog {
    val lines = MutableStateFlow<List<String>>(emptyList())
    fun add(s: String) {
        val t = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        lines.value = (lines.value + "$t  $s").takeLast(200)
    }
    fun clear() { lines.value = emptyList() }
}

// ربط كل حاجة بتوكن GitHub واحد: مستودع الفيديو + ملف التحميل + المصدر + الوضع التلقائي
object QuickSetup {
    private const val REPO_NAME = "filmko-videos"

    private fun hdr(tok: String) = mapOf("Authorization" to "Bearer $tok", "Accept" to "application/vnd.github+json")

    private fun b64(b: ByteArray) = android.util.Base64.encodeToString(b, android.util.Base64.NO_WRAP)

    private suspend fun putFile(repo: String, tok: String, path: String, text: String, msg: String): Boolean {
        val api = "https://api.github.com/repos/$repo/contents/$path"
        val cur = Http.call("GET", "$api?ref=main", hdr(tok))
        val sha = if (cur.code == 200) {
            try { JSONObject(cur.body).optString("sha") } catch (e: Exception) { "" }
        } else ""
        val body = JSONObject().put("message", msg).put("content", b64(text.toByteArray(Charsets.UTF_8))).put("branch", "main")
        if (sha.isNotBlank()) body.put("sha", sha)
        val r = Http.call("PUT", api, hdr(tok), body.toString())
        QuickLog.add("رفع $path: ${r.code}")
        return r.code == 200 || r.code == 201
    }

    /** إضافة مستودع فيديو بديل: فحص مسبق، تجهيز تلقائي، وتراجع كامل لو فشلت أي خطوة. */
    suspend fun addAlt(token: String): String = JobProvision.run(token)

    @Suppress("unused")
    private suspend fun addAltOld(token: String): String {
        val tok = token.trim()
        if (tok.isBlank()) return "✗ الصق التوكن الأول"
        if (Repo.auth.currentUser?.email == null) return "✗ لازم تدخل كأدمن الأول (مش مسجّل دخول دلوقتي)"
        val u = Http.call("GET", "https://api.github.com/user", hdr(tok))
        if (u.code == -1) return "✗ مفيش اتصال كفاية"
        if (u.code != 200) return "✗ التوكن غلط أو منتهي"
        if (u.scopes.isNotBlank() && !(u.scopes.contains("repo") && u.scopes.contains("workflow"))) return "✗ التوكن ناقص صلاحيات: لازم repo + workflow"
        val login = try { JSONObject(u.body).optString("login") } catch (e: Exception) { "" }
        if (login.isBlank()) return "✗ تعذر قراءة اسم الحساب"
        if (Sources.items(Sources.VIDEO).any { it.extra["repo"]?.startsWith("$login/") == true || it.key == tok }) return "✗ الحساب ده متضاف قبل كده"
        val pub = Integ.get(Integ.ENC).x("pub")
        if (pub.isBlank()) return "✗ التشفير مش مفعّل على الأساسي. فعّله الأول عشان البديل ينشر مشفّر"
        val repo = "$login/$REPO_NAME"
        val rr = Http.call("GET", "https://api.github.com/repos/$repo", hdr(tok))
        if (rr.code == 404) {
            val body = JSONObject().put("name", REPO_NAME).put("private", false).put("auto_init", true).put("description", "filmko videos")
            if (Http.call("POST", "https://api.github.com/user/repos", hdr(tok), body.toString()).code != 201) return "✗ تعذر إنشاء المستودع"
            delay(3000)
        } else if (rr.code != 200) return "✗ تعذر الوصول للمستودع (${rr.code})"
        val yml = try { Repo.appCtx.assets.open("fetch.yml").bufferedReader().use { it.readText() } } catch (e: Exception) { return "✗ fetch.yml غير موجود داخل التطبيق" }
        val pem = "-----BEGIN PUBLIC KEY-----\n" + pub.chunked(64).joinToString("\n") + "\n-----END PUBLIC KEY-----\n"
        if (!putFile(repo, tok, ".github/workflows/fetch.yml", yml, "filmko: fetch workflow")) return "✗ تعذر رفع fetch.yml"
        if (!putFile(repo, tok, "flk-pub.pem", pem, "filmko: public key")) return "✗ تعذر رفع مفتاح التشفير العام"
        val wf = Http.call("GET", "https://api.github.com/repos/$repo/actions/workflows/fetch.yml", hdr(tok))
        if (wf.code != 200) return "✗ المستودع اتجهز بس الـworkflow لسه مش ظاهر. جرّب بعد دقيقة"
        val added = try { Sources.add(Sources.VIDEO, login, tok, mapOf("repo" to repo)) } catch (e: Exception) {
            return "✗ " + friendlyErr(e)
        }
        // تحقق نهائي: المصدر اتحفظ فعلًا، وإلا نتراجع
        val ok = Sources.items(Sources.VIDEO).any { it.id == added.id }
        if (!ok) { try { Sources.remove(Sources.VIDEO, added.id) } catch (_: Exception) {}; return "✗ اتراجع: المصدر ما اتحفظش" }
        return "✓ اتضاف مستودع بديل: $repo (مجهّز ومشفّر)"
    }

    suspend fun run(token: String): String {
        val tok = token.trim()
        if (tok.isBlank()) return "✗ الصق التوكن الأول"
        QuickLog.add("فحص التوكن…")
        val u = Http.call("GET", "https://api.github.com/user", hdr(tok))
        if (u.code == -1) return "✗ لا يوجد اتصال بالإنترنت"
        if (u.code != 200) return "✗ التوكن غلط أو منتهي"
        if (u.scopes.isNotBlank() && !(u.scopes.contains("repo") && u.scopes.contains("workflow"))) {
            return "✗ التوكن ناقص صلاحيات: لازم repo + workflow"
        }
        val login = try { JSONObject(u.body).optString("login") } catch (e: Exception) { "" }
        if (login.isBlank()) return "✗ تعذر قراءة اسم الحساب"
        val repo = "$login/$REPO_NAME"
        QuickLog.add("الحساب: $login")

        val rr = Http.call("GET", "https://api.github.com/repos/$repo", hdr(tok))
        if (rr.code == 404) {
            QuickLog.add("إنشاء مستودع الفيديو $REPO_NAME…")
            val body = JSONObject().put("name", REPO_NAME).put("private", false).put("auto_init", true)
                .put("description", "filmko videos")
            val c = Http.call("POST", "https://api.github.com/user/repos", hdr(tok), body.toString())
            if (c.code != 201) return "✗ تعذر إنشاء المستودع (${c.code})"
            delay(3000)
        } else if (rr.code != 200) {
            return "✗ تعذر الوصول للمستودع (${rr.code})"
        } else {
            QuickLog.add("المستودع موجود")
        }

        val yml = try {
            Repo.appCtx.assets.open("fetch.yml").bufferedReader().use { it.readText() }
        } catch (e: Exception) {
            return "✗ ملف fetch.yml غير موجود داخل التطبيق"
        }
        if (!putFile(repo, tok, ".github/workflows/fetch.yml", yml, "filmko: fetch workflow")) {
            return "✗ تعذر رفع fetch.yml (التوكن لازم فيه workflow)"
        }

        val extra = mapOf("repo" to repo)
        Integ.save(Integ.VIDLINK, Integ.Cfg(tok, true, extra))
        val items = Sources.items(Sources.VIDEO)
        if (items.isEmpty()) {
            Sources.add(Sources.VIDEO, login, tok, extra)
        } else {
            val f = items.first()
            Sources.update(Sources.VIDEO, f.copy(key = tok, extra = f.extra + extra, enabled = true))
        }
        Integ.save(Integ.PILOT, Integ.defaultPilot())
        QuickLog.add("اتحفظت الإعدادات وتم تشغيل الوضع التلقائي")

        var res = ""
        for (i in 1..5) {
            res = VidLink.test(Integ.Cfg(tok, true, extra))
            if (res.startsWith("✓")) break
            delay(3000)
        }
        QuickLog.add(res)
        if (!res.startsWith("✓")) return res
        QuickLog.add("تفعيل تشفير الفيديو (AES-256)…")
        val enc = try { FlkAdmin.setup() } catch (e: Exception) { "✗ " + (e.message ?: "خطأ") }
        QuickLog.add(enc)
        return "✓ تم الربط. مستودع الفيديو: $repo\n" + enc
    }
}

@Composable
fun QuickTab() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var tok by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    val log by QuickLog.lines.collectAsState()
    val pilotBusy by AutoPilot.busy.collectAsState()

    LaunchedEffect(Unit) {
        Integ.loadAll()
        Sources.loadAll()
        AutoPilot.start()
    }

    // أول ما التوكن يتلصق (أو يتكتب بالكامل) يبدأ الربط والتشفير لوحده
    LaunchedEffect(tok) {
        val t = tok.trim()
        val looksOk = (t.startsWith("ghp_") && t.length >= 40) || (t.startsWith("github_pat_") && t.length >= 60)
        if (!looksOk || busy) return@LaunchedEffect
        delay(900)
        if (tok.trim() != t || busy) return@LaunchedEffect
        if (Integ.get(Integ.VIDLINK).key == t && FlkAdmin.enabled()) {
            msg = "✓ مربوط ومفعّل بالفعل"
            return@LaunchedEffect
        }
        busy = true; msg = "جاري الربط والتشفير تلقائيًا…"
        msg = try { QuickSetup.run(t) } catch (e: Exception) { "✗ " + (e.message ?: "خطأ") }
        QuickLog.add(msg)
        busy = false
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("النشر التلقائي" + if (pilotBusy) "  • يعمل الآن…" else "", fontWeight = FontWeight.Bold, fontSize = 19.sp)
        Text(
            "توكن GitHub واحد بس. الزر بينشئ مستودع الفيديو ويرفع ملف التحميل ويربط كل حاجة ويشغّل الوضع التلقائي. " +
                "التحميل بيتم من روابط مباشرة (http/https) لملفات الفيديو بتاعتك.",
            color = C.Muted, fontSize = 12.sp
        )
        OutlinedButton(
            onClick = {
                ctx.startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/settings/tokens/new?scopes=repo,workflow&description=filmko"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text("اعمل توكن (repo + workflow)") }
        OutlinedTextField(
            value = tok, onValueChange = { tok = it }, singleLine = true,
            label = { Text("توكن GitHub") },
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(onClick = { tok = ctx.clipText().trim() }) { Text("لصق") }
            Button(
                enabled = !busy,
                onClick = {
                    busy = true; msg = "جاري الربط…"
                    scope.launch {
                        msg = try { QuickSetup.run(tok) } catch (e: Exception) { "✗ " + (e.message ?: "خطأ") }
                        QuickLog.add(msg)
                        busy = false
                    }
                },
                modifier = Modifier.weight(1f)
            ) { Text(if (busy) "…" else "ربط وتشغيل كل حاجة") }
        }
        if (msg.isNotBlank()) Text(msg, fontSize = 13.sp)

        Text("الدومينات وروابط الـ QR اتنقلت لقسم (المحتوى ← QR).", color = C.Muted, fontSize = 12.sp)

        HorizontalDivider(color = C.Border)
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("السجل", fontWeight = FontWeight.Bold, fontSize = 16.sp, modifier = Modifier.weight(1f))
            OutlinedButton(onClick = {
                (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                    .setPrimaryClip(ClipData.newPlainText("log", log.joinToString("\n")))
                ctx.toast("اتنسخ السجل")
            }) { Text("نسخ") }
            OutlinedButton(onClick = { QuickLog.clear() }, modifier = Modifier.padding(start = 6.dp)) { Text("مسح") }
        }
        if (log.isEmpty()) Text("لا يوجد سجل بعد", color = C.Muted, fontSize = 12.sp)
        else log.asReversed().forEach { Text(it, fontSize = 11.sp, color = C.Muted) }
    }
}
