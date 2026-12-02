@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.filmko.app

import kotlinx.coroutines.flow.first
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.launch

// =====================================================================
//  تبويب "توافق وتكامل" في لوحة الإدارة
// =====================================================================

fun Context.clipText(): String = try {
    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty().trim()
} catch (e: Exception) {
    ""
}

private fun stLabel(s: String) = when (s) {
    "new" -> "بانتظار الإرسال"
    "sent" -> "في الطابور"
    "running" -> "جاري التحميل والتحويل"
    "encrypting" -> "جاري التشفير على GitHub"
    "ready" -> "جاهز — جاري النشر"
    "linked" -> "جاهز (مسودة)"
    "published" -> "منشور ✓"
    "error" -> "فشل"
    else -> s
}

@Composable
private fun Box2(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(C.Card)
            .border(1.dp, C.Border, RoundedCornerShape(14.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content
    )
}

@Composable
fun IntegrationsTab() {
    LaunchedEffect(Unit) {
        Integ.loadAll()
        AutoPilot.start()
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("توافق وتكامل", fontWeight = FontWeight.Bold, fontSize = 19.sp)
        Text(
            "اربط الخدمات مرة واحدة، وبعدها اكتب اسم الفيلم أو المسلسل وحط رابط الفيديو، والتطبيق يكمّل لوحده: " +
                "يجيب البيانات ويكمّل الخانات الناقصة وينشر الروابط. كل ربط له مفتاحه وزر تشغيل/إيقاف مستقل.",
            color = C.Muted, fontSize = 12.sp
        )
        PilotCard()
        EncCard()
        AutoAddCard()
        HorizontalDivider(color = C.Border)
        Text("الربط والمفاتيح", fontWeight = FontWeight.Bold, fontSize = 17.sp)
        IntegCard(
            id = Integ.TMDB, title = "TMDb (بيانات الأفلام والمسلسلات)",
            desc = "يجيب الاسم والبوستر والقصة والتصنيف والممثلين والتقييم. نفس مفتاح الإعدادات القديم.",
            tokenUrl = "https://www.themoviedb.org/settings/api", tokenBtn = "افتح صفحة مفتاح TMDb",
            steps = listOf("سجّل دخول على themoviedb.org", "ادخل Settings ثم API", "اطلب مفتاح (API Key) واملأ البيانات", "انسخ الـ API Key والصقه هنا"),
            test = { c -> Tmdb.test(c.key) }
        )
        Text("نماذج الذكاء الاصطناعي (اختيارية)", fontWeight = FontWeight.Bold, fontSize = 15.sp)
        Text(
            "تقدر تفعّل واحد أو أكتر أو ولا واحد. لو الأول تعطل ينتقل للتالي تلقائيًا، ولو مفيش أي نموذج التطبيق يشتغل بالقواعد المحددة.",
            color = C.Muted, fontSize = 12.sp
        )
        IntegCard(
            id = Integ.GEMINI, title = "Gemini (جمناي)", desc = "يكمّل الخانات الناقصة ويختار القسم.",
            tokenUrl = "https://aistudio.google.com/app/apikey", tokenBtn = "افتح صفحة مفتاح Gemini",
            modelDefault = Ai.DEFAULT_MODEL.getValue(Integ.GEMINI),
            steps = listOf("افتح Google AI Studio بحساب جوجل", "اضغط Create API key", "انسخ المفتاح والصقه هنا"),
            test = { c -> Ai.test(Integ.GEMINI, c) }
        )
        IntegCard(
            id = Integ.OPENAI, title = "OpenAI / متوافق (OpenRouter, Groq, DeepSeek…)",
            desc = "غيّر عنوان الخدمة لو بتستخدم مزوّد متوافق غير OpenAI.",
            tokenUrl = "https://platform.openai.com/api-keys", tokenBtn = "افتح صفحة مفتاح OpenAI",
            modelDefault = Ai.DEFAULT_MODEL.getValue(Integ.OPENAI), baseDefault = Ai.DEFAULT_OPENAI_BASE,
            steps = listOf("أنشئ مفتاح من لوحة المزوّد", "لو مزوّد متوافق غير OpenAI غيّر عنوان الخدمة", "انسخ المفتاح والصقه هنا"),
            test = { c -> Ai.test(Integ.OPENAI, c) }
        )
        IntegCard(
            id = Integ.ANTHROPIC, title = "Claude (Anthropic)", desc = "نموذج إضافي احتياطي.",
            tokenUrl = "https://console.anthropic.com/settings/keys", tokenBtn = "افتح صفحة مفتاح Claude",
            modelDefault = Ai.DEFAULT_MODEL.getValue(Integ.ANTHROPIC),
            steps = listOf("افتح Anthropic Console", "اعمل Create Key", "انسخ المفتاح والصقه هنا"),
            test = { c -> Ai.test(Integ.ANTHROPIC, c) }
        )
        Spacer(Modifier.height(24.dp))
    }
}

// ---------------------------------------------------------------- إعدادات الوضع التلقائي
@Composable
private fun PilotCard() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val all by Integ.cfgs.collectAsState()
    val busy by AutoPilot.busy.collectAsState()
    val p = all[Integ.PILOT] ?: Integ.defaultPilot()
    val pub = p.flag("publish", true)
    val inc = p.flag("incomplete", true)
    val dir = p.flag("direct", true)

    fun f(b: Boolean) = if (b) "1" else "0"
    fun commit(on: Boolean, pb: Boolean, ic: Boolean, dr: Boolean) {
        scope.launch {
            try {
                Integ.save(
                    Integ.PILOT,
                    Integ.Cfg("", on, p.extra + mapOf("publish" to f(pb), "incomplete" to f(ic), "direct" to f(dr)))
                )
            } catch (e: Exception) {
                ctx.toast("تعذر الحفظ")
            }
        }
    }

    Box2 {
        Text("الوضع التلقائي" + if (busy) "  • يعمل الآن…" else "", fontWeight = FontWeight.Bold, fontSize = 16.sp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("تشغيل الوضع التلقائي", Modifier.weight(1f))
            Switch(checked = p.enabled, onCheckedChange = { commit(it, pub, inc, dir) })
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("النشر التلقائي عند جاهزية الجودات", Modifier.weight(1f))
            Switch(checked = pub, onCheckedChange = { commit(p.enabled, it, inc, dir) })
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("انشر حتى لو البيانات ناقصة (بدون بوستر/قصة)", Modifier.weight(1f))
            Switch(checked = inc, onCheckedChange = { commit(p.enabled, pub, it, dir) })
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("المشاهدة بالمشغل الداخلي (رابط الملف المباشر)", Modifier.weight(1f))
            Switch(checked = dir, onCheckedChange = { commit(p.enabled, pub, inc, it) })
        }
        Text(
            "التحميل والتحويل بيحصلوا على سيرفرات GitHub، فتقدر تقفل النت أو الهاتف. " +
                "أول ما تفتح الإدارة تاني يكمّل التطبيق لوحده وينشر اللي جهز. المشغل الداخلي أسرع؛ " +
                "لو أوقفته الرابط بيفتح صفحة المشاهدة بتاعة VidLink.",
            color = C.Muted, fontSize = 11.sp
        )
    }
}

