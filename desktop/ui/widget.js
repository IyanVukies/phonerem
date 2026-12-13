"use strict";
/* Widget desktop: membaca data yang sudah disinkronkan aplikasi utama (localStorage yang sama). */
const T = window.__TAURI__ && window.__TAURI__.core;
const HARI = ["Min", "Sen", "Sel", "Rab", "Kam", "Jum", "Sab"];
const BULAN = ["Jan", "Feb", "Mar", "Apr", "Mei", "Jun", "Jul", "Agu", "Sep", "Okt", "Nov", "Des"];
const pad = (n) => String(n).padStart(2, "0");
const hm = (d) => `${pad(d.getHours())}.${pad(d.getMinutes())}`;
const sameDay = (a, b) => a.toDateString() === b.toDateString();
const safeColor = (c) => (/^#[0-9a-f]{6}$/i.test(c || "") ? c : "#D97757");
const BELL = '<svg width="12" height="12" viewBox="0 0 24 24" fill="none" stroke="#FFF5EA" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M6 8a6 6 0 0 1 12 0c0 7 3 9 3 9H3s3-2 3-9"/><path d="M10.3 21a1.94 1.94 0 0 0 3.4 0"/></svg>';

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

function render() {
  let S = {};
  try { S = JSON.parse(localStorage.getItem("pengingat")) || {}; } catch { /* kosong */ }
  const now = new Date(), blocks = Object.values(S.blocks || {}).sort((a, b) => a.start_ts - b.start_ts);
  const upcoming = blocks.filter((b) => b.end_ts * 1000 > now.getTime());
  const next = upcoming[0];
  const head = h("div", { class: "w-h" },
    h("div", { class: "logo", svg: BELL }),
    h("span", { "data-tauri-drag-region": "" }, next && next.start_ts * 1000 <= now ? "SEKARANG" : "BERIKUTNYA"),
    h("div", { class: "sp", "data-tauri-drag-region": "" }),
    h("button", { class: "w-x", title: "Sembunyikan widget (bisa dimunculkan lagi dari ikon tray)", "aria-label": "Sembunyikan widget", onclick: () => T && T.invoke("hide_widget") }, "✕"));
  const kids = [head];
  if (!S.token) {
    kids.push(h("div", { class: "w-e" }, "Buka aplikasi Pengingat dan masuk dulu."));
  } else if (!next) {
    kids.push(h("div", { class: "w-t", onclick: openMain }, "Tidak ada jadwal"), h("div", { class: "w-e" }, "Buka Calendar untuk menjadwalkan task."));
  } else {
    const t = (S.tasks || {})[next.task_id], p = t && (S.projects || {})[t.project_id];
    const bs = new Date(next.start_ts * 1000), be = new Date(next.end_ts * 1000), live = bs <= now;
    kids.push(
      h("div", { class: "w-t", title: "Buka aplikasi", onclick: openMain }, t ? t.title : next.title || "Blok waktu"),
      h("div", { class: "w-m" }, p ? h("span", { class: "dot", style: { background: safeColor(p.color) } }) : null,
        [p && p.name, `${when(bs)} ${hm(bs)}–${hm(be)}`].filter(Boolean).join(" · ")),
      h("div", { class: "w-c" + (live ? " live" : "") }, live ? `Berlangsung · sisa ${dur(be - now)}` : `Mulai dalam ${dur(bs - now)}`));
    const rest = upcoming.slice(1).filter((b) => sameDay(new Date(b.start_ts * 1000), now)).slice(0, 3);
    if (rest.length) kids.push(h("div", { class: "w-l" }, rest.map((b) => {
      const tt = (S.tasks || {})[b.task_id];
      return h("div", {}, h("b", {}, hm(new Date(b.start_ts * 1000))), h("span", {}, tt ? tt.title : b.title || "Blok waktu"));
    })));
  }
  document.getElementById("w").replaceChildren(...kids);
}
window.addEventListener("storage", render);
setInterval(render, 20_000);
render();
