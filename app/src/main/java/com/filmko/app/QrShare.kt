package com.filmko.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AColor
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.provider.MediaStore
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import java.net.URLEncoder
import kotlinx.coroutines.tasks.await
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder

// QR لكل منشور: رابط صفحة التحميل get.html?v=ID  → تثبيت التطبيق ثم فتح المنشور
// مكتبة ZXing (Apache-2.0) مجانية ومفتوحة المصدر
object Share {
    // الرابط الأساسي (القديم): لو مفيش دومين معتمد وشغال، الـ QR بيستخدمه زي ما هو
    fun baseSite(): String {
        val fromCfg = (Repo.appCfg.value["siteUrl"] as? String).orEmpty().trim().trimEnd('/')
        if (fromCfg.isNotBlank()) return fromCfg
        return try {
            Repo.appCtx.assets.open("site.txt").bufferedReader().use { it.readText() }.trim().trimEnd('/')
        } catch (e: Exception) { "" }
    }

    // الدومين المعتمد (لو متأكد إنه شغال) وإلا الرابط الأساسي. الـ QR القديم بيفضل شغال على رابطه القديم
    fun site(): String = Domains.activeBase() ?: baseSite()

    // الرابط بيحمل ID المنشور بس (مش بيانات)، ولو فيه بوستر https بنضيفه في ?p= عشان صفحة التحميل تعرضه
    fun postLink(id: String, poster: String = "", title: String = "", qn: Long = 0L): String {
        if (qn > 0L) return site().takeIf { it.isNotBlank() }?.let { "$it/$qn.jpg" }.orEmpty()
        val p = poster.trim()
        val extra = (if (p.startsWith("https://")) "&p=" + URLEncoder.encode(p, "UTF-8") else "") +
            (if (title.isNotBlank()) "&n=" + URLEncoder.encode(title.trim().take(80), "UTF-8") else "")
        return site().takeIf { it.isNotBlank() }?.let { "$it/?v=$id$extra" }.orEmpty()
    }

    // يرسم اللوجو مباشرة (من غير تحويلات وسيطة). أي فشل = null والـ QR يطلع من غير لوجو
    fun appLogo(ctx: Context): Bitmap? = try {
        val d = ContextCompat.getDrawable(ctx, R.drawable.ic_launcher)
        if (d == null) null else {
            val b = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
            val c = Canvas(b)
            d.setBounds(0, 0, 128, 128)
            d.draw(c)
            b
        }
    } catch (e: Throwable) { null }

