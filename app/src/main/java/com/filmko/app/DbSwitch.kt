package com.filmko.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec

// =====================================================================
//  تغيير قاعدة البيانات (Firebase) من جوه التطبيق بدون حذف أو إعادة تثبيت
//  - الإعداد النشط بيتحفظ على الجهاز، والتطبيق يشتغل عليه بدل إعداد google-services.json المدمج.
//  - الإدارة تحط بدائل جاهزة، تجرّبها، وتفعّلها بضغطة (التطبيق يعيد التشغيل لوحده).
//  - المستخدمين: رابط توجيه (ملف JSON موقّع) على أي استضافة. لو القاعدة وقعت، أجهزتهم تقرأ منه
//    الإعداد الجديد، تتأكد من التوقيع وتجرّبه، وتتحول لوحدها. مفيش حذف ولا تحميل تاني.
// =====================================================================
object DbSwitch {
    data class Cfg(val name: String, val apiKey: String, val appId: String, val projectId: String)

    private const val CUSTOM = "filmko-custom"
    private fun sp(c: Context) = c.getSharedPreferences("dbsw", Context.MODE_PRIVATE)
    @Volatile private var ctx: Context? = null

    fun active(c: Context): Cfg? = try {
        sp(c).getString("active", null)?.let { fromJson(JSONObject(it)) }
    } catch (_: Exception) { null }

    private fun fromJson(o: JSONObject): Cfg? {
        val k = o.optString("apiKey"); val a = o.optString("appId"); val p = o.optString("projectId")
        return if (k.isBlank() || a.isBlank() || p.isBlank()) null else Cfg(o.optString("name", p), k, a, p)
    }

    private fun toJson(c: Cfg) = JSONObject().put("name", c.name).put("apiKey", c.apiKey).put("appId", c.appId).put("projectId", c.projectId)

    /** يجهّز تطبيق Firebase المستخدم. لازم يتنادى قبل أي استخدام للقاعدة (من Repo.init). */
    fun app(c: Context): FirebaseApp {
        ctx = c.applicationContext
        val cfg = active(c) ?: return FirebaseApp.getInstance()
        return try { FirebaseApp.getInstance(CUSTOM) } catch (_: IllegalStateException) {
            try {
                FirebaseApp.initializeApp(c.applicationContext, opts(cfg), CUSTOM)
            } catch (e: Exception) {
                sp(c).edit().remove("active").apply()   // إعداد تالف: ارجع للمدمج بدل ما التطبيق يقع
                FirebaseApp.getInstance()
            }
        }
    }

    private fun opts(c: Cfg) = FirebaseOptions.Builder().setApiKey(c.apiKey).setApplicationId(c.appId).setProjectId(c.projectId).build()

    // البديل المدمج (filmko-alt): بيظهر لو الأدمن عمره ما حفظ/حذف بدائل
    private val BUILTIN_ALT = Cfg("filmko-alt", "AIzaSyBy7otFBjnLrEY0GTDBC1V2RW0GX7HdxhQ", "1:919715041787:android:74c13b64934e36d89b3b5e", "filmko-alt")

    fun alts(c: Context): List<Cfg> = try {
        val raw = sp(c).getString("alts", null)
        if (raw == null) listOf(BUILTIN_ALT) else {
        val a = JSONArray(raw)
        (0 until a.length()).mapNotNull { fromJson(a.getJSONObject(it)) } }
    } catch (_: Exception) { emptyList() }

    private fun saveAlts(c: Context, l: List<Cfg>) {
        sp(c).edit().putString("alts", JSONArray(l.map { toJson(it) }).toString()).apply()
    }

    fun addAlt(c: Context, cfg: Cfg) { saveAlts(c, alts(c).filter { it.projectId != cfg.projectId } + cfg) }
    fun removeAlt(c: Context, cfg: Cfg) { saveAlts(c, alts(c).filter { it.projectId != cfg.projectId }) }

