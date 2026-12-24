"use strict";
/* Catat suara: rekam → teks → Susun task → Cek dulu → Simpan. Logikanya di speech.js, pengenal suaranya di voice.rs. Kontrak: docs/suara.md.
   V.d = draf (teks, usulan) yang tersimpan per akun sampai disimpan atau dibuang. Rekaman tetap jalan walau pindah halaman. */
const V = { d: null, key: "", pc: null, ai: null, rec: null, starting: 0, queue: [], busy: false, dl: null, ask: null, err: null, micErr: "", open: null, from: "today", mini: false, hear: null, tired: 0, slow: "" }; // hear = pengenal suara di server { host, model }
const PC_VOICE = () => !!(TAURI && navigator.mediaDevices && window.AudioWorkletNode);
const VOICE_LOCAL = "voiceLocal", hearKey = () => `timeloo.telinga:${S.server}`; // pilihan "PC ini" berlaku di PC ini saja
const cloudOn = () => !!V.hear && localStorage.getItem(VOICE_LOCAL) !== "1", canRec = () => cloudOn() || !!(V.pc && V.pc.engine && V.pc.model);
const setHear = (x) => { V.hear = x && x.host ? x : null; try { if (x) localStorage.setItem(hearKey(), JSON.stringify(x)); else localStorage.removeItem(hearKey()); } catch { /* hanya ingatan supaya bisa langsung merekam */ } };
const mb = (n) => Math.round(n / 1e6), mic = (cmd, args) => TAURI.invoke("voice_" + cmd, args);

/* ------------------------------------------------------------------ draf */
function voiceDraft() {
  const k = `timeloo.suara:${S.user}@${S.server}`;
  if (V.key !== k) Object.assign(V, { key: k, d: Speech.draft(safeParse(localStorage.getItem(k))), open: null, err: null });
  return V.d;
}
function voiceKeep(d = V.d, k = V.key) { try { if (d.text || d.items.length) localStorage.setItem(k, JSON.stringify(d)); else localStorage.removeItem(k); } catch { toast("Penyimpanan penuh. Draf suara hanya ada selama aplikasi terbuka."); } }
const voiceClear = (left = "") => { Object.assign(V.d, { text: left, sent: "", items: [], note: "", step: "text" }); V.err = null; V.open = null; voiceArea.value = left; voiceKeep(); };

