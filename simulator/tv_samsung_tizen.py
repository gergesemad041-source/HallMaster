"""Virtual Samsung Tizen Smart TV implementing real REST /api/v2/ + WS (8001) + WSS (8002)."""

from __future__ import annotations

import json
import logging
import secrets
import ssl
from typing import Any, Dict, List, Optional, Set

from aiohttp import WSMsgType, web

logger = logging.getLogger("hallmaster.sim.samsung")

KEY_TO_INPUT = {
    "KEY_HDMI1": "HDMI 1",
    "KEY_HDMI2": "HDMI 2",
    "KEY_HDMI3": "HDMI 3",
    "KEY_HDMI4": "HDMI 4",
    "KEY_AV1": "AV",
    "KEY_TV": "TV",
}


class VirtualSamsungTizenTv:
    """Emulates a Samsung Tizen Smart TV with token pairing and ms.remote.control commands."""

    def __init__(
        self,
        *,
        name: str = "Samsung QLED Hall TV",
        udn: str = "uuid:11111111-2222-3333-4444-555555550002",
        mac: str = "AA:BB:CC:11:22:02",
        http_port: int = 8001,
        https_port: int = 8002,
        ssl_context: Optional[ssl.SSLContext] = None,
    ) -> None:
        self.name = name
        self.udn = udn
        self.mac = mac
        self.http_port = http_port
        self.https_port = https_port
        self.ssl_context = ssl_context

        self.power_on: bool = True
        self.current_input: str = "HDMI 1"
        self.volume: int = 30
        self.muted: bool = False
        self.tokens: Set[str] = {"12345678"}
        self.command_log: List[Dict[str, Any]] = []

        self._runner: Optional[web.AppRunner] = None

    def reset(self) -> None:
        self.power_on = True
        self.current_input = "HDMI 1"
        self.volume = 30
        self.muted = False
        self.command_log.clear()

    def state(self) -> Dict[str, Any]:
        return {
            "brand": "Samsung Tizen",
            "name": self.name,
            "udn": self.udn,
            "mac": self.mac,
            "ports": {"ws": self.http_port, "wss": self.https_port},
            "power_on": self.power_on,
            "current_input": self.current_input,
            "volume": self.volume,
            "muted": self.muted,
            "tokens_count": len(self.tokens),
            "last_commands": self.command_log[-10:],
        }

    async def start(self) -> None:
        app = web.Application()
        app.router.add_get("/api/v2/", self._on_api_v2)
        app.router.add_get("/api/v2", self._on_api_v2)
        app.router.add_get("/api/v2/channels/samsung.remote.control", self._on_ws)
        app.router.add_get("/samsung-description.xml", self._on_description_xml)

        self._runner = web.AppRunner(app, access_log=None)
        await self._runner.setup()
        await web.TCPSite(self._runner, "0.0.0.0", self.http_port, reuse_address=True).start()
        if self.ssl_context is not None:
            await web.TCPSite(
                self._runner, "0.0.0.0", self.https_port, ssl_context=self.ssl_context, reuse_address=True
            ).start()
        logger.info(
            "Virtual Samsung Tizen TV '%s' listening on ws://:%d & wss://:%d",
            self.name,
            self.http_port,
            self.https_port,
        )

    async def stop(self) -> None:
        if self._runner is not None:
            await self._runner.cleanup()
            self._runner = None

    async def _on_description_xml(self, request: web.Request) -> web.Response:
        xml = f"""<?xml version="1.0" encoding="utf-8"?>
<root xmlns="urn:schemas-upnp-org:device-1-0">
  <device>
    <deviceType>urn:samsung.com:device:RemoteControlReceiver:1</deviceType>
    <friendlyName>{self.name}</friendlyName>
    <manufacturer>Samsung Electronics</manufacturer>
    <modelName>QN65Q80C</modelName>
    <UDN>{self.udn}</UDN>
  </device>
</root>"""
        return web.Response(text=xml, content_type="application/xml")

    async def _on_api_v2(self, request: web.Request) -> web.Response:
        return web.json_response(
            {
                "id": self.udn,
                "name": self.name,
                "version": "2.0.25",
                "type": "Samsung SmartTV",
                "device": {
                    "type": "Samsung SmartTV",
                    "name": self.name,
                    "modelName": "QN65Q80C",
                    "OS": "Tizen",
                    "wifiMac": self.mac,
                    "PowerState": "on" if self.power_on else "standby",
                    "TokenAuthSupport": "true",
                },
            }
        )

    async def _on_ws(self, request: web.Request) -> web.WebSocketResponse:
        ws = web.WebSocketResponse(heartbeat=25.0)
        await ws.prepare(request)

        req_token = request.query.get("token", "").strip()
        if req_token and req_token in self.tokens:
            token = req_token
        else:
            token = str(secrets.randbelow(89999999) + 10000000)
            self.tokens.add(token)

        await ws.send_json(
            {
                "event": "ms.channel.connect",
                "data": {
                    "id": self.udn,
                    "token": token,
                    "clients": [{"id": "hallmaster", "attributes": {"name": request.query.get("name", "HallMaster")}}],
                },
            }
        )

        async for msg in ws:
            if msg.type != WSMsgType.TEXT:
                continue
            try:
                frame = json.loads(msg.data)
            except json.JSONDecodeError:
                continue
            if frame.get("method") == "ms.remote.control":
                params = frame.get("params") or {}
                key = str(params.get("DataOfCmd", ""))
                self._handle_key(key)
        return ws

    def _handle_key(self, key: str) -> None:
        self.command_log.append({"key": key})
        logger.info("[Samsung] Key=%s", key)

        if key in ("KEY_POWER", "KEY_POWEROFF"):
            self.power_on = False
        elif key == "KEY_MUTE":
            self.muted = not self.muted
        elif key == "KEY_VOLUP":
            self.volume = min(100, self.volume + 1)
        elif key == "KEY_VOLDOWN":
            self.volume = max(0, self.volume - 1)
        elif key in KEY_TO_INPUT:
            self.current_input = KEY_TO_INPUT[key]
        elif key == "KEY_SOURCE":
            cycle = ["HDMI 1", "HDMI 2", "HDMI 3", "HDMI 4", "AV", "TV"]
            idx = cycle.index(self.current_input) if self.current_input in cycle else 0
            self.current_input = cycle[(idx + 1) % len(cycle)]
