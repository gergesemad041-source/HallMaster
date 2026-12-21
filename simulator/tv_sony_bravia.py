"""Virtual Sony Bravia Smart TV implementing real HTTP JSON-RPC (/sony/system, /sony/avContent, /sony/audio)."""

from __future__ import annotations

import logging
from typing import Any, Dict, List, Optional

from aiohttp import web

logger = logging.getLogger("hallmaster.sim.sony")


class VirtualSonyBraviaTv:
    """Emulates a Sony Bravia TV with X-Auth-PSK authentication and JSON-RPC 1.0 APIs."""

    def __init__(
        self,
        *,
        name: str = "Sony Bravia Hall TV",
        udn: str = "uuid:11111111-2222-3333-4444-555555550005",
        mac: str = "AA:BB:CC:11:22:05",
        port: int = 80,
        fallback_port: int = 8080,
        psk: str = "0000",
    ) -> None:
        self.name = name
        self.udn = udn
        self.mac = mac
        self.requested_port = port
        self.fallback_port = fallback_port
        self.port = port
        self.psk = psk

        self.power_on: bool = True
        self.current_input: str = "extInput:hdmi?port=1"
        self.volume: int = 22
        self.muted: bool = False
        self.command_log: List[Dict[str, Any]] = []

        self.inputs = [
            {"uri": "extInput:hdmi?port=1", "title": "HDMI 1", "label": "HDMI 1", "status": "true"},
            {"uri": "extInput:hdmi?port=2", "title": "HDMI 2", "label": "HDMI 2", "status": "true"},
            {"uri": "extInput:hdmi?port=3", "title": "HDMI 3", "label": "HDMI 3", "status": "true"},
            {"uri": "extInput:hdmi?port=4", "title": "HDMI 4", "label": "HDMI 4", "status": "false"},
            {"uri": "extInput:composite?port=1", "title": "AV", "label": "AV", "status": "true"},
        ]
        self._runner: Optional[web.AppRunner] = None

    def reset(self) -> None:
        self.power_on = True
        self.current_input = "extInput:hdmi?port=1"
        self.volume = 22
        self.muted = False
        self.command_log.clear()

    def state(self) -> Dict[str, Any]:
        return {
            "brand": "Sony Bravia",
            "name": self.name,
            "udn": self.udn,
            "mac": self.mac,
            "ports": {"http": self.port},
            "psk": self.psk,
            "power_on": self.power_on,
            "current_input": self.current_input,
            "volume": self.volume,
            "muted": self.muted,
            "last_commands": self.command_log[-10:],
        }

    async def start(self) -> None:
        app = web.Application()
        app.router.add_post("/sony/system", self._on_system)
        app.router.add_post("/sony/avContent", self._on_av_content)
        app.router.add_post("/sony/audio", self._on_audio)
        app.router.add_get("/sony-description.xml", self._on_description_xml)

        self._runner = web.AppRunner(app, access_log=None)
        await self._runner.setup()

        try:
            await web.TCPSite(self._runner, "0.0.0.0", self.requested_port, reuse_address=True).start()
            self.port = self.requested_port
        except OSError as exc:
            logger.warning(
                "Sony Bravia port %d busy (%s); binding fallback port %d",
                self.requested_port,
                exc,
                self.fallback_port,
            )
            await web.TCPSite(self._runner, "0.0.0.0", self.fallback_port, reuse_address=True).start()
            self.port = self.fallback_port

        logger.info("Virtual Sony Bravia TV '%s' listening on http://:%d (PSK=%s)", self.name, self.port, self.psk)

    async def stop(self) -> None:
        if self._runner is not None:
            await self._runner.cleanup()
            self._runner = None

    def _check_psk(self, request: web.Request) -> bool:
        return request.headers.get("X-Auth-PSK", "") == self.psk

    async def _on_description_xml(self, request: web.Request) -> web.Response:
        xml = f"""<?xml version="1.0" encoding="utf-8"?>
<root xmlns="urn:schemas-upnp-org:device-1-0">
  <device>
    <deviceType>urn:schemas-sony-com:service:ScalarWebAPI:1</deviceType>
    <friendlyName>{self.name}</friendlyName>
    <manufacturer>Sony Corporation</manufacturer>
    <modelName>XR-65A80L</modelName>
    <UDN>{self.udn}</UDN>
  </device>
</root>"""
        return web.Response(text=xml, content_type="application/xml")

    async def _on_system(self, request: web.Request) -> web.Response:
        if not self._check_psk(request):
            return web.json_response({"error": [403, "Forbidden"]}, status=403)
        body = await request.json()
        method = body.get("method")
        params = body.get("params") or []
        req_id = body.get("id", 1)
        self.command_log.append({"endpoint": "/sony/system", "method": method, "params": params})

        if method == "getSystemInformation":
            return web.json_response(
                {
                    "id": req_id,
                    "result": [
                        {
                            "product": "TV",
                            "name": self.name,
                            "model": "XR-65A80L",
                            "macAddr": self.mac,
                            "serial": "SIM-SONY-001",
                        }
                    ],
                }
            )
        if method == "getPowerStatus":
            return web.json_response({"id": req_id, "result": [{"status": "active" if self.power_on else "standby"}]})
        if method == "setPowerStatus":
            if params and isinstance(params[0], dict):
                self.power_on = bool(params[0].get("status", False))
            return web.json_response({"id": req_id, "result": []})

        return web.json_response({"id": req_id, "error": [12, "No Such Method"]}, status=404)

    async def _on_av_content(self, request: web.Request) -> web.Response:
        if not self._check_psk(request):
            return web.json_response({"error": [403, "Forbidden"]}, status=403)
        body = await request.json()
        method = body.get("method")
        params = body.get("params") or []
        req_id = body.get("id", 1)
        self.command_log.append({"endpoint": "/sony/avContent", "method": method, "params": params})

        if method == "getCurrentExternalInputsStatus":
            return web.json_response({"id": req_id, "result": [self.inputs]})
        if method == "setPlayContent":
            if params and isinstance(params[0], dict) and params[0].get("uri"):
                self.current_input = str(params[0]["uri"])
            return web.json_response({"id": req_id, "result": []})

        return web.json_response({"id": req_id, "error": [12, "No Such Method"]}, status=404)

    async def _on_audio(self, request: web.Request) -> web.Response:
        if not self._check_psk(request):
            return web.json_response({"error": [403, "Forbidden"]}, status=403)
        body = await request.json()
        method = body.get("method")
        params = body.get("params") or []
        req_id = body.get("id", 1)
        self.command_log.append({"endpoint": "/sony/audio", "method": method, "params": params})

        if method == "getVolumeInformation":
            return web.json_response(
                {
                    "id": req_id,
                    "result": [[{"target": "speaker", "volume": self.volume, "mute": self.muted, "maxVolume": 100, "minVolume": 0}]],
                }
            )
        if method == "setAudioVolume":
            if params and isinstance(params[0], dict):
                vol_str = str(params[0].get("volume", self.volume))
                if vol_str.startswith("+"):
                    self.volume = min(100, self.volume + int(vol_str[1:]))
                elif vol_str.startswith("-"):
                    self.volume = max(0, self.volume - int(vol_str[1:]))
                else:
                    self.volume = max(0, min(100, int(vol_str)))
            return web.json_response({"id": req_id, "result": []})
        if method == "setAudioMute":
            if params and isinstance(params[0], dict):
                self.muted = bool(params[0].get("status", not self.muted))
            return web.json_response({"id": req_id, "result": []})

        return web.json_response({"id": req_id, "error": [12, "No Such Method"]}, status=404)
