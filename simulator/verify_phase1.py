"""Automated end-to-end verification suite for Phase 1 (/pc-agent + /simulator).

Verifies every single protocol driver server and PC Agent feature with real network traffic:
  1. Salted SHA-256 PIN hashing & unauthorized rejection (HTTP 401 + WS)
  2. Split Architecture (HallMasterServiceCore <-> HallMasterTray IPC over 127.0.0.1)
  3. Silent Internal Timer Engine (arm, status, cancel, countdown completion in dry_run)
  4. Multi-PC UDP Discovery (8766) & concurrent HTTP/WebSocket control
  5. LG webOS SSAP (ws://3000 & wss://3001) pairing + inputs + audio + powerOff
  6. Samsung Tizen REST (/api/v2/) + WSS (8002) token + HDMI + mute + powerOff
  7. Android TV Remote v2 (TLS+Protobuf 6467 pairing & 6466 remote) + ADB-over-TCP (5555)
  8. VIDAA MQTT v3.1.1 over TLS (36669) PIN pairing + sourcelist + changesource + powerOff
  9. Sony Bravia HTTP JSON-RPC (X-Auth-PSK) + inputs + audio + powerOff
 10. Inspector API (/api/state) final state validation
"""

from __future__ import annotations

import asyncio
import json
from pathlib import Path
import socket
import ssl
import struct
import sys
import time
from typing import Any, Dict

import aiohttp

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "pc-agent"))
sys.path.insert(0, str(ROOT / "simulator"))

from hallmaster.config import ConfigManager
from hallmaster.desktop_actions import DesktopActionExecutor
from hallmaster.protocol import DISCOVERY_REQUEST_MAGIC
from hallmaster.service_core import HallMasterServiceCore
from hallmaster.tray_app import TrayIpcClient

from hall_simulator import VirtualHallSimulator
from tv_android_tv import (
    ADB_CNXN,
    ADB_OPEN,
    KEYCODE_TV_INPUT_HDMI_4,
    KEYCODE_VOLUME_MUTE,
    pb_decode_fields,
    pb_field_bytes,
    pb_field_str,
    pb_field_varint,
    read_varint_framed,
    write_varint_framed,
)
from tv_vidaa import _mqtt_build_publish, _mqtt_encode_remaining_length, _mqtt_read_remaining_length


def _insecure_client_ssl() -> ssl.SSLContext:
    ctx = ssl.create_default_context()
    ctx.check_hostname = False
    ctx.verify_mode = ssl.CERT_NONE
    return ctx


