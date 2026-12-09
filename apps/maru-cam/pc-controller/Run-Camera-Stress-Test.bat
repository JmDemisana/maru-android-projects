@echo off
title Feed Command Line
cd /d "%~dp0"
echo Feed Command Line - Continuous Nonstop Camera Stress Stream
echo Scanning for every Linklemo camera on WiFi and streaming nonstop until closed...
echo.
py "%~dp0camera_stress_test.py" --all --ir-on --audio --pause-mobile --dead-timeout 0
echo.
echo Stopped. Press any key to close...
pause >nul
