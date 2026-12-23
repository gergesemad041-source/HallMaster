"""Persistent multi-day & repeating Mix Schedule Engine for Micro Soft."""

from __future__ import annotations

import asyncio
from datetime import datetime, timedelta
import json
import logging
import os
from pathlib import Path
import threading
import time
import uuid
from typing import Any, Awaitable, Callable, Dict, List, Optional

logger = logging.getLogger("hallmaster.schedule")

VALID_SCHEDULE_ACTIONS = (
    "shutdown",
    "restart",
    "sleep",
    "lock",
    "blackout_on",
    "blackout_off",
    "blackout_toggle",
    "volume_mute",
    "volume_unmute",
)
POWER_ACTIONS = frozenset({"shutdown", "restart", "sleep"})


def _parse_hhmm(value: str) -> tuple[int, int]:
    parts = str(value).strip().split(":")
    if len(parts) != 2:
        raise ValueError(f"Invalid HH:MM time: {value}")
    h, m = int(parts[0]), int(parts[1])
    if not (0 <= h <= 23 and 0 <= m <= 59):
        raise ValueError(f"Out of range HH:MM time: {value}")
    return h, m


def normalize_rule(raw: Dict[str, Any], existing: Optional[Dict[str, Any]] = None) -> Dict[str, Any]:
    rule_id = str(raw.get("id") or (existing.get("id") if existing else "") or f"sch_{uuid.uuid4().hex[:10]}").strip()
    name = str(raw.get("name", (existing.get("name") if existing else "Schedule"))).strip() or "Schedule"
    enabled = bool(raw.get("enabled", True))

    mode = str(raw.get("schedule_mode", "date")).strip().lower()
    if mode not in ("date", "date_range", "weekdays"):
        raise ValueError(f"Invalid schedule_mode: {mode}")

    today_str = datetime.now().strftime("%Y-%m-%d")
    start_date = str(raw.get("start_date", today_str)).strip() or today_str
    end_date = str(raw.get("end_date", start_date)).strip() or start_date
    if mode in ("date", "date_range"):
        datetime.strptime(start_date, "%Y-%m-%d")
        datetime.strptime(end_date, "%Y-%m-%d")
        if mode == "date":
            end_date = start_date
        elif end_date < start_date:
            raise ValueError("end_date cannot be before start_date")

    raw_days = raw.get("weekdays", [])
    weekdays: List[int] = []
    if isinstance(raw_days, list):
        for d in raw_days:
            di = int(d)
            if 0 <= di <= 6 and di not in weekdays:
                weekdays.append(di)
    weekdays.sort()
    if mode == "weekdays" and not weekdays:
        raise ValueError("weekdays mode requires at least one weekday (0=Mon..6=Sun)")

    start_time = str(raw.get("start_time", "00:00")).strip()
    end_time = str(raw.get("end_time", "23:59")).strip()
    _parse_hhmm(start_time)
    _parse_hhmm(end_time)

    interval_minutes = float(raw.get("interval_minutes", 2))
    if interval_minutes < 0.1:
        raise ValueError("interval_minutes must be >= 0.1")

    max_runs = max(0, int(raw.get("max_runs", 0)))

    action_mode = str(raw.get("action_mode", "sequence")).strip().lower()
    if action_mode not in ("sequence", "simultaneous"):
        action_mode = "sequence"

    raw_actions = raw.get("actions", [])
    if isinstance(raw_actions, str):
        raw_actions = [raw_actions]
    actions = [str(a).strip().lower() for a in raw_actions if str(a).strip().lower() in VALID_SCHEDULE_ACTIONS]
    if not actions:
        raise ValueError("At least one valid action is required")

    prev_state = dict(existing.get("state", {})) if isinstance(existing, dict) else {}
    state = {
        "window_key": str(prev_state.get("window_key", "")),
        "window_runs": int(prev_state.get("window_runs", 0)),
        "step_index": int(prev_state.get("step_index", 0)),
        "last_run_epoch": float(prev_state.get("last_run_epoch", 0.0)),
        "total_runs": int(prev_state.get("total_runs", 0)),
        "last_action": str(prev_state.get("last_action", "")),
        "last_result": str(prev_state.get("last_result", "")),
    }
    if raw.get("reset_state") or (existing and not existing.get("enabled") and enabled):
        state["last_run_epoch"] = 0.0
        state["window_runs"] = 0
        state["step_index"] = 0

    return {
        "id": rule_id,
        "name": name,
        "enabled": enabled,
        "schedule_mode": mode,
        "start_date": start_date,
        "end_date": end_date,
        "weekdays": weekdays,
        "start_time": start_time,
        "end_time": end_time,
        "interval_minutes": interval_minutes,
        "max_runs": max_runs,
        "action_mode": action_mode,
        "actions": actions,
        "updated_at": int(time.time()),
        "state": state,
    }


