package com.filmko.app

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

// =====================================================================
//  مصادر متعددة: كل خدمة (رفع، تحميل، قاعدة بيانات، نسخ احتياطي) ليها قائمة مصادر
//  - مفيش أساسي ومفيش احتياطي ومفيش تهدئة: كل مصدر مفعّل بيشارك في نفس الوقت (قاعدة Pool واحدة)
//  - التحكم الوحيد: زرار مفعّل/متوقف
//  - الشغل بيتوزع على الكل، ولو واحد وقع نصيبه يروح على اللي بعده
//  - النسخ من مصدر للي بعده: replicate()، والدوال الفعلية للنسخ بتتوصل لكل خدمة لوحدها
// =====================================================================

object Sources {
    const val VIDEO = "video"
    const val DOWNLOAD = "download"
    const val BACKUP = "backup"

    val SERVICES: List<Pair<String, String>> = listOf(
        VIDEO to "رفع الفيديو",
        DOWNLOAD to "التحميل",
        BACKUP to "النسخ الاحتياطي"
    )


    data class Src(
        val id: String,
        val name: String,
        val key: String,
        val extra: Map<String, String>,
        val enabled: Boolean
    )

    data class Chain(val items: List<Src>, val rotateEvery: Int, val counter: Int)

    val chains = MutableStateFlow<Map<String, Chain>>(emptyMap())
    private val cursor = HashMap<String, Int>()

    private fun docName(svc: String) = "src_$svc"

    // حقول إضافية لكل خدمة (غير المفتاح والمستودع/الرابط)
    fun extraFields(svc: String): List<Pair<String, String>> = when (svc) {
        else -> emptyList()
    }

    // المفتاح الإضافي لكل خدمة: الفيديو = المستودع، الباقي = الرابط
    fun extraKey(svc: String): String = if (svc == VIDEO || svc == BACKUP) "repo" else "url"

    fun chain(svc: String): Chain = chains.value[svc] ?: Chain(emptyList(), 1, 0)
    fun items(svc: String): List<Src> = chain(svc).items

    fun newId(): String =
        java.lang.Long.toString(System.currentTimeMillis(), 36) +
            (1..3).map { "abcdefghijklmnopqrstuvwxyz0123456789"[(Math.random() * 36).toInt()] }.joinToString("")

    /** كل مصدر مفعّل ومعاه مفتاح = بيشارك. مفيش ترتيب أولوية ولا تهدئة */
    fun pool(svc: String): List<Src> = items(svc).filter { it.enabled && it.key.isNotBlank() }

    /** اللي عليه الدور: الشغل بيتوزع على الكل بدل ما يقع كله على واحد */
    fun pick(svc: String): Src? {
        val p = pool(svc)
        if (p.isEmpty()) return null
        val i = Math.floorMod(cursor[svc] ?: 0, p.size)
        cursor[svc] = i + 1
        return p[i]
    }

    /** ترتيب إعادة التوزيع: اللي عليه الدور الأول وبعده الباقي */
    fun retryOrder(svc: String): List<Src> {
        val p = pool(svc)
        if (p.isEmpty()) return emptyList()
        val start = pick(svc) ?: p.first()
        return listOf(start) + p.filter { it.id != start.id }
    }

    // ---------------------------------------------------------- حفظ وتحميل
    private fun parseSrc(m: Map<*, *>?): Src? {
        if (m == null) return null
        val id = m["id"] as? String ?: return null
        val extra = (m["extra"] as? Map<*, *>)
            ?.entries?.associate { it.key.toString() to it.value.toString() }.orEmpty()
        return Src(
            id = id,
            name = (m["name"] as? String).orEmpty(),
            key = (m["key"] as? String).orEmpty(),
            extra = extra,
            enabled = (m["enabled"] as? Boolean) ?: true
        )
    }

