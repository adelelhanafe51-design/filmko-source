package com.filmko.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.firebase.firestore.FieldPath
import com.google.firebase.firestore.Query

private const val WHAT = "التطبيق بيسجّل استخدامك بشكل واضح: رقم تعريف عشوائي للتثبيت (مش اسمك ولا رقمك)، إصدار التطبيق، موديل الجهاز وإصدار أندرويد، مرات الفتح والشاشات، المشاهدة والتحميل، البحث، الأخطاء، أحداث الإعلانات، وآخر ظهور. مفيش جمع مخفي، ومفيش جهات اتصال ولا رسائل ولا بيانات هوية. لو الجهاز مظهرش فترة بيتعرض للإدارة «غير نشط من تاريخ كذا» (التطبيق مش بيقدر يعرف الحذف مباشرة). تقدر ترفض أو تغيّر قرارك من الإعدادات."

private const val WHAT_HIST = "موافقتك دي بتفعّل كمان سجل مشاهدة مربوط بجهازك، وتقدر تقفله بعدين من الإعدادات."

// تظهر مرة واحدة فقط (أول تشغيل). زر واحد: بيوافق على الإحصاءات العامة وسجل المشاهدة مع بعض.
@Composable
fun ConsentDialog() {
    AlertDialog(
        onDismissRequest = {},
        title = { Text("سياسة الخصوصية والاستخدام", fontSize = 15.sp) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(WHAT, fontSize = 11.sp)
                Text(WHAT_HIST, fontSize = 11.sp)
            }
        },
        confirmButton = { TextButton(onClick = { Stats.set(true); Stats.setHistory(true) }) { Text("موافق") } },
        dismissButton = { TextButton(onClick = { Stats.set(false); Stats.setHistory(false) }) { Text("لا، شكرًا") } }
    )
}

// تغيير القرار لاحقًا
@Composable
fun PrivacyDialog(onDismiss: () -> Unit) {
    val c by Stats.consent.collectAsState()
    val h by Stats.hist.collectAsState()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("الخصوصية وإحصاءات الاستخدام") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(WHAT, fontSize = 13.sp)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("السماح بالإحصاءات", Modifier.weight(1f))
                    Switch(checked = c == 1, onCheckedChange = { Stats.set(it) })
                }
                Text(WHAT_HIST, fontSize = 13.sp)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("سجل المشاهدة", Modifier.weight(1f))
                    Switch(checked = h, onCheckedChange = { Stats.setHistory(it) })
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("تم") } }
    )
}

