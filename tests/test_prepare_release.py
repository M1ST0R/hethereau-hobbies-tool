import tempfile
import unittest
from pathlib import Path

from scripts.prepare_release import expected_assets, prepare_release


class PrepareReleaseTests(unittest.TestCase):
    def test_prerelease_names_all_four_packages_consistently(self):
        self.assertEqual(
            expected_assets("0.4.0-beta.1"),
            (
                "hethereau-hobbies-tool-0.4.0-beta.1-Windows-x64.exe",
                "hethereau-hobbies-tool-0.4.0-beta.1-Linux-x86_64.deb",
                "hethereau-hobbies-tool-0.4.0-beta.1-Linux-x86_64.tar.gz",
                "hethereau-hobbies-tool-0.4.0-beta.1-Android.apk",
            ),
        )

    def _create_assets(self, assets: Path, version: str = "1.2.3") -> None:
        assets.mkdir(parents=True, exist_ok=True)
        for name in expected_assets(version):
            (assets / name).write_bytes(b"test package")

    def test_prepare_release_checks_assets_and_writes_checksums(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            assets = root / "assets"
            notes_dir = root / "notes"
            output = root / "release-notes.md"
            self._create_assets(assets)
            notes_dir.mkdir()
            (notes_dir / "v1.2.3.md").write_text(
                "## HHT v{{VERSION}}\\n{{WINDOWS_ASSET}} {{DEB_ASSET}} "
                "{{LINUX_ASSET}} {{ANDROID_ASSET}}\\nMint Nanally Baicang",
                encoding="utf-8",
            )

            result = prepare_release(
                version="1.2.3",
                assets_dir=assets,
                notes_dir=notes_dir,
                notes_output=output,
            )

            self.assertEqual(len(result), 5)
            self.assertTrue((assets / "SHA256SUMS.txt").is_file())
            checksums = (assets / "SHA256SUMS.txt").read_text(encoding="utf-8")
            self.assertEqual(len(checksums.splitlines()), 4)
            notes = output.read_text(encoding="utf-8")
            self.assertIn("1.2.3", notes)
            self.assertIn("Mint", notes)
            self.assertIn("SHA256SUMS.txt", notes)
            self.assertIn("hethereau-hobbies-tool-1.2.3-Android.apk", notes)
            self.assertNotIn("{{", notes)

    def test_prepare_release_renders_draft_and_archives_versioned_notes(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            assets = root / "assets"
            notes_dir = root / "notes"
            output = root / "release-notes.md"
            self._create_assets(assets)
            notes_dir.mkdir()
            (notes_dir / "DRAFT.md").write_text(
                "> 📝 **Release draft:** this file is refreshed automatically by regular builds. "
                "Review it before publishing.\\n\\n"
                "## 🚀 Hethereau Hobbies Tool — Release draft\\n"
                "- [Windows](https://github.com/M1ST0R/hethereau-hobbies-tool/releases/download/"
                "vNEXT/hethereau-hobbies-tool-NEXT-Windows-x64.exe)\\n"
                "- Mint, Nanally, Baicang\\n",
                encoding="utf-8",
            )

            prepare_release(
                version="1.2.3",
                assets_dir=assets,
                notes_dir=notes_dir,
                notes_output=output,
            )

            archived = (notes_dir / "v1.2.3.md").read_text(encoding="utf-8")
            rendered = output.read_text(encoding="utf-8")
            self.assertIn("Hethereau Hobbies Tool v1.2.3", archived)
            self.assertIn("/releases/download/v1.2.3/", archived)
            self.assertIn("hethereau-hobbies-tool-1.2.3-Windows-x64.exe", archived)
            self.assertNotIn("Release draft", archived)
            self.assertEqual(archived, rendered)

    def test_existing_versioned_notes_take_precedence_over_draft(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            assets = root / "assets"
            notes_dir = root / "notes"
            self._create_assets(assets)
            notes_dir.mkdir()
            (notes_dir / "DRAFT.md").write_text("Draft content", encoding="utf-8")
            (notes_dir / "v1.2.3.md").write_text(
                "## Existing release notes\\nMint Nanally Baicang",
                encoding="utf-8",
            )
            prepare_release(
                version="1.2.3",
                assets_dir=assets,
                notes_dir=notes_dir,
                notes_output=root / "release-notes.md",
            )
            self.assertIn("Existing release notes", (root / "release-notes.md").read_text(encoding="utf-8"))

    def test_missing_curated_notes_fails_instead_of_using_template(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            assets = root / "assets"
            self._create_assets(assets)
            with self.assertRaisesRegex(FileNotFoundError, "Curated release notes are required"):
                prepare_release(
                    version="1.2.3",
                    assets_dir=assets,
                    notes_dir=root / "notes",
                    notes_output=root / "release-notes.md",
                )

    def test_unexpected_release_sidecar_is_rejected(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            assets = root / "assets"
            notes_dir = root / "notes"
            self._create_assets(assets)
            notes_dir.mkdir()
            (assets / "THIRD_PARTY_NOTICES-Windows.md").write_text("notice", encoding="utf-8")
            (notes_dir / "v1.2.3.md").write_text("Mint Nanally Baicang", encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "Unexpected files"):
                prepare_release(
                    version="1.2.3",
                    assets_dir=assets,
                    notes_dir=notes_dir,
                    notes_output=root / "release-notes.md",
                )


if __name__ == "__main__":
    unittest.main()
