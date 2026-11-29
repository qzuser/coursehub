@echo off
chcp 65001 >nul
cd /d "%~dp0"
title CourseHub Web · 刷课中枢

echo ============================================
echo   CourseHub Web · 刷课中枢
echo ============================================
echo.

where java >nul 2>&1
if errorlevel 1 (
    echo [错误] 未找到 Java，请先安装 JDK 21 并加入 PATH
    pause
    exit /b 1
)

java -version 2>&1 | findstr /i "version" >nul
if errorlevel 1 (
    echo [错误] Java 不可用
    pause
    exit /b 1
)

echo 正在启动服务...
echo 启动后浏览器打开：http://localhost:8090
echo 关闭此窗口即停止服务
echo.

call gradlew.bat runWeb --no-daemon --console=plain

echo.
echo 服务已停止
pause
