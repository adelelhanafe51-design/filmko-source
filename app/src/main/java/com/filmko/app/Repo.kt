package com.filmko.app

import android.content.Context
import android.content.SharedPreferences
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.SetOptions
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Repo {
    const val ADMIN_EMAIL = "admin@filmko.app"
    /** الرقم السري في الذاكرة بس (مش بيتخزن) طول ما الجلسة مفتوحة: بيتستخدم للكتابة على القاعدة التانية */
    @Volatile var sessionPin: String? = null
    const val PREFIX = "filmko#"

    private var fbApp: com.google.firebase.FirebaseApp? = null
    private val app: com.google.firebase.FirebaseApp get() = fbApp ?: DbSwitch.app(appCtx).also { fbApp = it }
    val db: FirebaseFirestore get() = FirebaseFirestore.getInstance(app)
    val auth: FirebaseAuth get() = FirebaseAuth.getInstance(app)
    lateinit var prefs: SharedPreferences
    lateinit var appCtx: Context
    private val extra = HashMap<String, Title>()

    val titles = MutableStateFlow<List<Title>>(emptyList())
    val loaded = MutableStateFlow(false)
    val appCfg = MutableStateFlow<Map<String, Any?>>(emptyMap())
    val isAdmin = MutableStateFlow(false)
    val banned = MutableStateFlow(false)
    val chatBanned = MutableStateFlow(false)
    // فشل قراءة المحتوى (صلاحيات/شبكة/خدمة واقفة) قبل ما أي بيانات توصل
    val loadError = MutableStateFlow(false)

    @Volatile var lastActivity = System.currentTimeMillis()
    var limit = 60L
    private var reg: ListenerRegistration? = null

    fun init(ctx: Context) {
        appCtx = ctx.applicationContext
        prefs = ctx.getSharedPreferences("filmko", Context.MODE_PRIVATE)
        fbApp = DbSwitch.app(appCtx)
        if (Perf.isLowEnd(appCtx) || Perf.slowNet(appCtx)) limit = 30L   // جهاز ضعيف أو نت بطيء: أول تحميل أخف، والباقي بيتحمل مع التمرير
        // أي جلسة إدارة قديمة تُنهى عند فتح التطبيق
        if (auth.currentUser?.email != null) auth.signOut()
        Stats.init()
        startTitles()
        // الإعدادات: الملف الساكن /cat/app.json أولًا (بلا كوتة، وبيفضل شغال لو فايرستور 429)، وفايرستور يحدّث بعدها لو رد
        kotlinx.coroutines.GlobalScope.launch {
            val c = try { Cat.appCfg() } catch (_: Throwable) { emptyMap() }
            if (c.isNotEmpty() && appCfg.value.isEmpty()) appCfg.value = c
        }
        db.collection("config").document("app").addSnapshotListener { s, _ ->
            val d = s?.data
            if (d != null && d.isNotEmpty()) appCfg.value = d
        }
        db.collection("config").document("dbptr").addSnapshotListener { s, _ -> DbSwitch.cachePointer(appCtx, s?.getString("url"), s?.getString("pub")) }
        kotlinx.coroutines.GlobalScope.launch { kotlinx.coroutines.delay(20_000L); DbSwitch.checkPointer(appCtx); DbSwitch.autoFailover(appCtx) }
        Thread { try { Thread.sleep(20_000L); Storage.watch(); Support.watch() } catch (_: Throwable) {} }.start()
        ensureUser()
    }

    @Volatile private var retryN = 0
    val fromCache = kotlinx.coroutines.flow.MutableStateFlow(false)

    fun startTitles() {
        reg?.remove()
        // الكتالوج الساكن /cat/index.json أولًا: بيظهر فورًا وبيشتغل لو فايرستور 429؛ فايرستور يستبدله لو رد
        if (!loaded.value) kotlinx.coroutines.GlobalScope.launch {
            val l = try { Cat.titles() } catch (_: Throwable) { emptyList() }
            if (l.isNotEmpty() && !loaded.value) {
                titles.value = l
                loaded.value = true
                fromCache.value = true
                loadError.value = false
            }
        }
        reg = db.collection("titles").orderBy("createdAt", Query.Direction.DESCENDING).limit(limit)
            .addSnapshotListener(kotlinx.coroutines.Dispatchers.IO.asExecutor()) { s, e ->
                if (s != null) {
                    retryN = 0
                    fromCache.value = s.metadata.isFromCache
                    val l = s.documents.mapNotNull { it.toTitle() }
                    // 167: رد فايرستور الفاضي ميمسحش الكتالوج الساكن المعروض
                    if (l.isNotEmpty()) titles.value = l + extra.values.filter { e2 -> l.none { it.id == e2.id } }
                    loaded.value = true
                    try { AutoPilot.pruneMissing() } catch (_: Throwable) {}
                    loadError.value = false
                } else if (e != null) {
                    if (!loaded.value) loadError.value = true
                    // إعادة المحاولة بتأخير متزايد (3 ث ثم 6 ثم 12 ... بحد أقصى دقيقة)
                    val wait = minOf(60_000L, 3_000L shl minOf(retryN, 5)); retryN++
                    kotlinx.coroutines.GlobalScope.launch { kotlinx.coroutines.delay(wait); startTitles() }
               staticFallback()   // فايرستور واقع (429) أو رجع فاضي: الكتالوج الساكن بدل شاشه فاضيه
                }
            }
    }

    @Volatile private var staticTried = false

    /** كتالوج ساكن من /cat — بيشتغل مرة واحدة لو الفايرستور مردش */
    fun staticFallback() {
        if (staticTried || loaded.value) return
        staticTried = true
        kotlinx.coroutines.GlobalScope.launch {
            val l = try { Cat.titles() } catch (_: Throwable) { emptyList() }
            if (l.isNotEmpty() && !loaded.value) {
                titles.value = l
                loaded.value = true
                loadError.value = false
                fromCache.value = true
            }
        }
    }

    /** رقم العمل (qn) -> معرّف الوثيقة. للينك المرقّم: https://<host>/3 أو /3.jpg */
    suspend fun byQn(n: Long): String? = try {
        db.collection("titles").whereEqualTo("qn", n).limit(1).get().await().documents.firstOrNull()?.id
    } catch (_: Exception) { null }

    // منشور قديم مش ضمن أول دفعة (يُستخدم لفتحه من QR)
    fun ensureTitle(id: String) {
        if (titles.value.any { it.id == id }) return
        // 167: فتح عنوان من QR من الملف الساكن الأول — مفيش أي انتظار لفايرستور.
        kotlinx.coroutines.GlobalScope.launch {
            val t = try { Cat.titles().firstOrNull { it.id == id } } catch (_: Throwable) { null }
            if (t != null) {
                extra[id] = t
                if (titles.value.none { it.id == id }) titles.value = titles.value + t
                return@launch
            }
            if (!isAdmin.value) return@launch
            db.collection("titles").document(id).get().addOnSuccessListener { d ->
                val x = d.toTitle() ?: return@addOnSuccessListener
                extra[id] = x
                if (titles.value.none { it.id == id }) titles.value = titles.value + x
            }
        }
    }

    fun loadMore() {
        limit += 60
        startTitles()
    }

    fun ensureUser() {
        if (auth.currentUser == null) {
            auth.signInAnonymously().addOnSuccessListener { registerUser(); Flk.refreshTok() }
        } else registerUser()
    }

    fun refreshUser() = registerUser()

    private fun registerUser() {
        val u = auth.currentUser ?: return
        if (u.email != null) return
        Stats.open()
        val on = Stats.on()
        FirebaseMessaging.getInstance().token.addOnSuccessListener { t ->
            db.collection("users").document(u.uid).set(
                mapOf(
                    "token" to t,
                    // نوع الجهاز وآخر ظهور بس لو المستخدم وافق على الإحصاءات (غير كده فاضيين، والجهاز يفضل ظاهر للإدارة للحظر)
                    "device" to (if (on) android.os.Build.MODEL else ""),
                    "name" to appCtx.getSharedPreferences("profile", Context.MODE_PRIVATE).getString("name", "").orEmpty(),
                    "photo" to appCtx.getSharedPreferences("profile", Context.MODE_PRIVATE).getString("photo", "").orEmpty(),
                    "lastSeen" to (if (on) System.currentTimeMillis() else 0L)
                ), SetOptions.merge()
            )
        }
        Chat.start(u.uid)
        db.collection("users").document(u.uid).addSnapshotListener { s, _ ->
            banned.value = s?.getBoolean("banned") == true
            chatBanned.value = s?.getBoolean("chatBanned") == true
        }
    }

    fun episodes(titleId: String): Flow<List<Episode>> = callbackFlow {
        // الحلقات من /cat/e/<id>.json أولًا (سريع وبلا كوتة)، وفايرستور يحدّث بعدها لو رد
        kotlinx.coroutines.GlobalScope.launch {
            val l = try { Cat.episodes(titleId) } catch (_: Throwable) { emptyList() }
            if (l.isNotEmpty()) trySend(l)
        }
        val r = db.collection("titles").document(titleId).collection("episodes")
            .addSnapshotListener { s, e ->
                if (s != null) {
                    val l = s.documents.mapNotNull { it.toEpisode() }
                        .sortedWith(compareBy({ it.season }, { it.number }))
                    if (l.isNotEmpty()) trySend(l)
                    else kotlinx.coroutines.GlobalScope.launch { trySend(Cat.episodes(titleId)) }
                } else if (e != null) {
                    // فايرستور مردش (429/شبكة): الحلقات من الملف الساكن /cat/e/<id>.json
                    kotlinx.coroutines.GlobalScope.launch { trySend(Cat.episodes(titleId)) }
                }
            }
        awaitClose { r.remove() }
    }

    fun rows(col: String, order: String, max: Long): Flow<List<Pair<String, Map<String, Any?>>>> = callbackFlow {
        val r = db.collection(col).orderBy(order, Query.Direction.DESCENDING).limit(max)
            .addSnapshotListener { s, _ ->
                if (s != null) trySend(s.documents.map { it.id to (it.data ?: emptyMap<String, Any?>()) })
            }
        awaitClose { r.remove() }
    }

    // ---------- الإدارة ----------
    suspend fun adminLogin(pin: String) {
        auth.signInWithEmailAndPassword(ADMIN_EMAIL, PREFIX + pin).await()
        sessionPin = pin
        DbSwitch.rememberPin(appCtx, pin)
        isAdmin.value = true
        lastActivity = System.currentTimeMillis()
    }

    suspend fun mustChange(): Boolean = try {
        db.collection("config").document("admin").get().await().getBoolean("mustChange") != false
    } catch (e: Exception) {
        true
    }

    suspend fun changePin(newPin: String) {
        auth.currentUser!!.updatePassword(PREFIX + newPin).await()
        sessionPin = newPin
        DbSwitch.rememberPin(appCtx, newPin)
        db.collection("config").document("admin")
            .set(mapOf("mustChange" to false, "changedAt" to System.currentTimeMillis())).await()
    }

    fun adminLogout() {
        sessionPin = null
        auth.signOut()
        isAdmin.value = false
        ensureUser()
    }

    // ---------- تفضيلات ----------
    fun getPos(k: String): Long = prefs.getLong("pos_$k", 0L)
    fun setPos(k: String, v: Long) = prefs.edit().putLong("pos_$k", v).apply()
    fun lastEp(seriesId: String): String? = prefs.getString("last_$seriesId", null)
    fun setLastEp(seriesId: String, epId: String) = prefs.edit().putString("last_$seriesId", epId).apply()
    var autoNext: Boolean
        get() = prefs.getBoolean("autonext", true)
        set(v) = prefs.edit().putBoolean("autonext", v).apply()

    // ---------- البلاغات ----------
    /** رقم دعم عشوائي ثابت لكل تثبيت: بيتعرض للمستخدم في شاشة البلاغ وبيتبعت مع البلاغ بس */
    fun supportId(): String {
        var v = prefs.getString("support_id", null)
        if (v.isNullOrBlank()) {
            val a = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"; val r = java.security.SecureRandom()
            v = (1..8).map { a[r.nextInt(a.length)] }.joinToString("").let { it.substring(0, 4) + "-" + it.substring(4) }
            prefs.edit().putString("support_id", v).apply()
        }
        return v
    }

    fun submitReport(t: Title, ep: Episode?, reason: String, note: String, done: (Boolean) -> Unit = {}) {
        DevLog.bump("reports"); DevLog.event("report", t.name)
        val u = auth.currentUser ?: run { done(false); return }
        db.collection("reports").add(
            hashMapOf<String, Any>(
                "titleId" to t.id,
                "titleName" to t.name,
                "type" to t.type,
                "section" to t.section,
                "episodeId" to (ep?.id ?: ""),
                "episodeLabel" to (ep?.let { "م${it.season} ح${it.number}" } ?: ""),
                "link" to (ep?.links?.main ?: t.links.main),
                "reason" to reason,
                "note" to note.take(500),
                "status" to "new",
                "adminReply" to "",
                "uid" to u.uid,
                "supportId" to supportId(),
                "createdAt" to System.currentTimeMillis()
            )
        ).addOnSuccessListener { done(true) }.addOnFailureListener { e -> GhStore.lastErr = e.message.orEmpty(); done(false) }
    }
}
