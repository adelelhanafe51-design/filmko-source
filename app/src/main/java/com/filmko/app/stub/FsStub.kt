package com.filmko.app.stub

/**
 * 167: بدائل محلية لواجهات Firebase. مفيش SDK، مفيش شبكة، مفيش أي اتصال بفايرستور.
 * الشاشات القديمة بتفتح وتشتغل على مخزن فاضي في الذاكرة بدل ما ترمي، والمشاهدة بتقرا من /cat.
 */
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class FirebaseNetworkException(message: String = "offline") : Exception(message)

class Task<T>(private val value: T?, private val error: Exception? = null) {
    fun addOnSuccessListener(f: (T) -> Unit): Task<T> {
        if (error == null && value != null) try { f(value) } catch (_: Throwable) {}
        return this
    }
    fun addOnFailureListener(f: (Exception) -> Unit): Task<T> {
        if (error != null) try { f(error) } catch (_: Throwable) {}
        return this
    }
    fun addOnCompleteListener(f: (Task<T>) -> Unit): Task<T> { try { f(this) } catch (_: Throwable) {}; return this }
    fun isSuccessful(): Boolean = error == null
    fun getResult(): T? = value
    fun getException(): Exception? = error
}

suspend fun <T> Task<T>.await(): T {
    val e = getException()
    if (e != null) throw e
    @Suppress("UNCHECKED_CAST")
    return getResult() as T
}

fun interface ListenerRegistration { fun remove() }

object Source { const val DEFAULT = 0; const val SERVER = 1; const val CACHE = 2 }

class SnapshotMetadata(val isFromCache: Boolean = true)

class FieldValue private constructor() {
    companion object {
        fun serverTimestamp(): Any = System.currentTimeMillis()
        fun delete(): Any = Unit
        fun arrayUnion(vararg v: Any?): Any = v.toList()
        fun arrayRemove(vararg v: Any?): Any = emptyList<Any>()
        fun increment(n: Long): Any = n
    }
}

class SetOptions private constructor() {
    companion object { fun merge(): SetOptions = SetOptions() }
}

object FieldPath {
    fun of(vararg f: String): String = f.joinToString(".")
    fun documentId(): String = "__name__"
}

class Timestamp(val seconds: Long = 0, val nanoseconds: Int = 0) {
    constructor(date: java.util.Date) : this(date.time / 1000, 0)
    fun toDate(): java.util.Date = java.util.Date(seconds * 1000)
    fun toMillis(): Long = seconds * 1000
    companion object {
        fun now(): Timestamp = Timestamp(System.currentTimeMillis() / 1000, 0)
        fun fromDate(d: java.util.Date): Timestamp = Timestamp(d.time / 1000, 0)
    }
}

class DocumentSnapshot(val id: String = "", private val doc: Map<String, Any?>? = null) {
    fun get(k: String): Any? = doc?.get(k)
    val reference: DocumentReference get() = DocumentReference("", id)
    fun exists(): Boolean = doc != null
    val data: Map<String, Any?>? get() = doc
    val metadata: SnapshotMetadata get() = SnapshotMetadata()
    fun getString(k: String): String? = doc?.get(k) as? String
    fun getLong(k: String): Long? = (doc?.get(k) as? Number)?.toLong()
    fun getDouble(k: String): Double? = (doc?.get(k) as? Number)?.toDouble()
    fun getBoolean(k: String): Boolean? = doc?.get(k) as? Boolean
    fun getDate(k: String): java.util.Date? = doc?.get(k) as? java.util.Date
    fun <T> toObject(c: Class<T>): T? = null
}

class QuerySnapshot(val documents: List<DocumentSnapshot> = emptyList()) {
    val metadata: SnapshotMetadata get() = SnapshotMetadata()
    fun size(): Int = documents.size
}

