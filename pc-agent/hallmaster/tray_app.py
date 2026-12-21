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


def _create_tray_icon_image(connected: bool):
    from PIL import Image, ImageDraw
    import sys
    from pathlib import Path

    candidates = []
    if getattr(sys, "_MEIPASS", None):
        candidates.append(Path(sys._MEIPASS) / "app_icon.ico")
        candidates.append(Path(sys._MEIPASS) / "app_icon.png")
    candidates.append(Path(__file__).resolve().parent.parent / "app_icon.ico")
    candidates.append(Path(__file__).resolve().parent.parent / "app_icon.png")
    candidates.append(Path(sys.executable).resolve().parent / "app_icon.ico")
    for icon_path in candidates:
        if icon_path.is_file():
            try:
                resample = getattr(Image, "Resampling", Image).LANCZOS
                return Image.open(icon_path).convert("RGBA").resize((64, 64), resample)
            except Exception:
                pass

    size = 64
    img = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    draw = ImageDraw.Draw(img)
    ring_color = (56, 189, 248, 255) if connected else (148, 163, 184, 220)
    fill_color = (15, 23, 42, 235)
    draw.ellipse((4, 4, size - 4, size - 4), fill=fill_color, outline=ring_color, width=5)
    # Minimal "H" glyph in center
    glyph = (248, 250, 252, 255)
    draw.rectangle((18, 17, 25, 47), fill=glyph)
    draw.rectangle((39, 17, 46, 47), fill=glyph)
    draw.rectangle((25, 29, 39, 35), fill=ring_color)
    return img


class AdminPinDialogs:
    """Modal Tkinter dialogs for Admin PIN authorization and Settings management."""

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

    @staticmethod
    def show_settings_dialog(
        admin_pin: str,
        current_status: Dict[str, Any],
        ipc_client: TrayIpcClient,
    ) -> None:
        import tkinter as tk
        from tkinter import messagebox

        root = tk.Tk()
        root.title("Micro Soft Settings")
        root.geometry("420x350")
        root.resizable(False, False)
        root.attributes("-topmost", True)
        root.configure(bg="#0f172a")

        fg = "#f8fafc"
        muted = "#94a3b8"
        entry_bg = "#1e293b"

        def lbl(text: str, row: int) -> None:
            tk.Label(root, text=text, bg="#0f172a", fg=fg, anchor="w").grid(
                row=row, column=0, sticky="w", padx=16, pady=(10, 2)
            )

        lbl("PC Display Name:", 0)
        name_var = tk.StringVar(value=str(current_status.get("display_name", "")))
        tk.Entry(root, textvariable=name_var, bg=entry_bg, fg=fg, insertbackground=fg, width=36).grid(
            row=1, column=0, sticky="ew", padx=16
        )

        lbl("New Connection PIN (leave blank to keep):", 2)
        conn_pin_var = tk.StringVar()
        tk.Entry(root, textvariable=conn_pin_var, show="*", bg=entry_bg, fg=fg, insertbackground=fg, width=36).grid(
            row=3, column=0, sticky="ew", padx=16
        )

        lbl("New Admin PIN (leave blank to keep):", 4)
        new_admin_var = tk.StringVar()
        tk.Entry(root, textvariable=new_admin_var, show="*", bg=entry_bg, fg=fg, insertbackground=fg, width=36).grid(
            row=5, column=0, sticky="ew", padx=16
        )

        dry_run_var = tk.BooleanVar(value=bool(current_status.get("dry_run", False)))
        tk.Checkbutton(
            root,
            text="Dry-Run Mode (log power/lock actions without executing)",
            variable=dry_run_var,
            bg="#0f172a",
            fg=muted,
            selectcolor=entry_bg,
            activebackground="#0f172a",
            activeforeground=fg,
        ).grid(row=6, column=0, sticky="w", padx=16, pady=(12, 4))

        bt_state = current_status.get("bluetooth", {})
        info_txt = (
            f"HTTP Port: {current_status.get('http_port', 8765)}  |  "
            f"Bluetooth: {'Active' if bt_state.get('available') else 'Unavailable'}"
        )
        tk.Label(root, text=info_txt, bg="#0f172a", fg=muted).grid(row=7, column=0, sticky="w", padx=16, pady=(4, 12))

        def on_save() -> None:
            r1 = ipc_client.send_tray_request(
                "update_settings",
                {
                    "admin_pin": admin_pin,
                    "display_name": name_var.get().strip(),
                    "dry_run": dry_run_var.get(),
                },
            )
            if not r1.get("ok"):
                messagebox.showerror("Error", r1.get("message", "Failed updating settings"), parent=root)
                return

            new_conn = conn_pin_var.get().strip()
            new_adm = new_admin_var.get().strip()
            if new_conn or new_adm:
                r2 = ipc_client.send_tray_request(
                    "update_pins",
                    {
                        "admin_pin": admin_pin,
                        "new_connection_pin": new_conn or None,
                        "new_admin_pin": new_adm or None,
                    },
                )
                if not r2.get("ok"):
                    messagebox.showerror("Error", r2.get("message", "Failed updating PINs"), parent=root)
                    return

            messagebox.showinfo("Saved", "Micro Soft settings saved securely.", parent=root)
            root.destroy()

        btn_frame = tk.Frame(root, bg="#0f172a")
        btn_frame.grid(row=8, column=0, sticky="e", padx=16, pady=12)
        tk.Button(btn_frame, text="Cancel", command=root.destroy, width=10).pack(side="right", padx=(8, 0))
        tk.Button(btn_frame, text="Save", command=on_save, bg="#0284c7", fg="#ffffff", width=12).pack(side="right")

        root.columnconfigure(0, weight=1)
        root.mainloop()


