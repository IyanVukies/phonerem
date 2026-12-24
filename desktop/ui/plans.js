"use strict";
/* Loop, Project, milestone, langkah berikutnya, Menunggu, Cicil, kesehatan, tinjauan, catatan.
   Rumus ada di plan.js; di sini hanya menyiapkan masukannya dan menggambar. Memakai alat dari app.js. */

/* ------------------------------------------------------------------ data */
const planMemo = new Map(); // dikosongkan setiap menggambar ulang
const byPos = (a, b) => a.position - b.position || a.created_at - b.created_at;
const loopGone = (p) => !!(S.projects[p.loop_id] && S.projects[p.loop_id].archived);
const allPlans = () => Object.values(S.plans).filter((p) => !loopGone(p)).sort((a, b) => !!a.done_at - !!b.done_at || byPos(a, b));
const plansOf = (loopId) => allPlans().filter((p) => p.loop_id === loopId);
const msOf = (planId) => Object.values(S.milestones).filter((m) => m.plan_id === planId).sort(byPos);
const planTasks = (planId) => tasks().filter((t) => t.plan_id === planId);
const planColor = (p) => (S.projects[p.loop_id] || {}).color || "#B8B3A4";
const today = () => isoDate(new Date());
const prefStr = (k) => S.prefs[k] && S.prefs[k].value;
function cicilOpts() {
  const D = { ...Plan.DEFAULTS, cap_weekday: 360, cap_weekend: 360 }, n = (k, d) => (prefStr(k) == null || isNaN(Number(prefStr(k))) ? d : Number(prefStr(k))), days = prefStr("cicil.days");
  return { day_end: D.day_end, len: n("cicil.len", D.len), days: days ? days.split(",").map(Number) : D.days, weekday_start: n("cicil.weekday_start", D.weekday_start), weekend_start: n("cicil.weekend_start", D.weekend_start), cap_weekday: n("cap.weekday", D.cap_weekday), cap_weekend: n("cap.weekend", D.cap_weekend) };
}
/** Semua sesi mendatang sebagai [{ date, start, end }] menit. Task selesai/menunggu tidak menyita waktu. */
function busyList() {
  const out = [], now = Date.now() / 1000;
  for (const b of Object.values(S.blocks)) {
    const t = S.tasks[b.task_id]; if (b.end_ts <= now || (t && (t.status === "done" || Stale.isWaiting(t)))) continue;
    for (let s = bStart(b); s < bEnd(b);) {
      const mid = addDays(dayStart(s), 1), e = bEnd(b) < mid ? bEnd(b) : mid;
      out.push({ date: isoDate(s), start: s.getHours() * 60 + s.getMinutes(), end: e === mid ? 1440 : e.getHours() * 60 + e.getMinutes() }); s = e;
    }
  }
  return out;
}
const asBusy = (l) => l.map((s) => ({ date: s.date, start: s.start, end: s.start + s.len }));
/** Semua yang dihitung untuk satu Project: sisa jam, kekurangan, langkah berikutnya, kesehatan. */
function planInfo(p) {
  if (planMemo.has(p.id)) return planMemo.get(p.id);
  const now = Math.floor(Date.now() / 1000), tomorrow = Plan.addDays(today(), 1), o = cicilOpts(), busy = busyList(), load = dayLoads(), ts = planTasks(p.id);
  const light = ts.map((t) => ({ id: t.id, milestone_id: t.milestone_id, done: t.status === "done", done_ts: t.done_at ? t.done_at / 1000 : null, waiting: Stale.isWaiting(t), chase: t.chase, chase_count: t.chase_count, estimate_min: t.estimate_min }));
  const ids = new Set(ts.map((t) => t.id)), blocks = Object.values(S.blocks).filter((b) => ids.has(b.task_id));
  const later = (a, b) => (a > b ? a : b);
  let prev = null;
  const ms = msOf(p.id).map((m) => {
    const mt = light.filter((t) => t.milestone_id === m.id), mid = new Set(mt.map((t) => t.id)), mb = blocks.filter((b) => mid.has(b.task_id));
    const x = { m, tasks: ts.filter((t) => t.milestone_id === m.id), e: Plan.effort(m.estimate_min, mt, mb, now), short: 0, from: tomorrow, earliest: tomorrow, prev };
    if (m.done_at) return x;
    const open = new Set(mt.filter((t) => !t.done && !t.waiting).map((t) => t.id));
    x.sched = mb.filter((b) => open.has(b.task_id) && b.end_ts > now).sort((a, b) => a.start_ts - b.start_ts);
    x.last = mb.length ? isoDate(bStart(mb.reduce((a, b) => (b.start_ts > a.start_ts ? b : a)))) : null;
    if (prev) {
      const after = prev.m.target || prev.last;
      if (after) x.from = later(tomorrow, Plan.addDays(after, 1));
      if (prev.last) x.earliest = later(tomorrow, Plan.addDays(prev.last, 1));
    }
    x.busy = busy.slice(); x.load = { ...load };
    if (m.estimate_min && m.target) {
      x.r = Plan.suggest(x.e.unscheduled_min, x.from, m.target, o, busy, load); x.short = x.r.short_min;
      busy.push(...asBusy(x.r.sessions)); for (const s of x.r.sessions) load[s.date] = (load[s.date] || 0) + s.len; // slot ini dianggap sibuk untuk milestone sesudahnya
    }
    prev = x; return x;
  });
  const h = { created_ts: p.created_at / 1000, paused_until: p.paused_until, done: !!p.done_at, tasks: light, blocks, milestones: ms.map((x) => ({ id: x.m.id, done: !!x.m.done_at, target: x.m.target, short_min: x.short })) };
  const info = { ms, tasks: ts, next: Plan.next(h, now), health: Plan.health(h, today(), now), cur: ms.find((x) => !x.m.done_at) || null };
  planMemo.set(p.id, info); return info;
}
/** Task terbuka tanpa jadwal di milestone berjalan (atau yang tanpa milestone). */
function candidates(info) {
  const free = info.tasks.filter((t) => t.status !== "done" && !Stale.isWaiting(t) && !nextBlock(t.id));
  const here = info.cur ? free.filter((t) => t.milestone_id === info.cur.m.id) : [];
  return here.length ? here : free.filter((t) => !t.milestone_id);
}
function slots(len, n = 2) {
  const o = cicilOpts(), t = today(), get = (l) => Plan.suggest(l * n, Plan.addDays(t, 1), Plan.addDays(t, 45), { ...o, len: l }, busyList(), dayLoads()).sessions.filter((s) => s.len === l).slice(0, n);
  const r = get(Math.max(30, len)); return r.length ? r : get(60);
}
const slotDate = (s) => { const [y, m, d] = s.date.split("-").map(Number); return new Date(y, m - 1, d, 0, s.start); };

/* ------------------------------------------------------------------ teks */
const jam = (min) => (min < 60 ? `${min} mnt` : `${String(Math.round(min / 6) / 10).replace(".", ",")} jam`);
const low = (s) => s.replace(/^(Hari ini|Besok)/, (x) => x.toLowerCase());
const whenLow = (d) => low(fmtWhen(d));
const range = (b) => { const s = bStart(b), e = bEnd(b); return `${hm(s)}–${hm(e)}`; };
const short = (a, len) => { const f = (m) => pad(Math.floor(m / 60)) + (m % 60 ? "." + pad(m % 60) : ""); return `${f(a)}–${f(a + len)}`; };
const chipWhen = (d) => `${HARI[d.getDay()]} ${d.getDate()}, ${hm(d)}`;
const fmtDateY = (s) => `${fmtDate(s)} ${s.slice(0, 4)}`;
const dayMonth = (s) => { const [, m, d] = s.split("-").map(Number); return `${d} ${BULAN[m - 1]}`; };
const joinDan = (l) => (l.length < 2 ? l.join("") : l.slice(0, -1).join(", ") + (l.length > 2 ? "," : "") + " dan " + l[l.length - 1]);
const COUNT = ["", "Satu", "Dua", "Tiga", "Empat", "Lima", "Enam", "Tujuh", "Delapan", "Sembilan", "Sepuluh"];
const waitText = (t) => `Menunggu ${[t.waiting_what, t.waiting_for].filter(Boolean).join(" dari ") || "balasan"}`;
function nextLine(p, info) {
  const st = info.health.state;
  if (st === "selesai") return `Selesai ${fmtDate(isoDate(new Date(p.done_at)))}`;
  if (st === "jeda") return `Dijeda sampai ${fmtDate(p.paused_until)}`;
  if (info.next) return `Berikutnya: ${S.tasks[info.next.task_id].title}, ${whenLow(bStart(info.next))}`;
  const w = info.tasks.filter(Stale.isWaiting).sort((a, b) => (a.chase < b.chase ? -1 : 1))[0];
  return st === "tunggu" && w ? `${waitText(w)}, tagih ${fmtDate(w.chase)}` : "Belum ada langkah berikutnya";
}

/* ------------------------------------------------------------------ potongan UI */
const pill = (label, on, onclick, attrs) => h("button", { type: "button", class: "pill" + (on ? " on" : ""), "aria-pressed": on ? "true" : "false", onclick, ...attrs }, label);
const btnIcon = (cls, ic, label, onclick, attrs) => h("button", { type: "button", class: cls + " ic", onclick, ...attrs }, ic ? icon(ic) : null, label);
/** Satu tombol oranye per layar: pemanggil pertama yang dapat. */
const onePrimary = (used) => () => { const c = used ? "btn" : "btn primary"; used = true; return c; };
const HEALTH = { aman: ["Aman", "ok", "check"], cek: ["Perlu dicek", "warn", "warn"], macet: ["Macet", "bad", "warn"], tunggu: ["Menunggu", "gray", "hour"], jeda: ["Dijeda", "gray", null], selesai: ["Selesai", "ok", "check"] };
function healthChip(state, onclick) {
  const [label, cls, ic] = HEALTH[state], kids = [ic ? icon(ic) : null, label];
  return onclick ? h("button", { class: "hchip " + cls, onclick, title: "Lihat alasannya" }, kids) : h("span", { class: "hchip " + cls }, kids);
}
/** Penanda "Belum terkirim", hanya saat antrean memang tertahan. */
const unsentTag = (id) => { if (!UI.net && S.v9 !== false) return null; UI.pend = UI.pendQ === S.q.length + ":" + (S.q[S.q.length - 1] || {}).k ? UI.pend : Store.pendingIds(S); UI.pendQ = S.q.length + ":" + (S.q[S.q.length - 1] || {}).k; return UI.pend.has(id) ? h("span", { class: "unsent" }, "Belum terkirim") : null; };
/** Dialog kecil di tengah. build() dipanggil ulang setiap paint(). */
function sheet(title, width, build, label) {
  const box = h("div", { class: "modal", role: "dialog", tabindex: "-1", "aria-label": label || title, style: { width: width + "px" } });
  const scrim = h("div", { class: "scrim mid", onmousedown: (e) => { if (e.target === scrim) m.close(); } }, box);
  const m = { box, el: scrim, close: () => { if (UI.modalEl === scrim) UI.modalEl = null; closePop(); render(true); },
    paint: () => { const top = box.scrollTop; swapKids(box, ...[h("h2", {}, title), build()].flat(9).filter(Boolean)); box.scrollTop = top; } };
  m.paint(); UI.modalEl = scrim; render(true); return m;
}
const planOk = () => { if (S.v9 === false) { toast("Server perlu di-update supaya Project bisa dipakai."); return false; } return true; };
const openLoop = (id) => { UI.view = "loop"; UI.project = id; UI.open = null; render(true); sync(); };
function openPlan(id, msId, pane) { Object.assign(UI, { view: "plan", plan: id, project: (S.plans[id] || {}).loop_id || null, tab: "plan", ms: msId || null, pane: pane || null, open: null, wait: null }); render(true); }
/** Pilih waktu: dua slot kosong + "Pilih waktu". value() → Date, atau null dengan pesan. */
function whenPicker(len) {
  let list = slots(len), sel = list.length ? 0 : "own", date = list.length ? list[0].date : Plan.addDays(today(), 1);
  const time = h("input", { class: "input", value: "19:00", placeholder: "hh:mm", inputmode: "numeric", "aria-label": "Jam mulai (hh:mm)", style: { width: "90px" }, oninput: () => cap.refresh() }), el = h("div", { class: "whens" });
  const dp = datePicker(date, (v) => { date = v || date; cap.refresh(); }, { label: "Tanggal" }), own = () => { const [y, m, d] = date.split("-"); return parseTyped(`${d}/${m}/${y}`, time.value).date; };
  const cap = capBox(() => (own() ? [own(), len] : null), (d) => { date = isoDate(d); dp.set(date); });
  const paint = () => swapKids(el, h("div", { class: "pills" }, list.map((s, i) => pill(chipWhen(slotDate(s)), sel === i, () => { sel = i; paint(); })), pill("Pilih waktu", sel === "own", () => { sel = "own"; paint(); })),
    ...(sel === "own" ? [h("div", { class: "row" }, h("div", { class: "grow" }, dp), time), cap.refresh()] : []));
  paint();
  return { el, setLen: (l) => { len = l; list = slots(l); if (sel !== "own" && sel >= list.length) sel = list.length ? 0 : "own"; paint(); },
    value: () => {
      if (sel !== "own") return slotDate(list[sel]);
      const [y, m, d] = date.split("-"), r = parseTyped(`${d}/${m}/${y}`, time.value);
      if (r.error || r.date <= new Date()) { toast(r.error || "Waktu itu sudah lewat."); return null; }
      return r.date;
    } };
}

