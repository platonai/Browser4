"use strict";

const REFRESH_MS = clampRefresh(new URLSearchParams(location.search).get("refresh"));
const el = (id) => document.getElementById(id);

function clampRefresh(raw) {
  const n = parseInt(raw, 10);
  if (!Number.isFinite(n) || n < 1000) return 5000;
  return Math.min(n, 60000);
}

function kv(parent, key, value) {
  const dt = document.createElement("dt");
  dt.textContent = key;
  const dd = document.createElement("dd");
  if (value === null || value === undefined || value === "") {
    dd.textContent = "—";
    dd.style.color = "var(--muted)";
  } else {
    dd.textContent = String(value);
  }
  parent.append(dt, dd);
}

function fmtBytes(n) {
  if (!Number.isFinite(n) || n <= 0) return "0 B";
  const units = ["B", "KB", "MB", "GB", "TB"];
  let v = n, i = 0;
  while (v >= 1024 && i < units.length - 1) { v /= 1024; i++; }
  return v.toFixed(1) + " " + units[i];
}

function fmtUptime(s) {
  const h = Math.floor(s / 3600), m = Math.floor((s % 3600) / 60), sec = s % 60;
  return h + "h " + m + "m " + sec + "s";
}

function fmtTime(ms) {
  if (!ms) return "—";
  const d = new Date(ms);
  const pad = (x) => String(x).padStart(2, "0");
  return d.getFullYear() + "-" + pad(d.getMonth() + 1) + "-" + pad(d.getDate()) +
    " " + pad(d.getHours()) + ":" + pad(d.getMinutes()) + ":" + pad(d.getSeconds());
}

function fmtLocal(iso) {
  if (!iso) return "—";
  const d = new Date(iso);
  return isNaN(d) ? iso : d.toLocaleTimeString() + " " + d.toLocaleDateString();
}

function renderBuild(b) {
  const card = el("buildCard");
  card.textContent = "";
  kv(card, "Version", b.version);
  kv(card, "Git commit", b.gitCommitIdAbbrev);
  kv(card, "Branch", b.gitBranch);
  kv(card, "Commit time", fmtLocal(b.gitCommitTime));
}

function renderRuntime(r) {
  const card = el("runtimeCard");
  card.textContent = "";
  kv(card, "Uptime", fmtUptime(r.uptimeSeconds));
  kv(card, "Processors", r.processors);
  kv(card, "Load avg", r.systemLoadAverage == null || r.systemLoadAverage < 0 ? "—" : r.systemLoadAverage.toFixed(2));
  kv(card, "Threads", r.threadCount);
}

function renderMemory(m) {
  const card = el("memoryCard");
  card.textContent = "";
  kv(card, "Heap used", fmtBytes(m.heapUsed) + " / " + fmtBytes(m.heapMax));
  kv(card, "Heap committed", fmtBytes(m.heapCommitted));
  kv(card, "Non-heap used", fmtBytes(m.nonHeapUsed));
  kv(card, "Heap %", m.heapUsedPercent + "%");
  const bar = el("heapBar");
  bar.style.width = Math.min(100, m.heapUsedPercent) + "%";
  bar.style.background = m.heapUsedPercent > 90 ? "var(--red)" : m.heapUsedPercent > 70 ? "var(--yellow)" : "var(--blue)";
}

function renderLlm(l) {
  const card = el("llmCard");
  card.textContent = "";
  const configured = !!l.configured;
  const badge = document.createElement("dd");
  const span = document.createElement("span");
  span.className = "badge " + (configured ? "on" : "off");
  span.textContent = configured ? "CONFIGURED" : "NOT CONFIGURED";
  badge.appendChild(span);
  const dt = document.createElement("dt");
  dt.textContent = "Configured";
  card.append(dt, badge);
  kv(card, "Detected via", l.detectedVia);
  if (l.message) {
    const dd = document.createElement("dd");
    dd.textContent = l.message;
    dd.style.color = "var(--yellow)";
    card.append(document.createElement("dt"), dd);
  }
}

function renderMetrics(m) {
  const card = el("metricsCard");
  card.textContent = "";
  kv(card, "Total", m.total);
  kv(card, "Gauges", m.gauges);
  kv(card, "Counters", m.counters);
  kv(card, "Meters", m.meters);
  kv(card, "Histograms", m.histograms);
  kv(card, "Timers", m.timers);
}