// ---------------------------------------------------------------- تشفير الفيديو
@Composable
private fun EncCard() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val all by Integ.cfgs.collectAsState()
    val c = all[Integ.ENC]
    var msg by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val on = c?.enabled == true && c.key.isNotBlank()

    LaunchedEffect(c?.enabled, c?.key) { msg = try { FlkAdmin.status() } catch (e: Exception) { "" } }

    Box2 {
        Text("تشفير الفيديو (AES-256)", fontWeight = FontWeight.Bold, fontSize = 16.sp)
        Text(
            "بعد التحويل على GitHub كل فيديو بيتشفّر بمفتاح عشوائي خاص بيه، وبتتمسح النسخة العادية. " +
                "الملف على GitHub بيبقى بيانات مشفّرة مالهاش لازمة لأي حد، والتطبيق بس هو اللي بيشغّله ويحمّله " +
                "(والتحميل بيتحفظ في التنزيلات فيديو عادي). الفيديوهات القديمة المنشورة قبل التفعيل مش بتتأثر.",
            color = C.Muted, fontSize = 11.sp
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("تشفير الفيديوهات الجديدة", Modifier.weight(1f))
            Switch(
                checked = on,
                enabled = !busy,
                onCheckedChange = { want ->
                    busy = true
                    scope.launch {
                        try {
                            if (want) msg = FlkAdmin.setup() else { FlkAdmin.disable(); msg = FlkAdmin.status() }
                        } catch (e: Exception) {
                            msg = "✗ " + e.message.orEmpty().take(80)
                        }
                        busy = false
                    }
                }
            )
        }
        if (busy) Text("جاري التجهيز… (توليد المفاتيح ممكن ياخد ثواني)", color = C.Muted, fontSize = 12.sp)
        else if (msg.isNotBlank()) Text(msg, color = if (msg.startsWith("✗")) C.Red else C.Silver, fontSize = 12.sp)
        Text(
            "التفعيل محتاج توكن GitHub فيه صلاحيتي repo و workflow. الزرار بيفتح صفحة إنشاء التوكن " +
                "والصلاحيتين متحددتين: انزل واضغط Generate token، انسخ التوكن والصقه في VidLink.",
            color = C.Muted, fontSize = 11.sp
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            GhostButton("اعمل توكن (repo + workflow)", { ctx.openUrl(FlkAdmin.TOKEN_URL) }, h = 38.dp)
            GhostButton("افحص صلاحيات التوكن", {
                if (!busy) {
                    busy = true
                    scope.launch {
                        msg = try { FlkAdmin.checkToken() } catch (e: Exception) { "✗ " + e.message.orEmpty().take(80) }
                        busy = false
                    }
                }
            }, h = 38.dp)
        }
        if (on) {
            TextButton(onClick = {
                busy = true
                scope.launch {
                    msg = try { FlkAdmin.setup() } catch (e: Exception) { "✗ " + e.message.orEmpty().take(80) }
                    busy = false
                }
            }) { Text("إعادة تجهيز المستودع", fontSize = 12.sp) }
        }
    }
}