/* ------------------------------------------------------------------ Projects (daftar & papan) */
function planRow(p, inLoop) {
  const info = planInfo(p), st = info.health.state, loop = S.projects[p.loop_id];
  return h("button", { class: "plan-row" + (p.done_at ? " done" : ""), onclick: () => openPlan(p.id) }, dot(planColor(p)),
    h("span", { class: "grow" }, h("span", { class: "pr-t" }, p.name, inLoop ? null : h("small", {}, loop ? loop.name : "Tanpa Loop")), h("span", { class: "pr-s" }, nextLine(p, info))),
    unsentTag(p.id), st === "aman" ? null : healthChip(st), h("span", { class: "pr-d" }, p.target ? dayMonth(p.target) : "Tanpa target"));
}
function projectsView() {
  const mode = UI.plmode || (UI.plmode = localStorage.getItem("plmode") || "list"), list = allPlans(), live = list.filter((p) => !p.done_at), done = list.filter((p) => p.done_at);
  const tab = (m, label) => h("button", { class: mode === m ? "on" : "", "aria-pressed": mode === m ? "true" : "false", onclick: () => { UI.plmode = m; localStorage.setItem("plmode", m); render(true); } }, label);
  return h("div", {},
    h("div", { class: "head" }, h("h1", {}, "Projects"), h("div", { class: "tabs", role: "group", "aria-label": "Tampilan" }, tab("list", "Daftar"), tab("board", "Papan")),
      h("button", { class: "btn primary", onclick: () => newPlanModal(null) }, "+ Project")),
    S.v9 === false ? h("div", { class: "hint" }, h("b", {}, "Server perlu di-update. "), "Project, milestone, dan Cicil butuh server versi 0.9. Task, jadwal, dan Loop tetap jalan seperti biasa.") : null,
    !list.length ? h("div", { class: "empty-card" }, h("b", {}, "Belum ada project"), h("span", { class: "muted" }, "Project punya target, lalu selesai. Yang jalan terus, seperti kuliah, cukup jadi Loop."))
      : mode === "board" ? boardView(tasks().filter((t) => t.plan_id && S.plans[t.plan_id] && !archived(t) && !S.plans[t.plan_id].done_at), null)
      : [h("div", { class: "plan-list" }, live.map((p) => planRow(p))),
        done.length ? h("section", { class: "plan-done" }, h("button", { class: "linkbtn", "aria-expanded": UI.showDone ? "true" : "false", onclick: () => { UI.showDone = !UI.showDone; render(true); } }, `${UI.showDone ? "Sembunyikan" : "Tampilkan"} ${done.length} project selesai`),
          UI.showDone ? h("div", { class: "plan-list" }, done.map((p) => planRow(p))) : null) : null]);
}

/* ------------------------------------------------------------------ halaman Loop */
const loopMode = () => UI.tmode || (UI.project && plansOf(UI.project).length ? "list" : "board"); // Loop tanpa Project: papan seperti biasa
const setLoopMode = (m) => { UI.tmode = m; localStorage.setItem("tmode", m); };
function looseRow(t) {
  const nb = nextBlock(t.id), wait = Stale.isWaiting(t);
  return h("div", { class: "lrow", tabindex: "0", onclick: () => { UI.open = t.id; render(true); } }, circle(t),
    h("span", { class: "grow lrow-t" }, t.title, repIcon(t)), unsentTag(t.id),
    h("span", { class: "muted lrow-d" }, wait ? `Menunggu, tagih ${fmtDate(t.chase)}` : nb ? fmtWhen(bStart(nb)) : t.due ? `Deadline ${fmtDate(t.due)}` : "Belum dijadwalkan"),
    h("button", { class: "btn", onclick: (e) => { e.stopPropagation(); markDone(t); } }, "Selesai"));
}
function circle(t) {
  const done = t.status === "done", wait = Stale.isWaiting(t);
  return h("button", { class: "circ" + (done ? " done" : wait ? " wait" : ""), "aria-label": done ? `Batalkan selesai: ${t.title}` : `Tandai selesai: ${t.title}`, title: done ? "Batalkan selesai" : "Tandai selesai",
    onclick: (e) => { e.stopPropagation(); if (done) write(patchTask(t, { status: "todo" })); else markDone(t); } }, icon(wait ? "hour" : "check"));
}
function loopView() {
  const p = UI.project && S.projects[UI.project]; if (!p) UI.project = null;
  const mode = loopMode(), list = tasks().filter(visible), loose = p ? list.filter((t) => !t.plan_id) : list, pl = p ? plansOf(p.id) : [];
  const tab = (m, label) => h("button", { class: mode === m ? "on" : "", "aria-pressed": mode === m ? "true" : "false", onclick: () => { setLoopMode(m); render(true); } }, label);
  const tabs = h("div", { class: "tabs", role: "group", "aria-label": "Tampilan" }, tab("list", "Daftar"), tab("board", "Papan"), tab("summary", "Ringkasan"));
  const open = loose.filter((t) => t.status !== "done");
  const quick = h("input", { class: "quick lquick", id: "quick-todo", placeholder: "+ Tambah task", "aria-label": "Tambah task", onkeydown: (e) => {
    if (e.key !== "Enter" || !e.target.value.trim()) return;
    const v = e.target.value.trim(); e.target.value = ""; UI.focus = "quick-todo"; write(newTask(v, { project_id: UI.project }));
  } });
  return h("div", {},
    h("div", { class: "head" }, h("div", { class: "grow" }, h("h1", {}, p ? p.name : "Semua task"),
      h("div", { class: "head-s" }, p ? ["Loop, jalan terus ", h("button", { class: "linkbtn", title: "Ganti nama, warna, arsipkan, atau hapus", onclick: () => projectModal(p) }, "Kelola Loop")] : "Dari semua Loop dan Project", repeatsLink(p && p.id))),
      p ? h("button", { class: "btn", onclick: () => newPlanModal(p.id) }, "+ Project") : null,
      h("button", { class: "btn primary", title: "Ctrl+N", onclick: () => { if (mode === "summary") setLoopMode("board"); UI.focus = "quick-todo"; render(true); } }, "+ Task")),
    pl.length ? h("section", { class: "lsec" }, h("div", { class: "lsec-h" }, h("h2", {}, "Project"), h("span", { class: "muted" }, "Punya target dan selesai")), h("div", { class: "plan-list" }, pl.map((x) => planRow(x, true)))) : null,
    h("section", { class: "lsec" }, h("div", { class: "lsec-h" }, p ? h("h2", {}, mode === "summary" ? "Ringkasan" : "Task lepas") : null, h("span", { class: "muted grow" }, !p ? null : mode === "summary" ? "Semua task di Loop ini" : "Cukup dikerjakan, tanpa Project"), tabs),
      mode === "summary" ? summaryView(list) : mode === "board" ? boardView(loose, { project_id: UI.project })
        : [open.length ? h("div", { class: "lcard" }, open.map(looseRow)) : h("div", { class: "muted lnone" }, "Belum ada task lepas."), quick]));
}

