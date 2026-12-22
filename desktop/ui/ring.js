"use strict";
const T = window.__TAURI__;
let cur = null;
function show(a) {
  cur = a;
  document.getElementById("title").textContent = a ? a.title : "—";
  document.getElementById("sub").textContent = a ? a.subtitle : "";
  const work = !!a && a.kind === "work"; // hanya task Kerja yang ditawari fokus
  document.getElementById("kind").textContent = work ? "WAKTUNYA KERJA" : "PENGINGAT";
  document.getElementById("focus").hidden = !work;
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
document.getElementById("focus").onclick = () => act("focus");
document.addEventListener("keydown", (e) => { if (e.key === "Escape") act("dismiss"); });
if (T) {
  T.core.invoke("ring_info").then(show);
  T.event.listen("ring", (e) => show(e.payload));
}
setInterval(tick, 15_000);
