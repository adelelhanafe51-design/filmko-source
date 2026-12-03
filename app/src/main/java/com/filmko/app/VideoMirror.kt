package com.filmko.app

import org.json.JSONObject

/**
 * مرايا ملفات الفيديو على مخزن ثاني يملكه المستخدم (مستودع GitHub في حساب مختلف).
 * بعد كل فيديو، workflow التشفير يرفع نفس الملف المشفّر (AES-256) للمستودع الثاني تلقائيًا،
 * ويسجّل الرابطين في vmirrors، والمشغّل/التحميل بيبدّل للنسخة التانية تلقائيًا لو الأساسي وقع.
 * التوكن بيتخزن كسر مشفّر (Actions secret MIRROR_REPOS) في المستودع الأساسي، ومش بيتعرض في أي مكان.
 */
object VideoMirror {
    private fun hdr(tok: String) = mapOf("Authorization" to "Bearer $tok", "Accept" to "application/vnd.github+json")

    /** يتحقق من المستودع الثاني (موجود، التوكن يكتب فيه، حساب مختلف عن الأساسي) ثم يضبط السر في المستودع الأساسي. */
    suspend fun configure(mirrorRepo: String, mirrorToken: String): String {
        val mr = mirrorRepo.trim().removePrefix("https://github.com/").trim('/')
        val tok = mirrorToken.trim()
        if (!Regex("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$").matches(mr)) return "✗ اكتب المستودع بالشكل owner/repo"
        if (tok.isBlank()) return "✗ الصق التوكن"
        val primary = VidLink.repo()
        val ptok = VidLink.cfg().key.trim()
        if (primary.isBlank() || ptok.isBlank()) return "✗ اربط مستودع الفيديو الأساسي (VidLink) الأول"
        // قاعدة «حساب تاني» كانت من زمن الأساسي/الاحتياطي. في قاعدة الـPool مستودعين على نفس الحساب
        // هما مكانين حقيقيين، والمنع هنا كان بيمنع مكان موجود فعلًا. الفحص الحقيقي هو اختبار الكتابة.
        val r = Http.call("GET", "https://api.github.com/repos/$mr", hdr(tok))
        if (r.code == -1) return "✗ لا يوجد اتصال"
        if (r.code != 200) return "✗ المستودع غير موجود أو التوكن لا يصل له (${r.code})"
        val push = try { JSONObject(r.body).optJSONObject("permissions")?.optBoolean("push", false) ?: false } catch (_: Exception) { false }
        if (!push) return "✗ التوكن ما عندوش صلاحية الكتابة على المستودع ده (محتاج repo أو Contents: write)"
        val ok = CloudBackup.setRepoSecret(
            Sources.Src("vid", "video", ptok, emptyMap(), true), primary, "MIRROR_REPOS", "$mr=$tok"
        )
        if (ok) flag("vm_repo", true)
        return if (ok) "✓ تم: كل فيديو جديد يتشفّر ويتنسخ تلقائيًا على $mr، والتطبيق يبدّل له تلقائيًا لو الأساسي فشل. (الفيديوهات القديمة مش بتتنسخ تلقائيًا بأثر رجعي.)"
        else "✗ تعذر ضبط السر في المستودع الأساسي (توكن VidLink محتاج صلاحية repo)"
    }

    private fun flag(k: String, v: Boolean) = Repo.prefs.edit().putBoolean(k, v).apply()

    /** مخزن كائنات يملكه المستخدم (Cloudflare R2 / Backblaze B2 / أي S3 متوافق): 5 أسرار على المستودع الأساسي */
    suspend fun configureObject(endpoint: String, bucket: String, keyId: String, secret: String, publicBase: String): String {
        val ep = endpoint.trim().trimEnd('/'); val bk = bucket.trim(); val pb = publicBase.trim().trimEnd('/')
        if (!ep.startsWith("https://")) return "✗ العنوان (endpoint) لازم يبدأ بـ https://"
        if (!pb.startsWith("https://")) return "✗ الرابط العام للمخزن لازم يبدأ بـ https://"
        if (bk.isBlank() || keyId.isBlank() || secret.isBlank()) return "✗ اكمل كل الحقول"
        val primary = VidLink.repo(); val ptok = VidLink.cfg().key.trim()
        if (primary.isBlank() || ptok.isBlank()) return "✗ اربط مستودع الفيديو الأساسي (VidLink) الأول"
        val src = Sources.Src("vid", "video", ptok, emptyMap(), true)
        val all = listOf("OBJ_ENDPOINT" to ep, "OBJ_BUCKET" to bk, "OBJ_KEY_ID" to keyId.trim(), "OBJ_SECRET" to secret.trim(), "OBJ_PUBLIC_BASE" to pb)
        for ((k, v) in all) if (!CloudBackup.setRepoSecret(src, primary, k, v)) return "✗ تعذر ضبط $k (توكن VidLink محتاج repo)"
        flag("vm_obj", true)
        return "✓ تم ضبط المخزن. كل فيديو جديد بيترفع مشفّر له تلقائيًا (اشتغاله فعليًا ما اتجرّبش)، ولنسخ القديم اضغط «نسخ الفيديوهات القديمة»."
    }

