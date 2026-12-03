package com.filmko.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * تبويب "مكاين الترميز": خدمات الترميز الخارجية اللي بتشيل شغل الترميز بدل مستودع GitHub.
 * التوكن بيتخزن مختوم (Seal) جوه نفس مستند أسرار المهام secrets/jobsecrets، بنفس الحقول اللي موجودة،
 * والقواعد زي ما هي: أدمن بس. مفيش توكن في الـAPK ومفيش توكن نص عادي في القاعدة.
 * التبديل (شغال/متوقف) بيتخزن في نفس المستند جنب التوكن عشان يفضل بعد ما التطبيق يتقفل.
 * توزيع الشرائح على كل المسارات المتاحة موجود هنا وجاهز، ونداءات Harness نفسها مستنية عقد الـAPI
 * (مفيش تخمين: الدالة verify ونداء التشغيل هما مكان الوصل، بيتكتبوا لما العقد يوصل).
 */
object Machines {
    const val DOC = "jobsecrets"
    private const val PATH = "secrets/$DOC"

    /** خدمة ترميز. perAccount = كام شريحة بتتشغل في نفس الوقت على الحساب الواحد. */
    class Svc(val id: String, val name: String, val keyPage: String, val perAccount: Int, val hint: String)

    val services = listOf(
        Svc(
            id = "harness",
            name = "Harness",
            keyPage = "https://app.harness.io/",
            perAccount = 2,
            hint = "الحساب الواحد بيشيل مسارين في نفس الوقت. المفتاح بيتعمل من صفحة API Keys جوه الحساب."
        )
    )

    fun svc(id: String) = services.firstOrNull { it.id == id }

    /** صف في الشاشة: مفعّل ولا لأ، وفيه توكن متحفظ ولا لأ */
    data class Row(val id: String, val on: Boolean, val hasToken: Boolean, val hasAcct: Boolean = true)

    val rows = MutableStateFlow<List<Row>>(emptyList())
    val busy = MutableStateFlow(false)
    @Volatile var loadedOnce = false
        private set

    private fun field(id: String, kind: String) = id.uppercase() + "_" + kind

    // ------------------------------------------------------------ قراءة وكتابة المستند المختوم

    private suspend fun readPrimary(): Map<String, Any?>? {
        val d = withTimeoutOrNull(20_000L) { Repo.db.collection("secrets").document(DOC).get().await() } ?: return null
        if (!d.exists()) return null
        return d.data
    }

    /** فك الختم مع حماية: لو المستند مختوم وفك الختم فشل، Seal بيرجع الخريطة الخام (_c بس) — ساعتها مفيش كتابة خالص */
    private fun plain(raw: Map<String, Any?>?): Map<String, Any?>? {
        if (raw == null) return null
        val m = Seal.open(PATH, raw)
        if (raw["_c"] != null && m.size == 1) return null
        return m
    }

    private suspend fun readFromAlt(): Map<String, Any?>? {
        val ctx = Repo.appCtx
        val pin = Repo.sessionPin ?: return null
        val cur = try { Repo.db.app.options.projectId.orEmpty() } catch (_: Exception) { "" }
        for (a in DbSwitch.alts(ctx).filter { it.projectId != cur }) {
            var app: com.google.firebase.FirebaseApp? = null
            try {
                val o = com.google.firebase.FirebaseOptions.Builder().setApiKey(a.apiKey).setApplicationId(a.appId).setProjectId(a.projectId).build()
                app = com.google.firebase.FirebaseApp.initializeApp(ctx.applicationContext, o, "mc" + System.currentTimeMillis())
                withTimeout(20_000L) { com.google.firebase.auth.FirebaseAuth.getInstance(app!!).signInWithEmailAndPassword(Repo.ADMIN_EMAIL, Repo.PREFIX + pin).await() }
                val d = withTimeout(20_000L) { com.google.firebase.firestore.FirebaseFirestore.getInstance(app).collection("secrets").document(DOC).get().await() }
                if (d.exists()) return d.data
            } catch (_: Exception) {
            } finally { try { app?.delete() } catch (_: Exception) {} }
        }
        return null
    }

    suspend fun load(): List<Row> {
        busy.value = true
        try {
            var m = try { plain(readPrimary()) } catch (_: Exception) { null }
            if (m == null) m = try { plain(readFromAlt()) } catch (_: Exception) { null }
            val out = services.map { s ->
                val tok = (m?.get(field(s.id, "TOKEN")) as? String).orEmpty().trim()
                val on = (m?.get(field(s.id, "ON")) as? String) != "0"
                val acct = (m?.get(field(s.id, "ACCT")) as? String).orEmpty().isNotBlank()
                Row(s.id, on && tok.isNotBlank(), tok.isNotBlank(), acct)
            }
            rows.value = out
            loadedOnce = true
            return out
        } finally { busy.value = false }
    }

