package com.filmko.app

/**
 * علامات توقيت بدء التشغيل (أمر عادل 5:59): ضغط → طلب البيانات → أول بايت من المصدر → أول فريم.
 * بتتحسب من جوّه التطبيق على الجهاز، وبتتعرض مرة واحدة بعد أول فريم عشان تتقاس على نفس العمل.
 */
object TStart {
    @Volatile var pressAt = 0L
    @Volatile var docAt = 0L      // خلص طلب الملف الثابت (المرايا + المفتاح)
    @Volatile var reqAt = 0L      // بداية فتح مصدر الفيديو
    @Volatile var byteAt = 0L     // أول بايت رجع من المصدر
    @Volatile var frameAt = 0L    // أول فريم ظهر
    @Volatile var srcMs = 0L      // زمن الووركر (حل الرابط) لو حصل

    fun begin() {
        pressAt = System.currentTimeMillis()
        docAt = 0L; reqAt = 0L; byteAt = 0L; frameAt = 0L; srcMs = 0L
    }

    fun markDoc() { if (docAt == 0L) docAt = System.currentTimeMillis() }
    fun markReq() { if (reqAt == 0L) reqAt = System.currentTimeMillis() }
    fun markByte() { if (byteAt == 0L) byteAt = System.currentTimeMillis() }
    fun markFrame() { if (frameAt == 0L) frameAt = System.currentTimeMillis() }
    fun markSrc(ms: Long) { if (srcMs == 0L) srcMs = ms }

    // عدد التوقفات (buffering) في آخر دقيقة: مقياس التقطيع
    private val stalls = java.util.concurrent.ConcurrentLinkedQueue<Long>()
    fun stall() {
        val now = System.currentTimeMillis()
        stalls.add(now)
        while (true) { val h = stalls.peek() ?: break; if (now - h > 60_000L) stalls.poll() else break }
    }
    fun stallsPerMin(): Int = stalls.size

    private fun d(t: Long): String {
        if (pressAt == 0L) return "-"
        if (t == 0L) return "-"
        return java.lang.String.format(java.util.Locale.US, "%.2f", (t - pressAt) / 1000.0)
    }

    /** سطر واحد للمستخدم/المطوّر: إجمالي البدء وتفصيله */
    fun line(): String {
        if (pressAt == 0L) return ""
        val total = if (frameAt == 0L) "-" else d(frameAt)
        return "بدء التشغيل: ${total}s  (بيانات ${d(docAt)} · مصدر ${d(byteAt)} · فريم ${d(frameAt)} · ووركر ${srcMs}ms · توقفات/د ${stallsPerMin()})"
    }
}
