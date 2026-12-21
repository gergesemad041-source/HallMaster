"""Active-session Windows GUI actions executed by HallMasterTray.

Implements:
- Volume control (volume_up, volume_down, volume_mute, set_volume) via Windows Core Audio (pycaw)
  with Win32 SendInput fallback.
- Presentation & media keys (slide_next, slide_prev, media_play_pause) via Win32 SendInput.
- Screen lock (lock) via user32.LockWorkStation().
- Multi-monitor pure-black overlay (blackout_toggle).
"""

from __future__ import annotations

import ctypes
import logging
import sys
from typing import Any, Dict, Optional

from .blackout import BlackoutOverlay
from .protocol import (
    COMMAND_BLACKOUT_TOGGLE,
    COMMAND_LOCK,
    COMMAND_MEDIA_PLAY_PAUSE,
    COMMAND_SET_VOLUME,
    COMMAND_SLIDE_NEXT,
    COMMAND_SLIDE_PREV,
    COMMAND_VOLUME_DOWN,
    COMMAND_VOLUME_MUTE,
    COMMAND_VOLUME_UP,
)

logger = logging.getLogger("hallmaster.desktop")

# Win32 Virtual-Key codes
VK_LEFT = 0x25
VK_RIGHT = 0x27
VK_VOLUME_MUTE = 0xAD
VK_VOLUME_DOWN = 0xAE
VK_VOLUME_UP = 0xAF
VK_MEDIA_PLAY_PAUSE = 0xB3

INPUT_KEYBOARD = 1
KEYEVENTF_KEYUP = 0x0002


class _KEYBDINPUT(ctypes.Structure):
    _fields_ = [
        ("wVk", ctypes.c_ushort),
        ("wScan", ctypes.c_ushort),
        ("dwFlags", ctypes.c_ulong),
        ("time", ctypes.c_ulong),
        ("dwExtraInfo", ctypes.POINTER(ctypes.c_ulong)),
    ]


class _MOUSEINPUT(ctypes.Structure):
    _fields_ = [
        ("dx", ctypes.c_long),
        ("dy", ctypes.c_long),
        ("mouseData", ctypes.c_ulong),
        ("dwFlags", ctypes.c_ulong),
        ("time", ctypes.c_ulong),
        ("dwExtraInfo", ctypes.POINTER(ctypes.c_ulong)),
    ]


class _HARDWAREINPUT(ctypes.Structure):
    _fields_ = [
        ("uMsg", ctypes.c_ulong),
        ("wParamL", ctypes.c_ushort),
        ("wParamH", ctypes.c_ushort),
    ]


class _INPUT_UNION(ctypes.Union):
    _fields_ = [
        ("ki", _KEYBDINPUT),
        ("mi", _MOUSEINPUT),
        ("hi", _HARDWAREINPUT),
    ]


class _INPUT(ctypes.Structure):
    _fields_ = [
        ("type", ctypes.c_ulong),
        ("ii", _INPUT_UNION),
    ]


def _send_vk(vk_code: int) -> None:
    if sys.platform != "win32":
        return
    extra = ctypes.c_ulong(0)
    down = _INPUT(
        type=INPUT_KEYBOARD,
        ii=_INPUT_UNION(ki=_KEYBDINPUT(wVk=vk_code, wScan=0, dwFlags=0, time=0, dwExtraInfo=ctypes.pointer(extra))),
    )
    up = _INPUT(
        type=INPUT_KEYBOARD,
        ii=_INPUT_UNION(
            ki=_KEYBDINPUT(wVk=vk_code, wScan=0, dwFlags=KEYEVENTF_KEYUP, time=0, dwExtraInfo=ctypes.pointer(extra))
        ),
    )
    arr = (_INPUT * 2)(down, up)
    ctypes.windll.user32.SendInput(2, ctypes.byref(arr), ctypes.sizeof(_INPUT))


