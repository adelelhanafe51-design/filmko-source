package com.filmko.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.telephony.TelephonyManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.Locale

/**
 * زر «ادعمنا» (بديل كل طرق الإعلانات القديمة).
 *  - بيفتح رابط الدعم لما المستخدم يضغط بنفسه بس، ومفيش أي فتح تلقائي.
 *  - المكافأة بتتمنح بمجرد الضغط (مفيش طريقة نعرف بيها إن الإعلان اتشاف لحد آخره): ساعات بدون عرض طلب الدعم.
 *  - سقف: مرة كل 4 ساعات للمستخدم، مش في أول تشغيل، ومش وسط المشاهدة (بيظهر عند ضغط التحميل أو قبل التشغيل بس).
 *  - رابطين بالتبديل حسب الدولة (من لغة الجهاز / شريحة الاتصال، بدون موقع).
 * الأدمن بيضيف الرابط ويفعّله بس: كل الباقي تلقائي بقيم افتراضية.
 */
object Support {
    val cfg = MutableStateFlow<Map<String, Any?>>(emptyMap())
    class Req(val go: () -> Unit)
    val req = MutableStateFlow<Req?>(null)
    @Volatile private var watching = false

    const val GAP_MS = 4 * 3600_000L        // أقل فاصل بين طلبين
    const val REWARD_MS = 3 * 3600_000L     // مدة «بدون طلب دعم» بعد الضغط

    fun watch() {
        if (watching) return
        watching = true
        Repo.db.collection("config").document("support").addSnapshotListener { s, _ -> cfg.value = s?.data?.let { Seal.open("support", it) } ?: emptyMap() }
    }

    /** دولة الجهاز (حرفين كبار) من شريحة الاتصال ثم لغة الجهاز. مفيش موقع. */
    fun country(ctx: Context): String {
        val tm = try { ctx.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager } catch (_: Exception) { null }
        val sim = try { tm?.simCountryIso ?: tm?.networkCountryIso } catch (_: Exception) { null }.orEmpty()
        return sim.ifBlank { Locale.getDefault().country }.uppercase(Locale.US)
    }

    /** الرابط المناسب: الأول اللي دولته متطابقة، وإلا أول رابط من غير دول. */
    fun link(ctx: Context): String {
        val l = (cfg.value["links"] as? List<*>).orEmpty().mapNotNull { it as? Map<*, *> }
        val c = country(ctx)
        fun urlOf(m: Map<*, *>) = (m["url"] as? String).orEmpty().trim()
        fun cs(m: Map<*, *>) = (m["countries"] as? String).orEmpty().uppercase(Locale.US).split(',', ' ', ';').filter { it.length == 2 }
        val withUrl = l.filter { urlOf(it).startsWith("http") }
        return withUrl.firstOrNull { c in cs(it) }?.let { urlOf(it) }
            ?: withUrl.firstOrNull { cs(it).isEmpty() }?.let { urlOf(it) }
            ?: withUrl.firstOrNull()?.let { urlOf(it) }.orEmpty()
    }

    private fun p() = Repo.prefs
    private fun firstRunOk(): Boolean {
        val now = System.currentTimeMillis()
        if (p().getLong("sup_first", 0L) == 0L) { p().edit().putLong("sup_first", now).apply(); return false }
        return now - p().getLong("sup_first", now) >= 24 * 3600_000L   // مش في أول يوم
    }

    fun due(ctx: Context): Boolean {
        if (cfg.value["enabled"] != true || link(ctx).isBlank() || Ctl.adsOff || Repo.isAdmin.value) return false
        if (!firstRunOk()) return false
        val now = System.currentTimeMillis()
        if (now < p().getLong("sup_until", 0L)) return false
        return now - p().getLong("sup_last", 0L) >= GAP_MS
    }

    /** يشتغل عند ضغط التحميل أو التشغيل. لو مش وقته بيكمل علطول من غير أي نافذة. */
    fun gate(ctx: Context, go: () -> Unit) {
        if (!due(ctx) || req.value != null) { go(); return }
        p().edit().putLong("sup_last", System.currentTimeMillis()).apply()
        DevLog.bump("supportShown")
        req.value = Req(go)
    }

    fun open(ctx: Context) {
        val u = link(ctx)
        if (u.isBlank()) return
        p().edit().putLong("sup_until", System.currentTimeMillis() + REWARD_MS).apply()
        DevLog.bump("supportTap")
        try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) { }
    }
}

@Composable
fun SupportHost() {
    val r by Support.req.collectAsState()
    val cur = r ?: return
    val ctx = androidx.compose.ui.platform.LocalContext.current
    fun done() { if (Support.req.value === cur) { Support.req.value = null; cur.go() } }
    androidx.compose.ui.window.Dialog(onDismissRequest = { done() }) {
        Column(
            Modifier.fillMaxWidth()
                .background(C.Card, androidx.compose.foundation.shape.RoundedCornerShape(18.dp))
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("ادعمنا ❤", fontWeight = FontWeight.Bold, fontSize = 18.sp)
            Text("لو الخدمة عجبتك، افتح رابط الدعم (اختياري). مش هنطلب منك تاني قبل 3 ساعات.", color = C.Muted, fontSize = 13.sp)
            Button(
                onClick = { Support.open(ctx); done() },
                modifier = Modifier.fillMaxWidth().height(46.dp),
                colors = ButtonDefaults.buttonColors()
            ) { Text("ادعمنا") }
            TextButton(onClick = { done() }, modifier = Modifier.fillMaxWidth()) { Text("متابعة", color = C.Muted) }
        }
    }
}