    /** يقرأ نص google-services.json كامل (أو JSON فيه apiKey/appId/projectId) */
    fun parse(text: String, name: String): Cfg? = try {
        val o = JSONObject(text.trim())
        if (o.has("project_info")) {
            val pid = o.getJSONObject("project_info").getString("project_id")
            val cl = o.getJSONArray("client")
            var best: JSONObject? = null
            for (i in 0 until cl.length()) {
                val x = cl.getJSONObject(i)
                if (x.getJSONObject("client_info").getJSONObject("android_client_info").optString("package_name") == "com.filmko.app") best = x
            }
            val cc = best ?: cl.getJSONObject(0)
            Cfg(name.ifBlank { pid }, cc.getJSONArray("api_key").getJSONObject(0).getString("current_key"),
                cc.getJSONObject("client_info").getString("mobilesdk_app_id"), pid)
        } else fromJson(o)?.let { if (name.isNotBlank()) it.copy(name = name) else it }
    } catch (_: Exception) { null }

    /** تجربة قاعدة قبل التفعيل: دخول مجهول + قراءة config/app. يرجّع رسالة النتيجة */
    suspend fun test(c: Context, cfg: Cfg): String = withContext(Dispatchers.IO) {
        val nm = "test" + System.currentTimeMillis()
        var app: FirebaseApp? = null
        try {
            app = FirebaseApp.initializeApp(c.applicationContext, opts(cfg), nm)
            val au = FirebaseAuth.getInstance(app!!)
            withTimeout(20_000L) { au.signInAnonymously().await() }
            withTimeout(20_000L) { FirebaseFirestore.getInstance(app).collection("config").document("app").get().await() }
            "✓ القاعدة ${cfg.projectId} شغالة (الدخول المجهول والقراءة نجحوا)"
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            "✗ مفيش رد من ${cfg.projectId}: تأكد من النت ومن إنشاء Firestore"
        } catch (e: Exception) {
            val m = e.message.orEmpty()
            when {
                m.contains("ADMIN_ONLY_OPERATION", true) || m.contains("OPERATION_NOT_ALLOWED", true) -> "✗ فعّل Authentication ← Anonymous في Firebase"
                m.contains("PERMISSION_DENIED", true) -> "✗ القراءة مرفوضة: انسخ ملف firestore.rules في Rules واضغط Publish"
                m.contains("API key", true) -> "✗ مفتاح API غلط"
                else -> "✗ " + m.take(160)
            }
        } finally {
            try { app?.delete() } catch (_: Exception) {}
        }
    }

    /** تحويل تلقائي: لو القاعدة الحالية مش بترد (والنت شغال) يجرّب البدائل المضافة ويفعّل أول واحدة سليمة. مرة كل 30 دقيقة كحد أقصى. */
    suspend fun autoFailover(c: Context) = withContext(Dispatchers.IO) {
        try {
            if (alts(c).isEmpty()) return@withContext
            val now = System.currentTimeMillis()
            if (now - sp(c).getLong("fo_last", 0L) < 30 * 60_000L) return@withContext
            sp(c).edit().putLong("fo_last", now).apply()
            val net = try {
                (java.net.URL("https://www.google.com/generate_204").openConnection() as java.net.HttpURLConnection)
                    .apply { connectTimeout = 5000; readTimeout = 5000 }.responseCode in 200..399
            } catch (_: Exception) { false }
            if (!net) return@withContext   // مفيش نت: مش عطل في القاعدة
            val o = Repo.db.app.options
            val cur = Cfg("current", o.apiKey.orEmpty(), o.applicationId, o.projectId.orEmpty())
            val r = test(c, cur)
            val dead = r.startsWith("✗") && (r.contains("مفيش رد") || r.contains("UNAVAILABLE", true) || r.contains("RESOURCE_EXHAUSTED", true) || r.contains("quota", true))
            if (!dead) return@withContext
            for (a in alts(c)) {
                if (a.projectId == cur.projectId) continue
                if (test(c, a).startsWith("✓")) { sp(c).edit().putString("fo_notice", cur.projectId).apply(); SysLog.add("وقعت قاعدة البيانات ${cur.projectId} وبقت ${a.projectId} هي الأساسي"); activate(c, a); return@withContext }
            }
        } catch (_: Throwable) { }
    }

