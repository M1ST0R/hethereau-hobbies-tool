"""GUI-independent automation engine shared by the Qt frontend and tests."""

from __future__ import annotations

import json
import logging
import os
import re
import subprocess
import sys
import shutil
import tempfile
import threading
import time
from typing import Any, cast
from datetime import datetime

import pytesseract
from PIL import Image, ImageOps, ImageGrab, ImageDraw, ImageChops


class _PyAutoGUIUnavailableError(Exception):
    """Fallback FailSafe exception type for headless environments."""


pyautogui = None
PyAutoGUIFailSafeException = _PyAutoGUIUnavailableError

# Optional platform APIs are imported only on their native desktop platforms.
win32gui: Any = None
win32process: Any = None
win32con: Any = None
X: Any = None
xdisplay: Any = None


def _get_pyautogui():
    """Load PyAutoGUI only when real desktop capture or input is requested."""
    global pyautogui, PyAutoGUIFailSafeException
    if pyautogui is None:
        try:
            import pyautogui as pyautogui_module
        except Exception as exc:
            # Keep the original cause on the RuntimeError and record why lazy desktop setup failed.
            logging.getLogger(__name__).debug(
                "PyAutoGUI initialization failed (%s): %s",
                type(exc).__name__, exc, exc_info=True,
            )
            raise RuntimeError(
                "PyAutoGUI could not initialize desktop input/capture. "
                "Check that an interactive desktop session is available."
            ) from exc
        pyautogui = pyautogui_module
        pyautogui.FAILSAFE = True
        pyautogui.PAUSE = 0.015
        PyAutoGUIFailSafeException = pyautogui.FailSafeException
    return pyautogui

from hht_core import APP_TITLE, MAX_LOG_ENTRIES
from hht_hotkeys import build_hotkey, parse_hotkey
from hht_ocr import (
    ASPECT_RATIO_TOLERANCE,
    is_supported_aspect_ratio,
    confirm_income_pair,
    parse_ratio_text,
    select_ratio_candidate,
    should_enter_precision_mode,
    visual_change_ratio,
)

try:
    import psutil
except ImportError:
    psutil = None

if os.name == "nt":
    try:
        import win32gui as _win32gui
        import win32process as _win32process
        import win32con as _win32con

        win32gui, win32process, win32con = _win32gui, _win32process, _win32con
    except ImportError:
        win32gui = win32process = win32con = None
else:
    win32gui = win32process = win32con = None

if sys.platform.startswith("linux"):
    try:
        from Xlib import X as _xlib_X
        from Xlib import display as _xlib_display

        X, xdisplay = _xlib_X, _xlib_display
    except ImportError:
        X = xdisplay = None
else:
    X = xdisplay = None

SUPPORTED_LANGUAGES = {"en": "English", "ru": "Русский"}
TARGET_EXE = "HTGame.exe"
REFERENCE_WIDTH = 1600
REFERENCE_HEIGHT = 900

# Coordinates are relative to the HTGame.exe client area (1600x900 reference).
DEFAULT_POINTS = {
    "Магазин": (1435, 838),
    "Молоток": (65, 383),
    "Получить": (968, 699),
}

# OCR rectangles are relative to the game client area.
INCOME_REGION = (1380, 70, 200, 58)  # Только числовой счётчик, без подписи «Доход»
ENERGY_REGION = (1235, 8, 245, 65)

MIN_INCOME_TARGET = 100  # Reject clearly truncated OCR denominators such as "1" or "90".

MAX_ENERGY_OCR_FAILURES = 8


def has_energy_to_start(energy: int | None) -> bool:
    """Only an empty energy bar prevents starting another event cycle."""
    return energy is not None and energy > 0

CLICK_INTERVAL = 0.12  # Reduce dropped hammer inputs caused by overly rapid mouse clicks
OCR_INTERVAL = 0.55  # One background OCR task at a time.
SHOP_SETTLE_SECONDS = 1.25
ENERGY_RETRY_INTERVAL = 1.5
HOTKEY_DEFAULTS_VERSION = 1
GEOMETRY_CACHE_SECONDS = 0.20
OCR_DEBUG_IMAGE_INTERVAL_SECONDS = 10.0

EN_TRANSLATIONS = {
    APP_TITLE: APP_TITLE,
    "УВЛЕЧЕНИЯ ЭТЕРО": "HETHEREAU HOBBIES TOOL",
    "ПОДБОРКА ВЛАДЕЛЬЦА": "OWNER'S SELECTION MODULE",
    "Автоматизация игрового события": "NTE hobby automation",
    "HETHEREAU HOBBIES TOOL": "HETHEREAU HOBBIES TOOL",
    "Автоматизация игровых хобби NTE": "NTE hobby automation",
    "Текущий модуль: Подборка владельца": "Current module: Owner's Selection",
    "Посмотреть логи": "View logs",
    "О программе": "About",
    "Тёмная тема": "Dark theme",
    "Светлая тема": "Light theme",
    "Логи": "Logs",
    "Копировать": "Copy",
    "Закрыть": "Close",
    "Утилита для автоматизации игровых хобби в Neverness to Everness.": "A desktop toolkit for automating hobbies in Neverness to Everness.",
    "Сейчас доступен модуль «Подборка владельца».": "The Owner's Selection module is currently available.",
    "Новые занятия, включая рыбалку, будут добавляться отдельными модулями.": "New activities, including fishing, will be added as separate modules.",
    "Версия": "Version",
    "Открыть GitHub": "Open GitHub",
    "Владелец": "Owner",
    "РАЗДЕЛЫ": "WORKSPACE",
    "Автоматизация события «Подборка владельца»": "Owner's Selection automation",
    "Журнал событий": "Activity log",
    "История работы и диагностика автоматизации": "Automation history and diagnostics",
    "Копировать выделенное": "Copy selection",
    "Копировать всё": "Copy all",
    "Очистить": "Clear",
    "записей": "entries",
    "Сначала выдели нужную часть журнала мышью.": "Select the log text you want to copy first.",
    "Выделенный фрагмент журнала скопирован.": "Selected log excerpt copied.",
    "Весь журнал скопирован.": "Full log copied.",
    "Development build": "Development build",
    "Release build": "Release build",
    "↻  Обновить окно": "↻  Refresh game window",
    "Обновить окно": "Refresh game window",
    "Запустить / Пауза · F6": "Start / Pause · F6",
    "Стоп · F7": "Stop · F7",
    "ИГРОВОЕ ОКНО": "GAME WINDOW",
    "Поиск HTGame.exe…": "Searching for HTGame.exe…",
    "ТЕКУЩЕЕ СОСТОЯНИЕ": "CURRENT STATUS",
    "ГОТОВ К РАБОТЕ": "READY",
    "Ожидание запуска": "Waiting to start",
    "ЦИКЛЫ": "CYCLES",
    "Завершено": "Completed",
    "ЭНЕРГИЯ": "ENERGY",
    "Текущий запас": "Current amount",
    "ДОХОД": "INCOME",
    "Автоопределение уровня": "Level target detected automatically",
    "▶  Запустить / Пауза  ·  F6": "▶  Start / Pause  ·  F6",
    "■  Стоп  ·  F7": "■  Stop  ·  F7",
    "Проверить распознавание": "Test OCR",
    "Сканировать текущий показатель": "Scan visible counter",
    "Остановить": "Stop",
    "ЖУРНАЛ": "ACTIVITY LOG",
    "Последние действия": "Recent activity",
    "Программа готова. F6 — старт / пауза, F7 — остановка.": "Ready. F6 — start / pause, F7 — stop.",
    "Открой событие «Подборка владельца» перед запуском.": "Open the Hethereau “Owner's Selection” event before starting.",
    "Глобальные хоткеи недоступны. Кнопки GUI остаются доступны.": "Global hotkeys are unavailable. GUI controls are still available.",
    "Глобальные F6 / F7 активны.": "Global F6 / F7 hotkeys are active.",
    "Пауза снята.": "Resumed.",
    "Пауза включена.": "Paused.",
    "Автоматизация запущена.": "Automation started.",
    "Получена команда остановки.": "Stop command received.",
    "Автоматизация остановлена пользователем": "Automation stopped by user",
    "Автоматизация не запущена": "Automation is not running",
    "Завершаю текущую операцию": "Finishing the current operation",
    "Подготовка первого цикла": "Preparing the first cycle",
    "Продолжаю текущий цикл": "Resuming the current cycle",
    "Автоматизация приостановлена. Используй выбранную клавишу запуска для продолжения.": "Automation paused. Use the configured start key to resume.",
    "Ожидаю продолжения автоматизации": "Waiting for automation to resume",
    "Проверяю, хватит ли энергии на следующий полный цикл": "Checking whether enough energy remains for another full cycle",
    "Открываю магазин события": "Opening the event shop",
    "Открываю магазин": "Opening shop",
    "Накопление целевого дохода": "Building the target income",
    "Нажимаю Esc и ожидаю экран награды": "Pressing Esc and waiting for the reward screen",
    "Забираю награду за испытание": "Claiming the challenge reward",
    "Работа завершена": "Finished",
    "Язык интерфейса изменён.": "Interface language changed.",
    "Светлая тема включена.": "Light theme enabled.",
    "Тёмная тема включена.": "Dark theme enabled.",
    "Определяю целевой доход по уровню": "Detecting this level's target income",
    "Не удалось включить глобальные хоткеи: ": "Could not enable global hotkeys: ",
    "Остановка завершена": "Stopped",
    "Снимок области OCR: ": "OCR capture: ",
    "Область дохода: ": "Income OCR area: ",
    "Область энергии: ": "Energy OCR area: ",
    "Магазин открыт. Начинаю нажимать молоток.": "Shop opened. Starting hammer clicks.",
    "Запуск / пауза": "Start / pause",
    "Остановлено": "STOPPED",
    "ОСТАНОВЛЕНО": "STOPPED",
    "ОСТАНОВКА": "STOPPING",
    "РАБОТАЕТ": "RUNNING",
    "ПАУЗА": "PAUSED",
    "ЗАПУСК": "STARTING",
    "ПРОВЕРКА ЭНЕРГИИ": "CHECKING ENERGY",
    "ЭНЕРГИЯ ЗАКОНЧИЛАСЬ": "OUT OF ENERGY",
    "ОТКРЫВАЮ МАГАЗИН": "OPENING SHOP",
    "ФАРМ ДОХОДА": "FARMING INCOME",
    "ЗАВЕРШАЮ ИСПЫТАНИЕ": "COMPLETING CHALLENGE",
    "ПОЛУЧАЮ НАГРАДУ": "CLAIMING REWARD",
    "ОШИБКА OCR ЭНЕРГИИ": "ENERGY OCR ERROR",
    "ОШИБКА РАСПОЗНАВАНИЯ": "INCOME OCR ERROR",
    "АВАРИЙНАЯ ОСТАНОВКА": "EMERGENCY STOP",
    "ЗАВЕРШЕНО": "COMPLETED",
    "ОШИБКА": "ERROR",
    "Не установлены pywin32 / psutil": "pywin32 / psutil are not installed",
    "Ошибка поиска окна": "Window search error",
    "Не удалось активировать HTGame.exe. Переключись в окно игры и повтори.": "Could not activate HTGame.exe. Focus the game window and try again.",
    "У HTGame.exe нет доступной клиентской области. Возможно, окно свёрнуто.": "HTGame.exe has no available client area. The window may be minimized.",
    "Не удалось определить запас энергии. Проверь debug_energy_capture.png.": "Could not read the energy value. Check debug_energy_capture.png.",
    "Значение дохода не читается. Проверь debug_income_capture.png.": "The income value cannot be read. Check debug_income_capture.png.",
    "Привязано окно ": "Attached to window ",
    "Окно ": "Window ",
    " не найдено": " not found",
    "Открой игру и нажми «Обновить окно».": "Open the game and click Refresh game window.",
    "). Попытка ": "). Attempt ",
    "Сработал аварийный механизм PyAutoGUI": "PyAutoGUI failsafe was triggered",
    "Автоматизация остановлена без кликов: значение энергии не подтверждено.": "Automation stopped without clicking: the energy value was not confirmed.",
    "Энергия закончилась (0). Следующий цикл не запускаю.": "Energy is depleted (0). The next cycle will not start.",
    "Для следующего цикла нужно не менее ": "At least ",
    " энергии.": " energy is required for the next cycle.",
    "Запас энергии перед циклом: ": "Energy before cycle: ",
    "Определён целевой доход текущего уровня: ": "Detected target income for this level: ",
    "Тест энергии: ": "Energy test: ",
    "Тест дохода: ": "Income test: ",
    "Ошибка проверки OCR: ": "OCR test error: ",
    "Ошибка: ": "Error: ",
    "Не удалось сохранить язык интерфейса: ": "Could not save interface language: ",
    "Сканирование после остановки завершилось ошибкой: ": "Post-stop scan failed: ",
    "Сначала проверю энергию в меню события.": "Checking event-menu energy first.",
    "Сначала заново проверю доход на экране испытания.": "Rechecking income on the challenge screen first.",
    "На переходном экране OCR не запускаю; продолжу после смены экрана.": "OCR is skipped on transition screens; it resumes after the screen changes.",
    "ПРОВЕРКА ПОСЛЕ ПАУЗЫ": "POST-PAUSE CHECK",
    "Пауза снята. Запрошена проверка счётчика, соответствующего текущему экрану.": "Pause ended. A screen-appropriate counter check was requested.",
    "Ввод остановлен. Проверю энергию в меню события.": "Input stopped. Checking event-menu energy.",
    "Ввод остановлен. Проверю доход на экране испытания.": "Input stopped. Checking challenge income.",
    "Ввод остановлен. На переходном экране OCR пропускается.": "Input stopped. OCR is skipped on transition screens.",
    "Пауза включена. Запрошен скан подходящего для текущего экрана счётчика.": "Paused. Requested a scan of the counter visible on this screen.",
    "Сначала проверю энергию в меню события, затем — доход после нажатия «Начать».": "Energy will be checked in the event menu, then income after pressing Start.",
    "Автоматизация запущена. Перед первым действием будет проверена энергия.": "Automation started. Energy will be checked before the first action.",
    "Получена команда остановки: активных действий не было.": "Stop command received; no active actions were running.",
    "Прекращаю ввод и после этого сверю счётчики.": "Stopping input, then verifying counters.",
    "Получена команда остановки. Новые клики запрещены.": "Stop command received. No further clicks will be sent.",
    "Ввод остановлен на переходном экране; неподходящие счётчики не сканировались.": "Input stopped on a transition screen; irrelevant counters were not scanned.",
    "Скан при паузе пропущен ({reason}): на этом экране нужные счётчики не отображаются.": "Pause scan skipped ({reason}): required counters are not visible on this screen.",
    "Проверяю показатели на текущем экране. Автоматизация остаётся на паузе.": "Checking visible counters. Automation remains paused.",
    "Скан при паузе не подтверждён ({reason}): ": "Pause scan not confirmed ({reason}): ",
    "При возобновлении будет проверен нужный для текущего экрана счётчик.": "The screen-appropriate counter will be checked again when resuming.",
    "При паузе подтверждены ": "Verified during pause: ",
    "Скан энергии пропущен: контекст экрана {self.game_screen_context!r}; ": "Energy scan skipped: screen context is {self.game_screen_context!r}; ",
    "энергия читается только в меню события с кнопкой «Начать».": "energy is read only in the event menu with the Start button.",
    "Скан подтверждён ({reason}) за ": "Scan confirmed ({reason}) in ",
    "{(time.perf_counter() - scan_started) * 1000:.0f} мс: ": "{(time.perf_counter() - scan_started) * 1000:.0f} ms: ",
    "счётчики не подтверждены": "counters not confirmed",
    "Повторный скан ({attempt}/{attempts}, {reason}): ": "Rescan ({attempt}/{attempts}, {reason}): ",
    "Ручной скан пропущен: автоматизация сама проверяет счётчики при старте, паузе и смене цикла.": "Manual scan skipped: automation checks counters on start, pause and cycle transitions.",
    "СКАНИРОВАНИЕ НЕДОСТУПНО": "SCANNING UNAVAILABLE",
    "Открой меню события с кнопкой «Начать» или экран дохода.": "Open the event menu with the Start button or the income screen.",
    "Ручной OCR пропущен: на текущем переходном экране нет нужных счётчиков.": "Manual OCR skipped: required counters are not visible on this transition screen.",
    "Проверяю {counter_name} по двум независимым снимкам": "Checking {counter_name} using two independent screenshots",
    "ОШИБКА СИНХРОНИЗАЦИИ": "SYNC ERROR",
    "НЕПОДДЕРЖИВАЕМАЯ ГЕОМЕТРИЯ": "UNSUPPORTED GAME WINDOW GEOMETRY",
    "Счётчики не удалось подтвердить": "Counters could not be confirmed",
    "СКАНИРОВАНИЕ ЗАВЕРШЕНО": "SCAN COMPLETE",
    "Ошибка сканирования состояния: {type(exc).__name__}: {exc}": "State scan error: {type(exc).__name__}: {exc}",
    "ОШИБКА СКАНИРОВАНИЯ": "SCAN ERROR",
    "Неизвестная точка клика: {name}": "Unknown click target: {name}",
    "ПОВТОРНЫЙ СКАН ДОХОДА": "INCOME RESCAN",
    "После паузы подтверждаю доход. Энергию на игровом экране не читаю.": "Confirming income after pause. Energy is not read during gameplay.",
    "Не удалось повторно прочитать доход": "Could not reread income",
    "После паузы подтверждена цель: ": "Target confirmed after pause: ",
    "Порог распознан: {current}/{active_income_target}. ": "Threshold detected: {current}/{active_income_target}. ",
    "Молоток остановлен; подтверждаю цель двумя свежими кадрами.": "Hammer stopped; confirming the target with two fresh frames.",
    "ПОДТВЕРЖДЕНИЕ ЦЕЛИ": "TARGET CONFIRMATION",
    "Проверяю {current}/{active_income_target} без дополнительных ударов": "Checking {current}/{active_income_target} without additional hits",
    "ОШИБКА ПОДТВЕРЖДЕНИЯ ДОХОДА": "INCOME CONFIRMATION ERROR",
    "Не удалось подтвердить достижение цели": "Could not confirm target was reached",
    "Целевой доход подтверждён без дополнительных ударов: ": "Target income confirmed without extra hits: ",
    "Распознавание дохода не работает более 15 секунд. ": "Income OCR has been unavailable for over 15 seconds. ",
    "Последний результат: {raw!r}.": "Last result: {raw!r}.",
}


