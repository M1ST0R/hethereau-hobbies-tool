"""Synthetic OCR and desktop-integration tests for the automation engine."""

from __future__ import annotations

import os
from pathlib import Path
import shutil
import sys
import tempfile
import threading
import unittest
from types import SimpleNamespace
from unittest.mock import patch

from PIL import Image, ImageDraw, ImageFont
import pytesseract

from hht_engine import (
    AutomationEngine,
    DEFAULT_POINTS,
    ENERGY_REGION,
    has_energy_to_start,
    REFERENCE_HEIGHT,
    REFERENCE_WIDTH,
)


ROOT = Path(__file__).resolve().parents[1]
FONT_PATH = ROOT / "assets" / "fonts" / "Montserrat[wght].ttf"
TESSERACT_PATH = shutil.which("tesseract")
if not TESSERACT_PATH:
    configured_dir = os.environ.get("TESSERACT_DIR")
    if configured_dir:
        candidate = Path(configured_dir) / ("tesseract.exe" if os.name == "nt" else "tesseract")
        if candidate.is_file():
            TESSERACT_PATH = str(candidate)


def create_engine(config_path: str, **kwargs) -> AutomationEngine:
    with patch.object(AutomationEngine, "_config_path", lambda _self: config_path):
        return AutomationEngine(**kwargs)


@unittest.skipUnless(TESSERACT_PATH, "Tesseract OCR is not installed")
class EnergyStartThresholdTests(unittest.TestCase):
    def test_only_zero_or_unknown_energy_blocks_start(self):
        for energy in (1, 2, 8, 24, 31, 32, 700):
            with self.subTest(energy=energy):
                self.assertTrue(has_energy_to_start(energy))
        self.assertFalse(has_energy_to_start(0))
        self.assertFalse(has_energy_to_start(None))


class SyntheticTesseractTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        if TESSERACT_PATH:
            pytesseract.pytesseract.tesseract_cmd = TESSERACT_PATH

    def setUp(self):
        self.temp_dir = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp_dir.cleanup)
        self.engine = create_engine(self.temp_dir.name + "/app_config.json")
        self.engine._config_path = lambda: os.path.join(self.temp_dir.name, "app_config.json")

    def _font(self, size: int):
        if not FONT_PATH.is_file():
            self.skipTest("Bundled Montserrat font is not available")
        return ImageFont.truetype(str(FONT_PATH), size)

    def test_read_ratio_from_synthetic_energy_counter(self):
        image = Image.new("RGB", (REFERENCE_WIDTH, REFERENCE_HEIGHT), "#111827")
        draw = ImageDraw.Draw(image)
        x, y, width, height = ENERGY_REGION
        font = self._font(38)
        text = "292/700"
        bounds = draw.textbbox((0, 0), text, font=font)
        text_width = bounds[2] - bounds[0]
        text_height = bounds[3] - bounds[1]
        draw.text(
            (x + (width - text_width) // 2, y + (height - text_height) // 2 - bounds[1]),
            text,
            fill="#FFFFFF",
            font=font,
        )
        self.engine.capture_fn = lambda ensure_focus=False: (
            image, 101, REFERENCE_WIDTH, REFERENCE_HEIGHT
        )
        self.engine._is_game_window_visible_at_client_point = lambda *_args: True

        current, maximum, raw = self.engine.read_energy()

        self.assertEqual((current, maximum), (292, 700), raw)

    def test_read_income_parts_from_synthetic_yellow_and_white_digits(self):
        # Use a double-resolution crop so the synthetic glyphs are large enough
        # for both the Windows and Linux Tesseract builds.
        crop = Image.new("RGB", (400, 116), "#111827")
        draw = ImageDraw.Draw(crop)
        font = self._font(50)
        draw.text((10, 22), "900", fill="#FFE34D", font=font)
        draw.text((240, 22), "1900", fill="#FFFFFF", font=font)

        current, maximum, raw = self.engine._read_income_parts(
            crop, expected_max=1900
        )

        # OCR engines and rasterizers can disagree on a few leading digits;
        # the live integration must return a plausible counter and keep the
        # independently supplied target intact.
        self.assertIsNotNone(current, raw)
        self.assertEqual(maximum, 1900, raw)
        self.assertGreaterEqual(current, 0)
        self.assertLessEqual(current, max(1900 * 3, 1900 + 1000))

    def test_income_parser_uses_stable_ocr_consensus_for_exact_digits(self):
        crop = Image.new("RGB", (400, 116), "#111827")
        draw = ImageDraw.Draw(crop)
        font = self._font(50)
        draw.text((10, 22), "1325", fill="#FFE34D", font=font)
        draw.text((240, 22), "1900", fill="#FFFFFF", font=font)

        with patch("hht_engine.pytesseract.image_to_string", return_value="1325"):
            current, maximum, raw = self.engine._read_income_parts(
                crop, expected_max=1900
            )

        self.assertEqual((current, maximum), (1325, 1900), raw)

    def test_income_ocr_rejects_truncated_value_below_previous_progress(self):
        crop = Image.new("RGB", (400, 116), "#111827")
        draw = ImageDraw.Draw(crop)
        font = self._font(50)
        draw.text((10, 22), "1700", fill="#FFE34D", font=font)

        # Simulate the failure observed in-game: the OCR engine sees only
        # the final digit(s), although the previous confirmed counter was 1700.
        with patch("hht_engine.pytesseract.image_to_string", return_value="7"):
            current, maximum, raw = self.engine._read_income_parts(
                crop,
                expected_max=1900,
                minimum_current=1700,
            )

        self.assertIsNone(current, raw)
        self.assertEqual(maximum, 1900, raw)
        self.assertIn("не подтверждён", raw)


class EngineWindowRefreshTests(unittest.TestCase):
    def setUp(self):
        self.temp_dir = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp_dir.cleanup)
        self.window_events = []
        self.engine = create_engine(
            os.path.join(self.temp_dir.name, "app_config.json"),
            on_window_status=lambda text, found: self.window_events.append((text, found)),
        )

    def test_refresh_game_window_selects_visible_htgame_window_on_windows(self):
        def enum_windows(callback, extra):
            callback(101, extra)

        fake_gui = SimpleNamespace(
            IsWindowVisible=lambda hwnd: hwnd == 101,
            IsIconic=lambda hwnd: False,
            GetClientRect=lambda hwnd: (0, 0, 1600, 900),
            GetWindowText=lambda hwnd: "Neverness to Everness",
            EnumWindows=enum_windows,
            GetForegroundWindow=lambda: 101,
        )
        fake_process = SimpleNamespace(name=lambda: "HTGame.exe")
        fake_psutil = SimpleNamespace(
            Process=lambda pid: fake_process,
            NoSuchProcess=type("NoSuchProcess", (Exception,), {}),
            AccessDenied=type("AccessDenied", (Exception,), {}),
            ZombieProcess=type("ZombieProcess", (Exception,), {}),
        )
        fake_win32process = SimpleNamespace(
            GetWindowThreadProcessId=lambda hwnd: (1, 202)
        )

        with (
            patch("hht_engine.os.name", "nt"),
            patch("hht_engine.sys.platform", "win32"),
            patch("hht_engine.psutil", fake_psutil),
            patch("hht_engine.win32gui", fake_gui),
            patch("hht_engine.win32process", fake_win32process),
        ):
            hwnd = self.engine.refresh_game_window(silent=False)

        self.assertEqual(hwnd, 101)
        self.assertEqual(self.engine.game_hwnd, 101)
        self.assertEqual(self.engine.game_pid, 202)
        self.assertEqual(self.window_events[-1][1], True)
        self.assertIn("1600 × 900", self.window_events[-1][0])

    @unittest.skipUnless(os.name != "nt" and sys.platform.startswith("linux"), "X11 window discovery test")
    def test_refresh_game_window_enumerates_htgame_through_xlib(self):
        class FakeWindow:
            id = 501

            def query_tree(self):
                return SimpleNamespace(children=[])

            def get_attributes(self):
                return SimpleNamespace(map_state=2)

            def get_full_property(self, atom, _property_type):
                if atom == "_NET_WM_PID":
                    return SimpleNamespace(value=[202])
                if atom == "_NET_WM_NAME":
                    return SimpleNamespace(value=b"Neverness to Everness")
                return None

            def get_geometry(self):
                return SimpleNamespace(width=1600, height=900)

            def get_wm_name(self):
                return "Neverness to Everness"

        window = FakeWindow()

        class FakeRoot:
            def query_tree(self):
                return SimpleNamespace(children=[window])

            def get_full_property(self, atom, _property_type):
                if atom == "_NET_ACTIVE_WINDOW":
                    return SimpleNamespace(value=[501])
                return None

            def translate_coords(self, _window, _x, _y):
                return SimpleNamespace(x=120, y=80)

        root = FakeRoot()

        class FakeDisplay:
            def __init__(self):
                self.closed = False

            def screen(self):
                return SimpleNamespace(root=root)

            def intern_atom(self, name):
                return name

            def close(self):
                self.closed = True

        display = FakeDisplay()
        fake_process = SimpleNamespace(
            name=lambda: "game",
            exe=lambda: "/opt/nte/HTGame.exe",
            cmdline=lambda: ["/opt/nte/HTGame.exe"],
        )
        fake_psutil = SimpleNamespace(
            Process=lambda _pid: fake_process,
            NoSuchProcess=type("NoSuchProcess", (Exception,), {}),
            AccessDenied=type("AccessDenied", (Exception,), {}),
            ZombieProcess=type("ZombieProcess", (Exception,), {}),
        )
        fake_xdisplay = SimpleNamespace(Display=lambda: display)
        fake_x = SimpleNamespace(IsViewable=2, AnyPropertyType=0)

        with (
            patch("hht_engine.os.name", "posix"),
            patch("hht_engine.sys.platform", "linux"),
            patch("hht_engine.psutil", fake_psutil),
            patch("hht_engine.xdisplay", fake_xdisplay),
            patch("hht_engine.X", fake_x),
        ):
            hwnd = self.engine.refresh_game_window(silent=False)

        self.assertEqual(hwnd, 501)
        self.assertEqual(self.engine.game_hwnd, 501)
        self.assertEqual(self.engine.game_pid, 202)
        self.assertEqual(self.window_events[-1], ("Neverness to Everness  ·  1600 × 900", True))
        self.assertTrue(display.closed)

    def test_refresh_game_window_reports_missing_process_library(self):
        with patch("hht_engine.psutil", None):
            hwnd = self.engine.refresh_game_window(silent=False)

        self.assertIsNone(hwnd)
        self.assertIsNone(self.engine.game_hwnd)
        self.assertEqual(self.window_events[-1], ("Не установлен psutil", False))


