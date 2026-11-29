@file:OptIn(ExperimentalFoundationApi::class)

package com.filmko.app

import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import kotlinx.coroutines.delay

// =====================================================================
//  إعدادات الصفحة الرئيسية (كلها من config/app، والإدارة تتحكم فيها)
//  أي مفتاح مش موجود = القيمة الافتراضية، فالتوافق مع القديم كامل.
// =====================================================================
class HomeOpts(private val c: Map<String, Any?>) {
    private fun b(k: String, d: Boolean) = (c[k] as? Boolean) ?: d
    private fun i(k: String, d: Int, lo: Int, hi: Int) = ((c[k] as? Number)?.toInt() ?: d).coerceIn(lo, hi)
    private fun l(k: String) = (c[k] as? List<*>)?.map { it.toString() } ?: emptyList()

    val slider = b("hmSlider", true)
    val auto = b("hmAuto", true)
    val secs = i("hmSecs", 5, 2, 20)
    val perSec = i("hmPer", 2, 1, 2)
    val max = i("hmMax", 6, 1, 8)
    val badges = b("hmBadges", true)
    val tint = b("hmTint", true)
    val story = b("hmStory", true)
    val sliderHide = l("hmSliderHide").toSet()
    val pinned = l("hmPinned")
    val excluded = l("hmExcl").toSet()
    val rows = b("hmRows", true)
    val rowCount = i("hmRowCount", 12, 4, 30)
    val search = b("hmSearch", true)
    val chips = b("hmChips", true)
    val privacy = b("hmPrivacy", true)
    val perf = (c["hmPerf"] as? String)?.takeIf { it in listOf("auto", "on", "off") } ?: "auto"

    // أحدث عمل من كل قسم من الأربعة (بالتناوب بينهم)، والمثبّت من الإدارة في الأول
    fun slides(sorted: List<Title>, hidden: Set<String>): List<Title> {
        val pool = sorted.filter { it.poster.isNotBlank() && it.id !in excluded }
        val per = SECTIONS.map { it.first }.filter { it !in hidden && it !in sliderHide }
            .map { s -> pool.filter { it.section == s }.take(perSec) }
        val rr = ArrayList<Title>()
        for (n in 0 until perSec) per.forEach { lst -> lst.getOrNull(n)?.let { rr.add(it) } }
        val pins = pinned.mapNotNull { id -> sorted.firstOrNull { it.id == id } }.filter { it.id !in excluded }
        // لو الأقسام مش مليانة (مثلًا الأفلام العربي بس منشورة) نكمّل بأحدث الأعمال من كله لحد العدد الأقصى، فالسلايدر يفضل بيلف
        val first = (pins + rr).distinctBy { it.id }
        val cnt = HashMap<String, Int>(); first.forEach { cnt[it.section] = (cnt[it.section] ?: 0) + 1 }
        val fill = ArrayList<Title>()
        for (t in pool) {
            if (t.section in hidden || t.section in sliderHide || first.any { it.id == t.id }) continue
            if ((cnt[t.section] ?: 0) >= perSec) continue
            cnt[t.section] = (cnt[t.section] ?: 0) + 1; fill.add(t)
        }
        return (first + fill).distinctBy { it.id }.take(max)
    }
}

// لون مميّز من البوستر: بنصغّر الصورة لـ 8×12 ونحسب متوسط مرجّح بالتشبّع (رخيص جدًا ومن غير مكتبات)
object HeroColor {
    private val cache = android.util.LruCache<String, Int>(48)
    private val fallback = Color(0xFF2B2B2B)

    fun cached(url: String): Color? = cache.get(url)?.let { Color(it) }

