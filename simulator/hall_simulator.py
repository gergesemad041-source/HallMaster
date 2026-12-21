"""HallMaster Virtual Hall Simulator — Full-stack local test harness.

Emulates a complete Smart Hall on localhost / LAN so every PC & TV feature can be tested
end-to-end at home without physical hall hardware:
  - LG webOS Smart TV        (ws://3000, wss://3001 + SSDP)
  - Samsung Tizen Smart TV   (ws://8001, wss://8002 + REST /api/v2/ + SSDP)
  - Android TV / Google TV   (TLS+Protobuf 6466/6467 + ADB 5555 + mDNS)
  - VIDAA (Hisense/Toshiba)  (MQTT over TLS 36669, PIN: 1234)
  - Sony Bravia Smart TV     (HTTP JSON-RPC 80/8080, PSK: 0000 + SSDP)
  - Multiple HallMaster PCs  (HTTP/WS 8765, 8775 + UDP Discovery 8766, PIN: 1234)
  - Live Inspector API       (http://127.0.0.1:8899/api/state & POST /api/reset)
"""

from __future__ import annotations

import argparse
import asyncio
import logging
from pathlib import Path
import signal
import sys
from typing import Any, Dict, Optional

from aiohttp import web

from certs import create_server_ssl_context, detect_lan_ip
from mdns_advertiser import MdnsAdvertiser
from ssdp_responder import SsdpResponder
from tv_android_tv import VirtualAndroidTv
from tv_lg_webos import VirtualLgWebOsTv
from tv_samsung_tizen import VirtualSamsungTizenTv
from tv_sony_bravia import VirtualSonyBraviaTv
from tv_vidaa import VirtualVidaaTv
from virtual_pc import VirtualPcFleet

logger = logging.getLogger("hallmaster.simulator")


