package com.filmko.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.tasks.await
import org.json.JSONArray
import org.json.JSONObject

/**
 * أماكن التحميل الخارجية — بنفس العقد اللي الـ workflow بيقراه حرفيًا:
 * مستند secrets/exttargets على القاعدتين، فيه حقل واحد _c = "1.1." + base64url(iv12 || ciphertext || tag16)،
 * AES-256-GCM بنفس مفتاح الختم (kid 1)، و AAD = "secrets/exttargets".
 * اللي جواه: {"v":1,"rows":[{"provider","name","cred","base","on"}]}
 *
 * القواعد اللي بنرفض نكسرها (من عقد الـ workflow): provider من الستة المسموحين،
 * name من 1 لـ32 حرف A-Za-z0-9_- ومالوش تكرار، ومفيش | ولا سطر جديد في أي حقل.
 * أي صف مش مطابق بيتجاهله الـ workflow، فإحنا مش بنكتبه من الأصل.
 */
object ExtRows {

    const val DOC = "exttargets"
    const val PATH = "secrets/exttargets"

    val PROVIDERS = listOf("telegram", "github", "hf", "pixeldrain", "kdrive", "pcloud", "cloudinary")

    /** صف GitHub بيتحفظ بعد فحص حقيقي: توكن بيكتب + مستودع عام */
    suspend fun saveGithub(name: String, token: String, repo: String): String {
        val r = repo.trim().removePrefix("https://github.com/").removeSuffix(".git").trim('/')
        val t = token.trim()
        if (!Regex("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$").matches(r)) return "✗ المستودع بالشكل owner/repo من غير رابط ولا .git"
        if (t.isBlank()) return "✗ التوكن فاضي"
        val chk = checkGithub(t, r)
        if (!chk.startsWith("✓")) return chk
        val res = setFields(name, t, r)
        return if (res.startsWith("✓")) "✓ $chk" else res
    }

    /** فحص GitHub قبل الحفظ: التوكن بيكتب؟ المستودع عام؟ */
    suspend fun checkGithub(token: String, repo: String): String = withContext(Dispatchers.IO) {
        val h = mapOf("Authorization" to "Bearer $token", "Accept" to "application/vnd.github+json")
        val who = Http.call("GET", "https://api.github.com/user", h)
        if (who.code == 401) return@withContext "✗ التوكن باظ أو اتشال (401)"
        if (who.code != 200) return@withContext "✗ GitHub مردش على فحص التوكن (${who.code})"
        val login = try { JSONObject(who.body).optString("login") } catch (_: Exception) { "" }
        val rep = Http.call("GET", "https://api.github.com/repos/$repo", h)
        if (rep.code == 404) return@withContext "✗ المستودع $repo مش موجود أو التوكن مش شايفه (404)"
        if (rep.code != 200) return@withContext "✗ تعذر قراءة المستودع (${rep.code})"
        val j = try { JSONObject(rep.body) } catch (_: Exception) { return@withContext "✗ رد المستودع مش مفهوم" }
        val push = j.optJSONObject("permissions")?.optBoolean("push", false) ?: false
        if (!push) return@withContext "✗ التوكن بيقرا بس مش بيكتب على $repo (محتاج Contents: write)"
        if (j.optBoolean("private", false)) return@withContext "✗ المستودع خاص — لازم يكون عام عشان الروابط تشتغل"
        "✓ $repo عام والتوكن ($login) بيكتب فيه"
    }

    /** حد رفع بوت تيليجرام — رقم من القاعدة (config/app.tgMaxMB) عشان تيليجرام بيغيّره */
    fun maxMb(): Int = try {
        val v = Repo.appCfg.value["tgMaxMB"]
        when (v) { is Number -> v.toInt(); is String -> v.trim().toIntOrNull() ?: 50; else -> 50 }
    } catch (_: Exception) { 50 }