    /** يفعّل القاعدة ويعيد تشغيل التطبيق (مفيش حذف ولا تثبيت) */
    fun activate(c: Context, cfg: Cfg) {
        sp(c).edit().putString("active", toJson(cfg).toString()).putLong("switchedAt", System.currentTimeMillis()).apply()
        restart(c)
    }

    fun failNotice(c: Context): String = sp(c).getString("fo_notice", "").orEmpty()
    fun clearNotice(c: Context) { sp(c).edit().remove("fo_notice").apply() }

    fun resetToBuiltIn(c: Context) {
        sp(c).edit().remove("active").apply()
        restart(c)
    }

    private fun restart(c: Context) {
        val i = c.packageManager.getLaunchIntentForPackage(c.packageName)!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        c.startActivity(i)
        Thread { try { Thread.sleep(400) } catch (_: Exception) {}; android.os.Process.killProcess(android.os.Process.myPid()) }.start()
    }

    // ------------------------------------------------ دخول الطوارئ (بدون قاعدة بيانات)
    /** كلمة سر فاضية أو أي خطأ تشفير يرجّع نص فاضي (وبيتعامل معاه كفشل) بدل ما التطبيق يقفل */
    private fun hash(pin: String, salt: String): String {
        if (pin.isEmpty()) return ""
        return try {
            val k = javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(javax.crypto.spec.PBEKeySpec(pin.toCharArray(), salt.toByteArray(), 120_000, 256)).encoded
            k.joinToString("") { "%02x".format(it) }
        } catch (_: Throwable) { "" }
    }

    /** بيتنادى بعد دخول إدارة ناجح: بيحفظ بصمة الرقم السري على الجهاز عشان الطوارئ */
    fun rememberPin(c: Context, pin: String) {
        if (pin.isEmpty()) return
        val salt = java.lang.Long.toString(System.nanoTime(), 36)
        sp(c).edit().putString("pin_salt", salt).putString("pin_hash", hash(pin, salt)).apply()
    }

    /** كلمة سر طوارئ محلية يحطها المدير بنفسه من التطبيق (محفوظة كبصمة على الجهاز بس) */
    fun setLocalPass(c: Context, p: String) {
        if (p.isEmpty()) return
        val salt = java.lang.Long.toString(System.nanoTime(), 36) + "L"
        sp(c).edit().putString("lp_salt", salt).putString("lp_hash", hash(p, salt)).apply()
    }

    fun hasLocalAccess(c: Context) = sp(c).getString("lp_hash", null) != null || sp(c).getString("pin_hash", null) != null

    /** دخول الطوارئ: كلمة السر المحلية أو الرقم السري للإدارة اللي اتحفظ بصمته. فيه قفل بعد 5 محاولات غلط */
    fun emergencyOk(c: Context, p: String): String? {
        if (p.isEmpty()) return "اكتب كلمة السر"
        val now = System.currentTimeMillis()
        val lock = sp(c).getLong("em_lock", 0L)
        if (now < lock) return "محاولات كتير. جرّب بعد ${(lock - now) / 60000 + 1} دقيقة"
        val ok = listOf("lp" to "lp", "pin" to "pin").any { (a, _) ->
            val salt = sp(c).getString(if (a == "lp") "lp_salt" else "pin_salt", null)
            val h = sp(c).getString(if (a == "lp") "lp_hash" else "pin_hash", null)
            salt != null && h != null && h.isNotEmpty() && hash(p, salt) == h
        }
        if (ok) { sp(c).edit().putInt("em_fails", 0).apply(); return null }
        val f = sp(c).getInt("em_fails", 0) + 1
        if (f >= 5) sp(c).edit().putInt("em_fails", 0).putLong("em_lock", now + 5 * 60_000L).apply() else sp(c).edit().putInt("em_fails", f).apply()
        return if (hasLocalAccess(c)) "كلمة السر غلط" else "لسه ما اتحفظتش كلمة سر طوارئ على الجهاز ده (ادخل الإدارة مرة أو احفظ كلمة طوارئ)"
    }

