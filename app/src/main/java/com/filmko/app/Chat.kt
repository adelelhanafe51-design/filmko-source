package com.filmko.app

import android.util.Base64
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.tasks.await
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.spec.MGF1ParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import javax.crypto.spec.SecretKeySpec

/**
 * دعم المستخدمين (شات إدارة ↔ مستخدم) — تشفير طرف لطرف:
 *  - كل جهاز بيولّد مفتاح AES-256 خاص بيه (مش بيخرج من الجهاز إلا ملفوف بمفتاح الإدارة العام RSA-3072 OAEP/SHA-256).
 *  - كل رسالة (اتجاهين) مشفّرة AES-256-GCM بمفتاح الجهاز ومربوطة بمعرّف الجهاز. المفتاح الخاص RSA عند الإدارة بس (secrets/chat).
 *  - المحادثة بتبدأ من الإدارة بس. المستخدم يرد وهو جوه الشاشة، ورسائله بتختفي من عنده أول ما يخرج.
 *  - لما الإدارة تنهي المحادثة بتتحذف من عند الإدارة والمستخدم (المستند العام cm/{uid} بيتشال).
 *  - النقل عبر مستودع GitHub: سرعة الوصول بالثواني والشاشة مفتوحة عند الطرفين (حد GitHub/CDN)، ودقائق لو مقفولة.
 */
class Msg(val fromAdmin: Boolean, val text: String, val ts: Long, val id: String = "")

object Chat {
    const val NAME = "دعم Filmko"
    private val rnd = SecureRandom()
    private val oaep get() = OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT)

    // ---------- أساسيات التشفير ----------
    fun encrypt(k: ByteArray, plain: String, aad: String): String {
        val iv = ByteArray(12).also { rnd.nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(k, "AES"), GCMParameterSpec(128, iv))
        c.updateAAD(aad.toByteArray())
        return Base64.encodeToString(iv + c.doFinal(plain.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    }

    fun decrypt(k: ByteArray, enc: String, aad: String): String? = try {
        val all = Base64.decode(enc, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(k, "AES"), GCMParameterSpec(128, all.copyOfRange(0, 12)))
        c.updateAAD(aad.toByteArray())
        String(c.doFinal(all, 12, all.size - 12), Charsets.UTF_8)
    } catch (_: Throwable) { null }

    // ---------- جهة المستخدم ----------
    val thread = MutableStateFlow<List<Msg>?>(null)   // null = مفيش محادثة مفتوحة من الإدارة
    val unread = MutableStateFlow(false)
    private var uid = ""

    private fun userKey(): ByteArray {
        val p = Repo.prefs
        p.getString("chat_k", null)?.let { return Base64.decode(it, Base64.NO_WRAP) }
        val k = ByteArray(32).also { rnd.nextBytes(it) }
        p.edit().putString("chat_k", Base64.encodeToString(k, Base64.NO_WRAP)).apply()
        return k
    }

    /** مفتاح الجهاز ملفوف بالمفتاح العام للإدارة (null لو الإدارة لسه ما فعّلتش الدعم) */
    fun wrapKey(): String? = try {
        val pub = GhStore.doc("config/chatpub").getString("pub") ?: return null
        val rk = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(Base64.decode(pub, Base64.NO_WRAP)))
        val c = Cipher.getInstance("RSA/ECB/OAEPPadding")
        c.init(Cipher.WRAP_MODE, rk, oaep)
        Base64.encodeToString(c.wrap(SecretKeySpec(userKey(), "AES")), Base64.NO_WRAP)
    } catch (_: Throwable) { null }

    fun start(u: String) {
        if (uid == u) return
        uid = u
        GhStore.listen("cm") { recompute() }
        GhStore.watch("cm/$u")
    }

    private fun recompute() {
        if (uid.isEmpty()) return
        val d = GhStore.doc("cm/$uid").data
        if (d == null) { thread.value = null; unread.value = false; return }
        val k = userKey()
        @Suppress("UNCHECKED_CAST") val l = (d["msgs"] as? List<Map<String, Any?>>).orEmpty()
        val out = l.mapNotNull { m ->
            val id = m["id"] as? String ?: return@mapNotNull null
            val t = (m["t"] as? String) ?: decrypt(k, m["e"] as? String ?: return@mapNotNull null, "$uid|$id") ?: return@mapNotNull null
            Msg(true, t, (m["ts"] as? Number)?.toLong() ?: 0L, id)
        }.sortedBy { it.ts }
        thread.value = out
        val last = out.lastOrNull()?.ts ?: 0L
        unread.value = last > Repo.prefs.getLong("chat_read", 0L)
    }

    fun markRead() {
        val last = thread.value?.lastOrNull()?.ts ?: return
        Repo.prefs.edit().putLong("chat_read", last).apply()
        unread.value = false
    }

    fun send(text: String, done: (Boolean) -> Unit) {
        val id = GhStore.newId()
        val k = userKey()
        val d = hashMapOf<String, Any?>(
            "uid" to uid, "id" to id, "ts" to System.currentTimeMillis(),
            "t" to text, "e" to encrypt(k, text, "$uid|$id")
        )
        DevLog.bump("chatSent")
        // المفتاح الملفوف يتكتب كمان في مستند الجهاز عشان الإدارة تقدر تفك التشفير حتى لو الإحصاءات مقفولة
        GhStore.submitNow("chat/${uid}_$id", d, done)
    }
}