function renderSessions(s) {
  el("sessionCount").textContent = String(s.total);
  const chips = el("sessionChips");
  chips.textContent = "";
  const byStatus = s.byStatus || {};
  const order = ["active", "paused", "stopped", "disconnected", "unhealthy"];
  for (const k of order) {
    if (byStatus[k]) {
      const c = document.createElement("span");
      c.className = "chip";
      c.textContent = k + ": " + byStatus[k];
      chips.appendChild(c);
    }
  }
  const rows = el("sessionRows");
  rows.textContent = "";
  const empty = el("sessionEmpty");
  empty.style.display = s.total === 0 ? "" : "none";
  for (const it of (s.items || [])) {
    const tr = document.createElement("tr");
    const cell = (text, cls) => {
      const td = document.createElement("td");
      td.textContent = text;
      if (cls) td.className = cls;
      return td;
    };
    tr.appendChild(cell(shortId(it.id)));
    tr.appendChild(cell(it.kind));
    const statusTd = document.createElement("td");
    const dot = document.createElement("span");
    dot.className = "status-dot " + statusColor(it.status);
    statusTd.appendChild(dot);
    statusTd.appendChild(document.createTextNode(it.status));
    tr.appendChild(statusTd);
    const activeTd = document.createElement("td");
    activeTd.textContent = it.active ? "yes" : "no";
    activeTd.style.color = it.active ? "var(--green)" : "var(--muted)";
    tr.appendChild(activeTd);
    tr.appendChild(cell(it.url || "—"));
    tr.appendChild(cell(fmtTime(it.createdAt)));
    tr.appendChild(cell(fmtTime(it.lastAccessedAt)));
    rows.appendChild(tr);
  }
}

function shortId(id) {
  if (!id) return "—";
  return id.length > 12 ? id.slice(0, 12) + "…" : id;
}

function statusColor(status) {
  switch (status) {
    case "active": return "ok";
    case "paused": return "warn";
    case "unhealthy": case "stopped": case "disconnected": return "bad";
    default: return "warn";
  }
}

function renderLogs(l) {
  const card = el("logsCard");
  card.textContent = "";
  if (!l.exists) {
    const div = document.createElement("div");
    div.className = "empty";
    div.textContent = "Log directory not found: " + l.directory;
    card.appendChild(div);
    return;
  }
  if (!l.files || l.files.length === 0) {
    const div = document.createElement("div");
    div.className = "empty";
    div.textContent = "No .log files in " + l.directory;
    card.appendChild(div);
    return;
  }
  const table = document.createElement("table");
  const head = document.createElement("thead");
  const hr = document.createElement("tr");
  for (const h of ["Name", "Size", "Modified"]) {
    const th = document.createElement("th");
    th.textContent = h;
    hr.appendChild(th);
  }
  head.appendChild(hr);
  table.appendChild(head);
  const body = document.createElement("tbody");
  for (const f of l.files) {
    const tr = document.createElement("tr");
    const name = document.createElement("td");
    const a = document.createElement("a");
    a.href = "/api/doctor/logs?file=" + encodeURIComponent(f.name.replace(/\.log$/, ""));
    a.target = "_blank";
    a.style.color = "var(--blue)";
    a.textContent = f.name;
    name.appendChild(a);
    tr.appendChild(name);
    const size = document.createElement("td");
    size.textContent = f.sizeHuman;
    tr.appendChild(size);
    const mod = document.createElement("td");
    mod.textContent = fmtTime(f.lastModified);
    tr.appendChild(mod);
    body.appendChild(tr);
  }
  table.appendChild(body);
  card.appendChild(table);
}