/* ------------------------------------------------------------------ rekam */
const MIC_ERR = { NotAllowedError: "Mikrofon tidak diizinkan. Buka Settings Windows, Privacy & security, Microphone, lalu izinkan aplikasi desktop.", NotFoundError: "Tidak ada mikrofon yang terpasang.", NotReadableError: "Mikrofon tidak bisa dipakai. Mungkin sedang dipakai aplikasi lain." };
async function recStart() {
  if (V.rec || V.starting || !PC_VOICE() || !canRec()) return;
  const me = (V.starting = Date.now()), d = voiceDraft(); V.micErr = ""; V.err = null; voicePaint(); let stream = null, ctx = null;
  try {
    stream = await navigator.mediaDevices.getUserMedia({ audio: { channelCount: 1, echoCancellation: false, noiseSuppression: true, autoGainControl: true } });
    ctx = new AudioContext({ sampleRate: Speech.RATE }); await ctx.audioWorklet.addModule("mic.js"); if (ctx.state === "suspended") await ctx.resume();
    if (V.starting !== me) throw null; // dibatalkan selagi menunggu
    const node = new AudioWorkletNode(ctx, "mic", { numberOfInputs: 1, numberOfOutputs: 1 }), cut = Speech.splitter(), r = { stream, ctx, cut, d, key: V.key, t0: Date.now(), last: Date.now() };
    node.port.onmessage = (e) => { if (V.rec !== r) return; r.last = Date.now(); voiceQueue(r, cut.push(e.data)); const b = document.getElementById("vc-level"); if (b) b.style.width = Math.min(100, Math.round(Math.sqrt(cut.level) * 220)) + "%"; };
    ctx.createMediaStreamSource(stream).connect(node).connect(ctx.destination);
    stream.getAudioTracks()[0].addEventListener("ended", () => { if (V.rec === r) recStop("Mikrofon terputus. Yang sudah terekam tetap diproses."); });
    r.timer = setInterval(() => recTick(r), 500); V.rec = r;
  } catch (e) {
    if (stream) stream.getTracks().forEach((t) => t.stop()); if (ctx) ctx.close().catch(() => {});
    if (e) V.micErr = MIC_ERR[e.name] || "Mikrofon tidak bisa dinyalakan. Coba lagi.";
  }
  if (V.starting === me) V.starting = 0; voicePaint(); render();
}
const recTime = (r) => { const s = Math.floor((Date.now() - r.t0) / 1000); return `${Math.floor(s / 60)}.${pad(s % 60)}`; };
function recTick(r) {
  const s = (Date.now() - r.t0) / 1000; for (const id of ["vc-time", "vc-side"]) { const e = document.getElementById(id); if (e) e.textContent = recTime(r); }
  if (Date.now() - r.last > 5000) return recStop("Mikrofon berhenti mengirim suara. Coba rekam lagi.");
  const q = document.getElementById("vc-quiet"); if (q) q.hidden = r.cut.heard || s < 5; if (V.mini) miniTell();
  if (s >= Speech.LIMIT) recStop("Sudah 10 menit, rekamannya dihentikan. Tekan Rekam untuk menambah.");
}
function recStop(why = "") {
  V.starting = 0; const r = V.rec; if (!r) return;
  V.rec = null; recClose(r);
  voiceQueue(r, r.cut.flush()); V.micErr = why || (r.cut.heard ? "" : "Tidak ada suara yang terdengar. Cek mikrofonnya, lalu coba lagi."); voicePaint(); render(); miniNext();
}
const recClose = (r) => { clearInterval(r.timer); r.stream.getTracks().forEach((t) => t.stop()); r.ctx.close().catch(() => {}); };
function voiceQueue(r, parts) { if (!parts.length) return; V.queue.push(...parts.map((pcm) => ({ pcm, d: r.d, key: r.key }))); voicePump(); }
const b64 = (u) => { let s = ""; for (let i = 0; i < u.length; i += 32768) s += String.fromCharCode(...u.subarray(i, i + 32768)); return btoa(s); };
/** Lewat server (Groq). Kalau gagal dan pengenal lokal ada: pakai yang lokal, dan jangan mencoba server lagi selama satu menit. */
async function listen(pcm, before) {
  const raw = new Uint8Array(pcm.buffer), local = !!(V.pc && V.pc.engine && V.pc.model);
  if (cloudOn() && !(local && Date.now() < V.tired)) {
    const stop = (V.hearing = new AbortController());
    try { const r = await api("POST", "/v1/voice/hear", { audio: b64(raw), before: before.slice(-300) }, S.server, { ms: 32_000, stop }); V.tired = 0; V.slow = ""; return r.text; }
    catch (e) {
      if (stop.signal.aborted && !e.late) throw e;
      if (e.status === 404 || e.status === 409) setHear(null); if (!local) throw e;
      V.tired = Date.now() + 60_000; V.slow = `${e.message} Sementara diproses di PC ini, hasilnya kurang teliti.`;
    } finally { if (V.hearing === stop) V.hearing = null; }
  } else if (!cloudOn()) V.slow = "";
  return mic("transcribe", raw);
}
/** Satu per satu. Yang gagal tetap di antrean sampai Coba lagi. */
async function voicePump() {
  if (V.busy || !V.queue.length) return;
  V.busy = true; V.err = V.err && V.err.go === voicePump ? null : V.err; voicePaint();
  while (V.queue.length) {
    const head = V.queue[0], same = V.queue.filter((x, i) => V.queue.slice(0, i + 1).every((y) => y.d === head.d)), { n, pcm } = Speech.batch(same.map((x) => x.pcm)), mine = V.queue.slice(0, n);
    try {
      const s = Speech.tidy(await listen(pcm, head.d.text)); if (V.queue[0] !== head) continue; // dihentikan pengguna
      V.queue.splice(0, n); if (s) voiceAppend(head, s);
    } catch (e) {
      if (V.queue[0] !== mine[0]) continue;
      V.err = { msg: String(e && e.message || e), go: voicePump }; mic("status").then((x) => { V.pc = x; voicePaint(); }).catch(() => {}); break;
    }
    voicePaint();
  }
  V.busy = false; voicePaint(); miniNext();
}
function voiceAppend({ d, key }, s) {
  d.text = Speech.join(d.text, s); if (d === V.d) { // kursor dan bagian yang sedang dibetulkan tidak bergeser
    const a = voiceArea, [x, y, end] = [a.selectionStart, a.selectionEnd, a.selectionEnd === a.value.length]; a.value = d.text; if (!end) a.setSelectionRange(x, y); else a.scrollTop = a.scrollHeight; }
  voiceKeep(d, key);
}
const voiceDrop = () => { V.queue = []; if (V.err && V.err.go === voicePump) V.err = null; if (V.hearing) V.hearing.abort(); mic("cancel").catch(() => {}); voicePaint(); };

/* ------------------------------------------------------------------ dari widget dan Toki
   Yang merekam tetap jendela ini (boleh tersembunyi); widget hanya mengirim perintah dan menampilkan keadaannya. Jendela baru dibuka untuk Cek dulu atau kalau ada yang perlu dibaca. */
