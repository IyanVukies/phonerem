// Jalankan: node desktop/tests/priority.test.js
// Memakai kasus bersama shared/priority_cases.json (dipakai juga oleh tes server Python).
const fs = require("fs"), path = require("path");
const root = path.join(__dirname, "..", "..");
eval(fs.readFileSync(path.join(root, "desktop/ui/priority.js"), "utf8") + ";globalThis.Prio=Prio;globalThis.RULES=RULES;");
const C = JSON.parse(fs.readFileSync(path.join(root, "shared/priority_cases.json"), "utf8"));
process.env.TZ = "Asia/Jakarta";
const now = new Date(C.now_ms);
let fail = 0;
const ok = (c, m) => { if (!c) { fail++; console.log("FAIL", m); } else console.log("ok  ", m); };
for (const k of C.cases) {
  const t = k.task, e = k.expect;
  if (e.eis) ok(Prio.eisQuadrant(t, k.blocks, now) === e.eis, `${k.name} [eis=${Prio.eisQuadrant(t, k.blocks, now)}]`);
  if (e.ic) ok(Prio.icQuadrant(t) === e.ic, `${k.name} [ic=${Prio.icQuadrant(t)}]`);
  if (e.dueText !== undefined) ok(Prio.dueText(t, k.blocks, now) === e.dueText, `${k.name} [teks="${Prio.dueText(t, k.blocks, now)}"]`);
  if (e.remainingMin !== undefined) ok(Prio.remainingMin(t, k.blocks, C.now_ms) === e.remainingMin, `${k.name} [sisa=${Prio.remainingMin(t, k.blocks, C.now_ms)}]`);
}
const p = Prio.progress(C.progress.statuses.map((s) => ({ status: s })));
ok(p.pct === C.progress.expect.pct && p.done === C.progress.expect.done, "progress per task");
process.exitCode = fail ? 1 : 0;