    suspend fun loadAll() {
        val m = HashMap<String, Chain>()
        for ((svc, _) in SERVICES) {
            try {
                val d = withTimeoutOrNull(15_000L) {
                    Repo.db.collection("secrets").document(docName(svc)).get().await()
                }
                if (d != null && d.exists()) {
                    val data = Seal.open("secrets/${docName(svc)}", d.data ?: emptyMap())
                    val list = (data["items"] as? List<*>).orEmpty().mapNotNull { parseSrc(it as? Map<*, *>) }
                    val rot = ((data["rotateEvery"] as? Number)?.toInt() ?: 1).coerceIn(1, 2)
                    val cnt = (data["counter"] as? Number)?.toInt() ?: 0
                    m[svc] = Chain(list, rot, cnt)
                }
            } catch (e: Exception) {
            }
        }
        // مصادر النسخ الاحتياطي ليها نسخة على الجهاز: لو القاعدة ضاعت أو اتبدّلت، الاستعادة تفضل شغالة
        if (m[BACKUP] == null || m[BACKUP]!!.items.isEmpty()) loadLocalBackup()?.let { m[BACKUP] = it }
        chains.value = chains.value + m
        try { Vault.pullPass() } catch (_: Exception) {}
        seedVideo()
    }

    private fun loadLocalBackup(): Chain? = try {
        val a = org.json.JSONArray(Repo.prefs.getString("bk_src_local", "[]"))
        val l = (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            val ex = HashMap<String, String>()
            o.optJSONObject("extra")?.let { e -> e.keys().forEach { k -> ex[k] = e.optString(k) } }
            Src(o.getString("id"), o.optString("name"), o.optString("key"), ex, o.optBoolean("enabled", true))
        }
        if (l.isEmpty()) null else Chain(l, 1, 0)
    } catch (_: Exception) { null }

    private fun saveLocalBackup() {
        val a = org.json.JSONArray()
        chain(BACKUP).items.forEach { s ->
            a.put(org.json.JSONObject().put("id", s.id).put("name", s.name).put("key", s.key).put("enabled", s.enabled)
                .put("extra", org.json.JSONObject(s.extra as Map<*, *>)))
        }
        Repo.prefs.edit().putString("bk_src_local", a.toString()).apply()
    }

    private fun bodyFor(svc: String): Map<String, Any> {
        val c = chain(svc)
        val items = c.items.map { s ->
            hashMapOf<String, Any>(
                "id" to s.id,
                "name" to s.name,
                "key" to s.key,
                "enabled" to s.enabled,
                "extra" to HashMap<String, Any>(s.extra)
            )
        }
        val data = hashMapOf<String, Any>(
            "items" to items,
            "rotateEvery" to c.rotateEvery,
            "counter" to c.counter
        )
        // ختم المستند: التوكنات ما تتخزنش نص عادي. القارئ Seal.open بيقبل المختوم والنص العادي مع بعض
        val blob = Seal.seal("secrets/${docName(svc)}", data)
        return if (blob != null) mapOf("_c" to blob) else data
    }

    suspend fun save(svc: String) {
        if (svc == BACKUP) saveLocalBackup()
        val body = bodyFor(svc)
        withTimeoutOrNull(15_000L) {
            Repo.db.collection("secrets").document(docName(svc)).set(body).await()
        }
    }