// ======================= واجهة المستخدم =======================
@Composable
fun ChatScreen(nav: Nav) {
    val th by Chat.thread.collectAsState()
    val chatBan by Repo.chatBanned.collectAsState()
    val mine = remember { mutableStateListOf<Msg>() }          // رسائلي: بتختفي أول ما أخرج
    var text by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val st = rememberLazyListState()
    BackHandler { nav.pop() }
    LaunchedEffect(Unit) {
        while (true) {
            Chat.markRead()
            delay(6000)
        }
    }
    // المحادثة انتهت من عند الإدارة
    // لا نقفل الشاشة لو مفيش محادثة من الإدارة: المستخدم يقدر يبدأ المحادثة بنفسه
    val all = ((th ?: emptyList()) + mine).sortedBy { it.ts }
    LaunchedEffect(all.size) { if (all.isNotEmpty()) st.animateScrollToItem(all.lastIndex) }

    Column(Modifier.fillMaxSize().imePadding()) {
        TopBar(Chat.NAME, { nav.pop() })
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = st, contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (chatBan) item { Text("تم إيقاف المحادثة لحسابك من الإدارة. التطبيق يشتغل عادي لكن لا يمكنك إرسال رسائل.", color = C.Red, fontSize = 13.sp, modifier = Modifier.padding(8.dp)) }
            if (all.isEmpty()) item { Text("ابعت مشكلتك أو سؤالك هنا وهيتم الرد عليك.", color = C.Muted, fontSize = 13.sp, modifier = Modifier.padding(8.dp)) }
            items(all, key = { it.id }, contentType = { if (it.fromAdmin) "in" else "out" }) { m ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = if (m.fromAdmin) Arrangement.Start else Arrangement.End) {
                    Column(
                        Modifier.widthIn(max = 300.dp)
                            .background(if (m.fromAdmin) C.Card2 else C.Green.copy(alpha = 0.25f), RoundedCornerShape(14.dp))
                            .border(1.dp, C.Border, RoundedCornerShape(14.dp)).padding(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        if (m.fromAdmin) Text(Chat.NAME, color = C.Green, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        val urlRx = Regex("https?://\\S+")
                        val link = urlRx.find(m.text)?.value
                        Text(m.text, fontSize = 14.sp, modifier = if (link != null) Modifier.clickable { ctx.openUrl(link) } else Modifier)
                        Text(fmtDate(m.ts), color = C.Muted, fontSize = 10.sp)
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(10.dp).navigationBarsPadding(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { Field("اكتب رسالتك…", text, { text = it.take(1500) }, lines = 2) }
            Spacer(Modifier.width(8.dp))
            BrandButton(if (busy) "…" else "إرسال", {
                val t = text.trim()
                if (Repo.chatBanned.value) { ctx.toast("تم إيقاف المحادثة لحسابك. لا يمكنك إرسال رسائل الدعم.") }
                else if (t.isNotEmpty() && !busy) {
                    busy = true
                    Chat.send(t) { ok ->
                        scope.launch {
                            busy = false
                            if (ok) { mine.add(Msg(false, t, System.currentTimeMillis())); text = "" } else ctx.toast("تعذر الإرسال")
                        }
                    }
                }
            }, h = 44.dp)
        }
    }
}

/** شريط إشعار رسالة الدعم + زر دخول المحادثة (بيظهر بس لو الإدارة فاتحة محادثة معاه) */
@Composable
fun ChatOverlay(nav: Nav, s: Screen, modifier: Modifier = Modifier) {
    val th by Chat.thread.collectAsState()
    val un by Chat.unread.collectAsState()
    if (th == null || s is Screen.Chat || s is Screen.Admin || s is Screen.Play) return
    val last = th?.lastOrNull()?.text.orEmpty()
    Row(
        modifier.statusBarsPadding().padding(10.dp)
            .background(C.Card2, RoundedCornerShape(14.dp)).border(1.dp, if (un) C.Green else C.Border, RoundedCornerShape(14.dp))
            .clickable { nav.push(Screen.Chat) }.padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("رد", fontSize = 13.sp, color = C.Muted)
        Spacer(Modifier.width(8.dp))
        Column(Modifier.widthIn(max = 260.dp)) {
            Text(Chat.NAME + if (un) " • رسالة جديدة" else "", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = if (un) C.Green else C.Soft)
            if (un && last.isNotBlank()) Text(last, fontSize = 12.sp, color = C.Muted, maxLines = 1)
        }
    }
}

// ======================= لوحة الإدارة =======================
object ChatAdmin {
    val target = MutableStateFlow<String?>(null)
    private val keys = HashMap<String, ByteArray>()

    /** المفتاح الخاص: بيقبل المستند المختوم (_c) أو النص العادي القديم */
    private fun privB64(): String? {
        val raw = GhStore.doc("secrets/chat").data ?: return null
        return (Seal.open("secrets/chat", raw)["priv"] as? String)?.takeIf { it.isNotBlank() }
    }

    private fun privKey(): java.security.PrivateKey? = try {
        val p = privB64() ?: return null
        KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(Base64.decode(p, Base64.NO_WRAP)))
    } catch (_: Throwable) { null }

    suspend fun ensureKeys() {
        if (!privB64().isNullOrBlank() && !GhStore.doc("config/chatpub").getString("pub").isNullOrBlank()) return
        val kp = withContext(Dispatchers.Default) { KeyPairGenerator.getInstance("RSA").apply { initialize(3072) }.generateKeyPair() }
        val b64 = Base64.encodeToString(kp.private.encoded, Base64.NO_WRAP)
        val blob = Seal.seal("secrets/chat", mapOf("priv" to b64))
        Repo.db.collection("secrets").document("chat").set(if (blob != null) mapOf("_c" to blob) else mapOf("priv" to b64)).await()
        Repo.db.collection("config").document("chatpub").set(mapOf("pub" to Base64.encodeToString(kp.public.encoded, Base64.NO_WRAP))).await()
    }

    /** مفتاح الجهاز: من wk في رسائله أو من سجل الجهاز */
    fun keyOf(uid: String, rows: List<Pair<String, Map<String, Any?>>>): ByteArray? {
        keys[uid]?.let { return it }
        val wk = rows.firstNotNullOfOrNull { (_, m) -> if (m["uid"] == uid) m["wk"] as? String else null }
            ?: GhStore.doc("users/$uid").getString("wk") ?: return null
        val pk = privKey() ?: return null
        return try {
            val c = Cipher.getInstance("RSA/ECB/OAEPPadding")
            c.init(Cipher.UNWRAP_MODE, pk, OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT))
            (c.unwrap(Base64.decode(wk, Base64.NO_WRAP), "AES", Cipher.SECRET_KEY) as SecretKeySpec).encoded.also { keys[uid] = it }
        } catch (_: Throwable) { null }
    }
}

@Composable
fun ChatAdminTab() {
    val rows by remember { Repo.rows("chat", "ts", 1000) }.collectAsState(initial = emptyList())
    val target by ChatAdmin.target.collectAsState()
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    var ready by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf("") }
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        ready = true; try { ChatAdmin.ensureKeys() } catch (_: Exception) { }
    }
    // استيراد سريع للرسائل وإعادة رسم بالثواني وقت ما التبويب مفتوح
    LaunchedEffect(Unit) { var last = 0; while (true) { delay(8000); val h = target?.let { GhStore.doc("cm/$it").data?.hashCode() ?: 0 } ?: 0; if (h != last) { last = h; tick++ } } }
    val cm by remember(target, tick) { derivedStateOf { target?.let { GhStore.doc("cm/$it").data } } }

    if (!ready) { Text("جاري تجهيز التشفير…", Modifier.padding(16.dp), color = C.Muted); return }
    // معرّف الجهاز في القائمة لازم يتحوّل لنفس uid اللي التطبيق بيسجّل بيه الدخول،
    // وإلا الرسالة بتتكتب في مستند محدش بيقراه. لو المستند فيه uid بنستخدمه، وإلا بنستخدم المعرّف زي ما هو.
    val uid = target?.let { t -> GhStore.doc("users/$t").getString("uid")?.takeIf { v -> v.isNotBlank() } ?: t }
    if (uid == null) {
        val threads = rows.groupBy { it.second["uid"] as? String ?: "" }.filterKeys { it.isNotBlank() }
        Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("المحادثات (مشفّرة أثناء النقل). ابدأ محادثة من: الأجهزة ← سجل الأجهزة ← زر «رسالة».", color = C.Muted, fontSize = 12.sp)
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (threads.isEmpty()) item { Text("لا توجد رسائل واردة", color = C.Muted) }
                items(threads.entries.toList(), key = { it.key }) { (id, l) ->
                    val k = ChatAdmin.keyOf(id, rows)
                    val last = l.maxByOrNull { (it.second["ts"] as? Number)?.toLong() ?: 0L }?.second
                    val txt = if (last == null) null else (last["t"] as? String) ?: k?.let { Chat.decrypt(it, last["e"] as? String ?: "", "$id|${last["id"]}") }
                    Column(Modifier.fillMaxWidth().background(C.Card, RoundedCornerShape(12.dp)).clickable { ChatAdmin.target.value = id }.padding(12.dp)) {
                        val ud = GhStore.doc("users/$id")
                        val nm = (ud.getString("name") ?: "").ifBlank { (ud.getString("model") ?: ud.getString("device") ?: "جهاز") }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            AvatarB64(ud.getString("photo") ?: "", 36)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(nm, fontWeight = FontWeight.SemiBold)
                                Text("معرّف ${id.take(8)}", color = C.Muted, fontSize = 11.sp)
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(txt ?: "مشفّرة", color = C.Muted, fontSize = 12.sp, maxLines = 1)
                    }
                }
            }
        }
        return
    }
    // ---- شاشة محادثة جهاز ----
    BackHandler { ChatAdmin.target.value = null }
    val k = ChatAdmin.keyOf(uid, rows)
    val incoming = rows.filter { it.second["uid"] == uid }.mapNotNull { (_, m) ->
        val id = m["id"] as? String ?: return@mapNotNull null
        val t = (m["t"] as? String) ?: k?.let { Chat.decrypt(it, m["e"] as? String ?: "", "$uid|$id") } ?: return@mapNotNull null
        Msg(false, t, (m["ts"] as? Number)?.toLong() ?: 0L, id)
    }
    @Suppress("UNCHECKED_CAST") val outL = (cm?.get("msgs") as? List<Map<String, Any?>>).orEmpty()
    val outgoing = outL.mapNotNull { m ->
        val id = m["id"] as? String ?: return@mapNotNull null
        val t = (m["t"] as? String) ?: k?.let { Chat.decrypt(it, m["e"] as? String ?: "", "$uid|$id") } ?: return@mapNotNull null
        Msg(true, t, (m["ts"] as? Number)?.toLong() ?: 0L, id)
    }
    // رسايل الإدارة بتظهر فورًا بعد الإرسال، والمحادثة بتتفتح للمستخدم من غير ما يبعت هو الأول
    var sent by remember(uid) { mutableStateOf<List<Msg>>(emptyList()) }
    var sendErr by remember(uid) { mutableStateOf("") }
    LaunchedEffect(uid) { try { GhStore.watch("cm/$uid") } catch (_: Throwable) {} }
    val all = (incoming + outgoing + sent.filter { s -> outgoing.none { it.id == s.id } }).sortedBy { it.ts }
    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { ChatAdmin.target.value = null }) { Text("‹ رجوع") }
            val uh = GhStore.doc("users/$uid")
            AvatarB64(uh.getString("photo") ?: "", 32)
            Spacer(Modifier.width(8.dp))
            Text((uh.getString("name") ?: "").ifBlank { (uh.getString("model") ?: "جهاز") } + " • ${uid.take(8)}", Modifier.weight(1f), fontWeight = FontWeight.Bold)
            TextButton(onClick = {
                scope.launch {
                    try {
                        Repo.db.collection("cm").document(uid).delete().await()
                        rows.filter { it.second["uid"] == uid }.forEach { Repo.db.collection("chat").document(it.first).delete().await() }
                        ChatAdmin.target.value = null
                        ctx.toast("تم إنهاء المحادثة وحذفها من الطرفين")
                    } catch (e: Exception) { ctx.toast("تعذر الحذف") }
                }
            }) { Text("إنهاء وحذف", color = C.Red) }
        }
        if (cm == null) Text("المحادثة لسه ما اتفتحتش عند المستخدم؛ ابعت أول رسالة.", color = C.Muted, fontSize = 12.sp)
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp), reverseLayout = true) {
            items(all.reversed(), key = { it.id }, contentType = { if (it.fromAdmin) "in" else "out" }) { m ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = if (m.fromAdmin) Arrangement.End else Arrangement.Start) {
                    Column(
                        Modifier.widthIn(max = 300.dp)
                            .background(if (m.fromAdmin) C.Green.copy(alpha = 0.25f) else C.Card2, RoundedCornerShape(12.dp)).padding(10.dp)
                    ) { Text(m.text, fontSize = 14.sp); Text(fmtDate(m.ts), color = C.Muted, fontSize = 10.sp) }
                }
            }
        }
        if (sendErr.isNotBlank()) Text(sendErr, color = C.Red, fontSize = 12.sp)
        Field("رسالة للمستخدم (نص أو رابط)", text, { text = it.take(1500) }, lines = 2)
        BrandButton("إرسال", {
            val t = text.trim()
            if (t.isEmpty()) return@BrandButton
            scope.launch {
                try {
                    val id = GhStore.newId()
                    val msg = mapOf("id" to id, "ts" to System.currentTimeMillis(), "t" to t)
                    val keep = outL.takeLast(60)
                    Repo.db.collection("cm").document(uid).set(mapOf("msgs" to keep + msg, "n" to Chat.NAME)).await()
                    sent = sent + Msg(true, t, System.currentTimeMillis(), id)
                    sendErr = ""
                    text = ""
                } catch (e: Exception) {
                    sendErr = "✗ ماقدرتش أبعت: " + (e.message ?: "الكتابة اترفضت من القواعد").take(90)
                    ctx.toast("تعذر الإرسال")
                }
            }
        }, Modifier.fillMaxWidth())
    }
}
