#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
ANDROID_DIR="$(cd -- "$SCRIPT_DIR/.." && pwd)"
REPO_ROOT="$(cd -- "$ANDROID_DIR/.." && pwd)"
ASSET_DIR="$ANDROID_DIR/app/src/main/assets/tessdata"
MODEL_URL="https://raw.githubusercontent.com/tesseract-ocr/tessdata_fast/4.0.0/eng.traineddata"
EXPECTED_GIT_BLOB_SHA="bbef4675053b5b468cdb477053e28b1c698ba08e"
EXPECTED_SHA256="7d4322bd2a7749724879683fc3912cb542f19906c83bcc1a52132556427170b2"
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
  echo "Tesseract model integrity check failed (Git blob SHA-1)." >&2
  echo "Expected Git blob SHA: $EXPECTED_GIT_BLOB_SHA" >&2
  echo "Actual Git blob SHA:   $ACTUAL_GIT_BLOB_SHA" >&2
  exit 1
fi

ACTUAL_SHA256="$(sha256sum "$TEMP_PATH" | awk '{print tolower($1)}')"
if [[ "$ACTUAL_SHA256" != "$EXPECTED_SHA256" ]]; then
  echo "Tesseract model integrity check failed (SHA-256)." >&2
  echo "Expected SHA-256: $EXPECTED_SHA256" >&2
  echo "Actual SHA-256:   $ACTUAL_SHA256" >&2
  exit 1
fi

mv "$TEMP_PATH" "$MODEL_PATH"
echo "Verified and installed: $MODEL_PATH"
