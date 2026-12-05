"""Headless QML smoke test using the real HHTBackend and a fake engine."""

from __future__ import annotations

import os
from pathlib import Path
import sys
import threading

ROOT = Path(__file__).resolve().parents[1]
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
os.environ.setdefault("QT_QUICK_BACKEND", "software")

from PySide6.QtCore import QUrl
from PySide6.QtGui import QFont, QFontDatabase, QGuiApplication
from PySide6.QtQml import QQmlApplicationEngine

import hht_qt_backend
from hht_qt_backend import HHTBackend


class FakeAutomationEngine:
    """Small deterministic engine substitute for the real Qt/QML contract."""

    def __init__(
        self,
        *,
        on_log=None,
        on_status=None,
        on_metric=None,
        on_window_status=None,
        on_worker_started=None,
        on_worker_finished=None,
    ):
        self._on_log = on_log or (lambda *_args: None)
        self._on_status = on_status or (lambda *_args: None)
        self._on_metric = on_metric or (lambda *_args: None)
        self._on_window_status = on_window_status or (lambda *_args: None)
        self._on_worker_started = on_worker_started or (lambda: None)
        self._on_worker_finished = on_worker_finished or (lambda: None)
        self.language = "en"
        self.theme_mode = "dark"
        self.current_status = "READY"
        self.current_stage = "Waiting"
        self.ui_metrics = {"cycles": "0", "energy": "292 / 700", "income": "0 / 1900"}
        self.toggle_hotkey = "INSERT"
        self.stop_hotkey = "DELETE"
        self.worker_thread = None
        self.pause_event = threading.Event()
        self.hotkey_lock = threading.RLock()
        self.pressed_hotkey_modifiers = set()
        self.hotkey_listener = None
        self.last_hotkey_time = {}
        self.ignore_hotkey_until = 0.0
        self.closed = False
        self.stop_event = threading.Event()
        self.log_history = []

    def tr(self, value):
        return value

    def refresh_game_window(self, silent=True):
        self._on_window_status("HTGame.exe · 1600 × 900", True)
        return 101

    def log(self, message):
        self.log_history.append(("14:00:00", message))
        self._on_log("14:00:00", message)

    def log_history_snapshot(self):
        return list(self.log_history)

    def clear_log_history(self):
        self.log_history.clear()

    def _save_preferences(self):
        pass


def main() -> int:
    app = QGuiApplication(sys.argv[:1])
    root = ROOT
    font_path = root / "assets" / "fonts" / "Montserrat[wght].ttf"
    font_id = QFontDatabase.addApplicationFont(str(font_path)) if font_path.is_file() else -1
    font_families = QFontDatabase.applicationFontFamilies(font_id) if font_id >= 0 else []
    if not any(family.casefold() == "montserrat" for family in font_families):
        print("QML smoke test failed: bundled Montserrat font did not load.", file=sys.stderr)
        return 1
    app.setFont(QFont(font_families[0]))

    required_icons = (
        "settings", "minimize", "crop_square", "filter_none", "waves",
        "auto_awesome", "document_scanner", "history", "dark_mode", "light_mode", "close",
    )
    icon_dir = root / "assets" / "icons" / "qml"
    missing_icons = [
        f"{name}_{theme}.svg"
        for name in required_icons
        for theme in ("light", "dark")
        if not (icon_dir / f"{name}_{theme}.svg").is_file()
    ]
    if missing_icons:
        print("QML smoke test failed: missing Material Symbols: " + ", ".join(missing_icons), file=sys.stderr)
        return 1

    # Exercise the production QObject, properties, signals and slots. Only the
    # platform-dependent automation engine is replaced with a deterministic fake.
    hht_qt_backend.AutomationEngine = FakeAutomationEngine
    HHTBackend._start_hotkeys = lambda self: None
    backend = HHTBackend()

    engine = QQmlApplicationEngine()
    engine.rootContext().setContextProperty("backend", backend)
    qml_warnings: list[str] = []

    def collect_qml_warnings(errors) -> None:
        qml_warnings.extend(error.toString() for error in errors)

    engine.warnings.connect(collect_qml_warnings)

    qml_file = root / "qml" / "Main.qml"
    engine.load(QUrl.fromLocalFile(str(qml_file)))

    runtime_errors = [
        warning for warning in qml_warnings
        if "ReferenceError" in warning or "TypeError" in warning
    ]
    if runtime_errors:
        print(
            "QML smoke test failed: runtime binding errors:\\n"
            + "\\n".join(runtime_errors),
            file=sys.stderr,
        )
        return 1

    if not engine.rootObjects():
        print("QML smoke test failed: no root object was created.", file=sys.stderr)
        return 1

    print("QML smoke test passed: Main.qml loaded with the production HHTBackend and a fake engine.")
    backend.core.closed = True
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
