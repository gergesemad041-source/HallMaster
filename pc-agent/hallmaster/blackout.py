"""Multi-monitor pure-black topmost screen blackout overlay for HallMasterTray."""

from __future__ import annotations

import ctypes
import logging
import queue
import sys
import threading
from typing import Optional, Tuple

logger = logging.getLogger("hallmaster.blackout")

SM_XVIRTUALSCREEN = 76
SM_YVIRTUALSCREEN = 77
SM_CXVIRTUALSCREEN = 78
SM_CYVIRTUALSCREEN = 79


def get_virtual_screen_bounds() -> Tuple[int, int, int, int]:
    """Return (x, y, width, height) covering all connected monitors on Windows."""
    if sys.platform == "win32":
        user32 = ctypes.windll.user32
        try:
            user32.SetProcessDPIAware()
        except Exception:
            pass
        x = int(user32.GetSystemMetrics(SM_XVIRTUALSCREEN))
        y = int(user32.GetSystemMetrics(SM_YVIRTUALSCREEN))
        w = int(user32.GetSystemMetrics(SM_CXVIRTUALSCREEN))
        h = int(user32.GetSystemMetrics(SM_CYVIRTUALSCREEN))
        if w > 0 and h > 0:
            return (x, y, w, h)
    return (0, 0, 1920, 1080)


class BlackoutOverlay:
    """Thread-safe multi-monitor pure-black topmost overlay controller."""

    def __init__(self, *, dry_run: bool = False) -> None:
        self.dry_run = bool(dry_run)
        self._lock = threading.RLock()
        self._active = False
        self._cmd_queue: "queue.Queue[str]" = queue.Queue()
        self._ui_thread: Optional[threading.Thread] = None
        self._stop_event = threading.Event()

    @property
    def active(self) -> bool:
        with self._lock:
            return self._active

    def toggle(self, enabled: Optional[bool] = None) -> bool:
        with self._lock:
            target = (not self._active) if enabled is None else bool(enabled)
            if self.dry_run:
                self._active = target
                logger.info("[DRY-RUN] Blackout overlay -> %s", "ON" if target else "OFF")
                return self._active

            self._ensure_ui_thread()
            self._active = target
            self._cmd_queue.put("show" if target else "hide")
            return self._active

    def close(self) -> None:
        self._stop_event.set()
        self._cmd_queue.put("quit")
        if self._ui_thread is not None and self._ui_thread.is_alive():
            self._ui_thread.join(timeout=2.0)

    def _ensure_ui_thread(self) -> None:
        if self._ui_thread is not None and self._ui_thread.is_alive():
            return
        self._stop_event.clear()
        self._ui_thread = threading.Thread(
            target=self._run_tk_loop,
            name="HallMasterBlackoutUI",
            daemon=True,
        )
        self._ui_thread.start()

    def _run_tk_loop(self) -> None:
        try:
            import tkinter as tk
        except Exception as exc:
            logger.error("Tkinter unavailable for blackout overlay: %s", exc)
            return

        root = tk.Tk()
        root.withdraw()
        root.overrideredirect(True)
        root.configure(bg="#000000", cursor="none")
        root.attributes("-topmost", True)

        visible = False

        def apply_bounds() -> None:
            x, y, w, h = get_virtual_screen_bounds()
            geom = f"{w}x{h}{x:+d}{y:+d}"
            root.geometry(geom)

        def poll_queue() -> None:
            nonlocal visible
            try:
                while True:
                    cmd = self._cmd_queue.get_nowait()
                    if cmd == "show":
                        apply_bounds()
                        root.deiconify()
                        root.lift()
                        root.attributes("-topmost", True)
                        root.focus_force()
                        visible = True
                        logger.info("Blackout overlay shown across all monitors")
                    elif cmd == "hide":
                        root.withdraw()
                        visible = False
                        logger.info("Blackout overlay hidden")
                    elif cmd == "quit":
                        root.destroy()
                        return
            except queue.Empty:
                pass

            if visible:
                # Re-assert topmost over full-screen PowerPoint/video players
                try:
                    root.attributes("-topmost", True)
                    root.lift()
                except Exception:
                    pass

            if not self._stop_event.is_set():
                root.after(120, poll_queue)
            else:
                root.destroy()

        root.after(50, poll_queue)
        try:
            root.mainloop()
        except Exception:
            logger.debug("Blackout UI loop exited", exc_info=True)
