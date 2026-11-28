# Filmko (نسخة Firebase)

تطبيق أندرويد (Kotlin / Compose) على قاعدة Firebase (Firestore + Auth + FCM).

- `app/google-services.json`: إعداد Firebase الأصلي. القاعدة تتغير من جوه التطبيق (الإدارة > قاعدة البيانات) من غير إعادة تثبيت.
- `firestore.rules`: انشرها من Firebase Console أو `firebase deploy --only firestore:rules`.
- `cloud-backup/`: نسخ احتياطي مشفر سحابة لسحابة عبر GitHub Actions (انظر README-ar.md هناك). التطبيق بيظبطه ويراقبه ويرجّع منه.
- `termux/`: سكربتات التشغيل من الموبايل.
- `functions/`: Cloud Functions.
- المفاتيح والأسرار (TMDB، توكنات GitHub، كلمة تشفير النسخ) بتتخزن في Firestore (secrets) أو في إعدادات GitHub، ومش في الكود.
- البناء: `gradle :app:assembleRelease`.