    // تصحيح أخطاء H + لوجو بمساحة ≈5% فقط. آمن: أي خطأ/نقص ذاكرة يرجّع null بدل ما يوقف التطبيق
    fun qrBitmap(text: String, logo: Bitmap?, size: Int = 768): Bitmap? {
        val bmp = try {
            val hints = HashMap<EncodeHintType, Any>()
            hints[EncodeHintType.ERROR_CORRECTION] = ErrorCorrectionLevel.H
            hints[EncodeHintType.MARGIN] = 2
            hints[EncodeHintType.CHARACTER_SET] = "UTF-8"
            val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, hints)
            val w = m.width
            val h = m.height
            val px = IntArray(w * h)
            for (y in 0 until h) for (x in 0 until w) px[y * w + x] = if (m.get(x, y)) AColor.BLACK else AColor.WHITE
            Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
        } catch (e: Throwable) { return null }
        if (logo != null) try {
            val c = Canvas(bmp)
            val box = bmp.width * 0.22f
            val l = (bmp.width - box) / 2f
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = AColor.WHITE }
            c.drawRoundRect(RectF(l, l, l + box, l + box), box * .2f, box * .2f, p)
            val pad = box * .1f
            c.drawBitmap(logo, null, RectF(l + pad, l + pad, l + box - pad, l + box - pad), Paint(Paint.FILTER_BITMAP_FLAG))
        } catch (e: Throwable) { }
        return bmp
    }

    // حجم الـ QR في المشغل بالـ dp (من لوحة التحكم، الافتراضي 56)
    fun wmSize(): Int {
        val v = Repo.appCfg.value["qrSize"]
        val n = when (v) {
            is Number -> v.toInt()
            is String -> v.trim().toIntOrNull() ?: 0
            else -> 0
        }
        return if (n in 36..140) n else 56
    }

    // الجملة تحت الـ QR (تتغير من لوحة التحكم)
    fun caption(): String {
        val c = (Repo.appCfg.value["qrCaption"] as? String).orEmpty().trim()
        return if (c.isNotBlank()) c else "امسح وشاهد مجانًا"
    }

    // QR بهوية فيلمكو: بطاقة شبه شفافة + نقاط مدوّرة بألوان الشعار + اللوجو في النص + جملة جذابة تحته.
    // الكود نفسه داكن على فاتح (أأمن للمسح)، والبطاقة شفافة فمش بتغطي الفيديو. أي خطأ يرجّع null.
    fun brandedQr(text: String, logo: Bitmap?, caption: String, width: Int = 640, cardAlpha: Int = 215): Bitmap? {
        try {
            val hints = HashMap<EncodeHintType, Any>()
            hints[EncodeHintType.CHARACTER_SET] = "UTF-8"
            val m = Encoder.encode(text, ErrorCorrectionLevel.H, hints).matrix
            val n = m.width
            val w = width.toFloat()
            val capH = w * 0.2f
            val bmp = Bitmap.createBitmap(width, (w + capH).toInt(), Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)

            // البطاقة الشفافة
            val card = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = AColor.argb(cardAlpha, 255, 255, 255) }
            c.drawRoundRect(RectF(0f, 0f, w, w + capH), w * 0.09f, w * 0.09f, card)

            // منطقة الكود
            val pad = w * 0.07f
            val area = w - 2 * pad
            val cell = area / n
            val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(pad, pad, pad + area, pad + area, AColor.parseColor("#14092E"), AColor.parseColor("#5B21B6"), Shader.TileMode.CLAMP)
            }
            val hot = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(pad, pad, pad + area, pad + area, AColor.parseColor("#C2185B"), AColor.parseColor("#6D28D9"), Shader.TileMode.CLAMP)
            }
            val clear = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = AColor.WHITE }

            // منطقة اللوجو (بالوحدات) تتفرّغ من النقاط
            val logoCells = Math.max(5, (n * 0.2f).toInt() or 1)
            val lo = (n - logoCells) / 2
            val hi = lo + logoCells

            fun inFinder(x: Int, y: Int): Boolean =
                (x < 8 && y < 8) || (x >= n - 8 && y < 8) || (x < 8 && y >= n - 8)

            for (y in 0 until n) for (x in 0 until n) {
                if (m.get(x, y).toInt() != 1) continue
                if (inFinder(x, y)) continue
                if (logo != null && x in lo until hi && y in lo until hi) continue
                val l = pad + x * cell
                val t = pad + y * cell
                val g = cell * 0.06f
                c.drawRoundRect(RectF(l + g, t + g, l + cell - g, t + cell - g), cell * 0.38f, cell * 0.38f, ink)
            }

            // علامات الزوايا الثلاث: مربعات مدوّرة بلون الشعار
            fun finder(fx: Int, fy: Int) {
                val l = pad + fx * cell
                val t = pad + fy * cell
                c.drawRoundRect(RectF(l, t, l + 7 * cell, t + 7 * cell), cell * 2f, cell * 2f, hot)
                c.drawRoundRect(RectF(l + cell, t + cell, l + 6 * cell, t + 6 * cell), cell * 1.4f, cell * 1.4f, clear)
                c.drawRoundRect(RectF(l + 2 * cell, t + 2 * cell, l + 5 * cell, t + 5 * cell), cell * 1f, cell * 1f, hot)
            }
            finder(0, 0); finder(n - 7, 0); finder(0, n - 7)

            // اللوجو في النص
            if (logo != null) try {
                val lw = logoCells * cell
                val ll = pad + lo * cell
                val lt = pad + lo * cell
                c.drawRoundRect(RectF(ll, lt, ll + lw, lt + lw), lw * 0.22f, lw * 0.22f, clear)
                val ip = lw * 0.08f
                c.drawBitmap(logo, null, RectF(ll + ip, lt + ip, ll + lw - ip, lt + lw - ip), Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
            } catch (e: Throwable) { }

            // شريط الجملة
            val bh = capH * 0.66f
            val bl = pad
            val br = w - pad
            val bt = w + (capH - bh) / 2f - w * 0.012f
            val pill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(bl, bt, br, bt, AColor.parseColor("#FF3D6E"), AColor.parseColor("#7A5CFF"), Shader.TileMode.CLAMP)
            }
            c.drawRoundRect(RectF(bl, bt, br, bt + bh), bh / 2f, bh / 2f, pill)
            val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = AColor.WHITE
                typeface = Typeface.DEFAULT_BOLD
                textAlign = Paint.Align.CENTER
                textSize = bh * 0.52f
            }
            val maxW = (br - bl) * 0.9f
            val tw = tp.measureText(caption)
            if (tw > maxW) tp.textSize = tp.textSize * maxW / tw
            val fm = tp.fontMetrics
            c.drawText(caption, (bl + br) / 2f, bt + bh / 2f - (fm.ascent + fm.descent) / 2f, tp)
            return bmp
        } catch (e: Throwable) { return null }
    }

    private fun kufiFace(ctx: Context, black: Boolean): Typeface = try {
        androidx.core.content.res.ResourcesCompat.getFont(ctx, if (black) R.font.kufi_black else R.font.kufi_bold) ?: Typeface.DEFAULT_BOLD
    } catch (e: Throwable) { Typeface.DEFAULT_BOLD }

    // رقم قصير للفيلم (qn): لو مفيش، ناخده من عدّاد واحد في معاملة ذرّية.
    // قبل كده كان "أكبر رقم موجود + 1" على الجهاز: جهازين بياخدوا نفس الرقم في نفس اللحظة
    // لو حصلوا في نفس الوقت، والرقم بيتكرر والـ QR بيشاور على الفيلم الغلط.
    // رقم قصير للفيلم: حقل no هو المصدر الوحيد (اللي بيحطه خط النشر)، وqn القديم بيتثبت في no.
    // لو مفيش أي رقم، ناخده من عدّاد واحد في معاملة ذرّية عشان جهازين ما ياخدوش نفس الرقم.
    suspend fun ensureQn(id: String): Long {
        val titles = Repo.db.collection("titles")
        val ref = titles.document(id)
        val doc = ref.get().await()
        val no = (doc.get("no") as? Number)?.toLong() ?: 0L
        if (no > 0L) return no
        val qn = (doc.get("qn") as? Number)?.toLong() ?: 0L
        if (qn > 0L) {
            runCatching { ref.update("no", qn).await() }
            return qn
        }
        val ctr = Repo.db.collection("hub").document("qrno")
        // البذرة بره المعاملة: القراءة جوه المعاملة لازم تكون من tx بس
        if (!ctr.get().await().exists()) {
            val top = titles.orderBy("qn", com.google.firebase.firestore.Query.Direction.DESCENDING).limit(1).get().await()
            val topNo = titles.orderBy("no", com.google.firebase.firestore.Query.Direction.DESCENDING).limit(1).get().await()
            val a = top.documents.firstOrNull()?.let { (it.get("qn") as? Number)?.toLong() } ?: 0L
            val b = topNo.documents.firstOrNull()?.let { (it.get("no") as? Number)?.toLong() } ?: 0L
            val max = if (a > b) a else b
            runCatching { ctr.set(mapOf("last" to max), com.google.firebase.firestore.SetOptions.merge()).await() }
        }
        return Repo.db.runTransaction { tx ->
            val d = tx.get(ref)
            val mine = (d.get("no") as? Number)?.toLong() ?: (d.get("qn") as? Number)?.toLong() ?: 0L
            if (mine > 0L) mine else {
                val last = (tx.get(ctr).get("last") as? Number)?.toLong() ?: 0L
                val next = last + 1L
                tx.set(ctr, mapOf("last" to next))
                tx.update(ref, "no", next)
                next
            }
        }.await()
    }

    // QR نظيف للطباعة والريلز: مربعات سوداء، تصحيح أخطاء M، هامش 4 وحدات، من غير تدرج ولا لوجو.
    // opaque=false => خلفية شفافة تمامًا (للخلفيات الفاتحة بس). name=null => الزرار بس (للعلامة فوق الفيديو).
    fun cleanQr(ctx: Context, text: String, caption: String, name: String?, opaque: Boolean, width: Int = 1200): Bitmap? {
        try {
            val hints = HashMap<EncodeHintType, Any>()
            hints[EncodeHintType.CHARACTER_SET] = "UTF-8"
            val m = Encoder.encode(text, ErrorCorrectionLevel.M, hints).matrix
            val n = m.width
            val W = width.toFloat()
            val pad = W * 0.06f
            val cell = Math.max(1, ((W - 2 * pad) / (n + 8)).toInt()).toFloat()
            val qs = cell * (n + 8)
            val bold = kufiFace(ctx, false)
            val black = kufiFace(ctx, true)
            val maxW = W - 2 * pad - 40f
            // اسم الفيلم: يصغّر ويلف على سطرين
            var nameLines = emptyList<String>()
            var nameSize = W * 0.077f
            val np = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = black; textAlign = Paint.Align.CENTER }
            if (!name.isNullOrBlank()) {
                fun wrap(sz: Float): List<String> {
                    np.textSize = sz
                    val ls = ArrayList<String>(); var cur = ""
                    for (w in name.trim().split(Regex("\\s+"))) {
                        val tr = if (cur.isEmpty()) w else "$cur $w"
                        if (np.measureText(tr) > maxW && cur.isNotEmpty()) { ls.add(cur); cur = w } else cur = tr
                    }
                    ls.add(cur); return ls
                }
                nameLines = wrap(nameSize)
                while ((nameLines.size > 2 || nameLines.any { np.measureText(it) > maxW }) && nameSize > W * 0.037f) {
                    nameSize -= W * 0.0033f; nameLines = wrap(nameSize)
                }
                np.textSize = nameSize
            }
            val smallSize = W * 0.037f
            val pillH = W * 0.08f
            val pillW = W * 0.53f
            val head = if (nameLines.isEmpty()) 0f else smallSize * 1.5f + nameLines.size * nameSize * 1.35f
            val H = pad + qs + W * 0.01f + head + W * 0.03f + pillH + pad
            val bmp = Bitmap.createBitmap(width, Math.ceil(H.toDouble()).toInt(), Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            if (opaque) c.drawColor(AColor.WHITE)
            val ink = Paint().apply { color = AColor.BLACK; isAntiAlias = false }
            val ox = (W - qs) / 2f + 4 * cell
            val oy = pad + 4 * cell
            for (y in 0 until n) for (x in 0 until n) {
                if (m.get(x, y).toInt() == 1) c.drawRect(ox + x * cell, oy + y * cell, ox + (x + 1) * cell, oy + (y + 1) * cell, ink)
            }
            var y = pad + qs + W * 0.01f
            if (nameLines.isNotEmpty()) {
                val sp = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = bold; textAlign = Paint.Align.CENTER; color = AColor.parseColor("#555555"); textSize = smallSize }
                y += smallSize * 1.1f
                c.drawText("لمشاهدة وتحميل فيلم", W / 2f, y, sp)
                np.color = AColor.BLACK
                y += nameSize * 1.1f
                for ((i, l) in nameLines.withIndex()) c.drawText(l, W / 2f, y + i * nameSize * 1.35f, np)
                y += (nameLines.size - 1) * nameSize * 1.35f + smallSize * 0.4f
            }
            y += W * 0.03f
            val pill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = AColor.BLACK }
            val pl = (W - pillW) / 2f
            c.drawRoundRect(RectF(pl, y, pl + pillW, y + pillH), pillH / 2f, pillH / 2f, pill)
            val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = AColor.WHITE; typeface = bold; textAlign = Paint.Align.CENTER; textSize = pillH * 0.5f }
            val tw = tp.measureText(caption)
            if (tw > pillW * 0.9f) tp.textSize = tp.textSize * pillW * 0.9f / tw
            val fm = tp.fontMetrics
            c.drawText(caption, W / 2f, y + pillH / 2f - (fm.ascent + fm.descent) / 2f, tp)
            return bmp
        } catch (e: Throwable) { return null }
    }

    fun copy(ctx: Context, text: String) {
        (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
            .setPrimaryClip(ClipData.newPlainText("filmko", text))
        ctx.toast("تم نسخ الرابط")
    }

    fun saveToGallery(ctx: Context, bmp: Bitmap, name: String) {
        saveToGallery(ctx, bmp, name, "")
    }

    fun saveToGallery(ctx: Context, bmp: Bitmap, name: String, suffix: String) {
        try {
            val v = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "filmko-$name$suffix.png")
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                if (Build.VERSION.SDK_INT >= 29) put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Filmko")
            }
            val uri = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v)
            if (uri == null) { ctx.toast("تعذر الحفظ"); return }
            ctx.contentResolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            ctx.toast("تم حفظ الـ QR في المعرض")
        } catch (e: Throwable) { ctx.toast("تعذر الحفظ") }
    }
}

