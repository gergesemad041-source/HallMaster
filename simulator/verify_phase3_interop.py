"""Phase 3 Wire-Level Protocol Interoperability Verification against /simulator.

Mirrors the exact wire payloads emitted by:
  - LgWebOsDriver.kt (full 18-permission SSAP register manifest on wss://3001 & ws://3000)
  - AndroidTvDriver.kt + AdbTcpClient.kt (TLS+Protobuf Pairing 6467, Remote v2 6466, ADB 5555)
  - VidaaDriver.kt + VidaaMqttClient.kt (MQTT 3.1.1 CONNECT with hisenseservice/multimqttservice, SUBSCRIBE, PIN auth, sourcelist, changesource, sendkey on TLS 36669)
  - UniversalDiscoveryEngine.kt (SSDP M-SEARCH + XML UDN/friendlyName parsing + Subnet Port Fingerprinting)
"""

from __future__ import annotations

import asyncio
import hashlib
import json
from pathlib import Path
import socket
import ssl
import struct
import sys

import aiohttp

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "pc-agent"))
sys.path.insert(0, str(ROOT / "simulator"))

from hall_simulator import VirtualHallSimulator
from tv_android_tv import (
    ADB_CNXN,
    ADB_OPEN,
    KEYCODE_POWER,
    KEYCODE_TV_INPUT_HDMI_2,
    pb_decode_fields,
    pb_field_bytes,
    pb_field_str,
    pb_field_varint,
    read_varint_framed,
    write_varint_framed,
)
from tv_vidaa import _mqtt_build_publish, _mqtt_encode_remaining_length, _mqtt_read_remaining_length


def _trust_all_ssl() -> ssl.SSLContext:
    ctx = ssl.create_default_context()
    ctx.check_hostname = False
    ctx.verify_mode = ssl.CERT_NONE
    return ctx


async def verify_lg_driver_wire() -> None:
    print("[INTEROP 1/4] Verifying LgWebOsDriver exact SSAP manifest on wss://3001 & ws://3000...")
    manifest = {
        "manifestVersion": 1,
        "appVersion": "1.0.0",
        "permissions": [
            "LAUNCH", "LAUNCH_WEBAPP", "APP_TO_APP", "CLOSE",
            "CONTROL_AUDIO", "CONTROL_DISPLAY", "CONTROL_INPUT_JOYSTICK",
            "CONTROL_INPUT_MEDIA_PLAYBACK", "CONTROL_INPUT_TV", "CONTROL_POWER",
            "POWER_OFF", "READ_APP_STATUS", "READ_CURRENT_CHANNEL",
            "READ_INPUT_DEVICE_LIST", "READ_INSTALLED_APPS", "READ_POWER_STATE",
            "READ_RUNNING_APPS", "WRITE_NOTIFICATION_TOAST",
        ],
    }

    async with aiohttp.ClientSession() as session:
        # First pairing on wss://3001
        async with session.ws_connect("wss://127.0.0.1:3001/", ssl=_trust_all_ssl()) as ws:
            await ws.send_json({
                "type": "register",
                "id": "reg_1",
                "payload": {"forcePairing": False, "pairingType": "PROMPT", "manifest": manifest},
            })
            prompt = await ws.receive_json()
            assert prompt["payload"]["pairingType"] == "PROMPT"
            reg = await ws.receive_json()
            client_key = reg["payload"]["client-key"]
            assert client_key

            await ws.send_json({"type": "request", "id": "req_1", "uri": "ssap://tv/getExternalInputList"})
            inp_resp = await ws.receive_json()
            assert any(d["id"] == "HDMI_2" for d in inp_resp["payload"]["devices"])

        # Silent reconnect with persisted client-key on ws://3000 (fallback path)
        async with session.ws_connect("ws://127.0.0.1:3000/") as ws:
            await ws.send_json({
                "type": "register",
                "id": "reg_2",
                "payload": {
                    "forcePairing": False,
                    "pairingType": "PROMPT",
                    "manifest": manifest,
                    "client-key": client_key,
                },
            })
            reg2 = await ws.receive_json()
            assert reg2["type"] == "registered" and reg2["payload"]["client-key"] == client_key

            await ws.send_json({
                "type": "request",
                "id": "req_2",
                "uri": "ssap://tv/switchInput",
                "payload": {"inputId": "HDMI_2"},
            })
            assert (await ws.receive_json())["payload"]["returnValue"] is True

            await ws.send_json({
                "type": "request",
                "id": "req_3",
                "uri": "ssap://audio/setVolume",
                "payload": {"volume": 55},
            })
            assert (await ws.receive_json())["payload"]["returnValue"] is True

            await ws.send_json({"type": "request", "id": "req_4", "uri": "ssap://system/turnOff"})
            assert (await ws.receive_json())["payload"]["returnValue"] is True
    print("  [PASS] LgWebOsDriver wire contract matched 100%.")