class HallMasterTrayApp:
    """System Tray application with Admin PIN tamper protection."""

    def __init__(self, config: ConfigManager, *, dry_run: bool = False) -> None:
        self.config = config
        self.executor = DesktopActionExecutor(dry_run=dry_run or bool(config.get("dry_run", False)))
        self.ipc = TrayIpcClient(config, self.executor, on_connection_change=self._on_conn_change)
        self._icon = None
        self._dialog_queue: "queue.Queue[str]" = queue.Queue()
        self._stop_event = threading.Event()

    def _verify_admin_pin(self, title: str, prompt: str) -> Optional[str]:
        pin = AdminPinDialogs.prompt_admin_pin(title, prompt)
        if not pin:
            return None
        # Prefer verifying through HallMasterService IPC; fall back to local hash verification if service offline
        if self.ipc.connected:
            resp = self.ipc.send_tray_request("verify_admin_pin", {"admin_pin": pin})
            if resp.get("ok"):
                return pin
        else:
            if self.config.exists:
                self.config.reload()
                if self.config.verify_admin_pin(pin):
                    return pin
        AdminPinDialogs.show_message("Access Denied", "Incorrect Admin PIN.", error=True)
        return None

    def _on_conn_change(self, connected: bool) -> None:
        if self._icon is not None:
            try:
                self._icon.icon = _create_tray_icon_image(connected)
                self._icon.title = (
                    "Micro Soft (Connected)" if connected else "Micro Soft (Reconnecting...)"
                )
                self._icon.update_menu()
            except Exception:
                pass

    def _on_settings(self, icon, item) -> None:
        threading.Thread(target=self._open_settings_flow, daemon=True).start()

    def _open_settings_flow(self) -> None:
        if not self.ipc.connected:
            AdminPinDialogs.show_message(
                "Service Offline",
                "Micro Soft service is not reachable. Settings require the running service.",
                error=True,
            )
            return
        pin = self._verify_admin_pin("Admin PIN Required", "Enter Admin PIN to edit Micro Soft settings:")
        if not pin:
            return
        status_resp = self.ipc.send_tray_request("get_status")
        AdminPinDialogs.show_settings_dialog(pin, status_resp.get("data", {}), self.ipc)

    def _on_toggle_blackout(self, icon, item) -> None:
        threading.Thread(target=self._toggle_blackout_flow, daemon=True).start()

    def _toggle_blackout_flow(self) -> None:
        pin = self._verify_admin_pin("Admin PIN Required", "Enter Admin PIN to toggle screen blackout:")
        if not pin:
            return
        self.executor.execute("blackout_toggle", {})

    def _on_exit_tray(self, icon, item) -> None:
        threading.Thread(target=self._exit_flow, args=(False,), daemon=True).start()

    def _on_stop_service_and_exit(self, icon, item) -> None:
        threading.Thread(target=self._exit_flow, args=(True,), daemon=True).start()

    def _exit_flow(self, stop_service: bool) -> None:
        action_label = "stop Micro Soft service and exit" if stop_service else "exit Micro Soft"
        pin = self._verify_admin_pin("Admin PIN Required", f"Enter Admin PIN to {action_label}:")
        if not pin:
            return
        if stop_service and self.ipc.connected:
            self.ipc.send_tray_request("stop_service", {"admin_pin": pin})
        self.shutdown()

    def shutdown(self) -> None:
        self._stop_event.set()
        self.ipc.stop()
        self.executor.close()
        if self._icon is not None:
            try:
                self._icon.stop()
            except Exception:
                pass

    def run(self) -> None:
        import pystray

        self.ipc.start()
        menu = pystray.Menu(
            pystray.MenuItem(
                lambda _: "Micro Soft: Connected" if self.ipc.connected else "Micro Soft: Service Offline",
                lambda icon, item: None,
                enabled=False,
            ),
            pystray.Menu.SEPARATOR,
            pystray.MenuItem("Settings / Change PINs...", self._on_settings),
            pystray.MenuItem("Toggle Blackout...", self._on_toggle_blackout),
            pystray.Menu.SEPARATOR,
            pystray.MenuItem("Exit Tray (Admin PIN)...", self._on_exit_tray),
            pystray.MenuItem("Stop Service && Exit (Admin PIN)...", self._on_stop_service_and_exit),
        )
        self._icon = pystray.Icon(
            "MicroSoftTray",
            _create_tray_icon_image(False),
            "Micro Soft (Starting...)",
            menu=menu,
        )
        # Zero intrusive popups on launch
        self._icon.run()


def main(argv: Optional[list[str]] = None) -> int:
    parser = argparse.ArgumentParser(description="HallMaster All-Users Desktop Companion (System Tray)")
    parser.add_argument("--data-dir", type=str, default=None, help="Override config/log directory (dev/testing)")
    parser.add_argument("--dry-run", action="store_true", help="Do not trigger OS blackout/lock/audio hardware")
    parser.add_argument("--headless", action="store_true", help="Run IPC client without System Tray UI (testing)")
    args = parser.parse_args(argv)

    data_dir = Path(args.data_dir) if args.data_dir else None
    setup_logging("tray", log_dir=(data_dir / "logs") if data_dir else None, console=args.headless)
    cfg = ConfigManager(get_config_path(data_dir))

    if args.headless:
        executor = DesktopActionExecutor(dry_run=args.dry_run or bool(cfg.get("dry_run", False)))
        client = TrayIpcClient(cfg, executor)
        client.start()
        try:
            while True:
                time.sleep(0.5)
        except KeyboardInterrupt:
            pass
        finally:
            client.stop()
            executor.close()
        return 0

    app = HallMasterTrayApp(cfg, dry_run=args.dry_run)
    app.run()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
