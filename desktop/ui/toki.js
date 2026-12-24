"use strict";
/* Ngobrol dengan Toki dari widget. Semua dikerjakan di jendela utama (boleh tersembunyi): merekam lewat voice.js, bertanya ke server, dan menyimpan.
   Widget hanya mengirim perintah ("voice:…") dan menggambar keadaan dari miniTell(). Tidak ada yang tersimpan sebelum Simpan. Kontrak: docs/toki.md. */
const K0 = () => ({ log: [], state: null, res: null, opts: [], err: null, ids: {}, extra: { projects: {}, plans: {} }, items: [], saved: null });
const K = { on: false, back: false, ask: null, buf: { text: "", items: [] }, closing: 0, ...K0() };

/* ------------------------------------------------------------------ Loop dan Project yang baru diusulkan */
const withExtra = (x) => (x && (Object.keys(x.projects).length || Object.keys(x.plans).length) ? { ...S, projects: { ...S.projects, ...x.projects }, plans: { ...S.plans, ...x.plans } } : S);
/** Operasi buat Loop lalu Project. items = null: semuanya; selain itu hanya yang dipakai. */
function extraOps(x, items) {
  if (!x) return [];
  const used = items && new Set(items.flatMap((it) => [it.project_id, it.plan_id])), pl = Object.values(x.plans).filter((p) => !used || used.has(p.id));
  const loops = Object.values(x.projects).filter((p) => !used || used.has(p.id) || pl.some((q) => q.loop_id === p.id));
  return [...loops.map((p) => W("POST", "/v1/projects", { id: p.id, name: p.name, color: p.color, position: p.position }, p.name)),
    ...pl.map((p) => W("POST", "/v1/plans", { id: p.id, loop_id: p.loop_id, name: p.name, target: p.target, position: p.position, milestones: p.ms.map((m) => ({ ...m, id: Store.newId("pcm") })) }, p.name))];
}
/** Jawaban server → usulan yang bisa disimpan. Kode "new:…" diberi id sungguhan yang tetap selama obrolan ini. */
function takeReply(r) {
  const id = (code, pre) => (typeof code === "string" && code.startsWith("new:") ? K.ids[code] || (K.ids[code] = Store.newId(pre)) : code || null), now = Date.now() / 1000, x = { projects: {}, plans: {} };
  const n = Object.keys(S.projects).length, str = (v, m) => (typeof v === "string" ? v.trim().slice(0, m) : ""), day = (v) => (Speech.isDate(v) ? v : null);
  (Array.isArray(r.new_loops) ? r.new_loops : []).forEach((p, i) => { const k = id(p.id, "pcl"); if (str(p.name, 120)) x.projects[k] = { id: k, name: str(p.name, 120), color: COLORS[(n + i) % COLORS.length], position: now + i / 100, archived: false }; });
  (Array.isArray(r.new_projects) ? r.new_projects : []).forEach((p, i) => { const k = id(p.id, "pcp"), l = id(p.loop_id, "pcl"); if (!str(p.name, 200)) return;
    x.plans[k] = { id: k, loop_id: x.projects[l] || S.projects[l] ? l : null, name: str(p.name, 200), target: day(p.target), position: now + i / 100, paused_until: null, done_at: null, ms: (Array.isArray(p.milestones) ? p.milestones : []).filter((m) => m && str(m.title, 300)).map((m, j) => ({ title: str(m.title, 300), target: day(m.target), position: j + 1 })) }; });
  const items = (Array.isArray(r.items) ? r.items : []).map((it) => (it && typeof it === "object" ? { ...it, project_id: id(it.project_id, "pcl"), plan_id: id(it.plan_id, "pcp") } : it));
  K.extra = x; K.items = Speech.clean({ items }, withExtra(x), Date.now(), () => Store.newId("")).items;
}

