"""Virtual Android TV / Google TV implementing:
1. Real Android TV Remote Protocol v2 over TLS + varint-framed Protobuf (ports 6466 & 6467)
2. Real ADB-over-TCP binary protocol fallback (port 5555)
"""

from __future__ import annotations

import asyncio
import logging
import ssl
import struct
from typing import Any, Dict, List, Optional, Tuple

logger = logging.getLogger("hallmaster.sim.androidtv")

# Android KeyEvent keycodes used by Android TV Remote v2 & ADB
KEYCODE_VOLUME_UP = 24
KEYCODE_VOLUME_DOWN = 25
KEYCODE_POWER = 26
KEYCODE_VOLUME_MUTE = 164
KEYCODE_TV_INPUT = 178
KEYCODE_SLEEP = 223
KEYCODE_TV_INPUT_HDMI_1 = 243
KEYCODE_TV_INPUT_HDMI_2 = 244
KEYCODE_TV_INPUT_HDMI_3 = 245
KEYCODE_TV_INPUT_HDMI_4 = 246
KEYCODE_TV_INPUT_COMPOSITE_1 = 247

KEYCODE_NAME_MAP = {
    "KEYCODE_POWER": KEYCODE_POWER,
    "KEYCODE_SLEEP": KEYCODE_SLEEP,
    "KEYCODE_VOLUME_UP": KEYCODE_VOLUME_UP,
    "KEYCODE_VOLUME_DOWN": KEYCODE_VOLUME_DOWN,
    "KEYCODE_VOLUME_MUTE": KEYCODE_VOLUME_MUTE,
    "KEYCODE_TV_INPUT": KEYCODE_TV_INPUT,
    "KEYCODE_TV_INPUT_HDMI_1": KEYCODE_TV_INPUT_HDMI_1,
    "KEYCODE_TV_INPUT_HDMI_2": KEYCODE_TV_INPUT_HDMI_2,
    "KEYCODE_TV_INPUT_HDMI_3": KEYCODE_TV_INPUT_HDMI_3,
    "KEYCODE_TV_INPUT_HDMI_4": KEYCODE_TV_INPUT_HDMI_4,
    "KEYCODE_TV_INPUT_COMPOSITE_1": KEYCODE_TV_INPUT_COMPOSITE_1,
}

# ADB protocol constants
ADB_CNXN = 0x4E584E43
ADB_OPEN = 0x4E45504F
ADB_OKAY = 0x59414B4F
ADB_WRTE = 0x45545257
ADB_CLSE = 0x45534C43


# ---- Minimal Protobuf Wire Codec (zero external protoc dependency) ----

def pb_encode_varint(value: int) -> bytes:
    out = bytearray()
    v = value & 0xFFFFFFFFFFFFFFFF
    while True:
        b = v & 0x7F
        v >>= 7
        if v:
            out.append(b | 0x80)
        else:
            out.append(b)
            break
    return bytes(out)


def pb_field_varint(field_num: int, value: int) -> bytes:
    return pb_encode_varint((field_num << 3) | 0) + pb_encode_varint(value)


def pb_field_bytes(field_num: int, data: bytes) -> bytes:
    return pb_encode_varint((field_num << 3) | 2) + pb_encode_varint(len(data)) + data


def pb_field_str(field_num: int, text: str) -> bytes:
    return pb_field_bytes(field_num, text.encode("utf-8"))


def pb_decode_fields(buf: bytes) -> Dict[int, List[Any]]:
    fields: Dict[int, List[Any]] = {}
    i = 0
    n = len(buf)
    while i < n:
        tag, i = _read_varint_from_buf(buf, i)
        field_num = tag >> 3
        wire_type = tag & 0x07
        if wire_type == 0:
            val, i = _read_varint_from_buf(buf, i)
            fields.setdefault(field_num, []).append(val)
        elif wire_type == 2:
            length, i = _read_varint_from_buf(buf, i)
            data = buf[i : i + length]
            i += length
            fields.setdefault(field_num, []).append(data)
        elif wire_type == 5:
            val = struct.unpack("<I", buf[i : i + 4])[0]
            i += 4
            fields.setdefault(field_num, []).append(val)
        elif wire_type == 1:
            val = struct.unpack("<Q", buf[i : i + 8])[0]
            i += 8
            fields.setdefault(field_num, []).append(val)
        else:
            break
    return fields