// نافذة QR لمنشور: تُفتح من لوحة الإدارة
@Composable
fun QrDialog(t: Title, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var qn by remember(t.id) { mutableStateOf(t.qn) }
    var failed by remember(t.id) { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(t.id) {
        if (qn <= 0L) {
            try { qn = Share.ensureQn(t.id) } catch (e: Throwable) { failed = true }
        }
    }
    val link = remember(t.id, qn, failed, t.poster, t.name, Share.site()) {
        if (qn > 0L) Share.postLink(t.id, qn = qn) else if (failed) Share.postLink(t.id, t.poster, t.name) else ""
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(t.name, maxLines = 1) },
        text = {
            if (Share.site().isBlank()) {
                Text("رابط صفحة التحميل غير مضبوط بعد. من لوحة الإدارة ← المحتوى ← QR ← الصفحة والتحميل: اكتب رابط الصفحة.")
            } else if (link.isBlank()) {
                Text("جاري تجهيز الرابط القصير…")
            } else {
                val cap = Share.caption()
                val bmp = remember(link) { Share.cleanQr(ctx, link, cap, t.name, true, 1024) }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    if (bmp != null) Image(bmp.asImageBitmap(), "QR", Modifier.fillMaxWidth(.85f).aspectRatio(bmp.width.toFloat() / bmp.height.toFloat()))
                    else Text("تعذّر رسم الـ QR على هذا الجهاز. انسخ الرابط واستخدمه.", color = C.Red, fontSize = 12.sp)
                    Spacer(Modifier.height(8.dp))
                    Text(link, fontSize = 12.sp, color = C.Muted)
                    if (failed) {
                        Spacer(Modifier.height(6.dp))
                        Text("⚠ تعذّر تعيين رقم قصير (لازم دخول الإدارة). ده الرابط الطويل.", color = C.Red, fontSize = 12.sp)
                    }
                    if (t.qrOff || Ctl.qrOff) {
                        Spacer(Modifier.height(6.dp))
                        Text("⚠ الـ QR موقوف حاليًا من لوحة التحكم", color = C.Red, fontSize = 12.sp)
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { Share.copy(ctx, link) }) { Text("نسخ الرابط") }
                        OutlinedButton(onClick = {
                            Share.cleanQr(ctx, link, cap, t.name, false, 1200)?.let { Share.saveToGallery(ctx, it, if (qn > 0L) "qr-$qn" else t.id, "-transparent") }
                        }) { Text("PNG شفاف") }
                        OutlinedButton(onClick = {
                            Share.cleanQr(ctx, link, cap, t.name, true, 1200)?.let { Share.saveToGallery(ctx, it, if (qn > 0L) "qr-$qn" else t.id, "-white") }
                        }) { Text("PNG أبيض") }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text("الشفاف للخلفيات الفاتحة بس. الأبيض آمن على أي فيديو.", fontSize = 11.sp, color = C.Muted)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("إغلاق") } }
    )
}

// QR بهوية فيلمكو فوق الفيديو: بطاقة شبه شفافة + جملة جذابة. أي تصوير للشاشة يحمل الكود، والكود يفتح التثبيت ثم نفس الفيلم
@Composable
fun PlayerWatermark(titleId: String, modifier: Modifier = Modifier, sizeDp: Int = Share.wmSize(), qn: Long = 0L) {
    val ctx = LocalContext.current
    val link = remember(titleId, qn, Share.site()) { Share.postLink(titleId, qn = qn) }
    if (link.isBlank()) return
    val bmp = remember(titleId) {
        Share.cleanQr(ctx, link, Share.caption(), null, true, 520) ?: Share.qrBitmap(link, Share.appLogo(ctx), 400)
    } ?: return
    Box(modifier.padding(8.dp)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Image(bmp.asImageBitmap(), null, Modifier.width(sizeDp.dp).aspectRatio(bmp.width.toFloat() / bmp.height.toFloat()))
        }
    }
}
