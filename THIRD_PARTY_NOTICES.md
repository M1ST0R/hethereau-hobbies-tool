# Third-party notices

This file records third-party packages and assets used by Hethereau Hobbies Tool (HHT). Version numbers below reflect the repository's pinned direct dependencies and the transitive packages resolved by the CI build on 5 December 2026. License labels are taken from the package/project metadata linked in the table; they are summaries, not substitutes for the license texts shipped by the upstream projects.

## Desktop application — Python runtime

| Component | Version | License metadata | Upstream source |
|---|---:|---|---|
| PySide6-Essentials | 6.12.0 | LGPL-3.0-only OR GPL-2.0-only OR GPL-3.0-only OR commercial | [PyPI](https://pypi.org/project/PySide6-Essentials/6.12.0/) · [Qt for Python](https://doc.qt.io/qtforpython-6/) |
| shiboken6 | 6.12.0 | LGPL/GPL/commercial licensing options from Qt for Python | [PyPI](https://pypi.org/project/shiboken6/6.12.0/) |
| pynput | 1.8.2 | LGPLv3 | [PyPI](https://pypi.org/project/pynput/1.8.2/) |
| PyAutoGUI | 0.9.54 | BSD-3-Clause | [PyPI](https://pypi.org/project/PyAutoGUI/0.9.54/) |
| pytesseract | 0.3.13 | Apache-2.0 | [PyPI](https://pypi.org/project/pytesseract/0.3.13/) |
| Pillow | 12.3.0 | MIT-CMU | [PyPI](https://pypi.org/project/Pillow/12.3.0/) |
| psutil | 7.2.2 | BSD-3-Clause | [PyPI](https://pypi.org/project/psutil/7.2.2/) |
| pywin32 | 312 | PSF license metadata; see upstream files for component-specific terms | [PyPI](https://pypi.org/project/pywin32/312/) |
| pywin32-ctypes | 0.2.3 | BSD-3-Clause | [PyPI](https://pypi.org/project/pywin32-ctypes/0.2.3/) |
| python-xlib | 0.33 | LGPL-2.1-or-later | [PyPI](https://pypi.org/project/python-xlib/0.33/) |
| evdev | 1.9.3 (Python 3.10); 2.0.0 (Python 3.11+) | BSD-3-Clause | [PyPI](https://pypi.org/project/evdev/) |
| PyGetWindow | 0.0.9 | BSD | [PyPI](https://pypi.org/project/PyGetWindow/0.0.9/) |
| PyScreeze | 1.0.1 | MIT | [PyPI](https://pypi.org/project/PyScreeze/1.0.1/) |
| PyMsgBox | 2.0.1 | GPL-3.0-or-later | [PyPI](https://pypi.org/project/PyMsgBox/2.0.1/) |
| PyTweening | 1.2.0 | MIT | [PyPI](https://pypi.org/project/PyTweening/1.2.0/) |
| MouseInfo | 0.1.3 | GPL-3.0-or-later | [PyPI](https://pypi.org/project/MouseInfo/0.1.3/) |
| PyRect | 0.2.0 | BSD | [PyPI](https://pypi.org/project/PyRect/0.2.0/) |
| pyperclip | 1.11.0 | BSD | [PyPI](https://pypi.org/project/pyperclip/1.11.0/) |
| six | 1.17.0 | MIT | [PyPI](https://pypi.org/project/six/1.17.0/) |

PyGetWindow, PyScreeze, PyMsgBox, PyTweening, MouseInfo, PyRect and pyperclip are resolved through the PyAutoGUI dependency tree. pywin32 and pywin32-ctypes are Windows-specific; python-xlib and evdev are Linux-specific.

## OCR engine and trained data

- **Tesseract OCR 5.5.3** — Apache-2.0. The Windows build downloads the upstream Tesseract installer and verifies its SHA-256 before packaging. The Linux package depends on the distribution's Tesseract packages.
  - [Tesseract source and license](https://github.com/tesseract-ocr/tesseract)
- **tessdata_fast English model** — Apache-2.0. The Android build downloads the pinned `eng.traineddata` file from the upstream 4.0.0 model tree and checks both Git blob SHA-1 and SHA-256 before building.
  - [tessdata_fast source and license](https://github.com/tesseract-ocr/tessdata_fast)

## Android

- **Tesseract4Android OpenMP 4.9.0** — Apache-2.0 (Java/JNI wrapper).
  - [Upstream project and 4.9.0 release](https://github.com/adaptech-cz/Tesseract4Android/releases/tag/4.9.0)
- The 4.9.0 upstream project identifies these bundled native dependencies; their upstream licenses must also be retained with any redistribution of the resulting native library:
  - **Tesseract OCR 5.5.1** — Apache-2.0: [source and license](https://github.com/tesseract-ocr/tesseract)
  - **Leptonica 1.85.0** — BSD-2-Clause: [upstream source](https://github.com/DanBloomberg/leptonica)
  - **libjpeg v9f (Independent JPEG Group)** — IJG license terms: [upstream legal notice](https://github.com/libjpeg-turbo/ijg/blob/main/README)
  - **libpng 1.6.48** — zlib/libpng License: [upstream license](https://opensource.org/license/zlib)
- **JUnit 4.13.2** — Eclipse Public License 1.0; test-only dependency (`testImplementation`), not included in the runtime APK: [Maven Central metadata](https://central.sonatype.com/artifact/junit/junit/4.13.2)
- **tessdata_fast English model** — Apache-2.0; pinned Android asset described above.

Android framework and SDK components are supplied by the Android SDK/platform and are not vendored as source in this repository.

## Fonts and interface assets

- **Material Symbols Outlined** — Apache-2.0. The bundled SVG glyphs are covered by [LICENSE-MATERIAL-SYMBOLS.txt](LICENSE-MATERIAL-SYMBOLS.txt). [Upstream project](https://github.com/google/material-design-icons).
- **Montserrat Variable** — SIL Open Font License 1.1. The bundled font is accompanied by [assets/fonts/OFL.txt](assets/fonts/OFL.txt).

## Build and development tools

- **PyInstaller 6.22.3** — GPL-2.0-or-later with the PyInstaller bootloader exception. It is a build tool, not a separately installed HHT runtime dependency. [Project license](https://github.com/pyinstaller/pyinstaller/blob/develop/COPYING.txt).
- **resvg_py 0.5.0** — build-time-only dependency from `requirements-dev.txt`. The package metadata page did not expose a machine-readable license in the metadata reviewed for this notice; check the exact source distribution's license files before redistributing this tool separately. [PyPI](https://pypi.org/project/resvg-py/0.5.0/).

## License review required before redistribution

The package metadata identifies LGPL-licensed components (Qt for Python/PySide6 and pynput) and GPL-3.0-or-later transitive components (MouseInfo and PyMsgBox) in the desktop dependency tree. The project owner must review the applicable obligations, notices, source/offering requirements and compatibility of the complete dependency set before distributing builds.

In particular, the owner must obtain a legal review of the LGPL obligations for the PyInstaller `--onefile` distribution of Qt for Python and pynput. This notice is an inventory, not a legal opinion or a conclusion that the current packaging method satisfies every license condition.
