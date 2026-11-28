@file:OptIn(ExperimentalMaterial3Api::class)

package com.filmko.app

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

// =====================================================================
//  لوحة الإدارة ← الصفحة الرئيسية
//  تحكم كامل في الرئيسية: الشرائح، الأقسام، البحث، الأداء. كل مفتاح تشغيل/إيقاف فوري عند الجميع.
//  المفاتيح كلها في config/app (hm*) فمفيش حاجة قديمة بتتأثر.
// =====================================================================
@Composable
private fun HmSw(label: String, sub: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, fontWeight = FontWeight.SemiBold)
            if (sub.isNotBlank()) Text(sub, color = C.Muted, fontSize = 12.sp)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun HmChoice(label: String, options: List<Pair<String, String>>, selected: String, onPick: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, fontWeight = FontWeight.SemiBold)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { (k, v) -> FilterChip(selected = selected == k, onClick = { onPick(k) }, label = { Text(v) }) }
        }
    }
}

@Composable
fun HomeCtlTab() {
    val cfg by Repo.appCfg.collectAsState()
    val all by Repo.titles.collectAsState()
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val o = remember(cfg) { HomeOpts(cfg) }
    var q by remember { mutableStateOf("") }
    val list = remember(all, q) { all.filter { it.published && (q.isBlank() || it.name.contains(q, true)) }.byRelease().take(60) }
    val preview = remember(all, o, cfg) { o.slides(all.filter { it.published && it.section !in Ctl.hiddenSections() }.byRelease(), Ctl.hiddenSections()) }

    fun save(vararg p: Pair<String, Any>) = scope.launch {
        try { Repo.db.collection("config").document("app").set(mapOf(*p), SetOptions.merge()).await() }
        catch (e: Exception) { ctx.toast("تعذر الحفظ") }
    }
    fun toggleIn(key: String, cur: Collection<String>, id: String, on: Boolean) {
        val n = if (on) (cur.toList() + id).distinct() else cur.filter { it != id }
        save(key to n)
    }

    LazyColumn(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("الصفحة الرئيسية", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Text("كل تغيير هنا يظهر فورًا عند كل المستخدمين. أي حاجة توقفها بترجع تشتغل بنفس الإعدادات لما تشغّلها.", color = C.Muted, fontSize = 12.sp)
                Text("الشرائح الحالية: ${preview.size} (" + preview.joinToString("، ") { it.name }.take(90) + ")", color = C.Soft, fontSize = 12.sp)
                HorizontalDivider(color = C.Border)

                Text("شرائح أحدث الأعمال", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                HmSw("تشغيل الشرائح", "أحدث عمل من الأقسام الأربعة أعلى الرئيسية", o.slider) { save("hmSlider" to it) }
                HmSw("دوران تلقائي", "يقف أول ما المستخدم يسحب بإيده", o.auto) { save("hmAuto" to it) }
                HmChoice("مدة الشريحة (ثواني)", listOf(3, 5, 8, 12).map { it.toString() to "$it" }, o.secs.toString()) { save("hmSecs" to it.toInt()) }
                HmChoice("عدد الأعمال من كل قسم", listOf(1, 2, 3).map { it.toString() to "$it" }, o.perSec.toString()) { save("hmPer" to it.toInt()) }
                HmChoice("أقصى عدد شرائح", listOf(4, 6, 8, 12).map { it.toString() to "$it" }, o.max.toString()) { save("hmMax" to it.toInt()) }
                HmSw("ألوان من البوستر", "الشريحة والزر ياخدوا لون البوستر (أجمل، وبيتقفل تلقائيًا على الأجهزة الضعيفة)", o.tint) { save("hmTint" to it) }
                HmSw("شارات (القسم / الجودة / جديد)", "", o.badges) { save("hmBadges" to it) }
                HmSw("نبذة القصة", "سطرين تحت الاسم (بتختفي في الوضع الخفيف)", o.story) { save("hmStory" to it) }
                Text("الأقسام اللي تدخل الشرائح", fontWeight = FontWeight.SemiBold)
                SECTIONS.forEach { (key, label) ->
                    HmSw(label, "", key !in o.sliderHide) { on -> toggleIn("hmSliderHide", o.sliderHide, key, !on) }
                }
                HorizontalDivider(color = C.Border)

                Text("باقي الرئيسية", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                HmSw("صفوف الأقسام", "الصفوف الأفقية تحت الشرائح", o.rows) { save("hmRows" to it) }
                HmChoice("عدد الأعمال في كل صف", listOf(8, 12, 20, 30).map { it.toString() to "$it" }, o.rowCount.toString()) { save("hmRowCount" to it.toInt()) }
                HmSw("البحث", "", o.search) { save("hmSearch" to it) }
                HmSw("أزرار الأقسام (الرئيسية / أفلام / مسلسلات)", "", o.chips) { save("hmChips" to it) }
                HmSw("رابط الخصوصية", "", o.privacy) { save("hmPrivacy" to it) }
                Text("إخفاء قسم كامل من التطبيق كله: لوحة الإدارة ← الصفحة الرئيسية ← الأقسام أدناه.", color = C.Muted, fontSize = 12.sp)
                val hidden = Ctl.hiddenSections()
                SECTIONS.forEach { (key, label) ->
                    HmSw(label, "", key !in hidden) { shown -> save("hiddenSections" to (if (shown) hidden - key else hidden + key).toList()) }
                }
                HorizontalDivider(color = C.Border)

                Text("الأداء", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                HmChoice(
                    "الوضع", listOf("auto" to "تلقائي (جهاز/نت ضعيف)", "on" to "خفيف دايمًا", "off" to "كامل دايمًا"), o.perf
                ) { save("hmPerf" to it) }
                Text("الوضع الخفيف: صور أصغر، من غير ألوان بوستر ولا نبذة، وسرعة تحميل أعلى على النت الضعيف.", color = C.Muted, fontSize = 12.sp)
                HorizontalDivider(color = C.Border)

                Text("تثبيت واستبعاد أعمال محددة", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Text("المثبّت يظهر أول الشرائح. المستبعد ما يظهرش في الشرائح (لكن يفضل في التطبيق).", color = C.Muted, fontSize = 12.sp)
                Field("بحث", q, { q = it })
            }
        }
        items(list, key = { it.id }) { t ->
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(C.Card).padding(10.dp)) {
                Text(t.name, fontWeight = FontWeight.SemiBold, maxLines = 1)
                HmSw("تثبيت في الشرائح", "", t.id in o.pinned) { on -> toggleIn("hmPinned", o.pinned, t.id, on) }
                HmSw("استبعاد من الشرائح", "", t.id in o.excluded) { on -> toggleIn("hmExcl", o.excluded, t.id, on) }
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}