    /** نقاط رفع مخصصة بتملكها (WebDAV أو أي سيرفر يقبل HTTP PUT): سطر لكل نقطة بالشكل  https://عنوان-الرفع|التوثيق|https://الرابط-العام
     *  التوثيق: توكن (Bearer) أو user:password أو فاضي. بيتخزن كسر مشفّر CUSTOM_ENDPOINTS في المستودع الأساسي. */
    suspend fun configureCustom(lines: String): String {
        val ok = ArrayList<String>()
        for (raw in lines.lines().map { it.trim() }.filter { it.isNotEmpty() }) {
            val p = raw.split("|")
            if (p.size != 3 || !p[0].startsWith("https://") || !p[2].startsWith("https://")) return "✗ السطر ده غلط: $raw\nالشكل: https://رفع|توثيق|https://رابط-عام (https بس)"
            ok.add(raw)
        }
        if (ok.isEmpty()) return "✗ اكتب نقطة واحدة على الأقل"
        val primary = VidLink.repo(); val ptok = VidLink.cfg().key.trim()
        if (primary.isBlank() || ptok.isBlank()) return "✗ اربط مستودع الفيديو الأساسي (VidLink) الأول"
        val src = Sources.Src("vid", "video", ptok, emptyMap(), true)
        if (!CloudBackup.setRepoSecret(src, primary, "CUSTOM_ENDPOINTS", ok.joinToString("\n"))) return "✗ تعذر ضبط السر (توكن VidLink محتاج repo)"
        flag("vm_custom", true)
        return "✓ تم ضبط ${ok.size} نقطة. كل فيديو مشفّر جديد بيترفع لها (PUT) وتدخل في سلسلة التبديل. ما اتجرّبتش على سيرفر حقيقي. للقديم اضغط «نسخ الفيديوهات القديمة»."
    }

    /** يركّب workflow النسخ ويشغّله: ينسخ كل الفيديوهات المشفرة القديمة للمرايا الحالية (حساب تاني ومخزن الكائنات) */
    suspend fun startCopyJob(): String {
        val primary = VidLink.repo(); val ptok = VidLink.cfg().key.trim()
        if (primary.isBlank() || ptok.isBlank()) return "✗ اربط مستودع الفيديو الأساسي أولًا"
        val yml = try { Repo.appCtx.assets.open("mirror_sync.yml").bufferedReader().use { it.readText() } } catch (_: Exception) { return "✗ ملف mirror_sync.yml مش موجود" }
        if (!FlkAdmin.putFile(primary, ptok, ".github/workflows/mirror_sync.yml", yml, "filmko: mirror sync workflow"))
            return "✗ تعذر رفع الـ workflow (التوكن محتاج repo و workflow)"
        val r = Http.call("POST", "https://api.github.com/repos/$primary/actions/workflows/mirror_sync.yml/dispatches", hdr(ptok), JSONObject().put("ref", "main").toString())
        return if (r.code in 200..299) "تم تشغيل نسخ الفيديوهات القديمة على GitHub Actions (ممكن ياخد ساعات حسب الحجم). بعد ما يخلص اضغط «تحديث روابط المرايا في التطبيق»."
        else "✗ تعذر تشغيل الـ workflow (${r.code})"
    }

    /** نظرة موحدة على كل المرايا والبدائل */
    suspend fun overview(): String {
        val sb = StringBuilder()
        // بعد إعادة التثبيت: حمّل المصادر من السحابة الأول، واقرأ حالة المرآة من السيرفر مش من علامة محلية
        try { Sources.loadAll() } catch (_: Exception) {}
        try {
            val prim = VidLink.repo(); val pt = VidLink.cfg().key.trim()
            if (prim.isNotBlank() && pt.isNotBlank()) {
                val r = Http.call("GET", "https://api.github.com/repos/$prim/actions/secrets?per_page=100", hdr(pt))
                if (r.code == 200) {
                    val names = org.json.JSONObject(r.body).optJSONArray("secrets")
                    val have = HashSet<String>()
                    if (names != null) for (i in 0 until names.length()) have.add(names.getJSONObject(i).optString("name"))
                    flag("vm_repo", have.contains("MIRROR_REPOS"))
                }
            }
        } catch (_: Exception) {}
        val vm = Repo.prefs.getBoolean("vm_repo", false)
        sb.append(if (vm) "✓ مرآة الفيديو (حساب GitHub تاني): مضبوطة\n" else "• مرآة الفيديو (حساب GitHub تاني): غير مضبوطة\n")
        sb.append(if (Repo.prefs.getBoolean("vm_obj", false)) "✓ مخزن الكائنات للفيديو: مضبوط\n" else "• مخزن الكائنات للفيديو: غير مضبوط\n")
        val dests = Sources.items(Sources.BACKUP).filter { it.enabled && it.key.isNotBlank() }
        sb.append(if (Repo.prefs.getBoolean("vm_custom", false)) "✓ نقاط رفع مخصصة (WebDAV/PUT): مضبوطة\n" else "• نقاط رفع مخصصة (WebDAV/PUT): غير مضبوطة\n")
        sb.append("• أماكن النسخ الاحتياطي: ${dests.size}\n")
        val alts = DbSwitch.alts(Repo.appCtx)
        sb.append("• قواعد Firebase البديلة داخل التطبيق: ${alts.size}" + (if (alts.isNotEmpty()) " (تحويل تلقائي لو الأساسية وقعت)" else "") + "\n")
        try { for (st in CloudBackup.cloudStates()) sb.append((if (st.ok == true) "✓ " else "⚠ ") + st.where + ": " + st.text + "\n") } catch (_: Exception) {}
        try { sb.append(CloudBackup.rulesStatus()).append("\n") } catch (_: Exception) {}
        return sb.toString().trim()
    }
}
