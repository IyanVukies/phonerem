"use strict";
/* Task berulang: tanggal, teks aturan, mana yang ditampilkan, dan pengulangan buatan lokal. Tanpa DOM dan tanpa jaringan.
   Tanggal = "YYYY-MM-DD". Jam pengulangan selalu WIB, sama dengan server, supaya id dan jamnya identik di semua perangkat.
   Kasus uji bersama: shared/repeat_cases.json. Dipakai juga oleh widget dan Toki. */
const Repeat = {
  AHEAD: 13, // pengulangan dibuat untuk hari ini sampai 13 hari ke depan
  /** Kolom aturan yang diturunkan ke setiap pengulangan. */
  COPY: ["title", "notes", "project_id", "plan_id", "priority", "complexity", "kind", "estimate_min"],
  HARI: ["Min", "Sen", "Sel", "Rab", "Kam", "Jum", "Sab"], BULAN: ["Jan", "Feb", "Mar", "Apr", "Mei", "Jun", "Jul", "Agu", "Sep", "Okt", "Nov", "Des"],

  /* ---- tanggal ---- */
  _d: (s) => { const [y, m, d] = s.split("-").map(Number); return Date.UTC(y, m - 1, d) / 86400e3; },
  _s: (n) => new Date(n * 86400e3).toISOString().slice(0, 10),
  dow: (s) => (Repeat._d(s) + 4) % 7, // 0 = Minggu
  add: (s, n) => Repeat._s(Repeat._d(s) + n),
  /** Tanggal WIB dari waktu (ms). */
  today: (ms = Date.now()) => new Date(ms + 7 * 3600e3).toISOString().slice(0, 10),
  days: (r) => (Array.isArray(r.days) ? r.days : String(r.days ?? "").split(",").filter(Boolean)).map(Number),
  skips: (r) => String(r.skips || "").split(",").filter(Boolean),
  _hit(r, n) {
    const s0 = Repeat._d(r.start_date), ev = r.every || 1, d = new Date(n * 86400e3);
    if (r.freq === "day") return (n - s0) % ev === 0;
    if (r.freq === "week") {
      const days = Repeat.days(r), mon = (x) => Math.floor((x + 3) / 7); // minggu = Senin sampai Minggu
      return (days.length ? days : [(s0 + 4) % 7]).includes((n + 4) % 7) && (mon(n) - mon(s0)) % ev === 0;
    }
    const a = new Date(s0 * 86400e3), y = d.getUTCFullYear(), m = d.getUTCMonth(), last = new Date(Date.UTC(y, m + 1, 0)).getUTCDate();
    return ((y - a.getUTCFullYear()) * 12 + m - a.getUTCMonth()) % ev === 0 && d.getUTCDate() === Math.min(r.month_day || a.getUTCDate(), last);
  },
  /** Semua tanggal aturan di from..to (inklusif). */
  dates(r, from, to) {
    const skip = new Set(Repeat.skips(r)), out = [], a = Math.max(Repeat._d(from), Repeat._d(r.start_date)), b = Math.min(Repeat._d(to), r.until ? Repeat._d(r.until) : Infinity);
    for (let n = a; n <= b; n++) if (Repeat._hit(r, n) && !skip.has(Repeat._s(n))) out.push(Repeat._s(n));
    return out;
  },
  /** Tanggal pertama mulai `from`, atau null. Sejauh 13 bulan cukup untuk "tiap 12 bulan". */
  first: (r, from) => { const s = from > r.start_date ? from : r.start_date; return Repeat.dates(r, s, Repeat.add(s, 400))[0] || null; },

  /** "Tiap Sen dan Kam, 19.00" */
  label(r) {
    const n = r.every || 1, dan = (l) => (l.length < 2 ? l.join("") : l.slice(0, -1).join(", ") + (l.length > 2 ? "," : "") + " dan " + l[l.length - 1]); let s;
    if (r.freq === "day") s = n > 1 ? `Tiap ${n} hari` : "Tiap hari";
    else if (r.freq === "week") {
      const d = [1, 2, 3, 4, 5, 6, 0].filter((x) => Repeat.days(r).includes(x)), k = d.join(""), names = dan(d.map((x) => Repeat.HARI[x]));
      s = n > 1 ? `Tiap ${n} minggu di ${names}` : k === "1234560" ? "Tiap hari" : k === "12345" ? "Tiap hari kerja" : `Tiap ${names}`;
    } else s = r.month_day === 31 ? (n > 1 ? `Tiap ${n} bulan di akhir bulan` : "Tiap akhir bulan") : `Tiap ${n > 1 ? n + " " : ""}bulan tanggal ${r.month_day}`;
    if (r.time) s += ", " + r.time.replace(":", ".");
    if (r.until) { const [y, m, d] = r.until.split("-").map(Number); s += `, sampai ${d} ${Repeat.BULAN[m - 1]} ${y}`; }
    return s;
  },

  /** Dari pengulangan terbuka satu aturan hanya satu yang tampil: yang terakhir sampai hari ini, atau yang terdekat berikutnya. */
  visible(tasks, today) {
    const pick = new Map();
    for (const t of tasks) if (t.repeat_id && t.status !== "done") {
      const c = pick.get(t.repeat_id), d = t.repeat_date;
      if (!c || (d <= today ? c.repeat_date > today || d > c.repeat_date : c.repeat_date > today && d < c.repeat_date)) pick.set(t.repeat_id, t);
    }
    return pick.size ? tasks.filter((t) => !t.repeat_id || t.status === "done" || pick.get(t.repeat_id) === t) : tasks;
  },
  /** Pengulangan yang harinya belum tiba: belum perlu perhatian. */
  later: (t, today) => !!t.repeat_id && t.status !== "done" && t.repeat_date > today,

  /* ---- pengulangan lokal, sama dengan buatan server ---- */
  key: (r, date) => `${r.id}-${date.replace(/-/g, "")}`,
  minutes: (r) => r.estimate_min || 60,
  span(r, date) {
    const start = `${date}T${r.time}:00+07:00`, a = Date.parse(start) / 1000, b = a + Repeat.minutes(r) * 60, end = new Date((b + 7 * 3600) * 1000).toISOString().slice(0, 19) + "+07:00";
    return { start, end, start_ts: a, end_ts: b };
  },
  task: (r, date) => ({ ...Object.fromEntries(Repeat.COPY.map((k) => [k, r[k] ?? null])), id: "rt-" + Repeat.key(r, date), estimate_min: r.estimate_min || (r.time ? 60 : null), milestone_id: null, status: "todo", done_at: null, due: r.time ? null : date,
    waiting_for: null, waiting_what: null, waiting_since: null, chase: null, chase_count: 0, repeat_id: r.id, repeat_date: date, repeat_own: false, missed: false }),
  block: (r, date, taskId) => ({ id: "rb-" + Repeat.key(r, date), task_id: taskId, title: null, ...Repeat.span(r, date), ring: r.ring, ring_lead_min: r.ring_lead_min }),
  /** Tanggal yang harus punya baris hari ini. */
  window: (r, today) => (r.paused ? [] : Repeat.dates(r, today, Repeat.add(today, Repeat.AHEAD))),
};
if (typeof module !== "undefined") module.exports = Repeat;
