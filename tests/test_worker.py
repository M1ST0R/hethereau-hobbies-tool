"""Deterministic worker tests using injected desktop dependencies."""

import ast
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch


from hht_engine import (
    AutomationEngine,
    MAX_ENERGY_OCR_FAILURES,
    MINIMUM_ENERGY_PER_CYCLE,
    PyAutoGUIFailSafeException,
)


ENGINE_SOURCE = Path(__file__).resolve().parents[1] / "hht_engine.py"


class FakeClock:
    """Monotonic fake clock; sleep advances time without blocking."""

    def __init__(self, on_sleep=None):
        self.now = 0.0
        self.sleeps = []
        self.on_sleep = on_sleep

    def __call__(self):
        return self.now

    def sleep(self, seconds):
        self.sleeps.append(seconds)
        self.now += seconds
        if self.on_sleep is not None:
            self.on_sleep(seconds)


class InlineThread:
    """Run background OCR synchronously so worker tests remain deterministic."""

    def __init__(self, target, args=(), daemon=None, name=None):
        self.target = target
        self.args = args
        self.started = False
        self.finished = False

    def start(self):
        self.started = True
        try:
            self.target(*self.args)
        finally:
            self.finished = True

    def is_alive(self):
        return self.started and not self.finished

    def join(self, timeout=None):
        return None