// ---------------------------------------------------------------- بطاقة ربط واحدة
@Composable
fun IntegCard(
    id: String,
    title: String,
    desc: String,
    tokenUrl: String,
    tokenBtn: String,
    modelDefault: String = "",
    baseDefault: String = "",
    withRepo: Boolean = false,
    steps: List<String> = emptyList(),
    test: suspend (Integ.Cfg) -> String
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val all by Integ.cfgs.collectAsState()
    val cur = all[id]
    var key by remember(cur) { mutableStateOf(cur?.key.orEmpty()) }
    var en by remember(cur) { mutableStateOf(cur?.enabled ?: false) }
    var model by remember(cur) { mutableStateOf(cur?.x("model", modelDefault) ?: modelDefault) }
    var base by remember(cur) { mutableStateOf(cur?.x("base", baseDefault) ?: baseDefault) }
    var repo by remember(cur) { mutableStateOf(cur?.x("repo").orEmpty()) }
    var msg by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    fun build(): Integ.Cfg {
        val ex = HashMap<String, String>(cur?.extra ?: emptyMap())
        if (modelDefault.isNotBlank()) ex["model"] = model.trim().ifBlank { modelDefault }
        if (baseDefault.isNotBlank()) ex["base"] = base.trim().ifBlank { baseDefault }
        if (withRepo) ex["repo"] = repo.trim()
        return Integ.Cfg(key.trim(), en, ex)
    }

    // يملأ اسم المستودع تلقائيًا من حساب التوكن (نفس اسم vidlink4.sh)
    suspend fun fillRepo() {
        if (withRepo && repo.isBlank() && key.isNotBlank()) {
            VidLink.login(key)?.let { repo = "$it/vidlink2" }
        }
    }

    Box2 {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 15.sp)
            Switch(checked = en, onCheckedChange = {
                en = it
                scope.launch {
                    try { Integ.save(id, Integ.Cfg(key.trim(), it, build().extra)) } catch (e: Exception) { ctx.toast("تعذر الحفظ") }
                }
            })
        }
        val active = en && key.isNotBlank()
        Text(if (active) "● شغال" else "● متوقف", color = if (active) C.Silver else C.Red, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        Text(desc, color = C.Muted, fontSize = 11.sp)
        if (steps.isNotEmpty()) Text(
            steps.mapIndexed { i, s -> "${i + 1}. $s" }.joinToString("\n"),
            color = C.Muted, fontSize = 11.sp
        )
        Field("المفتاح / التوكن", key, { key = it.trim() }, secret = true)
        if (withRepo) Field("المستودع (user/repo)", repo, { repo = it.trim() }, keyboard = KeyboardType.Uri)
        if (modelDefault.isNotBlank()) Field("اسم النموذج", model, { model = it.trim() })
        if (baseDefault.isNotBlank()) Field("عنوان الخدمة", base, { base = it.trim() }, keyboard = KeyboardType.Uri)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            GhostButton(tokenBtn, { ctx.openUrl(tokenUrl) }, h = 38.dp)
            GhostButton("لصق من الحافظة", {
                val t = ctx.clipText()
                if (t.isBlank()) ctx.toast("الحافظة فارغة") else {
                    key = t
                    ctx.toast("تم اللصق، اضغط حفظ")
                }
            }, h = 38.dp)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            BrandButton("حفظ", {
                scope.launch {
                    try {
                        fillRepo()
                        Integ.save(id, build())
                        ctx.toast("تم الحفظ")
                    } catch (e: Exception) {
                        ctx.toast("تعذر الحفظ")
                    }
                }
            }, h = 38.dp, enabled = !busy)
            GhostButton("اختبار", {
                scope.launch {
                    busy = true
                    msg = "جاري الاختبار…"
                    fillRepo()
                    val c = build()
                    msg = try { test(c) } catch (e: Exception) { "✗ خطأ غير متوقع" }
                    if (msg.startsWith("✓")) {
                        try { Integ.save(id, c) } catch (e: Exception) { }
                        Integ.backup(id, c)
                    }
                    busy = false
                }
            }, h = 38.dp, enabled = !busy)
            GhostButton("استرجاع آخر نسخة شغالة", {
                scope.launch {
                    val r = Integ.restore(id)
                    ctx.toast(if (r != null) "تم استرجاع النسخة الاحتياطية" else "لا توجد نسخة احتياطية بعد (تُحفظ بعد أول اختبار ناجح)")
                }
            }, h = 38.dp)
        }
        if (msg.isNotBlank()) Text(msg, color = if (msg.startsWith("✓")) C.Silver else C.Red, fontSize = 12.sp)
    }
}

