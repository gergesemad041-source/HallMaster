"""Silent, Admin-PIN-authorized self-uninstaller for Micro Soft."""

from __future__ import annotations

import logging
import os
from pathlib import Path
import secrets
import subprocess
import sys
import tempfile
from typing import Any, Dict

logger = logging.getLogger("hallmaster.uninstall")


def trigger_self_uninstall(*, dry_run: bool = False) -> Dict[str, Any]:
    """Remove autostart, firewall, Defender exclusions, service, and folders cleanly."""
    if dry_run or sys.platform != "win32":
        logger.warning("[DRY-RUN] Simulated full Micro Soft self-uninstall.")
        return {
            "ok": True,
            "dry_run": True,
            "message": "Dry-run: simulated full self-uninstall.",
        }

    # Immediate cleanup that can run before service exits
    cleanup_cmds = [
        ['reg', 'delete', r'HKLM\SOFTWARE\Microsoft\Windows\CurrentVersion\Run', '/v', 'MicroSoftTray', '/f'],
        ['reg', 'delete', r'HKLM\SOFTWARE\Microsoft\Windows\CurrentVersion\Run', '/v', 'HallMasterTray', '/f'],
        ['netsh', 'advfirewall', 'firewall', 'delete', 'rule', 'name=Micro Soft Service (TCP 8765)'],
        ['netsh', 'advfirewall', 'firewall', 'delete', 'rule', 'name=Micro Soft Discovery (UDP 8766)'],
        [
            'powershell', '-NoProfile', '-ExecutionPolicy', 'Bypass', '-Command',
            "try { Remove-MpPreference -ExclusionPath 'C:\\Program Files\\Micro Soft','C:\\ProgramData\\Micro Soft' -ErrorAction SilentlyContinue; Remove-MpPreference -ExclusionProcess 'MicroSoftService.exe','MicroSoftTray.exe' -ErrorAction SilentlyContinue } catch {}",
        ],
    ]
    creationflags = getattr(subprocess, "CREATE_NO_WINDOW", 0)
    for cmd in cleanup_cmds:
        try:
            subprocess.run(cmd, capture_output=True, timeout=10, creationflags=creationflags)
        except Exception:
            pass

    bat_path = Path(tempfile.gettempdir()) / f"ms_cleanup_{secrets.token_hex(6)}.bat"
    bat_content = (
        "@echo off\r\n"
        "ping 127.0.0.1 -n 3 >nul\r\n"
        "taskkill /F /IM MicroSoftTray.exe >nul 2>&1\r\n"
        "sc failure MicroSoftService reset= 0 actions= \"\" >nul 2>&1\r\n"
        "sc stop MicroSoftService >nul 2>&1\r\n"
        "ping 127.0.0.1 -n 4 >nul\r\n"
        "sc delete MicroSoftService >nul 2>&1\r\n"
        "ping 127.0.0.1 -n 3 >nul\r\n"
        "rmdir /S /Q \"C:\\Program Files\\Micro Soft\" >nul 2>&1\r\n"
        "rmdir /S /Q \"C:\\ProgramData\\Micro Soft\" >nul 2>&1\r\n"
        "del /F /Q \"%~f0\" >nul 2>&1\r\n"
    )
    bat_path.write_text(bat_content, encoding="ascii")

    detached = getattr(subprocess, "DETACHED_PROCESS", 0) | creationflags
    subprocess.Popen(
        ["cmd.exe", "/c", str(bat_path)],
        stdin=subprocess.DEVNULL,
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
        creationflags=detached,
        close_fds=True,
    )
    logger.warning("Detached self-uninstall script launched: %s", bat_path)
    return {"ok": True, "message": "Self-uninstall initiated."}
