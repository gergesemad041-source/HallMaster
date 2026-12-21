"""Virtual Hisense / Toshiba VIDAA Smart TV implementing real MQTT v3.1.1 over TLS (port 36669)."""

from __future__ import annotations

import asyncio
import json
import logging
import ssl
import struct
from typing import Any, Dict, List, Optional, Set, Tuple

logger = logging.getLogger("hallmaster.sim.vidaa")


def _mqtt_encode_remaining_length(length: int) -> bytes:
    out = bytearray()
    while True:
        digit = length % 128
        length //= 128
        if length > 0:
            digit |= 0x80
        out.append(digit)
        if length == 0:
            break
    return bytes(out)


async def _mqtt_read_remaining_length(reader: asyncio.StreamReader) -> Optional[int]:
    multiplier = 1
    value = 0
    while True:
        b = await reader.read(1)
        if not b:
            return None
        encoded = b[0]
        value += (encoded & 127) * multiplier
        multiplier *= 128
        if (encoded & 128) == 0:
            return value


def _mqtt_build_publish(topic: str, payload: str | bytes) -> bytes:
    topic_b = topic.encode("utf-8")
    payload_b = payload.encode("utf-8") if isinstance(payload, str) else payload
    body = struct.pack("!H", len(topic_b)) + topic_b + payload_b
    return bytes([0x30]) + _mqtt_encode_remaining_length(len(body)) + body


