"""Native Windows power actions (immediate shutdown, restart, sleep) with dry_run support."""

from __future__ import annotations

import ctypes
import logging
import subprocess
import sys
import time
from typing import Any, Dict, Optional

logger = logging.getLogger("hallmaster.power")

CREATE_NO_WINDOW = 0x08000000


class PowerController:
    """Executes immediate OS power commands with zero Windows warning popups."""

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
        """Immediate forced shutdown with /t 0 (never passes delay > 0 to Windows)."""
        if self.dry_run:
            logger.info("[DRY-RUN] Executing immediate shutdown: shutdown /s /t 0 /f")
            return self._record("shutdown", True, "Dry-run: simulated immediate shutdown")

        if sys.platform != "win32":
            logger.warning("Non-Windows platform; skipping shutdown /s /t 0 /f")
            return self._record("shutdown", False, "Unsupported OS")

        logger.warning("Executing immediate Windows shutdown: shutdown /s /t 0 /f")
        subprocess.Popen(
            ["shutdown", "/s", "/t", "0", "/f"],
            creationflags=CREATE_NO_WINDOW,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
        )
        return self._record("shutdown", True, "Immediate shutdown command dispatched")

    def restart_now(self) -> Dict[str, Any]:
        """Immediate forced restart with /t 0 (never passes delay > 0 to Windows)."""
        if self.dry_run:
            logger.info("[DRY-RUN] Executing immediate restart: shutdown /r /t 0 /f")
            return self._record("restart", True, "Dry-run: simulated immediate restart")

        if sys.platform != "win32":
            logger.warning("Non-Windows platform; skipping shutdown /r /t 0 /f")
            return self._record("restart", False, "Unsupported OS")

        logger.warning("Executing immediate Windows restart: shutdown /r /t 0 /f")
        subprocess.Popen(
            ["shutdown", "/r", "/t", "0", "/f"],
            creationflags=CREATE_NO_WINDOW,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
        )
        return self._record("restart", True, "Immediate restart command dispatched")

    def sleep_now(self) -> Dict[str, Any]:
        """Put Windows PC into sleep (S3/Modern Standby) silently."""
        if self.dry_run:
            logger.info("[DRY-RUN] Executing system sleep: SetSuspendState(False, True, False)")
            return self._record("sleep", True, "Dry-run: simulated system sleep")

        if sys.platform != "win32":
            logger.warning("Non-Windows platform; skipping SetSuspendState")
            return self._record("sleep", False, "Unsupported OS")

        logger.warning("Executing Windows SetSuspendState (sleep)")
        # SetSuspendState(bHibernate=False, bForce=True, bWakeupEventsDisabled=False)
        powrprof = ctypes.windll.powrprof
        result = powrprof.SetSuspendState(False, True, False)
        return self._record("sleep", bool(result), f"SetSuspendState returned {result}")
