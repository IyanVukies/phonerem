"use strict";
/* "Jadwal basi": sesi terakhir sebuah task sudah lewat, task belum selesai, dan tidak ada sesi berikutnya.
   Satu aturan untuk jendela utama, widget, dan Toki. Versi Android: Stale.kt (kasus tes: shared/stale_cases.json). */
const Stale = {
  MAX_AGE_S: 14 * 86400,   // lebih lama dari ini tidak ditanyakan lagi
  LATER_MS: 3 * 3600e3,    // "Nanti" = tanya lagi 3 jam kemudian
  isWork: (t) => !!t && t.kind === "work",
  /** [{ task, block }] dari yang paling baru lewat. */
  list(tasks, blocks, nowMs) {
    const last = new Map(), now = nowMs / 1000;
    for (const b of Object.values(blocks || {})) {
      if (!b.task_id) continue;
      const c = last.get(b.task_id);
      if (!c || b.end_ts > c.end_ts) last.set(b.task_id, b);
    }
    return [...last.values()]
      .filter((b) => b.end_ts <= now && now - b.end_ts <= Stale.MAX_AGE_S && tasks[b.task_id] && tasks[b.task_id].status !== "done")
      .sort((a, b) => b.end_ts - a.end_ts)
      .map((b) => ({ task: tasks[b.task_id], block: b }));
  },
  _later() { try { return JSON.parse(localStorage.getItem("staleLater")) || {}; } catch { return {}; } },
  later(blockId) {
    const m = Stale._later(), now = Date.now();
    for (const k of Object.keys(m)) if (m[k] < now) delete m[k];
    m[blockId] = now + Stale.LATER_MS;
    localStorage.setItem("staleLater", JSON.stringify(m));
  },
  /** Yang perlu ditanyakan sekarang oleh Toki/widget (yang ditunda dilewati). */
  ask(S, nowMs) {
    const m = Stale._later();
    return Stale.list(S.tasks || {}, S.blocks || {}, nowMs).find((x) => !(m[x.block.id] > nowMs) && !((S.projects || {})[x.task.project_id] || {}).archived) || null;
  },
};
if (typeof module !== "undefined") module.exports = Stale;
