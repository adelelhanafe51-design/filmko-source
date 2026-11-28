package com.filmko.app

import com.google.android.gms.tasks.Tasks
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.ListenerRegistration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * طبقة قراءة سريعة (متزامنة) فوق قاعدة بيانات Firebase Firestore.
 * القاعدة الحقيقية هي Firestore: كل قراءة/كتابة بتروح لها. الكاش هنا بس عشان الأكواد اللي بتقرأ
 * مستند بشكل متزامن (doc) من غير ما تستنى. أي مستند ما اتقراش قبل كده بيتجاب في الخلفية
 * وبيتنادى على المستمعين لما يوصل.
 */
class GhDoc(val id: String, val data: Map<String, Any?>?) {
    fun exists(): Boolean = data != null
    fun getString(k: String): String? = data?.get(k) as? String
    fun getLong(k: String): Long? = (data?.get(k) as? Number)?.toLong()
    fun getBoolean(k: String): Boolean? = data?.get(k) as? Boolean
    fun getDouble(k: String): Double? = (data?.get(k) as? Number)?.toDouble()
    fun get(k: String): Any? = data?.get(k)
}

object GhStore {
    private val rnd = java.security.SecureRandom()
    private val cache = ConcurrentHashMap<String, Map<String, Any?>>()
    private val missing: MutableSet<String> = java.util.Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    private val fetchedAt = ConcurrentHashMap<String, Long>()
    private val inflight: MutableSet<String> = java.util.Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    private val listeners = CopyOnWriteArrayList<Pair<String, () -> Unit>>()
    private val watches = ConcurrentHashMap<String, ListenerRegistration>()
    private const val STALE_MS = 15_000L

    @Volatile var lastErr: String = ""
    @Volatile var lastError: String = ""
    @Volatile var lastSync: Long = 0L

    fun init(@Suppress("UNUSED_PARAMETER") c: android.content.Context) {}

    fun newId(): String = java.lang.Long.toString(System.currentTimeMillis(), 36) + java.lang.Long.toString(rnd.nextLong() ushr 40, 36)

    /** قراءة متزامنة من الكاش. لو المستند قديم أو جديد، بيتجدد من Firestore في الخلفية. */
    fun doc(path: String): GhDoc {
        val now = System.currentTimeMillis()
        if (now - (fetchedAt[path] ?: 0L) > STALE_MS) refresh(path)
        return GhDoc(path.substringAfterLast('/'), cache[path])
    }

    private fun refresh(path: String) {
        if (!inflight.add(path)) return
        fetchedAt[path] = System.currentTimeMillis()
        try {
            Repo.db.document(path).get().addOnSuccessListener { s -> put(path, s); inflight.remove(path) }
                .addOnFailureListener { e -> lastErr = e.message.orEmpty(); inflight.remove(path) }
        } catch (e: Throwable) {
            inflight.remove(path)
        }
    }

    private fun put(path: String, s: DocumentSnapshot) {
        val d = s.data
        val before = cache[path]
        if (d == null) { cache.remove(path); missing.add(path) } else { cache[path] = d; missing.remove(path) }
        lastSync = System.currentTimeMillis()
        if (before != d) fire(path)
    }

    /** متابعة مستند لحظيًا (مثل رسائل الإدارة للمستخدم) */
    fun watch(path: String) {
        if (watches.containsKey(path)) return
        try {
            watches[path] = Repo.db.document(path).addSnapshotListener { s, e ->
                if (e != null) { lastErr = e.message.orEmpty(); return@addSnapshotListener }
                if (s != null) { fetchedAt[path] = System.currentTimeMillis(); put(path, s) }
            }
        } catch (_: Throwable) {}
    }

    fun listen(prefix: String, cb: () -> Unit): com.google.firebase.firestore.ListenerRegistration {
        val p = prefix to cb
        listeners.add(p)
        return com.google.firebase.firestore.ListenerRegistration { listeners.remove(p) }
    }

    private fun fire(path: String) {
        for ((p, cb) in listeners) {
            if (path.startsWith("$p/")) try { cb() } catch (_: Exception) {}
        }
    }

    /** كتابة مباشرة على Firestore (بيانات الجهاز والمحادثات). done(true) لو نجحت. */
    fun submitNow(path: String, data: Map<String, Any?>, done: (Boolean) -> Unit) {
        try {
            Repo.db.document(path).set(data, com.google.firebase.firestore.SetOptions.merge())
                .addOnSuccessListener { done(true) }
                .addOnFailureListener { e -> lastErr = e.message.orEmpty(); done(false) }
        } catch (e: Throwable) { done(false) }
    }

    fun isBanned(uid: String): Boolean = doc("users/$uid").getBoolean("banned") == true
}
