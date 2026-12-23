"""Localhost-only hidden web admin dashboard for Micro Soft (http://127.0.0.1:8765/admin)."""

from __future__ import annotations

import logging
import secrets
import time
from typing import Any, Callable, Dict, Optional

from aiohttp import web

logger = logging.getLogger("hallmaster.admin_web")

LOOPBACK_ADDRS = frozenset({"127.0.0.1", "::1", "::ffff:127.0.0.1", "localhost"})


def _is_loopback(request: web.Request) -> bool:
    return (request.remote or "") in LOOPBACK_ADDRS


ADMIN_HTML = r"""<!DOCTYPE html>
<html lang="ar" dir="rtl">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>Micro Soft Control</title>
<style>
  :root{--bg:#0b1120;--card:#111827;--border:#1f2937;--text:#f1f5f9;--muted:#94a3b8;--accent:#38bdf8;--danger:#ef4444;--ok:#22c55e;--warn:#f59e0b}
  *{box-sizing:border-box;font-family:"Segoe UI",Tahoma,sans-serif}
  body{margin:0;background:var(--bg);color:var(--text);padding:18px}
  .wrap{max-width:960px;margin:0 auto}
  .card{background:var(--card);border:1px solid var(--border);border-radius:14px;padding:18px;margin-bottom:16px}
  h1,h2,h3{margin:0 0 12px;font-weight:700}
  h1{font-size:20px;color:var(--accent)}
  h2{font-size:16px}
  .row{display:flex;gap:10px;flex-wrap:wrap;align-items:center}
  .grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(190px,1fr));gap:10px}
  label{display:block;font-size:12px;color:var(--muted);margin-bottom:4px}
  input,select{width:100%;padding:9px 10px;border-radius:8px;border:1px solid #334155;background:#0f172a;color:var(--text);font-size:14px}
  button{padding:9px 14px;border-radius:8px;border:none;cursor:pointer;font-weight:600;font-size:13px;background:var(--accent);color:#06121f}
  button.sec{background:#1e293b;color:var(--text);border:1px solid #334155}
  button.danger{background:var(--danger);color:#fff}
  button.ok{background:var(--ok);color:#052e16}
  button.warn{background:var(--warn);color:#1c1917}
  .pill{display:inline-block;padding:3px 9px;border-radius:999px;font-size:12px;background:#1e293b;color:var(--muted)}
  .pill.on{background:#052e16;color:#4ade80}
  .pill.off{background:#450a0a;color:#fca5a5}
  .item{border:1px solid var(--border);border-radius:10px;padding:12px;margin-top:10px;background:#0f172a}
  .chips{display:flex;flex-wrap:wrap;gap:6px;margin-top:6px}
  .chip{display:inline-flex;align-items:center;gap:6px;background:#1e293b;padding:5px 10px;border-radius:8px;font-size:13px;cursor:pointer}
  .chip input{width:auto;margin:0}
  .seq-box{display:flex;flex-wrap:wrap;gap:6px;min-height:38px;padding:8px;border:1px dashed #334155;border-radius:8px;background:#0b1120}
  .seq-tag{background:#0284c7;color:#fff;padding:4px 9px;border-radius:6px;font-size:12px;display:inline-flex;align-items:center;gap:6px}
  .seq-tag span{cursor:pointer;font-weight:700}
  .hidden{display:none}
  .msg{padding:10px;border-radius:8px;margin-bottom:12px;font-size:13px}
  .msg.ok{background:#052e16;color:#86efac}
  .msg.err{background:#450a0a;color:#fca5a5}
  .mono{font-family:Consolas,monospace;direction:ltr;display:inline-block}
</style>
</head>
<body>
<div class="wrap">
  <div id="toast" class="msg hidden"></div>

  <div id="loginBox" class="card" style="max-width:400px;margin:70px auto">
    <h1>Micro Soft — دخول المسؤول</h1>
    <label>Admin PIN</label>
    <input id="loginPin" type="password" placeholder="أدخل رمز المسؤول" onkeydown="if(event.key==='Enter')doLogin()">
    <div style="margin-top:12px"><button style="width:100%" onclick="doLogin()">دخول</button></div>
  </div>

  <div id="appBox" class="hidden">
    <div class="card">
      <div class="row" style="justify-content:space-between">
        <div>
          <h1 id="hdrName">Micro Soft</h1>
          <div style="font-size:12px;color:var(--muted)">ID: <span id="hdrId" class="mono"></span></div>
        </div>
        <div class="row">
          <span id="cloudPill" class="pill">السحابة: ...</span>
          <button class="danger" onclick="stopAllSchedules()">إيقاف كل الجداول فوراً</button>
          <button class="sec" onclick="loadState()">تحديث</button>
        </div>
      </div>
    </div>

    <div class="card">
      <h2 id="formTitle">إضافة جدول تلقائي / ميكس أوامر</h2>
      <input type="hidden" id="editId">
      <div class="grid">
        <div>
          <label>اسم الجدول</label>
          <input id="sName" placeholder="مثال: جدول القاعة المسائي">
        </div>
        <div>
          <label>نظام اليوم</label>
          <select id="sMode" onchange="toggleDateInputs()">
            <option value="date">يوم محدد (تاريخ واحد)</option>
            <option value="date_range">فترة (من تاريخ إلى تاريخ)</option>
            <option value="weekdays">أيام أسبوعية متكررة</option>
          </select>
        </div>
        <div id="startDateBox">
          <label>تاريخ البداية</label>
          <input id="sStartDate" type="date">
        </div>
        <div id="endDateBox" class="hidden">
          <label>تاريخ النهاية</label>
          <input id="sEndDate" type="date">
        </div>
        <div>
          <label>وقت البداية</label>
          <input id="sStartTime" type="time" value="17:00">
        </div>
        <div>
          <label>وقت النهاية</label>
          <input id="sEndTime" type="time" value="19:00">
        </div>
        <div>
          <label>التكرار كل (دقيقة)</label>
          <input id="sInterval" type="number" step="0.5" min="0.5" value="2">
        </div>
        <div>
          <label>عدد المرات (0 = حتى النهاية)</label>
          <input id="sMaxRuns" type="number" min="0" value="0">
        </div>
        <div>
          <label>طريقة تنفيذ الميكس</label>
          <select id="sActionMode">
            <option value="sequence">بالترتيب (أمر مختلف كل مرة)</option>
            <option value="simultaneous">معاً في نفس اللحظة</option>
          </select>
        </div>
      </div>

      <div id="weekdaysBox" class="hidden" style="margin-top:10px">
        <label>اختر أيام الأسبوع:</label>
        <div class="chips">
          <label class="chip"><input type="checkbox" value="5" class="wd">السبت</label>
          <label class="chip"><input type="checkbox" value="6" class="wd">الأحد</label>
          <label class="chip"><input type="checkbox" value="0" class="wd">الإثنين</label>
          <label class="chip"><input type="checkbox" value="1" class="wd">الثلاثاء</label>
          <label class="chip"><input type="checkbox" value="2" class="wd">الأربعاء</label>
          <label class="chip"><input type="checkbox" value="3" class="wd">الخميس</label>
          <label class="chip"><input type="checkbox" value="4" class="wd">الجمعة</label>
        </div>
      </div>

      <div style="margin-top:12px">
        <label>أضف أوامر للميكس (اضغط لإضافة الأمر بالترتيب المطلوب):</label>
        <div class="chips">
          <button type="button" class="sec" onclick="addAct('shutdown')">+ إطفاء كامل</button>
          <button type="button" class="sec" onclick="addAct('restart')">+ إعادة تشغيل</button>
          <button type="button" class="sec" onclick="addAct('sleep')">+ سكون Sleep</button>
          <button type="button" class="sec" onclick="addAct('lock')">+ قفل ويندوز</button>
          <button type="button" class="sec" onclick="addAct('blackout_on')">+ تعتيم الشاشة</button>
          <button type="button" class="sec" onclick="addAct('blackout_off')">+ إلغاء التعتيم</button>
          <button type="button" class="sec" onclick="addAct('blackout_toggle')">+ تبديل التعتيم</button>
          <button type="button" class="sec" onclick="addAct('volume_mute')">+ كتم الصوت</button>
          <button type="button" class="sec" onclick="addAct('volume_unmute')">+ إلغاء الكتم</button>
        </div>
        <div id="selectedActs" class="seq-box" style="margin-top:8px"></div>
      </div>

      <div class="row" style="margin-top:14px">
        <button class="ok" onclick="saveSchedule()">حفظ الجدول</button>
        <button class="sec" onclick="resetForm()">تفريغ الحقول</button>
      </div>
    </div>

    <div class="card">
      <h2>الجداول المحفوظة على هذا الكمبيوتر</h2>
      <div id="schedList"></div>
    </div>

    <div class="card">
      <h2>إعدادات الجهاز والربط السحابي (Firebase)</h2>
      <div class="grid">
        <div><label>اسم الكمبيوتر</label><input id="cfgName"></div>
        <div><label>Firebase URL</label><input id="cfgFb" class="mono"></div>
        <div><label>Vault Key (24+ chars)</label><input id="cfgVk" class="mono"></div>
      </div>
      <div class="row" style="margin-top:10px">
        <label class="chip"><input type="checkbox" id="cfgCloud">تفعيل المزامنة السحابية عن بُعد</label>
        <button onclick="saveSettings()">حفظ الإعدادات</button>
      </div>
    </div>

    <div class="card" style="border-color:#7f1d1d">
      <h2 style="color:#f87171">إلغاء تثبيت البرنامج بالكامل من الكمبيوتر</h2>
      <p style="font-size:13px;color:var(--muted);margin-top:0">سيتم إيقاف الخدمة وحذف الملفات والاستثناءات نهائياً بدون أي أثر.</p>
      <div class="row">
        <input id="uninstPin" type="password" placeholder="أعد كتابة Admin PIN للتأكيد" style="max-width:260px">
        <button class="danger" onclick="doUninstall()">إلغاء التثبيت نهائياً</button>
      </div>
    </div>
  </div>
</div>

<script>
const ACT_LABELS = {
  shutdown:"إطفاء كامل", restart:"إعادة تشغيل", sleep:"سكون", lock:"قفل ويندوز",
  blackout_on:"تعتيم الشاشة", blackout_off:"إلغاء التعتيم", blackout_toggle:"تبديل التعتيم",
  volume_mute:"كتم الصوت", volume_unmute:"إلغاء الكتم"
};
const WD_LABELS = {5:"السبت",6:"الأحد",0:"الإثنين",1:"الثلاثاء",2:"الأربعاء",3:"الخميس",4:"الجمعة"};
let TOKEN = "";
let SELECTED_ACTS = [];
let LAST_SCHEDULES = [];

function toast(msg, isErr){
  const el = document.getElementById("toast");
  el.textContent = msg;
  el.className = "msg " + (isErr ? "err" : "ok");
  setTimeout(()=>{ el.className = "msg hidden"; }, 4500);
}

async function api(path, body){
  const opts = { headers: { "Content-Type": "application/json", "X-Admin-Token": TOKEN } };
  if(body !== undefined){ opts.method = "POST"; opts.body = JSON.stringify(body); }
  const r = await fetch(path, opts);
  return await r.json();
}

async function doLogin(){
  const pin = document.getElementById("loginPin").value.trim();
  const res = await api("/api/admin/login", { admin_pin: pin });
  if(!res.ok){ toast(res.message || "رمز غير صحيح", true); return; }
  TOKEN = res.token;
  showApp();
}

function showApp(){
  document.getElementById("loginBox").classList.add("hidden");
  document.getElementById("appBox").classList.remove("hidden");
  const today = new Date().toISOString().slice(0,10);
  if(!document.getElementById("sStartDate").value) document.getElementById("sStartDate").value = today;
  if(!document.getElementById("sEndDate").value) document.getElementById("sEndDate").value = today;
  renderSelectedActs();
  loadState();
}

function toggleDateInputs(){
  const m = document.getElementById("sMode").value;
  document.getElementById("startDateBox").classList.toggle("hidden", m === "weekdays");
  document.getElementById("endDateBox").classList.toggle("hidden", m !== "date_range");
  document.getElementById("weekdaysBox").classList.toggle("hidden", m !== "weekdays");
}

function addAct(a){ SELECTED_ACTS.push(a); renderSelectedActs(); }
function removeAct(i){ SELECTED_ACTS.splice(i,1); renderSelectedActs(); }
function renderSelectedActs(){
  const box = document.getElementById("selectedActs");
  if(!SELECTED_ACTS.length){ box.innerHTML = '<span style="color:#64748b;font-size:12px">لم يتم اختيار أوامر بعد</span>'; return; }
  box.innerHTML = SELECTED_ACTS.map((a,i)=>`<span class="seq-tag">${i+1}. ${ACT_LABELS[a]||a} <span onclick="removeAct(${i})">×</span></span>`).join("");
}

function resetForm(){
  document.getElementById("editId").value = "";
  document.getElementById("formTitle").textContent = "إضافة جدول تلقائي / ميكس أوامر";
  document.getElementById("sName").value = "";
  document.getElementById("sMode").value = "date";
  document.getElementById("sInterval").value = "2";
  document.getElementById("sMaxRuns").value = "0";
  document.getElementById("sActionMode").value = "sequence";
  document.querySelectorAll(".wd").forEach(c=>c.checked=false);
  SELECTED_ACTS = [];
  toggleDateInputs();
  renderSelectedActs();
}

async function loadState(){
  const res = await api("/api/admin/state");
  if(!res.ok){ toast(res.message || "انتهت الجلسة", true); return; }
  const st = res.data;
  document.getElementById("hdrName").textContent = st.status.display_name + " — Micro Soft";
  document.getElementById("hdrId").textContent = st.status.device_id;
  const cp = document.getElementById("cloudPill");
  cp.textContent = st.cloud.connected ? "السحابة: متصل لحظياً" : (st.cloud.enabled ? "السحابة: جاري الاتصال..." : "السحابة: غير مفعّلة");
  cp.className = "pill " + (st.cloud.connected ? "on" : "off");

  document.getElementById("cfgName").value = st.status.display_name || "";
  document.getElementById("cfgFb").value = st.cloud_config.firebase_url || "";
  document.getElementById("cfgVk").value = st.cloud_config.vault_key || "";
  document.getElementById("cfgCloud").checked = !!st.cloud_config.cloud_enabled;

  LAST_SCHEDULES = st.schedules || [];
  renderSchedules();
}

function renderSchedules(){
  const box = document.getElementById("schedList");
  if(!LAST_SCHEDULES.length){ box.innerHTML = '<div style="color:var(--muted);font-size:13px">لا توجد جداول حالياً.</div>'; return; }
  box.innerHTML = LAST_SCHEDULES.map(r=>{
    const when = r.schedule_mode === "date" ? `تاريخ: ${r.start_date}` :
                 r.schedule_mode === "date_range" ? `من ${r.start_date} إلى ${r.end_date}` :
                 `أيام: ${(r.weekdays||[]).map(d=>WD_LABELS[d]).join("، ")}`;
    const acts = (r.actions||[]).map(a=>ACT_LABELS[a]||a).join(r.action_mode==="simultaneous" ? " + " : " ← ");
    const st = r.state || {};
    const runs = r.max_runs > 0 ? `${st.window_runs||0}/${r.max_runs}` : `${st.window_runs||0} (مفتوح)`;
    return `<div class="item">
      <div class="row" style="justify-content:space-between">
        <div>
          <strong>${r.name}</strong>
          <span class="pill ${r.enabled?'on':'off'}">${r.enabled?'مفعّل':'متوقف'}</span>
        </div>
        <div class="row">
          <button class="${r.enabled?'warn':'ok'}" onclick="toggleRule('${r.id}')">${r.enabled?'إيقاف':'تشغيل'}</button>
          <button class="sec" onclick="editRule('${r.id}')">تعديل</button>
          <button class="danger" onclick="deleteRule('${r.id}')">حذف</button>
        </div>
      </div>
      <div style="font-size:13px;color:var(--muted);margin-top:6px">
        ${when} | الوقت: ${r.start_time} ← ${r.end_time} | كل ${r.interval_minutes} دقيقة | المرات: ${runs}
      </div>
      <div style="font-size:13px;margin-top:4px;color:var(--accent)">الأوامر (${r.action_mode==='simultaneous'?'معاً':'متسلسل'}): ${acts}</div>
      ${st.last_result ? `<div style="font-size:12px;color:#94a3b8;margin-top:4px">آخر تنفيذ: ${st.last_result}</div>` : ''}
    </div>`;
  }).join("");
}

function editRule(id){
  const r = LAST_SCHEDULES.find(x=>x.id===id);
  if(!r) return;
  document.getElementById("editId").value = r.id;
  document.getElementById("formTitle").textContent = "تعديل الجدول: " + r.name;
  document.getElementById("sName").value = r.name;
  document.getElementById("sMode").value = r.schedule_mode;
  document.getElementById("sStartDate").value = r.start_date || "";
  document.getElementById("sEndDate").value = r.end_date || "";
  document.getElementById("sStartTime").value = r.start_time;
  document.getElementById("sEndTime").value = r.end_time;
  document.getElementById("sInterval").value = r.interval_minutes;
  document.getElementById("sMaxRuns").value = r.max_runs;
  document.getElementById("sActionMode").value = r.action_mode;
  document.querySelectorAll(".wd").forEach(c=>c.checked=(r.weekdays||[]).includes(parseInt(c.value)));
  SELECTED_ACTS = [...(r.actions||[])];
  toggleDateInputs();
  renderSelectedActs();
  window.scrollTo({top:0,behavior:"smooth"});
}

async function saveSchedule(){
  if(!SELECTED_ACTS.length){ toast("اختر أمر واحد على الأقل", true); return; }
  const wds = [...document.querySelectorAll(".wd:checked")].map(c=>parseInt(c.value));
  const payload = {
    id: document.getElementById("editId").value || undefined,
    name: document.getElementById("sName").value.trim() || "جدول تلقائي",
    enabled: true,
    schedule_mode: document.getElementById("sMode").value,
    start_date: document.getElementById("sStartDate").value,
    end_date: document.getElementById("sEndDate").value,
    weekdays: wds,
    start_time: document.getElementById("sStartTime").value,
    end_time: document.getElementById("sEndTime").value,
    interval_minutes: parseFloat(document.getElementById("sInterval").value || "2"),
    max_runs: parseInt(document.getElementById("sMaxRuns").value || "0"),
    action_mode: document.getElementById("sActionMode").value,
    actions: SELECTED_ACTS
  };
  const res = await api("/api/admin/schedules/upsert", payload);
  if(!res.ok){ toast(res.message || "خطأ في الحفظ", true); return; }
  toast("تم حفظ الجدول بنجاح");
  resetForm();
  loadState();
}

async function toggleRule(id){
  const r = LAST_SCHEDULES.find(x=>x.id===id);
  if(!r) return;
  const copy = Object.assign({}, r, { enabled: !r.enabled });
  const res = await api("/api/admin/schedules/upsert", copy);
  if(res.ok){ toast(copy.enabled ? "تم تشغيل الجدول" : "تم إيقاف الجدول"); loadState(); }
}

async function deleteRule(id){
  if(!confirm("حذف هذا الجدول نهائياً؟")) return;
  const res = await api("/api/admin/schedules/delete", { id });
  if(res.ok){ toast("تم حذف الجدول"); loadState(); }
}

async function stopAllSchedules(){
  const res = await api("/api/admin/schedules/stop_all", {});
  if(res.ok){ toast(res.message || "تم إيقاف جميع الجداول"); loadState(); }
}

async function saveSettings(){
  const res = await api("/api/admin/settings", {
    display_name: document.getElementById("cfgName").value.trim(),
    firebase_url: document.getElementById("cfgFb").value.trim(),
    vault_key: document.getElementById("cfgVk").value.trim(),
    cloud_enabled: document.getElementById("cfgCloud").checked
  });
  if(res.ok){ toast("تم حفظ الإعدادات"); loadState(); } else { toast(res.message || "خطأ", true); }
}

async function doUninstall(){
  const pin = document.getElementById("uninstPin").value.trim();
  if(!pin){ toast("اكتب Admin PIN أولاً", true); return; }
  if(!confirm("تأكيد نهائي: سيتم إزالة Micro Soft بالكامل من هذا الكمبيوتر؟")) return;
  const res = await api("/api/admin/uninstall", { admin_pin: pin });
  if(res.ok){ toast("جاري إزالة البرنامج بالكامل... يمكنك إغلاق هذه الصفحة."); }
  else { toast(res.message || "رمز غير صحيح", true); }
}

// Auto-login if opened via Ctrl+Alt+Shift+M hotkey one-time token
(async function init(){
  const params = new URLSearchParams(location.search);
  const t = params.get("t");
  if(t){
    history.replaceState({}, "", "/admin");
    const res = await api("/api/admin/exchange", { one_time_token: t });
    if(res.ok){ TOKEN = res.token; showApp(); }
  }
})();
</script>
</body>
</html>
"""