async def verify_android_tv_driver_wire() -> None:
    print("[INTEROP 2/4] Verifying AndroidTvDriver (TLS+Protobuf 6467/6466) & AdbTcpClient (5555)...")
    ctx = _trust_all_ssl()

    # Exact Pairing handshake emitted by AndroidTvDriver.kt
    reader, writer = await asyncio.open_connection("127.0.0.1", 6467, ssl=ctx)
    req_body = pb_field_str(1, "com.hallmaster.app") + pb_field_str(2, "HallMaster")
    write_varint_framed(writer, pb_field_varint(1, 2) + pb_field_varint(2, 200) + pb_field_bytes(10, req_body))
    await writer.drain()
    assert 11 in pb_decode_fields(await read_varint_framed(reader))

    enc = pb_field_varint(1, 3) + pb_field_varint(2, 6)
    write_varint_framed(writer, pb_field_varint(1, 2) + pb_field_varint(2, 200) + pb_field_bytes(20, pb_field_bytes(1, enc) + pb_field_varint(3, 1)))
    await writer.drain()
    assert 20 in pb_decode_fields(await read_varint_framed(reader))

    write_varint_framed(writer, pb_field_varint(1, 2) + pb_field_varint(2, 200) + pb_field_bytes(30, pb_field_bytes(1, enc) + pb_field_varint(2, 1)))
    await writer.drain()
    assert 31 in pb_decode_fields(await read_varint_framed(reader))

    secret = hashlib.sha256(b"hallmaster_pin_secret_123456").digest()
    write_varint_framed(writer, pb_field_varint(1, 2) + pb_field_varint(2, 200) + pb_field_bytes(40, pb_field_bytes(1, secret)))
    await writer.drain()
    ack = pb_decode_fields(await read_varint_framed(reader))
    assert ack[2][0] == 200 and 41 in ack
    writer.close()
    await writer.wait_closed()

    # Exact Remote v2 sequence emitted by AndroidTvDriver.kt
    reader, writer = await asyncio.open_connection("127.0.0.1", 6466, ssl=ctx)
    assert 1 in pb_decode_fields(await read_varint_framed(reader))
    dev_info = (
        pb_field_str(1, "HallMaster") + pb_field_str(2, "HallMaster") + pb_field_varint(3, 1)
        + pb_field_str(4, "1.0") + pb_field_str(5, "com.hallmaster.app") + pb_field_str(6, "1.0.0")
    )
    write_varint_framed(writer, pb_field_bytes(1, pb_field_varint(1, 622) + pb_field_bytes(2, dev_info)))
    await writer.drain()
    _ = await read_varint_framed(reader)
    write_varint_framed(writer, pb_field_bytes(2, pb_field_varint(1, 622)))
    write_varint_framed(writer, pb_field_bytes(10, pb_field_varint(1, KEYCODE_TV_INPUT_HDMI_2) + pb_field_varint(2, 3)))
    write_varint_framed(writer, pb_field_bytes(50, pb_field_varint(4, 100) + pb_field_varint(5, 36) + pb_field_varint(8, 0)))
    write_varint_framed(writer, pb_field_bytes(10, pb_field_varint(1, KEYCODE_POWER) + pb_field_varint(2, 3)))
    await writer.drain()
    await asyncio.sleep(0.1)
    writer.close()
    await writer.wait_closed()

    # Exact ADB-over-TCP sequence emitted by AdbTcpClient.kt
    reader, writer = await asyncio.open_connection("127.0.0.1", 5555)
    banner = b"host::features=shell_v2,cmd\x00"
    writer.write(struct.pack("<6I", ADB_CNXN, 0x01000000, 4096, len(banner), sum(banner) & 0xFFFFFFFF, ADB_CNXN ^ 0xFFFFFFFF) + banner)
    await writer.drain()
    hdr = await reader.readexactly(24)
    cmd, _, _, dlen, _, _ = struct.unpack("<6I", hdr)
    assert cmd == ADB_CNXN
    if dlen:
        await reader.readexactly(dlen)

    shell = b"shell:input keyevent 245\x00"
    writer.write(struct.pack("<6I", ADB_OPEN, 1, 0, len(shell), sum(shell) & 0xFFFFFFFF, ADB_OPEN ^ 0xFFFFFFFF) + shell)
    await writer.drain()
    await asyncio.sleep(0.1)
    writer.close()
    await writer.wait_closed()
    print("  [PASS] AndroidTvDriver + AdbTcpClient wire contract matched 100%.")


