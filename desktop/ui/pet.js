"use strict";
/* Toki — maskot slime pengganti widget saat diperkecil. Hanya indikator: kondisinya mengikuti jadwal.
   Data dibaca dari localStorage yang sama dengan aplikasi utama (sudah tersinkron dengan server). */
const T = window.__TAURI__;
const invoke = (cmd, args) => (T ? T.core.invoke(cmd, args).catch(() => null) : Promise.resolve(null));

// Baris sprite sheet (toki.png, 40×40 per frame) — urutan sama dengan branding/toki/toki.py
const ANIM = {
  santai:    { row: 0, frames: 8, ms: 160 },
  siap:      { row: 1, frames: 5, ms: 110 },
  berdering: { row: 2, frames: 4, ms: 90 },
  fokus:     { row: 3, frames: 4, ms: 160 }, // juken: hachimaki + pensil + api
  poisoned:  { row: 4, frames: 4, ms: 200 },
  level_up:  { row: 5, frames: 5, ms: 120 },
  tidur:     { row: 6, frames: 4, ms: 420 },
  istirahat: { row: 7, frames: 8, ms: 400 }, // ocha setelah fokus
  mencatat:  { row: 3, frames: 4, ms: 160 }, // Catat suara: pose menulis yang sama, tanpa bar waktu
};
let SCALE = 3, CELL = 40 * SCALE; // diubah lewat Settings › Ukuran Toki (0.75× / 1× / 1.5×)
const SOON_MIN = 10;
const reduceMotion = window.matchMedia("(prefers-reduced-motion: reduce)").matches;

const el = { toki: document.getElementById("toki"), bar: document.getElementById("bar"), fill: document.querySelector("#bar i"),
  bubble: document.getElementById("bubble"), menu: document.getElementById("menu") };

