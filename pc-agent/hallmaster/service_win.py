"""Native Windows Service (HallMasterService) + CLI management & console test runner.

Runs under LocalSystem with Startup=Automatic.
Supports:
- Windows Service lifecycle via pywin32 (`install`, `start`, `stop`, `remove`, `--startup auto`)
- `--init-config`: One-time secure PIN initialization called by `install.bat`
- `--verify-admin-pin`: Admin PIN verification gate called by `uninstall.bat`
- `--console`: Foreground local runner for home testing (supports `--data-dir` & `--dry-run`)
"""

from __future__ import annotations

import argparse
import asyncio
import getpass
import logging
import os
from pathlib import Path
import signal
import sys
import threading
from typing import Optional

from .config import ConfigManager, get_config_path, setup_logging
from .desktop_actions import DesktopActionExecutor
from .protocol import DEFAULT_DISCOVERY_PORT, DEFAULT_HTTP_PORT, DEFAULT_IPC_PORT
from .service_core import HallMasterServiceCore

SERVICE_NAME = "HallMasterService"
SERVICE_DISPLAY_NAME = "HallMaster Smart Hall PC Agent Service"
SERVICE_DESCRIPTION = (
    "Universal offline HallMaster PC controller providing LAN/Wi-Fi HTTP+WebSocket, "
    "UDP discovery, Classic Bluetooth RFCOMM, and silent countdown power management."
)

logger = logging.getLogger("hallmaster.service_win")


def _run_core_blocking(
    config: ConfigManager,
    stop_event: threading.Event,
    *,
    dry_run_override: Optional[bool] = None,
    enable_bluetooth_override: Optional[bool] = None,
    direct_desktop: bool = False,
) -> None:
    loop = asyncio.new_event_loop()
    asyncio.set_event_loop(loop)

    desktop_exec = DesktopActionExecutor(dry_run=bool(dry_run_override or config.get("dry_run", False))) if direct_desktop else None

    def _exec_direct(cmd: str, params: dict) -> dict:
        assert desktop_exec is not None
        if cmd == "__state__":
            return desktop_exec.current_state()
        return desktop_exec.execute(cmd, params)

    core = HallMasterServiceCore(
        config,
        dry_run_override=dry_run_override,
        enable_bluetooth_override=enable_bluetooth_override,
        direct_desktop_executor=_exec_direct if direct_desktop else None,
        on_stop_requested=stop_event.set,
    )

    async def _runner() -> None:
        await core.start()
        try:
            while not stop_event.is_set():
                await asyncio.sleep(0.25)
        finally:
            await core.stop()
            if desktop_exec is not None:
                desktop_exec.close()

    try:
        loop.run_until_complete(_runner())
    finally:
        loop.close()


try:
    import servicemanager
    import win32event
    import win32service
    import win32serviceutil

    HAS_PYWIN32 = True
except ImportError:
    HAS_PYWIN32 = False


if HAS_PYWIN32:

    class HallMasterWindowsService(win32serviceutil.ServiceFramework):
        _svc_name_ = SERVICE_NAME
        _svc_display_name_ = SERVICE_DISPLAY_NAME
        _svc_description_ = SERVICE_DESCRIPTION

        def __init__(self, args) -> None:
            super().__init__(args)
            self._hwait_stop = win32event.CreateEvent(None, 0, 0, None)
            self._stop_event = threading.Event()

        def SvcStop(self) -> None:
            self.ReportServiceStatus(win32service.SERVICE_STOP_PENDING)
            self._stop_event.set()
            win32event.SetEvent(self._hwait_stop)

        def SvcDoRun(self) -> None:
            setup_logging("service", console=False)
            servicemanager.LogMsg(
                servicemanager.EVENTLOG_INFORMATION_TYPE,
                servicemanager.PYS_SERVICE_STARTED,
                (self._svc_name_, ""),
            )
            try:
                cfg = ConfigManager()
                if not cfg.exists:
                    logger.error(
                        "Configuration file %s not found. Run install.bat to initialize Admin & Connection PINs.",
                        cfg.path,
                    )
                    return
                _run_core_blocking(cfg, self._stop_event)
            except Exception:
                logger.exception("Unhandled fatal error in HallMasterService")
            finally:
                servicemanager.LogMsg(
                    servicemanager.EVENTLOG_INFORMATION_TYPE,
                    servicemanager.PYS_SERVICE_STOPPED,
                    (self._svc_name_, ""),
                )


