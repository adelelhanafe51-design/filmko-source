package com.filmko.app

import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.Source
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.Locale

// =====================================================================
//  الوضع التلقائي: يجلب البيانات (TMDb / ذكاء اصطناعي / قواعد)، يرسل الفيديو لـ VidLink،
//  وعند جاهزية الجودات ينشر الروابط تلقائيًا (فيلم أو حلقات مسلسل).
//  المعالجة الثقيلة تتم على GitHub، فتقدر تقفل الإنترنت أو الهاتف؛ وأول ما تفتح الإدارة يكمل من مكانه.
// =====================================================================

data class PItem(
    val id: String,
    val season: Int,
    val number: Int,
    val name: String,
    val src: String,
    val state: String = "new",      // new | sent | running | encrypting | ready | linked | published | error
    val err: String = "",
    val qs: List<Int> = emptyList(),
    val legacy: Boolean = false,
    val enc: Boolean = false,       // الملفات مشفّرة (.flk) والمفتاح بيتنشر قبل كتابة الروابط
    val ext: String = "",           // النقل للتخزين الخارجي: "" | sent | done | error
    val extAt: Long = 0L,
    // شرائح الماكينة: "" | sending (اتبعتت والنتيجة مش معروفة) | done | skip (مش مؤهل) | failed | cut (البرنامج اتقفل قبل النتيجة)
    val mk: String = ""
)