/* ------------------------------------------------------------------ halaman Project */
function planView() {
  const p = S.plans[UI.plan]; if (!p) { UI.view = "projects"; UI.open = null; return projectsView(); }
  const info = planInfo(p), loop = S.projects[p.loop_id], t = UI.open && S.tasks[UI.open], st = info.health.state;
  const tab = (k, label) => h("button", { class: UI.tab === k ? "on" : "", "aria-pressed": UI.tab === k ? "true" : "false", onclick: () => { UI.tab = k; UI.open = null; UI.wait = null; render(true); } }, label);
  const left = p.target ? Plan.daysBetween(today(), p.target) : null;
  const sub = [loop ? `Loop ${loop.name}` : "Tanpa Loop", p.target ? `target ${fmtDateY(p.target)}` : "tanpa target", p.done_at ? null : left > 0 ? `${left} hari lagi` : left === 0 ? "hari ini" : left < 0 ? `lewat ${-left} hari` : null].filter(Boolean).join(", ");
  const x = UI.tab === "plan" ? info.ms.find((y) => y.m.id === UI.ms) || (UI.ms === "none" ? null : info.cur || info.ms[0] || null) : null;
  // tombol oranye: panel kanan didahulukan kalau sedang meminta keputusan
  const askPane = UI.tab === "plan" && ((t && UI.wait && UI.wait.id === t.id) || (!t && UI.pane === "health" && info.health.reasons.length)) || UI.tab === "notes";
  const panel = UI.tab === "board" ? null : t ? taskPanel(t) : UI.tab === "notes" ? linkPanel(p) : UI.pane === "health" ? healthPanel(p, info) : msPanel(p, info, x);
  return h("div", { class: "plan" },
    h("div", { class: "plan-main" },
      h("div", {}, h("div", { class: "head" }, h("h1", { style: { flex: "0 1 auto" } }, p.name), healthChip(st, () => { UI.tab = "plan"; UI.open = null; UI.pane = UI.pane === "health" ? null : "health"; render(true); }), unsentTag(p.id),
        h("div", { class: "tabs", style: { marginLeft: "auto" }, role: "group", "aria-label": "Tampilan project" }, tab("plan", "Rencana"), tab("board", "Papan"), tab("notes", "Catatan"))),
        h("div", { class: "head-s" }, sub, " ", h("button", { class: "linkbtn", onclick: () => planModal(p) }, "Ubah"))),
      UI.tab === "board" ? h("div", {}, boardView(info.tasks, { project_id: p.loop_id, plan_id: p.id, milestone_id: info.cur ? info.cur.m.id : null }))
        : UI.tab === "notes" ? notesTab(p) : planTab(p, info, x, askPane)),
    panel ? h("aside", { class: "side-panel", "aria-label": "Detail" }, panel) : null);
}
function planTab(p, info, x, usedPrimary) {
  const b = info.next, t = b && S.tasks[b.task_id], m = t && S.milestones[t.milestone_id], prim = usedPrimary ? "btn" : "btn primary";
  const loose = info.tasks.filter((y) => !y.milestone_id || !S.milestones[y.milestone_id]);
  const row = (y) => {
    const cur = info.cur === y, d = y.m.done_at, e = y.e;
    return h("div", { class: "ms-row" + (x === y && !UI.pane ? " on" : "") + (d ? " done" : ""), role: "button", tabindex: "0", onclick: () => { UI.ms = y.m.id; UI.pane = null; UI.open = null; render(true); }, onkeydown: (ev) => { if (ev.key === "Enter" && ev.target === ev.currentTarget) ev.currentTarget.click(); } },
      h("button", { class: "circ big" + (d ? " done" : cur ? " cur" : ""), "aria-label": d ? `Buka lagi ${y.m.title}` : `Tandai selesai ${y.m.title}`, title: d ? "Buka lagi" : "Tandai selesai", onclick: (ev) => { ev.stopPropagation(); setMsDone(y.m, !d); } }, icon("check")),
      h("span", { class: "grow ms-t" + (cur ? " cur" : "") }, y.m.title), unsentTag(y.m.id),
      y.short > 0 ? h("span", { class: "ms-short" }, icon("warn"), `Kurang ${jam(y.short)}`)
        : !d && y.m.estimate_min && (cur || e.progress_min) ? h("span", { class: "ms-prog" }, h("span", { class: "ms-bar" }, h("i", { style: { width: Math.round((e.progress_min / y.m.estimate_min) * 100) + "%" } })), h("span", {}, `${jam(e.progress_min).replace(/ jam$/, "").replace("0 mnt", "0")} dari ${jam(y.m.estimate_min)}`)) : null,
      h("span", { class: "ms-d" + (!d && y.m.target && y.m.target < today() ? " red" : "") }, d ? `Selesai ${dayMonth(isoDate(new Date(d)))}` : y.m.target ? fmtDate(y.m.target) : "Tanpa target"));
  };
  return [
    p.done_at ? h("section", { class: "next" }, h("div", { class: "grow" }, h("div", { class: "next-l" }, "Project selesai"), h("div", { class: "next-t" }, `Ditandai selesai ${fmtDate(isoDate(new Date(p.done_at)))}`)), h("button", { class: "btn", onclick: () => write(W("PATCH", "/v1/plans/" + p.id, { done: false }, p.name)) }, "Buka lagi"))
      : t ? h("section", { class: "next" },
        h("button", { class: "grow next-b", onclick: () => { UI.open = t.id; render(true); } }, h("span", { class: "next-l" }, "Langkah berikutnya"), h("span", { class: "next-t" }, t.title), h("span", { class: "next-s" }, [`${fmtWhen(bStart(b))}–${hm(bEnd(b))}`, m && m.title].filter(Boolean).join(", "))),
        h("div", { class: "row" }, unsentTag(t.id), btnIcon(prim, "check", "Selesai", () => markDone(t)), btnIcon("btn", "play", "Mulai fokus", () => pomoStart(t))))
      : h("section", { class: "next" }, h("div", { class: "grow" }, h("div", { class: "next-l" }, "Langkah berikutnya"), h("div", { class: "next-t" }, "Belum ada"), h("div", { class: "next-s" }, info.health.state === "tunggu" ? nextLine(p, info) : info.health.state === "jeda" ? nextLine(p, info) : "Pilih satu hal kecil supaya project ini jalan.")),
        h("button", { class: prim, onclick: () => nextModal(p) }, "Pilih langkah")),
    h("section", { class: "ms-list" }, h("h2", {}, "Milestone"), info.ms.map(row),
      loose.length ? h("div", { class: "ms-row plain" + (!x && !UI.pane ? " on" : ""), role: "button", tabindex: "0", onclick: () => { UI.ms = "none"; UI.pane = null; UI.open = null; render(true); } }, h("span", { class: "grow ms-t" }, "Tanpa milestone"), h("span", { class: "ms-d" }, `${loose.filter((y) => y.status !== "done").length} task`)) : null,
      h("button", { class: "linkbtn add", onclick: () => { if (planOk()) msModal(p, null); } }, "+ Milestone"))];
}
function setMsDone(m, on) {
  const p = S.plans[m.plan_id], hnd = write(W("PATCH", "/v1/milestones/" + m.id, { done: on }, m.title));
  if (on) undoToast(`“${m.title}” selesai`, hnd);
  render(true); return p;
}
/** Panel kanan: isi satu milestone (x = null: task tanpa milestone). */
function msPanel(p, info, x) {
  const list = x ? x.tasks : info.tasks.filter((t) => !t.milestone_id || !S.milestones[t.milestone_id]);
  const rank = (t) => (t.status === "done" ? 0 : Stale.isWaiting(t) ? 3 : nextBlock(t.id) ? 1 : 2);
  const sorted = [...list].sort((a, b) => rank(a) - rank(b) || (rank(a) === 1 ? nextBlock(a.id).start_ts - nextBlock(b.id).start_ts : (a.done_at || 0) - (b.done_at || 0)));
  const done = sorted.filter((t) => t.status === "done"), hide = done.length > 4 && UI.allDone !== (x ? x.m.id : "none") ? done.length - 3 : 0;
  const row = (t) => { const nb = nextBlock(t.id), w = Stale.isWaiting(t);
    return h("div", { class: "ptask" + (t.status === "done" ? " done" : "") }, circle(t), h("button", { class: "grow ptask-b", onclick: () => { UI.open = t.id; UI.pane = null; render(true); } }, h("span", { class: "ptask-t" }, t.title, repIcon(t)),
      t.status === "done" ? null : h("small", {}, w ? `Menunggu${t.waiting_since ? " sejak " + fmtDate(t.waiting_since) : ""}, tagih ${fmtDate(t.chase)}` : nb ? fmtWhen(bStart(nb)) : "Belum dijadwalkan")), unsentTag(t.id)); };
  const need = x ? x.e.unscheduled_min : 0, m = x && x.m;
  const sub = m && [m.target ? `Target ${fmtDate(m.target)}` : "Tanpa target", m.done_at ? "selesai" : m.estimate_min ? `sisa ${jam(x.e.need_min)}` : null].filter(Boolean).join(", ");
  const hours = m && !m.estimate_min && !m.done_at ? h("form", { class: "row", onsubmit: (e) => { e.preventDefault(); const v = parseJam(e.target.elements.jam.value); if (v) write(W("PATCH", "/v1/milestones/" + m.id, { estimate_min: v }, m.title)); else toast("Isi angka, mis. 20"); render(true); } },
    h("input", { class: "input", name: "jam", id: "ms-jam", inputmode: "decimal", placeholder: "Total jam, mis. 20", "aria-label": "Perkiraan total jam" }), h("button", { class: "btn", type: "submit" }, "Simpan")) : null;
  return [
    h("div", {}, h("h2", {}, m ? m.title : info.ms.length ? "Tanpa milestone" : "Task"), h("div", { class: "panel-sub" }, sub || "Task project ini yang tidak masuk milestone", m ? [" ", h("button", { class: "linkbtn", onclick: () => msModal(p, m) }, "Ubah")] : null)),
    h("div", { class: "ptasks" }, hide ? h("button", { class: "linkbtn", onclick: () => { UI.allDone = x ? m.id : "none"; render(true); } }, `Tampilkan ${hide} task selesai lainnya`) : null, sorted.slice(hide).map(row),
      list.length ? null : h("div", { class: "muted" }, "Belum ada task."),
      h("input", { class: "quick", id: "pt-add", placeholder: "+ Tambah task", "aria-label": "Tambah task di sini", onkeydown: (e) => {
        if (e.key !== "Enter" || !e.target.value.trim()) return;
        const v = e.target.value.trim(); e.target.value = ""; UI.focus = "pt-add"; write(newTask(v, { kind: "work", project_id: p.loop_id, plan_id: p.id, milestone_id: m ? m.id : null }));
      } })),
    m && !m.done_at ? h("div", { class: "panel-foot" }, hours ? [h("span", { class: "muted small" }, "Isi perkiraan total jam supaya bisa dicicil."), hours]
      : need > 0 ? [h("button", { class: "btn", onclick: () => cicilModal(p.id, m.id) }, `Cicil ${jam(x.e.need_min)} sisanya`), h("span", { class: "muted small" }, "Timeloo mengusulkan sesinya, lalu ditanya dulu sebelum disimpan.")]
        : h("span", { class: "muted small" }, x.e.need_min ? "Semua sisa jam sudah terjadwal." : "Semua jam sudah dikerjakan. Tandai selesai kalau memang beres.")) : null];
}
const parseJam = (s) => { const v = Number(String(s).trim().replace(",", ".")); return v > 0 && v <= 1000 ? Math.round(v * 60) : null; };

/* ------------------------------------------------------------------ kesehatan */
const reasonText = (p, info, r) => {
  const x = info.ms.find((y) => y.m.id === r.milestone_id), t = S.tasks[r.task_id];
  if (r.code === "stuck") return { t: `${r.days} hari tanpa langkah berikutnya`, d: "Pilih satu hal kecil yang bisa dikerjakan minggu ini.", b: "Pilih langkah", go: () => nextModal(p) };
  if (r.code === "late") return { t: `${x.m.title} lewat ${r.days} hari`, d: `Targetnya ${fmtDate(x.m.target)}, belum ditandai selesai.`, b: "Ubah target", go: () => msModal(p, x.m) };
  if (r.code === "short") return { t: `${x.m.title} kurang ${jam(r.short_min)}`, d: `Butuh ${jam(x.e.unscheduled_min)}, slot kosong sampai ${dayMonth(x.m.target)} baru ${jam(x.r.capacity_min)}.`, b: "Lihat pilihannya", go: () => optionsModal(p.id, x.m.id) };
  return { t: `${t.title} belum ada balasan`, d: `Sudah ditagih ${r.count} kali ke ${t.waiting_for || "orangnya"}.`, b: "Buka task", go: () => { UI.pane = null; UI.open = t.id; UI.view = "plan"; UI.plan = p.id; UI.tab = "plan"; render(true); } };
};
function healthPanel(p, info) {
  const { state, reasons } = info.health, cls = onePrimary(false), ok = [];
  if (info.next) ok.push(`Ada langkah berikutnya, ${whenLow(bStart(info.next))}`);
  for (const x of info.ms) if (!x.m.done_at && x.m.target && x.m.target >= today() && x.m.estimate_min && !x.short) ok.push(`${x.m.title} muat sebelum ${dayMonth(x.m.target)}`);
  if (!info.tasks.some((t) => Stale.isWaiting(t) && t.chase < today())) ok.push("Tidak ada tagihan yang terlewat");
  const head = { aman: "Project ini aman", cek: "Kenapa perlu dicek", macet: "Kenapa macet", tunggu: "Sedang menunggu", jeda: "Project dijeda", selesai: "Project selesai" }[state];
  return [h("div", { class: "drawer-h" }, h("div", { class: "grow" }, h("h2", {}, head), h("div", { class: "panel-sub" }, state === "tunggu" || state === "jeda" ? nextLine(p, info) : "Dihitung dari jadwal dan sisa jam")), h("button", { class: "x", "aria-label": "Tutup", onclick: () => { UI.pane = null; render(true); } }, GL.x)),
    reasons.map((r) => { const y = reasonText(p, info, r); return h("div", { class: "reason" + (r.code === "stuck" ? " bad" : "") }, h("b", {}, y.t), h("span", {}, y.d), h("button", { class: cls(), onclick: y.go }, y.b)); }),
    state === "jeda" ? h("button", { class: cls(), onclick: () => write(W("PATCH", "/v1/plans/" + p.id, { paused_until: null }, p.name)) }, "Lanjutkan sekarang") : null,
    ok.length && !["jeda", "selesai"].includes(state) ? h("div", { class: "oks" }, h("b", {}, "Yang sudah aman"), ok.map((s) => h("div", { class: "ok-row" }, h("span", { class: "circ done" }, icon("check")), h("span", {}, s)))) : null];
}

