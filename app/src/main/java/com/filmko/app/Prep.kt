package com.filmko.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.json.JSONObject

/** نطاق على مستوى العملية: البحث يكمل حتى لو الشاشة اتقفلت أو اتغيّرت */
private val prepScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

/** أطول دورة بحث حقيقية كانت حوالي ٤ دقايق — أي مهمة تعدّي ١٥ دقيقة على «searching» تبقى معلّقة */
private const val PREP_STUCK_MS = 15L * 60L * 1000L
// الحصاد السيرفري هو المسار الأساسي: الصف بيتكتب searching + srv والوكيل السيرفري بياخده.
// لو محدش لقطه في 90 ثانية، الفون بيكمّل كخط احتياطي بدل ما الصف يفضل معلق.
private const val SERVER_HARVEST = true
private const val SERVER_PICKUP_WAIT_MS = 90_000L

// خانة الاسم معزولة في composable صغيرة: الكتابة بتعيد رسم الخانة بس، مش الشاشة كلها
@Composable
private fun PrepNameField(value: String, onChange: (String) -> Unit) {
    Field("اسم الفيلم أو المسلسل", value, onChange)
}

/**
 * قسم التهيئة: مواقع المصادر (إضافة/حذف/تحقق)، كتابة اسم فيلم أو مسلسل، ومتابعة الكارت لحد ما الروابط
 * تدخل المهام وتشتغل الدورة كلها. المواقع في hub/prep_sites، والمهام في prepjobs، والكارت المشفر في
 * adminsupport/main/msgs — والتأكيد بيشغّل نفس مسار الدورة الموجود (support_intake confirm -> pqueue -> publish).
 */
