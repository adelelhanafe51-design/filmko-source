# خدمة الدومينات المجانية + SSL مجاني

## المطلوب (مرة واحدة)
1. دومين واحد عندك على Cloudflare (أي دومين، مثلًا example.com). منه بتطلع الدومينات الفرعية المجانية.
2. توكن Cloudflare بصلاحية **Zone → DNS → Edit** على الدومين ده بس.

## النشر
```
npm i -g wrangler && wrangler login
wrangler kv namespace create DOMAINS      # انسخ الـ id في wrangler.toml
# عدّل BASE_DOMAIN في wrangler.toml
wrangler secret put CF_API_TOKEN
wrangler secret put CF_ZONE_ID
wrangler deploy
```
بعدها حط رابط الـ Worker في `index.html` (ثابت API وثابت BASE)، وارفع `index.html` على GitHub Pages أو Cloudflare Pages.

## الربط بالتطبيق
لوحة الإدارة ← المحتوى ← QR ← «دومين مجاني»: الصق رابط الـ Worker واحفظ. بعدها اكتب الاسم واضغط «احجز واربط»: التطبيق يحجز، يجهّز موقع GitHub Pages، يستنى الشهادة، ويعتمد الدومين للـ QR.

## الشهادة (SSL)
السجل CNAME بيتعمل **DNS-only** وGitHub Pages بيصدر شهادة Let's Encrypt مجانًا لوحده (من دقايق لساعة). التطبيق بيفعّل «Enforce HTTPS» أول ما تجهز.

## الحماية
- الاسم محقق (3–40 حرف) والأسماء النظامية محجوزة (RESERVED).
- الوجهة لازم استضافة مجانية معروفة فقط (github.io وغيرها) فمفيش توجيه لعناوين عشوائية.
- 5 حجوزات/يوم لكل IP، وحد أقصى لكل حساب (MAX_PER_TARGET).
- الحذف بمفتاح إدارة بيظهر مرة واحدة (متخزن كـ hash بس).
