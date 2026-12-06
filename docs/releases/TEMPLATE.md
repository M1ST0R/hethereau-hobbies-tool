## 🚀 Hethereau Hobbies Tool v{{VERSION}}

Hethereau Hobbies Tool (HHT) is a desktop and Android toolkit for automating repetitive activities in **Neverness to Everness**. This release brings together the latest improvements to the desktop application and Android companion.

{{CHANGELOG}}

### ✨ What HHT includes

- **🖥️ Desktop application** — PySide6 + Qt Quick (QML), English and Russian interfaces, Light and Dark themes, persistent settings, and diagnostics.
- **🎮 Owner's Selection automation** — event navigation, service/Hammer actions, income tracking, reward collection, and energy-aware cycle handling.
- **🔎 OCR and target detection** — reads challenge income and event-menu energy from the game UI, with checks intended to reject unstable readings.
- **⌨️ Controls and diagnostics** — configurable global hotkeys and saved OCR/click-target captures for troubleshooting.

### 📦 Downloads

Choose the package for your platform:

- **🪟 Windows 10/11 · x64:** [{{WINDOWS_ASSET}}](https://github.com/M1ST0R/hethereau-hobbies-tool/releases/download/v{{VERSION}}/{{WINDOWS_ASSET}}) — portable executable; Tesseract OCR is bundled.
- **🐧 Debian / Ubuntu · x86_64:** [{{DEB_ASSET}}](https://github.com/M1ST0R/hethereau-hobbies-tool/releases/download/v{{VERSION}}/{{DEB_ASSET}}) — installable package for X11; dependencies are declared by the package.
- **🐧 Linux · x86_64:** [{{LINUX_ASSET}}](https://github.com/M1ST0R/hethereau-hobbies-tool/releases/download/v{{VERSION}}/{{LINUX_ASSET}}) — portable archive for X11; install Tesseract OCR separately.
- **🤖 Android 8.0+:** [{{ANDROID_ASSET}}](https://github.com/M1ST0R/hethereau-hobbies-tool/releases/download/v{{VERSION}}/{{ANDROID_ASSET}}) — signed stable APK.

### ⚙️ Requirements

- **Android:** Android 8.0 or newer. Grant overlay, screen-capture, and HHT Tap Control permissions when prompted.
- **Owner's Selection:** the team must include **Mint, Nanally, and Baicang** for the automation to work correctly.
- **Linux:** currently targets X11 sessions.
- **Android display:** automation targets the built-in 20:9 landscape profile and assumes NTE fills the display.

### ℹ️ Important notes

- The currently available automation module is **Owner's Selection**. Fishing and other activities are planned for future modules.
- OCR accuracy depends on the game's UI scale and screen resolution. Supervise the first run, especially after changing either setting.
- HHT is an unofficial community project and is not affiliated with or endorsed by the developers of Neverness to Everness.

### 🔐 Package integrity

SHA-256 hashes for all four release packages are included in [SHA256SUMS.txt](https://github.com/M1ST0R/hethereau-hobbies-tool/releases/download/v{{VERSION}}/SHA256SUMS.txt).

---

<sub>Prepared from the reviewed release notes for v{{VERSION}}. Please read the requirements and limitations before using automation.</sub>
