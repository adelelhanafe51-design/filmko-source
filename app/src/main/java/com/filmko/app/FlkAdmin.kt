package com.filmko.app

import android.util.Base64
import com.google.firebase.firestore.Source
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.spec.MGF1ParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource

// =====================================================================
//  تشفير الفيديو — جانب المدير
//  1) تفعيل: يولّد زوج مفاتيح RSA-3072 (الخاص في secrets/enc للمدير فقط، والعام يترفع للمستودع)،
//     ويرفع ملف enc.yml (يشفّر كل فيديو بعد التحويل ويمسح النسخة العادية).
//  2) كل فيديو: الـ workflow يولّد مفتاح عشوائي ويغلّفه بالمفتاح العام ويرفعه كملف ID.key،
//     والتطبيق (جلسة المدير) يفك التغليف وينشر المفتاح في vkeys/ID قبل كتابة الروابط.
// =====================================================================
object FlkAdmin {
    private const val WF_PATH = ".github/workflows/enc.yml"
    private const val PUB_PATH = "flk-pub.pem"

    fun cfg(): Integ.Cfg = Integ.get(Integ.ENC)

    // صفحة إنشاء توكن GitHub بالصلاحيات المطلوبة (repo + workflow) جاهزة التحديد
    const val TOKEN_URL = "https://github.com/settings/tokens/new?scopes=repo,workflow&description=filmko"

    // يفحص صلاحيات توكن VidLink الحالي: ✓ لو فيه repo + workflow
    suspend fun checkToken(): String {
        val tok = VidLink.cfg().key.trim()
        if (tok.isBlank()) return "✗ مفيش توكن: اعمل توكن بالزرار اللي فوق والصقه في VidLink"
        val r = Http.call("GET", "https://api.github.com/user", hdr(tok))
        if (r.code == -1) return "✗ لا يوجد اتصال بالإنترنت"
        if (r.code != 200) return "✗ التوكن غير صحيح أو منتهي: اعمل توكن جديد"
        val sc = r.scopes
        if (sc.isBlank()) return "✓ التوكن شغال (توكن Fine-grained: تأكد إن فيه Contents و Workflows: Read and write)"
        val hasRepo = sc.split(",").any { it.trim() == "repo" }
        val hasWf = sc.split(",").any { it.trim() == "workflow" }
        return when {
            hasRepo && hasWf -> "✓ التوكن سليم: repo + workflow"
            !hasRepo && !hasWf -> "✗ التوكن ناقص repo و workflow: اعمل توكن جديد بالزرار"
            !hasRepo -> "✗ التوكن ناقص repo: اعمل توكن جديد بالزرار"
            else -> "✗ التوكن ناقص workflow: اعمل توكن جديد بالزرار"
        }
    }