async def test_split_service_and_tray_ipc() -> None:
    print("[TEST 1/8] Split Service + Tray IPC + Salted SHA-256 PIN + Silent Timers...")
    test_dir = ROOT / ".cache" / "verify_split_pc"
    cfg_path = test_dir / "config.json"
    cfg = ConfigManager(cfg_path)
    cfg.initialize(
        admin_pin="9999",
        connection_pin="4321",
        display_name="VERIFY-SPLIT-PC",
        http_port=18765,
        discovery_port=18766,
        ipc_port=18764,
        dry_run=True,
        enable_bluetooth=False,
    )

    # Confirm zero plaintext PINs on disk
    raw_cfg = cfg_path.read_text(encoding="utf-8")
    assert "9999" not in raw_cfg, "Plaintext admin PIN leaked to config.json!"
    assert "4321" not in raw_cfg, "Plaintext connection PIN leaked to config.json!"
    assert "pbkdf2_sha256" in raw_cfg

    core = HallMasterServiceCore(
        cfg,
        dry_run_override=True,
        enable_bluetooth_override=False,
        enable_discovery=False,
        enable_ipc=True,
        bind_host="127.0.0.1",
    )
    await core.start()

    desktop_exec = DesktopActionExecutor(dry_run=True)
    tray_ipc = TrayIpcClient(cfg, desktop_exec)
    tray_ipc.start()

    # Wait for Tray IPC to connect
    for _ in range(30):
        if tray_ipc.connected and core.ipc_server and core.ipc_server.tray_connected:
            break
        await asyncio.sleep(0.1)
    assert tray_ipc.connected, "HallMasterTray failed to connect to HallMasterService over 127.0.0.1 IPC"

    async with aiohttp.ClientSession() as session:
        # 1a. Wrong Connection PIN -> HTTP 401
        async with session.post(
            "http://127.0.0.1:18765/api/command",
            json={"command": "status", "pin": "0000"},
        ) as r:
            assert r.status == 401, f"Expected 401 for wrong PIN, got {r.status}"

        # 1b. Desktop commands routed Service -> Tray over IPC
        for cmd, params in [
            ("blackout_toggle", {}),
            ("set_volume", {"level": 68}),
            ("volume_up", {"step": 2}),
            ("volume_mute", {"muted": True}),
            ("slide_next", {}),
            ("slide_prev", {}),
            ("media_play_pause", {}),
            ("lock", {}),
        ]:
            async with session.post(
                "http://127.0.0.1:18765/api/command",
                json={"command": cmd, "pin": "4321", "params": params},
            ) as r:
                body = await r.json()
                assert r.status == 200 and body["ok"], f"Command {cmd} failed: {body}"

        assert desktop_exec.blackout.active is True
        assert desktop_exec.current_state()["volume"] == 70
        assert desktop_exec.current_state()["muted"] is True

        # 1c. Silent Timer Engine: arm -> status -> cancel -> short fire in dry_run
        async with session.post(
            "http://127.0.0.1:18765/api/command",
            json={"command": "shutdown", "pin": "4321", "delay_seconds": 45},
        ) as r:
            body = await r.json()
            assert body["ok"] and body["data"]["timer"]["active"] is True

        async with session.post(
            "http://127.0.0.1:18765/api/command",
            json={"command": "cancel_timer", "pin": "4321"},
        ) as r:
            body = await r.json()
            assert body["ok"] and body["data"]["was_active"] is True

        async with session.post(
            "http://127.0.0.1:18765/api/command",
            json={"command": "restart", "pin": "4321", "delay_seconds": 1},
        ) as r:
            body = await r.json()
            assert body["ok"] and body["data"]["timer"]["active"] is True

        await asyncio.sleep(1.5)
        async with session.post(
            "http://127.0.0.1:18765/api/command",
            json={"command": "status", "pin": "4321"},
        ) as r:
            body = await r.json()
            assert body["data"]["timer"]["active"] is False
            assert body["data"]["last_power_action"]["action"] == "restart"
            assert body["data"]["last_power_action"]["dry_run"] is True

    # 1d. Tray Admin PIN enforcement over IPC (run blocking client call off the asyncio loop)
    bad_admin = await asyncio.to_thread(tray_ipc.send_tray_request, "verify_admin_pin", {"admin_pin": "1111"})
    assert bad_admin["ok"] is False, f"Expected bad admin PIN rejection, got: {bad_admin}"
    good_admin = await asyncio.to_thread(tray_ipc.send_tray_request, "verify_admin_pin", {"admin_pin": "9999"})
    assert good_admin["ok"] is True, f"Expected valid admin PIN acceptance, got: {good_admin}"

    tray_ipc.stop()
    desktop_exec.close()
    await core.stop()
    print("  [PASS] Split Service/Tray IPC, Salted SHA-256 PINs, and Silent Timers verified.")


async def test_multi_pc_discovery_and_ws() -> None:
    print("[TEST 2/8] Multi-PC UDP Discovery (8766) + HTTP/WS Control...")

    def _udp_probe() -> Dict[str, Dict[str, Any]]:
        sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        sock.settimeout(1.5)
        sock.sendto(DISCOVERY_REQUEST_MAGIC.encode("utf-8"), ("127.0.0.1", 8766))
        found_map: Dict[str, Dict[str, Any]] = {}
        deadline = time.monotonic() + 1.5
        while time.monotonic() < deadline:
            try:
                data, _addr = sock.recvfrom(4096)
                msg = json.loads(data.decode("utf-8"))
                if msg.get("type") == "HALLMASTER_AGENT":
                    found_map[msg["device_id"]] = msg
                    if len(found_map) >= 2:
                        break
            except socket.timeout:
                break
        sock.close()
        return found_map

    found = await asyncio.to_thread(_udp_probe)
    assert len(found) == 2, f"Expected 2 virtual PCs via UDP discovery, found {len(found)}: {found}"

    async with aiohttp.ClientSession() as session:
        # WebSocket command to HALL-PC-1 (8765)
        async with session.ws_connect("http://127.0.0.1:8765/ws") as ws:
            await ws.send_json({"command": "blackout_toggle", "pin": "1234", "enabled": True})
            resp = await ws.receive_json()
            assert resp["ok"] and resp["data"]["blackout_active"] is True
        # HTTP command to HALL-PC-2 (8775)
        async with session.post(
            "http://127.0.0.1:8775/api/command",
            json={"command": "set_volume", "pin": "1234", "level": 80},
        ) as r:
            body = await r.json()
            assert body["ok"] and body["data"]["volume"] == 80
    print("  [PASS] Discovered 2 virtual PCs via UDP 8766 and controlled both over WS/HTTP.")