// ---------------------------------------------------------------- إضافة عمل تلقائيًا
@Composable
fun AutoAddCard() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val pilot by Integ.cfgs.collectAsState()
    val titles by Repo.titles.collectAsState()
    val tmdbOn = (pilot[Integ.TMDB]?.ready == true)

    var type by remember { mutableStateOf("movie") }
    var name by remember { mutableStateOf("") }
    var src by remember { mutableStateOf("") }
    var eps by remember { mutableStateOf("") }
    var season by remember { mutableStateOf("1") }
    var first by remember { mutableStateOf("1") }
    var sectionKey by remember { mutableStateOf("") }
    var autoFlag by remember { mutableStateOf(true) }
    var results by remember { mutableStateOf<List<Tmdb.Hit>>(emptyList()) }
    var picked by remember { mutableStateOf<Tmdb.Hit?>(null) }
    var existing by remember { mutableStateOf<Title?>(null) }
    var searching by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf("") }
    var confirmReplace by remember { mutableStateOf<(() -> Unit)?>(null) }

    Box2 {
        Text("إضافة تلقائية", fontWeight = FontWeight.Bold, fontSize = 16.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = type == "movie", onClick = { type = "movie"; picked = null; results = emptyList(); existing = null }, label = { Text("فيلم") })
            FilterChip(selected = type == "series", onClick = { type = "series"; picked = null; results = emptyList() }, label = { Text("مسلسل") })
        }
        Field("اسم الفيلم / المسلسل", name, { name = it; picked = null })
        if (tmdbOn && existing == null) {
            GhostButton(if (searching) "جاري البحث…" else "ابحث في TMDb واختار النتيجة الصح", {
                if (name.isBlank()) { ctx.toast("اكتب الاسم أولًا"); return@GhostButton }
                scope.launch {
                    searching = true
                    info = ""
                    try {
                        val r = Tmdb.search(type, name.trim())
                        results = r ?: emptyList()
                        if (r == null) info = "تعذر البحث: راجع مفتاح TMDb" else if (r.isEmpty()) info = "لا توجد نتائج"
                    } catch (e: Exception) {
                        info = "لا يوجد اتصال بالإنترنت"
                    }
                    searching = false
                }
            }, h = 38.dp, enabled = !searching)
        }
        if (info.isNotBlank()) Text(info, color = C.Red, fontSize = 12.sp)
        results.forEach { h ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                    .background(if (picked?.id == h.id) C.Card2 else C.Card)
                    .border(1.dp, if (picked?.id == h.id) C.Silver else C.Border, RoundedCornerShape(10.dp))
                    .clickable { picked = h; name = h.title.ifBlank { name } }.padding(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AsyncImage(
                    model = h.poster.ifBlank { null }, contentDescription = null, contentScale = ContentScale.Crop,
                    modifier = Modifier.size(40.dp, 60.dp).clip(RoundedCornerShape(6.dp)).background(C.Card2)
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(h.title, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    Text(h.year, color = C.Muted, fontSize = 12.sp)
                }
                if (picked?.id == h.id) Text("✓", fontWeight = FontWeight.Bold)
            }
        }
        if (type == "series") {
            val sers = titles.filter { it.isSeries }.take(20)
            if (sers.isNotEmpty()) {
                Text("أو أضف حلقات لمسلسل موجود:", color = C.Muted, fontSize = 12.sp)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    sers.forEach { t ->
                        FilterChip(
                            selected = existing?.id == t.id,
                            onClick = {
                                if (existing?.id == t.id) existing = null else { existing = t; name = t.name; picked = null; results = emptyList() }
                            },
                            label = { Text(t.name, maxLines = 1) }
                        )
                    }
                }
            }
            if (name.isNotBlank() || existing != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Field("الموسم", season, { season = it.filter(Char::isDigit) }, Modifier.weight(1f), keyboard = KeyboardType.Number)
                Field("رقم أول حلقة", first, { first = it.filter(Char::isDigit) }, Modifier.weight(1f), keyboard = KeyboardType.Number)
            }
            Text("حلقة واحدة (مثلًا حلقة 2 فيها مشكلة): اكتب رقمها وحط رابطها بس. الموسم كله: حط رابط كل حلقة في سطر بالترتيب وأول رقم يبدأ منه.", color = C.Muted, fontSize = 12.sp)
            Field("روابط الحلقات (رابط في كل سطر بالترتيب)", eps, { eps = it }, lines = 4, keyboard = KeyboardType.Uri)
            }
        } else {
            Field("رابط الفيديو (رابط مباشر / صفحة / تورنت / magnet)", src, { src = it }, keyboard = KeyboardType.Uri)
        }
        if (existing == null) {
            Text("القسم", color = C.Muted, fontSize = 12.sp)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = sectionKey.isEmpty(), onClick = { sectionKey = "" }, label = { Text("تلقائي") })
                SECTIONS.forEach { s ->
                    FilterChip(selected = sectionKey == s.first, onClick = { sectionKey = s.first }, label = { Text(s.second) })
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("انشر تلقائيًا أول ما تجهز الجودات", Modifier.weight(1f))
            Switch(checked = autoFlag, onCheckedChange = { autoFlag = it })
        }
        if (confirmReplace != null) AlertDialog(
            onDismissRequest = { confirmReplace = null },
            title = { Text("الحلقة دي منشورة") },
            text = { Text("عايز تعدلها وتغيّرها بمهمة جديدة؟ بعد التأكيد النشر واستبدال الحلقة وتحديث الروابط تلقائي.") },
            confirmButton = { TextButton(onClick = { val f = confirmReplace; confirmReplace = null; f?.invoke() }) { Text("أيوه، عدّلها") } },
            dismissButton = { TextButton(onClick = { confirmReplace = null }) { Text("لا") } }
        )
        BrandButton("ابدأ التجهيز التلقائي", {
            val q = name.trim()
            if (q.isBlank()) { ctx.toast("اكتب اسم العمل"); return@BrandButton }
            val items = ArrayList<PItem>()
            if (type == "series") {
                val urls = eps.lines().map { VidLink.pickUrl(it) }.filter { it.isNotBlank() }
                if (urls.isEmpty()) { ctx.toast("حط رابط حلقة واحد على الأقل"); return@BrandButton }
                val s = season.toIntOrNull() ?: 1
                var n = first.toIntOrNull() ?: 1
                for (u in urls) items.add(PItem(VidLink.mkId(), s, n++, "", u))
            } else {
                val u = VidLink.pickUrl(src)
                if (u.isBlank()) { ctx.toast("الصق رابط صحيح"); return@BrandButton }
                items.add(PItem(VidLink.mkId(), 1, 1, "", u))
            }
            val go = {
            AutoPilot.add(
                    PJob(
                        id = VidLink.mkId(), type = type, query = q, tmdbId = picked?.id ?: 0L,
                        section = if (existing != null) "" else sectionKey, titleId = existing?.id.orEmpty(),
                        existing = existing != null, auto = autoFlag, title = q, items = items
                    )
                )
                name = ""; src = ""; eps = ""; picked = null; results = emptyList(); existing = null; info = ""
                ctx.toast("بدأ التجهيز — تقدر تقفل التطبيق")
            }
            val ex = existing
            if (type == "series" && ex != null) {
                scope.launch {
                    val have = try { Repo.episodes(ex.id).first() } catch (e: Exception) { emptyList() }
                    val hit = items.filter { it.season >= 0 }.any { p -> have.any { it.season == p.season && it.number == p.number } }
                    if (hit) confirmReplace = {
                        for (i in items.indices) { val p = items[i]; have.firstOrNull { it.season == p.season && it.number == p.number }?.let { items[i] = p.copy(id = it.id) } }
                        go()
                    } else go()
                }
            } else go()
        }, Modifier.fillMaxWidth())
    }
}

