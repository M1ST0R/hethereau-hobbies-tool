#!/usr/bin/env python3
"""Generate a versioned release-note draft from the shared template and GitHub changelog."""

from __future__ import annotations

import argparse
import re
from pathlib import Path



VERSION_PATTERN = re.compile(r"^\\d+\\.\\d+\\.\\d+(?:-[0-9A-Za-z.-]+)?$")


def expected_assets(version: str) -> tuple[str, str, str, str]:
    return (
        f"hethereau-hobbies-tool-{version}-Windows-x64.exe",
        f"hethereau-hobbies-tool-{version}-Linux-x86_64.deb",
        f"hethereau-hobbies-tool-{version}-Linux-x86_64.tar.gz",
        f"hethereau-hobbies-tool-{version}-Android.apk",
    )


def create_release_notes(
    version: str,
    previous_tag: str,
    changelog: str,
    template_path: Path,
    output_path: Path,
) -> Path:
    if not VERSION_PATTERN.fullmatch(version):
        raise ValueError(f"Invalid release version: {version}")
    if not previous_tag.startswith("v") or not previous_tag[1:]:
        raise ValueError("Previous tag must include the leading 'v'.")
    if not changelog.strip():
        raise ValueError("GitHub generated changelog is empty.")

    windows, deb, linux, android = expected_assets(version)
    notes = template_path.read_text(encoding="utf-8")
    substitutions = {
        "{{VERSION}}": version,
        "{{PREVIOUS_TAG}}": previous_tag,
        "{{CHANGELOG}}": changelog.strip(),
        "{{WINDOWS_ASSET}}": windows,
        "{{DEB_ASSET}}": deb,
        "{{LINUX_ASSET}}": linux,
        "{{ANDROID_ASSET}}": android,
    }
    for placeholder, value in substitutions.items():
        notes = notes.replace(placeholder, value)

    if "{{" in notes or "}}" in notes:
        raise ValueError("Release-note template contains unresolved placeholders.")

    output_path.parent.mkdir(parents=True, exist_ok=True)
    output_path.write_text(notes.rstrip() + "\n", encoding="utf-8")
    return output_path


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--version", required=True)
    parser.add_argument("--previous-tag", required=True)
    parser.add_argument("--changelog", type=Path, required=True)
    parser.add_argument("--template", type=Path, default=Path("docs/releases/TEMPLATE.md"))
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()

    create_release_notes(
        version=args.version,
        previous_tag=args.previous_tag,
        changelog=args.changelog.read_text(encoding="utf-8"),
        template_path=args.template,
        output_path=args.output,
    )
    print(f"Created release-note draft: {args.output}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