class AdminWebController:
    """Manages localhost-only Admin PIN sessions and routes."""

    def __init__(self, core: Any) -> None:
        self.core = core
        self._sessions: Dict[str, float] = {}
        self._one_time_tokens: Dict[str, float] = {}

    def issue_one_time_token(self) -> str:
        tok = secrets.token_urlsafe(24)
        self._one_time_tokens[tok] = time.time() + 60.0
        return tok

    def _issue_session(self) -> str:
        tok = secrets.token_urlsafe(32)
        self._sessions[tok] = time.time() + 1800.0
        return tok

    def _check_session(self, request: web.Request) -> bool:
        tok = request.headers.get("X-Admin-Token", "").strip()
        exp = self._sessions.get(tok, 0.0)
        if exp > time.time():
            self._sessions[tok] = time.time() + 1800.0
            return True
        self._sessions.pop(tok, None)
        return False

    def register_routes(self, app: web.Application) -> None:
        app.router.add_get("/admin", self._on_admin_page)
        app.router.add_post("/api/admin/login", self._on_login)
        app.router.add_post("/api/admin/exchange", self._on_exchange)
        app.router.add_get("/api/admin/state", self._on_state)
        app.router.add_post("/api/admin/schedules/upsert", self._on_upsert)
        app.router.add_post("/api/admin/schedules/delete", self._on_delete)
        app.router.add_post("/api/admin/schedules/stop_all", self._on_stop_all)
        app.router.add_post("/api/admin/settings", self._on_settings)
        app.router.add_post("/api/admin/uninstall", self._on_uninstall)

    async def _on_admin_page(self, request: web.Request) -> web.Response:
        if not _is_loopback(request):
            raise web.HTTPNotFound()
        return web.Response(text=ADMIN_HTML, content_type="text/html", charset="utf-8")

    async def _on_login(self, request: web.Request) -> web.Response:
        if not _is_loopback(request):
            raise web.HTTPNotFound()
        body = await request.json()
        pin = str(body.get("admin_pin", ""))
        if not self.core.config.verify_admin_pin(pin):
            return web.json_response({"ok": False, "message": "Invalid Admin PIN."}, status=401)
        return web.json_response({"ok": True, "token": self._issue_session()})

    async def _on_exchange(self, request: web.Request) -> web.Response:
        if not _is_loopback(request):
            raise web.HTTPNotFound()
        body = await request.json()
        ott = str(body.get("one_time_token", ""))
        exp = self._one_time_tokens.pop(ott, 0.0)
        if exp <= time.time():
            return web.json_response({"ok": False, "message": "Expired token."}, status=401)
        return web.json_response({"ok": True, "token": self._issue_session()})

    async def _on_state(self, request: web.Request) -> web.Response:
        if not _is_loopback(request):
            raise web.HTTPNotFound()
        if not self._check_session(request):
            return web.json_response({"ok": False, "message": "Unauthorized"}, status=401)
        cfg = self.core.config.snapshot()
        return web.json_response({
            "ok": True,
            "data": {
                "status": self.core.get_full_status(),
                "schedules": self.core.schedule_engine.list_schedules(),
                "cloud": self.core.cloud_sync.status(),
                "cloud_config": {
                    "firebase_url": cfg.get("firebase_url", ""),
                    "vault_key": cfg.get("vault_key", ""),
                    "cloud_enabled": bool(cfg.get("cloud_enabled", False)),
                },
            },
        })

    async def _on_upsert(self, request: web.Request) -> web.Response:
        if not _is_loopback(request):
            raise web.HTTPNotFound()
        if not self._check_session(request):
            return web.json_response({"ok": False, "message": "Unauthorized"}, status=401)
        body = await request.json()
        try:
            rule = self.core.schedule_engine.upsert_schedule(body)
            return web.json_response({"ok": True, "rule": rule})
        except Exception as exc:
            return web.json_response({"ok": False, "message": str(exc)}, status=400)

    async def _on_delete(self, request: web.Request) -> web.Response:
        if not _is_loopback(request):
            raise web.HTTPNotFound()
        if not self._check_session(request):
            return web.json_response({"ok": False, "message": "Unauthorized"}, status=401)
        body = await request.json()
        ok = self.core.schedule_engine.delete_schedule(str(body.get("id", "")))
        return web.json_response({"ok": ok})

    async def _on_stop_all(self, request: web.Request) -> web.Response:
        if not _is_loopback(request):
            raise web.HTTPNotFound()
        if not self._check_session(request):
            return web.json_response({"ok": False, "message": "Unauthorized"}, status=401)
        cnt = self.core.schedule_engine.stop_all_schedules()
        return web.json_response({"ok": True, "disabled_count": cnt, "message": f"Stopped {cnt} schedule(s)."})

    async def _on_settings(self, request: web.Request) -> web.Response:
        if not _is_loopback(request):
            raise web.HTTPNotFound()
        if not self._check_session(request):
            return web.json_response({"ok": False, "message": "Unauthorized"}, status=401)
        body = await request.json()
        updates: Dict[str, Any] = {}
        if body.get("display_name"):
            updates["display_name"] = str(body["display_name"]).strip()
        if "firebase_url" in body:
            updates["firebase_url"] = str(body["firebase_url"]).strip().rstrip("/")
        if "vault_key" in body:
            updates["vault_key"] = str(body["vault_key"]).strip()
        if "cloud_enabled" in body:
            updates["cloud_enabled"] = bool(body["cloud_enabled"])
        if updates:
            self.core.config.update(updates)
            self.core.cloud_sync.notify_state_changed()
        return web.json_response({"ok": True})

    async def _on_uninstall(self, request: web.Request) -> web.Response:
        if not _is_loopback(request):
            raise web.HTTPNotFound()
        if not self._check_session(request):
            return web.json_response({"ok": False, "message": "Unauthorized"}, status=401)
        body = await request.json()
        pin = str(body.get("admin_pin", ""))
        if not self.core.config.verify_admin_pin(pin):
            return web.json_response({"ok": False, "message": "Invalid Admin PIN."}, status=401)
        res = await self.core.initiate_self_uninstall()
        return web.json_response(res)
