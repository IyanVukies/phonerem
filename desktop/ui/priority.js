"use strict";
/* Aturan prioritas — satu-satunya tempat business logic untuk Ringkasan, kedua matrix, dan panel task.
   Data asli tetap 3 tingkat; pengelompokan 2 kategori hanya untuk matrix. */

const RULES = {
  URGENT_BUFFER_DAYS: 2,   // mendesak kalau sisa hari <= ini + sisa durasi / jam kerja per hari
  WORK_HOURS_PER_DAY: 4,
  WIP_LIMIT_DEFAULT: 3,
};

const IMPORTANCE = { 1: "Tinggi", 2: "Normal", 3: "Rendah" }; // kolom server: priority
const COMPLEXITY = { 1: "Ringan", 2: "Sedang", 3: "Berat" };  // tingkat kesulitan, bukan durasi

const Prio = {
  importance: (t) => t.priority || 2,                    // kosong dianggap Normal (default)
  isImportant: (t) => Prio.importance(t) !== 3,          // Tinggi & Normal = penting
  isComplex: (t) => (t.complexity ? t.complexity >= 2 : null), // Sedang & Berat = kompleks; kosong = null

  /** Hari kalender dari hari ini ke deadline (negatif = lewat). null kalau tanpa deadline. */
  daysLeft(t, now = new Date()) {
    if (!t.due) return null;
    const [y, m, d] = t.due.split("-").map(Number);
    const today = new Date(now.getFullYear(), now.getMonth(), now.getDate());
    return Math.round((new Date(y, m - 1, d) - today) / 86400e3);
  },

  /** Sisa durasi (menit) = total sesi yang belum lewat; kalau belum ada sesi → Durasi; kalau kosong → 0. */
  remainingMin(t, blocks, now = Date.now()) {
    const up = blocks.filter((b) => b.task_id === t.id && b.end_ts * 1000 > now);
    if (up.length) return up.reduce((s, b) => s + (b.end_ts * 1000 - Math.max(b.start_ts * 1000, now)) / 60e3, 0);
    return t.estimate_min || 0;
  },

  /** true/false, atau null kalau tanpa deadline (tidak dianggap tidak mendesak). */
  isUrgent(t, blocks, now = new Date()) {
    const dl = Prio.daysLeft(t, now);
    if (dl === null) return null;
    if (dl < 0) return true;
    const needDays = Prio.remainingMin(t, blocks, now.getTime()) / 60 / RULES.WORK_HOURS_PER_DAY;
    return dl <= RULES.URGENT_BUFFER_DAYS + needDays;
  },

  /** Impact–Complexity: quick | major | fill | low | unclassified */
  icQuadrant(t) {
    const c = Prio.isComplex(t);
    if (c === null) return "unclassified";
    return Prio.isImportant(t) ? (c ? "major" : "quick") : (c ? "low" : "fill");
  },

  /** Eisenhower: do | schedule | minimize | review | nodeadline */
  eisQuadrant(t, blocks, now) {
    const u = Prio.isUrgent(t, blocks, now);
    if (u === null) return "nodeadline";
    return Prio.isImportant(t) ? (u ? "do" : "schedule") : (u ? "minimize" : "review");
  },

  /** Teks deadline singkat + alasan mendesak, mis. "lewat 2 hari", "besok", "4 hari · sisa 8 j". */
  dueText(t, blocks, now = new Date()) {
    const dl = Prio.daysLeft(t, now);
    if (dl === null) return "";
    let s = dl < -1 ? `lewat ${-dl} hari` : dl === -1 ? "lewat 1 hari" : dl === 0 ? "hari ini" : dl === 1 ? "besok" : `${dl} hari`;
    const rem = Prio.remainingMin(t, blocks, now.getTime());
    if (dl >= 0 && rem >= 60 && Prio.isUrgent(t, blocks, now) && dl > RULES.URGENT_BUFFER_DAYS) s += ` · sisa ${Math.round(rem / 60)} j`;
    return s;
  },

  /** Urutan transparan: Impact–Complexity = kepentingan dulu lalu deadline; Eisenhower = deadline terdekat. */
  byImportanceThenDue: (a, b) => Prio.importance(a) - Prio.importance(b) || dueKey(a) - dueKey(b),
  byDue: (a, b) => dueKey(a) - dueKey(b) || Prio.importance(a) - Prio.importance(b),

  /** Progress per task (subtask tidak dihitung terpisah). */
  progress(tasks) {
    const done = tasks.filter((t) => t.status === "done").length;
    return { done, total: tasks.length, pct: tasks.length ? Math.round((done * 100) / tasks.length) : 0 };
  },
};
function dueKey(t) { return t.due ? Number(t.due.replace(/-/g, "")) : 99999999; }

const IC_QUADS = {
  quick: { title: "Quick Wins", sub: "penting · ringan", bg: "#E4EDDC" },
  major: { title: "Major Work", sub: "penting · kompleks", bg: "#F6E3D9" },
  fill: { title: "Fill-ins", sub: "tidak penting · ringan", bg: "#EFEDE4" },
  low: { title: "Low Value", sub: "tidak penting · kompleks", bg: "#EFEDE4" },
};
const EIS_QUADS = {
  do: { title: "Kerjakan", sub: "", bg: "#F7E1DB" },
  schedule: { title: "Jadwalkan", sub: "", bg: "#F6E3D9" },
  minimize: { title: "Minimalkan", sub: "saran: persingkat", bg: "#EFEDE4" },
  review: { title: "Tinjau ulang", sub: "saran: perlu dikerjakan?", bg: "#EFEDE4" },
};
