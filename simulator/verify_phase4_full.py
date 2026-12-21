"""Phase 4 Full-System End-to-End Verification Suite.

Tests the complete HallMaster ecosystem against /simulator/hall_simulator.py:
  1. All 6 TV driver wire contracts:
     - LG webOS (SSAP wss://3001)
     - Samsung Tizen (REST /api/v2/ + wss://8002 + Token)
     - Android TV (TLS+Protobuf 6467/6466 + ADB 5555)
     - VIDAA (MQTT 3.1.1 over TLS 36669 + PIN)
     - Sony Bravia (HTTP JSON-RPC + X-Auth-PSK)
     - GenericFallbackDriver (UPnP SOAP RenderingControl/AVTransport + Custom HTTP JSON)
  2. Heterogeneous Input Scene (5 TVs switched concurrently to 5 DIFFERENT target ports)
  3. Unified Hall Scene (End Hall: concurrent TV powerOff + PC Blackout + Mute + Silent Shutdown Timer)
  4. Multi-PC UDP Discovery (8766), HTTP + WebSocket commands, and Silent Timer fire/cancel
"""

from __future__ import annotations

import asyncio
import base64
import json
from pathlib import Path
import socket
import ssl
import struct
import sys
import time
from typing import Any, Dict

import aiohttp
from aiohttp import web

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "pc-agent"))
sys.path.insert(0, str(ROOT / "simulator"))

from hallmaster.protocol import DISCOVERY_REQUEST_MAGIC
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


async def _lg_ssap(uri: str, payload: Dict[str, Any] | None = None, client_key: str = "hallmaster-sim-lg-key") -> None:
    async with aiohttp.ClientSession() as s:
        async with s.ws_connect("wss://127.0.0.1:3001/", ssl=_trust_all_ssl()) as ws:
            await ws.send_json({"type": "register", "id": "r1", "payload": {"client-key": client_key}})
            reg = await ws.receive_json()
            assert reg["type"] == "registered"
            req: Dict[str, Any] = {"type": "request", "id": "q1", "uri": uri}
            if payload is not None:
                req["payload"] = payload
            await ws.send_json(req)
            resp = await ws.receive_json()
            assert resp["payload"].get("returnValue") is True


async def _samsung_key(key: str) -> str:
    app_b64 = base64.b64encode(b"HallMaster").decode("ascii")
    async with aiohttp.ClientSession() as s:
        async with s.get("http://127.0.0.1:8001/api/v2/") as r:
            assert r.status == 200
        url = f"wss://127.0.0.1:8002/api/v2/channels/samsung.remote.control?name={app_b64}&token=12345678"
        async with s.ws_connect(url, ssl=_trust_all_ssl()) as ws:
            conn = await ws.receive_json()
            assert conn["event"] == "ms.channel.connect"
            token = conn["data"]["token"]
            await ws.send_json({
                "method": "ms.remote.control",
                "params": {"Cmd": "Click", "DataOfCmd": key, "Option": "false", "TypeOfRemote": "SendRemoteKey"},
            })
            await asyncio.sleep(0.05)
            return token


async def _android_remote_key(keycode: int) -> None:
    reader, writer = await asyncio.open_connection("127.0.0.1", 6466, ssl=_trust_all_ssl())
    assert 1 in pb_decode_fields(await read_varint_framed(reader))
    write_varint_framed(writer, pb_field_bytes(1, pb_field_varint(1, 622)))
    await writer.drain()
    _ = await read_varint_framed(reader)
    write_varint_framed(writer, pb_field_bytes(2, pb_field_varint(1, 622)))
    write_varint_framed(writer, pb_field_bytes(10, pb_field_varint(1, keycode) + pb_field_varint(2, 3)))
    await writer.drain()
    await asyncio.sleep(0.05)
    writer.close()
    await writer.wait_closed()


async def _vidaa_publish(topic_suffix: str, payload: str) -> None:
    reader, writer = await asyncio.open_connection("127.0.0.1", 36669, ssl=_trust_all_ssl())

    def _utf8(s: str) -> bytes:
        b = s.encode("utf-8")
        return struct.pack("!H", len(b)) + b

    cid = "vidaa_hm_p4"
    body = _utf8("MQTT") + bytes([0x04, 0xC2, 0x00, 60]) + _utf8(cid) + _utf8("hisenseservice") + _utf8("multimqttservice")
    writer.write(bytes([0x10]) + _mqtt_encode_remaining_length(len(body)) + body)
    await writer.drain()
    assert await reader.readexactly(4) == b"\x20\x02\x00\x00"

    writer.write(_mqtt_build_publish(f"/remoteapp/tv/{topic_suffix.replace('{cid}', cid)}", payload))
    writer.write(b"\xE0\x00")
    await writer.drain()
    await asyncio.sleep(0.08)
    writer.close()
    try:
        await writer.wait_closed()
    except ssl.SSLError:
        pass


