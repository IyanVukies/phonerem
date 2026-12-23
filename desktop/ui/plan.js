"use strict";
/* Logika inti Project (milestone, langkah berikutnya, cicil, kesehatan). Tanpa DOM dan tanpa zona waktu:
   tanggal = "YYYY-MM-DD", jam = menit sejak 00.00. Port: Plan.kt (Android) dan app/plan.py (server).
   Kasus uji bersama: shared/plan_cases.json. Ubah rumus = ubah di ketiganya. */
const Plan = {
  STUCK_DAYS: 7,      // Macet: selama ini tanpa langkah berikutnya
  CHASE_LIMIT: 2,     // sudah ditagih sebanyak ini tanpa balasan = Perlu dicek
  CHASE_WORKDAYS: 3,  // tagih lagi setelah sekian hari kerja
  DEFAULTS: { len: 120, days: [1, 3, 4, 6], weekday_start: 19 * 60, weekend_start: 9 * 60, day_end: 22 * 60 }, // days: 0 = Minggu

  /* ---- tanggal ---- */
  _d: (s) => { const [y, m, d] = s.split("-").map(Number); return new Date(Date.UTC(y, m - 1, d)); },
  addDays(s, n) { const x = Plan._d(s); x.setUTCDate(x.getUTCDate() + n); return x.toISOString().slice(0, 10); },
  dow: (s) => Plan._d(s).getUTCDay(),
  daysBetween: (a, b) => Math.round((Plan._d(b) - Plan._d(a)) / 86400e3),
  addWorkdays(s, n) { let x = s; while (n > 0) { x = Plan.addDays(x, 1); if (![0, 6].includes(Plan.dow(x))) n--; } return x; },
  /** Bagi rata n milestone dari hari ini sampai target; milestone terakhir = target. */
  spread(today, target, n) {
    const span = Math.max(0, Plan.daysBetween(today, target));
    return Array.from({ length: n }, (_, i) => Plan.addDays(today, Math.round((span * (i + 1)) / n)));
  },

  /* ---- jam kerja milestone ----
     tasks: [{ id, done, waiting, estimate_min }], blocks: [{ task_id, start_ts, end_ts }] (hanya milik milestone itu) */
  effort(estimateMin, tasks, blocks, nowTs) {
    let progress = 0, scheduled = 0;
    for (const t of tasks) {
      const own = blocks.filter((b) => b.task_id === t.id), mins = (l) => l.reduce((a, b) => a + Math.round((b.end_ts - b.start_ts) / 60), 0);
      const past = mins(own.filter((b) => b.end_ts <= nowTs));
      progress += t.done && !past ? t.estimate_min || 0 : past;
      if (!t.done && !t.waiting) scheduled += mins(own.filter((b) => b.end_ts > nowTs));
    }
    const est = estimateMin || 0;
    progress = Math.min(progress, est);
    const need = Math.max(0, est - progress);
    return { progress_min: progress, need_min: need, scheduled_min: Math.min(scheduled, need), unscheduled_min: Math.max(0, need - scheduled) };
  },

  /* ---- cicil ----
     busy: [{ date, start, end }] menit. Satu sesi per hari pilihan; mulai di jam kesukaan, mundur per 30 menit kalau bentrok. */
  _slot(date, len, o, busy) {
    const wk = [0, 6].includes(Plan.dow(date)), mine = busy.filter((b) => b.date === date);
    for (let s = wk ? o.weekend_start : o.weekday_start; s + len <= o.day_end; s += 30)
      if (!mine.some((b) => b.start < s + len && b.end > s)) return s;
    return null;
  },
  /** need menit antara from..to (inklusif). sessions = usulan, capacity_min = semua slot yang ada, short_min = kekurangannya. */
  suggest(need, from, to, opts, busy) {
    const o = { ...Plan.DEFAULTS, ...opts }, sessions = []; let left = need, cap = 0;
    for (let d = from; d <= to; d = Plan.addDays(d, 1)) {
      if (!o.days.includes(Plan.dow(d))) continue;
      const s = Plan._slot(d, o.len, o, busy);
      if (s === null) continue;
      cap += o.len;
      if (left > 0) { const len = Math.max(30, Math.min(o.len, left)); sessions.push({ date: d, start: s, len }); left -= len; }
    }
    return { sessions, fits: left <= 0, capacity_min: cap, short_min: Math.max(0, left) };
  },
  /** Jalan keluar kalau tidak muat. earliest = tanggal paling awal boleh mulai (null = tidak ditawarkan). */
  options(need, from, to, opts, busy, earliest) {
    const o = { ...Plan.DEFAULTS, ...opts }, out = [];
    if (earliest && earliest < from) {
      const r = Plan.suggest(need, earliest, to, o, busy);
      if (r.fits) out.push({ kind: "earlier", from: r.sessions[0].date, sessions: r.sessions });
    }
    for (const len of [60, 120, 180, 240]) if (len > o.len) {
      const r = Plan.suggest(need, from, to, { ...o, len }, busy);
      if (r.fits) { out.push({ kind: "longer", len, sessions: r.sessions }); break; }
    }
    const far = Plan.suggest(need, from, Plan.addDays(to, 180), o, busy);
    if (far.fits) out.push({ kind: "later", target: far.sessions[far.sessions.length - 1].date, sessions: far.sessions });
    return out;
  },

  /* ---- langkah berikutnya & kesehatan ----
     p: { created_ts, paused_until, done, tasks: [{ id, done, done_ts, waiting, chase, chase_count }],
          blocks: [{ task_id, start_ts, end_ts }], milestones: [{ id, done, target, short_min }] } */
  next(p, nowTs) {
    const open = new Set(p.tasks.filter((t) => !t.done && !t.waiting).map((t) => t.id));
    const b = p.blocks.filter((x) => open.has(x.task_id) && x.end_ts > nowTs).sort((a, c) => a.start_ts - c.start_ts)[0];
    return b || null;
  },
  /** state: selesai | jeda | macet | cek | tunggu | aman. reasons urut dari yang paling penting. */
  health(p, today, nowTs) {
    if (p.done) return { state: "selesai", reasons: [] };
    if (p.paused_until && p.paused_until > today) return { state: "jeda", reasons: [] };
    const open = p.tasks.filter((t) => !t.done), wait = open.filter((t) => t.waiting), next = Plan.next(p, nowTs), reasons = [];
    const allWait = open.length > 0 && wait.length === open.length;
    if (!next && !allWait) {
      const past = p.blocks.filter((b) => b.end_ts <= nowTs).map((b) => b.end_ts), done = p.tasks.filter((t) => t.done && t.done_ts).map((t) => t.done_ts);
      const days = Math.floor((nowTs - Math.max(p.created_ts, ...past, ...done)) / 86400);
      if (days >= Plan.STUCK_DAYS) reasons.push({ code: "stuck", days });
    }
    const stuck = reasons.length > 0;
    for (const m of p.milestones) if (!m.done) {
      if (m.target && m.target < today) reasons.push({ code: "late", milestone_id: m.id, days: Plan.daysBetween(m.target, today) });
      else if (m.short_min > 0) reasons.push({ code: "short", milestone_id: m.id, short_min: m.short_min });
    }
    for (const t of wait) if ((t.chase_count || 0) >= Plan.CHASE_LIMIT) reasons.push({ code: "no_reply", task_id: t.id, count: t.chase_count });
    return { state: stuck ? "macet" : reasons.length ? "cek" : allWait ? "tunggu" : "aman", reasons };
  },
};
if (typeof module !== "undefined") module.exports = Plan;