def _cmd_init_config(args: argparse.Namespace) -> int:
    cfg_path = get_config_path(args.data_dir)
    cfg = ConfigManager(cfg_path)

    admin_pin = os.environ.get("HALLMASTER_INIT_ADMIN_PIN", "").strip()
    conn_pin = os.environ.get("HALLMASTER_INIT_CONN_PIN", "").strip()

    if not admin_pin:
        admin_pin = getpass.getpass("Set Admin PIN (min 4 chars): ").strip()
        confirm = getpass.getpass("Confirm Admin PIN: ").strip()
        if admin_pin != confirm:
            print("ERROR: Admin PIN confirmation did not match.", file=sys.stderr)
            return 2

    if not conn_pin:
        conn_pin = getpass.getpass("Set Connection PIN (min 4 chars): ").strip()
        confirm = getpass.getpass("Confirm Connection PIN: ").strip()
        if conn_pin != confirm:
            print("ERROR: Connection PIN confirmation did not match.", file=sys.stderr)
            return 2

    try:
        cfg.initialize(
            admin_pin=admin_pin,
            connection_pin=conn_pin,
            display_name=args.display_name,
            http_port=args.http_port,
            discovery_port=args.discovery_port,
            ipc_port=args.ipc_port,
            dry_run=args.dry_run,
            enable_bluetooth=not args.no_bluetooth,
        )
    except ValueError as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        return 2

    print(f"Initialized HallMaster config securely at: {cfg.path}")
    return 0


def _cmd_verify_admin_pin(args: argparse.Namespace) -> int:
    cfg_path = get_config_path(args.data_dir)
    cfg = ConfigManager(cfg_path)
    if not cfg.exists:
        print(f"ERROR: Config not found at {cfg.path}", file=sys.stderr)
        return 3

    pin = os.environ.get("HALLMASTER_VERIFY_ADMIN_PIN", "").strip()
    if not pin:
        pin = getpass.getpass("Enter HallMaster Admin PIN: ").strip()

    if cfg.verify_admin_pin(pin):
        print("Admin PIN verified.")
        return 0
    print("ERROR: Invalid Admin PIN.", file=sys.stderr)
    return 2


def _cmd_console(args: argparse.Namespace) -> int:
    data_dir = Path(args.data_dir) if args.data_dir else None
    setup_logging("service", log_dir=(data_dir / "logs") if data_dir else None, console=True)
    cfg_path = get_config_path(data_dir)
    cfg = ConfigManager(cfg_path)
    if not cfg.exists:
        print(f"ERROR: Config not found at {cfg.path}. Initialize it first with --init-config.", file=sys.stderr)
        return 2

    if args.http_port != DEFAULT_HTTP_PORT or args.discovery_port != DEFAULT_DISCOVERY_PORT or args.ipc_port != DEFAULT_IPC_PORT:
        cfg.update({
            "http_port": args.http_port,
            "discovery_port": args.discovery_port,
            "ipc_port": args.ipc_port,
        })

    stop_event = threading.Event()

    def _sig_handler(signum, frame) -> None:
        logger.info("Received signal %s; shutting down...", signum)
        stop_event.set()

    signal.signal(signal.SIGINT, _sig_handler)
    signal.signal(signal.SIGTERM, _sig_handler)

    _run_core_blocking(
        cfg,
        stop_event,
        dry_run_override=True if args.dry_run else None,
        enable_bluetooth_override=False if args.no_bluetooth else None,
        direct_desktop=args.direct_desktop,
    )
    return 0


def main(argv: Optional[list[str]] = None) -> int:
    raw_args = list(sys.argv[1:] if argv is None else argv)

    # Custom CLI flags take precedence over pywin32 HandleCommandLine
    custom_modes = {"--init-config", "--verify-admin-pin", "--console"}
    if any(flag in raw_args for flag in custom_modes):
        parser = argparse.ArgumentParser(description="HallMaster PC Agent Service")
        parser.add_argument("--init-config", action="store_true", help="Initialize config.json with salted SHA-256 PINs")
        parser.add_argument("--verify-admin-pin", action="store_true", help="Verify saved Admin PIN (exit 0 if valid)")
        parser.add_argument("--console", action="store_true", help="Run service core in foreground console mode")
        parser.add_argument("--data-dir", type=str, default=None, help="Override data directory (dev/testing)")
        parser.add_argument("--display-name", type=str, default=None, help="Display name for this PC")
        parser.add_argument("--http-port", type=int, default=DEFAULT_HTTP_PORT)
        parser.add_argument("--discovery-port", type=int, default=DEFAULT_DISCOVERY_PORT)
        parser.add_argument("--ipc-port", type=int, default=DEFAULT_IPC_PORT)
        parser.add_argument("--dry-run", action="store_true", help="Log power/lock actions without executing them")
        parser.add_argument("--no-bluetooth", action="store_true", help="Disable Classic Bluetooth RFCOMM listener")
        parser.add_argument("--direct-desktop", action="store_true", help="Handle desktop commands directly without Tray IPC")
        parsed = parser.parse_args(raw_args)

        if parsed.init_config:
            return _cmd_init_config(parsed)
        if parsed.verify_admin_pin:
            return _cmd_verify_admin_pin(parsed)
        if parsed.console:
            return _cmd_console(parsed)

    if not HAS_PYWIN32:
        print("ERROR: pywin32 is required to run as a Windows Service.", file=sys.stderr)
        return 1

    if len(raw_args) == 0:
        # Invoked directly by Windows Service Control Manager (SCM)
        servicemanager.Initialize()
        servicemanager.PrepareToHostSingle(HallMasterWindowsService)
        servicemanager.StartServiceCtrlDispatcher()
        return 0

    win32serviceutil.HandleCommandLine(HallMasterWindowsService, argv=[sys.argv[0], *raw_args])
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