def _read_varint_from_buf(buf: bytes, idx: int) -> Tuple[int, int]:
    shift = 0
    result = 0
    while idx < len(buf):
        b = buf[idx]
        idx += 1
        result |= (b & 0x7F) << shift
        if not (b & 0x80):
            return result, idx
        shift += 7
    raise EOFError("Truncated varint")


async def read_varint_framed(reader: asyncio.StreamReader) -> Optional[bytes]:
    shift = 0
    length = 0
    while True:
        b_raw = await reader.read(1)
        if not b_raw:
            return None
        b = b_raw[0]
        length |= (b & 0x7F) << shift
        if not (b & 0x80):
            break
        shift += 7
    if length == 0:
        return b""
    return await reader.readexactly(length)


def write_varint_framed(writer: asyncio.StreamWriter, payload: bytes) -> None:
    writer.write(pb_encode_varint(len(payload)) + payload)


# ---- Virtual Android TV Server ----

class VirtualAndroidTv:
    """Emulates an Android TV supporting Remote Protocol v2 (TLS 6466/6467) and ADB-over-TCP (5555)."""

    def __init__(
        self,
        *,
        name: str = "Android TV Hall Display",
        mac: str = "AA:BB:CC:11:22:03",
        remote_port: int = 6466,
        pairing_port: int = 6467,
        adb_port: int = 5555,
        pairing_code: str = "123456",
        ssl_context: Optional[ssl.SSLContext] = None,
    ) -> None:
        self.name = name
        self.mac = mac
        self.remote_port = remote_port
        self.pairing_port = pairing_port
        self.adb_port = adb_port
        self.pairing_code = pairing_code
        self.ssl_context = ssl_context

        self.power_on: bool = True
        self.current_input: str = "HDMI 1"
        self.volume: int = 18
        self.muted: bool = False
        self.paired_clients: int = 0
        self.command_log: List[Dict[str, Any]] = []

        self._pairing_server: Optional[asyncio.AbstractServer] = None
        self._remote_server: Optional[asyncio.AbstractServer] = None
        self._adb_server: Optional[asyncio.AbstractServer] = None

    def reset(self) -> None:
        self.power_on = True
        self.current_input = "HDMI 1"
        self.volume = 18
        self.muted = False
        self.command_log.clear()

    def state(self) -> Dict[str, Any]:
        return {
            "brand": "Android TV",
            "name": self.name,
            "mac": self.mac,
            "ports": {"remote": self.remote_port, "pairing": self.pairing_port, "adb": self.adb_port},
            "pairing_code": self.pairing_code,
            "power_on": self.power_on,
            "current_input": self.current_input,
            "volume": self.volume,
            "muted": self.muted,
            "paired_clients": self.paired_clients,
            "last_commands": self.command_log[-10:],
        }

    async def start(self) -> None:
        self._pairing_server = await asyncio.start_server(
            self._handle_pairing_client,
            host="0.0.0.0",
            port=self.pairing_port,
            ssl=self.ssl_context,
            reuse_address=True,
        )
        self._remote_server = await asyncio.start_server(
            self._handle_remote_client,
            host="0.0.0.0",
            port=self.remote_port,
            ssl=self.ssl_context,
            reuse_address=True,
        )
        self._adb_server = await asyncio.start_server(
            self._handle_adb_client,
            host="0.0.0.0",
            port=self.adb_port,
            reuse_address=True,
        )
        logger.info(
            "Virtual Android TV '%s' listening on TLS :%d (remote), TLS :%d (pairing, PIN=%s), TCP :%d (ADB)",
            self.name,
            self.remote_port,
            self.pairing_port,
            self.pairing_code,
            self.adb_port,
        )

    async def stop(self) -> None:
        for srv in (self._pairing_server, self._remote_server, self._adb_server):
            if srv is not None:
                srv.close()
                await srv.wait_closed()
        self._pairing_server = None
        self._remote_server = None
        self._adb_server = None

    def _apply_keycode(self, keycode: int, transport: str) -> None:
        self.command_log.append({"transport": transport, "keycode": keycode})
        logger.info("[AndroidTV/%s] KeyCode=%d", transport, keycode)

        if keycode in (KEYCODE_POWER, KEYCODE_SLEEP):
            self.power_on = False
        elif keycode == KEYCODE_VOLUME_UP:
            self.volume = min(100, self.volume + 1)
        elif keycode == KEYCODE_VOLUME_DOWN:
            self.volume = max(0, self.volume - 1)
        elif keycode == KEYCODE_VOLUME_MUTE:
            self.muted = not self.muted
        elif keycode == KEYCODE_TV_INPUT_HDMI_1:
            self.current_input = "HDMI 1"
        elif keycode == KEYCODE_TV_INPUT_HDMI_2:
            self.current_input = "HDMI 2"
        elif keycode == KEYCODE_TV_INPUT_HDMI_3:
            self.current_input = "HDMI 3"
        elif keycode == KEYCODE_TV_INPUT_HDMI_4:
            self.current_input = "HDMI 4"
        elif keycode == KEYCODE_TV_INPUT_COMPOSITE_1:
            self.current_input = "AV"
        elif keycode == KEYCODE_TV_INPUT:
            cycle = ["HDMI 1", "HDMI 2", "HDMI 3", "HDMI 4", "AV"]
            idx = cycle.index(self.current_input) if self.current_input in cycle else 0
            self.current_input = cycle[(idx + 1) % len(cycle)]

    async def _handle_pairing_client(
        self, reader: asyncio.StreamReader, writer: asyncio.StreamWriter
    ) -> None:
        try:
            while True:
                raw = await read_varint_framed(reader)
                if raw is None:
                    break
                fields = pb_decode_fields(raw)
                # 10: PairingRequest -> 11: PairingRequestAck
                if 10 in fields:
                    ack = (
                        pb_field_varint(1, 2)
                        + pb_field_varint(2, 200)
                        + pb_field_bytes(11, pb_field_str(1, self.name))
                    )
                    write_varint_framed(writer, ack)
                    await writer.drain()
                # 20: PairingOption -> 20: PairingOption (HEXADECIMAL length 6)
                elif 20 in fields:
                    enc = pb_field_varint(1, 3) + pb_field_varint(2, 6)
                    opt = pb_field_bytes(1, enc) + pb_field_varint(3, 1)
                    resp = pb_field_varint(1, 2) + pb_field_varint(2, 200) + pb_field_bytes(20, opt)
                    write_varint_framed(writer, resp)
                    await writer.drain()
                # 30: PairingConfiguration -> 31: PairingConfigurationAck
                elif 30 in fields:
                    resp = pb_field_varint(1, 2) + pb_field_varint(2, 200) + pb_field_bytes(31, b"")
                    write_varint_framed(writer, resp)
                    await writer.drain()
                # 40: PairingSecret -> 41: PairingSecretAck
                elif 40 in fields:
                    secret_msg = pb_decode_fields(fields[40][0])
                    client_secret = secret_msg.get(1, [b""])[0]
                    if client_secret:
                        self.paired_clients += 1
                        resp = (
                            pb_field_varint(1, 2)
                            + pb_field_varint(2, 200)
                            + pb_field_bytes(41, pb_field_bytes(1, client_secret))
                        )
                    else:
                        resp = pb_field_varint(1, 2) + pb_field_varint(2, 402)
                    write_varint_framed(writer, resp)
                    await writer.drain()
                    break
        except Exception:
            logger.debug("Android TV pairing session closed", exc_info=True)
        finally:
            try:
                writer.close()
                await writer.wait_closed()
            except Exception:
                pass

    async def _handle_remote_client(
        self, reader: asyncio.StreamReader, writer: asyncio.StreamWriter
    ) -> None:
        try:
            # Server sends initial RemoteConfigure on connect (per Android TV Remote v2 spec)
            dev_info = (
                pb_field_str(1, "HallMaster Virtual TV")
                + pb_field_str(2, "Google")
                + pb_field_varint(3, 1)
                + pb_field_str(4, "13")
                + pb_field_str(5, "com.google.android.tv.remote.service")
                + pb_field_str(6, "5.2.0")
            )
            server_cfg = pb_field_bytes(1, pb_field_varint(1, 622) + pb_field_bytes(2, dev_info))
            write_varint_framed(writer, server_cfg)
            await writer.drain()

            while True:
                raw = await read_varint_framed(reader)
                if raw is None:
                    break
                fields = pb_decode_fields(raw)
                # 1: RemoteConfigure -> reply RemoteSetActive + RemoteStart
                if 1 in fields:
                    write_varint_framed(writer, pb_field_bytes(2, pb_field_varint(1, 622)))
                    write_varint_framed(writer, pb_field_bytes(90, pb_field_varint(1, 1)))
                    await writer.drain()
                # 2: RemoteSetActive
                elif 2 in fields:
                    write_varint_framed(writer, pb_field_bytes(2, pb_field_varint(1, 622)))
                    await writer.drain()
                # 8: RemotePingRequest -> 9: RemotePingResponse
                elif 8 in fields:
                    ping_fields = pb_decode_fields(fields[8][0])
                    val1 = ping_fields.get(1, [0])[0]
                    write_varint_framed(writer, pb_field_bytes(9, pb_field_varint(1, val1)))
                    await writer.drain()
                # 10: RemoteKeyInject
                elif 10 in fields:
                    key_fields = pb_decode_fields(fields[10][0])
                    keycode = int(key_fields.get(1, [0])[0])
                    direction = int(key_fields.get(2, [3])[0])
                    # Ignore key-up (direction == 2) so short/long press executes once
                    if direction != 2:
                        self._apply_keycode(keycode, "remote_v2")
                # 50: RemoteSetVolumeLevel
                elif 50 in fields:
                    vol_fields = pb_decode_fields(fields[50][0])
                    if 5 in vol_fields:
                        self.volume = max(0, min(100, int(vol_fields[5][0])))
                    if 8 in vol_fields:
                        self.muted = bool(vol_fields[8][0])
                    self.command_log.append({"transport": "remote_v2", "volume": self.volume, "muted": self.muted})
        except Exception:
            logger.debug("Android TV remote session closed", exc_info=True)
        finally:
            try:
                writer.close()
                await writer.wait_closed()
            except Exception:
                pass

    @staticmethod
    def _adb_pack(cmd: int, arg0: int, arg1: int, payload: bytes = b"") -> bytes:
        crc = sum(payload) & 0xFFFFFFFF
        magic = cmd ^ 0xFFFFFFFF
        return struct.pack("<6I", cmd, arg0, arg1, len(payload), crc, magic) + payload

    async def _handle_adb_client(
        self, reader: asyncio.StreamReader, writer: asyncio.StreamWriter
    ) -> None:
        local_stream_counter = 100
        try:
            while True:
                hdr = await reader.readexactly(24)
                cmd, arg0, arg1, data_len, _crc, _magic = struct.unpack("<6I", hdr)
                payload = await reader.readexactly(data_len) if data_len > 0 else b""

                if cmd == ADB_CNXN:
                    banner = f"device::ro.product.name={self.name};ro.product.model=AndroidTV-Sim;\x00".encode("utf-8")
                    writer.write(self._adb_pack(ADB_CNXN, 0x01000000, 4096, banner))
                    await writer.drain()
                elif cmd == ADB_OPEN:
                    remote_id = arg0
                    local_id = local_stream_counter
                    local_stream_counter += 1
                    dest = payload.rstrip(b"\x00").decode("utf-8", errors="ignore")
                    output = self._handle_adb_shell(dest)
                    writer.write(self._adb_pack(ADB_OKAY, local_id, remote_id))
                    if output:
                        writer.write(self._adb_pack(ADB_WRTE, local_id, remote_id, output.encode("utf-8")))
                    writer.write(self._adb_pack(ADB_CLSE, local_id, remote_id))
                    await writer.drain()
                elif cmd == ADB_CLSE:
                    continue
        except (asyncio.IncompleteReadError, ConnectionError):
            pass
        finally:
            try:
                writer.close()
                await writer.wait_closed()
            except Exception:
                pass

    def _handle_adb_shell(self, dest: str) -> str:
        if not dest.startswith("shell:"):
            return ""
        cmdline = dest[len("shell:") :].strip()
        logger.info("[AndroidTV/ADB] shell: %s", cmdline)
        parts = cmdline.split()
        if len(parts) >= 3 and parts[0] == "input" and parts[1] == "keyevent":
            raw_key = parts[2]
            if raw_key.isdigit():
                self._apply_keycode(int(raw_key), "adb")
            elif raw_key in KEYCODE_NAME_MAP:
                self._apply_keycode(KEYCODE_NAME_MAP[raw_key], "adb")
            return "OK\n"
        if "hdmi" in cmdline.lower():
            for n in ("1", "2", "3", "4"):
                if f"hdmi{n}" in cmdline.lower() or f"hdmi_{n}" in cmdline.lower() or f"hdmi {n}" in cmdline.lower():
                    self.current_input = f"HDMI {n}"
                    self.command_log.append({"transport": "adb", "input": self.current_input})
                    return f"Switched to {self.current_input}\n"
        return "OK\n"
