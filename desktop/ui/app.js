"use strict";
/* Timeloo untuk PC — satu halaman, tanpa framework.
   Data datang dari server (api.tegariman.my.id) lewat /v1/sync dan disimpan di localStorage. */

const DEFAULT_SERVER = "https://api.tegariman.my.id";
const HOUR_PX = 44, DAY_START = 0, DAY_END = 24; // grid 24 jam, bisa di-scroll
const COLORS = ["#D97757", "#6A9BCC", "#55803A", "#B5452E", "#8B6CC1", "#C9A227", "#7A776C"];
const PRIO = IMPORTANCE; // dari priority.js (kolom priority = Kepentingan)
const STATUS = [["todo", "Belum"], ["doing", "Sedang jalan"], ["done", "Selesai"]];
const HARI = ["Min", "Sen", "Sel", "Rab", "Kam", "Jum", "Sab"];
const HARI_L = ["Minggu", "Senin", "Selasa", "Rabu", "Kamis", "Jumat", "Sabtu"];
const BULAN = ["Jan", "Feb", "Mar", "Apr", "Mei", "Jun", "Jul", "Agu", "Sep", "Okt", "Nov", "Des"];
const BULAN_L = ["Januari", "Februari", "Maret", "April", "Mei", "Juni", "Juli", "Agustus", "September", "Oktober", "November", "Desember"];
const DATA_SCHEMA = 6, KEY = "pengingat", Q_KEY = "pengingat.q"; // 6 = antrean tunggal (store.js) + project/milestone/catatan (server 0.9)
const blank = (o) => Object.assign({ schema: DATA_SCHEMA, server: DEFAULT_SERVER, token: "", user: "", rev: 0, q: [], base: {} }, Object.fromEntries(Store.TABLES.map((k) => [k, {}])), o);
let S = loadState();
const UI = { pmode: localStorage.getItem("pmode") || "board", pa: localStorage.getItem("pa") || "ic", view: "projects", project: null, plan: null, tab: "plan", ms: null, pane: null, net: null, tmode: localStorage.getItem("tmode"), open: null, week: mondayOf(new Date()), lastSync: null,
  focus: null, pending: false, modalEl: null };

function safeParse(s) { try { return JSON.parse(s) || {}; } catch { return {}; } }
function loadState() {
  const raw = safeParse(localStorage.getItem(KEY)), q = safeParse(localStorage.getItem(Q_KEY));
  const s = raw.schema >= 5 ? blank(raw) : blank({ server: raw.server || DEFAULT_SERVER, user: raw.user || "", token: raw.token || "", dlQueue: raw.dlQueue, focusQueue: raw.focusQueue });
  s.q = Array.isArray(q) ? q : []; // antrean punya kunci sendiri dan selalu disimpan lebih dulu
  if (s.schema !== DATA_SCHEMA) { s.schema = DATA_SCHEMA; s.rev = 0; } // data lama tetap dipakai (alarm!) sampai unduhan lengkap berikutnya
  Store.migrate(s); for (const o of s.q) delete o.old;
  Store.rebase(s);
  return s;
}
/** Kalau penyimpanan penuh, antrean didahulukan dan salinan data dipangkas (diunduh lagi dari server). */
function save() {
  const { q, ...snap } = S, put = (k, v) => { try { localStorage.setItem(k, JSON.stringify(v)); return true; } catch { return false; } };
  const okQ = put(Q_KEY, q), okS = put(KEY, snap); UI.full = false;
  if (okQ && okS) return;
  const pick = (o, f) => Object.fromEntries(Object.entries(o).filter(([, r]) => f(r))), now = Date.now() / 1000;
  const slim = blank({ ...snap, rev: 0, subtasks: {}, focus: {}, hydration: {}, notes: {}, tasks: pick(S.tasks, (r) => r.status !== "done"), blocks: pick(S.blocks, (r) => r.end_ts > now - 86400) }); delete slim.q;
  put(KEY, slim);
  UI.full = !put(Q_KEY, q);
}

/* ------------------------------------------------------------------ util DOM */
function h(tag, attrs, ...kids) {
  const el = document.createElement(tag), max = { input: 300, textarea: 10_000 }[tag];
  if (max && !("maxlength" in (attrs || {}))) el.maxLength = max; // batas server: yang lebih panjang ditolak dan isinya hilang
  for (const [k, v] of Object.entries(attrs || {})) {
    if (v == null || v === false) continue;
    if (k.startsWith("on")) el.addEventListener(k.slice(2).toLowerCase(), v);
    else if (k === "class") el.className = v;
    else if (k === "style" && typeof v === "object") Object.assign(el.style, v);
    else if (k === "value") el.value = v;
    else if (k === "checked") el.checked = !!v;
    else if (k === "svg") el.innerHTML = v; // hanya untuk ikon statis di file ini
    else el.setAttribute(k, v === true ? "" : v);
  }
  for (const c of kids.flat(9)) {
    if (c == null || c === false) continue;
    el.append(...(c instanceof Node ? [c] : glyphs(c)));
  }
  return el;
}
/** Ganti isi el tanpa menghilangkan fokus keyboard dari tombol di posisi yang sama. */
const FOCUSABLE = "button, input, textarea, select, [tabindex='0']";
function swapKids(el, ...kids) {
  const i = [...el.querySelectorAll(FOCUSABLE)].indexOf(document.activeElement);
  el.replaceChildren(...kids);
  if (i >= 0) el.querySelectorAll(FOCUSABLE)[i]?.focus();
}
const ICON = {
  search: '<svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><circle cx="11" cy="11" r="7"/><path d="m20 20-3.8-3.8"/></svg>',
  mic: '<svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><rect x="9" y="3" width="6" height="11" rx="3"/><path d="M5 11a7 7 0 0 0 14 0M12 18v3"/></svg>',
  chat: '<svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M21 12a8 8 0 0 1-8 8H4l2.2-3.1A8 8 0 1 1 21 12z"/></svg>',
  bell: '<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="#FFF5EA" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M6 8a6 6 0 0 1 12 0c0 7 3 9 3 9H3s3-2 3-9"/><path d="M10.3 21a1.94 1.94 0 0 0 3.4 0"/></svg>',
  today: '<svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><circle cx="12" cy="12" r="9"/><polyline points="12 7 12 12 15 14"/></svg>',
  projects: '<svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><rect x="3" y="4" width="5" height="16" rx="1.5"/><rect x="10" y="4" width="5" height="11" rx="1.5"/><rect x="17" y="4" width="4" height="7" rx="1.5"/></svg>',
  calendar: '<svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><rect x="3" y="5" width="18" height="16" rx="2"/><path d="M3 10h18M8 3v4M16 3v4"/></svg>',
  goals: '<svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><circle cx="12" cy="12" r="9"/><circle cx="12" cy="12" r="5"/><circle cx="12" cy="12" r="1"/></svg>',
  insights: '<svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M4 20V10M10 20V4M16 20v-7M22 20H2"/></svg>',
  daily: '<svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M12 3c3 4 6 7 6 11a6 6 0 0 1-12 0c0-4 3-7 6-11z"/></svg>',
  settings: '<svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><circle cx="12" cy="12" r="3"/><path d="M19.4 15a1.7 1.7 0 0 0 .3 1.8l.1.1a2 2 0 1 1-2.8 2.8l-.1-.1a1.7 1.7 0 0 0-1.8-.3 1.7 1.7 0 0 0-1 1.5V21a2 2 0 1 1-4 0v-.1a1.7 1.7 0 0 0-1.1-1.5 1.7 1.7 0 0 0-1.8.3l-.1.1a2 2 0 1 1-2.8-2.8l.1-.1a1.7 1.7 0 0 0 .3-1.8 1.7 1.7 0 0 0-1.5-1H3a2 2 0 1 1 0-4h.1a1.7 1.7 0 0 0 1.5-1.1 1.7 1.7 0 0 0-.3-1.8l-.1-.1a2 2 0 1 1 2.8-2.8l.1.1a1.7 1.7 0 0 0 1.8.3H9a1.7 1.7 0 0 0 1-1.5V3a2 2 0 1 1 4 0v.1a1.7 1.7 0 0 0 1 1.5 1.7 1.7 0 0 0 1.8-.3l.1-.1a2 2 0 1 1 2.8 2.8l-.1.1a1.7 1.7 0 0 0-.3 1.8V9a1.7 1.7 0 0 0 1.5 1H21a2 2 0 1 1 0 4h-.1a1.7 1.7 0 0 0-1.5 1z"/></svg>',
  timer: '<svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><circle cx="12" cy="13" r="8"/><path d="M12 9v4l2.5 2M9 2h6"/></svg>',
  warn: '<svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M12 4l9 16H3z"/><path d="M12 10v4M12 17v.01"/></svg>',
  check: '<svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M5 12.5l4.5 4.5L19 7.5"/></svg>',
  play: '<svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M8 6l9 6-9 6z"/></svg>',
  hour: '<svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M6 3h12M6 21h12M7 3v3l5 6 5-6V3M7 21v-3l5-6 5 6v3"/></svg>',
  cloud: '<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M7 18a4 4 0 0 1-.5-8A6 6 0 0 1 18 11a3.5 3.5 0 0 1-.5 7z"/></svg>',
  link: '<svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M10 14a4 4 0 0 0 5.7 0l3-3a4 4 0 0 0-5.7-5.7l-1 1"/><path d="M14 10a4 4 0 0 0-5.7 0l-3 3a4 4 0 0 0 5.7 5.7l1-1"/></svg>',
  doc: '<svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M6 3h8l4 4v14H6z"/><path d="M9 12h6M9 16h6"/></svg>',
  folder: '<svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M3 6h6l2 2h10v11H3z"/></svg>',
  chevR: '<svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M9 6l6 6-6 6"/></svg>',
  repeat: '<svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M20 11a8 8 0 0 0-14.3-4L4 9"/><path d="M4 4v5h5"/><path d="M4 13a8 8 0 0 0 14.3 4L20 15"/><path d="M20 20v-5h-5"/></svg>',
  ring: '<svg width="11" height="11" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true" style="vertical-align:-1px;margin-right:3px"><path d="M6 8a6 6 0 0 1 12 0c0 7 3 9 3 9H3s3-2 3-9"/><path d="M10.3 21a1.94 1.94 0 0 0 3.4 0"/></svg>',
};
const icon = (n) => h("span", { svg: ICON[n], style: { display: "inline-flex" } });
const dot = (c) => h("span", { class: "dot", style: { background: safeColor(c) } });
const field = (label, input) => h("label", { class: "field" }, h("span", {}, label), input);

let toastTimer;
function toast(msg) {
  const t = document.getElementById("toast");
  t.textContent = msg; t.classList.add("show");
  clearTimeout(toastTimer); toastTimer = setTimeout(() => t.classList.remove("show"), 4500);
}

