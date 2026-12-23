"""Real-time Firebase RTDB Cloud Sync Client (zero-hang async SSE + heartbeat)."""

from __future__ import annotations

import asyncio
import json
import logging
import time
from typing import Any, Awaitable, Callable, Dict, Optional, Set

import aiohttp

logger = logging.getLogger("hallmaster.cloud")


class CloudSyncClient:
    """Async Firebase Realtime Database bridge for off-network remote control."""

    def __init__(
        self,
        *,
        get_config: Callable[[], Dict[str, Any]],
        get_device_info: Callable[[], Dict[str, Any]],
        get_schedules: Callable[[], Any],
        handle_cloud_command: Callable[[str, Dict[str, Any]], Awaitable[Dict[str, Any]]],
    ) -> None:
        self._get_config = get_config
        self._get_device_info = get_device_info
        self._get_schedules = get_schedules
        self._handle_cloud_command = handle_cloud_command

        self._session: Optional[aiohttp.ClientSession] = None
        self._stream_task: Optional[asyncio.Task] = None
        self._heartbeat_task: Optional[asyncio.Task] = None
        self._wake_event = asyncio.Event()
        self._inflight: Set[str] = set()
        self._connected: bool = False
        self._last_sync_epoch: int = 0
        self._last_error: str = ""
        self._stop_requested: bool = False

    def _base_url(self) -> Optional[str]:
        cfg = self._get_config()
        if not cfg.get("cloud_enabled"):
            return None
        fb = str(cfg.get("firebase_url", "")).strip().rstrip("/")
        vk = str(cfg.get("vault_key", "")).strip()
        dev_id = str(cfg.get("device_id", "")).strip()
        if not fb or len(vk) < 24 or not dev_id:
            return None
        return f"{fb}/vaults/{vk}/devices/{dev_id}"

    def status(self) -> Dict[str, Any]:
        cfg = self._get_config()
        configured = self._base_url() is not None
        return {
            "enabled": bool(cfg.get("cloud_enabled", False)),
            "configured": configured,
            "connected": self._connected if configured else False,
            "last_sync": self._last_sync_epoch,
            "last_error": self._last_error,
        }

    def notify_state_changed(self) -> None:
        self._wake_event.set()

    async def start(self) -> None:
        self._stop_requested = False
        if self._session is None or self._session.closed:
            timeout = aiohttp.ClientTimeout(total=15, sock_connect=8)
            self._session = aiohttp.ClientSession(timeout=timeout)
        if self._stream_task is None or self._stream_task.done():
            self._stream_task = asyncio.create_task(self._stream_loop(), name="MicroSoftCloudStream")
        if self._heartbeat_task is None or self._heartbeat_task.done():
            self._heartbeat_task = asyncio.create_task(self._heartbeat_loop(), name="MicroSoftCloudHeartbeat")

    async def stop(self) -> None:
        self._stop_requested = True
        self._wake_event.set()
        for task in (self._stream_task, self._heartbeat_task):
            if task is not None:
                task.cancel()
                try:
                    await task
                except asyncio.CancelledError:
                    pass
        self._stream_task = None
        self._heartbeat_task = None
        if self._session is not None and not self._session.closed:
            await self._session.close()
        self._session = None
        self._connected = False

    async def push_state_now(self, extra_info: Optional[Dict[str, Any]] = None) -> bool:
        base = self._base_url()
        if not base or self._session is None or self._session.closed:
            return False
        info = dict(self._get_device_info())
        info["online"] = True
        info["last_seen"] = int(time.time())
        if extra_info:
            info.update(extra_info)
        schedules = self._get_schedules()
        try:
            async with self._session.patch(f"{base}/info.json", json=info) as r1:
                if r1.status >= 400:
                    self._last_error = f"HTTP {r1.status} pushing info"
                    return False
            async with self._session.put(f"{base}/schedules.json", json=schedules) as r2:
                if r2.status >= 400:
                    self._last_error = f"HTTP {r2.status} pushing schedules"
                    return False
            self._last_sync_epoch = int(time.time())
            self._last_error = ""
            return True
        except Exception as exc:
            self._last_error = str(exc)
            return False

    async def _heartbeat_loop(self) -> None:
        while not self._stop_requested:
            try:
                if self._base_url():
                    await self.push_state_now()
            except asyncio.CancelledError:
                raise
            except Exception as exc:
                self._last_error = str(exc)
            self._wake_event.clear()
            try:
                await asyncio.wait_for(self._wake_event.wait(), timeout=25.0)
            except asyncio.TimeoutError:
                pass

    async def _poll_pending_commands(self, base: str) -> None:
        if self._session is None or self._session.closed:
            return
        async with self._session.get(f"{base}/commands.json") as resp:
            if resp.status != 200:
                return
            data = await resp.json()
            if isinstance(data, dict):
                for cmd_id, cmd_obj in list(data.items()):
                    if isinstance(cmd_obj, dict):
                        await self._process_single_command(base, str(cmd_id), cmd_obj)

    async def _stream_loop(self) -> None:
        backoff = 3.0
        while not self._stop_requested:
            base = self._base_url()
            if not base or self._session is None or self._session.closed:
                self._connected = False
                await asyncio.sleep(5.0)
                continue

            try:
                # Immediately fetch any commands queued while PC was powered off
                await self._poll_pending_commands(base)
                await self.push_state_now()

                headers = {"Accept": "text/event-stream", "Cache-Control": "no-cache"}
                stream_timeout = aiohttp.ClientTimeout(total=None, sock_connect=10, sock_read=70)
                async with self._session.get(f"{base}/commands.json", headers=headers, timeout=stream_timeout) as resp:
                    if resp.status != 200:
                        self._connected = False
                        self._last_error = f"SSE HTTP {resp.status}"
                        await asyncio.sleep(backoff)
                        backoff = min(20.0, backoff * 1.5)
                        continue

                    self._connected = True
                    self._last_error = ""
                    backoff = 3.0
                    logger.info("Cloud SSE stream connected to Firebase RTDB.")

                    event_type = ""
                    async for raw_line in resp.content:
                        if self._stop_requested:
                            break
                        line = raw_line.decode("utf-8", errors="ignore").strip()
                        if not line:
                            continue
                        if line.startswith("event:"):
                            event_type = line[6:].strip()
                        elif line.startswith("data:"):
                            raw_data = line[5:].strip()
                            if event_type in ("put", "patch") and raw_data and raw_data != "null":
                                try:
                                    evt = json.loads(raw_data)
                                except Exception:
                                    continue
                                await self._handle_sse_event(base, evt)
            except asyncio.CancelledError:
                raise
            except Exception as exc:
                self._connected = False
                self._last_error = str(exc)
                logger.debug("Cloud SSE stream reconnecting after error: %s", exc)
                await asyncio.sleep(backoff)
                backoff = min(20.0, backoff * 1.5)

    async def _handle_sse_event(self, base: str, evt: Dict[str, Any]) -> None:
        path = str(evt.get("path", "/"))
        data = evt.get("data")
        if data is None:
            return
        if path == "/" and isinstance(data, dict):
            for cmd_id, cmd_obj in list(data.items()):
                if isinstance(cmd_obj, dict):
                    await self._process_single_command(base, str(cmd_id), cmd_obj)
        else:
            parts = [p for p in path.split("/") if p]
            if len(parts) == 1 and isinstance(data, dict):
                await self._process_single_command(base, parts[0], data)

    async def _process_single_command(self, base: str, cmd_id: str, cmd_obj: Dict[str, Any]) -> None:
        if cmd_id in self._inflight or self._session is None or self._session.closed:
            return
        self._inflight.add(cmd_id)
        try:
            resp = await self._handle_cloud_command(cmd_id, cmd_obj)
            ack = {
                "cmd_id": cmd_id,
                "ok": bool(resp.get("ok", False)),
                "command": resp.get("command", cmd_obj.get("command", "")),
                "message": str(resp.get("message", "")),
                "error_code": resp.get("error_code"),
                "executed_at": int(time.time()),
            }
            try:
                async with self._session.put(f"{base}/acks/{cmd_id}.json", json=ack):
                    pass
            except Exception:
                pass
            try:
                async with self._session.delete(f"{base}/commands/{cmd_id}.json"):
                    pass
            except Exception:
                pass
            if resp.get("ok") and resp.get("command") == "uninstall_agent":
                await self.push_state_now({"online": False, "uninstalled": True})
            else:
                await self.push_state_now()
        finally:
            self._inflight.discard(cmd_id)