    // ------------------------------------------------ رابط التوجيه (للمستخدمين)
    private fun ptrUrl(c: Context) = sp(c).getString("ptr_url", "").orEmpty()
    private fun ptrPub(c: Context) = sp(c).getString("ptr_pub", "").orEmpty()

    /** الإدارة: ينشئ مفتاح توقيع (الخاص في secrets للإدارة فقط، العام في config للكل) وينشر الرابط */
    suspend fun savePointer(c: Context, url: String): String {
        val priv: String
        val pub: String
        val d = Repo.db.collection("secrets").document("dbptr").get().await()
        val ep = d.getString("priv")
        val eb = Repo.db.collection("config").document("dbptr").get().await().getString("pub")
        if (!ep.isNullOrBlank() && !eb.isNullOrBlank()) { priv = ep; pub = eb } else {
            val kp = withContext(Dispatchers.Default) { KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair() }
            priv = android.util.Base64.encodeToString(kp.private.encoded, android.util.Base64.NO_WRAP)
            pub = android.util.Base64.encodeToString(kp.public.encoded, android.util.Base64.NO_WRAP)
            Repo.db.collection("secrets").document("dbptr").set(mapOf("priv" to priv)).await()
        }
        Repo.db.collection("config").document("dbptr").set(mapOf("url" to url.trim(), "pub" to pub, "at" to System.currentTimeMillis())).await()
        sp(c).edit().putString("ptr_url", url.trim()).putString("ptr_pub", pub).apply()
        return "✓ اتحفظ رابط التوجيه وهيوصل لكل الأجهزة وهي شغالة على القاعدة الحالية"
    }

