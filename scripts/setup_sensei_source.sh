#!/usr/bin/env bash
set -euo pipefail

# Mengunduh source asli borassi/othello-sensei ke native/othello-sensei,
# menyalin LICENSE Apache 2.0, menyetel kBitHashMap Android,
# dan mencari file data offline (evals/book/xot/thor) — bukan file kode sumber.

HASH_BITS="${1:-22}"
DEST_DIR="native/othello-sensei"
REPO_URL="https://github.com/borassi/othello-sensei.git"

if [ ! -d "$DEST_DIR/.git" ]; then
  echo "[INFO] Mengunduh $REPO_URL ..."
  git clone --depth 1 "$REPO_URL" "$DEST_DIR"
else
  echo "[INFO] Source sudah ada di $DEST_DIR"
fi

if [ -f "$DEST_DIR/LICENSE" ]; then
  cp "$DEST_DIR/LICENSE" "SENSEI_APACHE_LICENSE.txt"
fi

CONSTANTS_H="$DEST_DIR/engine/utils/constants.h"
if [ -f "$CONSTANTS_H" ]; then
  if [ "$HASH_BITS" = "21" ] || [ "$HASH_BITS" = "22" ] || [ "$HASH_BITS" = "23" ]; then
    echo "[INFO] Menyetel kBitHashMap Android ke $HASH_BITS ..."
    python3 - "$CONSTANTS_H" "$HASH_BITS" <<'PY'
import re, sys
path, bits = sys.argv[1], sys.argv[2]
with open(path, "r", encoding="utf-8") as f:
    text = f.read()
new_text, count = re.subn(
    r"(#ifdef\s+ANDROID\s+constexpr\s+int\s+kBitHashMap\s*=\s*)\d+(;)",
    rf"\g<1>{bits}\g<2>",
    text,
    count=1,
)
if count == 1:
    with open(path, "w", encoding="utf-8") as f:
        f.write(new_text)
    print(f"[OK] Berhasil menyetel kBitHashMap ANDROID = {bits}")
else:
    print("[PERINGATAN] Pola #ifdef ANDROID kBitHashMap tidak ditemukan; cek manual.")
PY
  fi
fi

echo ""
echo "[DIAGNOSTIK] File data non-kode yang ditemukan di borassi/othello-sensei:"
DATA_LIST=$(find "$DEST_DIR" -type f   ! -path "*/.git/*"   ! -name "*.cpp" ! -name "*.cc" ! -name "*.c" ! -name "*.h" ! -name "*.hpp"   ! -name "*.py" ! -name "*.dart" ! -name "*.java" ! -name "*.kt" ! -name "*.swift"   ! -name "*.js" ! -name "*.html" ! -name "*.css" ! -name "*.wasm"   ! -name "*.md" ! -name "*.txt" ! -name "*.cmake" ! -name "*.yaml" ! -name "*.yml" ! -name "*.json" ! -name "*.xml"   \( -iname "*eval*" -o -iname "*book*" -o -iname "*.bk" -o -iname "*.wtb" -o -iname "*.bin" -o -iname "*xot*" -o -iname "*.dat" -o -iname "*.sensei" \)   -exec ls -lh {} + 2>/dev/null || true)

if [ -n "$DATA_LIST" ]; then
  echo "$DATA_LIST"
else
  echo "(Tidak ada file data biner evals/book yang cocok ditemukan langsung di clone repo.)"
fi

if [ -n "${GITHUB_STEP_SUMMARY:-}" ]; then
  {
    echo "### Hasil Pengecekan Repo \`borassi/othello-sensei\`"
    echo "- \`kBitHashMap\` Android: **${HASH_BITS}**"
    echo "- File data non-kode yang terdeteksi:"
    echo '```'
    if [ -n "$DATA_LIST" ]; then echo "$DATA_LIST"; else echo "Tidak ditemukan otomatis — cek folder assets/ atau Releases di borassi/othello-sensei."; fi
    echo '```'
  } >> "$GITHUB_STEP_SUMMARY"
fi