// سجل جهاز واحد (للإدارة)
@Composable
fun UserHistoryDialog(uid: String, onDismiss: () -> Unit) {
    var rows by remember { mutableStateOf<List<Map<String, Any?>>?>(null) }
    var err by remember { mutableStateOf("") }
    var u by remember { mutableStateOf<Map<String, Any?>>(emptyMap()) }
    DisposableEffect(uid) {
        val ur = Repo.db.collection("users").document(uid).addSnapshotListener { s, _ -> u = s?.data ?: emptyMap() }
        onDispose { ur.remove() }
    }
    DisposableEffect(uid) {
        val r = Repo.db.collection("users").document(uid).collection("activity")
            .orderBy("lastAt", Query.Direction.DESCENDING).limit(50)
            .addSnapshotListener { s, e ->
                if (s != null) rows = s.documents.map { it.data ?: emptyMap<String, Any?>() }
                else if (e != null) err = "تعذر قراءة السجل (تأكد من نشر قواعد Firestore الجديدة)"
            }
        onDispose { r.remove() }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("سجل الجهاز ${uid.take(8)}") },
        text = {
            val l = rows
            @Suppress("UNCHECKED_CAST") val c = (u["c"] as? Map<String, Any?>).orEmpty()
            fun n(k: String) = (c[k] as? Number)?.toLong() ?: 0L
            val seen = (u["lastSeen"] as? Number)?.toLong() ?: 0L
            val inst = (u["installedAt"] as? Number)?.toLong() ?: 0L
            val days = if (seen > 0) (System.currentTimeMillis() - seen) / 86_400_000L else -1L
            @Suppress("UNCHECKED_CAST") val recent = (u["recent"] as? List<Map<String, Any?>>).orEmpty().asReversed()
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
              item {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("📱 ${(u["model"] as? String).orEmpty()} • أندرويد SDK ${u.num("sdk")} • إصدار ${(u["ver"] as? String).orEmpty()}", fontSize = 12.sp)
                    Text("التثبيت: " + (if (inst > 0) fmtDate(inst) else "—") + " • آخر ظهور: " + (if (seen > 0) fmtDate(seen) else "—"), fontSize = 12.sp, color = C.Muted)
                    Text(
                        when { days < 0 -> "الحالة: غير معروفة"; days < 2 -> "الحالة: 🟢 مثبّت ونشط"; days < 14 -> "الحالة: 🟡 غائب $days يوم"; else -> "الحالة: 🔴 غالبًا حُذف (غائب $days يوم)" },
                        fontWeight = FontWeight.SemiBold, fontSize = 13.sp
                    )
                    Text("جلسات ${n("sessions")} • مرات الفتح ${n("opens")} • وقت داخل التطبيق ${n("secs") / 60} دقيقة", fontSize = 12.sp)
                    Text("👁 مشاهدة ${n("views")}  ▶ تشغيل ${n("plays")}  ⬇ تحميل ${n("downloads")}  🚩 بلاغات ${n("reports")}", fontSize = 12.sp)
                    Text("إعلانات: تبويب ${n("adTap")} (ضغط ${n("adTapClick")}) • مشغّل ${n("adPlayer")} • شريط ${n("adBanner")}", fontSize = 12.sp)
                    val scr = (u["screen"] as? String).orEmpty()
                    val tt = (u["title"] as? String).orEmpty()
                    if (scr.isNotBlank() || tt.isNotBlank()) Text(
                        "آخر مكان: $scr" + (if (tt.isNotBlank()) " • $tt ${(u["ep"] as? String).orEmpty()} (وقف عند ${u.num("pos") / 60000}:${"%02d".format(u.num("pos") / 1000 % 60)})" else ""),
                        fontSize = 12.sp, color = C.Soft
                    )
                    if (recent.isNotEmpty()) {
                        Text("آخر الأحداث", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        recent.take(12).forEach { e ->
                            val k = when (e["k"]) { "open" -> "فتح التطبيق"; "view" -> "👁 شاهد صفحة"; "play" -> "▶ شغّل"; "download" -> "⬇ حمّل"; "ad" -> "📢 إعلان"; "report" -> "🚩 بلّغ"; else -> "${e["k"]}" }
                            Text("• $k ${e["n"] ?: ""} — " + fmtDate((e["t"] as? Number)?.toLong() ?: 0L), fontSize = 11.sp, color = C.Muted)
                        }
                    }
                    Text("المشاهدة والتحميل لكل عمل:", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
              }
              if (err.isNotEmpty()) item { Text(err, color = C.Red) }
              else if (l == null) item { Text("جاري التحميل...") }
              else if (l.isEmpty()) item { Text("مفيش سجل مشاهدة تفصيلي", color = C.Muted) }
              else items(l.size) { i ->
                val m = l[i]
                Column {
                    Text(((m["name"] as? String).orEmpty()) + (m["lastEp"] as? String).orEmpty().let { if (it.isBlank()) "" else " • $it" }, fontWeight = FontWeight.SemiBold)
                    Text("👁 ${m.num("views")}  ▶ ${m.num("plays")}  ⬇ ${m.num("downloads")} • " + fmtDate(m.num("lastAt")), fontSize = 12.sp, color = C.Muted)
                }
              }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("إغلاق") } }
    )
}

private fun Map<String, Any?>.num(k: String): Long = (this[k] as? Number)?.toLong() ?: 0L

