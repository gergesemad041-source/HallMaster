"""LAN / Wi-Fi HTTP + WebSocket server (aiohttp) on port 8765.

Exposes:
- GET  /health       -> Public agent identity & health metadata (no secrets)
- POST /api/command  -> Executes any HallMaster JSON command (Connection PIN required)
- GET  /ws           -> Real-time WebSocket command & live status channel (Connection PIN required per command)
"""

from __future__ import annotations

import asyncio
import json
import logging
from typing import Any, Awaitable, Callable, Dict, Optional, Set

from aiohttp import WSMsgType, web

from .protocol import DEFAULT_HTTP_PORT

logger = logging.getLogger("hallmaster.lan")


class LanServer:
    """Async aiohttp HTTP + WebSocket server for LAN/Wi-Fi control."""

    def __init__(
        self,
        *,
        handle_command: Callable[[Dict[str, Any], str], Awaitable[Dict[str, Any]]],
        get_health: Callable[[], Dict[str, Any]],
        port: int = DEFAULT_HTTP_PORT,
        bind_host: str = "0.0.0.0",
        register_extra_routes: Optional[Callable[[web.Application], None]] = None,
    ) -> None:
        self._handle_command = handle_command
        self._get_health = get_health
        self.port = int(port)
        self.bind_host = bind_host
        self._register_extra_routes = register_extra_routes
        self._runner: Optional[web.AppRunner] = None
        self._site: Optional[web.TCPSite] = None
        self._ws_clients: Set[web.WebSocketResponse] = set()

    async def start(self) -> None:
        app = web.Application()
        app.router.add_get("/health", self._on_health)
        app.router.add_post("/api/command", self._on_http_command)
        app.router.add_get("/ws", self._on_websocket)
        if self._register_extra_routes is not None:
            self._register_extra_routes(app)

        self._runner = web.AppRunner(app, access_log=None)
        await self._runner.setup()
        self._site = web.TCPSite(self._runner, host=self.bind_host, port=self.port, reuse_address=True)
        await self._site.start()
        logger.info("LAN HTTP/WS server listening on http://%s:%d", self.bind_host, self.port)

    async def stop(self) -> None:
        for ws in list(self._ws_clients):
            try:
                await ws.close(code=1001, message=b"Server shutting down")
            except Exception:
                pass
        self._ws_clients.clear()

        if self._runner is not None:
            await self._runner.cleanup()
            self._runner = None
            self._site = None

    async def broadcast_event(self, event: Dict[str, Any]) -> None:
        """Push live timer/status updates to all connected WebSocket clients."""
        if not self._ws_clients:
            return
        payload = json.dumps(event, ensure_ascii=False)
        stale = []
        for ws in list(self._ws_clients):
            try:
                await ws.send_str(payload)
            except Exception:
                stale.append(ws)
        for ws in stale:
            self._ws_clients.discard(ws)

    async def _on_health(self, request: web.Request) -> web.Response:
        return web.json_response(self._get_health())

    async def _on_http_command(self, request: web.Request) -> web.Response:
        try:
            body = await request.json()
            if not isinstance(body, dict):
                return web.json_response(
                    {"ok": False, "error_code": "INVALID_JSON", "message": "JSON object expected."},
                    status=400,
                )
        except Exception:
            return web.json_response(
                {"ok": False, "error_code": "INVALID_JSON", "message": "Malformed JSON payload."},
                status=400,
            )

        resp = await self._handle_command(body, f"http:{request.remote}")
        if not resp.get("ok") and resp.get("error_code") == "UNAUTHORIZED":
            status = 401
        elif not resp.get("ok") and resp.get("error_code") in ("UNKNOWN_COMMAND", "BAD_REQUEST"):
            status = 400
        else:
            status = 200
        return web.json_response(resp, status=status)

    async def _on_websocket(self, request: web.Request) -> web.WebSocketResponse:
        ws = web.WebSocketResponse(heartbeat=30.0)
        await ws.prepare(request)
        self._ws_clients.add(ws)
        source = f"ws:{request.remote}"
        logger.info("WebSocket client connected: %s", source)

        try:
            async for msg in ws:
                if msg.type == WSMsgType.TEXT:
                    try:
                        payload = json.loads(msg.data)
                        if not isinstance(payload, dict):
                            raise ValueError("JSON object expected")
                    except Exception:
                        await ws.send_json(
                            {"ok": False, "error_code": "INVALID_JSON", "message": "Malformed JSON frame."}
                        )
                        continue

                    resp = await self._handle_command(payload, source)
                    await ws.send_json(resp)
                elif msg.type == WSMsgType.ERROR:
                    logger.debug("WebSocket error from %s: %s", source, ws.exception())
        finally:
            self._ws_clients.discard(ws)
            logger.info("WebSocket client disconnected: %s", source)
        return ws