    class Row(
        val provider: String,
        val name: String,
        val cred: String,
        val base: String,
        val on: Boolean
    ) {
        val ready: Boolean get() = cred.isNotBlank() && base.isNotBlank()
        /** توكن مقنّع للعرض: أول 4 وآخر 3 بس */
        fun masked(): String = when {
            cred.isBlank() -> "—"
            cred.length <= 9 -> "••••"
            else -> cred.take(4) + "…" + cred.takeLast(3)
        }
    }

    val rows = MutableStateFlow<List<Row>>(emptyList())
    val busy = MutableStateFlow(false)
    @Volatile var loadedOnce = false
        private set

    // ------------------------------------------------------------ القراءة

    private suspend fun readDoc(): Map<String, Any?>? {
        val d = withTimeoutOrNull(20_000L) { Repo.db.collection("secrets").document(DOC).get().await() } ?: return null
        if (!d.exists()) return null
        return d.data
    }

    /** يفك الختم. لو المستند مختوم وفك الختم فشل، بيرجع null — وساعتها مفيش أي كتابة فوقه */
    private fun parse(raw: Map<String, Any?>?): List<Row>? {
        if (raw == null) return emptyList()
        val m = Seal.open(PATH, raw)
        if (raw["_c"] != null && m.size == 1) return null
        val payload = (m["_p"] as? String).orEmpty()
        if (payload.isBlank()) return emptyList()
        val arr = try { JSONObject(payload).optJSONArray("rows") } catch (_: Exception) { null } ?: return emptyList()
        val out = ArrayList<Row>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(Row(o.optString("provider"), o.optString("name"), o.optString("cred"), o.optString("base"), o.optBoolean("on", true)))
        }
        return out
    }

    suspend fun load(): List<Row> {
        busy.value = true
        try {
            val list = parse(try { readDoc() } catch (_: Exception) { null }) ?: emptyList()
            rows.value = list
            loadedOnce = true
            return list
        } finally { busy.value = false }
    }

    // ------------------------------------------------------------ الحفظ (المستند كله، كل مرة)

    private fun validate(list: List<Row>): String? {
        val names = HashSet<String>()
        for (r in list) {
            if (r.provider !in PROVIDERS) return "✗ مزود مش معروف: ${r.provider}"
            if (r.name.length !in 1..32) return "✗ الاسم لازم من 1 لـ32 حرف"
            if (!Regex("^[A-Za-z0-9_-]+$").matches(r.name)) return "✗ الاسم: حروف إنجليزية وأرقام و_ و- بس"
            if (!names.add(r.name.lowercase())) return "✗ الاسم ${r.name} مكرر — لازم يكون فريد"
            for (v in listOf(r.cred, r.base)) {
                if (v.contains("|") || v.contains("\n") || v.contains("\r")) return "✗ ممنوع | أو سطر جديد في أي حقل"
            }
        }
        return null
    }

    private suspend fun save(list: List<Row>): String {
        if (Repo.auth.currentUser?.email == null) return "✗ لازم تدخل كأدمن الأول"
        validate(list)?.let { return it }
        val arr = JSONArray()
        for (r in list) arr.put(
            JSONObject().put("provider", r.provider).put("name", r.name)
                .put("cred", r.cred).put("base", r.base).put("on", r.on)
        )
        val payload = JSONObject().put("v", 1).put("rows", arr).toString()
        val blob = Seal.seal(PATH, mapOf("_p" to payload)) ?: return "✗ مفتاح الختم مش موجود في البناء — مفيش كتابة"
        return try {
            withTimeout(20_000L) {
                Repo.db.collection("secrets").document(DOC).set(mapOf("_c" to blob), com.google.firebase.firestore.SetOptions.merge()).await()
            }
            rows.value = list
            // قاعدة واحدة بس: مفيش كتابة على قاعدة تانية، ولا رسالة فشل لحفظ نجح فعلًا
            "✓ اتحفظ — الـ workflow هيقراه في التشغيل الجاي"
        } catch (e: Exception) {
            "✗ الحفظ فشل: " + (e.message ?: "").take(90).ifBlank { "مفيش رد" } + " — الصف مش متحفظ"
        }
    }

    // ------------------------------------------------------------ أوامر الصفوف

    suspend fun add(provider: String, name: String = ""): String {
        if (provider !in PROVIDERS) return "✗ مزود مش معروف"
        val cur = rows.value.toMutableList()
        var nm = name.trim().ifBlank { provider }
        var i = 2
        while (cur.any { it.name.equals(nm, true) }) { nm = provider + i; i++ }
        cur.add(Row(provider, nm, "", "", true))
        return save(cur)
    }

    /** إضافة أو تحديث صف بنفس الاسم في كتابة واحدة (المصادر: تحقق وأضف) */
    suspend fun upsert(provider: String, name: String, cred: String, base: String): String {
        if (provider !in PROVIDERS) return "✗ مزود مش معروف"
        val nm = name.trim()
        if (nm.isBlank()) return "✗ الاسم فاضي"
        val cur = rows.value.toMutableList()
        val i = cur.indexOfFirst { it.name.equals(nm, true) }
        if (i >= 0) cur[i] = Row(provider, cur[i].name, cred.trim(), base.trim(), cur[i].on)
        else cur.add(Row(provider, nm, cred.trim(), base.trim(), true))
        return save(cur)
    }

    suspend fun setFields(name: String, cred: String, base: String): String {
        val cur = rows.value.toMutableList()
        val i = cur.indexOfFirst { it.name == name }
        if (i < 0) return "✗ الصف مش موجود"
        cur[i] = Row(cur[i].provider, cur[i].name, cred.trim(), base.trim(), cur[i].on)
        return save(cur)
    }

    suspend fun setOn(name: String, on: Boolean): String {
        val cur = rows.value.toMutableList()
        val i = cur.indexOfFirst { it.name == name }
        if (i < 0) return "✗ الصف مش موجود"
        cur[i] = Row(cur[i].provider, cur[i].name, cur[i].cred, cur[i].base, on)
        return save(cur)
    }

    suspend fun remove(name: String): String {
        val cur = rows.value.filterNot { it.name == name }
        return save(cur)
    }

    fun active(provider: String? = null): List<Row> =
        rows.value.filter { (provider == null || it.provider == provider) && it.on && it.ready }

    /** كل التوكنات المفعّلة لتيليجرام، بالترتيب — الـ workflow بيوزع الرفع عليهم */
    fun telegramTokens(): List<String> =
        rows.value.filter { it.provider == "telegram" && it.on }
            .flatMap { it.cred.split(",") }.map { it.trim() }.filter { it.isNotBlank() }

    fun telegramChat(): String = rows.value.firstOrNull { it.provider == "telegram" && it.on && it.base.isNotBlank() }?.base.orEmpty()

    // ------------------------------------------------------------ التحقق

    suspend fun verify(name: String): String = withContext(Dispatchers.IO) {
        val r = rows.value.firstOrNull { it.name == name } ?: return@withContext "✗ الصف مش موجود"
        when (r.provider) {
            "telegram" -> verifyTg(r)
            "github" -> checkGithub(r.cred, r.base)
            else -> "• التحقق الحقيقي لسه متبني لتيليجرام بس. الصف محفوظ ومكتوب للـ workflow، بس مش هقول عليه أخضر من غير اختبار كتابة حقيقي."
        }
    }

    /** فحص كل بوت في الصف بالتوالي، والقناة بتتفحص على أول بوت شغال */
    private suspend fun verifyTg(r: Row): String = withContext(Dispatchers.IO) {
        val toks = tokensOf(r.cred)
        if (toks.isEmpty()) return@withContext "✗ مفيش توكن"
        val dead = mutableListOf<Int>()
        var first = -1
        for ((i, t) in toks.withIndex()) {
            val c = Http.call("GET", "https://api.telegram.org/bot$t/getMe")
            if (c.code == 200) { if (first < 0) first = i } else dead += (i + 1)
        }
        if (first < 0) return@withContext "✗ كل البوتات بايظة (" + dead.joinToString(", ") { "رقم $it" } + ")"
        val one = verifyTgOne(r, toks[first])
        val sum = "✓ ${toks.size - dead.size} من ${toks.size} بوت شغال" +
            (if (dead.isNotEmpty()) " — بايظ: " + dead.joinToString(", ") { "رقم $it" } else "")
        if (one.startsWith("✓")) sum + "\n" + one.removePrefix("✓").trim() else one + "\n" + sum
    }

    private suspend fun verifyTgOne(r: Row, tok: String): String = withContext(Dispatchers.IO) {
        val toks = tokensOf(r.cred)
        val base = "https://api.telegram.org/bot" + tok
        val me = Http.call("GET", "$base/getMe")
        if (me.code == 401) return@withContext "✗ التوكن باظ أو اتشال (401)"
        if (me.code != 200) return@withContext "✗ تيليجرام مردش على getMe (${me.code})"
        val botId = try { JSONObject(me.body).optJSONObject("result")?.optLong("id") ?: 0L } catch (_: Exception) { 0L }
        val botName = try { JSONObject(me.body).optJSONObject("result")?.optString("username").orEmpty() } catch (_: Exception) { "" }
        var chat = r.base
        if (chat.isBlank()) {
            chat = findChat(base) ?: return@withContext "✗ البوت @$botName شغال بس مش لاقي القناة. ضيفه أدمن في القناة وابعت رسالة واحدة فيها، وبعدها اضغط تحقق تاني"
            save(rows.value.map { if (it.name == r.name) Row(it.provider, it.name, it.cred, chat, it.on) else it })
        }
        val send = Http.call("POST", "$base/sendMessage", emptyMap(),
            JSONObject().put("chat_id", chat).put("text", "Filmko: رسالة تحقق، هتتشال حالًا").toString())
        if (send.code != 200) {
            val d = try { JSONObject(send.body).optString("description") } catch (_: Exception) { "" }
            return@withContext "✗ ماقدرتش أبعت في القناة ($chat): " + d.ifBlank { "كود ${send.code}" }
        }
        val mid = try { JSONObject(send.body).optJSONObject("result")?.optLong("message_id") ?: 0L } catch (_: Exception) { 0L }
        val del = if (mid > 0) Http.call("POST", "$base/deleteMessage", emptyMap(), JSONObject().put("chat_id", chat).put("message_id", mid).toString()) else null
        val mem = Http.call("GET", "$base/getChatMember?chat_id=$chat&user_id=$botId")
        val st = try { JSONObject(mem.body).optJSONObject("result")?.optString("status").orEmpty() } catch (_: Exception) { "" }
        val canPost = try { JSONObject(mem.body).optJSONObject("result")?.optBoolean("can_post_messages", false) ?: false } catch (_: Exception) { false }
        if (st != "administrator" && st != "creator") return@withContext "✗ @$botName بيبعت في $chat بس مش أدمن فيها — ضيفه أدمن"
        if (!canPost) return@withContext "✗ @$botName أدمن في $chat بس من غير صلاحية النشر — فعّل «نشر الرسائل»"
        val extra = if (toks.size > 1) " (ومعاه ${toks.size - 1} توكن تاني في الصف للرفع بالتوازي)" else ""
        if (del?.code == 200) "✓ @$botName شغال في $chat: بعتنا وقرينا ومسحنا، وأدمن بينشر$extra"
        else "⚠ بعتنا في $chat والأدمن مؤكد، بس مسح رسالة التحقق فشل — امسحها بإيدك"
    }

    /** إيجاد chat_id من تحديثات البوت: my_chat_member لما يتضاف أدمن، أو channel_post لما حد يبعت */
    private suspend fun findChat(base: String): String? {
        var ups = Http.call("GET", "$base/getUpdates?timeout=0&allowed_updates=%5B%22my_chat_member%22%2C%22channel_post%22%2C%22message%22%5D")
        if (ups.code == 409) {
            Http.call("POST", "$base/deleteWebhook", emptyMap(), JSONObject().put("drop_pending_updates", false).toString())
            ups = Http.call("GET", "$base/getUpdates?timeout=0")
        }
        if (ups.code != 200) return null
        val arr = try { JSONObject(ups.body).optJSONArray("result") } catch (_: Exception) { null } ?: return null
        var best: String? = null
        for (i in 0 until arr.length()) {
            val u = arr.optJSONObject(i) ?: continue
            val m = u.optJSONObject("my_chat_member") ?: u.optJSONObject("channel_post") ?: u.optJSONObject("message") ?: continue
            val c = m.optJSONObject("chat") ?: continue
            val id = c.optLong("id")
            val type = c.optString("type")
            if (id == 0L) continue
            if (type == "channel" || type == "supergroup" || type == "group") best = id.toString()
        }
        return best
    }

    /** اسم البوت من getMe — بيتعرض في خطوات الإنشاء السريع */
    suspend fun botName(name: String): String = withContext(Dispatchers.IO) {
        val r = rows.value.firstOrNull { it.name == name } ?: return@withContext "✗ الصف مش موجود"
        val tok = r.cred.split(",").firstOrNull()?.trim().orEmpty()
        if (tok.isBlank()) return@withContext "✗ مفيش توكن محفوظ"
        val me = Http.call("GET", "https://api.telegram.org/bot$tok/getMe")
        if (me.code == 401) return@withContext "✗ التوكن باظ (401)"
        if (me.code != 200) return@withContext "✗ تيليجرام مردش (${me.code})"
        val u = try { JSONObject(me.body).optJSONObject("result")?.optString("username").orEmpty() } catch (_: Exception) { "" }
        if (u.isBlank()) "✗ getMe رجع من غير username" else u
    }

    // ===== بوتات تيليجرام: الصف الواحد بيشيل توكنات كتير مفصولة بفاصلة،
    // والـ workflow بيقراها بنفس الترتيب: الجزء n بيروح للبوت (n-1) mod العدد =====

    /** التوكنات في الصف بترتيبها — نفس الترتيب اللي الـ workflow بيرقّم بيه الأجزاء */
    fun tokensOf(cred: String): List<String> = cred.split(",").map { it.trim() }.filter { it.isNotBlank() }

    class Bot(val i: Int, val token: String, val username: String, val ok: Boolean, val note: String) {
        fun masked(): String = if (token.length <= 9) "••••" else token.take(6) + "…" + token.takeLast(3)
    }

    /** حالة كل بوت في الصف: getMe لكل واحد، عشان البوت البايظ يبان قبل التشغيل */
    suspend fun bots(name: String): List<Bot> = withContext(Dispatchers.IO) {
        val r = rows.value.firstOrNull { it.name == name } ?: return@withContext emptyList()
        tokensOf(r.cred).mapIndexed { i, t ->
            val me = Http.call("GET", "https://api.telegram.org/bot$t/getMe")
            if (me.code == 200) {
                val u = try { JSONObject(me.body).optJSONObject("result")?.optString("username").orEmpty() } catch (_: Exception) { "" }
                Bot(i, t, u, true, "شغال")
            } else Bot(i, t, "", false, if (me.code == 401) "التوكن باظ" else "تيليجرام مردش (${me.code})")
        }
    }

    /** إضافة بوت جديد للصف: فحص getMe الأول، وبعدين بيتحفظ في آخر الترتيب (الترتيب مش بيتغيّر لباقي البوتات) */
    suspend fun addBot(name: String, token: String): String = withContext(Dispatchers.IO) {
        val t = token.trim()
        if (t.isBlank()) return@withContext "✗ التوكن فاضي"
        if (!Regex("^[0-9]{5,}:[A-Za-z0-9_-]{20,}$").matches(t)) return@withContext "✗ شكل التوكن غلط — شكله 123456789:AA…"
        val r = rows.value.firstOrNull { it.name == name } ?: return@withContext "✗ الصف مش موجود"
        val cur = tokensOf(r.cred)
        if (cur.contains(t)) return@withContext "✗ البوت ده مضاف خلاص"
        val me = Http.call("GET", "https://api.telegram.org/bot$t/getMe")
        if (me.code == 401) return@withContext "✗ التوكن باظ أو اتشال (401)"
        if (me.code != 200) return@withContext "✗ تيليجرام مردش على البوت الجديد (${me.code})"
        val u = try { JSONObject(me.body).optJSONObject("result")?.optString("username").orEmpty() } catch (_: Exception) { "" }
        val res = setFields(name, (cur + t).joinToString(","), r.base)
        if (!res.startsWith("✓")) return@withContext res
        "✓ ضفت @$u — الصف بقى ${cur.size + 1} بوت"
    }

    /** تعديل توكن بوت واحد في مكانه بنفس الترتيب */
    suspend fun setBot(name: String, index: Int, token: String): String = withContext(Dispatchers.IO) {
        val t = token.trim()
        if (t.isBlank()) return@withContext "✗ التوكن فاضي"
        if (!Regex("^[0-9]{5,}:[A-Za-z0-9_-]{20,}$").matches(t)) return@withContext "✗ شكل التوكن غلط — شكله 123456789:AA…"
        val r = rows.value.firstOrNull { it.name == name } ?: return@withContext "✗ الصف مش موجود"
        val cur = tokensOf(r.cred).toMutableList()
        if (index !in cur.indices) return@withContext "✗ البوت مش موجود"
        if (cur[index] == t) return@withContext "✓ زي ما هو"
        if (cur.contains(t)) return@withContext "✗ التوكن ده موجود في بوت تاني في نفس الصف"
        val me = Http.call("GET", "https://api.telegram.org/bot$t/getMe")
        if (me.code == 401) return@withContext "✗ التوكن الجديد باظ (401)"
        if (me.code != 200) return@withContext "✗ تيليجرام مردش على التوكن الجديد (${me.code})"
        cur[index] = t
        val res = setFields(name, cur.joinToString(","), r.base)
        if (!res.startsWith("✓")) return@withContext res
        "✓ اتعدّل بوت ${index + 1} — الترتيب زي ما هو"
    }

    /** شيل بوت من الصف. آخر بوت: الصف بيفضل بتوكن فاضي بدل ما يتمسح */
    suspend fun removeBot(name: String, index: Int): String = withContext(Dispatchers.IO) {
        val r = rows.value.firstOrNull { it.name == name } ?: return@withContext "✗ الصف مش موجود"
        val cur = tokensOf(r.cred).toMutableList()
        if (index !in cur.indices) return@withContext "✗ البوت مش موجود"
        cur.removeAt(index)
        val res = setFields(name, cur.joinToString(","), r.base)
        if (!res.startsWith("✓")) return@withContext res
        if (cur.isEmpty()) "✓ اتشال — مفيش بوت في الصف دلوقتي" else "✓ اتشال — فاضل ${cur.size} بوت"
    }

    /** عدد الرسائل المتوقّع لفيلم بحجم معيّن: كل رسالة تحت حد البوت */
    fun partsFor(bytes: Long): Int {
        if (bytes <= 0) return 0
        val cap = maxMb().toLong() * 1024L * 1024L
        if (cap <= 0) return 0
        return ((bytes + cap - 1) / cap).toInt()
    }

    fun summary(): String {
        val all = rows.value
        if (all.isEmpty()) return "مفيش أماكن لسه"
        val on = all.count { it.on && it.ready }
        return "$on من ${all.size} مفعّل — كلهم بياخدوا الملف في نفس الوقت (حد الرسالة ${maxMb()} ميجا)"
    }
}