class Query internal constructor(private val col: CollectionReference? = null) {
    enum class Direction { ASCENDING, DESCENDING }
    fun limit(n: Long): Query = this
    fun whereEqualTo(f: String, v: Any?): Query = this
    fun whereArrayContains(f: String, v: Any?): Query = this
    fun whereIn(f: String, v: List<Any?>): Query = this
    fun orderBy(f: String, d: Direction = Direction.ASCENDING): Query = this
    fun addSnapshotListener(exec: java.util.concurrent.Executor?, l: (QuerySnapshot?, Exception?) -> Unit): ListenerRegistration {
        try { l(QuerySnapshot(emptyList()), null) } catch (_: Throwable) {}
        return ListenerRegistration {}
    }
    fun addSnapshotListener(l: (QuerySnapshot?, Exception?) -> Unit): ListenerRegistration =
        addSnapshotListener(null, l)
    fun get(): Task<QuerySnapshot> = Task(QuerySnapshot(emptyList()))
    fun get(src: Int): Task<QuerySnapshot> = get()
}

class DocumentReference(val col: String = "", val id: String = "") {
    fun collection(name: String): CollectionReference = CollectionReference(name)
    fun get(): Task<DocumentSnapshot> = Task(DocumentSnapshot(id, null))
    fun get(src: Int): Task<DocumentSnapshot> = get()
    fun set(v: Any?): Task<Void?> = Task(null)
    fun set(v: Any?, o: SetOptions): Task<Void?> = Task(null)
    fun update(vararg kv: Any?): Task<Void?> = Task(null)
    fun update(m: Map<String, Any?>): Task<Void?> = Task(null)
    fun delete(): Task<Void?> = Task(null)
    fun addSnapshotListener(l: (DocumentSnapshot?, Exception?) -> Unit): ListenerRegistration {
        try { l(DocumentSnapshot(id, null), null) } catch (_: Throwable) {}
        return ListenerRegistration {}
    }
}

class CollectionReference(val name: String = "") {
    fun document(): DocumentReference = DocumentReference(name, java.util.UUID.randomUUID().toString())
    fun document(id: String): DocumentReference = DocumentReference(name, id)
    fun orderBy(f: String, d: Query.Direction = Query.Direction.ASCENDING): Query = Query(this).orderBy(f, d)
    fun limit(n: Long): Query = Query(this).limit(n)
    fun whereEqualTo(f: String, v: Any?): Query = Query(this).whereEqualTo(f, v)
    fun addSnapshotListener(l: (QuerySnapshot?, Exception?) -> Unit): ListenerRegistration {
        try { l(QuerySnapshot(emptyList()), null) } catch (_: Throwable) {}
        return ListenerRegistration {}
    }
    fun addSnapshotListener(exec: java.util.concurrent.Executor?, l: (QuerySnapshot?, Exception?) -> Unit): ListenerRegistration =
        addSnapshotListener(l)
    fun add(v: Any?): Task<DocumentReference> = Task(document())
    fun get(): Task<QuerySnapshot> = Task(QuerySnapshot(emptyList()))
}

class WriteBatch {
    fun set(r: DocumentReference, v: Any?): WriteBatch = this
    fun set(r: DocumentReference, v: Any?, o: SetOptions): WriteBatch = this
    fun update(r: DocumentReference, vararg kv: Any?): WriteBatch = this
    fun update(r: DocumentReference, m: Map<String, Any?>): WriteBatch = this
    fun delete(r: DocumentReference): WriteBatch = this
    fun commit(): Task<Void?> = Task(null)
}

class Transaction {
    fun get(r: DocumentReference): DocumentSnapshot = DocumentSnapshot(r.id, null)
    fun set(r: DocumentReference, v: Any?): Transaction = this
    fun set(r: DocumentReference, v: Any?, o: SetOptions): Transaction = this
    fun update(r: DocumentReference, vararg kv: Any?): Transaction = this
    fun update(r: DocumentReference, m: Map<String, Any?>): Transaction = this
    fun delete(r: DocumentReference): Transaction = this
}

class FirebaseFirestore private constructor() {
    val app: FirebaseApp get() = FirebaseApp.getInstance()
    fun collection(n: String): CollectionReference = CollectionReference(n)
    fun document(p: String): DocumentReference = DocumentReference(p, p)
    fun batch(): WriteBatch = WriteBatch()
    fun clearPersistence(): Task<Void?> = Task(null)
    fun disableNetwork(): Task<Void?> = Task(null)
    fun enableNetwork(): Task<Void?> = Task(null)
    fun setLoggingEnabled(b: Boolean) = Unit
    fun <T> runTransaction(f: (Transaction) -> T): Task<T> = try { Task(f(Transaction())) } catch (e: Exception) { Task(null, e) }
    companion object {
        private val inst = FirebaseFirestore()
        @JvmStatic fun getInstance(): FirebaseFirestore = inst
        @JvmStatic fun getInstance(ctx: android.content.Context): FirebaseFirestore = inst
        @JvmStatic fun getInstance(app: FirebaseApp): FirebaseFirestore = inst
    }
}

