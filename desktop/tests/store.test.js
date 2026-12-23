// node desktop/tests/store.test.js — antrean tulis: optimistis, rebase, urungkan, server lama
const assert = require("assert"), St = require("../ui/store.js");
const fresh = (x) => Object.assign({ token: "t", rev: 0, v9: true, q: [], base: {} }, Object.fromEntries(St.TABLES.map((t) => [t, {}])), x);
const row = (id, o) => ({ id, rev: 1, deleted: false, created_at: 1, ...o });
const T = 1.8e12, isoT = (s) => St.isoOf(s, "+07:00");
const err = (status, message) => Object.assign(new Error(message || "x"), { status });
const run = (S, send, cb = {}) => St.runner(() => S, { send, changed() {}, dropped() {}, offline() {}, idle() {}, ...cb });
const tests = {
  "efek server ditiru: panjang sesi <-> durasi, hapus berantai"() {
    const S = fresh({ tasks: { a: row("a", { estimate_min: 60 }) } });
    St.enqueue(S, [{ m: "POST", p: "/v1/blocks", b: { id: "b1", task_id: "a", start: isoT(T / 1000 + 3600), end: isoT(T / 1000 + 3600 + 5400) } }], T);
    assert.equal(S.tasks.a.estimate_min, 90);
    St.enqueue(S, [{ m: "PATCH", p: "/v1/tasks/a", b: { estimate_min: 30 } }], T);
    assert.equal(S.blocks.b1.end_ts - S.blocks.b1.start_ts, 1800); assert.equal(Date.parse(S.blocks.b1.end) / 1000, S.blocks.b1.end_ts);
    St.enqueue(S, [{ m: "DELETE", p: "/v1/tasks/a" }], T);
    assert.deepEqual([S.tasks, S.blocks], [{}, {}]);
  },
  "milestone -> plan -> loop, selesai mengosongkan menunggu"() {
    const S = fresh({ plans: { p: row("p", { loop_id: "L" }) }, milestones: { m: row("m", { plan_id: "p" }) }, tasks: { a: row("a", { chase: "2026-12-28", waiting_for: "X", status: "todo" }) } });
    St.enqueue(S, [{ m: "PATCH", p: "/v1/tasks/a", b: { milestone_id: "m" } }]); assert.equal(S.tasks.a.project_id, "L"); assert.equal(S.tasks.a.plan_id, "p");
    St.enqueue(S, [{ m: "PATCH", p: "/v1/tasks/a", b: { status: "done" } }]); assert.equal(S.tasks.a.chase, null); assert(S.tasks.a.done_at);
    St.enqueue(S, [{ m: "PATCH", p: "/v1/plans/p", b: { loop_id: "Z" } }]); assert.equal(S.tasks.a.project_id, "Z");
  },
  "sync tidak menimpa perubahan yang belum terkirim"() {
    const S = fresh({ tasks: { a: row("a", { title: "lama", due: null }) } });
    St.enqueue(S, [{ m: "PATCH", p: "/v1/tasks/a", b: { title: "baru" } }]);
    St.merge(S, { rev: 9, tasks: [row("a", { title: "dari HP", due: "2026-12-30", rev: 9 }), row("b", { title: "B", rev: 8 })] }, new Set());
    assert.equal(S.tasks.a.title, "baru"); assert.equal(S.tasks.a.due, "2026-12-30"); assert.equal(S.base.tasks.a.title, "dari HP"); assert(S.tasks.b); assert.equal(S.rev, 9);
  },
  async "terkirim berurutan; op yang sudah dijawab tetap terlihat sampai sync"() {
    const S = fresh(), seen = [];
    St.enqueue(S, [{ m: "POST", p: "/v1/tasks", b: { id: "a", title: "A" } }, { m: "PATCH", p: "/v1/tasks/a", b: { title: "A2" } }]);
    let rev = 10; await run(S, async (m, p) => { seen.push(m + p); return { id: "a", rev: ++rev }; }).flush();
    assert.deepEqual(seen, ["POST/v1/tasks", "PATCH/v1/tasks/a?base_rev=11"]);
    assert.equal(S.tasks.a.title, "A2"); assert.equal(St.unsent(S).length, 0); assert.equal(S.tasks.a.rev, 12);
    St.merge(S, { rev: 12, tasks: [row("a", { title: "A2", rev: 12 })] }, new Set(S.q.map((o) => o.k))); assert.equal(S.q.length, 0); assert.deepEqual(S.base, {});
  },
  async "offline berhenti dan menyimpan; 4xx membuang hanya op itu"() {
    const S = fresh({ tasks: { a: row("a", { title: "asli" }), b: row("b", { title: "b" }) } }); let off = null, drop = [];
    St.enqueue(S, [{ m: "PATCH", p: "/v1/tasks/a", b: { title: "x" } }]); St.enqueue(S, [{ m: "PATCH", p: "/v1/tasks/b", b: { title: "y" } }]);
    let mode = "net"; const r = run(S, async (m, p) => { if (mode === "net") throw err(0); if (p.includes("/a")) throw err(422, "tolak"); return { id: "b", rev: 5 }; }, { offline: (v) => { off = v; }, dropped: (o) => drop.push(o.p) });
    await r.flush(); assert.equal(off, true); assert.equal(S.q.length, 2);
    mode = "ok"; await r.flush(); assert.deepEqual(drop, ["/v1/tasks/a"]); assert.equal(S.tasks.a.title, "asli"); assert.equal(S.tasks.b.title, "y"); assert.equal(off, false);
  },
  async "401 dan 5xx/429 tidak membuang apa pun"() {
    for (const st of [401, 408, 429, 500, 503]) { const S = fresh(); St.enqueue(S, [{ m: "POST", p: "/v1/tasks", b: { id: "a", title: "A" } }]); await run(S, async () => { throw err(st); }).flush(); assert.equal(St.unsent(S).length, 1, st); }
  },
  async "kirim ulang yang ternyata sudah sampai (409/404) dianggap berhasil"() {
    const S = fresh({ tasks: { z: row("z", {}) } }); St.enqueue(S, [{ m: "POST", p: "/v1/tasks", b: { id: "a", title: "A" } }, { m: "DELETE", p: "/v1/tasks/z" }]);
    await run(S, async (m) => { throw err(m === "POST" ? 409 : 404, "task tidak ditemukan"); }, { dropped: () => assert.fail("dibuang") }).flush(); assert.equal(St.unsent(S).length, 0);
  },
  "urungkan sebelum terkirim mencabut op"() {
    const S = fresh({ tasks: { a: row("a", { title: "A" }) }, blocks: { x: row("x", { task_id: "a" }) } });
    const h = St.enqueue(S, [{ m: "DELETE", p: "/v1/tasks/a" }]); assert(!S.blocks.x); St.undo(S, h); assert(S.tasks.a && S.blocks.x); assert.equal(S.q.length, 0); assert.deepEqual(S.base, {});
  },
  async "urungkan sesudah terkirim memakai trash dan memulihkan tautan"() {
    const S = fresh({ projects: { L: row("L", { name: "L" }) }, tasks: { a: row("a", { project_id: "L" }) } });
    const h = St.enqueue(S, [{ m: "DELETE", p: "/v1/projects/L?tasks=keep" }]); assert.equal(S.tasks.a.project_id, null);
    await run(S, async () => null).flush(); St.merge(S, { rev: 3, projects: [row("L", { deleted: true })], tasks: [row("a", { project_id: null, rev: 3 })] }, new Set(S.q.map((o) => o.k)));
    St.undo(S, h); assert.equal(S.q[0].p, `/v1/trash/${h.g}/restore`); assert.equal(S.projects.L.name, "L"); assert.equal(S.tasks.a.project_id, "L");
  },
  async "urungkan cicil yang sudah terkirim: semua sesi dihapus dalam satu batch"() {
    const S = fresh({ tasks: { a: row("a", { estimate_min: 60 }) } }), bl = (id, d) => ({ id, task_id: "a", start: isoT(T / 1000 + d), end: isoT(T / 1000 + d + 7200) });
    const h = St.enqueue(S, [{ m: "POST", p: "/v1/blocks/bulk", b: { blocks: [bl("b1", 0), bl("b2", 86400)] } }]); await run(S, async () => []).flush();
    const u = St.undo(S, h); assert.equal(u.ops.length, 2); assert.equal(new Set(u.ops.map((o) => St.url(o).split("batch=")[1])).size, 1); assert.deepEqual(S.blocks, {});
  },
  async "server lama: fitur baru disimpan, fitur lama tetap jalan"() {
    const S = fresh({ v9: false }), sent = [];
    St.enqueue(S, [{ m: "POST", p: "/v1/plans", b: { id: "plan1", name: "P" } }, { m: "POST", p: "/v1/tasks", b: { id: "task1", title: "T", plan_id: "plan1" } }, { m: "POST", p: "/v1/blocks", b: { id: "blk1", task_id: "task1", start: isoT(1), end: isoT(3601) } }, { m: "POST", p: "/v1/tasks", b: { id: "task2", title: "biasa" } }]);
    const r = run(S, async (m, p, b) => { sent.push(b.id); return {}; }); await r.flush(); assert.deepEqual(sent, ["task2"]); assert.equal(St.unsent(S).length, 3);
    S.v9 = true; await r.flush(); assert.deepEqual(sent, ["task2", "plan1", "task1", "blk1"]);
  },
  async "server lama: hapus ditahan 10 detik supaya bisa diurungkan"() {
    const S = fresh({ v9: false, tasks: { a: row("a", {}) } }); const h = St.enqueue(S, [{ m: "DELETE", p: "/v1/tasks/a" }]); let n = 0;
    const r = run(S, async () => { n++; }); await r.flush(); assert.equal(n, 0); St.undo(S, h); assert(S.tasks.a);
  },
  async "tidur dari perangkat lain: Wake diarahkan ke sesi yang aktif"() {
    const S = fresh(), sent = []; St.enqueue(S, [{ m: "POST", p: "/v1/sleep/start", b: { id: "loc", ts: 10 } }, { m: "POST", p: "/v1/sleep/loc/wake", b: { ts: 99 } }]);
    await run(S, async (m, p) => { sent.push(p); return { id: "hp", rev: 4 }; }).flush(); assert.equal(sent[1], "/v1/sleep/hp/wake"); assert.equal(S.sleep.hp.wake_ts, 99); assert(!S.sleep.loc);
  },
  async "urungkan setelah balasan hilang: tetap dibalik karena mungkin sudah sampai"() {
    const S = fresh({ tasks: { a: row("a", { title: "A" }) } }), sent = [], h = St.enqueue(S, [{ m: "DELETE", p: "/v1/tasks/a" }]);
    let mode = "hilang"; const r = run(S, async (m, p) => { sent.push(m + " " + p); if (mode === "hilang") throw err(0); return null; }); await r.flush();
    St.undo(S, h); assert(S.tasks.a); assert.equal(S.q.length, 1); mode = "ok"; await r.flush(); assert.equal(sent[1], `POST /v1/trash/${h.g}/restore`);
    const n = St.enqueue(S, [{ m: "POST", p: "/v1/tasks", b: { id: "n", title: "N" } }]); mode = "hilang"; await r.flush(); St.undo(S, n); assert(!S.tasks.n); mode = "ok"; await r.flush(); assert(sent[3].startsWith("DELETE /v1/tasks/n?"));
  },
  async "Loop dihapus di perangkat lain: task baru tetap tersimpan, tautannya saja yang lepas"() {
    const S = fresh({ projects: { L: row("L1", { name: "L" }) } }), moved = []; St.enqueue(S, [{ m: "POST", p: "/v1/tasks", b: { id: "a", title: "A", project_id: "L1" }, l: "A" }]);
    await run(S, async (m, p, b) => { if (b.project_id) throw err(422, "Loop L1 tidak ada"); return { id: "a", rev: 3 }; }, { moved: (o) => moved.push(o.l), dropped: () => assert.fail("dibuang") }).flush();
    assert.deepEqual(moved, ["A"]); assert.equal(S.tasks.a.project_id, null); assert.equal(St.unsent(S).length, 0);
  },
  "emoji terpotong diganti, emoji utuh tetap"() {
    const S = fresh(); St.enqueue(S, [{ m: "POST", p: "/v1/tasks", b: { id: "a", title: "x \ud83d y \udc4d \ud83d\udc4d" } }]); assert.equal(S.q[0].b.title, "x \ufffd y \ufffd \ud83d\udc4d");
  },
  "epoch baru: salinan lokal diganti, antrean dikirim ulang"() {
    const S = fresh({ rev: 90, tasks: { a: row("a", { title: "A", rev: 80 }), z: row("z", {}) } });
    St.enqueue(S, [{ m: "PATCH", p: "/v1/tasks/a", b: { title: "A2" } }, { m: "POST", p: "/v1/tasks", b: { id: "n", title: "N" } }]); S.q[1].sent = true;
    St.newEpoch(S); St.merge(S, { rev: 5, tasks: [row("a", { title: "A", rev: 2 })] }, new Set(), true);
    assert.deepEqual(Object.keys(S.tasks).sort(), ["a", "n"]); assert.equal(S.tasks.a.title, "A2"); assert.equal(St.unsent(S).length, 2); assert.equal(St.url(S.q[0]), "/v1/tasks/a"); assert.equal(S.rev, 5);
  },
  "pindahan antrean 0.10"() {
    const S = fresh({ hydration: { h1: { id: "h1" } }, dlQueue: [{ op: "hyd_add", body: { id: "h1", ts: 1, sips: 1, ml_per_sip: 20 } }, { op: "pref", key: "hydration.target_ml", value: 1500 }], focusQueue: [{ id: "f1", task_id: null, start_ts: 1, end_ts: 2, minutes: 25 }] });
    St.migrate(S); St.rebase(S); assert.deepEqual(S.q.map((o) => o.p), ["/v1/hydration", "/v1/prefs/hydration.target_ml", "/v1/focus"]); assert(S.hydration.h1 && S.focus.f1); assert.equal(S.prefs["hydration.target_ml"].value, "1500"); assert.equal(S.base.hydration.h1, null);
  },
};
(async () => { for (const [n, f] of Object.entries(tests)) { try { await f(); } catch (e) { console.error("GAGAL", n); throw e; } } console.log(`store: ok (${Object.keys(tests).length})`); process.exit(0); })().catch((e) => { console.error(e); process.exit(1); });
