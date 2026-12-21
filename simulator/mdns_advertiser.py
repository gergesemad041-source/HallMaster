"""Real mDNS advertiser (zeroconf) for Virtual Android TV (_androidtvremote2._tcp & _googlecast._tcp)."""

from __future__ import annotations

import logging
import socket
from typing import List, Optional

from zeroconf import ServiceInfo
from zeroconf.asyncio import AsyncZeroconf

logger = logging.getLogger("hallmaster.sim.mdns")


class MdnsAdvertiser:
    """Registers virtual Android TV mDNS services so Android NsdManager discovers them automatically."""

    def __init__(self, lan_ip: str, tv_name: str, remote_port: int = 6466, mac: str = "AA:BB:CC:11:22:03") -> None:
        self.lan_ip = lan_ip
        self.tv_name = tv_name
        self.remote_port = remote_port
        self.mac = mac
        self._azc: Optional[AsyncZeroconf] = None
        self._infos: List[ServiceInfo] = []
        self.active = False

    async def start(self) -> bool:
        try:
            self._azc = AsyncZeroconf()
            addr = socket.inet_aton(self.lan_ip)
            safe_name = self.tv_name.replace(".", "-")

            info_remote = ServiceInfo(
                type_="_androidtvremote2._tcp.local.",
                name=f"{safe_name}._androidtvremote2._tcp.local.",
                addresses=[addr],
                port=self.remote_port,
                properties={"bt": self.mac, "fn": self.tv_name},
                server="hallmaster-androidtv.local.",
            )
            info_cast = ServiceInfo(
                type_="_googlecast._tcp.local.",
                name=f"{safe_name}._googlecast._tcp.local.",
                addresses=[addr],
                port=8009,
                properties={"fn": self.tv_name, "md": "Android TV Virtual", "id": self.mac.replace(":", "")},
                server="hallmaster-androidtv.local.",
            )
            self._infos = [info_remote, info_cast]
            for info in self._infos:
                await self._azc.async_register_service(info, allow_name_change=True, strict=False)
            self.active = True
            logger.info("mDNS advertising _androidtvremote2._tcp & _googlecast._tcp at %s:%d", self.lan_ip, self.remote_port)
            return True
        except Exception as exc:
            logger.warning("mDNS advertiser failed (%s); continuing without mDNS.", exc)
            self.active = False
            return False

    async def stop(self) -> None:
        if self._azc is not None:
            for info in self._infos:
                try:
                    await self._azc.async_unregister_service(info)
                except Exception:
                    pass
            try:
                await self._azc.async_close()
            except Exception:
                pass
            self._azc = None
        self._infos.clear()
        self.active = False
