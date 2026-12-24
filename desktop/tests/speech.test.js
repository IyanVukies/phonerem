// node desktop/tests/speech.test.js — Catat suara: potong rekaman, rapikan teks, periksa usulan, operasi simpan
const assert = require("assert"), Sp = require("../ui/speech.js"), St = require("../ui/store.js"), Rp = require("../ui/repeat.js");
const NOW = Date.parse("2026-12-24T10:00:00+07:00"), D = (n) => Rp.add("2026-12-24", n); // Kamis
let seq = 0; const key = () => "k" + ++seq;
const S = () => Object.assign({ token: "t", rev: 0, v9: true, rep: true, q: [], base: {} }, Object.fromEntries(St.TABLES.map((t) => [t, {}])), {
  projects: { L1: { id: "L1", name: "Tesis" }, L2: { id: "L2", name: "Arsip", archived: true } }, plans: { P1: { id: "P1", loop_id: "L1", name: "Proposal" }, P2: { id: "P2", loop_id: "L1", done_at: 5 } } });
const item = (o) => ({ title: "Revisi bab 3", notes: "", project_id: "L1", plan_id: null, kind: "work", priority: 2, estimate_min: 60, due: null, start: null, repeat: null, waiting: null, unsure: [], quote: "revisi bab tiga", ...o });
const one = (o) => Sp.clean({ items: [item(o)] }, S(), NOW, key).items[0];
/** Rekaman tiruan: [detik, keras 0..1], ucapan = nada yang naik turun. */
const audio = (...parts) => { const a = []; for (const [sec, v] of parts) for (let i = 0; i < sec * Sp.RATE; i++) a.push(Math.sin(i / 9) * v * (0.7 + 0.3 * Math.sin(i / 2500)) + (Math.random() - 0.5) * 0.002); return Float32Array.from(a); };
const cut = (pcm, step = 1440) => { const sp = Sp.splitter(), out = []; for (let i = 0; i < pcm.length; i += step) out.push(...sp.push(pcm.subarray(i, i + step))); out.push(...sp.flush()); return out.map((x) => x.length / Sp.RATE); };
const near = (a, b, tol = 0.8) => assert(Math.abs(a - b) <= tol, `${a} bukan sekitar ${b}`);
const tests = {
  "sunyi tidak pernah menjadi potongan"() {
    assert.deepEqual(cut(audio([20, 0])), []); assert.deepEqual(cut(new Float32Array(Sp.RATE * 40)), []);
    assert.deepEqual(cut(audio([3, 0], [0.09, 0.5], [3, 0])), []); // satu ketukan
  },
  "dipotong di jeda, sunyi panjang dibuang"() {
    const c = cut(audio([2, 0], [6, 0.3], [1, 0], [4, 0.3], [10, 0], [3, 0.3])); assert.equal(c.length, 3, c); near(c[0], 6); near(c[1], 4); near(c[2], 3);
    assert.equal(cut(audio([2, 0.3], [0.9, 0], [2, 0.3], [0.3, 0])).length, 1); // jeda pendek di awal belum memotong
  },
  "bicara tanpa jeda: dipotong sebelum 28 detik di titik paling pelan, tidak ada yang hilang"() {
    const c = cut(audio([25, 0.3], [0.2, 0.02], [30, 0.3])); assert(c.every((x) => x <= 28.1), c); near(c[0], 25.1, 0.3); near(c.reduce((a, b) => a + b, 0), 55.2, 1);
  },
  "ukuran kiriman tidak berpengaruh"() { const a = audio([1, 0], [6, 0.3], [2, 0], [3, 0.3]); assert.deepEqual(cut(a, 100), cut(a, 5000)); },
  "antrean yang menumpuk digabung sampai 28 detik"() {
    const c = (sec) => new Int16Array(sec * Sp.RATE).fill(1), b = Sp.batch([c(10), c(10), c(10)]); assert.equal(b.n, 2); assert.equal(b.pcm.length, 20 * Sp.RATE); assert(b.pcm.every((x) => x === 1)); assert.equal(Sp.batch([c(28)]).n, 1);
  },
  "teks dirapikan dan disambung"() {
    for (const s of ["[Musik]", "(tepuk tangan)", "♪ ♪", " . ", "Terima kasih telah menonton!", "Terima kasih sudah menonton.", "Subtitle by Amara"]) assert.equal(Sp.tidy(s), "", s);
    assert.equal(Sp.tidy(" Besok  jam 9 [Musik] rapat."), "Besok jam 9 rapat."); assert.equal(Sp.tidy("Terima kasih ke Pak Budi."), "Terima kasih ke Pak Budi.");
    assert.equal(Sp.tidy("Rapat besok. Rapat besok. Rapat besok. Rapat besok. Rapat besok."), "Rapat besok."); assert.equal(Sp.tidy("bab 1, bab 2, bab 3, bab 4"), "bab 1, bab 2, bab 3, bab 4");
    assert.equal(Sp.join("", "a"), "a"); assert.equal(Sp.join("a", "b"), "a b"); assert.equal(Sp.join("a\n", "b"), "a\nb"); assert.equal(Sp.join("a", ""), "a");
  },
  "usulan yang baik diterima apa adanya"() {
    const a = one({ start: D(1) + "T19:00", due: D(5), estimate_min: 90, plan_id: "P1", priority: 1, unsure: ["start"] });
    assert.deepEqual([a.title, a.project_id, a.plan_id, a.kind, a.priority, a.estimate_min, a.due, a.date, a.time, a.unsure, a.on], ["Revisi bab 3", "L1", "P1", "work", 1, 90, D(5), D(1), "19:00", ["start"], true]);
  },
  "id, tipe, dan nilai yang salah dikosongkan dan ditandai"() {
    const a = one({ project_id: "zz", kind: "bom", priority: 9, estimate_min: "60", due: "2026-02-31", start: "besok", unsure: ["ngawur", 3, "title", "constructor"] });
    assert.deepEqual([a.project_id, a.kind, a.priority, a.estimate_min, a.due, a.date], [null, "reminder", 2, 60, null, null]); assert.deepEqual(a.unsure, ["title", "loop", "kind", "priority", "estimate", "due", "start"]);
    assert.equal(one({ project_id: "L2" }).project_id, null); assert.deepEqual([one({ plan_id: "P2" }).plan_id, one({ plan_id: "P2" }).unsure], [null, ["loop"]]); assert.equal(one({ plan_id: "P1", project_id: null }).project_id, "L1"); // Loop ikut Project
    for (const r of [null, 5, {}, { items: "x" }, { items: [null, 1, "a", {}, { title: "" }] }]) assert.deepEqual(Sp.clean(r, S(), NOW, key).items, []);
    assert.equal(Sp.clean({ items: [{ title: { a: 1 }, quote: "beli tinta", project_id: { x: 1 } }] }, S(), NOW, key).items[0].title, "beli tinta"); assert.equal(one({ title: "x".repeat(999) }).title.length, 300); assert.equal(one({ title: "<img src=x>" }).title, "<img src=x>");
    assert.equal(Sp.clean({ items: Array(99).fill(item()) }, S(), NOW, key).items.length, 50);
  },
  "pengulangan dan menunggu diperiksa"() {
    const R = { freq: "week", every: 1, days: [1, 4], month_day: null, time: "19:00", start_date: D(0), until: null };
    const a = one({ repeat: R, start: D(1) + "T08:00", due: D(1) }); assert.deepEqual([a.repeat.days, a.repeat.time, a.date, a.due], [[1, 4], "19:00", null, null]);
    for (const x of [{ freq: "year" }, { every: 0 }, { days: [] }, { days: [9] }, { time: "25:00" }, { until: "kapan" }, { until: D(-9) }]) { const b = one({ repeat: { ...R, ...x } }); assert.equal(b.repeat, null, JSON.stringify(x)); assert(b.unsure.includes("repeat")); }
    assert.equal(one({ repeat: { ...R, start_date: "2020-01-01" } }).repeat.start_date, D(0)); assert.equal(one({ repeat: { ...R, freq: "month", days: null, month_day: 31 } }).repeat.month_day, 31);
    const w = one({ waiting: { for: "Pak Budi", what: "data", chase: D(4) }, start: D(1) + "T08:00" }); assert.deepEqual([w.waiting, w.date], [{ for: "Pak Budi", what: "data", chase: D(4) }, null]);
    assert.deepEqual([one({ waiting: { for: "A", what: "b", chase: "2020-01-01" } }).waiting.chase, one({ waiting: { for: "A" } }).unsure], ["2026-12-29", ["waiting"]]); // 3 hari kerja
    const both = one({ waiting: { for: "A" }, repeat: R }); assert.equal(both.waiting, null); assert.deepEqual(Sp.marks({ ...both, unsure: ["due", "start", "waiting"] }), ["waiting"]);
  },
  "yang belum beres tidak bisa disimpan"() {
    const p = (o) => Sp.problem({ ...one({}), ...o }, NOW); assert.equal(p({}), null); assert.match(p({ title: " " }), /judul/); assert.match(p({ estimate_min: NaN }), /durasi/); assert.match(p({ date: D(1), time: "" }), /jam/);
    assert.match(p({ date: D(0), time: "09.59" }), /lewat/); assert.equal(p({ date: D(0), time: "10.01" }), null); assert.equal(p({ date: D(0), time: "xx", waiting: { chase: D(1) } }), null);
  },
  "operasi simpan: masuk antrean, tampil lokal, satu Urungkan untuk semuanya"() {
    const s = S(), R = { freq: "day", every: 1, days: [], month_day: null, time: "08:00", start_date: D(0), until: null };
    const l = [one({ start: D(1) + "T19:00", estimate_min: 90 }), one({ title: "Tunggu data", waiting: { for: "Pak Budi", what: "data", chase: D(4) } }), one({ title: "Vitamin", repeat: R, estimate_min: 5 }), one({ title: "Bayar kos", repeat: { ...R, freq: "month", month_day: 1, time: null } })], o = Sp.ops(l, s, NOW);
    assert.deepEqual(o.map((x) => x.p.slice(4)), ["tasks", "blocks", "tasks", "tasks", "blocks", "repeats", "tasks", "repeats"]); assert.equal(o[1].b.end, D(1) + "T20:30:00+07:00");
    const h = St.enqueue(s, o, NOW), t = Object.values(s.tasks), by = (n) => t.filter((x) => x.title === n); assert.equal(new Set(h.ops.map((x) => x.g)).size, 1);
    assert.deepEqual([by("Tunggu data")[0].chase, by("Tunggu data")[0].waiting_since], [D(4), D(0)]); assert.equal(by("Vitamin").length, 13); assert.equal(by("Vitamin")[0].repeat_date, D(1)); // 08.00 hari ini sudah lewat
    assert.deepEqual(by("Bayar kos").map((x) => x.due), ["2027-01-01"]); assert.equal(Object.values(s.blocks).filter((b) => by("Vitamin").some((x) => x.id === b.task_id)).length, 13);
    const n = t.length; St.enqueue(s, Sp.ops(l, s, NOW), NOW); assert.equal(Object.keys(s.tasks).length, n); // dikirim dua kali: tidak dobel
    St.undo(s, h, null); assert.deepEqual([Object.keys(s.tasks).length, Object.keys(s.blocks).length, Object.keys(s.repeats).length, s.q.length], [0, 0, 0, 0]);
  },
  "teks yang ditambahkan sesudah disusun tidak dianggap sudah disimpan"() {
    assert.equal(Sp.rest("Besok rapat. ", "Besok rapat."), ""); assert.equal(Sp.rest("Besok rapat. Beli tinta.", "Besok rapat."), "Beli tinta."); assert.equal(Sp.rest("Lusa rapat.", "Besok rapat."), "Lusa rapat."); assert.equal(Sp.rest("Baru", ""), "Baru");
  },
  "berulang sampai hari ini yang jamnya sudah lewat: diminta dicek, tidak pernah mulai sesudah batasnya"() {
    const R = { freq: "day", every: 1, days: [], month_day: null, time: "09:00", start_date: D(0), until: D(0) }, a = one({ repeat: R }); assert.equal(Sp.first(a, NOW), null); assert.match(Sp.problem(a, NOW), /Tidak ada tanggal/);
    const ok = one({ repeat: { ...R, time: "11:00" } }), b = Sp.ops([ok], S(), NOW)[2].b; assert.deepEqual([b.start_date, b.until], [D(0), D(0)]); assert.equal(one({ repeat: { ...R, start_date: D(2), until: D(1) } }).repeat, null);
    const c = one({ repeat: { ...R, until: D(1) } }), e = Sp.ops([c], S(), NOW)[2].b; assert.deepEqual([e.start_date, e.until], [D(1), D(1)]);
  },
  "Loop yang hilang sebelum disimpan dilepas"() { const s = S(), a = one({ plan_id: "P1" }); delete s.plans.P1; assert.deepEqual([Sp.ops([a], s, NOW)[0].b.project_id, Sp.ops([a], s, NOW)[0].b.plan_id], ["L1", null]); },
  "draf rusak dari disk tidak dipakai"() { assert.deepEqual(Sp.draft({ text: 5, items: [{}, null, { k: "a" }] }), { text: "", sent: "", note: "", step: "text", items: [], extra: null }); const a = one({}); assert.deepEqual(Sp.draft(JSON.parse(JSON.stringify({ text: "x", step: "check", items: [a] }))).items, [a]); },
};
for (const [n, f] of Object.entries(tests)) { try { f(); } catch (e) { console.error("GAGAL " + n); throw e; } }
console.log(`speech: ok (${Object.keys(tests).length})`);