    /** يقرا المستند، يعدّل الحقول المطلوبة، يختمه من جديد ويكتبه على الأساسي وكل قاعدة بديلة */
    private suspend fun patch(edit: (MutableMap<String, Any?>) -> Unit): String {
        if (Repo.auth.currentUser?.email == null) return "✗ لازم تدخل كأدمن الأول"
        val rawP = try { readPrimary() } catch (_: Exception) { null }
        var m = plain(rawP)
        if (m == null) m = try { plain(readFromAlt()) } catch (_: Exception) { null }
        if (m == null) return "✗ مستند الأسرار ($PATH) مش موجود أو مش مقروء — مش هعمل مستند جديد ناقص"
        val work = HashMap<String, Any?>(m)
        edit(work)
        val blob = Seal.seal(PATH, work) ?: return "✗ مفتاح الختم مش موجود في البناء — مفيش أي كتابة"
        val body = mapOf("_c" to blob)
        val expect = work.keys.toSet()
        try {
            withTimeout(20_000L) {
                Repo.db.collection("secrets").document(DOC).set(body, com.google.firebase.firestore.SetOptions.merge()).await()
            }
        } catch (e: Exception) {
            return "✗ الحفظ على الأساسي فشل: " + (e.message ?: "").take(90).ifBlank { "مفيش رد" }
        }
        val alts = mirror(body, expect)
        return (listOf("✓ اتحفظ على الأساسي") + alts).joinToString("\n")
    }

    private suspend fun mirror(body: Map<String, Any>, expect: Set<String>): List<String> = withContext(Dispatchers.IO) {
        val ctx = Repo.appCtx
        val cur = try { Repo.db.app.options.projectId.orEmpty() } catch (_: Exception) { "" }
        val others = DbSwitch.alts(ctx).filter { it.projectId != cur }
        if (others.isEmpty()) return@withContext emptyList()
        val pin = Repo.sessionPin ?: return@withContext others.map { "• ${it.projectId}: مش مسجل (ادخل الإدارة بالرقم السري عشان يتكتب عليه)" }
        val out = ArrayList<String>()
        for (a in others) {
            var app: com.google.firebase.FirebaseApp? = null
            try {
                val o = com.google.firebase.FirebaseOptions.Builder().setApiKey(a.apiKey).setApplicationId(a.appId).setProjectId(a.projectId).build()
                app = com.google.firebase.FirebaseApp.initializeApp(ctx.applicationContext, o, "mm" + System.currentTimeMillis())
                withTimeout(20_000L) { com.google.firebase.auth.FirebaseAuth.getInstance(app!!).signInWithEmailAndPassword(Repo.ADMIN_EMAIL, Repo.PREFIX + pin).await() }
                val doc = com.google.firebase.firestore.FirebaseFirestore.getInstance(app).collection("secrets").document(DOC)
                withTimeout(20_000L) { doc.set(body, com.google.firebase.firestore.SetOptions.merge()).await() }
                val back = withTimeout(20_000L) { doc.get().await() }
                val got = Seal.open(PATH, back.data ?: emptyMap()).keys
                out.add(if (got.containsAll(expect)) "✓ ${a.projectId}: اتسجل" else "✗ ${a.projectId}: القراءة بعد الكتابة مش مطابقة")
            } catch (e: Exception) {
                val t = (e.message ?: "").take(90)
                out.add("✗ ${a.projectId}: " + when {
                    t.contains("PERMISSION_DENIED", true) -> "مرفوض (الرقم السري أو القواعد على القاعدة دي)"
                    t.contains("password", true) || t.contains("credential", true) || t.contains("INVALID_LOGIN", true) -> "دخول الإدارة فشل على القاعدة دي"
                    else -> t.ifBlank { "مفيش رد" }
                })
            } finally { try { app?.delete() } catch (_: Exception) {} }
        }
        out
    }

    // ------------------------------------------------------------ الإجراءات

