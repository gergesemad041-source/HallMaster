"""Virtual LG webOS Smart TV implementing real SSAP WebSocket (ws://3000 & wss://3001)."""

from __future__ import annotations

import asyncio
import json
import logging
import secrets
import ssl
from typing import Any, Dict, List, Optional, Set

from aiohttp import WSMsgType, web

logger = logging.getLogger("hallmaster.sim.lg")


class VirtualLgWebOsTv:
    """Emulates an LG webOS TV with SSAP pairing, powerOff, inputs, volume, and mute."""

    def __init__(
        self,
        *,
        name: str = "LG OLED Hall TV",
        udn: str = "uuid:11111111-2222-3333-4444-555555550001",
        mac: str = "AA:BB:CC:11:22:01",
        ws_port: int = 3000,
        wss_port: int = 3001,
        ssl_context: Optional[ssl.SSLContext] = None,
    ) -> None:
        self.name = name
        self.udn = udn
        self.mac = mac
        self.ws_port = ws_port
        self.wss_port = wss_port
        self.ssl_context = ssl_context

        self.power_on: bool = True
        self.current_input: str = "HDMI_1"
        self.volume: int = 25
        self.muted: bool = False
        self.paired_keys: Set[str] = {"hallmaster-sim-lg-key"}
        self.command_log: List[Dict[str, Any]] = []

        self.inputs = [
            {"id": "HDMI_1", "label": "HDMI 1", "appId": "com.webos.app.hdmi1", "connected": True},
            {"id": "HDMI_2", "label": "HDMI 2", "appId": "com.webos.app.hdmi2", "connected": True},
            {"id": "HDMI_3", "label": "HDMI 3", "appId": "com.webos.app.hdmi3", "connected": True},
            {"id": "HDMI_4", "label": "HDMI 4", "appId": "com.webos.app.hdmi4", "connected": False},
            {"id": "AV_1", "label": "AV", "appId": "com.webos.app.externalinput.av1", "connected": True},
        ]

        self._runner: Optional[web.AppRunner] = None

    def reset(self) -> None:
        self.power_on = True
        self.current_input = "HDMI_1"
        self.volume = 25
        self.muted = False
        self.command_log.clear()

    def state(self) -> Dict[str, Any]:
        return {
            "brand": "LG webOS",
            "name": self.name,
            "udn": self.udn,
            "mac": self.mac,
            "ports": {"ws": self.ws_port, "wss": self.wss_port},
            "power_on": self.power_on,
            "current_input": self.current_input,
            "volume": self.volume,
            "muted": self.muted,
            "paired_keys_count": len(self.paired_keys),
            "last_commands": self.command_log[-10:],
        }

    async def start(self) -> None:
        app = web.Application()
        app.router.add_get("/", self._on_ws)
        app.router.add_get("/lg-description.xml", self._on_description_xml)
        self._runner = web.AppRunner(app, access_log=None)
        await self._runner.setup()

        await web.TCPSite(self._runner, "0.0.0.0", self.ws_port, reuse_address=True).start()
        if self.ssl_context is not None:
            await web.TCPSite(
                self._runner, "0.0.0.0", self.wss_port, ssl_context=self.ssl_context, reuse_address=True
            ).start()
        logger.info("Virtual LG webOS TV '%s' listening on ws://:%d & wss://:%d", self.name, self.ws_port, self.wss_port)

    async def stop(self) -> None:
        if self._runner is not None:
            await self._runner.cleanup()
            self._runner = None

    async def _on_description_xml(self, request: web.Request) -> web.Response:
        xml = f"""<?xml version="1.0" encoding="utf-8"?>
<root xmlns="urn:schemas-upnp-org:device-1-0">
  <device>
    <deviceType>urn:lge-com:service:webos-second-screen:1</deviceType>
    <friendlyName>{self.name}</friendlyName>
    <manufacturer>LG Electronics</manufacturer>
    <modelName>OLED65C3PSA</modelName>
    <UDN>{self.udn}</UDN>
  </device>
</root>"""
        return web.Response(text=xml, content_type="application/xml")

    async def _on_ws(self, request: web.Request) -> web.WebSocketResponse:
        ws = web.WebSocketResponse(heartbeat=25.0)
        await ws.prepare(request)
        registered = False

        async for msg in ws:
            if msg.type != WSMsgType.TEXT:
                continue
            try:
                frame = json.loads(msg.data)
            except json.JSONDecodeError:
                continue

            msg_type = frame.get("type")
            msg_id = frame.get("id", "0")
            payload = frame.get("payload") or {}

            if msg_type == "register":
                client_key = payload.get("client-key")
                if client_key and client_key in self.paired_keys:
                    registered = True
                    await ws.send_json({"type": "registered", "id": msg_id, "payload": {"client-key": client_key}})
                else:
                    new_key = secrets.token_hex(16)
                    self.paired_keys.add(new_key)
                    await ws.send_json(
                        {"type": "response", "id": msg_id, "payload": {"pairingType": "PROMPT", "returnValue": True}}
                    )
                    await asyncio.sleep(0.05)
                    registered = True
                    await ws.send_json({"type": "registered", "id": msg_id, "payload": {"client-key": new_key}})
                continue

            if msg_type == "request":
                if not registered:
                    await ws.send_json(
                        {"type": "error", "id": msg_id, "error": "401 insufficient permissions", "payload": {}}
                    )
                    continue
                uri = str(frame.get("uri", ""))
                resp_payload = self._handle_ssap_request(uri, payload)
                await ws.send_json({"type": "response", "id": msg_id, "payload": resp_payload})
        return ws

    def _handle_ssap_request(self, uri: str, payload: Dict[str, Any]) -> Dict[str, Any]:
        self.command_log.append({"uri": uri, "payload": payload})
        logger.info("[LG] %s %s", uri, payload)

        if uri == "ssap://system/turnOff":
            self.power_on = False
            return {"returnValue": True}

        if uri == "ssap://system/getSystemInfo":
            return {"returnValue": True, "modelName": "OLED65C3PSA", "receiverType": "dvb", "deviceName": self.name}

        if uri == "ssap://tv/getExternalInputList":
            return {"returnValue": True, "devices": self.inputs}

        if uri == "ssap://tv/switchInput":
            target = str(payload.get("inputId", "HDMI_1"))
            self.current_input = target
            return {"returnValue": True, "inputId": self.current_input}

        if uri == "ssap://system.launcher/launch":
            app_id = str(payload.get("id", ""))
            for inp in self.inputs:
                if inp["appId"] == app_id:
                    self.current_input = inp["id"]
                    break
            return {"returnValue": True, "id": app_id, "sessionId": "sim-session"}

        if uri == "ssap://audio/setMute":
            self.muted = bool(payload.get("mute", not self.muted))
            return {"returnValue": True, "mute": self.muted}

        if uri == "ssap://audio/setVolume":
            self.volume = max(0, min(100, int(payload.get("volume", self.volume))))
            return {"returnValue": True, "volume": self.volume}

        if uri == "ssap://audio/volumeUp":
            self.volume = min(100, self.volume + 1)
            return {"returnValue": True, "volume": self.volume}

        if uri == "ssap://audio/volumeDown":
            self.volume = max(0, self.volume - 1)
            return {"returnValue": True, "volume": self.volume}

        if uri in ("ssap://audio/getStatus", "ssap://audio/getVolume"):
            return {"returnValue": True, "volume": self.volume, "mute": self.muted}

        return {"returnValue": True}