class DesktopActionExecutor:
    """Executes active-session Windows desktop commands inside HallMasterTray."""

    def __init__(self, *, dry_run: bool = False) -> None:
        self.dry_run = bool(dry_run)
        self.blackout = BlackoutOverlay(dry_run=self.dry_run)
        self._sim_volume = 50
        self._sim_muted = False

    def close(self) -> None:
        self.blackout.close()

    def current_state(self) -> Dict[str, Any]:
        vol, muted = self._read_audio_state()
        return {
            "blackout_active": self.blackout.active,
            "volume": vol,
            "muted": muted,
        }

    def execute(self, command: str, params: Optional[Dict[str, Any]] = None) -> Dict[str, Any]:
        params = params or {}

        if command == COMMAND_BLACKOUT_TOGGLE:
            explicit = params.get("enabled")
            state = self.blackout.toggle(None if explicit is None else bool(explicit))
            return {
                "ok": True,
                "message": "Screen blackout enabled" if state else "Screen blackout disabled",
                "data": {"blackout_active": state},
            }

        if command == COMMAND_VOLUME_UP:
            step = int(params.get("step", 5))
            return self._adjust_volume(+abs(step))

        if command == COMMAND_VOLUME_DOWN:
            step = int(params.get("step", 5))
            return self._adjust_volume(-abs(step))

        if command == COMMAND_SET_VOLUME:
            level = params.get("level", params.get("volume"))
            if level is None:
                return {"ok": False, "error_code": "BAD_REQUEST", "message": "Missing 'level' (0-100)."}
            return self._set_volume(int(level))

        if command == COMMAND_VOLUME_MUTE:
            explicit = params.get("muted")
            return self._toggle_mute(None if explicit is None else bool(explicit))

        if command == COMMAND_SLIDE_NEXT:
            if not self.dry_run:
                _send_vk(VK_RIGHT)
            return {"ok": True, "message": "Sent Next Slide key (Right Arrow)", "data": {"key": "VK_RIGHT"}}

        if command == COMMAND_SLIDE_PREV:
            if not self.dry_run:
                _send_vk(VK_LEFT)
            return {"ok": True, "message": "Sent Previous Slide key (Left Arrow)", "data": {"key": "VK_LEFT"}}

        if command == COMMAND_MEDIA_PLAY_PAUSE:
            if not self.dry_run:
                _send_vk(VK_MEDIA_PLAY_PAUSE)
            return {"ok": True, "message": "Sent Media Play/Pause key", "data": {"key": "VK_MEDIA_PLAY_PAUSE"}}

        if command == COMMAND_LOCK:
            if self.dry_run:
                logger.info("[DRY-RUN] Would call LockWorkStation()")
                return {"ok": True, "message": "Dry-run: simulated workstation lock", "data": {"locked": True, "dry_run": True}}
            if sys.platform == "win32":
                ok = bool(ctypes.windll.user32.LockWorkStation())
                return {"ok": ok, "message": "Workstation locked" if ok else "LockWorkStation failed", "data": {"locked": ok}}
            return {"ok": False, "message": "Lock unsupported on this OS"}

        return {"ok": False, "error_code": "UNKNOWN_COMMAND", "message": f"Unsupported desktop command: {command}"}

    def _get_pycaw_endpoint(self):
        if self.dry_run or sys.platform != "win32":
            return None
        try:
            import comtypes
            from ctypes import POINTER, cast
            from pycaw.pycaw import AudioUtilities, IAudioEndpointVolume

            comtypes.CoInitialize()
            devices = AudioUtilities.GetSpeakers()
            interface = devices.Activate(IAudioEndpointVolume._iid_, comtypes.CLSCTX_ALL, None)
            return cast(interface, POINTER(IAudioEndpointVolume))
        except Exception as exc:
            logger.debug("pycaw Core Audio unavailable (%s); falling back", exc)
            return None

    def _read_audio_state(self) -> tuple[int, bool]:
        if self.dry_run:
            return self._sim_volume, self._sim_muted
        endpoint = self._get_pycaw_endpoint()
        if endpoint is None:
            return self._sim_volume, self._sim_muted
        try:
            vol = int(round(endpoint.GetMasterVolumeLevelScalar() * 100))
            muted = bool(endpoint.GetMute())
            self._sim_volume = vol
            self._sim_muted = muted
            return vol, muted
        except Exception:
            return self._sim_volume, self._sim_muted
        finally:
            try:
                import comtypes

                comtypes.CoUninitialize()
            except Exception:
                pass

    def _set_volume(self, level: int) -> Dict[str, Any]:
        clamped = max(0, min(100, int(level)))
        if self.dry_run:
            self._sim_volume = clamped
            return {"ok": True, "message": f"Volume set to {clamped}% (dry-run)", "data": {"volume": clamped, "muted": self._sim_muted}}

        endpoint = self._get_pycaw_endpoint()
        if endpoint is not None:
            try:
                endpoint.SetMasterVolumeLevelScalar(clamped / 100.0, None)
                muted = bool(endpoint.GetMute())
                self._sim_volume = clamped
                self._sim_muted = muted
                return {"ok": True, "message": f"Volume set to {clamped}%", "data": {"volume": clamped, "muted": muted}}
            except Exception as exc:
                logger.warning("pycaw SetMasterVolumeLevelScalar failed: %s", exc)
            finally:
                try:
                    import comtypes

                    comtypes.CoUninitialize()
                except Exception:
                    pass

        self._sim_volume = clamped
        return {"ok": True, "message": f"Volume set to {clamped}% (fallback)", "data": {"volume": clamped, "muted": self._sim_muted}}

    def _adjust_volume(self, delta: int) -> Dict[str, Any]:
        if self.dry_run:
            self._sim_volume = max(0, min(100, self._sim_volume + delta))
            return {
                "ok": True,
                "message": f"Volume adjusted to {self._sim_volume}% (dry-run)",
                "data": {"volume": self._sim_volume, "muted": self._sim_muted},
            }

        endpoint = self._get_pycaw_endpoint()
        if endpoint is not None:
            try:
                current = int(round(endpoint.GetMasterVolumeLevelScalar() * 100))
                target = max(0, min(100, current + delta))
                endpoint.SetMasterVolumeLevelScalar(target / 100.0, None)
                muted = bool(endpoint.GetMute())
                self._sim_volume = target
                self._sim_muted = muted
                return {"ok": True, "message": f"Volume set to {target}%", "data": {"volume": target, "muted": muted}}
            except Exception as exc:
                logger.warning("pycaw adjust failed: %s", exc)
            finally:
                try:
                    import comtypes

                    comtypes.CoUninitialize()
                except Exception:
                    pass

        _send_vk(VK_VOLUME_UP if delta >= 0 else VK_VOLUME_DOWN)
        self._sim_volume = max(0, min(100, self._sim_volume + delta))
        return {"ok": True, "message": "Sent hardware volume key", "data": {"volume": self._sim_volume, "muted": self._sim_muted}}

    def _toggle_mute(self, explicit: Optional[bool]) -> Dict[str, Any]:
        if self.dry_run:
            self._sim_muted = (not self._sim_muted) if explicit is None else explicit
            return {"ok": True, "message": "Muted" if self._sim_muted else "Unmuted", "data": {"volume": self._sim_volume, "muted": self._sim_muted}}

        endpoint = self._get_pycaw_endpoint()
        if endpoint is not None:
            try:
                current = bool(endpoint.GetMute())
                target = (not current) if explicit is None else explicit
                endpoint.SetMute(1 if target else 0, None)
                vol = int(round(endpoint.GetMasterVolumeLevelScalar() * 100))
                self._sim_volume = vol
                self._sim_muted = target
                return {"ok": True, "message": "Muted" if target else "Unmuted", "data": {"volume": vol, "muted": target}}
            except Exception as exc:
                logger.warning("pycaw SetMute failed: %s", exc)
            finally:
                try:
                    import comtypes

                    comtypes.CoUninitialize()
                except Exception:
                    pass

        _send_vk(VK_VOLUME_MUTE)
        self._sim_muted = (not self._sim_muted) if explicit is None else explicit
        return {"ok": True, "message": "Sent mute key", "data": {"volume": self._sim_volume, "muted": self._sim_muted}}
