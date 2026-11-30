package com.filmko.app

import android.content.ContentUris
import android.content.Intent
import android.provider.MediaStore
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private data class DlItem(val id: Long, val name: String, val size: Long, val mime: String)

/** قائمة التحميلات: الملفات اللي التطبيق نفسه نزّلها على الجهاز */
@Composable
fun DownloadsScreen(nav: Nav) {
    val ctx = LocalContext.current
    var list by remember { mutableStateOf<List<DlItem>>(emptyList()) }
    var tick by remember { mutableStateOf(0) }
    LaunchedEffect(tick) {
        list = try {
            val out = ArrayList<DlItem>()
            val proj = arrayOf(MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME, MediaStore.Downloads.SIZE, MediaStore.Downloads.MIME_TYPE)
            ctx.contentResolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, proj, MediaStore.Downloads.OWNER_PACKAGE_NAME + "=?", arrayOf(ctx.packageName), MediaStore.Downloads.DATE_ADDED + " DESC")?.use { c ->
                while (c.moveToNext()) out.add(DlItem(c.getLong(0), c.getString(1).orEmpty(), c.getLong(2), c.getString(3).orEmpty()))
            }
            out.filter { it.mime.startsWith("video") || it.name.endsWith(".mp4") || it.name.endsWith(".mkv") }
        } catch (_: Throwable) { emptyList() }
    }
    Column(Modifier.fillMaxSize().background(D.Bg).padding(16.dp)) {
        Text("التحميلات", color = D.Text, fontWeight = FontWeight.Black, fontSize = 26.sp, modifier = Modifier.padding(top = 18.dp, bottom = 12.dp))
        if (list.isEmpty()) Text("لسه مفيش تحميلات. ابدأ تحميل من صفحة أي فيلم.", color = D.Dim, fontSize = 14.sp)
        LazyColumn(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
            items(list, key = { it.id }) { d ->
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(D.Card).clickable {
                    try {
                        val u = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, d.id)
                        ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(u, d.mime.ifBlank { "video/*" }).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
                    } catch (_: Exception) { ctx.toast("مفيش مشغّل مناسب") }
                }.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(d.name, color = D.Text, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1)
                        Text((d.size / 1_048_576).toString() + " MB", color = D.Dim, fontSize = 12.sp)
                    }
                    TextButton(onClick = {
                        try { ctx.contentResolver.delete(ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, d.id), null, null); tick++ } catch (_: Exception) { ctx.toast("تعذر الحذف") }
                    }) { Text("حذف", color = C.Red) }
                }
            }
        }
    }
}