@Composable
fun PrepPanel() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var sites by remember { mutableStateOf<List<Map<String, Any?>>>(emptyList()) }
    var jobs by remember { mutableStateOf<List<Pair<String, Map<String, Any?>>>>(emptyList()) }
    var newSite by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf("movie") }
    // المسلسل: الموسم ومدى الحلقات — كل حلقة مهمة لوحدها
    var seasonS by remember { mutableStateOf("1") }
    var epFrom by remember { mutableStateOf("1") }
    var epTo by remember { mutableStateOf("1") }
    var msg by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var cards by remember { mutableStateOf<List<Pair<String, Map<String, Any?>>>>(emptyList()) }
    var hidden by remember { mutableStateOf<Set<String>>(emptySet()) }
    var matches by remember { mutableStateOf<List<Map<String, Any?>>>(emptyList()) }
    var siteMsg by remember { mutableStateOf("") }

    // السلسلة بتكمل لوحدها: محرك المهام لازم يكون شغال من أول ما الشاشة تفتح،
    // مش لما حد يفتح تبويب المهام — الجلب والتحويل والتشفير والرفع كلهم بيمشوا من المحرك ده
    androidx.compose.runtime.LaunchedEffect(Unit) {
        try {
            AutoPilot.start()
            AutoPilot.watchStatus()
            AutoPilot.watchQueue()
        } catch (_: Throwable) {}
    }

    fun normSite(u: String): String {
        var h = u.trim().lowercase()
        h = h.replace(Regex("^https?://"), "").trimEnd('/')
        if (h.startsWith("www.")) h = h.substring(4)
        return h
    }

    DisposableEffect(Unit) {
        val r1 = Repo.db.collection("hub").document("prep_sites").addSnapshotListener { d, _ ->
            @Suppress("UNCHECKED_CAST")
            sites = (d?.get("sites") as? List<Map<String, Any?>>).orEmpty()
        }
        val r2 = Repo.db.collection("prepjobs").limit(40).addSnapshotListener { qs, _ ->
            jobs = (qs?.documents.orEmpty()).map { it.id to (it.data ?: emptyMap()) }
                .sortedByDescending { (it.second["created"] as? Number)?.toLong() ?: 0L }
        }
        val r3 = Repo.db.collection("adminsupport").document("main").collection("msgs")
            .orderBy("at", com.google.firebase.firestore.Query.Direction.DESCENDING).limit(40)
            .addSnapshotListener { qs, _ ->
                // فك الختم AES تقيل: بيتعمل على IO مش على الـmain thread
                val docs = qs?.documents.orEmpty()
                scope.launch(Dispatchers.IO) {
                    val list = docs.mapNotNull { d ->
                        if ((d.getString("from") ?: "") != "assistant") return@mapNotNull null
                        val inner = try { Seal.open(d.id, d.data ?: emptyMap()) } catch (_: Throwable) { return@mapNotNull null }
                        @Suppress("UNCHECKED_CAST")
                        val c = inner["card"] as? Map<String, Any?> ?: return@mapNotNull null
                        if ((c["cid"] as? String).isNullOrBlank()) return@mapNotNull null
                        d.id to c
                    }
                    withContext(Dispatchers.Main) { cards = list }
                }
            }
        onDispose { r1.remove(); r2.remove(); r3.remove() }
    }

    // قاتل المهام المعلّقة: مهمة فضلت «searching» أطول من PREP_STUCK_MS من غير needsBrowser بتتقفل فاشلة.
    // اللي عليها needsBrowser مستنية سيرفر المتصفح تكملها، فمش بنلمسها.
    LaunchedEffect(Unit) {
        while (true) {
            try {
                val qs = Repo.db.collection("prepjobs").whereEqualTo("state", "searching").get().await()
                val now = System.currentTimeMillis()
                for (d in qs.documents) {
                    if (d.get("needsBrowser") != null) continue
                    // صف عليه srv = الوكيل السيرفري مسؤوله — مش بيتقفل فاشل من هنا
                    if (d.get("srv") == true) continue
                    val c = (d.get("created") as? Number)?.toLong() ?: 0L
                    if (c <= 0L || now - c <= PREP_STUCK_MS) continue
                    val oldLog = (d.get("log") as? List<*>)?.map { it.toString() }.orEmpty()
                    d.reference.update(mapOf(
                        "state" to "failed",
                        "note" to "انتهى الوقت — المهمة علّقت من غير نتيجة",
                        "foundAt" to now,
                        "log" to (oldLog.takeLast(18) + tlStamp("انتهى الوقت: المهمة علّقت " + ((now - c) / 60000L) + " دقيقة من غير نتيجة")),
                    )).await()
                }
            } catch (_: Throwable) {}
            delay(60_000L)
        }
    }

    fun saveSites(list: List<Map<String, Any?>>) {
        scope.launch {
            try { Repo.db.collection("hub").document("prep_sites").set(mapOf("sites" to list)).await() } catch (e: Exception) { msg = "مقدرتش أحفظ: ${e.message?.take(60)}" }
        }
    }

    fun kick(workflow: String, body: JSONObject? = null) {
        val repo = VidLink.repo(); val tok = VidLink.cfg().key.trim()
        if (repo.isBlank() || tok.isBlank()) return
        scope.launch {
            try {
                Http.call("POST", "https://api.github.com/repos/$repo/actions/workflows/$workflow/dispatches",
                    mapOf("Authorization" to "Bearer $tok", "Accept" to "application/vnd.github+json"),
                    (body ?: JSONObject().put("ref", "main")).toString())
            } catch (_: Throwable) {}
        }
    }

        // قائمة المسلسل الكاملة من TMDb: كل موسم وكل حلقة باسمها
        suspend fun tmdbAllEpisodes(tvId: Long): List<Triple<Int, Int, String>> {
            val out = mutableListOf<Triple<Int, Int, String>>()
            try {
                val key = Tmdb.serverKey()
                val root = org.json.JSONObject(httpGet("https://api.themoviedb.org/3/tv/$tvId?api_key=$key&language=ar"))
                val arr = root.optJSONArray("seasons") ?: return out
                for (i in 0 until arr.length()) {
                    val sn = arr.getJSONObject(i).optInt("season_number", -1)
                    if (sn <= 0) continue
                    val se = org.json.JSONObject(httpGet("https://api.themoviedb.org/3/tv/$tvId/season/$sn?api_key=$key&language=ar"))
                    val eps = se.optJSONArray("episodes") ?: continue
                    for (j in 0 until eps.length()) {
                        val e = eps.getJSONObject(j)
                        val en = e.optInt("episode_number", 0)
                        if (en <= 0) continue
                        out.add(Triple(sn, en, e.optString("name")))
                    }
                }
            } catch (_: Throwable) {}
            return out
        }

        // التهيئة منتج نقي: اختيار العنوان الصح = بدء المهمة فورًا، مفيش زر تأكيد ولا خطوة بشرية.
        // مسلسل = حلقة ورا حلقة، كل واحدة صف لوحدها وجلسة لوحدها.
        fun startPrepOne(pc: Map<String, Any?>): kotlinx.coroutines.Job = prepScope.launch {
                    busy = true; msg = ""
                    try {
                        // صف واحد لكل فيلم: بنعيد استخدام مهمة نفس tmdbId بدل ما نعمل صف جديد مع كل ضغطة
                        val tmdb = (pc["tmdbId"] as? Number)?.toInt() ?: 0
                        // مفتاح ثابت للفيلم/الحلقة: tmdbId|موسم|حلقة — الاسم بيتغير والربط ميتبدلش
                        val myS = (pc["season"] as? Number)?.toInt() ?: 1
                        val myE = (pc["episode"] as? Number)?.toInt() ?: 1
                        val tkey = tmdb.toString() + "|" + myS + "|" + myE
                        var jid = ""
                        var src: com.google.firebase.firestore.DocumentSnapshot? = null
                        if (tmdb > 0) {
                            val ex = try {
                                Repo.db.collection("prepjobs").whereEqualTo("tmdbId", tmdb).get().await().documents
                            } catch (_: Throwable) { emptyList() }
                            val now0 = System.currentTimeMillis()
                            // نفس الحلقة بس: مسلسل واحد له ٣٠ حلقة، كل واحدة صف لوحدها (tmdbId + موسم + حلقة)
                            val exEp = ex.filter {
                                (((it.get("season") as? Number)?.toInt() ?: 1) == myS) &&
                                    (((it.get("episode") as? Number)?.toInt() ?: 1) == myE)
                            }
                            val live = exEp.firstOrNull { (it.getString("state") ?: "") == "searching" && now0 - ((it.get("created") as? Number)?.toLong() ?: 0L) < PREP_STUCK_MS }
                            val done = exEp.firstOrNull { (it.getString("state") ?: "") in listOf("found", "confirm", "queued", "approved", "done", "published") }
                            if (live != null) {
                                msg = "الفيلم ده بيدور عليه دلوقتي — استنى نتيجته في القايمة تحت"
                                busy = false
                                return@launch
                            }
                            if (done != null) {
                                msg = "الفيلم ده عنده لينكات بالفعل (" + done.id.take(10) + ") — مش هعيد البحث"
                                busy = false
                                return@launch
                            }
                            src = exEp.maxByOrNull { (it.get("created") as? Number)?.toLong() ?: 0L }
                            jid = src?.id.orEmpty()
                        }
                        if (jid.isBlank()) jid = "p" + System.currentTimeMillis().toString(36)
                        // التوكن المحفوظ بيتبني على مفتاح الفيلم/الحلقة، مش على الاسم ولا على الـdocId:
                        // إعادة التشغيل بتكتب المستند من الأول، فبنحمل التوكن القديم معانا بدل ما يتمسح
                        val keepTok = (pc["tokenUrl"] as? String).orEmpty().ifBlank { src?.getString("tokenUrl").orEmpty() }
                        val keepTokAt = (pc["tokenAt"] as? Number)?.toLong() ?: ((src?.get("tokenAt") as? Number)?.toLong() ?: 0L)
                        Repo.db.collection("prepjobs").document(jid)
                            .set(pc + mapOf(
                                "state" to "searching",
                                "created" to System.currentTimeMillis(),
                                "approvedAt" to System.currentTimeMillis(),   // بصمة تأكيد الأدمن نفسه
                                "tkey" to tkey,
                                "tokenUrl" to keepTok,
                                "tokenAt" to keepTokAt,
                            )).await()
                        // السيرفر الأول: علامة srv + انتظار لقطة الوكيل السيرفري. مفيش لقطة = الفون يكمّل (fallback)
                        var srvTook = false
                        if (SERVER_HARVEST) {
                            try {
                                Repo.db.collection("prepjobs").document(jid)
                                    .update(mapOf("srv" to true, "harvestAt" to System.currentTimeMillis())).await()
                                msg = "التهيئة اتبعتت للسيرفر — بيحصد اللينك دلوقتي…"
                                val deadline = System.currentTimeMillis() + SERVER_PICKUP_WAIT_MS
                                while (System.currentTimeMillis() < deadline) {
                                    kotlinx.coroutines.delay(10_000)
                                    val d = try { Repo.db.collection("prepjobs").document(jid).get().await() } catch (_: Throwable) { null }
                                    val st = d?.getString("state").orEmpty()
                                    if (d != null && (d.getBoolean("harvestBy") != null || st != "searching")) { srvTook = true; break }
                                }
                            } catch (_: Throwable) {}
                        }
                        if (srvTook) {
                            msg = "السيرفر بيحصد اللينك — هيكمل لوحده من غير فونك."
                            busy = false
                            return@launch
                        }
                        msg = "اتأكد — بيدور في المواقع من جهازك دلوقتي…"
                        val enabled = sites.filter { it["on"] != false }
                            .map { ((it["u"] as? String).orEmpty()) to ((it["pat"] as? String).orEmpty()) }
                            .filter { it.first.isNotBlank() }
                        val log = TimedLog()
                        // كل صيغ الاسم: المكتوب + العربي من TMDb + الأصلي — المواقع العربية بترشّح بالعربي
                        val names = listOf(
                            (pc["name"] as? String).orEmpty(),
                            (pc["title"] as? String).orEmpty(),
                            (pc["otitle"] as? String).orEmpty(),
                            (pc["atitle"] as? String).orEmpty(),
                        ).map { it.trim() }.filter { it.isNotBlank() }.distinct()
                        val site0 = enabled.firstOrNull()?.first ?: ""
                        var dbg = ""
                        val searchDbg = mutableListOf<String>()
                        val searchUrls = mutableListOf<String>()
                        val putSearch: (MutableMap<String, Any>) -> Unit = { m ->
                            if (searchDbg.isNotEmpty()) { m["searchHtml"] = searchDbg[0]; m["searchUrl"] = searchUrls[0] }
                            if (searchDbg.size > 1) { m["searchHtml2"] = searchDbg[1]; m["searchUrl2"] = searchUrls[1] }
                        }
                        var gateDbg = ""
                        var gateUrl = ""
                        // كتابة اللوج أثناء الشغل: كل ثانيتين بالكتير (debounce) بدل كتابة مع كل سطر
                        var lastW = 0L
                        val pushLog: suspend () -> Unit = {
                            val now = System.currentTimeMillis()
                            if (now - lastW >= 2000L) {
                                lastW = now
                                try {
                                    Repo.db.collection("prepjobs").document(jid)
                                        .update(mapOf("log" to log.takeLast(300), "stage" to "hunt")).await()
                                } catch (_: Throwable) {}
                            }
                        }
                        val found = try {
                            WebQueue.run {
                                val ses = WebSession(ctx)
                                ses.onNeedUser = { u ->
                                    try {
                                        val refU = ses.gateRef.orEmpty()
                                        Repo.prefs.edit().putString("solve_url", u)
                                            .putString("solve_ref", refU).putString("solve_job", jid).apply()
                                        if (jid.isNotBlank() && refU.isNotBlank()) {
                                            try { Repo.db.collection("prepjobs").document(jid).update(mapOf("gateRef" to refU)) } catch (_: Throwable) {}
                                        }
                                        ctx.startActivity(android.content.Intent(ctx, SolveActivity::class.java)
                                            .putExtra("url", u).putExtra("ref", refU).putExtra("job", jid)
                                            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                                    } catch (_: Throwable) {}
                                }
                                try {
                                    // جلسة جديدة لكل مهمة (كل حلقة على حدة): الكوكيز والتخزين بيتمسحوا قبل الفتح،
                                    // فالتوكن والانتظار بتوع الحلقة دي بس — مش مشتركين مع حلقة تانية
                                    try { ses.freshSession() } catch (_: Throwable) {}
                                    ses.open()
                                    log.add("جلسة جديدة ${ses.id} للحلقة «" + (pc["name"] as? String).orEmpty().take(40) + "»: كوكيز وتخزين المتصفح ممسوحين — التوكن والانتظار للحلقة دي بس")
                                    withTimeoutOrNull(600_000) {
                                        val renderOne: suspend (String, Boolean) -> DeviceHunt.Rendered = { url, pressIt ->
                                            val r = if (pressIt) ses.renderClick(url) else ses.render(url)
                                            log.add("جلسة ${ses.id} خطوة ${ses.hopCount()}: ${url.take(60)} ← ${(r.finalUrl ?: url).take(60)}")
                                            if (r.nav.size > 2) log.add("تنقل (${r.nav.size}): " + r.nav.drop(1).joinToString(" → ") { it.take(70) })
                                            if (r.how.isNotBlank() && r.how != "none") log.add("نوع التحويل: ${r.how}")
                                            if (!r.html.isNullOrBlank()) {
                                                // صفحة العنوان هي آخر صفحة حقيقية قبل البوابة: مش الرئيسية ولا feed ولا sitemap
                                                val pu = (r.finalUrl ?: url)
                                                val path = pu.substringAfter("://", "").substringAfter("/", "")
                                                if (dbg.isEmpty() && path.trim('/').isNotBlank() && !pu.contains("/feed") && !pu.contains("sitemap")) dbg = DeviceHunt.capHtml(r.html)
                                            }
                                            if (r.captcha && r.html.isNullOrBlank()) log.add("كابتشا على $url — محتاج تدخل، وقفت")
                                            else if (r.challenged) log.add("تحدي حماية على $site0 — لسه واقف")
                                            else if (r.captcha) log.add("الصفحة فيها كود كابتشا والمحتوى موجود — مش تحدي")
                                            else if (r.html.isNullOrBlank()) log.add("جلسة الجهاز رجّعت صفحة فاضية على $url")
                                            pushLog()
                                            if (r.links.isNotEmpty()) log.add("شبكة الجلسة: ${r.links.size} رابط لحد دلوقتي")
                                            DeviceHunt.Rendered(r.html, r.challenged, r.captcha, r.finalUrl, r.nav, r.how, r.links)
                                        }
                                        DeviceHunt.hunt(names, (pc["kind"] as? String).orEmpty(), enabled, log, { url: String -> renderOne(url, false) }, { u: String ->
                                    // المسار المباشر الأول — بس في نفس التاب ونفس الجلسة وصفحة الفيلم مفتوحة،
                                    // لأن الـreferer من الصفحة دي جزء من اللي الموقع بيقبله. مفيش تاب جديد ولا جلسة نضيفة.
                                    var direct: List<String>? = null
                                    val savedTok = (pc["tokenUrl"] as? String).orEmpty()
                                    if (savedTok.isNotBlank()) {
                                        try {
                                            log.add("مسار مباشر: بحاول التوكن المحفوظ في نفس التاب قبل البوابة — " + savedTok.take(90))
                                            val dr = ses.render(savedTok)
                                            log.add("جلسة ${ses.id} خطوة ${ses.hopCount()}: توكن ← ${(dr.finalUrl ?: savedTok).take(70)}")
                                            if (dr.links.isNotEmpty()) {
                                                direct = dr.links
                                                log.add("المسار المباشر نجح: ${dr.links.size} رابط — مفيش بوابة ولا تحقق")
                                            } else {
                                                log.add("التوكن المحفوظ مش جاب پيلز (" + (if (dr.html.isNullOrBlank()) "صفحة فاضية" else "مفيش لينكات") + ") — برجع لنفس الصفحة وأكمل المسار العادي")
                                            }
                                        } catch (_: Throwable) { log.add("المسار المباشر وقع — بكمل المسار العادي") }
                                        if (direct == null) { try { ses.back() } catch (_: Throwable) {} }
                                        pushLog()
                                    }
                                    val dl = direct
                                    if (dl != null) {
                                        for (x in ses.steps) log.add(x); ses.steps.clear()
                                        DeviceHunt.GateResult(dl, ses.gateHtml.orEmpty(), ses.gateUrl.orEmpty())
                                    } else {
                                        val g = ses.gateFlow(u)
                                        for (x in ses.steps) log.add(x); ses.steps.clear()
                                        if (gateDbg.isEmpty() && !ses.gateHtml.isNullOrBlank()) {
                                            gateDbg = DeviceHunt.capHtml(ses.gateHtml)
                                            // رابط loadon بالحرف من اللوج هو اللي يتحفظ للكارت (هو مدخل البوابة الشغال)
                                        val loadon = log.lastOrNull { it.contains("رابط البوابة (loadon) بالحرف:") }
                                            ?.substringAfter("بالحرف:").orEmpty().trim()
                                        gateUrl = loadon.ifBlank { ses.gateEntryUrl.orEmpty().ifBlank { ses.gateUrl.orEmpty() } }
                                            log.add("صفحة البوابة اتحفظت: " + gateDbg.length + " حرف على " + gateUrl.take(80))
                                        }
                                        DeviceHunt.GateResult(g.links, ses.gateHtml.orEmpty(), ses.gateUrl.orEmpty())
                                    }
                                }, onPage = { kind2, pu2, ph2 ->
                                    if (kind2 == "title") {
                                        if (dbg.isEmpty()) dbg = DeviceHunt.capHtml(ph2)
                                    } else if (searchDbg.size < 2) {
                                        // كل محاولة بحث بتتحفظ لوحدها مع اللينك اللي كانت عليه — عشان أصل أي لينك يبقى معروف
                                        searchDbg.add(DeviceHunt.capHtml(ph2, 40_000))
                                        searchUrls.add(pu2)
                                        log.add("صفحة بحث " + searchDbg.size + ": " + pu2.take(90) + " — " + ph2.length + " حرف")
                                    }
                                }, click = { href: String -> renderOne(href, true) })
                                    }
                                } finally {
                                    try {
                                        val tk = ses.tokenUrl.orEmpty()
                                        if (tk.isNotBlank()) {
                                            Repo.db.collection("prepjobs").document(jid)
                                                .update(mapOf("tokenUrl" to tk, "tokenAt" to System.currentTimeMillis())).await()
                                            log.add("التوكن اتحفظ للمرة الجاية: " + tk.take(100))
                                        }
                                    } catch (_: Throwable) {}
                                    try { ses.close() } catch (_: Throwable) {}
                                }
                            }
                        } catch (_: Throwable) { null }
                        // موقع رد بتحدي؟ يتسجّل needsBrowser والدورة تكمل أوتوماتيك من غير أي عنصر واجهة
                        val chSite = log.firstOrNull { it.contains("تحدي حماية على ") }
                            ?.substringAfter("تحدي حماية على ")?.trim()?.substringBefore(' ')
                        if (!found.isNullOrEmpty()) {
                            // التحقق على الجهاز نفسه: التوكنات الموقّعة مربوطة بآي بي الجهاز، ففحص السيرفر بيرفضها غلط
                            val verified = DeviceHunt.verifyOnDevice(found, log)
                            if (verified.isNotEmpty()) {
                                Repo.db.collection("prepjobs").document(jid).update(mapOf(
                                    "state" to "found",
                                    "links" to verified.take(1000).map { mapOf("u" to it.u, "q" to it.q, "s" to it.s, "e" to it.e) },
                                    "dv" to true,   // اتتحقق على الجهاز — السيرفر ميعيدش الفحص
                                    "log" to log.takeLast(300),
                                    "foundAt" to System.currentTimeMillis(),
                                )).await()
                                kick("ext_watch.yml")
                                // ربط المهام: اللينك الفايز بيتحفظ في حقل link على المهمة،
                                // والمهمة بتتولّد وتشتغل على طول — التأكيد اتعمل هنا في التهيئة، مفيش تأكيد تاني في كارت المهام
                                val win = verified.first()
                                try {
                                    Repo.db.collection("prepjobs").document(jid).update(mapOf(
                                        "link" to win.u,
                                        "linkQ" to win.q,
                                        "linkServer" to win.s,
                                    )).await()
                                } catch (_: Throwable) {}
                                try {
                                    val tm = (pc["tmdbId"] as? Number)?.toLong() ?: 0L
                                    val isSer = (pc["kind"] as? String) == "series"
                                    val sea = (pc["season"] as? Number)?.toInt() ?: 1
                                    val epn = (pc["episode"] as? Number)?.toInt() ?: 1
                                    val nm = (pc["name"] as? String).orEmpty().ifBlank { names.firstOrNull().orEmpty() }
                                    val ttl = (pc["title"] as? String).orEmpty().ifBlank { nm }
                                    val ok2 = AutoPilot.upsertEpisode(
                                        tmdbId = tm, title = ttl, type = if (isSer) "series" else "movie",
                                        season = sea, number = epn, link = win.u, epName = nm
                                    )
                                    if (ok2) log.add("المهام: " + (if (isSer) "حلقة" else "فيلم") + " م" + sea + " ح" + epn +
                                        " اتكتب في المهمة باللينك " + win.u.take(90) + " — بتبدأ على طول (مفيش تأكيد تاني)")
                                    else log.add("المهام: اللينك فاضي — مفيش ربط")
                                } catch (e: Exception) { log.add("ربط المهام فشل: " + (e.message ?: "").take(60)) }
                                msg = "لاقى ${verified.size} لينك شغال ✓ (اتحقق منهم على جهازك نفسه) — السيرفر بيكمل الدورة لوحده."
                            } else {
                                if ((pc["kind"] as? String) == "series") {
                                    try {
                                        AutoPilot.upsertEpisode(
                                            (pc["tmdbId"] as? Number)?.toLong() ?: 0L,
                                            (pc["title"] as? String).orEmpty().ifBlank { names.firstOrNull().orEmpty() },
                                            "series", (pc["season"] as? Number)?.toInt() ?: 1, (pc["episode"] as? Number)?.toInt() ?: 1,
                                            "", (pc["name"] as? String).orEmpty(), state = "error", err = "مش موجود على الموقع"
                                        )
                                    } catch (_: Throwable) {}
                                }
                                val why = "لاقى ${found.size} لينك بس ولا واحد رد من جهازك"
                                Repo.db.collection("prepjobs").document(jid).update(mapOf(
                                    "state" to "failed",
                                    "log" to (log.takeLast(19) + tlStamp(why)),
                                    "foundAt" to System.currentTimeMillis(),
                                )).await()
                                msg = "$why."
                            }
                        } else if (log.any { it.contains("رجّعت الرئيسية") }) {
                            val upd = mutableMapOf<String, Any>(
                                "state" to "needs-session",
                                "needsSession" to true,
                                "log" to log.takeLast(300),
                            )
                            if (dbg.isNotBlank()) upd["dbgHtml"] = dbg
                            putSearch(upd)
                            if (gateDbg.isNotBlank()) { upd["gateHtml"] = gateDbg; upd["gateUrl"] = gateUrl }
                            Repo.db.collection("prepjobs").document(jid).update(upd).await()
                            msg = "الموقع رجّع الرئيسية بدل صفحة الفيلم — الجلسة مش مكمّلة."
                        } else if (chSite != null) {
                            // تحدي حماية = مفيش فشل يظهر للمستخدم: الوظيفة تفضل searching وneedsBrowser يوصّل الموقع والاسم
                            // عشان البحث يتعمل بمتصفح حقيقي من جهتنا والدورة تكمل لوحدها من غير ما المستخدم يشوف أو يعمل حاجة
                            val upd = mutableMapOf<String, Any>(
                                "needsBrowser" to chSite,
                                "query" to names.firstOrNull().orEmpty(),
                                "log" to log.takeLast(300),
                                "dbgHtml" to dbg,
                                "gateHtml" to gateDbg,
                                "gateUrl" to gateUrl,
                            )
                            putSearch(upd)
                            Repo.db.collection("prepjobs").document(jid).update(upd).await()
                            msg = "بيدور في المواقع وهيكمل لوحده."
                        } else {
                            val why = if (found == null) "البحث خد وقت أطول من المسموح" else "مفيش لينكات اتلاقت في المواقع المفعّلة"
                            val upd = mutableMapOf<String, Any>(
                                "state" to "failed",
                                "log" to (log.takeLast(19) + tlStamp(why)),
                                "foundAt" to System.currentTimeMillis(),
                                "gateHtml" to gateDbg,
                                "gateUrl" to gateUrl,
                            )
                            putSearch(upd)
                            Repo.db.collection("prepjobs").document(jid).update(upd).await()
                            msg = "$why — فعّل مواقع تانية أو اتأكد إنها شغالة."
                        }
                    } catch (e: Exception) { msg = "مقدرتش أبدأ: ${e.message?.take(60)}" }
                    busy = false
            }

        fun startPrep(pc: Map<String, Any?>) {
            if (busy) return
            if ((pc["kind"] as? String) != "series") { startPrepOne(pc + mapOf("season" to 1, "episode" to 1)); return }
            val s = seasonS.toIntOrNull() ?: 1
            val f = (epFrom.toIntOrNull() ?: 1).coerceAtLeast(1)
            val t = (epTo.toIntOrNull() ?: f).coerceAtLeast(f)
            if (t - f > 199) { msg = "عدد الحلقات كبير — أقل من 200"; return }
            val tvId = (pc["tmdbId"] as? Number)?.toLong() ?: 0L
            busy = true
            prepScope.launch {
                val base = (pc["name"] as? String).orEmpty()
                val ttl = (pc["title"] as? String).orEmpty().ifBlank { base }
                // قائمة المسلسل الكاملة من TMDb (كل المواسم وكل الحلقات) — لو مش متاحة نرجع للمدى اليدوي
                val all = if (tvId > 0L) tmdbAllEpisodes(tvId) else emptyList()
                val list = if (all.isNotEmpty()) all else (f..t).map { Triple(s, it, "") }
                // كل حلقة بتتعلّم في المهام من الأول — اللي مش هيتجاب بيفضل معلّم إنه مش موجود
                for (e in list) {
                    try {
                        AutoPilot.upsertEpisode(tvId, ttl, "series", e.first, e.second, "",
                            (base + " م" + e.first + " ح" + e.second).trim(), state = "error", err = "لسه — لسه ما اتجابتش")
                    } catch (_: Throwable) {}
                }
                for (e in list) {
                    val pcc = pc + mapOf(
                        "season" to e.first, "episode" to e.second,
                        "name" to (base + " م" + e.first + " ح" + e.second + " " + e.third).trim(),
                    )
                    try { startPrepOne(pcc).join() } catch (_: Throwable) {}
                    kotlinx.coroutines.delay(2000)
                }
                busy = false
                msg = "المسلسل دخل: " + list.size + " حلقة في المهام (اللي مش موجود على الموقع بيفضل معلّم)"
            }
        }


    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {

        // ---- وضع الجهاز المخصص: الجهاز يفضل شغال وياخد المهام اللي محتاجة متصفح ----
        var dmOn by remember { mutableStateOf(DeviceMode.isOn()) }
        val dmStatus by DeviceMode.status.collectAsState()
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Switch(checked = dmOn, onCheckedChange = { on -> dmOn = on; DeviceMode.setOn(ctx, on) })
            Column(Modifier.weight(1f)) {
                Text("وضع الجهاز المخصص", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = C.Soft)
                Text(
                    if (dmOn) "تلقائي: " + dmStatus else "مقفول — شغّله عشان المهام اللي الموقع بيرد عليها بتحدي تتحل من الجهاز",
                    fontSize = 11.sp, color = C.Muted
                )
            }
        }

        // ---- مواقع المصادر ----
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(C.Card).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("مواقع المصادر", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = C.Soft)
            Text("المواقع اللي النظام بيدور فيها. بيجربها بالترتيب وياخد أعلى جودة وأسرع رابط.", fontSize = 11.sp, color = C.Muted)
            if (sites.isEmpty()) Text("مفيش مواقع لسه. ضيف رابط موقع واتحقق.", fontSize = 12.sp, color = C.Muted)
            sites.forEachIndexed { i, s ->
                val on = s["on"] != false
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.foundation.layout.Column(Modifier.weight(1f)) {
                        val nm = (s["name"] as? String).orEmpty()
                        if (nm.isNotBlank()) Text(nm, fontSize = 12.sp, color = if (on) C.Soft else C.Muted, fontWeight = FontWeight.SemiBold)
                        Text((s["u"] as? String).orEmpty(), fontSize = 11.sp, color = C.Muted, maxLines = 1)
                        val stv = (s["st"] as? String).orEmpty()
                        Text(when {
                            stv == "checking" -> "بيتحقق…"
                            on && stv == "ok" -> "شغال ✓"
                            on && stv == "fail" -> "مفعل — فشل آخر تحقق"
                            on -> "مفعل"
                            stv == "fail" -> "متوقف — فشل التحقق"
                            else -> "متوقف"
                        }, fontSize = 10.sp, color = if (on && stv != "fail") C.Green else C.Muted)
                    }
                    androidx.compose.material3.Switch(checked = on, onCheckedChange = { v ->
                        val host = normSite((s["u"] as? String).orEmpty())
                        saveSites(sites.mapIndexed { j, x -> if (j == i) x + mapOf("on" to v, "st" to (if (v) "checking" else (x["st"] ?: ""))) else x })
                        if (v && host.isNotBlank()) scope.launch {
                            val ok = try { Http.call("GET", "https://$host").code in 200..399 } catch (e: Exception) { false }
                            saveSites(sites.map { x -> if (normSite((x["u"] as? String).orEmpty()) == host) x + mapOf("st" to (if (ok) "ok" else "fail")) else x })
                        }
                    })
                    TextButton(onClick = { saveSites(sites.filterIndexed { j, _ -> j != i }) }) { Text("حذف", color = C.Red, fontSize = 12.sp) }
                }
            }
            Field("رابط موقع (https://…)", newSite, { newSite = it.trim() })
            BrandButton(if (busy) "لحظة…" else "إضافة", {
                if (!busy && newSite.isNotBlank()) {
                    val host = normSite(newSite)
                    when {
                        host.isBlank() -> siteMsg = "اكتب رابط صحيح"
                        sites.any { normSite((it["u"] as? String).orEmpty()) == host } -> siteMsg = "الموقع ده موجود بالفعل"
                        else -> {
                            saveSites(sites + mapOf("u" to "https://$host", "on" to false, "name" to "", "st" to "checking"))
                            newSite = ""
                            siteMsg = "اتضاف ✓ — بيتحقق لوحده في الخلفية"
                            scope.launch {
                                val ok = try { Http.call("GET", "https://$host").code in 200..399 } catch (e: Exception) { false }
                                saveSites(sites.map { x ->
                                    if (normSite((x["u"] as? String).orEmpty()) == host)
                                        x + mapOf("on" to ok, "st" to (if (ok) "ok" else "fail"))
                                    else x
                                })
                                siteMsg = if (ok) "الموقع بيرد ✓ واشتغل تلقائي" else "الموقع مش بيرد — اتعلم فاشل ومش هيدخل في الشغل"
                            }
                        }
                    }
                }
            }, Modifier.fillMaxWidth(), enabled = !busy)
            if (siteMsg.isNotBlank()) Text(siteMsg, fontSize = 12.sp, color = C.Muted)
        }

        // ---- البحث عن عنوان ----
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(C.Card).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("ابحث عن فيلم أو مسلسل", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = C.Soft)
            PrepNameField(name, { name = it })
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = kind == "movie", onClick = { kind = "movie" }, label = { Text("فيلم") })
                FilterChip(selected = kind == "series", onClick = { kind = "series" }, label = { Text("مسلسل") })
            }
            if (kind == "series") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Field("الموسم", seasonS, { seasonS = it.filter(Char::isDigit) }, Modifier.weight(1f))
                    Field("من حلقة", epFrom, { epFrom = it.filter(Char::isDigit) }, Modifier.weight(1f))
                    Field("إلى حلقة", epTo, { epTo = it.filter(Char::isDigit) }, Modifier.weight(1f))
                }
                Text("كل حلقة بتدخل مهمة لوحدها بجلسة وتوكن خاصين بيها. الحلقات بتشتغل واحدة ورا التانية.", fontSize = 11.sp, color = C.Muted)
            }
            if (busy) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), color = C.Green, strokeWidth = 2.dp)
                Text("  بيدور…", fontSize = 12.sp, color = C.Muted)
            }
            BrandButton("ابحث", {
                if (name.isBlank()) msg = "اكتب الاسم الأول" else scope.launch(Dispatchers.IO) {
                    busy = true; msg = ""; matches = emptyList()
                    try {
                        val key = Tmdb.serverKey()
                        val k = if (kind == "series") "tv" else "movie"
                        val seen = mutableSetOf<Int>()
                        val out = mutableListOf<org.json.JSONObject>()
                        val enHits = mutableMapOf<Int, org.json.JSONObject>()
                        // اللغتين دايمًا: ar للاسم المعرب وen-US للبوستر الأصلي — مفيش break بينهم
                        for (lang in listOf("ar", "en-US")) {
                            val arr = org.json.JSONObject(httpGet("https://api.themoviedb.org/3/search/$k?api_key=$key&language=$lang&query=" +
                                java.net.URLEncoder.encode(name.trim(), "UTF-8"))).optJSONArray("results") ?: continue
                            for (ix in 0 until arr.length()) {
                                val o = arr.getJSONObject(ix)
                                val id = o.optInt("id")
                                if (id <= 0) continue
                                if (lang == "en-US") enHits[id] = o
                                if (seen.add(id)) out.add(o)
                            }
                        }
                        if (out.isEmpty()) msg = "مش لاقي الاسم ده — جرب تكتبه بطريقة تانية"
                        else { val ms = out.take(6).map { hit ->
                            // القاعدة الثابتة: الاسم المعروض هو original_title/original_name زي ما الإنتاج سمّاه — ممنوع ترجمة حرفية. المترجمات أسماء مستعارة للبحث بس
                            val loc = hit.optString(if (kind == "series") "name" else "title")
                            val orig = hit.optString(if (kind == "series") "original_name" else "original_title")
                            val isAr = hit.optString("original_language") == "ar"
                            // عربي بس متسوّق باسم إنجليزي (العنوان المعرب في TMDb ترجمة مش الاسم): يعرض الإنجليزي — زي 7 Dogs
                            val enT = enHits[hit.optInt("id")]?.optString(if (kind == "series") "name" else "title").orEmpty()
                            val t = if (isAr && loc.isNotBlank() && orig.isNotBlank() && loc != orig) enT.ifBlank { orig } else orig.ifBlank { loc }
                            // البوستر: الأجنبي دايمًا بوستر TMDb الأصلي (en-US)، مش أي بوستر مترجم
                            val posterHit = if (isAr) hit else (enHits[hit.optInt("id")] ?: hit)
                            val pp = posterHit.optString("poster_path")
                            mapOf(
                                "name" to name.trim(), "title" to t, "tmdbId" to hit.optInt("id"),
                                "otitle" to hit.optString(if (kind == "series") "original_name" else "original_title"),
                                "atitle" to loc,
                                "kind" to kind, "type" to if (kind == "series") "series" else "movie",
                                "year" to hit.optString(if (kind == "series") "first_air_date" else "release_date").take(4),
                                "poster" to (if (pp.isBlank() || pp == "null") "" else "https://image.tmdb.org/t/p/w500$pp"),
                            )
                        }
                        matches = ms
                        }
                    } catch (e: Exception) { msg = "مقدرتش أجيب العنوان: ${e.message?.take(60)}" }
                    busy = false
                }
            }, Modifier.fillMaxWidth(), enabled = !busy)
        }

        }

        // تلقائي تمامًا: لو فيه نتيجة واحدة واضحة، المهمة بتبدأ لوحدها من غير أي ضغطة
        androidx.compose.runtime.LaunchedEffect(matches) {
            if (matches.isEmpty()) return@LaunchedEffect
            // نتيجتين أو أكتر = كروت يختار منها بنفسه. نتيجة واحدة بس = تبدأ لوحدها
            val best = matches.firstOrNull().takeIf { matches.size == 1 }
            if (best != null) { matches = emptyList(); startPrep(best) }
        }

        if (matches.isNotEmpty()) {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(C.Card).padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("اختار من الكروت:", fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = C.Soft)
                matches.chunked(2).forEach { pair ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        pair.forEach { m ->
                            val pu = (m["poster"] as? String).orEmpty()
                            val tt = (m["title"] as? String).orEmpty().ifBlank { (m["name"] as? String).orEmpty() }
                            val yr = (m["year"] as? String).orEmpty()
                            val kindAr = if (m["type"] == "series") "مسلسل" else "فيلم"
                            Column(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(C.Card2)
                                .clickable { matches = emptyList(); startPrep(m) }.padding(6.dp),
                                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Box(Modifier.fillMaxWidth().height(150.dp).clip(RoundedCornerShape(8.dp)).background(C.Card), contentAlignment = Alignment.Center) {
                                    if (pu.isNotBlank()) AsyncImage(model = pu, contentDescription = tt, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                                    else Text(tt.trim().take(1).ifBlank { "؟" }, fontSize = 40.sp, fontWeight = FontWeight.Bold, color = C.Muted)
                                }
                                Text(tt, fontSize = 12.sp, color = C.Soft, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(listOf(yr, kindAr).filter { it.isNotBlank() }.joinToString(" · "), fontSize = 11.sp, color = C.Muted)
                            }
                        }
                        if (pair.size == 1) Box(Modifier.weight(1f))
                    }
                }
            }
        }


        if (msg.isNotBlank()) Text(msg, fontSize = 12.sp, color = C.Muted)

        // ---- مهام التهيئة وحالتها ----
        jobs.forEach { (id, j) ->
            val st = (j["state"] as? String).orEmpty()
            val nm = (j["name"] as? String).orEmpty()
            val links = (j["links"] as? List<*>)?.size ?: 0
            val note = (j["note"] as? String).orEmpty()
            val stAr = when (st) {
                "searching" -> "بيدور في المواقع…"
                "confirm" -> "لاقى $links لينك — بيكمل لوحده"
                "queued", "approved" -> "اتأكد ودخل المهام — الدورة شغالة"
                "failed" -> "وقف: ${note.ifBlank { "مفيش لينكات" }}"
                else -> st
            }
            var open by remember(id) { mutableStateOf(false) }
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(C.Card2).padding(horizontal = 10.dp, vertical = 6.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(nm, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = C.Soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(stAr, fontSize = 12.sp, color = if (st == "failed") C.Red else C.Muted, maxLines = if (open) 6 else 1, overflow = TextOverflow.Ellipsis)
                    }
                    TextButton(onClick = { open = !open }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 0.dp)) {
                        Text(if (open) "−" else "+", fontSize = 20.sp, color = C.Soft)
                    }
                }
                if (open) {
                    Column(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("الحالة: " + st.ifBlank { "—" }, fontSize = 12.sp, color = C.Muted)
                        Text("لينكات: " + links, fontSize = 12.sp, color = C.Muted)
                        if (note.isNotBlank()) Text("ملاحظة: " + note, fontSize = 12.sp, color = C.Muted)
                        val t = (j["foundAt"] as? Number)?.toLong() ?: (j["at"] as? Number)?.toLong() ?: 0L
                        if (t > 0) Text("آخر تحديث: " + fmtDate(t), fontSize = 12.sp, color = C.Muted)
                        Text("معرّف: " + id.take(10), fontSize = 11.sp, color = C.Muted)
                    }
                }
                // بوابة/كابتشا محتاجة تدخله: زرار يفتح نفس الصفحة اللي اتحدّت (مش جذر الموقع) ويكمّل بنفسه
                val gateU = (j["gateUrl"] as? String).orEmpty()
                val searchU = (j["searchUrl"] as? String).orEmpty()
                val nbSite = (j["needsBrowser"] as? String).orEmpty()
                val logTxt = (j["log"] as? List<*>)?.joinToString(" ") { it.toString() }.orEmpty()
                val needsHuman = st == "needs-session" || nbSite.isNotBlank() ||
                    (st == "searching" && (logTxt.contains("كابتشا") || logTxt.contains("ممريرة بشرية") || logTxt.contains("تمريرة بشرية")))
                val openUrl = gateU.ifBlank { searchU }.ifBlank { if (nbSite.isNotBlank()) "https://$nbSite/" else "" }
                // البوابة بتشتغل بس من رابط loadon/?link= اللي زرار صفحة الفيلم بينتجه.
                // أي رابط قديم شكله blog-post.html مجرد بيتمسح ومش بيتعرض (مش بيفتح ولا في Chrome).
                val okGate = openUrl.contains("/loadon/?link=")
                if (needsHuman && openUrl.isNotBlank() && !okGate) {
                    Text("رابط البوابة القديم (blog-post) اتشال — الدورة الجاية بتجيب رابط loadon الجديد", fontSize = 11.sp, color = C.Muted)
                }
                if (needsHuman && openUrl.isNotBlank() && okGate) {
                    BrandButton("افتح الصفحة وأنا أعدّي التحقق", {
                        try {
                            val refU = (j["gateRef"] as? String).orEmpty()
                            Repo.prefs.edit().putString("solve_url", openUrl)
                                .putString("solve_ref", refU).putString("solve_job", id).apply()
                            ctx.startActivity(android.content.Intent(ctx, SolveActivity::class.java)
                                .putExtra("url", openUrl).putExtra("ref", refU).putExtra("job", id)
                                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                        } catch (_: Throwable) {}
                    }, Modifier.fillMaxWidth())
                }
            }
        }
    }