    /** الإدارة: يوقّع إعداد قاعدة جديدة وينتج نص JSON تحطه على الرابط */
    suspend fun signedJson(cfg: Cfg): String {
        val priv = Repo.db.collection("secrets").document("dbptr").get().await().getString("priv")
            ?: throw IllegalStateException("احفظ رابط التوجيه أولًا")
        val pk = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(android.util.Base64.decode(priv, android.util.Base64.NO_WRAP)))
        val v = System.currentTimeMillis()
        val s = Signature.getInstance("SHA256withECDSA").apply { initSign(pk); update(canon(cfg, v).toByteArray()) }.sign()
        return JSONObject().put("projectId", cfg.projectId).put("appId", cfg.appId).put("apiKey", cfg.apiKey).put("name", cfg.name)
            .put("v", v).put("sig", android.util.Base64.encodeToString(s, android.util.Base64.NO_WRAP)).toString(2)
    }

    private fun canon(c: Cfg, v: Long) = "${c.projectId}|${c.appId}|${c.apiKey}|$v"

    /** كل الأجهزة: تحفظ رابط التوجيه والمفتاح العام من القاعدة وهي شغالة (بيتنادى من Repo) */
    fun cachePointer(c: Context, url: String?, pub: String?) {
        if (url.isNullOrBlank() || pub.isNullOrBlank()) return
        if (url == ptrUrl(c) && pub == ptrPub(c)) return
        sp(c).edit().putString("ptr_url", url).putString("ptr_pub", pub).apply()
    }

    /** كل الأجهزة: يقرأ ملف التوجيه، يتحقق من التوقيع، يجرّب القاعدة، ويتحول لو تمام. يرجّع true لو بدّل */
    suspend fun checkPointer(c: Context, force: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        try {
            val url = ptrUrl(c); val pub = ptrPub(c)
            if (url.isBlank() || pub.isBlank()) return@withContext false
            if (!force && System.currentTimeMillis() - sp(c).getLong("ptr_last", 0L) < 10 * 60_000L) return@withContext false
            sp(c).edit().putLong("ptr_last", System.currentTimeMillis()).apply()
            val r = Http.call("GET", url + (if (url.contains('?')) "&" else "?") + "t=" + System.currentTimeMillis(), emptyMap())
            if (r.code != 200) return@withContext false
            val o = JSONObject(r.body)
            val cfg = fromJson(o) ?: return@withContext false
            val v = o.optLong("v", 0L)
            val ok = Signature.getInstance("SHA256withECDSA").apply {
                initVerify(KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(android.util.Base64.decode(pub, android.util.Base64.NO_WRAP))))
                update(canon(cfg, v).toByteArray())
            }.verify(android.util.Base64.decode(o.optString("sig"), android.util.Base64.NO_WRAP))
            if (!ok) return@withContext false
            val cur = active(c) ?: Cfg("", "", FirebaseApp.getInstance().options.applicationId, FirebaseApp.getInstance().options.projectId.orEmpty())
            if (cur.appId == cfg.appId && cur.projectId == cfg.projectId) return@withContext false
            if (v <= sp(c).getLong("ptr_v", 0L)) return@withContext false
            if (!test(c, cfg).startsWith("✓")) return@withContext false
            sp(c).edit().putLong("ptr_v", v).apply()
            activate(c, cfg)
            true
        } catch (_: Throwable) { false }
    }
}

