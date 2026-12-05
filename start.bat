@echo off
setlocal
cd /d "%~dp0"
title Hethereau Hobbies Tool (HHT)

rem Check the supported Python version before creating or using the virtual environment.
py -3 -c "import sys; sys.exit(0 if sys.version_info >= (3, 10) else 1)"
if errorlevel 1 (
    echo.
    echo Python 3.10 or newer is required. Install it and enable the Python launcher.
    pause
    exit /b 1
)

rem Create an isolated environment without requesting administrator privileges.
if not exist ".venv\Scripts\python.exe" (
    py -3 -m venv ".venv"
    if errorlevel 1 (
        echo.
        echo Failed to create the Python virtual environment.
        pause
        exit /b 1
    )
)

".venv\Scripts\python.exe" -c "import sys; sys.exit(0 if sys.version_info >= (3, 10) else 1)"
if errorlevel 1 (
    echo.
    echo The existing .venv uses an unsupported Python version. Delete .venv and rerun start.bat.
    pause
    exit /b 1
)

where tesseract >nul 2>nul
if errorlevel 1 (
    echo.
    echo Tesseract OCR was not found on PATH.
    echo Install Tesseract 5 with the English and Russian language data, then reopen this terminal.
    pause
    exit /b 1
)

".venv\Scripts\python.exe" -m pip install --upgrade pip
if errorlevel 1 (
    echo.
    echo Failed to upgrade pip in the virtual environment.
    pause
    exit /b 1
)

".venv\Scripts\python.exe" -m pip install -r requirements.txt
if errorlevel 1 (
    echo.
    echo Failed to install Python dependencies in .venv.
    pause
    exit /b 1
)

rem The application requests UAC elevation only when it starts.
".venv\Scripts\python.exe" hht_qt_main.py
if errorlevel 1 pause
