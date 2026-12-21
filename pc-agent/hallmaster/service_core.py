"""Core HallMasterService runtime orchestrating LAN, UDP Discovery, Bluetooth RFCOMM, IPC, and Silent Timers."""

from __future__ import annotations

import asyncio
import logging
import socket
import time
from typing import Any, Callable, Dict, Optional

from .bt_server import BluetoothRfcommServer
from .config import ConfigManager
from .discovery import UdpDiscoveryResponder
from .ipc import ServiceIpcServer
from .lan_server import LanServer
from .power import PowerController
from .protocol import (
    AGENT_VERSION,
    ALL_COMMANDS,
    BLUETOOTH_SERVICE_UUID,
    COMMAND_CANCEL_TIMER,
    COMMAND_RESTART,
    COMMAND_SHUTDOWN,
    COMMAND_SLEEP,
    COMMAND_STATUS,
    DESKTOP_COMMANDS,
    DEFAULT_DISCOVERY_PORT,
    DEFAULT_HTTP_PORT,
    DEFAULT_IPC_PORT,
    make_response,
)
from .timer_engine import SilentTimerEngine

logger = logging.getLogger("hallmaster.service")


class HallMasterServiceCore:
    """Asyncio-based service core usable inside Windows Service, console mode, or simulator."""

    def __init__(
        self,
        config: ConfigManager,
        *,
        dry_run_override: Optional[bool] = None,
        enable_bluetooth_override: Optional[bool] = None,
        enable_discovery: bool = True,
        enable_ipc: bool = True,
        bind_host: str = "0.0.0.0",
        direct_desktop_executor: Optional[Callable[[str, Dict[str, Any]], Dict[str, Any]]] = None,
        on_stop_requested: Optional[Callable[[], None]] = None,
    ) -> None:
        self.config = config
        self._bind_host = bind_host
        self._enable_discovery = enable_discovery
        self._enable_ipc = enable_ipc
        self._direct_desktop_executor = direct_desktop_executor
        self._on_stop_requested = on_stop_requested
        self._started_at = time.time()

        cfg = config.snapshot()
        dry_run = bool(cfg.get("dry_run", False)) if dry_run_override is None else bool(dry_run_override)
        self.enable_bluetooth = (
            bool(cfg.get("enable_bluetooth", True))
            if enable_bluetooth_override is None
            else bool(enable_bluetooth_override)
        )

        self.power = PowerController(dry_run=dry_run)
        self.timer_engine = SilentTimerEngine(self.power, on_state_change=self._on_timer_change)

        self.http_port = int(cfg.get("http_port", DEFAULT_HTTP_PORT))
        self.discovery_port = int(cfg.get("discovery_port", DEFAULT_DISCOVERY_PORT))
        self.ipc_port = int(cfg.get("ipc_port", DEFAULT_IPC_PORT))

        self.lan_server = LanServer(
            handle_command=self.handle_external_command,
            get_health=self.get_public_info,
            port=self.http_port,
            bind_host=self._bind_host,
        )
        self.discovery: Optional[UdpDiscoveryResponder] = None
        if self._enable_discovery:
            self.discovery = UdpDiscoveryResponder(
                self.get_public_info,
                port=self.discovery_port,
                bind_host=self._bind_host,
            )

        self.ipc_server: Optional[ServiceIpcServer] = None
        if self._enable_ipc:
            self.ipc_server = ServiceIpcServer(
                port=self.ipc_port,
                get_token=lambda: str(self.config.get("ipc_token", "")),
                on_tray_request=self._handle_tray_request,
            )

        self.bt_server: Optional[BluetoothRfcommServer] = None
        self._loop: Optional[asyncio.AbstractEventLoop] = None

    @property
    def device_id(self) -> str:
        return str(self.config.get("device_id", "unknown-pc"))

    @property
    def hostname(self) -> str:
        return str(self.config.get("hostname", socket.gethostname()))

    @property
    def display_name(self) -> str:
        return str(self.config.get("display_name", self.hostname))

    async def start(self) -> None:
        self._loop = asyncio.get_running_loop()
        if self.ipc_server is not None:
            await self.ipc_server.start()
        await self.lan_server.start()
        if self.discovery is not None:
            await self.discovery.start()
        if self.enable_bluetooth:
            self.bt_server = BluetoothRfcommServer(
                handle_command=self.handle_external_command,
                loop=self._loop,
                service_uuid=str(self.config.get("bt_uuid", BLUETOOTH_SERVICE_UUID)),
            )
            self.bt_server.start()
        logger.info(
            "HallMasterServiceCore ready (name=%s, http=%d, discovery=%s, ipc=%s, bt=%s, dry_run=%s)",
            self.display_name,
            self.http_port,
            self.discovery_port if self.discovery else "off",
            self.ipc_port if self.ipc_server else "off",
            self.bt_server.available if self.bt_server else False,
            self.power.dry_run,
        )

    async def stop(self) -> None:
        logger.info("Stopping HallMasterServiceCore (%s)...", self.display_name)
        self.timer_engine.shutdown()
        if self.bt_server is not None:
            self.bt_server.stop()
            self.bt_server = None
        if self.discovery is not None:
            await self.discovery.stop()
        await self.lan_server.stop()
        if self.ipc_server is not None:
            await self.ipc_server.stop()

    def get_public_info(self) -> Dict[str, Any]:
        """Public non-sensitive metadata exposed over /health and UDP 8766 discovery."""
        bt_info = self.bt_server.status_info() if self.bt_server else {"available": False, "uuid": BLUETOOTH_SERVICE_UUID, "address": None}
        return {
            "device_id": self.device_id,
            "mac": self.config.get("mac", ""),
            "hostname": self.hostname,
            "display_name": self.display_name,
            "http_port": self.http_port,
            "bt_uuid": bt_info.get("uuid", BLUETOOTH_SERVICE_UUID),
            "bt_available": bool(bt_info.get("available", False)),
            "bt_address": bt_info.get("address"),
            "agent_version": AGENT_VERSION,
            "dry_run": self.power.dry_run,
            "os": "Windows",
        }

    def get_full_status(self) -> Dict[str, Any]:
        sessions = self.ipc_server.active_sessions() if self.ipc_server else []
        blackout_active = any(s.get("blackout_active") for s in sessions)
        volume = sessions[-1].get("volume") if sessions else None
        muted = sessions[-1].get("muted") if sessions else None

        if self._direct_desktop_executor is not None:
            try:
                snap = self._direct_desktop_executor("__state__", {})
                if isinstance(snap, dict):
                    blackout_active = bool(snap.get("blackout_active", blackout_active))
                    volume = snap.get("volume", volume)
                    muted = snap.get("muted", muted)
            except Exception:
                pass

        return {
            "device_id": self.device_id,
            "hostname": self.hostname,
            "display_name": self.display_name,
            "agent_version": AGENT_VERSION,
            "uptime_seconds": int(time.time() - self._started_at),
            "dry_run": self.power.dry_run,
            "http_port": self.http_port,
            "tray_connected": bool(self.ipc_server.tray_connected) if self.ipc_server else (self._direct_desktop_executor is not None),
            "active_sessions": len(sessions),
            "blackout_active": blackout_active,
            "volume": volume,
            "muted": muted,
            "bluetooth": self.bt_server.status_info() if self.bt_server else {"available": False, "uuid": BLUETOOTH_SERVICE_UUID},
            "timer": self.timer_engine.status(),
            "last_power_action": self.power.last_action,
        }

    async def handle_external_command(self, payload: Dict[str, Any], source: str) -> Dict[str, Any]:
        """Authenticate Connection PIN and execute any Wi-Fi or Bluetooth command."""
        command = str(payload.get("command", "")).strip().lower()
        request_id = payload.get("request_id")
        pin = str(payload.get("pin", ""))

        if not self.config.verify_connection_pin(pin):
            logger.warning("Rejected unauthorized command '%s' from %s (invalid Connection PIN)", command, source)
            return make_response(
                False,
                command or "unknown",
                "Invalid Connection PIN.",
                device_id=self.device_id,
                hostname=self.hostname,
                request_id=request_id,
                error_code="UNAUTHORIZED",
            )

        if command not in ALL_COMMANDS:
            return make_response(
                False,
                command or "unknown",
                f"Unknown command: '{command}'",
                device_id=self.device_id,
                hostname=self.hostname,
                request_id=request_id,
                error_code="UNKNOWN_COMMAND",
            )

        params = payload.get("params")
        if not isinstance(params, dict):
            params = {}
        # Also merge convenience top-level fields
        merged_params = dict(params)
        for key in ("delay_seconds", "minutes", "level", "volume", "step", "enabled", "muted"):
            if key in payload and key not in merged_params:
                merged_params[key] = payload[key]

        logger.info("Executing command '%s' from %s (params=%s)", command, source, merged_params)

        if command == COMMAND_STATUS:
            return make_response(
                True,
                command,
                "OK",
                device_id=self.device_id,
                hostname=self.hostname,
                request_id=request_id,
                data=self.get_full_status(),
            )

        if command in (COMMAND_SHUTDOWN, COMMAND_RESTART):
            delay_seconds = 0
            if "delay_seconds" in merged_params and merged_params["delay_seconds"] is not None:
                delay_seconds = max(0, int(merged_params["delay_seconds"]))
            elif "minutes" in merged_params and merged_params["minutes"] is not None:
                delay_seconds = max(0, int(float(merged_params["minutes"]) * 60))

            res = self.timer_engine.arm(command, delay_seconds)
            if res["immediate"]:
                msg = f"Immediate {command} executed" + (" (dry-run)" if self.power.dry_run else "")
            else:
                msg = f"Silent {command} timer armed for {delay_seconds}s"
            return make_response(
                True,
                command,
                msg,
                device_id=self.device_id,
                hostname=self.hostname,
                request_id=request_id,
                data=res,
            )

        if command == COMMAND_CANCEL_TIMER:
            res = self.timer_engine.cancel()
            msg = "Active timer cancelled" if res["was_active"] else "No active timer to cancel"
            return make_response(
                True,
                command,
                msg,
                device_id=self.device_id,
                hostname=self.hostname,
                request_id=request_id,
                data=res,
            )

        if command == COMMAND_SLEEP:
            res = self.power.sleep_now()
            return make_response(
                bool(res.get("executed", False)),
                command,
                res.get("detail", "Sleep executed"),
                device_id=self.device_id,
                hostname=self.hostname,
                request_id=request_id,
                data=res,
            )

        if command in DESKTOP_COMMANDS:
            if self._direct_desktop_executor is not None:
                res = self._direct_desktop_executor(command, merged_params)
            elif self.ipc_server is not None:
                res = await self.ipc_server.dispatch_desktop_command(command, merged_params)
            else:
                res = {
                    "ok": False,
                    "error_code": "NO_ACTIVE_TRAY",
                    "message": "Desktop IPC is disabled.",
                }

            return make_response(
                bool(res.get("ok", False)),
                command,
                str(res.get("message", "")),
                device_id=self.device_id,
                hostname=self.hostname,
                request_id=request_id,
                data=res.get("data"),
                error_code=res.get("error_code"),
            )

        return make_response(
            False,
            command,
            "Unhandled command",
            device_id=self.device_id,
            hostname=self.hostname,
            request_id=request_id,
            error_code="INTERNAL_ERROR",
        )

    async def _handle_tray_request(self, msg: Dict[str, Any]) -> Dict[str, Any]:
        """Handle privileged requests from HallMasterTray (verified with Admin PIN)."""
        action = msg.get("action")

        if action == "get_status":
            return {"ok": True, "data": self.get_full_status()}

        admin_pin = str(msg.get("admin_pin", ""))
        if not self.config.verify_admin_pin(admin_pin):
            logger.warning("Rejected Tray admin action '%s': invalid Admin PIN", action)
            return {"ok": False, "error_code": "INVALID_ADMIN_PIN", "message": "Incorrect Admin PIN."}

        if action == "verify_admin_pin":
            return {"ok": True, "message": "Admin PIN verified."}

        if action == "update_settings":
            updates: Dict[str, Any] = {}
            if "display_name" in msg and str(msg["display_name"]).strip():
                updates["display_name"] = str(msg["display_name"]).strip()
            if "dry_run" in msg:
                updates["dry_run"] = bool(msg["dry_run"])
                self.power.dry_run = bool(msg["dry_run"])
            if updates:
                self.config.update(updates)
            return {"ok": True, "message": "Settings updated.", "data": self.get_full_status()}

        if action == "update_pins":
            new_admin = msg.get("new_admin_pin")
            new_conn = msg.get("new_connection_pin")
            try:
                self.config.set_pins(
                    new_admin_pin=str(new_admin) if new_admin else None,
                    new_connection_pin=str(new_conn) if new_conn else None,
                )
            except ValueError as exc:
                return {"ok": False, "error_code": "BAD_PIN", "message": str(exc)}
            return {"ok": True, "message": "PINs updated securely."}

        if action == "stop_service":
            logger.warning("Authorized service stop requested via Tray with valid Admin PIN")
            if self._on_stop_requested is not None:
                self._loop.call_soon(self._on_stop_requested)  # type: ignore[union-attr]
            return {"ok": True, "message": "Service stop initiated."}

        return {"ok": False, "error_code": "UNKNOWN_ACTION", "message": f"Unknown tray action: {action}"}

    def _on_timer_change(self, timer_state: Dict[str, Any]) -> None:
        if self._loop is not None and not self._loop.is_closed():
            asyncio.run_coroutine_threadsafe(
                self.lan_server.broadcast_event({"event": "timer_update", "timer": timer_state}),
                self._loop,
            )