# Add another language to SUPPORTED_LANGUAGES and provide its dictionary here.
# Any missing phrases fall back to English.
LANGUAGE_TRANSLATIONS = {
    "en": EN_TRANSLATIONS,
    "ru": {},
}


class AutomationEngine:
    """Owns preferences, game capture/OCR, input and the automation worker.

    The frontend is deliberately limited to four callbacks: log, status,
    metrics and game-window status. No Qt or Tk object is created here.
    """

    def __init__(
        self,
        *,
        on_log=None,
        on_status=None,
        on_metric=None,
        on_window_status=None,
        on_worker_started=None,
        on_worker_finished=None,
        capture_fn=None,
        input_fn=None,
        clock=None,
        sleep=None,
    ) -> None:
        self._on_log = on_log or (lambda stamp, message: None)
        self._on_status = on_status or (lambda status, stage: None)
        self._on_metric = on_metric or (lambda name, value: None)
        self._on_window_status = on_window_status or (lambda text, found: None)
        self._on_worker_started = on_worker_started or (lambda: None)
        self._on_worker_finished = on_worker_finished or (lambda: None)
        self.capture_fn = capture_fn
        self.input_fn = input_fn
        self._clock = clock or time.monotonic
        self._perf_counter = clock or time.perf_counter
        self._sleep = sleep or time.sleep

        # Logging state must exist before preferences migration can emit a warning.
        self.ui_metrics = {"cycles": "0", "energy": "—", "income": "—"}
        self.current_status = "ГОТОВ К РАБОТЕ"
        self.current_stage = "Ожидание запуска"
        self.log_history: list[tuple[str, str]] = []
        self.closed = False
        self._preferences_lock = threading.RLock()
        self._log_lock = threading.RLock()
        self._worker_lock = threading.RLock()

        self.language = self._load_language()
        self.theme_mode = self._load_theme()
        preferences = self._read_preferences()
        try:
            stored_hotkey_version = int(preferences.get("hotkey_defaults_version", 0))
        except (TypeError, ValueError):
            stored_hotkey_version = 0

        raw_toggle = str(preferences.get("toggle_hotkey", "INSERT")).upper()
        raw_stop = str(preferences.get("stop_hotkey", "DELETE")).upper()
        migrate_defaults = (
            stored_hotkey_version < HOTKEY_DEFAULTS_VERSION
            and raw_toggle == "F6"
            and raw_stop == "F7"
        )
        self.toggle_hotkey = raw_toggle
        self.stop_hotkey = raw_stop
        if migrate_defaults:
            self.toggle_hotkey, self.stop_hotkey = "INSERT", "DELETE"

        for attribute, fallback in (("toggle_hotkey", "INSERT"), ("stop_hotkey", "DELETE")):
            value = getattr(self, attribute)
            parsed = parse_hotkey(value)
            if parsed is None:
                setattr(self, attribute, fallback)
                migrate_defaults = True
            else:
                canonical = build_hotkey(parsed[1], parsed[0])
                if canonical != value:
                    setattr(self, attribute, canonical or fallback)
                    migrate_defaults = True

        if self.toggle_hotkey == self.stop_hotkey:
            self.stop_hotkey = "DELETE" if self.toggle_hotkey != "DELETE" else "INSERT"
            migrate_defaults = True

        self.hotkey_defaults_version = HOTKEY_DEFAULTS_VERSION
        if stored_hotkey_version < HOTKEY_DEFAULTS_VERSION or migrate_defaults:
            self._save_preferences()
        self.game_hwnd = None
        self.game_pid = None
        self.cycle_count = 0
        self.last_ocr_meta = ""
        self.last_ocr_debug_path = ""
        self.last_ocr_debug_paths: dict[str, str] = {}
        self.game_screen_context = "outside_event"
        self.stop_event = threading.Event()
        self.pause_event = threading.Event()
        self._state_scan_lock = threading.RLock()
        self._geometry_cache_lock = threading.Lock()
        self._geometry_cache: tuple[int, float, tuple[int, int, int, int, int]] | None = None
        self._debug_image_lock = threading.Lock()
        self._last_debug_image_save = 0.0
        self._known_energy_max = None
        self.worker_thread: threading.Thread | None = None
        self.active_income_ocr_thread: threading.Thread | None = None
        self.hotkey_listener = None
        self.hotkey_lock = threading.Lock()
        self.last_hotkey_time: dict[str, float] = {}
        self.pressed_hotkey_modifiers: set[str] = set()
        self.ignore_hotkey_until = 0.0
        self.rescan_requested = threading.Event()
        self.pause_scan_requested = threading.Event()
        self.last_pause_scan: dict[str, Any] | None = None
        self.last_resume_scan: dict[str, Any] | None = None
        self._stop_scan_lock = threading.Lock()
        self._stop_scan_pending = False
        self.worker_error: tuple[str, str] | None = None
        self.last_scan_error = ""
        self._hammer_debug_saved = False

    def log(self, message: str) -> None:
        stamp = datetime.now().strftime("%H:%M:%S")
        with self._log_lock:
            self.log_history.append((stamp, message))
            overflow = len(self.log_history) - MAX_LOG_ENTRIES
            if overflow > 0:
                del self.log_history[:overflow]
        self._on_log(stamp, message)

    def clear_log_history(self) -> None:
        """Clear the engine-owned history without racing concurrent log writers."""
        with self._log_lock:
            self.log_history.clear()

    def log_history_snapshot(self) -> list[tuple[str, str]]:
        with self._log_lock:
            return list(self.log_history)

    def set_status(self, status: str, stage: str | None = None) -> None:
        self.current_status = status
        if stage is not None:
            self.current_stage = stage
        self._on_status(status, stage)

    def set_stage(self, stage: str) -> None:
        self.current_stage = stage
        self._on_status(self.current_status, stage)

    def set_metric(self, name: str, value: str) -> None:
        self.ui_metrics[name] = value
        self._on_metric(name, value)

    def set_window_status(self, text: str, found: bool) -> None:
        self._on_window_status(text, bool(found))

    def _send_input(self, action: str, x=None, y=None, hold_seconds: float = 0.0):
        """Route input through an injected test adapter or the real PyAutoGUI backend."""
        if self.input_fn is not None:
            return self.input_fn(action, x, y, hold_seconds)
        desktop = _get_pyautogui()
        if action == "click":
            return desktop.click(x, y)
        if action == "hold":
            desktop.moveTo(x, y, duration=0.08)
            self._sleep(0.08)
            desktop.mouseDown(x=x, y=y, button="left")
            try:
                self._sleep(hold_seconds)
            finally:
                desktop.mouseUp(x=x, y=y, button="left")
            return None
        if action == "move":
            return desktop.moveTo(x, y, duration=0.05)
        if action == "press":
            return desktop.press(x)
        raise ValueError(f"Unknown input action: {action}")

    def _config_path(self) -> str:
        """Use a persistent per-user configuration folder, not PyInstaller's temp bundle."""
        if os.name == "nt":
            base = os.environ.get("APPDATA") or os.path.expanduser("~")
            app_dir = os.path.join(base, "Hethereau Hobbies Tool")
        elif sys.platform.startswith("linux"):
            base = os.environ.get("XDG_CONFIG_HOME") or os.path.join(os.path.expanduser("~"), ".config")
            app_dir = os.path.join(base, "hethereau-hobbies-tool")
        else:
            app_dir = os.path.join(os.path.expanduser("~"), ".hethereau-hobbies-tool")

        os.makedirs(app_dir, exist_ok=True)
        return os.path.join(app_dir, "app_config.json")

    def _read_preferences(self) -> dict:
        config_path = self._config_path()
        try:
            with self._preferences_lock:
                with open(config_path, "r", encoding="utf-8") as config_file:
                    value = json.load(config_file)
                    return value if isinstance(value, dict) else {}
        except FileNotFoundError:
            return {}
        except json.JSONDecodeError as exc:
            corrupt_path = config_path + ".corrupt"
            try:
                if os.path.exists(corrupt_path):
                    suffix = datetime.now().strftime("%Y%m%d-%H%M%S-%f")
                    corrupt_path = f"{corrupt_path}.{suffix}"
                shutil.copy2(config_path, corrupt_path)
                logging.getLogger(__name__).warning(
                    "Corrupt app preferences were preserved at %s (%s: %s)",
                    corrupt_path, type(exc).__name__, exc,
                )
            except OSError as backup_exc:
                logging.getLogger(__name__).exception(
                    "Could not preserve corrupt app preferences (%s): %s",
                    type(backup_exc).__name__, backup_exc,
                )
            return {}
        except OSError as exc:
            logging.getLogger(__name__).debug(
                "Could not read app preferences (%s): %s",
                type(exc).__name__, exc, exc_info=True,
            )
            return {}

    def _load_language(self) -> str:
        value = self._read_preferences().get("language", "en")
        return value if value in SUPPORTED_LANGUAGES else "en"

    def _load_theme(self) -> str:
        value = self._read_preferences().get("theme", "dark")
        return value if value in ("light", "dark") else "dark"

    def _save_preferences(self):
        config_path = self._config_path()
        temporary_path = None
        try:
            with self._preferences_lock:
                preferences = self._read_preferences()
                preferences.update({"language": self.language, "theme": self.theme_mode})
                if hasattr(self, "toggle_hotkey"):
                    preferences["toggle_hotkey"] = self.toggle_hotkey
                if hasattr(self, "stop_hotkey"):
                    preferences["stop_hotkey"] = self.stop_hotkey
                if hasattr(self, "hotkey_defaults_version"):
                    preferences["hotkey_defaults_version"] = self.hotkey_defaults_version

                directory = os.path.dirname(config_path)
                descriptor, temporary_path = tempfile.mkstemp(
                    prefix=".app_config.", suffix=".tmp", dir=directory
                )
                with os.fdopen(descriptor, "w", encoding="utf-8") as config_file:
                    json.dump(preferences, config_file, ensure_ascii=False, indent=2)
                    config_file.flush()
                    os.fsync(config_file.fileno())
                os.replace(temporary_path, config_path)
                temporary_path = None
        except Exception as exc:
            self.log(
                f"Не удалось атомарно сохранить настройки интерфейса: "
                f"{type(exc).__name__}: {exc}"
            )
        finally:
            if temporary_path is not None:
                try:
                    os.unlink(temporary_path)
                except FileNotFoundError:
                    pass
                except OSError as exc:
                    logging.getLogger(__name__).debug(
                        "Could not remove temporary preferences file (%s): %s",
                        type(exc).__name__, exc, exc_info=True,
                    )

    def tr(self, text: str) -> str:
        """Translate UI text to the selected language."""
        if self.language == "ru":
            return text
        catalog = LANGUAGE_TRANSLATIONS.get(self.language, {})
        translated = catalog.get(text, EN_TRANSLATIONS.get(text, text))
        # Translate common dynamic status/log fragments while keeping values intact.
        patterns = (
            (r"Накопление целевого дохода: (\d+)", r"Building target income: \1"),
            (r"Определён целевой доход текущего уровня: (\d+)\.", r"Detected target for this level: \1."),
            (r"Осталось (\d+)\. Новые циклы остановлены\.", r"Remaining energy: \1. No more cycles will start."),
            (r"Цикл №(\d+) завершён\.", r"Cycle #\1 completed."),
            (r"Запас энергии перед циклом: (\d+)/(\d+)\.", r"Energy before cycle: \1/\2."),
            (r"Целевой показатель подтверждён повторно: (\d+)/(\d+)\.", r"Target confirmed again: \1/\2."),
            (r"Порог (\d+)/(\d+) распознан\. Проверяю повторно, чтобы исключить кадр анимации\.", r"Threshold \1/\2 detected. Confirming again to avoid an animation frame."),
            (r"Распознавание дохода не работает более (\d+) секунд\. Последний результат: (.*)\.", r"Income OCR has failed for more than \1 seconds. Last result: \2."),
            (r"Окно подключено: HWND=(\d+), область (\d+)×(\d+)\.", r"Game window attached: HWND=\1, client area \2×\3."),
            (r"Для следующего цикла нужно не менее (\d+) энергии\.", r"At least \1 energy is required for the next cycle."),
            (r"Привязано окно HTGame\.exe, PID (\d+), область (\d+)×(\d+)\.", r"Attached to HTGame.exe, PID \1, client area \2×\3."),
            (r"HTGame\.exe не найден", r"HTGame.exe not found"),
            (r"Требуется клиентская область 16:9 \(допуск ±(\d+(?:\.\d+)?)%\)\. Фактический размер: (\d+)×(\d+)\.", r"Requires a 16:9 game client area (±\1% tolerance). Actual size: \2×\3."),
            (r"Клиентская область (\d+)×(\d+) не соответствует 16:9 ±(\d+(?:\.\d+)?)%\.", r"Game client area \1×\2 does not match 16:9 ±\3%."),
            (r"^Дождись завершения контрольного сканирования после остановки\.$", r"Wait for the post-stop verification scan to finish."),
            (r"^Скан при паузе пропущен \((.*)\): на этом экране нужные счётчики не отображаются\.$", r"Pause scan skipped (\1): required counters are not visible on this screen."),
            (r"^Скан при паузе не подтверждён \((.*)\): (.*)\. При возобновлении будет проверен нужный для текущего экрана счётчик\.$", r"Pause scan not confirmed (\1): \2. The screen-appropriate counter will be checked again when resuming."),
            (r"^Привязано окно (.*), PID (\d+), область (\d+)×(\d+)\.$", r"Attached window \1, PID \2, client area \3×\4."),
            (r"^Скан энергии пропущен: контекст экрана (.*); энергия читается только в меню события с кнопкой «Начать»\.$", r"Energy scan skipped: screen context is \1; energy is only read in the event menu with the Start button."),
            (r"^Повторный скан \((\d+)/(\d+), (.*)\): (.*)$", r"Rescan (\1/\2, \3): \4"),
            (r"^Широкий контекст области дохода: (.*)$", r"Wide income-area context: \1"),
            (r"^Контроль точки молотка: клиент (\d+)×(\d+), относительные координаты \((\d+), (\d+)\); снимок: (.*)\.$", r"Hammer-point check: client area \1×\2, relative coordinates (\3, \4); capture: \5."),
            (r"^Клик «(.*)» отменён: получена команда остановки\.$", r"Click on “\1” cancelled: stop command received."),
            (r"^Клик «(.*)» выполнен с удержанием (.*) с\.$", r"Click on “\1” completed with a hold of \2 s."),
            (r"^Команда клика «(.*)» отправлена\.$", r"Click command for “\1” sent."),
            (r"^Проверка кнопки «Получить»: клиент (\d+)×(\d+), точка внутри окна \((\d+), (\d+)\), экранная точка \((\d+), (\d+)\)\.$", r"“Claim” button check: client area \1×\2, in-window point (\3, \4), screen point (\5, \6)."),
            (r"^Забираю награду: попытка (\d+)/(\d+), удержание кнопки (.*) с\.$", r"Claiming reward: attempt \1/\2, button hold \3 s."),
            (r"^После попытки (\d+) кнопка «Получить» визуально не изменилась \((.*)\); проверю повторное нажатие\.$", r"After attempt \1, the “Claim” button did not visibly change (\2); checking another press."),
            (r"^Не удалось атомарно сохранить настройки интерфейса: (.*): (.*)$", r"Could not atomically save interface preferences: \1: \2"),
            (r"^Не удалось запустить поток автоматизации: (.*): (.*)$", r"Could not start automation worker thread: \1: \2"),
            (r"^Скан не подтверждён\. Возобновление потребует повторной проверки\.$", r"Scan not confirmed. Resuming will require another check."),
            (r"^Показатели сверены\. Используй выбранную клавишу запуска для продолжения\.$", r"Counters verified. Use the configured start key to continue."),
            (r"^Не найден psutil\. Проверь requirements\.txt\.$", r"psutil is not installed. Check requirements.txt."),
            (r"^Окно (.*) не найдено\. Запусти игру и обнови окно\.$", r"Window \1 was not found. Open the game and refresh the window."),
            (r"^Контрольный скан пропущен: игровое окно не на переднем плане или перекрыто\. Фокус не меняю\.$", r"Verification scan skipped: the game window is not in the foreground or is occluded. Focus is unchanged."),
            (r"^Снимок области (.*): (.*)$", r"\1 capture: \2"),
            (r"^СКАНИРОВАНИЕ$", r"SCANNING"),
            (r"^Проверяю (.*) по двум независимым снимкам$", r"Checking \1 using two independent screenshots"),
            (r"^(.+) подтверждена$", r"\1 confirmed"),
            (r"^Не удалось сохранить контрольную точку молотка: (.*)$", r"Could not save the hammer reference point: \1"),
            (r"^Время проверки награды истекло до следующей попытки\.$", r"Reward verification time expired before the next attempt."),
            (r"^Получение награды подтверждено: контрольная область изменилась на (.*) после попытки (\d+)\.$", r"Reward claim confirmed: the reference area changed by \1 after attempt \2."),
            (r"^Время проверки награды истекло\.$", r"Reward verification timed out."),
            (r"^Автоматизация не запущена: (.*)$", r"Automation is not running: \1"),
            (r"^Считываю энергию дважды перед началом нового цикла$", r"Reading energy twice before starting a new cycle."),
            (r"^СИНХРОНИЗАЦИЯ ДОХОДА$", r"INCOME SYNCHRONIZATION"),
            (r"^Перед молотком подтверждаю целевой доход двумя снимками$", r"Confirming target income with two captures before using the hammer."),
            (r"^Начальный доход подтверждён: (\d+)/(\d+)\. Энергия уже проверена в меню события\.$", r"Initial income confirmed: \1/\2. Energy was already checked in the event menu."),
            (r"^Набираю доход до (\d+)$", r"Building income to \1"),
            (r"^Аварийная остановка: курсор перемещён в левый верхний угол\.$", r"Emergency stop: the cursor was moved to the top-left corner."),
            (r"^Контрольный скан после остановки пропущен, чтобы не перезаписать диагностические кадры последней неудачной проверки\.$", r"Post-stop verification scan skipped to preserve diagnostic captures from the last failed check."),
            (r"^После остановки контрольный скан не подтверждён: (.*)\. Игровые действия не выполнялись\.$", r"Post-stop verification scan was not confirmed: \1. No game actions were performed."),
            (r"^Ввод остановлен\. Последние доступные показатели обновлены\.$", r"Input stopped. The latest available counters have been updated."),
            (r"^Не найдены pywin32-компоненты\. Проверь requirements\.txt\.$", r"pywin32 components are not installed. Check requirements.txt."),
            (r"^Поддерживаются Windows и Linux с X11\. Wayland-only не поддерживается\.$", r"Windows and Linux with X11 are supported. Wayland-only sessions are not supported."),
            (r"^Ошибка сканирования состояния: (.*): (.*)$", r"State scan error: \1: \2"),
            (r"^Не удалось проверить нажатие «Получить»: (.*)$", r"Could not verify the “Claim” button press: \1"),
            (r"^Не удалось подготовить снимок кнопки: (.*)$", r"Could not prepare the reward-button capture: \1"),
            (r"^Не удалось подтвердить энергию: (.*)\. Попытка (\d+)/(\d+)\.$", r"Could not confirm energy: \1. Attempt \2/\3."),
            (r"^Молоток не нажимаю: начальные значения не подтверждены\.$", r"Hammer will not be used: initial values were not confirmed."),
            (r"^Целевой доход уже достигнут\. Дополнительные клики не нужны\.$", r"Target income has already been reached. No additional clicks are needed."),
            (r"^Сканирование после остановки завершилось ошибкой: (.*): (.*)$", r"Post-stop scan failed: \1: \2"),
            (r"^Для Linux требуется python-xlib и графическая сессия X11\.$", r"Linux requires python-xlib and an X11 desktop session."),
            (r"^Доход подтверждён с учётом пассивного прироста: (.*)$", r"Income confirmed, including passive gains: \1"),
            (r"^ПОВТОРНЫЙ СКАН$", r"RESCAN"),
            (r"^После паузы проверяю энергию в меню события$", r"Checking energy in the event menu after pause."),
            (r"^Энергия не подтверждена двумя снимками\. Новых кликов не будет\.$", r"Energy was not confirmed by two captures. No further clicks will be made."),
            (r"^Автоматизация остановлена без кликов: энергия не подтверждена\.$", r"Automation stopped without clicking: energy was not confirmed."),
            (r"^Фарм приостановлен\. Сверяю только доход\.$", r"Farming paused. Verifying income only."),
            (r"^Не удалось найти окно (.*) через X11: (.*)$", r"Could not find window \1 through X11: \2"),
            (r"^После паузы подтверждена цель: (\d+)/(\d+)\.$", r"Target confirmed after pause: \1/\2."),
            (r"^Распознавание дохода заняло (\d+) мс\.$", r"Income recognition took \1 ms."),
            (r"^Порог распознан: (\d+)/(\d+)\. Молоток остановлен; подтверждаю цель двумя свежими кадрами\.$", r"Threshold detected: \1/\2. Hammer stopped; confirming the target with two fresh captures."),
            (r"^Проверяю (\d+)/(\d+) без дополнительных ударов$", r"Checking \1/\2 without additional hits"),
            (r"^Финальная проверка показала (\d+)/(\d+); продолжаю по одному удару с OCR после каждого\.$", r"Final verification showed \1/\2; continuing with one hit at a time and OCR after each hit."),
            (r"^Целевой доход подтверждён без дополнительных ударов: (\d+)/(\d+)\.$", r"Target income confirmed without additional hits: \1/\2."),
            (r"^Отправляю клик «(.*)»: HWND=(\d+), экранные координаты \((\d+), (\d+)\)\.$", r"Sending click on “\1”: HWND=\2, screen coordinates (\3, \4)."),
            (r"^Переход после награды не подтверждён после (\d+) нажатий: изменение контрольной области (.*)\. Новый магазин не открываю\.$", r"Transition after reward was not confirmed after \1 presses: reference-area change \2. The next shop will not be opened."),
            (r"^Диагностика кнопки: (.*)$", r"Button diagnostics: \1"),
            (r"^Привязано окно (.*), область (\d+)×(\d+)\.$", r"Attached window \1, client area \2×\3."),
            (r"^Не удалось сохранить язык интерфейса: (.*)$", r"Could not save interface language: \1"),
            (r"^Сначала проверю энергию в меню события\.$", r"Checking energy in the event menu first."),
            (r"^Сначала заново проверю доход на экране испытания\.$", r"Rechecking income on the challenge screen first."),
            (r"^На переходном экране OCR не запускаю; продолжу после смены экрана\.$", r"Skipping OCR on the transition screen; continuing after the screen changes."),
            (r"^Пауза включена\. Запрошен скан подходящего для текущего экрана счётчика\.$", r"Paused. Requested a scan of the counter appropriate to the current screen."),
            (r"^Автоматизация запущена\.$", r"Automation started."),
            (r"^Получена команда остановки\. Новые клики запрещены\.$", r"Stop command received. No further clicks will be sent."),
            (r"^Остановка завершена$", r"Stop completed"),
            (r"^Не удалось получить энергию (.*)$", r"Could not read energy \1"),
            (r"^ОШИБКА OCR ЭНЕРГИИ$", r"ENERGY OCR ERROR"),
            (r"^СКАНИРОВАНИЕ ЗАВЕРШЕНО$", r"SCAN COMPLETE"),
            (r"^Целевой доход подтверждён: (\d+)/(\d+)\.$", r"Target income confirmed: \1/\2."),
            (r"^Запас энергии перед циклом: (\d+)/(\d+)\.$", r"Energy before cycle: \1/\2."),
            (r"^Для следующего цикла нужно не менее (\d+) энергии\.$", r"At least \1 energy is required for the next cycle."),
            (r"^Требуется клиентская область 16:9.*$", r"A 16:9 game client area is required."),
            (r"^Клиентская область (\d+)×(\d+) не соответствует.*$", r"Game client area \1×\2 does not match the required aspect ratio."),
            (r"^Не удалось проверить .*: (.*)$", r"Could not verify: \1"),
            (r"^Ошибка: (.*)$", r"Error: \1"),
        )
        for pattern, replacement in patterns:
            if re.search(pattern, text):
                return re.sub(pattern, replacement, text)
        prefixes = (
            ("Тест энергии: ", "Energy test: "),
            ("Тест дохода: ", "Income test: "),
            ("Ошибка проверки OCR: ", "OCR test error: "),
            ("Ошибка: ", "Error: "),
            ("Снимок области OCR: ", "OCR capture: "),
            ("Область энергии: ", "Energy OCR area: "),
            ("Область дохода: ", "Income OCR area: "),
            ("Определён целевой доход текущего уровня: ", "Detected target income for this level: "),
            ("Запас энергии перед циклом: ", "Energy before cycle: "),
            ("Окно подключено: ", "Game window attached: "),
            ("Привязано окно ", "Attached window "),
            ("Ошибка поиска окна ", "Window search failed for "),
            ("Не удалось включить глобальные хоткеи: ", "Could not enable global hotkeys: "),
        )
        for source, target in prefixes:
            if text.startswith(source):
                return target + text[len(source):]
        if re.search(r'[\u0400-\u04FF]', translated):
            return text
        return translated

    def toggle_run_pause(self) -> None:
        # Serialize UI and global-hotkey calls so two nearly simultaneous starts
        # cannot both observe an empty worker slot and create separate workers.
        with self._worker_lock:
            self._toggle_run_pause_locked()

    def _toggle_run_pause_locked(self) -> None:
        if self._stop_scan_pending:
            self.log("Дождись завершения контрольного сканирования после остановки.")
            return

        if self.worker_thread and self.worker_thread.is_alive():
            if self.pause_event.is_set():
                # Resume is never allowed to continue from stale pre-pause values.
                self.pause_scan_requested.clear()
                self.rescan_requested.set()
                self.last_pause_scan = None
                self.last_resume_scan = None
                self.pause_event.clear()
                resume_hint = (
                    "Сначала проверю энергию в меню события."
                    if self.game_screen_context == "outside_event"
                    else "Сначала заново проверю доход на экране испытания."
                    if self.game_screen_context == "owner_selection"
                    else "На переходном экране OCR не запускаю; продолжу после смены экрана."
                )
                self.set_status("ПРОВЕРКА ПОСЛЕ ПАУЗЫ", resume_hint)
                self.log("Пауза снята. Запрошена проверка счётчика, соответствующего текущему экрану.")
            else:
                self.pause_event.set()
                self.pause_scan_requested.set()
                pause_hint = (
                    "Ввод остановлен. Проверю энергию в меню события."
                    if self.game_screen_context == "outside_event"
                    else "Ввод остановлен. Проверю доход на экране испытания."
                    if self.game_screen_context == "owner_selection"
                    else "Ввод остановлен. На переходном экране OCR пропускается."
                )
                self.set_status("ПАУЗА", pause_hint)
                self.log("Пауза включена. Запрошен скан подходящего для текущего экрана счётчика.")
            return

        self.stop_event.clear()
        self.pause_event.clear()
        self.active_income_ocr_thread = None
        self.rescan_requested.clear()
        self.pause_scan_requested.clear()
        self.last_pause_scan = None
        self.last_resume_scan = None
        self.worker_error = None
        self.cycle_count = 0
        self._known_energy_max = None
        self.set_metric("cycles", "0")
        self.set_status(
            "ЗАПУСК",
            "Сначала проверю энергию в меню события, затем — доход после нажатия «Начать».",
        )
        self.log("Автоматизация запущена. Перед первым действием будет проверена энергия.")
        self._on_worker_started()
        self.worker_thread = threading.Thread(target=self._worker_entry, daemon=True)
        try:
            self.worker_thread.start()
        except Exception as exc:
            self.log(
                f"Не удалось запустить поток автоматизации: "
                f"{type(exc).__name__}: {exc}"
            )
            self._on_worker_finished()
            raise

    def stop(self):
        worker = self.worker_thread
        was_running = worker is not None and worker.is_alive()
        # Energy is meaningful only on the event menu ("Начать"). On the
        # challenge screen this same region displays a different counter.
        include_energy = self.game_screen_context == "outside_event"
        include_income = self.game_screen_context == "owner_selection"

        self.stop_event.set()
        self.pause_event.clear()
        self.pause_scan_requested.clear()

        if worker is None or not was_running:
            self.set_status("ОСТАНОВЛЕНО", "Автоматизация не запущена")
            self.log("Получена команда остановки: активных действий не было.")
            return

        self.set_status("ОСТАНОВКА", "Прекращаю ввод и после этого сверю счётчики.")
        self.log("Получена команда остановки. Новые клики запрещены.")
        if include_energy or include_income:
            self._schedule_stop_scan(
                worker,
                include_energy=include_energy,
                include_income=include_income,
            )
        else:
            self.set_status(
                "ОСТАНОВЛЕНО",
                "Ввод остановлен на переходном экране; неподходящие счётчики не сканировались.",
            )

    def _schedule_stop_scan(
        self,
        worker: threading.Thread,
        *,
        include_energy: bool,
        include_income: bool,
    ):
        """Refresh available counters after the worker has stopped sending input."""
        with self._stop_scan_lock:
            if self._stop_scan_pending:
                return
            self._stop_scan_pending = True

        def scan_after_worker():
            try:
                worker.join()
                pending_ocr = self.active_income_ocr_thread
                if pending_ocr is not None and pending_ocr.is_alive():
                    pending_ocr.join()
                if self.closed:
                    return
                if self.last_scan_error:
                    self.log(
                        "Контрольный скан после остановки пропущен, чтобы не перезаписать "
                        "диагностические кадры последней неудачной проверки."
                    )
                    return
                result = self._scan_game_state(
                    include_energy=include_energy,
                    include_income=include_income,
                    reason="после остановки",
                    attempts=2,
                    allow_when_stopped=True,
                    preserve_focus=True,
                )
                if result is None:
                    self.log(
                        "После остановки контрольный скан не подтверждён: "
                        f"{self.last_scan_error or 'счётчики не прочитаны'}. "
                        "Игровые действия не выполнялись."
                    )
                else:
                    summary_parts = []
                    if include_energy:
                        summary_parts.append(
                            f"энергия {result['energy']}/{result['energy_max']}"
                        )
                    if include_income:
                        summary_parts.append(
                            f"доход {result['income']}/{result['income_max']}"
                        )
                    summary = "После остановки подтверждены " + ", ".join(summary_parts)
                    self.log(summary + ".")
                    self.set_status(
                        "ОСТАНОВЛЕНО",
                        "Ввод остановлен. Последние доступные показатели обновлены.",
                    )
            except Exception as exc:
                if not self.closed:
                    self.log(
                        f"Сканирование после остановки завершилось ошибкой: "
                        f"{type(exc).__name__}: {exc}"
                    )
            finally:
                with self._stop_scan_lock:
                    self._stop_scan_pending = False

        threading.Thread(
            target=scan_after_worker,
            daemon=True,
            name="HHT-Stop-State-Scan",
        ).start()

    def _perform_pause_scan(
        self,
        *,
        include_energy: bool = False,
        include_income: bool,
        reason: str,
    ):
        """Scan the visible counters while keeping game input paused."""
        if not self.pause_scan_requested.is_set() or self.stop_event.is_set():
            return None
        if not include_energy and not include_income:
            self.pause_scan_requested.clear()
            self.last_pause_scan = None
            self.log(f"Скан при паузе пропущен ({reason}): на этом экране нужные счётчики не отображаются.")
            return None

        self.pause_scan_requested.clear()
        self.set_status(
            "ПАУЗА",
            "Проверяю показатели на текущем экране. Автоматизация остаётся на паузе.",
        )
        try:
            scan = self._scan_game_state(
                include_energy=include_energy,
                include_income=include_income,
                reason=reason,
                attempts=2,
            )
        except Exception as exc:
            # Keep the error for the status/log message below; the pause loop remains safe.
            self.last_scan_error = f"{type(exc).__name__}: {exc}"
            scan = None

        self.last_pause_scan = scan
        if scan is None:
            self.log(
                f"Скан при паузе не подтверждён ({reason}): "
                f"{self.last_scan_error or 'счётчики не прочитаны'}. "
                "При возобновлении будет проверен нужный для текущего экрана счётчик."
            )
            if self.pause_event.is_set():
                self.set_status(
                    "ПАУЗА",
                    "Скан не подтверждён. Возобновление потребует повторной проверки.",
                )
        else:
            summary_parts = []
            if include_energy:
                summary_parts.append(f"энергия {scan['energy']}/{scan['energy_max']}")
            if include_income:
                summary_parts.append(f"доход {scan['income']}/{scan['income_max']}")
            summary = "При паузе подтверждены " + ", ".join(summary_parts)
            self.log(summary + ".")
            if self.pause_event.is_set():
                self.set_status(
                    "ПАУЗА",
                    "Показатели сверены. Используй выбранную клавишу запуска для продолжения.",
                )
        return scan

    def refresh_game_window(self, silent=False):
        if psutil is None:
            self.game_hwnd = None
            self.set_window_status("Не установлен psutil", False)
            if not silent:
                self.log("Не найден psutil. Проверь requirements.txt.")
            return None

        wanted = TARGET_EXE.lower()
        matches: list[tuple[Any, ...]] = []

        if os.name == "nt":
            if win32gui is None or win32process is None:
                self.game_hwnd = None
                self.set_window_status("Не установлены компоненты Windows", False)
                if not silent:
                    self.log("Не найдены pywin32-компоненты. Проверь requirements.txt.")
                return None

            def enum_callback(hwnd, _):
                try:
                    if not win32gui.IsWindowVisible(hwnd) or win32gui.IsIconic(hwnd):
                        return True
                    _, pid = win32process.GetWindowThreadProcessId(hwnd)
                    if psutil.Process(pid).name().lower() != wanted:
                        return True
                    left, top, right, bottom = win32gui.GetClientRect(hwnd)
                    width, height = right - left, bottom - top
                    if width < 400 or height < 300:
                        return True
                    title = win32gui.GetWindowText(hwnd)
                    matches.append((hwnd, pid, width * height, title, width, height))
                except Exception as exc:
                    logging.getLogger(__name__).debug(
                        "Skipping an inaccessible Windows window (%s): %s",
                        type(exc).__name__, exc, exc_info=True,
                    )
                return True

            try:
                win32gui.EnumWindows(enum_callback, None)
                foreground = win32gui.GetForegroundWindow()
            except Exception as exc:
                self.set_window_status("Ошибка поиска окна", False)
                if not silent:
                    self.log(f"Ошибка поиска окна {wanted}: {exc}")
                return None

        elif sys.platform.startswith("linux"):
            if xdisplay is None:
                self.game_hwnd = None
                self.set_window_status("Не установлен python-xlib", False)
                if not silent:
                    self.log("Для Linux требуется python-xlib и графическая сессия X11.")
                return None

            dpy = None
            try:
                dpy = xdisplay.Display()
                root = dpy.screen().root
                pid_atom = dpy.intern_atom("_NET_WM_PID")
                name_atom = dpy.intern_atom("_NET_WM_NAME")
                active_atom = dpy.intern_atom("_NET_ACTIVE_WINDOW")
                stack = list(root.query_tree().children)
                seen = set()
                while stack:
                    window = stack.pop()
                    if window.id in seen:
                        continue
                    seen.add(window.id)
                    try:
                        stack.extend(window.query_tree().children)
                        if window.get_attributes().map_state != X.IsViewable:
                            continue
                        pid_prop = window.get_full_property(pid_atom, X.AnyPropertyType)
                        if pid_prop is None or not len(pid_prop.value):
                            continue
                        pid = int(pid_prop.value[0])
                        try:
                            process = psutil.Process(pid)
                            process_names = {process.name().lower()}
                            try:
                                process_names.add(os.path.basename(process.exe()).lower())
                            except Exception as exc:
                                logging.getLogger(__name__).debug(
                                    "Could not read process executable path (%s): %s",
                                    type(exc).__name__, exc, exc_info=True,
                                )
                            try:
                                process_names.update(
                                    os.path.basename(arg).lower()
                                    for arg in process.cmdline() if arg
                                )
                            except Exception as exc:
                                logging.getLogger(__name__).debug(
                                    "Could not read process command line (%s): %s",
                                    type(exc).__name__, exc, exc_info=True,
                                )
                            if wanted not in process_names:
                                continue
                        except (psutil.NoSuchProcess, psutil.AccessDenied, psutil.ZombieProcess):
                            continue

                        geometry = window.get_geometry()
                        width, height = int(geometry.width), int(geometry.height)
                        if width < 400 or height < 300:
                            continue
                        coords = root.translate_coords(window, 0, 0)
                        title_prop = window.get_full_property(name_atom, X.AnyPropertyType)
                        title = ""
                        if title_prop is not None:
                            value = title_prop.value
                            title = value.decode("utf-8", errors="replace") if isinstance(value, bytes) else str(value)
                        if not title:
                            legacy_title = window.get_wm_name() or ""
                            title = legacy_title.decode("utf-8", errors="replace") if isinstance(legacy_title, bytes) else str(legacy_title)
                        matches.append((
                            int(window.id), pid, width * height, title,
                            width, height, int(coords.x), int(coords.y)
                        ))
                    except Exception as exc:
                        logging.getLogger(__name__).debug(
                            "Skipping X11 window %s after inspection failed (%s): %s",
                            window.id, type(exc).__name__, exc, exc_info=True,
                        )
                        continue

                active_prop = root.get_full_property(active_atom, X.AnyPropertyType)
                foreground = int(active_prop.value[0]) if active_prop is not None and len(active_prop.value) else None
            except Exception as exc:
                self.set_window_status("Ошибка поиска окна X11", False)
                if not silent:
                    self.log(f"Не удалось найти окно {wanted} через X11: {exc}")
                return None
            finally:
                if dpy is not None:
                    try:
                        dpy.close()
                    except Exception as exc:
                        # Display.close is best-effort cleanup after the scan.
                        logging.getLogger(__name__).debug(
                            "Could not close X11 display (%s): %s",
                            type(exc).__name__, exc, exc_info=True,
                        )
        else:
            self.game_hwnd = None
            self.set_window_status("Платформа не поддерживается", False)
            if not silent:
                self.log("Поддерживаются Windows и Linux с X11. Wayland-only не поддерживается.")
            return None

        if not matches:
            self.game_hwnd = None
            self.game_pid = None
            self.set_window_status(f"{TARGET_EXE} не найден", False)
            if not silent:
                self.log(f"Окно {TARGET_EXE} не найдено. Запусти игру и обнови окно.")
            return None

        selected = next((item for item in matches if item[0] == foreground), None)
        if selected is None:
            selected = max(matches, key=lambda item: item[2])
        hwnd, pid, _, title, width, height = selected[:6]
        self.game_hwnd, self.game_pid = hwnd, pid
        self.set_window_status(f"{title or TARGET_EXE}  ·  {width} × {height}", True)
        if not silent:
            self.log(f"Привязано окно {TARGET_EXE}, PID {pid}, область {width}×{height}.")
        return hwnd

    def _linux_window_exists(self, hwnd):
        if xdisplay is None:
            return False
        dpy = None
        try:
            dpy = xdisplay.Display()
            window = dpy.create_resource_object("window", int(hwnd))
            return window.get_attributes().map_state == X.IsViewable
        except Exception as exc:
            logging.getLogger(__name__).debug(
                "Could not verify X11 window %s (%s): %s",
                hwnd, type(exc).__name__, exc, exc_info=True,
            )
            return False
        finally:
            if dpy is not None:
                try:
                    dpy.close()
                except Exception as exc:
                    # Display.close is best-effort cleanup after the query.
                    logging.getLogger(__name__).debug(
                        "Could not close X11 display (%s): %s",
                        type(exc).__name__, exc, exc_info=True,
                    )

    def _get_game_hwnd(self):
        if self.game_hwnd:
            if os.name == "nt" and win32gui is not None and win32gui.IsWindow(self.game_hwnd):
                return self.game_hwnd
            if sys.platform.startswith("linux") and self._linux_window_exists(self.game_hwnd):
                return self.game_hwnd
        hwnd = self.refresh_game_window(silent=True)
        if not hwnd:
            raise RuntimeError(f"Окно {TARGET_EXE} не найдено. Открой игру и нажми «Обновить окно».")
        return hwnd

    def _is_game_foreground_and_visible(self) -> bool:
        """Check active focus and client-center visibility without changing focus."""
        try:
            hwnd, screen_left, screen_top, width, height = self._client_geometry()
            center = (screen_left + width // 2, screen_top + height // 2)
            if os.name == "nt":
                foreground = win32gui.GetForegroundWindow()
                foreground_root = win32gui.GetAncestor(foreground, win32con.GA_ROOT)
                if foreground_root != hwnd:
                    return False
                top_window = win32gui.WindowFromPoint(center)
                top_root = win32gui.GetAncestor(top_window, win32con.GA_ROOT)
                return top_root == hwnd

            dpy = xdisplay.Display()
            try:
                root = dpy.screen().root
                active_atom = dpy.intern_atom("_NET_ACTIVE_WINDOW")
                active = root.get_full_property(active_atom, X.AnyPropertyType)
                active_id = int(active.value[0]) if active is not None and len(active.value) else None
                if active_id != int(hwnd):
                    return False

                children = list(root.query_tree().children)
                game_index = next(
                    (index for index, child in enumerate(children) if int(child.id) == int(hwnd)),
                    None,
                )
                if game_index is None:
                    return False

                # X11 QueryTree lists root children from bottom to top. A
                # later mapped sibling covering the client center occludes it.
                for sibling in children[game_index + 1:]:
                    if sibling.get_attributes().map_state != X.IsViewable:
                        continue
                    geometry = sibling.get_geometry()
                    coords = root.translate_coords(sibling, 0, 0)
                    left, top = int(coords.x), int(coords.y)
                    if (
                        left <= center[0] < left + int(geometry.width)
                        and top <= center[1] < top + int(geometry.height)
                    ):
                        return False
                return True
            finally:
                dpy.close()
        except Exception as exc:
            logging.getLogger(__name__).debug(
                "Could not verify foreground game-window visibility (%s): %s",
                type(exc).__name__, exc, exc_info=True,
            )
            return False

    def _is_game_window_visible_at_client_point(self, client_x: int, client_y: int) -> bool:
        """On Windows, verify the sampled OCR point belongs to the game window."""
        if os.name != "nt":
            return True
        try:
            hwnd = self._get_game_hwnd()
            _, screen_left, screen_top, _, _ = self._client_geometry()
            top_window = win32gui.WindowFromPoint(
                (screen_left + int(client_x), screen_top + int(client_y))
            )
            return win32gui.GetAncestor(top_window, win32con.GA_ROOT) == hwnd
        except Exception as exc:
            logging.getLogger(__name__).debug(
                "Could not verify OCR sample visibility (%s): %s",
                type(exc).__name__, exc, exc_info=True,
            )
            return False

    def _client_geometry(self):
        hwnd = self._get_game_hwnd()
        now = self._clock()
        cached = self._geometry_cache
        if (
            cached is not None
            and cached[0] == hwnd
            and now - cached[1] <= GEOMETRY_CACHE_SECONDS
        ):
            return cached[2]

        with self._geometry_cache_lock:
            now = self._clock()
            cached = self._geometry_cache
            if (
                cached is not None
                and cached[0] == hwnd
                and now - cached[1] <= GEOMETRY_CACHE_SECONDS
            ):
                return cached[2]

            if os.name == "nt":
                left, top, right, bottom = win32gui.GetClientRect(hwnd)
                width, height = right - left, bottom - top
                screen_left, screen_top = win32gui.ClientToScreen(hwnd, (0, 0))
            else:
                dpy = xdisplay.Display()
                try:
                    window = dpy.create_resource_object("window", int(hwnd))
                    geometry = window.get_geometry()
                    coords = dpy.screen().root.translate_coords(window, 0, 0)
                    width, height = int(geometry.width), int(geometry.height)
                    screen_left, screen_top = int(coords.x), int(coords.y)
                finally:
                    dpy.close()
            if width <= 0 or height <= 0:
                raise RuntimeError("У HTGame.exe нет доступной клиентской области. Возможно, окно свёрнуто.")
            result = (hwnd, screen_left, screen_top, width, height)
            self._geometry_cache = (hwnd, self._clock(), result)
            return result

    def _bring_game_to_front(self):
        hwnd = self._get_game_hwnd()
        if os.name == "nt":
            foreground = win32gui.GetForegroundWindow()
            try:
                foreground_root = win32gui.GetAncestor(foreground, win32con.GA_ROOT)
            except Exception as exc:
                logging.getLogger(__name__).debug(
                    "Could not resolve foreground root window (%s): %s",
                    type(exc).__name__, exc, exc_info=True,
                )
                foreground_root = foreground
            if foreground_root == hwnd and not win32gui.IsIconic(hwnd):
                return hwnd
            if win32gui.IsIconic(hwnd):
                win32gui.ShowWindow(hwnd, win32con.SW_RESTORE)
            try:
                win32gui.SetForegroundWindow(hwnd)
                win32gui.BringWindowToTop(hwnd)
            except Exception as exc:
                logging.getLogger(__name__).debug(
                    "Windows focus request raised (%s): %s",
                    type(exc).__name__, exc, exc_info=True,
                )
            self._sleep(0.20)
            foreground = win32gui.GetForegroundWindow()
            try:
                foreground_root = win32gui.GetAncestor(foreground, win32con.GA_ROOT)
            except Exception as exc:
                logging.getLogger(__name__).debug(
                    "Could not verify foreground root window (%s): %s",
                    type(exc).__name__, exc, exc_info=True,
                )
                foreground_root = foreground
            if foreground_root != hwnd:
                raise RuntimeError("Не удалось активировать HTGame.exe. Переключись в окно игры и повтори.")
            return hwnd

        dpy = xdisplay.Display()
        try:
            root = dpy.screen().root
            active_atom = dpy.intern_atom("_NET_ACTIVE_WINDOW")
            active = root.get_full_property(active_atom, X.AnyPropertyType)
            active_id = int(active.value[0]) if active is not None and len(active.value) else None
            if active_id == int(hwnd):
                return hwnd
            try:
                subprocess.run(
                    ["wmctrl", "-ia", hex(int(hwnd))],
                    stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                    check=False, timeout=2,
                )
            except (FileNotFoundError, subprocess.TimeoutExpired) as exc:
                # wmctrl is optional; the Xlib focus request below is still attempted.
                logging.getLogger(__name__).debug(
                    "wmctrl focus helper unavailable or timed out (%s): %s",
                    type(exc).__name__, exc,
                )
            try:
                window = dpy.create_resource_object("window", int(hwnd))
                window.configure(stack_mode=X.Above)
                window.set_input_focus(X.RevertToParent, X.CurrentTime)
                dpy.sync()
            except Exception as exc:
                logging.getLogger(__name__).debug(
                    "X11 focus request failed (%s): %s",
                    type(exc).__name__, exc, exc_info=True,
                )
            self._sleep(0.25)
            active = root.get_full_property(active_atom, X.AnyPropertyType)
            active_id = int(active.value[0]) if active is not None and len(active.value) else None
            if active_id is not None and active_id != int(hwnd):
                raise RuntimeError("Не удалось активировать окно игры. Переключись на игру и повтори.")
            return hwnd
        finally:
            dpy.close()

    def _capture_client_image(self, ensure_focus: bool = False):
        if self.capture_fn is not None:
            return self.capture_fn(ensure_focus=ensure_focus)
        if ensure_focus:
            self._bring_game_to_front()
        hwnd, screen_left, screen_top, width, height = self._client_geometry()
        if os.name == "nt":
            image = ImageGrab.grab(
                bbox=(screen_left, screen_top, screen_left + width, screen_top + height),
                all_screens=True,
            )
        else:
            # PyAutoGUI uses the X11 screenshot backend (scrot is installed by the package).
            image = _get_pyautogui().screenshot(region=(screen_left, screen_top, width, height))
        if image.size != (width, height):
            image = image.resize((width, height), Image.Resampling.LANCZOS)
        return image, hwnd, width, height

    # -------------------------------- OCR -----------------------------------

    def _save_ocr_debug_images(
        self,
        debug_name: str,
        images: dict[str, Image.Image | None],
        *,
        failed: bool,
    ) -> list[str]:
        """Save OCR diagnostics on failure, throttled, or when explicitly enabled."""
        force = os.environ.get("HHT_DEBUG_IMAGES", "").strip() == "1"
        if not failed and not force:
            return []
        now = self._clock()
        with self._debug_image_lock:
            if not force and now - self._last_debug_image_save < OCR_DEBUG_IMAGE_INTERVAL_SECONDS:
                return []
            try:
                debug_dir = os.path.dirname(self._config_path())
                os.makedirs(debug_dir, exist_ok=True)
                saved_paths = []
                for suffix, image in images.items():
                    if image is None or image.width <= 0 or image.height <= 0:
                        continue
                    path = os.path.join(debug_dir, f"debug_{debug_name}_{suffix}.png")
                    image.save(path)
                    saved_paths.append(path)
                if saved_paths:
                    self._last_debug_image_save = now
                    self.last_ocr_debug_path = saved_paths[0]
                    self.last_ocr_debug_paths[debug_name] = saved_paths[0]
                    if images.get("context") is not None:
                        self.last_ocr_debug_paths["income_context"] = os.path.join(
                            debug_dir, f"debug_{debug_name}_context.png"
                        )
                    return saved_paths
            except Exception as exc:
                logging.getLogger(__name__).debug(
                    "Could not save OCR debug images (%s): %s",
                    type(exc).__name__, exc, exc_info=True,
                )
        return []

    def _read_ratio(
        self,
        region,
        debug_name="ocr",
        expected_max: int | None = None,
        min_max: int = 1,
        captured=None,
        minimum_current: int | None = None,
    ) -> tuple[int | None, int | None, str]:
        """Read a changing current/maximum counter from one independent capture.

        Every successful complete ratio remains provisional: _scan_game_state()
        confirms it against a second screenshot. Several preprocessing variants
        handle low-contrast, tinted and antialiased in-game text.
        """
        if captured is None:
            captured = self._capture_client_image()
        client_image, hwnd, client_w, client_h = captured
        self._require_supported_client_geometry(client_w, client_h)
        x, y, width, height = region
        sample_x = round((x + width / 2) * client_w / REFERENCE_WIDTH)
        sample_y = round((y + height / 2) * client_h / REFERENCE_HEIGHT)
        if not self._is_game_window_visible_at_client_point(sample_x, sample_y):
            return None, None, "область счётчика перекрыта или окно игры не видно в центре OCR"
        sx, sy = client_w / REFERENCE_WIDTH, client_h / REFERENCE_HEIGHT
        left = max(0, round(x * sx))
        top = max(0, round(y * sy))
        right = min(client_w, round((x + width) * sx))
        bottom = min(client_h, round((y + height) * sy))
        crop = client_image.crop((left, top, right, bottom))
        self.last_ocr_meta = (
            f"HTGame.exe HWND={hwnd}, клиент {client_w}x{client_h}, "
            f"область ({left},{top},{right-left},{bottom-top})"
        )

        if crop.width == 0 or crop.height == 0:
            return None, None, "пустая область захвата"

        context_image = None
        if debug_name == "income":
            context_bounds = (
                max(0, left - 300),
                max(0, top - 80),
                min(client_w, right + 20),
                min(client_h, bottom + 140),
            )
            context_image = client_image.crop(context_bounds)

        if debug_name == "income":
            return self._read_income_parts(
                crop, min_max=min_max, expected_max=expected_max,
                debug_context=context_image, minimum_current=minimum_current,
            )

        gray = ImageOps.autocontrast(crop.convert("L"))
        threshold = gray.point(lambda value: 255 if value >= 135 else 0)
        inverted = ImageOps.invert(threshold)

        # PSM 6/7/8/11 cover a compact ratio, a single line and sparse text.
        # A reversed binary pass also helps when the game uses dark digits on
        # a bright translucent panel.
        passes = (
            (gray, 3, 7, "gray-3x-7"),
            (gray, 4, 8, "gray-4x-8"),
            (threshold, 4, 7, "threshold-4x-7"),
            (threshold, 4, 11, "threshold-4x-11"),
            (inverted, 4, 8, "inverse-4x-8"),
        )
        parsed: list[tuple[int, int, str]] = []
        diagnostics: list[str] = []
        config_base = (
            "--oem 3 -c tessedit_char_whitelist=0123456789/ "
            "-c load_system_dawg=0 -c load_freq_dawg=0"
        )

        for image, scale, psm, label in passes:
            enlarged = image.resize(
                (image.width * scale, image.height * scale),
                Image.Resampling.LANCZOS,
            )
            try:
                raw = pytesseract.image_to_string(
                    enlarged,
                    config=f"{config_base} --psm {psm}",
                    timeout=1.8,
                ).strip()
            except Exception as exc:
                # Record the failed Tesseract pass and continue through alternate preprocessing modes.
                diagnostics.append(f"{label}=ошибка {type(exc).__name__}")
                continue

            diagnostics.append(f"{label}={raw[:50]!r}" if raw else f"{label}=<пусто>")
            if not raw:
                continue

            parsed.extend(parse_ratio_text(raw, expected_max=expected_max, min_max=min_max))
            # The second independent frame is still required by the scanner.
            if parsed:
                break

        if not parsed:
            self._save_ocr_debug_images(
                debug_name, {"capture": crop, "gray": gray, "threshold": threshold, "context": context_image},
                failed=True,
            )
            return None, None, "отношение не распознано; " + "; ".join(diagnostics)

        result = select_ratio_candidate(parsed)
        if result[0] is None or result[1] is None:
            self._save_ocr_debug_images(
                debug_name, {"capture": crop, "gray": gray, "threshold": threshold, "context": context_image},
                failed=True,
            )
        elif os.environ.get("HHT_DEBUG_IMAGES", "").strip() == "1":
            self._save_ocr_debug_images(
                debug_name, {"capture": crop, "gray": gray, "threshold": threshold, "context": context_image},
                failed=False,
            )
        return result

    def _read_income_parts(
        self, crop: Image.Image, min_max: int = 100, expected_max: int | None = None,
        debug_context: Image.Image | None = None,
        minimum_current: int | None = None,
    ) -> tuple[int | None, int | None, str]:
        """Read yellow current income and the white level target separately.

        The counter's current value can be animated and vary in brightness.
        Use the yellow mask first, then a hue-based mask and a grayscale
        numerator-only crop as fallbacks. The target remains independently
        confirmed and is never mixed into the changing numerator.
        """
        rgb = crop.convert("RGB")
        width, height = rgb.size

        yellow_mask = Image.new("L", (width, height), 0)
        relaxed_mask = Image.new("L", (width, height), 0)
        source_pixels = rgb.load()
        yellow_pixels = yellow_mask.load()
        relaxed_pixels = relaxed_mask.load()
        hsv_image = rgb.convert("HSV")
        hsv_pixels = hsv_image.load()
        assert source_pixels is not None
        assert yellow_pixels is not None
        assert relaxed_pixels is not None
        assert hsv_pixels is not None

        for y in range(height):
            for x in range(width):
                red, green, blue = cast(tuple[int, int, int], source_pixels[x, y])
                hue, saturation, value = cast(tuple[int, int, int], hsv_pixels[x, y])
                # Original strict mask plus a wider HSV range for amber/yellow
                # text after antialiasing, scaling or transparency blending.
                if (
                    red > 120 and green > 80 and blue < 140
                    and red > green * 1.04 and green > blue * 1.18
                ):
                    yellow_pixels[x, y] = 255
                if 10 <= hue <= 68 and saturation >= 48 and value >= 70:
                    relaxed_pixels[x, y] = 255

        def read_digits(image: Image.Image, method: str, scales, psms):
            values: list[tuple[int, str, str]] = []
            votes: dict[int, int] = {}
            gray = image.convert("L")
            if gray.getbbox() is None:
                return values

            base = ImageOps.autocontrast(gray)
            for scale in scales:
                enlarged = base.resize(
                    (base.width * scale, base.height * scale),
                    Image.Resampling.LANCZOS,
                )
                for psm in psms:
                    try:
                        raw = pytesseract.image_to_string(
                            enlarged,
                            config=(
                                f"--oem 3 --psm {psm} "
                                "-c tessedit_char_whitelist=0123456789 "
                                "-c load_system_dawg=0 -c load_freq_dawg=0"
                            ),
                            timeout=1.2,
                        ).strip()
                    except Exception as exc:
                        # Keep per-pass OCR failures in the diagnostic result; other PSMs may still succeed.
                        diagnostics.append(f"{method}/psm{psm}=ошибка {type(exc).__name__}")
                        continue

                    diagnostics.append(
                        f"{method}/psm{psm}={raw[:36]!r}" if raw
                        else f"{method}/psm{psm}=<пусто>"
                    )
                    pass_values = set()
                    for token in re.findall(r"\d{1,6}", raw):
                        value = int(token)
                        values.append((value, raw, method))
                        pass_values.add(value)

                    # Two matching preprocessing passes are enough for this
                    # image. The second captured frame independently confirms
                    # the scan, so the remaining variants stay as fallbacks.
                    for value in pass_values:
                        votes[value] = votes.get(value, 0) + 1

            if votes:
                best_vote_count = max(votes.values())
                leaders = [
                    value for value, count in votes.items()
                    if count == best_vote_count
                ]
                if best_vote_count >= 2:
                    # Return only the unique consensus value. Competing
                    # candidates must fall through to another preprocessing
                    # method rather than being resolved by "largest number".
                    if len(leaders) != 1:
                        return []
                    winner = leaders[0]
                    return [item for item in values if item[0] == winner]
            return values

        diagnostics: list[str] = []
        yellow_pixel_count = sum(yellow_mask.getdata()) // 255
        relaxed_pixel_count = sum(relaxed_mask.getdata()) // 255
        # The target is static during the challenge; confirm it from the right
        # side of the counter once, then reuse it for the paired screenshot.
        if expected_max is None:
            target_crop = crop.crop((round(width * 0.54), 0, width, height))
            target_candidates = read_digits(
                target_crop, "target", scales=(3, 4), psms=(7, 8)
            )
            target_candidates = [
                item for item in target_candidates if item[0] >= min_max
            ]
            target_votes: dict[int, int] = {}
            for target_value, _, _ in target_candidates:
                target_votes[target_value] = target_votes.get(target_value, 0) + 1

            if not target_votes:
                self._save_ocr_debug_images(
                    "income", {"capture": crop, "context": debug_context, "current_mask": yellow_mask, "current_relaxed": relaxed_mask},
                    failed=True,
                )
                return (
                    None,
                    None,
                    "не удалось распознать целевой лимит; " + "; ".join(diagnostics),
                )

            target, votes = max(target_votes.items(), key=lambda item: item[1])
            if votes < 2:
                self._save_ocr_debug_images(
                    "income", {"capture": crop, "context": debug_context, "current_mask": yellow_mask, "current_relaxed": relaxed_mask},
                    failed=True,
                )
                return (
                    None,
                    None,
                    f"цель {target} не подтверждена; " + "; ".join(diagnostics),
                )
        else:
            target = expected_max
            votes = 2

        current_candidates: list[tuple[int, str, str]] = []
        if yellow_pixel_count >= 6:
            current_candidates = read_digits(
                yellow_mask, "yellow", scales=(3, 4), psms=(6, 7, 8)
            )

        # If the strict mask is empty or reads only zero, retry with a wider
        # hue range and with the numerator crop in grayscale. The denominator
        # starts on the right, outside this crop, so it cannot become income.
        if not current_candidates or all(item[0] == 0 for item in current_candidates):
            if relaxed_pixel_count >= 6:
                current_candidates.extend(
                    read_digits(relaxed_mask, "yellow-relaxed", scales=(4,), psms=(7, 8))
                )

            numerator_crop = crop.crop((0, 0, round(width * 0.54), height))
            numerator_gray = ImageOps.autocontrast(numerator_crop.convert("L"))
            low, high = cast(tuple[int, int], numerator_gray.getextrema())
            cutoff = max(75, min(205, round(low + (high - low) * 0.56)))
            numerator_binary = numerator_gray.point(
                lambda value: 255 if value >= cutoff else 0
            )
            current_candidates.extend(
                read_digits(numerator_binary, "gray-fallback", scales=(4,), psms=(7, 8))
            )

        upper_plausible = max(target * 3, target + 1000)
        # Income is monotonic during one challenge. A previous confirmed value
        # prevents short OCR fragments (for example 7 or 21 instead of 1700)
        # from being accepted as a fresh counter reading.
        lower_plausible = 0
        if minimum_current is not None:
            # The counter cannot decrease during one challenge. Prefer retrying
            # an OCR read over accepting a stale or truncated lower value.
            lower_plausible = max(0, minimum_current)
        valid_current = [
            item for item in current_candidates
            if lower_plausible <= item[0] <= upper_plausible
        ]
        if not valid_current:
            details = (
                f"цель {target} распознана, числитель не подтверждён "
                f"(допустимо {lower_plausible}..{upper_plausible}; "
                f"yellow_px={yellow_pixel_count}, relaxed_px={relaxed_pixel_count})"
            )
            if diagnostics:
                details += "; " + "; ".join(diagnostics[-10:])
            self._save_ocr_debug_images(
                "income",
                {
                    "capture": crop, "context": debug_context, "current_mask": yellow_mask,
                    "current_relaxed": relaxed_mask, "current_fallback": locals().get("numerator_binary"),
                },
                failed=True,
            )
            return None, target, details

        # Prefer the largest plausible candidate to preserve leading digits
        # when a weaker pass sees only a suffix such as 270 instead of 1270.
        current, raw, method = max(valid_current, key=lambda item: item[0])
        if os.environ.get("HHT_DEBUG_IMAGES", "").strip() == "1":
            self._save_ocr_debug_images(
                "income",
                {
                    "capture": crop, "context": debug_context, "current_mask": yellow_mask,
                    "current_relaxed": relaxed_mask, "current_fallback": locals().get("numerator_binary"),
                },
                failed=False,
            )
        return (
            current,
            target,
            f"{current}/{target}; источник={method}; target votes={votes}",
        )

    def read_income(
        self,
        expected_max: int | None = None,
        captured=None,
        minimum_current: int | None = None,
    ):
        # The denominator is level-specific (for example 1100 or 1900).
        # Once detected, pass it back to avoid repeating OCR on static digits.
        current, maximum, raw = self._read_ratio(
            INCOME_REGION, "income", expected_max=expected_max,
            min_max=MIN_INCOME_TARGET, captured=captured,
            minimum_current=minimum_current,
        )
        if current is not None and maximum is not None:
            self.set_metric("income", f"{current:,} / {maximum:,}")
        return current, maximum, raw

    def read_energy(self, expected_max: int | None = None, captured=None):
        if expected_max is None:
            expected_max = self._known_energy_max
        current, maximum, raw = self._read_ratio(
            ENERGY_REGION, "energy", expected_max=expected_max, captured=captured
        )
        if current is not None:
            self.set_metric("energy", f"{current} / {maximum}")
        return current, maximum, raw

    def _scan_game_state(
        self,
        *,
        include_energy: bool = True,
        include_income: bool = True,
        reason: str = "проверка состояния",
        attempts: int = 3,
        allow_when_stopped: bool = False,
        preserve_focus: bool = False,
    ) -> dict | None:
        """Serialize scans so manual and worker OCR cannot overlap."""
        with self._state_scan_lock:
            return self._scan_game_state_unlocked(
                include_energy=include_energy,
                include_income=include_income,
                reason=reason,
                attempts=attempts,
                allow_when_stopped=allow_when_stopped,
                preserve_focus=preserve_focus,
            )

    def _scan_game_state_unlocked(
        self,
        *,
        include_energy: bool = True,
        include_income: bool = True,
        reason: str = "проверка состояния",
        attempts: int = 3,
        allow_when_stopped: bool = False,
        preserve_focus: bool = False,
    ) -> dict | None:
        """Confirm each counter independently and keep already-validated reads.

        Energy is scanned only when include_energy is requested (the event menu).
        It must match exactly in two screenshots. Income may move by a few points
        because the game can add passive income while OCR is running. Each requested
        counter must be confirmed before the caller proceeds.
        """
        if self.stop_event.is_set() and not allow_when_stopped:
            return None
        if include_energy and self.game_screen_context != "outside_event":
            self.log(
                f"Скан энергии пропущен: контекст экрана {self.game_screen_context!r}; "
                "энергия читается только в меню события с кнопкой «Начать»."
            )
            include_energy = False
        if not include_energy and not include_income:
            self.last_scan_error = "не выбран счётчик для сканирования"
            return None
        scan_started = self._perf_counter()
        if preserve_focus:
            if not self._is_game_foreground_and_visible():
                self.last_scan_error = (
                    "игровое окно не находится на переднем плане или перекрыто; "
                    "контрольный скан пропущен, фокус рабочего стола не изменён"
                )
                self.log(
                    "Контрольный скан пропущен: игровое окно не на переднем плане "
                    "или перекрыто. Фокус не меняю."
                )
                return None
        else:
            self._bring_game_to_front()
        self._sleep(0.12)

        confirmed_energy = None
        confirmed_income = None
        energy_raw_a = energy_raw_b = ""
        income_raw_a = income_raw_b = ""
        energy_a = energy_b = energy_max_a = energy_max_b = None
        income_a = income_b = income_max_a = income_max_b = None

        for attempt in range(1, attempts + 1):
            if self.stop_event.is_set() and not allow_when_stopped:
                return None

            # Capture only two frames and reuse them for both counters.
            frame_a = self._capture_client_image()
            self._sleep(0.12)
            frame_b = self._capture_client_image()

            if include_energy and confirmed_energy is None:
                energy_a, energy_max_a, energy_raw_a = self.read_energy(captured=frame_a)
                energy_b, energy_max_b, energy_raw_b = self.read_energy(
                    expected_max=energy_max_a or self._known_energy_max,
                    captured=frame_b,
                )
                if (
                    energy_a is not None and energy_b is not None
                    and energy_max_a is not None and energy_max_b is not None
                    and energy_a == energy_b and energy_max_a == energy_max_b
                ):
                    confirmed_energy = (energy_b, energy_max_b)
                    self._known_energy_max = energy_max_b

            if include_income and confirmed_income is None:
                income_a, income_max_a, income_raw_a = self.read_income(captured=frame_a)
                if income_a is not None and income_max_a is not None:
                    income_b, income_max_b, income_raw_b = self.read_income(
                        expected_max=income_max_a, captured=frame_b
                    )
                else:
                    income_b, income_max_b = None, None

                current, maximum, income_note = confirm_income_pair(
                    income_a, income_max_a, income_b, income_max_b
                )
                if current is not None and maximum is not None:
                    confirmed_income = (current, maximum)
                    if income_a != income_b:
                        self.log(f"Доход подтверждён с учётом пассивного прироста: {income_note}")

            energy_ok = not include_energy or confirmed_energy is not None
            income_ok = not include_income or confirmed_income is not None

            if energy_ok and income_ok:
                if include_energy:
                    assert confirmed_energy is not None
                if include_income:
                    assert confirmed_income is not None
                scan = {
                    "energy": confirmed_energy[0] if include_energy and confirmed_energy is not None else None,
                    "energy_max": confirmed_energy[1] if include_energy and confirmed_energy is not None else None,
                    "income": confirmed_income[0] if include_income and confirmed_income is not None else None,
                    "income_max": confirmed_income[1] if include_income and confirmed_income is not None else None,
                    "reason": reason,
                }
                self.last_scan_error = ""
                confirmed_parts = []
                if include_energy:
                    confirmed_parts.append(
                        f"энергия {scan['energy']}/{scan['energy_max']}"
                    )
                if include_income:
                    confirmed_parts.append(
                        f"доход {scan['income']}/{scan['income_max']}"
                    )
                self.log(
                    f"Скан подтверждён ({reason}) за "
                    f"{(self._perf_counter() - scan_started) * 1000:.0f} мс: "
                    + ", ".join(confirmed_parts) + "."
                )
                return scan

            parts = []
            if include_energy and not energy_ok:
                parts.append(
                    f"энергия не совпала: {energy_a}/{energy_max_a} → "
                    f"{energy_b}/{energy_max_b} ({energy_raw_a!r}; {energy_raw_b!r})"
                )
            if include_income and not income_ok:
                parts.append(
                    f"доход не подтверждён: {income_a}/{income_max_a} → "
                    f"{income_b}/{income_max_b} ({income_raw_a!r}; {income_raw_b!r})"
                )
            self.last_scan_error = "; ".join(parts) or "счётчики не подтверждены"
            self.log(
                f"Повторный скан ({attempt}/{attempts}, {reason}): "
                f"{self.last_scan_error}"
            )
            if attempt < attempts and not self.stop_event.is_set():
                self._sleep(0.35)

        # Preserve the last meaningful failed captures. A stop-triggered scan
        # is skipped when this error is present, so it cannot overwrite them.
        counters_to_report = []
        if include_energy:
            counters_to_report.append("energy")
        if include_income:
            counters_to_report.append("income")
        for counter_name in counters_to_report:
            debug_path = self.last_ocr_debug_paths.get(counter_name)
            if debug_path:
                self.log(f"Снимок области {counter_name}: {debug_path}")
        income_context_path = self.last_ocr_debug_paths.get("income_context")
        if income_context_path:
            self.log(f"Широкий контекст области дохода: {income_context_path}")
        return None

    def scan_state_manual(self):
        if self.worker_thread and self.worker_thread.is_alive():
            self.log("Ручной скан пропущен: автоматизация сама проверяет счётчики при старте, паузе и смене цикла.")
            return
        def run_scan():
            try:
                include_energy = self.game_screen_context == "outside_event"
                include_income = self.game_screen_context == "owner_selection"
                if not include_energy and not include_income:
                    self.set_status(
                        "СКАНИРОВАНИЕ НЕДОСТУПНО",
                        "Открой меню события с кнопкой «Начать» или экран дохода.",
                    )
                    self.log("Ручной OCR пропущен: на текущем переходном экране нет нужных счётчиков.")
                    return
                counter_name = "энергию" if include_energy else "доход"
                self.set_status("СКАНИРОВАНИЕ", f"Проверяю {counter_name} по двум независимым снимкам")
                result = self._scan_game_state(
                    include_energy=include_energy,
                    include_income=include_income,
                    reason="ручная проверка",
                    allow_when_stopped=True,
                )
                if result is None:
                    self.set_status(
                        "ОШИБКА СИНХРОНИЗАЦИИ",
                        self.last_scan_error or "Счётчики не удалось подтвердить",
                    )
                    return
                self.set_status("СКАНИРОВАНИЕ ЗАВЕРШЕНО", f"{counter_name.capitalize()} подтверждена")
            except Exception as exc:
                self.log(f"Ошибка сканирования состояния: {type(exc).__name__}: {exc}")
                self.set_status("ОШИБКА СКАНИРОВАНИЯ", str(exc))

        threading.Thread(target=run_scan, daemon=True, name="HHT-State-Scan").start()

    # ----------------------------- AUTOMATION -------------------------------

    @staticmethod
    def _require_supported_client_geometry(client_w: int, client_h: int) -> None:
        if not is_supported_aspect_ratio(client_w, client_h):
            raise RuntimeError(
                f"Клиентская область {client_w}×{client_h} не соответствует "
                f"16:9 ±{ASPECT_RATIO_TOLERANCE:.0%}."
            )

    def _point(self, name):
        if name not in DEFAULT_POINTS:
            raise ValueError(f"Неизвестная точка клика: {name}")
        hwnd, _, _, client_w, client_h = self._client_geometry()
        self._require_supported_client_geometry(client_w, client_h)
        reference_x, reference_y = DEFAULT_POINTS[name]
        x = round(reference_x * client_w / REFERENCE_WIDTH)
        y = round(reference_y * client_h / REFERENCE_HEIGHT)
        if os.name == "nt":
            return win32gui.ClientToScreen(hwnd, (x, y))
        _, screen_left, screen_top, _, _ = self._client_geometry()
        return screen_left + x, screen_top + y

    def _wait(self, seconds: float, resume_scan: str = "energy") -> bool:
        remaining = seconds
        paused_during_wait = False
        while remaining > 0:
            if self.stop_event.is_set():
                return False
            if self.pause_event.is_set():
                paused_during_wait = True
                if self.pause_scan_requested.is_set():
                    self._perform_pause_scan(
                        include_energy=(resume_scan == "energy"),
                        include_income=(resume_scan in ("both", "income")),
                        reason="при паузе во время ожидания",
                    )
                self._sleep(0.1)
                continue

            if paused_during_wait and self.rescan_requested.is_set():
                if resume_scan in ("both", "income"):
                    # The worker owns the income OCR thread and performs the
                    # fresh income-only scan after it regains control.
                    paused_during_wait = False
                elif resume_scan == "none":
                    self.rescan_requested.clear()
                    self.pause_scan_requested.clear()
                    paused_during_wait = False
                else:
                    self.rescan_requested.clear()
                    self.set_status(
                        "ПОВТОРНЫЙ СКАН",
                        "После паузы проверяю энергию в меню события",
                    )
                    scan = self._scan_game_state(
                        include_energy=True,
                        include_income=False,
                        reason="после паузы в меню события",
                    )
                    if scan is None:
                        self.worker_error = (
                            "ОШИБКА СИНХРОНИЗАЦИИ",
                            self.last_scan_error or "Не удалось подтвердить энергию после паузы",
                        )
                        self.stop_event.set()
                        return False
                    self.last_resume_scan = scan
                    paused_during_wait = False

            step = min(0.1, remaining)
            self._sleep(step)
            remaining -= step
        return not self.stop_event.is_set()

    def _save_hammer_target_debug(self) -> None:
        """Save the expected hammer hit point over the active event screen."""
        if getattr(self, "_hammer_debug_saved", False):
            return
        try:
            frame, _, client_w, client_h = self._capture_client_image()
            self._require_supported_client_geometry(client_w, client_h)
            reference_x, reference_y = DEFAULT_POINTS["Молоток"]
            target_x = round(reference_x * client_w / REFERENCE_WIDTH)
            target_y = round(reference_y * client_h / REFERENCE_HEIGHT)
            draw = ImageDraw.Draw(frame)
            radius = max(14, round(min(client_w, client_h) * 0.025))
            width = max(3, round(radius / 7))
            draw.ellipse(
                (target_x - radius, target_y - radius, target_x + radius, target_y + radius),
                outline="#FF3158", width=width,
            )
            draw.line(
                (target_x - radius * 1.5, target_y, target_x + radius * 1.5, target_y),
                fill="#FF3158", width=max(2, round(radius / 9)),
            )
            draw.line(
                (target_x, target_y - radius * 1.5, target_x, target_y + radius * 1.5),
                fill="#FF3158", width=max(2, round(radius / 9)),
            )
            debug_path = os.path.join(
                os.path.dirname(self._config_path()), "debug_hammer_target.png"
            )
            frame.save(debug_path)
            self._hammer_debug_saved = True
            self.log(
                f"Контроль точки молотка: клиент {client_w}×{client_h}, "
                f"относительные координаты ({target_x}, {target_y}); снимок: {debug_path}."
            )
        except Exception as exc:
            self._hammer_debug_saved = True
            self.log(f"Не удалось сохранить контрольную точку молотка: {exc}")

    def _click(self, name, *, hold_seconds: float = 0.0):
        """Do not send input after a pause until the visible game state is checked."""
        was_paused = False
        while self.pause_event.is_set() and not self.stop_event.is_set():
            was_paused = True
            self._sleep(0.05)
        if self.stop_event.is_set():
            return False

        if was_paused or self.rescan_requested.is_set():
            # Hammer clicks are handled by the worker loop. Other actions only
            # recheck the counter that belongs to the current screen.
            if name == "Молоток":
                self.rescan_requested.set()
                return False

            self.rescan_requested.clear()
            include_energy = self.game_screen_context == "outside_event"
            include_income = self.game_screen_context == "owner_selection"
            self.pause_scan_requested.clear()
            if include_energy or include_income:
                scan = self._scan_game_state(
                    include_energy=include_energy,
                    include_income=include_income,
                    reason=f"перед кликом «{name}» после паузы",
                )
                if scan is None:
                    self.worker_error = (
                        "ОШИБКА СИНХРОНИЗАЦИИ",
                        self.last_scan_error or "Не удалось подтвердить счётчик перед кликом",
                    )
                    self.set_status(*self.worker_error)
                    self.stop_event.set()
                    return False

                if (
                    name == "Магазин"
                    and include_energy
                    and not has_energy_to_start(scan["energy"])
                ):
                    self.worker_error = (
                        "ЭНЕРГИЯ ЗАКОНЧИЛАСЬ",
                        f"Осталось {scan['energy']}. Кнопку «Начать» не нажимаю.",
                    )
                    self.set_status(*self.worker_error)
                    self.stop_event.set()
                    return False

        # Re-acquire the game focus immediately before sending the click. The
        # OCR scan may take several seconds and focus can change meanwhile.
        hwnd = self._bring_game_to_front()
        if self.stop_event.is_set():
            self.log(f"Клик «{name}» отменён: получена команда остановки.")
            return False
        x, y = self._point(name)
        self.log(
            f"Отправляю клик «{name}»: HWND={hwnd}, экранные координаты ({x}, {y})."
        )
        if hold_seconds > 0:
            self._send_input("hold", x, y, hold_seconds)
            self.log(f"Клик «{name}» выполнен с удержанием {hold_seconds:.2f} с.")
        else:
            self._send_input("click", x, y)
            self.log(f"Команда клика «{name}» отправлена.")
        return not self.stop_event.is_set()

    def _confirm_reward_claim(self, timeout: float = 8.0) -> bool:
        """Claim the reward with a deliberate press and verify the button changes."""
        try:
            before, _, client_w, client_h = self._capture_client_image(ensure_focus=True)
            self._require_supported_client_geometry(client_w, client_h)
            scale_x, scale_y = client_w / REFERENCE_WIDTH, client_h / REFERENCE_HEIGHT
            point_x, point_y = DEFAULT_POINTS["Получить"]
            center_x, center_y = round(point_x * scale_x), round(point_y * scale_y)
            region = (
                max(0, center_x - 210),
                max(0, center_y - 90),
                min(client_w, center_x + 210),
                min(client_h, center_y + 90),
            )
            screen_x, screen_y = self._point("Получить")
            debug_dir = os.path.dirname(self._config_path())
            os.makedirs(debug_dir, exist_ok=True)
            before.crop(region).save(os.path.join(debug_dir, "debug_reward_before.png"))

            marked = before.copy()
            draw = ImageDraw.Draw(marked)
            radius = max(18, round(min(client_w, client_h) * 0.025))
            target_width = max(3, round(radius / 7))
            draw.ellipse(
                (center_x - radius, center_y - radius, center_x + radius, center_y + radius),
                outline="#FF3158", width=target_width,
            )
            draw.line(
                (center_x - radius * 1.5, center_y, center_x + radius * 1.5, center_y),
                fill="#FF3158", width=target_width,
            )
            draw.line(
                (center_x, center_y - radius * 1.5, center_x, center_y + radius * 1.5),
                fill="#FF3158", width=target_width,
            )
            marked.save(os.path.join(debug_dir, "debug_reward_target.png"))
            self.log(
                f"Проверка кнопки «Получить»: клиент {client_w}×{client_h}, "
                f"точка внутри окна ({center_x}, {center_y}), экранная точка "
                f"({screen_x}, {screen_y})."
            )
        except Exception as exc:
            self.worker_error = (
                "ОШИБКА ПРОВЕРКИ НАГРАДЫ",
                f"Не удалось подготовить снимок кнопки: {exc}",
            )
            self.log(f"Не удалось подготовить снимок кнопки: {exc}")
            self.set_status(*self.worker_error)
            self.stop_event.set()
            return False

        self.game_screen_context = "event_result"
        last_ratio = 0.0
        holds = (0.12, 0.18, 0.24)
        max_attempts = len(holds)
        deadline = self._clock() + max(0.0, timeout)

        for attempt, hold_seconds in enumerate(holds, start=1):
            if self.stop_event.is_set():
                return False
            if self._clock() >= deadline:
                self.log("Время проверки награды истекло до следующей попытки.")
                break
            if self.stop_event.is_set():
                return False

            self.log(
                f"Забираю награду: попытка {attempt}/{max_attempts}, "
                f"удержание кнопки {hold_seconds:.2f} с."
            )
            if not self._click("Получить", hold_seconds=hold_seconds):
                return False

            # Move away after release so hover effects cannot look like a claim.
            try:
                _, screen_left, screen_top, width, height = self._client_geometry()
                self._send_input(
                    "move",
                    screen_left + max(8, width - 24),
                    screen_top + max(8, height - 24),
                )
            except Exception as exc:
                # Pointer relocation is optional; reward verification still compares the captured button.
                logging.getLogger(__name__).debug(
                    "Could not move the cursor away from the reward button (%s): %s",
                    type(exc).__name__, exc, exc_info=True,
                )

            self._sleep(0.85)
            try:
                after, _, after_w, after_h = self._capture_client_image(ensure_focus=True)
            except Exception as exc:
                self.log(f"Не удалось проверить нажатие «Получить»: {exc}")
                continue

            if (after_w, after_h) != (client_w, client_h):
                last_ratio = 0.0
                continue

            last_ratio = visual_change_ratio(before, after, region)
            try:
                after.crop(region).save(os.path.join(debug_dir, "debug_reward_after.png"))
                ImageChops.difference(before.crop(region), after.crop(region)).save(
                    os.path.join(debug_dir, "debug_reward_diff.png")
                )
            except Exception as exc:
                logging.getLogger(__name__).debug(
                    "Could not save reward-image difference (%s): %s",
                    type(exc).__name__, exc, exc_info=True,
                )

            if last_ratio >= 0.05:
                self.log(
                    f"Получение награды подтверждено: контрольная область изменилась "
                    f"на {last_ratio:.1%} после попытки {attempt}."
                )
                return True

            self.log(
                f"После попытки {attempt} кнопка «Получить» визуально не изменилась "
                f"({last_ratio:.1%}); проверю повторное нажатие."
            )
            if self._clock() >= deadline and attempt < max_attempts:
                self.log("Время проверки награды истекло.")
                break

        if self.stop_event.is_set():
            return False
        self.worker_error = (
            "НАГРАДА НЕ ПОДТВЕРЖДЕНА",
            "После трёх нажатий кнопка «Получить» не изменилась. Следующий цикл не запускаю.",
        )
        self.set_status(*self.worker_error)
        self.log(
            f"Переход после награды не подтверждён после {max_attempts} нажатий: "
            f"изменение контрольной области {last_ratio:.1%}. Новый магазин не открываю."
        )
        self.log(f"Диагностика кнопки: {os.path.join(debug_dir, 'debug_reward_before.png')}")
        self.log(f"Диагностика кнопки: {os.path.join(debug_dir, 'debug_reward_target.png')}")
        self.log(f"Диагностика кнопки: {os.path.join(debug_dir, 'debug_reward_after.png')}")
        self.stop_event.set()
        return False

    def _worker_entry(self):
        """Run the worker and notify the frontend after its final state is set."""
        try:
            self._worker()
        finally:
            self._on_worker_finished()

    def _worker(self):
        self._hammer_debug_saved = False
        try:
            hwnd = self._get_game_hwnd()
            _, _, _, client_w, client_h = self._client_geometry()
            if not is_supported_aspect_ratio(client_w, client_h):
                detail = (
                    f"Требуется клиентская область 16:9 (допуск ±{ASPECT_RATIO_TOLERANCE:.0%}). "
                    f"Фактический размер: {client_w}×{client_h}."
                )
                self.set_status("НЕПОДДЕРЖИВАЕМАЯ ГЕОМЕТРИЯ", detail)
                self.log(f"Автоматизация не запущена: {detail}")
                return

            self._bring_game_to_front()
            self.log(f"Окно подключено: HWND={hwnd}, область {client_w}×{client_h}.")

            energy_ocr_failures = 0
            while not self.stop_event.is_set():
                if self.pause_event.is_set():
                    self.set_status("ПАУЗА", "Ожидаю продолжения автоматизации")
                    while self.pause_event.is_set() and not self.stop_event.is_set():
                        if self.pause_scan_requested.is_set():
                            self._perform_pause_scan(
                                include_energy=True,
                                include_income=False,
                                reason="при паузе в меню события",
                            )
                        self._sleep(0.1)
                    continue

                self.set_status(
                    "ПРОВЕРКА ЭНЕРГИИ",
                    "Считываю энергию дважды перед началом нового цикла",
                )
                energy_scan = self._scan_game_state(
                    include_income=False, reason="перед новым циклом"
                )
                if energy_scan is None:
                    if self.stop_event.is_set():
                        break
                    energy_ocr_failures += 1
                    debug_path = self.last_ocr_debug_path
                    self.log(
                        f"Не удалось подтвердить энергию: {self.last_scan_error}. "
                        f"Попытка {energy_ocr_failures}/{MAX_ENERGY_OCR_FAILURES}."
                    )
                    if debug_path:
                        self.log(f"Снимок области OCR: {debug_path}")
                    if energy_ocr_failures >= MAX_ENERGY_OCR_FAILURES:
                        self.set_status(
                            "ОШИБКА OCR ЭНЕРГИИ",
                            "Энергия не подтверждена двумя снимками. Новых кликов не будет.",
                        )
                        self.log("Автоматизация остановлена без кликов: энергия не подтверждена.")
                        return
                    if not self._wait(ENERGY_RETRY_INTERVAL, resume_scan="energy"):
                        break
                    continue

                energy = energy_scan["energy"]
                energy_max = energy_scan["energy_max"]
                energy_ocr_failures = 0
                # Never reuse the previous cycle's income read as the new
                # challenge baseline. The new screen must be scanned again.
                self.last_resume_scan = None
                self.log(f"Запас энергии перед циклом: {energy}/{energy_max}.")
                if not has_energy_to_start(energy):
                    self.log("Энергия закончилась (0). Следующий цикл не запускаю.")
                    self.set_status("ЭНЕРГИЯ ЗАКОНЧИЛАСЬ", f"Осталось {energy}. Новые циклы остановлены.")
                    return

                self.set_status("ОТКРЫВАЮ МАГАЗИН", "Открываю магазин события")
                if not self._click("Магазин"):
                    if self.worker_error is not None or self.stop_event.is_set():
                        break
                self.game_screen_context = "owner_selection"
                if not self._wait(SHOP_SETTLE_SECONDS, resume_scan="income"):
                    break

                # Save a fresh target overlay before OCR can abort this cycle.
                self._save_hammer_target_debug()

                self.set_status(
                    "СИНХРОНИЗАЦИЯ ДОХОДА",
                    "Перед молотком подтверждаю целевой доход двумя снимками",
                )
                opening_scan = self.last_resume_scan
                self.last_resume_scan = None
                if opening_scan is None or opening_scan.get("income") is None:
                    opening_scan = self._scan_game_state(
                        include_energy=False,
                        include_income=True,
                        reason="после открытия магазина",
                    )
                self.rescan_requested.clear()
                self.pause_scan_requested.clear()
                if opening_scan is None:
                    self.worker_error = (
                        "ОШИБКА СИНХРОНИЗАЦИИ",
                        self.last_scan_error or "Не удалось подтвердить доход",
                    )
                    self.set_status(*self.worker_error)
                    self.log("Молоток не нажимаю: начальные значения не подтверждены.")
                    return

                # Use the paired scan as the baseline. If the threshold is
                # already reached, proceed to the reward screen without more clicks.
                active_income_target = opening_scan["income_max"]
                current_at_open = opening_scan["income"]
                self.set_metric("income", f"{current_at_open:,} / {active_income_target:,}")
                self.log(
                    f"Начальный доход подтверждён: "
                    f"{current_at_open}/{active_income_target}. Энергия уже проверена в меню события."
                )
                last_ocr = self._clock()
                last_seen = self._clock()
                last_income_value = current_at_open
                reached = current_at_open >= active_income_target
                precision_mode = should_enter_precision_mode(
                    current_at_open, active_income_target
                )
                if reached:
                    self.log("Целевой доход уже достигнут. Дополнительные клики не нужны.")
                self.set_status("ФАРМ ДОХОДА", f"Набираю доход до {active_income_target}")
                if not reached:
                    self.log("Магазин открыт. Начинаю нажимать молоток.")
                income_thread: threading.Thread | None = None
                income_result: dict[str, Any] | None = None

                def read_income_background(
                    target: int,
                    minimum_current: int,
                    output: dict[str, Any],
                ) -> None:
                    started = self._perf_counter()
                    try:
                        output["result"] = self.read_income(
                            expected_max=target,
                            minimum_current=minimum_current,
                        )
                    except Exception as exc:
                        # Transfer the worker exception to the main loop, which formats the OCR failure.
                        output["error"] = exc
                    finally:
                        output["elapsed_ms"] = (self._perf_counter() - started) * 1000

                while not self.stop_event.is_set() and not reached:
                    while self.pause_event.is_set() and not self.stop_event.is_set():
                        self.set_status("ПАУЗА", "Фарм приостановлен. Сверяю только доход.")
                        if self.pause_scan_requested.is_set():
                            if income_thread is not None and income_thread.is_alive():
                                while income_thread.is_alive() and not self.stop_event.is_set():
                                    income_thread.join(timeout=0.1)
                            if income_thread is not None and not income_thread.is_alive():
                                self.active_income_ocr_thread = None
                            self._perform_pause_scan(
                                include_energy=False,
                                include_income=True,
                                reason="при паузе во время фарма",
                            )
                        self._sleep(0.1)
                    if self.stop_event.is_set():
                        break

                    if self.rescan_requested.is_set():
                        # Wait for the previous OCR worker before taking a fresh
                        # income-only pair after resume.
                        if income_thread is not None and income_thread.is_alive():
                            while income_thread.is_alive() and not self.stop_event.is_set():
                                income_thread.join(timeout=0.1)
                        if income_thread is not None and not income_thread.is_alive():
                            self.active_income_ocr_thread = None
                        if self.stop_event.is_set():
                            break
                        income_thread = None
                        income_result = None
                        self.rescan_requested.clear()
                        self.pause_scan_requested.clear()
                        self.last_resume_scan = None
                        self.set_status(
                            "ПОВТОРНЫЙ СКАН ДОХОДА",
                            "После паузы подтверждаю доход. Энергию на игровом экране не читаю.",
                        )
                        resume_scan_result = self._scan_game_state(
                            include_energy=False,
                            include_income=True,
                            reason="после паузы во время фарма",
                        )
                        if resume_scan_result is None:
                            self.worker_error = (
                                "ОШИБКА СИНХРОНИЗАЦИИ",
                                self.last_scan_error or "Не удалось повторно прочитать доход",
                            )
                            self.set_status(*self.worker_error)
                            self.stop_event.set()
                            return
                        self.last_resume_scan = resume_scan_result
                        active_income_target = resume_scan_result["income_max"]
                        last_income_value = resume_scan_result["income"]
                        last_seen = self._clock()
                        last_ocr = last_seen
                        precision_mode = should_enter_precision_mode(
                            last_income_value, active_income_target
                        )
                        if last_income_value >= active_income_target:
                            reached = True
                            self.log(
                                f"После паузы подтверждена цель: "
                                f"{last_income_value}/{active_income_target}."
                            )
                            break

                    if self.stop_event.is_set():
                        break

                    # Consume finished OCR BEFORE sending the next hammer input.
                    # This prevents a queued click after the goal is detected.
                    if (
                        income_thread is not None
                        and not income_thread.is_alive()
                        and income_result is not None
                        and ("result" in income_result or "error" in income_result)
                    ):
                        ocr_duration_ms = income_result.get("elapsed_ms", 0.0)
                        if ocr_duration_ms >= 750:
                            self.log(f"Распознавание дохода заняло {ocr_duration_ms:.0f} мс.")
                        if "error" in income_result:
                            current, maximum = None, None
                            raw = f"OCR error: {income_result['error']}"
                        else:
                            current, maximum, raw = income_result["result"]

                        income_thread = None
                        self.active_income_ocr_thread = None
                        income_result = None
                        now = self._clock()

                        if current is not None and maximum is not None:
                            last_income_value = current
                            last_seen = now
                            if active_income_target != maximum:
                                active_income_target = maximum
                                self.log(f"Определён целевой доход текущего уровня: {maximum}.")
                            self.set_stage(f"Накопление целевого дохода: {maximum}")

                            if current >= active_income_target:
                                self.log(
                                    f"Порог распознан: {current}/{active_income_target}. "
                                    "Молоток остановлен; подтверждаю цель двумя свежими кадрами."
                                )
                                self.set_status(
                                    "ПОДТВЕРЖДЕНИЕ ЦЕЛИ",
                                    f"Проверяю {current}/{active_income_target} без дополнительных ударов",
                                )
                                final_scan = self._scan_game_state(
                                    include_energy=False,
                                    include_income=True,
                                    reason="финальное подтверждение целевого дохода",
                                    attempts=2,
                                )
                                if final_scan is None:
                                    if self.stop_event.is_set():
                                        break
                                    self.worker_error = (
                                        "ОШИБКА ПОДТВЕРЖДЕНИЯ ДОХОДА",
                                        self.last_scan_error or "Не удалось подтвердить достижение цели",
                                    )
                                    self.set_status(*self.worker_error)
                                    self.stop_event.set()
                                    return

                                active_income_target = final_scan["income_max"]
                                last_income_value = final_scan["income"]
                                last_seen = self._clock()
                                last_ocr = last_seen
                                if last_income_value >= active_income_target:
                                    reached = True
                                    self.log(
                                        f"Целевой доход подтверждён без дополнительных ударов: "
                                        f"{last_income_value}/{active_income_target}."
                                    )
                                    break

                                precision_mode = True
                                self.log(
                                    f"Финальная проверка показала {last_income_value}/"
                                    f"{active_income_target}; продолжаю по одному удару с OCR после каждого."
                                )
                            else:
                                precision_mode = precision_mode or should_enter_precision_mode(
                                    current, active_income_target
                                )
                        elif now - last_seen > 15:
                            self.log(
                                f"Распознавание дохода не работает более 15 секунд. "
                                f"Последний результат: {raw!r}."
                            )
                            self.set_status(
                                "ОШИБКА РАСПОЗНАВАНИЯ",
                                "Значение дохода не читается. Проверь debug_income_capture.png.",
                            )
                            return

                    if reached or self.stop_event.is_set():
                        break

                    # Near the target, don't click while OCR is running. Each
                    # completed read permits exactly one new hammer press.
                    if precision_mode and income_thread is not None:
                        self._sleep(0.05)
                        continue

                    clicked = self._click("Молоток")
                    if not clicked:
                        if self.stop_event.is_set():
                            break
                        if self.rescan_requested.is_set():
                            continue
                        break
                    now = self._clock()

                    if precision_mode:
                        income_result = {}
                        income_thread = threading.Thread(
                            target=read_income_background,
                            args=(active_income_target, last_income_value, income_result),
                            daemon=True,
                            name="HHT-Income-OCR-Precision",
                        )
                        income_thread.start()
                        self.active_income_ocr_thread = income_thread
                        last_ocr = now
                        continue

                    if income_thread is None and now - last_ocr >= OCR_INTERVAL:
                        income_result = {}
                        income_thread = threading.Thread(
                            target=read_income_background,
                            args=(active_income_target, last_income_value, income_result),
                            daemon=True,
                            name="HHT-Income-OCR",
                        )
                        income_thread.start()
                        self.active_income_ocr_thread = income_thread
                        last_ocr = now

                    if not self._wait(CLICK_INTERVAL, resume_scan="income"):
                        break

                if self.stop_event.is_set() or not reached:
                    break

                self.set_status("ЗАВЕРШАЮ ИСПЫТАНИЕ", "Нажимаю Esc и ожидаю экран награды")
                self._bring_game_to_front()
                # Ignore this synthetic Escape in the global shortcut listener.
                self.ignore_hotkey_until = self._clock() + 0.8
                self._send_input("press", "esc")
                self.game_screen_context = "reward_screen"
                if not self._wait(2.0, resume_scan="none"):
                    break

                self.set_status("ПОЛУЧАЮ НАГРАДУ", "Забираю награду за испытание")
                if not self._confirm_reward_claim():
                    if self.worker_error is not None:
                        return
                    break
                if not self._wait(3.0, resume_scan="none"):
                    break

                self.game_screen_context = "outside_event"
                self.cycle_count += 1
                self.set_metric("cycles", str(self.cycle_count))
                self.log(f"Цикл №{self.cycle_count} завершён.")

            if self.worker_error is not None:
                self.set_status(*self.worker_error)
            elif self.stop_event.is_set():
                self.set_status("ОСТАНОВЛЕНО", "Автоматизация остановлена пользователем")
            else:
                self.set_status("ЗАВЕРШЕНО", "Работа завершена")
        except PyAutoGUIFailSafeException:
            self.stop_event.set()
            self.set_status("АВАРИЙНАЯ ОСТАНОВКА", "Сработал аварийный механизм PyAutoGUI")
            self.log("Аварийная остановка: курсор перемещён в левый верхний угол.")
        except Exception as exc:
            self.stop_event.set()
            self.set_status("ОШИБКА", str(exc))
            self.log(f"Ошибка: {type(exc).__name__}: {exc}")

