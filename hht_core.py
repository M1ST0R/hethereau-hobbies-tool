"""GUI-independent application metadata and platform helpers."""

from __future__ import annotations

import ctypes
import logging
import os
import shutil
import subprocess
import sys

import pytesseract


APP_TITLE = "Hethereau Hobbies Tool (HHT)"
try:
    from hht_build_info import APP_VERSION, APP_CHANNEL
except ImportError:
    APP_VERSION, APP_CHANNEL = "0.3.0-dev", "dev"
MAX_LOG_ENTRIES = 5000

def configure_tesseract():
    """Prefer the bundled OCR engine, then fall back to a system installation."""
    bundle_root = getattr(sys, "_MEIPASS", os.path.dirname(os.path.abspath(__file__)))
    executable = "tesseract.exe" if os.name == "nt" else "tesseract"
    bundled_path = os.path.join(bundle_root, "tesseract", executable)
    if os.path.isfile(bundled_path):
        pytesseract.pytesseract.tesseract_cmd = bundled_path
        bundled_tessdata = os.path.join(bundle_root, "tesseract", "tessdata")
        if os.path.isdir(bundled_tessdata):
            os.environ["TESSDATA_PREFIX"] = bundled_tessdata
        return bundled_path

    system_path = shutil.which("tesseract")
    if system_path:
        pytesseract.pytesseract.tesseract_cmd = system_path
        return system_path

    legacy_windows_path = "C:/Program Files/Tesseract-OCR/tesseract.exe"
    if os.path.isfile(legacy_windows_path):
        pytesseract.pytesseract.tesseract_cmd = legacy_windows_path
        return legacy_windows_path
    return None


def resource_path(relative_path: str) -> str:
    """Return an asset path that works both from source and in a PyInstaller bundle."""
    base_path = getattr(sys, "_MEIPASS", os.path.dirname(os.path.abspath(__file__)))
    return os.path.join(base_path, relative_path)


def ensure_windows_admin() -> bool:
    """Relaunch with UAC elevation on Windows; no elevation is needed on Linux."""
    if os.name != "nt":
        return True
    windll = getattr(ctypes, "windll")  # noqa: B009 - only available on Windows
    try:
        if windll.shell32.IsUserAnAdmin():
            return True
    except Exception as exc:
        # Failure to query the token only means the normal UAC relaunch path is attempted.
        logging.getLogger(__name__).debug(
            "Could not query Windows administrator status (%s): %s",
            type(exc).__name__, exc, exc_info=True,
        )

    if getattr(sys, "frozen", False):
        executable = sys.executable
        parameters = subprocess.list2cmdline(sys.argv[1:])
        working_directory = os.path.dirname(sys.executable)
    else:
        executable = sys.executable
        script_path = os.path.abspath(sys.argv[0] if sys.argv else __file__)
        parameters = subprocess.list2cmdline([script_path, *sys.argv[1:]])
        working_directory = os.path.dirname(script_path)

    try:
        result = windll.shell32.ShellExecuteW(
            None, "runas", executable, parameters, working_directory, 1
        )
    except Exception as exc:
        # ShellExecute failures are reported directly to the user in a native UAC error dialog.
        windll.user32.MessageBoxW(
            None,
            f"{APP_TITLE} needs administrator privileges on Windows.\n\n{exc}",
            APP_TITLE,
            0x10,
        )
        return False

    if result > 32:
        # The elevated child process has been started; close this unelevated parent.
        return False

    windll.user32.MessageBoxW(
        None,
        "Administrator privileges are required to send input to elevated applications.\n"
        "Approve the Windows UAC prompt and launch HHT again.",
        APP_TITLE,
        0x10,
    )
    return False