let miniLast = "";
function miniTell(again) {
  if (!TAURI) return;
  const r = V.rec, s = V.mini ? { on: true, step: V.starting || V.mini === "wait" ? "start" : r ? "rec" : V.ask ? "ask" : "text", t0: r ? r.t0 : 0, quiet: !!r && !r.cut.heard && Date.now() - r.t0 > 5000, text: V.d.text.slice(-200) } : { on: false }, j = JSON.stringify(s);
  if (again || j !== miniLast) { miniLast = j; window.__TAURI__.event.emit("voice-mini", s); }
}
function miniOpen() { const e = V.micErr; V.mini = false; UI.modalEl = null; openVoice(); V.micErr = e; voicePaint(); miniTell(); if (TAURI) TAURI.invoke("open_main").catch(() => {}); }
async function miniStart() {
  if (V.mini) return miniTell(true);
  if (!S.token) { TAURI.invoke("open_main").catch(() => {}); return; }
  const d = voiceDraft(), busy = V.rec || V.starting || V.busy || V.queue.length || V.ask; if (!busy) { V.mini = "wait"; miniTell(); V.pc = null; await voiceStatus(); if (!V.mini) return; }
  if (busy || !canRec() || d.text.trim() || d.items.length) return miniOpen(); // ada draf lama, atau pengenal suaranya belum diunduh: lanjut di jendela utama
  V.mini = true; miniTell(); await recStart(); if (V.mini && !V.rec) miniOpen();
}
/** Dipanggil tiap satu tahap selesai: teks lengkap → susun → buka Cek dulu. */
function miniNext() {
  if (!V.mini || V.rec || V.starting || V.busy || V.ask) return;
  if (V.err || V.queue.length || !V.d.text.trim()) miniOpen(); else voiceParse().then(() => { if (V.mini) miniOpen(); });
}
function miniCancel() {
  if (!V.mini) return miniTell(true);
  V.mini = false; const r = V.rec; V.starting = 0; V.rec = null; if (r) recClose(r); if (V.ask) voiceStopAsk(); voiceDrop(); V.micErr = ""; voiceClear(); voicePaint(); miniTell(); render();
}
const miniAction = (k) => ({ start: miniStart, stop: () => (V.mini && V.rec ? recStop() : miniTell(true)), cancel: miniCancel, hello: () => miniTell(true) }[k] || (() => {}))();

/* ------------------------------------------------------------------ pengenal suara (model) */
const voiceStatus = () => (PC_VOICE() ? mic("status").then((x) => { V.pc = x || { engine: false }; }, () => { V.pc = { engine: false }; }).then(voicePaint) : null);
async function voiceDownload() {
  if (V.dl) return; const me = (V.dl = { got: V.pc.part || 0, all: V.pc.size }); V.dlErr = ""; voicePaint();
  try { await mic("download"); } catch (e) { if (V.dl === me && e !== "batal") V.dlErr = String(e); }
  if (V.dl === me) V.dl = null; await voiceStatus(); if (UI.view === "settings") render();
}
function voiceDlCancel() { V.dl = null; mic("download_cancel").then(voiceStatus); voicePaint(); }
const dlText = () => { const { got, all } = V.dl; return got >= all ? "Memeriksa berkasnya" : `${mb(got)} dari ${mb(all)} MB`; };
const dlLabel = () => (V.pc.part ? "Lanjutkan unduhan" : `Unduh (${mb(V.pc.size)} MB)`);
function voiceInit() {
  voiceBox = h("div", { class: "vc" }); vcTop = h("section", { class: "vc-top" }); vcFoot = h("div", { class: "vc-foot" });
  voiceArea = h("textarea", { class: "input", id: "vc-text", maxlength: null, spellcheck: "false", "aria-label": "Teks ucapan", placeholder: "Teks ucapanmu muncul di sini. Bisa juga diketik atau ditempel.",
    oninput: (e) => { const had = !!V.d.text.trim(); V.d.text = e.target.value; voiceKeep(); if (had !== !!V.d.text.trim()) voicePaint(); } });
  document.addEventListener("mouseup", () => setTimeout(() => { if (V.later) voicePaint(); }, 0));
  const h0 = safeParse(localStorage.getItem(hearKey())); V.hear = h0 && h0.host ? h0 : null; if (PC_VOICE() && S.token) setTimeout(voiceAi, 3000);
  if (!TAURI) return;
  window.__TAURI__.event.listen("voice-dl", ({ payload: [got, all] }) => { if (!V.dl) return; Object.assign(V.dl, { got, all }); for (const e of document.querySelectorAll(".vc-dl")) { e.querySelector("i").style.width = (got / all) * 100 + "%"; e.querySelector("span").textContent = dlText(); } });
  window.__TAURI__.event.listen("main-hidden", () => V.mini || recStop("Rekaman dihentikan karena jendela Timeloo ditutup."));
}
const dlBar = () => h("div", { class: "vc-dl" }, h("div", { class: "ms-bar" }, h("i", { style: { width: (V.dl.got / V.dl.all) * 100 + "%", background: "var(--ok)" } })), h("span", { class: "muted small" }, dlText()));
function voiceSettings() {
  if (!PC_VOICE()) return null; if (!V.pc) { voiceStatus().then(() => render()); return null; }
  const on = V.pc.model, gone = async () => { recStop(); voiceDrop(); await mic("remove").then(() => toast("Pengenal suara dihapus. Bisa diunduh lagi kapan saja."), (e) => toast(String(e))); await voiceStatus(); render(true); };
  const terms = S.prefs["voice.terms"], hostName = V.hear && V.hear.host.replace(/^api\./, "");
  return sgroup("Catat suara", [
    srow("Suara jadi teks", V.hear ? `Lewat ${hostName} jauh lebih teliti, tapi rekamannya dikirim ke sana. PC ini: suara tidak keluar dari laptop.` : "Di PC ini. Supaya lebih teliti, pasang Groq: jalankan pasang-suara.sh sekali di server.",
      V.hear ? segc([[false, hostName], [true, "PC ini"]], !cloudOn(), (v) => { localStorage.setItem(VOICE_LOCAL, v ? "1" : "0"); render(true); }) : null),
    srow("Istilah yang sering disebut", "Nama tempat, orang, atau singkatan, dipisah koma. Nama Loop dan Project sudah ikut sendiri.",
      h("textarea", { class: "input vc-terms", id: "vc-terms", maxlength: "600", spellcheck: "false", "aria-label": "Istilah yang sering disebut", value: terms && !terms.deleted ? String(terms.value) : "FT Bangka, FT Banggai, FT Kalbar, kertas kerja", onchange: (e) => setPref("voice.terms", e.target.value.trim()) })),
    srow(V.hear ? "Pengenal suara cadangan" : "Pengenal suara", V.dlErr || (on ? `Terpasang, memakai ${mb(V.pc.size)} MB. Suara diproses di PC ini.` : V.hear ? "Dipakai saat internet putus atau kalau memilih PC ini." : "Dibutuhkan untuk merekam. Mengetik atau menempel teks tetap bisa tanpa ini."),
      V.dl ? h("div", { class: "row vc-set" }, dlBar(), h("button", { class: "btn", onclick: () => { voiceDlCancel(); render(true); } }, "Batal")) : on ? h("button", { class: "btn danger", onclick: gone }, "Hapus") : V.pc.engine ? h("button", { class: "btn", onclick: () => { voiceDownload(); render(true); } }, dlLabel()) : null)]);
}

