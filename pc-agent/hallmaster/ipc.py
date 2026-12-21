"""Localhost-only authenticated IPC bridge between HallMasterService and HallMasterTray.

- HallMasterService runs in Session 0 as LocalSystem and listens on 127.0.0.1:<ipc_port>.
- HallMasterTray runs in the active user session(s) and connects over 127.0.0.1:<ipc_port>.
- Uses newline-delimited JSON authenticated via the shared `ipc_token` from config.json.
- Supports bidirectional request/response:
  1. Service -> Tray: execute desktop GUI commands (blackout_toggle, volume, slide, media, lock).
  2. Tray -> Service: status queries, Admin PIN verification, settings/PIN updates (executed by SYSTEM).
"""

from __future__ import annotations

import asyncio
import hmac
import json
import logging
import uuid
from typing import Any, Awaitable, Callable, Dict, Optional

logger = logging.getLogger("hallmaster.ipc")


class ServiceIpcServer:
    """Async TCP IPC server hosted inside HallMasterService on 127.0.0.1."""

    def __init__(
        self,
        *,
        port: int,
        get_token: Callable[[], str],
        on_tray_request: Callable[[Dict[str, Any]], Awaitable[Dict[str, Any]]],
    ) -> None:
        self.port = int(port)
        self._get_token = get_token
        self._on_tray_request = on_tray_request
        self._server: Optional[asyncio.AbstractServer] = None
        self._clients: Dict[str, asyncio.StreamWriter] = {}
        self._client_meta: Dict[str, Dict[str, Any]] = {}
        self._pending: Dict[str, asyncio.Future[Dict[str, Any]]] = {}

    @property
    def connected_count(self) -> int:
        return len(self._clients)

    @property
    def tray_connected(self) -> bool:
        return len(self._clients) > 0

    def active_sessions(self) -> list[Dict[str, Any]]:
        return list(self._client_meta.values())

    async def start(self) -> None:
        self._server = await asyncio.start_server(
            self._handle_client,
            host="127.0.0.1",
            port=self.port,
        )
        logger.info("IPC server listening on 127.0.0.1:%d", self.port)

    async def stop(self) -> None:
        for fut in list(self._pending.values()):
            if not fut.done():
                fut.set_exception(ConnectionError("IPC server stopping"))
        self._pending.clear()

        for writer in list(self._clients.values()):
            try:
                writer.close()
                await writer.wait_closed()
            except Exception:
                pass
        self._clients.clear()
        self._client_meta.clear()

        if self._server is not None:
            self._server.close()
            await self._server.wait_closed()
            self._server = None

    async def dispatch_desktop_command(
        self,
        command: str,
        params: Dict[str, Any],
        timeout: float = 5.0,
    ) -> Dict[str, Any]:
        """Forward a desktop command to the active connected HallMasterTray instance."""
        if not self._clients:
            return {
                "ok": False,
                "error_code": "NO_ACTIVE_TRAY",
                "message": "No active user desktop session (HallMasterTray) is currently connected.",
            }

        # Pick the most recently registered tray session (active logged-in desktop)
        client_id = list(self._clients.keys())[-1]
        writer = self._clients[client_id]
        req_id = uuid.uuid4().hex
        loop = asyncio.get_running_loop()
        fut: asyncio.Future[Dict[str, Any]] = loop.create_future()
        self._pending[req_id] = fut

        envelope = {
            "kind": "service_command",
            "id": req_id,
            "command": command,
            "params": params,
        }
        try:
            writer.write((json.dumps(envelope) + "\n").encode("utf-8"))
            await writer.drain()
            return await asyncio.wait_for(fut, timeout=timeout)
        except asyncio.TimeoutError:
            return {
                "ok": False,
                "error_code": "TRAY_TIMEOUT",
                "message": f"Desktop companion timed out handling '{command}'.",
            }
        except Exception as exc:
            logger.exception("Failed dispatching desktop command '%s'", command)
            return {
                "ok": False,
                "error_code": "IPC_ERROR",
                "message": f"IPC error: {exc}",
            }
        finally:
            self._pending.pop(req_id, None)

    async def _handle_client(
        self,
        reader: asyncio.StreamReader,
        writer: asyncio.StreamWriter,
    ) -> None:
        client_id = uuid.uuid4().hex[:8]
        try:
            # First message MUST authenticate with ipc_token
            first_line = await asyncio.wait_for(reader.readline(), timeout=5.0)
            if not first_line:
                return
            hello = json.loads(first_line.decode("utf-8"))
            token = str(hello.get("token", ""))
            expected = self._get_token()
            if not expected or not hmac.compare_digest(token, expected):
                await self._send_json(writer, {"kind": "hello_ack", "ok": False, "error": "INVALID_IPC_TOKEN"})
                return

            self._clients[client_id] = writer
            self._client_meta[client_id] = {
                "client_id": client_id,
                "username": hello.get("username", "unknown"),
                "session_id": hello.get("session_id"),
                "blackout_active": False,
            }
            await self._send_json(writer, {"kind": "hello_ack", "ok": True, "client_id": client_id})
            logger.info("HallMasterTray connected (client=%s, user=%s)", client_id, hello.get("username"))

            while True:
                line = await reader.readline()
                if not line:
                    break
                msg = json.loads(line.decode("utf-8"))
                kind = msg.get("kind")

                if kind == "command_result":
                    req_id = msg.get("id")
                    payload = msg.get("result", {})
                    if isinstance(payload, dict) and "data" in payload and isinstance(payload["data"], dict):
                        if "blackout_active" in payload["data"]:
                            self._client_meta[client_id]["blackout_active"] = bool(payload["data"]["blackout_active"])
                    fut = self._pending.get(req_id)
                    if fut is not None and not fut.done():
                        fut.set_result(payload)
                elif kind == "tray_request":
                    req_id = msg.get("id")
                    resp = await self._on_tray_request(msg)
                    await self._send_json(
                        writer,
                        {"kind": "tray_response", "id": req_id, "result": resp},
                    )
                elif kind == "heartbeat":
                    meta = self._client_meta.get(client_id)
                    if meta is not None and isinstance(msg.get("state"), dict):
                        meta.update(msg["state"])
                    await self._send_json(writer, {"kind": "heartbeat_ack"})
        except asyncio.TimeoutError:
            logger.warning("IPC client timed out before hello")
        except Exception:
            logger.debug("IPC client %s disconnected", client_id, exc_info=True)
        finally:
            self._clients.pop(client_id, None)
            self._client_meta.pop(client_id, None)
            try:
                writer.close()
                await writer.wait_closed()
            except Exception:
                pass
            logger.info("HallMasterTray disconnected (client=%s)", client_id)

    @staticmethod
    async def _send_json(writer: asyncio.StreamWriter, payload: Dict[str, Any]) -> None:
        writer.write((json.dumps(payload) + "\n").encode("utf-8"))
        await writer.drain()