/* ------------------------------------------------------------------ Berikutnya apa? */
/** Dipanggil setelah sebuah task ditandai selesai. true = ada pertanyaan yang tampil. */
function askAfterDone(taskId) {
  const t = S.tasks[taskId], p = t && S.plans[t.plan_id]; planMemo.clear();
  if (!p || p.done_at || (p.paused_until && p.paused_until > today())) return false;
  const info = planInfo(p), x = info.ms.find((y) => y.m.id === t.milestone_id), asked = safeParse(localStorage.getItem("msAsked"));
  if (x && !x.m.done_at && x.tasks.every((y) => y.status === "done") && asked[x.m.id] !== x.tasks.length) { // tanya sekali; ditanya lagi hanya kalau task-nya bertambah
    asked[x.m.id] = x.tasks.length; localStorage.setItem("msAsked", JSON.stringify(asked));
    const m = sheet("Milestone selesai?", 420, () => [h("div", { class: "muted" }, `Semua task di “${x.m.title}” sudah selesai.`),
      h("div", { class: "row end" }, h("button", { class: "btn", onclick: () => { m.close(); askNext(p.id); } }, "Belum"), h("button", { class: "btn primary", onclick: () => { UI.modalEl = null; setMsDone(x.m, true); askNext(p.id); } }, "Ya, selesai"))]);
    return true;
  }
  return askNext(p.id);
}
function askNext(planId) {
  const p = S.plans[planId]; planMemo.clear(); const info = p && planInfo(p);
  if (!p || p.done_at || info.next) return false;
  if (info.ms.length && !info.cur && info.tasks.every((t) => t.status === "done")) {
    const m = sheet("Project selesai?", 420, () => [h("div", { class: "muted" }, `Semua milestone “${p.name}” sudah selesai.`),
      h("div", { class: "row end" }, h("button", { class: "btn", onclick: () => m.close() }, "Belum"), h("button", { class: "btn primary", onclick: () => { UI.modalEl = null; undoToast(`“${p.name}” selesai`, write(W("PATCH", "/v1/plans/" + p.id, { done: true }, p.name))); render(true); } }, "Tandai selesai"))]);
    return true;
  }
  nextModal(p, "Mantap. Berikutnya apa?"); return true;
}
function nextModal(p, title = "Berikutnya apa?") {
  const info = planInfo(p), list = candidates(info).slice(0, 4), len0 = cicilOpts().len, lenOf = (t) => (t ? t.estimate_min || 60 : len0);
  let sel = list[0] ? list[0].id : "new";
  const w = whenPicker(lenOf(list[0])), text = h("input", { class: "input tall", id: "next-new", placeholder: list.length ? "Atau tulis langkah lain" : "Tulis satu langkah kecil", "aria-label": "Langkah baru",
    oninput: () => { const v = text.value.trim() || !list.length ? "new" : list[0].id; if (v !== sel) { sel = v; sync1(); } }, onkeydown: (e) => { if (e.key === "Enter") go(); } });
  const radios = h("div", { class: "opts" });
  const sync1 = () => { swapKids(radios, ...list.map((t) => { const m = S.milestones[t.milestone_id];
    return h("label", { class: "opt" + (sel === t.id ? " on" : "") }, h("input", { type: "radio", name: "next", checked: sel === t.id, onchange: () => { sel = t.id; text.value = ""; sync1(); } }),
      h("div", {}, h("b", {}, t.title), h("div", { class: "muted" }, [m ? m.title : p.name, jam(lenOf(t))].join(", ")))); })); w.setLen(sel === "new" ? len0 : lenOf(S.tasks[sel])); };
  const go = () => {
    const at = w.value(); if (!at) return;
    if (sel === "new") {
      const v = text.value.trim(); if (!v) { toast("Tulis langkahnya dulu."); text.focus(); return; }
      const t = newTask(v, { kind: "work", estimate_min: len0, project_id: p.loop_id, plan_id: p.id, milestone_id: info.cur ? info.cur.m.id : null }); m.close();
      write([t, newBlock(t.b.id, at, len0)]);
    } else { const t = S.tasks[sel]; m.close(); if (t) write(newBlock(t.id, at, lenOf(t))); }
    toast(`Dijadwalkan ${whenLow(at)}.`); render(true);
  };
  sync1();
  const m = sheet(title, 520, () => [radios, text, h("div", { class: "field" }, h("span", {}, "Kapan"), w.el),
    h("div", { class: "row end" }, h("button", { class: "btn", onclick: () => m.close() }, "Nanti"), h("button", { class: "btn primary", onclick: go }, "Jadwalkan"))]);
  if (!list.length) { UI.focus = "next-new"; render(true); }
}
/** Kapan dikerjakan? untuk task yang balasannya baru datang. */
function whenModal(t) {
  const len = t.estimate_min || 60, w = whenPicker(len);
  const m = sheet("Kapan dikerjakan?", 460, () => [h("div", { class: "muted" }, `${t.title}, ${jam(len)}`), w.el,
    h("div", { class: "row end" }, h("button", { class: "btn", onclick: () => m.close() }, "Nanti"), h("button", { class: "btn primary", onclick: () => { const at = w.value(); if (!at) return; m.close(); write(newBlock(t.id, at, len)); toast(`Dijadwalkan ${whenLow(at)}.`); render(true); } }, "Jadwalkan"))]);
}

/* ------------------------------------------------------------------ Menunggu & Tagih */
function startWait(t) {
  if (!planOk()) return;
  const on = Stale.isWaiting(t), def = Plan.addWorkdays(today(), Plan.CHASE_WORKDAYS);
  UI.wait = { id: t.id, who: t.waiting_for || "", what: t.waiting_what || "", chase: on ? t.chase : def, def }; UI.focus = "wait-who"; render(true);
}
function waitForm(t) {
  const w = UI.wait, tomorrow = Plan.addDays(today(), 1), inp = (id, k, ph) => h("input", { class: "input", id, value: w[k], maxlength: k === "who" ? 200 : 1000, placeholder: ph, oninput: (e) => { w[k] = e.target.value; }, onkeydown: (e) => { if (e.key === "Enter") go(); } });
  const go = () => {
    const on = Stale.isWaiting(t); UI.wait = null;
    write(patchTask(t, { ...(t.status === "done" ? { status: "todo" } : {}), waiting_for: w.who.trim() || null, waiting_what: w.what.trim() || null, waiting_since: on ? t.waiting_since : today(), chase: w.chase, chase_count: on ? t.chase_count || 0 : 0 }));
    toast(`Ditagih ${fmtDate(w.chase)}.`); render(true);
  };
  const own = h("div", { class: "pick-pill" }, datePicker(w.chase, (v) => { if (v) { w.chase = v; w.own = true; render(true); } }, { short: true, placeholder: "Pilih", label: "Pilih tanggal tagih" }));
  const isOwn = w.own || ![tomorrow, w.def].includes(w.chase);
  if (!isOwn) own.firstChild.set(null); else own.classList.add("on");
  return [h("div", { class: "wait-box" }, field("Menunggu siapa", inp("wait-who", "who", "Mis. Tim Lab TPS")), field("Menunggu apa", inp("wait-what", "what", "Mis. tag stiker 20 lembar")),
    h("div", { class: "field" }, h("span", {}, "Tagih kapan"), h("div", { class: "pills" }, pill("Besok", !isOwn && w.chase === tomorrow, () => { w.chase = tomorrow; w.own = false; render(true); }), pill(fmtDate(w.def), !isOwn && w.chase === w.def, () => { w.chase = w.def; w.own = false; render(true); }), own))),
  h("div", { class: "row wait-foot" }, h("button", { class: "btn primary grow", onclick: go }, "Simpan"), h("button", { class: "btn", onclick: () => { UI.wait = null; render(true); } }, "Batal"))];
}
const waitInfo = (t) => h("div", { class: "wait-box" }, h("b", {}, waitText(t)), h("span", {}, [t.waiting_since && `Sejak ${fmtDate(t.waiting_since)}`, `tagih ${fmtDate(t.chase)}`, t.chase_count ? `sudah ditagih ${t.chase_count} kali` : null].filter(Boolean).join(", ")),
  h("div", { class: "row" }, h("button", { class: "btn", onclick: () => gotReply(t) }, "Sudah ada"), h("button", { class: "btn", onclick: () => startWait(t) }, "Ubah")));
function gotReply(t) { write(patchTask(t, { ...Store.NO_WAIT })); UI.wait = null; whenModal(S.tasks[t.id]); }
const chaseMsg = (t) => { const w = t.waiting_what || t.title; return `Halo, mau cek ${/^[A-Z][a-z]/.test(w) ? w[0].toLowerCase() + w.slice(1) : w}, sudah ada kabar belum ya?`; };
const UI_MSG = {}; // pesan tagih yang sedang diedit, per task
async function copyText(s) {
  try { await navigator.clipboard.writeText(s); return true; } catch { /* jendela tidak fokus / izin: cara lama */ }
  const a = h("textarea", { value: s, style: { position: "fixed", opacity: 0 } }); document.body.append(a); a.select();
  let ok = false; try { ok = document.execCommand("copy"); } catch { /* kosong */ } a.remove(); return ok;
}
function chaseCard(t, cls) {
  const since = [`Menunggu ${t.waiting_for || "balasan"}`, t.waiting_since && `sejak ${fmtDate(t.waiting_since)}`, t.chase_count && `sudah ditagih ${t.chase_count} kali`].filter(Boolean);
  const msg = h("textarea", { class: "chase-msg", id: "msg-" + t.id, rows: "1", "aria-label": "Pesan untuk disalin", oninput: () => { UI_MSG[t.id] = msg.value; } }, UI_MSG[t.id] ?? chaseMsg(t));
  return h("section", { class: "chase" }, h("div", { class: "row" }, h("button", { class: "grow next-b", onclick: () => { UI.open = t.id; render(true); } }, h("b", {}, Stale.chaseTitle(t)), h("span", {}, since[0] + (since[1] ? " " + since[1] : "") + (since[2] ? ", " + since[2] : ""))),
    unsentTag(t.id), h("button", { class: "btn", onclick: () => gotReply(t) }, "Sudah"), h("button", { class: "btn", title: "Tanya lagi 3 jam lagi", onclick: () => { Stale.later("chase:" + t.id); render(true); } }, "Nanti")),
  h("div", { class: "chase-in" }, msg, h("button", { class: cls, onclick: async () => {
    if (!(await copyText(msg.value))) { toast("Tidak bisa menyalin. Blok pesannya lalu Ctrl+C."); msg.select(); return; }
    const next = Plan.addWorkdays(today(), Plan.CHASE_WORKDAYS); delete UI_MSG[t.id];
    undoToast(`Pesan disalin. Ditagih lagi ${fmtDate(next)}`, write(patchTask(t, { chase: next, chase_count: (t.chase_count || 0) + 1 }))); render(true);
  } }, "Salin pesan")));
}

