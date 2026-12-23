"""Configuration management and logging setup for HallMaster PC Agent.

Production default paths (Target Hall PCs):
- Binaries: C:\\Program Files\\HallMaster
- Config & service logs: C:\\ProgramData\\HallMaster\\config.json

Development / Simulator override:
- Set HALLMASTER_DATA_DIR or pass explicit config_path to keep all dev files on E:\\HallMaster.
"""

from __future__ import annotations

import json
import logging
from logging.handlers import RotatingFileHandler
import os
from pathlib import Path
import socket
import threading
import uuid
from typing import Any, Dict, Optional

from .protocol import (
    BLUETOOTH_SERVICE_UUID,
    DEFAULT_DISCOVERY_PORT,
    DEFAULT_HTTP_PORT,
    DEFAULT_IPC_PORT,
)
from .security import generate_secret_token, hash_pin, verify_pin

PRODUCTION_PROGRAM_DIR = Path(r"C:\Program Files\Micro Soft")
PRODUCTION_DATA_DIR = Path(r"C:\ProgramData\Micro Soft")


def get_data_dir(override: Optional[str | Path] = None) -> Path:
    if override is not None:
        return Path(override)
    env_dir = os.environ.get("HALLMASTER_DATA_DIR")
    if env_dir:
        return Path(env_dir)
    return PRODUCTION_DATA_DIR


def get_config_path(data_dir: Optional[str | Path] = None) -> Path:
    return get_data_dir(data_dir) / "config.json"


def get_primary_mac() -> str:
    node = uuid.getnode()
    return ":".join(f"{(node >> shift) & 0xFF:02X}" for shift in range(40, -1, -8))


def setup_logging(
    component: str,
    *,
    log_dir: Optional[Path] = None,
    console: bool = False,
    level: int = logging.INFO,
) -> logging.Logger:
    logger = logging.getLogger("hallmaster")
    logger.setLevel(level)
    if logger.handlers:
        return logger

    formatter = logging.Formatter(
        "%(asctime)s [%(levelname)s] [%(name)s] %(message)s",
        datefmt="%Y-%m-%d %H:%M:%S",
    )

    if log_dir is None:
        env_dir = os.environ.get("HALLMASTER_DATA_DIR")
        if env_dir:
            log_dir = Path(env_dir) / "logs"
        elif component == "tray":
            # Standard users cannot write to C:\ProgramData\Micro Soft (protected via icacls)
            local_app_data = os.environ.get("LOCALAPPDATA")
            log_dir = (Path(local_app_data) / "Micro Soft" / "logs") if local_app_data else (PRODUCTION_DATA_DIR / "logs")
        else:
            log_dir = PRODUCTION_DATA_DIR / "logs"

    try:
        log_dir.mkdir(parents=True, exist_ok=True)
        file_handler = RotatingFileHandler(
            log_dir / f"{component}.log",
            maxBytes=2 * 1024 * 1024,
            backupCount=3,
            encoding="utf-8",
        )
        file_handler.setFormatter(formatter)
        logger.addHandler(file_handler)
    except OSError:
        # Fallback to stderr if log dir is read-only
        console = True

    if console:
        stream_handler = logging.StreamHandler()
        stream_handler.setFormatter(formatter)
        logger.addHandler(stream_handler)

    return logger


