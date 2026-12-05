"""Regression tests for Qt backend language-sensitive properties."""

from __future__ import annotations

import threading
import unittest
from unittest.mock import patch

try:
    from hht_qt_backend import HHTBackend
    QT_AVAILABLE = True
except ImportError:
    HHTBackend = None
    QT_AVAILABLE = False


class FakeEngine:
    def __init__(self, **callbacks):
        self.callbacks = callbacks
        self.language = "ru"
        self.theme_mode = "dark"
        self.current_status = "ОЖИДАНИЕ"
        self.current_stage = "Ожидание запуска"
        self.ui_metrics = {"cycles": "0", "energy": "—", "income": "—"}
        self.toggle_hotkey = "INSERT"
        self.stop_hotkey = "DELETE"
        self.worker_thread = None
        self.pause_event = threading.Event()
        self.hotkey_lock = threading.RLock()
        self.pressed_hotkey_modifiers = set()
        self.hotkey_listener = None
        self.closed = False
        self.stop_event = threading.Event()
        self.log_history = []

    def tr(self, value):
        prefix = "EN:" if self.language == "en" else "RU:"
        return prefix + value

    def refresh_game_window(self, silent=True):
        self.callbacks["on_window_status"]("Окно игры", True)

    def log(self, message):
        self.log_history.append(("00:00:00", message))
        self.callbacks["on_log"]("00:00:00", message)

    def log_history_snapshot(self):
        return list(self.log_history)

    def _save_preferences(self):
        pass


@unittest.skipUnless(QT_AVAILABLE, "PySide6 is unavailable")
class BackendLanguagePropertyTests(unittest.TestCase):
    def test_running_uses_explicit_worker_lifecycle_callbacks(self):
        with patch("hht_qt_backend.AutomationEngine", FakeEngine), patch.object(
            HHTBackend, "_start_hotkeys", lambda self: None
        ):
            backend = HHTBackend()

        self.assertFalse(backend.running)
        backend.core.callbacks["on_worker_started"]()
        self.assertTrue(backend.running)
        backend.core.callbacks["on_worker_finished"]()
        self.assertFalse(backend.running)

    def test_status_stage_and_window_are_translated_after_language_change(self):
        with patch("hht_qt_backend.AutomationEngine", FakeEngine), patch.object(
            HHTBackend, "_start_hotkeys", lambda self: None
        ):
            backend = HHTBackend()

        self.assertEqual(backend.status, "RU:ОЖИДАНИЕ")
        self.assertEqual(backend.stage, "RU:Ожидание запуска")
        self.assertEqual(backend.windowStatus, "RU:Окно игры")

        backend.setLanguage("en")

        self.assertEqual(backend.status, "EN:ОЖИДАНИЕ")
        self.assertEqual(backend.stage, "EN:Ожидание запуска")
        self.assertEqual(backend.windowStatus, "EN:Окно игры")


if __name__ == "__main__":
    unittest.main()
