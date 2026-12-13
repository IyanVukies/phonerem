"use strict";
const T = window.__TAURI__;
document.getElementById("logo").innerHTML = '<svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="#FFF5EA" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true" style="margin:7px"><path d="M6 8a6 6 0 0 1 12 0c0 7 3 9 3 9H3s3-2 3-9"/><path d="M10.3 21a1.94 1.94 0 0 0 3.4 0"/></svg>';
let cur = null;
function show(a) {
  cur = a;
  document.getElementById("title").textContent = a ? a.title : "—";
  document.getElementById("sub").textContent = a ? a.subtitle : "";
  tick();
}
function tick() {
  const el = document.getElementById("count");
  if (!cur) { el.textContent = ""; return; }
  const m = Math.round((cur.start_ms - Date.now()) / 60e3);
  el.textContent = m > 0 ? `Mulai dalam ${m} menit` : Date.now() < cur.end_ms ? "Sedang berlangsung" : "";
}
const act = (a) => T && T.core.invoke("ring_action", { action: a });
document.getElementById("close").onclick = () => act("dismiss");
document.getElementById("snooze").onclick = () => act("snooze");
document.getElementById("open").onclick = () => act("open");
document.addEventListener("keydown", (e) => { if (e.key === "Escape") act("dismiss"); });
if (T) {
  T.core.invoke("ring_info").then(show);
  T.event.listen("ring", (e) => show(e.payload));
}
setInterval(tick, 15_000);
