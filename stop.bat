@echo off
setlocal enabledelayedexpansion
chcp 65001 >nul

rem Stop the process listening on OSS_PORT (or first arg, default 4122).
rem Server listen config lives in data/oss.db (server_config table); default port is 4122.
rem ASCII-only on purpose: Chinese prompts in "set /p" can break under chcp 65001 on some cmd versions.

cd /d "%~dp0"

if not "%~1"=="" set "OSS_PORT=%~1"
if not defined OSS_PORT set "OSS_PORT=4122"

set "OWNER_PID="
for /f "tokens=5" %%p in ('netstat -ano ^| findstr /R /C:":%OSS_PORT% " ^| findstr "LISTENING"') do if not defined OWNER_PID set "OWNER_PID=%%p"
if not defined OWNER_PID (
    echo Port %OSS_PORT% is not listening.
    pause
    exit /b 0
)

echo Port %OSS_PORT% is held by PID !OWNER_PID!.
set /p CONFIRM=Kill this process? [y/N] 
if /i not "%CONFIRM%"=="y" (
    echo Cancelled.
    pause
    exit /b 0
)

taskkill /PID !OWNER_PID! /F
pause