    /** كل حسابات Harness المسجلة، بترتيب ثابت. الحساب الأول هو HARNESS_TOKEN، واللي بعده HARNESS2_TOKEN وهكذا. */
    suspend fun accounts(): List<Row> {
        var m = try { plain(readPrimary()) } catch (_: Exception) { null }
        if (m == null) m = try { plain(readFromAlt()) } catch (_: Exception) { null }
        val map = m ?: return emptyList()
        val ids = ArrayList<String>()
        if ((map["HARNESS_TOKEN"] as? String).orEmpty().isNotBlank()) ids.add("harness")
        var i = 2
        while ((map["HARNESS" + i + "_TOKEN"] as? String).orEmpty().isNotBlank()) {
            ids.add("harness$i"); i++
        }
        return ids.map { id ->
            val tok = (map[field(id, "TOKEN")] as? String).orEmpty().trim()
            val on = (map[field(id, "ON")] as? String) != "0"
            val acct = (map[field(id, "ACCT")] as? String).orEmpty().isNotBlank()
            Row(id, on && tok.isNotBlank(), tok.isNotBlank(), acct)
        }
    }

    /** أول معرّف فاضي لإضافة حساب جديد */
    suspend fun nextId(): String {
        val cur = accounts().map { it.id }.toSet()
        if ("harness" !in cur) return "harness"
        var i = 2
        while ("harness$i" in cur) i++
        return "harness$i"
    }

    suspend fun setToken(id: String, token: String): String {
        val t = token.trim()
        if (t.length < 8) return "✗ التوكن قصير أوى — انسخه كامل"
        val r = patch { m ->
            m[field(id, "TOKEN")] = t
            m[field(id, "ON")] = "1"
        }
        if (r.startsWith("✓")) load()
        return r
    }

    /**
     * تجهيز الحساب من التوكن لوحده: بيقرا الحساب والـorg والـproject من Harness نفسه،
     * بيحفظهم، وبعدها بيعمل خط الأنابيب. مفيش أي حاجة المستخدم يلصقها غير التوكن.
     * العقد (من الوكيل التاني): GET /gateway/api/accounts ثم /ng/api/organizations و /ng/api/projects.
     */
    suspend fun autoSetup(id: String): String {
        val f = fields(id)
        val t = f["TOKEN"].orEmpty()
        if (t.isBlank()) return "✗ حط التوكن الأول"
        val h = mapOf("x-api-key" to t, "Accept" to "application/json")
        val base = "https://app.harness.io"
        var acc = ""
        var accName = ""
        // ١) الحساب من الـAPI: /gateway/ng/api/user/currentUser (المسار اللي بيشتغل فعلًا بالتوكن)
        val cu = Http.call("GET", base + "/gateway/ng/api/user/currentUser", h)
        if (cu.code == -1) return "✗ مفيش اتصال بـHarness"
        if (cu.code in 200..299) {
            try {
                val d = JSONObject(cu.body).optJSONObject("data")
                acc = d?.optString("defaultAccountId").orEmpty().trim()
                if (acc.isBlank()) {
                    val arr = d?.optJSONArray("accounts")
                    val o = if (arr != null && arr.length() > 0) arr.optJSONObject(0) else null
                    acc = (o?.optString("accountIdentifier").orEmpty().ifBlank { o?.optString("identifier").orEmpty() }).trim()
                    accName = o?.optString("accountName").orEmpty().trim()
                }
            } catch (_: Exception) { }
        }
        // ٢) لو الـAPI مردش بالحساب: التوكن نفسه شكله pat.<account>.<id>.<secret>
        if (acc.isBlank()) {
            val parts = t.split(".")
            if (parts.size >= 3 && parts[1].length >= 6 && parts[1].all { it.isLetterOrDigit() }) acc = parts[1]
        }
        if (acc.isBlank()) return "✗ التوكن شغال بس مفيش حساب ظاهر — اتأكد إن التوكن بتاع حساب Harness"
        var org = "default"
        val og = Http.call("GET", base + "/gateway/ng/api/organizations?accountIdentifier=" + acc + "&pageSize=100", h)
        if (og.code in 200..299) {
            try {
                val c = JSONObject(og.body).optJSONObject("data")?.optJSONArray("content")
                val id0 = c?.optJSONObject(0)?.optString("identifier").orEmpty()
                if (id0.isNotBlank()) org = id0
            } catch (_: Exception) { }
        }
        var prj = "default_project"
        var pj = Http.call("GET", base + "/gateway/ng/api/projects?accountIdentifier=" + acc + "&orgIdentifier=" + org + "&pageSize=100", h)
        if (pj.code !in 200..299) pj = Http.call("GET", base + "/gateway/ng/api/projects?accountIdentifier=" + acc + "&pageSize=100", h)
        if (pj.code in 200..299) {
            try {
                val c = JSONObject(pj.body).optJSONObject("data")?.optJSONArray("content")
                val id0 = c?.optJSONObject(0)?.optString("identifier").orEmpty()
                if (id0.isNotBlank()) prj = id0
            } catch (_: Exception) { }
        }
        val r = patch { m ->
            m[field(id, "ACCT")] = acc
            m[field(id, "ORG")] = org
            m[field(id, "PROJ")] = prj
        }
        if (!r.startsWith("✓")) return r
        val v = Harness.verify(t, acc, org, prj)
        val head = "✓ اتقرا من التوكن: " + (if (accName.isNotBlank()) accName + " (" + acc + ")" else acc) + " · " + org + " · " + prj
        return if (v.startsWith("✓")) head + "\n" + v else head + "\n✗ خط الأنابيب: " + v
    }