/* ------------------------------------------------------------------ waktu */
const pad = (n) => String(n).padStart(2, "0");
function mondayOf(d) { const x = new Date(d); x.setHours(0, 0, 0, 0); x.setDate(x.getDate() - ((x.getDay() + 6) % 7)); return x; }
function addDays(d, n) { const x = new Date(d); x.setDate(x.getDate() + n); return x; }
function isoDate(d) { return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`; }
function iso(d) {
  const off = -d.getTimezoneOffset(), s = off >= 0 ? "+" : "-", a = Math.abs(off);
  return `${isoDate(d)}T${pad(d.getHours())}:${pad(d.getMinutes())}:00${s}${pad(Math.floor(a / 60))}:${pad(a % 60)}`;
}
/* Tanggal diketik: dd/mm/yyyy (juga dd/mm, dd-mm-yy, dd.mm.yyyy). Jam: hh:mm (juga hh.mm, hhmm, hh). */
function parseTyped(dateStr, timeStr) {
  const dm = dateStr.trim().match(/^(\d{1,2})[\/.\-](\d{1,2})(?:[\/.\-](\d{2}|\d{4}))?$/);
  const tm = timeStr.trim().match(/^(\d{1,2})(?:[:.]?(\d{2}))?$/);
  if (!dm) return { error: "Format tanggal: dd/mm/yyyy, mis. 15/12/2026" };
  if (!tm) return { error: "Format jam: hh:mm, mis. 09:30" };
  const now = new Date();
  let y = dm[3] ? Number(dm[3]) : now.getFullYear(); if (y < 100) y += 2000;
  const mo = Number(dm[2]) - 1, d = Number(dm[1]), H = Number(tm[1]), M = Number(tm[2] || 0);
  if (H > 23 || M > 59) return { error: "Jam tidak valid. Pakai 00:00–23:59" };
  const r = new Date(y, mo, d, H, M, 0, 0);
  if (r.getMonth() !== mo || r.getDate() !== d) return { error: "Tanggal tidak valid" };
  if (!dm[3] && r < now) r.setFullYear(y + 1); // dd/mm tanpa tahun yang sudah lewat = tahun depan
  return { date: r };
}
const dmy = (d) => `${pad(d.getDate())}/${pad(d.getMonth() + 1)}/${d.getFullYear()}`;
const hm = (d) => `${pad(d.getHours())}.${pad(d.getMinutes())}`;
const sameDay = (a, b) => isoDate(a) === isoDate(b);
function fmtWhen(d) {
  const now = new Date();
  if (sameDay(d, now)) return `Hari ini ${hm(d)}`;
  if (sameDay(d, addDays(now, 1))) return `Besok ${hm(d)}`;
  return `${HARI[d.getDay()]} ${d.getDate()} ${BULAN[d.getMonth()]} ${hm(d)}`;
}
function fmtDate(s) { const [y, m, d] = s.split("-").map(Number); const x = new Date(y, m - 1, d); return `${HARI[x.getDay()]} ${d} ${BULAN[m - 1]}`; }
const bStart = (b) => new Date(b.start_ts * 1000), bEnd = (b) => new Date(b.end_ts * 1000);

/* ------------------------------------------------------------------ warna */
function safeColor(c) { return /^#[0-9a-f]{6}$/i.test(c || "") ? c : "#D97757"; }
function mix(hex, other, amt) {
  const a = parseInt(safeColor(hex).slice(1), 16), b = parseInt(other.slice(1), 16);
  const ch = (sh) => Math.round(((a >> sh) & 255) * (1 - amt) + ((b >> sh) & 255) * amt);
  return "#" + [ch(16), ch(8), ch(0)].map((x) => x.toString(16).padStart(2, "0")).join("");
}

/* ------------------------------------------------------------------ server */
const apiErr = (msg, status) => Object.assign(new Error(msg), { status });
/** o: { ms: batas waktu, stop: AbortController untuk membatalkan }. Galat karena batas waktu ditandai late. */
async function api(method, path, body, server = S.server, o = {}) {
  const headers = { "Content-Type": "application/json" };
  if (S.token) headers.Authorization = "Bearer " + S.token;
  if (method === "PUT") { method = "POST"; headers["X-HTTP-Method-Override"] = "PUT"; } // CORS server tidak mengizinkan PUT langsung
  const stop = o.stop || new AbortController(); let res, d, late = false; const timer = setTimeout(() => { late = true; stop.abort(); }, o.ms || 25_000);
  try {
    res = await fetch(server.replace(/\/$/, "") + path, { method, headers, signal: stop.signal, body: body === undefined ? undefined : JSON.stringify(body) });
    if (res.ok) return res.status === 204 ? null : await res.json().catch((e) => { if (res.status === 202) return null; throw e; });
    d = await res.json().then((x) => x.detail, (e) => { if (stop.signal.aborted) throw e; }); // isi jawaban juga kena batas waktu
  } catch { throw Object.assign(apiErr("Tidak bisa menghubungi server. Cek koneksi internet.", 0), { late }); } finally { clearTimeout(timer); }
  if (res.status === 401 && S.token && path !== "/v1/auth/login") { expire(); throw apiErr("Sesi berakhir, silakan masuk lagi.", 401); }
  if (!d && res.status < 500 && ![401, 408, 429].includes(res.status)) throw apiErr("Jawaban ini bukan dari server Timeloo. Dicoba lagi nanti.", 502); // proxy/portal wifi: jangan buang antrean
  if (Array.isArray(d)) d = d.map((x) => x.msg).join(", ");
  throw apiErr(d || `Server menjawab ${res.status}`, res.status);
}

/** Semua perubahan data lewat sini: langsung tampil, tersimpan di antrean, lalu dikirim. undoMsg → toast Urungkan 10 detik. */
const W = (m, p, b, l) => ({ m, p, b, l });
function write(ops, undoMsg) {
  const hnd = Store.enqueue(S, [ops].flat(9).filter(Boolean)); applied();
  if (undoMsg) undoToast(undoMsg, hnd);
  return hnd;
}
function applied() { save(); pushAlarms(); render(); Queue.flush(); }
function setNet(bad, status) {
  const v = !bad ? null : status ? "server" : "offline";
  if (UI.net !== v) { UI.net = v; render(); }
}
const clip = (s) => (s.length > 60 ? s.slice(0, 59) + "…" : s);
const Queue = Store.runner(() => S, {
  send: (m, p, b) => api(m, p, b), offline: setNet, changed: () => save(), idle: () => sync(),
  moved: (op) => { render(); toast(`“${clip(op.l)}” tetap disimpan, tapi Loop atau project-nya sudah dihapus.`); },
  dropped: (op, e) => { pushAlarms(); render(); toast(`${op.l ? `“${clip(op.l)}”` : "Perubahan"} ditolak server: ${e.message}`); },
});

let syncChain = Promise.resolve();
function sync() {
  syncChain = syncChain.then(async () => {
    if (!S.token) return;
    const me = S;
    try {
      let acked = new Set(S.q.filter((o) => o.sent).map((o) => o.k)), full = S.rev === 0, r = await api("GET", "/v1/sync?since=" + S.rev);
      // server baru saja diperbarui (kolom baru), atau dipulihkan dari cadangan (rev mundur): unduh lengkap
      if (!full && (("plans" in r && S.v9 !== true) || ("repeats" in r && S.rep !== true) || r.rev < S.rev)) { acked = new Set(S.q.filter((o) => o.sent).map((o) => o.k)); full = true; r = await api("GET", "/v1/sync?since=0"); }
      if (S !== me) return;
      if (r.epoch && S.epoch && r.epoch !== S.epoch) { // server dipulihkan dari cadangan: salinan lokal tidak berlaku lagi, antrean tetap
        full = true; Store.newEpoch(S); acked = new Set(); r = await api("GET", "/v1/sync?since=0");
        if (S !== me) return;
      }
      if (r.epoch) S.epoch = r.epoch;
      const v9 = "plans" in r, rep = "repeats" in r; if ((v9 && S.v9 !== true) || (rep && S.rep !== true)) for (const o of S.q) delete o.old;
      S.v9 = v9; S.rep = rep; Store.merge(S, r, acked, full);
      UI.net = null; UI.lastSync = new Date(); save(); pushAlarms();
      if (Store.next(S)) Queue.flush();
    } catch (e) { if (e.status !== 401) setNet(true, e.status); }
    render();
  });
  return syncChain;
}
/* Di aplikasi Windows: kirim jadwal yang berdering ke proses utama (Rust), yang membunyikan tepat waktu
   walau jendela disembunyikan. Di browser biasa tidak melakukan apa-apa. */
const TAURI = window.__TAURI__ && window.__TAURI__.core;
function pushAlarms() {
  if (!TAURI) return;
  const now = Date.now(), until = now + 2 * 86400e3;
  const taskDone = (b) => S.tasks[b.task_id] && S.tasks[b.task_id].status === "done"; // task Selesai: tidak berdering lagi
  const alarms = S.token || S.expired ? Object.values(S.blocks).filter((b) => b.ring && !taskDone(b) && !Stale.isWaiting(S.tasks[b.task_id]) && b.end_ts * 1000 > now && b.start_ts * 1000 < until).map((b) => {
    const t = S.tasks[b.task_id], p = t && S.projects[t.project_id], bs = bStart(b), be = bEnd(b);
    return { key: `blk:${b.id}|${b.start_ts}|${b.ring_lead_min}`, task_id: b.task_id || null, kind: Stale.isWork(t) ? "work" : "reminder", title: t ? t.title : b.title || "Blok waktu",
      subtitle: `${p ? p.name + " · " : ""}${fmtWhen(bs)}–${hm(be)}`,
      start_ms: b.start_ts * 1000, end_ms: b.end_ts * 1000, ring_at_ms: b.start_ts * 1000 - b.ring_lead_min * 60e3 };
  }) : [];
  TAURI.invoke("set_alarms", { alarms }).catch(() => {});
}
/** Token habis: data dan antrean tetap disimpan, alarm tetap berbunyi, tinggal masuk lagi. */
function expire() { recStop(); if (V.mini) tokiStop(); K.on = false; miniTell(); S.token = ""; S.expired = true; save(); pushAlarms(); UI.open = null; render(true); }
/** Keluar sendiri: data lokal dibersihkan, yang belum terkirim tetap menunggu akun ini masuk lagi. */
async function logout() {
  if (V.mini) tokiStop(); tokiReset(); K.on = false; miniTell(); recStop(); if (V.queue.length) voiceDrop();
  await api("POST", "/v1/auth/logout").catch(() => {});
  const q = Store.unsent(S); S = blank({ server: S.server, user: S.user, v9: S.v9, rep: S.rep, q });
  save(); pushAlarms(); UI.open = null; UI.modalEl = null; hideUndo(); render(true);
  if (q.length) toast(`${q.length} perubahan belum terkirim. Dikirim setelah kamu masuk lagi.`);
}
const accKey = (s) => `${Q_KEY}:${s.user}@${s.server}`;
async function login(server, user, pass) {
  const r = await api("POST", "/v1/auth/login", { username: user, password: pass, device: "PC Windows" }, server);
  if (S.user !== user || S.server !== server) { // akun lain: antrean akun lama disimpan terpisah, tidak ikut terkirim
    const left = Store.unsent(S); if (left.length) localStorage.setItem(accKey(S), JSON.stringify(left));
    S = blank({ server, user }); const mine = safeParse(localStorage.getItem(accKey(S))); if (Array.isArray(mine)) { S.q = mine; localStorage.removeItem(accKey(S)); }
  }
  S.token = r.token; delete S.expired; Store.rebase(S); save();
  await sync();
}

/* ------------------------------------------------------------------ data */
const projects = () => Object.values(S.projects).filter((p) => !p.archived).sort((a, b) => a.position - b.position || a.name.localeCompare(b.name));
/** Semua daftar dan hitungan lewat sini: dari satu pengulangan hanya satu yang tampil. Kalender dan alarm memakai semua sesi. */
const tasks = () => Repeat.visible(Object.values(S.tasks), today()).sort((a, b) => a.position - b.position || a.created_at - b.created_at);
const subsOf = (id) => Object.values(S.subtasks).filter((s) => s.task_id === id).sort((a, b) => a.position - b.position || a.created_at - b.created_at);
const blocksOf = (id) => Object.values(S.blocks).filter((b) => b.task_id === id).sort((a, b) => a.start_ts - b.start_ts);
const nextBlock = (id) => blocksOf(id).find((b) => b.end_ts * 1000 > Date.now());

/* Bentrok jadwal: hanya peringatan, tidak memblokir dan tidak menggeser apa pun.
   Dua sesi bentrok kalau intervalnya beririsan; selesai tepat saat yang lain mulai = tidak bentrok. */
const blockName = (b) => { const t = S.tasks[b.task_id]; return t ? t.title : b.title || "Blok waktu"; };
function clashes(startTs, endTs, exceptId) {
  return Object.values(S.blocks)
    .filter((o) => o.id !== exceptId && !(S.tasks[o.task_id] && S.tasks[o.task_id].status === "done") && o.start_ts < endTs && startTs < o.end_ts)
    .map((o) => ({ b: o, min: Math.round((Math.min(endTs, o.end_ts) - Math.max(startTs, o.start_ts)) / 60) }))
    .sort((a, b) => b.min - a.min);
}
const clashText = (list) => `Bentrok dengan “${blockName(list[0].b)}” · ${list[0].min} mnt${list.length > 1 ? ` (+${list.length - 1} lainnya)` : ""}`;
const conflictWarnOn = () => localStorage.getItem("conflictWarn") !== "0";
function warnClash(startMs, endMs, exceptId) {
  if (!conflictWarnOn()) return;
  const c = clashes(startMs / 1000, endMs / 1000, exceptId);
  if (c.length) toast(clashText(c) + ". Tetap disimpan.");
}
/** Atur lajur supaya sesi yang beririsan tampil berdampingan, bukan saling menutupi. */
function laneLayout(list) {
  const out = new Map(); let cluster = [], clusterEnd = -Infinity;
  const flush = () => {
    const lanes = [];
    for (const b of cluster) {
      let i = lanes.findIndex((end) => end <= b.start_ts);
      if (i < 0) { i = lanes.length; lanes.push(0); }
      lanes[i] = b.end_ts; out.set(b.id, { lane: i, n: 0 });
    }
    for (const b of cluster) out.get(b.id).n = lanes.length;
    cluster = []; clusterEnd = -Infinity;
  };
  for (const b of [...list].sort((a, b) => a.start_ts - b.start_ts || b.end_ts - a.end_ts)) {
    if (b.start_ts >= clusterEnd && cluster.length) flush();
    cluster.push(b); clusterEnd = Math.max(clusterEnd, b.end_ts);
  }
  if (cluster.length) flush();
  return out;
}
const archived = (t) => !!(S.projects[t.project_id] && S.projects[t.project_id].archived);
const inProject = (t) => !UI.project || t.project_id === UI.project;
const visible = (t) => inProject(t) && !archived(t); // task di project yang diarsipkan tidak tampil di papan

/* ------------------------------------------------------------------ render */
function render(force) {
  const app = document.getElementById("app");
  const a = document.activeElement;
  if (UI.resizing || (openPop && !force)) { UI.pending = true; return; }
  if (!force && a && app.contains(a) && ["INPUT", "TEXTAREA", "SELECT"].includes(a.tagName) && !["checkbox", "radio"].includes(a.type)) {
    // Kolom "+ tambah" yang kosong boleh digambar ulang (fokus dikembalikan); kolom yang sedang diketik ditunda.
    if (a.id && a.tagName === "INPUT" && a.value === "") UI.focus = a.id;
    else if (a.tagName !== "SELECT") { UI.pending = true; return; }
  }
  if (!force && Date.now() - (UI.down || 0) < 1500) { UI.pending = true; return; } // tombol sedang ditekan: jangan ganti elemennya
  UI.pending = false; planMemo.clear(); if (!UI.open) UI.sched = null;
  if (openPop) { openPop.remove(); openPop = null; }
  const scroll = document.querySelector(".main")?.scrollTop || 0;
  const calEl = document.getElementById("cal-scroll");
  if (calEl) UI.calScroll = calEl.scrollTop;
  const dscroll = document.querySelector(".drawer")?.scrollTop || 0;
  app.replaceChildren(S.token ? shell() : loginView());
  if (S.token && UI.open && S.tasks[UI.open] && !docked()) app.append(drawer(S.tasks[UI.open]));
  if (UI.modalEl) app.append(UI.modalEl);
  const m = document.querySelector(".main"); if (m) m.scrollTop = scroll;
  const cal = document.getElementById("cal-scroll");
  if (cal) {
    if (UI.calScroll == null) { // pertama kali dibuka: ke jam sekarang - 1 (atau 07.00)
      const hr = sameDay(mondayOf(new Date()), UI.week) ? Math.max(0, new Date().getHours() - 1) : 7;
      UI.calScroll = Math.min(hr, 15) * HOUR_PX;
    }
    cal.scrollTop = UI.calScroll;
  }
  const d = document.querySelector(".drawer"); if (d) d.scrollTop = dscroll;
  if (UI.focus) { document.getElementById(UI.focus)?.focus(); UI.focus = null; }
  if (UI.draftQuick && !UI.modalEl) { // draf "+ Tambah" yang ditinggal membuka Cari
    const q = UI.draftQuick, e = q.at === quickAt() && document.getElementById(q.id); UI.draftQuick = null;
    if (e && !e.value) { e.value = q.value; e.focus(); }
  }
  // dialog: fokus keyboard tetap di dalamnya walau layar digambar ulang
  if (UI.modalEl && !UI.modalEl.contains(document.activeElement)) (UI.modalEl.contains(a) ? a : UI.modalEl.querySelector(".modal"))?.focus({ preventScroll: true });
}
const quickAt = () => [UI.view, UI.project, UI.plan, UI.tab, UI.ms, UI.open].join();
document.addEventListener("focusout", () => setTimeout(() => { if (UI.pending) render(); }, 0));
document.addEventListener("mousedown", () => { UI.down = Date.now(); }, true);
for (const ev of ["mouseup", "dragend", "drop"]) document.addEventListener(ev, () => { UI.down = 0; }, true);
document.addEventListener("mouseup", () => setTimeout(() => { if (UI.pending && !UI.resizing) render(); }, 0));

function loginView() {
  const server = h("input", { class: "input", value: S.server, autocomplete: "url" });
  const user = h("input", { class: "input", value: S.user, autocomplete: "username" });
  const pass = h("input", { class: "input", type: "password", autocomplete: "current-password" });
  const go = async (e) => {
    e.preventDefault();
    try { await login(server.value.trim().replace(/\/$/, "") || DEFAULT_SERVER, user.value.trim(), pass.value); } catch (err) { toast(err.message); }
  };
  return h("form", { class: "login", onsubmit: go },
    h("img", { class: "logo logo-lg", src: "logo.svg", alt: "" }),
    h("h1", {}, h("img", { class: "wordmark wordmark-lg", src: "wordmark.svg", alt: "Timeloo" })),
    h("p", {}, S.expired ? "Sesi berakhir. Masuk lagi untuk lanjut, data dan perubahan yang belum terkirim tetap tersimpan." : "Masuk ke server pribadimu. Task dan jadwal di sini sama dengan yang ada di HP."),
    field("Alamat server", server), field("Username", user), field("Password", pass),
    h("button", { class: "btn primary", type: "submit" }, "Masuk"));
}

function shell() {
  const views = { today: todayView, projects: projectsView, loop: loopView, plan: planView, review: reviewView, calendar: calendarView, daily: dailyView, settings: settingsView, trash: trashView, voice: voiceView };
  if (!views[UI.view]) UI.view = "today";
  return h("div", { class: "shell" }, sidebar(), h("div", { class: "body" }, netBanner(), h("main", { class: "main" }, views[UI.view]())));
}

function sidebar() {
  const under = { loop: "projects", plan: "projects", review: "projects", trash: "settings" }[UI.view] || UI.view;
  const go = (v) => { UI.view = v; UI.open = null; if (v === "projects") UI.project = null; render(true); sync(); };
  const nav = (v, label) => h("button", { class: "nav" + (under === v ? " on" : ""), "aria-current": under === v ? "page" : null, onclick: () => go(v) }, icon(v), label);
  const open = (pid) => tasks().filter((t) => t.status !== "done" && !archived(t) && (!pid || t.project_id === pid)).length;
  const cur = UI.view === "loop" ? UI.project || "all" : UI.view === "plan" && S.plans[UI.plan] ? S.plans[UI.plan].loop_id : null;
  const loop = (p) => h("button", { class: "proj" + (cur === (p ? p.id : "all") ? " on" : ""), title: `${open(p && p.id)} task aktif`, onclick: () => openLoop(p ? p.id : null) },
    p ? dot(p.color) : h("span", { class: "dot", style: { border: "1.5px solid #9A9586" } }), h("span", { class: "ellip" }, p ? p.name : "Semua task"),
    p && plansOf(p.id).some((x) => ["macet", "cek"].includes(planInfo(x).health.state)) ? h("span", { class: "loop-warn", title: "Ada project yang perlu dicek" }, icon("warn")) : null);
  return h("nav", { class: "side", "aria-label": "Navigasi" },
    h("div", { class: "brand" }, h("img", { class: "logo", src: "logo.svg", alt: "" }), h("img", { class: "wordmark", src: "wordmark.svg", alt: "Timeloo" })),
    h("button", { class: "nav find-btn", onclick: searchModal }, icon("search"), h("span", { class: "grow" }, "Cari"), h("kbd", {}, "Ctrl K")),
    h("button", { class: "nav" + (UI.view === "voice" ? " on" : "") + (V.rec ? " live" : ""), "aria-current": UI.view === "voice" ? "page" : null, title: "Catat suara (Ctrl+Shift+M)", onclick: openVoice }, icon("mic"), h("span", { class: "grow" }, "Catat suara"), V.rec ? h("span", { id: "vc-side", title: "Sedang merekam" }, recTime(V.rec)) : null),
    nav("today", "Today"), nav("projects", "Projects"), nav("calendar", "Calendar"), nav("daily", "Daily Life"),
    h("div", { class: "side-h" }, "LOOP"),
    projects().map(loop), loop(null),
    h("button", { class: "proj", style: { color: "var(--accent-dk)" }, onclick: () => projectModal(null) }, "+ Loop baru"),
    archivedProjects().length ? h("button", { class: "proj muted", onclick: archiveModal }, "Arsip", h("span", { class: "n" }, String(archivedProjects().length))) : null,
    pomoCard(),
    h("div", { class: "side-bottom" }, nav("settings", "Settings")),
    h("div", { class: "side-foot" },
      h("span", { title: UI.version ? `Timeloo v${UI.version}` : null }, `${S.user}${UI.lastSync ? " · " + hm(UI.lastSync) : ""}${UI.version ? " · v" + UI.version : ""}`),
      h("button", { class: "btn ghost", style: { height: "30px", padding: "0 8px" }, onclick: logout }, "Keluar")));
}

/* ------------------------------------------------------------------ Papan (dipakai Loop dan Project) */
/** ctx = kolom yang ikut diisi pada task baru: { project_id, plan_id, milestone_id }. Task Menunggu dikumpulkan di bawah. */
function boardView(list, ctx) {
  const wait = list.filter(Stale.isWaiting);
  return [h("div", { class: "board" }, STATUS.map(([st, label]) => column(st, label, list.filter((t) => t.status === st && !Stale.isWaiting(t)), ctx))),
    wait.length ? h("section", { class: "col waits" }, h("div", { class: "col-h" }, h("span", {}, "Menunggu"), h("span", {}, String(wait.length))), h("div", { class: "waits-in" }, wait.map(card))) : null];
}
const newTask = (title, o) => W("POST", "/v1/tasks", { id: Store.newId("pct"), title, position: Date.now() / 1000, ...o }, title);
const newBlock = (task_id, start, min, o) => W("POST", "/v1/blocks", { id: Store.newId("pcb"), task_id, start: iso(start), end: iso(new Date(start.getTime() + min * 60e3)), ring: true, ring_lead_min: 10, ...o }, "Sesi " + fmtWhen(start));
const patchTask = (t, ch) => W("PATCH", "/v1/tasks/" + t.id, ch, t.title);

function column(st, label, items, ctx) {
  if (st === "done") items = items.sort((a, b) => (b.done_at || 0) - (a.done_at || 0)).slice(0, 25);
  const col = h("section", { class: "col", "aria-label": label,
    ondragover: (e) => { e.preventDefault(); col.classList.add("over"); },
    ondragleave: () => col.classList.remove("over"),
    ondrop: (e) => {
      e.preventDefault(); col.classList.remove("over");
      const [kind, id] = e.dataTransfer.getData("text/plain").split(":");
      const t = kind === "task" && S.tasks[id];
      if (t && Stale.isWaiting(t)) write(patchTask(t, st === "done" ? { status: st } : { status: st, ...Store.NO_WAIT }));
      else if (t && t.status !== st) { if (st === "done") markDone(t); else write(patchTask(t, { status: st })); }
    } },
    st === "doing" ? wipHeader(label, items.length) : h("div", { class: "col-h" }, h("span", {}, label), h("span", {}, String(items.length))),
    items.map(card),
    st === "done" ? null : h("input", { class: "quick", id: "quick-" + st, placeholder: `+ Tambah di ${label}`, "aria-label": `Tambah task di ${label}`,
      onkeydown: (e) => {
        if (e.key !== "Enter" || !e.target.value.trim()) return;
        const title = e.target.value.trim(); e.target.value = ""; UI.focus = "quick-" + st;
        write(newTask(title, { status: st, ...ctx }));
      } }));
  return col;
}

function wipLimit() { return Number(localStorage.getItem("wipLimit")) || RULES.WIP_LIMIT_DEFAULT; }
function wipHeader(label, n) {
  const lim = wipLimit(), over = n > lim;
  const count = UI.editWip
    ? h("input", { class: "wip-in", id: "wip-in", type: "number", min: "1", max: "20", value: String(lim), "aria-label": "Batas WIP",
        onkeydown: (e) => { if (e.key === "Enter") e.target.blur(); if (e.key === "Escape") { UI.editWip = false; render(true); } },
        onblur: (e) => { const v = Math.round(Number(e.target.value)); if (v >= 1) localStorage.setItem("wipLimit", String(v)); UI.editWip = false; render(true); } })
    : h("button", { class: "wip" + (over ? " over" : ""), title: "Batas task Sedang jalan (WIP). Klik untuk ubah.",
        onclick: () => { UI.editWip = true; UI.focus = "wip-in"; render(true); } }, `${n}/${lim}`);
  return [h("div", { class: "col-h" }, h("span", {}, label), count),
    over ? h("div", { class: "wip-warn" }, `Lebih dari ${lim} task berjalan, selesaikan satu dulu?`) : null];
}

function card(t) {
  const p = S.projects[t.project_id];
  const subs = subsOf(t.id), done = subs.filter((s) => s.done).length, nb = nextBlock(t.id);
  const plan = S.plans[t.plan_id];
  const el = h("article", { class: "card " + t.status, draggable: "true", tabindex: "0", "aria-label": t.title,
    ondragstart: (e) => { e.dataTransfer.setData("text/plain", "task:" + t.id); el.classList.add("dragging"); },
    ondragend: () => el.classList.remove("dragging"),
    onclick: () => { UI.open = t.id; render(true); },
    onkeydown: (e) => { if (e.key === "Enter") { UI.open = t.id; render(true); } } },
    p || plan ? h("div", { class: "p" }, dot(p ? p.color : "#B8B3A4"), h("span", { class: "grow ellip" }, UI.view === "plan" ? (S.milestones[t.milestone_id] || { title: "Tanpa milestone" }).title : plan ? plan.name : p.name), unsentTag(t.id)) : unsentTag(t.id),
    h("div", { class: "t" }, t.title, repIcon(t)),
    subs.length ? h("div", { class: "prog" }, h("div", { class: "bar" }, h("i", { style: { width: Math.round((done * 100) / subs.length) + "%" } })), `${done}/${subs.length} subtask`) : null,
    chips(t, nb));
  return el;
}
function focusCount(taskId) { return Object.values(S.focus || {}).filter((f) => f.task_id === taskId).length; }
function chips(t, nb) {
  const c = []; if (t.status === "done") nb = null;
  if (Stale.isWork(t)) c.push(h("span", { class: "chip" }, `${GL.kerja} Kerja`));
  const fc = focusCount(t.id);
  if (fc) c.push(h("span", { class: "chip", title: `${fc} sesi fokus selesai` }, `${GL.tomat} ${fc}`));
  const imp = Prio.importance(t);
  if (imp !== 2) c.push(h("span", { class: "chip p" + imp }, imp === 1 ? `${GL.flag} Tinggi` : "Rendah"));
  if (Stale.isWaiting(t)) { c.push(h("span", { class: "chip" }, `Menunggu ${t.waiting_for || "balasan"}, tagih ${fmtDate(t.chase)}`)); nb = null; }
  if (nb) c.push(h("span", { class: "chip when" }, icon("ring"), fmtWhen(bStart(nb))));
  if (t.due) c.push(h("span", { class: "chip" }, "Deadline " + fmtDate(t.due)));
  if (t.estimate_min) c.push(h("span", { class: "chip" }, `${t.estimate_min} mnt`));
  return c.length ? h("div", { class: "chips" }, c) : null;
}

/* ------------------------------------------------------------------ dropdown & kalender custom */
let openPop = null;
function closePop() { if (openPop) { openPop.remove(); openPop = null; if (UI.pending) render(); } }
document.addEventListener("mousedown", (e) => { if (openPop && !openPop.contains(e.target) && !e.target.closest(".pop-trigger")) closePop(); });
function popOver(wrap, content) {
  closePop(); openPop = h("div", { class: "pop" }, content); wrap.append(openPop);
  const w = wrap.getBoundingClientRect(), p = openPop.getBoundingClientRect(), H = window.innerHeight, V = window.innerWidth;
  openPop.style.minWidth = w.width + "px";
  openPop.style.left = Math.max(8, Math.min(w.left, V - Math.max(p.width, w.width) - 8)) + "px";
  openPop.style.top = Math.max(8, w.bottom + 6 + p.height > H - 8 && w.top - 6 - p.height > 8 ? w.top - 6 - p.height : Math.min(w.bottom + 6, H - p.height - 8)) + "px";
  return openPop;
}
document.addEventListener("scroll", (e) => { if (openPop && !(e.target instanceof Node && openPop.contains(e.target))) closePop(); }, true);
const CHEV = '<svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="m6 9 6 6 6-6"/></svg>';
const CAL = '<svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><rect x="3" y="5" width="18" height="16" rx="2"/><path d="M3 10h18M8 3v4M16 3v4"/></svg>';

/** Dropdown: options [{value,label,color?}], memperbarui dirinya sendiri lalu memanggil onChange(value). */
function dropdown(options, value, onChange, label) {
  let cur = options.find((o) => o.value === value) || options[0];
  const wrap = h("div", { class: "pick" });
  const face = () => [cur.color ? dot(cur.color) : h("span", { class: "dot", style: { border: "1.5px solid #B8B3A4" } }),
    h("span", { class: "grow" }, cur.label), h("span", { class: "chev", svg: CHEV })];
  const btn = h("button", { type: "button", class: "input pick-btn pop-trigger", "aria-haspopup": "listbox", "aria-label": label,
    onclick: () => {
      if (openPop && openPop.parentElement === wrap) { closePop(); return; }
      popOver(wrap, h("div", { class: "menu", role: "listbox" }, options.map((o) =>
        h("button", { type: "button", class: "menu-item" + (o.value === cur.value ? " on" : ""), role: "option", "aria-selected": o.value === cur.value ? "true" : "false",
          onclick: () => { closePop(); if (o.value === cur.value) return; cur = o; btn.replaceChildren(...face()); onChange(o.value); } },
          o.color ? dot(o.color) : h("span", { class: "dot", style: { border: "1.5px solid #B8B3A4" } }), h("span", { class: "grow" }, o.label), o.value === cur.value ? GL.ok : null))));
    } }, face());
  wrap.append(btn);
  return wrap;
}

/** Kalender: value "YYYY-MM-DD" atau null. onPick(iso|null). opts: { clear, placeholder, label } */
function datePicker(value, onPick, opts = {}) {
  let cur = value;
  const wrap = h("div", { class: "pick" });
  const fmtLong = (iso) => { const [y, m, d] = iso.split("-").map(Number); const x = new Date(y, m - 1, d); return `${HARI[x.getDay()]}, ${d} ${BULAN[m - 1]} ${y}`; };
  const face = () => [opts.short ? null : h("span", { class: "chev", svg: CAL }), h("span", { class: "grow" + (cur ? "" : " muted") }, cur ? (opts.short ? fmtDate(cur) : fmtLong(cur)) : (opts.placeholder || "Pilih tanggal"))].filter(Boolean);
  wrap.set = (iso) => { cur = iso; btn.replaceChildren(...face()); };
  const pick = (iso) => { cur = iso; btn.replaceChildren(...face()); onPick(iso); closePop(); }; // simpan dulu: menutup bisa menggambar ulang
  let month;
  const draw = (pop) => {
    const first = new Date(month.getFullYear(), month.getMonth(), 1), today = isoDate(new Date());
    const lead = (first.getDay() + 6) % 7, days = new Date(month.getFullYear(), month.getMonth() + 1, 0).getDate();
    const cells = [];
    for (let i = 0; i < lead; i++) cells.push(h("span"));
    for (let d = 1; d <= days; d++) {
      const iso = isoDate(new Date(month.getFullYear(), month.getMonth(), d));
      cells.push(h("button", { type: "button", class: "day-c" + (iso === cur ? " on" : "") + (iso === today ? " today" : "") + (iso < today ? " past" : ""),
        "aria-label": fmtLong(iso), onclick: () => pick(iso) }, String(d)));
    }
    const nav = (n) => () => { month = new Date(month.getFullYear(), month.getMonth() + n, 1); draw(pop); };
    pop.replaceChildren(h("div", { class: "cal" },
      h("div", { class: "cal-h" }, h("button", { type: "button", class: "x", "aria-label": "Bulan sebelumnya", onclick: nav(-1) }, "‹"),
        h("b", {}, `${BULAN_L[month.getMonth()]} ${month.getFullYear()}`),
        h("button", { type: "button", class: "x", "aria-label": "Bulan berikutnya", onclick: nav(1) }, "›")),
      h("div", { class: "cal-g" }, ["Sen", "Sel", "Rab", "Kam", "Jum", "Sab", "Min"].map((w) => h("span", { class: "wd" }, w)), cells),
      h("div", { class: "cal-f" },
        h("button", { type: "button", class: "chip-btn", onclick: () => pick(isoDate(new Date())) }, "Hari ini"),
        h("button", { type: "button", class: "chip-btn", onclick: () => pick(isoDate(addDays(new Date(), 1))) }, "Besok"),
        h("button", { type: "button", class: "chip-btn", onclick: () => pick(isoDate(addDays(new Date(), 7))) }, "+1 minggu"),
        opts.clear && cur ? h("button", { type: "button", class: "chip-btn", style: { marginLeft: "auto" }, onclick: () => pick(null) }, "Hapus") : null)));
  };
  const btn = h("button", { type: "button", class: "input pick-btn pop-trigger", "aria-haspopup": "dialog", "aria-label": opts.label || "Pilih tanggal",
    onclick: () => {
      if (openPop && openPop.parentElement === wrap) { closePop(); return; }
      const base = cur ? cur.split("-").map(Number) : null;
      month = base ? new Date(base[0], base[1] - 1, 1) : new Date(new Date().getFullYear(), new Date().getMonth(), 1);
      const inner = h("div"); draw(inner); popOver(wrap, inner);
    } }, face());
  wrap.append(btn);
  return wrap;
}

/* ------------------------------------------------------------------ panel detail task */
const docked = () => UI.view === "plan" && UI.tab !== "board"; // di halaman Project panel task menempel di kanan
const closeTask = () => { UI.open = null; UI.wait = null; render(true); };
function drawer(t) {
  return h("div", { class: "scrim", onclick: closeTask }, h("aside", { class: "drawer", role: "dialog", "aria-label": "Detail task", onclick: (e) => e.stopPropagation() }, taskPanel(t)));
}
function taskPanel(t) {
  const patch = (ch) => patchAsk(t, ch);
  const subs = subsOf(t.id);
  const nowish = Date.now() - 24 * 3600e3;
  const blocks = blocksOf(t.id).filter((b) => b.end_ts * 1000 > nowish);
  const upcoming = blocks.filter((b) => b.end_ts * 1000 > Date.now());

  const next = new Date(); next.setMinutes(0, 0, 0); next.setHours(next.getHours() + 1);
  // pilihan tanggal & jam bertahan walau panel digambar ulang (sync tiap 20 detik)
  const sc = UI.sched && UI.sched.id === t.id ? UI.sched : { id: t.id, date: isoDate(next), time: `${pad(next.getHours())}:00` };
  const dateIn = datePicker(sc.date, (iso) => { sc.date = iso || isoDate(next); UI.sched = sc; cap.refresh(); }, { label: "Tanggal sesi" });
  const timeIn = h("input", { class: "input", value: sc.time, oninput: (e) => { sc.time = e.target.value; UI.sched = sc; cap.refresh(); }, placeholder: "hh:mm", inputmode: "numeric", "aria-label": "Jam mulai (hh:mm)" });
  const cap = capBox(() => { const [y, m, d] = sc.date.split("-"), r = UI.sched === sc && parseTyped(`${d}/${m}/${y}`, sc.time); return r && r.date ? [r.date, t.estimate_min || 60] : null; }, (d) => { sc.date = isoDate(d); dateIn.set(sc.date); });
  const schedule = () => {
    const [yy, mm, dd] = sc.date.split("-");
    const r = parseTyped(`${dd}/${mm}/${yy}`, timeIn.value);
    if (r.error) { toast(r.error); return; }
    if (r.date <= new Date()) { toast("Waktu itu sudah lewat."); return; }
    const m = t.estimate_min || 60;
    document.activeElement?.blur();
    warnClash(r.date.getTime(), r.date.getTime() + m * 60e3);
    UI.sched = null; write(newBlock(t.id, r.date, m));
  };
  for (const x of [timeIn]) x.addEventListener("keydown", (e) => { if (e.key === "Enter") { e.preventDefault(); schedule(); } });

  const plan = S.plans[t.plan_id], ms = S.milestones[t.milestone_id], waiting = Stale.isWaiting(t), editing = UI.wait && UI.wait.id === t.id;
  const pickStatus = (st) => {
    if (editing) UI.wait = null;
    if (st === "done") { if (t.status !== "done") markDone(t); else render(true); return; }
    if (waiting) patch({ status: st, ...Store.NO_WAIT }); else if (t.status !== st) patch({ status: st }); else render(true);
  };
  const cur = editing || waiting ? "wait" : t.status;
  const head = [
    h("div", { class: "drawer-h" },
      h("div", { class: "grow" }, h("input", { class: "title-in", value: t.title, "aria-label": "Judul task",
        onchange: (e) => { const v = e.target.value.trim(); if (v && v !== t.title) patch({ title: v }); } }),
        plan ? h("button", { class: "linkbtn panel-sub", onclick: () => { UI.open = null; openPlan(plan.id, ms && ms.id); } }, [plan.name, ms && ms.title].filter(Boolean).join(", ")) : null),
      h("button", { class: "x", "aria-label": "Tutup", onclick: closeTask }, GL.x)),
    unsentTag(t.id),
    h("div", { class: "field" }, h("span", {}, "Status"), h("div", { class: "pills", role: "group", "aria-label": "Status" },
      [["todo", "Belum"], ["doing", "Sedang jalan"], ["wait", "Menunggu"], ["done", "Selesai"]].map(([st, label]) => pill(label, cur === st, () => (st === "wait" ? startWait(t) : pickStatus(st))))))];
  if (editing) return [...head, ...waitForm(t)];
  return [...head,
    waiting ? waitInfo(t) : null,
    h("div", { class: "field" }, h("span", {}, "Jenis"), kindSeg(t.kind, (k) => patch({ kind: k }))),
    Stale.isWork(t) || (UI.pomo.active && UI.pomo.task_id === t.id) ? pomoTaskRow(t) : null,
    (() => { const x = staleList().find((y) => y.task.id === t.id); return x ? staleCard(x, docked() ? "btn" : "btn primary") : null; })(),
    h("div", { class: "grid2" },
      h("div", { class: "field" }, h("span", {}, "Loop"), dropdown(projOptions(t.project_id), t.project_id || "", (v) => patch({ project_id: v || null, plan_id: null, milestone_id: null }), "Loop")),
      planField(t, patch),
      h("div", { class: "field" }, h("span", {}, "Deadline"), datePicker(t.due || null, (iso) => patch({ due: iso }), { clear: true, placeholder: "Belum ada", label: "Deadline" })),
      field("Durasi (mnt)", h("input", { class: "input", type: "number", min: "1", step: "15", value: t.estimate_min || 60,
        onchange: (e) => patch({ estimate_min: e.target.value ? Number(e.target.value) : null }) }))),
    repeatField(t),

    h("div", { class: "field" }, h("span", {}, "Kepentingan"),
      h("div", { class: "seg3", role: "group", "aria-label": "Kepentingan" },
        [3, 2, 1].map((n) => h("button", { class: Prio.importance(t) === n ? "on" : "", onclick: () => patch({ priority: n }) }, IMPORTANCE[n])))),
    h("div", { class: "field", title: "Tingkat kesulitan, bukan lama pengerjaan" }, h("span", {}, "Complexity"),
      h("div", { class: "seg3", role: "group", "aria-label": "Complexity" },
        [1, 2, 3].map((n) => h("button", { class: t.complexity === n ? "on" : "", title: t.complexity === n ? "Klik lagi untuk mengosongkan" : null,
          onclick: () => patch({ complexity: t.complexity === n ? null : n }) }, COMPLEXITY[n])))),
    t.status !== "done" ? h("div", { class: "pos" }, "Eisenhower: ", h("b", {}, eisLabel(t)), " · Impact–Complexity: ", h("b", {}, icLabel(t))) : null,
    h("section", { class: "sec" },
      h("h3", {}, "Subtask", subs.length ? h("span", { class: "muted", style: { fontFamily: "var(--sans)", fontSize: "13px" } }, `  ${subs.filter((s) => s.done).length}/${subs.length}`) : null),
      subs.map((s) => h("div", { class: "row" },
        h("input", { type: "checkbox", class: "check", checked: s.done, "aria-label": s.title,
          onchange: (e) => write(W("PATCH", "/v1/subtasks/" + s.id, { done: e.target.checked }, s.title)) }),
        h("span", { class: "grow", style: s.done ? { textDecoration: "line-through", color: "var(--muted)" } : null }, s.title),
        h("button", { class: "x", "aria-label": "Hapus subtask " + s.title, onclick: () => write(W("DELETE", "/v1/subtasks/" + s.id, undefined, s.title), `Subtask “${s.title}” dihapus`) }, GL.x))),
      h("input", { class: "quick", id: "sub-add", placeholder: "+ Tambah subtask", "aria-label": "Tambah subtask",
        onkeydown: (e) => {
          if (e.key !== "Enter" || !e.target.value.trim()) return;
          const title = e.target.value.trim(); e.target.value = ""; UI.focus = "sub-add";
          write(W("POST", `/v1/tasks/${t.id}/subtasks`, { id: Store.newId("pcu"), title, position: Date.now() / 1000 }, title));
        } })),

    h("section", { class: "sec" },
      h("div", { class: "row", style: { justifyContent: "space-between" } },
        h("h3", {}, "Jadwal"),
        upcoming.length ? h("span", { class: "badge ok" }, `${GL.ok} Terjadwal · ${upcoming.length} sesi`) : h("span", { class: "badge" }, "Belum dijadwalkan")),
      blocks.length ? blocks.map((b) => {
        const past = bEnd(b) <= new Date();
        const cl = past ? [] : clashes(b.start_ts, b.end_ts, b.id);
        return h("div", { class: "sess" + (past ? " past" : "") + (cl.length ? " clash" : "") },
          h("div", { class: "grow" },
            h("div", { class: "sess-t" }, `${fmtWhen(bStart(b))}–${hm(bEnd(b))}`),
            h("div", { class: "sess-s" }, past ? "Sudah lewat"
              : b.ring ? [icon("ring"), `berdering ${hm(new Date(b.start_ts * 1000 - b.ring_lead_min * 60e3))} di HP & PC`] : "tanpa dering"),
            cl.length ? h("div", { class: "clash-note" }, `${GL.warn} ` + clashText(cl)) : null),
          h("button", { class: "x", "aria-label": "Hapus jadwal", onclick: () => write(W("DELETE", "/v1/blocks/" + b.id, undefined, "Sesi " + fmtWhen(bStart(b))), `Sesi ${fmtWhen(bStart(b))} dihapus`) }, GL.x));
      }) : null,
      h("div", { class: "row", style: { alignItems: "flex-end" } },
        h("label", { class: "field grow" }, h("span", {}, upcoming.length ? "Tambah sesi" : "Tanggal"), dateIn),
        h("label", { class: "field", style: { width: "96px" } }, h("span", {}, "Jam · hh:mm"), timeIn),
        h("button", { class: upcoming.length || docked() || waiting || Stale.isWork(t) || staleList().some((y) => y.task.id === t.id) ? "btn" : "btn primary", onclick: schedule }, upcoming.length ? "+ Sesi" : "Jadwalkan")), cap),

    field("Catatan", h("textarea", { class: "input", value: t.notes || "", onchange: (e) => patch({ notes: e.target.value }) })),
    h("div", { class: "row", style: { justifyContent: "space-between" } },
      h("span", { class: "muted", style: { fontSize: "12px" } }, `Dibuat ${fmtWhen(new Date(t.created_at))}`),
      h("button", { class: "btn danger", onclick: () => deleteTask(t) }, "Hapus task"))];
}

/** Pilihan jenis task: menentukan tombol di alarm. */
function kindSeg(val, onpick) {
  const cur = val === "work" ? "work" : "reminder";
  return h("div", { class: "seg3", role: "group", "aria-label": "Jenis" },
    [["reminder", `${GL.ring} Pengingat`, "Acara, meeting, ujian, urusan. Alarm cukup di-Oke."], ["work", `${GL.kerja} Kerja`, "Duduk mengerjakan. Alarm punya tombol Mulai fokus."]]
      .map(([k, l, d]) => h("button", { type: "button", class: cur === k ? "on" : "", title: d, "aria-pressed": cur === k ? "true" : "false", onclick: () => onpick(k) }, l)));
}

/* ------------------------------------------------------------------ jadwal basi: "sudah?" */
const staleList = () => Stale.list(S.tasks, S.blocks, Date.now()).filter((x) => !archived(x.task));
/** Baru saja menyelesaikan task terakhir hari ini. Syaratnya sama dengan pose LEVEL UP Toki (pet.js). */
function dayClear(id) {
  const now = Date.now(), d = today(), on = (b) => isoDate(bStart(b)) === d, all = Stale.shown(S.tasks, now), mine = Object.values(S.blocks).filter((b) => on(b)), ids = new Set(mine.map((b) => b.task_id));
  const list = Object.values(all).filter((t) => (t.due === d || ids.has(t.id)) && !Stale.isWaiting(t));
  return list.some((t) => t.id === id) && list.every((t) => t.status === "done") && !mine.some((b) => b.end_ts * 1000 > now && !b.task_id);
}
function markDone(t) {
  const hnd = write(patchTask(t, { status: "done" })); if (dayClear(t.id)) Sfx.play("naik-level"); render(true);
  if (!askAfterDone(t.id)) undoToast(`“${t.title}” selesai`, hnd);
}
function staleCard({ task: t, block: b }, prim = "btn") {
  const stop = (fn) => (e) => { e.stopPropagation(); fn(); };
  return h("div", { class: "stale", onclick: () => { UI.open = t.id; render(true); } },
    h("div", { class: "grow" }, h("b", {}, `“${t.title}” sudah?`), h("div", { class: "muted", style: { fontSize: "12px" } }, `Jadwalnya ${fmtWhen(bStart(b))}–${hm(bEnd(b))}, belum ditandai selesai`)),
    h("button", { class: prim, onclick: stop(() => markDone(t)) }, `${GL.ok} Sudah`),
    h("button", { class: "btn", onclick: stop(() => moveModal(t, b)) }, "Geser"));
}
/** Pengingat: sesinya dipindah. Kerja: dibuat sesi baru, sesi lama tetap jadi riwayat. */
function moveModal(t, b) {
  const len = (b.end_ts - b.start_ts) * 1000, old = bStart(b), now = new Date();
  const at = (d) => { const x = new Date(d); x.setHours(old.getHours(), old.getMinutes(), 0, 0); return x; };
  // tebakan pertama: hari deadline di jam yang sama; kalau tidak ada, jam yang sama terdekat
  let first = t.due ? at(t.due + "T00:00:00") : null;
  if (!first || first <= now) first = at(now) > now ? at(now) : at(addDays(now, 1));
  let date = isoDate(first);
  const time = h("input", { class: "input", value: `${pad(old.getHours())}:${pad(old.getMinutes())}`, placeholder: "hh:mm", inputmode: "numeric", "aria-label": "Jam mulai (hh:mm)", oninput: () => cap.refresh() });
  const dp = datePicker(date, (v) => { date = v || date; cap.refresh(); }, { label: "Tanggal baru" });
  const cap = capBox(() => { const [y, m, d] = date.split("-"), r = parseTyped(`${d}/${m}/${y}`, time.value); return r.date ? [r.date, len / 60e3, b.id] : null; }, (d) => { date = isoDate(d); dp.set(date); });
  const close = () => { UI.modalEl = null; render(true); };
  const go = () => {
    const [y, m, d] = date.split("-"), r = parseTyped(`${d}/${m}/${y}`, time.value);
    if (r.error) { toast(r.error); return; }
    if (r.date <= new Date()) { toast("Waktu itu sudah lewat."); return; }
    const start = iso(r.date), end = iso(new Date(r.date.getTime() + len)), day = isoDate(r.date);
    close(); warnClash(r.date.getTime(), r.date.getTime() + len, b.id);
    write(Stale.isWork(t) ? newBlock(t.id, r.date, len / 60e3, { ring: b.ring, ring_lead_min: b.ring_lead_min })
      : [W("PATCH", "/v1/blocks/" + b.id, { start, end }, t.title), t.due && t.due < day ? patchTask(t, { due: day }) : null]); // acaranya mundur: deadline ikut
    toast(`Digeser ke ${fmtWhen(r.date)}${b.ring ? `, berdering ${hm(new Date(r.date.getTime() - b.ring_lead_min * 60e3))}` : ""}.`);
  };
  time.addEventListener("keydown", (e) => { if (e.key === "Enter") go(); });
  UI.modalEl = h("div", { class: "scrim", style: { justifyContent: "center", alignItems: "center" }, onclick: close },
    h("div", { class: "modal", role: "dialog", tabindex: "-1", "aria-label": "Geser jadwal", onclick: (e) => e.stopPropagation() },
      h("h2", { style: { fontSize: "22px" } }, "Geser jadwal"), h("div", { class: "muted" }, t.title),
      h("div", { class: "row", style: { alignItems: "flex-end" } },
        h("div", { class: "field grow" }, h("span", {}, "Tanggal"), dp),
        h("label", { class: "field", style: { width: "96px" } }, h("span", {}, "Jam · hh:mm"), time)), cap,
      h("div", { class: "row", style: { justifyContent: "flex-end" } }, h("button", { class: "btn", onclick: close }, "Batal"), h("button", { class: "btn primary", onclick: go }, "Geser"))));
  render(true);
}

/* ------------------------------------------------------------------ Loop (tabel lama: projects): buat, ubah, arsipkan, hapus */
const archivedProjects = () => Object.values(S.projects).filter((p) => p.archived).sort((a, b) => a.name.localeCompare(b.name));
const projTasks = (id) => tasks().filter((t) => t.project_id === id);
function setArchived(p, on) {
  if (on && UI.project === p.id) { UI.project = null; UI.view = "projects"; }
  UI.modalEl = null; write(W("PATCH", "/v1/projects/" + p.id, { archived: on }, p.name)); render(true);
  toast(on ? `“${p.name}” diarsipkan. Bisa dikembalikan dari Arsip.` : `“${p.name}” dikembalikan.`);
}
function archiveModal() {
  const close = () => { UI.modalEl = null; render(true); };
  UI.modalEl = h("div", { class: "scrim", style: { justifyContent: "center", alignItems: "center" }, onclick: close },
    h("div", { class: "modal", role: "dialog", tabindex: "-1", "aria-label": "Arsip Loop", onclick: (e) => e.stopPropagation() },
      h("h2", { style: { fontSize: "22px" } }, "Arsip Loop"),
      archivedProjects().map((p) => h("div", { class: "row" }, dot(p.color), h("span", { class: "grow" }, p.name, h("span", { class: "muted" }, ` · ${projTasks(p.id).length} task`)),
        h("button", { class: "btn", onclick: () => setArchived(p, false) }, "Kembalikan"),
        h("button", { class: "btn danger", onclick: () => deleteProjectModal(p) }, "Hapus"))),
      h("div", { class: "row", style: { justifyContent: "flex-end" } }, h("button", { class: "btn", onclick: close }, "Tutup"))));
  render(true);
}
const deleteProjectModal = (p) => { const n = projTasks(p.id).length, m = Object.values(S.plans).filter((x) => x.loop_id === p.id).length;
  const what = [m && `${m} project`, n && `${n} task`].filter(Boolean).join(" dan ");
  deleteModal({ name: p.name, kind: "Loop", what, keep: `${what} pindah ke “Tanpa Loop”.`, wipe: `${what} ikut terhapus, termasuk jadwal, subtask, dan catatan fokusnya.`,
    go: (mode) => { if (UI.project === p.id) { UI.project = null; UI.view = "projects"; } UI.open = null; write(W("DELETE", `/v1/projects/${p.id}?tasks=${mode}`, undefined, p.name), `Loop “${p.name}” dihapus`); } }); };
/** Hapus Loop atau Project: pilih simpan isinya atau hapus semua. Selalu bisa dikembalikan. */
function deleteModal({ name, kind, what, keep, wipe, go }) {
  let mode = "keep";
  const opt = (v, title, desc) => h("label", { class: "opt" + (mode === v ? " on" : "") },
    h("input", { type: "radio", name: "delmode", checked: mode === v, onchange: () => { mode = v; m.paint(); } }), h("div", {}, h("b", {}, title), h("div", { class: "muted" }, desc)));
  const m = sheet(`Hapus “${name}”?`, 420, () => [
    what ? h("div", { class: "opts" }, opt("keep", "Simpan isinya", keep), opt("delete", "Hapus semua", wipe)) : h("div", { class: "muted" }, `${kind} ini kosong.`),
    h("div", { class: "muted small" }, "Bisa dikembalikan dari Tempat sampah selama 30 hari."),
    h("div", { class: "row end" }, h("button", { class: "btn", onclick: () => m.close() }, "Batal"), h("button", { class: "btn danger", onclick: () => { m.close(); go(mode); render(true); } }, "Hapus"))]);
}
/** p = null: Loop baru. then(id) dipanggil setelah Loop dibuat. */
function projectModal(p, then) {
  const used = new Set(projects().map((p) => p.color));
  let color = p ? safeColor(p.color) : COLORS.find((c) => !used.has(c)) || COLORS[projects().length % COLORS.length];
  const name = h("input", { class: "input", id: "proj-name", maxlength: 120, placeholder: "Mis. Kuliah", value: p ? p.name : "" });
  const openN = p ? projTasks(p.id).filter((t) => t.status !== "done").length : 0;
  const sw = h("div", { class: "swatches", role: "radiogroup", "aria-label": "Warna" });
  const paint = () => sw.replaceChildren(...COLORS.map((c) => h("button", { class: c === color ? "on" : "", style: { background: c }, role: "radio",
    "aria-checked": c === color ? "true" : "false", "aria-label": "Warna " + c, onclick: () => { color = c; paint(); } })));
  paint();
  const close = () => { UI.modalEl = null; render(true); };
  const create = () => {
    const n = name.value.trim(); if (!n) { toast("Isi nama Loop."); return; }
    const id = p ? p.id : Store.newId("pcl"); UI.modalEl = null;
    write(p ? W("PATCH", "/v1/projects/" + id, { name: n, color }, n) : W("POST", "/v1/projects", { id, name: n, color, position: Date.now() / 1000 }, n));
    if (then) then(id); else if (!p) openLoop(id); else render(true);
  };
  name.addEventListener("keydown", (e) => { if (e.key === "Enter") create(); });
  UI.modalEl = h("div", { class: "scrim", style: { justifyContent: "center", alignItems: "center" }, onclick: close },
    h("div", { class: "modal", role: "dialog", tabindex: "-1", "aria-label": p ? "Kelola Loop" : "Loop baru", onclick: (e) => e.stopPropagation() },
      h("h2", { style: { fontSize: "22px" } }, p ? "Kelola Loop" : "Loop baru"), field("Nama", name), field("Warna", sw),
      h("div", { class: "row", style: { justifyContent: "flex-end" } }, h("button", { class: "btn", onclick: close }, "Batal"), h("button", { class: "btn primary", onclick: create }, p ? "Simpan" : "Buat")),
      p ? h("div", { class: "modal-more" },
        h("div", { class: "row" }, h("div", { class: "grow muted", style: { fontSize: "12px" } }, openN ? `Arsipkan: ${openN} task yang belum selesai ikut tersembunyi, tapi jadwalnya tetap berdering.` : "Arsipkan: Loop disembunyikan, task dan riwayatnya tetap ada."),
          h("button", { class: "btn", onclick: () => setArchived(p, true) }, "Arsipkan")),
        h("div", { class: "row" }, h("div", { class: "grow muted", style: { fontSize: "12px" } }, "Hapus: untuk Loop yang salah buat."),
          h("button", { class: "btn danger", onclick: () => deleteProjectModal(p) }, "Hapus…"))) : null));
  UI.focus = "proj-name"; render(true);
}

/* ------------------------------------------------------------------ Ringkasan (alternatif Board) */
const allBlocks = () => Object.values(S.blocks);
function icLabel(t) { const q = Prio.icQuadrant(t); return q === "unclassified" ? "Unclassified" : IC_QUADS[q].title; }
function eisLabel(t) { const q = Prio.eisQuadrant(t, allBlocks()); return q === "nodeadline" ? "Belum ada deadline" : EIS_QUADS[q].title; }

function projOptions(curId) { const cur = S.projects[curId]; return [{ value: "", label: "Tanpa Loop" }, ...[...projects(), ...(cur && cur.archived ? [cur] : [])].map((p) => ({ value: p.id, label: p.name, color: safeColor(p.color) }))]; }
function setDue(t, d) { write(patchTask(t, { due: isoDate(d) })); }
function endOfWeek() { const d = new Date(); const n = (7 - d.getDay()) % 7 || 7; return addDays(d, n); }

function summaryView(list) {
  const now = new Date(), blocks = allBlocks();
  const open = list.filter((t) => t.status !== "done" && !Stale.isWaiting(t)), waits = list.filter(Stale.isWaiting).length;
  const pr = Prio.progress(list);
  const doing = list.filter((t) => t.status === "doing" && !Stale.isWaiting(t)).length, lim = wipLimit();
  const stat = (label, val, sub, cls) => h("div", { class: "stat" }, h("span", { class: "muted" }, label), h("b", { class: cls || "" }, String(val)), sub ? h("span", { class: "muted" }, sub) : null);

  const withDue = open.filter((t) => t.due).sort(Prio.byDue);
  const late = withDue.filter((t) => Prio.daysLeft(t, now) < 0);
  const soon = withDue.filter((t) => { const d = Prio.daysLeft(t, now); return d >= 0 && d <= 7; });
  const dlRow = (t, red) => h("button", { class: "dl-row", onclick: () => { UI.open = t.id; render(true); } },
    dot(S.projects[t.project_id]?.color || "#B8B3A4"), h("span", { class: "grow" }, t.title),
    h("span", { class: red ? "red" : "muted" }, fmtDate(t.due)));

  return [
    h("div", { class: "stats" },
      stat("Total task", pr.total, UI.project ? "Loop ini" : "semua Loop"),
      stat("Belum", list.filter((t) => t.status === "todo" && !Stale.isWaiting(t)).length, waits ? `+ ${waits} menunggu` : null),
      stat("Sedang jalan", doing, `batas WIP ${lim}`, doing > lim ? "warn" : "accent"),
      stat("Selesai", pr.done),
      h("div", { class: "stat prog-card" },
        h("div", { class: "row", style: { justifyContent: "space-between" } }, h("b", { style: { fontSize: "13px", fontFamily: "var(--sans)" } }, "Progress"), h("span", { class: "muted" }, `${pr.done} dari ${pr.total} task selesai`)),
        h("div", { class: "pbar" }, h("i", { style: { width: pr.pct + "%" } })),
        h("b", {}, pr.pct + "%"))),
    h("div", { class: "sum-wrap" },
      h("div", { class: "sum-left" },
        h("section", { class: "panel" },
          h("div", { class: "panel-h" }, h("h3", { class: "red" }, "Lewat deadline"), h("span", { class: "muted" }, String(late.length))),
          late.length ? late.map((t) => dlRow(t, true)) : h("div", { class: "muted small" }, "Tidak ada")),
        h("section", { class: "panel" },
          h("div", { class: "panel-h" }, h("h3", {}, "Deadline 7 hari"), h("span", { class: "muted" }, String(soon.length))),
          soon.length ? soon.map((t) => dlRow(t, false)) : h("div", { class: "muted small" }, "Tidak ada"))),
      h("div", { class: "grow", style: { minWidth: 0 } }, priorityAnalysis(open, blocks, now)))];
}

function priorityAnalysis(open, blocks, now) {
  const tab = (k, label) => h("button", { class: UI.pa === k ? "on" : "", "aria-pressed": UI.pa === k ? "true" : "false",
    onclick: () => { UI.pa = k; localStorage.setItem("pa", k); render(true); } }, label);
  const openTask = (t) => () => { UI.open = t.id; render(true); };
  const prow = (t, meta, metaCls) => h("button", { class: "prow", onclick: openTask(t) },
    dot(S.projects[t.project_id]?.color || "#B8B3A4"), h("span", { class: "n" }, t.title), meta ? h("span", { class: "w " + (metaCls || "") }, meta) : null);
  const impMeta = (t) => { const i = Prio.importance(t); return [IMPORTANCE[i], i === 1 ? "red" : ""]; };
  const quad = (q, items, metaFn) => h("div", { class: "quad", style: { background: q.bg } },
    h("div", { class: "quad-h" }, h("b", {}, q.title), h("span", { class: "muted" }, [q.sub, String(items.length)].filter(Boolean).join(" · "))),
    items.map((t) => { const [m, c] = metaFn(t); return prow(t, m, c); }));
  const grid = (cols, rowsLbl, cells) => h("div", { class: "qgrid" },
    h("div"), h("div", { class: "ax" }, cols[0]), h("div", { class: "ax" }, cols[1]),
    h("div", { class: "ax v" }, rowsLbl[0]), cells[0], cells[1],
    h("div", { class: "ax v" }, rowsLbl[1]), cells[2], cells[3]);

  let body;
  if (UI.pa === "ic") {
    const by = (k) => open.filter((t) => Prio.icQuadrant(t) === k).sort(Prio.byImportanceThenDue);
    const un = by("unclassified");
    body = [
      grid(["Ringan", "Sedang · Berat"], ["Tinggi · Normal", "Rendah"],
        ["quick", "major", "fill", "low"].map((k) => quad(IC_QUADS[k], by(k), impMeta))),
      un.length ? h("div", { class: "strip" },
        h("div", { class: "strip-h" }, h("b", {}, `Unclassified · ${un.length}`)),
        un.map((t) => prow(t, "isi Complexity ▸", "muted"))) : null];
  } else {
    const by = (k) => open.filter((t) => Prio.eisQuadrant(t, blocks, now) === k).sort(Prio.byDue);
    const urgMeta = (t) => [Prio.dueText(t, blocks, now), Prio.isUrgent(t, blocks, now) ? "red" : ""];
    const nd = by("nodeadline").sort(Prio.byImportanceThenDue);
    const chip = (label, d, t) => h("button", { class: "chip-btn", title: `Deadline ${fmtDate(isoDate(d))} (bukan jadwal)`, onclick: () => setDue(t, d) }, label);
    body = [
      grid(["Mendesak", "Tidak mendesak"], ["Penting", "Tidak penting"],
        ["do", "schedule", "minimize", "review"].map((k) => quad(EIS_QUADS[k], by(k), urgMeta))),
      nd.length ? h("div", { class: "strip" },
        h("div", { class: "strip-h" }, h("b", {}, `Belum ada deadline · ${nd.length}`)),
        nd.map((t) => h("div", { class: "row" }, h("div", { class: "grow", style: { minWidth: 0 } }, prow(t, IMPORTANCE[Prio.importance(t)], "muted")),
          h("span", { class: "muted small", style: { whiteSpace: "nowrap" } }, `${GL.flag} Tetapkan deadline:`),
          chip("Hari ini", new Date(), t), chip("Besok", addDays(new Date(), 1), t), chip("Minggu ini", endOfWeek(), t)))) : null];
  }
  return h("section", { class: "panel pa" },
    h("div", { class: "row" }, h("h2", { class: "grow" }, "Priority Analysis"),
      h("div", { class: "tabs", role: "group", "aria-label": "Jenis matrix" }, tab("ic", "Impact–Complexity"), tab("eis", "Eisenhower"))),
    body);
}

/* ------------------------------------------------------------------ Calendar (minggu) */
function calendarView() {
  const start = UI.week, days = [...Array(7)].map((_, i) => addDays(start, i)), now = new Date();
  const end = addDays(start, 6);
  const range = start.getMonth() === end.getMonth()
    ? `${start.getDate()}–${end.getDate()} ${BULAN_L[end.getMonth()]} ${end.getFullYear()}`
    : `${start.getDate()} ${BULAN[start.getMonth()]} – ${end.getDate()} ${BULAN[end.getMonth()]} ${end.getFullYear()}`;
  const inLoop = (t) => !UI.calLoop || t.project_id === UI.calLoop;
  const pool = tasks().filter((t) => inLoop(t) && !archived(t) && t.status !== "done" && !Stale.isWaiting(t) && !nextBlock(t.id));
  const H = (DAY_END - DAY_START) * HOUR_PX;

  const dayCol = (d) => {
    const col = h("div", { class: "day" + (sameDay(d, now) ? " today" : ""), style: { height: H + "px" },
      ondragover: (e) => { e.preventDefault(); col.classList.add("over"); },
      ondragleave: () => col.classList.remove("over"),
      ondblclick: (e) => {
        if (e.target !== col) return; // bukan di atas blok
        const y = e.clientY - col.getBoundingClientRect().top;
        const mins = DAY_START * 60 + Math.max(0, Math.floor(((y / HOUR_PX) * 60) / 30) * 30);
        const s = new Date(d); s.setHours(0, mins, 0, 0);
        if (s <= new Date()) { toast("Waktu itu sudah lewat."); return; }
        quickScheduleModal(s);
      },
      ondrop: (e) => {
        e.preventDefault(); col.classList.remove("over");
        const y = e.clientY - col.getBoundingClientRect().top;
        const mins = DAY_START * 60 + Math.max(0, Math.round(((y / HOUR_PX) * 60) / 15) * 15);
        const s = new Date(d); s.setHours(0, mins, 0, 0);
        if (s <= new Date()) { toast("Waktu itu sudah lewat."); return; }
        const [kind, id] = e.dataTransfer.getData("text/plain").split(":");
        if (kind === "task" && S.tasks[id]) {
          const m = S.tasks[id].estimate_min || 60, c = capCheck(s, m), nb = newBlock(id, s, m);
          warnClash(s.getTime(), s.getTime() + m * 60e3);
          write(nb); capToast(c, nb.b.id, m);
        } else if (kind === "block" && S.blocks[id]) {
          const b = S.blocks[id], t = S.tasks[b.task_id], len = (b.end_ts - b.start_ts) * 1000, op = W("PATCH", "/v1/blocks/" + id, { start: iso(s), end: iso(new Date(s.getTime() + len)) }, blockName(b));
          if (s.getTime() === b.start_ts * 1000) return;
          warnClash(s.getTime(), s.getTime() + len, id);
          if (sameDay(s, bStart(b)) && t && (ruleOf(t) || {}).time) { askScope(t, { time: `${pad(s.getHours())}:${pad(s.getMinutes())}` }, op); return; } // jamnya berubah; pindah hari = geser, hanya yang ini
          const c = capCheck(s, len / 60e3, id); write(op); capToast(c, id, len / 60e3);
        }
      } });
    const d0 = new Date(d); d0.setHours(0, 0, 0, 0); const d1 = addDays(d0, 1);
    const dayBlocks = Object.values(S.blocks).filter((b) => bStart(b) < d1 && bEnd(b) > d0 && !(S.tasks[b.task_id] && !inLoop(S.tasks[b.task_id])));
    const lanes = laneLayout(dayBlocks);
    for (const b of dayBlocks) {
      const bs = bStart(b), be = bEnd(b);
      const t = S.tasks[b.task_id];
      const ln = lanes.get(b.id) || { lane: 0, n: 1 };
      const cl = clashes(b.start_ts, b.end_ts, b.id);
      const p = t && S.projects[t.project_id], c = p ? p.color : "#D97757";
      const top = bs < d0 ? 0 : Math.max(0, ((bs.getHours() * 60 + bs.getMinutes() - DAY_START * 60) / 60) * HOUR_PX);
      const height = Math.min(H - top, Math.max(22, (((be - bs) / 60e3) / 60) * HOUR_PX - 3));
      const lanePos = ln.n > 1 ? { left: `calc(${(ln.lane * 100) / ln.n}% + 2px)`, right: "auto", width: `calc(${100 / ln.n}% - 4px)` } : {};
      const el = h("div", { class: "blk" + (height < 50 ? " compact" : "") + (height < 30 ? " tiny" : "") + (cl.length ? " clash" : ""), draggable: "true",
        title: `${t ? t.title : b.title || "Blok"} · ${hm(bs)}–${hm(be)}${cl.length ? "\n" + clashText(cl) : ""}`,
        style: Object.assign({ top: top + "px", height: height + "px", background: mix(c, "#FFFFFF", 0.78), color: mix(c, "#000000", 0.45), opacity: be < now ? 0.55 : 1 }, lanePos),
        ondragstart: (e) => e.dataTransfer.setData("text/plain", "block:" + b.id),
        onclick: () => { if (UI.justResized) return; if (t) { UI.open = t.id; render(true); } } },
        height < 50 ? null : h("small", {}, b.ring ? icon("ring") : null, `${hm(bs)}–${hm(be)}`), h("b", {}, cl.length ? h("span", { class: "clash-ic", "aria-label": "Bentrok" }, `${GL.warn} `) : null, height < 50 && b.ring ? icon("ring") : null, t ? t.title : b.title || "Blok waktu", repIcon(t)));
      if (be > now) el.append(h("div", { class: "blk-resize", title: "Tarik untuk ubah durasi", onmousedown: (e) => startResize(e, b, el) }));
      col.append(el);
    }
    if (sameDay(d, now) && now.getHours() >= DAY_START && now.getHours() < DAY_END) {
      col.append(h("div", { class: "nowline", style: { top: (((now.getHours() - DAY_START) * 60 + now.getMinutes()) / 60) * HOUR_PX + "px" } }));
    }
    return col;
  };

  const loads = dayLoads(), co = cicilOpts();
  const dayCap = (d) => { const n = loads[isoDate(d)] || 0, c = Plan.cap(isoDate(d), co); return n ? h("small", { class: c && n > c ? "over" : "", title: "Sesi Timeloo hari ini dari kapasitasnya" }, c ? `${jamN(n)} / ${jamN(c)} jam` : `${jamN(n)} jam`) : h("small", {}, "\u00a0"); };
  return h("div", {},
    h("div", { class: "head" },
      h("h1", { style: { flex: "0 0 auto" } }, "Calendar"),
      h("div", { class: "row", style: { flex: "1 1 auto" } },
        h("button", { class: "btn", "aria-label": "Minggu sebelumnya", onclick: () => { UI.week = addDays(UI.week, -7); render(true); } }, "‹"),
        h("span", { style: { fontWeight: 600, padding: "0 6px" } }, range),
        h("button", { class: "btn", "aria-label": "Minggu berikutnya", onclick: () => { UI.week = addDays(UI.week, 7); render(true); } }, "›"),
        h("button", { class: "btn ghost", onclick: () => { UI.week = mondayOf(new Date()); render(true); } }, "Minggu ini")),
      h("div", { style: { width: "180px" } }, dropdown([{ value: "", label: "Semua Loop" }, ...projects().map((p) => ({ value: p.id, label: p.name, color: safeColor(p.color) }))], UI.calLoop || "", (v) => { UI.calLoop = v || null; render(true); }, "Saring Loop"))),
    h("div", { class: "cal-wrap" },
      h("aside", { class: "pool", "aria-label": "Belum dijadwalkan" },
        h("div", { class: "col-h" }, h("span", {}, "Belum dijadwalkan"), h("span", {}, String(pool.length))),
        pool.length ? pool.map(card) : h("div", { class: "muted", style: { padding: "4px" } }, "Semua task sudah dijadwalkan."),
        h("input", { class: "quick", id: "quick-pool", placeholder: "+ Task baru", "aria-label": "Tambah task baru",
          onkeydown: (e) => {
            if (e.key !== "Enter" || !e.target.value.trim()) return;
            const title = e.target.value.trim(); e.target.value = ""; UI.focus = "quick-pool";
            write(newTask(title, { status: "todo", project_id: UI.calLoop || null }));
          } })),
      h("section", { class: "week", "aria-label": "Grid minggu" },
        h("div", { class: "days" }, h("div", { class: "gut" }),
          days.map((d) => h("div", { class: sameDay(d, now) ? "today" : "" }, h("b", {}, HARI[d.getDay()]), " " + d.getDate(), dayCap(d)))),
        h("div", { class: "grid", id: "cal-scroll" },
          h("div", { class: "hours", style: { height: H + "px" } },
            [...Array(DAY_END - DAY_START + 1)].map((_, i) => h("span", { style: { top: i * HOUR_PX + "px" } }, `${pad(DAY_START + i)}.00`))),
          days.map(dayCol)),
        h("div", { class: "muted", style: { fontSize: "12px", paddingTop: "10px" } }, "Rapat dari Google Calendar hanya tampil di HP."))));
}

function quickScheduleModal(start) {
  const title = h("input", { class: "input", id: "qs-title", placeholder: "Mis. Revisi Bab 3" });
  let projVal = UI.calLoop || "";
  const proj = dropdown(projOptions(), projVal, (v) => { projVal = v; }, "Loop");
  const kindBox = h("div"); let kind = "reminder";
  const paintKind = () => kindBox.replaceChildren(kindSeg(kind, (k) => { kind = k; paintKind(); })); paintKind();
  const close = () => { UI.modalEl = null; render(true); };
  const when = h("div", { class: "muted" }), paintWhen = () => { when.textContent = `${HARI_L[start.getDay()]}, ${start.getDate()} ${BULAN_L[start.getMonth()]} · ${hm(start)}–${hm(new Date(start.getTime() + 3600e3))} · durasi bisa diubah dengan menarik tepi bawah blok`; }; paintWhen();
  const cap = capBox(() => [start, 60], (d) => { start = d; paintWhen(); }), rep = repeatForm({ freq: null }, isoDate(start), { none: true, noTime: true });
  const create = () => {
    const t = title.value.trim(); if (!t) { toast("Isi judul task."); return; }
    const v = rep.get(); if (v === false) return;
    if (v) { v.time = `${pad(start.getHours())}:${pad(start.getMinutes())}`; start = new Date(Repeat.first({ ...v, start_date: isoDate(start) }, isoDate(start)) + "T" + v.time); }
    const m = 60, task = newTask(t, { kind, status: "todo", project_id: projVal || null, estimate_min: m }); close();
    warnClash(start.getTime(), start.getTime() + m * 60e3);
    const ops = [task, newBlock(task.b.id, start, m)];
    // task pertama dibuat sebagai task biasa, jadi langsung terlihat walau mulainya masih lama
    if (v) undoToast(`${Repeat.label(v)}. Mulai ${fmtDate(isoDate(start))}`, write([...ops, W("POST", "/v1/repeats", { ...ruleBody(task.b, v, isoDate(start)), task_id: task.b.id }, t)])); else write(ops);
  };
  title.addEventListener("keydown", (e) => { if (e.key === "Enter") create(); });
  UI.modalEl = h("div", { class: "scrim", style: { justifyContent: "center", alignItems: "center" }, onclick: close },
    h("div", { class: "modal", style: { width: "440px" }, role: "dialog", tabindex: "-1", "aria-label": "Task baru terjadwal", onclick: (e) => e.stopPropagation() },
      h("h2", { style: { fontSize: "22px" } }, "Task baru"),
      when, field("Judul", title), h("div", { class: "field" }, h("span", {}, "Jenis"), kindBox), field("Loop", proj), h("div", { class: "field" }, h("span", {}, "Ulangi"), rep.el), cap,
      h("div", { class: "row", style: { justifyContent: "flex-end" } }, h("button", { class: "btn", onclick: close }, "Batal"), h("button", { class: "btn primary", onclick: create }, "Buat & jadwalkan"))));
  UI.focus = "qs-title"; render(true);
}

/* Tarik tepi bawah blok untuk ubah durasi (kelipatan 30 menit, minimal 30 menit). */
function startResize(e, b, el) {
  e.preventDefault(); e.stopPropagation();
  el.draggable = false; UI.resizing = true;
  const startY = e.clientY, h0 = el.offsetHeight, bs = bStart(b);
  const origMin = (b.end_ts - b.start_ts) / 60;
  const dayEndMin = (DAY_END - bs.getHours()) * 60 - bs.getMinutes();
  let mins = origMin;
  const tip = h("div", { class: "blk-tip" }); el.parentElement.append(tip);
  const show = () => { tip.style.top = el.offsetTop + el.offsetHeight + 3 + "px"; tip.textContent = `${hm(bs)}–${hm(new Date(bs.getTime() + mins * 60e3))} · ${mins} mnt`; };
  show();
  const move = (ev) => {
    const raw = origMin + ((ev.clientY - startY) / HOUR_PX) * 60;
    mins = Math.min(Math.max(30, Math.round(raw / 30) * 30), Math.max(30, dayEndMin));
    el.style.height = Math.max(22, (mins / 60) * HOUR_PX - 3) + "px"; show();
  };
  const up = () => {
    document.removeEventListener("mousemove", move); document.removeEventListener("mouseup", up);
    UI.resizing = false; UI.justResized = true; setTimeout(() => { UI.justResized = false; }, 50);
    if (mins === origMin) { render(true); return; }
    warnClash(b.start_ts * 1000, (b.start_ts + mins * 60) * 1000, b.id);
    const op = W("PATCH", "/v1/blocks/" + b.id, { end: iso(new Date(bs.getTime() + mins * 60e3)) }, blockName(b)), t = S.tasks[b.task_id], c = mins > origMin ? capCheck(bs, mins, b.id) : null;
    if (ruleOf(t)) askScope(t, { estimate_min: mins }, op); else { write(op); capToast(c, b.id, mins); render(true); }
  };
  document.addEventListener("mousemove", move); document.addEventListener("mouseup", up);
}

/* ------------------------------------------------------------------ Pomodoro (timer berjalan di Rust) */
const POMO_LABEL = { focus: "Fokus", break: "Istirahat", long: "Istirahat panjang" };
UI.pomo = { active: false, config: { focus_min: 25, break_min: 5, long_min: 15, every: 4 } };
const pomoLeft = () => (UI.pomo.paused_left_ms ? UI.pomo.paused_left_ms : UI.pomo.ends_ms - Date.now());
const mmss = (ms) => { const s = Math.max(0, Math.round(ms / 1000)); return `${pad(Math.floor(s / 60))}:${pad(s % 60)}`; };
const pomoInvoke = (cmd, args) => (TAURI ? TAURI.invoke(cmd, args).catch((e) => toast(String(e))) : Promise.resolve(null));

function pomoStart(task) {
  if (!TAURI) { toast("Timer fokus hanya ada di aplikasi Windows."); return; }
  pomoInvoke("pomo_start", { taskId: task ? task.id : null, title: task ? task.title : "" });
}

function pomoCard() {
  const p = UI.pomo, c = p.config;
  if (!p.active) {
    const cfg = UI.pomoCfg ? h("div", { class: "pomo-cfg" },
      [["focus_min", "Fokus"], ["break_min", "Istirahat"], ["long_min", "Panjang"]].map(([k, label]) =>
        h("label", {}, h("span", {}, label), h("input", { class: "input", type: "number", min: "1", max: "180", id: "pc-" + k, value: String(c[k]) }))),
      h("button", { class: "btn primary", style: { height: "32px" }, onclick: () => {
        const v = (k) => Math.max(1, Number(document.getElementById("pc-" + k).value) || 1);
        pomoInvoke("pomo_config", { focusMin: v("focus_min"), breakMin: v("break_min"), longMin: v("long_min"), every: c.every });
        UI.pomoCfg = false; render(true);
      } }, "Simpan")) : null;
    return h("div", { class: "pomo idle" },
      h("div", { class: "row" },
        h("button", { class: "pomo-go", onclick: pomoPick, title: "Mulai fokus" }, `${GL.tomat} Fokus`),
        h("button", { class: "pomo-set", title: "Atur durasi", "aria-expanded": UI.pomoCfg ? "true" : "false",
          onclick: () => { UI.pomoCfg = !UI.pomoCfg; render(true); } }, `${c.focus_min}/${c.break_min}`)),
      cfg);
  }
  const t = p.task_id && S.tasks[p.task_id];
  return h("div", { class: "pomo " + p.phase },
    h("div", { class: "pomo-h" }, h("span", {}, POMO_LABEL[p.phase] || "Fokus"), h("span", {}, GL.tomat.repeat(Math.min(p.done, 8)) || "")),
    h("div", { class: "pomo-time", id: "pomo-time" }, mmss(pomoLeft())),
    h("button", { class: "pomo-task", disabled: !t, onclick: () => { if (t) { UI.open = t.id; render(true); } } }, t ? t.title : (p.title || "Fokus umum")),
    h("div", { class: "row" },
      h("button", { class: "btn", style: { height: "30px", flex: 1 }, onclick: () => pomoInvoke(p.paused_left_ms ? "pomo_resume" : "pomo_pause") }, p.paused_left_ms ? "Lanjut" : "Jeda"),
      h("button", { class: "btn", style: { height: "30px", flex: 1 }, onclick: () => pomoInvoke("pomo_skip") }, "Lewati"),
      h("button", { class: "btn", style: { height: "30px", flex: 1 }, onclick: () => pomoInvoke("pomo_stop") }, "Stop")));
}

function pomoTaskRow(t) {
  const p = UI.pomo, mine = p.active && p.task_id === t.id, fc = focusCount(t.id);
  const mins = Object.values(S.focus || {}).filter((f) => f.task_id === t.id).reduce((a, f) => a + f.minutes, 0);
  return h("div", { class: "row pomo-row" },
    mine ? h("span", { class: "pomo-live" }, `${POMO_LABEL[p.phase]} · `, h("b", { id: "pomo-time-task" }, mmss(pomoLeft())))
      : h("button", { class: docked() || Stale.isWaiting(t) || staleList().some((y) => y.task.id === t.id) ? "btn" : "btn primary", style: { height: "34px" }, onclick: () => pomoStart(t) }, `${GL.play} Fokus ${p.config.focus_min} mnt`),
    fc ? h("span", { class: "muted", style: { fontSize: "12px", marginLeft: "auto" } }, `${GL.tomat} ${fc} · ${mins} mnt fokus`) : null);
}

/* ------------------------------------------------------------------ Daily Life (baris aktivitas + panel detail) */
const pomoPct = () => {
  const p = UI.pomo; if (!p.active) return 0;
  const total = Math.max(1, p.ends_ms - p.started_ms);
  return Math.round(Math.min(1, Math.max(0, 1 - pomoLeft() / total)) * 100);
};
function focusToday() {
  const d0 = new Date(); d0.setHours(0, 0, 0, 0);
  const seen = new Set(), list = [];
  for (const f of Object.values(S.focus)) {
    if (seen.has(f.id) || f.end_ts * 1000 < d0.getTime()) continue;
    seen.add(f.id); list.push(f);
  }
  return list.sort((a, b) => b.end_ts - a.end_ts);
}
function activityRow({ key, iconName, tint, name, primary, primaryId, support, pct, barId, actions }) {
  const open = UI.dailyPanel === key;
  return h("div", { class: "act-row" + (open ? " on" : "") },
    h("div", { class: "act-ic", style: { background: tint[0], color: tint[1] } }, icon(iconName)),
    h("div", { class: "act-main" },
      h("span", { class: "act-name" }, name),
      h("span", { class: "act-primary", id: primaryId || null }, primary),
      h("span", { class: "act-sup" }, support)),
    pct == null ? h("div", { class: "act-bar-sp" }) : h("div", { class: "act-bar" }, h("i", { id: barId || null, style: { width: pct + "%" } })),
    h("div", { class: "act-actions" }, actions),
    h("button", { class: "act-more", "aria-label": `Detail ${name}`, "aria-expanded": open ? "true" : "false",
      onclick: () => { UI.dailyPanel = open ? null : key; render(true); } }, icon("chevR")));
}
function focusRow() {
  const p = UI.pomo, c = p.config, list = focusToday();
  const t = p.task_id && S.tasks[p.task_id];
  if (!p.active) {
    return activityRow({ key: "focus", iconName: "timer", tint: ["#F6E3D9", "#A34A2B"], name: "FOCUS",
      primary: `${pad(c.focus_min)}:00`, support: list.length ? `Siap fokus · ${list.length} ${GL.tomat} hari ini` : "Siap fokus",
      pct: 0, actions: [h("button", { class: "btn", onclick: pomoPick }, `Mulai ${c.focus_min} mnt`)] });
  }
  const paused = !!p.paused_left_ms, cur = p.phase === "focus" ? p.done + 1 : p.done;
  const what = p.phase === "focus" ? (t ? t.title : p.title || "Fokus umum") : POMO_LABEL[p.phase];
  return activityRow({ key: "focus", iconName: "timer", tint: p.phase === "focus" ? ["#F6E3D9", "#A34A2B"] : ["#E4EDDC", "#3F6A28"], name: "FOCUS",
    primary: mmss(pomoLeft()), primaryId: "dl-focus-time",
    support: `${paused ? "Dijeda · " : ""}${GL.tomat} ${cur}/${c.every} · ${what}`, pct: pomoPct(), barId: "dl-focus-bar",
    actions: [
      h("button", { class: "btn", onclick: () => pomoInvoke(paused ? "pomo_resume" : "pomo_pause") }, paused ? "Lanjut" : "Jeda"),
      h("button", { class: "btn ghost muted-btn", onclick: () => pomoInvoke("pomo_skip") }, "Lewati"),
      h("button", { class: "btn ghost danger-txt", onclick: () => pomoInvoke("pomo_stop") }, "Stop")] });
}
function focusPanel() {
  const list = focusToday(), mins = list.reduce((a, f) => a + f.minutes, 0), c = UI.pomo.config;
  const name = (f) => (f.task_id && S.tasks[f.task_id] ? S.tasks[f.task_id].title : "Fokus umum");
  return h("aside", { class: "dl-panel", "aria-label": "Detail Focus" },
    h("div", { class: "row", style: { justifyContent: "space-between" } },
      h("h2", { style: { fontSize: "22px" } }, "Focus"),
      h("button", { class: "x", "aria-label": "Tutup", onclick: () => { UI.dailyPanel = null; render(true); } }, GL.x)),
    h("div", {}, `${list.length} ${GL.tomat} · ${mins} mnt fokus hari ini`),
    h("section", {}, h("h3", { class: "dl-lbl" }, "RIWAYAT HARI INI"),
      list.length ? list.map((f) => h("div", { class: "dl-log" },
        h("span", { class: "muted", style: { width: "52px" } }, hm(new Date(f.end_ts * 1000))),
        h("span", { class: "grow ellip" }, name(f)), h("span", { class: "muted" }, `${f.minutes} mnt`)))
        : h("div", { class: "muted", style: { fontSize: "13px" } }, `Belum ada ${GL.tomat} hari ini.`)),
    h("div", { class: "muted", style: { fontSize: "12px", marginTop: "auto" } },
      `${c.focus_min} / ${c.break_min} · panjang ${c.long_min} tiap ${c.every} ${GL.tomat} · `,
      h("button", { class: "linkbtn", onclick: () => { UI.view = "settings"; render(true); } }, "ubah di Settings"),
      h("div", { style: { marginTop: "4px" } }, `Fokus untuk task tertentu: buka task → ${GL.play} Fokus.`)));
}
function dailyView() {
  const now = new Date();
  return h("div", { class: "daily" },
    h("div", { class: "daily-rows" },
      h("div", { class: "head" }, h("h1", { style: { flex: "0 0 auto" } }, "Daily Life"),
        h("span", { class: "muted", style: { fontSize: "14px" } }, `${HARI_L[now.getDay()]}, ${now.getDate()} ${BULAN_L[now.getMonth()]}`)),
      h("div", { class: "act-list" }, hydRow(), sleepRow(), focusRow())),
    UI.dailyPanel === "hyd" ? hydPanel() : UI.dailyPanel === "sleep" ? sleepPanel() : UI.dailyPanel === "focus" ? focusPanel() : null);
}

/* ------------------------------------------------------------------ Daily Life: data hidrasi & tidur
   Dicatat langsung di layar (optimistis), lalu dikirim ke server lewat antrean yang sama (store.js)
   supaya tetap aman saat offline dan tidak dobel (setiap catatan punya id sendiri). */
const uid = Store.newId;
const nowS = () => Math.floor(Date.now() / 1000);
const pref = (k, d) => { const v = Number(S.prefs && S.prefs[k] && S.prefs[k].value); return v > 0 ? v : d; };
const setPref = (key, value) => write(W("PUT", "/v1/prefs/" + key, { value }, "Pengaturan"));
const mlPerSip = () => pref("hydration.ml_per_sip", 20);
const targetMl = () => pref("hydration.target_ml", 2000);
const dayStart = (d = new Date()) => { const x = new Date(d); x.setHours(0, 0, 0, 0); return x; };
const fmtDur = (sec) => { const m = Math.max(0, Math.round(sec / 60)); return `${Math.floor(m / 60)} j ${pad(m % 60)} m`; };

// --- hidrasi
function hydToday() {
  const d0 = dayStart().getTime() / 1000;
  return Object.values(S.hydration || {}).filter((r) => r.ts >= d0).sort((a, b) => b.ts - a.ts);
}
const hydSum = (rows) => ({ sips: rows.reduce((a, r) => a + r.sips, 0), ml: rows.reduce((a, r) => a + r.sips * r.ml_per_sip, 0) });
function addSip() {
  write(W("POST", "/v1/hydration", { id: uid("pch"), ts: nowS(), sips: 1, ml_per_sip: mlPerSip() }, "Teguk")); render(true);
}
const removeHyd = (ids, msg) => { write(ids.map((id) => W("DELETE", "/v1/hydration/" + id, undefined, "Teguk")), msg); render(true); };
function undoSip() { const last = hydToday()[0]; if (last) removeHyd([last.id]); else toast("Belum ada teguk hari ini."); }
/** Teguk yang berdekatan (≤ 2 menit) digabung jadi satu baris di riwayat. */
function hydGroups(rows) {
  const out = [];
  for (const r of rows) {
    const g = out[out.length - 1];
    if (g && g.first - r.ts <= 120) { g.ids.push(r.id); g.sips += r.sips; g.ml += r.sips * r.ml_per_sip; g.first = r.ts; }
    else out.push({ ts: r.ts, first: r.ts, ids: [r.id], sips: r.sips, ml: r.sips * r.ml_per_sip });
  }
  return out;
}

// --- tidur
const sleepEff = (r) => [r.actual_sleep_ts ?? r.sleep_ts, r.actual_wake_ts ?? r.wake_ts];
const activeSleep = () => Object.values(S.sleep || {}).find((r) => r.wake_ts == null);
const doneSleeps = () => Object.values(S.sleep || {}).filter((r) => r.wake_ts != null).sort((a, b) => sleepEff(b)[1] - sleepEff(a)[1]);
function sleepToggle() {
  const a = activeSleep();
  if (a) {
    const ts = nowS();
    if (ts <= sleepEff(a)[0]) { toast("Waktu bangun harus setelah waktu tidur."); return; }
    write(W("POST", `/v1/sleep/${a.id}/wake`, { ts }, "Tidur"));
    toast(`Tidur tercatat · ${fmtDur(ts - sleepEff(a)[0])}`);
  } else {
    write(W("POST", "/v1/sleep/start", { id: uid("pcs"), ts: nowS() }, "Tidur"));
  }
  render(true);
}
/** Jam "hh:mm" → timestamp terdekat dengan acuan (bisa melewati tengah malam). */
function nearTs(refTs, hhmm) {
  const m = /^(\d{1,2})[.:](\d{2})$/.exec((hhmm || "").trim()); if (!m || +m[1] > 23 || +m[2] > 59) return null;
  const d = new Date(refTs * 1000); d.setHours(+m[1], +m[2], 0, 0);
  let ts = Math.floor(d.getTime() / 1000);
  if (ts - refTs > 12 * 3600) ts -= 86400; else if (refTs - ts > 12 * 3600) ts += 86400;
  return ts;
}
function patchSleep(r, field, hhmm) {
  const ref = field === "actual_sleep_ts" ? r.sleep_ts : r.wake_ts;
  const ts = hhmm === null ? null : nearTs(ref, hhmm);
  if (hhmm !== null && ts == null) { toast("Format jam hh:mm, mis. 23:30"); return; }
  const next = Object.assign({}, r, { [field]: ts }), [s, w] = sleepEff(next);
  if (w != null && (w <= s || w - s > 86400)) { toast("Waktu bangun harus setelah waktu tidur (maks. 24 jam)."); render(true); return; }
  write(W("PATCH", "/v1/sleep/" + r.id, { [field]: ts }, "Tidur")); render(true);
}
const deleteSleep = (r) => { write(W("DELETE", "/v1/sleep/" + r.id, undefined, "Tidur"), "Catatan tidur dihapus"); render(true); };
const dayName = (ts) => { const d = new Date(ts * 1000); return `${HARI[d.getDay()]} ${d.getDate()}`; };

// --- aksi cepat dari widget / Toki (lewat event Tauri, dijalankan di jendela utama)
function dailyAction(kind) {
  if (!S.token) return;
  if (kind.startsWith("voice:")) miniAction(kind.slice(6));
  else if (kind === "sip") addSip();
  else if (kind === "undo") undoSip();
  else if (kind === "sleep") sleepToggle();
  else if (/^(got|chase):/.test(kind)) { // jawaban tagihan dari Toki / widget
    const t = S.tasks[kind.split(":")[1]]; if (!t || !Stale.isWaiting(t)) return;
    UI.open = null; UI.view = "today"; UI.modalEl = null; if (TAURI) TAURI.invoke("open_main").catch(() => {});
    if (kind.startsWith("got")) gotReply(t); else { Stale.unlater("chase:" + t.id); UI.chaseOpen = t.id; UI.focus = "msg-" + t.id; render(true); }
  } else if (/^(done|move):/.test(kind)) { // jawaban "sudah?" dari Toki / widget
    const id = kind.slice(5), x = staleList().find((y) => y.task.id === id);
    if (!x) return;
    if (kind.startsWith("done")) { markDone(x.task); if (UI.modalEl && TAURI) TAURI.invoke("open_main").catch(() => {}); } // "Berikutnya apa?" perlu jendela utama
    else { UI.open = null; UI.view = "today"; moveModal(x.task, x.block); if (TAURI) TAURI.invoke("open_main").catch(() => {}); }
  }
}
if (window.__TAURI__ && window.__TAURI__.event) window.__TAURI__.event.listen("daily-action", (e) => dailyAction(e.payload));

// --- baris & panel
const ICON_DROP = '<svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M12 3c3 4 6 7 6 11a6 6 0 0 1-12 0c0-4 3-7 6-11z"/></svg>';
const ICON_MOON = '<svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M20 14.5A8 8 0 1 1 9.5 4a6.5 6.5 0 0 0 10.5 10.5z"/></svg>';
ICON.drop = ICON_DROP; ICON.moon = ICON_MOON;

function hydRow() {
  const sum = hydSum(hydToday()), tgt = targetMl();
  return activityRow({ key: "hyd", iconName: "drop", tint: ["#F6E3D9", "#A34A2B"], name: "HYDRATION",
    primary: `${sum.sips} teguk`, support: `≈ ${sum.ml.toLocaleString("id-ID")} / ${tgt.toLocaleString("id-ID")} ml${sum.ml >= tgt ? " · target tercapai ${GL.ok}" : ""}`,
    pct: Math.min(100, Math.round((sum.ml / tgt) * 100)),
    actions: [h("button", { class: "btn primary", onclick: addSip }, "+1 teguk"),
      h("button", { class: "btn ghost muted-btn", onclick: undoSip, disabled: !sum.sips }, "Urungkan")] });
}
function sleepRow() {
  const a = activeSleep(), last = doneSleeps()[0];
  let primary = "—", support = "Belum ada catatan tidur";
  if (a) { primary = fmtDur(nowS() - sleepEff(a)[0]); support = `Sedang tidur · sejak ${hm(new Date(sleepEff(a)[0] * 1000))}`; }
  else if (last) { const [s, w] = sleepEff(last); primary = fmtDur(w - s); support = `Tidur ${hm(new Date(s * 1000))} · Bangun ${hm(new Date(w * 1000))}`; }
  return activityRow({ key: "sleep", iconName: "moon", tint: ["#E3E8EF", "#3E5675"], name: "SLEEP", primary, support, pct: null,
    actions: [h("button", { class: "btn dark", onclick: sleepToggle }, a ? "Wake" : "Sleep")] });
}
function bars(vals, labels, color, dim, fmt) {
  const max = Math.max(1, ...vals);
  return h("div", { class: "dl-bars", role: "img", "aria-label": labels.map((l, i) => `${l}: ${fmt(vals[i])}`).join(", ") },
    vals.map((v, i) => h("div", { class: "dl-bar", title: `${labels[i]} · ${fmt(v)}` },
      h("div", { class: "dl-bar-box" }, h("i", { style: { height: Math.max(3, Math.round((v / max) * 52)) + "px", background: i === vals.length - 1 ? color : dim } })),
      h("span", {}, labels[i]))));
}
function panelHead(title) {
  return h("div", { class: "row", style: { justifyContent: "space-between" } }, h("h2", { style: { fontSize: "22px" } }, title),
    h("button", { class: "x", "aria-label": "Tutup", onclick: () => { UI.dailyPanel = null; render(true); } }, GL.x));
}
function hydPanel() {
  const rows = hydToday(), sum = hydSum(rows), tgt = targetMl();
  const days = [...Array(7)].map((_, i) => { const d = dayStart(); d.setDate(d.getDate() - (6 - i)); return d; });
  const perDay = days.map((d) => { const a = d.getTime() / 1000, b = a + 86400;
    return hydSum(Object.values(S.hydration || {}).filter((r) => r.ts >= a && r.ts < b)).ml; });
  return h("aside", { class: "dl-panel", "aria-label": "Detail Hydration" }, panelHead("Hydration"),
    h("div", {}, `${sum.sips} teguk ≈ ${sum.ml.toLocaleString("id-ID")} ml · `, h("span", { class: "muted" }, `${Math.round((sum.ml / tgt) * 100)}% dari ${tgt.toLocaleString("id-ID")} ml`)),
    h("section", {}, h("h3", { class: "dl-lbl" }, "HARI INI"),
      rows.length ? hydGroups(rows).map((g) => h("div", { class: "dl-log" },
        h("span", { class: "muted", style: { width: "52px" } }, hm(new Date(g.ts * 1000))),
        h("span", { class: "grow" }, `+${g.sips} teguk`), h("span", { class: "muted" }, `≈ ${g.ml} ml`),
        h("button", { class: "x", style: { width: "24px", height: "22px" }, "aria-label": `Hapus catatan ${hm(new Date(g.ts * 1000))}`, onclick: () => removeHyd(g.ids, `${g.sips} teguk dihapus`) }, GL.x)))
        : h("div", { class: "muted", style: { fontSize: "13px" } }, "Belum ada teguk hari ini.")),
    h("section", {}, h("h3", { class: "dl-lbl" }, "7 HARI · ml"), bars(perDay, days.map((d) => HARI[d.getDay()]), "#D97757", "#EBC9B8", (v) => `${v} ml`)),
    h("div", { class: "muted", style: { fontSize: "12px", marginTop: "auto" } }, `1 teguk ≈ ${mlPerSip()} ml (estimasi pribadi) · `,
      h("button", { class: "linkbtn", onclick: () => { UI.view = "settings"; render(true); } }, "ubah di Settings")));
}
function timeField(r, field, label, pressedTs) {
  const val = r[field] != null ? r[field] : field === "actual_sleep_ts" ? r.sleep_ts : r.wake_ts;
  const edited = r[field] != null;
  return h("div", { class: "dl-time" },
    h("span", { class: "muted" }, label),
    h("input", { class: "input", style: { width: "76px", height: "32px", textAlign: "center" }, value: val != null ? hm(new Date(val * 1000)).replace(".", ":") : "", "aria-label": label,
      disabled: val == null, onchange: (e) => patchSleep(r, field, e.target.value) }),
    h("span", { class: "muted", style: { fontSize: "12px" } }, pressedTs != null ? `ditekan ${hm(new Date(pressedTs * 1000))}` : "belum"),
    edited ? h("button", { class: "linkbtn", style: { fontSize: "12px" }, onclick: () => patchSleep(r, field, null) }, "pakai waktu tombol") : null);
}
function sleepPanel() {
  const a = activeSleep(), done = doneSleeps(), cur = a || done[0];
  const nights = [...Array(7)].map((_, i) => { const d = dayStart(); d.setDate(d.getDate() - (6 - i)); return d; });
  const perNight = nights.map((d) => { const a0 = d.getTime() / 1000, b0 = a0 + 86400;
    return done.filter((r) => { const w = sleepEff(r)[1]; return w >= a0 && w < b0; }).reduce((t, r) => t + (sleepEff(r)[1] - sleepEff(r)[0]) / 3600, 0); });
  const add = UI.sleepAdd;
  return h("aside", { class: "dl-panel", "aria-label": "Detail Sleep" }, panelHead("Sleep"),
    cur ? h("section", {}, h("h3", { class: "dl-lbl" }, a ? "SESI BERJALAN" : "SESI TERAKHIR"),
      timeField(cur, "actual_sleep_ts", "Tidur", cur.sleep_ts),
      a ? null : timeField(cur, "actual_wake_ts", "Bangun", cur.wake_ts),
      a ? null : h("div", { class: "muted", style: { fontSize: "13px", paddingTop: "6px" } }, `Durasi ${fmtDur(sleepEff(cur)[1] - sleepEff(cur)[0])}`))
      : h("div", { class: "muted", style: { fontSize: "13px" } }, "Tekan Sleep sebelum tidur dan Wake setelah bangun."),
    h("section", {}, h("h3", { class: "dl-lbl" }, "RIWAYAT"),
      done.slice(0, 6).map((r) => { const [s, w] = sleepEff(r);
        return h("div", { class: "dl-log" }, h("span", { class: "grow" }, `${dayName(s)} → ${dayName(w)}`), h("span", {}, fmtDur(w - s)),
          h("button", { class: "x", style: { width: "24px", height: "22px" }, "aria-label": `Hapus sesi ${dayName(s)}`, onclick: () => deleteSleep(r) }, GL.x)); }),
      add ? h("div", { class: "dl-add" },
        h("input", { class: "input", id: "sa-date", type: "date", value: isoDate(addDays(new Date(), -1)), "aria-label": "Tanggal tidur" }),
        h("input", { class: "input", id: "sa-s", placeholder: "23:00", "aria-label": "Jam tidur", style: { width: "70px" } }),
        h("input", { class: "input", id: "sa-w", placeholder: "06:30", "aria-label": "Jam bangun", style: { width: "70px" } }),
        h("button", { class: "btn primary", onclick: () => {
          const v = (id) => document.getElementById(id).value, base = new Date(v("sa-date") + "T12:00:00");
          const sTs = nearTs(Math.floor(base.getTime() / 1000) + 11 * 3600, v("sa-s")), wTs0 = nearTs(Math.floor(base.getTime() / 1000) + 18 * 3600, v("sa-w"));
          if (sTs == null || wTs0 == null) { toast("Isi jam tidur & bangun (hh:mm)."); return; }
          const wTs = wTs0 <= sTs ? wTs0 + 86400 : wTs0;
          if (wTs - sTs > 86400) { toast("Sesi tidur maksimal 24 jam."); return; }
          write(W("POST", "/v1/sleep", { id: uid("pcm"), sleep_ts: sTs, wake_ts: wTs }, "Tidur")); UI.sleepAdd = false; render(true);
        } }, "Simpan"))
        : h("button", { class: "linkbtn", style: { fontSize: "13px", paddingTop: "8px" }, onclick: () => { UI.sleepAdd = true; render(true); } }, "+ Tambah sesi yang lupa dicatat")),
    h("section", {}, h("h3", { class: "dl-lbl" }, "7 MALAM · jam"), bars(perNight, nights.map((d) => HARI[d.getDay()]), "#4F6A8A", "#C4CFDC", (v) => `${v.toFixed(1)} jam`)));
}

/* ------------------------------------------------------------------ Settings */
UI.settings = null;
function loadSettings() {
  if (!TAURI) return;
  TAURI.invoke("app_settings").then((v) => { UI.settings = v; if (v && v.pomo) UI.pomo.config = v.pomo; render(true); }).catch(() => {});
}
function setSetting(key, value) {
  if (!TAURI) { toast("Pengaturan ini hanya ada di aplikasi Windows."); return; }
  if (UI.settings && key in UI.settings) UI.settings[key] = value;
  render(true);
  TAURI.invoke("set_setting", { key, value }).then(loadSettings).catch((e) => { toast(String(e)); loadSettings(); });
}
const sw = (on, label, onchange, disabled) => h("button", { class: "switch" + (on ? " on" : ""), role: "switch", "aria-checked": on ? "true" : "false",
  "aria-label": label, disabled: !!disabled, onclick: () => onchange(!on) }, h("i", {}));
const segc = (opts, val, onpick, disabled) => h("div", { class: "segc", role: "radiogroup" }, opts.map(([v, label]) =>
  h("button", { class: val === v ? "on" : "", role: "radio", "aria-checked": val === v ? "true" : "false", disabled: !!disabled, onclick: () => onpick(v) }, label)));
const srow = (title, desc, ctrl) => h("div", { class: "srow" }, h("div", { class: "grow" }, h("div", { class: "srow-t" }, title), desc ? h("div", { class: "srow-d" }, desc) : null), ctrl);
function prefNum(key, val, lo, hi, unit) {
  return h("label", { class: "row", style: { gap: "6px", fontSize: "13px", color: "var(--muted)" } },
    h("input", { class: "input snum", style: { width: "76px" }, type: "number", min: String(lo), max: String(hi), value: String(val), "aria-label": key,
      onchange: (e) => {
        const v = Math.round(Number(e.target.value));
        if (!(v >= lo && v <= hi)) { toast(`Nilai harus ${lo}–${hi}`); render(true); return; }
        setPref(key, v); render(true);
      } }), unit);
}
const sgroup = (name, rows, after) => h("section", { class: "sgroup" }, h("h2", {}, name), h("div", { class: "scard" }, rows), after);
function settingsView() {
  if (TAURI && !UI.settings && !UI.settingsLoading) { UI.settingsLoading = true; loadSettings(); }
  const st = UI.settings || { ring: true, widget: true, pet: false, close_to_tray: true, toki_scale: 1, autostart: false, pomo: UI.pomo.config };
  const off = !TAURI, c = st.pomo || UI.pomo.config;
  const pnum = (k, max) => h("input", { class: "input snum", type: "number", min: "1", max: String(max), value: String(c[k]), "aria-label": k, disabled: off,
    onchange: (e) => {
      const v = Math.min(max, Math.max(1, Number(e.target.value) || 1)); c[k] = v;
      pomoInvoke("pomo_config", { focusMin: c.focus_min, breakMin: c.break_min, longMin: c.long_min, every: c.every }).then(loadSettings);
    } });
  return h("div", { class: "settings" },
    h("div", { class: "head" }, h("h1", {}, "Settings")),
    off ? h("div", { class: "muted", style: { marginBottom: "12px" } }, "Pengaturan Windows hanya bisa diubah di aplikasi Timeloo untuk Windows.") : null,
    sgroup("General", [
      srow("Jalan saat Windows mulai", "Toki langsung muncul di desktop.", sw(st.autostart, "Jalan saat Windows mulai", (v) => setSetting("autostart", v), off)),
      srow(`Tombol ${GL.x} menyembunyikan ke tray`, `Kalau mati, ${GL.x} menutup aplikasi dan dering di PC ikut berhenti.`, sw(st.close_to_tray, "Sembunyikan ke tray", (v) => setSetting("close_to_tray", v), off)),
      srow("Batas task Sedang jalan (WIP)", "Hanya peringatan di papan.", h("input", { class: "input snum", type: "number", min: "1", max: "20", value: String(wipLimit()), "aria-label": "Batas WIP",
        onchange: (e) => { localStorage.setItem("wipLimit", String(Math.min(20, Math.max(1, Number(e.target.value) || RULES.WIP_LIMIT_DEFAULT)))); render(true); } })),
    ]),
    sgroup("Toki & widget", [
      srow("Tampilkan di desktop", "Kalau mati di sini, tidak muncul lagi walau Windows dinyalakan ulang.", sw(st.widget, "Tampilkan widget", (v) => setSetting("widget", v), off)),
      srow("Bentuk", "Bisa juga lewat ▾ di widget atau klik Toki.", segc([[false, "Widget"], [true, "Toki"]], st.pet, (v) => setSetting("pet", v), off || !st.widget)),
      srow("Ukuran Toki", "Tetap tajam (pixel art), hanya di PC ini.", segc([[0.75, "Small"], [1, "Normal"], [1.5, "Large"]], st.toki_scale, (v) => setSetting("toki_scale", v), off)),
      srow("Posisi", "Kalau widget atau Toki hilang dari layar.", h("button", { class: "btn", disabled: off, onclick: () => setSetting("reset_position", true) }, "Kembalikan posisi")),
    ]),
    sgroup("Notifications", [
      srow("Dering jadwal di PC", "Jendela dering + suara. Di HP diatur di aplikasi HP.", sw(st.ring, "Dering di PC", (v) => setSetting("ring", v), off)),
      srow("Nada dering", "Untuk dering jadwal dan alarm Pomodoro. Nada Timeloo makin keras sampai dijawab.", h("div", { class: "row" },
        h("button", { class: "btn", disabled: off, onclick: () => TAURI.invoke("tone_try", { on: true }).then((ok) => { if (ok === false) toast("Sedang ada dering yang berbunyi."); }).catch(() => {}) }, "Dengar"),
        segc([[true, "Timeloo"], [false, "Windows"]], st.own_tone !== false, (v) => { TAURI.invoke("tone_try", { on: false }).catch(() => {}); setSetting("own_tone", v); }, off))),
      srow("Bunyi kecil", "Toki ngomong, mulai dan selesai merekam, tersimpan, gagal, naik level. Diam selama merekam.",
        sw(Sfx.on(), "Bunyi kecil", (v) => { localStorage.setItem("bunyiKecil", v ? "1" : "0"); if (v) Sfx.play("simpan"); else Sfx.hush(); render(true); })),
      srow("Alarm Pomodoro", "Berdering dan muncul di atas layar saat fokus atau istirahat selesai. Kalau mati, cukup bunyi pendek + notifikasi.",
        sw(st.pomo_alarm !== false, "Alarm Pomodoro", (v) => setSetting("pomo_alarm", v), off)),
      srow("Peringatan bentrok jadwal", "Muncul saat sesi baru atau yang digeser menabrak sesi lain. Penanda di Calendar tetap tampil.",
        sw(conflictWarnOn(), "Peringatan bentrok", (v) => { localStorage.setItem("conflictWarn", v ? "1" : "0"); render(true); })),
    ]),
    sgroup("Daily Life", [
      srow("Pomodoro", `Fokus · istirahat · istirahat panjang (menit) · setiap … ${GL.tomat}`,
        h("div", { class: "row", style: { gap: "8px" } }, pnum("focus_min", 180), pnum("break_min", 60), pnum("long_min", 90), pnum("every", 12))),
      srow("1 teguk ≈", "Estimasi pribadi, bukan ukuran pasti. Catatan lama tidak ikut berubah.", prefNum("hydration.ml_per_sip", mlPerSip(), 1, 500, "ml")),
      srow("Target hidrasi harian", "Preferensi pribadi, bukan rekomendasi medis.", prefNum("hydration.target_ml", targetMl(), 100, 10000, "ml")),
    ]),
    capSettings(), cicilSettings(), voiceSettings(), tokiSettings(), backupGroup(),
    sgroup("About", [
      srow(`Timeloo untuk Windows${UI.version ? " v" + UI.version : ""}`, `Server ${S.server.replace(/^https?:\/\//, "")} · masuk sebagai ${S.user}`,
        h("button", { class: "btn danger", onclick: () => logout() }, "Keluar")),
    ]));
}