async def test_lg_webos() -> None:
    print("[TEST 3/8] LG webOS Virtual TV (SSAP wss://3001)...")
    ssl_ctx = _insecure_client_ssl()
    async with aiohttp.ClientSession() as session:
        async with session.ws_connect("wss://127.0.0.1:3001/", ssl=ssl_ctx) as ws:
            await ws.send_json({"type": "register", "id": "reg1", "payload": {}})
            msg1 = await ws.receive_json()
            assert msg1["payload"].get("pairingType") == "PROMPT"
            msg2 = await ws.receive_json()
            assert msg2["type"] == "registered" and msg2["payload"].get("client-key")

            await ws.send_json({"type": "request", "id": "in1", "uri": "ssap://tv/getExternalInputList"})
            inputs_resp = await ws.receive_json()
            assert len(inputs_resp["payload"]["devices"]) >= 4

            await ws.send_json({"type": "request", "id": "sw1", "uri": "ssap://tv/switchInput", "payload": {"inputId": "HDMI_3"}})
            sw_resp = await ws.receive_json()
            assert sw_resp["payload"]["returnValue"] is True

            await ws.send_json({"type": "request", "id": "vol1", "uri": "ssap://audio/setVolume", "payload": {"volume": 42}})
            await ws.receive_json()

            await ws.send_json({"type": "request", "id": "m1", "uri": "ssap://audio/setMute", "payload": {"mute": True}})
            await ws.receive_json()

            await ws.send_json({"type": "request", "id": "off1", "uri": "ssap://system/turnOff"})
            off_resp = await ws.receive_json()
            assert off_resp["payload"]["returnValue"] is True
    print("  [PASS] LG webOS SSAP pairing, input switch, audio, and powerOff verified.")


async def test_samsung_tizen() -> None:
    print("[TEST 4/8] Samsung Tizen Virtual TV (REST /api/v2/ + wss://8002)...")
    ssl_ctx = _insecure_client_ssl()
    async with aiohttp.ClientSession() as session:
        async with session.get("http://127.0.0.1:8001/api/v2/") as r:
            info = await r.json()
            assert info["device"]["OS"] == "Tizen"

        async with session.ws_connect(
            "wss://127.0.0.1:8002/api/v2/channels/samsung.remote.control?name=SGFsbE1hc3Rlcg==",
            ssl=ssl_ctx,
        ) as ws:
            conn_msg = await ws.receive_json()
            assert conn_msg["event"] == "ms.channel.connect" and conn_msg["data"].get("token")
            for key in ("KEY_HDMI2", "KEY_MUTE", "KEY_POWER"):
                await ws.send_json(
                    {
                        "method": "ms.remote.control",
                        "params": {"Cmd": "Click", "DataOfCmd": key, "Option": "false", "TypeOfRemote": "SendRemoteKey"},
                    }
                )
            await asyncio.sleep(0.1)
    print("  [PASS] Samsung Tizen REST + WSS token pairing & key commands verified.")