/* ------------------------------------------------------------------ Cicil */
const DAY_ORDER = [1, 2, 3, 4, 5, 6, 0];
const msInfo = (planId, msId) => { planMemo.clear(); const p = S.plans[planId]; return p ? planInfo(p).ms.find((x) => x.m.id === msId) : null; };
/** Simpan usulan: satu task Kerja per milestone + semua sesinya, satu kali kirim, satu Urungkan. */
function installSessions(p, m, sessions, extra) {
  const own = tasks().find((t) => t.milestone_id === m.id && t.status !== "done" && t.kind === "work" && t.title === m.title && !Stale.isWaiting(t));
  const t = own ? null : newTask(m.title, { kind: "work", estimate_min: sessions[0].len, project_id: p.loop_id, plan_id: p.id, milestone_id: m.id }), id = own ? own.id : t.b.id;
  const blocks = sessions.map((s) => newBlock(id, slotDate(s), s.len).b), bulk = [];
  for (let i = 0; i < blocks.length; i += 60) bulk.push(W("POST", "/v1/blocks/bulk", { blocks: blocks.slice(i, i + 60) }, `${m.title}: ${blocks.length} sesi`));
  undoToast(`${sessions.length} sesi ${m.title} dipasang`, write([extra, t, bulk]));
}
function cicilModal(planId, msId) {
  if (!planOk()) return;
  const p = S.plans[planId], x = msInfo(planId, msId), o = cicilOpts(), target = x.m.target, to = target || p.target || Plan.addDays(today(), 180);
  const len0 = o.len, days0 = o.days.join();
  const m = sheet(`Cicil ${x.m.title}`, 760, () => {
    const need = x.e.unscheduled_min, r = Plan.suggest(need, x.from, to, o, x.busy, x.load), n = r.sessions.length;
    const sched = x.sched.map((b) => ({ date: isoDate(bStart(b)), start: bStart(b).getHours() * 60 + bStart(b).getMinutes(), len: Math.round((b.end_ts - b.start_ts) / 60) }));
    const all = [...sched.map((s) => ({ ...s, old: true })), ...r.sessions], lastDay = all.reduce((a, s) => (s.date > a ? s.date : a), today());
    const mon = (d) => Plan.addDays(d, -((Plan.dow(d) + 6) % 7)), first = all.reduce((a, s) => (s.date < a ? s.date : a), x.from);
    let d = Plan.daysBetween(today(), first) > 7 ? mon(first) : mon(today()); const end = Math.max(14, Plan.daysBetween(d, mon(lastDay)) + 7), cells = [];
    for (let i = 0; i < end; i++, d = Plan.addDays(d, 1)) {
      const here = all.filter((s) => s.date === d).sort((a, b) => a.start - b.start);
      cells.push(h("div", { class: "cc" + (here.length ? " on" : "") + (d < today() ? " past" : ""), title: here.some((s) => s.old) ? "Sudah terjadwal" : null }, h("span", {}, `${HARI[Plan.dow(d)]} ${Number(d.slice(8))}`), here.map((s) => h("b", {}, short(s.start, s.len)))));
    }
    const counted = sched.length === 1 ? `, sesi ${/^(Hari ini|Besok)/.test(fmtWhen(slotDate(sched[0]))) ? low(fmtWhen(slotDate(sched[0]))).split(" ").slice(0, -1).join(" ") : fmtDate(sched[0].date)} sudah terhitung` : sched.length ? `, ${sched.length} sesi terjadwal sudah terhitung` : "";
    const gap = target ? Plan.daysBetween(lastDay, target) : 0;
    const pick = (fn) => () => { fn(); m.paint(); };
    return [h("div", { class: "muted" }, `Sisa ${jam(x.e.need_min)}, ${target ? "target " + fmtDate(target) : "tanpa target"}`),
      h("div", { class: "cc-opts" }, h("div", { class: "field" }, h("span", {}, "Panjang sesi"), h("div", { class: "pills" }, [...new Set([60, 120, 180, len0])].sort((a, b) => a - b).map((l) => pill(jam(l), o.len === l, pick(() => { o.len = l; }))))),
        h("div", { class: "field" }, h("span", {}, "Hari"), h("div", { class: "pills" }, DAY_ORDER.map((k) => pill(HARI[k], o.days.includes(k), pick(() => { const ds = o.days.includes(k) ? o.days.filter((y) => y !== k) : [...o.days, k].sort(); if (ds.length) o.days = ds; else toast("Pilih minimal satu hari."); })))))),
      h("div", { class: "cc-grid" }, cells),
      r.fits ? h("div", { class: "cc-ok" }, icon("check"), `Muat${counted}. Selesai ${fmtDate(lastDay)}${gap > 0 ? `, ${gap} hari sebelum target` : target ? ", pas di target" : ""}.`)
        : h("div", { class: "cc-no" }, icon("warn"), `Kurang ${jam(r.short_min)}${target ? ` sampai ${fmtDate(target)}` : ""}. Belum ada yang disimpan.`),
      h("div", { class: "row end" }, h("button", { class: "btn", onclick: () => m.close() }, "Batal"),
        r.fits ? h("button", { class: "btn primary", disabled: !n, onclick: () => { const pr = []; if (o.len !== len0) pr.push(W("PUT", "/v1/prefs/cicil.len", { value: o.len }, "Pengaturan Cicil")); if (o.days.join() !== days0) pr.push(W("PUT", "/v1/prefs/cicil.days", { value: o.days.join() }, "Pengaturan Cicil"));
          m.close(); if (pr.length) write(pr); installSessions(p, x.m, r.sessions); render(true); } }, `Pasang ${n} sesi`)
          : h("button", { class: "btn primary", onclick: () => optionsModal(planId, msId, o) }, "Lihat pilihannya"))];
  });
}
/** Tidak muat: tiga jalan keluar dari Plan.options. */
function optionsModal(planId, msId, o = cicilOpts()) {
  const p = S.plans[planId], x = msInfo(planId, msId), m0 = x.m, to = m0.target || p.target, need = x.e.unscheduled_min, r = Plan.suggest(need, x.from, to, o, x.busy, x.load);
  const list = Plan.options(need, x.from, to, o, x.busy, x.earliest, x.load), info = planInfo(p), after = info.ms[info.ms.indexOf(x) + 1];
  let sel = 0;
  const text = (q) => {
    if (q.kind === "earlier") return [`Mulai lebih awal, ${fmtDate(q.from)}`, `Muat pas.${!x.prev ? "" : x.prev.e.unscheduled_min || !x.prev.last ? ` Diselipkan di antara sesi ${x.prev.m.title}.` : ` ${x.prev.m.title} selesai ${dayMonth(x.prev.last)}, jadi hari-hari sesudahnya masih kosong.`}`];
    if (q.kind === "longer") return [`Perpanjang sesi jadi ${jam(q.len)}`, `Muat pas, ${q.sessions.length} sesi. Hari kerjanya jadi lebih berat.`];
    const gap = after && after.m.target ? Plan.daysBetween(q.target, after.m.target) : null;
    return [`Mundurkan milestone ke ${fmtDate(q.target)}`, gap == null ? (p.target ? `Target project tetap ${fmtDate(p.target)}.` : `Selesai dalam ${q.sessions.length} sesi.`) : gap > 0 ? `${after.m.title} tetap ${fmtDate(after.m.target)}, tinggal ${gap} hari jeda.` : `${after.m.title} (${fmtDate(after.m.target)}) ikut perlu digeser.`];
  };
  const go = () => {
    const q = list[sel]; m.close();
    const late = q.kind === "later" && m0.target ? Plan.daysBetween(m0.target, q.target) : 0;
    installSessions(p, m0, q.sessions, q.kind === "later" ? W("PATCH", "/v1/milestones/" + m0.id, { target: q.target }, m0.title) : null);
    if (!(late > 0 && after && after.m.target && q.target >= after.m.target && offerShift(p, m0.id, late))) render(true);
  };
  const m = sheet(`${m0.title} kurang ${jam(r.short_min)}`, 620, () => [
    h("div", { class: "muted" }, `Butuh ${jam(need)}. Slot kosong ${dayMonth(x.from)} sampai ${dayMonth(to)} ${r.capacity_min ? "cuma " + jam(r.capacity_min) : "tidak ada"}, dengan ritme ${jam(o.len)} di ${joinDan(DAY_ORDER.filter((k) => o.days.includes(k)).map((k) => HARI[k]))}.`),
    list.length ? h("div", { class: "opts" }, list.map((q, i) => { const [a, b] = text(q); return h("label", { class: "opt" + (sel === i ? " on" : "") }, h("input", { type: "radio", name: "way", checked: sel === i, onchange: () => { sel = i; m.paint(); } }), h("div", {}, h("b", {}, a), h("div", { class: "muted" }, b))); }))
      : h("div", {}, "Belum ada jalan keluar otomatis. Kurangi jamnya, atau tambah hari di Cicil."),
    h("div", { class: "row end" }, h("button", { class: "btn", onclick: () => { UI.modalEl = null; msModal(p, m0, "ms-jam-in"); } }, "Kurangi jamnya"), list.length ? h("button", { class: "btn primary", onclick: go }, "Pakai pilihan ini") : h("button", { class: "btn primary", onclick: () => cicilModal(planId, msId) }, "Buka Cicil"))]);
}

