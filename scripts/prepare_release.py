#!/usr/bin/env python3
"""Validate release packages, create checksums, and render the reviewed release draft."""

from __future__ import annotations

import argparse
import hashlib
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]
DRAFT_NOTICE = (
    "> 📝 **Release draft:** this file is refreshed automatically by regular builds. "
    "Review it before publishing.\n"
)
CHARACTER_NOTE = (
    "### 👥 Required characters\n\n"
    "For the Owner's Selection automation to work correctly, the team must include "
    "**Mint, Nanally, and Baicang**.\n"
)
CHECKSUM_NOTE = (
    "### 🔐 Package integrity\n\n"
    "SHA-256 hashes for every published package are included in **SHA256SUMS.txt**.\n"
)


def expected_assets(version: str) -> tuple[str, str, str, str]:
    return (
        f"hethereau-hobbies-tool-{version}-Windows-x64.exe",
        f"hethereau-hobbies-tool-{version}-Linux-x86_64.deb",
        f"hethereau-hobbies-tool-{version}-Linux-x86_64.tar.gz",
        f"hethereau-hobbies-tool-{version}-Android.apk",
    )


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def _render_draft(notes: str, version: str, names: tuple[str, str, str, str]) -> str:
    windows, deb, linux, android = names
    notes = notes.replace(DRAFT_NOTICE, "", 1)
    notes = notes.replace(
        "## 🚀 Hethereau Hobbies Tool — Release draft",
        f"## 🚀 Hethereau Hobbies Tool v{version}",
    )
    notes = notes.replace("/download/vNEXT/", f"/download/v{version}/")
    for old_name, new_name in zip(
        (
            "hethereau-hobbies-tool-NEXT-Windows-x64.exe",
            "hethereau-hobbies-tool-NEXT-Linux-x86_64.deb",
            "hethereau-hobbies-tool-NEXT-Linux-x86_64.tar.gz",
            "hethereau-hobbies-tool-NEXT-Android.apk",
        ),
        names,
    ):
        notes = notes.replace(old_name, new_name)
    return notes


def prepare_release(
    version: str,
    assets_dir: Path,
    notes_dir: Path,
    notes_output: Path,
) -> list[Path]:
    assets_dir.mkdir(parents=True, exist_ok=True)
    names = expected_assets(version)
    expected_paths = [assets_dir / name for name in names]
    missing = [path.name for path in expected_paths if not path.is_file() or path.stat().st_size == 0]
    if missing:
        raise FileNotFoundError(
            "Release is missing one or more required packages: " + ", ".join(missing)
        )

    unexpected = sorted(
        path.name for path in assets_dir.iterdir()
        if path.is_file() and path.name not in names and path.name != "SHA256SUMS.txt"
    )
    if unexpected:
        raise ValueError(
            "Unexpected files in release asset directory: " + ", ".join(unexpected)
        )

    checksum_path = assets_dir / "SHA256SUMS.txt"
    if checksum_path.exists():
        checksum_path.unlink()
    checksum_lines = [f"{sha256(path)}  {path.name}" for path in expected_paths]
    checksum_path.write_text("\\n".join(checksum_lines) + "\\n", encoding="utf-8")

    version_notes = notes_dir / f"v{version}.md"
    draft_notes = notes_dir / "DRAFT.md"
    generated_from_draft = False
    if version_notes.is_file():
        notes = version_notes.read_text(encoding="utf-8")
    elif draft_notes.is_file():
        notes = _render_draft(
            draft_notes.read_text(encoding="utf-8"),
            version=version,
            names=names,
        )
        generated_from_draft = True
    else:
        raise FileNotFoundError(
            f"Curated release notes are required: {draft_notes}. "
            "Run the Build workflow on main to generate DRAFT.md, then review it."
        )

    substitutions = {
        "{{VERSION}}": version,
        "{{WINDOWS_ASSET}}": names[0],
        "{{DEB_ASSET}}": names[1],
        "{{LINUX_ASSET}}": names[2],
        "{{ANDROID_ASSET}}": names[3],
    }
    for placeholder, value in substitutions.items():
        notes = notes.replace(placeholder, value)

    if "{{" in notes or "}}" in notes:
        raise ValueError(f"Unresolved release-note placeholder in {version_notes}")
    if not all(name in notes for name in ("Mint", "Nanally", "Baicang")):
        notes = notes.rstrip() + "\\n\\n" + CHARACTER_NOTE
    if "SHA256SUMS.txt" not in notes:
        notes = notes.rstrip() + "\\n\\n" + CHECKSUM_NOTE

    if generated_from_draft:
        version_notes.parent.mkdir(parents=True, exist_ok=True)
        version_notes.write_text(notes.rstrip() + "\\n", encoding="utf-8")

    notes_output.parent.mkdir(parents=True, exist_ok=True)
    notes_output.write_text(notes.rstrip() + "\\n", encoding="utf-8")
    return [*expected_paths, checksum_path]


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--version", required=True, help="SemVer release version without leading v")
    parser.add_argument("--assets-dir", type=Path, default=ROOT / "release-assets")
    parser.add_argument("--notes-dir", type=Path, default=ROOT / "docs" / "releases")
    parser.add_argument("--notes-output", type=Path, default=ROOT / "release-notes.md")
    args = parser.parse_args()

    assets = prepare_release(
        version=args.version,
        assets_dir=args.assets_dir,
        notes_dir=args.notes_dir,
        notes_output=args.notes_output,
    )
    print("Validated release assets:")
    for asset in assets:
        print(f" - {asset.name}")
    print(f"Prepared curated release notes: {args.notes_dir / f'v{args.version}.md'}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