    fun fromDrawable(url: String, d: android.graphics.drawable.Drawable?): Color? {
        try {
            val bmp = (d as? android.graphics.drawable.BitmapDrawable)?.bitmap ?: return null
            if (bmp.isRecycled) return null
            val s = android.graphics.Bitmap.createScaledBitmap(bmp, 8, 12, true)
            var r = 0.0; var g = 0.0; var bl = 0.0; var ws = 0.0
            val hsv = FloatArray(3)
            for (x in 0 until 8) for (y in 0 until 12) {
                val p = s.getPixel(x, y)
                android.graphics.Color.colorToHSV(p, hsv)
                val w = 0.15 + hsv[1] * hsv[2]
                r += android.graphics.Color.red(p) * w
                g += android.graphics.Color.green(p) * w
                bl += android.graphics.Color.blue(p) * w
                ws += w
            }
            if (s !== bmp) s.recycle()
            if (ws <= 0.0) return null
            val avg = android.graphics.Color.rgb((r / ws).toInt(), (g / ws).toInt(), (bl / ws).toInt())
            android.graphics.Color.colorToHSV(avg, hsv)
            hsv[1] = hsv[1].coerceIn(0.35f, 0.9f)
            hsv[2] = hsv[2].coerceIn(0.45f, 0.85f)
            val c = android.graphics.Color.HSVToColor(hsv)
            cache.put(url, c)
            return Color(c)
        } catch (e: Exception) {
            return null
        }
    }

    fun default() = fallback
}

// =====================================================================
//  شرائح الرئيسية: أحدث أعمال الأقسام الأربعة
//  - بوستر بارز، وزر تشغيل زجاجي شفاف بلون مأخوذ من البوستر وأيقونة بلون الموقع
//  - من غير blur ولا ظلال تقيلة: تدرّجات بس، فتشتغل بسلاسة على الأجهزة الضعيفة
//  - الدوران التلقائي بيقف لما المستخدم يسحب، ويوقف نفسه لما الشريحة تختفي من الشاشة
// =====================================================================
@Composable
fun HeroSlider(items: List<Title>, o: HomeOpts, lite: Boolean, nav: Nav) {
    val n = items.size
    if (n == 0) return
    val si = rememberScreenInfo()
    val pager = rememberPagerState(pageCount = { n })
    val key = remember(items) { items.joinToString(",") { it.id } }

    LaunchedEffect(key, o.auto, o.secs) {
        if (!o.auto || n < 2) return@LaunchedEffect
        while (true) {
            delay(o.secs * 1000L)
            if (!pager.isScrollInProgress) {
                pager.animateScrollToPage((pager.currentPage + 1) % n, animationSpec = tween(if (lite) 250 else 500))
            }
        }
    }

    val h = if (si.wide) 300.dp else 214.dp
    Column(Modifier.fillMaxWidth()) {
        HorizontalPager(
            state = pager,
            modifier = Modifier.fillMaxWidth().height(h),
            pageSpacing = 10.dp,
            beyondViewportPageCount = 0,
            key = { items[it.coerceIn(0, n - 1)].id }
        ) { p ->
            val t = items[p.coerceIn(0, n - 1)]
            HeroSlide(t, o, lite, si.wide) { nav.push(Screen.Details(t.id)) }
        }
        if (n > 1) {
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically
            ) {
                repeat(n) { i ->
                    val on = pager.currentPage == i
                    Box(
                        Modifier.padding(horizontal = 3.dp).height(5.dp).width(if (on) 20.dp else 5.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(if (on) C.BrandBrush else Brush.linearGradient(listOf(C.Border, C.Border)))
                    )
                }
            }
        }
    }
}

