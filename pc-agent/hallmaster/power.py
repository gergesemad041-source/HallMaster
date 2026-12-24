"""Native Windows power actions (immediate shutdown, restart, sleep) for 32-bit & 64-bit Windows."""

from __future__ import annotations

import ctypes
import logging
import os
import subprocess
import sys
import time
from typing import Any, Dict, Optional, Tuple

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

SHUTDOWN_FORCE_OTHERS = 0x00000001
SHUTDOWN_FORCE_SELF = 0x00000002
SHUTDOWN_RESTART = 0x00000004
SHUTDOWN_POWEROFF = 0x00000008


def _enable_shutdown_privilege(priv_name: str = "SeShutdownPrivilege") -> bool:
    """Grants SeShutdownPrivilege safely across both 32-bit (x86) and 64-bit (x64) Windows."""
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

        advapi32 = ctypes.WinDLL("advapi32", use_last_error=True)
        kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)

        kernel32.GetCurrentProcess.argtypes = []
        kernel32.GetCurrentProcess.restype = wintypes.HANDLE
        kernel32.CloseHandle.argtypes = [wintypes.HANDLE]
        kernel32.CloseHandle.restype = wintypes.BOOL

        advapi32.OpenProcessToken.argtypes = [
            wintypes.HANDLE,
            wintypes.DWORD,
            ctypes.POINTER(wintypes.HANDLE),
        ]
        advapi32.OpenProcessToken.restype = wintypes.BOOL

        advapi32.LookupPrivilegeValueW.argtypes = [
            wintypes.LPCWSTR,
            wintypes.LPCWSTR,
            ctypes.POINTER(LUID),
        ]
        advapi32.LookupPrivilegeValueW.restype = wintypes.BOOL

        advapi32.AdjustTokenPrivileges.argtypes = [
            wintypes.HANDLE,
            wintypes.BOOL,
            ctypes.POINTER(TOKEN_PRIVILEGES),
            wintypes.DWORD,
            ctypes.c_void_p,
            ctypes.c_void_p,
        ]
        advapi32.AdjustTokenPrivileges.restype = wintypes.BOOL

        h_token = wintypes.HANDLE()
        ctypes.set_last_error(0)
        if not advapi32.OpenProcessToken(
            kernel32.GetCurrentProcess(),
            TOKEN_ADJUST_PRIVILEGES | TOKEN_QUERY,
            ctypes.byref(h_token),
        ):
            logger.warning("OpenProcessToken failed: winerr=%s", ctypes.get_last_error())
            return False

        try:
            luid = LUID()
            ctypes.set_last_error(0)
            if not advapi32.LookupPrivilegeValueW(None, priv_name, ctypes.byref(luid)):
                logger.warning("LookupPrivilegeValueW(%s) failed: winerr=%s", priv_name, ctypes.get_last_error())
                return False
            tp = TOKEN_PRIVILEGES()
            tp.PrivilegeCount = 1
            tp.Privileges[0].Luid = luid
            tp.Privileges[0].Attributes = SE_PRIVILEGE_ENABLED
            ctypes.set_last_error(0)
            ok = bool(advapi32.AdjustTokenPrivileges(h_token, False, ctypes.byref(tp), 0, None, None))
            err = ctypes.get_last_error()
            if not ok or err != 0:
                logger.warning("AdjustTokenPrivileges(%s) ok=%s winerr=%s", priv_name, ok, err)
                return False
            return True
        finally:
            kernel32.CloseHandle(h_token)
    except Exception as exc:
        logger.warning("Failed to enable %s: %s", priv_name, exc)
        return False


