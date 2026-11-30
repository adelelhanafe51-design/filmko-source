package com.filmko.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

/**
 * الحارس السحابي (من ناحية التطبيق): السيرفر (GitHub Actions) هو اللي بيفحص ويبدّل ويكتب النتيجة في Firestore،
 * والتطبيق بس بيقرا مستند واحد صغير (sysguard/status) بمستمع واحد: مفيش استهلاك نت ولا معالج في الجهاز.
 * أول ما الأدمن يدخل: يثبّت ملفات الحارس في مستودع النسخ (مرة واحدة)، ويشغّله فورًا لو آخر فحص قديم.
 * مبيعرضش ولا بيخزّن أي توكن: أسماء وعمليات بس.
 */
object SysCloud {
    const val CLOUD_VER = 1

    data class CPt(val key: String, val title: String, val usedFor: String, val current: String, val alt: String, val level: Int, val note: String)
    data class CLog(val at: Long, val area: String, val text: String)

    val at = MutableStateFlow(0L)
    val pts = MutableStateFlow<List<CPt>>(emptyList())
    val logs = MutableStateFlow<List<CLog>>(emptyList())
    val msg = MutableStateFlow("")

    private var reg: ListenerRegistration? = null
    private val booted = AtomicBoolean(false)
    @Volatile private var cloudVer = 0

    private fun backupSrc(): Sources.Src? = Sources.items(Sources.BACKUP).firstOrNull { it.enabled && it.key.isNotBlank() }

    fun start() {
        if (reg != null) return
        reg = try {
            Repo.db.collection("sysguard").document("status").addSnapshotListener { s, _ ->
                if (s == null || !s.exists()) return@addSnapshotListener
                try { applyStatus(s.data ?: emptyMap()) } catch (_: Throwable) {}
            }
        } catch (_: Throwable) { null }
    }

    private fun applyStatus(d: Map<String, Any?>) {
        at.value = (d["at"] as? Number)?.toLong() ?: 0L
        cloudVer = (d["v"] as? Number)?.toInt() ?: 0
        val l = (d["points"] as? List<*>).orEmpty().mapNotNull { m ->
            val x = m as? Map<*, *> ?: return@mapNotNull null
            CPt(
                x["key"]?.toString().orEmpty(), x["title"]?.toString().orEmpty(), x["usedFor"]?.toString().orEmpty(),
                x["current"]?.toString().orEmpty(), x["alt"]?.toString().orEmpty(),
                (x["level"] as? Number)?.toInt() ?: 0, x["note"]?.toString().orEmpty()
            )
        }
        pts.value = l
        // رسائل السحابة بتدخل شريط الحارس (لو الفحص حديث: أقل من 3 ساعات)، ومن غير تكرار نفس النص
        val fresh = System.currentTimeMillis() - at.value < 3 * 3600_000L
        val mine = l.filter { fresh && it.level >= 1 }.map { SysGuard.Notice(at.value, "c_" + it.key, it.level, it.note) }
        SysGuard.notices.update { cur ->
            val others = cur.filterNot { it.key.startsWith("c_") }
            val seen = others.map { it.text }.toSet()
            others + mine.filter { it.text !in seen }
        }
    }

    /** سجل الحارس السحابي (آخر 40، إضافة بس من السيرفر) */
    suspend fun loadLogs() {
        try {
            val q = withTimeoutOrNull(15_000L) {
                Repo.db.collection("sysguard_log").orderBy("at", Query.Direction.DESCENDING).limit(40).get().await()
            } ?: return
            logs.value = q.documents.map { CLog(it.getLong("at") ?: 0L, it.getString("area").orEmpty(), it.getString("text").orEmpty()) }
        } catch (_: Throwable) {}
    }

