package com.filmko.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

/**
 * حارسين على صفحة المهام: واحد بياخد الأقسام الأربعة من المصدر لوحده، وواحد بياخد اسم بكتبه.
 * الحارس نفسه بيشتغل على السيرفر (مهمة مجدولة) — التطبيق بيكتب الإعدادات في config/akwam بس،
 * فالتليفون ممكن يكون مقفول. المفتاح الأساسي في الشغل: مفيش عمل يتنشر مرتين — السيرفر بيقفل
 * الاسم+السنة+النوع قبل ما ينزل حاجة.
 */
object AkwamGuard {
    private const val DOC = "akwam"
    private val doc get() = Repo.db.collection("config").document(DOC)
    val cfg = MutableStateFlow<Map<String, Any?>>(emptyMap())
    private var reg: com.google.firebase.firestore.ListenerRegistration? = null

    fun watch() {
        if (reg != null) return
        reg = doc.addSnapshotListener { s, _ -> cfg.value = s?.data ?: emptyMap() }
    }

    fun on(): Boolean = cfg.value["on"] as? Boolean ?: false
    fun nameOn(): Boolean = cfg.value["nameOn"] as? Boolean ?: false
    /** لكل حارس مصدره ولينكه النموذجي لوحده — تغيير واحد مش بيأثر على التانيين */
    fun url(k: String): String = (cfg.value["url" + k] as? String).orEmpty()
        .ifBlank { (cfg.value["url"] as? String).orEmpty() }.ifBlank { "https://akwam.ss" }

    fun sample(k: String): String = (cfg.value["sample" + k] as? String).orEmpty()

    suspend fun setSrc(k: String, url: String, sample: String): String = put(
        mapOf("url" + k to url.trim().trimEnd('/'), "sample" + k to sample.trim())
    ).let { if (it.startsWith("✓")) "✓ مصدر الحارس اتحفظ" else it }
    fun sec(k: String): Boolean = cfg.value["s_$k"] as? Boolean ?: true

    private suspend fun put(m: Map<String, Any?>): String = try {
        doc.set(m, com.google.firebase.firestore.SetOptions.merge()).await()
        "✓ اتحفظ"
    } catch (e: Exception) {
        "✗ الحفظ فشل: " + e.message.orEmpty().take(60)
    }

    suspend fun setOn(v: Boolean): String = put(mapOf("on" to v))
    suspend fun setNameOn(v: Boolean): String = put(mapOf("nameOn" to v))
    fun oldOn(): Boolean = cfg.value["oldOn"] as? Boolean ?: false
    suspend fun setOldOn(v: Boolean): String = put(mapOf("oldOn" to v))
    suspend fun setSec(k: String, v: Boolean): String = put(mapOf("s_$k" to v))

    /** طلب حارس بالاسم: السيرفر بياخده في التشغيلة الجاية، بيجيب العمل من المصدر ويديه للمهام */
    suspend fun ask(name: String): String {
        val q = name.trim()
        if (q.length < 2) return "✗ اكتب اسم العمل"
        val r = put(
            mapOf(
                "nameOn" to true,
                "nameReq" to q,
                "nameState" to "search",
                "nameCards" to "",
                "nameTmdb" to 0,
                "nameAt" to System.currentTimeMillis()
            )
        )
        if (!r.startsWith("✓")) return r
        // الحارس بيدوّر في TMDb فورًا (ولو الطلب ما وصلش، المراقب على السيرفر بيلقطه خلال 5 دقايق)
        VidLink.dispatch("akwam.yml", mapOf("mode" to "card"))
        return "✓ بدوّر في TMDb: $q"
    }

    /** الأدمن أكّد العمل بالكارت: السيرفر ينزّل وينشر ببيانات TMDb الكاملة */
    suspend fun confirm(tmdb: Long, kind: String): String {
        val r = put(mapOf("nameTmdb" to tmdb, "nameKind" to kind, "nameState" to "queued", "nameOn" to true))
        if (!r.startsWith("✓")) return r
        VidLink.dispatch("akwam.yml", mapOf("mode" to "name"))
        return "✓ اتأكد — السيرفر بدأ"
    }