class VirtualHallSimulator:
    """Orchestrates all virtual TVs, virtual PCs, SSDP/mDNS discovery, and Inspector API."""

    def __init__(
        self,
        *,
        cache_dir: Optional[Path] = None,
        pc_count: int = 2,
        pc_connection_pin: str = "1234",
        pc_admin_pin: str = "9999",
        sony_port: int = 80,
        sony_fallback_port: int = 8080,
        inspector_port: int = 8899,
        enable_ssdp: bool = True,
        enable_mdns: bool = True,
    ) -> None:
        root = Path(__file__).resolve().parent.parent
        self.cache_dir = cache_dir or (root / ".cache" / "simulator")
        self.lan_ip = detect_lan_ip()
        self.ssl_ctx = create_server_ssl_context(self.cache_dir / "certs", self.lan_ip)

        self.lg_tv = VirtualLgWebOsTv(ssl_context=self.ssl_ctx)
        self.samsung_tv = VirtualSamsungTizenTv(ssl_context=self.ssl_ctx)
        self.android_tv = VirtualAndroidTv(ssl_context=self.ssl_ctx)
        self.vidaa_tv = VirtualVidaaTv(ssl_context=self.ssl_ctx)
        self.sony_tv = VirtualSonyBraviaTv(port=sony_port, fallback_port=sony_fallback_port)

        self.pc_fleet = VirtualPcFleet(
            data_root=self.cache_dir / "pcs",
            count=pc_count,
            connection_pin=pc_connection_pin,
            admin_pin=pc_admin_pin,
        )

        self._enable_ssdp = enable_ssdp
        self._enable_mdns = enable_mdns
        self.ssdp: Optional[SsdpResponder] = None
        self.mdns: Optional[MdnsAdvertiser] = None

        self.inspector_port = inspector_port
        self._inspector_runner: Optional[web.AppRunner] = None

    async def start(self) -> None:
        await self.lg_tv.start()
        await self.samsung_tv.start()
        await self.android_tv.start()
        await self.vidaa_tv.start()
        await self.sony_tv.start()
        await self.pc_fleet.start()

        if self._enable_ssdp:
            ssdp_devices = [
                {
                    "st": "urn:lge-com:service:webos-second-screen:1",
                    "usn": f"{self.lg_tv.udn}::urn:lge-com:service:webos-second-screen:1",
                    "location": f"http://{self.lan_ip}:{self.lg_tv.ws_port}/lg-description.xml",
                    "server": "Linux/4.0 UPnP/1.0 WebOS/23",
                },
                {
                    "st": "urn:samsung.com:device:RemoteControlReceiver:1",
                    "usn": f"{self.samsung_tv.udn}::urn:samsung.com:device:RemoteControlReceiver:1",
                    "location": f"http://{self.lan_ip}:{self.samsung_tv.http_port}/samsung-description.xml",
                    "server": "SHP, UPnP/1.0, Samsung UPnP SDK/1.0",
                },
                {
                    "st": "urn:schemas-sony-com:service:ScalarWebAPI:1",
                    "usn": f"{self.sony_tv.udn}::urn:schemas-sony-com:service:ScalarWebAPI:1",
                    "location": f"http://{self.lan_ip}:{self.sony_tv.port}/sony-description.xml",
                    "server": "Linux/4.9 UPnP/1.0 SonyBravia/1.0",
                },
            ]
            self.ssdp = SsdpResponder(ssdp_devices)
            await self.ssdp.start()

        if self._enable_mdns:
            self.mdns = MdnsAdvertiser(
                self.lan_ip,
                self.android_tv.name,
                remote_port=self.android_tv.remote_port,
                mac=self.android_tv.mac,
            )
            await self.mdns.start()

        await self._start_inspector()

    async def stop(self) -> None:
        if self._inspector_runner is not None:
            await self._inspector_runner.cleanup()
            self._inspector_runner = None
        if self.mdns is not None:
            await self.mdns.stop()
        if self.ssdp is not None:
            await self.ssdp.stop()
        await self.pc_fleet.stop()
        await self.sony_tv.stop()
        await self.vidaa_tv.stop()
        await self.android_tv.stop()
        await self.samsung_tv.stop()
        await self.lg_tv.stop()

    def snapshot(self) -> Dict[str, Any]:
        return {
            "lan_ip": self.lan_ip,
            "discovery": {
                "ssdp_active": bool(self.ssdp and self.ssdp.active),
                "mdns_active": bool(self.mdns and self.mdns.active),
                "udp_pc_port": self.pc_fleet.discovery_port,
            },
            "tvs": {
                "lg_webos": self.lg_tv.state(),
                "samsung_tizen": self.samsung_tv.state(),
                "android_tv": self.android_tv.state(),
                "vidaa": self.vidaa_tv.state(),
                "sony_bravia": self.sony_tv.state(),
            },
            "pcs": self.pc_fleet.states(),
        }

    def reset_all(self) -> None:
        self.lg_tv.reset()
        self.samsung_tv.reset()
        self.android_tv.reset()
        self.vidaa_tv.reset()
        self.sony_tv.reset()
        self.pc_fleet.reset()

    async def _start_inspector(self) -> None:
        app = web.Application()
        app.router.add_get("/api/state", self._on_get_state)
        app.router.add_post("/api/reset", self._on_reset)
        self._inspector_runner = web.AppRunner(app, access_log=None)
        await self._inspector_runner.setup()
        await web.TCPSite(self._inspector_runner, "0.0.0.0", self.inspector_port, reuse_address=True).start()
        logger.info("Simulator Inspector API listening on http://%s:%d/api/state", self.lan_ip, self.inspector_port)

    async def _on_get_state(self, request: web.Request) -> web.Response:
        return web.json_response(self.snapshot())

    async def _on_reset(self, request: web.Request) -> web.Response:
        self.reset_all()
        return web.json_response({"ok": True, "state": self.snapshot()})


