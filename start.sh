#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"

if [[ -z "${DISPLAY:-}" ]]; then
    echo "HHT requires an X11 display. Wayland-only sessions are not supported."
    exit 1
fi

if ! python3 -c 'import sys; raise SystemExit(0 if sys.version_info >= (3, 10) else 1)'; then
    echo "Python 3.10 or newer is required."
    exit 1
fi

if ! command -v tesseract >/dev/null 2>&1; then
    echo "Tesseract OCR is required. Install it with:"
    echo "  sudo apt install tesseract-ocr tesseract-ocr-eng tesseract-ocr-rus"
    exit 1
fi

if [[ ! -x ".venv/bin/python" ]]; then
    python3 -m venv .venv
fi
if ! .venv/bin/python -c 'import sys; raise SystemExit(0 if sys.version_info >= (3, 10) else 1)'; then
    echo "The existing .venv uses an unsupported Python version. Delete .venv and rerun start.sh."
    exit 1
fi

.venv/bin/python -m pip install --upgrade pip
.venv/bin/python -m pip install -r requirements.txt

exec .venv/bin/python hht_qt_main.py
