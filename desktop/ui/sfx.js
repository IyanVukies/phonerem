"use strict";
/* Bunyi kecil: simpan, mulai/selesai merekam, gagal, naik level, dan Toki ngomong. Semua dibunyikan jendela utama (boleh tersembunyi di tray),
   supaya widget dan balon Toki tidak saling menimpa. Dering jadwal dan alarm Pomodoro terpisah (sound.rs). Kontrak: docs/bunyi.md. */
const Sfx = {
  ctx: null, buf: {}, free: 0, talk: null, nap: 0, log: [], GAP: 0.055,
  /** Sedang merekam: diam, supaya tidak masuk ke mikrofon. */
  busy: () => typeof V !== "undefined" && !!(V.rec || V.starting),
  on: () => localStorage.getItem("bunyiKecil") !== "0",
  async ready() {
    if (!Sfx.ctx) Sfx.ctx = new AudioContext();
    clearTimeout(Sfx.nap); Sfx.nap = setTimeout(() => { if (Sfx.ctx.currentTime >= Sfx.free) Sfx.ctx.suspend().catch(() => {}); }, 8000); // perangkat suara tidak dibiarkan menyala
    if (Sfx.ctx.state !== "running") await Sfx.ctx.resume(); return Sfx.ctx;
  },
  load: (name) => Sfx.buf[name] || (Sfx.buf[name] = fetch(`sfx/${name}.wav`).then((r) => r.arrayBuffer()).then((b) => Sfx.ctx.decodeAudioData(b)).catch((e) => { delete Sfx.buf[name]; throw e; })),
  /** Mengembalikan lama bunyinya (detik), 0 kalau tidak berbunyi. Yang datang bersamaan antre, tidak bertumpuk. */
  async play(name, force) {
    if (!Sfx.on() || (!force && Sfx.busy())) return 0;
    const asked = Date.now();
    try {
      const c = await Sfx.ready(), b = await Sfx.load(name); if ((!force && Sfx.busy()) || Date.now() - asked > 1500) return 0;
      Sfx.hush(); const s = c.createBufferSource(), at = Math.max(c.currentTime + 0.01, Sfx.free); if (at - c.currentTime > 1.5) return 0;
      s.buffer = b; s.connect(c.destination); s.start(at); Sfx.free = at + b.duration + 0.06; Sfx.log.push(name); if (Sfx.log.length > 50) Sfx.log.shift(); return at + b.duration - c.currentTime;
    } catch { return 0; }
  },
  /** Aba-aba sebelum mikrofon disambungkan; paling lama setengah detik walau perangkat suaranya macet. */
  cue: (name) => Promise.race([Sfx.play(name, true).then((s) => (s ? new Promise((r) => setTimeout(r, Math.min(400, s * 1000 + 40))) : 0)), new Promise((r) => setTimeout(r, 500))]),
  /** Huruf mana saja yang berbunyi: [detik, nada (Hz)]. Tiap 4 huruf, tidak pernah lebih rapat dari GAP. Kalimat tanya naik di ujung. */
  notes(text, ms) {
    const N = [0, 2, 4, -3, 5, 7, -1], out = [], ask = /\?\s*$/.test(text), n = text.length; let seen = 0, last = -1;
    for (let i = 0; i < n; i++) {
      if (!/[\p{L}\p{N}]/u.test(text[i]) || seen++ % 4) continue;
      const t = (ms / 1000) * (i / n); if (last >= 0 && t - last < Sfx.GAP) { seen--; continue; }
      last = t; out.push([t, 330 * 2 ** ((N[text.toLowerCase().charCodeAt(i) % 7] * 0.7 + (ask && i > n - 9 ? 4 : 0)) / 12)]);
    }
    return out;
  },
  /** Toki ngomong. Seluruhnya dijadwalkan sekali di muka, jadi tetap pas walau jendelanya tersembunyi. at = Date.now() saat hurufnya mulai muncul. */
  async say(text, at) {
    const ms = talkMs(text); Sfx.hush(); if (!ms || !Sfx.on() || Sfx.busy()) return;
    const me = (Sfx.talk = { out: null });
    try {
      const c = await Sfx.ready(); if (Sfx.talk !== me || Sfx.busy()) return;
      const out = (me.out = c.createGain()), t0 = c.currentTime + 0.02, late = (Date.now() - at) / 1000; out.gain.value = 0.3; out.connect(c.destination);
      for (const [t, f] of Sfx.notes(text, ms)) {
        const x = t0 + t - late; if (x < c.currentTime) continue;
        const o = c.createOscillator(), g = c.createGain(); o.frequency.setValueAtTime(f * 0.8, x); o.frequency.exponentialRampToValueAtTime(f * 1.35, x + 0.05);
        g.gain.setValueAtTime(0.0001, x); g.gain.exponentialRampToValueAtTime(1, x + 0.004); g.gain.exponentialRampToValueAtTime(0.001, x + 0.064); o.connect(g).connect(out); o.start(x); o.stop(x + 0.08);
      }
      Sfx.free = Math.max(Sfx.free, t0 + ms / 1000 - late); Sfx.log.push("ngomong"); if (Sfx.log.length > 50) Sfx.log.shift();
    } catch { /* tanpa perangkat suara: teksnya tetap jalan */ }
  },
  /** Kalimatnya dilewati (diklik) atau obrolannya ditutup. */
  hush() { const t = Sfx.talk; Sfx.talk = null; if (t && t.out) { t.out.gain.value = 0; t.out.disconnect(); Sfx.free = Math.min(Sfx.free, Sfx.ctx.currentTime); } },
};
if (typeof module !== "undefined") module.exports = Sfx;
