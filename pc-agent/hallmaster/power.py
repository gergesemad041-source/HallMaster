"""Native Windows power actions (immediate shutdown, restart, sleep) with dry_run support."""

from __future__ import annotations

import ctypes
import logging
import sys
import time
from typing import Any, Dict, Optional

logger = logging.getLogger("hallmaster.power")

TOKEN_ADJUST_PRIVILEGES = 0x0020
TOKEN_QUERY = 0x0008
SE_PRIVILEGE_ENABLED = 0x00000002
SHTDN_REASON_MAJOR_APPLICATION = 0x00040000
SHTDN_REASON_FLAG_PLANNED = 0x80000000
EWX_SHUTDOWN = 0x00000001
EWX_REBOOT = 0x00000002
EWX_FORCE = 0x00000004
EWX_POWEROFF = 0x00000008


def _enable_shutdown_privilege() -> bool:
    """Grants SeShutdownPrivilege to the current process token via Win32 advapi32."""
    if sys.platform != "win32":
        return False
    try:
        from ctypes import wintypes

        class LUID(ctypes.Structure):
            _fields_ = [("LowPart", wintypes.DWORD), ("HighPart", wintypes.LONG)]

        class LUID_AND_ATTRIBUTES(ctypes.Structure):
            _fields_ = [("Luid", LUID), ("Attributes", wintypes.DWORD)]

        class TOKEN_PRIVILEGES(ctypes.Structure):
            _fields_ = [
                ("PrivilegeCount", wintypes.DWORD),
                ("Privileges", LUID_AND_ATTRIBUTES * 1),
            ]

        advapi32 = ctypes.windll.advapi32
        kernel32 = ctypes.windll.kernel32
        h_token = wintypes.HANDLE()
        if not advapi32.OpenProcessToken(
            kernel32.GetCurrentProcess(),
            TOKEN_ADJUST_PRIVILEGES | TOKEN_QUERY,
            ctypes.byref(h_token),
        ):
            return False
        try:
            luid = LUID()
            if not advapi32.LookupPrivilegeValueW(None, "SeShutdownPrivilege", ctypes.byref(luid)):
                return False
            tp = TOKEN_PRIVILEGES()
            tp.PrivilegeCount = 1
            tp.Privileges[0].Luid = luid
            tp.Privileges[0].Attributes = SE_PRIVILEGE_ENABLED
            advapi32.AdjustTokenPrivileges(h_token, False, ctypes.byref(tp), 0, None, None)
            return kernel32.GetLastError() == 0
        finally:
            kernel32.CloseHandle(h_token)
    except Exception as exc:
        logger.warning("Failed to enable SeShutdownPrivilege: %s", exc)
        return False


def _native_win32_shutdown(reboot: bool) -> bool:
    """Calls InitiateSystemShutdownExW directly (no child shutdown.exe process)."""
    _enable_shutdown_privilege()
    reason = SHTDN_REASON_MAJOR_APPLICATION | SHTDN_REASON_FLAG_PLANNED
    advapi32 = ctypes.windll.advapi32
    advapi32.InitiateSystemShutdownExW.argtypes = [
        ctypes.c_wchar_p,
        ctypes.c_wchar_p,
        ctypes.c_uint32,
        ctypes.c_bool,
        ctypes.c_bool,
        ctypes.c_uint32,
    ]
    advapi32.InitiateSystemShutdownExW.restype = ctypes.c_bool
    ok = bool(advapi32.InitiateSystemShutdownExW(None, None, 0, True, reboot, reason))
    if ok:
        return True
    # Pure Win32 fallback (still no child process)
    flags = (EWX_REBOOT if reboot else EWX_POWEROFF | EWX_SHUTDOWN) | EWX_FORCE
    return bool(ctypes.windll.user32.ExitWindowsEx(flags, reason))


class PowerController:
    """Executes immediate OS power commands via native Win32 API with zero warning popups."""

    def __init__(self, dry_run: bool = False) -> None:
        self.dry_run = bool(dry_run)
        self.last_action: Optional[Dict[str, Any]] = None

    def _record(self, action: str, executed: bool, detail: str) -> Dict[str, Any]:
        entry = {
            "action": action,
            "dry_run": self.dry_run,
            "executed": executed,
            "detail": detail,
            "timestamp": int(time.time()),
        }
        self.last_action = entry
        return entry

    def shutdown_now(self) -> Dict[str, Any]:
        """Immediate forced shutdown via native Win32 API (zero delay, zero child process)."""
        if self.dry_run:
            logger.info("[DRY-RUN] Executing immediate shutdown via native Win32 API")
            return self._record("shutdown", True, "Dry-run: simulated immediate shutdown")

        if sys.platform != "win32":
            logger.warning("Non-Windows platform; skipping native shutdown")
            return self._record("shutdown", False, "Unsupported OS")

        logger.warning("Executing immediate Windows shutdown via InitiateSystemShutdownExW")
        ok = _native_win32_shutdown(reboot=False)
        return self._record("shutdown", ok, "Native Win32 immediate shutdown dispatched" if ok else "Win32 shutdown failed")

    def restart_now(self) -> Dict[str, Any]:
        """Immediate forced restart via native Win32 API (zero delay, zero child process)."""
        if self.dry_run:
            logger.info("[DRY-RUN] Executing immediate restart via native Win32 API")
            return self._record("restart", True, "Dry-run: simulated immediate restart")

        if sys.platform != "win32":
            logger.warning("Non-Windows platform; skipping native restart")
            return self._record("restart", False, "Unsupported OS")

        logger.warning("Executing immediate Windows restart via InitiateSystemShutdownExW")
        ok = _native_win32_shutdown(reboot=True)
        return self._record("restart", ok, "Native Win32 immediate restart dispatched" if ok else "Win32 restart failed")

    def sleep_now(self) -> Dict[str, Any]:
        """Put Windows PC into sleep (S3/Modern Standby) silently."""
        if self.dry_run:
            logger.info("[DRY-RUN] Executing system sleep: SetSuspendState(False, True, False)")
            return self._record("sleep", True, "Dry-run: simulated system sleep")

        if sys.platform != "win32":
            logger.warning("Non-Windows platform; skipping SetSuspendState")
            return self._record("sleep", False, "Unsupported OS")

        logger.warning("Executing Windows SetSuspendState (sleep)")
        powrprof = ctypes.windll.powrprof
        result = powrprof.SetSuspendState(False, True, False)
        return self._record("sleep", bool(result), f"SetSuspendState returned {result}")
