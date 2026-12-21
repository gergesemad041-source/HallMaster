@echo off
setlocal EnableExtensions EnableDelayedExpansion

:: ============================================================================
:: HallMaster PC Agent — Production Installer (Target Hall PCs)
:: Installs to:
::   Binaries : C:\Program Files\HallMaster
::   Config   : C:\ProgramData\HallMaster\config.json
:: ============================================================================

:: 1. Ensure Administrator elevation (UAC)
net session >nul 2>&1
if %errorlevel% neq 0 (
    echo Requesting Administrator privileges ^(UAC^)...
    powershell -NoProfile -ExecutionPolicy Bypass -Command "Start-Process -FilePath '%~f0' -Verb RunAs"
    exit /b %errorlevel%
)

set "SRC_DIR=%~dp0"
set "INSTALL_DIR=C:\Program Files\HallMaster"
set "DATA_DIR=C:\ProgramData\HallMaster"
set "LOG_DIR=%DATA_DIR%\logs"

if not exist "%SRC_DIR%HallMasterService.exe" (
    if exist "%SRC_DIR%dist\HallMasterService.exe" (
        set "SRC_DIR=%SRC_DIR%dist\"
    ) else (
        echo [ERROR] HallMasterService.exe not found next to install.bat or in dist\.
        echo Build the executables first with build_exe.ps1.
        pause
        exit /b 1
    )
)

if not exist "%SRC_DIR%HallMasterTray.exe" (
    echo [ERROR] HallMasterTray.exe not found in "%SRC_DIR%".
    pause
    exit /b 1
)

echo ==============================================================
echo   HallMaster Smart Hall PC Agent — Production Installation
echo ==============================================================
echo.

:: 2. Stop existing instances cleanly if upgrading
echo [1/7] Stopping any previous HallMaster instances...
taskkill /F /IM HallMasterTray.exe >nul 2>&1
sc stop HallMasterService >nul 2>&1
timeout /t 2 /nobreak >nul

:: 3. Copy binaries to C:\Program Files\HallMaster
echo [2/7] Installing binaries to "%INSTALL_DIR%"...
if not exist "%INSTALL_DIR%" mkdir "%INSTALL_DIR%"
if not exist "%DATA_DIR%" mkdir "%DATA_DIR%"
if not exist "%LOG_DIR%" mkdir "%LOG_DIR%"

copy /Y "%SRC_DIR%HallMasterService.exe" "%INSTALL_DIR%\HallMasterService.exe" >nul || goto :fail
copy /Y "%SRC_DIR%HallMasterTray.exe" "%INSTALL_DIR%\HallMasterTray.exe" >nul || goto :fail
copy /Y "%~f0" "%INSTALL_DIR%\install.bat" >nul 2>&1
if exist "%~dp0uninstall.bat" copy /Y "%~dp0uninstall.bat" "%INSTALL_DIR%\uninstall.bat" >nul 2>&1
if exist "%SRC_DIR%uninstall.bat" copy /Y "%SRC_DIR%uninstall.bat" "%INSTALL_DIR%\uninstall.bat" >nul 2>&1

:: 4. Prompt Admin ONCE for Display Name, Admin PIN, and Connection PIN (masked input)
echo.
echo [3/7] Security Setup ^(PINs are stored strictly as salted SHA-256 hashes^):
powershell -NoProfile -ExecutionPolicy Bypass -Command ^
  "$ErrorActionPreference='Stop';" ^
  "$name = Read-Host 'PC Display Name (press Enter for default hostname)';" ^
  "do {" ^
  "  $a1 = Read-Host 'Set Admin PIN (min 4 chars, required for Settings/Exit/Uninstall)' -AsSecureString;" ^
  "  $a2 = Read-Host 'Confirm Admin PIN' -AsSecureString;" ^
  "  $pa1 = [Runtime.InteropServices.Marshal]::PtrToStringAuto([Runtime.InteropServices.Marshal]::SecureStringToBSTR($a1));" ^
  "  $pa2 = [Runtime.InteropServices.Marshal]::PtrToStringAuto([Runtime.InteropServices.Marshal]::SecureStringToBSTR($a2));" ^
  "  if ($pa1.Length -lt 4) { Write-Host 'Admin PIN must be at least 4 characters.' -ForegroundColor Yellow; continue }" ^
  "  if ($pa1 -ne $pa2) { Write-Host 'Admin PINs do not match. Try again.' -ForegroundColor Red; continue }" ^
  "  break" ^
  "} while ($true);" ^
  "do {" ^
  "  $c1 = Read-Host 'Set Connection PIN (min 4 chars, required by Android App)' -AsSecureString;" ^
  "  $c2 = Read-Host 'Confirm Connection PIN' -AsSecureString;" ^
  "  $pc1 = [Runtime.InteropServices.Marshal]::PtrToStringAuto([Runtime.InteropServices.Marshal]::SecureStringToBSTR($c1));" ^
  "  $pc2 = [Runtime.InteropServices.Marshal]::PtrToStringAuto([Runtime.InteropServices.Marshal]::SecureStringToBSTR($c2));" ^
  "  if ($pc1.Length -lt 4) { Write-Host 'Connection PIN must be at least 4 characters.' -ForegroundColor Yellow; continue }" ^
  "  if ($pc1 -ne $pc2) { Write-Host 'Connection PINs do not match. Try again.' -ForegroundColor Red; continue }" ^
  "  break" ^
  "} while ($true);" ^
  "$env:HALLMASTER_INIT_ADMIN_PIN = $pa1;" ^
  "$env:HALLMASTER_INIT_CONN_PIN = $pc1;" ^
  "$cliArgs = @('--init-config');" ^
  "if ($name.Trim()) { $cliArgs += @('--display-name', $name.Trim()) };" ^
  "& 'C:\Program Files\HallMaster\HallMasterService.exe' @cliArgs;" ^
  "$code = $LASTEXITCODE;" ^
  "Remove-Item Env:HALLMASTER_INIT_ADMIN_PIN -ErrorAction SilentlyContinue;" ^
  "Remove-Item Env:HALLMASTER_INIT_CONN_PIN -ErrorAction SilentlyContinue;" ^
  "exit $code"
