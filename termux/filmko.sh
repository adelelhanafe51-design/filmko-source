#!/data/data/com.termux/files/usr/bin/bash
# Filmko — سكربت Termux واحد: يرفع المشروع إلى GitHub، يبني APK عبر GitHub Actions، وينزّله إلى Download.
# التشغيل:  bash ~/filmko/termux/filmko.sh
# اختياري:  REPO=اسمك/اسم-المستودع  GS_FILE=/مسار/google-services.json  bash filmko.sh
set -euo pipefail

REPO_NAME="${REPO_NAME:-filmko}"
GS_FILE="${GS_FILE:-$HOME/storage/downloads/google-services.json}"
PROJECT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OUT_DIR="$HOME/storage/downloads"
KEY_DIR="$HOME/.filmko"
WORKFLOW="android.yml"

say() { printf '\n\033[1;32m==> %s\033[0m\n' "$*"; }
warn() { printf '\n\033[1;33m! %s\033[0m\n' "$*"; }
die() { printf '\n\033[1;31m✗ %s\033[0m\n' "$*" >&2; exit 1; }

# ---------- 1) تجهيز Termux ----------
say "تجهيز Termux"
if [ ! -d "$HOME/storage" ]; then
  termux-setup-storage || true
  sleep 5
fi
[ -d "$OUT_DIR" ] || die "لم يتم منح إذن التخزين. شغّل: termux-setup-storage ثم أعد تشغيل السكربت."
pkg update -y >/dev/null 2>&1 || true
pkg install -y git gh openjdk-17 jq curl coreutils >/dev/null

GS_OK=1
[ -f "$GS_FILE" ] || GS_OK=0   # لو مش موجود: نكمل طالما الـ Secret متسجّل من قبل على GitHub

# ---------- 2) تسجيل الدخول إلى GitHub ----------
if ! gh auth status >/dev/null 2>&1; then
  say "تسجيل الدخول إلى GitHub (هيظهر كود، افتح الرابط وأدخله)"
  gh auth login -h github.com -p https -w -s repo,workflow
fi
gh auth setup-git
GH_USER="$(gh api user -q .login)"
REPO="${REPO:-$GH_USER/$REPO_NAME}"
say "المستودع: $REPO"

# ---------- 3) مفتاح التوقيع (يبقى على الهاتف وفي GitHub Secrets فقط) ----------
mkdir -p "$KEY_DIR"; chmod 700 "$KEY_DIR"
if [ ! -f "$KEY_DIR/filmko.jks" ]; then
  say "إنشاء مفتاح التوقيع"
  head -c 16 /dev/urandom | od -An -tx1 | tr -d ' \n' > "$KEY_DIR/pass"
  P="$(cat "$KEY_DIR/pass")"
  keytool -genkeypair -keystore "$KEY_DIR/filmko.jks" -alias filmko -keyalg RSA -keysize 2048 \
    -validity 10000 -storepass "$P" -keypass "$P" -dname "CN=Filmko, O=Filmko, C=EG" >/dev/null
  chmod 600 "$KEY_DIR/filmko.jks" "$KEY_DIR/pass"
  warn "احتفظ بنسخة من مجلد $KEY_DIR — فقدانه يمنع تحديث التطبيق فوق نسخة مثبتة."
fi
KS_PASS="$(cat "$KEY_DIR/pass")"

# ---------- 4) فحص أن الكود الجديد موجود (يمنع بناء نسخة قديمة) ----------
say "فحص نسخة الكود"
ICONS="$PROJECT_DIR/app/src/main/java/com/filmko/app/Icons.kt"
[ -f "$ICONS" ] || die "ملف Icons.kt غير موجود في $PROJECT_DIR — المشروع مش مكتمل."
if [ "$(grep -c PhoneDevice "$ICONS" || true)" = "0" ]; then
  die "الكود في $PROJECT_DIR قديم (التعديلات الجديدة مش موجودة).
فك filmko-project.zip داخل هذا المجلد بعد ما تحذف محتواه، وأعد التشغيل."
fi
say "الكود الجديد موجود ✓"

# ---------- 5) المستودع ----------
cd "$PROJECT_DIR"
[ -d .git ] || git init -q -b main
git config user.name >/dev/null 2>&1 || git config user.name "$GH_USER"
git config user.email >/dev/null 2>&1 || git config user.email "$GH_USER@users.noreply.github.com"
if ! gh repo view "$REPO" >/dev/null 2>&1; then
  say "إنشاء مستودع خاص"
  gh repo create "$REPO" --private >/dev/null
fi
REMOTE="https://github.com/$REPO.git"
if git remote get-url origin >/dev/null 2>&1; then
  git remote set-url origin "$REMOTE"
else
  git remote add origin "$REMOTE"
fi

say "رفع الأسرار (Secrets)"
if [ "$GS_OK" = 1 ]; then
  gh secret set GOOGLE_SERVICES_JSON -R "$REPO" -b "$(base64 -w0 "$GS_FILE")"
else
  gh secret list -R "$REPO" 2>/dev/null | grep -q GOOGLE_SERVICES_JSON \
    || die "لم أجد google-services.json في: $GS_FILE ولا Secret بنفس الاسم على GitHub.
نزّله من Firebase Console وضعه في مجلد Download."
  warn "google-services.json مش في Download، هستخدم النسخة المحفوظة على GitHub."
fi
gh secret set KEYSTORE_B64         -R "$REPO" -b "$(base64 -w0 "$KEY_DIR/filmko.jks")"
gh secret set KEYSTORE_PASSWORD    -R "$REPO" -b "$KS_PASS"
gh secret set KEY_ALIAS            -R "$REPO" -b "filmko"
gh secret set KEY_PASSWORD         -R "$REPO" -b "$KS_PASS"

