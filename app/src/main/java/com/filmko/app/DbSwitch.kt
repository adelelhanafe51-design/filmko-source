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

    /** مشاريع Firebase اتحذفت خلاص: ممنوع أي إعداد أو تحويل ليها، وأي أثر ليها على الجهاز بيتشال */
    val DEAD = setOf("filmko-alt")

    private fun dead(projectId: String) = DEAD.contains(projectId.trim().lowercase())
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
        // قاعدة واحدة بس: لو الجهاز لسه متسجل على قاعدة تانية من أيام البديل، بنرجّعه للمدمجة
        // مرة واحدة عند بداية التشغيل، من غير ما نسأل. مفيش تحويل تلقائي لأي قاعدة تانية بعد كده.
        try {
            // أثر مشروع محذوف على الجهاز: يتشال قبل أي حاجة
            val savedRaw = active(c)
            if (savedRaw != null && dead(savedRaw.projectId)) {
                sp(c).edit().remove("active").remove("alts").remove("fo_notice").apply()
                SysLog.add("اتشال إعداد قاعدة محذوفة (" + savedRaw.projectId + ") من الجهاز")
            }
            // قائمة البدائل المحفوظة: نشيل منها أي مشروع محذوف
            try {
                val raw = sp(c).getString("alts", "")
                if (!raw.isNullOrBlank() && raw.contains("filmko-alt")) {
                    val arr = JSONArray(raw)
                    val keep = ArrayList<JSONObject>()
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        if (!dead(o.optString("projectId"))) keep.add(o)
                    }
                    sp(c).edit().putString("alts", JSONArray(keep).toString()).apply()
                    SysLog.add("اتشال مشروع قاعدة محذوف من قائمة البدائل المحفوظة")
                }
            } catch (_: Throwable) { }
            val builtIn = FirebaseApp.getInstance().options.projectId.orEmpty()
            val saved = active(c)
            if (saved != null && builtIn.isNotBlank() && saved.projectId != builtIn) {
                sp(c).edit().remove("active").remove("alts").remove("fo_notice").apply()
                SysLog.add("اترجعت قاعدة البيانات الأساسية $builtIn — مفيش قاعدة بديلة")
            }
        } catch (_: Throwable) {}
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

    /**
     * القاعدة البديلة اتشالت خلاص: مفيش قاعدة تانية، ومفيش كتابة مزدوجة ولا تحويل تلقائي.
     * بترجع فاضية دايمًا عشان كل الكود اللي بيلف على البدائل يبقى ميت من غير ما نلمسه،
     * ومستحيل حد يكتب على قاعدة مش موجودة وياخد رسالة فشل لحفظ نجح فعلًا على الأساسي.
     */
    fun alts(c: Context): List<Cfg> = emptyList()

    private fun saveAlts(c: Context, l: List<Cfg>) {
        sp(c).edit().putString("alts", JSONArray(l.map { toJson(it) }).toString()).apply()
    }

    fun addAlt(c: Context, cfg: Cfg) { if (dead(cfg.projectId)) return; saveAlts(c, alts(c).filter { it.projectId != cfg.projectId } + cfg) }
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
        if (dead(cfg.projectId)) return@withContext "✗ القاعدة " + cfg.projectId + " اتحذفت — مفيش اختبار ولا تحويل ليها"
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

    /**
     * مفيش تحويل تلقائي ولا قاعدة بديلة: القاعدة واحدة (المدمجة filmko-main).
     * الدالة موجودة عشان أي نداء قديم يفضل يشتغل من غير ما يعمل أي حاجة.
     */
    suspend fun autoFailover(c: Context) = withContext(Dispatchers.IO) {
        try {
            val builtIn = FirebaseApp.getInstance().options.projectId.orEmpty()
            val saved = active(c)
            if (saved != null && builtIn.isNotBlank() && saved.projectId != builtIn) {
                sp(c).edit().remove("active").remove("alts").remove("fo_notice").apply()
                SysLog.add("اترجعت قاعدة البيانات الأساسية $builtIn — مفيش قاعدة بديلة")
            }
        } catch (_: Throwable) { }
    }

    /** يفعّل القاعدة ويعيد تشغيل التطبيق (مفيش حذف ولا تثبيت) */
    fun activate(c: Context, cfg: Cfg) {
        if (dead(cfg.projectId)) return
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
        val ep = Seal.open("secrets/dbptr", d.data ?: emptyMap())["priv"] as? String
        val eb = Repo.db.collection("config").document("dbptr").get().await().getString("pub")
        if (!ep.isNullOrBlank() && !eb.isNullOrBlank()) { priv = ep; pub = eb } else {
            val kp = withContext(Dispatchers.Default) { KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair() }
            priv = android.util.Base64.encodeToString(kp.private.encoded, android.util.Base64.NO_WRAP)
            pub = android.util.Base64.encodeToString(kp.public.encoded, android.util.Base64.NO_WRAP)
            val blob = Seal.seal("secrets/dbptr", mapOf("priv" to priv))
            Repo.db.collection("secrets").document("dbptr").set(if (blob != null) mapOf("_c" to blob) else mapOf("priv" to priv)).await()
        }
        Repo.db.collection("config").document("dbptr").set(mapOf("url" to url.trim(), "pub" to pub, "at" to System.currentTimeMillis())).await()
        sp(c).edit().putString("ptr_url", url.trim()).putString("ptr_pub", pub).apply()
        return "✓ اتحفظ رابط التوجيه وهيوصل لكل الأجهزة وهي شغالة على القاعدة الحالية"
    }

    /** الإدارة: يوقّع إعداد قاعدة جديدة وينتج نص JSON تحطه على الرابط */
    suspend fun signedJson(cfg: Cfg): String {
        val snap = Repo.db.collection("secrets").document("dbptr").get().await()
        val priv = Seal.open("secrets/dbptr", snap.data ?: emptyMap())["priv"] as? String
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
    var tick by remember { mutableIntStateOf(0) }
    val act = remember(tick) { DbSwitch.active(ctx) }
    val builtIn = remember { try { FirebaseApp.getInstance().options.projectId.orEmpty() } catch (_: Exception) { "" } }
    var msg by remember { mutableStateOf("") }
    var lp by remember { mutableStateOf("") }
    val name = act?.name?.takeIf { it.isNotBlank() } ?: builtIn
    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("قاعدة البيانات", fontWeight = FontWeight.Bold, fontSize = 19.sp)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(
                Modifier.weight(1f).clip(androidx.compose.foundation.shape.RoundedCornerShape(14.dp))
                    .background(C.Card).padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text("القاعدة الشغالة", color = C.Muted, fontSize = 12.sp)
                Text(name, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = C.Soft, maxLines = 1)
                Text("شغال — كل حاجة بتتقرا وتتكتب عليها", fontSize = 11.sp, color = C.Muted)
            }
        }
        if (Repo.isAdmin.value) {
            Text("كلمة سر الطوارئ (بتشتغل من غير قاعدة بيانات)", fontWeight = FontWeight.Bold)
            Text("بتدخل بيها من زر «طوارئ» في شاشة دخول الإدارة حتى لو Firebase واقع. محفوظة كبصمة على الجهاز ده بس. حطها على كل جهاز إدارة.", color = C.Muted, fontSize = 12.sp)
            Field("كلمة سر الطوارئ (8 حروف على الأقل)", lp, { lp = it }, secret = true)
            BrandButton("حفظ كلمة الطوارئ", { if (lp.length < 8) msg = "✗ لازم 8 حروف على الأقل" else { DbSwitch.setLocalPass(ctx, lp); lp = ""; msg = "✓ اتحفظت على الجهاز ده" } }, Modifier.fillMaxWidth())
        }
        if (msg.isNotBlank()) Text(msg, fontSize = 13.sp, color = if (msg.startsWith("✓")) C.Soft else C.Red)
    }
}

@Composable
fun DbSwitchTab() { DbSwitchPanel() }

/**
 * جلسة الإدارة لخدمات الخلفية: prepjobs مقفول على أي حد مش داخل إدارة.
 * بنستخدم الرقم السري اللي في الجلسة الحالية بس — مفيش رقم بيتحفظ صريح على الجهاز،
 * عشان مايبقاش فيه مفتاح إدارة مكتوب على الموبايل. لو الجلسة اتقفلت، الخدمة بتستنى لحد ما الأدمن يدخل تاني.
 */
object AdminSession {
    suspend fun ensure(): Boolean {
        if (Repo.auth.currentUser?.email != null) return true
        val pin = Repo.sessionPin ?: return false
        return try {
            Repo.auth.signInWithEmailAndPassword(Repo.ADMIN_EMAIL, Repo.PREFIX + pin).await()
            true
        } catch (_: Exception) { false }
    }
}