    /** كروت التأكيد: بوستر واسم وسنة بس (باقي البيانات بتتحفظ للمستخدم على السيرفر) */
    class Card(val tmdb: Long, val kind: String, val name: String, val year: String, val poster: String)
    fun cards(): List<Card> {
        val raw = cfg.value["nameCards"] as? String ?: return emptyList()
        if (raw.isBlank()) return emptyList()
        return try {
            val a = org.json.JSONArray(raw)
            (0 until a.length()).map {
                val o = a.getJSONObject(it)
                Card(o.optLong("tmdb"), o.optString("kind", "movie"), o.optString("name"), o.optString("year"), o.optString("poster"))
            }
        } catch (e: Exception) { emptyList() }
    }

    fun lastLine(): String {
        val m = cfg.value
        val st = (m["nameState"] as? String).orEmpty()
        val note = (m["lastNote"] as? String).orEmpty()
        val added = (m["lastAdded"] as? Number)?.toInt() ?: 0
        val seen = (m["lastSeen"] as? Number)?.toInt() ?: 0
        val when_ = (m["lastAt"] as? Number)?.toLong() ?: 0L
        val t = if (when_ > 0) {
            val d = java.util.Date(when_)
            java.text.SimpleDateFormat("d/M HH:mm", java.util.Locale.US).format(d)
        } else ""
        val parts = mutableListOf<String>()
        if (t.isNotBlank()) parts += "آخر تشغيل $t"
        if (seen > 0 || added > 0) parts += "شاف $seen · ضاف $added"
        if (st == "queued") parts += "طلب بالاسم في الانتظار"
        if (st == "running") parts += "بيجيب الطلب دلوقتي"
        if (st == "done") parts += "الطلب خلص"
        if (st == "failed") parts += "الطلب فشل"
        if (note.isNotBlank()) parts += note
        return if (parts.isEmpty()) "لسه ماشتغلش" else parts.joinToString(" · ")
    }
}

/** حارس الأقسام الأربعة — كارت صغير مختصر */
@Composable
fun AkwamGuardCard() {
    val scope = rememberCoroutineScope()
    val m by AkwamGuard.cfg.collectAsState()
    var msg by remember { mutableStateOf("") }
    var url by remember(m["url1"]) { mutableStateOf(AkwamGuard.url("1")) }
    var sample by remember(m["sample1"]) { mutableStateOf(AkwamGuard.sample("1")) }
    val on = AkwamGuard.on()

    Box2 {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("حارس أكوام", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Text(if (on) "شغال — بياخد الجديد لوحده" else "واقف", fontSize = 11.sp, color = if (on) C.Green else C.Muted)
            }
            Switch(checked = on, onCheckedChange = { v -> scope.launch { msg = AkwamGuard.setOn(v) } })
        }
        Text(AkwamGuard.lastLine(), fontSize = 11.sp, color = C.Muted)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((k, l) in listOf("am" to "أفلام عربي", "fm" to "أفلام أجنبي", "as" to "مسلسلات عربي", "fs" to "مسلسلات أجنبي")) {
                FilterChip(
                    selected = AkwamGuard.sec(k),
                    onClick = { scope.launch { msg = AkwamGuard.setSec(k, !AkwamGuard.sec(k)) } },
                    label = { Text(l, fontSize = 10.sp, maxLines = 1) }
                )
            }
        }
        Field("رابط المصدر", url, { url = it }, ltr = true)
        Field("لينك نموذج من المصدر (لو غيّرته)", sample, { sample = it }, ltr = true)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GhostButton("حفظ المصدر", { scope.launch { msg = AkwamGuard.setSrc("1", url, sample) } }, h = 36.dp)
            Text("بيشتغل والتليفون مقفول", fontSize = 11.sp, color = C.Muted)
        }
        if (msg.isNotBlank()) Text(msg, fontSize = 11.sp, color = if (msg.startsWith("✓")) C.Green else C.Red)
    }
}

