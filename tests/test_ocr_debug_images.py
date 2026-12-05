"""Tests for throttled OCR debug image output."""

import os
from pathlib import Path
import tempfile
import threading
import unittest
from unittest.mock import patch

from PIL import Image

from hht_engine import AutomationEngine, OCR_DEBUG_IMAGE_INTERVAL_SECONDS


class FakeClock:
    def __init__(self):
        self.now = 100.0

    def __call__(self):
        return self.now


class OCRDebugImageTests(unittest.TestCase):
    def setUp(self):
        self.temp_dir = tempfile.TemporaryDirectory()
        self.engine = AutomationEngine.__new__(AutomationEngine)
        self.engine._clock = FakeClock()
        self.engine._debug_image_lock = threading.Lock()
        self.engine._last_debug_image_save = 0.0
        self.engine.last_ocr_debug_path = ""
        self.engine.last_ocr_debug_paths = {}
        self.engine._config_path = lambda: os.path.join(self.temp_dir.name, "app_config.json")
        self.image = Image.new("RGB", (20, 10), "white")
        self.addCleanup(self.temp_dir.cleanup)

    def test_successful_read_does_not_save_unless_debug_enabled(self):
        with patch.dict(os.environ, {}, clear=False):
            os.environ.pop("HHT_DEBUG_IMAGES", None)
            saved = self.engine._save_ocr_debug_images(
                "energy", {"capture": self.image}, failed=False
            )
        self.assertEqual(saved, [])
        self.assertEqual(list(Path(self.temp_dir.name).glob("*.png")), [])

    def test_failed_reads_are_rate_limited(self):
        first = self.engine._save_ocr_debug_images(
            "energy", {"capture": self.image}, failed=True
        )
        self.engine._clock.now += OCR_DEBUG_IMAGE_INTERVAL_SECONDS - 1
        second = self.engine._save_ocr_debug_images(
            "energy", {"capture": self.image}, failed=True
        )
        self.assertEqual(len(first), 1)
        self.assertEqual(second, [])
        self.engine._clock.now += 2
        third = self.engine._save_ocr_debug_images(
            "energy", {"capture": self.image}, failed=True
        )
        self.assertEqual(len(third), 1)

    def test_debug_environment_forces_successful_read_saves(self):
        with patch.dict(os.environ, {"HHT_DEBUG_IMAGES": "1"}):
            first = self.engine._save_ocr_debug_images(
                "income", {"capture": self.image, "context": self.image}, failed=False
            )
            second = self.engine._save_ocr_debug_images(
                "income", {"capture": self.image}, failed=False
            )
        self.assertEqual(len(first), 2)
        self.assertEqual(len(second), 1)
        self.assertTrue(Path(first[0]).exists())
        self.assertIn("income_context", self.engine.last_ocr_debug_paths)


if __name__ == "__main__":
    unittest.main()