def _match_window(rule: Dict[str, Any], now: datetime) -> Optional[str]:
    sh, sm = _parse_hhmm(rule["start_time"])
    eh, em = _parse_hhmm(rule["end_time"])
    start_min = sh * 60 + sm
    end_min = eh * 60 + em
    now_min = now.hour * 60 + now.minute

    if start_min <= end_min:
        if not (start_min <= now_min <= end_min):
            return None
        anchor_date = now.date()
    else:
        # Overnight window (e.g. 22:00 -> 02:00)
        if now_min >= start_min:
            anchor_date = now.date()
        elif now_min <= end_min:
            anchor_date = (now - timedelta(days=1)).date()
        else:
            return None

    anchor_str = anchor_date.strftime("%Y-%m-%d")
    mode = rule["schedule_mode"]
    if mode == "date":
        if anchor_str != rule["start_date"]:
            return None
    elif mode == "date_range":
        if not (rule["start_date"] <= anchor_str <= rule["end_date"]):
            return None
    elif mode == "weekdays":
        if anchor_date.weekday() not in rule.get("weekdays", []):
            return None
    else:
        return None

    return f"{anchor_str}|{rule['start_time']}-{rule['end_time']}"


class ScheduleEngine:
    """Persistent multi-day repeating mix schedule executor."""

    def __init__(
        self,
        storage_path: Path,
        *,
        execute_action: Callable[[str], Awaitable[Dict[str, Any]]],
        on_change: Optional[Callable[[], None]] = None,
        boot_grace_seconds: float = 15.0,
        tick_seconds: float = 2.0,
    ) -> None:
        self.storage_path = Path(storage_path)
        self._execute_action = execute_action
        self._on_change = on_change
        self._boot_grace_seconds = float(boot_grace_seconds)
        self._tick_seconds = float(tick_seconds)
        self._lock = threading.RLock()
        self._rules: Dict[str, Dict[str, Any]] = {}
        self._task: Optional[asyncio.Task] = None
        self._started_mono: float = time.monotonic()
        self._load()

    def _load(self) -> None:
        with self._lock:
            if not self.storage_path.is_file():
                self._rules = {}
                return
            try:
                data = json.loads(self.storage_path.read_text(encoding="utf-8"))
                items = data.get("schedules", []) if isinstance(data, dict) else []
                loaded: Dict[str, Dict[str, Any]] = {}
                for item in items:
                    if isinstance(item, dict) and item.get("id"):
                        loaded[str(item["id"])] = item
                self._rules = loaded
            except Exception:
                logger.exception("Failed loading schedules from %s", self.storage_path)
                self._rules = {}

    def _save_locked(self) -> None:
        self.storage_path.parent.mkdir(parents=True, exist_ok=True)
        tmp = self.storage_path.with_suffix(".json.tmp")
        payload = {"schema_version": 1, "schedules": list(self._rules.values())}
        tmp.write_text(json.dumps(payload, indent=2, ensure_ascii=False), encoding="utf-8")
        os.replace(tmp, self.storage_path)

    def list_schedules(self) -> List[Dict[str, Any]]:
        with self._lock:
            return [json.loads(json.dumps(r)) for r in self._rules.values()]

    def active_count(self) -> int:
        with self._lock:
            return sum(1 for r in self._rules.values() if r.get("enabled"))

    def upsert_schedule(self, raw_rule: Dict[str, Any]) -> Dict[str, Any]:
        with self._lock:
            existing = self._rules.get(str(raw_rule.get("id", "")))
            rule = normalize_rule(raw_rule, existing=existing)
            self._rules[rule["id"]] = rule
            self._save_locked()
        self._notify()
        return json.loads(json.dumps(rule))

    def delete_schedule(self, rule_id: str) -> bool:
        with self._lock:
            removed = self._rules.pop(str(rule_id), None) is not None
            if removed:
                self._save_locked()
        if removed:
            self._notify()
        return removed

    def set_schedules(self, raw_rules: List[Dict[str, Any]]) -> List[Dict[str, Any]]:
        with self._lock:
            new_map: Dict[str, Dict[str, Any]] = {}
            for raw in raw_rules:
                existing = self._rules.get(str(raw.get("id", "")))
                rule = normalize_rule(raw, existing=existing)
                new_map[rule["id"]] = rule
            self._rules = new_map
            self._save_locked()
        self._notify()
        return self.list_schedules()

    def stop_all_schedules(self) -> int:
        count = 0
        with self._lock:
            for rule in self._rules.values():
                if rule.get("enabled"):
                    rule["enabled"] = False
                    rule["updated_at"] = int(time.time())
                    count += 1
            if count:
                self._save_locked()
        if count:
            logger.info("Stopped all active schedules (%d disabled).", count)
            self._notify()
        return count

    def start(self) -> None:
        self._started_mono = time.monotonic()
        if self._task is None or self._task.done():
            self._task = asyncio.create_task(self._loop(), name="MicroSoftScheduleEngine")

    async def stop(self) -> None:
        if self._task is not None:
            self._task.cancel()
            try:
                await self._task
            except asyncio.CancelledError:
                pass
            self._task = None

    async def _loop(self) -> None:
        while True:
            try:
                if (time.monotonic() - self._started_mono) >= self._boot_grace_seconds:
                    await self.evaluate_once()
            except asyncio.CancelledError:
                raise
            except Exception:
                logger.exception("ScheduleEngine tick error")
            await asyncio.sleep(self._tick_seconds)

    async def evaluate_once(self, now: Optional[datetime] = None) -> List[Dict[str, Any]]:
        """Evaluate all rules once and execute any due actions. Returns executed logs."""
        current = now or datetime.now()
        now_epoch = current.timestamp()
        due_jobs: List[tuple[str, List[str]]] = []

        with self._lock:
            changed = False
            for rule in self._rules.values():
                if not rule.get("enabled"):
                    continue
                window_key = _match_window(rule, current)
                if window_key is None:
                    continue

                state = rule.setdefault("state", {})
                if state.get("window_key") != window_key:
                    state["window_key"] = window_key
                    state["window_runs"] = 0
                    state["step_index"] = 0
                    state["last_run_epoch"] = 0.0
                    changed = True

                max_runs = int(rule.get("max_runs", 0))
                window_runs = int(state.get("window_runs", 0))
                if max_runs > 0 and window_runs >= max_runs:
                    continue

                interval_sec = max(5.0, float(rule.get("interval_minutes", 2)) * 60.0)
                last_run = float(state.get("last_run_epoch", 0.0))
                if last_run > 0 and (now_epoch - last_run) < interval_sec:
                    continue

                actions: List[str] = list(rule.get("actions", []))
                if not actions:
                    continue

                if rule.get("action_mode") == "simultaneous":
                    # Run non-power desktop actions first, then power actions last
                    ordered = [a for a in actions if a not in POWER_ACTIONS] + [a for a in actions if a in POWER_ACTIONS]
                    chosen = ordered
                else:
                    idx = int(state.get("step_index", 0)) % len(actions)
                    chosen = [actions[idx]]
                    state["step_index"] = int(state.get("step_index", 0)) + 1

                # Persist BEFORE executing so state survives an immediate shutdown/restart
                state["window_runs"] = window_runs + 1
                state["total_runs"] = int(state.get("total_runs", 0)) + 1
                state["last_run_epoch"] = now_epoch
                state["last_action"] = ",".join(chosen)
                changed = True
                due_jobs.append((rule["id"], chosen))

            if changed:
                self._save_locked()

        executed_log: List[Dict[str, Any]] = []
        for rule_id, actions_to_run in due_jobs:
            results = []
            for act in actions_to_run:
                logger.info("Schedule '%s' firing action '%s'", rule_id, act)
                try:
                    res = await self._execute_action(act)
                except Exception as exc:
                    res = {"ok": False, "message": str(exc)}
                results.append({"action": act, "ok": bool(res.get("ok", False)), "message": str(res.get("message", ""))})
                executed_log.append({"rule_id": rule_id, "action": act, "result": res})
                if act in ("shutdown", "restart"):
                    break

            with self._lock:
                if rule_id in self._rules:
                    self._rules[rule_id].setdefault("state", {})["last_result"] = "; ".join(
                        f"{r['action']}:{'OK' if r['ok'] else 'ERR'}" for r in results
                    )
                    self._save_locked()

        if due_jobs:
            self._notify()
        return executed_log

    def _notify(self) -> None:
        if self._on_change is not None:
            try:
                self._on_change()
            except Exception:
                logger.exception("Schedule change callback error")
