#!/data/data/com.termux/files/usr/bin/bash
# Filmko — تحديث كامل بأمر واحد:
#   1) ياخد أحدث filmko-update-*.zip من Download ويفكّه فوق مستودع المشروع (من غير ما يمسح حاجة)
#   2) يحدّث الفير بيز والسحابة الأول: مستودع النسخ (القواعد + الحارس السحابي)، ينشر القواعد على الأساسية والبديلة، ويشغّل الحارس
#   3) يبني الـAPK على GitHub Actions
#   4) ينزّل أحدث APK في Download ويفتحه للتثبيت
# مبيطلبش ولا بيطبع أي توكن/سر. الدخول لـ GitHub من gh (كود الجهاز) مرة واحدة بس لو مش مسجّل.
set -uo pipefail

DL="$HOME/storage/downloads"
say()  { printf '\n\033[1;32m==> %s\033[0m\n' "$*"; }
warn() { printf '\033[1;33m! %s\033[0m\n' "$*"; }
die()  { printf '\n\033[1;31m✗ %s\033[0m\n' "$*" >&2; exit 1; }

# ---------- 0) تجهيز ----------
[ -d "$DL" ] || { termux-setup-storage || true; sleep 6; }
[ -d "$DL" ] || die "إذن التخزين مش ممنوح. شغّل: termux-setup-storage"
pkg install -y git gh jq curl unzip coreutils >/dev/null 2>&1 || true
command -v gh >/dev/null && command -v git >/dev/null && command -v unzip >/dev/null || die "ناقص git أو gh أو unzip. شغّل: pkg install git gh unzip jq"
if ! gh auth status >/dev/null 2>&1; then
  say "تسجيل الدخول إلى GitHub (هيظهر كود، افتح الرابط وأدخله)"
  gh auth login -h github.com -p https -w -s repo,workflow || die "تعذر تسجيل الدخول"
fi
gh auth setup-git >/dev/null 2>&1 || true
GH_USER="$(gh api user -q .login 2>/dev/null)"; [ -n "$GH_USER" ] || die "تعذر قراءة حساب GitHub (مفيش نت؟)"

