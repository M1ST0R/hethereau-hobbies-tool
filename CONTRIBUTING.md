# Contributing to HHT

Thanks for helping improve Hethereau Hobbies Tool.

## Development requirements

- Python 3.10 or newer.
- Tesseract OCR 5 available on `PATH` for desktop OCR tests and source runs.
- Windows: Python Launcher and Tesseract with the required language data.
- Linux: X11, Tesseract, `scrot`, and `wmctrl`.
- Android changes: JDK 17, Android SDK platform/build tools 36, and Gradle 9.6.0. The Gradle Wrapper has not yet been generated; see [docs/ANDROID_GRADLE_WRAPPER.md](docs/ANDROID_GRADLE_WRAPPER.md).

Use `start.bat` on Windows or `./start.sh` on Linux to create/use a local `.venv` and install the pinned runtime dependencies. The launch scripts do not install dependencies into system Python and do not request elevation for package installation. Windows UAC elevation is requested by the app only when it starts.

For development tools, install `requirements-dev.txt`.

## Checks before opening a pull request

Run from the repository root:

```bash
python -m py_compile hht_core.py hht_engine.py hht_ocr.py hht_hotkeys.py hht_qt_backend.py hht_qt_main.py
python -m unittest discover -s tests -v
python -m pyflakes hht_core.py hht_engine.py hht_build_info.py hht_ocr.py hht_hotkeys.py hht_qt_backend.py hht_qt_main.py tests scripts
python -m ruff check . --ignore BLE001
python -m ruff check . --select BLE001 --exit-zero
python -m mypy --config-file pyproject.toml
python scripts/check_material_symbols.py
python scripts/check_qml.py
```

The CI currently treats the selected Ruff rules other than BLE001 as blocking. BLE001 broad-exception findings are emitted as a warning baseline. Mypy is initially non-blocking while the existing type errors are triaged. OCR integration tests skip when Tesseract is unavailable.

Android unit tests and APK assembly can be run from `android/` with the installed Gradle 9.6.0 executable:
```bash
gradle --no-daemon :app:testDevDebugUnitTest :app:assembleDevDebug :app:assembleStableRelease
```

## Safe automation testing

- Do not let automated tests send real mouse/keyboard input to an active game or desktop session.
- Use injected input/capture functions and synthetic PIL images for OCR and interaction tests.
- Do not commit real gameplay screenshots, player identifiers, account data, logs with personal information, configuration files, tokens or signing keys.
- Do not change click coordinates, game-economy values, wait durations or OCR thresholds without a reproduced defect and a dedicated regression test.
- Treat Windows UAC, DPI scaling, Linux X11, Android overlay/accessibility/screen capture and in-game behavior as manual checks when the CI runner cannot validate them.

## Pull requests and commits

- Keep each logical fix or review item in its own commit when practical.
- Use Conventional Commits, for example `fix(ocr): reject unstable counter reads`, `test(android): cover internal broadcast permissions`, or `docs: update setup instructions`.
- Describe what changed, why it is safe, and the exact checks that were run. Separate checks that passed in CI from device/game checks that require manual verification.
- Update the English and Russian READMEs when user-visible behavior or setup changes.
- Add a deterministic regression test for bug fixes whenever practical.

## Release process

1. Open **Actions → Prepare release notes → Run workflow** on `main`.
2. Enter the new version without `v` (for example `1.0.2`) and the previous release tag (for example `v1.0.1`).
3. The workflow generates a changelog from GitHub and commits `docs/releases/vVERSION.md` to `main`.
4. Review the generated file. Rewrite or expand the highlights so they describe user-visible changes, and verify requirements, limitations, and download descriptions.
5. After the release notes and CI are ready, create and push the matching tag `vVERSION`. The build workflow validates the four platform packages, generates SHA-256 checksums, and publishes the curated versioned notes.
6. Do not publish a release if its `docs/releases/vVERSION.md` file is missing or still contains unresolved placeholders.

All release packages use the same filename structure:

`hethereau-hobbies-tool-VERSION-PLATFORM.EXT`

Examples: `hethereau-hobbies-tool-1.0.2-Windows-x64.exe`, `hethereau-hobbies-tool-1.0.2-Linux-x86_64.deb`, `hethereau-hobbies-tool-1.0.2-Linux-x86_64.tar.gz`, and `hethereau-hobbies-tool-1.0.2-Android.apk`.

Third-party notices remain bundled with the desktop distributions. They are not published as a separate Windows download.
