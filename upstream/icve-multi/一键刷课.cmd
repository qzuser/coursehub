@echo off
chcp 65001 >nul
setlocal
cd /d "%~dp0"
set PYTHONIOENCODING=utf-8
set ICVE_ENCODING=utf-8
set PYTHONUTF8=1

set "PY="
if exist ".venv-icve\Scripts\python.exe" set "PY=.venv-icve\Scripts\python.exe"
if not defined PY if exist "..\.venv-zhs\Scripts\python.exe" set "PY=..\.venv-zhs\Scripts\python.exe"
if not defined PY (
  where python >nul 2>nul && set "PY=python"
)
if not defined PY (
  echo [错误] 找不到 Python，装一个 3.10+ 或把虚拟环境放到本目录。
  pause
  exit /b 2
)

:MENU
cls
echo ==================================================================
echo   智慧职教（ICVE）刷课工具  -  SPOC / MOOC / 资源库
echo ==================================================================
echo   1. 扫码/贴 token 登录   (粘 JWT)
echo   2. 看有哪些课           (list)
echo   3. 开刷（全部课程）      (run -c all)
echo   4. 只演练不真刷          (run -c all --dry-run)
echo   5. 看登录态和上次结果    (status)
echo   6. 环境体检              (doctor)
echo   7. 离线自检              (selftest)
echo   0. 退出
echo ==================================================================
echo   [回车] 直接走 5 (只看状态，不会误开刷)
echo.
set "CH="
set /p "CH=  选一个（0-7）："
if not defined CH set "CH=5"

if "%CH%"=="1" goto LOGIN
if "%CH%"=="2" goto LIST
if "%CH%"=="3" goto RUN
if "%CH%"=="4" goto DRYRUN
if "%CH%"=="5" goto STATUS
if "%CH%"=="6" goto DOCTOR
if "%CH%"=="7" goto SELFTEST
if "%CH%"=="0" exit /b 0
echo   看不懂这个选项：%CH%
pause
goto MENU

:LOGIN
cls
echo   浏览器登录 https://www.icve.com.cn 后，按 F12 → Console，敲：
echo       localStorage.getItem('token')
echo   把带引号的那一整串（JWT，两三个点）粘到这里：
echo.
set "TK="
set /p "TK=  token> "
if defined TK "%PY%" -m app login --token "%TK%"
pause
goto MENU

:LIST
"%PY%" -m app list
pause
goto MENU

:RUN
echo.
set "C="
set /p "C=  课程序号（留空=全部，可写 1,3 或 2-4）："
if not defined C set "C=all"
"%PY%" -m app run -c "%C%"
pause
goto MENU

:DRYRUN
"%PY%" -m app run -c all --dry-run
pause
goto MENU

:STATUS
"%PY%" -m app status
pause
goto MENU

:DOCTOR
"%PY%" -m app doctor
pause
goto MENU

:SELFTEST
"%PY%" -m app selftest
pause
goto MENU