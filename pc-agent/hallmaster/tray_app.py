"""HallMasterTray — All-Users Windows Desktop Companion for HallMasterService.

Auto-started for every logged-in Windows user via:
  HKLM\\SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\Run -> HallMasterTray

Responsibilities:
- Displays a quiet, transparent System Tray icon (zero intrusive popups).
- Connects over 127.0.0.1 to HallMasterService using the shared ipc_token.
- Executes active-session desktop commands (blackout_toggle, volume, slide, media, lock).
- Requires the Admin PIN before allowing Exit, Settings edits, changing PINs, or stopping the agent.
"""

from __future__ import annotations

import sys
import argparse
import getpass
import json
import logging
import os
from pathlib import Path
import queue
import socket
import threading
import time
import uuid
from typing import Any, Callable, Dict, Optional

from .config import ConfigManager, get_config_path, setup_logging
from .desktop_actions import DesktopActionExecutor
from .protocol import DEFAULT_IPC_PORT

logger = logging.getLogger("hallmaster.tray")


def _get_current_session_id() -> Optional[int]:
    try:
        import ctypes

        session_id = ctypes.c_uint32(0)
        pid = os.getpid()
        if ctypes.windll.kernel32.ProcessIdToSessionId(pid, ctypes.byref(session_id)):
            return int(session_id.value)
    except Exception:
        pass
    return None


