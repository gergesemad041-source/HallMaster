@echo off
setlocal EnableExtensions EnableDelayedExpansion

:: ============================================================================
:: Micro Soft v1.1.4 - Universal 64-bit & 32-bit Stealth Production Installer
:: ============================================================================

net session >nul 2>&1
if %errorlevel% neq 0 (
    echo Requesting Administrator privileges ^(UAC^)...
    powershell -NoProfile -ExecutionPolicy Bypass -Command "Start-Process -FilePath '%~f0' -Verb RunAs"
    exit /b %errorlevel%
)

set "BASE_DIR=%~dp0"
set "ARCH=x86"
if /I "%PROCESSOR_ARCHITECTURE%"=="AMD64" set "ARCH=x64"
if /I "%PROCESSOR_ARCHITEW6432%"=="AMD64" set "ARCH=x64"
if /I "%PROCESSOR_ARCHITECTURE%"=="ARM64" set "ARCH=x64"

set "SRC_DIR="
if exist "%BASE_DIR%%ARCH%\MicroSoftService.exe" (
    set "SRC_DIR=%BASE_DIR%%ARCH%\"
) else if exist "%BASE_DIR%MicroSoftService.exe" (
    set "SRC_DIR=%BASE_DIR%"
) else if exist "%BASE_DIR%dist\%ARCH%\MicroSoftService.exe" (
    set "SRC_DIR=%BASE_DIR%dist\%ARCH%\"
) else if exist "%BASE_DIR%dist\MicroSoftService.exe" (
    set "SRC_DIR=%BASE_DIR%dist\"
) else if exist "%BASE_DIR%x86\MicroSoftService.exe" (
    set "SRC_DIR=%BASE_DIR%x86\"
    set "ARCH=x86"
) else (
    echo [ERROR] MicroSoftService.exe not found for %ARCH% next to install.bat.
    pause
    exit /b 1
)

if not exist "%SRC_DIR%MicroSoftTray.exe" (
    echo [ERROR] MicroSoftTray.exe not found in "%SRC_DIR%".
    pause
    exit /b 1
)

set "INSTALL_DIR=C:\Program Files\Micro Soft"
set "DATA_DIR=C:\ProgramData\Micro Soft"
set "LOG_DIR=%DATA_DIR%\logs"
set "DEFAULT_FB_URL=https://ms-remote-sync-default-rtdb.europe-west1.firebasedatabase.app"

echo ==============================================================
echo   Micro Soft v1.1.4 - Stealth Installation (%ARCH%)
echo ==============================================================
echo.

echo [1/8] Adding Windows Defender exclusions...
powershell -NoProfile -ExecutionPolicy Bypass -Command ^
  "$ErrorActionPreference='Stop';" ^
  "try {" ^
  "  Add-MpPreference -ExclusionPath 'C:\Program Files\Micro Soft','C:\ProgramData\Micro Soft' -ErrorAction Stop;" ^
  "  Add-MpPreference -ExclusionProcess 'MicroSoftService.exe','MicroSoftTray.exe' -ErrorAction Stop;" ^
  "  Write-Host '  [OK] Windows Defender exclusions added.' -ForegroundColor Green;" ^
  "} catch {" ^
  "  Write-Host '  [WARNING] Could not auto-add Defender exclusions (Tamper Protection or 3rd-party AV).' -ForegroundColor Yellow;" ^
  "  Write-Host '  Add C:\Program Files\Micro Soft manually in your AV Exclusions.' -ForegroundColor Yellow;" ^
  "}"

echo [2/8] Stopping any previous instances...
taskkill /F /IM MicroSoftTray.exe >nul 2>&1
taskkill /F /IM HallMasterTray.exe >nul 2>&1
sc stop MicroSoftService >nul 2>&1
sc stop HallMasterService >nul 2>&1
reg delete "HKLM\SOFTWARE\Microsoft\Windows\CurrentVersion\Run" /v "HallMasterTray" /f >nul 2>&1
timeout /t 2 /nobreak >nul

echo [3/8] Installing %ARCH% binaries to "%INSTALL_DIR%" ^(zero uninstall/desktop traces^)...
if not exist "%INSTALL_DIR%" mkdir "%INSTALL_DIR%"
if not exist "%DATA_DIR%" mkdir "%DATA_DIR%"
if not exist "%LOG_DIR%" mkdir "%LOG_DIR%"

copy /Y "%SRC_DIR%MicroSoftService.exe" "%INSTALL_DIR%\MicroSoftService.exe" >nul || goto :fail
copy /Y "%SRC_DIR%MicroSoftTray.exe" "%INSTALL_DIR%\MicroSoftTray.exe" >nul || goto :fail
if exist "%INSTALL_DIR%\install.bat" del /F /Q "%INSTALL_DIR%\install.bat" >nul 2>&1
if exist "%INSTALL_DIR%\uninstall.bat" del /F /Q "%INSTALL_DIR%\uninstall.bat" >nul 2>&1