/* catatan 🍅 dari Rust → antrean → server (aman kalau sedang offline) */
async function flushFocus() {
  if (!TAURI || !S.token) return;
  const fresh = (await TAURI.invoke("pomo_take_logs").catch(() => [])) || [];
  // task sudah dihapus: simpan sebagai fokus umum
  if (fresh.length) write(fresh.map((f) => W("POST", "/v1/focus", { ...f, task_id: S.tasks[f.task_id] ? f.task_id : null }, "Catatan fokus")));
}

if (TAURI && window.__TAURI__.app) window.__TAURI__.app.getVersion().then((v) => { UI.version = v; render(); }).catch(() => {});
if (TAURI) {
  TAURI.invoke("pomo_state").then((p) => { if (p) { UI.pomo = p; render(); } }).catch(() => {});
  window.__TAURI__.event.listen("pomo", (e) => { UI.pomo = e.payload; render(true); flushFocus(); });
  setInterval(flushFocus, 15_000);
  // hitung mundur tanpa menggambar ulang seluruh halaman
  setInterval(() => {
    if (!UI.pomo.active || UI.pomo.paused_left_ms) return;
    const txt = mmss(pomoLeft());
    for (const id of ["pomo-time", "pomo-time-task", "dl-focus-time"]) { const e = document.getElementById(id); if (e) e.textContent = txt; }
    const bar = document.getElementById("dl-focus-bar");
    if (bar) bar.style.width = pomoPct() + "%";
  }, 1000);
}

