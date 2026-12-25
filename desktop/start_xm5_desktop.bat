@echo off
setlocal
cd /d "%~dp0"
if /I "%~1"=="--demo" (
    if not exist ".venv\Scripts\python.exe" goto missing
    ".venv\Scripts\python.exe" run_desktop.py serve --hotkeys %*
    exit /b
)
if exist "dist\XM5 Connect\XM5 Connect.exe" (
    start "" "dist\XM5 Connect\XM5 Connect.exe"
    exit /b
)
if not exist ".venv\Scripts\python.exe" goto missing
".venv\Scripts\python.exe" run_window.py %*
exit /b
:missing
echo Install the desktop dependencies first. See desktop\README.md.
pause
exit /b 1
