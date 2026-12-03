package com.filmko.app

/**
 * سر تيليجرام على GitHub Actions: الوركفلو بيقرا TG_BOT_TOKEN و TG_CHAT_ID من أسرار المستودع،
 * مش من القاعدة. فالإيقاف والحذف لازم يمسحوا السر من كل مستودع مجهّز، والتشغيل يرجّعه.
 */
object TgSync {
    private const val NAME = "TG_BOT_TOKEN"
    private const val CHAT = "TG_CHAT_ID"

    private fun hdr(tok: String) = mapOf(
        "Authorization" to "Bearer $tok",
        "Accept" to "application/vnd.github+json"
    )

    private fun repos(): List<Sources.Src> =
        Sources.items(Sources.VIDEO).filter {
            it.enabled && it.key.isNotBlank() && (it.extra["repo"] ?: "").isNotBlank()
        }

    /** يمسح TG_BOT_TOKEN من كل مستودع مجهّز، فمفيش إرسال من GitHub */
    suspend fun clear(): String {
        val rs = repos()
        if (rs.isEmpty()) return "⚠ مفيش مستودع مجهّز — مفيش سر GitHub يتشال"
        var ok = 0
        val bad = ArrayList<String>()
        for (s in rs) {
            val repo = s.extra["repo"].orEmpty()
            val r = try {
                Http.call("DELETE", "https://api.github.com/repos/$repo/actions/secrets/$NAME", hdr(s.key))
            } catch (_: Exception) { null }
            // 404 = السر مش موجود أصلًا في المستودع ده، يعني الإيقاف حاصل فعلًا. مش فشل.
            if (r != null && (r.code in 200..299 || r.code == 404)) ok++ else bad.add(repo + " (" + (r?.code ?: -1) + ")")
        }
        return if (bad.isEmpty()) "✓ سر $NAME اتشال من $ok مستودع — GitHub مابقاش يبعت"
        else "⚠ اتشال من $ok وفشل في: " + bad.joinToString("، ")
    }

    /** يرجّع TG_BOT_TOKEN و TG_CHAT_ID على كل مستودع مجهّز */
    suspend fun restore(token: String, chat: String): String {
        if (token.isBlank()) return "✗ مفيش توكن يترجّع"
        val rs = repos()
        if (rs.isEmpty()) return "⚠ مفيش مستودع مجهّز — السر هيتحط أول ما يتجهّز مستودع"
        var ok = 0
        val bad = ArrayList<String>()
        for (s in rs) {
            val repo = s.extra["repo"].orEmpty()
            val a = try { CloudBackup.setRepoSecret(s, repo, NAME, token) } catch (_: Exception) { false }
            val b = if (chat.isNotBlank()) try { CloudBackup.setRepoSecret(s, repo, CHAT, chat) } catch (_: Exception) { false } else true
            if (a && b) ok++ else bad.add(repo)
        }
        return if (bad.isEmpty()) "✓ السر رجع على $ok مستودع"
        else "⚠ رجع على $ok وفشل في: " + bad.joinToString("، ")
    }
}
