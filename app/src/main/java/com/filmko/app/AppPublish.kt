package com.filmko.app

import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.tasks.await

/**
 * نشر التطبيق للصفحة والدومينات من غير ما الجهاز يرفع حاجة: بنركّب workflow على GitHub (publish_apk.yml)
 * بينزّل الـAPK من رابط تدخله وقت التشغيل على github.com وينشره على كل مستودعاتك. هنا بس بنكتب الروابط الثابتة.
 */
object AppPublish {
    private const val TAG = "app-latest"

    fun urlFor(repo: String) = "https://github.com/$repo/releases/download/$TAG/filmko.apk"

    suspend fun install(primary: String, tok: String): Boolean {
        val yml = try { Repo.appCtx.assets.open("publish_apk.yml").bufferedReader().use { it.readText() } } catch (_: Exception) { return false }
        return FlkAdmin.putFile(primary, tok, ".github/workflows/publish_apk.yml", yml, "filmko: publish apk workflow")
    }

    /** يكتب الروابط في الإعدادات ويحدّث صفحات الدومينات */
    suspend fun register(repos: List<String>, domainTok: String): String {
        if (repos.isEmpty()) return "✗ مفيش مستودعات"
        val urls = repos.map { urlFor(it) }
        val data = HashMap<String, Any>()
        data["apkUrls"] = urls
        if ((Repo.appCfg.value["apkUrl"] as? String).orEmpty().isBlank()) data["apkUrl"] = urls.first()
        try { Repo.db.collection("config").document("app").set(data, SetOptions.merge()).await() } catch (e: Exception) { return "✗ تعذر حفظ الروابط" }
        val n = try { Domains.refreshAll(domainTok) } catch (_: Exception) { 0 }
        return "✓ الروابط اتسجلت (${urls.size})" + if (n > 0) "، وصفحات الدومينات اتحدّثت" else ""
    }
}
