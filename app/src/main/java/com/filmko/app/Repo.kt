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
    val ads = MutableStateFlow<Map<String, Any?>>(emptyMap())
    val appCfg = MutableStateFlow<Map<String, Any?>>(emptyMap())
    val playerAd = MutableStateFlow<Map<String, Any?>>(emptyMap())
    val popupAd = MutableStateFlow<Map<String, Any?>>(emptyMap())
    val isAdmin = MutableStateFlow(false)
    val banned = MutableStateFlow(false)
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
        db.collection("config").document("ads").addSnapshotListener { s, _ -> ads.value = s?.data ?: emptyMap() }
        db.collection("config").document("app").addSnapshotListener { s, _ -> appCfg.value = s?.data ?: emptyMap() }
        db.collection("config").document("playerAd").addSnapshotListener { s, _ -> playerAd.value = s?.data ?: emptyMap() }
        db.collection("config").document("popupAd").addSnapshotListener { s, _ -> popupAd.value = s?.data ?: emptyMap() }
        db.collection("config").document("dbptr").addSnapshotListener { s, _ -> DbSwitch.cachePointer(appCtx, s?.getString("url"), s?.getString("pub")) }
        kotlinx.coroutines.GlobalScope.launch { kotlinx.coroutines.delay(20_000L); DbSwitch.checkPointer(appCtx); DbSwitch.autoFailover(appCtx) }
        Storage.watch()
        DlAd.watch()
        db.collection("config").document("tapAd").addSnapshotListener { s, _ -> TapAds.cfg.value = s?.data ?: emptyMap() }
        db.collection("vkeys").document("tapad").addSnapshotListener { s, _ ->
            val k = s?.getString("k")?.let { try { android.util.Base64.decode(it, android.util.Base64.NO_WRAP) } catch (_: Exception) { null } }
            TapAds.key.value = if (k != null && k.size == 32) k else null
        }
        ensureUser()
    }

    @Volatile private var retryN = 0
    val fromCache = kotlinx.coroutines.flow.MutableStateFlow(false)

    fun startTitles() {
        reg?.remove()
        reg = db.collection("titles").orderBy("createdAt", Query.Direction.DESCENDING).limit(limit)
            .addSnapshotListener { s, e ->
                if (s != null) {
                    retryN = 0
                    fromCache.value = s.metadata.isFromCache
                    val l = s.documents.mapNotNull { it.toTitle() }
                    titles.value = l + extra.values.filter { e2 -> l.none { it.id == e2.id } }
                    loaded.value = true
                    loadError.value = false
                } else if (e != null) {
                    if (!loaded.value) loadError.value = true
                    // إعادة المحاولة بتأخير متزايد (3 ث ثم 6 ثم 12 ... بحد أقصى دقيقة)
                    val wait = minOf(60_000L, 3_000L shl minOf(retryN, 5)); retryN++
                    kotlinx.coroutines.GlobalScope.launch { kotlinx.coroutines.delay(wait); startTitles() }
                }
            }
    }

    // منشور قديم مش ضمن أول دفعة (يُستخدم لفتحه من QR)
    fun ensureTitle(id: String) {
        if (titles.value.any { it.id == id }) return
        db.collection("titles").document(id).get().addOnSuccessListener { d ->
            val t = d.toTitle() ?: return@addOnSuccessListener
            if (!t.published && !isAdmin.value) return@addOnSuccessListener
            extra[id] = t
            if (titles.value.none { it.id == id }) titles.value = titles.value + t
        }
    }

    fun loadMore() {
        limit += 60
        startTitles()
    }

    fun ensureUser() {
        if (auth.currentUser == null) {
            auth.signInAnonymously().addOnSuccessListener { registerUser() }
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
                    "lastSeen" to (if (on) System.currentTimeMillis() else 0L)
                ), SetOptions.merge()
            )
        }
        Chat.start(u.uid)
        db.collection("users").document(u.uid).addSnapshotListener { s, _ ->
            banned.value = s?.getBoolean("banned") == true
        }
    }

    fun episodes(titleId: String): Flow<List<Episode>> = callbackFlow {
        val r = db.collection("titles").document(titleId).collection("episodes")
            .addSnapshotListener { s, _ ->
                if (s != null) {
                    trySend(s.documents.mapNotNull { it.toEpisode() }
                        .sortedWith(compareBy({ it.season }, { it.number })))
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
        DbSwitch.rememberPin(appCtx, newPin)
        db.collection("config").document("admin")
            .set(mapOf("mustChange" to false, "changedAt" to System.currentTimeMillis())).await()
    }

    fun adminLogout() {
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

    // ---------- الإعلانات ----------
    fun adUrl(): String? {
        if (Ctl.adsOff) return null
        val a = ads.value
        if (a["enabled"] != true) return null
        val u = (a["url"] as? String).orEmpty()
        if (u.isBlank()) return null
        val now = System.currentTimeMillis()
        val st = (a["startAt"] as? Number)?.toLong() ?: 0L
        val en = (a["endAt"] as? Number)?.toLong() ?: 0L
        if (st > 0 && now < st) return null
        if (en > 0 && now > en) return null
        val day = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
        val cnt = if (prefs.getString("adDay", "") == day) prefs.getInt("adCnt", 0) else 0
        val max = (a["maxPerDay"] as? Number)?.toInt() ?: 3
        if (cnt >= max) return null
        val gap = ((a["everyMinutes"] as? Number)?.toLong() ?: 30L) * 60_000L
        if (now - prefs.getLong("adLast", 0L) < gap) return null
        return u
    }

    // ---------- إعلان المشغل (عدّاد + تخطي، ظاهر للمستخدم) ----------
    fun playerAdSeconds(): Int = ((playerAd.value["seconds"] as? Number)?.toInt() ?: 10).coerceIn(3, 120)
    fun playerAdSkipAfter(): Int = ((playerAd.value["skipAfter"] as? Number)?.toInt() ?: 5).coerceIn(0, playerAdSeconds())
    fun playerAdLabel(): String = (playerAd.value["label"] as? String).orEmpty().trim()
    fun playerAdUrl(): String = (playerAd.value["url"] as? String).orEmpty().trim()

    fun playerAdDue(pre: Boolean, since: Long): Boolean {
        if (Ctl.adsOff) return false
        val a = playerAd.value
        if (a["enabled"] != true || playerAdUrl().isBlank()) return false
        val now = System.currentTimeMillis()
        val day = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
        val cnt = if (prefs.getString("paDay", "") == day) prefs.getInt("paCnt", 0) else 0
        if (cnt >= ((a["maxPerDay"] as? Number)?.toInt() ?: 10)) return false
        if (pre) return a["preroll"] == true
        val every = (a["everyMinutes"] as? Number)?.toLong() ?: 0L
        if (every <= 0L) return false
        val last = maxOf(prefs.getLong("paLast", 0L), since)
        return now - last >= every * 60_000L
    }

    fun playerAdShown() {
        DevLog.bump("adPlayer"); DevLog.event("ad", "إعلان المشغّل")
        val day = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
        val cnt = if (prefs.getString("paDay", "") == day) prefs.getInt("paCnt", 0) else 0
        prefs.edit().putString("paDay", day).putInt("paCnt", cnt + 1)
            .putLong("paLast", System.currentTimeMillis()).apply()
    }

    // اسم الإعلان الذي يكتبه المدير (يظهر في الشريط)
    fun adTitle(): String = (ads.value["title"] as? String).orEmpty().trim()

    fun adOpened() {
        DevLog.bump("adBanner"); DevLog.event("ad", "إعلان الشريط")
        val day = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
        val cnt = if (prefs.getString("adDay", "") == day) prefs.getInt("adCnt", 0) else 0
        prefs.edit().putString("adDay", day).putInt("adCnt", cnt + 1)
            .putLong("adLast", System.currentTimeMillis()).apply()
    }

    // ---------- البلاغات ----------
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
                "createdAt" to System.currentTimeMillis()
            )
        ).addOnSuccessListener { done(true) }.addOnFailureListener { e -> GhStore.lastErr = e.message.orEmpty(); done(false) }
    }
}