/* ------------------------------------------------------------------ buat & ubah milestone / project */
/** Milestone mundur n hari: tawarkan menggeser yang sesudahnya. Target project tidak ikut berubah. */
function offerShift(p, msId, n) {
  const all = msOf(p.id), rest = all.slice(all.findIndex((m) => m.id === msId) + 1).filter((m) => !m.done_at && m.target);
  if (n <= 0 || !rest.length) return false;
  const over = p.target && rest.filter((m) => Plan.addDays(m.target, n) > p.target).length;
  const m = sheet("Geser milestone sesudahnya juga?", 460, () => [h("div", { class: "muted" }, `Milestone ini mundur ${n} hari. ${rest.length} milestone sesudahnya bisa ikut mundur ${n} hari.`),
    h("div", { class: "shift" }, rest.map((y) => h("div", { class: "row" }, h("span", { class: "grow" }, y.title), h("span", { class: "muted" }, `${dayMonth(y.target)} → ${fmtDate(Plan.addDays(y.target, n))}`)))),
    p.target ? h("div", { class: "muted small" }, `Target project tetap ${fmtDate(p.target)}${over ? `, jadi ${over} milestone akan melewatinya` : ""}.`) : null,
    h("div", { class: "row end" }, h("button", { class: "btn", onclick: () => m.close() }, "Biarkan"), h("button", { class: "btn primary", onclick: () => { m.close(); undoToast(`${rest.length} milestone digeser ${n} hari`, write(rest.map((y) => W("PATCH", "/v1/milestones/" + y.id, { target: Plan.addDays(y.target, n) }, y.title)))); render(true); } }, "Geser juga"))]);
  return true;
}
function msModal(p, m0, focus) {
  let target = m0 ? m0.target : null;
  const name = h("input", { class: "input", id: "ms-name", value: m0 ? m0.title : "", placeholder: "Mis. Prototipe RFID" }), hrs = h("input", { class: "input", id: "ms-jam-in", inputmode: "decimal", value: m0 && m0.estimate_min ? String(m0.estimate_min / 60).replace(".", ",") : "", placeholder: "Mis. 20" });
  const dp = datePicker(target, (v) => { target = v; }, { clear: true, placeholder: "Boleh kosong", label: "Target milestone" });
  const go = () => {
    const title = name.value.trim(), est = hrs.value.trim() ? parseJam(hrs.value) : null;
    if (!title) { toast("Isi nama milestone."); return; } if (hrs.value.trim() && !est) { toast("Total jam berupa angka 1 sampai 1000."); return; }
    m.close(); const all = msOf(p.id);
    if (!m0) { const id = Store.newId("pcm"); UI.ms = id; UI.pane = null; write(W("POST", `/v1/plans/${p.id}/milestones`, { id, title, target, estimate_min: est, position: all.length ? all[all.length - 1].position + 1 : 1 }, title)); render(true); return; }
    const ch = {}; if (title !== m0.title) ch.title = title; if (target !== m0.target) ch.target = target; if (est !== m0.estimate_min) ch.estimate_min = est;
    if (Object.keys(ch).length) write(W("PATCH", "/v1/milestones/" + m0.id, ch, title));
    if (!(ch.target && m0.target && offerShift(p, m0.id, Plan.daysBetween(m0.target, ch.target)))) render(true);
  };
  const m = sheet(m0 ? "Ubah milestone" : "Milestone baru", 420, () => [field("Nama", name), h("div", { class: "field" }, h("span", {}, "Target"), dp), field("Perkiraan total jam, boleh kosong", hrs),
    h("div", { class: "row" }, m0 ? h("button", { class: "btn danger", onclick: () => { m.close(); UI.ms = null; write(W("DELETE", "/v1/milestones/" + m0.id, undefined, m0.title), `Milestone “${m0.title}” dihapus, task-nya tetap ada`); render(true); } }, "Hapus") : null,
      h("span", { class: "grow" }), h("button", { class: "btn", onclick: () => m.close() }, "Batal"), h("button", { class: "btn primary", onclick: go }, m0 ? "Simpan" : "Tambah"))]);
  for (const el of [name, hrs]) el.addEventListener("keydown", (e) => { if (e.key === "Enter") go(); });
  UI.focus = focus || "ms-name"; render(true);
}
/** Pilihan Loop sebagai pil. get() → id terpilih. */
function loopPills(cur, onNew) {
  const el = h("div", { class: "pills", role: "group", "aria-label": "Masuk Loop" }), paint = () => swapKids(el, ...projects().map((l) => pill(l.name, cur === l.id, () => { cur = l.id; paint(); })), pill("+ Loop baru", false, () => onNew((id) => { cur = id; paint(); }), { class: "pill dash" }));
  paint(); return { el, get: () => cur };
}
const loopThen = (sheetEl) => (set) => { projectModal(null, (id) => { set(id); UI.modalEl = sheetEl(); render(true); }); };
function newPlanModal(loopId) {
  if (!planOk()) return;
  let target = null; const rows = [], list = h("div", { class: "np-ms" });
  const name = h("input", { class: "input", id: "np-name", maxlength: 200, placeholder: "Mis. Lab TPS" }), first = h("input", { class: "input", id: "np-first", placeholder: "Mis. Tes baca tag di rak" });
  const loops = loopPills(loopId || (projects().length === 1 ? projects()[0].id : null), loopThen(() => m.el));
  const dates = () => { // tanggal dibagi rata untuk baris yang terisi; yang diubah sendiri tidak disentuh
    const used = rows.filter((r) => r.title.value.trim()), sp = target ? Plan.spread(today(), target, used.length) : [];
    for (const r of rows) { const i = used.indexOf(r); if (!r.own) { r.target = i >= 0 && sp[i] || null; r.dp.set(r.target); } }
  };
  const addRow = () => { const r = { target: null }; r.title = h("input", { class: "input", "aria-label": `Milestone ${rows.length + 1}`, placeholder: rows.length ? "" : "Mis. Desain rak", oninput: dates, onkeydown: (e) => { if (e.key === "Enter") { const n = rows[rows.indexOf(r) + 1] || addRow(); n.title.focus(); } } });
    r.dp = datePicker(null, (v) => { r.target = v; r.own = true; }, { short: true, clear: true, placeholder: "Tanggal", label: `Tanggal milestone ${rows.length + 1}` }); rows.push(r); list.append(h("div", { class: "np-row" }, r.title, r.dp)); return r; };
  for (let i = 0; i < 3; i++) addRow();
  const go = () => {
    const n = name.value.trim(), loop = loops.get(); if (!n) { toast("Isi nama project."); name.focus(); return; } if (!loop) { toast("Pilih Loop-nya dulu."); return; }
    const id = Store.newId("pcp"), ms = rows.filter((r) => r.title.value.trim()).map((r, i) => ({ id: Store.newId("pcm"), title: r.title.value.trim(), target: r.target, position: i + 1 }));
    const ops = [W("POST", "/v1/plans", { id, loop_id: loop, name: n, target, position: Date.now() / 1000, milestones: ms }, n)], step = first.value.trim();
    if (step) { const s = slots(60, 1)[0], t = newTask(step, { kind: "work", project_id: loop, plan_id: id, milestone_id: ms[0] ? ms[0].id : null }); ops.push(t, s ? newBlock(t.b.id, slotDate(s), 60) : null); }
    m.close(); const hnd = write(ops); openPlan(id); const b = step && blocksOf(ops[1].b.id)[0]; if (step) undoToast(b ? `Project dibuat. Langkah pertama ${whenLow(bStart(b))}` : "Project dibuat. Langkah pertama belum dapat jam kosong", hnd);
  };
  name.addEventListener("keydown", (e) => { if (e.key === "Enter") go(); });
  const m = sheet("Project baru", 540, () => [h("div", { class: "np-top" }, field("Nama", name), h("div", { class: "field" }, h("span", {}, "Target, boleh kosong"), datePicker(target, (v) => { target = v; dates(); }, { clear: true, placeholder: "Tanpa target", label: "Target" }))),
    h("div", { class: "field" }, h("span", {}, "Masuk Loop"), loops.el), h("div", { class: "field" }, h("span", {}, "Milestone, boleh diisi nanti"), list, h("button", { class: "linkbtn add", onclick: () => addRow().title.focus() }, "+ Tambah baris")),
    field("Langkah pertama", first), h("div", { class: "row end" }, h("button", { class: "btn", onclick: () => m.close() }, "Batal"), h("button", { class: "btn primary", onclick: go }, "Buat project"))]);
  UI.focus = "np-name"; render(true);
}
function planModal(p) {
  let target = p.target, paused = p.paused_until;
  const name = h("input", { class: "input", id: "pl-name", maxlength: 200, value: p.name }), loops = loopPills(p.loop_id, loopThen(() => m.el));
  const go = () => { const n = name.value.trim(), ch = {}; if (!n) { toast("Isi nama project."); return; } if (n !== p.name) ch.name = n; if (target !== p.target) ch.target = target; if (paused !== p.paused_until) ch.paused_until = paused; if (loops.get() !== p.loop_id) ch.loop_id = loops.get();
    m.close(); if (Object.keys(ch).length) write(W("PATCH", "/v1/plans/" + p.id, ch, n)); render(true); };
  const n = planTasks(p.id).length;
  const m = sheet("Ubah project", 480, () => [field("Nama", name), h("div", { class: "field" }, h("span", {}, "Masuk Loop"), loops.el),
    h("div", { class: "grid2" }, h("div", { class: "field" }, h("span", {}, "Target, boleh kosong"), datePicker(target, (v) => { target = v; }, { clear: true, placeholder: "Tanpa target", label: "Target" })), h("div", { class: "field" }, h("span", {}, "Jeda sampai"), datePicker(paused, (v) => { paused = v; }, { clear: true, placeholder: "Tidak dijeda", label: "Jeda sampai" }))),
    h("div", { class: "row end" }, h("button", { class: "btn", onclick: () => m.close() }, "Batal"), h("button", { class: "btn primary", onclick: go }, "Simpan")),
    h("div", { class: "modal-more" }, h("div", { class: "row" }, h("div", { class: "grow muted small" }, p.done_at ? "Buka lagi: project kembali ke daftar berjalan." : "Selesai: project pindah ke bagian bawah daftar, isinya tetap ada."), h("button", { class: "btn", onclick: () => { m.close(); undoToast(p.done_at ? `“${p.name}” dibuka lagi` : `“${p.name}” selesai`, write(W("PATCH", "/v1/plans/" + p.id, { done: !p.done_at }, p.name))); render(true); } }, p.done_at ? "Buka lagi" : "Tandai selesai")),
      h("div", { class: "row" }, h("div", { class: "grow muted small" }, "Hapus: bisa dikembalikan dari Tempat sampah."), h("button", { class: "btn danger", onclick: () => deleteModal({ name: p.name, kind: "Project", what: n ? `${n} task` : "", keep: `${n} task jadi task lepas di ${(S.projects[p.loop_id] || { name: "Tanpa Loop" }).name}. Milestone dan catatan ikut terhapus.`, wipe: `${n} task, jadwal, milestone, dan catatannya ikut terhapus.`,
        go: (mode) => { UI.view = p.loop_id ? "loop" : "projects"; UI.project = p.loop_id; UI.open = null; write(W("DELETE", `/v1/plans/${p.id}?tasks=${mode}`, undefined, p.name), `Project “${p.name}” dihapus`); } }) }, "Hapus…")))]);
}
/** Pilihan Project & Milestone di panel task. */
function planField(t, patch) {
  const list = Object.values(S.plans).filter((p) => p.loop_id === (t.project_id || null) && (!p.done_at || p.id === t.plan_id)).sort(byPos); if (!list.length) return null;
  const none = (l) => ({ value: "", label: l }), ms = t.plan_id ? msOf(t.plan_id) : [];
  return [h("div", { class: "field" }, h("span", {}, "Project"), dropdown([none("Task lepas"), ...list.map((p) => ({ value: p.id, label: p.name, color: planColor(p) }))], t.plan_id || "", (v) => { const c = v && planInfo(S.plans[v]).cur; patch({ plan_id: v || null, milestone_id: c ? c.m.id : null }); }, "Project")),
    ms.length ? h("div", { class: "field" }, h("span", {}, "Milestone"), dropdown([none("Tanpa milestone"), ...ms.map((m) => ({ value: m.id, label: m.title }))], t.milestone_id || "", (v) => patch({ plan_id: t.plan_id, milestone_id: v || null }), "Milestone")) : null];
}

/* ------------------------------------------------------------------ Catatan, keputusan, link */
const FOLDER = /^([a-z]:[\\/]|\\\\[^\\]|\/)/i;
const webUrl = (s) => { try { const u = new URL(s); return ["http:", "https:"].includes(u.protocol) ? u : null; } catch { return null; } };
/** "Repo https://github.com/x" atau alamat saja → { url, body }. */
function findLink(text) {
  const s = text.trim(); if (FOLDER.test(s) && !s.includes("\n")) return { url: s, body: "" };
  const m = /^(.*?)[\s:–-]*(https?:\/\/\S+)$/i.exec(s);
  return m && webUrl(m[2]) && m[1].length <= 80 && !m[1].includes("\n") ? { url: m[2], body: m[1].trim() } : null;
}
const planNotes = (id) => Object.values(S.notes).filter((n) => n.plan_id === id).sort((a, b) => b.created_at - a.created_at);
async function openLink(n) {
  if (webUrl(n.url)) { if (TAURI) TAURI.invoke("open_link", { url: webUrl(n.url).href }).catch((e) => toast(String(e))); else window.open(webUrl(n.url).href, "_blank", "noopener"); return; }
  toast((await copyText(n.url)) ? "Alamat folder disalin. Tempel di File Explorer." : n.url);
}
function linkPanel(p) {
  const list = planNotes(p.id).filter((n) => n.kind === "link").reverse();
  return [h("div", {}, h("h2", {}, "Link"), h("div", { class: "panel-sub" }, "Dibuka sekali klik")),
    h("div", { class: "links" }, list.map((n) => { const u = webUrl(n.url), host = u ? u.hostname.replace(/^www\./, "") : n.url.split(/[\\/]/).filter(Boolean).pop() || n.url;
      return h("div", { class: "link-row" }, h("button", { class: "link-b grow", title: n.url, onclick: () => openLink(n) }, icon(!u ? "folder" : /github|gitlab|bitbucket/.test(u.hostname) || !/docs|drive|claude|notion/.test(u.hostname) ? "link" : "doc"), h("span", { class: "grow" }, h("b", { class: "ellip" }, n.body || host), h("small", { class: "ellip" }, !u ? "Di laptop, klik untuk salin alamatnya" : n.body ? host : u.pathname))), unsentTag(n.id),
        h("button", { class: "x", "aria-label": `Hapus link ${n.body || host}`, onclick: () => delNote(n) }, GL.x)); }), list.length ? null : h("div", { class: "muted" }, "Belum ada link.")),
    h("button", { class: "btn", onclick: () => linkModal(p) }, "Tambah link")];
}
function linkModal(p) {
  const url = h("input", { class: "input", id: "ln-url", maxlength: 2000, placeholder: "https://… atau C:\\Folder" }), body = h("input", { class: "input", placeholder: "Mis. Repo Digital TPS" });
  const go = () => { const u = url.value.trim(); if (!webUrl(u) && !FOLDER.test(u)) { toast("Isi alamat https:// atau folder, mis. D:\\Lab TPS"); return; } m.close(); write(W("POST", `/v1/plans/${p.id}/notes`, { id: Store.newId("pcn"), body: body.value.trim(), kind: "link", url: u }, body.value.trim() || u)); render(true); };
  const m = sheet("Tambah link", 440, () => [field("Alamat", url), field("Nama, boleh kosong", body), h("div", { class: "row end" }, h("button", { class: "btn", onclick: () => m.close() }, "Batal"), h("button", { class: "btn primary", onclick: go }, "Simpan"))]);
  for (const e of [url, body]) e.addEventListener("keydown", (ev) => { if (ev.key === "Enter") go(); });
  UI.focus = "ln-url"; render(true);
}
const delNote = (n) => { write(W("DELETE", "/v1/notes/" + n.id, undefined, n.body || n.url), n.kind === "link" ? "Link dihapus" : n.kind === "decision" ? "Keputusan dihapus" : "Catatan dihapus"); render(true); };
function notesTab(p) {
  const d = UI.draft && UI.draft.plan === p.id ? UI.draft : (UI.draft = { plan: p.id, body: "", reason: "", dec: false, edit: null, old: null });
  const act1 = d.edit && S.notes[d.edit], old = d.old && S.notes[d.old], text = h("textarea", { class: "input tall note-in", id: "note-in", rows: "1", maxlength: null, "aria-label": "Catatan baru", placeholder: "Tulis catatan atau tempel link", oninput: (e) => { d.body = e.target.value; grow(e.target); }, onkeydown: (e) => { if (e.key === "Enter" && !e.shiftKey) { e.preventDefault(); go(); } } }, d.body);
  const go = () => {
    const body = d.body.trim(), reason = d.dec ? d.reason.trim() : ""; if (!body) { toast("Tulis dulu catatannya."); return; } if (body.length > 10_000) { toast("Catatan terlalu panjang, maksimal 10.000 karakter. Bagi jadi dua."); return; }
    const kind = d.dec ? "decision" : "note", link = !d.dec && !act1 && findLink(body), id = Store.newId("pcn");
    UI.draft = null; UI.focus = "note-in";
    if (act1) write(W("PATCH", "/v1/notes/" + act1.id, { body, kind, reason }, body));
    else if (link) { write(W("POST", `/v1/plans/${p.id}/notes`, { id, body: link.body, kind: "link", url: link.url }, link.body || link.url)); toast("Link disimpan di daftar kanan."); }
    else write([W("POST", `/v1/plans/${p.id}/notes`, { id, body, kind, reason }, body), old ? W("PATCH", "/v1/notes/" + old.id, { superseded_by: id }, old.body) : null]);
    render(true);
  };
  const list = planNotes(p.id).filter((n) => n.kind !== "link" && (UI.onlyDec ? n.kind === "decision" : true));
  const start = (o) => { UI.draft = { plan: p.id, body: "", reason: "", dec: false, edit: null, old: null, ...o }; UI.focus = "note-in"; render(true); };
  return [h("section", { class: "note-box" }, old || act1 ? h("div", { class: "row small muted" }, h("span", { class: "grow ellip" }, old ? `Mengganti: ${old.body}` : "Mengubah catatan"), h("button", { class: "linkbtn", onclick: () => start({}) }, "Batal")) : null, text,
    d.dec ? h("input", { class: "input", value: d.reason, placeholder: "Alasannya, boleh kosong", maxlength: 10_000, "aria-label": "Alasan keputusan", oninput: (e) => { d.reason = e.target.value; }, onkeydown: (e) => { if (e.key === "Enter") go(); } }) : null,
    h("div", { class: "row" }, h("label", { class: "row dec grow" }, h("input", { type: "checkbox", checked: d.dec, disabled: !!old, onchange: (e) => { d.dec = e.target.checked; render(true); } }), "Ini keputusan"), h("button", { class: "btn primary", onclick: go }, "Simpan"))),
  h("div", { class: "pills" }, pill("Semua", !UI.onlyDec, () => { UI.onlyDec = false; render(true); }), pill("Keputusan", !!UI.onlyDec, () => { UI.onlyDec = true; render(true); })),
  list.map((n) => { const nw = n.superseded_by && S.notes[n.superseded_by], dec = n.kind === "decision";
    return h("article", { class: "note" + (nw ? " old" : "") }, h("div", { class: "note-h" }, h("span", {}, fmtDate(isoDate(new Date(n.created_at)))), dec ? h("b", {}, "Keputusan") : null, unsentTag(n.id), h("span", { class: "grow" }),
      dec && !nw ? h("button", { class: "linkbtn", onclick: () => start({ dec: true, old: n.id }) }, "Ganti") : null, nw ? null : h("button", { class: "linkbtn", onclick: () => start({ body: n.body, reason: n.reason, dec, edit: n.id }) }, "Ubah"), h("button", { class: "linkbtn", onclick: () => delNote(n) }, "Hapus")),
    h("div", { class: "note-t" + (dec ? " dec" : "") }, n.body), n.reason ? h("div", { class: "muted" }, `Alasan: ${n.reason}`) : null, nw ? h("div", { class: "note-new" }, `Diganti ${dayMonth(isoDate(new Date(nw.created_at)))}: ${nw.body}`) : null); }),
  list.length ? null : h("div", { class: "muted" }, UI.onlyDec ? "Belum ada keputusan yang dicatat." : "Belum ada catatan.")];
}
const grow = (el) => { el.style.height = "auto"; el.style.height = Math.min(240, el.scrollHeight + 2) + "px"; };