class ConfigManager:
    """Thread-safe manager for HallMaster shared configuration."""

    def __init__(self, config_path: Optional[str | Path] = None) -> None:
        self.path: Path = Path(config_path) if config_path else get_config_path()
        self._lock = threading.RLock()
        self._data: Dict[str, Any] = {}
        if self.path.exists():
            self.reload()

    @property
    def exists(self) -> bool:
        return self.path.exists()

    def reload(self) -> Dict[str, Any]:
        with self._lock:
            raw = self.path.read_text(encoding="utf-8")
            self._data = json.loads(raw)
            return dict(self._data)

    def get(self, key: str, default: Any = None) -> Any:
        with self._lock:
            return self._data.get(key, default)

    def snapshot(self) -> Dict[str, Any]:
        with self._lock:
            return dict(self._data)

    def initialize(
        self,
        *,
        admin_pin: str,
        connection_pin: str,
        display_name: Optional[str] = None,
        http_port: int = DEFAULT_HTTP_PORT,
        discovery_port: int = DEFAULT_DISCOVERY_PORT,
        ipc_port: int = DEFAULT_IPC_PORT,
        dry_run: bool = False,
        enable_bluetooth: bool = True,
        device_id: Optional[str] = None,
        firebase_url: Optional[str] = None,
        vault_key: Optional[str] = None,
    ) -> Dict[str, Any]:
        """Create or re-initialize config.json with salted SHA-256 PIN hashes."""
        hostname = socket.gethostname()
        mac = get_primary_mac()
        cfg: Dict[str, Any] = {
            "schema_version": 1,
            "device_id": device_id or str(uuid.uuid5(uuid.NAMESPACE_DNS, f"hallmaster:{mac}:{hostname}")),
            "mac": mac,
            "hostname": hostname,
            "display_name": (display_name or hostname).strip() or hostname,
            "http_port": int(http_port),
            "discovery_port": int(discovery_port),
            "ipc_port": int(ipc_port),
            "bt_uuid": BLUETOOTH_SERVICE_UUID,
            "enable_bluetooth": bool(enable_bluetooth),
            "dry_run": bool(dry_run),
            "admin_pin_hash": hash_pin(admin_pin),
            "connection_pin_hash": hash_pin(connection_pin),
            "ipc_token": generate_secret_token(32),
            "firebase_url": (firebase_url if firebase_url is not None else os.environ.get("HALLMASTER_INIT_FIREBASE_URL", "")).strip().rstrip("/"),
            "vault_key": (vault_key if vault_key is not None else os.environ.get("HALLMASTER_INIT_VAULT_KEY", "")).strip(),
            "cloud_enabled": bool((firebase_url if firebase_url is not None else os.environ.get("HALLMASTER_INIT_FIREBASE_URL", "")).strip() and len((vault_key if vault_key is not None else os.environ.get("HALLMASTER_INIT_VAULT_KEY", "")).strip()) >= 24),
        }
        with self._lock:
            self._data = cfg
            self._save_locked()
            return dict(self._data)

    def update(self, updates: Dict[str, Any]) -> Dict[str, Any]:
        """Update non-PIN settings atomically."""
        forbidden = {"admin_pin", "connection_pin"}
        for bad in forbidden:
            if bad in updates:
                raise ValueError(f"Plaintext key '{bad}' must never be stored in config.")
        with self._lock:
            self._data.update(updates)
            self._save_locked()
            return dict(self._data)

    def set_pins(
        self,
        *,
        new_admin_pin: Optional[str] = None,
        new_connection_pin: Optional[str] = None,
    ) -> None:
        with self._lock:
            if new_admin_pin is not None:
                self._data["admin_pin_hash"] = hash_pin(new_admin_pin)
            if new_connection_pin is not None:
                self._data["connection_pin_hash"] = hash_pin(new_connection_pin)
            self._save_locked()

    def verify_admin_pin(self, pin: str) -> bool:
        with self._lock:
            return verify_pin(pin, self._data.get("admin_pin_hash"))

    def verify_connection_pin(self, pin: str) -> bool:
        with self._lock:
            return verify_pin(pin, self._data.get("connection_pin_hash"))

    def _save_locked(self) -> None:
        self.path.parent.mkdir(parents=True, exist_ok=True)
        tmp_path = self.path.with_suffix(".json.tmp")
        tmp_path.write_text(
            json.dumps(self._data, indent=2, ensure_ascii=False),
            encoding="utf-8",
        )
        os.replace(tmp_path, self.path)