/* ------------------------------------------------------------------ yang digambar widget */
function cardOf(it) {
  const E = withExtra(K.extra), p = E.projects[it.project_id], pl = E.plans[it.plan_id], s = itemSpan(it), w = it.waiting, f = it.repeat && Speech.first(it, Date.now());
  const when = it.repeat ? Repeat.label(it.repeat) + (f ? `, mulai ${fmtDate(f)}` : "") : w ? `${waitText({ waiting_for: w.for, waiting_what: w.what })}, tagih ${fmtDate(w.chase)}` : s ? `${fmtWhen(new Date(s.start_ts * 1000))}–${hm(new Date(s.end_ts * 1000))}` : "Belum dijadwalkan";
  const hit = s && conflictWarnOn() ? clashes(s.start_ts, s.end_ts) : [], bad = Speech.problem(it, Date.now()), marks = Speech.marks(it);
  return { title: it.title, color: p ? p.color : null, where: [p ? p.name : "Tanpa Loop", pl && pl.name].filter(Boolean).join(", "), when: when + (it.due && !it.repeat && it.due !== it.date ? ` · deadline ${fmtDate(it.due)}` : ""),
    warn: bad || (hit.length ? clashText(hit) : marks.length ? "Cek: " + marks.map((u) => Speech.UNSURE[u]).join(", ") : "") };
}
function tokiState() {
  const news = [...Object.values(K.extra.projects).map((p) => `Loop baru: ${p.name}`), ...Object.values(K.extra.plans).map((p) => `Project baru: ${p.name}${p.ms.length ? `, ${p.ms.length} milestone` : ""}`)];
  return { log: K.log.slice(-8).map((m) => ({ who: m.who, text: m.text.slice(0, 700) })), opts: K.ask || K.err ? [] : K.opts, err: K.err && { msg: K.err.msg, go: K.err.go || null }, cards: K.items.map(cardOf), news, saved: K.saved && { n: K.saved.n, undone: !!K.saved.undone, text: K.saved.text } };
}
const tokiHas = () => K.items.length + Object.keys(K.extra.projects).length + Object.keys(K.extra.plans).length;
const tokiStep = () => (K.ask ? "ask" : "chat");

/* ------------------------------------------------------------------ bicara */
async function tokiMic(from) {
  if (V.mini || K.ask) return miniTell(true);
  if (!S.token) { TAURI.invoke("open_main").catch(() => {}); return; }
  if (V.rec || V.starting || V.busy || V.queue.length) return openMainVoice(); // sedang merekam di layar Catat suara
  if (K.saved) tokiReset(); if (from === "pet") K.back = true;
  clearTimeout(K.closing); Object.assign(K, { on: true, err: null, buf: { text: "", items: [] } }); V.mini = "wait"; V.pc = null; miniTell(); await voiceStatus(); if (!V.mini) return;
  if (!canRec()) { V.mini = false; K.err = { msg: "Untuk merekam, pengenal suaranya perlu disiapkan dulu. Mengetik di bawah sudah bisa.", go: "setup" }; return tokiShow(); }
  V.mini = true; miniTell(); await recStart(K.buf);
  if (V.mini && !V.rec) { V.mini = false; K.err = { msg: V.micErr || "Mikrofon tidak bisa dinyalakan." }; V.micErr = ""; tokiShow(); }
}
/** Dipanggil tiap satu tahap rekaman selesai. */
function miniNext() {
  if (!V.mini || V.rec || V.starting || V.busy) return;
  V.mini = false; const why = V.micErr; V.micErr = "";
  if (V.queue.length) K.err = { msg: V.err ? V.err.msg : "Suaranya belum jadi teks.", go: "pump" };
  else if (K.buf.text.trim()) { const t = K.buf.text.trim(); K.buf = { text: "", items: [] }; tokiSend(t); return; }
  else K.err = { msg: why || "Tidak ada kata yang terdengar. Coba lagi." };
  tokiShow();
}
/** Obrolan butuh ruang: dari Toki pindah ke widget, dan kembali jadi Toki setelah ditutup. */
function tokiShow() { K.on = true; miniTell(); if (K.back === true && TAURI) { K.back = "widget"; TAURI.invoke("pet_to_widget").catch(() => {}); } }
async function tokiSend(text) {
  text = text.trim(); if (!text || K.ask || !S.token) return;
  if (K.saved) tokiReset(); clearTimeout(K.closing);
  const me = (K.ask = { stop: new AbortController() }), last = K.log[K.log.length - 1]; K.err = null; K.opts = []; if (!last || last.who !== "me" || last.text !== text) K.log.push({ who: "me", text }); tokiShow();
  try {
    const r = await api("POST", "/v1/voice/chat", { text, state: K.state }, S.server, { ms: 75_000, stop: me.stop }); if (K.ask !== me) return;
    takeReply(r); K.state = r.state || null; K.opts = (Array.isArray(r.options) ? r.options : []).filter((x) => typeof x === "string"); K.log.push({ who: "toki", text: String(r.say || "Ini usulannya.") });
  } catch (e) {
    if (K.ask !== me) return; K.ask = null;
    if (e.status === 404) { const d = voiceDraft(); d.text = Speech.join(d.text, K.log.filter((m) => m.who === "me").map((m) => m.text).join(" ")); voiceKeep(); tokiReset(); K.on = false; miniTell(); openMainVoice(); if (!d.items.length) voiceParse(); return; } // server lama: cara lama
    K.err = { msg: e.late ? "Toki tidak menjawab. Coba lagi." : e.message, go: e.status === 409 && K.state ? "reset" : "send", text };
  }
  if (K.ask === me) K.ask = null; tokiShow();
}
function openMainVoice() { UI.modalEl = null; openVoice(); if (TAURI) TAURI.invoke("open_main").catch(() => {}); }