/** حارس بالاسم — كارت صغير مختصر */
@Composable
fun AkwamNameCard() {
    val scope = rememberCoroutineScope()
    val m by AkwamGuard.cfg.collectAsState()
    var name by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    var url2 by remember(m["url2"]) { mutableStateOf(AkwamGuard.url("2")) }
    var sample2 by remember(m["sample2"]) { mutableStateOf(AkwamGuard.sample("2")) }
    val on = AkwamGuard.nameOn()

    Box2 {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("حارس بالاسم", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Text(if (on) "شغال" else "واقف", fontSize = 11.sp, color = if (on) C.Green else C.Muted)
            }
            Switch(checked = on, onCheckedChange = { v -> scope.launch { msg = AkwamGuard.setNameOn(v) } })
        }
        Field("اسم العمل", name, { name = it })
        Field("رابط المصدر", url2, { url2 = it }, ltr = true)
        Field("لينك نموذج من المصدر (لو غيّرته)", sample2, { sample2 = it }, ltr = true)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GhostButton("حفظ المصدر", { scope.launch { msg = AkwamGuard.setSrc("2", url2, sample2) } }, h = 36.dp)
        }
        BrandButton("شغّل", {
            scope.launch { msg = AkwamGuard.ask(name) }
        }, h = 38.dp, enabled = name.isNotBlank())
        val req = (m["nameReq"] as? String).orEmpty()
        val st = (m["nameState"] as? String).orEmpty()
        if (req.isNotBlank()) Text("آخر طلب: $req", fontSize = 11.sp, color = C.Muted)
        if (st == "search") Text("بدوّر في TMDb…", fontSize = 12.sp, color = C.Muted)
        if (st == "pick") {
            Text("اختار العمل الصح:", fontSize = 12.sp, fontWeight = FontWeight.Bold)
            for (cd in AkwamGuard.cards()) {
                Row(
                    Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    coil.compose.AsyncImage(
                        model = cd.poster.ifBlank { null }, contentDescription = null,
                        contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                        modifier = Modifier.size(48.dp, 72.dp)
                    )
                    Column(Modifier.weight(1f)) {
                        Text(cd.name, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, maxLines = 2)
                        if (cd.year.isNotBlank()) Text(cd.year, fontSize = 11.sp, color = C.Muted)
                    }
                    BrandButton("ده هو", { scope.launch { msg = AkwamGuard.confirm(cd.tmdb, cd.kind) } }, h = 34.dp)
                }
            }
        }
        if (st == "nocard") {
            Text("مالقيتش على TMDb. أكمل بالاسم بس؟", fontSize = 12.sp, color = C.Muted)
            GhostButton("كمّل بالاسم", { scope.launch { msg = AkwamGuard.confirm(0, "movie") } }, h = 34.dp)
        }
        if (msg.isNotBlank()) Text(msg, fontSize = 11.sp, color = if (msg.startsWith("✓")) C.Green else C.Red)
    }
}

/** حارس القديم — نفس نظام الأولاني بس بيلف على الموجود بالفعل. الاتنين بيتشاركوا نفس الكتالوج،
 * فاللي الأولاني أخده القديم بيعتبره مخلص والعكس — مفيش تنزيل ولا نشر مرتين. */
@Composable
fun AkwamOldCard() {
    val scope = rememberCoroutineScope()
    val m by AkwamGuard.cfg.collectAsState()
    var msg by remember { mutableStateOf("") }
    var url3 by remember(m["url3"]) { mutableStateOf(AkwamGuard.url("3")) }
    var sample3 by remember(m["sample3"]) { mutableStateOf(AkwamGuard.sample("3")) }
    val on = AkwamGuard.oldOn()
    val done = (m["oldDone"] as? Number)?.toInt() ?: 0
    val total = (m["oldTotal"] as? Number)?.toInt() ?: 0

    Box2 {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("حارس القديم", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Text(if (on) "شغال — بيلف على الموجود" else "واقف", fontSize = 11.sp, color = if (on) C.Green else C.Muted)
            }
            Switch(checked = on, onCheckedChange = { v -> scope.launch { msg = AkwamGuard.setOldOn(v) } })
        }
        Text(
            if (total > 0) "خلص $done من $total" + (if (total > done) " — فاضل ${total - done}" else " — كله اتغطى")
            else "لسه مابدأش",
            fontSize = 11.sp, color = C.Muted
        )
        Field("رابط المصدر", url3, { url3 = it }, ltr = true)
        Field("لينك نموذج من المصدر (لو غيّرته)", sample3, { sample3 = it }, ltr = true)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GhostButton("حفظ المصدر", { scope.launch { msg = AkwamGuard.setSrc("3", url3, sample3) } }, h = 36.dp)
        }
        Text("بياخد من نفس كتالوج الحارس الأول، فاللي اتنزّل هناك مش هيتنزّل تاني هنا.", fontSize = 11.sp, color = C.Muted)
        if (msg.isNotBlank()) Text(msg, fontSize = 11.sp, color = if (msg.startsWith("✓")) C.Green else C.Red)
    }
}