class TrayIpcClient:
    """Persistent auto-reconnecting 127.0.0.1 IPC client linking HallMasterTray to HallMasterService."""

    def __init__(
        self,
        config: ConfigManager,
        executor: DesktopActionExecutor,
        *,
        on_connection_change: Optional[Callable[[bool], None]] = None,
    ) -> None:
        self.config = config
        self.executor = executor
        self._on_connection_change = on_connection_change

        self._stop_event = threading.Event()
        self._thread: Optional[threading.Thread] = None
        self._sock_lock = threading.Lock()
        self._sock: Optional[socket.socket] = None
        self._connected = False

        self._pending_lock = threading.Lock()
        self._pending: Dict[str, tuple[threading.Event, list[Dict[str, Any]]]] = {}

    @property
    def connected(self) -> bool:
        return self._connected

    def start(self) -> None:
        self._stop_event.clear()
        self._thread = threading.Thread(target=self._run_loop, name="HallMasterTrayIPC", daemon=True)
        self._thread.start()

    def stop(self) -> None:
        self._stop_event.set()
        self._close_socket()
        if self._thread is not None and self._thread.is_alive():
            self._thread.join(timeout=2.5)

    def send_tray_request(self, action: str, extra: Optional[Dict[str, Any]] = None, timeout: float = 5.0) -> Dict[str, Any]:
        """Send an authenticated request from HallMasterTray to HallMasterService (running as SYSTEM)."""
        if not self._connected:
            return {"ok": False, "error_code": "SERVICE_OFFLINE", "message": "HallMasterService is not connected."}

        req_id = uuid.uuid4().hex
        ev = threading.Event()
        holder: list[Dict[str, Any]] = []
        with self._pending_lock:
            self._pending[req_id] = (ev, holder)

        payload: Dict[str, Any] = {"kind": "tray_request", "id": req_id, "action": action}
        if extra:
            payload.update(extra)

        try:
            self._send_json(payload)
            if not ev.wait(timeout=timeout):
                return {"ok": False, "error_code": "TIMEOUT", "message": "Timed out waiting for HallMasterService."}
            return holder[0] if holder else {"ok": False, "message": "Empty response"}
        except Exception as exc:
            return {"ok": False, "error_code": "IPC_ERROR", "message": str(exc)}
        finally:
            with self._pending_lock:
                self._pending.pop(req_id, None)

    def _set_connected(self, value: bool) -> None:
        if self._connected != value:
            self._connected = value
            if self._on_connection_change is not None:
                try:
                    self._on_connection_change(value)
                except Exception:
                    pass

    def _close_socket(self) -> None:
        with self._sock_lock:
            if self._sock is not None:
                try:
                    self._sock.close()
                except Exception:
                    pass
                self._sock = None
        self._set_connected(False)

    def _send_json(self, payload: Dict[str, Any]) -> None:
        raw = (json.dumps(payload, ensure_ascii=False) + "\n").encode("utf-8")
        with self._sock_lock:
            if self._sock is None:
                raise ConnectionError("Not connected to HallMasterService")
            self._sock.sendall(raw)

    def _run_loop(self) -> None:
        while not self._stop_event.is_set():
            try:
                if self.config.exists:
                    self.config.reload()
                ipc_port = int(self.config.get("ipc_port", DEFAULT_IPC_PORT))
                token = str(self.config.get("ipc_token", ""))
                if not token:
                    self._stop_event.wait(2.0)
                    continue

                sock = socket.create_connection(("127.0.0.1", ipc_port), timeout=3.0)
                sock.settimeout(2.0)
                with self._sock_lock:
                    self._sock = sock

                hello = {
                    "kind": "hello",
                    "token": token,
                    "username": getpass.getuser(),
                    "session_id": _get_current_session_id(),
                }
                self._send_json(hello)

                recv_buf = bytearray()

                def _recv_line() -> Optional[str]:
                    while b"\n" not in recv_buf:
                        chunk = sock.recv(4096)
                        if not chunk:
                            return None
                        recv_buf.extend(chunk)
                    nl = recv_buf.index(b"\n")
                    line_bytes = bytes(recv_buf[:nl])
                    del recv_buf[: nl + 1]
                    return line_bytes.decode("utf-8")

                ack_line = _recv_line()
                if not ack_line:
                    raise ConnectionError("Service closed connection before hello_ack")
                ack = json.loads(ack_line)
                if not ack.get("ok"):
                    raise PermissionError(f"IPC auth failed: {ack.get('error')}")

                self._set_connected(True)
                logger.info("Connected to HallMasterService IPC on 127.0.0.1:%d", ipc_port)

                last_hb = time.monotonic()
                while not self._stop_event.is_set():
                    try:
                        line = _recv_line()
                    except socket.timeout:
                        if time.monotonic() - last_hb >= 10.0:
                            self._send_json({"kind": "heartbeat", "state": self.executor.current_state()})
                            last_hb = time.monotonic()
                        continue
                    if line is None:
                        break
                    line = line.strip()
                    if not line:
                        continue
                    msg = json.loads(line)
                    self._handle_message(msg)
            except Exception as exc:
                logger.debug("IPC connection retry pending: %s", exc)
            finally:
                self._close_socket()
            self._stop_event.wait(2.0)

    def _handle_message(self, msg: Dict[str, Any]) -> None:
        kind = msg.get("kind")
        if kind == "service_command":
            req_id = msg.get("id")
            command = str(msg.get("command", ""))
            params = msg.get("params") if isinstance(msg.get("params"), dict) else {}
            result = self.executor.execute(command, params)
            self._send_json({"kind": "command_result", "id": req_id, "result": result})
        elif kind == "tray_response":
            req_id = msg.get("id")
            result = msg.get("result", {})
            with self._pending_lock:
                entry = self._pending.get(req_id)
                if entry is not None:
                    ev, holder = entry
                    holder.append(result)
                    ev.set()



import ctypes
from ctypes import wintypes
import webbrowser
from .protocol import DEFAULT_HTTP_PORT

WM_HOTKEY = 0x0312
WM_QUIT = 0x0012
MOD_ALT = 0x0001
MOD_CONTROL = 0x0002
MOD_SHIFT = 0x0004
MOD_NOREPEAT = 0x4000
VK_M = 0x4D
HOTKEY_ID = 1042


class AdminPinDialogs:
    @staticmethod
    def prompt_admin_pin(title: str, prompt: str) -> Optional[str]:
        import tkinter as tk
        from tkinter import simpledialog

        root = tk.Tk()
        root.withdraw()
        root.attributes("-topmost", True)
        try:
            pin = simpledialog.askstring(title, prompt, show="*", parent=root)
            return pin.strip() if pin is not None else None
        finally:
            root.destroy()

    @staticmethod
    def show_message(title: str, message: str, *, error: bool = False) -> None:
        import tkinter as tk
        from tkinter import messagebox

        root = tk.Tk()
        root.withdraw()
        root.attributes("-topmost", True)
        try:
            if error:
                messagebox.showerror(title, message, parent=root)
            else:
                messagebox.showinfo(title, message, parent=root)
        finally:
            root.destroy()


