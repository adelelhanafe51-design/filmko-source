package com.filmko.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import org.json.JSONObject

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
    var msg by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var cards by remember { mutableStateOf<List<Pair<String, Map<String, Any?>>>>(emptyList()) }
    var hidden by remember { mutableStateOf<Set<String>>(emptySet()) }
    var pending by remember { mutableStateOf<Map<String, Any?>?>(null) }

    DisposableEffect(Unit) {
        val r1 = Repo.db.collection("hub").document("prep_sites").addSnapshotListener { d, _ ->
            @Suppress("UNCHECKED_CAST")
            sites = (d?.get("sites") as? List<Map<String, Any?>>).orEmpty()
        }
        val r2 = Repo.db.collection("prepjobs").addSnapshotListener { qs, _ ->
            jobs = (qs?.documents.orEmpty()).map { it.id to (it.data ?: emptyMap()) }
                .sortedByDescending { (it.second["created"] as? Number)?.toLong() ?: 0L }
        }
        val r3 = Repo.db.collection("adminsupport").document("main").collection("msgs")
            .orderBy("at", com.google.firebase.firestore.Query.Direction.DESCENDING).limit(40)
            .addSnapshotListener { qs, _ ->
                cards = (qs?.documents.orEmpty()).mapNotNull { d ->
                    if ((d.getString("from") ?: "") != "assistant") return@mapNotNull null
                    val inner = Seal.open(d.id, d.data ?: emptyMap())
                    @Suppress("UNCHECKED_CAST")
                    val c = inner["card"] as? Map<String, Any?> ?: return@mapNotNull null
                    if ((c["cid"] as? String).isNullOrBlank()) return@mapNotNull null
                    d.id to c
                }
            }
        onDispose { r1.remove(); r2.remove(); r3.remove() }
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

    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {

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
                        Text(if (on) "شغال" else "متوقف", fontSize = 10.sp, color = if (on) C.Green else C.Muted)
                    }
                    androidx.compose.material3.Switch(checked = on, onCheckedChange = { v ->
                        saveSites(sites.mapIndexed { j, x -> if (j == i) x + mapOf("on" to v) else x })
                    })
                    TextButton(onClick = { saveSites(sites.filterIndexed { j, _ -> j != i }) }) { Text("حذف", color = C.Red, fontSize = 12.sp) }
                }
            }
            Field("رابط موقع (https://…)", newSite, { newSite = it.trim() })
            BrandButton(if (busy) "بيتحقق…" else "إضافة وتحقق", {
                if (!busy && newSite.isNotBlank()) scope.launch {
                    busy = true; msg = ""
                    val u = if (newSite.startsWith("http")) newSite else "https://$newSite"
                    val r = try { Http.call("GET", u) } catch (e: Exception) { null }
                    if (r != null && r.code in 200..399) {
                        saveSites(sites + mapOf("u" to u.trimEnd('/'), "on" to true))
                        newSite = ""; msg = "الموقع بيرد ✓ واتضاف"
                    } else msg = "الموقع مش بيرد (${r?.code ?: "شبكة"}) — اتأكد من الرابط"
                    busy = false
                }
            }, Modifier.fillMaxWidth(), enabled = !busy)
        }

        // ---- البحث عن عنوان ----
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(C.Card).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("ابحث عن فيلم أو مسلسل", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = C.Soft)
            Field("اسم الفيلم أو المسلسل", name, { name = it })
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = kind == "movie", onClick = { kind = "movie" }, label = { Text("فيلم") })
                FilterChip(selected = kind == "series", onClick = { kind = "series" }, label = { Text("مسلسل") })
            }
            BrandButton("اعرض الكارت", {
                if (name.isBlank()) msg = "اكتب الاسم الأول" else scope.launch {
                    busy = true; msg = ""
                    try {
                        val key = Tmdb.serverKey()
                        val k = if (kind == "series") "tv" else "movie"
                        var hit: org.json.JSONObject? = null
                        for (lang in listOf("ar", "en-US")) {
                            val txt = httpGet("https://api.themoviedb.org/3/search/$k?api_key=$key&language=$lang&query=" +
                                java.net.URLEncoder.encode(name.trim(), "UTF-8"))
                            hit = org.json.JSONObject(txt).optJSONArray("results")?.optJSONObject(0)
                            if (hit != null) break
                        }
                        var posterPath = hit?.optString("poster_path").orEmpty()
                        if (hit != null && (posterPath.isBlank() || posterPath == "null")) {
                            // نتيجة العربي ممكن تيجي من غير بوستر: جرّب كل النتايج ثم الإنجليزي
                            for (lang in listOf("ar", "en-US")) {
                                if (posterPath.isNotBlank() && posterPath != "null") break
                                try {
                                    val arr = org.json.JSONObject(httpGet("https://api.themoviedb.org/3/search/$k?api_key=$key&language=$lang&query=" +
                                        java.net.URLEncoder.encode(name.trim(), "UTF-8"))).optJSONArray("results")
                                    for (ix in 0 until (arr?.length() ?: 0)) {
                                        val pp = arr!!.getJSONObject(ix).optString("poster_path")
                                        if (pp.isNotBlank() && pp != "null") { posterPath = pp; break }
                                    }
                                } catch (_: Exception) {}
                            }
                        }
                        if (hit == null) msg = "مش لاقي الاسم ده — جرب تكتبه بطريقة تانية"
                        else {
                            val t = hit.optString(if (kind == "series") "name" else "title").ifBlank {
                                hit.optString(if (kind == "series") "original_name" else "original_title")
                            }
                            pending = mapOf(
                                "name" to name.trim(), "title" to t, "tmdbId" to hit.optInt("id"),
                                "kind" to kind, "type" to if (kind == "series") "series" else "movie",
                                "year" to hit.optString(if (kind == "series") "first_air_date" else "release_date").take(4),
                                "poster" to posterPath.let { if (it.isBlank() || it == "null") "" else "https://image.tmdb.org/t/p/w500$it" },
                            )
                        }
                    } catch (e: Exception) { msg = "مقدرتش أجيب العنوان: ${e.message?.take(60)}" }
                    busy = false
                }
            }, Modifier.fillMaxWidth(), enabled = !busy)
        }

        pending?.let { pc ->
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(C.Card).padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("تأكيد العنوان", fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = C.Soft)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    val pu = (pc["poster"] as? String).orEmpty()
                    if (pu.isNotBlank()) AsyncImage(model = pu, contentDescription = null, contentScale = ContentScale.Crop,
                        modifier = Modifier.width(90.dp).height(135.dp).clip(RoundedCornerShape(10.dp)).background(C.Card2))
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text((pc["title"] as? String).orEmpty() + " " + (pc["year"] as? String).orEmpty(), fontSize = 14.sp, color = C.Soft)
                        Text(if (pc["type"] == "series") "مسلسل" else "فيلم", fontSize = 11.sp, color = C.Muted)
                    }
                }
                BrandButton(if (busy) "شغال…" else "تأكيد وابدأ تلقائي", {
                    if (!busy) scope.launch {
                        busy = true; msg = ""
                        try {
                            Repo.db.collection("prepjobs").document("p" + System.currentTimeMillis().toString(36))
                                .set(pc + mapOf(
                                    "state" to "searching",
                                    "created" to System.currentTimeMillis(),
                                    "approvedAt" to System.currentTimeMillis(),   // بصمة تأكيد الأدمن نفسه
                                )).await()
                            kick("ext_watch.yml")
                            pending = null
                            msg = "اتأكد — بيدور في المواقع دلوقتي، والباقي تلقائي."
                        } catch (e: Exception) { msg = "مقدرتش أبدأ: ${e.message?.take(60)}" }
                        busy = false
                    }
                }, Modifier.fillMaxWidth(), enabled = !busy)
                TextButton(onClick = { pending = null }) { Text("إلغاء", color = C.Muted, fontSize = 12.sp) }
            }
        }

        if (msg.isNotBlank()) Text(msg, fontSize = 12.sp, color = C.Muted)

        // ---- الكروت المستنية تأكيد (كارت التهيئة + كارت الحلقات للمسلسلات) ----
        val visible = cards.filter { (id, _) -> id !in hidden }
        if (visible.isNotEmpty()) {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(C.Card).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("كروت مستنية تأكيدك", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = C.Soft)
                visible.forEach { (mid, c) ->
                    val title = (c["title"] as? String).orEmpty()
                    val year = (c["year"] as? String).orEmpty()
                    @Suppress("UNCHECKED_CAST")
                    val ls = (c["links"] as? List<*>)?.size ?: 0
                    val stage2 = (c["stage"] as? Number)?.toInt() == 2
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(C.Card2).padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(if (stage2) "$title — خريطة الحلقات ($ls حلقة)" else "$title $year".trim(), fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = C.Soft)
                        Text(if (stage2) "اتأكد من ترقيم المواسم والحلقات قبل التشغيل" else "لاقى $ls لينك — أعلى جودة جاهزة", fontSize = 11.sp, color = C.Muted)
                        BrandButton(if (busy) "شغال…" else "تأكيد", {
                            if (!busy) scope.launch {
                                busy = true; msg = ""
                                try {
                                    val cid = (c["cid"] as? String).orEmpty()
                                    val tid = (c["tmdbId"] as? Number)?.toInt() ?: 0
                                    val ctype = (c["type"] as? String).orEmpty()
                                    if (cid.isBlank() || tid == 0) { msg = "الكارت مش مقروء — اطلب البحث تاني"; busy = false; return@launch }
                                    val newMid = Repo.db.collection("adminsupport").document("main").collection("msgs").document().id
                                    val payload = mapOf("from" to "admin", "text" to "", "diag" to false, "att" to emptyList<Any>(), "confirm" to "$cid|$tid|$ctype")
                                    val sealed = Seal.seal(newMid, payload) ?: run { msg = "مفتاح الختم مش موجود في البناء"; busy = false; return@launch }
                                    Repo.db.collection("adminsupport").document("main").collection("msgs").document(newMid)
                                        .set(mapOf("from" to "admin", "at" to System.currentTimeMillis(), "_c" to sealed)).await()
                                    hidden = hidden + mid
                                    kick("support_intake.yml", JSONObject().put("ref", "main").put("inputs", JSONObject().put("kind", "confirm").put("msg_id", newMid)))
                                    msg = "اتأكد — جاري الإضافة للمهام وتشغيل الدورة"
                                } catch (e: Exception) { msg = "التأكيد وقع: ${e.message?.take(70)}" }
                                busy = false
                            }
                        }, Modifier.fillMaxWidth(), enabled = !busy)
                    }
                }
            }
        }

        // ---- مهام التهيئة وحالتها ----
        jobs.forEach { (id, j) ->
            val st = (j["state"] as? String).orEmpty()
            val nm = (j["name"] as? String).orEmpty()
            val links = (j["links"] as? List<*>)?.size ?: 0
            val note = (j["note"] as? String).orEmpty()
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(C.Card2).padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(nm, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = C.Soft)
                val stAr = when (st) {
                    "searching" -> "بيدور في المواقع…"
                    "confirm" -> "لاقى $links لينك — مستني تأكيدك فوق"
                    "queued", "approved" -> "اتأكد ودخل المهام — الدورة شغالة"
                    "failed" -> "وقف: ${note.ifBlank { "مفيش لينكات" }}"
                    else -> st
                }
                Text(stAr, fontSize = 12.sp, color = if (st == "failed") C.Red else C.Muted)
            }
        }
    }
}
