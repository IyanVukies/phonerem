"use strict";
/* Logika Catat suara: memotong rekaman di jeda, merapikan teks, memeriksa usulan server, dan menyusun operasi simpan.
   Tanpa DOM, tanpa jaringan (dites di desktop/tests/speech.test.js). Kontrak: docs/suara.md. Tanggal dan jam selalu WIB. */
const Speech = (() => {
  const Rp = typeof require === "function" ? require("./repeat.js") : Repeat, Pl = typeof require === "function" ? require("./plan.js") : Plan;
  const RATE = 16000, FRAME = 480, SEC = RATE / FRAME, MAX = Math.floor(28 * SEC); // bingkai 30 ms; Whisper membaca paling banyak 30 detik
  const MAX_TEXT = 12000, LIMIT = 600; // huruf, detik
  const UNSURE = { title: "judul", loop: "Loop", kind: "jenis", priority: "kepentingan", estimate: "durasi", due: "deadline", start: "waktu", repeat: "ulangi", waiting: "menunggu" };

  /* ---- memotong rekaman ----
     Potongan = ucapan yang sudah selesai: jeda 0,7 detik setelah minimal 5 detik, atau jeda 1,5 detik. Tanpa jeda sampai 28 detik: dipotong
     di titik paling pelan. Yang isinya hanya sunyi tidak pernah dikirim, karena Whisper mengarang kalimat dari sunyi. */
  function splitter() {
    let f = [], rest = new Float32Array(0), floor = 0.01; // f: [{ s: Int16Array, v: kerasnya, loud }]
    const self = { level: 0, heard: false };
    const spoken = (l) => l.reduce((n, x) => n + x.loud, 0) >= 8; // minimal 0,24 detik
    const quiet = () => { let n = 0; while (n < f.length && !f[f.length - 1 - n].loud) n++; return n; };
    const pack = (l) => { // sisakan 0,3 detik sunyi di ujungnya
      const a = Math.max(0, l.findIndex((x) => x.loud) - 10), b = Math.min(l.length, l.length - [...l].reverse().findIndex((x) => x.loud) + 10), out = new Int16Array((b - a) * FRAME);
      l.slice(a, b).forEach((x, i) => out.set(x.s, i * FRAME)); return out;
    };
    const take = (n) => { const l = f.slice(0, n); f = f.slice(n); return spoken(l) ? [pack(l)] : []; };
    self.push = (samples) => {
      const all = new Float32Array(rest.length + samples.length), out = []; all.set(rest); all.set(samples, rest.length);
      let i = 0;
      for (; i + FRAME <= all.length; i += FRAME) {
        const s = new Int16Array(FRAME); let sum = 0;
        for (let k = 0; k < FRAME; k++) { const x = Math.max(-1, Math.min(1, all[i + k] || 0)); sum += x * x; s[k] = Math.round(x * 32767); }
        const v = Math.sqrt(sum / FRAME); floor = v < floor ? Math.max(v, 1e-4) : Math.min(floor * 1.001, 0.02);
        const loud = v > Math.max(0.004, floor * 3); f.push({ s, v, loud }); self.level = v; self.heard = self.heard || loud;
        const q = quiet(), n = f.length;
        if (!spoken(f)) { if (q > 0.7 * SEC) f = f.slice(-10); } // belum ada ucapan: buang sunyinya
        else if ((q >= 0.7 * SEC && n >= 5 * SEC) || q >= 1.5 * SEC) out.push(...take(n));
        if (f.length >= MAX) {
          const from = MAX - Math.floor(6 * SEC); let at = from, low = Infinity;
          for (let k = from; k < MAX - 2; k++) { const e = f[k].v + f[k + 1].v + f[k + 2].v; if (e < low) { low = e; at = k + 1; } }
          out.push(...take(at));
        }
      }
      rest = all.slice(i); return out;
    };
    self.flush = () => { rest = new Float32Array(0); return take(f.length); };
    return self;
  }
  /** Potongan terdepan yang diproses sekaligus. Kalau PC kalah cepat, yang menunggu digabung sampai 28 detik. */
  function batch(queue) {
    let n = 0, len = 0; while (n < queue.length && (n === 0 || len + queue[n].length <= MAX * FRAME)) len += queue[n++].length;
    const pcm = new Int16Array(len); let at = 0; for (const c of queue.slice(0, n)) { pcm.set(c, at); at += c.length; }
    return { n, pcm };
  }

  /* ---- teks ---- */
  const GHOST = /^(terima kasih\W+)?((telah|sudah|terima kasih|selamat|untuk|sampai|jumpa|di|video|yang|ini|selanjutnya|atas)\W+)*(menonton|subscribe|like dan subscribe)\W*$|(subtitle|subtitles|takarir|teks terjemahan)\s+(oleh|by)\b/i;
  /** Buang tanda bunyi "[Musik]", kalimat karangan khas Whisper, dan kalimat yang terulang-ulang. */
  function tidy(s) {
    s = String(s || "").replace(/\[[^\]]*\]|\([^)]*\)|[♪♫*]/g, " ").replace(/\s+/g, " ").trim();
    s = s.replace(/(\S.{1,80}?)(?:[\s,.]+\1){3,}/gi, "$1");
    return !/[\p{L}\p{N}]/u.test(s) || GHOST.test(s) ? "" : s;
  }
  /** Teks yang belum ikut disusun: tambahan di belakang, atau semuanya kalau bagian lamanya diubah. */
  const rest = (now, sent) => { const a = now.trim(), b = (sent || "").trim(); return a.startsWith(b) ? a.slice(b.length).trim() : a; };
  const join = (a, b) => (!b ? a : a && !/\s$/.test(a) ? `${a} ${b}` : a + b);

  /* ---- waktu ---- */
  const clock = (s) => { const m = /^(\d{1,2})(?:[:.]?(\d{2}))?$/.exec(String(s ?? "").trim()); return m && +m[1] < 24 && +(m[2] || 0) < 60 ? `${m[1].padStart(2, "0")}:${m[2] || "00"}` : null; };
  const isDate = (s) => typeof s === "string" && /^\d{4}-\d\d-\d\d$/.test(s) && !Number.isNaN(Date.parse(s + "T00:00Z")) && Rp._s(Rp._d(s)) === s;
  /** { start, end, start_ts, end_ts } atau null. */
  const span = (it) => { const t = clock(it.time); return it.date && t && !it.repeat && !it.waiting ? Rp.span({ time: t, estimate_min: it.estimate_min }, it.date) : null; };
  /** Tanggal pertama pengulangan yang belum lewat. */
  function first(it, now) {
    const r = it.repeat, day = Rp.today(now), from = r.start_date > day ? r.start_date : day, a = Rp.first(r, from);
    return a && r.time && Rp.span({ time: r.time }, a).start_ts * 1000 <= now ? Rp.first(r, Rp.add(a, 1)) : a;
  }

  /* ---- jawaban server ---- */
  const text = (v, n) => (typeof v === "string" ? v.replace(/\s+/g, " ").trim().slice(0, n) : "");
  const int = (v, lo, hi) => (Number.isInteger(v) && v >= lo && v <= hi ? v : null);
  function rule(r, day) {
    if (!r || typeof r !== "object" || !["day", "week", "month"].includes(r.freq)) return null;
    const out = { freq: r.freq, every: r.every == null ? 1 : int(r.every, 1, 12), days: [], month_day: null, time: null, start_date: isDate(r.start_date) && r.start_date > day ? r.start_date : day, until: r.until ?? null };
    if (r.freq === "week") out.days = [...new Set((Array.isArray(r.days) ? r.days : []).filter((d) => int(d, 0, 6) !== null))].sort();
    if (r.freq === "month") out.month_day = int(r.month_day, 1, 31);
    if (r.time != null && !(out.time = clock(r.time))) return null;
    return !out.every || (r.freq === "week" && !out.days.length) || (r.freq === "month" && !out.month_day) || (out.until && !isDate(out.until)) || !Rp.first(out, out.start_date) ? null : out;
  }
  /** Loop dan Project harus masih ada di sini; Project menentukan Loop-nya. */
  function place(it, S) {
    const p = S.plans[it.plan_id], l = S.projects[it.project_id];
    if (p && !p.done_at) return { plan_id: p.id, project_id: p.loop_id || null };
    return { plan_id: null, project_id: l && !l.archived ? l.id : null };
  }
  /** Tidak ada yang dipercaya begitu saja: isi yang salah dikosongkan dan ditandai untuk dicek. newKey() → bagian unik id-nya. */
  function clean(res, S, now, newKey) {
    const day = Rp.today(now), items = [];
    for (const x of Array.isArray(res && res.items) ? res.items.slice(0, 50) : []) {
      if (!x || typeof x !== "object") continue;
      const quote = text(x.quote, 300), title = text(x.title, 300) || quote.slice(0, 120); if (!title) continue;
      const un = new Set((Array.isArray(x.unsure) ? x.unsure : []).filter((u) => typeof u === "string" && Object.hasOwn(UNSURE, u))), bad = (k, given, ok) => { if (given != null && given !== "" && !ok) un.add(k); return ok; };
      if (!text(x.title, 300)) un.add("title");
      const id = (v) => (typeof v === "string" && v ? v : null), at = place({ plan_id: id(x.plan_id), project_id: id(x.project_id) }, S); if ((x.plan_id && !at.plan_id) || (x.project_id && !at.project_id)) un.add("loop");
      const repeat = bad("repeat", x.repeat, rule(x.repeat, day)), w = !repeat && x.waiting && typeof x.waiting === "object" ? x.waiting : null; bad("waiting", x.waiting, w);
      const m = /^(\d{4}-\d\d-\d\d)T(\d\d:\d\d)$/.exec(typeof x.start === "string" ? x.start : ""), start = !repeat && !w && bad("start", x.start, m && isDate(m[1]) && clock(m[2]) ? m : null);
      const chase = w && isDate(w.chase) && w.chase >= day ? w.chase : null; if (w && !chase) un.add("waiting");
      const auto = !!start && x.auto === true; if (auto) un.delete("start"); // jamnya dipilihkan server dari waktu kosong: ditulis di kartu, bukan ditandai "Cek"
      items.push({ k: newKey(), on: true, auto, title, notes: typeof x.notes === "string" ? x.notes.trim().slice(0, 10000) : "", ...at, quote,
        kind: bad("kind", x.kind, ["work", "reminder"].includes(x.kind) ? x.kind : null) || "reminder", priority: bad("priority", x.priority, int(x.priority, 1, 3)) || 2, estimate_min: bad("estimate", x.estimate_min, int(x.estimate_min, 1, 1440)) || 60,
        due: repeat ? null : bad("due", x.due, isDate(x.due) ? x.due : null), date: start ? start[1] : null, time: start ? start[2] : "", repeat,
        waiting: w && { for: text(w.for, 200), what: text(w.what, 1000), chase: chase || Pl.addWorkdays(day, Pl.CHASE_WORKDAYS) }, unsure: Object.keys(UNSURE).filter((u) => un.has(u)) });
    }
    return { items, note: text(res && res.note, 300) };
  }
  /** Loop dan Project yang diusulkan Toki, ikut tersimpan bersama usulannya. */
  function extra(x) {
    if (!x || typeof x !== "object") return null;
    const pick = (o, f) => Object.fromEntries(Object.entries(o && typeof o === "object" ? o : {}).filter(([k, p]) => p && p.id === k && typeof p.name === "string" && f(p)));
    return { projects: pick(x.projects, (p) => typeof p.color === "string"), plans: pick(x.plans, (p) => Array.isArray(p.ms)) };
  }
  /** Draf dari disk: bentuknya diperiksa, supaya draf rusak tidak membuat layarnya gagal. */
  function draft(o) {
    const ok = (x) => x && typeof x.k === "string" && typeof x.title === "string" && Array.isArray(x.unsure) && (!x.repeat || x.repeat.freq) && (x.date === null || isDate(x.date));
    return { text: typeof (o && o.text) === "string" ? o.text : "", sent: text(o && o.sent, 1) ? o.sent : "", note: text(o && o.note, 300), step: o && o.step === "check" ? "check" : "text", items: Array.isArray(o && o.items) ? o.items.filter(ok) : [], extra: extra(o && o.extra) };
  }

  /** Tanda "Cek" yang kolomnya memang ada di kartu itu. */
  const marks = (it) => it.unsure.filter((u) => !(it.repeat && (u === "due" || u === "start")) && !(it.waiting && u === "start"));

  /* ---- menyimpan ---- */
  /** Yang harus dibetulkan sebelum disimpan, atau null. */
  function problem(it, now) {
    if (!it.title.trim()) return "Isi judulnya.";
    if (!int(it.estimate_min, 1, 1440)) return "Isi durasi 1 sampai 1440 menit.";
    if (it.repeat) return first(it, now) ? null : "Tidak ada tanggal yang cocok untuk pengulangannya.";
    if (it.waiting || !it.date) return null;
    const s = span(it); return !s ? "Isi jamnya, mis. 09:30." : s.start_ts * 1000 <= now ? "Waktu itu sudah lewat." : null;
  }
  /** Operasi antrean untuk semua usulan. Id-nya tetap per usulan, jadi tersimpan dua kali pun tidak menjadi dobel. */
  function ops(items, S, now) {
    return items.flatMap((it, i) => {
      const title = it.title.trim(), id = "pct" + it.k, r = it.repeat, w = it.waiting, d = r && first(it, now), out = [], op = (p, b) => out.push({ m: "POST", p, b, l: title });
      const base = { title, notes: it.notes || "", ...place(it, S), kind: it.kind, priority: it.priority, estimate_min: it.estimate_min };
      op("/v1/tasks", { id, position: now / 1000 + i / 1000, status: "todo", ...base, due: r ? (r.time ? null : d) : it.due || null,
        ...(w ? { waiting_for: w.for.trim() || null, waiting_what: w.what.trim() || null, waiting_since: Rp.today(now), chase: w.chase, chase_count: 0 } : {}) });
      const s = r ? r.time && Rp.span({ time: r.time, estimate_min: it.estimate_min }, d) : span(it);
      if (s) op("/v1/blocks", { id: "pcb" + it.k, task_id: id, start: s.start, end: s.end, ring: true, ring_lead_min: 10 });
      if (r) op("/v1/repeats", { id: "pcr" + it.k, ...base, complexity: null, freq: r.freq, every: r.every, days: r.days || [], month_day: r.month_day, time: r.time, until: r.until, ring: true, ring_lead_min: 10, start_date: d, task_id: id });
      return out;
    });
  }
  return { RATE, FRAME, MAX_TEXT, LIMIT, UNSURE, splitter, batch, tidy, rest, join, clock, isDate, span, first, clean, draft, marks, problem, ops };
})();
if (typeof module !== "undefined") module.exports = Speech;
