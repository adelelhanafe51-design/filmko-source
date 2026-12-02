package com.filmko.app

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

/**
 * مفاتيح المزودين المضافة من اللوحة.
 *
 * المسار: provider_creds/<provider> — وثيقة واحدة لكل مزود.
 *   - الحقول الظاهرة: provider (اسم المزود)، name (الاسم اللي بيتعرض)، at (وقت الحفظ).
 *   - المفتاح نفسه في _c بس، بنفس ختم باقي المستودع: "1.1." + base64url(iv12 + ciphertext + tag16)،
 *     AES-256-GCM، والـ AAD هو مسار الوثيقة "provider_creds/<provider>".
 *   - القراءة من التطبيق ممنوعة بالتصميم: مفيش أي دالة بترجّع المفتاح للواجهة، ومفيش زرار إظهار.
 *     السيرفر هو اللي بيفك الختم وقت التشغيل (provider_creds.py).
 *   - الحفظ على مزود موجود بيستبدل مفتاحه، فلازم تأكيد صريح الأول، والفشل بيظهر بصراحة.
 */
object ProvCreds {
    private const val COL = "provider_creds"

    /** المزودين اللي السيرفر عنده محول ليهم فعلًا؛ غيرهم بيتحفظ وبيبان، بس السيرفر بيتخطاه. */
    val KNOWN = listOf(
        "pixeldrain" to "Pixeldrain",
        "hf" to "Hugging Face",
        "kdrive" to "KDrive",
        "pcloud" to "pCloud",
        "cloudinary" to "Cloudinary",
        "telegram" to "Telegram"
    )

    data class Cred(val provider: String, val name: String, val at: Long)
    sealed class Save {
        data object Ok : Save()
        data object NeedConfirm : Save()
        data class Failed(val why: String) : Save()
    }

    fun docPath(provider: String) = "$COL/$provider"

    /** اللي متحفظ دلوقتي: الاسم والوقت بس. مفيش مفتاح هنا ولا في أي مكان في الواجهة. */
    suspend fun all(): List<Cred> = try {
        Repo.db.collection(COL).get().await().documents.map { d ->
            Cred(
                provider = d.id,
                name = (d.getString("name") ?: d.id),
                at = (d.getLong("at") ?: 0L)
            )
        }.sortedBy { it.provider }
    } catch (_: Throwable) { emptyList() }

    suspend fun exists(provider: String): Boolean = try {
        Repo.db.collection(COL).document(provider).get().await().exists()
    } catch (_: Throwable) { false }

    private fun badProvider(p: String) = !Regex("^[a-z0-9][a-z0-9_-]{1,30}$").matches(p)

    /**
     * يحفظ مفتاح مزود. replace=false بيرجع NeedConfirm لو فيه مفتاح متحفظ بالفعل،
     * عشان الواجهة تسأل قبل ما تستبدله.
     */
    suspend fun save(provider: String, label: String, key: String, base: String, replace: Boolean): Save {
        val p = provider.trim().lowercase()
        val nm = label.trim().ifBlank { p }
        val b = base.trim()
        val k = key.trim()
        if (badProvider(p)) return Save.Failed("اسم المزود لازم حروف إنجليزي صغيرة وأرقام وشرطة بس")
        if (k.isBlank()) return Save.Failed("المفتاح فاضي")
        if (!(b.startsWith("https://") || b.startsWith("http://")) || b.contains(' '))
            return Save.Failed("الرابط الأساسي لازم يبدأ بـ https:// وبدون مسافات")
        val had = exists(p)
        if (had && !replace) return Save.NeedConfirm
        val at = System.currentTimeMillis()
        val path = docPath(p)
        val sealed = Seal.seal(path, mapOf("key" to k, "base" to b, "name" to nm, "at" to at))
            ?: return Save.Failed("مفتاح الختم مش موجود في البيلد ده — المفتاح ما اتسجلش")
        val doc = mapOf("provider" to p, "name" to nm, "at" to at, "_c" to sealed)
        return try {
            Repo.db.collection(COL).document(p).set(doc).await()
            // قراءة بعد الكتابة: لازم الختم اللي كتبناه هو اللي اتخزن، ومفيش مفتاح مكشوف في الوثيقة
            val back = Repo.db.collection(COL).document(p).get().await()
            val okSeal = back.getString("_c") == sealed
            val okProv = back.getString("provider") == p
            val leaked = back.contains("key") || back.contains("cred") || back.contains("token")
            when {
                !back.exists() -> Save.Failed("الحفظ فشل — الوثيقة مش موجودة بعد الكتابة")
                !okSeal -> Save.Failed("الحفظ فشل — الختم اللي اتخزن مش اللي كتبناه")
                !okProv -> Save.Failed("الحفظ فشل — اسم المزود مش مطابق بعد الكتابة")
                leaked -> Save.Failed("الحفظ فشل — فيه حقل مفتوح مكانش المفروض يتكتب")
                else -> Save.Ok
            }
        } catch (e: Throwable) {
            Save.Failed("الحفظ فشل: " + friendlyErr(e))
        }
    }
}

