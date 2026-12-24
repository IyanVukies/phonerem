"use strict";
/* Balon dan kotak ketik di sekitar Toki. Dua jendela terpisah dari jendela Toki (letaknya diatur place_room di main.rs), jadi Toki tidak ikut bergerak atau berkedip. */
const T = window.__TAURI__, daily = (kind) => T && T.event.emit("daily-action", kind), invoke = (c, a) => (T ? T.core.invoke(c, a).catch(() => null) : Promise.resolve(null));
const box = document.getElementById("box"), isTalk = document.body.id === "talk"; let vm = { on: false }, fit = 0;
const chatting = () => vm.on && ["chat", "ask"].includes(vm.step);
function drawTalk() {
  const c = chatParts(vm, "p-hd"); if (!c || c.fresh) return;
  box.replaceChildren(h("div", { class: "hd", id: "p-hd" }, c.tools), c.log, ...c.foot);
  document.body.classList.add("ukur"); const need = Math.ceil(box.getBoundingClientRect().height) + 14; document.body.classList.remove("ukur"); // tinggi jendela mengikuti isinya
  if (need !== fit) { fit = need; invoke("talk_fit", { height: need }); }
  c.settle(box);
}
function drawAsk() {
  const c = chatParts(vm, "a-x"); if (!c) return;
  const send = h("button", { class: "w-btn send", "aria-label": "Kirim", disabled: vm.step === "ask" || !c.input.value.trim() || null, onclick: sayIt }, h("span", { class: "w-mic", svg: SV('<path d="M12 19V5M6 11l6-6 6 6"/>') }));
  c.input.oninput = () => { send.disabled = chatStep === "ask" || !c.input.value.trim(); };
  box.replaceChildren(h("button", { class: "w-btn", id: "a-x", title: "Tutup (Esc)", "aria-label": "Tutup kotak ketik", onclick: () => daily("voice:close") }, GL.x), c.input, c.mic, send); c.settle(); if (document.activeElement === document.body) c.input.focus(); // hanya di halaman ini, tidak merebut fokus dari aplikasi lain
}
function draw() { if (!chatting()) { chatOff(); fit = 0; return; } if (isTalk) drawTalk(); else drawAsk(); }
if (T) {
  T.event.listen("room-side", (e) => { if (isTalk) document.body.classList.toggle("down", !e.payload); }); // true = balon di atas Toki
  Promise.resolve(T.event.listen("voice-mini", (e) => { vm = e.payload || { on: false }; draw(); })).then(() => daily("voice:hello"));
  setInterval(() => { if (vm.on) daily("voice:hello"); }, 20_000);
}
window.addEventListener("keydown", (e) => { if (e.key === "Escape" && isTalk) daily("voice:close"); });
window.addEventListener("focus", () => { if (!isTalk && chatIn) chatIn.focus(); }); // jendela ketik aktif = siap mengetik
window.addEventListener("contextmenu", (e) => e.preventDefault());
