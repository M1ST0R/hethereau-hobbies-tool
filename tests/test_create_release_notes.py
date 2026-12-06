import tempfile
import unittest
from pathlib import Path

from scripts.create_release_notes import create_release_notes


class CreateReleaseNotesTests(unittest.TestCase):
    def test_generates_versioned_notes_with_changelog_and_downloads(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            template = root / "TEMPLATE.md"
            output = root / "docs" / "v1.2.3.md"
            template.write_text(
                "## HHT v{{VERSION}}\\nFrom {{PREVIOUS_TAG}}\\n{{CHANGELOG}}\\n"
                "{{WINDOWS_ASSET}}\\n{{DEB_ASSET}}\\n{{LINUX_ASSET}}\\n{{ANDROID_ASSET}}",
                encoding="utf-8",
            )
            result = create_release_notes(
                version="1.2.3",
                previous_tag="v1.2.2",
                changelog="### What's Changed\\n- Added a feature",
                template_path=template,
                output_path=output,
            )
            self.assertEqual(result, output)
            notes = output.read_text(encoding="utf-8")
            self.assertIn("From v1.2.2", notes)
            self.assertIn("Added a feature", notes)
            self.assertIn("hethereau-hobbies-tool-1.2.3-Windows-x64.exe", notes)
            self.assertNotIn("{{", notes)

    def test_generates_a_reviewable_next_release_draft(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            template = root / "TEMPLATE.md"
            output = root / "DRAFT.md"
            template.write_text(
                "## 🚀 Hethereau Hobbies Tool v{{VERSION}}\\n"
                "From {{PREVIOUS_TAG}}\\n{{CHANGELOG}}\\n"
                "{{WINDOWS_ASSET}}",
                encoding="utf-8",
            )
            create_release_notes(
                version="NEXT",
                previous_tag="v1.2.3",
                changelog="- Added a feature",
                template_path=template,
                output_path=output,
            )
            notes = output.read_text(encoding="utf-8")
            self.assertIn("Release draft", notes)
            self.assertIn("From v1.2.3", notes)
            self.assertIn("hethereau-hobbies-tool-NEXT-Windows-x64.exe", notes)
            self.assertNotIn("{{", notes)

    def test_rejects_empty_changelog(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            template = root / "TEMPLATE.md"
            template.write_text("{{VERSION}} {{CHANGELOG}}", encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "changelog is empty"):
                create_release_notes(
                    version="1.2.3",
                    previous_tag="v1.2.2",
                    changelog=" ",
                    template_path=template,
                    output_path=root / "v1.2.3.md",
                )

    def test_rejects_invalid_version(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            template = root / "TEMPLATE.md"
            template.write_text("{{VERSION}}", encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "Invalid release version"):
                create_release_notes(
                    version="v1.2",
                    previous_tag="v1.2.2",
                    changelog="Changes",
                    template_path=template,
                    output_path=root / "v1.2.md",
                )

    def test_rejects_invalid_previous_tag(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            template = root / "TEMPLATE.md"
            template.write_text("{{VERSION}}", encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "Previous tag"):
                create_release_notes(
                    version="NEXT",
                    previous_tag="main",
                    changelog="Changes",
                    template_path=template,
                    output_path=root / "DRAFT.md",
                )


if __name__ == "__main__":
    unittest.main()