    // مفعّل فعلًا وعلى نفس المستودع المربوط حاليًا
    fun enabled(): Boolean {
        val c = cfg()
        return c.enabled && c.key.isNotBlank() && c.x("wfRepo") == VidLink.repo()
    }

    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)

    private fun hdr(tok: String) = mapOf("Authorization" to "Bearer $tok", "Accept" to "application/vnd.github+json")

    private suspend fun savedOnServer(priv: String): Boolean = try {
        val d = withTimeoutOrNull(20_000L) {
            Repo.db.collection("secrets").document(Integ.ENC).get(Source.SERVER).await()
        }
        if (d == null || !d.exists()) false
        else Seal.open("secrets/${Integ.ENC}", d.data ?: emptyMap())["key"] == priv
    } catch (e: Exception) {
        false
    }

    internal suspend fun putFile(repo: String, tok: String, path: String, text: String, msg: String): Boolean {
        val api = "https://api.github.com/repos/$repo/contents/$path"
        val cur = Http.call("GET", "$api?ref=main", hdr(tok))
        val sha = if (cur.code == 200) {
            try { JSONObject(cur.body).optString("sha") } catch (e: Exception) { "" }
        } else ""
        // حماية من الرجوع لورا: لو نسخة المستودع أحدث من التطبيق الشغال مانكتبش فوقها
        if (cur.code == 200 && RepoGuard.newer(repo, tok, path, cur.body, text)) return true
        val body = JSONObject().put("message", msg).put("content", b64(text.toByteArray(Charsets.UTF_8))).put("branch", "main")
        if (sha.isNotBlank()) body.put("sha", sha)
        val r = Http.call("PUT", api, hdr(tok), body.toString())
        return r.code == 200 || r.code == 201
    }

    // تفعيل التشفير وتجهيز المستودع. يرجّع رسالة تبدأ بـ ✓ أو ✗
    suspend fun setup(): String {
        val v = VidLink.cfg()
        val tok = v.key.trim()
        val repo = VidLink.repo()
        if (tok.isBlank()) return "✗ ضيف توكن VidLink الأول"
        if (repo.indexOf('/') < 1) return "✗ اكتب مستودع VidLink بصيغة user/repo"
        val t = VidLink.test(v)
        if (!t.startsWith("✓")) return t

        var priv = cfg().key
        var pub = cfg().x("pub")
        if (priv.isBlank() || pub.isBlank()) {
            val kp = withContext(Dispatchers.Default) {
                val g = KeyPairGenerator.getInstance("RSA")
                g.initialize(3072)
                g.generateKeyPair()
            }
            priv = b64(kp.private.encoded)
            pub = b64(kp.public.encoded)
            Integ.save(Integ.ENC, Integ.Cfg(priv, false, mapOf("pub" to pub)))
            // مهم جدًا: لو المفتاح الخاص ما اتحفظش على الخادم، أي فيديو يتشفّر بعد كده مش هيتفك أبدًا
            if (!savedOnServer(priv)) return "✗ تعذر حفظ مفتاح فك التشفير على قاعدة البيانات (الاتصال/القواعد). لم يتم تفعيل شيء"
        }

        val wf = Http.call("GET", "https://api.github.com/repos/$repo/actions/workflows/fetch.yml", hdr(tok))
        val fname = if (wf.code == 200) {
            try { JSONObject(wf.body).optString("name") } catch (e: Exception) { "" }
        } else ""
        val trig = if (fname.isNotBlank()) {
            "  workflow_run:\n    workflows: [\"" + fname.replace("\\", "\\\\").replace("\"", "\\\"") + "\"]\n    types: [completed]\n"
        } else ""
        val raw: String = try {
            Repo.appCtx.assets.open("enc.yml").bufferedReader().use { it.readText() }
        } catch (e: Exception) {
            return "✗ ملف enc.yml غير موجود داخل التطبيق"
        }
        val yml = raw.replace("__WFRUN__\n", trig)

        val pem = "-----BEGIN PUBLIC KEY-----\n" + pub.chunked(64).joinToString("\n") + "\n-----END PUBLIC KEY-----\n"
        if (!putFile(repo, tok, PUB_PATH, pem, "filmko: public key")) return "✗ تعذر رفع المفتاح العام للمستودع (صلاحيات التوكن؟)"
        if (!putFile(repo, tok, WF_PATH, yml, "filmko: encrypt workflow")) return "✗ تعذر رفع ملف التشفير enc.yml (التوكن لازم يكون فيه صلاحية workflow)"

        Integ.save(
            Integ.ENC,
            Integ.Cfg(priv, true, mapOf("pub" to pub, "wfRepo" to repo, "wfName" to fname))
        )
        return "✓ التشفير مفعّل على $repo" + if (fname.isBlank()) " (التشغيل بعد التحويل هيتم من التطبيق)" else " (تلقائي بعد كل تحويل)"
    }

    suspend fun disable() {
        val c = cfg()
        Integ.save(Integ.ENC, Integ.Cfg(c.key, false, c.extra))
    }

    suspend fun status(): String {
        val c = cfg()
        if (c.key.isBlank()) return "غير مفعّل"
        val repo = VidLink.repo()
        val tok = VidLink.cfg().key.trim()
        if (!c.enabled) return "موقوف (الفيديوهات الجديدة بتتنشر عادي بدون تشفير)"
        if (c.x("wfRepo") != repo) return "✗ المستودع اتغيّر: اضغط تفعيل تاني"
        val r = Http.call("GET", "https://api.github.com/repos/$repo/actions/workflows/enc.yml", hdr(tok))
        return when (r.code) {
            200 -> "✓ شغّال — الفيديوهات الجديدة بتتشفّر تلقائيًا"
            -1 -> "لا يوجد اتصال"
            else -> "✗ ملف enc.yml مش موجود في المستودع: اضغط تفعيل تاني"
        }
    }

    // ينشر مفتاح فيديو واحد (بعد جاهزية ملفاته). null = تمام، "retry:..." = مؤقت، غير كده = خطأ نهائي
    suspend fun publishKey(id: String): String? {
        val c = cfg()
        if (c.key.isBlank()) return "مفتاح فك التشفير مش موجود: فعّل التشفير من توافق وتكامل"
        val repo = VidLink.repo()
        val url = "https://github.com/$repo/releases/download/v-$id/$id.key"
        val wrapped = withContext(Dispatchers.IO) {
            try {
                Net.client.newCall(Request.Builder().url(url).build()).execute().use { r ->
                    if (r.isSuccessful) r.body?.string().orEmpty().trim() else null
                }
            } catch (e: IOException) {
                null
            }
        }
        if (wrapped.isNullOrBlank()) return "retry:تعذر قراءة مفتاح الفيديو من GitHub — هيعيد المحاولة"
        val k: ByteArray = try {
            val priv = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(Base64.decode(c.key, Base64.NO_WRAP)))
            val rc = Cipher.getInstance("RSA/ECB/OAEPPadding")
            rc.init(
                Cipher.DECRYPT_MODE, priv,
                OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT)
            )
            rc.doFinal(Base64.decode(wrapped, Base64.DEFAULT))
        } catch (e: Exception) {
            return "تعذر فك مفتاح الفيديو (المفتاح العام في المستودع غير مطابق؟ اضغط تفعيل التشفير تاني)"
        }
        if (k.size != 32) return "مفتاح الفيديو غير صالح"
        val doc = hashMapOf<String, Any?>("k" to b64(k), "at" to System.currentTimeMillis())
        return try {
            val ok = withTimeoutOrNull(20_000L) {
                Repo.db.collection("vkeys").document(id).set(doc).await()
                true
            } ?: false
            if (!ok) return "retry:بانتظار الاتصال بقاعدة البيانات"
            val chk = withTimeoutOrNull(15_000L) { Repo.db.collection("vkeys").document(id).get(Source.SERVER).await() }
                ?: return "retry:بانتظار تأكيد حفظ المفتاح من الخادم"
            if (chk.getString("k") != doc["k"]) "المفتاح لم يُحفظ" else { publishMirrors(id, repo); null }
        } catch (e: Exception) {
            "تعذر حفظ المفتاح: ${e.message.orEmpty().take(80)}"
        }
    }

    /** يقرأ ID.mirrors.json من كل إصدارات v-* في المستودع الأساسي ويكتب الروابط في vmirrors: التطبيق يتحدّث تلقائيًا بعد أي تغيير في المرايا */
    suspend fun refreshAllMirrors(): String {
        val repo = VidLink.repo(); val tok = VidLink.cfg().key.trim()
        if (repo.isBlank() || tok.isBlank()) return "✗ اربط مستودع الفيديو الأساسي أولًا"
        var n = 0; var page = 1
        while (page <= 20) {
            val r = Http.call("GET", "https://api.github.com/repos/$repo/releases?per_page=100&page=$page", hdr(tok))
            if (r.code != 200) return if (n > 0) "✓ تم تحديث $n فيديو (توقف عند صفحة $page: ${r.code})" else "✗ تعذر قراءة الإصدارات (${r.code})"
            val a = try { org.json.JSONArray(r.body) } catch (_: Exception) { break }
            if (a.length() == 0) break
            for (i in 0 until a.length()) {
                val t = a.getJSONObject(i).optString("tag_name")
                if (t.startsWith("v-")) { publishMirrors(t.removePrefix("v-"), repo); n++ }
            }
            page++
        }
        return "✓ تم تحديث روابط المرايا لـ $n فيديو في التطبيق"
    }

    // روابط المرايا اللي طلعها workflow التشفير (ID.mirrors.json) تتحفظ في قاعدة البيانات للتبديل التلقائي
    internal suspend fun publishMirrors(id: String, repo: String) {
        try {
            val txt = withContext(Dispatchers.IO) {
                Net.client.newCall(Request.Builder().url("https://github.com/$repo/releases/download/v-$id/$id.mirrors.json").build())
                    .execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
            }
            if (txt.isBlank()) return
            val o = org.json.JSONObject(txt)
            val m = HashMap<String, Any?>()
            o.keys().forEach { k ->
                val a = o.optJSONArray(k) ?: return@forEach
                m[k.replace(Regex("[^A-Za-z0-9]"), "_")] = (0 until a.length()).map { a.optString(it) }.filter { it.startsWith("http") }
            }
            if (m.isNotEmpty()) {
                // دمج بس: الروابط الموجودة (خصوصًا الخارجية اللي خط الأنابيب كتبها) مش بتتمسح ولا بتتبدّل. الجديد بيتضاف في الآخر.
                val ref = Repo.db.collection("vmirrors").document(id)
                val old = try { ref.get().await().data.orEmpty() } catch (_: Exception) { return }
                val merged = HashMap<String, Any?>()
                for ((k, v) in m) {
                    val cur = (old[k] as? List<*>).orEmpty().mapNotNull { it as? String }
                    merged[k] = (cur + (v as List<*>).mapNotNull { it as? String }).distinct()
                }
                ref.set(merged, com.google.firebase.firestore.SetOptions.merge()).await()
            }
        } catch (e: Exception) {
        }
    }
}