// مفتاح الجلب الأساسي (TMDb) جوه المهام: يتحفظ ويتفعّل بضغطة، ونفس المفتاح بتستخدمه شاشة الربط
@Composable
private fun TmdbQuickKey() {
    val cfgs by Integ.cfgs.collectAsState()
    val cur = cfgs[Integ.TMDB]
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var key by remember(cur?.key) { mutableStateOf(cur?.key.orEmpty()) }
    var open by remember { mutableStateOf(false) }
    val ready = cur?.ready == true
    Box2 {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("مفتاح الجلب الأساسي (TMDb)", Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 15.sp)
            Text(if (ready) "مفعّل ✓" else "غير مفعّل", color = if (ready) C.Silver else C.Red, fontSize = 12.sp)
            if (ready) TextButton(onClick = { open = !open }) { Text(if (open) "إخفاء" else "تغيير", fontSize = 12.sp) }
        }
        if (!ready || open) {
            Field("الصق مفتاح TMDb API هنا", key, { key = it.trim() }, secret = true)
            BrandButton("حفظ وتفعيل", {
                if (key.isBlank()) { ctx.toast("الصق المفتاح أولًا"); return@BrandButton }
                scope.launch {
                    Integ.save(Integ.TMDB, Integ.Cfg(key = key.trim(), enabled = true, extra = cur?.extra.orEmpty()))
                    ctx.toast("تم حفظ مفتاح الجلب")
                    open = false
                }
            }, Modifier.fillMaxWidth())
        }
    }
}

// ---------------------------------------------------------------- قائمة المهام
@Composable
fun TasksTab() {
    val adm by Repo.isAdmin.collectAsState()
    LaunchedEffect(Unit) { Integ.loadAll(); AutoPilot.start() }
    // القراءة بتبدأ لما جلسة الإدارة تكون جاهزة، ولو اتأخرت بتلحق نفسها بدل ما الشاشة تفضل فاضية
    LaunchedEffect(adm) { if (adm) { AutoPilot.watchStatus(); AutoPilot.watchQueue() } }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("المهام", fontWeight = FontWeight.Bold, fontSize = 19.sp)
        Text("اكتب اسم العمل وحط رابط الرفع: التطبيق يجيب البيانات ويجهّز كل الجودات والتحميلات وينشر لوحده، وتقدر تقفل التطبيق.", color = C.Muted, fontSize = 12.sp)
        TmdbQuickKey()
        AutoAddCard()
        StalledPrepCard()
        PipelineCard()
        JobsCard()
        Spacer(Modifier.height(24.dp))
    }
}



