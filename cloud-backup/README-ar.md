# نسخة احتياطية سحابية إلى سحابية (من غير الهاتف)
بتشتغل على GitHub Actions كل 6 ساعات: بتقرأ Firestore وتعمل ملف مشفر AES-256-GCM وتحطه في مستودعك الخاص (وفي أماكن إضافية ملكك لو ضفتها). مفيش حاجة بتمر على الهاتف.

## التجهيز (مرة واحدة)
1. من التطبيق: الإدارة ← النسخ الاحتياطي ← أضف مكان (توكن GitHub + مستودع خاص) ← «تثبيت ملفات النسخ السحابي». أو انسخ محتويات المجلد ده يدويًا لمستودع خاص.
2. Firebase Console ← Project settings ← Service accounts ← Generate new private key.
3. في المستودع: Settings ← Secrets and variables ← Actions ← New repository secret:
   - `FIREBASE_SERVICE_ACCOUNT` = محتوى ملف JSON كله.
   - `BACKUP_PASSPHRASE` = كلمة سر التشفير (8 حروف أو أكتر). نفس كلمة السر اللي بتحطها في التطبيق للاستعادة. اكتبها بنفسك في GitHub، ماتبعتهاش لحد.
   - اختياري لأماكن إضافية: `EXTRA_GITHUB_REPOS` (مثال: user/repo2,user2/repo3 بفاصلة) و`EXTRA_GITHUB_TOKEN`، و`GITLAB_PROJECT` (user/repo) و`GITLAB_TOKEN`.
4. Actions ← Filmko cloud backup ← Run workflow (force=true) للتجربة.
5. الإشعارات: GitHub بيبعتلك إيميل لو فشل (Settings ← Notifications ← Actions). والتطبيق بيقرأ `backups/status.json` ويظهرلك الحالة وبينبهك لو آخر فحص فشل أو قديم.
## الاستعادة
من التطبيق: الإدارة ← النسخ الاحتياطي ← عرض كل النسخ ← استعادة (بكلمة السر). تشتغل كمان في وضع الطوارئ لو Firebase وقع (بعد ما تفعّل قاعدة جديدة).
## ملاحظات
- النسخة بتتخطى الرفع لو مفيش تغيير (تزايدية)، وبيتحتفظ بآخر 30 نسخة.
- ملفات الفيديو نفسها مش جوه النسخة: بس روابطها ومفاتيح فك تشفيرها.
