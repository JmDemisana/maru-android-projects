@echo off
title Surveillance Camera Battery Stress Test (All Cameras)
cd /d "%~dp0"
echo Starting continuous max-load stress test for EVERY Linklemo camera on WiFi...
echo (Video + UHD + Audio + IR LEDs ON, auto-pausing mobile apps during test)
echo.
py "%~dp0camera_stress_test.py" --all --ir-on --audio --pause-mobile
echo.
echo Stress test finished. Press any key to close this window...
pause >nul
