"use strict";
/* Obrolan dengan Toki, dipakai widget dan jendela Toki. Hanya menggambar `vm` dari toki.js dan mengirim perintah lewat daily(). */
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
  for (const c of kids.flat()) if (c != null && c !== false) el.append(...(c instanceof Node ? [c] : glyphs(c)));
  return el;
}
const safeColor = (c) => (/^#[0-9a-f]{6}$/i.test(c || "") ? c : "#D97757");
const MIC = '<rect x="9" y="3" width="6" height="11" rx="3"/><path d="M5 11a7 7 0 0 0 14 0M12 18v3"/>';
const SV = (d) => `<svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">${d}</svg>`;

/* Balasan muncul huruf demi huruf seperti visual novel, usulan dan tombolnya menyusul. Klik = langsung lengkap. Waktunya dihitung dari `at`
   (saat balasan datang), jadi widget, balon, dan mulut Toki selalu serempak, dan membuka obrolan lama tidak mengulang dari awal. */
const STILL = window.matchMedia("(prefers-reduced-motion: reduce)").matches;
const talkMs = (text) => (STILL ? 0 : Math.min(1800, 150 + text.length * 17)); // sekitar 60 huruf per detik, paling lama 1,8 detik
const lastSay = (vm) => { const m = (vm.log || [])[(vm.log || []).length - 1]; return vm.saved ? vm.saved.text : m && m.who === "toki" ? m.text : ""; };
/** Masih berbicara? Dipakai juga oleh sprite Toki. */
const talking = (vm) => !!vm.on && vm.step === "chat" && !!vm.at && Date.now() - vm.at < talkMs(lastSay(vm));
let typeRaf = 0;
function typeOut(el, root, at, text) {
  cancelAnimationFrame(typeRaf); const ms = talkMs(text); if (!at || Date.now() - at >= ms) return;
  const seen = document.createElement("span"), rest = document.createElement("span"); rest.className = "w-hide"; el.replaceChildren(seen, rest); el.setAttribute("aria-label", text); root.classList.add("typing"); // sisanya tetap makan tempat, jadi balonnya tidak melompat
  const end = () => { cancelAnimationFrame(typeRaf); el.replaceChildren(document.createTextNode(text)); root.classList.remove("typing"); };
  const step = () => { const n = Math.ceil(((Date.now() - at) / ms) * text.length); if (n >= text.length) return end(); seen.textContent = text.slice(0, n); rest.textContent = text.slice(n); typeRaf = requestAnimationFrame(step); };
  root.onclick = end; step();
}
/* Kotak ketiknya satu elemen tetap, supaya ketikan dan fokus tidak hilang saat balasan datang. */
let chatIn = null, chatKey = "", chatStep = "";
const chatOff = () => { chatKey = ""; };
function sayIt() { const v = chatIn.value.trim(); if (!v || chatStep === "ask") return; chatIn.value = ""; chatIn.dispatchEvent(new Event("input")); daily("voice:say:" + v); }
/** null = tidak ada yang berubah sejak gambar terakhir. rootId: elemen yang ada selama obrolan tampil. */
function chatParts(vm, rootId) {
  chatIn = chatIn || h("input", { class: "w-in", id: "w-in", maxlength: "4000", autocomplete: "off", "aria-label": "Tulis ke Toki", onkeydown: (e) => { if (e.key === "Enter" && !e.isComposing) sayIt(); else if (e.key === "Escape") daily("voice:close"); } });
  const key = JSON.stringify(vm); chatStep = vm.step; if (key === chatKey && document.getElementById(rootId)) return null; chatKey = key;
  const ask = vm.step === "ask", s = vm.saved, cards = vm.cards || [], news = vm.news || [], n = cards.length, had = document.activeElement === chatIn, e = vm.err, has = !s && (n || news.length), log = vm.log || [];
  const btn = (label, k, cls) => h("button", { class: "w-btn" + (cls ? " " + cls : ""), onclick: () => daily("voice:" + k) }, label);
  chatIn.placeholder = s ? "Ada lagi?" : log.length ? "Jawab atau ralat…" : "Mis. besok jam 9 rapat lab";
  const go = { pump: "Coba lagi", send: "Coba lagi", setup: "Siapkan", reset: "Mulai lagi" }, fresh = !log.length && !s && !e && !ask;
  const body = h("div", { class: "w-log", id: "w-log", role: "log", "aria-live": "polite" },
    log.map((m) => h("div", { class: "w-b " + (m.who === "me" ? "me" : "it") }, m.text)),
    ask ? h("div", { class: "w-b it wait", "aria-label": "Toki sedang berpikir" }, h("i"), h("i"), h("i")) : null,
    s ? h("div", { class: "w-b it" }, s.text) : null,
    fresh ? h("div", { class: "w-b it" }, "Mau catat apa? Boleh beberapa sekaligus.") : null,
    has && !ask ? h("div", { class: "w-cards" }, news.map((x) => h("div", { class: "w-new" }, x)), cards.map((c) => h("div", { class: "w-card" }, h("b", {}, c.title), h("span", {}, c.color ? h("i", { class: "dot", style: { background: safeColor(c.color) } }) : null, c.where), h("span", {}, c.when), c.warn ? h("em", {}, c.warn) : null))) : null,
    e ? h("div", { class: "w-err", role: "alert" }, e.msg) : null);
  const acts = (s ? [btn("Urungkan", "undo"), btn("Tutup", "close", "w-go")] : ask ? [btn("Batal", "cancel")] : e && e.go ? [btn(go[e.go] || "Coba lagi", "go:" + e.go, "w-go")] : has ? [n ? btn("Ubah", "edit") : null, btn(n ? `Simpan ${n} task` : "Simpan", "save", "w-go")] : []).filter(Boolean);
  return { fresh, log: body, input: chatIn,
    tools: [log.length && !s ? h("button", { class: "w-x", title: "Mulai obrolan baru", "aria-label": "Mulai obrolan baru", onclick: () => daily("voice:reset") }, GL.redo) : null, h("button", { class: "w-x", title: "Tutup obrolan (usulannya masih ada saat dibuka lagi)", "aria-label": "Tutup obrolan", onclick: () => daily("voice:close") }, GL.x)],
    foot: [(vm.opts || []).length ? h("div", { class: "w-opts" }, vm.opts.map((o) => h("button", { class: "w-btn", onclick: () => daily("voice:say:" + o) }, o))) : null, acts.length ? h("div", { class: "w-cr w-acts" }, h("span", {}), acts) : null].filter(Boolean),
    mic: h("button", { class: "w-btn w-ico", title: "Jawab dengan suara", "aria-label": "Jawab dengan suara", disabled: ask || null, onclick: () => daily("voice:start") }, h("span", { class: "w-mic", svg: SV(MIC) })),
    /** Setelah dipasang: gulir ke yang terbaru, dan fokus kembali ke kotak ketik. */
    settle(root) {
      const b = body.querySelectorAll(".w-b.it:not(.wait)"), say = lastSay(vm); if (root && b.length && say && vm.step === "chat") typeOut(b[b.length - 1], root, vm.at, say);
      body.scrollTop = body.scrollHeight; const c = body.querySelector(".w-cards"), up = c && c.previousElementSibling; // kartu panjang: mulai dari balasannya
      if (up && body.scrollHeight - up.offsetTop + body.offsetTop > body.clientHeight) body.scrollTop = up.offsetTop - body.offsetTop;
      if (had || (!log.length && !ask)) chatIn.focus();
    } };
}