/* ------------------------------------------------------------------ keyboard & mulai */
document.addEventListener("keydown", (e) => {
  if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === "k" && S.token) { e.preventDefault(); if (!UI.modalEl) searchModal(); }
  else if ((e.ctrlKey || e.metaKey) && e.shiftKey && e.key.toLowerCase() === "m" && S.token) { e.preventDefault(); if (!UI.modalEl && !e.repeat) voiceKey(); }
  else if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === "n" && S.token) {
    e.preventDefault(); if (UI.view !== "loop") { UI.view = "loop"; UI.project = null; } UI.open = null; if (loopMode() === "summary") setLoopMode("board"); UI.focus = "quick-todo"; render(true);
  } else if (e.key === "Enter" && e.target.matches && e.target.matches(".tl-row, .lrow, .attn-row")) e.target.click();
  else if (e.key === "Tab" && UI.modalEl) { // Tab berputar di dalam dialog
    const l = [...UI.modalEl.querySelectorAll(FOCUSABLE)].filter((x) => !x.disabled && x.tabIndex >= 0 && x.offsetParent && (x.type !== "radio" || x.checked)), i = l.indexOf(document.activeElement);
    if (l.length && (i < 0 || i === (e.shiftKey ? 0 : l.length - 1))) { e.preventDefault(); l[e.shiftKey ? l.length - 1 : 0].focus(); }
  } else if (e.key === "Escape") {
    if (openPop) { closePop(); return; }
    if (UI.modalEl) { UI.modalEl = null; render(true); } else if (UI.open) closeTask();
  }
});
const beat = () => Queue.flush().then(sync);
window.addEventListener("focus", beat); window.addEventListener("online", beat); window.addEventListener("offline", () => setNet(true, 0));
setInterval(beat, 20_000);
setInterval(pushAlarms, 60_000); // jendela 2 hari ikut maju walau offline atau token habis
setInterval(() => { if (UI.view !== "loop") render(); }, 60_000); // garis "sekarang" ikut bergerak
voiceInit(); render(true);
pushAlarms();
if (S.token) beat();
