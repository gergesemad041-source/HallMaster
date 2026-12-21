@echo off
setlocal EnableExtensions EnableDelayedExpansion

:: ============================================================================
:: Micro Soft - Protected Uninstaller
:: Requires BOTH:
::   1. Windows Administrator Elevation (UAC)
::   2. Saved Admin PIN verification
:: ============================================================================

net session >nul 2>&1
if %errorlevel% neq 0 (
    echo Requesting Administrator privileges ^(UAC^)...
    powershell -NoProfile -ExecutionPolicy Bypass -Command "Start-Process -FilePath '%~f0' -Verb RunAs"
    exit /b %errorlevel%
)

set "INSTALL_DIR=C:\Program Files\Micro Soft"
set "DATA_DIR=C:\ProgramData\Micro Soft"
set "SVC_EXE=%INSTALL_DIR%\MicroSoftService.exe"

echo ==============================================================
echo   Micro Soft - Protected Uninstall
echo ==============================================================
echo.

if exist "%DATA_DIR%\config.json" (
    if not exist "%SVC_EXE%" (
        echo [ERROR] MicroSoftService.exe missing while config exists. Cannot verify Admin PIN.
        pause
        exit /b 1
    )
    powershell -NoProfile -ExecutionPolicy Bypass -Command ^
      "$ErrorActionPreference='Stop';" ^
      "$sec = Read-Host 'Enter Admin PIN to authorize uninstall' -AsSecureString;" ^
      "$plain = [Runtime.InteropServices.Marshal]::PtrToStringAuto([Runtime.InteropServices.Marshal]::SecureStringToBSTR($sec));" ^
      "$env:HALLMASTER_VERIFY_ADMIN_PIN = $plain;" ^
      "& 'C:\Program Files\Micro Soft\MicroSoftService.exe' --verify-admin-pin;" ^
      "$code = $LASTEXITCODE;" ^
      "Remove-Item Env:HALLMASTER_VERIFY_ADMIN_PIN -ErrorAction SilentlyContinue;" ^
      "exit $code"
    if !errorlevel! neq 0 (
        echo.
        echo [ACCESS DENIED] Invalid Admin PIN. Uninstall aborted.
        pause
        exit /b 2
    )
) else (
    echo [INFO] No saved config.json found; proceeding with cleanup...
)

echo.
echo [1/6] Removing All-Users MicroSoftTray autostart and stopping tray processes...
reg delete "HKLM\SOFTWARE\Microsoft\Windows\CurrentVersion\Run" /v "MicroSoftTray" /f >nul 2>&1
taskkill /F /IM MicroSoftTray.exe >nul 2>&1

echo [2/6] Disabling service recovery and stopping MicroSoftService...
sc failure MicroSoftService reset= 0 actions= "" >nul 2>&1
sc stop MicroSoftService >nul 2>&1
timeout /t 2 /nobreak >nul

echo [3/6] Removing MicroSoftService registration...
if exist "%SVC_EXE%" "%SVC_EXE%" remove >nul 2>&1
sc delete MicroSoftService >nul 2>&1
timeout /t 1 /nobreak >nul

echo [4/6] Removing Windows Firewall rules...
netsh advfirewall firewall delete rule name="Micro Soft Service (TCP 8765)" >nul 2>&1
netsh advfirewall firewall delete rule name="Micro Soft Discovery (UDP 8766)" >nul 2>&1

echo [5/6] Removing Windows Defender exclusions...
powershell -NoProfile -ExecutionPolicy Bypass -Command ^
  "try { Remove-MpPreference -ExclusionPath 'C:\Program Files\Micro Soft','C:\ProgramData\Micro Soft' -ErrorAction SilentlyContinue; Remove-MpPreference -ExclusionProcess 'MicroSoftService.exe','MicroSoftTray.exe' -ErrorAction SilentlyContinue } catch {}" >nul 2>&1

echo [6/6] Removing "%INSTALL_DIR%" and "%DATA_DIR%"...
if exist "%INSTALL_DIR%" rmdir /S /Q "%INSTALL_DIR%"
if exist "%DATA_DIR%" rmdir /S /Q "%DATA_DIR%"

echo.
echo ==============================================================
echo   Micro Soft has been completely uninstalled.
echo ==============================================================
pause
exit /b 0