// ======================= تبويب الإحصاءات في لوحة الإدارة =======================
@Composable
fun StatsTab() {
    var docs by remember { mutableStateOf<List<Pair<String, Map<String, Any?>>>>(emptyList()) }
    var err by remember { mutableStateOf("") }
    val titles by Repo.titles.collectAsState()

    DisposableEffect(Unit) {
        val r = Repo.db.collection("stats")
            .orderBy(FieldPath.documentId(), Query.Direction.DESCENDING).limit(7)
            .addSnapshotListener { s, e ->
                if (s != null) {
                    docs = s.documents.map { it.id to (it.data ?: emptyMap<String, Any?>()) }
                    err = ""
                } else if (e != null) err = "تعذر قراءة الإحصاءات (تأكد من نشر قواعد Firestore الجديدة)"
            }
        onDispose { r.remove() }
    }

    // تجميع آخر 7 أيام لكل عمل
    val agg = remember(docs) {
        val out = HashMap<String, LongArray>() // [views, plays, downloads]
        for ((_, m) in docs) {
            val t = m["t"] as? Map<*, *> ?: continue
            for ((k, v) in t) {
                val id = k as? String ?: continue
                val x = v as? Map<*, *> ?: continue
                val a = out.getOrPut(id) { LongArray(3) }
                a[0] += (x["v"] as? Number)?.toLong() ?: 0L
                a[1] += (x["p"] as? Number)?.toLong() ?: 0L
                a[2] += (x["d"] as? Number)?.toLong() ?: 0L
            }
        }
        out.entries.sortedByDescending { it.value[1] * 3 + it.value[0] }.take(10)
    }
    fun nameOf(id: String) = titles.firstOrNull { it.id == id }?.name ?: id.take(8)

    val sumOpens = docs.sumOf { it.second.num("opens") }
    val sumActive = docs.sumOf { it.second.num("active") }
    val sumViews = docs.sumOf { it.second.num("views") }
    val sumPlays = docs.sumOf { it.second.num("plays") }
    val sumDl = docs.sumOf { it.second.num("downloads") }

    LazyColumn(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Text("إحصاءات مجمّعة بدون هوية، من المستخدمين اللي وافقوا بس. الأرقام أقل من العدد الحقيقي.", color = C.Muted, fontSize = 12.sp)
            if (err.isNotEmpty()) Text(err, color = C.Red)
        }
        item {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(C.Card).padding(12.dp)) {
                Text("آخر 7 أيام", fontWeight = FontWeight.SemiBold)
                Text("مرات الفتح: $sumOpens • أجهزة نشطة (مجموع الأيام): $sumActive", fontSize = 13.sp)
                Text("فتح صفحة عمل: $sumViews • تشغيل: $sumPlays • تحميل: $sumDl", fontSize = 13.sp)
            }
        }
        item { Text("الأكثر نشاطًا", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp)) }
        if (agg.isEmpty()) item { Text("لسه مفيش بيانات", color = C.Muted) }
        items(agg.size) { i ->
            val e = agg[i]
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(C.Card).padding(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(nameOf(e.key), Modifier.weight(1f), maxLines = 1)
                Text("👁 ${e.value[0]}  ▶ ${e.value[1]}  ⬇ ${e.value[2]}", fontSize = 12.sp, color = C.Muted)
            }
        }
        item { Text("اليومي", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp)) }
        items(docs.size) { i ->
            val (id, m) = docs[i]
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(C.Card).padding(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("${id.take(4)}/${id.drop(4).take(2)}/${id.drop(6)}", Modifier.weight(1f))
                Text(
                    "فتح ${m.num("opens")} • نشط ${m.num("active")} • تشغيل ${m.num("plays")} • تحميل ${m.num("downloads")}",
                    fontSize = 12.sp, color = C.Muted
                )
            }
        }
    }
}

// إشعار سفلي غير حاجب: التجميع متوقف لحد ما المستخدم يضغط موافق. الإشعار يفضل ظاهر لحد القرار، والنص الكامل في التفاصيل وصفحة الخصوصية.
@Composable
fun ConsentBanner(modifier: Modifier = Modifier) {
    var details by remember { mutableStateOf(false) }
    // يختفي لوحده بعد ثواني. القرار لسه معلّق (التجميع متوقف) ويتغيّر من صفحة الخصوصية في الرئيسية
    var hidden by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(Unit) { kotlinx.coroutines.delay(8000L); hidden = true }
    if (hidden && !details) return
    if (details) PrivacyDialog { details = false }
    androidx.compose.foundation.layout.Column(
        modifier.fillMaxWidth().androidx_navPad().padding(8.dp)
            .background(androidx.compose.ui.graphics.Color(0xFF1E1E26), RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Text("التطبيق بيسجّل إحصاءات استخدام (رقم تثبيت عشوائي، إصدار وموديل الجهاز، الشاشات والمشاهدة والتحميل والبحث والأخطاء والإعلانات، آخر ظهور). مفيش جهات اتصال ولا رسائل ولا هوية. مفيش جمع قبل موافقتك.", fontSize = 13.sp, color = androidx.compose.ui.graphics.Color(0xFFDDDDDD))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { details = true }) { Text("التفاصيل", fontSize = 14.sp) }
            androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
            TextButton(onClick = { Stats.set(false); Stats.setHistory(false) }) { Text("لا", fontSize = 14.sp) }
            TextButton(onClick = { Stats.set(true); Stats.setHistory(true) }) { Text("موافق", fontSize = 14.sp) }
        }
    }
}

private fun Modifier.androidx_navPad(): Modifier = this.navigationBarsPadding()