class AutomationEngineWorkerTests(unittest.TestCase):
    def setUp(self):
        self.temp_dir = tempfile.TemporaryDirectory()
        self.config_path = os.path.join(self.temp_dir.name, "app_config.json")
        self.config_patcher = patch.object(
            AutomationEngine, "_config_path", lambda _engine: self.config_path
        )
        self.config_patcher.start()
        self.addCleanup(self.config_patcher.stop)
        self.addCleanup(self.temp_dir.cleanup)

    def _new_engine(self, *, on_input=None, capture_fn=None, on_sleep=None):
        clock = FakeClock(on_sleep=on_sleep)
        input_events = []

        def input_fn(action, x, y, hold_seconds):
            event = (action, x, y, hold_seconds)
            input_events.append(event)
            if on_input is not None:
                on_input(event)

        engine = AutomationEngine(
            capture_fn=capture_fn,
            input_fn=input_fn,
            clock=clock,
            sleep=clock.sleep,
        )
        engine._get_game_hwnd = lambda: 101
        engine._client_geometry = lambda: (101, 0, 0, 1600, 900)
        engine._bring_game_to_front = lambda: 101
        engine._point = lambda name: {
            "Магазин": (10, 20),
            "Молоток": (30, 40),
            "Получить": (50, 60),
        }[name]
        engine._save_hammer_target_debug = lambda: None
        engine._confirm_reward_claim = lambda timeout=8.0: True
        return engine, clock, input_events

    def test_worker_lifecycle_callbacks_are_explicit(self):
        engine, _, _ = self._new_engine()
        events = []
        engine._on_worker_started = lambda: events.append("started")
        engine._on_worker_finished = lambda: events.append("finished")
        engine._worker = lambda: None

        engine.toggle_run_pause()
        engine.worker_thread.join(timeout=1.0)

        self.assertEqual(events, ["started", "finished"])

    def test_capture_function_is_used_instead_of_desktop_capture(self):
        frame = object()
        calls = []

        def capture_fn(*, ensure_focus=False):
            calls.append(ensure_focus)
            return frame

        engine, _, _ = self._new_engine(capture_fn=capture_fn)
        self.assertIs(engine._capture_client_image(ensure_focus=True), frame)
        self.assertEqual(calls, [True])

    def test_unsupported_client_geometry_stops_before_any_input(self):
        engine, _, input_events = self._new_engine()
        engine._client_geometry = lambda: (101, 0, 0, 1600, 1000)

        engine._worker()

        self.assertEqual(engine.current_status, "НЕПОДДЕРЖИВАЕМАЯ ГЕОМЕТРИЯ")
        self.assertEqual(input_events, [])

    def test_normal_worker_cycle_stops_after_confirmed_overshoot(self):
        engine, _, input_events = self._new_engine()
        energy_reads = 0
        scan_history = []

        def scan_game_state(
            *, include_energy=True, include_income=True, reason="", **_kwargs
        ):
            nonlocal energy_reads
            scan_history.append((include_energy, include_income, reason))
            if include_energy and not include_income:
                energy_reads += 1
                return {
                    "energy": 50 if energy_reads == 1 else 20,
                    "energy_max": 700,
                    "income": None,
                    "income_max": None,
                    "reason": reason,
                }
            if include_income and not include_energy:
                income = 2303 if "финальное подтверждение" in reason else 1500
                return {
                    "energy": None,
                    "energy_max": None,
                    "income": income,
                    "income_max": 1900,
                    "reason": reason,
                }
            self.fail(f"Unexpected scan request: {reason}")

        engine._scan_game_state = scan_game_state
        engine.read_income = lambda expected_max=None: (
            2303, 1900, "synthetic OCR 2303/1900"
        )

        with patch("hht_engine.threading.Thread", InlineThread):
            engine._worker()

        clicks = [event for event in input_events if event[0] == "click"]
        self.assertEqual(len(clicks), 2)
        self.assertIn((10, 20), [event[1:3] for event in clicks])
        self.assertIn((30, 40), [event[1:3] for event in clicks])
        self.assertIn("press", [event[0] for event in input_events])
        self.assertEqual(engine.cycle_count, 1)
        self.assertEqual(engine.ui_metrics["cycles"], "1")
        self.assertEqual(engine.current_status, "ЭНЕРГИЯ ЗАКОНЧИЛАСЬ")
        self.assertTrue(any("финальное подтверждение" in item[2] for item in scan_history))

    def test_low_energy_does_not_click_the_event_shop(self):
        engine, _, input_events = self._new_engine()
        engine._scan_game_state = lambda **kwargs: {
            "energy": MINIMUM_ENERGY_PER_CYCLE - 1,
            "energy_max": 700,
            "income": None,
            "income_max": None,
            "reason": kwargs.get("reason"),
        }

        engine._worker()

        self.assertEqual(input_events, [])
        self.assertEqual(engine.current_status, "ЭНЕРГИЯ ЗАКОНЧИЛАСЬ")

    def test_maximum_consecutive_energy_ocr_failures_stop_without_input(self):
        engine, _, input_events = self._new_engine()
        scans = []

        def failed_scan(**_kwargs):
            scans.append(True)
            engine.last_scan_error = "synthetic unreadable energy"
            return None

        engine._scan_game_state = failed_scan
        engine._worker()

        self.assertEqual(len(scans), MAX_ENERGY_OCR_FAILURES)
        self.assertEqual(input_events, [])
        self.assertEqual(engine.current_status, "ОШИБКА OCR ЭНЕРГИИ")

    def test_resume_from_pause_rescans_before_first_store_click(self):
        order = []
        engine_ref = {}

        def on_input(event):
            engine = engine_ref["engine"]
            order.append(("input", event[0], event[1], event[2]))
            if event[0] == "click":
                engine.stop_event.set()

        def release_pause(_seconds):
            engine = engine_ref["engine"]
            if engine.pause_event.is_set():
                engine.pause_event.clear()
                engine.rescan_requested.set()

        engine, clock, _ = self._new_engine(on_input=on_input, on_sleep=release_pause)
        engine_ref["engine"] = engine
        engine.pause_event.set()
        engine.pause_scan_requested.set()

        def pause_scan(**_kwargs):
            order.append(("pause-scan",))

        def scan_game_state(**kwargs):
            order.append(("scan", kwargs.get("reason", "")))
            return {
                "energy": 50,
                "energy_max": 700,
                "income": None,
                "income_max": None,
                "reason": kwargs.get("reason"),
            }

        engine._perform_pause_scan = pause_scan
        engine._scan_game_state = scan_game_state
        engine._worker()

        first_click = next(
            index for index, item in enumerate(order) if item[0] == "input"
        )
        events_before_click = order[:first_click]
        self.assertTrue(any(item[0] == "pause-scan" for item in events_before_click))
        self.assertGreaterEqual(
            sum(item[0] == "scan" for item in events_before_click), 2
        )
        self.assertEqual(order[first_click][1:3], ("click", 10))
        self.assertEqual(clock.sleeps[0], 0.1)

    def test_stop_during_wait_prevents_the_first_hammer_click(self):
        engine_ref = {}
        stopped = []

        def stop_on_wait(_seconds):
            if not stopped:
                stopped.append(True)
                engine_ref["engine"].stop_event.set()

        engine, clock, input_events = self._new_engine(on_sleep=stop_on_wait)
        engine_ref["engine"] = engine
        engine._scan_game_state = lambda **kwargs: {
            "energy": 50,
            "energy_max": 700,
            "income": None,
            "income_max": None,
            "reason": kwargs.get("reason"),
        }

        engine._worker()

        self.assertTrue(engine.stop_event.is_set())
        self.assertTrue(clock.sleeps)
        self.assertEqual([event[0] for event in input_events], ["click"])
        self.assertEqual(input_events[0][1:3], (10, 20))
        self.assertEqual(engine.current_status, "ОСТАНОВЛЕНО")

    def test_pyautogui_failsafe_sets_emergency_status(self):
        def raise_failsafe(_event):
            raise PyAutoGUIFailSafeException("test failsafe")

        engine, _, input_events = self._new_engine(on_input=raise_failsafe)
        engine._scan_game_state = lambda **kwargs: {
            "energy": 50,
            "energy_max": 700,
            "income": None,
            "income_max": None,
            "reason": kwargs.get("reason"),
        }

        engine._worker()

        self.assertEqual(engine.current_status, "АВАРИЙНАЯ ОСТАНОВКА")
        self.assertTrue(engine.stop_event.is_set())
        self.assertEqual(len(input_events), 1)

    def test_f6_f7_preferences_migrate_without_dropping_other_keys(self):
        Path(self.config_path).write_text(
            json.dumps(
                {
                    "language": "ru",
                    "theme": "light",
                    "toggle_hotkey": "F6",
                    "stop_hotkey": "F7",
                    "custom_preference": "keep-me",
                },
                ensure_ascii=False,
            ),
            encoding="utf-8",
        )

        engine, _, _ = self._new_engine()

        self.assertEqual(engine.language, "ru")
        self.assertEqual(engine.theme_mode, "light")
        self.assertEqual(engine.toggle_hotkey, "INSERT")
        self.assertEqual(engine.stop_hotkey, "DELETE")
        stored = json.loads(Path(self.config_path).read_text(encoding="utf-8"))
        self.assertEqual(stored["language"], "ru")
        self.assertEqual(stored["theme"], "light")
        self.assertEqual(stored["toggle_hotkey"], "INSERT")
        self.assertEqual(stored["stop_hotkey"], "DELETE")
        self.assertEqual(stored["hotkey_defaults_version"], 1)
        self.assertEqual(stored["custom_preference"], "keep-me")


    def test_explicit_f6_f7_selection_is_preserved_after_migration_version(self):
        Path(self.config_path).write_text(
            json.dumps(
                {
                    "language": "en",
                    "theme": "dark",
                    "toggle_hotkey": "F6",
                    "stop_hotkey": "F7",
                    "hotkey_defaults_version": 1,
                }
            ),
            encoding="utf-8",
        )

        engine, _, _ = self._new_engine()

        self.assertEqual(engine.toggle_hotkey, "F6")
        self.assertEqual(engine.stop_hotkey, "F7")
        stored = json.loads(Path(self.config_path).read_text(encoding="utf-8"))
        self.assertEqual(stored["toggle_hotkey"], "F6")
        self.assertEqual(stored["stop_hotkey"], "F7")
        self.assertEqual(stored["hotkey_defaults_version"], 1)

    def test_engine_source_has_no_gui_toolkit_imports(self):
        module = ast.parse(
            ENGINE_SOURCE.read_text(encoding="utf-8"),
            filename=str(ENGINE_SOURCE),
        )
        imported_modules = set()
        for node in ast.walk(module):
            if isinstance(node, ast.Import):
                imported_modules.update(alias.name.split(".")[0] for alias in node.names)
            elif isinstance(node, ast.ImportFrom) and node.module:
                imported_modules.add(node.module.split(".")[0])

        self.assertTrue(
            {"tkinter", "customtkinter", "PySide6"}.isdisjoint(imported_modules),
            f"GUI toolkit imported by hht_engine.py: {imported_modules}",
        )


if __name__ == "__main__":
    unittest.main()
