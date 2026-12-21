@echo off
setlocal EnableExtensions EnableDelayedExpansion

:: ============================================================================
:: HallMaster PC Agent — Protected Uninstaller (Target Hall PCs)
:: Requires BOTH:
::   1. Windows Administrator Elevation (UAC)
::   2. Saved HallMaster Admin PIN verification
:: ============================================================================

:: 1. Ensure Administrator elevation (UAC)
net session >nul 2>&1
if %errorlevel% neq 0 (
    echo Requesting Administrator privileges ^(UAC^)...
    powershell -NoProfile -ExecutionPolicy Bypass -Command "Start-Process -FilePath '%~f0' -Verb RunAs"
    exit /b %errorlevel%
)

set "INSTALL_DIR=C:\Program Files\HallMaster"
set "DATA_DIR=C:\ProgramData\HallMaster"
set "SVC_EXE=%INSTALL_DIR%\HallMasterService.exe"

echo ==============================================================
echo   HallMaster Smart Hall PC Agent — Protected Uninstall
echo ==============================================================
echo.

:: 2. Verify saved Admin PIN before making ANY changes
if exist "%DATA_DIR%\config.json" (
    if not exist "%SVC_EXE%" (
        echo [ERROR] HallMasterService.exe missing while config exists. Cannot verify Admin PIN.
        pause
        exit /b 1
    )
    powershell -NoProfile -ExecutionPolicy Bypass -Command ^
      "$ErrorActionPreference='Stop';" ^
      "$sec = Read-Host 'Enter HallMaster Admin PIN to authorize uninstall' -AsSecureString;" ^
      "$plain = [Runtime.InteropServices.Marshal]::PtrToStringAuto([Runtime.InteropServices.Marshal]::SecureStringToBSTR($sec));" ^
      "$env:HALLMASTER_VERIFY_ADMIN_PIN = $plain;" ^
      "& 'C:\Program Files\HallMaster\HallMasterService.exe' --verify-admin-pin;" ^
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
echo [1/5] Removing All-Users HallMasterTray autostart and stopping tray processes...
reg delete "HKLM\SOFTWARE\Microsoft\Windows\CurrentVersion\Run" /v "HallMasterTray" /f >nul 2>&1
taskkill /F /IM HallMasterTray.exe >nul 2>&1

echo [2/5] Disabling service recovery and stopping HallMasterService...
sc failure HallMasterService reset= 0 actions= "" >nul 2>&1
sc stop HallMasterService >nul 2>&1
timeout /t 2 /nobreak >nul

echo [3/5] Removing HallMasterService registration...
if exist "%SVC_EXE%" "%SVC_EXE%" remove >nul 2>&1
sc delete HallMasterService >nul 2>&1
timeout /t 1 /nobreak >nul

echo [4/5] Removing Windows Firewall rules...
netsh advfirewall firewall delete rule name="HallMaster PC Agent (TCP 8765)" >nul 2>&1
netsh advfirewall firewall delete rule name="HallMaster Discovery (UDP 8766)" >nul 2>&1

echo [5/5] Removing "%INSTALL_DIR%" and "%DATA_DIR%"...
if exist "%INSTALL_DIR%" rmdir /S /Q "%INSTALL_DIR%"
if exist "%DATA_DIR%" rmdir /S /Q "%DATA_DIR%"

echo.
echo ==============================================================
echo   HallMaster PC Agent has been completely uninstalled.
echo ==============================================================
pause
exit /b 0
