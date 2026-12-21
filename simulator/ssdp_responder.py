"""Real SSDP multicast responder (239.255.255.250:1900) for Virtual Hall Simulator.

Answers M-SEARCH queries so HallMaster's Android SSDP discovery detects virtual
LG webOS, Samsung Tizen, and Sony Bravia TVs on the LAN automatically.
"""

from __future__ import annotations

import asyncio
import logging
import socket
import struct
from typing import Dict, List, Optional, Tuple

logger = logging.getLogger("hallmaster.sim.ssdp")

SSDP_ADDR = "239.255.255.250"
SSDP_PORT = 1900


class _SsdpProtocol(asyncio.DatagramProtocol):
    def __init__(self, devices: List[Dict[str, str]]) -> None:
        self._devices = devices
        self._transport: Optional[asyncio.DatagramTransport] = None

    def connection_made(self, transport: asyncio.BaseTransport) -> None:
        self._transport = transport  # type: ignore[assignment]

    def datagram_received(self, data: bytes, addr: Tuple[str, int]) -> None:
        if self._transport is None:
            return
        text = data.decode("utf-8", errors="ignore")
        if not text.upper().startswith("M-SEARCH"):
            return

        st_requested = "ssdp:all"
        for line in text.splitlines():
            if line.lower().startswith("st:"):
                st_requested = line.split(":", 1)[1].strip().lower()
                break

        for dev in self._devices:
            dev_st = dev["st"]
            if st_requested in ("ssdp:all", "upnp:rootdevice") or st_requested == dev_st.lower():
                response = (
                    "HTTP/1.1 200 OK\r\n"
                    "CACHE-CONTROL: max-age=1800\r\n"
                    "EXT:\r\n"
                    f"LOCATION: {dev['location']}\r\n"
                    f"SERVER: {dev['server']}\r\n"
                    f"ST: {dev_st}\r\n"
                    f"USN: {dev['usn']}\r\n"
                    "\r\n"
                ).encode("utf-8")
                try:
                    self._transport.sendto(response, addr)
                except OSError:
                    pass


class SsdpResponder:
    """Joins SSDP multicast group 239.255.255.250:1900 and advertises virtual smart TVs."""

    def __init__(self, devices: List[Dict[str, str]], port: int = SSDP_PORT) -> None:
        self.devices = devices
        self.port = port
        self._transport: Optional[asyncio.DatagramTransport] = None
        self.active = False

    async def start(self) -> bool:
        loop = asyncio.get_running_loop()
        sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM, socket.IPPROTO_UDP)
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        try:
            sock.bind(("", self.port))
            mreq = struct.pack("4s4s", socket.inet_aton(SSDP_ADDR), socket.inet_aton("0.0.0.0"))
            sock.setsockopt(socket.IPPROTO_IP, socket.IP_ADD_MEMBERSHIP, mreq)
            sock.setblocking(False)
            self._transport, _ = await loop.create_datagram_endpoint(
                lambda: _SsdpProtocol(self.devices),
                sock=sock,
            )
            self.active = True
            logger.info("SSDP responder listening on %s:%d (%d virtual TVs)", SSDP_ADDR, self.port, len(self.devices))
            return True
        except OSError as exc:
            sock.close()
            logger.warning("SSDP port %d unavailable (%s); continuing without SSDP multicast.", self.port, exc)
            self.active = False
            return False

    async def stop(self) -> None:
        if self._transport is not None:
            self._transport.close()
            self._transport = None
        self.active = False
