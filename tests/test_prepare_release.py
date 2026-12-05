import tempfile
import unittest
from pathlib import Path

from scripts.prepare_release import expected_assets, prepare_release


class PrepareReleaseTests(unittest.TestCase):
    def test_prerelease_names_all_four_packages(self):
        names = expected_assets("0.4.0-beta.1")
        self.assertEqual(
            names,
            (
                "Hethereau-HHT-Windows-x64-0.4.0-beta.1.exe",
                "hethereau-hobbies-tool_0.4.0~beta.1_amd64.deb",
                "Hethereau-HHT-Linux-x86_64-0.4.0-beta.1.tar.gz",
                "Hethereau-HHT-Android-0.4.0-beta.1.apk",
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
            (assets / "THIRD_PARTY_NOTICES.md").write_text("license inventory", encoding="utf-8")
            template.write_text(
                "## HHT {{VERSION}}\n{{WINDOWS_ASSET}} {{DEB_ASSET}} {{LINUX_ASSET}} {{ANDROID_ASSET}}",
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
            self.assertIn("THIRD_PARTY_NOTICES.md", checksums)
            text = output.read_text(encoding="utf-8")
            self.assertIn("1.2.3", text)
            self.assertIn("Mint", text)
            self.assertIn("SHA256SUMS.txt", text)
            self.assertIn("Hethereau-HHT-Android-1.2.3.apk", text)

    def test_missing_package_fails_before_preparing_release(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            assets = root / "assets"
            assets.mkdir()
            template = root / "TEMPLATE.md"
            template.write_text("## HHT {{VERSION}}", encoding="utf-8")
            with self.assertRaises(FileNotFoundError):
                prepare_release(
                    version="1.2.3",
                    assets_dir=assets,
                    notes_dir=root / "notes",
                    template_path=template,
                    notes_output=root / "release-notes.md",
                )


if __name__ == "__main__":
    unittest.main()