/* ------------------------------------------------------------------ Susun task */
const OLD_SERVER = "Server perlu di-update supaya ucapan bisa disusun jadi task.";
const voiceAi = () => api("GET", "/v1/voice/status").then((r) => { if (r) setHear(r.hear); V.ai = r && r.ready ? "" : "AI belum dipasang di server. Jalankan pasang-ai.sh sekali di server."; }, (e) => { V.ai = e.status === 404 ? OLD_SERVER : ""; }).then(voicePaint);
async function voiceParse() {
  const d = voiceDraft(), text = d.text.trim(); if (!text || V.ask || V.rec || V.busy) return;
  if (text.length > Speech.MAX_TEXT) { V.err = { msg: `Teksnya ${text.length.toLocaleString("id-ID")} huruf, paling banyak ${Speech.MAX_TEXT.toLocaleString("id-ID")}. Pendekkan dulu, atau susun dua kali.` }; return voicePaint(); }
  const me = (V.ask = { stop: new AbortController() }); V.err = null; d.note = ""; voicePaint();
  try {
    const r = await api("POST", "/v1/voice/parse", { text }, S.server, { ms: 75_000, stop: me.stop }); if (V.ask !== me) return;
    const c = Speech.clean(r, S, Date.now(), () => Store.newId("")); d.note = c.note;
    if (c.items.length) { d.items = c.items; d.sent = text; d.step = "check"; V.open = null; document.querySelector(".main")?.scrollTo(0, 0); } else { d.items = []; V.err = { msg: c.note || "Tidak ada pekerjaan yang ketemu di teks itu." }; }
    voiceKeep(); V.ai = "";
  } catch (e) {
    if (V.ask !== me) return;
    V.err = { msg: e.status === 404 ? OLD_SERVER : e.late ? "AI tidak menjawab. Coba lagi." : e.message, go: voiceParse };
  } finally { if (V.ask === me) V.ask = null; }
  voicePaint();
}
const voiceStopAsk = () => { const a = V.ask; V.ask = null; if (a) a.stop.abort(); voicePaint(); };

