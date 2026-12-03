@echo off
rem HotelsX version archive launcher.
rem Pure ASCII on purpose: all Chinese output lives in archive.ps1 (UTF-8 with BOM).
rem Usage:
rem   archive.bat                archive the newest target\HotelsX-*.jar
rem   archive.bat -Build         build first, then archive
rem   archive.bat -Force         overwrite when the same version already exists
rem   archive.bat -Destination "D:\Jars\Hotels"
cd /d "%~dp0"

where powershell >nul 2>nul
if errorlevel 1 (
    echo [ERROR] PowerShell not found. Please run manually:
    echo         copy target\HotelsX-*.jar ^<destination^>
    echo.
    pause
    exit /b 1
)

powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0archive.ps1" %*
set "HX_EXIT=%ERRORLEVEL%"

echo.
pause
exit /b %HX_EXIT%