# رابط صفحة التحميل (GitHub Pages في مستودع عام منفصل) يدخل التطبيق وقت البناء
# للخصوصية: SITE_OWNER=اسم-حساب-أو-منظمة-محايد  → الصفحة على https://اسم.github.io (من غير اسم حسابك ولا اسم مستودع)
SITE_OWNER="${SITE_OWNER:-$GH_USER}"
SO_LC="$(echo "$SITE_OWNER" | tr 'A-Z' 'a-z')"
if [ "$SITE_OWNER" != "$GH_USER" ]; then
  SITE_REPO="$SITE_OWNER/$SO_LC.github.io"; SITE_URL="https://$SO_LC.github.io"
else
  SITE_REPO="$GH_USER/filmko-site"; SITE_URL="https://$SO_LC.github.io/filmko-site"
fi
mkdir -p app/src/main/assets
printf '%s' "$SITE_URL" > app/src/main/assets/site.txt

say "رفع الكود"
git add -A
git commit -qm "Filmko build $(date +%F-%H%M)" || true
if ! git push -u origin HEAD:main 2>/dev/null; then
  # المستودع فيه محتوى مختلف: نسأل قبل الاستبدال (لو مفيش تيرمنال تفاعلي نوقف)
  if [ -t 0 ]; then
    read -rp "المستودع يحتوي على ملفات مختلفة. استبدالها بمشروع Filmko؟ (اكتب yes): " ANS
    [ "$ANS" = "yes" ] || die "تم الإلغاء"
    git push -u --force origin HEAD:main
  else
    die "تعذر الرفع: المستودع فيه محتوى مختلف. شغّل السكربت من التيرمنال مباشرة."
  fi
fi

# ---------- 6) البناء ----------
say "بدء البناء على GitHub Actions"
# نسجّل آخر تشغيل قبل البدء، وننتظر تشغيلاً جديداً أحدث منه (بدون الاعتماد على التوقيت)
LAST_ID="$(gh run list -R "$REPO" --workflow "$WORKFLOW" --limit 1 --json databaseId -q '.[0].databaseId' 2>/dev/null || true)"
LAST_ID="${LAST_ID:-0}"
gh workflow run "$WORKFLOW" -R "$REPO" --ref main || die "تعذر تشغيل البناء. تأكد أن ملف android.yml موجود في المستودع."

RUN=""
for _ in $(seq 1 60); do
  RUN="$(gh run list -R "$REPO" --workflow "$WORKFLOW" --limit 5 --json databaseId \
        -q "[.[] | select(.databaseId > $LAST_ID)] | .[0].databaseId // empty" 2>/dev/null || true)"
  [ -n "$RUN" ] && break
  sleep 3
done
[ -n "$RUN" ] || die "لم يبدأ البناء. افتح تبويب Actions في المستودع وتأكد منه."
say "رقم التشغيل: $RUN (ممكن ياخد حوالي 10 دقايق)"

if ! gh run watch "$RUN" -R "$REPO" --exit-status; then
  ERR="$OUT_DIR/filmko-error.log"
  gh run view "$RUN" -R "$REPO" --log-failed > "$ERR" 2>&1 || true
  say "فشل البناء — أهم الأخطاء:"
  grep -E "^e: |error:|What went wrong|FAILED|Execution failed" "$ERR" | head -40 || true
  die "السجل الكامل: $ERR
ابعته لي وأنا أصلح الكود، وبعدها أعد تشغيل نفس السكربت."
fi

# ---------- 7) التنزيل ----------
say "تنزيل APK"
TMP="$OUT_DIR/filmko-apk-tmp"
rm -rf "$TMP"
gh run download "$RUN" -R "$REPO" -n filmko-apk -D "$TMP"
APK="$(find "$TMP" -name '*.apk' | head -n1 || true)"
[ -n "$APK" ] || die "لم أجد ملف APK في الناتج."
cp "$APK" "$OUT_DIR/Filmko.apk"
rm -rf "$TMP"

say "تم! الملف: $OUT_DIR/Filmko.apk"

# ---------- 8) صفحة التحميل + رابط الـ APK (مستودع عام + GitHub Pages، مجاني) ----------
say "نشر صفحة التحميل ورابط التطبيق"
if [ -f "$PROJECT_DIR/site/get.html" ]; then
  gh repo view "$SITE_REPO" >/dev/null 2>&1 || gh repo create "$SITE_REPO" --public >/dev/null || warn "تعذر إنشاء مستودع الصفحة $SITE_REPO"
  SITE_TMP="$(mktemp -d)"
  cp "$PROJECT_DIR/site/get.html" "$SITE_TMP/get.html"
  cp "$PROJECT_DIR/site/get.html" "$SITE_TMP/index.html"
  cp "$OUT_DIR/Filmko.apk" "$SITE_TMP/filmko.apk"   # الـ APK على نفس الموقع: مفيش رابط GitHub ظاهر
  touch "$SITE_TMP/.nojekyll"
  (
    cd "$SITE_TMP"
    git init -q -b main
    git config user.name "$GH_USER"; git config user.email "$GH_USER@users.noreply.github.com"
    git add -A; git commit -qm "site"
    git remote add origin "https://github.com/$SITE_REPO.git"
    git push -q -f origin main
  ) || warn "تعذر رفع الصفحة"
  gh api -X POST "repos/$SITE_REPO/pages" -f "source[branch]=main" -f "source[path]=/" >/dev/null 2>&1 || true
  rm -rf "$SITE_TMP"
  say "الصفحة: $SITE_URL  (أول مرة تاخد دقيقة أو اتنين لتشتغل)"
fi

termux-open "$OUT_DIR/Filmko.apk" 2>/dev/null || true