function renderPlugins(p) {
  el("pluginCount").textContent = String(p.total);
  const chips = el("pluginChips");
  chips.textContent = "";
  const parts = [
    ["loaded", p.loaded], ["enabled", p.enabled],
    ["warnings", p.warnings], ["blocked", p.blocked],
  ];
  for (const [label, n] of parts) {
    if (n > 0) {
      const c = document.createElement("span");
      c.className = "chip";
      c.style.color = label === "blocked" ? "var(--red)"
        : label === "warnings" ? "var(--yellow)" : "";
      c.textContent = label + ": " + n;
      chips.appendChild(c);
    }
  }
  const rows = el("pluginRows");
  rows.textContent = "";
  const empty = el("pluginEmpty");
  empty.style.display = p.total === 0 ? "" : "none";
  for (const it of (p.items || [])) {
    const tr = document.createElement("tr");
    const name = document.createElement("td");
    name.textContent = it.name || it.fileName || "?";
    tr.appendChild(name);
    const version = document.createElement("td");
    version.textContent = it.version || "—";
    tr.appendChild(version);
    const sdk = document.createElement("td");
    sdk.textContent = it.sdkVersion || "—";
    tr.appendChild(sdk);
    const status = document.createElement("td");
    const badge = (text, on) => {
      const b = document.createElement("span");
      b.className = "badge " + (on ? "on" : "off");
      b.textContent = text;
      status.appendChild(b);
      status.appendChild(document.createTextNode(" "));
    };
    badge(it.loaded ? "loaded" : "not loaded", it.loaded);
    badge(it.enabled ? "enabled" : "disabled", it.enabled);
    tr.appendChild(status);
    const comp = document.createElement("td");
    const verdict = it.compatibility ? it.compatibility.verdict : null;
    if (!verdict) {
      comp.textContent = "—";
    } else {
      const b = document.createElement("span");
      b.className = "badge " +
        (verdict === "compatible" ? "on" : verdict === "warn" ? "warn" : "off");
      b.textContent = verdict;
      comp.appendChild(b);
      if (it.compatibility.reason) {
        const r = document.createElement("div");
        r.style.color = "var(--yellow)";
        r.style.fontSize = "11px";
        r.style.marginTop = "2px";
        r.textContent = it.compatibility.reason;
        comp.appendChild(r);
      }
    }
    tr.appendChild(comp);
    const size = document.createElement("td");
    size.textContent = it.fileSizeHuman || "—";
    tr.appendChild(size);
    rows.appendChild(tr);
  }
}

function renderSkills(s) {
  el("skillCount").textContent = String(s.total);
  const chips = el("skillChips");
  chips.textContent = "";
  const byOrigin = s.byOrigin || {};
  for (const [kind, n] of Object.entries(byOrigin)) {
    if (n > 0) {
      const c = document.createElement("span");
      c.className = "chip";
      c.textContent = kind + ": " + n;
      chips.appendChild(c);
    }
  }
  const rows = el("skillRows");
  rows.textContent = "";
  const empty = el("skillEmpty");
  empty.style.display = s.total === 0 ? "" : "none";
  for (const it of (s.items || [])) {
    const tr = document.createElement("tr");
    const cell = (text, color) => {
      const td = document.createElement("td");
      td.textContent = text === null || text === undefined || text === "" ? "—" : String(text);
      if (color) td.style.color = color;
      return td;
    };
    tr.appendChild(cell(it.name));
    tr.appendChild(cell(it.id));
    tr.appendChild(cell(it.version));
    tr.appendChild(cell(it.originKind, it.originKind === "programmatic" ? "var(--yellow)" : "var(--muted)"));
    const tags = document.createElement("td");
    if (it.tags && it.tags.length) {
      for (const t of it.tags) {
        const b = document.createElement("span");
        b.className = "badge";
        b.textContent = t;
        b.style.marginRight = "4px";
        tags.appendChild(b);
      }
    } else {
      tags.textContent = "—";
    }
    tr.appendChild(tags);
    rows.appendChild(tr);
  }
  const descs = el("skillDescriptions");
  descs.textContent = "";
  for (const it of (s.items || [])) {
    if (!it.description) continue;
    const h = document.createElement("div");
    h.style.cssText = "margin-top:8px;font-weight:600;color:var(--muted);";
    h.textContent = it.id + " (v" + (it.version || "?") + ")";
    descs.appendChild(h);
    const p = document.createElement("div");
    p.textContent = it.description;
    p.style.marginTop = "2px";
    descs.appendChild(p);
  }
  if (!descs.textContent) descs.textContent = "(no descriptions)";
}

function renderBrowsers(b) {
  el("browserCount").textContent = String(b.total);
  el("tabTotal").textContent = String(b.tabTotal);
  const rows = el("browserRows");
  rows.textContent = "";
  const empty = el("browserEmpty");
  empty.style.display = b.total === 0 ? "" : "none";
  for (const it of (b.items || [])) {
    const tr = document.createElement("tr");
    const cell = (text, color) => {
      const td = document.createElement("td");
      td.textContent = text;
      if (color) td.style.color = color;
      return td;
    };
    tr.appendChild(cell(shortId(it.sessionId)));
    const st = document.createElement("td");
    const dot = document.createElement("span");
    dot.className = "status-dot " + statusColor(it.sessionStatus);
    st.appendChild(dot);
    st.appendChild(document.createTextNode(it.sessionStatus));
    tr.appendChild(st);
    tr.appendChild(cell(it.hasBrowser ? "open" : "—", it.hasBrowser ? "var(--green)" : "var(--muted)"));
    tr.appendChild(cell(it.hasDriver ? "bound" : "—", it.hasDriver ? "var(--green)" : "var(--muted)"));
    tr.appendChild(cell(it.tabCount === null || it.tabCount === undefined ? "—" : String(it.tabCount)));
    tr.appendChild(cell(it.url || "—"));
    rows.appendChild(tr);
  }
}