if %errorlevel% neq 0 goto :fail

:: 5. Lock folder permissions via icacls (Read-Only for Standard Users, Full Control only for SYSTEM & Administrators)
echo [4/7] Applying tamper-protection ACLs via icacls...
icacls "%INSTALL_DIR%" /inheritance:r /grant:r "SYSTEM:(OI)(CI)F" "Administrators:(OI)(CI)F" "Users:(OI)(CI)RX" >nul || goto :fail
icacls "%DATA_DIR%" /inheritance:r /grant:r "SYSTEM:(OI)(CI)F" "Administrators:(OI)(CI)F" "Users:(OI)(CI)R" >nul || goto :fail
icacls "%LOG_DIR%" /inheritance:r /grant:r "SYSTEM:(OI)(CI)F" "Administrators:(OI)(CI)F" "Users:(OI)(CI)R" >nul || goto :fail

:: 6. Configure Windows Firewall rules for LAN control (TCP 8765) and UDP Discovery (UDP 8766)
echo [5/7] Configuring Windows Firewall rules...
netsh advfirewall firewall delete rule name="HallMaster PC Agent (TCP 8765)" >nul 2>&1
netsh advfirewall firewall delete rule name="HallMaster Discovery (UDP 8766)" >nul 2>&1
netsh advfirewall firewall add rule name="HallMaster PC Agent (TCP 8765)" dir=in action=allow protocol=TCP localport=8765 profile=any >nul
netsh advfirewall firewall add rule name="HallMaster Discovery (UDP 8766)" dir=in action=allow protocol=UDP localport=8766 profile=any >nul

:: 7. Register and start HallMasterService (LocalSystem, Automatic, Auto-Recovery)
echo [6/7] Registering HallMasterService with automatic crash recovery...
"%INSTALL_DIR%\HallMasterService.exe" --startup auto install >nul 2>&1
if %errorlevel% neq 0 (
    "%INSTALL_DIR%\HallMasterService.exe" --startup auto update >nul 2>&1
)
sc config HallMasterService start= auto obj= LocalSystem >nul
sc failure HallMasterService reset= 0 actions= restart/5000/restart/5000/restart/5000 >nul
sc failureflag HallMasterService 1 >nul
sc start HallMasterService >nul || (
    echo [WARNING] Service start returned non-zero; checking status...
    sc query HallMasterService
)

:: 8. Register HallMasterTray for All Users via HKLM Run
echo [7/7] Registering HallMasterTray for All Users autostart...
reg add "HKLM\SOFTWARE\Microsoft\Windows\CurrentVersion\Run" /v "HallMasterTray" /t REG_SZ /d "\"%INSTALL_DIR%\HallMasterTray.exe\"" /f >nul || goto :fail
start "" "%INSTALL_DIR%\HallMasterTray.exe"

echo.
echo ==============================================================
echo   HallMaster PC Agent installed and running successfully!
echo   - Service : HallMasterService (Automatic, Auto-Recovery ON)
echo   - Tray    : HallMasterTray (All-Users Autostart ON)
echo   - Ports   : TCP 8765 (LAN/WS), UDP 8766 (Discovery), BT RFCOMM
echo   - Paths   : %INSTALL_DIR% and %DATA_DIR% (icacls protected)
echo ==============================================================
pause
exit /b 0

:fail
echo.
echo [ERROR] Installation failed. Please inspect the error message above.
pause
exit /b 1
