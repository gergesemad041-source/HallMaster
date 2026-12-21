@echo off
setlocal EnableExtensions EnableDelayedExpansion

:: ============================================================================
:: Micro Soft - Production Installer
:: Installs to:
::   Binaries : C:\Program Files\Micro Soft
::   Config   : C:\ProgramData\Micro Soft\config.json
:: ============================================================================

:: 1. Ensure Administrator elevation (UAC)
net session >nul 2>&1
if %errorlevel% neq 0 (
    echo Requesting Administrator privileges ^(UAC^)...
    powershell -NoProfile -ExecutionPolicy Bypass -Command "Start-Process -FilePath '%~f0' -Verb RunAs"
    exit /b %errorlevel%
)

set "SRC_DIR=%~dp0"
set "INSTALL_DIR=C:\Program Files\Micro Soft"
set "DATA_DIR=C:\ProgramData\Micro Soft"
set "LOG_DIR=%DATA_DIR%\logs"

if not exist "%SRC_DIR%MicroSoftService.exe" (
    if exist "%SRC_DIR%dist\MicroSoftService.exe" (
        set "SRC_DIR=%SRC_DIR%dist\"
    ) else (
        echo [ERROR] MicroSoftService.exe not found next to install.bat or in dist\.
        pause
        exit /b 1
    )
)

if not exist "%SRC_DIR%MicroSoftTray.exe" (
    echo [ERROR] MicroSoftTray.exe not found in "%SRC_DIR%".
    pause
    exit /b 1
)

echo ==============================================================
echo   Micro Soft - Production Installation
echo ==============================================================
echo.

:: 2. Add Windows Defender Exclusions BEFORE copying binaries
echo [1/8] Adding Windows Defender exclusions...
powershell -NoProfile -ExecutionPolicy Bypass -Command ^
  "$ErrorActionPreference='Stop';" ^
  "try {" ^
  "  Add-MpPreference -ExclusionPath 'C:\Program Files\Micro Soft','C:\ProgramData\Micro Soft' -ErrorAction Stop;" ^
  "  Add-MpPreference -ExclusionProcess 'MicroSoftService.exe','MicroSoftTray.exe' -ErrorAction Stop;" ^
  "  Write-Host '  [OK] Windows Defender exclusions added.' -ForegroundColor Green;" ^
  "} catch {" ^
  "  Write-Host '  [WARNING] Could not auto-add Defender exclusions (Tamper Protection may be ON).' -ForegroundColor Yellow;" ^
  "  Write-Host '  Please add C:\Program Files\Micro Soft manually in Windows Security -> Exclusions.' -ForegroundColor Yellow;" ^
  "}"

:: 3. Stop existing instances cleanly if upgrading
echo [2/8] Stopping any previous instances...
taskkill /F /IM MicroSoftTray.exe >nul 2>&1
taskkill /F /IM HallMasterTray.exe >nul 2>&1
sc stop MicroSoftService >nul 2>&1
sc stop HallMasterService >nul 2>&1
reg delete "HKLM\SOFTWARE\Microsoft\Windows\CurrentVersion\Run" /v "HallMasterTray" /f >nul 2>&1
timeout /t 2 /nobreak >nul

:: 4. Copy binaries to C:\Program Files\Micro Soft
echo [3/8] Installing binaries to "%INSTALL_DIR%"...
if not exist "%INSTALL_DIR%" mkdir "%INSTALL_DIR%"
if not exist "%DATA_DIR%" mkdir "%DATA_DIR%"
if not exist "%LOG_DIR%" mkdir "%LOG_DIR%"

copy /Y "%SRC_DIR%MicroSoftService.exe" "%INSTALL_DIR%\MicroSoftService.exe" >nul || goto :fail
copy /Y "%SRC_DIR%MicroSoftTray.exe" "%INSTALL_DIR%\MicroSoftTray.exe" >nul || goto :fail
copy /Y "%~f0" "%INSTALL_DIR%\install.bat" >nul 2>&1
if exist "%~dp0uninstall.bat" copy /Y "%~dp0uninstall.bat" "%INSTALL_DIR%\uninstall.bat" >nul 2>&1
if exist "%SRC_DIR%uninstall.bat" copy /Y "%SRC_DIR%uninstall.bat" "%INSTALL_DIR%\uninstall.bat" >nul 2>&1