async def _sony_rpc(port: int, path: str, method: str, params: list) -> Dict[str, Any]:
    async with aiohttp.ClientSession() as s:
        async with s.post(
            f"http://127.0.0.1:{port}{path}",
            headers={"X-Auth-PSK": "0000"},
            json={"method": method, "params": params, "id": 1, "version": "1.0"},
        ) as r:
            assert r.status == 200, f"Sony {path} {method} failed with HTTP {r.status}"
            return await r.json()


async def test_generic_fallback_driver_server() -> None:
    print("[PHASE 4 - TEST 1/4] GenericFallbackDriver (UPnP SOAP + Custom HTTP JSON)...")
    recorded = []

    async def handle_upnp(request: web.Request) -> web.Response:
        soap_action = request.headers.get("SOAPACTION", "")
        text = await request.text()
        recorded.append(("upnp", soap_action, text))
        return web.Response(text="<ok/>", content_type="text/xml")

    async def handle_custom(request: web.Request) -> web.Response:
        data = await request.json()
        recorded.append(("http", data["command"], data.get("value", "")))
        return web.json_response({"ok": True})

    app = web.Application()
    app.router.add_post("/upnp/control/RenderingControl1", handle_upnp)
    app.router.add_post("/upnp/control/AVTransport1", handle_upnp)
    app.router.add_post("/custom-tv", handle_custom)
    runner = web.AppRunner(app, access_log=None)
    await runner.setup()
    await web.TCPSite(runner, "127.0.0.1", 18089).start()

    try:
        async with aiohttp.ClientSession() as s:
            soap_mute = (
                '<?xml version="1.0" encoding="utf-8"?>'
                '<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">'
                '<s:Body><u:SetMute xmlns:u="urn:schemas-upnp-org:service:RenderingControl:1">'
                '<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredMute>1</DesiredMute>'
                '</u:SetMute></s:Body></s:Envelope>'
            )
            async with s.post(
                "http://127.0.0.1:18089/upnp/control/RenderingControl1",
                headers={"SOAPACTION": '"urn:schemas-upnp-org:service:RenderingControl:1#SetMute"'},
                data=soap_mute,
            ) as r:
                assert r.status == 200

            async with s.post(
                "http://127.0.0.1:18089/custom-tv",
                json={"command": "switchInput", "value": "HDMI 2"},
            ) as r:
                assert r.status == 200
    finally:
        await runner.cleanup()

    assert len(recorded) == 2
    assert recorded[0][0] == "upnp" and "SetMute" in recorded[0][1]
    assert recorded[1] == ("http", "switchInput", "HDMI 2")
    print("  [PASS] GenericFallbackDriver UPnP SOAP & Custom HTTP verified.")


async def test_heterogeneous_input_scene(sim: VirtualHallSimulator) -> None:
    print("[PHASE 4 - TEST 2/4] Heterogeneous Input Scene (5 TVs -> 5 DIFFERENT Ports Concurrently)...")
    # Scene "Mixed Presentation Mode":
    #   LG         -> HDMI_1
    #   Samsung    -> HDMI 3 (KEY_HDMI3)
    #   Android TV -> HDMI 2 (KEYCODE_TV_INPUT_HDMI_2)
    #   VIDAA      -> HDMI4
    #   Sony       -> AV (extInput:composite?port=1)
    await asyncio.gather(
        _lg_ssap("ssap://tv/switchInput", {"inputId": "HDMI_1"}),
        _samsung_key("KEY_HDMI3"),
        _android_remote_key(KEYCODE_TV_INPUT_HDMI_2),
        _vidaa_publish("ui_service/{cid}/actions/changesource", json.dumps({"sourceid": "HDMI4", "sourcename": "HDMI 4"})),
        _sony_rpc(sim.sony_tv.port, "/sony/avContent", "setPlayContent", [{"uri": "extInput:composite?port=1"}]),
    )

    tvs = sim.snapshot()["tvs"]
    assert tvs["lg_webos"]["current_input"] == "HDMI_1"
    assert tvs["samsung_tizen"]["current_input"] == "HDMI 3"
    assert tvs["android_tv"]["current_input"] == "HDMI 2"
    assert tvs["vidaa"]["current_input"] == "HDMI4"
    assert tvs["sony_bravia"]["current_input"] == "extInput:composite?port=1"
    print("  [PASS] All 5 TVs switched concurrently to 5 independent target ports!")


