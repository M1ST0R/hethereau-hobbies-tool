"""AST regression tests for duplicate translation dictionary keys."""

import ast
from pathlib import Path
import unittest


SOURCE = Path(__file__).resolve().parents[1] / "hht_engine.py"
TRANSLATION_NAMES = {"EN_TRANSLATIONS", "LANGUAGE_TRANSLATIONS"}


class TranslationDictionaryKeyTests(unittest.TestCase):
    def test_translation_dictionaries_have_unique_literal_keys(self):
        module = ast.parse(SOURCE.read_text(encoding="utf-8"), filename=str(SOURCE))
        dictionaries = []

        for node in ast.walk(module):
            value = None
            targets = []
            if isinstance(node, ast.Assign):
                value = node.value
                targets = node.targets
            elif isinstance(node, ast.AnnAssign):
                value = node.value
                targets = [node.target]

            names = {
                target.id for target in targets if isinstance(target, ast.Name)
            }
            if names & TRANSLATION_NAMES and isinstance(value, ast.Dict):
                dictionaries.append((names & TRANSLATION_NAMES, value))

        duplicates = []
        for names, dictionary in dictionaries:
            seen = set()
            for key in dictionary.keys:
                if not isinstance(key, ast.Constant) or not isinstance(key.value, str):
                    continue
                if key.value in seen:
                    duplicates.append(
                        f"{', '.join(sorted(names))}: {key.value!r} (line {key.lineno})"
                    )
                seen.add(key.value)

        self.assertTrue(dictionaries, "Translation dictionaries were not found")
        self.assertEqual(duplicates, [], "Duplicate translation keys:\n" + "\n".join(duplicates))


class EngineMessageTranslationTests(unittest.TestCase):
    """Ensure every literal and f-string sent to engine UI callbacks is English."""

    def _render_message(self, node):
        if isinstance(node, ast.Constant) and isinstance(node.value, str):
            return node.value
        if isinstance(node, ast.JoinedStr):
            chunks = []
            for part in node.values:
                if isinstance(part, ast.Constant) and isinstance(part.value, str):
                    chunks.append(part.value)
                elif isinstance(part, ast.FormattedValue):
                    # Substitute a numeric value to exercise interpolation patterns.
                    chunks.append("123")
            return "".join(chunks)
        return None

    def test_engine_log_and_status_messages_have_english_fallbacks(self):
        from hht_engine import AutomationEngine

        module = ast.parse(SOURCE.read_text(encoding="utf-8"), filename=str(SOURCE))
        engine = AutomationEngine.__new__(AutomationEngine)
        engine.language = "en"
        messages = []

        for node in ast.walk(module):
            if not isinstance(node, ast.Call) or not isinstance(node.func, ast.Attribute):
                continue
            if not isinstance(node.func.value, ast.Name) or node.func.value.id != "self":
                continue
            if node.func.attr not in {"log", "set_status", "set_stage"}:
                continue
            for argument in node.args:
                rendered = self._render_message(argument)
                if rendered:
                    messages.append((node.func.attr, rendered, node.lineno))

        self.assertTrue(messages, "No engine log/status messages were discovered")
        untranslated = []
        translation_errors = []
        for method, message, line in messages:
            try:
                translated = engine.tr(message)
            except Exception as exc:
                translation_errors.append(
                    f"line {line} self.{method}: {type(exc).__name__}: {exc}; {message!r}"
                )
                continue
            if any("\\u0400" <= char <= "\\u04ff" for char in translated):
                untranslated.append(
                    f"line {line} self.{method}: {message!r} -> {translated!r}"
                )

        self.assertEqual(
            translation_errors, [],
            "Translation raised errors:\\n" + "\\n".join(translation_errors),
        )
        self.assertEqual(
            untranslated, [],
            "Russian engine messages have no English translation:\\n"
            + "\\n".join(untranslated),
        )


if __name__ == "__main__":
    unittest.main()