    /** بيتنادى أول ما الأدمن يدخل: تثبيت تلقائي + تشغيل فوري لو آخر فحص قديم. كله في خيط الشبكة، وطلبات قليلة جدًا. */
    suspend fun boot() {
        if (!booted.compareAndSet(false, true)) return
        try {
            start()
            try { if (Sources.items(Sources.BACKUP).isEmpty()) Sources.loadAll() } catch (_: Throwable) {}
            delay(3000)
            val d = backupSrc()
            if (d == null) { msg.value = "⚠ الحارس السحابي محتاج مكان نسخ احتياطي (توكن GitHub): ضيفه من النظام ← النسخ الاحتياطي"; return }
            val p = Repo.prefs
            var installed = false
            if (cloudVer < CLOUD_VER && p.getInt("syscloud_ver", 0) < CLOUD_VER) {
                val r = CloudBackup.installSysWatch(d)
                if (!r.startsWith("✓")) { msg.value = r; ChangeLog.add("الحارس السحابي", "فشل التثبيت", r.take(120)); return }
                p.edit().putInt("syscloud_ver", CLOUD_VER).apply()
                ChangeLog.add("الحارس السحابي", "تثبيت", "اتثبّت الحارس السحابي في مستودع النسخ")
                installed = true
            }
            if (!CloudBackup.hasSecret(d, "FIREBASE_SERVICE_ACCOUNT")) {
                msg.value = "⚠ الحارس السحابي اتثبّت بس محتاج حساب خدمة Firebase مرة واحدة: افتح النظام ← النسخ الاحتياطي واضبطه (نفس اللي بيشغّل النسخ السحابي)"
                return
            }
            val now = System.currentTimeMillis()
            val stale = at.value == 0L || now - at.value > 10 * 60_000L
            if ((stale || installed) && now - p.getLong("syscloud_disp", 0L) > 5 * 60_000L) {
                p.edit().putLong("syscloud_disp", now).apply()
                if (installed) delay(5000)
                var ok = CloudBackup.dispatchSysWatch(d)
                if (!ok) { delay(8000); ok = CloudBackup.dispatchSysWatch(d) }
                msg.value = if (ok) "✓ شغّلت فحص سحابي دلوقتي، النتيجة هتظهر هنا لوحدها خلال دقيقة" else "⚠ تعذر تشغيل الفحص السحابي دلوقتي، هيشتغل بالجدولة"
            }
        } catch (e: CancellationException) {
            booted.set(false)
            throw e
        } catch (_: Throwable) {
        }
    }

    /** زر «فحص سحابي الآن» */
    suspend fun checkNow() {
        val d = backupSrc()
        if (d == null) { msg.value = "✗ ضيف مكان نسخ احتياطي (توكن GitHub) الأول"; return }
        if (!CloudBackup.hasSecret(d, "FIREBASE_SERVICE_ACCOUNT")) { msg.value = "✗ حساب خدمة Firebase مش مضبوط: النظام ← النسخ الاحتياطي"; return }
        var ok = CloudBackup.dispatchSysWatch(d)
        if (!ok) {
            val r = CloudBackup.installSysWatch(d)
            if (r.startsWith("✓")) { delay(5000); ok = CloudBackup.dispatchSysWatch(d) }
        }
        msg.value = if (ok) "✓ اتشغّل الفحص السحابي، النتيجة هتظهر هنا لوحدها خلال دقيقة تقريبًا" else "✗ تعذر تشغيل الفحص السحابي (التوكن محتاج صلاحية repo و workflow)"
    }
}

private val CWARN = Color(0xFFFFC857)

/** كارت الحارس السحابي: آخر فحص من السيرفر + مشاكل النقاط + السجل */
@Composable
fun CloudCard() {
    val scope = rememberCoroutineScope()
    val at by SysCloud.at.collectAsState()
    val pts by SysCloud.pts.collectAsState()
    val logs by SysCloud.logs.collectAsState()
    val msg by SysCloud.msg.collectAsState()
    var showLog by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val stale = at == 0L || System.currentTimeMillis() - at > 75 * 60_000L
    val bad = pts.filter { it.level >= 1 }.sortedByDescending { it.level }
    Column(
        Modifier.fillMaxWidth().background(C.Card, RoundedCornerShape(14.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text("الحارس السحابي (على GitHub، شغال والتطبيق مقفول)", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = C.Soft)
        Text(
            if (at == 0L) "لسه ما اشتغلش… بيتثبّت ويشتغل لوحده أول ما تدخل الإدارة"
            else "آخر فحص سحابي: " + fmtDate(at) + (if (stale) " (متأخر)" else ""),
            color = if (stale) CWARN else C.Muted, fontSize = 11.sp
        )
        for (p in bad) Text((if (p.level == 2) "✗ " else "⚠ ") + p.title + ": " + p.note, color = if (p.level == 2) C.Red else CWARN, fontSize = 12.sp)
        if (pts.isNotEmpty() && bad.isEmpty()) Text("✓ كل النقاط سليمة من السحابة", color = C.Green, fontSize = 12.sp)
        BrandButton(if (busy) "جاري التشغيل…" else "فحص سحابي الآن", {
            scope.launch { busy = true; try { SysCloud.checkNow() } finally { busy = false } }
        }, Modifier.fillMaxWidth(), enabled = !busy)
        GhostButton((if (showLog) "▲ " else "▼ ") + "سجل الحارس السحابي", {
            showLog = !showLog
            if (showLog) scope.launch { SysCloud.loadLogs() }
        }, Modifier.fillMaxWidth())
        if (showLog) {
            if (logs.isEmpty()) Text("مفيش سجل لسه (بيتسجل بس لما يحصل تغيير أو إصلاح)", color = C.Muted, fontSize = 11.sp)
            for (l in logs) Text(fmtDate(l.at) + "  " + l.area + ": " + l.text, color = C.Soft, fontSize = 11.sp)
        }
        if (msg.isNotBlank()) Text(msg, fontSize = 12.sp, color = if (msg.startsWith("✓")) C.Green else if (msg.startsWith("✗")) C.Red else C.Soft)
    }
}
