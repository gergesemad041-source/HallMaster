"""Shared wire protocol constants and helpers for HallMaster PC Agent."""

from __future__ import annotations

import time
from typing import Any, Dict, Optional

AGENT_VERSION = "1.1.4"

# Network ports
DEFAULT_HTTP_PORT = 8765
DEFAULT_DISCOVERY_PORT = 8766
DEFAULT_IPC_PORT = 8764

# Discovery magic
DISCOVERY_REQUEST_MAGIC = "HALLMASTER_DISCOVER"
DISCOVERY_RESPONSE_TYPE = "HALLMASTER_AGENT"

# Classic Bluetooth RFCOMM fixed Service UUID (shared with Android Controller App)
BLUETOOTH_SERVICE_UUID = "8a7c3e10-5b42-4d91-9f3a-2c1e8b4d6a01"
BLUETOOTH_SERVICE_NAME = "HallMaster PC Agent"

# Supported external commands (identical across Wi-Fi HTTP/WS and Bluetooth RFCOMM)
COMMAND_SHUTDOWN = "shutdown"
COMMAND_RESTART = "restart"
COMMAND_SLEEP = "sleep"
COMMAND_LOCK = "lock"
COMMAND_CANCEL_TIMER = "cancel_timer"
COMMAND_VOLUME_UP = "volume_up"
COMMAND_VOLUME_DOWN = "volume_down"
COMMAND_VOLUME_MUTE = "volume_mute"
COMMAND_SET_VOLUME = "set_volume"
COMMAND_MEDIA_PLAY_PAUSE = "media_play_pause"
COMMAND_SLIDE_NEXT = "slide_next"
COMMAND_SLIDE_PREV = "slide_prev"
COMMAND_BLACKOUT_TOGGLE = "blackout_toggle"
COMMAND_STATUS = "status"

COMMAND_GET_SCHEDULES = "get_schedules"
COMMAND_UPSERT_SCHEDULE = "upsert_schedule"
COMMAND_DELETE_SCHEDULE = "delete_schedule"
COMMAND_SET_SCHEDULES = "set_schedules"
COMMAND_STOP_ALL_SCHEDULES = "stop_all_schedules"
COMMAND_UNINSTALL_AGENT = "uninstall_agent"

ADMIN_PROTECTED_COMMANDS = frozenset({
    COMMAND_UPSERT_SCHEDULE,
    COMMAND_DELETE_SCHEDULE,
    COMMAND_SET_SCHEDULES,
    COMMAND_STOP_ALL_SCHEDULES,
    COMMAND_UNINSTALL_AGENT,
})


ALL_COMMANDS = frozenset({
    COMMAND_SHUTDOWN,
    COMMAND_RESTART,
    COMMAND_SLEEP,
    COMMAND_LOCK,
    COMMAND_CANCEL_TIMER,
    COMMAND_VOLUME_UP,
    COMMAND_VOLUME_DOWN,
    COMMAND_VOLUME_MUTE,
    COMMAND_SET_VOLUME,
    COMMAND_MEDIA_PLAY_PAUSE,
    COMMAND_SLIDE_NEXT,
    COMMAND_SLIDE_PREV,
    COMMAND_BLACKOUT_TOGGLE,
    COMMAND_STATUS,
    COMMAND_GET_SCHEDULES,
    COMMAND_UPSERT_SCHEDULE,
    COMMAND_DELETE_SCHEDULE,
    COMMAND_SET_SCHEDULES,
    COMMAND_STOP_ALL_SCHEDULES,
    COMMAND_UNINSTALL_AGENT,
})

# Commands delegated from HallMasterService (LocalSystem) to HallMasterTray (active user session)
DESKTOP_COMMANDS = frozenset({
    COMMAND_LOCK,
    COMMAND_VOLUME_UP,
    COMMAND_VOLUME_DOWN,
    COMMAND_VOLUME_MUTE,
    COMMAND_SET_VOLUME,
    COMMAND_MEDIA_PLAY_PAUSE,
    COMMAND_SLIDE_NEXT,
    COMMAND_SLIDE_PREV,
    COMMAND_BLACKOUT_TOGGLE,
})


def make_response(
    ok: bool,
    command: str,
    message: str,
    *,
    device_id: str,
    hostname: str,
    request_id: Optional[str] = None,
    data: Optional[Dict[str, Any]] = None,
    error_code: Optional[str] = None,
) -> Dict[str, Any]:
    payload: Dict[str, Any] = {
        "ok": ok,
        "command": command,
        "message": message,
        "device_id": device_id,
        "hostname": hostname,
        "timestamp": int(time.time()),
    }
    if request_id is not None:
        payload["request_id"] = request_id
    if data is not None:
        payload["data"] = data
    if error_code is not None:
        payload["error_code"] = error_code
    return payload