def _print_banner(sim: VirtualHallSimulator) -> None:
    print("=" * 72)
    print("  HallMaster Virtual Hall Simulator — Running")
    print("=" * 72)
    print(f"  LAN IP Address   : {sim.lan_ip}")
    print(f"  Inspector API    : http://{sim.lan_ip}:{sim.inspector_port}/api/state")
    print("-" * 72)
    print(f"  [TV 1] LG webOS        : ws://:{sim.lg_tv.ws_port} | wss://:{sim.lg_tv.wss_port}")
    print(f"  [TV 2] Samsung Tizen   : ws://:{sim.samsung_tv.http_port} | wss://:{sim.samsung_tv.https_port}")
    print(
        f"  [TV 3] Android TV      : TLS :{sim.android_tv.remote_port}/:{sim.android_tv.pairing_port} "
        f"(PIN {sim.android_tv.pairing_code}) | ADB :{sim.android_tv.adb_port}"
    )
    print(f"  [TV 4] VIDAA           : mqtts://:{sim.vidaa_tv.port} (PIN {sim.vidaa_tv.pairing_pin})")
    print(f"  [TV 5] Sony Bravia     : http://:{sim.sony_tv.port}/sony/* (PSK {sim.sony_tv.psk})")
    for idx, pc in enumerate(sim.pc_fleet.agents, start=1):
        print(f"  [PC {idx}] {pc.name:<15} : http://:{pc.http_port} (WS /ws, UDP Discovery :8766)")
    print("-" * 72)
    print(
        f"  Discovery: SSDP={'ON' if sim.ssdp and sim.ssdp.active else 'OFF'} | "
        f"mDNS={'ON' if sim.mdns and sim.mdns.active else 'OFF'} | UDP=8766"
    )
    print("  Press Ctrl+C to stop.")
    print("=" * 72)


async def _async_main(args: argparse.Namespace) -> int:
    sim = VirtualHallSimulator(
        pc_count=args.pcs,
        pc_connection_pin=args.pin,
        pc_admin_pin=args.admin_pin,
        sony_port=args.sony_port,
        sony_fallback_port=args.sony_fallback_port,
        inspector_port=args.inspector_port,
        enable_ssdp=not args.no_ssdp,
        enable_mdns=not args.no_mdns,
    )
    await sim.start()
    _print_banner(sim)

    stop_event = asyncio.Event()
    loop = asyncio.get_running_loop()

    def _request_stop(*_a) -> None:
        stop_event.set()

    for sig in (signal.SIGINT, signal.SIGTERM):
        try:
            loop.add_signal_handler(sig, _request_stop)
        except NotImplementedError:
            signal.signal(sig, _request_stop)

    try:
        await stop_event.wait()
    except KeyboardInterrupt:
        pass
    finally:
        await sim.stop()
    return 0


def main(argv: Optional[list[str]] = None) -> int:
    parser = argparse.ArgumentParser(description="HallMaster Virtual Hall Simulator")
    parser.add_argument("--pcs", type=int, default=2, help="Number of virtual PC agents (default: 2)")
    parser.add_argument("--pin", type=str, default="1234", help="Connection PIN for virtual PCs (default: 1234)")
    parser.add_argument("--admin-pin", type=str, default="9999", help="Admin PIN for virtual PCs (default: 9999)")
    parser.add_argument("--sony-port", type=int, default=80, help="Primary Sony Bravia HTTP port (default: 80)")
    parser.add_argument("--sony-fallback-port", type=int, default=8080, help="Fallback Sony port if 80 is busy")
    parser.add_argument("--inspector-port", type=int, default=8899, help="Inspector HTTP API port (default: 8899)")
    parser.add_argument("--no-ssdp", action="store_true", help="Disable SSDP responder")
    parser.add_argument("--no-mdns", action="store_true", help="Disable mDNS advertiser")
    parser.add_argument("--verbose", action="store_true", help="Enable DEBUG logging")
    args = parser.parse_args(argv)

    logging.basicConfig(
        level=logging.DEBUG if args.verbose else logging.INFO,
        format="%(asctime)s [%(levelname)s] [%(name)s] %(message)s",
        datefmt="%H:%M:%S",
    )
    try:
        return asyncio.run(_async_main(args))
    except KeyboardInterrupt:
        return 0


if __name__ == "__main__":
    raise SystemExit(main())
