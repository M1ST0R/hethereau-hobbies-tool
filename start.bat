@echo off
setlocal
cd /d "%~dp0"
title Hethereau Hobbies Tool (HHT)

rem Create an isolated environment without requesting administrator privileges.
if not exist ".venv\Scripts\python.exe" (
    py -3 -m venv ".venv"
    if errorlevel 1 (
        echo.
        echo Failed to create the Python virtual environment.
        echo Install Python 3.10 or newer and enable the Python launcher.
        pause
        exit /b 1
    )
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
