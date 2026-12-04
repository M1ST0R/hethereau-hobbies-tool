"""AST regression tests for duplicate translation dictionary keys."""

import ast
from pathlib import Path
import unittest


SOURCE = Path(__file__).resolve().parents[1] / "hethereau_hobbies_tool.py"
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


if __name__ == "__main__":
    unittest.main()