/* ------------------------------------------------------------------ Perlu perhatian, fokus, cari (aturannya di today.js) */
/** Satu baris: ikon, isi yang bisa diklik, lalu tombol aksi. */
const attnRow = (cls, ic, title, sub, open, ...btns) => h("div", { class: "attn-row " + cls, tabindex: "0", onclick: open }, h("span", { class: "attn-ic" }, icon(ic)),
  h("div", { class: "grow" }, h("b", {}, title), h("div", { class: "muted" }, sub)), btns);
function attentionItem({ kind, id }, cls) {
  const stop = (fn) => (e) => { e.stopPropagation(); fn(); }, t = S.tasks[id], open = () => { UI.open = id; render(true); };
  const btn = (c, label, fn) => h("button", { class: c, onclick: stop(fn) }, label);
  if (kind === "stale") {
    const x = staleList().find((y) => y.task.id === id), b = x.block;
    return attnRow("stale", "hour", `“${t.title}” sudah?`, `Jadwalnya ${fmtWhen(bStart(b))}–${hm(bEnd(b))}`, open, unsentTag(id), btn(cls(), `${GL.ok} Sudah`, () => markDone(t)), btn("btn", "Geser", () => moveModal(t, b)));
  }
  if (kind === "chase") {
    if (UI.chaseOpen === id) return chaseCard(t, cls());
    return attnRow("ask", "chat", Stale.chaseTitle(t), `Menunggu ${t.waiting_for || "balasan"}${t.waiting_since ? ` sejak ${fmtDate(t.waiting_since)}` : ""}`, open, unsentTag(id),
      btn(cls(), "Tagih", () => { UI.chaseOpen = id; UI.focus = "msg-" + id; render(true); }), btn("btn", "Sudah", () => gotReply(t)));
  }
  if (kind === "late") {
    const nb = nextBlock(id), p = S.projects[t.project_id];
    return attnRow("late", "warn", t.title, [`Deadline ${Prio.dueText(t, [])}`, nb ? `dijadwalkan ${whenLow(bStart(nb))}` : p && p.name].filter(Boolean).join(", "), open, unsentTag(id),
      nb ? null : btn(cls(), "Jadwalkan", () => whenModal(t)), btn("btn", "Selesai", () => markDone(t)));
  }
  const p = S.plans[id], info = planInfo(p), r = info.health.reasons[0], x = r && reasonText(p, info, r), go = () => openPlan(id);
  return attnRow("plan", "folder", p.name, x ? x.t : HEALTH[kind][0], go, x ? btn(cls(), x.b, x.go) : btn("btn", "Buka", go));
}
function attentionBox(items, cls) {
  if (!items.length) return null;
  const all = items.length > Today.MAX && (UI.attnAll || items.slice(Today.MAX).some((x) => x.kind === "chase" && x.id === UI.chaseOpen)), l = all ? items : items.slice(0, Today.MAX);
  return h("section", { class: "attn" }, h("div", { class: "attn-h" }, h("h2", {}, "Perlu perhatian"), h("span", { class: "muted" }, items.length > l.length ? `${l.length} dari ${items.length}` : `${items.length} hal`)),
    l.map((x) => attentionItem(x, cls)),
    items.length > Today.MAX ? h("button", { class: "linkbtn attn-more", onclick: () => { UI.attnAll = !all; if (all) UI.chaseOpen = null; render(true); } }, all ? "Tampilkan 3 saja" : `Lihat ${items.length - Today.MAX} lagi`) : null);
}
/** Mulai fokus: sesi Kerja yang sedang berjalan langsung dipakai; selain itu boleh pilih task atau Fokus umum. */
function pomoPick() {
  const now = Date.now() / 1000, l = tasks().filter((t) => !archived(t)), run = Today.running(l, allBlocks(), now);
  if (run) return pomoStart(S.tasks[run]);
  const ids = Today.focusPicks(l, allBlocks(), now, addDays(dayStart(new Date()), 1).getTime() / 1000);
  if (!ids.length) return pomoStart(null);
  const row = (t) => h("button", { class: "pick-row", onclick: () => { UI.modalEl = null; pomoStart(t); render(true); } }, t ? dot((S.projects[t.project_id] || {}).color || "#D97757") : icon("play"),
    h("span", { class: "grow ellip" }, t ? t.title : "Fokus umum"), h("span", { class: "muted" }, t ? (S.projects[t.project_id] || {}).name || "" : "tanpa task"));
  sheet(`Fokus ${UI.pomo.config.focus_min} menit`, 420, () => h("div", { class: "picks" }, ids.map((id) => row(S.tasks[id])), row(null)), "Mulai fokus");
}
/** Ctrl+K: cari Loop, Project, milestone, task, dan catatan dari salinan lokal, jadi jalan juga tanpa internet. */
const FIND = { loop: "Loop", plan: "Project", ms: "Milestone", task: "Task", note: "Catatan" };
function searchRows() {
  const nm = (o) => (o ? o.name : ""), rows = [], add = (kind, id, title, more, done, sub, go) => rows.push({ kind, id, title, more, done, sub, go });
  for (const p of Object.values(S.projects)) add("loop", p.id, p.name, "", !!p.archived, p.archived ? "Diarsipkan" : "", () => (p.archived ? archiveModal() : openLoop(p.id)));
  for (const p of allPlans()) add("plan", p.id, p.name, nm(S.projects[p.loop_id]), !!p.done_at, nm(S.projects[p.loop_id]), () => openPlan(p.id));
  for (const m of Object.values(S.milestones)) { const p = S.plans[m.plan_id]; if (p && !loopGone(p)) add("ms", m.id, m.title, p.name, !!m.done_at, p.name, () => openPlan(p.id, m.id)); }
  for (const t of tasks().filter((x) => !archived(x)).sort((a, b) => (b.created_at || 0) - (a.created_at || 0))) { const p = S.projects[t.project_id], pl = S.plans[t.plan_id];
    add("task", t.id, t.title, [nm(p), nm(pl), t.notes].join(" "), t.status === "done", [nm(pl) || nm(p), t.status === "done" ? "selesai" : t.due ? Prio.dueText(t, []) : ""].filter(Boolean).join(", "), () => { UI.open = t.id; render(true); }); }
  for (const n of Object.values(S.notes).sort((a, b) => b.created_at - a.created_at)) { const p = S.plans[n.plan_id]; if (p && !loopGone(p)) add("note", n.id, (n.body.split("\n")[0] || n.url || "").slice(0, 160), [n.body, n.reason, n.url, p.name].join(" "), !!n.superseded_by, p.name, () => { openPlan(p.id); UI.tab = "notes"; UI.onlyDec = false; render(true); }); }
  return rows;
}
function searchModal() {
  if (UI.modalEl && UI.modalEl.querySelector("#find")) return;
  const rows = searchRows(), box = h("div", { class: "find-list", role: "listbox", id: "find-list" }); let hit = [], at = 0;
  const pick = (r) => { UI.modalEl = null; r.go(); render(true); };
  const paint = () => {
    const q = inp.value.trim(), kids = [], found = Today.search(rows, q); hit = []; at = Math.max(0, at);
    for (const k of Object.keys(FIND)) { const l = found.filter((r) => r.kind === k); if (!l.length) continue; kids.push(h("div", { class: "find-h" }, FIND[k]));
      for (const r of l) { const i = hit.push(r) - 1; kids.push(h("button", { class: "find-row" + (r.done ? " done" : ""), role: "option", id: "find-" + i, tabindex: "-1", onclick: () => pick(r) }, h("span", { class: "grow ellip" }, r.title), h("span", { class: "muted ellip" }, r.sub))); } }
    swapKids(box, ...(q && !hit.length ? [h("div", { class: "muted find-no" }, "Tidak ketemu. Coba kata lain.")] : kids)); at = Math.min(at, Math.max(0, hit.length - 1)); mark();
  };
  const mark = () => { box.querySelectorAll(".find-row").forEach((e, i) => { e.classList.toggle("on", i === at); e.setAttribute("aria-selected", i === at ? "true" : "false"); if (i === at) e.scrollIntoView({ block: "nearest" }); }); inp.setAttribute("aria-activedescendant", hit.length ? "find-" + at : ""); };
  const inp = h("input", { class: "input tall", id: "find", placeholder: "Cari task, project, catatan…", "aria-label": "Cari", role: "combobox", "aria-controls": "find-list", "aria-expanded": "true", autocomplete: "off", oninput: () => { at = 0; paint(); },
    onkeydown: (e) => { if (e.key === "ArrowDown" || e.key === "ArrowUp") { e.preventDefault(); if (hit.length) { at = (at + (e.key === "ArrowDown" ? 1 : hit.length - 1)) % hit.length; mark(); } } else if (e.key === "Enter" && hit[at]) { e.preventDefault(); pick(hit[at]); } } });
  const m = h("div", { class: "modal find", role: "dialog", tabindex: "-1", "aria-label": "Cari" }, inp, box), scrim = h("div", { class: "scrim top", onmousedown: (e) => { if (e.target === scrim) { UI.modalEl = null; render(true); } } }, m);
  const dq = [...document.querySelectorAll("input.quick")].find((e) => e.id && e.value); UI.draftQuick = dq ? { id: dq.id, value: dq.value, at: quickAt() } : null;
  UI.modalEl = scrim; UI.focus = "find"; paint(); render(true);
}

