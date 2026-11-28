#!/data/data/com.termux/files/usr/bin/bash
# تحديث فيلمكو بأمر واحد: ياخد أحدث zip من Download، يفكّه فوق المشروع، يبني على GitHub، وينزّل الـ APK.
# ملاحظة: الملف ده يتحط في ~ (مش جوه ~/filmko) عشان فك الزيب ما يبدّلوش وهو شغّال.
set -euo pipefail
DL="$HOME/storage/downloads"
PROJ="$HOME/filmko"
die() { printf '\n\033[1;31m✗ %s\033[0m\n' "$*" >&2; exit 1; }
[ -d "$DL" ] || { termux-setup-storage || true; sleep 6; }
[ -d "$DL" ] || die "إذن التخزين مش ممنوح. شغّل: termux-setup-storage"
pkg install -y unzip >/dev/null 2>&1 || true
ZIP="${1:-$(ls -t "$DL"/filmko-*.zip 2>/dev/null | head -n1 || true)}"
[ -n "$ZIP" ] && [ -f "$ZIP" ] || die "مفيش ملف filmko-*.zip في Download."
printf '\n\033[1;32m==> الملف: %s\033[0m\n' "$(basename "$ZIP")"
mkdir -p "$PROJ"
unzip -oq "$ZIP" -d "$PROJ"
exec bash "$PROJ/termux/filmko.sh"
