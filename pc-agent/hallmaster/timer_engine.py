"""Silent internal countdown timer engine for HallMasterService.

CRITICAL DESIGN RULE:
- NEVER pass a delay to Windows `shutdown /s /t <seconds>` because Windows displays an
  intrusive popup banner on presentation screens.
- Count down silently in a background daemon thread with zero UI/notifications.
- Only when remaining time reaches 0, trigger immediate `shutdown /s /t 0 /f` or
  `shutdown /r /t 0 /f` (or log execution in `dry_run` mode).
"""

from __future__ import annotations

import logging
import threading
import time
from typing import Any, Callable, Dict, Optional

from .power import PowerController

logger = logging.getLogger("hallmaster.timer")


class SilentTimerEngine:
    """Thread-safe silent internal countdown timer."""

    def __init__(
        self,
        power: PowerController,
        on_state_change: Optional[Callable[[Dict[str, Any]], None]] = None,
    ) -> None:
        self._power = power
        self._on_state_change = on_state_change
        self._lock = threading.RLock()
        self._cancel_event: Optional[threading.Event] = None
        self._worker: Optional[threading.Thread] = None

        self._active: bool = False
        self._timer_type: Optional[str] = None  # "shutdown" | "restart"
        self._total_seconds: int = 0
        self._deadline_monotonic: float = 0.0
        self._target_epoch: Optional[int] = None
        self._last_executed: Optional[Dict[str, Any]] = None

    def arm(self, action: str, delay_seconds: int) -> Dict[str, Any]:
        """Arm a silent countdown timer for 'shutdown' or 'restart'.

        If delay_seconds <= 0, executes immediately without scheduling a countdown.
        """
        if action not in ("shutdown", "restart"):
            raise ValueError(f"Unsupported timer action: {action}")

        delay = max(0, int(delay_seconds))
        if delay == 0:
            self.cancel()
            result = self._execute_action(action)
            return {
                "immediate": True,
                "executed": result,
                "timer": self.status(),
            }

        with self._lock:
            self._cancel_locked()
            cancel_event = threading.Event()
            now_mono = time.monotonic()
            now_wall = time.time()

            self._cancel_event = cancel_event
            self._active = True
            self._timer_type = action
            self._total_seconds = delay
            self._deadline_monotonic = now_mono + delay
            self._target_epoch = int(now_wall + delay)

            worker = threading.Thread(
                target=self._run_countdown,
                args=(action, self._deadline_monotonic, cancel_event),
                name=f"HallMasterSilentTimer-{action}",
                daemon=True,
            )
            self._worker = worker
            worker.start()

            logger.info(
                "Silent %s timer armed for %d seconds (dry_run=%s, zero OS popups)",
                action,
                delay,
                self._power.dry_run,
            )
            state = self.status()

        self._notify(state)
        return {"immediate": False, "timer": state}

    def cancel(self) -> Dict[str, Any]:
        """Cancel any active silent countdown timer."""
        with self._lock:
            was_active = self._active
            prev_type = self._timer_type
            self._cancel_locked()
            state = self.status()

        if was_active:
            logger.info("Silent %s timer cancelled", prev_type)
            self._notify(state)
        return {"was_active": was_active, "previous_type": prev_type, "timer": state}

    def shutdown(self) -> None:
        """Stop any running timer cleanly during service stop."""
        with self._lock:
            self._cancel_locked()

    def status(self) -> Dict[str, Any]:
        with self._lock:
            if not self._active:
                return {
                    "active": False,
                    "timer_type": None,
                    "total_seconds": 0,
                    "remaining_seconds": 0,
                    "target_epoch": None,
                    "dry_run": self._power.dry_run,
                    "last_executed": self._last_executed,
                }
            remaining = max(0, int(round(self._deadline_monotonic - time.monotonic())))
            return {
                "active": True,
                "timer_type": self._timer_type,
                "total_seconds": self._total_seconds,
                "remaining_seconds": remaining,
                "target_epoch": self._target_epoch,
                "dry_run": self._power.dry_run,
                "last_executed": self._last_executed,
            }

    def _cancel_locked(self) -> None:
        if self._cancel_event is not None:
            self._cancel_event.set()
        self._cancel_event = None
        self._active = False
        self._timer_type = None
        self._total_seconds = 0
        self._deadline_monotonic = 0.0
        self._target_epoch = None

    def _run_countdown(
        self,
        action: str,
        deadline: float,
        cancel_event: threading.Event,
    ) -> None:
        while True:
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                break
            # Sleep in short slices so cancellation is instantaneous
            if cancel_event.wait(timeout=min(0.5, remaining)):
                return

        with self._lock:
            if cancel_event.is_set():
                return
            self._active = False
            self._timer_type = None
            self._total_seconds = 0
            self._deadline_monotonic = 0.0
            self._target_epoch = None
            self._cancel_event = None

        logger.info("Silent %s timer reached 0 — executing immediately", action)
        self._execute_action(action)
        self._notify(self.status())

    def _execute_action(self, action: str) -> Dict[str, Any]:
        if action == "shutdown":
            res = self._power.shutdown_now()
        else:
            res = self._power.restart_now()
        with self._lock:
            self._last_executed = res
        return res

    def _notify(self, state: Dict[str, Any]) -> None:
        if self._on_state_change is not None:
            try:
                self._on_state_change(state)
            except Exception:
                logger.exception("Timer state change callback failed")
