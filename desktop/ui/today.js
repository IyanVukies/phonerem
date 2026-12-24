"use strict";
/* Isi kotak "Perlu perhatian", "Penting, belum dijadwalkan", pilihan task saat fokus, dan pencarian.
   Fungsi murni, tanpa tampilan. Versi Android: Today.kt (kasus tes: shared/today_cases.json). */
const Today = {
  MAX: 3,
  /** Digilir per jenis, supaya satu jenis yang banyak tidak menutupi yang lain. */
  interleave(lists) {
    const out = [], n = Math.max(0, ...lists.map((l) => l.length));
    for (let i = 0; i < n; i++) for (const l of lists) if (i < l.length) out.push(l[i]);
    return out;
  },
  /** in: { tasks, blocks, today, now (detik), stale: [task id], chase: [task id], plans: [{ id, state }], urgent: (t) => bool }
      tasks sudah tanpa task di Loop yang diarsipkan. out: { items: [{ kind, id }], loose: [task id] } */
  attention(x) {
    const next = new Set(x.blocks.filter((b) => b.task_id && b.end_ts > x.now).map((b) => b.task_id)), used = new Set([...x.stale, ...x.chase]);
    const waiting = (t) => !!t.chase && t.status !== "done", open = x.tasks.filter((t) => t.status !== "done" && !waiting(t)), by = (a, b) => (a < b ? -1 : a > b ? 1 : 0);
    const late = open.filter((t) => t.due && t.due < x.today && !used.has(t.id)).sort((a, b) => (a.priority || 2) - (b.priority || 2) || by(a.due, b.due) || by(a.id, b.id)).map((t) => t.id);
    late.forEach((id) => used.add(id));
    const plan = (st) => x.plans.filter((p) => p.state === st).map((p) => p.id), mk = (kind) => (id) => ({ kind, id });
    const items = Today.interleave([x.stale.map(mk("stale")), x.chase.map(mk("chase")), late.map(mk("late")), plan("macet").map(mk("macet")), plan("cek").map(mk("cek"))]);
    // Normal adalah nilai bawaan, jadi baru dianggap penting kalau juga mendesak
    const loose = open.filter((t) => !used.has(t.id) && !next.has(t.id) && (t.priority === 1 || ((t.priority || 2) === 2 && x.urgent(t))))
      .sort((a, b) => (a.priority || 2) - (b.priority || 2) || by(a.due || "9999", b.due || "9999") || by(a.id, b.id)).map((t) => t.id);
    return { items, loose };
  },
  /** Sesi Kerja yang sedang berjalan: fokus langsung ke sini tanpa bertanya. */
  running(tasks, blocks, now) {
    const by = new Map(tasks.map((t) => [t.id, t]));
    const b = blocks.filter((b) => b.start_ts <= now && b.end_ts > now && by.has(b.task_id)).sort((a, b) => b.start_ts - a.start_ts).find((b) => { const t = by.get(b.task_id); return t.kind === "work" && t.status !== "done" && !t.chase; });
    return b ? b.task_id : null;
  },
  /** Task Kerja untuk pilihan fokus: sesi hari ini, lalu yang sedang jalan, lalu sesi terdekat. */
  focusPicks(tasks, blocks, now, dayEnd, max = 5) {
    const ok = new Map(tasks.filter((t) => t.kind === "work" && t.status !== "done" && !t.chase).map((t) => [t.id, t])), day0 = dayEnd - 86400;
    const own = blocks.filter((b) => ok.has(b.task_id)).sort((a, b) => a.start_ts - b.start_ts), out = new Set();
    for (const b of own) if (b.end_ts > day0 && b.start_ts < dayEnd) out.add(b.task_id);
    for (const t of tasks) if (ok.has(t.id) && t.status === "doing") out.add(t.id);
    for (const b of own) if (b.start_ts >= dayEnd) out.add(b.task_id);
    return [...out].slice(0, max);
  },
  norm: (s) => String(s || "").toLowerCase().normalize("NFD").replace(/[\u0300-\u036f]/g, ""),
  /** rows: [{ kind, id, title, more, done }]. Semua kata harus ada (di judul atau more); judul yang cocok lebih dulu, yang selesai belakangan. */
  search(rows, q, max = 6) {
    const words = Today.norm(q).split(/\s+/).filter(Boolean); if (!words.length) return [];
    const hit = [];
    rows.forEach((r, i) => {
      const t = Today.norm(r.title), all = t + "\n" + Today.norm(r.more);
      if (!words.every((w) => all.includes(w))) return;
      const w = words[0], s = !words.every((x) => t.includes(x)) ? 3 : t.startsWith(w) ? 0 : t.split(/[^\p{L}\p{N}]+/u).some((x) => x.startsWith(w)) ? 1 : 2;
      hit.push({ r, s: s + (r.done ? 10 : 0), i });
    });
    hit.sort((a, b) => a.s - b.s || a.i - b.i);
    const n = {}; return hit.filter((h) => (n[h.r.kind] = (n[h.r.kind] || 0) + 1) <= max).map((h) => h.r);
  },
};
if (typeof module !== "undefined") module.exports = Today;