/* ------------------------------------------------------------------ simpan, ubah, tutup */
const tokiReset = () => { clearTimeout(K.closing); if (K.ask) { K.ask.stop.abort(); K.ask = null; } Object.assign(K, K0()); };
function tokiSave() {
  const n = K.items.length; if (K.ask || V.mini || K.saved || !tokiHas()) return miniTell(true);
  const E = withExtra(K.extra), now = Date.now(); if (K.items.some((x) => Speech.problem(x, now))) return tokiEdit(); // ada yang harus dibetulkan dulu
  if ((Object.keys(K.extra.plans).length || K.items.some((x) => x.waiting)) && S.v9 === false) { K.err = { msg: OLD_SERVER }; return tokiShow(); }
  const old = { log: K.log, state: K.state, res: K.res, opts: K.opts, extra: K.extra, items: K.items }, hnd = write([...extraOps(K.extra, null), ...Speech.ops(K.items, E, now)]), m = tokiHas() - n;
  Object.assign(K, K0(), { saved: { n, hnd, old, text: [n ? `${n} task` : null, m ? `${m} tempat baru` : null].filter(Boolean).join(" dan ") + " disimpan." } }); render(true); miniTell();
  K.closing = setTimeout(() => { if (K.saved && !K.saved.undone) tokiClose(); }, 12_000);
}
/** Kembali ke obrolan yang sama. Id baru, karena yang lama sudah dihapus di server. */
function tokiUndo() {
  const s = K.saved; if (!s) return miniTell(true); clearTimeout(K.closing);
  Store.undo(S, s.hnd, Queue.inflight); const d = { extra: s.old.extra, items: s.old.items.map((it) => ({ ...it, k: Store.newId("") })) }; freshExtra(d);
  Object.assign(K, K0(), s.old, d); // kode "new:…" dari giliran berikutnya diberi id baru lagi oleh takeReply
  applied(); render(true); tokiShow();
}
/** Pindah ke Cek dulu di jendela utama; draf yang sudah ada di sana tidak hilang. */
function tokiEdit() {
  const d = voiceDraft(), said = K.log.filter((m) => m.who === "me").map((m) => m.text).join(" "); if (K.ask || V.mini || !tokiHas()) return miniTell(true);
  if (!K.items.length) { K.err = { msg: "Loop dan Project baru diubah setelah disimpan, di aplikasi." }; return tokiShow(); }
  if (!d.text.trim()) d.text = d.sent = said.slice(0, Speech.MAX_TEXT);
  d.items.push(...K.items); d.extra = { projects: { ...(d.extra || {}).projects, ...K.extra.projects }, plans: { ...(d.extra || {}).plans, ...K.extra.plans } }; d.step = "check"; voiceKeep();
  const bad = K.items.find((x) => Speech.problem(x, Date.now())); tokiReset(); K.on = false; miniTell(); tokiBack(); openMainVoice(); V.open = bad ? bad.k : null; voicePaint(true);
}
const tokiBack = () => { if (K.back === "widget" && TAURI) TAURI.invoke("widget_to_pet").catch(() => {}); K.back = false; };
/** Hanya menutup tampilannya: obrolan dan usulannya masih ada saat dibuka lagi. */
function tokiClose() { if (V.mini) tokiStop(); if (K.ask) { K.ask.stop.abort(); K.ask = null; } if (K.saved) tokiReset(); K.on = false; miniTell(); tokiBack(); }
function tokiStop() { const r = V.rec; V.mini = false; V.starting = 0; V.rec = null; if (r) recClose(r); voiceDrop(); V.micErr = ""; K.buf = { text: "", items: [] }; voicePaint(); render(); }
function miniCancel() { // Batal saat merekam: kembali ke obrolan kalau sudah ada isinya
  if (K.ask) { K.ask.stop.abort(); K.ask = null; return tokiShow(); }
  if (V.mini) tokiStop(); else if (!K.err) return miniTell(true);
  if (V.queue.length) voiceDrop(); K.err = null; if (K.log.length) tokiShow(); else tokiClose();
}
function tokiGo(go) {
  const e = K.err; if (!e) return miniTell(true);
  if (go === "pump" && V.queue.length) { K.err = null; V.mini = true; miniTell(); voicePump(); }
  else if (go === "send") tokiSend(e.text); else if (go === "setup") { K.err = null; K.on = false; miniTell(); tokiBack(); openMainVoice(); } else { tokiReset(); tokiShow(); }
}
let miniLast = "";
function miniTell(again) {
  if (!TAURI) return;
  const r = V.rec, on = K.on || !!V.mini, s = !on ? { on: false, kept: !!K.log.length } : V.mini ? { on: true, step: V.starting || V.mini === "wait" ? "start" : r ? "rec" : "text", t0: r ? r.t0 : 0, quiet: !!r && !r.cut.heard && Date.now() - r.t0 > 5000, text: K.buf.text.slice(-200), more: !!K.log.length } : { on: true, step: tokiStep(), ...tokiState() }, j = JSON.stringify(s);
  if (again || j !== miniLast) { miniLast = j; window.__TAURI__.event.emit("voice-mini", s); }
}
function miniAction(k) {
  if (k.startsWith("say:")) { K.on = true; return tokiSend(k.slice(4).slice(0, 4000)); }
  if (k.startsWith("go:")) return tokiGo(k.slice(3));
  const f = { start: () => tokiMic(), "start:pet": () => tokiMic("pet"), stop: () => (V.mini && V.rec ? recStop() : miniTell(true)), cancel: miniCancel, hello: () => miniTell(true), save: tokiSave, edit: tokiEdit, undo: tokiUndo, close: tokiClose,
    type: () => { if (V.mini) tokiStop(); K.on = true; tokiShow(); }, reset: () => { if (V.mini) tokiStop(); tokiReset(); tokiShow(); } }[k];
  if (f) f();
}