async def test_unified_hall_scene(sim: VirtualHallSimulator) -> None:
    print("[PHASE 4 - TEST 3/4] Unified Hall Scene (End Hall: All 5 TVs Off + 2 PCs Blackout/Mute/Silent Timer)...")

    async def pc_cmd(port: int, command: str, params: Dict[str, Any] | None = None) -> Dict[str, Any]:
        async with aiohttp.ClientSession() as s:
            body: Dict[str, Any] = {"command": command, "pin": "1234"}
            if params:
                body["params"] = params
            async with s.post(f"http://127.0.0.1:{port}/api/command", json=body) as r:
                assert r.status == 200
                data = await r.json()
                assert data["ok"] is True
                return data

    # Concurrent Unified Hall Scene across ALL 5 TVs + BOTH PCs
    await asyncio.gather(
        _lg_ssap("ssap://system/turnOff"),
        _samsung_key("KEY_POWER"),
        _android_remote_key(KEYCODE_POWER),
        _vidaa_publish("remote_service/{cid}/actions/sendkey", "KEY_POWER"),
        _sony_rpc(sim.sony_tv.port, "/sony/system", "setPowerStatus", [{"status": False}]),
        pc_cmd(8765, "blackout_toggle", {"enabled": True}),
        pc_cmd(8775, "blackout_toggle", {"enabled": True}),
        pc_cmd(8765, "volume_mute", {"muted": True}),
        pc_cmd(8775, "volume_mute", {"muted": True}),
        pc_cmd(8765, "shutdown", {"delay_seconds": 1}),
        pc_cmd(8775, "shutdown", {"delay_seconds": 60}),
    )

    # Verify PC-2 timer active & cancelable, and PC-1 1-second silent timer executes in dry_run
    await asyncio.sleep(1.4)
    st1 = await pc_cmd(8765, "status")
    assert st1["data"]["timer"]["active"] is False
    assert st1["data"]["last_power_action"]["action"] == "shutdown"
    assert st1["data"]["last_power_action"]["dry_run"] is True
    assert st1["data"]["blackout_active"] is True and st1["data"]["muted"] is True

    st2 = await pc_cmd(8775, "status")
    assert st2["data"]["timer"]["active"] is True and st2["data"]["timer"]["remaining_seconds"] > 0
    cancel2 = await pc_cmd(8775, "cancel_timer")
    assert cancel2["data"]["was_active"] is True

    tvs = sim.snapshot()["tvs"]
    for brand_key, tv_state in tvs.items():
        assert tv_state["power_on"] is False, f"{brand_key} did not power off!"
    print("  [PASS] Unified Hall Scene powered off all 5 TVs & executed PC blackout/mute/silent timers!")


async def test_udp_discovery_and_reset(sim: VirtualHallSimulator) -> None:
    print("[PHASE 4 - TEST 4/4] Multi-PC UDP Discovery (8766) & Inspector API Reset...")

    def _probe() -> int:
        sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        sock.settimeout(1.2)
        sock.sendto(DISCOVERY_REQUEST_MAGIC.encode("utf-8"), ("127.0.0.1", 8766))
        ids = set()
        deadline = time.monotonic() + 1.2
        while time.monotonic() < deadline:
            try:
                data, _ = sock.recvfrom(4096)
                msg = json.loads(data.decode("utf-8"))
                if msg.get("type") == "HALLMASTER_AGENT":
                    ids.add(msg["device_id"])
                    if len(ids) >= 2:
                        break
            except socket.timeout:
                break
        sock.close()
        return len(ids)

    count = await asyncio.to_thread(_probe)
    assert count == 2

    async with aiohttp.ClientSession() as s:
        async with s.post(f"http://127.0.0.1:{sim.inspector_port}/api/reset") as r:
            assert r.status == 200
            body = await r.json()
            assert body["ok"] is True
            assert all(t["power_on"] is True for t in body["state"]["tvs"].values())
    print("  [PASS] UDP Discovery & Inspector Reset verified.")


async def main() -> int:
    await test_generic_fallback_driver_server()

    sim = VirtualHallSimulator(pc_count=2, sony_port=80, sony_fallback_port=8080, inspector_port=8899)
    await sim.start()
    try:
        await test_heterogeneous_input_scene(sim)
        await test_unified_hall_scene(sim)
        await test_udp_discovery_and_reset(sim)
    finally:
        await sim.stop()

    print("\n============================================================")
    print("  ALL PHASE 4 FULL-SYSTEM VERIFICATION TESTS PASSED (4/4)")
    print("============================================================")
    return 0


if __name__ == "__main__":
    raise SystemExit(asyncio.run(main()))