// ======================= واجهة الإدارة / الطوارئ =======================
@Composable
fun DbSwitchPanel() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    val act = remember(tick) { DbSwitch.active(ctx) }
    val alts = remember(tick) { DbSwitch.alts(ctx) }
    var name by remember { mutableStateOf("") }
    var json by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var ptr by remember { mutableStateOf(ctx.getSharedPreferences("dbsw", Context.MODE_PRIVATE).getString("ptr_url", "").orEmpty()) }
    var signed by remember { mutableStateOf("") }
    val builtIn = remember { try { FirebaseApp.getInstance().options.projectId.orEmpty() } catch (_: Exception) { "" } }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("قاعدة البيانات", fontWeight = FontWeight.Bold, fontSize = 19.sp)
        var adv by remember { mutableStateOf(false) }
        val altNow = alts.firstOrNull { it.projectId != (act?.projectId ?: builtIn) }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f).clip(androidx.compose.foundation.shape.RoundedCornerShape(16.dp)).background(C.Card).padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("الأساسي", color = C.Muted, fontSize = 12.sp)
                Text(act?.name ?: builtIn, fontWeight = FontWeight.Bold)
                Text("شغال", color = C.Green, fontSize = 12.sp)
            }
            Column(Modifier.weight(1f).clip(androidx.compose.foundation.shape.RoundedCornerShape(16.dp)).background(C.Card).padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("البديل", color = C.Muted, fontSize = 12.sp)
                Text(altNow?.name ?: "مفيش", fontWeight = FontWeight.Bold)
                if (altNow != null) OutlinedButton(enabled = !busy, onClick = {
                    scope.launch {
                        busy = true; msg = "جاري التجربة قبل التفعيل…"
                        val r = DbSwitch.test(ctx, altNow); msg = r
                        if (r.startsWith("✓")) { msg = "$r\nجاري التفعيل…"; DbSwitch.activate(ctx, altNow) }
                        busy = false
                    }
                }) { Text("تثبيت وتفعيل") } else Text("أضف بديل من «متقدم»", color = C.Muted, fontSize = 12.sp)
            }
        }
        if (msg.isNotBlank()) Text(msg, fontSize = 13.sp, color = if (msg.startsWith("✓")) C.Soft else C.Red)
        TextButton(onClick = { adv = !adv }) { Text(if (adv) "إخفاء المتقدم" else "متقدم", color = C.Muted) }
        if (adv) Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("إنشاء بديل", fontWeight = FontWeight.Bold)
        Field("اسم للبديل (اختياري)", name, { name = it })
        Field("الصق محتوى google-services.json كله هنا", json, { json = it }, lines = 6)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BrandButton("حفظ كبديل", {
                val c = DbSwitch.parse(json, name.trim())
                if (c == null) msg = "✗ الملف مش مفهوم. الصق محتوى google-services.json كامل."
                else { DbSwitch.addAlt(ctx, c); json = ""; name = ""; tick++; msg = "✓ اتحفظ البديل ${c.name}" }
            }, Modifier.weight(1f))
        }

        if (alts.isNotEmpty()) Text("البدائل المحفوظة", fontWeight = FontWeight.Bold)
        alts.forEach { a ->
            Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("${a.name} • ${a.projectId}" + if (act?.projectId == a.projectId) "  (الحالية)" else "", fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(enabled = !busy, onClick = { scope.launch { busy = true; msg = "جاري التجربة…"; msg = DbSwitch.test(ctx, a); busy = false } }) { Text("تجربة") }
                    OutlinedButton(enabled = !busy, onClick = {
                        scope.launch {
                            busy = true; msg = "جاري التجربة قبل التفعيل…"
                            val r = DbSwitch.test(ctx, a); msg = r
                            if (r.startsWith("✓")) { msg = "$r\nجاري التفعيل وإعادة التشغيل…"; DbSwitch.activate(ctx, a) }
                            busy = false
                        }
                    }) { Text("تفعيل") }
                    TextButton(onClick = { DbSwitch.removeAlt(ctx, a); tick++ }) { Text("حذف", color = C.Red) }
                }
            }
        }
        if (act != null) OutlinedButton(enabled = !busy, onClick = { DbSwitch.resetToBuiltIn(ctx) }, modifier = Modifier.fillMaxWidth()) { Text("الرجوع للقاعدة المدمجة ($builtIn)") }
        if (msg.isNotBlank()) Text(msg, fontSize = 13.sp, color = if (msg.startsWith("✓")) C.Soft else C.Red)

        if (Repo.isAdmin.value) {
            Text("كلمة سر الطوارئ (بتشتغل من غير قاعدة بيانات)", fontWeight = FontWeight.Bold)
            Text("بتدخل بيها من زر «طوارئ» في شاشة دخول الإدارة حتى لو Firebase واقع، وتغيّر القاعدة وتستعيد نسخة. محفوظة كبصمة على الجهاز ده بس. حطها على كل جهاز إدارة.", color = C.Muted, fontSize = 12.sp)
            var lp by remember { mutableStateOf("") }
            Field("كلمة سر الطوارئ (8 حروف على الأقل)", lp, { lp = it }, secret = true)
            BrandButton("حفظ كلمة الطوارئ", { if (lp.length < 8) msg = "✗ لازم 8 حروف على الأقل" else { DbSwitch.setLocalPass(ctx, lp); lp = ""; msg = "✓ اتحفظت على الجهاز ده" } }, Modifier.fillMaxWidth())
            Text("تحويل المستخدمين تلقائيًا (من غير تحميل تاني)", fontWeight = FontWeight.Bold)
            Text("1) حط ملف JSON على أي رابط ثابت تتحكم فيه (GitHub raw أو Pages أو أي استضافة) واحفظ الرابط هنا مرة واحدة وإنت لسه على القاعدة الشغالة. " +
                "2) وقت العطل: اختار البديل واضغط «توقيع للمستخدمين»، وانسخ النص اللي بيطلع والصقه كمحتوى الرابط. " +
                "أجهزة المستخدمين بتفحص الرابط، تتأكد من التوقيع وتجرّب القاعدة الجديدة وتتحول لوحدها.", color = C.Muted, fontSize = 12.sp)
            Field("رابط ملف التوجيه (https://…)", ptr, { ptr = it.trim() })
            BrandButton("حفظ الرابط ونشره للأجهزة", {
                scope.launch { busy = true; msg = try { DbSwitch.savePointer(ctx, ptr) } catch (e: Exception) { "✗ " + (e.message ?: "تعذر الحفظ") }; busy = false }
            }, Modifier.fillMaxWidth())
            alts.forEach { a ->
                OutlinedButton(enabled = !busy, onClick = {
                    scope.launch { busy = true; try { signed = DbSwitch.signedJson(a); msg = "✓ نص موقّع للبديل ${a.name}: انسخه وحطه على الرابط" } catch (e: Exception) { msg = "✗ " + (e.message ?: "تعذر") }; busy = false }
                }, modifier = Modifier.fillMaxWidth()) { Text("توقيع للمستخدمين: ${a.name}") }
            }
            if (signed.isNotBlank()) {
                Field("النص الموقّع (انسخه)", signed, { }, lines = 6)
                BrandButton("نسخ", {
                    (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("filmko", signed)); ctx.toast("اتنسخ")
                }, Modifier.fillMaxWidth())
            }
        }

        }

        var stepsOpen by remember { mutableStateOf(false) }
        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text("خطوات إضافة قاعدة جديدة", Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 16.sp)
            OutlinedButton(onClick = { stepsOpen = !stepsOpen }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp, vertical = 0.dp)) { Text(if (stepsOpen) "−" else "+", fontSize = 20.sp) }
        }
        fun cp(label: String, v: String, isAsset: Boolean = false) {
            val text = if (isAsset) try { ctx.assets.open(v).bufferedReader().use { it.readText() } } catch (_: Exception) { "" } else v
            if (text.isBlank()) { ctx.toast("مفيش محتوى للنسخ"); return }
            (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("filmko", text)); ctx.toast("اتنسخ: $label")
        }
        @Composable fun Step(t: String, btns: List<Triple<String, String, Boolean>> = emptyList()) {
            Column(Modifier.fillMaxWidth().clip(androidx.compose.foundation.shape.RoundedCornerShape(14.dp)).background(C.Card).padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(t, fontSize = 13.sp, color = C.Soft)
                if (btns.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { btns.forEach { (l, v, a) -> OutlinedButton(onClick = { cp(l, v, a) }) { Text(l, fontSize = 12.sp) } } }
            }
        }
        if (stepsOpen) {
        Step("1) في console.firebase.google.com اعمل مشروع جديد.")
        Step("2) سجّل تطبيق Android بالاسم ده ونزّل google-services.json.", listOf(Triple("نسخ اسم الحزمة", "com.filmko.app", false)))
        Step("3) Authentication: فعّل Anonymous وفعّل Email/Password.")
        Step("4) Authentication ← Users ← Add user: البريد ده، وكلمة السر بالصيغة المعتادة بتاعتك.", listOf(Triple("نسخ البريد", "admin@filmko.app", false)))
        Step("5) Firestore: Create database (Production)، وبعدها Rules: الصق القواعد واضغط Publish.", listOf(Triple("نسخ قواعد Firestore", "firestore.rules", true)))
        Step("6) الصق google-services.json في «إنشاء بديل» فوق واحفظ، وبعدها «تثبيت وتفعيل».")
        Step("7) بعد التفعيل: ارجع واضغط «استعادة كل حاجة» من فوق.")
        }
    }
}