    suspend fun setOn(id: String, on: Boolean): String {
        val r = patch { m -> m[field(id, "ON")] = if (on) "1" else "0" }
        if (r.startsWith("✓")) load()
        return r
    }

    suspend fun remove(id: String): String {
        val r = patch { m ->
            m.remove(field(id, "TOKEN"))
            m[field(id, "ON")] = "0"
        }
        if (r.startsWith("✓")) load()
        return r
    }

    /**
     * فحص حقيقي للتوكن. مسار Harness لسه مستني عقد الـAPI من الوكيل التاني، ومفيش تخمين:
     * لما العقد يوصل بيتكتب هنا طلب واحد بالتوكن ورد الخدمة زي ما هي (نجاح أو الخطأ الحقيقي).
     */
    /** التوكن من المستند المختوم — للاستخدام الداخلي بس، مابيتعرضش في الشاشة ولا في أي رسالة */
    private suspend fun fields(id: String): Map<String, String> {
        var m = try { plain(readPrimary()) } catch (_: Exception) { null }
        if (m == null) m = try { plain(readFromAlt()) } catch (_: Exception) { null }
        if (m == null) return emptyMap()
        val out = HashMap<String, String>()
        for (k in listOf("TOKEN", "ACCT", "ORG", "PROJ", "PIPE")) {
            (m[field(id, k)] as? String)?.trim()?.takeIf { it.isNotBlank() }?.let { out[k] = it }
        }
        return out
    }

    /** سياق تنفيذ Harness من المستند المختوم — داخلي، مابيتعرضش في الشاشة */
    suspend fun ctx(id: String): Harness.Ctx? {
        val f = fields(id)
        val t = f["TOKEN"].orEmpty()
        val a = f["ACCT"].orEmpty()
        if (t.isBlank() || a.isBlank()) return null
        return Harness.Ctx(
            t, a,
            f["ORG"].orEmpty().ifBlank { "default" },
            f["PROJ"].orEmpty().ifBlank { "default" },
            f["PIPE"].orEmpty().ifBlank { Harness.PIPE_ID }
        )
    }

    suspend fun hasAccount(id: String): Boolean = fields(id)["ACCT"] != null

    suspend fun setAccount(id: String, acct: String, org: String, proj: String): String {
        val r = patch { m ->
            m[field(id, "ACCT")] = acct.trim()
            m[field(id, "ORG")] = org.trim().ifBlank { "default" }
            m[field(id, "PROJ")] = proj.trim().ifBlank { "default" }
        }
        if (r.startsWith("✓")) load()
        return r
    }

    /** فحص حقيقي: بيعمل خط الأنابيب على الحساب، ونجاحه معناه التوكن والحساب مضبوطين */
    suspend fun verify(id: String): String {
        if (!id.startsWith("harness")) return "✗ خدمة مش معروفة"
        val f = fields(id)
        val t = f["TOKEN"].orEmpty()
        if (t.isBlank()) return "✗ حط التوكن الأول"
        val acct = f["ACCT"].orEmpty()
        if (acct.isBlank()) return "✗ محتاج Account ID من Harness الأول"
        val r = Harness.verify(t, acct, f["ORG"].orEmpty(), f["PROJ"].orEmpty())
        if (r.startsWith("✓")) {
            patch { m -> m[field(id, "PIPE")] = Harness.PIPE_ID }
        }
        return r
    }

    /** عقد الـPool: كل خدمة مفعّلة، بعدد مساراتها. نفس القاعدة اللي بيستخدمها قسم GitHub */
    fun nodes(): List<Pool.Node> = rows.value.filter { it.on && it.hasToken }.mapNotNull { r ->
        svc(r.id)?.let { Pool.Node(it.id, it.name, it.perAccount) }
    }

    /** أسماء المسارات للعرض */
    fun lanes(): List<String> = Pool.lanes(nodes()).mapIndexed { i, n -> "${n.label} #${i + 1}" }
}

