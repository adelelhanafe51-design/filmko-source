package com.filmko.app

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

// قناة الطوارئ الثالثة: صندوق رسائل على Cloudflare Worker (مستقل عن Firebase وGitHub).
// - النص مختوم بنفس مفتاح الختم (Seal) قبل ما يخرج من الجهاز، والـWorker بيشوف نص مشفّر بس.
// - مفتاح التوقيع (AK) مش في الكود: متشفّر جوه BLOB بمفتاح مشتق من الرقم السري (PBKDF2)، فالأدمن بيكتب الرقم بس.
// - كل طلب موقّع HMAC-SHA256 (الطريقة + المسار + الوقت + الجسم)، والـWorker بيرفض أي طلب غير موقّع أو قديم.
object Cf {
    private const val URL = "https://filmko-mailbox.maser0000000.workers.dev"
    private const val BLOB = "5h0bUyFslYYwFQJWJCvuvQw0YftZSVtBJUxp46jHHixYK7peFnD9TUZi5HtOdcklXQTFyHZ92g9Vuan30GiA2fBMZ_1ttUmf8RokhNFQJcLWxPrA4gES"
    @Volatile private var ak = ""

    fun ready() = ak.isNotBlank()

    fun unlock(pin: String): Boolean {
        if (ak.isNotBlank()) return true
        return try {
            val raw = Base64.decode(BLOB, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
            val k = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(pin.trim().toCharArray(), raw.copyOfRange(0, 16), 200_000, 256)).encoded
            val ci = Cipher.getInstance("AES/GCM/NoPadding")
            ci.init(Cipher.DECRYPT_MODE, SecretKeySpec(k, "AES"), GCMParameterSpec(128, raw, 16, 12))
            ci.updateAAD("filmko-cf".toByteArray())
            ak = String(ci.doFinal(raw, 28, raw.size - 28), Charsets.UTF_8); true
        } catch (_: Throwable) { false }
    }

    private fun sign(method: String, path: String, t: String, body: String): String {
        val m = Mac.getInstance("HmacSHA256"); m.init(SecretKeySpec(ak.toByteArray(), "HmacSHA256"))
        return m.doFinal((method + "\n" + path + "\n" + t + "\n" + body).toByteArray()).joinToString("") { "%02x".format(it) }
    }
    private suspend fun call(method: String, path: String, body: String = ""): Http.Res {
        val t = System.currentTimeMillis().toString()
        return Http.call(method, URL + path, mapOf("x-t" to t, "x-s" to sign(method, path, t, body)), if (method == "POST") body else null)
    }

    suspend fun load(pin: String): Boolean {
        if (!unlock(pin)) { if (pin.isNotBlank()) SupportChat.err.value = "الرقم السري غلط"; return false }
        val r = call("GET", "/list")
        if (r.code !in 200..299) { SupportChat.err.value = if (r.code == -1) "مفيش اتصال بالإنترنت" else "قناة الطوارئ مش متاحة (${r.code})"; return false }
        val a = try { JSONArray(r.body) } catch (_: Throwable) { return false }
        val out = ArrayList<SupportChat.Msg>()
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            val raw = try { Base64.decode(o.optString("ct"), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING) } catch (_: Throwable) { continue }
            val pl = Seal.openBytes("cfmsg", raw) ?: continue
            val m = try { JSONObject(String(pl, Charsets.UTF_8)) } catch (_: Throwable) { continue }
            out.add(SupportChat.Msg("c" + o.optString("id"), m.optString("from"), m.optString("text"), m.optLong("at"), m.optBoolean("diag")))
        }
        SupportChat.msgs.value = out.sortedBy { it.at }; SupportChat.err.value = ""; return true
    }

    suspend fun send(pin: String, text: String, diag: Boolean): Boolean {
        if (!unlock(pin)) { if (pin.isNotBlank()) SupportChat.err.value = "الرقم السري غلط"; return false }
        val pl = JSONObject().put("from", "admin").put("text", text).put("diag", diag).put("at", System.currentTimeMillis()).toString()
        val sealed = Seal.sealBytes("cfmsg", pl.toByteArray(Charsets.UTF_8)) ?: run { SupportChat.err.value = "مفتاح التشفير غير متاح"; return false }
        val r = call("POST", "/put?f=u", Base64.encodeToString(sealed, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING))
        if (r.code !in 200..299) { SupportChat.err.value = "تعذر الإرسال (${r.code})"; return false }
        load(pin); return true
    }
}
