"""Stop-scan focus preservation tests."""

import unittest
from unittest.mock import patch

from hht_engine import AutomationEngine


class StopScanFocusTests(unittest.TestCase):
    def _engine(self):
        engine = AutomationEngine.__new__(AutomationEngine)
        engine.stop_event = __import__("threading").Event()
        engine.stop_event.set()
        engine._state_scan_lock = __import__("threading").RLock()
        engine.game_screen_context = "outside_event"
        engine.last_scan_error = ""
        engine.log_history = []
        engine._log_lock = __import__("threading").RLock()
        engine._on_log = lambda *_args: None
        engine._perf_counter = lambda: 0.0
        engine._sleep = lambda _seconds: None
        engine.log = lambda message: engine.log_history.append(("00:00:00", message))
        engine._is_game_foreground_and_visible = lambda: False
        engine._bring_game_to_front = lambda: self.fail("Stop scan must not raise game focus")
        return engine

    def test_stop_scan_is_skipped_when_game_is_not_foreground_or_is_occluded(self):
        engine = self._engine()
        result = engine._scan_game_state_unlocked(
            include_energy=True,
            include_income=False,
            reason="после остановки",
            attempts=2,
            allow_when_stopped=True,
            preserve_focus=True,
        )
        self.assertIsNone(result)
        self.assertIn("фокус рабочего стола не изменён", engine.last_scan_error)
        self.assertTrue(any("Фокус не меняю" in message for _, message in engine.log_history))

    def test_normal_scan_still_requests_game_focus(self):
        engine = self._engine()
        engine.stop_event.clear()
        engine._is_game_foreground_and_visible = lambda: True
        engine._bring_game_to_front = lambda: 42
        engine._capture_client_image = lambda: self.fail("Stop check only")
        result = engine._scan_game_state_unlocked(
            include_energy=True,
            include_income=False,
            reason="обычная проверка",
            attempts=1,
            preserve_focus=True,
        )
        self.assertIsNone(result)


if __name__ == "__main__":
    unittest.main()