@Composable
private fun HeroSlide(t: Title, o: HomeOpts, lite: Boolean, wide: Boolean, onClick: () -> Unit) {
    val ctx = LocalContext.current
    var base by remember(t.poster) {
        mutableStateOf(if (o.tint && !lite) HeroColor.cached(t.poster) ?: HeroColor.default() else HeroColor.default())
    }
    val dark = remember(base) { lerp(base, Color.Black, 0.62f) }
    val deep = remember(base) { lerp(base, Color.Black, 0.88f) }
    val shape = RoundedCornerShape(22.dp)
    val isNew = remember(t.createdAt) { System.currentTimeMillis() - t.createdAt < 7L * 24 * 3600 * 1000 }
    val pw = if (lite) 200 else 300
    val ph = if (lite) 300 else 450

    Box(
        Modifier.fillMaxSize().tvFocus(shape).clip(shape)
            .background(Brush.linearGradient(listOf(dark, deep)))
            .clickable(onClick = onClick)
    ) {
        // وهج لوني خفيف من البوستر (تدرّج بسيط بدل blur التقيل)
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(listOf(base.copy(alpha = 0.28f), Color.Transparent))))
        Row(Modifier.fillMaxSize().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            // البوستر + زر تشغيل زجاجي مدموج فيه
            Box(
                Modifier.fillMaxHeight().aspectRatio(2f / 3f).clip(RoundedCornerShape(16.dp))
                    .background(C.Card).border(1.dp, base.copy(alpha = 0.55f), RoundedCornerShape(16.dp))
            ) {
                AsyncImage(
                    model = ImageRequest.Builder(ctx).data(t.poster.ifBlank { null }).size(pw, ph)
                        .allowHardware(false).crossfade(false).build(),
                    contentDescription = t.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
                    onSuccess = { s ->
                        if (o.tint && !lite && HeroColor.cached(t.poster) == null) {
                            HeroColor.fromDrawable(t.poster, s.result.drawable)?.let { base = it }
                        }
                    }
                )
                Box(
                    Modifier.align(Alignment.BottomEnd).padding(8.dp).size(36.dp).clip(CircleShape)
                        .background(base.copy(alpha = 0.55f)).border(1.dp, Color(0x55FFFFFF), CircleShape),
                    contentAlignment = Alignment.Center
                ) { Icon(FIcons.Play, null, tint = C.GreenLight, modifier = Modifier.size(18.dp)) }
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.Center) {
                if (o.badges) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Pill(sectionLabel(t.section), bg = base.copy(alpha = 0.5f))
                        if (t.quality.isNotBlank()) Pill(t.quality)
                        if (isNew) NewPill()
                    }
                    Spacer(Modifier.height(8.dp))
                }
                Text(
                    t.name, fontSize = if (wide) 28.sp else 20.sp, fontWeight = FontWeight.Black,
                    maxLines = 2, overflow = TextOverflow.Ellipsis, color = Color.White
                )
                val meta = listOf(t.year.take(4), t.genre.split("،", ",").firstOrNull().orEmpty().trim(), if (t.isSeries) "مسلسل" else "فيلم")
                    .filter { it.isNotBlank() }.joinToString("  •  ")
                if (meta.isNotBlank()) Text(meta, fontSize = 12.sp, color = C.Muted, maxLines = 1, modifier = Modifier.padding(top = 4.dp))
                if (o.story && !lite && t.story.isNotBlank()) {
                    Text(
                        t.story, fontSize = 12.sp, color = C.Soft.copy(alpha = 0.85f), maxLines = if (wide) 3 else 2,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp)
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    // زر شفاف بلون البوستر، والأيقونة بلون الموقع
                    Row(
                        Modifier.height(38.dp).clip(RoundedCornerShape(14.dp))
                            .background(base.copy(alpha = 0.38f))
                            .border(1.dp, base.copy(alpha = 0.8f), RoundedCornerShape(14.dp))
                            .padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(FIcons.Play, null, tint = C.GreenLight, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("شاهد الآن", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    }
                    if (t.rating > 0) RatingCircle(t.rating, 34.dp)
                }
            }
        }
    }
}

// هيكل رمادي للشريحة أثناء تحميل البيانات (بدل مساحة فاضية على النت الضعيف)
@Composable
fun HeroSkeleton() {
    val si = rememberScreenInfo()
    Box(Modifier.fillMaxWidth().height(if (si.wide) 300.dp else 214.dp).clip(RoundedCornerShape(22.dp)).background(C.Card))
}
