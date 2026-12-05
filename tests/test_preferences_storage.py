"""Tests for atomic and recoverable application preferences."""
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from hht_engine import AutomationEngine


class PreferencesStorageTests(unittest.TestCase):
    def setUp(self):
        self.temp_dir = tempfile.TemporaryDirectory()
        self.config_path = Path(self.temp_dir.name) / "app_config.json"
        self.engine = AutomationEngine.__new__(AutomationEngine)
        self.engine._preferences_lock = __import__("threading").RLock()
        self.engine.language = "ru"
        self.engine.theme_mode = "dark"
        self.engine.toggle_hotkey = "INSERT"
        self.engine.stop_hotkey = "DELETE"
        self.engine.hotkey_defaults_version = 1
        self.engine.log_history = []
        self._path_patch = patch.object(
            AutomationEngine, "_config_path", lambda _self: str(self.config_path)
        )
        self._path_patch.start()
        self.addCleanup(self._path_patch.stop)
        self.addCleanup(self.temp_dir.cleanup)

    def test_save_writes_valid_json_and_preserves_existing_keys(self):
        self.config_path.write_text(
            json.dumps({"custom": "keep"}, ensure_ascii=False),
            encoding="utf-8",
        )
        self.engine._save_preferences()
        value = json.loads(self.config_path.read_text(encoding="utf-8"))
        self.assertEqual(value["custom"], "keep")
        self.assertEqual(value["language"], "ru")
        self.assertEqual(value["toggle_hotkey"], "INSERT")
        self.assertEqual(value["stop_hotkey"], "DELETE")

    def test_corrupt_json_is_preserved_before_defaults_are_saved(self):
        corrupt = "{this is not valid json"
        self.config_path.write_text(corrupt, encoding="utf-8")
        value = self.engine._read_preferences()
        self.assertEqual(value, {})
        backup = Path(str(self.config_path) + ".corrupt")
        self.assertEqual(backup.read_text(encoding="utf-8"), corrupt)

    def test_save_replaces_corrupt_config_atomically_with_valid_json(self):
        self.config_path.write_text("{bad json", encoding="utf-8")
        self.engine._save_preferences()
        value = json.loads(self.config_path.read_text(encoding="utf-8"))
        self.assertEqual(value["language"], "ru")
        self.assertTrue(Path(str(self.config_path) + ".corrupt").exists())
        self.assertEqual(
            [path.name for path in self.config_path.parent.glob("*.tmp")],
            [],
        )


if __name__ == "__main__":
    unittest.main()