const pad = (n) => String(n).padStart(2, "0");
const hm = (d) => `${pad(d.getHours())}.${pad(d.getMinutes())}`;
const isoDate = (d) => `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
const short = (s, n = 22) => (s.length > n ? s.slice(0, n - 1) + "…" : s);

let ringing = null, pomo = null, vm = { on: false }; // vm = Catat suara yang dimulai dari widget/Toki (voice.js)
const pomoActive = () => !!(pomo && pomo.active);
let state = "santai", info = { title: "", text: "" }, frac = 0;

function load() { try { return JSON.parse(localStorage.getItem("pengingat")) || {}; } catch { return {}; } }

/** Kondisi Toki, berurutan dari yang paling penting. */
function compute() {
  const S = load(), now = new Date(), nowMs = now.getTime(), today = isoDate(now);
  const tasks = Object.values(Stale.shown(S.tasks, nowMs)), blocks = Object.values(S.blocks || {});
  const title = (b) => (S.tasks || {})[b.task_id]?.title || b.title || "Sesi kerja";
  const doneTask = (b) => { const t = (S.tasks || {})[b.task_id]; return !!t && (t.status === "done" || Stale.isWaiting(t)); };
  const upcoming = blocks.filter((b) => b.end_ts * 1000 > nowMs && !doneTask(b)).sort((a, b) => a.start_ts - b.start_ts);
  const live = upcoming.find((b) => b.start_ts * 1000 <= nowMs);
  const next = upcoming.find((b) => b.start_ts * 1000 > nowMs);
  const minsTo = next ? Math.ceil((next.start_ts * 1000 - nowMs) / 60e3) : Infinity;
  const late = tasks.filter((t) => t.status !== "done" && !Stale.isWaiting(t) && t.due && t.due < today && !((S.projects || {})[t.project_id] || {}).archived);
  const todayBlocks = blocks.filter((b) => isoDate(new Date(b.start_ts * 1000)) === today);
  const todayTaskIds = new Set([...tasks.filter((t) => t.due === today).map((t) => t.id), ...todayBlocks.map((b) => b.task_id).filter(Boolean)]);
  const todayTasks = tasks.filter((t) => todayTaskIds.has(t.id) && !Stale.isWaiting(t));
  const nextToday = next && isoDate(new Date(next.start_ts * 1000)) === today;
  const h = now.getHours();

  frac = 0;
  if (!S.token) return ["tidur", { title: "Belum masuk", text: "Buka Timeloo lalu masuk dulu." }];
  if (ringing) return ["berdering", { title: short(ringing.title), text: "Waktunya! Cek jendela dering." }];
  if (vm.on && vm.step === "ask") return ["mencatat", { title: "Toki mikir…", text: "" }];
  if (vm.on && vm.step === "chat") return ["santai", { title: "", text: "" }]; // diajak ngobrol: jangan tidur
  if (vm.on) {
    const s = Math.max(0, Math.floor((nowMs - vm.t0) / 1000)), title = { start: "Menyalakan mikrofon", rec: vm.quiet ? "Belum terdengar" : `Merekam ${Math.floor(s / 60)}.${pad(s % 60)}`, text: "Jadi teks…" }[vm.step];
    return ["mencatat", { title, text: "", voice: vm.step, key: "v" + vm.step }];
  }
  const asleep = Object.values(S.sleep || {}).find((r) => r.wake_ts == null);
  if (asleep) return ["tidur", { title: "Sedang tidur…", text: `sejak ${hm(new Date((asleep.actual_sleep_ts ?? asleep.sleep_ts) * 1000))} · klik kanan › Wake` }];
  if (next && minsTo <= SOON_MIN) return ["siap", { title: short(title(next)), text: `${minsTo} mnt lagi!` }];
  if (pomo && pomo.active) {
    const left = pomo.paused_left_ms || pomo.ends_ms - nowMs, total = Math.max(1, pomo.ends_ms - pomo.started_ms);
    const mm = `${pad(Math.floor(Math.max(0, left) / 60000))}:${pad(Math.floor(Math.max(0, left) / 1000) % 60)}`;
    const name = short((S.tasks || {})[pomo.task_id]?.title || pomo.title || "Fokus umum");
    if (pomo.phase === "focus") { frac = Math.max(0, Math.min(1, left / total)); return ["fokus", { title: `🍅 ${name}`, text: `Fokus · ${mm}` }]; }
    return ["istirahat", { title: "Istirahat dulu~", text: `${mm} · lalu ${name}` }];
  }
  if (live && !Stale.isWork((S.tasks || {})[live.task_id])) { // acara: Toki santai, bukan mode juken
    const left = live.end_ts * 1000 - nowMs;
    return ["santai", { title: short(title(live)), text: `Berlangsung · sisa ${Math.max(1, Math.round(left / 60e3))} mnt` }];
  }
  if (live) {
    const dur = live.end_ts - live.start_ts, left = live.end_ts * 1000 - nowMs;
    frac = Math.max(0, Math.min(1, left / (dur * 1000)));
    return ["fokus", { title: short(title(live)), text: `Fokus · sisa ${Math.max(1, Math.round(left / 60e3))} mnt` }];
  }
  const ask = Stale.ask(S, nowMs);
  if (ask) return ["santai", { title: `${short(ask.task.title, 16)} sudah?`, text: "", ask, key: "s" + ask.block.id }];
  const chase = Stale.chases(S, nowMs)[0];
  if (chase) return ["santai", { title: Stale.chaseTitle(chase), text: "", chase, key: "c" + chase.id }];
  if (late.length) return ["poisoned", { title: "Lewat deadline!", text: `${late.length} task belum selesai` }];
  if (todayTasks.length && todayTasks.every((t) => t.status === "done") && !nextToday)
    return ["level_up", { title: "LEVEL UP!", text: "Semua task hari ini beres." }];
  if (h >= 21 || h < 6 || (!nextToday && h >= 17))
    return ["tidur", { title: "Zzz…", text: next ? `Berikutnya ${short(title(next), 16)}` : "Tidak ada jadwal." }];
  return ["santai", { title: next ? short(title(next)) : "Santai dulu", text: next ? `${nextToday ? "Hari ini" : "Nanti"} ${hm(new Date(next.start_ts * 1000))}` : "Belum ada jadwal." }];
}

// ------------------------------------------------------------------ gambar
/** Ukuran Toki: sprite tetap tajam (image-rendering: pixelated), jendela diatur oleh aplikasi. */
function applyScale(k) {
  const f = [0.75, 1, 1.5].includes(Number(k)) ? Number(k) : 1;
  SCALE = 3 * f; CELL = 40 * SCALE;
  Object.assign(el.toki.style, { width: CELL + "px", height: CELL + "px", marginLeft: -CELL / 2 + "px",
    backgroundSize: `${320 * SCALE}px ${320 * SCALE}px` });
}

let frame = 0, last = 0;
function tick(t) {
  const a = ANIM[state];
  if (!reduceMotion && t - last >= a.ms) { frame = (frame + 1) % a.frames; last = t; }
  const f = reduceMotion ? 0 : frame;
  el.toki.style.backgroundPosition = `-${f * CELL}px -${a.row * CELL}px`;
  requestAnimationFrame(tick);
}

let hover = false, bubbleTimer;
function paintBubble() {
  el.bubble.classList.toggle("ask", !!info.key);
  if (info.key) {
    const q = document.createElement("div"); q.className = "q";
    const btn = (label, fn) => { const b = document.createElement("button"); b.textContent = label; b.onclick = fn; q.append(b); };
    if (info.voice) {
      if (info.voice === "rec") btn("Selesai", () => daily("voice:stop"));
      btn("Batal", () => daily("voice:cancel"));
    } else if (info.chase) {
      const id = info.chase.id;
      btn("Sudah", () => daily("got:" + id)); btn("Tagih", () => daily("chase:" + id));
      btn("Nanti", () => { Stale.later("chase:" + id); refresh(); });
    } else {
      const { task, block } = info.ask;
      btn("✓ Sudah", () => daily("done:" + task.id)); btn("Geser", () => daily("move:" + task.id));
      btn("Nanti", () => { Stale.later(block.id); refresh(); });
    }
    el.bubble.replaceChildren(Object.assign(document.createElement("b"), { textContent: short(info.title, 40), title: info.title }), q);
    return;
  }
  el.bubble.replaceChildren(Object.assign(document.createElement("b"), { textContent: info.title }), document.createTextNode(info.text));
}
function showBubble(ms) {
  paintBubble(); el.bubble.classList.add("show");
  clearTimeout(bubbleTimer);
  if (ms) bubbleTimer = setTimeout(() => { if (!hover) el.bubble.classList.remove("show"); }, ms);
}

/** Obrolan di sekitar Toki. Jendelanya dibesarkan ke atas dan ke samping, jadi Toki sendiri diam di tempatnya. */
let roomy = false;
function drawChat() {
  const on = vm.on && ["chat", "ask"].includes(vm.step), talk = document.getElementById("talk"), bar = document.getElementById("ask");
  if (on !== roomy) { roomy = on; document.body.classList.toggle("chat", on); el.menu.classList.remove("show"); invoke("pet_room", { on }); }
  if (!on) { chatOff(); return; }
  talk.style.bottom = 54 + CELL + 2 + "px"; talk.style.maxHeight = `calc(100vh - ${62 + CELL}px)`; // setinggi isinya, menempel di atas Toki
  const c = chatParts(vm, "p-hd"); if (!c) return;
  talk.classList.toggle("show", !c.fresh); // baru mau mengetik: cukup kotaknya
  talk.replaceChildren(h("div", { class: "hd", id: "p-hd" }, c.tools), c.log, ...c.foot);
  const send = h("button", { class: "w-btn send", "aria-label": "Kirim", disabled: vm.step === "ask" || !c.input.value.trim() || null, onclick: sayIt }, h("span", { class: "w-mic", svg: SV('<path d="M12 19V5M6 11l6-6 6 6"/>') }));
  c.input.oninput = () => { send.disabled = chatStep === "ask" || !c.input.value.trim(); };
  bar.replaceChildren(h("button", { class: "w-btn", title: "Tutup (Esc)", "aria-label": "Tutup kotak ketik", onclick: () => daily("voice:close") }, "✕"), c.input, c.mic, send); c.settle();
}
async function refresh() {
  drawChat();
  ringing = await invoke("ring_info");
  pomo = await invoke("pomo_state");
  const [s, i] = compute();
  const changed = s !== state, wasAsk = info.key, isAsk = i.key;
  state = s; info = i;
  // pertanyaan "sudah?" tampil terus sampai dijawab; digambar ulang hanya kalau isinya berganti
  if (isAsk !== wasAsk) { if (isAsk) { clearTimeout(bubbleTimer); paintBubble(); el.bubble.classList.add("show"); } else { paintBubble(); if (!hover) el.bubble.classList.remove("show"); } }
  if (info.voice && isAsk === wasAsk) { const b = el.bubble.querySelector("b"); if (b) b.textContent = info.title; } // hanya jamnya, tombolnya jangan diganti saat ditekan
  if (changed) frame = 0;
  el.bar.style.display = state === "fokus" ? "block" : "none";
  el.fill.style.width = `${Math.round(frac * 100)}%`;
  el.toki.setAttribute("aria-label", `Toki: ${info.title}. ${info.text}`);
  if (!isAsk && (hover || el.bubble.classList.contains("show"))) paintBubble();
  invoke("surface_alive"); // tanda halaman hidup, dipantau penjaga di main.rs
  if (changed && (state === "siap" || state === "berdering" || state === "level_up")) showBubble(6000);
}

// ------------------------------------------------------------------ interaksi: klik = widget, seret = pindah
const tap = () => (vm.on && vm.step === "rec" ? daily("voice:stop") : invoke("pet_to_widget")); // sedang merekam: klik = selesai
let down = null;
el.toki.addEventListener("mousedown", (e) => {
  if (e.button !== 0) return;
  down = { x: e.screenX, y: e.screenY, moved: false };
});
window.addEventListener("mousemove", (e) => {
  if (!down || down.moved) return;
  if (Math.abs(e.screenX - down.x) + Math.abs(e.screenY - down.y) > 4) {
    down.moved = true;
    if (T) T.window.getCurrentWindow().startDragging();
  }
});
window.addEventListener("mouseup", () => {
  if (down && !down.moved) tap();
  down = null;
});
el.toki.addEventListener("keydown", (e) => { if (e.key === "Enter" || e.key === " ") tap(); });
const pill = document.getElementById("pill"); let pillT;
const pillOn = (on) => { clearTimeout(pillT); if (on) pill.classList.toggle("show", !vm.on && !!load().token && !el.menu.classList.contains("show")); else pillT = setTimeout(() => pill.classList.remove("show"), 250); }; // jeda supaya sempat turun dari Toki ke tombolnya
for (const z of [el.toki, pill]) { z.addEventListener("mouseenter", () => pillOn(true)); z.addEventListener("mouseleave", () => pillOn(false)); }
document.getElementById("p-type").onclick = () => { pill.classList.remove("show"); daily("voice:type"); };
document.getElementById("p-mic").onclick = () => { pill.classList.remove("show"); daily("voice:start"); };
el.toki.addEventListener("mouseenter", () => { hover = true; showBubble(); });
el.toki.addEventListener("mouseleave", () => { hover = false; if (!info.key) el.bubble.classList.remove("show"); });
window.addEventListener("contextmenu", (e) => { e.preventDefault(); el.menu.classList.toggle("show"); pill.classList.remove("show"); if (!info.key) el.bubble.classList.remove("show"); });
window.addEventListener("mousedown", (e) => { if (!el.menu.contains(e.target)) el.menu.classList.remove("show"); }, true);
window.addEventListener("blur", () => el.menu.classList.remove("show"));
const daily = (kind) => T && T.event.emit("daily-action", kind);
document.getElementById("m-voice").onclick = () => { el.menu.classList.remove("show"); daily(vm.on ? "voice:stop" : "voice:start"); };
document.getElementById("m-focus").onclick = () => {
  el.menu.classList.remove("show");
  if (pomoActive()) invoke("pomo_stop"); else invoke("pomo_start", { taskId: null, title: "" });
};
document.getElementById("m-sip").onclick = () => { el.menu.classList.remove("show"); daily("sip"); };
document.getElementById("m-sleep").onclick = () => { el.menu.classList.remove("show"); daily("sleep"); };
window.addEventListener("contextmenu", () => {
  const asleep = Object.values(load().sleep || {}).some((r) => r.wake_ts == null);
  document.getElementById("m-focus").textContent = pomoActive() ? "Stop fokus" : "Mulai fokus";
  document.getElementById("m-sleep").textContent = asleep ? "Wake (akhiri tidur)" : "Sleep (mulai tidur)";
});
document.getElementById("m-widget").onclick = () => { el.menu.classList.remove("show"); invoke("pet_to_widget"); };
document.getElementById("m-open").onclick = () => { el.menu.classList.remove("show"); invoke("open_main"); };
document.getElementById("m-hide").onclick = () => { el.menu.classList.remove("show"); invoke("hide_widget"); };

window.addEventListener("storage", refresh);
if (T) T.event.listen("toki-scale", (e) => applyScale(e.payload));
invoke("toki_size").then((k) => { if (k) applyScale(k); });
if (T) T.event.listen("pomo", refresh);
if (T) Promise.resolve(T.event.listen("voice-mini", (e) => { vm = e.payload || { on: false }; refresh(); })).then(() => daily("voice:hello"));
setInterval(() => { if (vm.on || (pomo && pomo.active)) refresh(); }, 1000);
setInterval(() => { if (vm.on) daily("voice:hello"); }, 20_000);
setInterval(refresh, 5000);
refresh();
requestAnimationFrame(tick);