/**
 * حماية ملفات المستودع من الكتابة فوق نسخة أحدث. كل الأزرار اللي بترفع ملفات (fetch/enc/publish_apk/storage_usage/
 * mirror_sync/backup/site_get) كانت بتكتب نسخة التطبيق فوق اللي في المستودع من غير أي مقارنة، فأي تعديل يدوي
 * كان بيتمسح. القاعدة: لو آخر كوميت للملف بعد وقت تثبيت التطبيق الشغال، يعني حد عدّله بعد البناء، مانلمسوش.
 */
object RepoGuard {
    private fun installedAt(): Long = try {
        Repo.appCtx.packageManager.getPackageInfo(Repo.appCtx.packageName, 0).lastUpdateTime
    } catch (_: Throwable) { 0L }

    private fun sameRemote(body: String, text: String): Boolean = try {
        val remote = String(android.util.Base64.decode(JSONObject(body).optString("content").replace("\n", ""), android.util.Base64.DEFAULT), Charsets.UTF_8)
        remote == text
    } catch (_: Exception) { false }

    /** true = سيب الملف في المستودع زي ما هو (محتوى متطابق أو نسخة أحدث)، false = اكتب نسخة التطبيق */
    suspend fun newer(repo: String, tok: String, path: String, curBody: String, text: String): Boolean {
        if (sameRemote(curBody, text)) return true
        val mine = installedAt()
        if (mine <= 0L) return false
        val r = try {
            Http.call("GET", "https://api.github.com/repos/$repo/commits?path=$path&per_page=1",
                mapOf("Authorization" to "Bearer ${tok.trim()}", "Accept" to "application/vnd.github+json"))
        } catch (_: Exception) { null }
        if (r == null || r.code != 200) return false
        val at = try {
            val arr = org.json.JSONArray(r.body)
            if (arr.length() == 0) 0L else {
                val d = arr.getJSONObject(0).getJSONObject("commit").getJSONObject("committer").optString("date")
                java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US)
                    .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.parse(d)?.time ?: 0L
            }
        } catch (_: Exception) { 0L }
        if (at > mine) {
            Hub.log("repo", "ماتكتبش $path: نسخة المستودع أحدث من التطبيق")
            return true
        }
        return false
    }
}