/** واجهة التبويب */
@Composable
fun MachinesCard() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val rows by Machines.rows.collectAsState()
    val busy by Machines.busy.collectAsState()
    var msg by remember { mutableStateOf("") }
    var tick by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) { if (!Machines.loadedOnce) Machines.load() }

    Column(Modifier.fillMaxWidth().padding(2.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            "خدمات الترميز الخارجية. التوكن بيتحفظ مختوم في مستند الأسرار على القاعدة (أدمن بس)، والتطبيق بيوزّع الشرائح على كل المسارات الشغالة.",
            fontSize = 12.sp, color = C.Muted
        )

        for (s in Machines.services) {
            val r = rows.firstOrNull { it.id == s.id }
            val has = r?.hasToken == true
            val on = r?.on == true
            var tok by remember(tick, s.id) { mutableStateOf("") }
            var edit by remember(tick, s.id, has) { mutableStateOf(!has) }
            var delAsk by remember(tick, s.id) { mutableStateOf(false) }

            Column(
                Modifier.fillMaxWidth().background(C.Card2, RoundedCornerShape(14.dp)).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(s.name, color = C.Soft, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                        Text(
                            if (!has) "مفيش توكن" else if (on) "شغال — ${s.perAccount} مسار" else "متوقف",
                            color = if (!has) C.Muted else if (on) C.Green else C.Muted, fontSize = 12.sp
                        )
                    }
                    Switch(
                        checked = on && has,
                        enabled = has && !busy,
                        onCheckedChange = { v ->
                            scope.launch { msg = "…"; msg = Machines.setOn(s.id, v); tick++ }
                        }
                    )
                }
                Text(s.hint, fontSize = 11.sp, color = C.Muted)

                if (s.id == "harness" && r?.hasAcct == false) {
                    var acct by remember(tick, s.id) { mutableStateOf("") }
                    Field("Account ID (من رابط الحساب في Harness)", acct, { acct = it.trim() }, ltr = true)
                    GhostButton("حفظ الحساب", {
                        scope.launch {
                            msg = "…"; msg = Machines.setAccount(s.id, acct, "default", "default"); tick++
                        }
                    }, h = 38.dp, enabled = !busy && acct.isNotBlank())
                }
                if (!has || edit) {
                    Field("توكن ${s.name}", tok, { tok = it.trim() }, secret = true, ltr = true)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        BrandButton(if (has) "تغيير التوكن" else "حفظ وتفعيل", {
                            scope.launch {
                                msg = "…"; msg = Machines.setToken(s.id, tok)
                                if (msg.startsWith("✓")) { tok = ""; edit = false }; tick++
                            }
                        }, h = 40.dp, enabled = !busy && tok.isNotBlank())
                        GhostButton("إنشاء مفتاح", {
                            try {
                                ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(s.keyPage)))
                            } catch (_: Exception) { msg = "✗ مفيش متصفح" }
                        }, h = 40.dp)
                        if (has) GhostButton("إلغاء", { edit = false; tok = "" }, h = 40.dp)
                    }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        GhostButton("تحقق", {
                            scope.launch { msg = "…"; msg = Machines.verify(s.id) }
                        }, h = 38.dp, enabled = !busy && r?.hasAcct != false)
                        GhostButton("تغيير", { edit = true }, h = 38.dp)
                        GhostButton(if (delAsk) "تأكيد الحذف" else "حذف", {
                            if (!delAsk) delAsk = true else scope.launch {
                                msg = "…"; msg = Machines.remove(s.id); delAsk = false; edit = true; tick++
                            }
                        }, h = 38.dp, enabled = !busy)
                    }
                }
            }
        }

        val lanes = Machines.lanes()
        Column(Modifier.fillMaxWidth().background(C.Card2, RoundedCornerShape(14.dp)).padding(12.dp)) {
            Text("التوزيع", color = C.Soft, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            Spacer(Modifier.height(4.dp))
            if (lanes.isEmpty()) {
                Text("مفيش مسار شغال. فعّل خدمة وحط توكنها عشان الشغل يتوزع.", fontSize = 12.sp, color = C.Muted)
            } else {
                Text("${lanes.size} مسار: " + lanes.joinToString("، "), fontSize = 12.sp, color = C.Green)
                Text("كل شريحة بتتقسم بالعدل على المسارات دي، ولو مسار فشل شغله بيتوزع على الباقي.", fontSize = 11.sp, color = C.Muted)
            }
        }

        if (msg.isNotBlank() && msg != "…") Text(msg, fontSize = 12.sp, color = if (msg.startsWith("✓")) C.Green else if (msg.startsWith("✗")) C.Red else C.Muted)
    }
}
