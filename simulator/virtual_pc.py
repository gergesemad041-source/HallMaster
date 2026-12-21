"""Virtual multi-PC agent runner for HallMaster Simulator.

Reuses the REAL HallMasterServiceCore, SilentTimerEngine, and DesktopActionExecutor(dry_run=True)
from /pc-agent so every PC protocol path (HTTP, WebSocket, PIN auth, silent timers, blackout,
volume, slides) is tested identically to production.
"""

from __future__ import annotations

import asyncio
import json
import logging
from pathlib import Path
import socket
import sys
from typing import Any, Dict, List, Optional, Tuple

# Make pc-agent importable when running from E:\HallMaster\simulator
PC_AGENT_DIR = Path(__file__).resolve().parent.parent / "pc-agent"
if str(PC_AGENT_DIR) not in sys.path:
    sys.path.insert(0, str(PC_AGENT_DIR))

from hallmaster.config import ConfigManager
from hallmaster.desktop_actions import DesktopActionExecutor
from hallmaster.protocol import (
    DEFAULT_DISCOVERY_PORT,
    DISCOVERY_REQUEST_MAGIC,
    DISCOVERY_RESPONSE_TYPE,
)
from hallmaster.service_core import HallMasterServiceCore

logger = logging.getLogger("hallmaster.sim.pc")


class _MultiAgentDiscoveryProtocol(asyncio.DatagramProtocol):
    def __init__(self, agents: List["VirtualPcAgent"]) -> None:
        self._agents = agents
        self._transport: Optional[asyncio.DatagramTransport] = None

    def connection_made(self, transport: asyncio.BaseTransport) -> None:
        self._transport = transport  # type: ignore[assignment]

    def datagram_received(self, data: bytes, addr: Tuple[str, int]) -> None:
        if self._transport is None:
            return
        text = data.decode("utf-8", errors="ignore").strip()
        is_probe = text.startswith(DISCOVERY_REQUEST_MAGIC)
        if not is_probe and text.startswith("{"):
            try:
                parsed = json.loads(text)
                is_probe = isinstance(parsed, dict) and parsed.get("type") == DISCOVERY_REQUEST_MAGIC
            except json.JSONDecodeError:
                pass
        if not is_probe:
            return

        for agent in self._agents:
            info = agent.core.get_public_info()
            info["type"] = DISCOVERY_RESPONSE_TYPE
            try:
                self._transport.sendto(json.dumps(info, ensure_ascii=False).encode("utf-8"), addr)
            except OSError:
                pass


class VirtualPcAgent:
    """Single virtual HallMaster PC Agent running real ServiceCore in safe dry_run mode."""

    def __init__(
        self,
        *,
        name: str,
        device_id: str,
        http_port: int,
        data_root: Path,
        admin_pin: str = "9999",
        connection_pin: str = "1234",
    ) -> None:
        self.name = name
        self.http_port = http_port
        self.data_dir = data_root / name
        self.config = ConfigManager(self.data_dir / "config.json")
        self.config.initialize(
            admin_pin=admin_pin,
            connection_pin=connection_pin,
            display_name=name,
            http_port=http_port,
            discovery_port=DEFAULT_DISCOVERY_PORT,
            ipc_port=http_port + 1000,
            dry_run=True,
            enable_bluetooth=False,
            device_id=device_id,
        )
        self.desktop = DesktopActionExecutor(dry_run=True)
        self.desktop_log: List[Dict[str, Any]] = []

        def _exec_desktop(cmd: str, params: Dict[str, Any]) -> Dict[str, Any]:
            if cmd == "__state__":
                return self.desktop.current_state()
            res = self.desktop.execute(cmd, params)
            self.desktop_log.append({"command": cmd, "params": params, "result": res})
            return res

        self.core = HallMasterServiceCore(
            self.config,
            dry_run_override=True,
            enable_bluetooth_override=False,
            enable_discovery=False,  # Handled centrally by MultiAgentDiscovery for all virtual PCs
            enable_ipc=False,
            direct_desktop_executor=_exec_desktop,
        )

    async def start(self) -> None:
        await self.core.start()

    async def stop(self) -> None:
        await self.core.stop()
        self.desktop.close()

    def reset(self) -> None:
        self.core.timer_engine.cancel()
        self.desktop.blackout.toggle(False)
        self.desktop.execute("set_volume", {"level": 50})
        self.desktop.execute("volume_mute", {"muted": False})
        self.desktop_log.clear()

    def state(self) -> Dict[str, Any]:
        status = self.core.get_full_status()
        status["last_desktop_commands"] = self.desktop_log[-10:]
        return status


class VirtualPcFleet:
    """Runs multiple VirtualPcAgent instances + shared UDP 8766 discovery responder."""

    def __init__(
        self,
        *,
        data_root: Path,
        count: int = 2,
        base_http_port: int = 8765,
        port_step: int = 10,
        discovery_port: int = DEFAULT_DISCOVERY_PORT,
        admin_pin: str = "9999",
        connection_pin: str = "1234",
    ) -> None:
        self.discovery_port = discovery_port
        self.agents: List[VirtualPcAgent] = []
        for idx in range(1, count + 1):
            name = f"HALL-PC-{idx}"
            self.agents.append(
                VirtualPcAgent(
                    name=name,
                    device_id=f"sim-pc-000{idx}",
                    http_port=base_http_port + (idx - 1) * port_step,
                    data_root=data_root,
                    admin_pin=admin_pin,
                    connection_pin=connection_pin,
                )
            )
        self._discovery_transport: Optional[asyncio.DatagramTransport] = None

    async def start(self) -> None:
        for agent in self.agents:
            await agent.start()

        loop = asyncio.get_running_loop()
        sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM, socket.IPPROTO_UDP)
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
        sock.bind(("0.0.0.0", self.discovery_port))
        sock.setblocking(False)
        self._discovery_transport, _ = await loop.create_datagram_endpoint(
            lambda: _MultiAgentDiscoveryProtocol(self.agents),
            sock=sock,
        )
        logger.info(
            "Virtual PC fleet ready (%d PCs on ports %s; UDP discovery :%d)",
            len(self.agents),
            [a.http_port for a in self.agents],
            self.discovery_port,
        )

    async def stop(self) -> None:
        if self._discovery_transport is not None:
            self._discovery_transport.close()
            self._discovery_transport = None
        for agent in self.agents:
            await agent.stop()

    def reset(self) -> None:
        for agent in self.agents:
            agent.reset()

    def states(self) -> List[Dict[str, Any]]:
        return [a.state() for a in self.agents]
