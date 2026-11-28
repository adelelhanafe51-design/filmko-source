package com.filmko.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.input.KeyboardType
import com.google.firebase.auth.EmailAuthProvider
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

// =====================================================================
//  التحكم عن بُعد: كل المفاتيح تتحفظ في config/app (المدير يكتب، الكل يقرأ)
//  أي تغيير يظهر فورًا عند كل المستخدمين وفي صفحة التحميل
// =====================================================================
object Ctl {
    private fun cfg() = Repo.appCfg.value
    private fun on(k: String) = cfg()[k] == true

    val maintenance: Boolean get() = on("maintenance")
    fun maintenanceMsg(): String =
        (cfg()["maintenanceMsg"] as? String).orEmpty().trim().ifBlank { "التطبيق في صيانة مؤقتة، نعود قريبًا." }
    val playOff: Boolean get() = on("playOff")
    val dlOff: Boolean get() = on("dlOff")
    val adsOff: Boolean get() = on("adsOff")
    val qrOff: Boolean get() = on("qrOff")
    val watermark: Boolean get() = cfg()["watermark"] != false     // مفعّلة افتراضيًا
    fun hiddenSections(): Set<String> = (cfg()["hiddenSections"] as? List<*>)?.map { it.toString() }?.toSet() ?: emptySet()
}

private suspend fun put(vararg p: Pair<String, Any>) {
    Repo.db.collection("config").document("app").set(mapOf(*p), SetOptions.merge()).await()
}

@Composable
private fun SwRow(label: String, sub: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, fontWeight = FontWeight.SemiBold)
            if (sub.isNotBlank()) Text(sub, color = C.Muted, fontSize = 12.sp)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
fun ControlTab(nav: Nav) {
    val cfg by Repo.appCfg.collectAsState()
    val all by Repo.titles.collectAsState()
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    var q by remember { mutableStateOf("") }
    var msg by remember((cfg["maintenanceMsg"] as? String).orEmpty()) { mutableStateOf((cfg["maintenanceMsg"] as? String).orEmpty()) }
    var bgPin by remember { mutableStateOf("") }
    var bgOn by remember { mutableStateOf(BgAuth.pin(ctx) != null) }
    val hidden = remember(cfg) { Ctl.hiddenSections() }
    val list = remember(all, q) { all.filter { q.isBlank() || it.name.contains(q, true) } }

    fun save(vararg p: Pair<String, Any>) = scope.launch {
        try { put(*p) } catch (e: Exception) { ctx.toast("تعذر الحفظ") }
    }
    fun patchTitle(id: String, vararg p: Pair<String, Any>) = scope.launch {
        try { Repo.db.collection("titles").document(id).update(mapOf(*p)).await() }
        catch (e: Exception) { ctx.toast("تعذر الحفظ") }
    }

    LazyColumn(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item {
            Text("إيقاف وتشغيل (فوري عند الجميع)", fontWeight = FontWeight.Bold, fontSize = 17.sp)
            SwRow("إيقاف التطبيق مؤقتًا (صيانة)", "الجميع يشوفوا رسالة صيانة، وأنت تدخل الإدارة عادي", Ctl.maintenance) { save("maintenance" to it) }
            Field("رسالة الصيانة", msg, { msg = it })
            Button(onClick = { save("maintenanceMsg" to msg.trim()) }) { Text("حفظ الرسالة") }
            SwRow("إيقاف التشغيل", "يمنع تشغيل أي فيديو", Ctl.playOff) { save("playOff" to it) }
            SwRow("إيقاف التحميل", "يمنع زر التحميل في كل المنشورات", Ctl.dlOff) { save("dlOff" to it) }
            SwRow("إيقاف كل الإعلانات", "إعلان المشغل", Ctl.adsOff) { save("adsOff" to it) }
            HorizontalDivider(color = C.Border)

            Text("التشغيل في الخلفية (المهام التلقائية)", fontWeight = FontWeight.Bold, fontSize = 17.sp)
            Text(
                "بعد ما تضيف مهمة تقدر تقفل التطبيق والنت. أول ما النت يرجع النظام يكمّل لوحده: يتابع GitHub ويكتب الروابط وينشر. " +
                    "الرقم السري بيتحفظ مشفّر بمفتاح الجهاز.",
                color = C.Muted, fontSize = 12.sp
            )
            Text(if (bgOn) "الحالة: مفعّل ✓" else "الحالة: غير مفعّل", fontSize = 13.sp)
            val bgErr = BgAuth.err(ctx)
            if (bgErr.isNotBlank()) Text(bgErr, color = C.Red, fontSize = 12.sp)
            if (!bgOn) {
                Field("الرقم السري للإدارة (6 أرقام)", bgPin, { bgPin = it.filter(Char::isDigit).take(6) }, keyboard = KeyboardType.NumberPassword, secret = true)
                Button(onClick = {
                    if (bgPin.length != 6) { ctx.toast("6 أرقام مطلوبة"); return@Button }
                    scope.launch {
                        try {
                            Repo.auth.currentUser!!.reauthenticate(EmailAuthProvider.getCredential(Repo.ADMIN_EMAIL, Repo.PREFIX + bgPin)).await()
                            BgAuth.save(ctx, bgPin)
                            BgSchedule.ensure(ctx)
                            bgPin = ""; bgOn = true
                            ctx.toast("تم التفعيل")
                        } catch (e: Exception) { ctx.toast("الرقم غير صحيح") }
                    }
                }) { Text("تفعيل") }
            } else {
                TextButton(onClick = { BgAuth.clear(ctx); BgSchedule.cancel(ctx); bgOn = false }) { Text("إيقاف الخلفية", color = C.Red) }
                Text("لو الهاتف بيقفل التطبيقات (سامسونج/شاومي): استثنِ فيلمكو من توفير البطارية.", color = C.Muted, fontSize = 12.sp)
            }
            HorizontalDivider(color = C.Border)

            Text("إخفاء أقسام من الرئيسية", fontWeight = FontWeight.Bold, fontSize = 17.sp)
            SECTIONS.forEach { (key, label) ->
                SwRow(label, "", key !in hidden) { shown ->
                    val n = if (shown) hidden - key else hidden + key
                    save("hiddenSections" to n.toList())
                }
            }
            HorizontalDivider(color = C.Border)

            Text("الـ QR والدومينات والصفحة والتحميل اتنقلوا لقسم (المحتوى ← QR).", color = C.Muted, fontSize = 12.sp)
            HorizontalDivider(color = C.Border)

            Text("كل منشور على حدة", fontWeight = FontWeight.Bold, fontSize = 17.sp)
            Field("بحث", q, { q = it })
        }
        items(list, key = { it.id }) { t ->
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(C.Card).padding(10.dp)) {
                Text(t.name, fontWeight = FontWeight.SemiBold, maxLines = 1)
                SwRow("منشور", "إيقافه يخفيه من التطبيق ومن الصفحة", t.published) { patchTitle(t.id, "published" to it) }
                SwRow("التحميل", "", !t.dlOff) { patchTitle(t.id, "dlOff" to !it) }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { nav.push(Screen.Editor(t.id)) }) { Text("تعديل التفاصيل") }
                    if (t.isSeries) TextButton(onClick = { nav.push(Screen.EpMgr(t.id)) }) { Text("الحلقات") }
                }
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}
