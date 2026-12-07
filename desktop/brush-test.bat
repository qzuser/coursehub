@echo off
chcp 65001 >nul
cd /d "D:\Docker\git clone\coursehub\desktop"
set JAVA_HOME=D:\Java\jdk-21
set PATH=%JAVA_HOME%\bin;%PATH%
title CourseHub 学习通刷课测试
call gradlew.bat distTest --no-daemon --console=plain
echo.
echo === 测试结束，按任意键关闭 ===
pause >nul
