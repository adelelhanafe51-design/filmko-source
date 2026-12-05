package com.filmko.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request

/**
 * حالة التخزين والمرايا: قراءة config/storage وconfig/alerts (بيكتبهم خط الأنابيب)، فحص صحة تلقائي بعد دخول الأدمن،
 * وترتيب روابط الفيديو بحيث الروابط الميتة تتأجل. التطبيق بيكتشف ويعرض بس؛ مفيش تشغيل لأي workflow من التطبيق.
 */
object Storage {
    data class Prov(val id: String, val kind: String, val host: String, val status: String, val checkedAt: Long, val copies: Int)
    data class Line(val level: Int, val text: String)   // 0 سليم، 1 تنبيه، 2 مشكلة

    val providers = MutableStateFlow<List<Prov>>(emptyList())
    val summary = MutableStateFlow("")
    val minCopies = MutableStateFlow(2)
    val updatedAt = MutableStateFlow(0L)
    val alerts = MutableStateFlow<List<Line>>(emptyList())
    /** تنبيهات محلية (نقل تلقائي فشل): بتظهر في الشريط مع تنبيهات السيرفر */
    val localAlerts = MutableStateFlow<List<Line>>(emptyList())
    val lines = MutableStateFlow<List<Line>>(emptyList())
    val checking = MutableStateFlow(false)
    val dismissed = MutableStateFlow("")
    @Volatile private var watching = false

    fun host(u: String): String = try { android.net.Uri.parse(u).host.orEmpty().lowercase() } catch (_: Exception) { "" }

    private fun deadHosts(): Set<String> =
        providers.value.filter { it.status == "dead" && it.host.isNotBlank() }.map { it.host.lowercase() }.toSet()

    /** الروابط السليمة الأول بنفس ترتيبهم، والروابط بتاعة مزوّد معلّم "dead" في الآخر (مش بتتشال: لو كل حاجة وقعت نجرّبها برضه) */
    private val badUrls = java.util.Collections.synchronizedSet(HashSet<String>())
    /** رابط فشل بـ 4xx أو مفتوحش: يتأجل لآخر القايمة لحد ما التطبيق يتقفل (مش بيتشال) */
    fun markBad(url: String) { badUrls.add(url) }

    fun order(urls: List<String>): List<String> {
        val d = deadHosts()
        val u = urls.distinct()
        if (d.isEmpty() && badUrls.isEmpty()) return u
        val (bad, good) = u.partition { host(it) in d || it in badUrls }
        return good + bad
    }

    // ---- اختيار المرآة بالأسرع (أمر عادل 6:00) ----
    // بنقيس زمن استجابة كل مرآة في الخلفية (طلب Range صغير) وبنرتّب المرايا بالقياس في المرة الجاية.
    // مفيش أي تأخير على البدء: أول مرة الترتيب زي ما هو والقياس بيحصل بالتوازي، وبعدها الأسرع بيبقى الأول.
    private val lat = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val probing = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    fun noteLatency(u: String, ms: Long) { if (ms in 1..20_000) lat[u] = ((lat[u] ?: ms) * 3 + ms) / 4 }

    fun probeAsync(u: String) {
        if (u.isBlank() || !u.startsWith("http")) return
        if (probing.putIfAbsent(u, true) != null) return
        Thread {
            val t0 = android.os.SystemClock.elapsedRealtime()
            try {
                val rq = Request.Builder().url(u).header("User-Agent", Net.UA).header("Range", "bytes=0-0").build()
                Net.client.newCall(rq).execute().use { if (it.code in 200..299) noteLatency(u, android.os.SystemClock.elapsedRealtime() - t0) }
            } catch (_: Throwable) {
            } finally { probing.remove(u) }
        }.start()
    }

    /** ترتيب المرايا: الميتة آخراً، وبعدين الأسرع حسب القياس، وغير المقيس يتقاس في الخلفية */
    fun byLatency(urls: List<String>): List<String> {
        val u = order(urls)
        if (lat.isEmpty()) { u.take(3).forEach { probeAsync(it) }; return u }
        val sorted = u.sortedBy { lat[it] ?: Long.MAX_VALUE }
        sorted.take(3).forEach { probeAsync(it) }
        return sorted
    }

