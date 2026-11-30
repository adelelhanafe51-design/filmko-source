package com.filmko.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject
import java.io.File
import java.util.Date
import java.util.Locale

// سجل التغييرات: كل تغيير بيتكتب سطر جديد في ملف واحد، ومبيتعدّلش ولا بيتمسح.
// ممنوع يتسجل فيه أي توكن أو باسورد أو مفتاح؛ بنسجل الأسماء والعمليات بس.
object ChangeLog {
    private val lock = Any()
    private fun file(): File = File(Repo.appCtx.filesDir, "change_log.jsonl")

    fun add(area: String, action: String, detail: String) {
        val line = JSONObject()
            .put("at", System.currentTimeMillis())
            .put("area", area)
            .put("action", action)
            .put("detail", detail)
            .toString()
        synchronized(lock) {
            try { file().appendText(line + "\n", Charsets.UTF_8) } catch (_: Exception) { }
        }
    }

    // آخر N سطر، الأحدث الأول. بنقرا آخر 512KB بس من الملف عشان يفضل سريع مهما كبر السجل (الملف نفسه مبيتقصّش)
    fun read(limit: Int = 300): List<JSONObject> = synchronized(lock) {
        try {
            val f = file()
            if (!f.exists()) {
                emptyList<JSONObject>()
            } else {
                val len = f.length()
                val max = 512L * 1024L
                val text = if (len <= max) f.readText(Charsets.UTF_8) else java.io.RandomAccessFile(f, "r").use { raf ->
                    raf.seek(len - max)
                    val b = ByteArray(max.toInt())
                    raf.readFully(b)
                    String(b, Charsets.UTF_8).substringAfter('\n')
                }
                text.lineSequence().filter { it.isNotBlank() }.toList()
                    .takeLast(limit).reversed()
                    .mapNotNull { try { JSONObject(it) } catch (_: Exception) { null } }
            }
        } catch (_: Exception) { emptyList<JSONObject>() }
    }
}

@Composable
fun ChangeLogScreen() {
    var rows by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var tick by remember { mutableStateOf(0) }
    var q by remember { mutableStateOf("") }
    val fmt = remember { java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US) }
    LaunchedEffect(tick) {
        loading = true
        rows = withContext(Dispatchers.IO) { ChangeLog.read(600) }
        loading = false
    }
    val shown = remember(rows, q) {
        val k = q.trim()
        if (k.isEmpty()) rows else rows.filter { (it.optString("area") + " " + it.optString("action") + " " + it.optString("detail")).contains(k, true) }
    }
    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("السجل الكامل", fontWeight = FontWeight.Bold, fontSize = 16.sp)
        Text("كل تغيير وكل تبديل تلقائي بالوقت والتفاصيل. بيتضاف بس ومبيتعدّلش ولا بيتمسح. آخر 600 سطر، الأحدث فوق. (مفيش توكنات ولا باسوردات)", color = C.Muted, fontSize = 12.sp)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Field("بحث في السجل", q, { q = it }, Modifier.weight(1f))
            GhostButton("تحديث", { tick++ }, h = 56.dp)
        }
        if (loading) Text("جاري التحميل…", color = C.Muted, fontSize = 12.sp)
        else if (shown.isEmpty()) Text("مفيش سجلات مطابقة.", color = C.Muted)
        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(shown) { r ->
                Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                    Text(
                        fmt.format(Date(r.optLong("at"))) + "  •  " + r.optString("area") + "  •  " + r.optString("action"),
                        fontWeight = FontWeight.SemiBold, fontSize = 12.sp
                    )
                    Text(r.optString("detail"), color = C.Muted, fontSize = 12.sp)
                }
            }
        }
    }
}
