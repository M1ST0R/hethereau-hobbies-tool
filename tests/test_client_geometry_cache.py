"""Tests for the short-lived game-client geometry cache."""

import sys
import unittest
from types import SimpleNamespace
from unittest.mock import patch

from hht_engine import AutomationEngine, GEOMETRY_CACHE_SECONDS


class FakeClock:
    def __init__(self):
        self.now = 0.0

    def __call__(self):
        return self.now


class FakeWindow:
    def get_geometry(self):
        return SimpleNamespace(width=1600, height=900)


class FakeRoot:
    def translate_coords(self, window, x, y):
        return SimpleNamespace(x=100, y=200)


class FakeDisplay:
    created = 0

    def __init__(self):
        type(self).created += 1
        self.root = FakeRoot()
        self.closed = False

    def create_resource_object(self, kind, hwnd):
        return FakeWindow()

    def screen(self):
        return SimpleNamespace(root=self.root)

    def close(self):
        self.closed = True


class ClientGeometryCacheTests(unittest.TestCase):
    def _engine(self):
        engine = AutomationEngine.__new__(AutomationEngine)
        engine._clock = FakeClock()
        engine._geometry_cache_lock = __import__("threading").Lock()
        engine._geometry_cache = None
        engine._get_game_hwnd = lambda: 42
        return engine

    @unittest.skipUnless(sys.platform.startswith("linux"), "X11 geometry cache test")
    def test_reuses_x11_connection_result_for_two_hundred_milliseconds(self):
        engine = self._engine()
        FakeDisplay.created = 0
        fake_xdisplay = SimpleNamespace(Display=FakeDisplay)
        with patch("hht_engine.os.name", "posix"), patch("hht_engine.sys.platform", "linux"), patch(
            "hht_engine.xdisplay", fake_xdisplay
        ):
            first = engine._client_geometry()
            second = engine._client_geometry()
            self.assertEqual(first, second)
            self.assertEqual(FakeDisplay.created, 1)

            engine._clock.now += GEOMETRY_CACHE_SECONDS + 0.01
            third = engine._client_geometry()
            self.assertEqual(third, first)
            self.assertEqual(FakeDisplay.created, 2)


if __name__ == "__main__":
    unittest.main()