class HallMasterTrayApp:
    """Zero-footprint stealth background companion with Ctrl+Alt+Shift+M secret hotkey."""

    def __init__(self, config: ConfigManager, *, dry_run: bool = False) -> None:
        self.config = config
        self.executor = DesktopActionExecutor(dry_run=dry_run or bool(config.get("dry_run", False)))
        self.ipc = TrayIpcClient(config, self.executor)
        self._stop_event = threading.Event()
        self._dialog_lock = threading.Lock()
        self._win_thread_id: Optional[int] = None

    def _on_hotkey_pressed(self) -> None:
        if not self._dialog_lock.acquire(blocking=False):
            return
        try:
            if not self.ipc.connected:
                AdminPinDialogs.show_message("Micro Soft", "Service is currently offline.", error=True)
                return
            pin = AdminPinDialogs.prompt_admin_pin("Micro Soft", "Enter Admin PIN:")
            if not pin:
                return
            resp = self.ipc.send_tray_request("create_admin_session", {"admin_pin": pin})
            if not resp.get("ok"):
                AdminPinDialogs.show_message("Access Denied", str(resp.get("message", "Invalid Admin PIN.")), error=True)
                return
            token = resp.get("token", "")
            port = int(resp.get("http_port", self.config.get("http_port", DEFAULT_HTTP_PORT)))
            webbrowser.open(f"http://127.0.0.1:{port}/admin?t={token}")
        finally:
            self._dialog_lock.release()

    def shutdown(self) -> None:
        self._stop_event.set()
        self.ipc.stop()
        self.executor.close()
        if sys.platform == "win32" and self._win_thread_id:
            try:
                ctypes.windll.user32.PostThreadMessageW(self._win_thread_id, WM_QUIT, 0, 0)
            except Exception:
                pass

    def run(self) -> None:
        self.ipc.start()
        if sys.platform != "win32":
            self._stop_event.wait()
            return

        user32 = ctypes.windll.user32
        self._win_thread_id = ctypes.windll.kernel32.GetCurrentThreadId()
        registered = bool(user32.RegisterHotKey(None, HOTKEY_ID, MOD_CONTROL | MOD_ALT | MOD_SHIFT | MOD_NOREPEAT, VK_M))
        if registered:
            logger.info("Stealth mode active (zero tray icon). Secret hotkey Ctrl+Alt+Shift+M registered.")
        else:
            logger.warning("Could not register Ctrl+Alt+Shift+M hotkey; local /admin URL remains available.")

        msg = wintypes.MSG()
        try:
            while not self._stop_event.is_set():
                ret = user32.GetMessageW(ctypes.byref(msg), None, 0, 0)
                if ret <= 0:
                    break
                if msg.message == WM_HOTKEY and msg.wParam == HOTKEY_ID:
                    threading.Thread(target=self._on_hotkey_pressed, daemon=True).start()
                user32.TranslateMessage(ctypes.byref(msg))
                user32.DispatchMessageW(ctypes.byref(msg))
        finally:
            if registered:
                user32.UnregisterHotKey(None, HOTKEY_ID)
            self.ipc.stop()
            self.executor.close()


def main(argv: Optional[list[str]] = None) -> int:
    parser = argparse.ArgumentParser(description="Micro Soft Stealth Desktop Companion")
    parser.add_argument("--data-dir", type=str, default=None, help="Override config/log directory")
    parser.add_argument("--dry-run", action="store_true", help="Do not trigger OS blackout/lock/audio hardware")
    args = parser.parse_args(argv)

    setup_logging("tray", console=bool(args.dry_run))
    cfg = ConfigManager(get_config_path(args.data_dir))
    app = HallMasterTrayApp(cfg, dry_run=args.dry_run)
    app.run()
    return 0