@Composable
fun DbSwitchTab() { DbSwitchPanel() }

@Composable
fun EmergencyDialog(pre: Boolean = false, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var pass by remember { mutableStateOf("") }
    var err by remember { mutableStateOf("") }
    var unlocked by remember { mutableStateOf(pre) }
    var tab by remember { mutableIntStateOf(0) }
    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
    ) {
        androidx.compose.material3.Surface(Modifier.fillMaxSize(), color = C.BG) {
            Column(Modifier.fillMaxSize()) {
                val chatFull = false
                if (!chatFull) Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text("وضع الطوارئ (بدون Firebase)", Modifier.weight(1f), fontWeight = FontWeight.Bold)
                    TextButton(onClick = onDismiss) { Text("إغلاق") }
                }
                if (!unlocked) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("ادخل كلمة سر الطوارئ أو رقم الإدارة السري. الدخول هنا مش بيعتمد على قاعدة البيانات.", color = C.Muted, fontSize = 13.sp)
                        Field("كلمة السر", pass, { pass = it }, secret = true)
                        if (err.isNotBlank()) Text(err, color = C.Red, fontSize = 13.sp)
                        BrandButton("دخول", { val e = DbSwitch.emergencyOk(ctx, pass); if (e == null) { unlocked = true } else err = e }, Modifier.fillMaxWidth())
                    }
                } else {
                    if (!chatFull) SysBar()
                    if (!chatFull) {
                        val rs = androidx.compose.runtime.rememberCoroutineScope()
                        var rmsg by remember { mutableStateOf("") }
                        var rbusy by remember { mutableStateOf(false) }
                        var rconf by remember { mutableStateOf(false) }
                        var rOpen by remember { mutableStateOf(false) }
                        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Text("استعادة وتظبيط شامل", Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                            OutlinedButton(onClick = { rOpen = !rOpen }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp, vertical = 0.dp)) { Text(if (rOpen) "−" else "+", fontSize = 20.sp) }
                        }
                        if (rOpen) Column(Modifier.padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            BrandButton(if (rbusy) "جاري الاستعادة…" else if (rconf) "اضغط تاني للتأكيد: استعادة كل حاجة" else "استعادة كل حاجة", {
                                if (!rconf) { rconf = true } else if (!rbusy) rs.launch {
                                    rconf = false; rbusy = true
                                    val p = Vault.savedPass() ?: (if (Vault.pullPass()) Vault.savedPass() else null)
                                    rmsg = if (p == null) "✗ كلمة سر النسخ مش موجودة على الجهاز" else CloudBackup.restoreLatest(p)
                                    SysLog.add("استعادة كل حاجة: " + rmsg.take(60))
                                    rbusy = false
                                }
                            }, Modifier.fillMaxWidth())
                            if (rmsg.isNotBlank()) Text(rmsg, fontSize = 12.sp, color = C.Muted)
                        }
                    }
                    if (!chatFull) Row(Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = tab == 0, onClick = { tab = 0 }, label = { Text("قاعدة البيانات", maxLines = 1, softWrap = false) })
                        listOf("الدومين وQR", "رفع الفيديو", "المرايا", "النسخ").forEachIndexed { k, n -> FilterChip(selected = tab == k + 1, onClick = { tab = k + 1 }, label = { Text(n, maxLines = 1, softWrap = false) }) }
                    }
                    when (tab) {
                        0 -> ElementTab("قاعدة البيانات") { DbSwitchPanel() }
                        1 -> ElementTab("الدومين وQR") { Text("الأساسي filmko-main.web.app والبديل filmko-alt.web.app. التبديل تلقائي.", Modifier.padding(14.dp), color = C.Muted) }
                        2 -> ElementTab("رفع الفيديو") { Text("أماكن الرفع بتبدّل تلقائي بين الأساسي والبديل.", Modifier.padding(14.dp), color = C.Muted) }
                        3 -> ElementTab("المرايا") { Text("المرايا بتنسخ تلقائي، والبديل بياخد مكان الأساسي لو وقع.", Modifier.padding(14.dp), color = C.Muted) }
                        else -> ElementTab("النسخ") { BackupSimple() }
                    }
                }
            }
        }
    }
}
