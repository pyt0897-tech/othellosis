#!/usr/bin/env bash
set -euo pipefail

ASSETS_DIR="android/app/src/main/assets/sensei"
echo "[CEK] Memeriksa aset offline di: $ASSETS_DIR"
mkdir -p "$ASSETS_DIR"

LISTING=$(find "$ASSETS_DIR" -type f -exec ls -lh {} + 2>/dev/null || true)
if [ -n "$LISTING" ]; then
  echo "$LISTING"
else
  echo "(Kosong)"
fi

FOUND_EVAL=$(find "$ASSETS_DIR" -type f -iname "*eval*" -size +1k ! -name "*.txt" ! -name "*.md" | head -n 1 || true)
if [ -z "$FOUND_EVAL" ]; then
  echo "[PERINGATAN] Belum ada file evaluasi asli (*eval*) di assets-offline/ atau $ASSETS_DIR."
  MSG="PERINGATAN: APK tetap dirakit, tetapi file evaluasi asli (evals) belum dimasukkan ke folder assets-offline/. Engine akan menampilkan pesan error jelas (tanpa angka palsu) sampai file evals asli dimasukkan."
else
  echo "[OK] File evaluasi terdeteksi: $FOUND_EVAL"
  MSG="OK: File evaluasi terdeteksi di $FOUND_EVAL."
fi

if [ -n "${GITHUB_STEP_SUMMARY:-}" ]; then
  {
    echo "### Status Aset Offline (\`assets/sensei/\`)"
    echo "$MSG"
  } >> "$GITHUB_STEP_SUMMARY"
fi
echo ""
echo "[DIAG] Memeriksa lokasi Error opening file & pemanggilan file di source engine..."
if [ -d "native/othello-sensei/engine" ]; then
  ERR_LOC=$(grep -rn -C 4 "Error opening" native/othello-sensei/engine/ 2>/dev/null | head -n 60 || true)
  MAIN_LOC=$(grep -rn -E "MainInit|void Evaluate|fopen|ifstream|open\(|thor|book|canonicalizer|pattern_evaluator|saved_games|xot" native/othello-sensei/engine/main/ 2>/dev/null | head -n 80 || true)
  UTILS_LOC=$(grep -rn -E "fopen|ifstream|std::filesystem|errno|strerror" native/othello-sensei/engine/ 2>/dev/null | head -n 50 || true)
else
  ERR_LOC="(Folder native/othello-sensei/engine tidak ditemukan)"
  MAIN_LOC="(Folder native/othello-sensei/engine/main tidak ditemukan)"
  UTILS_LOC="(Folder native/othello-sensei/engine tidak ditemukan)"
fi

echo "=== LOKASI Error opening ==="
if [ -n "$ERR_LOC" ]; then echo "$ERR_LOC"; else echo "(Tidak ditemukan)"; fi

if [ -n "${GITHUB_STEP_SUMMARY:-}" ]; then
  {
    echo ""
    echo "### Diagnostik File Engine & Aset"
    echo '```'
    echo "=== ISI assets/sensei ==="
    if [ -n "$LISTING" ]; then echo "$LISTING"; else echo "(Kosong)"; fi
    echo ""
    echo "=== LOKASI Error opening ==="
    if [ -n "$ERR_LOC" ]; then echo "$ERR_LOC"; else echo "(Tidak ditemukan)"; fi
    echo ""
    echo "=== BUKA FILE DI engine/main ==="
    if [ -n "$MAIN_LOC" ]; then echo "$MAIN_LOC"; else echo "(Tidak ditemukan)"; fi
    echo ""
    echo "=== BUKA FILE DI engine/ (ringkasan) ==="
    if [ -n "$UTILS_LOC" ]; then echo "$UTILS_LOC"; else echo "(Tidak ditemukan)"; fi
    echo '```'
  } >> "$GITHUB_STEP_SUMMARY"
fi