# ---------- 1) الزيب ----------
ZIP="${1:-$(ls -t "$DL"/filmko-update-*.zip 2>/dev/null | head -n1 || true)}"
[ -n "$ZIP" ] && [ -f "$ZIP" ] || die "مفيش ملف filmko-update-*.zip في Download."
say "الملف: $(basename "$ZIP")"
TMP="$(mktemp -d)"; trap 'rm -rf "$TMP"' EXIT
unzip -oq "$ZIP" -d "$TMP" || die "الزيب تالف"
SRC="$TMP/filmko-source"; [ -d "$SRC" ] || die "شكل الزيب غير متوقع (مفيش filmko-source)"
VNAME="$(grep -o 'versionName = "[^"]*"' "$SRC/app/build.gradle.kts" | head -n1 | cut -d'"' -f2)"
say "إصدار التحديث: ${VNAME:-?}"

# مستودع المشروع: أول مكان موجود فيه .git
PROJ="${PROJ:-}"
if [ -z "$PROJ" ]; then
  for d in "$HOME/work/filmko-source" "$HOME/filmko-source" "$HOME/filmko"; do [ -d "$d/.git" ] && PROJ="$d" && break; done
fi
if [ -z "$PROJ" ]; then
  PROJ="$HOME/work/filmko-source"; mkdir -p "$PROJ"
  if gh repo view "$GH_USER/filmko-source" >/dev/null 2>&1; then gh repo clone "$GH_USER/filmko-source" "$PROJ" >/dev/null 2>&1 || true; fi
fi
mkdir -p "$PROJ"; cd "$PROJ" || die "مش قادر أدخل $PROJ"
[ -d .git ] || git init -q -b main
REPO="$(git remote get-url origin 2>/dev/null | sed -E 's#^.*github\.com[:/]##; s#\.git$##')"
if [ -z "$REPO" ]; then
  REPO="$GH_USER/filmko-source"
  gh repo view "$REPO" >/dev/null 2>&1 || gh repo create "$REPO" --private >/dev/null 2>&1 || die "تعذر إنشاء المستودع $REPO"
  git remote add origin "https://github.com/$REPO.git"
fi
say "مستودع المشروع: $REPO  ($PROJ)"
git config user.name  >/dev/null 2>&1 || git config user.name  "$GH_USER"
git config user.email >/dev/null 2>&1 || git config user.email "$GH_USER@users.noreply.github.com"
git pull --no-edit --rebase --autostash origin main >/dev/null 2>&1 || warn "تعذر سحب آخر نسخة من المستودع، هكمل على الموجود"

# فك التحديث فوق المشروع (بيستبدل ملفات الكود ويسيب باقي الملفات)
cp -r "$SRC"/. "$PROJ"/ || die "تعذر نسخ ملفات التحديث"
# الـ workflow بتاع بناء الـAPK لازم يكون موجود في المستودع
if ! ls "$PROJ"/.github/workflows/*.yml >/dev/null 2>&1; then
  mkdir -p "$PROJ/.github/workflows"
  cp "$PROJ/ci/android.yml.txt" "$PROJ/.github/workflows/android.yml"
  warn "ملف بناء الـAPK مكانش موجود: ركّبته من ci/android.yml.txt"
fi

wait_run() {  # wait_run REPO WORKFLOW  → 0 نجح · 1 فشل · 2 ما اشتغلش
  local repo="$1" wf="$2" last id n=0
  last="$(gh run list -R "$repo" --workflow "$wf" --limit 1 --json databaseId -q '.[0].databaseId' 2>/dev/null || true)"; last="${last:-0}"
  until gh workflow run "$wf" -R "$repo" >/dev/null 2>&1; do n=$((n+1)); [ "$n" -ge 10 ] && return 2; sleep 6; done
  id=""
  for _ in $(seq 1 40); do
    id="$(gh run list -R "$repo" --workflow "$wf" --limit 5 --json databaseId -q "[.[]|select(.databaseId>$last)]|.[0].databaseId // empty" 2>/dev/null || true)"
    [ -n "$id" ] && break; sleep 3
  done
  [ -n "$id" ] || return 2
  LAST_RUN="$id"
  gh run watch "$id" -R "$repo" --exit-status >/dev/null 2>&1
}

# مستودع الفيديوهات (workflows + tools): نفس خطوة filmko_update.sh
VID="$GH_USER/filmko-videos"; VDIR="$HOME/work/filmko-videos"
if [ -d "$TMP/filmko-videos" ] && [ -d "$VDIR/.git" ]; then
  say "تحديث مستودع الفيديوهات"
  ( cd "$VDIR" && git pull --no-edit --rebase --autostash >/dev/null 2>&1 || true
    [ -d "$TMP/filmko-videos/.github" ] && { mkdir -p .github; cp -r "$TMP/filmko-videos/.github/." .github/; }
    [ -d "$TMP/filmko-videos/tools" ] && { mkdir -p tools; cp -r "$TMP/filmko-videos/tools/." tools/; }
    git config user.name >/dev/null 2>&1 || git config user.name "$GH_USER"
    git config user.email >/dev/null 2>&1 || git config user.email "$GH_USER@users.noreply.github.com"
    git add -A
    if git diff --cached --quiet; then echo "مستودع الفيديوهات متحدّث بالفعل"; else git commit -qm "filmko: videos update ${VNAME:-}" && git push -q origin HEAD 2>&1 | tail -n2; fi )
fi

# ---------- 2) الفير بيز والسحابة (قبل بناء التطبيق) ----------
say "تحديث الفير بيز والحارس السحابي"
BK="$GH_USER/filmko-backup"
if gh repo view "$BK" >/dev/null 2>&1; then
  BKDIR="$HOME/work/filmko-backup"; mkdir -p "$HOME/work"
  if [ -d "$BKDIR/.git" ]; then git -C "$BKDIR" pull --no-edit --rebase --autostash >/dev/null 2>&1 || true
  else rm -rf "$BKDIR"; gh repo clone "$BK" "$BKDIR" >/dev/null 2>&1 || warn "تعذر سحب $BK"; fi
  if [ -d "$BKDIR/.git" ]; then
    mkdir -p "$BKDIR/.github/workflows" "$BKDIR/backups"
    for f in backup.js bk_rules.js package.json firestore.rules sys_watch.js; do cp "$PROJ/cloud-backup/$f" "$BKDIR/$f"; done
    cp "$PROJ/cloud-backup/.github/workflows/backup.yml" "$BKDIR/.github/workflows/backup.yml"
    cp "$PROJ/cloud-backup/.github/workflows/sys_watch.yml" "$BKDIR/.github/workflows/sys_watch.yml"
    ( cd "$BKDIR" && git config user.name >/dev/null 2>&1 || git config user.name "$GH_USER"
      git config user.email >/dev/null 2>&1 || git config user.email "$GH_USER@users.noreply.github.com"
      git add -A
      if git diff --cached --quiet; then echo "مستودع النسخ متحدّث بالفعل"; else git commit -qm "filmko: rules + sys_watch ${VNAME:-}" && git push -q origin HEAD 2>&1 | tail -n2; fi )
    if gh secret list -R "$BK" 2>/dev/null | grep -q '^FIREBASE_SERVICE_ACCOUNT'; then
      say "نشر قواعد Firestore على الأساسية والبديلة"
      wait_run "$BK" backup.yml; rc=$?
      RS="$(gh api "repos/$BK/contents/backups/rules-status.json" -H 'Accept: application/vnd.github.raw' 2>/dev/null || true)"
      if [ -n "$RS" ] && [ "$(echo "$RS" | jq -r '.ok' 2>/dev/null)" = "true" ]; then echo "✓ القواعد منشورة ومتحقق منها"
      else warn "نشر القواعد: $(echo "$RS" | jq -r '.err // "لسه بيتحقق"' 2>/dev/null) (rc=$rc)"; fi
      say "تشغيل الحارس السحابي"
      wait_run "$BK" sys_watch.yml; rc=$?
      if [ "$rc" = 0 ]; then echo "✓ الحارس السحابي اشتغل"; gh run view "$LAST_RUN" -R "$BK" --log 2>/dev/null | grep -E 'sys_watch:|- \[[012]\]' | sed -E 's/^.*Z //' | head -n 12
      else warn "الحارس السحابي ما كملش (rc=$rc): شوف Actions في $BK"; fi
    else
      warn "FIREBASE_SERVICE_ACCOUNT مش مضبوط في $BK: افتح التطبيق ← النظام ← النسخ الاحتياطي واضبط حساب الخدمة (مرة واحدة). باقي التحديث كمل."
    fi
  fi
else
  warn "مستودع النسخ $BK مش موجود: التطبيق هيثبّته أول ما تدخل الإدارة (النظام ← النسخ الاحتياطي)"
fi

# ---------- 3) رفع الكود وبناء الـAPK ----------
say "رفع الكود"
git add -A
git commit -qm "filmko ${VNAME:-update}: sys cloud sentinel" || true
git push -q -u origin HEAD:main 2>&1 | tail -n3
[ "${PIPESTATUS[0]}" = 0 ] || die "تعذر رفع الكود. لو الرسالة عن صلاحية workflow شغّل: gh auth refresh -s workflow ثم أعد التشغيل."

APKWF=""
gh workflow list -R "$REPO" 2>/dev/null | grep -q "Build Filmko APK" && APKWF="Build Filmko APK"
[ -n "$APKWF" ] || for f in android.yml build.yml; do [ -f ".github/workflows/$f" ] && APKWF="$f" && break; done
[ -n "$APKWF" ] || APKWF="$(ls .github/workflows 2>/dev/null | grep -iE 'android|apk|build' | head -n1)"
[ -n "$APKWF" ] || die "مفيش workflow لبناء الـAPK في .github/workflows"
say "بناء الـAPK على GitHub (حوالي 10 دقايق)"
LAST_RUN=""
wait_run "$REPO" "$APKWF"; rc=$?
if [ "$rc" != 0 ]; then
  ERR="$DL/filmko-error.log"
  [ -n "${LAST_RUN:-}" ] && gh run view "$LAST_RUN" -R "$REPO" --log-failed > "$ERR" 2>&1 || true
  say "فشل البناء — أهم الأخطاء:"
  grep -E '^e: |error:|What went wrong|FAILED|Execution failed' "$ERR" 2>/dev/null | head -n 40
  die "السجل الكامل: $ERR  (ابعت سطور e: بس)"
fi

# ---------- 4) تنزيل أحدث APK ----------
say "تنزيل أحدث APK"
OUT="$(mktemp -d)"
gh run download "$LAST_RUN" -R "$REPO" -n filmko-apk -D "$OUT" >/dev/null 2>&1 || die "تعذر تنزيل ناتج البناء"
APK="$(find "$OUT" -name '*.apk' | head -n1)"; [ -n "$APK" ] || die "مفيش APK في الناتج"
FP="$(keytool -printcert -jarfile "$APK" 2>/dev/null | grep -m1 'SHA256:' | awk '{print $2}')"
if [ -n "$FP" ]; then
  echo "بصمة التوقيع: $FP"
  case "$FP" in
    85:CF:F1:98:*|59:B4:CE:7C:*) echo "✓ التوقيع مطابق لواحدة من البصمات المعروفة" ;;
    *) warn "التوقيع مختلف عن البصمات المعروفة: لو التثبيت فوق النسخة القديمة رفض، امسح القديمة الأول (بياناتك الأساسية على Firebase)" ;;
  esac
fi
cp "$APK" "$DL/Filmko-${VNAME:-latest}.apk"; cp "$APK" "$DL/Filmko.apk"; rm -rf "$OUT"
say "تم ✓  الملف: $DL/Filmko-${VNAME:-latest}.apk"
echo "بعد التثبيت: افتح التطبيق ← ادخل الإدارة (5 لمسات + الرقم): الحارس السحابي بيتثبّت ويشتغل لوحده."
gh workflow run ext_watch.yml -R "$VID" -f dry=true >/dev/null 2>&1 && echo "اتشغّل ext_watch dry على $VID (للفحص بس)" || true
termux-open "$DL/Filmko.apk" 2>/dev/null || true
