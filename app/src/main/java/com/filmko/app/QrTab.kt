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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

// =====================================================================
//  قسم QR (قسم فرعي داخل المحتوى)
//  كل ما يخص الـ QR في مكان واحد:
//   1) التحكم: إيقاف الروابط، QR فوق الفيديو
//   2) الشكل: الحجم والجملة تحت الكود
//   3) الصفحة والتحميل: رابط الصفحة وAPK وعنوان الصفحة
//   4) الدومينات بالكامل: إضافة، ربط، تحقق، اعتماد، حذف، سجلات DNS، سجل الدومينات
//   5) كل منشور على حدة: تشغيل/إيقاف QR وفتح الكود
//  المفاتيح كلها في config/app زي الأول، فمفيش بيانات قديمة بتضيع.
// =====================================================================
private suspend fun qrPut(vararg p: Pair<String, Any>) {
    Repo.db.collection("config").document("app").set(mapOf(*p), SetOptions.merge()).await()
}

@Composable
private fun QrSw(label: String, sub: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, fontWeight = FontWeight.SemiBold)
            if (sub.isNotBlank()) Text(sub, color = C.Muted, fontSize = 12.sp)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
fun QrTab(nav: Nav) {
    val cfg by Repo.appCfg.collectAsState()
    val all by Repo.titles.collectAsState()
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    var q by remember { mutableStateOf("") }
    var qrFor by remember { mutableStateOf<Title?>(null) }
    var tok by remember { mutableStateOf("") }
    fun cs(k: String) = (cfg[k] as? String).orEmpty()
    var site by remember(cs("siteUrl")) { mutableStateOf(cs("siteUrl")) }
    var apk by remember(cs("apkUrl")) { mutableStateOf(cs("apkUrl")) }
    var lTitle by remember(cs("landingTitle")) { mutableStateOf(cs("landingTitle")) }
    var lSub by remember(cs("landingSub")) { mutableStateOf(cs("landingSub")) }
    var qSize by remember(cs("qrSize")) { mutableStateOf(cs("qrSize")) }
    var qCap by remember(cs("qrCaption")) { mutableStateOf(cs("qrCaption")) }
    val list = remember(all, q) { all.filter { q.isBlank() || it.name.contains(q, true) } }
    val savedTok = Integ.get(Integ.VIDLINK).key

    fun save(vararg p: Pair<String, Any>) = scope.launch {
        try { qrPut(*p) } catch (e: Exception) { ctx.toast("تعذر الحفظ") }
    }
    fun patchTitle(id: String, vararg p: Pair<String, Any>) = scope.launch {
        try { Repo.db.collection("titles").document(id).update(mapOf(*p)).await() }
        catch (e: Exception) { ctx.toast("تعذر الحفظ") }
    }

    LazyColumn(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("التحكم في الـ QR (فوري عند الجميع)", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                QrSw("إيقاف روابط QR وصفحة التحميل", "الصفحة تعرض \"غير متاح\"", Ctl.qrOff) { save("qrOff" to it) }
                QrSw("QR فوق الفيديو", "علامة صغيرة تظهر في المشغل وتظهر في اللقطات", Ctl.watermark) { save("watermark" to it) }
                Field("حجم الـ QR في المشغل (رقم من 36 إلى 140، الافتراضي 56)", qSize, { qSize = it.trim() })
                Field("جملة تحت الـ QR (الافتراضي: امسح وشاهد مجانًا)", qCap, { qCap = it })
                Button(onClick = {
                    save("qrCaption" to qCap.trim(), "qrSize" to qSize.trim())
                    ctx.toast("تم الحفظ")
                }) { Text("حفظ الشكل") }
                HorizontalDivider(color = C.Border)

                Text("الصفحة والتحميل", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Text("الرابط بيتملّى تلقائيًا من سكربت البناء. غيّره هنا فقط لو نقلت الصفحة.", color = C.Muted, fontSize = 12.sp)
                Field("رابط الصفحة (مثال: https://user.github.io/filmko-site)", site, { site = it.trim() })
                Field("رابط ملف APK (اختياري)", apk, { apk = it.trim() })
                Field("عنوان الصفحة", lTitle, { lTitle = it })
                Field("وصف الصفحة", lSub, { lSub = it })
                Button(onClick = {
                    save("siteUrl" to site.trim().trimEnd('/'), "apkUrl" to apk.trim(), "landingTitle" to lTitle.trim(), "landingSub" to lSub.trim())
                    ctx.toast("تم الحفظ")
                }) { Text("حفظ الصفحة") }
                HorizontalDivider(color = C.Border)

                HorizontalDivider(color = C.Border)

                Text("أرقام QR المختصرة", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Text("كل عنوان بياخد رقم مرة واحدة وبيفضل زي ما هو، والكود بيبقى https://الموقع/الرقم. الصفحة بتحوّل للفيلم وتبدأ تحميل التطبيق لوحدها.", color = C.Muted, fontSize = 12.sp)
                var noMsg by remember { mutableStateOf("") }
                var noBusy by remember { mutableStateOf(false) }
                Button(onClick = {
                    if (noBusy) return@Button
                    noBusy = true; noMsg = ""
                    scope.launch {
                        try {
                            val tk = Integ.get(Integ.VIDLINK).key.trim()
                            if (tk.isBlank()) { noMsg = "توكن GitHub مش متسجل — مفيش صفحات هتتكتب"; noBusy = false; return@launch }
                            // كل العناوين مش المحمّل منها بس: القائمة المعروضة محدودة على الأجهزة الضعيفة
                            val snap0 = Repo.db.collection("titles").get().await()
                            val missing = snap0.documents.filter { (it.getLong("no") ?: 0L) <= 0L }.map { it.id }
                            val added = QrNo.assign(missing)
                            val fresh = Repo.db.collection("titles").get().await().documents.mapNotNull { d ->
                                val n = d.getLong("no") ?: 0L
                                if (n > 0) n to d.id else null
                            }
                            val (okN, badN) = QrNo.publish(tk, fresh)
                            noMsg = "أرقام جديدة: $added — صفحات اتكتبت: $okN" + (if (badN > 0) " — فشل: $badN" else "")
                        } catch (e: Throwable) { noMsg = "وقف: " + friendlyErr(e) }
                        noBusy = false
                    }
                }, enabled = !noBusy) { Text(if (noBusy) "بيجهّز…" else "ترقيم العناوين ونشر صفحاتها") }
                if (noMsg.isNotBlank()) Text(noMsg, color = C.Muted, fontSize = 12.sp)

                Text("الدومينات اتنقلت لتبويب النظام", color = C.Muted, fontSize = 12.sp)
                HorizontalDivider(color = C.Border)

                Text("كل منشور على حدة", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Field("بحث", q, { q = it })
            }
        }
        items(list, key = { it.id }) { t ->
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(C.Card).padding(10.dp)) {
                Text(t.name, fontWeight = FontWeight.SemiBold, maxLines = 1)
                QrSw("QR / الصفحة", "إيقافه يخلي رابطه \"غير متاح\" ويخفي الـ QR من مشغله", !t.qrOff) { patchTitle(t.id, "qrOff" to !it) }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { qrFor = t }) { Text("فتح الـ QR") }
                    TextButton(onClick = { nav.push(Screen.Editor(t.id)) }) { Text("تعديل") }
                }
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
    qrFor?.let { QrDialog(it) { qrFor = null } }
}
