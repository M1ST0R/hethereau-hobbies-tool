"""Qt/QML bridge for the GUI-independent HHT automation engine.

The QML layer communicates with AutomationEngine through Qt signals, callbacks
and slots; no legacy desktop widget toolkit is involved.
"""

from __future__ import annotations

import threading
import time

from PySide6.QtCore import QObject, Property, Signal, Slot, Qt
from PySide6.QtGui import QGuiApplication

from hht_core import APP_CHANNEL, APP_VERSION, MAX_LOG_ENTRIES, configure_tesseract
from hht_engine import AutomationEngine
from hht_hotkeys import (
    base_from_pynput_key, build_hotkey, display_hotkey,
    is_valid_hotkey, modifier_from_pynput_key, hotkey_from_qt,
)
try:
    from pynput import keyboard
except Exception:
    # The backend reports that global shortcuts are unavailable and keeps GUI controls usable.
    keyboard = None


class HHTBackend(QObject):
    statusChanged = Signal()
    metricsChanged = Signal()
    windowChanged = Signal()
    languageChanged = Signal()
    themeChanged = Signal()
    logsChanged = Signal()
    logAdded = Signal(str)
    logsReset = Signal()
    hotkeyRequested = Signal(str)
    runStateChanged = Signal()
    hotkeysChanged = Signal()

    def __init__(self) -> None:
        super().__init__()
        self._lock = threading.RLock()
        self._log_lines: list[str] = []
        self._hotkey_capture_active = False
        self._running = False
        configure_tesseract()
        self.core = AutomationEngine(
            on_log=self._receive_engine_log,
            on_status=self._receive_engine_status,
            on_metric=self._receive_engine_metric,
            on_window_status=self._receive_engine_window_status,
            on_worker_started=self._receive_engine_worker_started,
            on_worker_finished=self._receive_engine_worker_finished,
        )
        core = self.core

        self._status = core.current_status
        self._stage = core.current_stage
        self._cycles = core.ui_metrics["cycles"]
        self._energy = core.ui_metrics["energy"]
        self._income = core.ui_metrics["income"]
        self._window_status = "Поиск HTGame.exe…"
        self._game_connected = False
        self._language = core.language
        self._theme = core.theme_mode
        self._toggle_hotkey = core.toggle_hotkey
        self._stop_hotkey = core.stop_hotkey

        core.refresh_game_window(silent=True)
        self.hotkeyRequested.connect(self._handle_hotkey)
        self._start_hotkeys()

        self.log("HHT готов. Управление доступно в главной панели.")
        self.log("Открой событие «Подборка владельца» перед запуском.")

    @Property(str, notify=statusChanged)
    def status(self) -> str:
        return self.core.tr(self._status)

    @Property(str, notify=statusChanged)
    def stage(self) -> str:
        return self.core.tr(self._stage)

    @Property(str, notify=metricsChanged)
    def cycles(self) -> str:
        return self._cycles

    @Property(str, notify=metricsChanged)
    def energy(self) -> str:
        return self._energy

    @Property(str, notify=metricsChanged)
    def income(self) -> str:
        return self._income

    @Property(str, notify=windowChanged)
    def windowStatus(self) -> str:
        return self.core.tr(self._window_status)

    @Property(bool, notify=windowChanged)
    def gameConnected(self) -> bool:
        return self._game_connected

    @Property(bool, notify=runStateChanged)
    def running(self) -> bool:
        return self._running

    @Property(bool, notify=runStateChanged)
    def paused(self) -> bool:
        return self.core.pause_event.is_set()

    @Property(str, notify=languageChanged)
    def language(self) -> str:
        return self._language

    @Property(str, notify=themeChanged)
    def theme(self) -> str:
        return self._theme

    @Property(str, notify=hotkeysChanged)
    def toggleHotkey(self) -> str:
        return self._toggle_hotkey

    @Property(str, notify=hotkeysChanged)
    def stopHotkey(self) -> str:
        return self._stop_hotkey

    @Property(str, constant=True)
    def version(self) -> str:
        return APP_VERSION

    @Property(str, constant=True)
    def channel(self) -> str:
        return APP_CHANNEL

    @Property(str, notify=logsChanged)
    def logsText(self) -> str:
        with self._lock:
            return "\n".join(self._log_lines)

    @Property(int, notify=logsChanged)
    def logCount(self) -> int:
        with self._lock:
            return len(self._log_lines)

    def log(self, message: str) -> None:
        self.core.log(message)

    def _receive_engine_log(self, stamp: str, message: str) -> None:
        core = getattr(self, "core", None)
        visible = core.tr(message) if core is not None else message
        line = f"{stamp}  ·  {visible}"
        with self._lock:
            self._log_lines.append(line)
            if len(self._log_lines) > MAX_LOG_ENTRIES:
                self._log_lines.pop(0)
        self.logAdded.emit(line)
        self.logsChanged.emit()

    def _receive_engine_status(self, status: str, stage: str | None = None) -> None:
        self._status = status
        if stage is not None:
            self._stage = stage
        self.statusChanged.emit()
        self.runStateChanged.emit()

    def _receive_engine_metric(self, metric: str, value: str) -> None:
        if metric == "cycles":
            self._cycles = value
        elif metric == "energy":
            self._energy = value
        elif metric == "income":
            self._income = value
        self.metricsChanged.emit()

    def _receive_engine_window_status(self, text: str, found: bool) -> None:
        self._window_status = text
        self._game_connected = bool(found)
        self.windowChanged.emit()

    def _receive_engine_worker_started(self) -> None:
        self._running = True
        self.runStateChanged.emit()

    def _receive_engine_worker_finished(self) -> None:
        self._running = False
        self.runStateChanged.emit()

    @Slot()
    def toggleRunPause(self) -> None:
        self.core.toggle_run_pause()
        self.runStateChanged.emit()

    @Slot()
    def stop(self) -> None:
        self.core.stop()
        self.runStateChanged.emit()

    @Slot()
    def scanState(self) -> None:
        self.core.scan_state_manual()

    @Slot()
    def refreshGameWindow(self) -> None:
        self.core.refresh_game_window(silent=False)

    @Slot()
    def copyAllLogs(self) -> None:
        with self._lock:
            text = "\\n".join(self._log_lines)
        QGuiApplication.clipboard().setText(text)

    @Slot()
    def clearLogs(self) -> None:
        with self._lock:
            self._log_lines.clear()
        self.core.clear_log_history()
        self.logsReset.emit()
        self.logsChanged.emit()

    @Slot(str)
    def setLanguage(self, language: str) -> None:
        if language not in ("en", "ru") or language == self._language:
            return
        self.core.language = language
        self._language = language
        self.core._save_preferences()
        self._rebuild_translated_logs()
        self.languageChanged.emit()
        self.statusChanged.emit()
        self.windowChanged.emit()

    def _rebuild_translated_logs(self) -> None:
        with self._lock:
            self._log_lines = [
                f"{stamp}  ·  {self.core.tr(message)}"
                for stamp, message in self.core.log_history_snapshot()
            ][-MAX_LOG_ENTRIES:]
        self.logsReset.emit()
        self.logsChanged.emit()

    @Slot(str, str)
    def setHotkeys(self, toggle_hotkey: str, stop_hotkey: str) -> None:
        toggle_hotkey = str(toggle_hotkey).upper()
        stop_hotkey = str(stop_hotkey).upper()

        if not is_valid_hotkey(toggle_hotkey) or not is_valid_hotkey(stop_hotkey):
            self.log("Не удалось применить клавишу. Нажми обычную клавишу или сочетание с Ctrl, Alt, Shift или Win.")
            self.hotkeysChanged.emit()
            return
        if toggle_hotkey == stop_hotkey:
            self.log("Клавиши запуска и остановки должны отличаться.")
            self.hotkeysChanged.emit()
            return
        if (toggle_hotkey, stop_hotkey) == (self._toggle_hotkey, self._stop_hotkey):
            self.hotkeysChanged.emit()
            return

        self._toggle_hotkey = toggle_hotkey
        self._stop_hotkey = stop_hotkey
        self.core.toggle_hotkey = toggle_hotkey
        self.core.stop_hotkey = stop_hotkey
        self.core._save_preferences()
        self._start_hotkeys()
        self.hotkeysChanged.emit()
        self.log(
            "Горячие клавиши обновлены: "
            f"{display_hotkey(toggle_hotkey)} / {display_hotkey(stop_hotkey)}."
        )

    @Slot(bool)
    def setHotkeyCaptureActive(self, active: bool) -> None:
        """Temporarily suppress global shortcuts while QML is recording a key."""
        self._hotkey_capture_active = bool(active)
        with self.core.hotkey_lock:
            self.core.pressed_hotkey_modifiers.clear()

    @Slot(str, int, str, int)
    def captureHotkey(self, action: str, key_code: int, key_text: str, modifiers: int) -> None:
        if action not in ("toggle", "stop"):
            return
        try:
            key_name = Qt.Key(int(key_code)).name or ""
        except (TypeError, ValueError):
            key_name = ""
        shortcut = hotkey_from_qt(key_name, key_text, int(modifiers))
        if shortcut is None:
            self.log("Shift, Ctrl, Alt и Win нельзя назначить отдельно. Удерживай модификатор и нажми другую клавишу.")
            return
        self.setHotkeyCaptureActive(False)
        if action == "toggle":
            self.setHotkeys(shortcut, self._stop_hotkey)
        else:
            self.setHotkeys(self._toggle_hotkey, shortcut)

    @Slot(str)
    def setTheme(self, theme: str) -> None:
        if theme not in ("dark", "light") or theme == self._theme:
            return
        self.core.theme_mode = theme
        self._theme = theme
        self.core._save_preferences()
        self.themeChanged.emit()

    @Slot(str)
    def openUrl(self, url: str) -> None:
        from PySide6.QtCore import QUrl
        from PySide6.QtGui import QDesktopServices
        QDesktopServices.openUrl(QUrl(url))

    def _start_hotkeys(self) -> None:
        previous_listener = self.core.hotkey_listener
        if previous_listener is not None:
            try:
                previous_listener.stop()
                previous_listener.join(timeout=0.25)
            except Exception:
                # Listener shutdown is best-effort; the OS hook may already be stopped.
                pass
            self.core.hotkey_listener = None

        with self.core.hotkey_lock:
            self.core.pressed_hotkey_modifiers.clear()

        if keyboard is None:
            self.log("Глобальные клавиши недоступны; используй кнопки приложения.")
            return

        def on_press(key):
            if self._hotkey_capture_active:
                return
            if time.monotonic() < getattr(self.core, "ignore_hotkey_until", 0.0):
                return
            modifier = modifier_from_pynput_key(key)
            if modifier:
                with self.core.hotkey_lock:
                    self.core.pressed_hotkey_modifiers.add(modifier)
                return

            base = base_from_pynput_key(key)
            if base is None:
                return
            with self.core.hotkey_lock:
                shortcut = build_hotkey(base, self.core.pressed_hotkey_modifiers)
                if shortcut == self._toggle_hotkey:
                    name = "toggle"
                elif shortcut == self._stop_hotkey:
                    name = "stop"
                else:
                    return
                now = time.monotonic()
                if now - self.core.last_hotkey_time.get(name, 0) < 0.45:
                    return
                self.core.last_hotkey_time[name] = now

            if not self.core.closed:
                self.hotkeyRequested.emit(name)

        def on_release(key):
            modifier = modifier_from_pynput_key(key)
            if modifier:
                with self.core.hotkey_lock:
                    self.core.pressed_hotkey_modifiers.discard(modifier)

        try:
            listener = keyboard.Listener(on_press=on_press, on_release=on_release)
            listener.daemon = True
            listener.start()
            self.core.hotkey_listener = listener
            self.log(
                "Глобальные клавиши активны: "
                f"{display_hotkey(self._toggle_hotkey)} / {display_hotkey(self._stop_hotkey)}."
            )
        except Exception as exc:
            self.log(f"Не удалось включить глобальные горячие клавиши: {exc}")

    @Slot(str)
    def _handle_hotkey(self, action: str) -> None:
        if action == "toggle":
            self.toggleRunPause()
        elif action == "stop":
            self.stop()

    @Slot()
    def shutdown(self) -> None:
        if self.core.closed:
            return
        self.core.closed = True
        self.core.stop_event.set()
        self.core.pause_event.clear()
        listener = self.core.hotkey_listener
        if listener is not None:
            try:
                listener.stop()
            except Exception:
                # Listener shutdown is best-effort during application teardown.
                pass
