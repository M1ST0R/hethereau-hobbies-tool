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

    def test_prepare_release_checks_assets_and_writes_checksums(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            assets = root / "assets"
            notes_dir = root / "notes"
            template = root / "TEMPLATE.md"
            output = root / "release-notes.md"
            assets.mkdir()
            for name in expected_assets("1.2.3"):
                (assets / name).write_bytes(b"test package")
            notes_dir.mkdir()
            (notes_dir / "v1.2.3.md").write_text(
                "## HHT v{{VERSION}}\n{{WINDOWS_ASSET}} {{DEB_ASSET}} "
                "{{LINUX_ASSET}} {{ANDROID_ASSET}}\nMint Nanally Baicang",
                encoding="utf-8",
            )

            result = prepare_release(
                version="1.2.3",
                assets_dir=assets,
                notes_dir=notes_dir,
                template_path=template,
                notes_output=output,
            )

            self.assertEqual(len(result), 5)
            self.assertTrue((assets / "SHA256SUMS.txt").is_file())
            checksums = (assets / "SHA256SUMS.txt").read_text(encoding="utf-8")
            self.assertEqual(len(checksums.splitlines()), 4)
            text = output.read_text(encoding="utf-8")
            self.assertIn("1.2.3", text)
            self.assertIn("Mint", text)
            self.assertIn("SHA256SUMS.txt", text)
            self.assertIn("hethereau-hobbies-tool-1.2.3-Android.apk", text)
            self.assertNotIn("{{", text)

    def test_missing_curated_notes_fails_instead_of_using_template(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            assets = root / "assets"
            assets.mkdir()
            for name in expected_assets("1.2.3"):
                (assets / name).write_bytes(b"test package")
            template = root / "TEMPLATE.md"
            template.write_text("## HHT {{VERSION}}", encoding="utf-8")
            with self.assertRaisesRegex(FileNotFoundError, "Curated release notes are required"):
                prepare_release(
                    version="1.2.3",
                    assets_dir=assets,
                    notes_dir=root / "notes",
                    template_path=template,
                    notes_output=root / "release-notes.md",
                )

    def test_unexpected_release_sidecar_is_rejected(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            assets = root / "assets"
            notes_dir = root / "notes"
            assets.mkdir()
            notes_dir.mkdir()
            for name in expected_assets("1.2.3"):
                (assets / name).write_bytes(b"test package")
            (assets / "THIRD_PARTY_NOTICES-Windows.md").write_text("notice", encoding="utf-8")
            (notes_dir / "v1.2.3.md").write_text("Mint Nanally Baicang", encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "Unexpected files"):
                prepare_release(
                    version="1.2.3",
                    assets_dir=assets,
                    notes_dir=notes_dir,
                    template_path=root / "TEMPLATE.md",
                    notes_output=root / "release-notes.md",
                )


if __name__ == "__main__":
    unittest.main()