/* ------------------------------------------------------------------ layar */
let voiceBox, voiceArea, vcTop, vcFoot; // dibuat sekali di voiceInit, dipasang ulang setiap menggambar
const typing = () => { const a = document.activeElement; return !!a && voiceBox.contains(a) && (a.tagName === "TEXTAREA" || (a.tagName === "INPUT" && a.type !== "checkbox")); };
function openVoice() {
  if (UI.view !== "voice") V.from = UI.view; Object.assign(UI, { view: "voice", open: null, focus: PC_VOICE() ? "vc-rec" : "vc-text" });
  V.micErr = ""; voiceAi(); render(true);
  if (PC_VOICE()) voiceStatus().then(() => { if (document.activeElement === document.body) document.getElementById("vc-rec")?.focus(); });
}
/** Ctrl+Shift+M: buka layarnya; di layarnya sendiri mulai atau selesai merekam. */
function voiceKey() { if (UI.view !== "voice") openVoice(); else if (V.rec) recStop(); else if (V.d.step === "text") recStart(); }
function voiceView() {
  voiceDraft(); if (voiceArea.value !== V.d.text) voiceArea.value = V.d.text;
  const a = document.activeElement; if (a && a.id && voiceBox.contains(a) && !UI.focus) UI.focus = a.id; // elemennya dipasang ulang: fokus dan kursor tetap
  voicePaint(true); return voiceBox;
}
function voicePaint(force) {
  if (V.mini) miniTell();
  if (!V.d || (force !== true && UI.view !== "voice")) return;
  if (force !== true && Date.now() - (UI.down || 0) < 1500) { V.later = true; return; } // tombol sedang ditekan: jangan ganti elemennya
  V.later = false; const now = V.d.step === "check" && V.d.items.length ? "check" : "text"; if (now === "check" && voiceBox.dataset.step === now && typing()) return; // jangan ganti kolom yang sedang diketik
  voiceBox.dataset.step = now;
  if (now === "check") swapKids(voiceBox, ...checkView().filter(Boolean)); else textView();
}
function textView() {
  const d = V.d, has = !!d.text.trim(), r = V.rec, top = (t, s, ...btns) => [h("div", { class: "grow" }, h("div", { class: "vc-t" }, t), s ? h("div", { class: "vc-s" }, s) : null), ...btns];
  const prim = has && !r ? "btn" : "btn primary", rec = (label, on) => btnIcon(prim, "mic", label, on, { id: "vc-rec", disabled: !!V.ask || !!V.starting });
  vcTop.className = "vc-top" + (r ? " on" : "") + (V.micErr ? " bad" : "");
  swapKids(vcTop, ...(r ? [h("span", { class: "vc-dot" }), ...top(["Merekam ", h("span", { id: "vc-time" }, recTime(r))], [h("div", { class: "vc-lv" }, h("i", { id: "vc-level" })), h("span", { id: "vc-quiet", hidden: true }, "Belum ada suara yang terdengar. Cek mikrofonnya."), V.slow ? h("span", { class: "vc-slow" }, V.slow) : V.busy ? h("span", {}, "Teks menyusul") : null], h("button", { type: "button", class: "btn primary", id: "vc-rec", onclick: () => recStop() }, "Selesai"))]
    : !PC_VOICE() ? top("Merekam hanya bisa di aplikasi Windows", "Ketik atau tempel teksnya di bawah.")
    : !V.pc ? top("Menyiapkan…") : !V.pc.engine && !cloudOn() ? top("Pengenal suara tidak ada di instalasi ini", "Pasang ulang Timeloo. Mengetik atau menempel teks tetap bisa.")
    : V.dl ? top("Mengunduh pengenal suara", dlBar(), h("button", { type: "button", class: "btn", id: "vc-rec", onclick: voiceDlCancel }, "Batal"))
    : !canRec() ? top("Unduh pengenal suara dulu", V.dlErr || `Cukup sekali, lalu merekam jalan tanpa internet. Mengetik di bawah tetap bisa.${V.pc.part ? ` Sudah ${mb(V.pc.part)} dari ${mb(V.pc.size)} MB.` : ""}`, h("button", { type: "button", class: prim, id: "vc-rec", onclick: voiceDownload }, dlLabel()))
    : V.busy || (V.queue.length && !V.err) ? top("Mengubah suara jadi teks", "Sebentar, bagian terakhir sedang diproses.", h("button", { type: "button", class: "btn", id: "vc-rec", onclick: voiceDrop }, "Hentikan"))
    : V.micErr ? top(V.micErr, null, rec(has ? "Rekam lagi" : "Coba lagi", recStart)) : top(has ? "Ada yang mau ditambah?" : "Ceritakan apa saja yang harus dikerjakan", has ? "Rekaman berikutnya disambung di akhir teks." : "Mis. besok jam 9 rapat TMMIN, revisi bab 3 paling lambat Jumat.", rec(V.starting ? "Menyalakan…" : has ? "Rekam lagi" : "Rekam", recStart))));
  const wait = !!(r || V.busy || V.queue.length), e = V.err;
  swapKids(vcFoot, ...[e || V.ai ? h("div", { class: "vc-err", role: "alert" }, h("span", { class: "grow" }, e ? e.msg : V.ai, !e || e.go === voiceParse ? " Teksmu tetap tersimpan." : ""), e && e.go ? h("button", { type: "button", class: "btn", onclick: () => { V.err = null; e.go(); } }, "Coba lagi") : null) : null,
    h("div", { class: "row" }, h("span", { class: "muted small grow" }, PC_VOICE() ? `${cloudOn() ? `Suara dikirim ke ${V.hear.host} lewat servermu.` : V.hear || V.ai ? "Suara diproses di PC ini." : "Suara diproses di PC ini, lebih lambat dan kurang teliti. Supaya lewat Groq, jalankan pasang-suara.sh di server."} Teksnya dikirim ke AI yang dipasang di servermu.` : "Teksnya dikirim ke AI yang dipasang di servermu."),
      has && !V.ask && !wait ? h("button", { type: "button", class: "btn ghost", onclick: () => { const old = { ...d }; voiceClear(); voicePaint(); actToast("Teks dihapus", "Urungkan", () => { if (!V.d.text && !V.d.items.length) { Object.assign(V.d, old); voiceKeep(); render(true); } }); } }, "Hapus") : null,
      d.items.length && !V.ask && !wait ? h("button", { type: "button", class: "btn", onclick: () => { d.step = "check"; voiceKeep(); voicePaint(); } }, `Lihat ${d.items.length} usulan`) : null,
      V.ask ? [h("span", { class: "muted" }, "Menyusun, bisa sampai satu menit"), h("button", { type: "button", class: "btn", onclick: voiceStopAsk }, "Batal")]
        : h("button", { type: "button", class: has && !r ? "btn primary" : "btn", id: "vc-parse", disabled: !has || wait, onclick: voiceParse }, "Susun task"))].filter(Boolean));
  voiceArea.readOnly = !!V.ask;
  if (voiceArea.parentElement !== voiceBox) voiceBox.replaceChildren(h("div", { class: "head" }, h("h1", {}, "Catat suara")), vcTop, voiceArea, vcFoot);
}