    fun watch() {
        if (watching) return
        watching = true
        Repo.db.collection("config").document("storage").addSnapshotListener { s, _ ->
            val m = s?.data ?: return@addSnapshotListener
            summary.value = (m["summary"] as? String).orEmpty()
            minCopies.value = ((m["minCopies"] as? Number)?.toInt() ?: 2).coerceIn(1, 5)
            updatedAt.value = (m["updatedAt"] as? Number)?.toLong() ?: 0L
            providers.value = (m["providers"] as? List<*>).orEmpty().mapNotNull { x ->
                val p = x as? Map<*, *> ?: return@mapNotNull null
                Prov(
                    (p["id"] as? String).orEmpty(), (p["kind"] as? String).orEmpty(), (p["host"] as? String).orEmpty(),
                    (p["status"] as? String ?: "ok").lowercase(), (p["checkedAt"] as? Number)?.toLong() ?: 0L,
                    (p["copies"] as? Number)?.toInt() ?: 0
                )
            }
        }
        // مسار التنبيهات لسه بيتأكد عليه: بنقرا أول حقل مصفوفة في config/alerts
        Repo.db.collection("config").document("alerts").addSnapshotListener { s, _ ->
            val m = s?.data ?: run { alerts.value = emptyList(); return@addSnapshotListener }
            val arr = (m["items"] as? List<*>) ?: (m["alerts"] as? List<*>) ?: m.values.firstOrNull { it is List<*> } as? List<*> ?: emptyList<Any>()
            alerts.value = arr.mapNotNull { x ->
                val p = x as? Map<*, *> ?: return@mapNotNull null
                val lv = (p["level"] as? String).orEmpty().lowercase()
                Line(if (lv == "crit" || lv == "error" || lv == "bad") 2 else 1, (p["text"] as? String).orEmpty())
            }.filter { it.text.isNotBlank() }
        }
    }

    private suspend fun probe(url: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val r = Request.Builder().url(url).header("Range", "bytes=0-0").header("User-Agent", Net.UA).get().build()
            Net.client.newCall(r).execute().use { it.code == 200 || it.code == 206 }
        } catch (_: Exception) {
            // محاولة ثانية: فشل لحظي في الشبكة مش معناه إن الرابط خرب
            try {
                kotlinx.coroutines.delay(1500)
                val r2 = Request.Builder().url(url).header("Range", "bytes=0-0").header("User-Agent", Net.UA).get().build()
                Net.client.newCall(r2).execute().use { it.code == 200 || it.code == 206 }
            } catch (_: Exception) { false }
        }
    }

    /** فحص صحة كامل. الأدمن بس. بيعرض النتيجة بس ومابيشغّلش أي workflow. */
    suspend fun check(force: Boolean = false) {
        if (checking.value) return
        checking.value = true
        val out = ArrayList<Line>()
        try {
            try { Sources.loadAll() } catch (_: Exception) {}
            try { Vault.pullPass() } catch (_: Exception) {}
            val ctx = Repo.appCtx

            // 1) Firebase والبدائل
            val fo = DbSwitch.failNotice(ctx)
            out.add(if (fo.isNotBlank()) Line(2, "Firebase: الأساسي ($fo) وقع والتطبيق شغال على البديل") else Line(0, "Firebase: الأساسي شغال"))
            val na = DbSwitch.alts(ctx).size
            out.add(if (na > 0) Line(0, "قواعد Firebase البديلة: $na (تحويل تلقائي)") else Line(1, "مفيش قاعدة Firebase بديلة"))

            // 2) أماكن النسخ الاحتياطي
            val dests = Sources.items(Sources.BACKUP).filter { it.enabled && it.key.isNotBlank() }
            if (dests.isEmpty()) out.add(Line(0, "نسخ البيانات الاحتياطي بيتم من السيرفر (مشفّر خارج الجهاز)، ومفيش أماكن نسخ مضافة على الجهاز"))
            var okPlaces = 0
            for (s in dests) {
                val repo = CloudBackup.resolveRepo(s)
                if (repo == null) { out.add(Line(2, "نسخ احتياطي ${s.name}: التوكن مش شغال")); continue }
                val r = Http.call("GET", "https://api.github.com/repos/$repo", CloudBackup.authH(s))
                when {
                    r.code == 200 -> { okPlaces++; out.add(Line(0, "نسخ احتياطي ${s.name}: $repo شغال")) }
                    r.code == -1 -> out.add(Line(1, "نسخ احتياطي ${s.name}: مفيش اتصال"))
                    else -> out.add(Line(2, "نسخ احتياطي ${s.name}: $repo مش متاح (${r.code}). الحساب/التوكن محتاج مراجعة"))
                }
            }
            out.add(if (Vault.savedPass() != null) Line(0, "كلمة سر النسخ: محمّلة") else Line(2, "كلمة سر النسخ مش موجودة"))
            try { out.add(Line(if (CloudBackup.lastOk() > 0) 0 else 1, "آخر نسخة سحابية: " + (CloudBackup.lastOk().takeIf { it > 0 }?.let { java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US).format(java.util.Date(it)) } ?: "لسه"))) } catch (_: Exception) {}

            // 3) المرآة والنسخ (روابط vmirrors)
            val prim = VidLink.repo(); val pt = VidLink.cfg().key.trim()
            var mirrorSecret = false
            if (prim.isNotBlank() && pt.isNotBlank()) {
                val r = Http.call("GET", "https://api.github.com/repos/$prim/actions/secrets?per_page=100", mapOf("Authorization" to "Bearer $pt", "Accept" to "application/vnd.github+json"))
                if (r.code == 200) {
                    val a = org.json.JSONObject(r.body).optJSONArray("secrets")
                    if (a != null) for (i in 0 until a.length()) if (a.getJSONObject(i).optString("name") == "MIRROR_REPOS") mirrorSecret = true
                    Repo.prefs.edit().putBoolean("vm_repo", mirrorSecret).apply()
                }
            }
            var low = 0; var dead = 0; var files = 0
            val hostFail = HashMap<String, Int>(); val hostOk = HashMap<String, Int>()
            val docs = withTimeoutOrNull(20_000L) { Repo.db.collection("vmirrors").get().await() }
            val minC = minCopies.value
            if (docs != null) for (d in docs.documents.take(60)) {
                for ((k, v) in d.data.orEmpty()) {
                    val urls = (v as? List<*>).orEmpty().mapNotNull { it as? String }.filter { it.startsWith("http") }
                    if (urls.isEmpty()) continue
                    files++
                    // فيلم منقول لمخازن خارجية: بنحكم عليه بالنسخ الخارجية بس (رابط GitHub الأساسي هوية بس ومش بيتحسب ولا بيتفحص)
                    val ext = urls.filter { host(it) != "github.com" && !host(it).endsWith(".github.com") && !host(it).endsWith("githubusercontent.com") }
                    val moved = ext.isNotEmpty()
                    val probeList = if (moved) ext else urls
                    var live = 0
                    for (u in probeList.take(6)) {
                        val ok = probe(u); val h = host(u)
                        if (ok) { live++; hostOk[h] = (hostOk[h] ?: 0) + 1 } else { dead++; hostFail[h] = (hostFail[h] ?: 0) + 1 }
                    }
                    // غير منقول: نسخة GitHub الأساسية بتتحسب نسخة إضافية. منقول: النسخ الخارجية السليمة بس.
                    if ((if (moved) live else live + 1) < minC) low++
                }
            }
            if (files == 0) out.add(Line(if (mirrorSecret) 0 else 1, if (mirrorSecret) "المرآة: مضبوطة على السيرفر (لسه مفيش روابط نسخ مسجّلة)" else "المرآة: غير مضبوطة"))
            else {
                for ((h, n) in hostFail) out.add(Line(2, "رابط/مزوّد $h: $n فشل، ${hostOk[h] ?: 0} سليم"))
                for ((h, n) in hostOk) if (!hostFail.containsKey(h)) out.add(Line(0, "مزوّد $h: $n رابط سليم"))
                out.add(if (low == 0) Line(0, "النسخ: كل ملف عليه $minC نسخة على الأقل ($files ملف)") else Line(2, "النسخ: $low من $files ملف تحت الحد ($minC)"))
            }
            if (summary.value.isNotBlank()) out.add(Line(0, "خط التخزين: " + summary.value))
            out.addAll(alerts.value.map { Line(it.level, "تنبيه: " + it.text) })
            out.addAll(localAlerts.value)

        } catch (e: Exception) {
            out.add(Line(1, "الفحص وقف: " + (e.message ?: "")))
        } finally {
            lines.value = out
            checking.value = false
        }
    }
}

