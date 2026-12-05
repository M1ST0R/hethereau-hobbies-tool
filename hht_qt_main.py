"""Application entry point for the PySide6 + Qt Quick interface."""

from __future__ import annotations

import ctypes
import os
import sys

from PySide6.QtCore import QUrl
from PySide6.QtGui import QGuiApplication, QIcon, QFont, QFontDatabase
from PySide6.QtQml import QQmlApplicationEngine

from hht_core import APP_TITLE, ensure_windows_admin, resource_path
from hht_qt_backend import HHTBackend


def main() -> int:
    if os.name == "nt":
        try:
            windll = getattr(ctypes, "windll")  # noqa: B009 - only available on Windows
            windll.shell32.SetCurrentProcessExplicitAppUserModelID(
                "M1ST0R.HethereauHobbiesTool"
            )
        except Exception:
            # The AppUserModelID is cosmetic; startup does not depend on it.
            pass

    if not ensure_windows_admin():
        return 0

    # Qt 6 configures Per-Monitor DPI Awareness V2; do not override it manually.
    app = QGuiApplication(sys.argv)
    app.setApplicationName(APP_TITLE)
    app.setOrganizationName("M1ST0R")
    app.setOrganizationDomain("github.com/M1ST0R")

    # Load the bundled variable Montserrat font so the UI looks consistent
    # on Windows and Linux even when Montserrat is not installed system-wide.
    montserrat_path = resource_path(os.path.join("assets", "fonts", "Montserrat[wght].ttf"))
    montserrat_id = QFontDatabase.addApplicationFont(montserrat_path) if os.path.isfile(montserrat_path) else -1
    bundled_families = QFontDatabase.applicationFontFamilies(montserrat_id) if montserrat_id >= 0 else []
    installed_fonts = {family.casefold(): family for family in QFontDatabase.families()}
    preferred_fonts = ("Montserrat", "Segoe UI", "Inter", "Noto Sans", "Liberation Sans", "DejaVu Sans")
    ui_font_family = (
        bundled_families[0]
        if bundled_families
        else next(
            (installed_fonts[name.casefold()] for name in preferred_fonts if name.casefold() in installed_fonts),
            QFont().defaultFamily(),
        )
    )
    ui_font = QFont(ui_font_family)
    ui_font.setStyleStrategy(QFont.StyleStrategy.PreferAntialias)
    app.setFont(ui_font)
    icon_path = resource_path("assets/app_icon.png")
    if os.path.isfile(icon_path):
        app.setWindowIcon(QIcon(icon_path))

    engine = QQmlApplicationEngine()
    backend = HHTBackend()
    engine.rootContext().setContextProperty("backend", backend)
    engine.load(QUrl.fromLocalFile(resource_path("qml/Main.qml")))

    if not engine.rootObjects():
        backend.shutdown()
        return 1

    app.aboutToQuit.connect(backend.shutdown)
    return app.exec()


if __name__ == "__main__":
    raise SystemExit(main())