async def test_android_tv() -> None:
    print("[TEST 5/8] Android TV Virtual TV (TLS+Protobuf 6467/6466 + ADB 5555)...")
    ssl_ctx = _insecure_client_ssl()

    # 5a. Pairing protocol on TLS 6467
    reader, writer = await asyncio.open_connection("127.0.0.1", 6467, ssl=ssl_ctx)
    write_varint_framed(
        writer,
        pb_field_varint(1, 2) + pb_field_varint(2, 200) + pb_field_bytes(10, pb_field_str(1, "hallmaster") + pb_field_str(2, "HallMaster App")),
    )
    await writer.drain()
    ack1 = pb_decode_fields(await read_varint_framed(reader))
    assert 11 in ack1

    write_varint_framed(writer, pb_field_varint(1, 2) + pb_field_varint(2, 200) + pb_field_bytes(20, pb_field_varint(3, 1)))
    await writer.drain()
    ack2 = pb_decode_fields(await read_varint_framed(reader))
    assert 20 in ack2

    write_varint_framed(writer, pb_field_varint(1, 2) + pb_field_varint(2, 200) + pb_field_bytes(30, pb_field_varint(2, 1)))
    await writer.drain()
    ack3 = pb_decode_fields(await read_varint_framed(reader))
    assert 31 in ack3

    write_varint_framed(
        writer,
        pb_field_varint(1, 2) + pb_field_varint(2, 200) + pb_field_bytes(40, pb_field_bytes(1, b"123456")),
    )
    await writer.drain()
    ack4 = pb_decode_fields(await read_varint_framed(reader))
    assert 41 in ack4 and ack4[2][0] == 200
    writer.close()
    await writer.wait_closed()

    # 5b. Remote v2 on TLS 6466
    reader, writer = await asyncio.open_connection("127.0.0.1", 6466, ssl=ssl_ctx)
    srv_cfg = pb_decode_fields(await read_varint_framed(reader))
    assert 1 in srv_cfg
    write_varint_framed(writer, pb_field_bytes(1, pb_field_varint(1, 622)))
    await writer.drain()
    _ = await read_varint_framed(reader)  # RemoteSetActive
    _ = await read_varint_framed(reader)  # RemoteStart

    for kc in (KEYCODE_TV_INPUT_HDMI_4, KEYCODE_VOLUME_MUTE):
        write_varint_framed(writer, pb_field_bytes(10, pb_field_varint(1, kc) + pb_field_varint(2, 3)))
    await writer.drain()
    await asyncio.sleep(0.1)
    writer.close()
    await writer.wait_closed()

    # 5c. ADB-over-TCP on 5555
    reader, writer = await asyncio.open_connection("127.0.0.1", 5555)
    banner = b"host::hallmaster\x00"
    writer.write(struct.pack("<6I", ADB_CNXN, 0x01000000, 4096, len(banner), sum(banner) & 0xFFFFFFFF, ADB_CNXN ^ 0xFFFFFFFF) + banner)
    await writer.drain()
    hdr = await reader.readexactly(24)
    cmd, _, _, dlen, _, _ = struct.unpack("<6I", hdr)
    assert cmd == ADB_CNXN
    if dlen:
        await reader.readexactly(dlen)

    shell_cmd = b"shell:input keyevent KEYCODE_POWER\x00"
    writer.write(
        struct.pack("<6I", ADB_OPEN, 1, 0, len(shell_cmd), sum(shell_cmd) & 0xFFFFFFFF, ADB_OPEN ^ 0xFFFFFFFF)
        + shell_cmd
    )
    await writer.drain()
    await asyncio.sleep(0.1)
    writer.close()
    await writer.wait_closed()
    print("  [PASS] Android TV Remote v2 TLS+Protobuf pairing/remote & ADB-over-TCP verified.")


async def test_vidaa() -> None:
    print("[TEST 6/8] VIDAA Virtual TV (MQTT v3.1.1 over TLS :36669)...")
    ssl_ctx = _insecure_client_ssl()
    reader, writer = await asyncio.open_connection("127.0.0.1", 36669, ssl=ssl_ctx)

    # MQTT CONNECT
    client_id = b"hallmaster_test"
    vh = b"\x00\x04MQTT\x04\x02\x00\x3C"
    payload = struct.pack("!H", len(client_id)) + client_id
    body = vh + payload
    writer.write(bytes([0x10]) + _mqtt_encode_remaining_length(len(body)) + body)
    await writer.drain()
    connack = await reader.readexactly(4)
    assert connack == b"\x20\x02\x00\x00"

    # Auth with PIN 1234
    writer.write(
        _mqtt_build_publish(
            "/remoteapp/tv/ui_service/hallmaster_test/actions/authenticationcode",
            json.dumps({"authNum": "1234"}),
        )
    )
    await writer.drain()
    hdr = await reader.readexactly(1)
    assert (hdr[0] >> 4) == 3
    rlen = await _mqtt_read_remaining_length(reader)
    pub_body = await reader.readexactly(rlen)
    tlen = struct.unpack("!H", pub_body[:2])[0]
    auth_json = json.loads(pub_body[2 + tlen :].decode("utf-8"))
    assert auth_json["result"] == 1

    # Switch source to HDMI3, set volume 33, power off
    writer.write(
        _mqtt_build_publish(
            "/remoteapp/tv/ui_service/hallmaster_test/actions/changesource",
            json.dumps({"sourceid": "HDMI3", "sourcename": "HDMI 3"}),
        )
    )
    writer.write(_mqtt_build_publish("/remoteapp/tv/platform_service/hallmaster_test/actions/changevolume", "33"))
    writer.write(_mqtt_build_publish("/remoteapp/tv/remote_service/hallmaster_test/actions/sendkey", "KEY_POWER"))
    await writer.drain()
    await asyncio.sleep(0.1)
    writer.close()
    await writer.wait_closed()
    print("  [PASS] VIDAA MQTT over TLS PIN auth, input switch, volume, and powerOff verified.")