/* ------------------------------------------------------------------ Today */
function todayView() {
  const now = new Date(), d0 = dayStart(now), d1 = addDays(d0, 1), day = today();
  const items = Object.values(S.blocks).filter((b) => bStart(b) < d1 && bEnd(b) > d0 && !Stale.isWaiting(S.tasks[b.task_id])).sort((a, b) => a.start_ts - b.start_ts);
  const open = tasks().filter((t) => t.status !== "done" && t.due && !archived(t) && !Stale.isWaiting(t));
  const chases = Stale.chases(S, now.getTime()), stale = staleList(), cls = onePrimary(false), rows = [];
  const rv = reviewCard(cls), all = tasks().filter((t) => !archived(t) && !Repeat.later(t, day)), blocks = Object.values(S.blocks);
  const { items: need, loose } = Today.attention({ tasks: all, blocks, today: day, now: now.getTime() / 1000, stale: stale.map((x) => x.task.id), chase: chases.map((t) => t.id),
    plans: rv ? [] : allPlans().map((p) => ({ id: p.id, state: planInfo(p).health.state })), urgent: (t) => Prio.isUrgent(t, blocks, now) }); // saat ada Tinjauan, project dibahas di sana
  const cards = [attentionBox(need, cls), rv], looseNow = UI.looseAll ? loose : loose.slice(0, Today.MAX);
  let nowShown = false;
  for (const b of items) {
    if (!nowShown && bStart(b) > now) { rows.push(h("div", { class: "now" }, `Sekarang ${hm(now)}`)); nowShown = true; }
    const t = S.tasks[b.task_id], p = t && S.projects[t.project_id], plan = t && S.plans[t.plan_id], ms = t && S.milestones[t.milestone_id], done = t && t.status === "done", past = bEnd(b) <= now;
    const cl = past || done ? [] : clashes(b.start_ts, b.end_ts, b.id), ring = done || past ? null : b.ring ? (b.ring_lead_min === 10 ? null : `dering ${hm(new Date(b.start_ts * 1000 - b.ring_lead_min * 60e3))}`) : "tanpa dering";
    const act = t && !done && !stale.some((x) => x.task.id === t.id);
    rows.push(h("div", { class: "tl-row" + (past || done ? " past" : ""), tabindex: "0", onclick: () => { if (t) { UI.open = t.id; render(true); } } },
      h("div", { class: "tl-time" }, h("b", {}, hm(bStart(b))), h("span", { class: "muted" }, hm(bEnd(b)))), dot(p ? p.color : "#D97757"),
      h("div", { class: "grow" }, h("div", { class: "tl-t" + (done ? " strike" : "") }, t ? t.title : b.title || "Blok waktu", repIcon(t)),
        h("div", { class: "muted" }, [plan ? plan.name : p && p.name, plan && ms && ms.title, ring].filter(Boolean).join(", ")),
        cl.length ? h("div", { class: "clash-note" }, `${GL.warn} ` + clashText(cl)) : null),
      unsentTag(t ? t.id : b.id),
      act ? btnIcon(cls(), "check", "Selesai", (e) => { e.stopPropagation(); markDone(t); }) : done ? h("span", { class: "muted" }, "Selesai") : null,
      act && !past && Stale.isWork(t) ? h("button", { class: "btn", onclick: (e) => { e.stopPropagation(); pomoStart(t); } }, "Mulai fokus") : null));
  }
  if (items.length && !nowShown) rows.push(h("div", { class: "now" }, `Sekarang ${hm(now)}`));
  const soon = items.filter((b) => bEnd(b) > now && !(S.tasks[b.task_id] || {}).done_at), rings = soon.filter((b) => b.ring);
  const foot = UI.chaseOpen && chases.some((t) => t.id === UI.chaseOpen) ? "Pesan bisa diedit sebelum disalin. Timeloo tidak mengirimnya sendiri." : UI.net ? "Alarm tetap berbunyi walau tanpa internet." : rings.length && rings.every((b) => b.ring_lead_min === 10) ? "Berdering 10 menit sebelum mulai, di HP dan PC." : null;
  const dueToday = open.filter((t) => t.due === day && !loose.includes(t.id) && !stale.some((x) => x.task.id === t.id));
  const sec = (title, l) => (l.length ? h("section", { class: "lsec" }, h("div", { class: "lsec-h" }, h("h2", {}, title)), h("div", { class: "lcard" }, l.map((t) => h("div", { class: "lrow", tabindex: "0", onclick: () => { UI.open = t.id; render(true); } }, circle(t), h("span", { class: "grow lrow-t" }, t.title, repIcon(t)), unsentTag(t.id), h("span", { class: "lrow-d " + (t.due < day ? "red" : "muted") }, fmtDate(t.due)))))) : null);
  return h("div", { class: "today" }, h("div", { class: "head" }, h("h1", {}, `${HARI_L[now.getDay()]}, ${now.getDate()} ${BULAN_L[now.getMonth()]}`)), cards,
    items.length ? h("div", { class: "muted tl-sum" }, `${COUNT[items.length] || items.length} sesi hari ini.`) : null,
    h("div", { class: "tl" }, rows.length ? rows : h("div", { class: "empty" }, "Belum ada jadwal hari ini. Buka Calendar dan tarik task ke jam kosong.")),
    foot ? h("div", { class: "muted tl-foot" }, foot) : null, loose.length ? h("section", { class: "lsec" }, h("div", { class: "lsec-h" }, h("h2", {}, "Penting, belum dijadwalkan"), h("span", { class: "muted" }, `${loose.length} task`)),
      h("div", { class: "lcard" }, looseNow.map((id) => { const t = S.tasks[id], p = S.plans[t.plan_id] || S.projects[t.project_id];
        return h("div", { class: "lrow", tabindex: "0", onclick: () => { UI.open = id; render(true); } }, circle(t), h("div", { class: "grow" }, h("div", { class: "lrow-t" }, t.title, repIcon(t)), h("div", { class: "muted" }, [p && p.name, t.due && `deadline ${Prio.dueText(t, blocks, now)}`, t.estimate_min && jam(t.estimate_min)].filter(Boolean).join(", "))),
          unsentTag(id), h("button", { class: cls(), onclick: (e) => { e.stopPropagation(); whenModal(t); } }, "Jadwalkan")); })),
      loose.length > Today.MAX ? h("button", { class: "linkbtn attn-more", onclick: () => { UI.looseAll = !UI.looseAll; render(true); } }, UI.looseAll ? "Tampilkan 3 saja" : `Lihat ${loose.length - Today.MAX} lagi`) : null) : null,
    sec("Deadline hari ini", dueToday));
}

/* ------------------------------------------------------------------ Tinjauan mingguan: Minggu 18.00 sampai Senin malam */
const needReview = () => allPlans().filter((p) => ["macet", "cek"].includes(planInfo(p).health.state));
const reviewWeek = (d = new Date()) => (d.getDay() === 0 && d.getHours() >= 18 ? isoDate(d) : d.getDay() === 1 ? isoDate(addDays(d, -1)) : null);
function reviewCard(cls) {
  const wk = reviewWeek(); if (!wk || localStorage.getItem("reviewDone") === wk) return null;
  const n = needReview().length, w = weekStats(wk); if (!n && !w.done && !w.focus_min) return null;
  return h("section", { class: "next" }, h("div", { class: "grow" }, h("div", { class: "next-l" }, "Tinjauan minggu ini"), h("div", { class: "next-t" }, n ? `${n} project butuh keputusan` : `${w.done} task selesai, ${jam(w.focus_min)} fokus`), h("div", { class: "next-s" }, n ? "Mulai dari angka minggu ini, lalu satu project satu kartu." : "Tidak ada project yang butuh keputusan.")),
    h("button", { class: cls(), onclick: () => { UI.review = { ids: needReview().map((p) => p.id), i: -1, wk }; UI.view = "review"; render(true); } }, n ? "Mulai" : "Lihat"), h("button", { class: "btn", onclick: () => { localStorage.setItem("reviewDone", wk); render(true); } }, "Lewati"));
}
function reviewView() {
  const r = UI.review || (UI.review = { ids: needReview().map((p) => p.id), i: -1, wk: reviewWeek() });
  const fin = () => { if (r.wk) localStorage.setItem("reviewDone", r.wk); UI.review = null; UI.view = "today"; render(true); }, bar = () => h("div", { class: "rv-bar" }, [null, ...r.ids].map((_, i) => h("i", { class: i <= r.i + 1 ? "on" : "" })));
  if (r.i < 0) { // langkah pertama: angka minggu ini
    const sun = r.wk || Plan.addDays(isoDate(mondayOf(new Date())), 6), w = weekStats(sun), last = !r.ids.length;
    return h("div", { class: "review" }, h("div", { class: "muted" }, `Tinjauan minggu ini, ${dayMonth(Plan.addDays(sun, -6))} sampai ${dayMonth(sun)}`), bar(),
      h("section", { class: "rv-card" }, h("h1", {}, "Minggu ini"), weekCard(w), h("div", { class: "rv-foot" }, h("button", { class: "btn primary", onclick: () => { if (last) return fin(); r.i = 0; render(true); } }, last ? "Selesai" : "Lanjut"), last ? null : h("span", { class: "muted rv-more" }, `Berikutnya ${r.ids.length} project yang butuh keputusan`))));
  }
  while (r.i < r.ids.length && !S.plans[r.ids[r.i]]) r.i++;
  if (r.i >= r.ids.length) return h("div", {}, h("div", { class: "head" }, h("h1", {}, "Tinjauan selesai")), h("div", { class: "muted" }, "Semua project yang butuh keputusan sudah dilihat."), h("div", { class: "row", style: { marginTop: "18px" } }, h("button", { class: "btn primary", onclick: fin }, "Kembali ke Today")));
  const p = S.plans[r.ids[r.i]], info = planInfo(p), rs = info.health.reasons, stuck = rs.find((x) => x.code === "stuck"), nx = () => { r.i++; r.w = r.t = null; render(true); };
  const now = new Date(), first = new Date(now.getFullYear(), now.getMonth() + 1, 1), waits = allPlans().filter((x) => planInfo(x).health.state === "tunggu").map((x) => x.name);
  const cls = onePrimary(false), kids = [];
  if (stuck) {
    r.w = r.w || whenPicker(60); r.t = r.t || h("input", { class: "input tall", id: "rv-step", placeholder: "Mis. ringkas 2 paper HAR", "aria-label": "Satu hal kecil" });
    kids.push(h("div", { class: "rv-why" }, `Sudah ${stuck.days} hari tanpa langkah berikutnya.`), field("Satu hal kecil yang bisa dikerjakan minggu depan", r.t), r.w.el);
  }
  for (const x of rs) if (x !== stuck) { const y = reasonText(p, info, x); kids.push(h("div", { class: "reason" }, h("b", {}, y.t), h("span", {}, y.d), h("button", { class: stuck ? "btn" : cls(), onclick: y.go }, y.b))); }
  if (!rs.length) kids.push(h("div", { class: "cc-ok" }, icon("check"), "Sudah aman sekarang."));
  const go = () => { const v = r.t.value.trim(), at = v && r.w.value(); if (!v) { toast("Tulis satu hal kecil dulu."); r.t.focus(); return; } if (!at) return; const t = newTask(v, { kind: "work", project_id: p.loop_id, plan_id: p.id, milestone_id: info.cur ? info.cur.m.id : null }); write([t, newBlock(t.b.id, at, 60)]); toast(`Dijadwalkan ${whenLow(at)}.`); nx(); };
  return h("div", { class: "review" }, h("div", { class: "muted" }, `Tinjauan minggu ini, project ${r.i + 1} dari ${r.ids.length}`), bar(),
    h("section", { class: "rv-card" }, h("div", { class: "row" }, dot(planColor(p)), h("h1", { class: "grow" }, p.name), healthChip(info.health.state)), kids,
      h("div", { class: "rv-foot" }, stuck ? h("button", { class: cls(), onclick: go }, "Jadwalkan") : rs.length ? null : h("button", { class: cls(), onclick: nx }, "Lanjut"),
        h("button", { class: "btn", onclick: () => { undoToast(`“${p.name}” dijeda sampai ${fmtDate(isoDate(first))}`, write(W("PATCH", "/v1/plans/" + p.id, { paused_until: isoDate(first) }, p.name))); nx(); } }, `Jeda dulu sampai ${BULAN_L[first.getMonth()]}`), h("button", { class: "btn ghost", onclick: nx }, rs.length && !stuck ? "Lanjut" : "Lewati"))),
    h("div", { class: "muted rv-note" }, `${waits.length ? `${joinDan(waits)} sedang menunggu, jadi tidak ditampilkan. ` : ""}Jeda berarti project disimpan tanpa ditagih sampai tanggalnya.`));
}
