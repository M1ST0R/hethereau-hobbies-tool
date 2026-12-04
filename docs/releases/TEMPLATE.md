## Hethereau Hobbies Tool v{{VERSION}}

Hethereau Hobbies Tool (HHT) automates repetitive activities in Neverness to Everness through a unified desktop application.

### Highlights

- **Integrated desktop app** — PySide6 + Qt Quick (QML) interface with English and Russian languages, Light and Dark themes, persistent settings, and an in-app workspace.
- **Owner's Selection automation** — opens the event shop, operates the service/hammer action, tracks challenge income, claims the reward, checks available energy, and repeats the cycle while possible.
- **Adaptive target detection** — reads the current level's income target directly from the game instead of relying on a fixed level table.
- **Screen-aware OCR** — scans energy on the event start menu and income during the challenge; independent screenshot checks reject unstable readings.
- **Continuous input cadence** — keeps service actions on a measured cadence while OCR monitors income; an unchanged counter does not by itself mark the challenge as complete.
- **Configurable controls and diagnostics** — assign custom global hotkeys and inspect saved OCR and click-target captures when troubleshooting.

### Downloads

This release provides all three desktop packages:

- **Windows 10/11 x64:** `{{WINDOWS_ASSET}}` — portable single-file executable with Tesseract OCR bundled. Windows may ask for Administrator approval (UAC).
- **Debian / Ubuntu x86_64:** `{{DEB_ASSET}}` — installable package for X11; required system dependencies are declared by the package.
- **Linux x86_64:** `{{LINUX_ASSET}}` — portable package for X11; install Tesseract OCR separately.

### Requirements

- **Owner's Selection:** the team must include **Mint, Nanally, and Baicang** for the automation to work correctly.

### Notes

- **Required characters for Owner's Selection:** the team must include **Mint, Nanally, and Baicang**.
- SHA-256 hashes for every published package are included in **SHA256SUMS.txt**.

### Notes

- The currently available automation module is **Owner's Selection**. Fishing and other activities are planned for future modules.
- Linux support currently targets **X11** sessions.
- OCR depends on the game's UI scale and screen resolution. Supervise the first run after changing resolution or UI scale.
- HHT is an unofficial community project and is not affiliated with or endorsed by the developers of Neverness to Everness.