/* ------------------------------------------------------------------ Settings */
const HIDE_LOOP = /\b(ong|ft|fuel|migas|oil|gas)\b/i; // sama dengan server (toki.py)
const loopRead = (p) => { const v = S.prefs["ai.read." + p.id]; return v && !v.deleted ? String(v.value) === "1" : !HIDE_LOOP.test(p.name); };
/** Yang diketik disimpan sekaligus begitu kursor keluar dari bagian ini: menyimpan menggambar ulang layar, jadi jangan di antara dua kolom. */
function tokiSettings() {
  const val = (k) => (S.prefs[k] && !S.prefs[k].deleted ? String(S.prefs[k].value) : ""), dirty = {}, note = (k) => (e) => { dirty[k] = e.target.value.trim(); };
  const flush = () => { for (const [k, v] of Object.entries(dirty)) { delete dirty[k]; if (v !== val(k)) setPref(k, v); } };
  const box = sgroup("Toki", [
    srow("Aturan buat AI", "Tulis bebas. Dipakai setiap kali Toki menyusun task.", h("textarea", { class: "input vc-terms", id: "ai-rules", maxlength: "2000", spellcheck: "false", "aria-label": "Aturan buat AI", placeholder: "Mis. semua FT masuk OnG. Jangan taruh kerjaan sebelum jam 9.", value: val("ai.rules"), oninput: note("ai.rules") })),
    ...projects().map((p) => srow([dot(p.color), " " + p.name], loopRead(p) ? "AI boleh membaca task dan jadwalnya." : "AI hanya tahu jamnya terisi, bukan isinya.", h("div", { class: "row ai-loop" },
      h("input", { class: "input", id: "ai-loop-" + p.id, maxlength: "300", placeholder: "Ini tentang apa?", "aria-label": `Keterangan ${p.name}`, value: val("ai.loop." + p.id), oninput: note("ai.loop." + p.id) }), sw(loopRead(p), `AI boleh membaca ${p.name}`, (v) => { flush(); setPref("ai.read." + p.id, v ? "1" : "0"); render(true); })))),
  ]);
  box.addEventListener("focusout", (e) => { if (!box.contains(e.relatedTarget)) flush(); });
  return box;
}