class FirebaseOptions(val projectId: String = "", val apiKey: String = "", val applicationId: String = "") {
    class Builder {
        fun setProjectId(v: String): Builder = this
        fun setApiKey(v: String): Builder = this
        fun setApplicationId(v: String): Builder = this
        fun setStorageBucket(v: String): Builder = this
        fun setGcmSenderId(v: String): Builder = this
        fun build(): FirebaseOptions = FirebaseOptions()
    }
}

class FirebaseApp {
    val options: FirebaseOptions get() = FirebaseOptions()
    fun delete(): Task<Void?> = Task(null)
    companion object {
        private val inst = FirebaseApp()
        @JvmStatic fun initializeApp(ctx: android.content.Context): FirebaseApp = inst
        @JvmStatic fun initializeApp(ctx: android.content.Context, o: FirebaseOptions): FirebaseApp = inst
        @JvmStatic fun initializeApp(ctx: android.content.Context, o: FirebaseOptions, name: String): FirebaseApp = inst
        @JvmStatic fun getInstance(): FirebaseApp = inst
        @JvmStatic fun getInstance(name: String): FirebaseApp = inst
    }
}

class FirebaseUser {
    val uid: String = "local"
    val email: String? = null
    val isEmailVerified: Boolean = true
    fun getIdToken(force: Boolean): Task<TokenResult> = Task(TokenResult())
    fun getIdToken(force: Boolean, b: Boolean): Task<TokenResult> = Task(TokenResult())
    fun delete(): Task<Void?> = Task(null)
    val isAnonymous: Boolean = false
    fun reauthenticate(c: Any): Task<Void?> = Task(null)
    fun updatePassword(p: String): Task<Void?> = Task(null)
    fun reload(): Task<Void?> = Task(null)
}

class TokenResult { val token: String? = null }

class AuthResult { val user: FirebaseUser = FirebaseUser() }

class FirebaseAuth private constructor() {
    var currentUser: FirebaseUser? = null
    fun signOut() { currentUser = null }
    fun signInWithEmailAndPassword(e: String, p: String): Task<AuthResult> = Task(AuthResult())
    fun createUserWithEmailAndPassword(e: String, p: String): Task<AuthResult> = Task(AuthResult())
    fun signInAnonymously(): Task<AuthResult> = Task(AuthResult())
    fun signInWithCredential(c: Any): Task<AuthResult> = Task(AuthResult())
    fun sendPasswordResetEmail(e: String): Task<Void?> = Task(null)
    fun addAuthStateListener(l: (FirebaseAuth) -> Unit): ListenerRegistration = ListenerRegistration {}
    fun removeAuthStateListener(l: (FirebaseAuth) -> Unit) = Unit
    companion object {
        private val inst = FirebaseAuth()
        @JvmStatic fun getInstance(): FirebaseAuth = inst
        @JvmStatic fun getInstance(app: FirebaseApp): FirebaseAuth = inst
    }
}

object EmailAuthProvider { fun getCredential(e: String, p: String): Any = Any() }

class FirebaseMessaging {
    val token: Task<String> get() = Task("")
    fun subscribeToTopic(t: String): Task<Void?> = Task(null)
    fun unsubscribeFromTopic(t: String): Task<Void?> = Task(null)
    fun getToken(): Task<String> = Task("")
    companion object {
        private val inst = FirebaseMessaging()
        @JvmStatic fun getInstance(): FirebaseMessaging = inst
    }
}

object Tasks {
    @JvmStatic
    fun <T> await(t: Task<T>, timeout: Long, unit: java.util.concurrent.TimeUnit): T {
        val e = t.getException()
        if (e != null) throw e
        @Suppress("UNCHECKED_CAST")
        return t.getResult() as T
    }
    @JvmStatic
    fun <T> await(t: Task<T>): T = await(t, 0L, java.util.concurrent.TimeUnit.SECONDS)
    @JvmStatic
    fun <T> forResult(v: T): Task<T> = Task(v)
}