// ======================= واجهة إضافة مفتاح مزود =======================

@Composable
fun ProvCredsCard() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var saved by remember { mutableStateOf<List<ProvCreds.Cred>>(emptyList()) }
    var prov by remember { mutableStateOf(ProvCreds.KNOWN.first().first) }
    var other by remember { mutableStateOf("") }
    var label by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var base by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    var okMsg by remember { mutableStateOf(false) }
    var askReplace by remember { mutableStateOf(false) }
    var reload by remember { mutableStateOf(0) }

    LaunchedEffect(reload) { saved = ProvCreds.all() }

    fun target() = if (other.isBlank()) prov else other.trim().lowercase()

    fun run(replace: Boolean) {
        if (busy) return
        busy = true; msg = ""; okMsg = false
        scope.launch {
            when (val r = ProvCreds.save(target(), label, key, base, replace)) {
                is ProvCreds.Save.Ok -> {
                    msg = "اتحفظ — المفتاح متخزن مختوم، ومش بيتعرض تاني من هنا"
                    okMsg = true; key = ""; label = ""; reload++
                }
                is ProvCreds.Save.NeedConfirm -> askReplace = true
                is ProvCreds.Save.Failed -> { msg = r.why; okMsg = false }
            }
            busy = false
        }
    }

    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(C.Card).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text("إضافة مفتاح مزود", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = C.Soft)
        Text(
            "المفتاح بيتخزن مختوم في provider_creds، والسيرفر بس هو اللي بيفتحه. التطبيق مابيعرضوش تاني بعد الحفظ.",
            fontSize = 11.sp, color = C.Muted
        )
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ProvCreds.KNOWN.forEach { (k, l) ->
                FilterChip(selected = other.isBlank() && prov == k, onClick = { prov = k; other = "" }, label = { Text(l, fontSize = 12.sp) })
            }
        }
        OutlinedTextField(value = other, onValueChange = { other = it }, label = { Text("مزود تاني (اختياري)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = label, onValueChange = { label = it }, label = { Text("الاسم اللي يبان (اختياري)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(
            value = key, onValueChange = { key = it }, label = { Text("المفتاح") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = base, onValueChange = { base = it }, label = { Text("الرابط الأساسي https://…") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth()
        )
        Button(onClick = { run(false) }, enabled = !busy) {
            Text(if (busy) "بيحفظ…" else "حفظ المفتاح")
        }
        if (msg.isNotBlank()) Text(msg, fontSize = 12.sp, color = if (okMsg) C.Soft else C.Red)
        if (saved.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text("المفاتيح المحفوظة", fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = C.Soft)
            saved.forEach { c ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(c.provider, fontSize = 12.sp, color = C.Soft, modifier = Modifier.weight(1f))
                    Text(c.name, fontSize = 12.sp, color = C.Muted, modifier = Modifier.weight(1f))
                    Text(
                        if (c.at > 0) android.text.format.DateFormat.format("yyyy-MM-dd HH:mm", c.at).toString() else "—",
                        fontSize = 11.sp, color = C.Muted
                    )
                }
            }
        }
    }

    if (askReplace) AlertDialog(
        onDismissRequest = { askReplace = false },
        title = { Text("المزود ده له مفتاح محفوظ") },
        text = { Text("الحفظ هيستبدل المفتاح المحفوظ لـ " + target() + " باللي كتبته. باقي الإعدادات مش هتتغير.") },
        confirmButton = { TextButton(onClick = { askReplace = false; run(true) }) { Text("استبدل") } },
        dismissButton = { TextButton(onClick = { askReplace = false }) { Text("إلغاء") } }
    )
}
