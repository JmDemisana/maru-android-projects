@echo off
title Maru Cam PC Control Hub
start "" "http://127.0.0.1:8089/"
py "%~dp0maru_cam_pc.py" 8089
