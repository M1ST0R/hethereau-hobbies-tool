#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
ANDROID_DIR="$(cd -- "$SCRIPT_DIR/.." && pwd)"
REPO_ROOT="$(cd -- "$ANDROID_DIR/.." && pwd)"
ASSET_DIR="$ANDROID_DIR/app/src/main/assets/tessdata"
MODEL_URL="https://raw.githubusercontent.com/tesseract-ocr/tessdata_fast/4.0.0/eng.traineddata"
EXPECTED_GIT_BLOB_SHA="bbef4675053b5b468cdb477053e28b1c698ba08e"
MODEL_PATH="$ASSET_DIR/eng.traineddata"
TEMP_PATH="$MODEL_PATH.part"

mkdir -p "$ASSET_DIR"
trap 'rm -f "$TEMP_PATH"' EXIT

echo "Downloading Tesseract tessdata_fast English model..."
curl --fail --location --retry 3 --retry-delay 2 \
  --connect-timeout 20 --max-time 300 \
  "$MODEL_URL" --output "$TEMP_PATH"

ACTUAL_GIT_BLOB_SHA="$(git -C "$REPO_ROOT" hash-object "$TEMP_PATH")"
if [[ "$ACTUAL_GIT_BLOB_SHA" != "$EXPECTED_GIT_BLOB_SHA" ]]; then
  echo "Tesseract model integrity check failed." >&2
  echo "Expected Git blob SHA: $EXPECTED_GIT_BLOB_SHA" >&2
  echo "Actual Git blob SHA:   $ACTUAL_GIT_BLOB_SHA" >&2
  exit 1
fi

mv "$TEMP_PATH" "$MODEL_PATH"
echo "Verified and installed: $MODEL_PATH"
