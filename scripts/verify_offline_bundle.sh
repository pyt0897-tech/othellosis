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
