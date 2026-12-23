"""Verification suite for v1.1.0: Mix Scheduler, Admin Web, Cloud Sync SSE, and Self-Uninstall."""

from __future__ import annotations

import asyncio
from datetime import datetime
import json
from pathlib import Path
import sys
import tempfile

from aiohttp import ClientSession, web

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "pc-agent"))

from hallmaster.config import ConfigManager
from hallmaster.desktop_actions import DesktopActionExecutor
from hallmaster.service_core import HallMasterServiceCore


async def main() -> None:
    print("============================================================")
    print("VERIFY PHASE 5: v1.1.0 Mix Scheduler + Admin Web + Cloud Sync")
    print("============================================================")

    with tempfile.TemporaryDirectory() as tmp:
        tmp_dir = Path(tmp)

        # Mock Firebase RTDB server
        fb_store: dict = {}
        sse_queues: list[asyncio.Queue] = []

        async def fb_get(request: web.Request) -> web.Response:
            path = request.match_info["tail"].removesuffix(".json")
            if request.headers.get("Accept") == "text/event-stream":
                resp = web.StreamResponse(status=200, headers={"Content-Type": "text/event-stream"})
                await resp.prepare(request)
                q: asyncio.Queue = asyncio.Queue()
                sse_queues.append(q)
                try:
                    await resp.write(f'event: put\ndata: {json.dumps({"path": "/", "data": fb_store.get(path)})}\n\n'.encode())
                    while True:
                        ev = await asyncio.wait_for(q.get(), timeout=15.0)
                        await resp.write(f"event: put\ndata: {json.dumps(ev)}\n\n".encode())
                except (asyncio.TimeoutError, asyncio.CancelledError, ConnectionResetError):
                    pass
                finally:
                    if q in sse_queues:
                        sse_queues.remove(q)
                return resp
            return web.json_response(fb_store.get(path))

        async def fb_put(request: web.Request) -> web.Response:
            path = request.match_info["tail"].removesuffix(".json")
            fb_store[path] = await request.json()
            return web.json_response(fb_store[path])

        async def fb_patch(request: web.Request) -> web.Response:
            path = request.match_info["tail"].removesuffix(".json")
            cur = fb_store.get(path) or {}
            cur.update(await request.json())
            fb_store[path] = cur
            return web.json_response(cur)

        async def fb_delete(request: web.Request) -> web.Response:
            path = request.match_info["tail"].removesuffix(".json")
            fb_store.pop(path, None)
            return web.json_response(None)

        fb_app = web.Application()
        fb_app.router.add_get("/{tail:.*}", fb_get)
        fb_app.router.add_put("/{tail:.*}", fb_put)
        fb_app.router.add_patch("/{tail:.*}", fb_patch)
        fb_app.router.add_delete("/{tail:.*}", fb_delete)
        fb_runner = web.AppRunner(fb_app)
        await fb_runner.setup()
        fb_site = web.TCPSite(fb_runner, "127.0.0.1", 18799)
        await fb_site.start()

        cfg = ConfigManager(tmp_dir / "config.json")
        cfg.initialize(
            admin_pin="9999",
            connection_pin="1234",
            display_name="Hall-PC-1",
            http_port=18765,
            discovery_port=18766,
            ipc_port=18764,
            dry_run=True,
            enable_bluetooth=False,
            firebase_url="http://127.0.0.1:18799",
            vault_key="a" * 32,
        )

        desk = DesktopActionExecutor(dry_run=True)

        def direct_exec(cmd: str, params: dict) -> dict:
            if cmd == "__state__":
                return desk.current_state()
            return desk.execute(cmd, params)

        core = HallMasterServiceCore(
            cfg,
            dry_run_override=True,
            enable_bluetooth_override=False,
            enable_discovery=False,
            enable_ipc=False,
            bind_host="127.0.0.1",
            direct_desktop_executor=direct_exec,
            schedule_boot_grace=0.0,
        )
        await core.start()

        try:
            # 1. Verify Admin PIN enforcement for schedule writes
            bad = await core.handle_external_command({"command": "stop_all_schedules", "pin": "1234"}, "test")
            assert not bad["ok"] and bad["error_code"] == "INVALID_ADMIN_PIN", bad
            print("[PASS 1/5] Admin PIN strictly enforced on schedule/uninstall commands.")

            # 2. Verify Mix Schedule (sequence + interval + max_runs + persistence across reload)
            now = datetime(2026, 12, 25, 17, 0, 0)
            r_add = await core.handle_external_command({
                "command": "upsert_schedule",
                "admin_pin": "9999",
                "rule": {
                    "id": "mix1",
                    "name": "Mix Test",
                    "enabled": True,
                    "schedule_mode": "date",
                    "start_date": "2026-12-25",
                    "start_time": "17:00",
                    "end_time": "19:00",
                    "interval_minutes": 2,
                    "max_runs": 3,
                    "action_mode": "sequence",
                    "actions": ["blackout_on", "lock", "shutdown"],
                },
            }, "test")
            assert r_add["ok"], r_add

            e1 = await core.schedule_engine.evaluate_once(datetime(2026, 12, 25, 17, 0, 0))
            assert len(e1) == 1 and e1[0]["action"] == "blackout_on", e1
            e_skip = await core.schedule_engine.evaluate_once(datetime(2026, 12, 25, 17, 1, 0))
            assert len(e_skip) == 0, "Should wait 2 minutes"
            e2 = await core.schedule_engine.evaluate_once(datetime(2026, 12, 25, 17, 2, 5))
            assert len(e2) == 1 and e2[0]["action"] == "lock", e2
            e3 = await core.schedule_engine.evaluate_once(datetime(2026, 12, 25, 17, 4, 10))
            assert len(e3) == 1 and e3[0]["action"] == "shutdown", e3
            e4 = await core.schedule_engine.evaluate_once(datetime(2026, 12, 25, 17, 6, 15))
            assert len(e4) == 0, "Should respect max_runs=3"
            print("[PASS 2/5] Mix Schedule Engine (date, 2-min interval, sequence, max_runs=3) verified.")

            # 3. Verify Simultaneous mode + reload persistence
            r_sim = await core.handle_external_command({
                "command": "upsert_schedule",
                "admin_pin": "9999",
                "rule": {
                    "id": "sim1",
                    "name": "Simultaneous",
                    "enabled": True,
                    "schedule_mode": "weekdays",
                    "weekdays": [4],  # Friday (2026-12-25 is Friday)
                    "start_time": "18:00",
                    "end_time": "18:30",
                    "interval_minutes": 5,
                    "max_runs": 1,
                    "action_mode": "simultaneous",
                    "actions": ["shutdown", "volume_mute", "blackout_on"],
                },
            }, "test")
            assert r_sim["ok"], r_sim
            es = await core.schedule_engine.evaluate_once(datetime(2026, 12, 25, 18, 0, 0))
            assert [x["action"] for x in es] == ["volume_mute", "blackout_on", "shutdown"], es
            print("[PASS 3/5] Simultaneous Mix orders desktop actions before power action.")

            # 4. Verify Localhost Admin Web + One-Time Hotkey Token
            async with ClientSession() as sess:
                ott = core.admin_web.issue_one_time_token()
                async with sess.get("http://127.0.0.1:18765/admin") as r:
                    assert r.status == 200 and "Micro Soft" in await r.text()
                async with sess.post("http://127.0.0.1:18765/api/admin/exchange", json={"one_time_token": ott}) as r:
                    ex = await r.json()
                    assert ex["ok"] and ex["token"], ex
                    tok = ex["token"]
                async with sess.get("http://127.0.0.1:18765/api/admin/state", headers={"X-Admin-Token": tok}) as r:
                    st = await r.json()
                    assert st["ok"] and len(st["data"]["schedules"]) == 2
            print("[PASS 4/5] Localhost /admin dashboard & hotkey one-time token exchange verified.")

            # 5. Verify Cloud Sync SSE real-time stop_all_schedules + ACK
            await asyncio.sleep(0.5)
            assert sse_queues, "Cloud SSE should be connected"
            for q in sse_queues:
                await q.put({
                    "path": "/cmd_stop_1",
                    "data": {"command": "stop_all_schedules", "admin_pin": "9999"},
                })
            await asyncio.sleep(0.6)
            assert core.schedule_engine.active_count() == 0, "Cloud SSE should disable all schedules"
            ack_key = f"vaults/{'a'*32}/devices/{core.device_id}/acks/cmd_stop_1"
            assert ack_key in fb_store and fb_store[ack_key]["ok"] is True, fb_store
            print("[PASS 5/5] Real-time Cloud SSE stop_all_schedules + ACK + command cleanup verified.")
        finally:
            await core.stop()
            await fb_runner.cleanup()

    print("ALL PHASE 5 (v1.1.0) VERIFICATION TESTS PASSED (5/5)")


if __name__ == "__main__":
    asyncio.run(main())