data class PJob(
    val id: String,
    val type: String,               // movie | series
    val query: String,
    val tmdbId: Long = 0L,
    val section: String = "",
    val titleId: String = "",
    val existing: Boolean = false,
    val metaState: String = "new",  // new | done | error
    val metaTries: Int = 0,
    val auto: Boolean = true,
    val complete: Boolean = false,
    val title: String = "",
    val items: List<PItem> = emptyList(),
    val note: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

object AutoPilot {
    private const val KEY = "pilot_jobs"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Mutex()
    private var loop: Job? = null

    val jobs = MutableStateFlow<List<PJob>>(emptyList())
    // عناصر المدير طلب إعادة كتابة روابطها / نشرها الآن: المزامنة من القاعدة ما تعلّمهاش منشورة قبل ما نكتبها فعلًا
    private val forced: MutableSet<String> = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())
    val busy = MutableStateFlow(false)

    // ------------------------------------------------ حفظ/قراءة
    private fun itemJson(i: PItem) = JSONObject()
        .put("id", i.id).put("season", i.season).put("number", i.number).put("name", i.name).put("src", i.src)
        .put("state", i.state).put("err", i.err).put("qs", JSONArray(i.qs)).put("legacy", i.legacy).put("enc", i.enc).put("ext", i.ext).put("extAt", i.extAt).put("mk", i.mk)

    private fun jobJson(j: PJob) = JSONObject()
        .put("id", j.id).put("type", j.type).put("query", j.query).put("tmdbId", j.tmdbId).put("section", j.section)
        .put("titleId", j.titleId).put("existing", j.existing).put("metaState", j.metaState).put("metaTries", j.metaTries)
        .put("auto", j.auto).put("complete", j.complete).put("title", j.title).put("note", j.note)
        .put("createdAt", j.createdAt).put("items", JSONArray(j.items.map { itemJson(it) }))

    private fun parseJob(o: JSONObject): PJob {
        val items = ArrayList<PItem>()
        val a = o.optJSONArray("items")
        if (a != null) for (i in 0 until a.length()) {
            val x = a.optJSONObject(i) ?: continue
            val qs = ArrayList<Int>()
            x.optJSONArray("qs")?.let { q -> for (k in 0 until q.length()) qs.add(q.optInt(k)) }
            items.add(
                PItem(
                    x.optString("id"), x.optInt("season", 1), x.optInt("number", 1), x.optString("name"), x.optString("src"),
                    x.optString("state", "new"), x.optString("err"), qs, x.optBoolean("legacy"), x.optBoolean("enc"), x.optString("ext"), x.optLong("extAt"),
                    x.optString("mk")
                )
            )
        }
        // البرنامج اتقفل والشرائح كانت بتتقسم على الماكينة: النتيجة مجهولة، فمابنبعتهاش تاني لوحدنا
        val healed = items.map {
            if (it.mk == "sending") it.copy(
                state = "error", mk = "cut",
                err = "الشرائح كانت بتتقسم على الماكينة والبرنامج اتقفل قبل ما النتيجة توصل. مفيش إرسال تاني لوحده — اضغط إعادة المحاولة."
            ) else it
        }
        return PJob(
            o.optString("id"), o.optString("type", "movie"), o.optString("query"), o.optLong("tmdbId"), o.optString("section"),
            o.optString("titleId"), o.optBoolean("existing"), o.optString("metaState", "new"), o.optInt("metaTries"),
            o.optBoolean("auto", true), o.optBoolean("complete"), o.optString("title"), healed, o.optString("note"),
            o.optLong("createdAt", System.currentTimeMillis())
        )
    }

    private fun load() {
        try {
            val s = Repo.prefs.getString(KEY, null) ?: return
            val a = JSONArray(s)
            val l = ArrayList<PJob>()
            for (i in 0 until a.length()) a.optJSONObject(i)?.let { l.add(parseJob(it)) }
            jobs.value = l
        } catch (e: Exception) {
        }
        syncFromDb()
    }

    private fun qFromKey(k: String): Int = if (k == "4k") 2160 else k.toIntOrNull() ?: 0

    // يملأ الجودات والتشفير من الروابط الفعلية المكتوبة في القاعدة (الأصل الوحيد للحقيقة)
    private fun withDocLinks(x: PItem, m: Map<String, Any?>?): PItem {
        if (m == null) return x
        val qs = QUALITIES.filter { !((m["play${it.key}"] as? String).orEmpty()).isBlank() }.map { qFromKey(it.key) }.filter { it > 0 }
        val main = (m["main"] as? String).orEmpty()
        val anyUrl = QUALITIES.map { (m["play${it.key}"] as? String).orEmpty() }.firstOrNull { it.isNotBlank() } ?: main
        val enc = anyUrl.substringBefore('?').endsWith(".flk")
        return x.copy(qs = qs, legacy = qs.isEmpty() && main.isNotBlank(), enc = enc)
    }

    /** الروابط الحقيقية المنشورة لعنصر مهمة (فيلم أو حلقة) من القاعدة، أو null لو لسه */
    fun docLinks(j: PJob, x: PItem): Links? {
        if (j.titleId.isBlank()) return null
        val path = if (j.type == "series") "titles/${j.titleId}/episodes/" + String.format(Locale.US, "s%02de%03d", x.season, x.number)
        else "titles/${j.titleId}"
        return try { GhStore.doc(path).data?.toLinks() } catch (e: Exception) { null }
    }

    // النشر التلقائي على GitHub بيكتب الروابط في قاعدة البيانات: نعلّم الحلقات/الأفلام المنشورة هناك كمنشورة هنا
    private fun syncFromDb() {
        try {
            var changed = false
            val st = GhStore.doc("pilot/state").data ?: emptyMap()
            val nj = jobs.value.map { j0 ->
                var j = j0
                val s = st[j.id] as? Map<*, *>
                if (s != null) {
                    if (j.metaState == "new" && s["m"] == "done") {
                        j = j.copy(metaState = "done", complete = s["c"] == true,
                            title = (s["t"] as? String).orEmpty().ifBlank { j.title },
                            section = (s["s"] as? String).orEmpty().ifBlank { j.section }, note = "")
                        changed = true
                    }
                    val im = s["i"] as? Map<*, *>
                    if (im != null) {
                        val its = j.items.map { x ->
                            val v = im[x.id] as? String
                            if (x.state == "new" && v != null && v in setOf("sent", "published", "linked")) { changed = true; x.copy(state = "sent", err = "") } else x
                        }
                        j = j.copy(items = its)
                    }
                }
                if (j.titleId.isBlank()) return@map j
                val td = GhStore.doc("titles/${j.titleId}")
                val items = j.items.map { x ->
                    val m: Map<String, Any?>? = if (j.type == "series") {
                        val epId = String.format(Locale.US, "s%02de%03d", x.season, x.number)
                        GhStore.doc("titles/${j.titleId}/episodes/$epId").data
                    } else td.data
                    val has = !((m?.get("main") as? String).orEmpty()).isBlank()
                    when {
                        // الروابط موجودة فعلًا في القاعدة (اتكتبت من GitHub أو من التطبيق): المهمة منشورة حتى لو كانت عالقة/فيها خطأ قديم
                        has && x.id !in forced && x.state in setOf("new", "sent", "running", "encrypting", "ready", "error") -> {
                            changed = true
                            withDocLinks(x.copy(state = if (j.auto) "published" else "linked", err = ""), m)
                        }
                        // مهمة اتعلّمت منشورة من غير ما نعرف الجودات: نملأها من الروابط الحقيقية
                        has && x.state in setOf("published", "linked") && x.qs.isEmpty() && !x.legacy -> {
                            val y = withDocLinks(x, m)
                            if (y != x) changed = true
                            y
                        }
                        else -> x
                    }
                }
                var j2 = if (items != j.items) j.copy(items = items) else j
                // ملاحظة قديمة (مثل: لا يوجد اتصال) ما لها معنى بعد ما كل العناصر اتنشرت
                if (j2.note.isNotBlank() && j2.items.isNotEmpty() && j2.items.all { it.state == "published" || it.state == "linked" }) {
                    j2 = j2.copy(note = ""); changed = true
                }
                return@map j2
            }
            if (changed) { synchronized(this) { jobs.value = nj; save() } }
        } catch (e: Exception) {
        }
    }

    private fun save() {
        try {
            val js = JSONArray(jobs.value.map { jobJson(it) }).toString()
            Repo.prefs.edit().putString(KEY, js).apply()
            if (Repo.isAdmin.value) Repo.db.collection("hub").document("pjobs").set(mapOf("json" to js, "at" to System.currentTimeMillis()))
        } catch (e: Exception) {
        }
    }

    private fun find(id: String): PJob? = jobs.value.firstOrNull { it.id == id }

    private fun mutate(id: String, f: (PJob) -> PJob) {
        synchronized(this) {
            jobs.value = jobs.value.map { if (it.id == id) f(it) else it }
            save()
        }
    }

    private fun mutItem(jid: String, iid: String, f: (PItem) -> PItem) =
        mutate(jid) { j -> j.copy(items = j.items.map { if (it.id == iid) f(it) else it }) }

    /**
     * مفيش صف تحذير لعمل مش موجود: أي مهمة عنوانها اتحذف من القاعدة بتتشال من الذاكرة ومن الجهاز.
     * المهام بتتحفظ في تفضيلات الجهاز (prefs) مش في القاعدة، فحذف الوثيقة لوحده ما بيمسحهاش.
     */
    fun pruneMissing() {
        try {
            if (!Repo.loaded.value) return
            val ids = Repo.titles.value.map { it.id }.toSet()
            val names = Repo.titles.value.map { it.name.trim() }.toSet()
            val before = jobs.value
            // المهمة بتتشال لو العنوان اللي هي متسجلة عليه مش موجود خلاص.
            // المهمة اللي titleId بتاعها فاضي بيفضل بس لو اسمها لسه لعنوان موجود.
            val kept = before.filter { j ->
                (j.titleId.isNotBlank() && j.titleId in ids) || (j.titleId.isBlank() && j.title.trim() in names)
            }
            if (kept.size != before.size) {
                synchronized(this) { jobs.value = kept; save() }
                SysLog.add("اتشال ${before.size - kept.size} مهمة عنوانها مش موجود في القاعدة")
            }
        } catch (_: Throwable) {}
    }

    // ------------------------------------------------ واجهة للشاشة
    fun add(job0: PJob) {
        val job = if (job0.titleId.isBlank() && !job0.existing) job0.copy(titleId = GhStore.newId()) else job0
        synchronized(this) {
            jobs.value = listOf(job) + jobs.value
            save()
        }
        BgSchedule.soon(Repo.appCtx, 1)
        kick()
        kickServer()
    }

    /** تشغيل فوري لسيرفر الخط (ext-watch) عند إضافة مهمة — الكرون كل 5 دقايق احتياطي بس */
    private fun kickServer() {
        val repo = VidLink.repo(); val tok = VidLink.cfg().key.trim()
        if (repo.isBlank() || tok.isBlank()) return
        scope.launch {
            try {
                Http.call("POST", "https://api.github.com/repos/$repo/actions/workflows/ext_watch.yml/dispatches", ghHdr(tok),
                    JSONObject().put("ref", "main").toString())
            } catch (_: Throwable) {}
        }
    }

    // حالة كل عنصر من خط الأنابيب (مرحلة + سبب الفشل بالعربي): collection pjstatus/<id>
    val pjStatus = MutableStateFlow<Map<String, Map<String, Any?>>>(emptyMap())
    private var statusReg: com.google.firebase.firestore.ListenerRegistration? = null
    fun watchStatus() {
        if (statusReg != null || !Repo.isAdmin.value) return
        statusReg = Repo.db.collection("pjstatus").addSnapshotListener { qs, _ ->
            if (qs != null) pjStatus.value = qs.documents.associate { it.id to (it.data ?: emptyMap()) }
        }
    }
    // طابور السيرفر: pqueue/<id> (بيتكتب من السيرفر، والتطبيق بيعرضه بس)
    val pq = MutableStateFlow<List<Map<String, Any?>>>(emptyList())
    private var pqReg: com.google.firebase.firestore.ListenerRegistration? = null
    fun watchQueue() {
        if (pqReg != null || !Repo.isAdmin.value) return
        pqReg = Repo.db.collection("pqueue").addSnapshotListener { qs, _ ->
            if (qs != null) pq.value = qs.documents.map { (it.data ?: emptyMap()) + ("id" to it.id) }.sortedByDescending { (it["createdAt"] as? Number)?.toLong() ?: 0L }
        }
    }
    /** حذف عنصر من طابور السيرفر + تنظيف كل أثره (purge.yml لكل عنصر) */
    fun purgeQueue(q: Map<String, Any?>, done: (Boolean) -> Unit) {
        val repo = VidLink.repo(); val tok = VidLink.cfg().key.trim()
        if (repo.isBlank() || tok.isBlank()) { done(false); return }
        scope.launch {
            var ok = true
            @Suppress("UNCHECKED_CAST")
            val items = (q["items"] as? List<Map<String, Any?>>).orEmpty()
            val ids = items.mapNotNull { it["id"] as? String }.ifEmpty { listOf(q["id"] as String) }
            for (id in ids) {
                val inp = JSONObject().put("id", id)
                if (q["type"] == "series") {
                    val it = items.firstOrNull { x -> x["id"] == id }
                    inp.put("doc_path", "titles/${q["titleId"] ?: q["id"]}/episodes/" + String.format(Locale.US, "s%02de%03d", ((it?.get("season") as? Number)?.toInt() ?: 1), ((it?.get("number") as? Number)?.toInt() ?: 1)))
                } else inp.put("title_id", q["titleId"] as? String ?: q["id"] as String)
                val r = Http.call("POST", "https://api.github.com/repos/$repo/actions/workflows/purge.yml/dispatches", ghHdr(tok),
                    JSONObject().put("ref", "main").put("inputs", inp).toString())
                if (r.code !in 200..299) ok = false
            }
            if (ok) try { Repo.db.collection("pqueue").document(q["id"] as String).delete() } catch (_: Throwable) {}
            done(ok)
        }
    }
    fun stageAr(st: String) = when (st) {
        "fetch" -> "جلب الفيديو"; "enc" -> "التشفير"; "publish_ext" -> "الرفع والنشر"; "done" -> "تم"; else -> st
    }

    /** حذف عنصر من القائمة + تنظيف كل أثره على السيرفر (purge.yml) لهذا العنصر بس. بيتشال من القائمة بس لو الطلب اتقبل */
    fun purge(j: PJob, done: (Boolean) -> Unit) {
        val repo = VidLink.repo(); val tok = VidLink.cfg().key.trim()
        if (repo.isBlank() || tok.isBlank()) { done(false); return }
        scope.launch {
            var ok = true
            for (it in j.items) {
                val inp = JSONObject().put("id", it.id)
                if (j.type == "series") inp.put("doc_path", "titles/${j.titleId}/episodes/" + String.format(Locale.US, "s%02de%03d", it.season, it.number))
                else if (!j.existing && j.titleId.isNotBlank()) inp.put("title_id", j.titleId)
                val r = Http.call("POST", "https://api.github.com/repos/$repo/actions/workflows/purge.yml/dispatches", ghHdr(tok),
                    JSONObject().put("ref", "main").put("inputs", inp).toString())
                if (r.code !in 200..299) ok = false
            }
            if (ok) remove(j.id)
            done(ok)
        }
    }

    /** بيشيل المهام الفاشلة اللي مفيهاش عنصر منشور أو مربوط. بيرجع عددها. */
    fun pruneDead(): Int {
        synchronized(this) {
            val dead = jobs.value.filter { j -> j.items.any { it.state == "error" } && j.items.none { it.state == "published" || it.state == "linked" } }
            if (dead.isEmpty()) return 0
            val ids = dead.map { it.id }.toSet()
            jobs.value = jobs.value.filter { it.id !in ids }
            save()
            return dead.size
        }
    }

    fun remove(id: String) {
        synchronized(this) {
            jobs.value = jobs.value.filter { it.id != id }
            save()
        }
    }

    fun addEpisodes(jid: String, season: Int, firstNo: Int, urls: List<String>) {
        val j = find(jid) ?: return
        var n = firstNo
        val extra = urls.map {
            PItem(VidLink.mkId(), season, n++, "", it)
        }
        mutate(jid) { it.copy(items = it.items + extra, note = "") }
        kick()
    }

    fun retry(jid: String) {
        mutate(jid) { j ->
            j.copy(
                metaState = if (j.metaState == "error") "new" else j.metaState, metaTries = 0, note = "",
                items = j.items.map {
                    if (it.state == "error") { VidLink.allowEncRetry(it.id); it.copy(state = "new", err = "") }
                    else if (it.ext == "error") it.copy(ext = "", err = "")
                    else it
                }
            )
        }
        kick()
    }

    // نشر الآن: يحوّل المسودة الجاهزة إلى منشورة
    fun publishNow(jid: String) {
        find(jid)?.items?.filter { it.state == "linked" }?.forEach { forced.add(it.id) }
        mutate(jid) { j ->
            j.copy(
                auto = true, complete = true, note = "",
                items = j.items.map { if (it.state == "linked") it.copy(state = "ready") else it }
            )
        }
        kick()
    }

    // إعادة كتابة روابط مهمة (أو حلقة) من الإصدار الموجود على GitHub بدون إعادة التحويل
    fun reapply(jid: String, iid: String? = null) {
        find(jid)?.items?.filter { (iid == null || it.id == iid) && it.state in setOf("published", "linked", "error", "ready") }?.forEach { forced.add(it.id) }
        mutate(jid) { j ->
            j.copy(note = "", items = j.items.map { x ->
                if ((iid == null || x.id == iid) && x.state in setOf("published", "linked", "error", "ready")) x.copy(state = "sent", err = "") else x
            })
        }
        kick()
    }

    // هل فيه شغل لسه ناقص؟ (يُستخدم للتشغيل في الخلفية)
    fun hasPending(): Boolean = jobs.value.any { j ->
        j.metaState == "new" || j.items.any { it.state in setOf("new", "sent", "running", "encrypting", "ready") }
    }

    fun reload() = load()

    // دورة واحدة (للعامل الخلفي): يحمّل المهام والمفاتيح وينفذ
    suspend fun runOnce() {
        load()
        Integ.loadAll()
        tick()
    }

    fun start() {
        if (loop?.isActive == true) return
        load()
        loop = scope.launch {
            Integ.loadAll()
            while (isActive && Repo.isAdmin.value) {
                try {
                    syncFromDb()
                    tick()
                } catch (e: Exception) {
                }
                delay(8000)
            }
        }
    }

    fun kick() {
        scope.launch {
            try {
                tick()
            } catch (e: Exception) {
            }
        }
    }

    // ------------------------------------------------ الدورة
    private suspend fun tick() {
        lock.withLock {
            if (!Repo.isAdmin.value) return
            if (!Integ.get(Integ.PILOT).enabled) return
            busy.value = true
            try {
                for (j in jobs.value) processJob(j.id)
            } finally {
                busy.value = false
            }
        }
    }

    private suspend fun processJob(jid: String) {
        val job = find(jid) ?: return
        // 1) الإرسال والمتابعة على VidLink (أولًا حتى يبدأ التحميل فورًا)
        for (it in job.items) {
            val cur = find(jid)?.items?.firstOrNull { x -> x.id == it.id } ?: continue
            when (cur.state) {
                "new" -> sendItem(jid, cur)
                "sent", "running", "encrypting" -> checkItem(jid, cur)
            }
        }
        // 2) البيانات (TMDb / ذكاء اصطناعي / قواعد)
        val j2 = find(jid) ?: return
        if (j2.metaState == "new") metaStep(jid)
        // 3) النشر
        writeItems(jid)
        // 4) النقل للتخزين الخارجي (3 نسخ) ومسح الفيديو ده بس من GitHub
        extStep(jid)
    }

    // ------------------------------------------------ النقل التلقائي للتخزين الخارجي (أفلام بس)
    // بيشتغل على الفيديو اللي المستخدم دخله في المهام بس: publish_ext.yml بيرفع 3 نسخ، بيتحقق من الهاش بإعادة التنزيل،
    // وبعدين فقط بيمسح release الفيديو ده من GitHub. المسلسلات: غير مدعومة هنا (الحلقات بتفضل على GitHub زي ما هي).
    private const val EXT_MIN = 3
    private const val EXT_TIMEOUT_MS = 4 * 3600_000L

    private fun ghHdr(tok: String) = mapOf("Authorization" to "Bearer $tok", "Accept" to "application/vnd.github+json")

    private fun publishAlerts() {
        val bad = jobs.value.flatMap { j -> j.items.filter { it.ext == "error" }.map { "نقل ${j.title.ifBlank { j.query }}: ${it.err}" } }
        Storage.localAlerts.value = bad.map { Storage.Line(2, it) }
    }

    private suspend fun extStep(jid: String) {
        val job = find(jid) ?: return
        if (job.titleId.isBlank()) return
        val pilot = Integ.get(Integ.PILOT)
        if (!pilot.flag("autoext", true)) return
        // المسلسل: يشتغل بس لما publish_ext يقبل doc_path (الأدمن يشغّل extseries بعد ما خط الأنابيب يتحدّث)
        if (job.type == "series" && !pilot.flag("extseries", true)) return
        if (job.type != "movie" && job.type != "series") return
        val repo = VidLink.repo(); val tok = VidLink.cfg().key.trim()
        if (repo.isBlank() || tok.isBlank()) return
        for (it in job.items) {
            val cur = find(jid)?.items?.firstOrNull { x -> x.id == it.id } ?: continue
            if (!cur.enc || cur.state != "published") continue
            if (cur.ext == "done" || cur.ext == "error") continue
            if (cur.ext == "") {
                val body = JSONObject().put("ref", "main").put("inputs", JSONObject()
                    .put("id", cur.id).put("title_id", job.titleId).put("dry_run", "false").put("min_copies", EXT_MIN.toString()))
                if (job.type == "series")
                    body.getJSONObject("inputs").put("doc_path", "titles/${job.titleId}/episodes/" + String.format(Locale.US, "s%02de%03d", cur.season, cur.number))
                val r = Http.call("POST", "https://api.github.com/repos/$repo/actions/workflows/publish_ext.yml/dispatches", ghHdr(tok), body.toString())
                if (r.code in 200..299) mutItem(jid, cur.id) { x -> x.copy(ext = "sent", extAt = System.currentTimeMillis(), err = "") }
                else if (r.code != -1) mutItem(jid, cur.id) { x -> x.copy(ext = "error", err = "تعذر تشغيل النقل (${r.code}). تأكد إن التوكن عليه workflow") }
                continue
            }
            // ext == "sent": تابع
            val rel = Http.call("GET", "https://api.github.com/repos/$repo/releases/tags/v-${cur.id}", ghHdr(tok))
            if (rel.code == 404) {
                val vm = withTimeoutOrNull(15_000L) { Repo.db.collection("vmirrors").document(cur.id).get(Source.SERVER).await() }
                val vk = withTimeoutOrNull(15_000L) { Repo.db.collection("vkeys").document(cur.id).get(Source.SERVER).await() }
                if (vm == null || vk == null) continue
                val data = vm.data.orEmpty()
                val short = data.filterValues { v -> (v as? List<*>).orEmpty().count { u -> (u as? String)?.startsWith("http") == true } < EXT_MIN }
                val kLen = try { android.util.Base64.decode(vk.getString("k").orEmpty(), android.util.Base64.NO_WRAP).size } catch (_: Exception) { -1 }
                when {
                    data.isEmpty() || short.isNotEmpty() ->
                        mutItem(jid, cur.id) { x -> x.copy(ext = "error", err = "النسخ الخارجية أقل من $EXT_MIN (${data.size} ملف، ${short.size} ناقص). الفيديو اتشال من GitHub، شغّل health_check") }
                    kLen != 32 ->
                        mutItem(jid, cur.id) { x -> x.copy(ext = "error", err = "مفتاح الفيديو في vkeys مش 32 بايت: الفيلم مش هيشتغل لحد ما يتصلح") }
                    else -> mutItem(jid, cur.id) { x -> x.copy(ext = "done", err = "") }
                }
                continue
            }
            val runs = Http.call("GET", "https://api.github.com/repos/$repo/actions/workflows/publish_ext.yml/runs?per_page=20", ghHdr(tok))
            if (runs.code == 200) {
                val a = try { JSONObject(runs.body).optJSONArray("workflow_runs") } catch (_: Exception) { null }
                if (a != null) for (i in 0 until a.length()) {
                    val o = a.getJSONObject(i)
                    if (!o.optString("display_title").contains(cur.id)) continue
                    val c = o.optString("conclusion")
                    if (c == "failure" || c == "cancelled" || c == "timed_out") {
                        mutItem(jid, cur.id) { x -> x.copy(ext = "error", err = "النقل فشل ($c). الفيديو لسه على GitHub ومفيش حاجة اتمسحت. افتح Actions > publish-ext") }
                    }
                    break
                }
            }
            if (System.currentTimeMillis() - cur.extAt > EXT_TIMEOUT_MS)
                mutItem(jid, cur.id) { x -> x.copy(ext = "error", err = "النقل أخد أكتر من 4 ساعات من غير نتيجة") }
        }
        publishAlerts()
    }

    private suspend fun sendItem(jid: String, it: PItem) {
        val v = VidLink.cfg()
        if (!v.ready || VidLink.repo().isBlank()) {
            mutate(jid) { j -> j.copy(note = "فعّل VidLink وأضف التوكن من قسم توافق وتكامل") }
            return
        }
        val job = find(jid) ?: return
        // مسار الماكينات: الشرائح بتتقسم على الحسابات المفعّلة الأول، وبعدها خط الأنابيب بيجمّعها.
        // الحالة بتتكتب قبل أي اتصال، فلو البرنامج اتقفل في النص نفس الشريحة مش هتتبعت تاني.
        val cur = find(jid)?.items?.firstOrNull { x -> x.id == it.id }
        if (cur != null && cur.mk == "" && Machines.nodes().isNotEmpty()) {
            mutItem(jid, it.id) { x -> x.copy(state = "running", mk = "sending", err = "") }
            val res = try { Dispatch.runFilm(it.src, Dispatch.LADDER, it.id) } catch (e: Throwable) { "✗ " + (e.message ?: "خطأ غير معروف") }
            when {
                res.startsWith("✓") -> mutItem(jid, it.id) { x -> x.copy(mk = "done", err = "") }
                res.contains("مابيتقسمش") -> mutItem(jid, it.id) { x -> x.copy(mk = "skip", state = "new", err = "") }
                else -> {
                    mutItem(jid, it.id) { x -> x.copy(state = "error", mk = "failed", err = res.removePrefix("✗ ").take(160)) }
                    return
                }
            }
        }
        val label = if (job.type == "series") "${job.query} م${it.season} ح${it.number}" else job.query
        val mach = find(jid)?.items?.firstOrNull { x -> x.id == it.id }?.mk == "done"
        val r = if (mach) VidLink.send(it.id, it.src, label, parts = true, nseg = Dispatch.lastNseg, segq = Dispatch.lastSegq)
                else VidLink.send(it.id, it.src, label)
        when {
            r == "ok" || r == "exists" -> {
                mutItem(jid, it.id) { x -> x.copy(state = "sent", err = "") }
                mutate(jid) { j -> j.copy(note = "") }
            }
            r == "offline" -> mutate(jid) { j -> j.copy(note = "لا يوجد اتصال — سيُستكمل تلقائيًا عند عودته") }
            r == "auth" -> mutate(jid) { j -> j.copy(note = "التوكن أو اسم المستودع غير صحيح") }
            else -> mutItem(jid, it.id) { x -> x.copy(state = "error", err = r.removePrefix("err:")) }
        }
    }

    private suspend fun checkItem(jid: String, it: PItem) {
        val s = VidLink.check(it.id)
        when (s.state) {
            "ready" -> mutItem(jid, it.id) { x -> x.copy(state = "ready", qs = s.qs, legacy = s.legacy, enc = s.enc, err = "") }
            "error" -> mutItem(jid, it.id) { x -> x.copy(state = "error", err = s.err) }
            "running" -> if (it.state != "running") mutItem(jid, it.id) { x -> x.copy(state = "running") }
            "encrypting" -> if (it.state != "encrypting") mutItem(jid, it.id) { x -> x.copy(state = "encrypting", err = "") }
            "offline" -> mutate(jid) { j -> j.copy(note = "لا يوجد اتصال — سيُستكمل تلقائيًا عند عودته") }
            "auth" -> mutate(jid) { j -> j.copy(note = "التوكن أو اسم المستودع غير صحيح") }
        }
    }

    // ------------------------------------------------ Firestore بمهلة (بدون إنترنت تُحفظ الكتابة محليًا وتُرسل لاحقًا)
    private suspend fun fsSet(ref: DocumentReference, data: Map<String, Any?>, merge: Boolean = false): Boolean =
        withTimeoutOrNull(20_000L) {
            if (merge) ref.set(data, SetOptions.merge()).await() else ref.set(data).await()
            true
        } ?: false

    private suspend fun metaStep(jid: String) {
        var job = find(jid) ?: return
        // معرّف المستند يُحفظ قبل الكتابة، فإعادة المحاولة لا تُنشئ نسخة مكررة
        if (job.titleId.isBlank()) {
            val nid = Repo.db.collection("titles").document().id
            mutate(jid) { it.copy(titleId = nid) }
            job = find(jid) ?: return
        }
        if (job.existing) {
            mutate(jid) { it.copy(metaState = "done", complete = true) }
            return
        }
        // العمل اتكتب قبل كده (من GitHub مثلًا): ما نكتب فوقه عشان الروابط والنشر ما يضيعوش
        val already = GhStore.doc("titles/${job.titleId}")
        if (already.exists() && !already.getString("name").isNullOrBlank()) {
            mutate(jid) {
                it.copy(
                    metaState = "done", complete = !already.getString("poster").isNullOrBlank() && !already.getString("story").isNullOrBlank(),
                    title = already.getString("name").orEmpty(), section = already.getString("section").orEmpty(), note = ""
                )
            }
            return
        }
        var meta = Meta(name = job.query)
        var warn = ""
        try {
            if (Integ.get(Integ.TMDB).ready) {
                var id = job.tmdbId
                if (id <= 0L) id = Tmdb.search(job.type, job.query)?.firstOrNull()?.id ?: 0L
                val d = if (id > 0L) Tmdb.details(job.type, id) else null
                if (d != null) meta = d else warn = "تعذر جلب بيانات TMDb"
            }
            if (Ai.ready().isNotEmpty()) {
                val e = Ai.enrich(job.type, job.query, meta)
                if (e != null) meta = e else if (warn.isEmpty()) warn = "تعذر استخدام الذكاء الاصطناعي"
            }
        } catch (e: IOException) {
            mutate(jid) { it.copy(note = "لا يوجد اتصال — سيُستكمل تلقائيًا عند عودته") }
            return
        }
        val pilot = Integ.get(Integ.PILOT)
        val section = job.section.ifBlank {
            meta.section.ifBlank { guessSection(meta, job.type, pilot.x("section")) }
        }
        val name = meta.name.ifBlank { job.query }
        val seasons = if (job.type == "series") maxOf(meta.seasons, 0) else 0
        val data = hashMapOf<String, Any?>(
            "name" to name, "poster" to meta.poster, "story" to meta.story, "genre" to meta.genre,
            "year" to meta.year, "rd" to meta.rd, "country" to meta.country, "language" to meta.language, "rating" to meta.rating,
            "cast" to meta.cast, "type" to job.type, "section" to section, "seasons" to seasons,
            "quality" to "", "published" to false, "createdAt" to System.currentTimeMillis()
        )
        try {
            val ok = fsSet(Repo.db.collection("titles").document(job.titleId), data)
            if (!ok) {
                mutate(jid) { it.copy(note = "بانتظار الاتصال بقاعدة البيانات — سيُستكمل تلقائيًا") }
                return
            }
            mutate(jid) {
                it.copy(
                    metaState = "done", complete = meta.complete, title = name, section = section,
                    note = warn, metaTries = 0
                )
            }
        } catch (e: Exception) {
            val tries = job.metaTries + 1
            mutate(jid) {
                it.copy(
                    metaTries = tries, metaState = if (tries >= 3) "error" else "new",
                    note = "تعذر حفظ العمل: ${e.message.orEmpty().take(80)}"
                )
            }
        }
    }

    private suspend fun writeItems(jid: String) {
        val job = find(jid) ?: return
        if (job.metaState != "done" || job.titleId.isBlank()) return
        val pilot = Integ.get(Integ.PILOT)
        val autoPub = job.auto && (job.complete || pilot.flag("incomplete", true))
        val repo = VidLink.repo()
        val direct = pilot.flag("direct", true)
        val ref = Repo.db.collection("titles").document(job.titleId)
        for (it in job.items) {
            val cur = find(jid)?.items?.firstOrNull { x -> x.id == it.id } ?: continue
            if (cur.state != "ready") continue
            // الفيديو المشفّر: انشر مفتاحه (vkeys) وتأكد منه على الخادم قبل ما أي رابط يتكتب
            if (cur.enc) {
                val ke = FlkAdmin.publishKey(cur.id)
                if (ke != null) {
                    if (ke.startsWith("retry:")) {
                        mutate(jid) { j -> j.copy(note = ke.removePrefix("retry:")) }
                        return
                    }
                    mutItem(jid, cur.id) { x -> x.copy(state = "error", err = ke) }
                    continue
                }
            }
            val ls = VidLink.linkSet(repo, cur, direct)
            // صيغة مسطحة واحدة (نفس صيغة المحرر): main / play360 / dl360 ... وأي جودة غير موجودة تتفرّغ
            val flat = HashMap<String, Any?>()
            flat["main"] = ls.main
            for (q in QUALITIES) {
                flat["play${q.key}"] = ls.play[q.key].orEmpty()
                flat["dl${q.key}"] = ls.dl[q.key].orEmpty()
            }
            val now = System.currentTimeMillis()
            try {
                val tm = hashMapOf<String, Any?>("quality" to ls.label)
                if (autoPub) {
                    tm["published"] = true
                    tm["createdAt"] = now
                }
                val ok: Boolean
                val verifyRef: DocumentReference
                if (job.type == "series") {
                    val epId = String.format(Locale.US, "s%02de%03d", cur.season, cur.number)
                    val ep = hashMapOf<String, Any?>(
                        "season" to cur.season, "number" to cur.number, "createdAt" to now,
                        "links" to FieldValue.delete()
                    )
                    if (cur.name.isNotBlank()) ep["name"] = cur.name
                    ep.putAll(flat)
                    verifyRef = ref.collection("episodes").document(epId)
                    ok = fsSet(verifyRef, ep, true) && fsSet(ref, tm, true)
                } else {
                    tm.putAll(flat)
                    tm["links"] = FieldValue.delete()
                    verifyRef = ref
                    ok = fsSet(ref, tm, true)
                }
                if (!ok) {
                    mutate(jid) { j -> j.copy(note = "بانتظار الاتصال بقاعدة البيانات — سيُستكمل تلقائيًا") }
                    return
                }
                // تأكد فعلي من الخادم إن الروابط اتحفظت قبل ما نعلّم المهمة منشورة
                val chk = withTimeoutOrNull(15_000L) { verifyRef.get(Source.SERVER).await() }
                if (chk == null) {
                    mutate(jid) { j -> j.copy(note = "بانتظار تأكيد الحفظ من الخادم — سيُستكمل تلقائيًا") }
                    return
                }
                if ((chk.getString("main") ?: "").isBlank()) {
                    mutItem(jid, cur.id) { x ->
                        x.copy(state = "error", err = "الروابط لم تُحفظ (راجع قواعد Firestore ثم اضغط إعادة المحاولة)")
                    }
                    continue
                }
                mutItem(jid, cur.id) { x -> x.copy(state = if (autoPub) "published" else "linked") }
                forced.remove(cur.id)
                mutate(jid) { j -> j.copy(note = "") }
            } catch (e: Exception) {
                mutItem(jid, cur.id) { x -> x.copy(state = "error", err = "تعذر النشر: ${e.message.orEmpty().take(80)}") }
            }
        }
    }
}
