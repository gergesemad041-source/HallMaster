# Build MicroSoftService.exe and MicroSoftTray.exe with PyInstaller
# STRICT STORAGE RULE: All caches, temp dirs, work dirs, and spec files stay inside E:\HallMaster\.cache
$ErrorActionPreference = "Stop"

$Root = "E:\HallMaster"
$Cache = Join-Path $Root ".cache"
$TmpDir = Join-Path $Cache "tmp"
$PipCache = Join-Path $Cache "pip"
$PyInstallerCache = Join-Path $Cache "pyinstaller"
$WorkDir = Join-Path $Cache "pyinstaller_work"
$SpecDir = Join-Path $Cache "pyinstaller_spec"
$DistDir = Join-Path $Root "pc-agent\dist"
$VenvPython = Join-Path $Root ".venv\Scripts\python.exe"
$IconPath = Join-Path $Root "pc-agent\app_icon.ico"

foreach ($dir in @($Cache, $TmpDir, $PipCache, $PyInstallerCache, $WorkDir, $SpecDir, $DistDir)) {
    New-Item -ItemType Directory -Force -Path $dir | Out-Null
}

$env:PIP_CACHE_DIR = $PipCache
$env:TEMP = $TmpDir
$env:TMP = $TmpDir
$env:PYINSTALLER_CONFIG_DIR = $PyInstallerCache

if (-not (Test-Path $VenvPython)) {
    throw "Virtual environment not found at $VenvPython."
}

Write-Host "[1/2] Building MicroSoftService.exe..." -ForegroundColor Cyan
& $VenvPython -m PyInstaller `
    --noconfirm `
    --clean `
    --onefile `
    --console `
    --name MicroSoftService `
    --icon $IconPath `
    --distpath $DistDir `
    --workpath (Join-Path $WorkDir "service") `
    --specpath $SpecDir `
    --hidden-import win32timezone `
    --hidden-import win32serviceutil `
    --hidden-import win32service `
    --hidden-import win32event `
    --hidden-import servicemanager `
    --hidden-import aiohttp `
    (Join-Path $Root "pc-agent\service_entry.py")

if ($LASTEXITCODE -ne 0) { throw "Failed building MicroSoftService.exe" }

Write-Host "[2/2] Building MicroSoftTray.exe..." -ForegroundColor Cyan
& $VenvPython -m PyInstaller `
    --noconfirm `
    --clean `
    --onefile `
    --noconsole `
    --name MicroSoftTray `
    --icon $IconPath `
    --add-data "$IconPath;." `
    --distpath $DistDir `
    --workpath (Join-Path $WorkDir "tray") `
    --specpath $SpecDir `
    --hidden-import pystray._win32 `
    --hidden-import PIL._tkinter_finder `
    --hidden-import pycaw.pycaw `
    --hidden-import comtypes `
    (Join-Path $Root "pc-agent\tray_entry.py")

if ($LASTEXITCODE -ne 0) { throw "Failed building MicroSoftTray.exe" }

Copy-Item -Force (Join-Path $Root "pc-agent\install.bat") $DistDir
Copy-Item -Force (Join-Path $Root "pc-agent\uninstall.bat") $DistDir

Write-Host ""
Write-Host "Build succeeded! Production bundle ready in: $DistDir" -ForegroundColor Green
Get-ChildItem $DistDir | Format-Table Name, Length, LastWriteTime