async def verify_vidaa_driver_wire() -> None:
    print("[INTEROP 3/4] Verifying VidaaDriver exact MQTT 3.1.1 CONNECT+Auth+Control on TLS :36669...")
    ctx = _trust_all_ssl()
    reader, writer = await asyncio.open_connection("127.0.0.1", 36669, ssl=ctx)

    def _utf8(s: str) -> bytes:
        b = s.encode("utf-8")
        return struct.pack("!H", len(b)) + b

    # Exact CONNECT frame emitted by VidaaMqttClient.kt (flags=0xC2, hisenseservice/multimqttservice)
    client_id = "vidaa_hm_1"
    connect_body = _utf8("MQTT") + bytes([0x04, 0xC2, 0x00, 60]) + _utf8(client_id) + _utf8("hisenseservice") + _utf8("multimqttservice")
    writer.write(bytes([0x10]) + _mqtt_encode_remaining_length(len(connect_body)) + connect_body)
    await writer.drain()
    assert await reader.readexactly(4) == b"\x20\x02\x00\x00"

    # SUBSCRIBE /remoteapp/mobile/vidaa_hm_1/#
    sub_body = struct.pack("!H", 1) + _utf8(f"/remoteapp/mobile/{client_id}/#") + bytes([0])
    writer.write(bytes([0x82]) + _mqtt_encode_remaining_length(len(sub_body)) + sub_body)
    await writer.drain()
    assert (await reader.readexactly(1))[0] == 0x90
    s_len = await _mqtt_read_remaining_length(reader)
    await reader.readexactly(s_len)

    # PIN auth + sourcelist + changesource + changevolume + KEY_POWER
    writer.write(_mqtt_build_publish(f"/remoteapp/tv/ui_service/{client_id}/actions/authenticationcode", json.dumps({"authNum": "1234"})))
    await writer.drain()
    hdr = await reader.readexactly(1)
    assert (hdr[0] >> 4) == 3
    rlen = await _mqtt_read_remaining_length(reader)
    pbody = await reader.readexactly(rlen)
    tlen = struct.unpack("!H", pbody[:2])[0]
    assert json.loads(pbody[2 + tlen :].decode("utf-8"))["result"] == 1

    writer.write(_mqtt_build_publish(f"/remoteapp/tv/ui_service/{client_id}/actions/sourcelist", ""))
    await writer.drain()
    hdr = await reader.readexactly(1)
    assert (hdr[0] >> 4) == 3
    rlen = await _mqtt_read_remaining_length(reader)
    pbody = await reader.readexactly(rlen)
    tlen = struct.unpack("!H", pbody[:2])[0]
    sources = json.loads(pbody[2 + tlen :].decode("utf-8"))
    assert any(s["sourceid"] == "HDMI2" for s in sources)

    writer.write(_mqtt_build_publish(f"/remoteapp/tv/ui_service/{client_id}/actions/changesource", json.dumps({"sourceid": "HDMI2", "sourcename": "HDMI 2"})))
    writer.write(_mqtt_build_publish(f"/remoteapp/tv/platform_service/{client_id}/actions/changevolume", "48"))
    writer.write(_mqtt_build_publish(f"/remoteapp/tv/remote_service/{client_id}/actions/sendkey", "KEY_POWER"))
    writer.write(b"\xE0\x00")  # DISCONNECT
    await writer.drain()
    await asyncio.sleep(0.1)
    writer.close()
    await writer.wait_closed()
    print("  [PASS] VidaaDriver MQTT 3.1.1 over TLS wire contract matched 100%.")


async def verify_discovery_xml_and_fingerprints(sony_port: int) -> None:
    print("[INTEROP 4/4] Verifying SSDP UPnP XML & Subnet Port Fingerprinting endpoints...")
    async with aiohttp.ClientSession() as session:
        async with session.get("http://127.0.0.1:3000/lg-description.xml") as r:
            xml = await r.text()
            assert "<friendlyName>" in xml and "<UDN>" in xml and "webos" in xml.lower()
        async with session.get("http://127.0.0.1:8001/samsung-description.xml") as r:
            xml = await r.text()
            assert "<friendlyName>" in xml and "<UDN>" in xml and "samsung" in xml.lower()
        async with session.get(f"http://127.0.0.1:{sony_port}/sony-description.xml") as r:
            xml = await r.text()
            assert "<friendlyName>" in xml and "<UDN>" in xml and "sony" in xml.lower()
        async with session.get("http://127.0.0.1:8765/health") as r:
            h = await r.json()
            assert h["device_id"] and h["http_port"] == 8765
    print("  [PASS] SSDP XML & Subnet Fingerprinting contracts verified.")


async def main() -> int:
    sim = VirtualHallSimulator(pc_count=2, sony_port=80, sony_fallback_port=8080, inspector_port=8899)
    await sim.start()
    try:
        await verify_lg_driver_wire()
        await verify_android_tv_driver_wire()
        await verify_vidaa_driver_wire()
        await verify_discovery_xml_and_fingerprints(sim.sony_tv.port)

        # Final state assertions in simulator
        snap = sim.snapshot()["tvs"]
        assert snap["lg_webos"]["power_on"] is False and snap["lg_webos"]["current_input"] == "HDMI_2" and snap["lg_webos"]["volume"] == 55
        assert snap["android_tv"]["power_on"] is False and snap["android_tv"]["current_input"] == "HDMI 3" and snap["android_tv"]["volume"] == 36
        assert snap["vidaa"]["power_on"] is False and snap["vidaa"]["current_input"] == "HDMI2" and snap["vidaa"]["volume"] == 48
    finally:
        await sim.stop()

    print("\n============================================================")
    print("  ALL PHASE 3 WIRE-LEVEL INTEROP TESTS PASSED (4/4)")
    print("============================================================")
    return 0


if __name__ == "__main__":
    raise SystemExit(asyncio.run(main()))
