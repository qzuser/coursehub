@echo off
chcp 65001 >nul
cd /d "%~dp0..\.."
echo === 打包 CourseHub ===
"..\.venv-zhs\Scripts\python.exe" -m PyInstaller ^
  --noconfirm --clean --onefile ^
  --name CourseHub ^
  --paths . ^
  --icon tools\pack\app.ico ^
  --collect-submodules app ^
  --collect-submodules zhs ^
  --collect-submodules httpx ^
  --hidden-import app ^
  --hidden-import tkinter ^
  --add-data "app\backend\platforms\chaoxing\resource;resource" ^
  --hidden-import tkinter.ttk ^
  tools\pack\entry.py
if errorlevel 1 pause
echo.
echo === 产物 ===
dir dist\CourseHub.exe
