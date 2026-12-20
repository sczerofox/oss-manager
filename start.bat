@echo off
setlocal enabledelayedexpansion
chcp 65001 >nul

rem ============================================================
rem  oss-manager 启动脚本
rem  - 数据根 = 本脚本所在目录（jar 与脚本放一起）
rem  - 首次启动由 jar 自动创建 config/ data/ log/ repository/ temp/ trash/
rem    以及六个默认 JSON、固定测试数据（用户 lazy / 桶 pet / 项目 images）
rem ============================================================

cd /d "%~dp0"

set "ROOT=%~dp0"
if "%ROOT:~-1%"=="\" set "ROOT=%ROOT:~0,-1%"
if "%ROOT%"=="" set "ROOT=%CD%"

set "JAR="
for %%f in ("%ROOT%\oss-manager-*.jar") do (
    if not defined JAR set "JAR=%%~ff"
)
if not defined JAR (
    for %%f in ("%ROOT%\target\oss-manager-*.jar") do (
        if not defined JAR set "JAR=%%~ff"
    )
)

if not defined JAR (
    echo [错误] 没有找到 oss-manager-*.jar。
    echo        请先执行: mvnw.cmd -DskipTests package
    echo        然后把 jar 放到本脚本同一目录。
    pause
    exit /b 1
)

where java >nul 2>nul
if errorlevel 1 (
    echo [错误] 没有找到 java，请安装 JDK 17 或以上并加入 PATH。
    pause
    exit /b 1
)

rem 监听地址/端口来自 config\server.json；显式设置 OSS_PORT 时只覆盖端口
set "SERVER_ENABLED=true"
set "CONFIG_HOST=localhost"
set "CONFIG_PORT=4122"
for /f "tokens=1,2,3" %%a in ('powershell -NoProfile -Command "try { $p=Join-Path (Get-Location) 'config\server.json'; if (Test-Path $p) { $c=ConvertFrom-Json ([System.IO.File]::ReadAllText($p)); if ($c.enabled -eq $false) { 'false - -' } else { $h=if ($c.host) { $c.host } else { 'localhost' }; $n=if ($c.port) { $c.port } else { 4122 }; 'true ' + $h + ' ' + $n } } } catch { }"') do (
    set "SERVER_ENABLED=%%a"
    set "CONFIG_HOST=%%b"
    set "CONFIG_PORT=%%c"
)
if "%SERVER_ENABLED%"=="false" goto :skip_port_check

set "START_PORT=%CONFIG_PORT%"
if defined OSS_PORT set "START_PORT=%OSS_PORT%"

rem 端口占用检查：服务已在运行时不再重复启动
netstat -ano | findstr /R /C:":%START_PORT% " | findstr "LISTENING" >nul
if not errorlevel 1 (
    set "OWNER_PID="
    for /f "tokens=5" %%p in ('netstat -ano ^| findstr /R /C:":%START_PORT% " ^| findstr "LISTENING"') do if not defined OWNER_PID set "OWNER_PID=%%p"
    echo.
    echo [提示] 端口 %START_PORT% 已被占用，PID=!OWNER_PID!。
    echo        如果服务已经在运行，直接访问 http://localhost:%START_PORT%/api/system/ping
    echo        需要重启：先执行 stop.bat，再执行 start.bat。
    echo.
    pause
    exit /b 1
)
:skip_port_check

echo.
echo   oss-manager 启动
echo   jar     : %JAR%
echo   数据根  : %ROOT%
if "%SERVER_ENABLED%"=="false" (
    echo   监听    : 已关闭（config\server.json enabled=false）
) else (
    echo   监听    : %CONFIG_HOST%:%START_PORT%
)
echo   日志    : %ROOT%\log\oss.log（错误：error.log）
echo.

set "OSS_ROOT=%ROOT%"
java -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 -jar "%JAR%" --oss.root="%ROOT%"
set "EXIT_CODE=%ERRORLEVEL%"

echo.
echo oss-manager 已退出，退出码 %EXIT_CODE%。
pause
exit /b %EXIT_CODE%