/** آخر وظائف خط الأنابيب كما كتبها السيرفر في pjstatus — قراءة فقط، وبتقول بصراحة لو مفيش حاجة أو لو القراءة فشلت */
@Composable
private fun PipelineCard() {
    val pst by AutoPilot.pjStatus.collectAsState()
    val err by AutoPilot.statusErr.collectAsState()
    val denied by AutoPilot.statusDenied.collectAsState()
    Box2 {
        Text("خط الأنابيب (آخر الوظائف)", fontWeight = FontWeight.Bold, fontSize = 16.sp)
        if (denied) {
            // صلاحيات القراءة مش سامحة: بنقولها مرة واحدة بهدوء، من غير رسالة خطأ حمراء ومن غير تكرار
            Text("حالة خط الأنابيب مش متاحة للقراءة من الحساب الحالي.", color = C.Muted, fontSize = 12.sp)
            return@Box2
        }
        Text("اللي السيرفر سجله في pjstatus. قراءة بس — مفيش تحكم من هنا.", color = C.Muted, fontSize = 12.sp)
        if (err.isNotBlank()) Text("مش قادر أقرأ pjstatus: " + err, color = C.Red, fontSize = 12.sp)
        val rows = pst.entries.sortedByDescending { (it.value["at"] as? com.google.firebase.Timestamp)?.seconds ?: 0L }
        if (rows.isEmpty()) Text("مفيش وظائف مسجلة في pjstatus لحد دلوقتي", color = C.Muted, fontSize = 12.sp)
        rows.take(20).forEach { (id, m) ->
            val state = (m["state"] as? String).orEmpty()
            val stage = AutoPilot.stageAr((m["stage"] as? String).orEmpty())
            val reason = (m["reasonAr"] as? String).orEmpty().ifBlank { (m["reason"] as? String).orEmpty() }
            val at = (m["at"] as? com.google.firebase.Timestamp)?.toDate()
                ?.let { android.text.format.DateFormat.format("MM-dd HH:mm", it).toString() }.orEmpty()
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(C.Card2).padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(id, Modifier.weight(1f), fontWeight = FontWeight.Bold, maxLines = 1)
                    Text(
                        when (state) { "running" -> "شغال"; "ok" -> "تم ✓"; "failed" -> "فشل"; else -> state },
                        fontSize = 12.sp, color = if (state == "failed") C.Red else C.Muted
                    )
                }
                Text(stage + (if (at.isNotBlank()) " • " + at else ""), fontSize = 11.sp, color = C.Muted)
                if (reason.isNotBlank()) Text(reason, fontSize = 12.sp, color = if (state == "failed") C.Red else C.Muted)
            }
        }
    }
}

/** محاولات التهيئة المتوقفة: بتظهر هنا بسببها، مش مستخبية في prepjobs */
@Composable
private fun StalledPrepCard() {
    val rows = remember { androidx.compose.runtime.mutableStateOf<List<Map<String, Any?>>>(emptyList()) }
    val reg = remember {
        Repo.db.collection("prepjobs").addSnapshotListener { snap, _ ->
            rows.value = (snap?.documents.orEmpty()).mapNotNull { d ->
                val m = d.data ?: return@mapNotNull null
                if ((m["state"] as? String) != "failed") null else (m + ("id" to d.id))
            }
        }
    }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { reg.remove() } }
    val list = rows.value
    if (list.isEmpty()) return
    Box2 {
        Text("تهيئة متوقفة (${list.size})", fontWeight = FontWeight.Bold, fontSize = 16.sp)
        Text("المحاولات دي مالقيتش لينك، فمفيش مهمة اتبعتت للسيرفر. السبب مكتوب تحت كل واحدة.", color = C.Muted, fontSize = 12.sp)
        list.forEach { m ->
            val id = m["id"].toString()
            val name = (m["name"] as? String).orEmpty().ifBlank { (m["title"] as? String).orEmpty() }
            val why = (m["note"] as? String).orEmpty().ifBlank {
                val st = (m["stage"] as? String).orEmpty()
                if (st.isNotBlank()) "وقفت عند مرحلة: " + AutoPilot.stageAr(st) else "من غير سبب مسجّل"
            }
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(C.Card2).padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(name.ifBlank { id }, fontWeight = FontWeight.Bold, maxLines = 1)
                Text(why, fontSize = 12.sp, color = C.Red)
                TextButton(onClick = { Repo.db.collection("prepjobs").document(id).delete() }) { Text("حذف المحاولة", color = C.Red) }
            }
        }
    }
}

