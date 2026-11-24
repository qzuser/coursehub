@echo off
chcp 65001 >nul
cd /d "%~dp0"
"..\.venv-zhs\Scripts\python.exe" -m app
if errorlevel 1 pause