class VirtualVidaaTv:
    """Emulates a Hisense/Toshiba VIDAA TV speaking RemoteNow MQTT over TLS on port 36669."""

    def __init__(
        self,
        *,
        name: str = "Toshiba VIDAA Hall TV",
        mac: str = "AA:BB:CC:11:22:04",
        port: int = 36669,
        pairing_pin: str = "1234",
        ssl_context: Optional[ssl.SSLContext] = None,
    ) -> None:
        self.name = name
        self.mac = mac
        self.port = port
        self.pairing_pin = pairing_pin
        self.ssl_context = ssl_context

        self.power_on: bool = True
        self.current_input: str = "HDMI1"
        self.volume: int = 20
        self.muted: bool = False
        self.authenticated_clients: Set[str] = set()
        self.command_log: List[Dict[str, Any]] = []

        self.sources = [
            {"sourceid": "TV", "sourcename": "TV", "displayname": "TV"},
            {"sourceid": "HDMI1", "sourcename": "HDMI 1", "displayname": "HDMI 1"},
            {"sourceid": "HDMI2", "sourcename": "HDMI 2", "displayname": "HDMI 2"},
            {"sourceid": "HDMI3", "sourcename": "HDMI 3", "displayname": "HDMI 3"},
            {"sourceid": "HDMI4", "sourcename": "HDMI 4", "displayname": "HDMI 4"},
            {"sourceid": "AV", "sourcename": "AV", "displayname": "AV"},
        ]
        self._server: Optional[asyncio.AbstractServer] = None

    def reset(self) -> None:
        self.power_on = True
        self.current_input = "HDMI1"
        self.volume = 20
        self.muted = False
        self.command_log.clear()

    def state(self) -> Dict[str, Any]:
        return {
            "brand": "VIDAA (Hisense/Toshiba)",
            "name": self.name,
            "mac": self.mac,
            "ports": {"mqtts": self.port},
            "pairing_pin": self.pairing_pin,
            "power_on": self.power_on,
            "current_input": self.current_input,
            "volume": self.volume,
            "muted": self.muted,
            "authenticated_clients": len(self.authenticated_clients),
            "last_commands": self.command_log[-10:],
        }

    async def start(self) -> None:
        self._server = await asyncio.start_server(
            self._handle_mqtt_client,
            host="0.0.0.0",
            port=self.port,
            ssl=self.ssl_context,
            reuse_address=True,
        )
        logger.info(
            "Virtual VIDAA TV '%s' listening on mqtts://:%d (PIN=%s)",
            self.name,
            self.port,
            self.pairing_pin,
        )

    async def stop(self) -> None:
        if self._server is not None:
            self._server.close()
            await self._server.wait_closed()
            self._server = None

    async def _handle_mqtt_client(
        self, reader: asyncio.StreamReader, writer: asyncio.StreamWriter
    ) -> None:
        client_id = "mobile"
        try:
            while True:
                first = await reader.read(1)
                if not first:
                    break
                header = first[0]
                packet_type = (header >> 4) & 0x0F
                flags = header & 0x0F
                rem_len = await _mqtt_read_remaining_length(reader)
                if rem_len is None:
                    break
                body = await reader.readexactly(rem_len) if rem_len > 0 else b""

                if packet_type == 1:  # CONNECT
                    client_id = self._parse_connect_client_id(body) or client_id
                    # CONNACK (session_present=0, return_code=0 accepted)
                    writer.write(b"\x20\x02\x00\x00")
                    await writer.drain()
                elif packet_type == 8:  # SUBSCRIBE
                    pid = struct.unpack("!H", body[:2])[0]
                    qos_grants = self._count_subscribe_topics(body[2:])
                    suback_body = struct.pack("!H", pid) + bytes([0] * max(1, qos_grants))
                    writer.write(bytes([0x90]) + _mqtt_encode_remaining_length(len(suback_body)) + suback_body)
                    await writer.drain()
                elif packet_type == 3:  # PUBLISH
                    topic, payload_str, pid = self._parse_publish(body, flags)
                    if pid is not None:
                        writer.write(struct.pack("!BBH", 0x40, 0x02, pid))
                    responses = self._process_vidaa_publish(topic, payload_str, client_id)
                    for resp_topic, resp_payload in responses:
                        writer.write(_mqtt_build_publish(resp_topic, resp_payload))
                    await writer.drain()
                elif packet_type == 12:  # PINGREQ
                    writer.write(b"\xD0\x00")
                    await writer.drain()
                elif packet_type == 14:  # DISCONNECT
                    break
        except (asyncio.IncompleteReadError, ConnectionError):
            pass
        except Exception:
            logger.debug("VIDAA MQTT session closed", exc_info=True)
        finally:
            try:
                writer.close()
                await writer.wait_closed()
            except Exception:
                pass

    @staticmethod
    def _parse_connect_client_id(body: bytes) -> str:
        try:
            proto_len = struct.unpack("!H", body[0:2])[0]
            offset = 2 + proto_len + 4  # level(1) + flags(1) + keepalive(2)
            cid_len = struct.unpack("!H", body[offset : offset + 2])[0]
            return body[offset + 2 : offset + 2 + cid_len].decode("utf-8", errors="ignore")
        except Exception:
            return "mobile"

    @staticmethod
    def _count_subscribe_topics(buf: bytes) -> int:
        i = 0
        count = 0
        while i + 2 <= len(buf):
            tlen = struct.unpack("!H", buf[i : i + 2])[0]
            i += 2 + tlen + 1
            count += 1
        return count

    @staticmethod
    def _parse_publish(body: bytes, flags: int) -> Tuple[str, str, Optional[int]]:
        tlen = struct.unpack("!H", body[0:2])[0]
        topic = body[2 : 2 + tlen].decode("utf-8", errors="ignore")
        idx = 2 + tlen
        qos = (flags >> 1) & 0x03
        pid: Optional[int] = None
        if qos > 0:
            pid = struct.unpack("!H", body[idx : idx + 2])[0]
            idx += 2
        payload_str = body[idx:].decode("utf-8", errors="ignore").strip()
        return topic, payload_str, pid

    def _process_vidaa_publish(
        self, topic: str, payload_str: str, default_client: str
    ) -> List[Tuple[str, str]]:
        # Standard VIDAA topic format: /remoteapp/tv/<service>/<client_id>/actions/<action>
        parts = [p for p in topic.split("/") if p]
        client_id = parts[3] if len(parts) >= 6 else default_client
        action = parts[-1] if parts else ""
        self.command_log.append({"topic": topic, "payload": payload_str})
        logger.info("[VIDAA] %s -> %s", topic, payload_str)

        if action == "authenticationcode":
            auth_num = payload_str
            try:
                parsed = json.loads(payload_str)
                if isinstance(parsed, dict):
                    auth_num = str(parsed.get("authNum", ""))
            except json.JSONDecodeError:
                pass
            ok = auth_num == self.pairing_pin
            if ok:
                self.authenticated_clients.add(client_id)
            return [
                (
                    f"/remoteapp/mobile/{client_id}/ui_service/data/authenticationcoderesult",
                    json.dumps({"result": 1 if ok else 0}),
                )
            ]

        if action == "gettvstate":
            return [
                (
                    f"/remoteapp/mobile/{client_id}/ui_service/data/state",
                    json.dumps({"statetype": "live" if self.power_on else "standby", "source": self.current_input}),
                )
            ]

        if action == "sourcelist":
            return [
                (
                    f"/remoteapp/mobile/{client_id}/ui_service/data/sourcelist",
                    json.dumps(self.sources),
                )
            ]

        if action == "changesource":
            try:
                data = json.loads(payload_str)
                src = str(data.get("sourceid") or data.get("sourcename") or "HDMI1")
            except json.JSONDecodeError:
                src = payload_str or "HDMI1"
            self.current_input = src
            return [
                (
                    f"/remoteapp/mobile/{client_id}/ui_service/data/state",
                    json.dumps({"statetype": "live", "source": self.current_input}),
                )
            ]

        if action == "sendkey":
            key = payload_str
            if key in ("KEY_POWER", "KEY_POWEROFF"):
                self.power_on = False
            elif key == "KEY_MUTE":
                self.muted = not self.muted
            elif key == "KEY_VOLUMEUP":
                self.volume = min(100, self.volume + 1)
            elif key == "KEY_VOLUMEDOWN":
                self.volume = max(0, self.volume - 1)
            elif key.startswith("KEY_HDMI"):
                self.current_input = key.replace("KEY_", "")
            elif key == "KEY_AV":
                self.current_input = "AV"
            elif key == "KEY_TV":
                self.current_input = "TV"
            return []

        if action == "changevolume":
            try:
                self.volume = max(0, min(100, int(payload_str)))
            except ValueError:
                pass
            return [
                (
                    f"/remoteapp/mobile/{client_id}/platform_service/data/volumechange",
                    json.dumps({"volume_value": self.volume, "volume_type": 0}),
                )
            ]

        if action == "getvolume":
            return [
                (
                    f"/remoteapp/mobile/{client_id}/platform_service/data/volumechange",
                    json.dumps({"volume_value": self.volume, "volume_type": 0}),
                )
            ]

        return []
