package com.filmko.app

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

// ختم البيانات الوصفية (الاسم والبوستر والقصة والروابط...) في حقل واحد "_c".
// الصيغة: "1.<kid>.<base64url(iv12 + ciphertext + tag16)>"، وAES-256-GCM وربط بمعرّف الوثيقة (AAD).
// القارئ يقبل وثيقة عادية (بدون _c) وختمًا معًا. لو الحقل العادي موجود يغلب على المختوم
// (عشان تعديل الأدمن ما يضيعش). المفتاح بيدخل وقت البناء من ملف خارج الريبو (SEAL_KEY_FILE) ومحفوظ في الخزنة.
object Seal {
    private val keys: Map<Int, ByteArray> by lazy {
        val b = try { BuildConfig.SEAL_KEY } catch (_: Throwable) { "" }
        val raw = try { Base64.decode(b, Base64.DEFAULT) } catch (_: Exception) { ByteArray(0) }
        if (raw.size == 32) mapOf(1 to raw) else emptyMap()
    }
    private val cache = ConcurrentHashMap<String, Map<String, Any?>>()

    fun open(id: String, m: Map<String, Any?>): Map<String, Any?> {
        val c = m["_c"] as? String ?: return m
        val key = id + "|" + c
        val inner = cache[key] ?: run {
            val d = try { decrypt(id, c) } catch (_: Throwable) { null } ?: return m
            if (cache.size > 4000) cache.clear()
            cache[key] = d; d
        }
        val out = HashMap<String, Any?>(inner)
        for ((k, v) in m) if (k != "_c") out[k] = v
        return out
    }

    /** يختم خريطة في "_c" (نفس الصيغة)، بدون مفتاح في البناء بيرجع null (ما نكتبش نص مكشوف بالغلط) */
    fun seal(id: String, m: Map<String, Any?>): String? {
        val k = keys[1] ?: return null
        val iv = ByteArray(12).also { java.security.SecureRandom().nextBytes(it) }
        val ci = Cipher.getInstance("AES/GCM/NoPadding")
        ci.init(Cipher.ENCRYPT_MODE, SecretKeySpec(k, "AES"), GCMParameterSpec(128, iv))
        ci.updateAAD(id.toByteArray())
        val ct = ci.doFinal(JSONObject(m).toString().toByteArray(Charsets.UTF_8))
        return "1.1." + Base64.encodeToString(iv + ct, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    /**
     * توكن الرابط للمشاركة: HMAC-SHA256 بمفتاح الختم الخام (32 بايت بعد فك base64) على معرّف وثيقة المنشور
     * كـUTF-8، أول 16 بايت، base64url بدون حشو = 22 حرف. ثابت للمنشور الواحد ومستحيل التخمين (128 بت)،
     * ومابيتقراش منه لا الرقم ولا المعرّف.
     */
    fun linkToken(id: String): String? {
        val k = keys[1] ?: return null
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(k, "HmacSHA256"))
        val full = mac.doFinal(id.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(full.copyOf(16), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    /** يختم بايتات (مرفقات): iv12 + ct + tag، وAAD = المسار */
    fun sealBytes(aad: String, data: ByteArray): ByteArray? {
        val k = keys[1] ?: return null
        val iv = ByteArray(12).also { java.security.SecureRandom().nextBytes(it) }
        val ci = Cipher.getInstance("AES/GCM/NoPadding")
        ci.init(Cipher.ENCRYPT_MODE, SecretKeySpec(k, "AES"), GCMParameterSpec(128, iv))
        ci.updateAAD(aad.toByteArray())
        return iv + ci.doFinal(data)
    }
    fun openBytes(aad: String, raw: ByteArray): ByteArray? = try {
        val k = keys[1] ?: return null
        val ci = Cipher.getInstance("AES/GCM/NoPadding")
        ci.init(Cipher.DECRYPT_MODE, SecretKeySpec(k, "AES"), GCMParameterSpec(128, raw, 0, 12))
        ci.updateAAD(aad.toByteArray())
        ci.doFinal(raw, 12, raw.size - 12)
    } catch (_: Throwable) { null }

    private fun decrypt(id: String, c: String): Map<String, Any?>? {
        val p = c.split(".", limit = 3)
        if (p.size != 3 || p[0] != "1") return null
        val k = keys[p[1].toIntOrNull() ?: return null] ?: return null
        val raw = Base64.decode(p[2], Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        if (raw.size < 29) return null
        val ci = Cipher.getInstance("AES/GCM/NoPadding")
        ci.init(Cipher.DECRYPT_MODE, SecretKeySpec(k, "AES"), GCMParameterSpec(128, raw, 0, 12))
        ci.updateAAD(id.toByteArray())
        val pt = ci.doFinal(raw, 12, raw.size - 12)
        return toMap(JSONObject(String(pt, Charsets.UTF_8)))
    }

    private fun toMap(o: JSONObject): Map<String, Any?> {
        val r = HashMap<String, Any?>()
        for (k in o.keys()) r[k] = conv(o.get(k))
        return r
    }
    private fun conv(v: Any?): Any? = when (v) {
        is JSONObject -> toMap(v)
        is JSONArray -> (0 until v.length()).map { conv(v.get(it)) }
        JSONObject.NULL -> null
        else -> v
    }
}