@Composable
fun StatusPanel() {
    val ls by Storage.lines.collectAsState()
    val busy by Storage.checking.collectAsState()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val worst = ls.maxOfOrNull { it.level } ?: 0
    Column(
        Modifier.fillMaxWidth().padding(12.dp).background(C.Card, RoundedCornerShape(12.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Text(
            if (busy) "جاري الفحص..." else if (ls.isEmpty()) "الحالة: لسه ما اتفحصتش" else if (worst == 0) "✓ كل حاجة سليمة" else if (worst == 1) "⚠ فيه تنبيهات" else "✗ فيه مشاكل",
            fontSize = 15.sp, color = if (worst == 2) C.Red else C.Soft
        )
        for (l in ls) Text((if (l.level == 0) "✓ " else if (l.level == 1) "⚠ " else "✗ ") + l.text, fontSize = 12.sp, color = if (l.level == 2) C.Red else C.Muted)
        OutlinedButton(enabled = !busy, onClick = { scope.launch { Storage.check(true) } }, modifier = Modifier.fillMaxWidth()) { Text("افحص دلوقتي") }
    }
}

/** إشعار خفيف للأدمن: المشاكل المهمة بس (مستوى 2)، ويتقفل بزر تمام لحد الفحص الجاي */
@Composable
fun ProblemBanner() {
    val ls by Storage.lines.collectAsState()
    val seen by Storage.dismissed.collectAsState()
    val bad = ls.filter { it.level == 2 }.map { it.text }.distinct()
    if (bad.isEmpty() || bad.joinToString("|") == seen) return
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).background(C.Card, RoundedCornerShape(12.dp)).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        for (t in bad.take(3)) Text("⚠ " + t, fontSize = 12.sp, color = C.Red)
        if (bad.size > 3) Text("و${bad.size - 3} مشاكل تانية", fontSize = 11.sp, color = C.Muted)
        androidx.compose.material3.TextButton(onClick = { Storage.dismissed.value = bad.joinToString("|") }) { Text("تمام", fontSize = 12.sp) }
    }
}