/* ------------------------------------------------------------------ Cek dulu */
const itemRule = (it) => ({ ...it.repeat, start_date: Speech.first(it, Date.now()) || it.repeat.start_date });
const itemSpan = (it) => (it.repeat ? it.repeat.time && Speech.first(it, Date.now()) ? Repeat.span({ time: it.repeat.time, estimate_min: it.estimate_min }, Speech.first(it, Date.now())) : null : Speech.span(it));
function itemSummary(it) {
  const p = S.projects[it.project_id], pl = S.plans[it.plan_id], s = itemSpan(it), w = it.waiting, f = it.repeat && Speech.first(it, Date.now());
  return [h("div", { class: "vc-meta" }, p ? dot(p.color) : null, [p ? p.name : "Tanpa Loop", pl && pl.name, it.kind === "work" ? "Kerja" : "Pengingat", it.priority === 1 ? "Penting" : it.priority === 3 ? "Kepentingan rendah" : null].filter(Boolean).join(", ")),
    h("div", { class: "vc-when" }, [it.repeat ? `${Repeat.label(it.repeat)}${f ? `. Mulai ${fmtDate(f)}` : ""}` : w ? `${waitText({ waiting_for: w.for, waiting_what: w.what })}, tagih ${fmtDate(w.chase)}` : s ? `${fmtWhen(new Date(s.start_ts * 1000))}–${hm(new Date(s.end_ts * 1000))}` : it.date ? `${fmtDate(it.date)}, jam belum diisi` : "Belum dijadwalkan",
      !s && !w ? jam(it.estimate_min || 0) : null, it.due && !it.repeat ? `Deadline ${fmtDate(it.due)}${it.due < today() ? ", sudah lewat" : ""}` : null].filter(Boolean).join(" · "))];
}
/** Peringatan memakai aturan yang sama dengan tempat lain; usulan di atasnya ikut dihitung. */
function itemWarn(it, i, edited) {
  const bad = Speech.problem(it, Date.now()), out = bad ? [h("div", { class: "vc-bad" }, bad)] : [], s = itemSpan(it); if (!it.on || bad || !s) return out;
  const more = V.d.items.slice(0, i).filter((x) => x.on && !x.waiting).map((x) => ({ x, s: itemSpan(x) })).filter((y) => y.s), start = new Date(s.start_ts * 1000);
  if (conflictWarnOn()) {
    const c = clashes(s.start_ts, s.end_ts), m = more.find((y) => y.s.start_ts < s.end_ts && s.start_ts < y.s.end_ts);
    if (c.length) out.push(h("div", { class: "clash-note" }, "⚠ " + clashText(c))); else if (m) out.push(h("div", { class: "clash-note" }, `⚠ Bentrok dengan usulan “${clip(m.x.title)}”`));
  }
  const get = () => [start, it.estimate_min, null, more.map((y) => ({ task_id: null, ...y.s }))], c = capCheck(...get());
  if (c) out.push(it.repeat ? h("div", { class: "cap-box" }, c.text) : capBox(get, (d) => { it.date = Repeat.today(d.getTime()); touch(it, "start"); edited(); }));
  return out;
}
const touch = (it, ...cols) => { if (cols.includes("start")) it.auto = false; it.unsure = it.unsure.filter((u) => !cols.includes(u)); };
function itemCard(it, i) {
  const open = V.open === it.k, box = h("article", { class: "vc-card" + (it.on ? "" : " off") + (open ? " open" : ""), "aria-label": it.title });
  const toggle = () => { V.open = open ? null : it.k; closePop(); voicePaint(); };
  const info = h("div", { class: "vc-info" }), keep = () => { voiceKeep(); draw(); foot(); }, draw = () => info.replaceChildren(...[it.auto && it.on ? h("div", { class: "vc-auto" }, "Jamnya dipilihkan dari waktu kosongmu.") : null, Speech.marks(it).length ? h("div", {}, h("span", { class: "hchip warn" }, "Cek: " + Speech.marks(it).map((u) => Speech.UNSURE[u]).join(", "))) : null, ...itemWarn(it, i, () => { voiceKeep(); voicePaint(); })].filter(Boolean));
  const foot = () => { const b = document.getElementById("vc-save"); if (b) b.replaceWith(saveBtn()); };
  draw();
  box.append(h("input", { type: "checkbox", class: "check", checked: it.on, "aria-label": `Ikut disimpan: ${it.title}`, onchange: (e) => { it.on = e.target.checked; voiceKeep(); voicePaint(); } }),
    h("div", { class: "grow vc-body" }, open ? itemForm(it, keep) : h("button", { type: "button", class: "vc-open", onclick: toggle }, h("div", { class: "vc-title" }, it.title), itemSummary(it)), info, it.quote && !open ? h("div", { class: "vc-quote" }, `“${it.quote}”`) : null),
    h("div", { class: "vc-acts" }, h("button", { type: "button", class: "btn", "aria-expanded": open ? "true" : "false", onclick: toggle }, open ? "Tutup" : "Ubah"),
      h("button", { type: "button", class: "btn ghost muted-btn", onclick: () => { const d = V.d, at = d.items.indexOf(it); d.items.splice(at, 1); if (!d.items.length) d.step = "text"; voiceKeep(); voicePaint();
        actToast(`“${clip(it.title)}” dibuang`, "Urungkan", () => { if (V.d !== d || d.items.includes(it)) return; d.items.splice(Math.min(at, d.items.length), 0, it); d.step = "check"; voiceKeep(); render(true); }); } }, "Buang")));
  return box;
}
/** Jam kosong di tanggal itu, supaya memilih tanggal saja sudah cukup. "" kalau penuh. */
function freeTime(it, date) {
  const o = cicilOpts(), now = new Date(), len = it.estimate_min || 60, busy = busyList();
  if (date === today()) busy.push({ date, start: 0, end: now.getHours() * 60 + now.getMinutes() + 15 });
  for (const x of V.d.items) { const s = x !== it && x.on ? itemSpan(x) : null; if (s) { const a = new Date(s.start_ts * 1000), m = a.getHours() * 60 + a.getMinutes(); busy.push({ date: isoDate(a), start: m, end: m + (s.end_ts - s.start_ts) / 60 }); } }
  const s = Plan._slot(date, len, o, busy) ?? Plan._slot(date, len, { ...o, weekday_start: 480, weekend_start: 480 }, busy);
  return s == null ? "" : `${pad(Math.floor(s / 60))}:${pad(s % 60)}`;
}
function itemForm(it, keep) {
  const again = () => { voiceKeep(); voicePaint(); }, set = (cols, ch) => { Object.assign(it, ch); touch(it, ...[cols].flat()); again(); }, id = (n) => `vc-${n}-${it.k}`;
  const fld = (col, label, ctl, cls) => h(["INPUT", "TEXTAREA"].includes(ctl.tagName) ? "label" : "div", { class: "field" + (cls || "") + (it.unsure.includes(col) ? " cek" : "") }, h("span", {}, label), ctl);
  const inp = (n, val, col, on, more) => h("input", { class: "input", id: id(n), value: val, oninput: (e) => { on(e.target.value); touch(it, col); e.target.closest(".field").classList.remove("cek"); keep(); }, ...more });
  const pls = Object.values(S.plans).filter((p) => p.loop_id === (it.project_id || null) && !p.done_at).sort(byPos), w = it.waiting;
  const rep = h("button", { type: "button", class: "input pick-btn", id: id("rep"), "aria-label": "Ulangi", onclick: () => itemRepeat(it) }, h("span", { class: "chev", svg: ICON.repeat }), h("span", { class: "grow ellip" + (it.repeat ? "" : " muted") }, it.repeat ? Repeat.label(it.repeat) : "Tidak"));
  return h("div", { class: "vc-form" },
    fld("title", "Judul", inp("title", it.title, "title", (v) => { it.title = v; })),
    h("div", { class: "grid2" }, fld("loop", "Loop", dropdown(projOptions(it.project_id), it.project_id || "", (v) => set("loop", { project_id: v || null, plan_id: null }), "Loop")),
      pls.length ? fld("loop", "Project", dropdown([{ value: "", label: "Task lepas" }, ...pls.map((p) => ({ value: p.id, label: p.name, color: planColor(p) }))], it.plan_id || "", (v) => set("loop", { plan_id: v || null }), "Project")) : null),
    h("div", { class: "vc-3" }, it.repeat || w ? null : [fld("start", "Tanggal", datePicker(it.date, (v) => set("start", { date: v, time: v ? it.time || freeTime(it, v) : "" }), { clear: true, placeholder: "Belum ada", label: "Tanggal", short: true })), it.date ? fld("start", "Jam · hh:mm", inp("time", it.time, "start", (v) => { it.time = v; }, { placeholder: "hh:mm", inputmode: "numeric" }), " vc-nar") : null],
      fld("estimate", "Durasi (mnt)", inp("est", it.estimate_min || "", "estimate", (v) => { it.estimate_min = Number(v) || 0; }, { type: "number", min: "1", max: "1440", step: "15" }), " vc-nar"),
      it.repeat ? null : fld("due", "Deadline", datePicker(it.due, (v) => set("due", { due: v }), { clear: true, placeholder: "Belum ada", label: "Deadline", short: true }))),
    h("div", { class: "grid2" }, fld("kind", "Jenis", kindSeg(it.kind, (k) => set("kind", { kind: k }))),
      fld("priority", "Kepentingan", h("div", { class: "seg3", role: "group", "aria-label": "Kepentingan" }, [3, 2, 1].map((n) => h("button", { type: "button", class: it.priority === n ? "on" : "", "aria-pressed": it.priority === n ? "true" : "false", onclick: () => set("priority", { priority: n }) }, IMPORTANCE[n]))))),
    h("div", { class: "grid2" }, fld("repeat", "Ulangi", rep), fld("waiting", "Menunggu orang lain", h("div", { class: "seg3", role: "group", "aria-label": "Menunggu orang lain" }, [[false, "Tidak"], [true, "Ya"]].map(([on, l]) =>
      h("button", { type: "button", class: !!w === on ? "on" : "", "aria-pressed": !!w === on ? "true" : "false", onclick: () => { if (!!w !== on || it.unsure.includes("waiting")) set("waiting", { waiting: on ? w || { for: "", what: "", chase: Plan.addWorkdays(today(), Plan.CHASE_WORKDAYS) } : null, ...(on ? { repeat: null, date: null, time: "" } : {}) }); } }, l))))),
    w ? h("div", { class: "vc-3" }, fld("waiting", "Siapa", inp("who", w.for, "waiting", (v) => { w.for = v; }, { maxlength: 200, placeholder: "Mis. Tim Lab TPS" })), fld("waiting", "Apa", inp("what", w.what, "waiting", (v) => { w.what = v; }, { maxlength: 1000, placeholder: "Mis. data suplai" })), fld("waiting", "Tagih", datePicker(w.chase, (v) => { if (v) { w.chase = v; set("waiting", {}); } }, { label: "Tagih", short: true }))) : null,
    it.notes ? fld("notes", "Catatan", h("textarea", { class: "input", id: id("notes"), value: it.notes, oninput: (e) => { it.notes = e.target.value; voiceKeep(); } })) : null);
}
function itemRepeat(it) {
  const r = it.repeat, s = Speech.span(it), from = r ? (r.start_date > today() ? r.start_date : today()) : it.date && it.date > today() ? it.date : today();
  const f = repeatForm(r ? { ...r, days: r.days.length ? r.days : [Repeat.dow(from)], month_day: r.month_day || Number(from.slice(8)) } : { freq: "week", time: s ? Speech.clock(it.time) : null }, from, { none: true });
  const go = () => { const v = f.get(); if (v === false) return; Object.assign(it, v ? { repeat: { ...v, start_date: from }, waiting: null, date: null, time: "", due: null } : { repeat: null }); touch(it, "repeat"); voiceKeep(); m.close(); };
  const m = sheet("Ulangi", 460, () => [h("div", { class: "muted" }, it.title), f.el, h("div", { class: "row end" }, h("button", { class: "btn", onclick: () => m.close() }, "Batal"), h("button", { class: "btn primary", onclick: go }, "Pakai"))]);
}
const saveBtn = () => { const n = V.d.items.filter((x) => x.on).length; return h("button", { type: "button", class: "btn primary", id: "vc-save", disabled: !n, onclick: voiceSave }, `Simpan ${n} task`); };
function checkView() {
  const d = V.d, left = Speech.rest(d.text, d.sent);
  return [h("div", { class: "head" }, h("h1", {}, "Cek dulu")), h("p", { class: "sub" }, `${d.items.length} usulan dari ucapanmu. Belum ada yang tersimpan.${left ? " Teks yang ditambahkan terakhir belum disusun dan tetap jadi draf." : ""}`),
    d.note ? h("div", { class: "vc-err" }, d.note) : null,
    h("div", { class: "vc-list" }, d.items.map(itemCard)),
    h("div", { class: "vc-foot stick" }, h("div", { class: "row" }, h("button", { type: "button", class: "btn", onclick: () => { d.step = "text"; V.open = null; voiceKeep(); voicePaint(); } }, "Kembali ke teks"), h("span", { class: "grow" }), saveBtn()))];
}
/** Satu grup tulis untuk semuanya, jadi satu Urungkan. Draf dikosongkan saat itu juga: klik kedua tidak menemukan apa-apa. */
function voiceSave() {
  const d = V.d, now = Date.now(), list = d.items.filter((x) => x.on); if (d.step !== "check" || !list.length) return;
  const bad = list.find((x) => Speech.problem(x, now)); if (bad) { V.open = bad.k; voicePaint(); toast(`“${clip(bad.title || "Tanpa judul")}”: ${Speech.problem(bad, now)}`); document.querySelector(".vc-card.open")?.scrollIntoView({ block: "nearest" }); return; }
  const old = JSON.parse(JSON.stringify(d)), waits = list.some((x) => x.waiting) && S.v9 === false; if (waits && !planOk()) return;
  closePop(); const ops = Speech.ops(list, S, now), left = Speech.rest(d.text, d.sent); voiceClear(left); UI.view = V.from === "voice" ? "today" : V.from;
  undoToast(`${list.length} task disimpan${left ? ". Teks tambahannya masih jadi draf" : ""}`, write(ops), () => { // kembali ke Cek dulu, dengan id baru karena yang lama sudah dihapus
    if (V.d !== d || d.text !== left || d.items.length) return;
    Object.assign(d, old, { items: old.items.map((x) => ({ ...x, k: Store.newId("") })) }); voiceKeep(); UI.view = "voice";
  });
  render(true);
}