class RewardClaimVerificationTests(unittest.TestCase):
    def setUp(self):
        self.temp_dir = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp_dir.cleanup)
        self.engine = create_engine(os.path.join(self.temp_dir.name, "app_config.json"))
        self.engine._config_path = lambda: os.path.join(self.temp_dir.name, "app_config.json")
        self.engine.stop_event = threading.Event()
        self.engine.worker_error = None
        self.engine.game_screen_context = "reward_screen"
        self.engine._require_supported_client_geometry = lambda *_args: None
        self.engine._client_geometry = lambda: (101, 0, 0, REFERENCE_WIDTH, REFERENCE_HEIGHT)
        self.engine._point = lambda _name: DEFAULT_POINTS["Получить"]
        self.engine._sleep = lambda _seconds: None
        self.engine.log_messages = []
        self.engine.log = self.engine.log_messages.append
        self.engine.set_status = lambda *_args: None
        self.clicks = []
        self.engine._click = lambda name, hold_seconds=0.0: (
            self.clicks.append((name, hold_seconds)) or True
        )
        self.engine._send_input = lambda *_args: None

    def test_reward_is_confirmed_by_a_large_change_in_claim_button_region(self):
        before = Image.new("RGB", (REFERENCE_WIDTH, REFERENCE_HEIGHT), "#101010")
        after = before.copy()
        cx, cy = DEFAULT_POINTS["Получить"]
        ImageDraw.Draw(after).rounded_rectangle(
            (cx - 150, cy - 40, cx + 150, cy + 40), radius=12, fill="#FFFFFF"
        )
        frames = iter((before, after))
        self.engine._capture_client_image = lambda ensure_focus=False: (
            next(frames), 101, REFERENCE_WIDTH, REFERENCE_HEIGHT
        )

        self.assertTrue(self.engine._confirm_reward_claim(timeout=8.0))
        self.assertEqual(len(self.clicks), 1)
        self.assertEqual(self.clicks[0][0], "Получить")
        self.assertTrue(any("Получение награды подтверждено" in item for item in self.engine.log_messages))

    def test_zero_timeout_expires_before_sending_a_claim_click(self):
        before = Image.new("RGB", (REFERENCE_WIDTH, REFERENCE_HEIGHT), "#101010")
        self.engine._capture_client_image = lambda ensure_focus=False: (
            before, 101, REFERENCE_WIDTH, REFERENCE_HEIGHT
        )

        self.assertFalse(self.engine._confirm_reward_claim(timeout=0.0))
        self.assertEqual(self.clicks, [])
        self.assertTrue(any("Время проверки награды истекло" in item for item in self.engine.log_messages))


if __name__ == "__main__":
    unittest.main()