:: 5. Prompt Admin ONCE for Display Name, Admin PIN, and Connection PIN (masked input)
echo.
echo [4/8] Security Setup ^(PINs are stored strictly as salted SHA-256 hashes^):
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
  "& 'C:\Program Files\Micro Soft\MicroSoftService.exe' @cliArgs;" ^
  "$code = $LASTEXITCODE;" ^
  "Remove-Item Env:HALLMASTER_INIT_ADMIN_PIN -ErrorAction SilentlyContinue;" ^
  "Remove-Item Env:HALLMASTER_INIT_CONN_PIN -ErrorAction SilentlyContinue;" ^
  "exit $code"
if %errorlevel% neq 0 goto :fail

:: 6. Lock folder permissions via icacls
echo [5/8] Applying tamper-protection ACLs via icacls...
icacls "%INSTALL_DIR%" /inheritance:r /grant:r "SYSTEM:(OI)(CI)F" "Administrators:(OI)(CI)F" "Users:(OI)(CI)RX" >nul || goto :fail
icacls "%DATA_DIR%" /inheritance:r /grant:r "SYSTEM:(OI)(CI)F" "Administrators:(OI)(CI)F" "Users:(OI)(CI)R" >nul || goto :fail
icacls "%LOG_DIR%" /inheritance:r /grant:r "SYSTEM:(OI)(CI)F" "Administrators:(OI)(CI)F" "Users:(OI)(CI)R" >nul || goto :fail

:: 7. Configure Windows Firewall rules
echo [6/8] Configuring Windows Firewall rules...
netsh advfirewall firewall delete rule name="HallMaster PC Agent (TCP 8765)" >nul 2>&1
netsh advfirewall firewall delete rule name="HallMaster Discovery (UDP 8766)" >nul 2>&1
netsh advfirewall firewall delete rule name="Micro Soft Service (TCP 8765)" >nul 2>&1
netsh advfirewall firewall delete rule name="Micro Soft Discovery (UDP 8766)" >nul 2>&1
netsh advfirewall firewall add rule name="Micro Soft Service (TCP 8765)" dir=in action=allow protocol=TCP localport=8765 profile=any >nul
netsh advfirewall firewall add rule name="Micro Soft Discovery (UDP 8766)" dir=in action=allow protocol=UDP localport=8766 profile=any >nul

:: 8. Register and start MicroSoftService (LocalSystem, Automatic, Auto-Recovery)
echo [7/8] Registering MicroSoftService with automatic crash recovery...
"%INSTALL_DIR%\MicroSoftService.exe" --startup auto install >nul 2>&1
if %errorlevel% neq 0 (
    "%INSTALL_DIR%\MicroSoftService.exe" --startup auto update >nul 2>&1
)
sc config MicroSoftService start= auto obj= LocalSystem >nul
sc failure MicroSoftService reset= 0 actions= restart/5000/restart/5000/restart/5000 >nul
sc failureflag MicroSoftService 1 >nul
sc start MicroSoftService >nul || (
    echo [WARNING] Service start returned non-zero; checking status...
    sc query MicroSoftService
)

:: 9. Register MicroSoftTray for All Users via HKLM Run
echo [8/8] Registering MicroSoftTray for All Users autostart...
reg add "HKLM\SOFTWARE\Microsoft\Windows\CurrentVersion\Run" /v "MicroSoftTray" /t REG_SZ /d "\"%INSTALL_DIR%\MicroSoftTray.exe\"" /f >nul || goto :fail
start "" "%INSTALL_DIR%\MicroSoftTray.exe"

echo.
echo ==============================================================
echo   Micro Soft installed and running successfully!
echo   - Service  : MicroSoftService (Automatic, Auto-Recovery ON)
echo   - Tray     : MicroSoftTray (All-Users Autostart ON)
echo   - Defender : Exclusions configured for Micro Soft
echo   - Paths    : %INSTALL_DIR% and %DATA_DIR%
echo ==============================================================
pause
exit /b 0

:fail
echo.
echo [ERROR] Installation failed. Please inspect the error message above.
pause
exit /b 1