async function loadTabDetails() {
  const btn = el("tabDetailBtn");
  const state = el("tabDetailState");
  btn.disabled = true;
  state.textContent = "loading…";
  try {
    const resp = await fetch("/api/system/tabs", { cache: "no-store" });
    if (!resp.ok) throw new Error("HTTP " + resp.status);
    const data = await resp.json();
    renderTabDetails(data.items || []);
    state.textContent = "updated " + new Date().toLocaleTimeString();
  } catch (e) {
    state.textContent = "failed: " + e.message;
  } finally {
    btn.disabled = false;
  }
}

function renderTabDetails(items) {
  const box = el("tabDetails");
  box.textContent = "";
  for (const s of items) {
    const h = document.createElement("div");
    h.style.cssText = "margin-top:10px;font-weight:600;font-size:12.5px;color:var(--muted);";
    h.textContent = shortId(s.sessionId) + " — " + (s.tabCount || 0) + " tabs" +
      (s.error ? " (" + s.error + ")" : "");
    box.appendChild(h);
    if (!s.tabs || !s.tabs.length) continue;
    const table = document.createElement("table");
    const thead = document.createElement("thead");
    const hr = document.createElement("tr");
    for (const c of ["#", "GUID", "Title", "URL", "Active"]) {
      const th = document.createElement("th");
      th.textContent = c;
      hr.appendChild(th);
    }
    thead.appendChild(hr);
    table.appendChild(thead);
    const tbody = document.createElement("tbody");
    for (const t of s.tabs) {
      const tr = document.createElement("tr");
      const idx = document.createElement("td");
      idx.textContent = String(t.index);
      tr.appendChild(idx);
      const g = document.createElement("td");
      g.textContent = t.guid || "?";
      tr.appendChild(g);
      const ti = document.createElement("td");
      ti.textContent = t.title || "—";
      tr.appendChild(ti);
      const u = document.createElement("td");
      if (t.url) {
        const a = document.createElement("a");
        a.href = t.url;
        a.target = "_blank";
        a.textContent = t.url;
        a.style.color = "var(--blue)";
        a.style.wordBreak = "break-all";
        u.appendChild(a);
      } else {
        u.textContent = "—";
      }
      tr.appendChild(u);
      const act = document.createElement("td");
      act.textContent = t.active ? "yes" : "no";
      act.style.color = t.active ? "var(--green)" : "var(--muted)";
      tr.appendChild(act);
      tbody.appendChild(tr);
    }
    table.appendChild(tbody);
    box.appendChild(table);
  }
}

function renderPulsarSessions(ps) {
  el("psCount").textContent = String(ps.total);
  const rows = el("psRows");
  rows.textContent = "";
  const empty = el("psEmpty");
  empty.style.display = ps.total === 0 ? "" : "none";
  el("psReport").textContent = "(no report)";
  for (const it of (ps.items || [])) {
    const tr = document.createElement("tr");
    const cell = (text, color) => {
      const td = document.createElement("td");
      td.textContent = text === null || text === undefined || text === "" ? "—" : String(text);
      if (color) td.style.color = color;
      return td;
    };
    tr.appendChild(cell(shortId(it.managedSessionId)));
    tr.appendChild(cell(it.id));
    tr.appendChild(cell(it.uuid ? it.uuid.slice(0, 8) + "…" : "—"));
    tr.appendChild(cell(it.label));
    tr.appendChild(cell(it.isActive ? "yes" : "no", it.isActive ? "var(--green)" : "var(--muted)"));
    tr.appendChild(cell("ctx#" + it.contextId + (it.contextActive ? "" : " (inactive)")));
    tr.appendChild(cell(it.mainLoopRunning ? "running" : "stopped",
      it.mainLoopRunning ? "var(--green)" : "var(--muted)"));
    rows.appendChild(tr);
    if (it.mainLoopReport) {
      el("psReport").textContent = it.mainLoopReport;
    }
  }
}

