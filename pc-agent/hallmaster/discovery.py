"""UDP Broadcast Discovery responder on port 8766.

Allows the HallMaster Android app to discover one or multiple HallMaster PC Agents
simultaneously across Local Wi-Fi / Mobile Hotspot networks with zero manual setup.
"""

from __future__ import annotations

import asyncio
import json
import logging
import socket
from typing import Any, Callable, Dict, Optional, Tuple

from .protocol import (
    DEFAULT_DISCOVERY_PORT,
    DISCOVERY_REQUEST_MAGIC,
    DISCOVERY_RESPONSE_TYPE,
)

logger = logging.getLogger("hallmaster.discovery")


class _DiscoveryProtocol(asyncio.DatagramProtocol):
    def __init__(self, get_info: Callable[[], Dict[str, Any]]) -> None:
        self._get_info = get_info
        self._transport: Optional[asyncio.DatagramTransport] = None

    def connection_made(self, transport: asyncio.BaseTransport) -> None:
        self._transport = transport  # type: ignore[assignment]

    def datagram_received(self, data: bytes, addr: Tuple[str, int]) -> None:
        if self._transport is None:
            return
        try:
            text = data.decode("utf-8", errors="ignore").strip()
        except Exception:
            return

        is_probe = False
        if text.startswith(DISCOVERY_REQUEST_MAGIC):
            is_probe = True
        elif text.startswith("{"):
            try:
                msg = json.loads(text)
                if isinstance(msg, dict) and msg.get("type") == DISCOVERY_REQUEST_MAGIC:
                    is_probe = True
            except json.JSONDecodeError:
                pass

        if not is_probe:
            return

        info = self._get_info()
        info["type"] = DISCOVERY_RESPONSE_TYPE
        payload = json.dumps(info, ensure_ascii=False).encode("utf-8")
        try:
            self._transport.sendto(payload, addr)
            logger.debug("Replied to discovery probe from %s:%d", addr[0], addr[1])
        except OSError as exc:
            logger.debug("Failed sending discovery reply to %s: %s", addr, exc)


class UdpDiscoveryResponder:
    """Binds UDP 0.0.0.0:8766 (with SO_REUSEADDR) and replies to discovery broadcasts."""

    def __init__(
        self,
        get_info: Callable[[], Dict[str, Any]],
        *,
        port: int = DEFAULT_DISCOVERY_PORT,
        bind_host: str = "0.0.0.0",
    ) -> None:
        self._get_info = get_info
        self.port = int(port)
        self.bind_host = bind_host
        self._transport: Optional[asyncio.DatagramTransport] = None

    async def start(self) -> None:
        loop = asyncio.get_running_loop()
        sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM, socket.IPPROTO_UDP)
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
        sock.bind((self.bind_host, self.port))
        sock.setblocking(False)

        self._transport, _ = await loop.create_datagram_endpoint(
            lambda: _DiscoveryProtocol(self._get_info),
            sock=sock,
        )
        logger.info("UDP discovery responder listening on %s:%d", self.bind_host, self.port)

    async def stop(self) -> None:
        if self._transport is not None:
            self._transport.close()
            self._transport = None