@Composable
private fun JobsCard() {
    val jobs0 by AutoPilot.jobs.collectAsState()
    var query by remember { mutableStateOf("") }
    val openIds = remember { androidx.compose.runtime.mutableStateListOf<String>() }
    fun finished(j: PJob) = j.items.isNotEmpty() && j.items.all { it.state == "published" || it.state == "linked" } && j.items.none { it.state == "error" } && j.metaState != "error"
    val jobsAct = jobs0.filter { !finished(it) }
    val jobs = jobsAct.filter { query.isBlank() || (it.title + " " + it.query).contains(query.trim(), true) }
    val ctx = LocalContext.current
    val directLinks = Integ.get(Integ.PILOT).flag("direct", true)
    val pst by AutoPilot.pjStatus.collectAsState()
    var addTo by remember { mutableStateOf<PJob?>(null) }
    var del by remember { mutableStateOf<PJob?>(null) }

    val sqAll by AutoPilot.pq.collectAsState()
    val sq = sqAll.filter { (it["state"] as? String) != "done" }
    if (sq.isNotEmpty()) Box2 {
        Text("مهام السيرفر (${sq.size})", fontWeight = FontWeight.Bold, fontSize = 16.sp)
        sq.forEach { q ->
            val st = (q["state"] as? String).orEmpty()
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(C.Card2).padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text((q["title"] as? String).orEmpty().ifBlank { q["id"].toString() }, Modifier.weight(1f), fontWeight = FontWeight.Bold, maxLines = 1)
                    Pill(if (q["type"] == "series") "مسلسل" else "فيلم")
                }
                Text(when (st) { "queued" -> "في الانتظار"; "running" -> "شغال على السيرفر"; "done" -> "تم ✓"; "failed" -> "فشل"; else -> st },
                    color = if (st == "failed") C.Red else C.Muted, fontSize = 12.sp)
                @Suppress("UNCHECKED_CAST")
                ((q["items"] as? List<Map<String, Any?>>).orEmpty()).forEach { it ->
                    val m = pst[it["id"] as? String ?: ""]
                    if (m?.get("state") == "failed") Text("توقف عند: ${AutoPilot.stageAr(m["stage"] as? String ?: "")} — ${(m["reasonAr"] as? String).orEmpty()}", fontSize = 12.sp, color = C.Red)
                    else if (m?.get("state") == "running") Text("شغال: ${AutoPilot.stageAr(m["stage"] as? String ?: "")}", fontSize = 12.sp, color = C.Muted)
                }
                TextButton(onClick = { AutoPilot.purgeQueue(q) { ok -> android.os.Handler(android.os.Looper.getMainLooper()).post { ctx.toast(if (ok) "جاري المسح الكامل" else "تعذر تشغيل المسح") } } }) { Text("حذف مع كل الأثر", color = C.Red) }
            }
        }
    }

    Box2 {
        Text("المهام (${jobsAct.size})", fontWeight = FontWeight.Bold, fontSize = 16.sp)
        val doneN = jobs0.size - jobsAct.size + (sqAll.size - sq.size)
        if (doneN > 0) Text("المكتملة ($doneN) في تبويب السجل", color = C.Muted, fontSize = 12.sp)
        Field("بحث في المهام", query, { query = it })
        if (jobs.isEmpty()) Text("لا توجد مهام", color = C.Muted, fontSize = 12.sp)
        jobs.forEach { j ->
            val done = j.items.count { it.state == "published" || it.state == "linked" }
            val hasErr = j.items.any { it.state == "error" } || j.metaState == "error"
            val allLinked = j.items.isNotEmpty() && j.items.all { it.state == "linked" }
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(C.Card2).padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(j.title.ifBlank { j.query }, Modifier.weight(1f), fontWeight = FontWeight.Bold, maxLines = 1)
                    Pill(if (j.type == "series") "مسلسل" else "فيلم")
                    TextButton(onClick = { if (j.id in openIds) openIds.remove(j.id) else openIds.add(j.id) }) {
                        Text(if (j.id in openIds) "−" else "+", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    }
                }
                val total = j.items.size.coerceAtLeast(1)
                val frac = (done.toFloat() / total).coerceIn(0f, 1f)
                androidx.compose.material3.LinearProgressIndicator(
                    progress = { if (hasErr) 1f else frac }, modifier = Modifier.fillMaxWidth(),
                    color = if (hasErr) C.Red else C.Green
                )
                Text(
                    (if (j.metaState == "done") "البيانات ✓" else if (j.metaState == "error") "البيانات ✗" else "جلب البيانات…") +
                        " • $done/${j.items.size} جاهز" + (if (j.auto) " • نشر تلقائي" else " • نشر يدوي"),
                    color = C.Muted, fontSize = 12.sp
                )
                if (j.note.isNotBlank()) Text(j.note, color = C.Red, fontSize = 12.sp)
                if (j.id in openIds) {
                j.items.forEach { it ->
                    val lab = if (j.type == "series") "م${it.season} ح${it.number}" else "الفيديو"
                    val qs = if (it.qs.isNotEmpty()) " (" + it.qs.joinToString(" / ") { q -> if (q >= 2160) "4K" else "${q}p" } + ")" else ""
                    Text(
                        "$lab: ${stLabel(it.state)}$qs" + if (it.state == "error" && it.err.isNotBlank()) " — ${it.err}" else "",
                        fontSize = 12.sp, color = if (it.state == "error") C.Red else C.Silver
                    )
                    pst[it.id]?.let { m ->
                        val st = m["state"] as? String
                        if (st == "failed") {
                            Text("توقف عند: ${AutoPilot.stageAr(m["stage"] as? String ?: "")} — ${(m["reasonAr"] as? String).orEmpty().ifBlank { "سبب غير معروف" }}",
                                fontSize = 12.sp, color = C.Red)
                        } else if (st == "running") Text("شغال الآن: ${AutoPilot.stageAr(m["stage"] as? String ?: "")}", fontSize = 12.sp, color = C.Muted)
                    }
                    // قائمة بكل جودة طلعت من الرابط الأساسي: بتتقرا من الروابط الفعلية المنشورة في القاعدة (نفس اللي بيشوفه المشغل)،
                    // ولو لسه مش منشورة نحسبها من الجودات الجاهزة
                    val live = AutoPilot.docLinks(j, it)?.takeIf { l -> l.main.isNotBlank() || l.play.isNotEmpty() }
                    val ls: VidLink.LinkSet? = when {
                        live != null -> VidLink.LinkSet(live.main, live.play, live.dl, "")
                        it.qs.isNotEmpty() || it.legacy -> VidLink.linkSet(VidLink.repo(), it, directLinks)
                        else -> null
                    }
                    if (ls != null) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            if (ls.play.isEmpty() && ls.main.isNotBlank()) {
                                TextButton(onClick = { Share.copy(ctx, ls.main) }) { Text("نسخ الرابط", fontSize = 12.sp) }
                            }
                            QUALITIES.forEach { q ->
                                ls.play[q.key]?.let { u -> TextButton(onClick = { Share.copy(ctx, u) }) { Text("${q.label} تشغيل", fontSize = 12.sp) } }
                                ls.dl[q.key]?.let { u -> TextButton(onClick = { Share.copy(ctx, u) }) { Text("${q.label} تحميل", fontSize = 12.sp) } }
                            }
                        }
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (allLinked || (!j.auto && j.items.any { it.state == "linked" })) {
                        TextButton(onClick = { AutoPilot.publishNow(j.id) }) { Text("نشر الآن") }
                    }
                    if (hasErr) TextButton(onClick = { AutoPilot.retry(j.id) }) { Text("إعادة المحاولة") }
                    if (j.items.any { x -> x.qs.isNotEmpty() || x.legacy || x.state == "published" || x.state == "linked" }) {
                        TextButton(onClick = { AutoPilot.reapply(j.id); ctx.toast("جاري إعادة كتابة الروابط") }) { Text("إعادة كتابة الروابط") }
                    }
                    if (j.type == "series") TextButton(onClick = { addTo = j }) { Text("+ حلقات") }
                    TextButton(onClick = { del = j }) { Text("حذف من القائمة", color = C.Red) }
                }
                }
            }
        }
    }

    addTo?.let { j ->
        var urls by remember(j.id) { mutableStateOf("") }
        var s by remember(j.id) { mutableStateOf((j.items.maxOfOrNull { it.season } ?: 1).toString()) }
        var f by remember(j.id) {
            mutableStateOf(((j.items.filter { it.season == (j.items.maxOfOrNull { x -> x.season } ?: 1) }.maxOfOrNull { it.number } ?: 0) + 1).toString())
        }
        AlertDialog(
            onDismissRequest = { addTo = null },
            title = { Text("إضافة حلقات: ${j.title.ifBlank { j.query }}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Field("الموسم", s, { s = it.filter(Char::isDigit) }, Modifier.weight(1f), keyboard = KeyboardType.Number)
                        Field("أول حلقة", f, { f = it.filter(Char::isDigit) }, Modifier.weight(1f), keyboard = KeyboardType.Number)
                    }
                    Field("رابط في كل سطر", urls, { urls = it }, lines = 4, keyboard = KeyboardType.Uri)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val l = urls.lines().map { VidLink.pickUrl(it) }.filter { it.isNotBlank() }
                    if (l.isNotEmpty()) AutoPilot.addEpisodes(j.id, s.toIntOrNull() ?: 1, f.toIntOrNull() ?: 1, l)
                    addTo = null
                }) { Text("إضافة") }
            },
            dismissButton = { TextButton(onClick = { addTo = null }) { Text("إلغاء") } }
        )
    }

    del?.let { j ->
        AlertDialog(
            onDismissRequest = { del = null },
            title = { Text("حذف \"${j.title.ifBlank { j.query }}\" من القائمة؟") },
            text = { Text("هيتمسح كل أثر العنصر ده: من القائمة ومن القاعدة ومن GitHub ومن النسخ الخارجية. العناصر التانية مش بتتأثر.") },
            confirmButton = { TextButton(onClick = {
                val jj = j; del = null
                AutoPilot.purge(jj) { ok -> android.os.Handler(android.os.Looper.getMainLooper()).post { ctx.toast(if (ok) "جاري المسح الكامل" else "تعذر تشغيل المسح، اتأكد من التوكن") } }
            }) { Text("حذف", color = C.Red) } },
            dismissButton = { TextButton(onClick = { del = null }) { Text("إلغاء") } }
        )
    }
}