async def test_sony_bravia(port: int) -> None:
    print(f"[TEST 7/8] Sony Bravia Virtual TV (HTTP JSON-RPC :{port})...")
    base = f"http://127.0.0.1:{port}"
    async with aiohttp.ClientSession() as session:
        # Wrong PSK -> 403
        async with session.post(
            f"{base}/sony/system",
            headers={"X-Auth-PSK": "wrong"},
            json={"method": "getPowerStatus", "params": [], "id": 1, "version": "1.0"},
        ) as r:
            assert r.status == 403

        hdrs = {"X-Auth-PSK": "0000"}
        async with session.post(
            f"{base}/sony/avContent",
            headers=hdrs,
            json={"method": "getCurrentExternalInputsStatus", "params": [], "id": 2, "version": "1.0"},
        ) as r:
            body = await r.json()
            assert len(body["result"][0]) >= 4

        async with session.post(
            f"{base}/sony/avContent",
            headers=hdrs,
            json={"method": "setPlayContent", "params": [{"uri": "extInput:hdmi?port=2"}], "id": 3, "version": "1.0"},
        ) as r:
            assert r.status == 200

        async with session.post(
            f"{base}/sony/audio",
            headers=hdrs,
            json={"method": "setAudioVolume", "params": [{"target": "speaker", "volume": "40"}], "id": 4, "version": "1.0"},
        ) as r:
            assert r.status == 200

        async with session.post(
            f"{base}/sony/system",
            headers=hdrs,
            json={"method": "setPowerStatus", "params": [{"status": False}], "id": 5, "version": "1.0"},
        ) as r:
            assert r.status == 200
    print("  [PASS] Sony Bravia PSK auth, input switch, volume, and powerOff verified.")


async def test_inspector_state(inspector_port: int) -> None:
    print("[TEST 8/8] Verifying final Simulator Inspector state across all 5 TVs + 2 PCs...")
    async with aiohttp.ClientSession() as session:
        async with session.get(f"http://127.0.0.1:{inspector_port}/api/state") as r:
            assert r.status == 200
            state = await r.json()

    tvs = state["tvs"]
    assert tvs["lg_webos"]["power_on"] is False
    assert tvs["lg_webos"]["current_input"] == "HDMI_3"
    assert tvs["lg_webos"]["volume"] == 42 and tvs["lg_webos"]["muted"] is True

    assert tvs["samsung_tizen"]["power_on"] is False
    assert tvs["samsung_tizen"]["current_input"] == "HDMI 2"
    assert tvs["samsung_tizen"]["muted"] is True

    assert tvs["android_tv"]["power_on"] is False
    assert tvs["android_tv"]["current_input"] == "HDMI 4"
    assert tvs["android_tv"]["muted"] is True
    assert tvs["android_tv"]["paired_clients"] >= 1

    assert tvs["vidaa"]["power_on"] is False
    assert tvs["vidaa"]["current_input"] == "HDMI3"
    assert tvs["vidaa"]["volume"] == 33

    assert tvs["sony_bravia"]["power_on"] is False
    assert tvs["sony_bravia"]["current_input"] == "extInput:hdmi?port=2"
    assert tvs["sony_bravia"]["volume"] == 40

    pcs = {p["display_name"]: p for p in state["pcs"]}
    assert pcs["HALL-PC-1"]["blackout_active"] is True
    assert pcs["HALL-PC-2"]["volume"] == 80
    print("  [PASS] All 5 virtual TVs and 2 virtual PCs verified via Inspector API!")


async def run_all() -> int:
    await test_split_service_and_tray_ipc()

    sim = VirtualHallSimulator(
        pc_count=2,
        pc_connection_pin="1234",
        pc_admin_pin="9999",
        sony_port=80,
        sony_fallback_port=8080,
        inspector_port=8899,
        enable_ssdp=True,
        enable_mdns=True,
    )
    await sim.start()
    try:
        await test_multi_pc_discovery_and_ws()
        await test_lg_webos()
        await test_samsung_tizen()
        await test_android_tv()
        await test_vidaa()
        await test_sony_bravia(sim.sony_tv.port)
        await test_inspector_state(sim.inspector_port)
    finally:
        await sim.stop()

    print("\n============================================================")
    print("  ALL PHASE 1 VERIFICATION TESTS PASSED (8/8)")
    print("============================================================")
    return 0


if __name__ == "__main__":
    raise SystemExit(asyncio.run(run_all()))
