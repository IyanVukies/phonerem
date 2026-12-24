"use strict";
/* Widget desktop: membaca data yang sudah disinkronkan aplikasi utama (localStorage yang sama). */
const T = window.__TAURI__ && window.__TAURI__.core;
const HARI = ["Min", "Sen", "Sel", "Rab", "Kam", "Jum", "Sab"];
const BULAN = ["Jan", "Feb", "Mar", "Apr", "Mei", "Jun", "Jul", "Agu", "Sep", "Okt", "Nov", "Des"];
const pad = (n) => String(n).padStart(2, "0");
const hm = (d) => `${pad(d.getHours())}.${pad(d.getMinutes())}`;
const sameDay = (a, b) => a.toDateString() === b.toDateString();
const safeColor = (c) => (/^#[0-9a-f]{6}$/i.test(c || "") ? c : "#D97757");

function h(tag, attrs, ...kids) {
  const el = document.createElement(tag);
  for (const [k, v] of Object.entries(attrs || {})) {
    if (v == null) continue;
    if (k.startsWith("on")) el.addEventListener(k.slice(2), v);
    else if (k === "class") el.className = v;
    else if (k === "style") Object.assign(el.style, v);
    else if (k === "svg") el.innerHTML = v;
    else el.setAttribute(k, v);
  }
  for (const c of kids.flat()) if (c != null && c !== false) el.append(c instanceof Node ? c : document.createTextNode(String(c)));
  return el;
}
function dur(ms) {
  const m = Math.max(1, Math.round(ms / 60e3));
  if (m < 60) return `${m} mnt`;
  const hh = Math.floor(m / 60), mm = m % 60;
  if (hh >= 24) return `${Math.floor(hh / 24)} hari`;
  return mm ? `${hh} j ${mm} mnt` : `${hh} jam`;
}
function when(d) {
  const now = new Date(), tom = new Date(now); tom.setDate(tom.getDate() + 1);
  if (sameDay(d, now)) return "Hari ini";
  if (sameDay(d, tom)) return "Besok";
  return `${HARI[d.getDay()]} ${d.getDate()} ${BULAN[d.getMonth()]}`;
}
const openMain = () => T && T.invoke("open_main");

let pomo = null;

/** Mulai Pomodoro langsung dari widget (tanpa membuka jendela utama). */
function focusBtn(taskId, title) {
  const m = (pomo && pomo.config && pomo.config.focus_min) || 25;
  return h("button", { class: "w-btn w-go", title: taskId ? `Fokus ${m} menit untuk “${title}”` : `Fokus umum ${m} menit`,
    onclick: () => T && T.invoke("pomo_start", { taskId, title }) }, `▶ Fokus ${m}`);
}

/* Catat suara dari widget. Perekamnya jendela utama (voice.js, bagian "dari widget dan Toki"). */
let vm = { on: false };
const MIC = '<rect x="9" y="3" width="6" height="11" rx="3"/><path d="M5 11a7 7 0 0 0 14 0M12 18v3"/>';
const recTime = () => { const s = Math.max(0, Math.floor((Date.now() - vm.t0) / 1000)); return `${Math.floor(s / 60)}.${pad(s % 60)}`; };
/** Dengan tulisan kalau ruangnya ada, selain itu ikon saja. */
const micBtn = (cls, label) => h("button", { class: cls, title: "Ngobrol dengan Toki: ngomong, lalu cek usulannya sebelum disimpan", "aria-label": "Catat suara", onclick: () => daily(vm.kept ? "voice:type" : "voice:start") }, h("span", { class: "w-mic", svg: SV(MIC) }), label || null); // obrolan yang ditutup tanpa disimpan: buka lagi
const winBtns = () => [h("button", { class: "w-x", title: "Kecilkan jadi Toki", "aria-label": "Kecilkan jadi Toki", onclick: () => T && T.invoke("widget_to_pet") }, "▾"),
  h("button", { class: "w-x", title: "Sembunyikan widget (bisa dimunculkan lagi dari ikon tray)", "aria-label": "Sembunyikan widget", onclick: () => T && T.invoke("hide_widget") }, "✕")];
/** Jendela ditinggikan selama mengobrol, lalu kembali (main.rs menjaga supaya tidak keluar layar). */
let tall = false;
function setTall(on) { if (on !== tall) { tall = on; if (T) T.invoke("widget_tall", { on }).catch(() => {}); } }
function renderVoice(S) {
  const rec = vm.step === "rec", old = document.getElementById("w-rec"), title = { start: "MENYALAKAN MIKROFON", rec: "MEREKAM ", text: "JADI TEKS" }[vm.step];
  const say = vm.text ? (vm.text.length >= 200 ? "…" : "") + vm.text : vm.quiet ? "Belum ada suara yang terdengar. Cek mikrofonnya." : rec ? (vm.more ? "Jawab atau ralat, bebas." : "Ceritakan apa saja yang harus dikerjakan, atau tanya jadwalmu.") : "Sebentar…";
  if (old && old.dataset.k === vm.step + say) { const t = document.getElementById("w-time"); if (t) t.textContent = recTime(); return; } // tombolnya jangan diganti saat ditekan
  document.getElementById("w").replaceChildren(h("div", { class: "w-h", id: "w-rec", "data-k": vm.step + say }, h("i", { class: "w-dot" + (rec ? " on" : "") }), h("span", { "data-tauri-drag-region": "" }, title, rec ? h("b", { id: "w-time" }, recTime()) : null), h("div", { class: "sp", "data-tauri-drag-region": "" }), winBtns()),
    h("div", { class: "w-say" + (vm.text ? "" : " muted"), role: "status" }, h("div", {}, say)),
    h("div", { class: "w-cr" }, h("span", {}), h("button", { class: "w-btn", onclick: () => daily("voice:cancel") }, "Batal"), rec && !vm.more ? h("button", { class: "w-btn", onclick: () => daily("voice:type") }, "Ketik") : null, rec ? h("button", { class: "w-btn w-go", onclick: () => daily("voice:stop") }, "Selesai") : null),
    dailyBar(S));
}

/* Obrolan dengan Toki. Kotak ketiknya satu elemen tetap, supaya ketikan dan fokus tidak hilang saat balasan datang. */
let chatIn = null, chatKey = "";
function sayIt() { const v = chatIn.value.trim(); if (!v || vm.step === "ask") return; chatIn.value = ""; daily("voice:say:" + v); }
function renderChat() {
  chatIn = chatIn || h("input", { class: "w-in", id: "w-in", maxlength: "4000", autocomplete: "off", "aria-label": "Tulis ke Toki", onkeydown: (e) => { if (e.key === "Enter" && !e.isComposing) sayIt(); } });
  const key = JSON.stringify(vm); if (key === chatKey && document.getElementById("w-chat")) return; chatKey = key;
  const ask = vm.step === "ask", s = vm.saved, cards = vm.cards || [], news = vm.news || [], n = cards.length, had = document.activeElement === chatIn, e = vm.err, has = !s && (n || news.length);
  const btn = (label, k, cls) => h("button", { class: "w-btn" + (cls ? " " + cls : ""), onclick: () => daily("voice:" + k) }, label), log = vm.log || [];
  chatIn.placeholder = s ? "Ada lagi?" : log.length ? "Jawab atau ralat…" : "Mis. besok jam 9 rapat lab";
  const go = { pump: "Coba lagi", send: "Coba lagi", setup: "Siapkan", reset: "Mulai lagi" };
  const body = h("div", { class: "w-log", id: "w-log", role: "log", "aria-live": "polite" },
    log.map((m) => h("div", { class: "w-b " + (m.who === "me" ? "me" : "it") }, m.text)),
    ask ? h("div", { class: "w-b it wait", "aria-label": "Toki sedang berpikir" }, h("i"), h("i"), h("i")) : null,
    s ? h("div", { class: "w-b it" }, s.text) : null,
    !log.length && !s && !e ? h("div", { class: "w-b it" }, "Mau catat apa? Boleh beberapa sekaligus.") : null,
    has && !ask ? h("div", { class: "w-cards" }, news.map((x) => h("div", { class: "w-new" }, x)), cards.map((c) => h("div", { class: "w-card" }, h("b", {}, c.title), h("span", {}, c.color ? h("i", { class: "dot", style: { background: safeColor(c.color) } }) : null, c.where), h("span", {}, c.when), c.warn ? h("em", {}, c.warn) : null))) : null,
    e ? h("div", { class: "w-err", role: "alert" }, e.msg) : null);
  const acts = s ? [btn("Urungkan", "undo"), btn("Tutup", "close", "w-go")] : ask ? [btn("Batal", "cancel")] : e && e.go ? [btn(go[e.go] || "Coba lagi", "go:" + e.go, "w-go")] : has ? [n ? btn("Ubah", "edit") : null, btn(n ? `Simpan ${n} task` : "Simpan", "save", "w-go")] : [];
  document.getElementById("w").replaceChildren(h("div", { class: "w-h", id: "w-chat" }, h("img", { class: "logo", src: "logo.svg", alt: "" }), h("span", { "data-tauri-drag-region": "" }, "TOKI"), h("div", { class: "sp", "data-tauri-drag-region": "" }),
      log.length && !s ? h("button", { class: "w-x", title: "Mulai obrolan baru", "aria-label": "Mulai obrolan baru", onclick: () => daily("voice:reset") }, "↺") : null, h("button", { class: "w-x", title: "Tutup obrolan (usulannya masih ada saat dibuka lagi)", "aria-label": "Tutup obrolan", onclick: () => daily("voice:close") }, "✕")),
    body, ...((vm.opts || []).length ? [h("div", { class: "w-opts" }, vm.opts.map((o) => h("button", { class: "w-btn", onclick: () => daily("voice:say:" + o) }, o)))] : []),
    ...(acts.filter(Boolean).length ? [h("div", { class: "w-cr" }, h("span", {}), acts)] : []),
    h("div", { class: "w-inp" }, chatIn, h("button", { class: "w-btn w-ico", title: "Jawab dengan suara", "aria-label": "Jawab dengan suara", disabled: ask || null, onclick: () => daily("voice:start") }, h("span", { class: "w-mic", svg: SV(MIC) }))));
  body.scrollTop = body.scrollHeight; const c = body.querySelector(".w-cards"); if (c) { const say = c.previousElementSibling; if (say && body.scrollHeight - say.offsetTop + body.offsetTop > body.clientHeight) body.scrollTop = say.offsetTop - body.offsetTop; } // kartu panjang: mulai dari balasannya
  if (had || (!log.length && vm.step === "chat")) chatIn.focus();
}

/* Baris Daily Life di bawah widget: +1 teguk, urungkan, Sleep/Wake. Aksinya dijalankan jendela utama
   (lewat event), supaya hanya ada satu penulis data dan antrean offline tetap satu. */
const daily = (kind) => window.__TAURI__ && window.__TAURI__.event.emit("daily-action", kind);
const SV = (d) => `<svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">${d}</svg>`;
function dailyBar(S) {
  const d0 = new Date(); d0.setHours(0, 0, 0, 0);
  const rows = Object.values(S.hydration || {}).filter((r) => r.ts * 1000 >= d0.getTime());
  const sips = rows.reduce((a, r) => a + r.sips, 0), ml = rows.reduce((a, r) => a + r.sips * r.ml_per_sip, 0);
  const tgt = Number(S.prefs && S.prefs["hydration.target_ml"] && S.prefs["hydration.target_ml"].value) || 2000;
  const asleep = Object.values(S.sleep || {}).find((r) => r.wake_ts == null);
  return h("div", { class: "w-d" },
    h("span", { class: "w-di", svg: SV('<path d="M12 3c3 4 6 7 6 11a6 6 0 0 1-12 0c0-4 3-7 6-11z"/>') }),
    h("span", { title: `≈ ${ml} / ${tgt} ml` }, h("b", {}, String(sips)), ml >= tgt ? " ✓" : ""),
    h("div", { class: "w-dbar", "aria-hidden": "true" }, h("i", { style: { width: `${Math.min(100, Math.round((ml / tgt) * 100))}%` } })),
    h("button", { class: "w-btn", title: "+1 teguk", "aria-label": "Tambah satu teguk", onclick: () => daily("sip") }, "+1"),
    h("button", { class: "w-x", title: "Urungkan teguk terakhir", "aria-label": "Urungkan teguk terakhir", disabled: !sips || null, onclick: () => daily("undo") }, "↶"),
    h("div", { class: "sp" }),
    h("span", { class: "w-di", svg: SV('<path d="M20 14.5A8 8 0 1 1 9.5 4a6.5 6.5 0 0 0 10.5 10.5z"/>') }),
    h("button", { class: "w-btn" + (asleep ? " on" : ""), title: asleep ? "Akhiri sesi tidur" : "Mulai sesi tidur", onclick: () => daily("sleep") }, asleep ? "Wake" : "Sleep"));
}
const mmss = (ms) => { const x = Math.max(0, Math.round(ms / 1000)); return `${pad(Math.floor(x / 60))}:${pad(x % 60)}`; };
const PLABEL = { focus: "FOKUS 🍅", break: "ISTIRAHAT", long: "ISTIRAHAT PANJANG" };

function renderPomo(S) {
  const t = (S.tasks || {})[pomo.task_id];
  const left = pomo.paused_left_ms || pomo.ends_ms - Date.now(), total = Math.max(1, pomo.ends_ms - pomo.started_ms);
  const head = h("div", { class: "w-h" },
    h("img", { class: "logo", src: "logo.svg", alt: "" }),
    h("span", { "data-tauri-drag-region": "" }, (PLABEL[pomo.phase] || "FOKUS") + (pomo.paused_left_ms ? " · DIJEDA" : "")),
    h("div", { class: "sp", "data-tauri-drag-region": "" }),
    micBtn("w-x w-hm"), winBtns());
  document.getElementById("w").replaceChildren(head,
    h("div", { class: "w-t", style: { fontSize: "34px", fontVariantNumeric: "tabular-nums" }, onclick: openMain }, mmss(left)),
    h("div", { class: "w-m" }, t ? t.title : (pomo.title || "Fokus umum")),
    h("div", { class: "w-pbar" }, h("i", { style: { width: `${Math.round((1 - left / total) * 100)}%` } })),
    h("div", { class: "w-l", style: { flexDirection: "row", gap: "6px" } },
      h("button", { class: "w-btn", onclick: () => T && T.invoke(pomo.paused_left_ms ? "pomo_resume" : "pomo_pause") }, pomo.paused_left_ms ? "Lanjut" : "Jeda"),
      h("button", { class: "w-btn", onclick: () => T && T.invoke("pomo_skip") }, "Lewati"),
      h("button", { class: "w-btn", onclick: () => T && T.invoke("pomo_stop") }, "Berhenti"),
      h("span", { style: { marginLeft: "auto", alignSelf: "center" } }, "🍅".repeat(Math.min(pomo.done, 6)))),
    dailyBar(S));
}

function render() {
  let S = {};
  try { S = JSON.parse(localStorage.getItem("pengingat")) || {}; } catch { /* kosong */ }
  const chatting = vm.on && !!S.token && ["chat", "ask"].includes(vm.step); setTall(chatting || (vm.on && !!vm.more)); if (!chatting) chatKey = "";
  if (chatting) { renderChat(); return; }
  if (vm.on && S.token) { renderVoice(S); return; }
  if (pomo && pomo.active && S.token) { renderPomo(S); return; }
  const now = new Date(), blocks = Object.values(S.blocks || {}).sort((a, b) => a.start_ts - b.start_ts);
  // sesi milik task yang sudah Selesai tidak ditampilkan lagi (sama seperti di HP)
  const done = (b) => { const t = (S.tasks || {})[b.task_id]; return !!t && (t.status === "done" || Stale.isWaiting(t)); };
  const upcoming = blocks.filter((b) => b.end_ts * 1000 > now.getTime() && !done(b));
  const next = upcoming[0], ask = S.token ? Stale.ask(S, now.getTime()) : null, chase = S.token && !ask ? Stale.chases(S, now.getTime())[0] : null;
  const head = h("div", { class: "w-h" },
    h("img", { class: "logo", src: "logo.svg", alt: "" }),
    h("span", { "data-tauri-drag-region": "" }, next && next.start_ts * 1000 <= now ? "SEKARANG" : "BERIKUTNYA"),
    h("div", { class: "sp", "data-tauri-drag-region": "" }),
    winBtns());
  const kids = [head];
  if (!S.token) {
    kids.push(h("div", { class: "w-e" }, "Buka aplikasi Timeloo dan masuk dulu."));
  } else if (ask && !(next && next.start_ts * 1000 <= now)) {
    // sesi sudah lewat tapi belum ditandai selesai: tanya sekali di sini
    const bs = new Date(ask.block.start_ts * 1000), be = new Date(ask.block.end_ts * 1000);
    head.children[1].textContent = "SUDAH?"; head.insertBefore(micBtn("w-x w-hm"), head.children[3]);
    kids.push(h("div", { class: "w-t", title: "Buka aplikasi", onclick: openMain }, ask.task.title),
      h("div", { class: "w-m" }, `Jadwalnya ${when(bs)} ${hm(bs)}–${hm(be)}`),
      h("div", { class: "w-cr" },
        h("button", { class: "w-btn w-go", onclick: () => daily("done:" + ask.task.id) }, "✓ Sudah"),
        h("button", { class: "w-btn", onclick: () => daily("move:" + ask.task.id) }, "Geser"),
        h("button", { class: "w-btn", title: "Tanya lagi 3 jam lagi", onclick: () => { Stale.later(ask.block.id); render(); } }, "Nanti")));
    if (next) kids.push(h("div", { class: "w-l" }, h("div", {}, h("b", {}, hm(new Date(next.start_ts * 1000))),
      h("span", {}, `${when(new Date(next.start_ts * 1000))} · ${((S.tasks || {})[next.task_id] || {}).title || next.title || "Blok waktu"}`))));
  } else if (chase && !(next && next.start_ts * 1000 <= now)) {
    head.children[1].textContent = "TAGIH"; head.insertBefore(micBtn("w-x w-hm"), head.children[3]);
    kids.push(h("div", { class: "w-t", title: "Buka aplikasi", onclick: () => daily("chase:" + chase.id) }, Stale.chaseTitle(chase)),
      h("div", { class: "w-m" }, `Menunggu ${chase.waiting_for || "balasan"}`),
      h("div", { class: "w-cr" },
        h("button", { class: "w-btn w-go", onclick: () => daily("got:" + chase.id) }, "Sudah"),
        h("button", { class: "w-btn", onclick: () => daily("chase:" + chase.id) }, "Tagih"),
        h("button", { class: "w-btn", title: "Tanya lagi 3 jam lagi", onclick: () => { Stale.later("chase:" + chase.id); render(); } }, "Nanti")));
  } else if (!next) {
    kids.push(h("div", { class: "w-t", onclick: openMain }, "Tidak ada jadwal"), h("div", { class: "w-e" }, "Buka Calendar untuk menjadwalkan task."));
    if (S.token) kids.push(h("div", { class: "w-cr" }, h("span", {}), micBtn("w-btn", vm.kept ? "Lanjut" : "Catat"), focusBtn(null, "")));
  } else {
    const t = (S.tasks || {})[next.task_id], p = t && (S.projects || {})[t.project_id];
    const bs = new Date(next.start_ts * 1000), be = new Date(next.end_ts * 1000), live = bs <= now;
    kids.push(
      h("div", { class: "w-t", title: "Buka aplikasi", onclick: openMain }, t ? t.title : next.title || "Blok waktu"),
      h("div", { class: "w-m" }, p ? h("span", { class: "dot", style: { background: safeColor(p.color) } }) : null,
        [p && p.name, `${when(bs)} ${hm(bs)}–${hm(be)}`].filter(Boolean).join(" · ")),
      h("div", { class: "w-cr" },
        h("div", { class: "w-c" + (live ? " live" : "") }, live ? `Berlangsung · sisa ${dur(be - now)}` : `Mulai dalam ${dur(bs - now)}`),
        // sesi Kerja sedang berjalan → fokus untuk task itu; acara (Pengingat) → tanpa tombol; selain itu fokus umum
        micBtn("w-btn w-ico"),
        live && t ? (Stale.isWork(t) ? focusBtn(t.id, t.title) : null) : focusBtn(null, "")));
    const rest = upcoming.slice(1).filter((b) => sameDay(new Date(b.start_ts * 1000), now)).slice(0, 3);
    if (rest.length) kids.push(h("div", { class: "w-l" }, rest.map((b) => {
      const tt = (S.tasks || {})[b.task_id];
      return h("div", {}, h("b", {}, hm(new Date(b.start_ts * 1000))), h("span", {}, tt ? tt.title : b.title || "Blok waktu"));
    })));
  }
  if (S.token) kids.push(dailyBar(S));
  document.getElementById("w").replaceChildren(...kids);
}
window.addEventListener("storage", render);
if (T) {
  T.invoke("pomo_state").then((p) => { pomo = p; render(); }).catch(() => {});
  window.__TAURI__.event.listen("pomo", (e) => { pomo = e.payload; render(); });
  Promise.resolve(window.__TAURI__.event.listen("voice-mini", (e) => { vm = e.payload || { on: false }; render(); })).then(() => daily("voice:hello")); // halaman dimuat ulang di tengah rekaman
  setInterval(() => { if (vm.on || (pomo && pomo.active)) render(); }, 1000);
}
const alive = () => { if (T) T.invoke("surface_alive").catch(() => {}); }; // dipantau penjaga di main.rs
setInterval(() => { render(); alive(); if (vm.on) daily("voice:hello"); }, 20_000);
render();
alive();