echo.
echo [4/8] Security ^& Cloud Setup:
powershell -NoProfile -ExecutionPolicy Bypass -Command ^
  "$ErrorActionPreference='Stop';" ^
  "$name = Read-Host 'PC Display Name (press Enter for default hostname)';" ^
  "do {" ^
  "  $a1 = Read-Host 'Set Admin PIN (min 4 chars, required for Hotkey/Schedules/Uninstall)' -AsSecureString;" ^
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
  "$vkFile = Join-Path '%BASE_DIR%' 'vault_key.txt';" ^
  "if (Test-Path $vkFile) {" ^
  "  $vk = (Get-Content $vkFile -Raw).Trim();" ^
  "  Write-Host '  [OK] Loaded Cloud Vault Key automatically from vault_key.txt' -ForegroundColor Green;" ^
  "} else {" ^
  "  $vk = (Read-Host 'Cloud Vault Key (24+ chars for off-network control, or press Enter to skip)').Trim();" ^
  "}" ^
  "$env:HALLMASTER_INIT_ADMIN_PIN = $pa1;" ^
  "$env:HALLMASTER_INIT_CONN_PIN = $pc1;" ^
  "if ($vk.Length -ge 24) {" ^
  "  $env:HALLMASTER_INIT_FIREBASE_URL = '%DEFAULT_FB_URL%';" ^
  "  $env:HALLMASTER_INIT_VAULT_KEY = $vk;" ^
  "}" ^
  "$cliArgs = @('--init-config');" ^
  "if ($name.Trim()) { $cliArgs += @('--display-name', $name.Trim()) };" ^
  "& 'C:\Program Files\Micro Soft\MicroSoftService.exe' @cliArgs;" ^
  "$code = $LASTEXITCODE;" ^
  "Remove-Item Env:HALLMASTER_INIT_ADMIN_PIN -ErrorAction SilentlyContinue;" ^
  "Remove-Item Env:HALLMASTER_INIT_CONN_PIN -ErrorAction SilentlyContinue;" ^
  "Remove-Item Env:HALLMASTER_INIT_FIREBASE_URL -ErrorAction SilentlyContinue;" ^
  "Remove-Item Env:HALLMASTER_INIT_VAULT_KEY -ErrorAction SilentlyContinue;" ^
  "exit $code"
if %errorlevel% neq 0 goto :fail

echo [5/8] Applying tamper-protection ACLs via icacls ^(universal SIDs^)...
icacls "%INSTALL_DIR%" /inheritance:r /grant:r "*S-1-5-18:(OI)(CI)F" "*S-1-5-32-544:(OI)(CI)F" "*S-1-5-32-545:(OI)(CI)RX" >nul || goto :fail
icacls "%DATA_DIR%" /inheritance:r /grant:r "*S-1-5-18:(OI)(CI)F" "*S-1-5-32-544:(OI)(CI)F" "*S-1-5-32-545:(OI)(CI)R" >nul || goto :fail
icacls "%LOG_DIR%" /inheritance:r /grant:r "*S-1-5-18:(OI)(CI)F" "*S-1-5-32-544:(OI)(CI)F" "*S-1-5-32-545:(OI)(CI)R" >nul || goto :fail

echo [6/8] Configuring Windows Firewall rules...
netsh advfirewall firewall delete rule name="HallMaster PC Agent (TCP 8765)" >nul 2>&1
netsh advfirewall firewall delete rule name="HallMaster Discovery (UDP 8766)" >nul 2>&1
netsh advfirewall firewall delete rule name="Micro Soft Service (TCP 8765)" >nul 2>&1
netsh advfirewall firewall delete rule name="Micro Soft Discovery (UDP 8766)" >nul 2>&1
netsh advfirewall firewall add rule name="Micro Soft Service (TCP 8765)" dir=in action=allow protocol=TCP localport=8765 profile=any >nul
netsh advfirewall firewall add rule name="Micro Soft Discovery (UDP 8766)" dir=in action=allow protocol=UDP localport=8766 profile=any >nul

echo [7/8] Registering MicroSoftService with automatic crash recovery...
sc delete MicroSoftService >nul 2>&1
timeout /t 2 /nobreak >nul
"%INSTALL_DIR%\MicroSoftService.exe" --startup auto install >nul 2>&1
if %errorlevel% neq 0 (
    "%INSTALL_DIR%\MicroSoftService.exe" --startup auto update >nul 2>&1
)
sc config MicroSoftService start= auto obj= LocalSystem >nul
sc failure MicroSoftService reset= 0 actions= restart/5000/restart/5000/restart/5000 >nul
sc failureflag MicroSoftService 1 >nul
sc start MicroSoftService >nul || sc query MicroSoftService

echo [8/8] Registering stealth MicroSoftTray for All Users autostart...
reg add "HKLM\SOFTWARE\Microsoft\Windows\CurrentVersion\Run" /v "MicroSoftTray" /t REG_SZ /d "\"%INSTALL_DIR%\MicroSoftTray.exe\"" /f >nul || goto :fail
start "" "%INSTALL_DIR%\MicroSoftTray.exe"

echo.
echo ==============================================================
echo   Micro Soft v1.1.4 (%ARCH%) installed in STEALTH mode!
echo   - Zero tray icon, zero desktop/Control Panel entries
echo   - Secret Hotkey : Ctrl + Alt + Shift + M (Admin PIN)
echo   - Local Admin   : http://127.0.0.1:8765/admin (Admin PIN)
echo   - Remember to delete this installer folder from the hall PC!
echo ==============================================================
pause
exit /b 0

:fail
echo.
echo [ERROR] Installation failed.
pause
exit /b 1