function renderSwarm(sw) {
  const card = el("swarmCard");
  card.textContent = "";
  if (!sw.session) {
    const div = document.createElement("div");
    div.className = "empty";
    div.textContent = "No swarm session.";
    card.appendChild(div);
  } else {
    const dl = document.createElement("dl");
    dl.className = "kv";
    kv(dl, "Session", sw.session.id);
    kv(dl, "Status", sw.session.status);
    kv(dl, "Active", sw.session.active ? "yes" : "no");
    kv(dl, "URL", sw.session.url);
    card.appendChild(dl);
  }
  if (sw.tasks) {
    const chips = document.createElement("div");
    chips.className = "chips";
    chips.style.marginTop = "8px";
    for (const [label, n] of [["total", sw.tasks.total], ["done", sw.tasks.done], ["running", sw.tasks.running]]) {
      const c = document.createElement("span");
      c.className = "chip";
      c.textContent = label + ": " + (n === undefined ? "—" : n);
      chips.appendChild(c);
    }
    card.appendChild(chips);
  }
}

function renderUrlPool(up) {
  const card = el("urlPoolCard");
  card.textContent = "";
  if (up.error) {
    const div = document.createElement("div");
    div.className = "empty";
    div.textContent = up.error;
    card.appendChild(div);
    return;
  }
  const dl = document.createElement("dl");
  dl.className = "kv";
  kv(dl, "Pool ID", up.id);
  kv(dl, "Total", up.totalCount);
  kv(dl, "Real-time", up.realTime);
  kv(dl, "Delay", up.delay);
  kv(dl, "Context", "ctx#" + up.contextId + (up.contextActive ? "" : " (inactive)"));
  card.appendChild(dl);
  const caches = up.caches || {};
  const chips = document.createElement("div");
  chips.className = "chips";
  chips.style.marginTop = "8px";
  for (const [prio, c] of Object.entries(caches)) {
    const chip = document.createElement("span");
    chip.className = "chip";
    chip.textContent = (c.name || "p" + prio) + ": " + c.size;
    chips.appendChild(chip);
  }
  card.appendChild(chips);
}

function setBanner(text) {
  const b = el("banner");
  if (text) {
    b.textContent = text;
    b.style.display = "block";
  } else {
    b.style.display = "none";
  }
}

async function refresh() {
  try {
    const resp = await fetch("/api/system/status", { cache: "no-store" });
    if (!resp.ok) throw new Error("HTTP " + resp.status);
    const data = await resp.json();
    setBanner(null);

    const ok = data.status === "healthy";
    const pill = el("statusPill");
    pill.textContent = ok ? "HEALTHY" : "UNHEALTHY";
    pill.className = "pill " + (ok ? "ok" : "bad");
    el("serverTime").textContent = "server time: " + fmtLocal(data.timestamp);

    renderBuild(data.build || {});
    renderRuntime(data.runtime || {});
    renderMemory((data.runtime || {}).memory || {});
    renderLlm(data.llm || {});
    renderMetrics(data.metrics || {});
    renderSessions(data.sessions || { total: 0, byStatus: {}, items: [] });
    renderPulsarSessions(data.pulsarSessions || { total: 0, items: [] });
    renderSwarm(data.swarm || {});
    renderUrlPool(data.urlPool || {});
    renderBrowsers(data.browsers || { total: 0, tabTotal: 0, items: [] });
    renderPlugins(data.plugins || { total: 0, loaded: 0, enabled: 0, warnings: 0, blocked: 0, items: [] });
    renderSkills(data.skills || { total: 0, byOrigin: {}, items: [] });
    el("driversPre").textContent = (data.drivers && data.drivers.report) ? data.drivers.report : "(no driver pools)";
    el("privacyPre").textContent = (data.privacy && data.privacy.report) ? data.privacy.report : "(no privacy contexts)";
    renderLogs(data.logs || { exists: false, directory: "?", files: [] });
  } catch (e) {
    const pill = el("statusPill");
    pill.textContent = "UNREACHABLE";
    pill.className = "pill bad";
    el("serverTime").textContent = "";
    setBanner("Cannot reach /api/system/status (" + e.message + "). Is the Browser4 backend running?");
  }
}

el("refreshNote").textContent = "Auto-refresh: " + (REFRESH_MS / 1000) + "s (set ?refresh=<ms> to change)";
el("tabDetailBtn").addEventListener("click", loadTabDetails);
refresh();
setInterval(refresh, REFRESH_MS);
