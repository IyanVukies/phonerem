"use strict";
/* Satu jalur tulis Timeloo PC: ubah lokal dulu, masuk antrean tersimpan, dikirim berurutan, lalu sync.
   Tanpa DOM dan tanpa jaringan (dites di desktop/tests/store.test.js).

   S.q     antrean permintaan: { k id op, g grup (= batch hapus), t waktu, m, p, b, l label, r base_rev, sent, rr rev balasan, h tahan sampai }
   S.base  baris ASLI dari server untuk setiap baris yang disentuh antrean (null = belum ada di server).
           Tampilan = data server + antrean. Setiap ada data baru: kembalikan base, terapkan data, terapkan ulang antrean. */
const Store = (() => {
  const TABLES = ["projects", "tasks", "subtasks", "blocks", "focus", "hydration", "sleep", "prefs", "plans", "milestones", "notes"];
  const WAIT = ["waiting_for", "waiting_what", "waiting_since", "chase"];
  const NO_WAIT = { waiting_for: null, waiting_what: null, waiting_since: null, chase: null, chase_count: 0 };
  const AUTO = new Set(["updated_at", "created_at", "rev", "done_at", "start_ts", "end_ts", "deleted"]); // diisi server / turunan

  const newId = (p) => p + Date.now().toString(36) + [...crypto.getRandomValues(new Uint8Array(8))].map((x) => (x % 36).toString(36)).join("");
  const ts = (iso) => Math.floor(Date.parse(iso) / 1000);
  function isoOf(sec, like) { // waktu ISO dengan offset yang sama seperti contoh
    const m = /([+-])(\d\d):(\d\d)$/.exec(like || "") || [0, "+", "07", "00"], off = (m[1] === "-" ? -1 : 1) * (Number(m[2]) * 60 + Number(m[3]));
    return new Date((sec + off * 60) * 1000).toISOString().slice(0, 19) + `${m[1]}${m[2]}:${m[3]}`;
  }
  const split = (p) => { const [path, qs] = p.split("?"); return { seg: path.split("/").slice(2), q: new URLSearchParams(qs || "") }; };

  /* ---- tiruan kecil server: satu op diterapkan ke data lokal. Balasan: daftar perubahan [{ tb, id, a, b }]. */
  function apply(S, op) {
    const log = [], { seg, q } = split(op.p), [res, id, sub] = seg, b = op.b || {}, now = Math.floor(op.t / 1000);
    const put = (tb, rid, row) => {
      const o = S.base[tb] || (S.base[tb] = {}), a = S[tb][rid] || null;
      if (!(rid in o)) o[rid] = a;
      if (row) S[tb][rid] = row; else delete S[tb][rid];
      log.push({ tb, id: rid, a, b: row });
    };
    const set = (tb, rid, ch) => { const r = S[tb][rid]; if (r) put(tb, rid, { ...r, ...ch, updated_at: op.t }); };
    const add = (tb, row) => { if (!S[tb][row.id]) put(tb, row.id, { created_at: op.t, updated_at: op.t, rev: 0, deleted: false, ...row }); };
    const kids = (tb, col, rid) => Object.values(S[tb]).filter((r) => r[col] === rid);
    const task = (v, cur = {}) => { // aturan server: status, menunggu, milestone → plan → loop
      v = { ...v };
      if ("status" in v) { v.done_at = v.status === "done" ? op.t : null; if (v.status === "done") Object.assign(v, NO_WAIT); }
      if (v.milestone_id && S.milestones[v.milestone_id]) v.plan_id = S.milestones[v.milestone_id].plan_id;
      else if ("plan_id" in v && v.plan_id !== cur.plan_id && !v.milestone_id) v.milestone_id = null;
      if (v.plan_id && S.plans[v.plan_id]) v.project_id = S.plans[v.plan_id].loop_id;
      else if (cur.plan_id && !("plan_id" in v) && "project_id" in v && v.project_id !== cur.project_id) v.plan_id = v.milestone_id = null;
      return v;
    };
    const lenToTask = (x) => { if (x.task_id) set("tasks", x.task_id, { estimate_min: Math.max(1, Math.round((x.end_ts - x.start_ts) / 60)) }); };
    const block = (v, quiet) => { const x = { title: null, task_id: null, ring: true, ring_lead_min: 10, ...v, start_ts: ts(v.start), end_ts: ts(v.end) }; add("blocks", x); if (!quiet) lenToTask(x); return x; };
    const dropTask = (rid) => { if (!S.tasks[rid]) return; for (const tb of ["blocks", "subtasks", "focus"]) for (const r of kids(tb, "task_id", rid)) put(tb, r.id, null); put("tasks", rid, null); };
    const dropPlan = (rid, mode) => {
      if (!S.plans[rid]) return;
      for (const t of kids("tasks", "plan_id", rid)) mode === "delete" ? dropTask(t.id) : set("tasks", t.id, { plan_id: null, milestone_id: null });
      for (const tb of ["milestones", "notes"]) for (const r of kids(tb, "plan_id", rid)) put(tb, r.id, null);
      put("plans", rid, null);
    };
    const doneFlag = (v) => { v = { ...v }; if ("done" in v) { v.done_at = v.done ? op.t : null; delete v.done; } return v; };

    if (op.m === "POST" && res === "trash") { // Urungkan: kembalikan persis yang tadi hilang
      for (const [tb, row] of (op.x || {}).rows || []) if (!S[tb][row.id]) put(tb, row.id, row);
      for (const [tb, rid, ch] of (op.x || {}).links || []) if (S[tb][rid]) set(tb, rid, Object.fromEntries(Object.entries(ch).filter(([k]) => S[tb][rid][k] == null)));
    } else if (op.m === "POST") {
      if (res === "projects") add("projects", { color: "#D97757", position: 0, archived: false, ...b });
      else if (res === "tasks" && sub === "subtasks") add("subtasks", { done: false, position: 0, ...b, task_id: id });
      else if (res === "tasks") add("tasks", task({ project_id: null, notes: "", due: null, estimate_min: 60, priority: 2, complexity: null, kind: "reminder", position: 0, plan_id: null, milestone_id: null, ...NO_WAIT, status: "todo", ...b }));
      else if (res === "blocks" && id === "bulk") { // durasi task = sesi terpanjang
        const top = new Map(); for (const x of b.blocks.map((v) => block(v, true))) if (!top.has(x.task_id) || x.end_ts - x.start_ts > top.get(x.task_id).end_ts - top.get(x.task_id).start_ts) top.set(x.task_id, x);
        top.forEach(lenToTask);
      }
      else if (res === "blocks") block(b);
      else if (res === "plans" && sub === "milestones") add("milestones", { target: null, estimate_min: null, position: 0, done_at: null, ...b, plan_id: id });
      else if (res === "plans" && sub === "notes") add("notes", { kind: "note", reason: "", url: null, superseded_by: null, ...b, plan_id: id });
      else if (res === "plans") {
        const { milestones, ...p } = b;
        add("plans", { loop_id: null, target: null, position: 0, paused_until: null, done_at: null, ...p });
        (milestones || []).forEach((m, i) => add("milestones", { target: null, estimate_min: null, done_at: null, position: i, ...m, plan_id: p.id }));
      } else if (res === "focus") add("focus", b);
      else if (res === "hydration") add("hydration", b);
      else if (res === "sleep" && id === "start") add("sleep", { id: op.to || b.id, sleep_ts: b.ts, wake_ts: null, actual_sleep_ts: null, actual_wake_ts: null, source: "button" });
      else if (res === "sleep" && sub === "wake") { if (S.sleep[id] && S.sleep[id].wake_ts == null) set("sleep", id, { wake_ts: b.ts }); }
      else if (res === "sleep") add("sleep", { ...b, actual_sleep_ts: b.sleep_ts, actual_wake_ts: b.wake_ts, source: "manual" });
    } else if (op.m === "PATCH") {
      if (res === "tasks") {
        set("tasks", id, task(b, S.tasks[id]));
        if (b.estimate_min) for (const x of kids("blocks", "task_id", id)) if (x.end_ts > now && x.end_ts - x.start_ts !== b.estimate_min * 60)
          set("blocks", x.id, { end_ts: x.start_ts + b.estimate_min * 60, end: isoOf(x.start_ts + b.estimate_min * 60, x.start) });
      } else if (res === "blocks") {
        const cur = S.blocks[id];
        if (cur) {
          const v = { ...b }; if (v.start) v.start_ts = ts(v.start); if (v.end) v.end_ts = ts(v.end);
          set("blocks", id, v); const x = S.blocks[id];
          if (x.end_ts - x.start_ts !== cur.end_ts - cur.start_ts) lenToTask(x);
        }
      } else if (res === "plans") {
        set("plans", id, doneFlag(b));
        if ("loop_id" in b) for (const t of kids("tasks", "plan_id", id)) set("tasks", t.id, { project_id: b.loop_id });
      } else if (S[res]) set(res, id, res === "milestones" ? doneFlag(b) : b);
    } else if (op.m === "PUT" && res === "prefs") put("prefs", id, { ...(S.prefs[id] || { created_at: op.t, rev: 0, deleted: false }), id, value: String(b.value), updated_at: op.t });
    else if (op.m === "DELETE") {
      if (res === "tasks") dropTask(id);
      else if (res === "plans") dropPlan(id, q.get("tasks") || "keep");
      else if (res === "projects" && S.projects[id]) {
        const all = q.get("tasks") === "delete";
        for (const p of kids("plans", "loop_id", id)) all ? dropPlan(p.id, "delete") : set("plans", p.id, { loop_id: null });
        for (const t of kids("tasks", "project_id", id)) all ? dropTask(t.id) : set("tasks", t.id, { project_id: null });
        put("projects", id, null);
      } else if (res === "milestones") {
        for (const t of kids("tasks", "milestone_id", id)) set("tasks", t.id, { milestone_id: null });
        if (S.milestones[id]) put("milestones", id, null);
      } else if (S[res] && S[res][id]) put(res, id, null);
    }
    if (op.rr) { const tb = S[sub] ? sub : res, rid = S[sub] || op.m === "POST" && !sub ? op.to || b.id : id; if (S[tb] && S[tb][rid]) S[tb][rid] = { ...S[tb][rid], rev: op.rr }; }
    return log;
  }

  /** Kembalikan ke data server, jalankan fn (mis. terapkan hasil sync), lalu terapkan ulang antrean. */
  function rebase(S, fn) {
    for (const [tb, rows] of Object.entries(S.base)) for (const [id, row] of Object.entries(rows)) if (row) S[tb][id] = row; else delete S[tb][id];
    S.base = {};
    if (fn) fn();
    for (const op of S.q) apply(S, op);
  }
  /** Hasil /v1/sync. acked = op yang sudah dijawab server SEBELUM sync diminta: pengaruhnya sudah ada di hasil ini. */
  function merge(S, r, acked, full) {
    rebase(S, () => {
      S.q = S.q.filter((o) => !acked.has(o.k));
      if (full) for (const tb of TABLES) S[tb] = {}; // unduhan lengkap: buang sisa yang tidak ada di server
      for (const tb of TABLES) for (const row of r[tb] || []) if (row.deleted) delete S[tb][row.id]; else S[tb][row.id] = row;
      S.rev = r.rev;
    });
  }

  /** Server dipulihkan dari cadangan: yang sudah dijawab tapi belum ikut sync mungkin hilang, jadi dikirim ulang (idempoten). rev lama tidak berarti lagi. */
  function newEpoch(S) { for (const o of S.q) { delete o.sent; delete o.rr; delete o.r; } }

  /* ---- antrean ---- */
  const made = (o) => o.m !== "POST" ? [] : [o.b && o.b.id, ...((o.b || {}).blocks || []).map((x) => x.id), ...((o.b || {}).milestones || []).map((x) => x.id)].filter(Boolean);
  const mentions = (o, ids) => { const s = o.p + JSON.stringify(o.b || ""); return ids.some((i) => s.includes(i)); };
  /** Op yang hanya dimengerti server 0.9+. */
  const needsNew = (o) => /^\/v1\/(plans|milestones|notes|trash|conflicts|blocks\/bulk|prefs\/cicil)/.test(o.p)
    || (/^\/v1\/tasks/.test(o.p) && ["plan_id", "milestone_id", ...WAIT].some((k) => (o.b || {})[k] != null));
  const unsent = (S) => S.q.filter((o) => !o.sent);
  /** Yang harus menunggu server baru, termasuk op yang menunjuk ke data buatannya. */
  function parked(S) {
    const out = new Set(), ids = [];
    for (const o of unsent(S)) if (o.old || (S.v9 !== true && needsNew(o)) || (ids.length && mentions(o, ids))) { out.add(o); ids.push(...made(o)); }
    return out;
  }
  const next = (S) => { const p = parked(S); return unsent(S).find((o) => !p.has(o)) || null; };

  /** Emoji yang terpotong (separuh surrogate) membuat server gagal 500 terus dan antrean macet: ganti dengan tanda �. */
  const clean = (b) => b && JSON.parse(JSON.stringify(b), (_, v) => (typeof v === "string" ? v.replace(/[\ud800-\udbff](?![\udc00-\udfff])|(?<![\ud800-\udbff])[\udc00-\udfff]/g, "\ufffd") : v));

  function enqueue(S, list, now = Date.now()) {
    const g = newId("b");
    const ops = list.map((o) => {
      const op = { k: newId("q"), g, t: now, ...o, b: clean(o.b) }, { seg } = split(op.p);
      if (op.m === "PATCH" && S[seg[0]] && S[seg[0]][seg[1]] && S[seg[0]][seg[1]].rev) op.r = S[seg[0]][seg[1]].rev;
      if (op.m === "DELETE" && S.v9 !== true) op.h = now + 10e3; // server lama tidak bisa memulihkan: tahan selama tombol Urungkan tampil
      S.q.push(op);
      return op;
    });
    return { g, ops, log: ops.map((op) => apply(S, op)) };
  }
  /** Kebalikan satu op yang sudah telanjur terkirim. */
  function invert(op, log) {
    const { seg } = split(op.p), res = seg[0];
    if (op.m === "DELETE") return [{ m: "POST", p: `/v1/trash/${op.g}/restore`, b: {}, l: "Urungkan hapus", x: {
      rows: log.filter((c) => c.a && !c.b).map((c) => [c.tb, c.a]),
      links: log.filter((c) => c.a && c.b).map((c) => [c.tb, c.id, Object.fromEntries(Object.keys(c.a).filter((k) => !AUTO.has(k) && c.a[k] !== c.b[k]).map((k) => [k, c.a[k]]))]) } }];
    if (op.m === "PATCH") {
      const c = log.find((x) => x.tb === res && x.id === seg[1]); if (!c || !c.b) return [];
      const ch = Object.fromEntries(Object.keys(c.b).filter((k) => !AUTO.has(k) && (c.a[k] ?? null) !== (c.b[k] ?? null)).map((k) => [k, c.a[k] ?? null]));
      if ("done" in (op.b || {}) && ["plans", "milestones"].includes(res)) ch.done = !!c.a.done_at;
      return Object.keys(ch).length ? [{ m: "PATCH", p: `/v1/${res}/${seg[1]}`, b: ch, l: "Urungkan" }] : [];
    }
    if (op.m === "POST" && res === "plans" && seg.length === 1) return [{ m: "DELETE", p: `/v1/plans/${op.b.id}?tasks=delete`, l: "Urungkan" }];
    if (op.m === "POST") return log.filter((c) => !c.a && c.b).map((c) => ({ m: "DELETE", p: `/v1/${c.tb}/${c.id}`, l: "Urungkan" }));
    return [];
  }
  /** Batalkan satu grup tulis: yang belum terkirim dicabut, yang sudah dikirim dibalik. */
  function undo(S, h, inflight) {
    const back = [], cut = new Set();
    h.ops.forEach((op, i) => {
      if (op.drop) return;
      const free = S.q.includes(op) && !op.sent && op.k !== inflight; if (free) cut.add(op);
      // pernah dicoba kirim tapi jawabannya hilang: mungkin sudah sampai, jadi tetap dibalik (aman kalau ternyata belum)
      if (!free || (op.tried && (op.m !== "DELETE" || S.v9 === true))) back.unshift(...invert(op, h.log[i]));
    });
    const ids = [...cut].flatMap(made);
    if (cut.size) rebase(S, () => { S.q = S.q.filter((o) => !cut.has(o) && !(ids.length && !o.sent && o.k !== inflight && mentions(o, ids))); });
    return back.length ? enqueue(S, back) : null;
  }

  /** Alamat lengkap yang dikirim (base_rev untuk PATCH, batch untuk DELETE). */
  function url(op) {
    const add = op.m === "PATCH" && op.r ? "base_rev=" + op.r : op.m === "DELETE" ? "batch=" + op.g : "";
    return add ? op.p + (op.p.includes("?") ? "&" : "?") + add : op.p;
  }
  /** Server menerima op. */
  function ack(S, op, res) {
    op.sent = true;
    if (/^\/v1\/sleep\/start/.test(op.p) && res && res.id !== op.b.id) { // perangkat lain sudah menekan Sleep: pakai sesi itu
      op.to = res.id;
      for (const o of S.q) if (!o.sent) o.p = o.p.replace("/v1/sleep/" + op.b.id, "/v1/sleep/" + res.id);
    }
    if (res && res.rev && res.id) {
      op.rr = res.rev;
      const path = op.m === "PATCH" ? op.p.split("?")[0] : `/v1/${split(op.p).seg.slice(-1)[0]}/${res.id}`;
      for (const o of S.q) if (!o.sent && o.m === "PATCH" && o.p === path) o.r = res.rev; // perubahan kita sendiri bukan bentrok
    }
    rebase(S);
  }
  /** Loop/Project/milestone tujuannya sudah dihapus di perangkat lain: lepas tautannya supaya isinya tidak ikut hilang. */
  function unlink(op, err) {
    if (op.m !== "POST" || !["/v1/tasks", "/v1/plans"].includes(op.p)) return false;
    const gone = ["milestone_id", "plan_id", "project_id", "loop_id"].filter((k) => op.b[k] && String(err.message).includes(op.b[k]));
    for (const k of gone) op.b[k] = null;
    return gone.length > 0;
  }
  /** Pengirim. cb: { send(m, path, body) → balasan atau throw { status }, changed(), dropped(op, err), moved(op), offline(bool, status), idle(sent) } */
  function runner(getS, cb) {
    let busy = false, timer = null;
    const self = {
      inflight: null,
      async flush() {
        if (busy || !getS().token) return;
        busy = true; let sent = 0;
        try {
          for (;;) {
            const S = getS(), op = next(S);
            if (!op || !S.token) break;
            if (op.h && op.h > Date.now()) { clearTimeout(timer); timer = setTimeout(self.flush, op.h - Date.now() + 50); break; }
            self.inflight = op.k; op.tried = true;
            let res = null, err = null;
            try { res = await cb.send(op.m, url(op), op.b); } catch (e) { err = e; }
            self.inflight = null;
            if (getS() !== S || !S.q.includes(op)) break; // keluar/masuk akun di tengah jalan
            if (err) {
              const st = err.status || 0;
              if (st === 401) break;
              if (!st || st >= 500 || st === 408 || st === 429) { cb.offline(true, st); break; }
              cb.offline(false);
              if (st === 409 && op.m === "POST" && !op.p.startsWith("/v1/trash") || st === 404 && op.m === "DELETE" && err.message !== "Not Found") err = null; // sudah pernah sampai
              else if ((st === 404 && err.message === "Not Found") || st === 405) { op.old = true; if (needsNew(op)) S.v9 = false; cb.changed(); continue; } // server lama: simpan dulu
              else if (st === 422 && op.b && op.b.task_id && op.p === "/v1/focus") { op.b.task_id = null; continue; } // task-nya sudah dihapus: tetap dicatat
              else if (st === 422 && unlink(op, err)) { rebase(S); cb.changed(); if (cb.moved) cb.moved(op); continue; }
              else {
                op.drop = true; rebase(S, () => { S.q = S.q.filter((o) => o !== op); });
                sent++; cb.changed(); cb.dropped(op, err); continue;
              }
            } else cb.offline(false);
            ack(S, op, res); sent++; cb.changed();
          }
        } finally { busy = false; self.inflight = null; }
        if (sent) cb.idle();
      },
    };
    return self;
  }

  /* ---- pindahan dari 0.10: dlQueue & focusQueue ---- */
  function migrate(S) {
    const push = (m, p, b, l) => S.q.push({ k: newId("q"), g: newId("b"), t: Date.now(), m, p, b, l });
    for (const o of S.dlQueue || []) {
      if (o.op === "hyd_add") { delete S.hydration[o.body.id]; push("POST", "/v1/hydration", o.body, "Teguk"); }
      else if (o.op === "hyd_del") push("DELETE", "/v1/hydration/" + o.id, undefined, "Teguk");
      else if (o.op === "sleep_start") { delete S.sleep[o.body.id]; push("POST", "/v1/sleep/start", o.body, "Tidur"); }
      else if (o.op === "sleep_wake") push("POST", `/v1/sleep/${o.id}/wake`, { ts: o.ts }, "Tidur");
      else if (o.op === "sleep_patch") push("PATCH", "/v1/sleep/" + o.id, o.body, "Tidur");
      else if (o.op === "sleep_manual") { delete S.sleep[o.body.id]; push("POST", "/v1/sleep", o.body, "Tidur"); }
      else if (o.op === "sleep_del") push("DELETE", "/v1/sleep/" + o.id, undefined, "Tidur");
      else if (o.op === "pref") push("PUT", "/v1/prefs/" + o.key, { value: o.value }, "Pengaturan");
    }
    for (const f of S.focusQueue || []) push("POST", "/v1/focus", f, "Catatan fokus");
    delete S.dlQueue; delete S.focusQueue;
  }
  /** Id semua baris yang perubahannya belum sampai server (task ikut ditandai kalau sesi/subtask-nya yang berubah). */
  function pendingIds(S) {
    const out = new Set();
    for (const o of unsent(S)) {
      const { seg } = split(o.p); if (seg[1]) out.add(seg[1]);
      for (const i of made(o)) out.add(i);
      for (const x of [o.b || {}, ...((o.b || {}).blocks || [])]) if (x.task_id) out.add(x.task_id);
      const bl = seg[0] === "blocks" && S.blocks[seg[1]]; if (bl && bl.task_id) out.add(bl.task_id);
    }
    return out;
  }
  return { TABLES, NO_WAIT, newId, isoOf, apply, rebase, merge, newEpoch, enqueue, undo, invert, url, ack, needsNew, parked, unsent, next, runner, migrate, pendingIds };
})();
if (typeof module !== "undefined") module.exports = Store;