def _native_win32_shutdown(reboot: bool) -> Tuple[bool, str]:
    """Multi-tier shutdown/restart reliable on Session 0 services and interactive 32/64-bit Windows."""
    from ctypes import wintypes

    priv_ok = _enable_shutdown_privilege("SeShutdownPrivilege")
    logger.info("SeShutdownPrivilege enabled=%s (reboot=%s)", priv_ok, reboot)
    reason = SHTDN_REASON_MAJOR_APPLICATION | SHTDN_REASON_FLAG_PLANNED

    advapi32 = ctypes.WinDLL("advapi32", use_last_error=True)

    # Tier 1: InitiateSystemShutdownExW (native Win32, works in LocalSystem Session 0, no child process)
    err1 = 0
    try:
        advapi32.InitiateSystemShutdownExW.argtypes = [
            wintypes.LPCWSTR,
            wintypes.LPCWSTR,
            wintypes.DWORD,
            wintypes.BOOL,
            wintypes.BOOL,
            wintypes.DWORD,
        ]
        advapi32.InitiateSystemShutdownExW.restype = wintypes.BOOL
        ctypes.set_last_error(0)
        if advapi32.InitiateSystemShutdownExW(None, None, 0, True, bool(reboot), reason):
            return True, "InitiateSystemShutdownExW dispatched"
        err1 = ctypes.get_last_error()
        logger.warning("InitiateSystemShutdownExW failed: winerr=%s", err1)
    except Exception as exc:
        logger.warning("InitiateSystemShutdownExW exception: %s", exc)

    # Tier 2: InitiateShutdownW (modern Win8/10/11/Server API, works in Session 0, no child process)
    rc2 = -1
    try:
        advapi32.InitiateShutdownW.argtypes = [
            wintypes.LPCWSTR,
            wintypes.LPCWSTR,
            wintypes.DWORD,
            wintypes.DWORD,
            wintypes.DWORD,
        ]
        advapi32.InitiateShutdownW.restype = wintypes.DWORD
        flags = SHUTDOWN_FORCE_OTHERS | SHUTDOWN_FORCE_SELF | (SHUTDOWN_RESTART if reboot else SHUTDOWN_POWEROFF)
        rc2 = int(advapi32.InitiateShutdownW(None, None, 0, flags, reason))
        if rc2 == 0:
            return True, "InitiateShutdownW dispatched"
        logger.warning("InitiateShutdownW failed: rc=%s", rc2)
    except Exception as exc:
        logger.warning("InitiateShutdownW exception: %s", exc)

    # Tier 3: ExitWindowsEx (interactive user session fallback)
    err3 = 0
    try:
        user32 = ctypes.WinDLL("user32", use_last_error=True)
        user32.ExitWindowsEx.argtypes = [wintypes.UINT, wintypes.DWORD]
        user32.ExitWindowsEx.restype = wintypes.BOOL
        ewx_flags = (EWX_REBOOT if reboot else (EWX_POWEROFF | EWX_SHUTDOWN)) | EWX_FORCE
        ctypes.set_last_error(0)
        if user32.ExitWindowsEx(ewx_flags, reason):
            return True, "ExitWindowsEx dispatched"
        err3 = ctypes.get_last_error()
        logger.warning("ExitWindowsEx failed: winerr=%s", err3)
    except Exception as exc:
        logger.warning("ExitWindowsEx exception: %s", exc)

    # Tier 4: shutdown.exe fallback (handles WOW64 Sysnative when 32-bit binary runs on 64-bit OS)
    rc4 = -1
    try:
        windir = os.environ.get("SystemRoot") or os.environ.get("WINDIR") or r"C:\Windows"
        sysnative = os.path.join(windir, "Sysnative", "shutdown.exe")
        system32 = os.path.join(windir, "System32", "shutdown.exe")
        exe = sysnative if os.path.exists(sysnative) else system32
        args = [exe, "/r" if reboot else "/s", "/t", "0", "/f"]
        proc = subprocess.run(
            args,
            capture_output=True,
            text=True,
            timeout=10,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0x08000000),
        )
        rc4 = proc.returncode
        if rc4 == 0:
            return True, f"shutdown.exe fallback dispatched ({exe})"
        logger.error("shutdown.exe fallback failed: rc=%s stderr=%s", rc4, (proc.stderr or "").strip())
    except Exception as exc:
        logger.error("shutdown.exe fallback exception: %s", exc)

    return False, f"Windows power action failed (err1={err1}, rc2={rc2}, err3={err3}, rc4={rc4})"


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
        """Immediate forced shutdown via native Win32 API (zero delay, 32/64-bit safe)."""
        if self.dry_run:
            logger.info("[DRY-RUN] Executing immediate shutdown via native Win32 API")
            return self._record("shutdown", True, "Dry-run: simulated immediate shutdown")

        if sys.platform != "win32":
            logger.warning("Non-Windows platform; skipping native shutdown")
            return self._record("shutdown", False, "Unsupported OS")

        logger.warning("Executing immediate Windows shutdown (32/64-bit native API)")
        ok, detail = _native_win32_shutdown(reboot=False)
        return self._record("shutdown", ok, detail)

    def restart_now(self) -> Dict[str, Any]:
        """Immediate forced restart via native Win32 API (zero delay, 32/64-bit safe)."""
        if self.dry_run:
            logger.info("[DRY-RUN] Executing immediate restart via native Win32 API")
            return self._record("restart", True, "Dry-run: simulated immediate restart")

        if sys.platform != "win32":
            logger.warning("Non-Windows platform; skipping native restart")
            return self._record("restart", False, "Unsupported OS")

        logger.warning("Executing immediate Windows restart (32/64-bit native API)")
        ok, detail = _native_win32_shutdown(reboot=True)
        return self._record("restart", ok, detail)

    def sleep_now(self) -> Dict[str, Any]:
        """Put Windows PC into sleep (S3/Modern Standby) silently."""
        if self.dry_run:
            logger.info("[DRY-RUN] Executing system sleep: SetSuspendState(False, True, False)")
            return self._record("sleep", True, "Dry-run: simulated system sleep")

        if sys.platform != "win32":
            logger.warning("Non-Windows platform; skipping SetSuspendState")
            return self._record("sleep", False, "Unsupported OS")

        logger.warning("Executing Windows SetSuspendState (sleep)")
        from ctypes import wintypes
        _enable_shutdown_privilege("SeShutdownPrivilege")
        powrprof = ctypes.WinDLL("powrprof", use_last_error=True)
        powrprof.SetSuspendState.argtypes = [wintypes.BOOL, wintypes.BOOL, wintypes.BOOL]
        powrprof.SetSuspendState.restype = wintypes.BOOL
        ok = bool(powrprof.SetSuspendState(False, True, False))
        return self._record("sleep", ok, "SetSuspendState succeeded" if ok else f"SetSuspendState failed (winerr={ctypes.get_last_error()})")