    /**
     * يكتب نفس مستند السلسلة على كل قاعدة بيانات تانية (البديلة) ويقرأه تاني للتأكيد.
     * بيحتاج الرقم السري في الجلسة الحالية (بيدخل بنفس حساب الإدارة على القاعدة التانية). الأساسي بيتحفظ بـ save.
     * يرجّع سطر لكل قاعدة: ✓ أو ✗ مع السبب.
     */
    suspend fun mirrorToAlts(svc: String): List<String> = withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
        val ctx = Repo.appCtx
        val cur = try { Repo.db.app.options.projectId.orEmpty() } catch (_: Exception) { "" }
        val others = DbSwitch.alts(ctx).filter { it.projectId != cur }
        if (others.isEmpty()) return@withContext listOf("(مفيش قاعدة تانية مسجلة)")
        val pin = Repo.sessionPin ?: return@withContext others.map { "✗ ${it.projectId}: ادخل الإدارة تاني بالرقم السري عشان يتسجل على القاعدة دي" }
        val body = bodyFor(svc)
        val out = ArrayList<String>()
        for (a in others) {
            var app: com.google.firebase.FirebaseApp? = null
            try {
                val o = com.google.firebase.FirebaseOptions.Builder().setApiKey(a.apiKey).setApplicationId(a.appId).setProjectId(a.projectId).build()
                app = com.google.firebase.FirebaseApp.initializeApp(ctx.applicationContext, o, "mir" + System.currentTimeMillis())
                val au = com.google.firebase.auth.FirebaseAuth.getInstance(app!!)
                withTimeout(20_000L) { au.signInWithEmailAndPassword(Repo.ADMIN_EMAIL, Repo.PREFIX + pin).await() }
                val doc = com.google.firebase.firestore.FirebaseFirestore.getInstance(app).collection("secrets").document(docName(svc))
                withTimeout(20_000L) { doc.set(body).await() }
                val back = withTimeout(20_000L) { doc.get().await() }
                val n = (Seal.open("secrets/${docName(svc)}", back.data ?: emptyMap())["items"] as? List<*>)?.size ?: -1
                out.add(if (n == chain(svc).items.size) "✓ ${a.projectId}: اتسجل ($n)" else "✗ ${a.projectId}: القراءة بعد الكتابة مش مطابقة")
            } catch (e: Exception) {
                val m = e.message.orEmpty()
                out.add("✗ ${a.projectId}: " + when {
                    m.contains("PERMISSION_DENIED", true) -> "مرفوض (الرقم السري أو القواعد على القاعدة دي)"
                    m.contains("password", true) || m.contains("credential", true) || m.contains("INVALID_LOGIN", true) -> "دخول الإدارة فشل على القاعدة دي"
                    else -> m.take(100).ifBlank { "مفيش رد" }
                })
            } finally { try { app?.delete() } catch (_: Exception) {} }
        }
        out
    }

    private fun put(svc: String, c: Chain) {
        chains.value = chains.value + (svc to c)
    }

    // ---------------------------------------------------------- إضافة وتعديل وحذف وترتيب
    suspend fun add(svc: String, name: String, key: String, extra: Map<String, String>): Src {
        val s = Src(
            id = newId(),
            name = name.trim().ifBlank { "مصدر ${items(svc).size + 1}" },
            key = key.trim(),
            extra = extra,
            enabled = true
        )
        val c = chain(svc)
        put(svc, c.copy(items = c.items + s))
        try { save(svc) } catch (e: Exception) {
            // تراجع: ما نسيبش مصدر وهمي ظاهر في الشاشة وهو ما اتحفظش
            put(svc, chain(svc).copy(items = chain(svc).items.filter { it.id != s.id }))
            throw e
        }
        return s
    }

    suspend fun addFirst(svc: String, name: String, key: String, extra: Map<String, String>): Src {
        val s = Src(newId(), name.trim(), key.trim(), extra, true)
        val c = chain(svc)
        put(svc, c.copy(items = listOf(s) + c.items))
        save(svc)
        return s
    }

    suspend fun update(svc: String, s: Src) {
        val c = chain(svc)
        put(svc, c.copy(items = c.items.map { if (it.id == s.id) s else it }))
        save(svc)
    }

    suspend fun remove(svc: String, id: String) {
        val c = chain(svc)
        put(svc, c.copy(items = c.items.filter { it.id != id }))
        // الصف بيختفي من الشاشة أول ما القائمة تتحدّث فبيتلغي الـscope بتاعه: الحفظ لازم يكمّل غصب عنه وإلا الحذف يطلع "فشل" وهو نجح
        withContext(kotlinx.coroutines.NonCancellable) {
            save(svc)
            try { mirrorToAlts(svc) } catch (_: Exception) {}
        }
    }

    // dir = -1 يطلع المصدر لفوق (أولوية أعلى)، dir = +1 ينزله
    suspend fun move(svc: String, id: String, dir: Int) {
        val c = chain(svc)
        val i = c.items.indexOfFirst { it.id == id }
        val j = i + dir
        if (i < 0 || j !in c.items.indices) return
        val l = c.items.toMutableList()
        java.util.Collections.swap(l, i, j)
        put(svc, c.copy(items = l))
        save(svc)
    }

    suspend fun setRotate(svc: String, every: Int) {
        put(svc, chain(svc).copy(rotateEvery = every.coerceIn(1, 2)))
        save(svc)
    }

    // ---------------------------------------------------------- التشغيل
    // مفيش أساسي ومفيش احتياطي: كل مفعّل بياخد شغله في نفس الوقت، ولو وقع بيتبدّل للي بعده
    suspend fun <T : Any> run(svc: String, op: suspend (Src) -> T?): T? {
        val order = retryOrder(svc)
        if (order.isEmpty()) return null
        for (s in order) {
            val r = try { op(s) } catch (e: Exception) { null }
            if (r != null) return r
            SysLog.add("تعذر ${s.name} (${SERVICES.firstOrNull { it.first == svc }?.second ?: svc}) وجرّبنا اللي بعده")
        }
        return null
    }

    // كل مصدر ينسخ للي بعده. copy(from, to) بيرجّع true لو نجح. بيرجّع عدد النسخ الناجحة
    suspend fun replicate(svc: String, copy: suspend (Src, Src) -> Boolean): Int {
        val list = items(svc).filter { it.enabled }
        var ok = 0
        for (i in 0 until list.size - 1) {
            if (try { copy(list[i], list[i + 1]) } catch (e: Exception) { false }) ok++
        }
        return ok
    }

    // المصدر اللي عليه الدور كإعداد جاهز (بيستخدمه VidLink)
    fun activeCfg(svc: String): Integ.Cfg? =
        pick(svc)?.let { Integ.Cfg(it.key, true, it.extra) }

    // ---------------------------------------------------------- اختبار
    suspend fun probe(svc: String, s: Src): String {
        if (svc == VIDEO) return VidLink.test(Integ.Cfg(s.key, true, s.extra))
        if (svc == BACKUP) {
            val r = Http.call("GET", "https://api.github.com/user", mapOf("Authorization" to "Bearer ${s.key.trim()}", "Accept" to "application/vnd.github+json"))
            return when (r.code) {
                -1 -> "✗ لا يوجد اتصال"
                200 -> if (s.extra["repo"].orEmpty().isBlank()) "✓ التوكن شغال، المستودع هيتعمل تلقائي" else "✓ التوكن شغال"
                else -> "✗ التوكن غلط أو منتهي (${r.code})"
            }
        }
        val url = s.extra[extraKey(svc)].orEmpty()
        if (url.isBlank()) return "✗ اكتب عنوان المصدر"
        val r = Http.call("GET", url, emptyMap())
        return when (r.code) {
            -1 -> "✗ لا يوجد اتصال أو المصدر مش بيرد"
            in 200..399 -> "✓ المصدر شغال"
            else -> "✗ رد بكود ${r.code}"
        }
    }

    // ---------------------------------------------------------- ترحيل من النظام القديم
    // لو مفيش مصادر فيديو والـ VidLink القديم متظبط، يتضاف تلقائيًا كأول مصدر
    private suspend fun seedVideo() {
        if (items(VIDEO).isNotEmpty()) return
        val v = Integ.get(Integ.VIDLINK)
        if (v.key.isBlank()) return
        val s = Src(newId(), "VidLink الأساسي", v.key, v.extra, v.enabled)
        put(VIDEO, chain(VIDEO).copy(items = listOf(s)))
        save(VIDEO)
    }
}
