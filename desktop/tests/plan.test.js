// node desktop/tests/plan.test.js
process.env.TZ = "Asia/Jakarta";
const eq = require("assert").deepStrictEqual, P = require("../ui/plan.js"), c = require("../../shared/plan_cases.json");
for (const [a, n, e] of c.add_workdays) eq(P.addWorkdays(a, n), e);
for (const [a, b, n, e] of c.spread) eq(P.spread(a, b, n), e);
for (const x of c.effort) eq(P.effort(x.estimate, x.tasks, x.blocks, x.now), x.expect, x.name);
for (const x of [...c.suggest, ...c.suggest_cap]) {
  const r = P.suggest(x.need, x.from, x.to, x.opts, x.busy, x.load);
  eq([r.fits, r.short_min], [x.fits, x.short_min], x.name);
  if (x.capacity_min) eq(r.capacity_min, x.capacity_min, x.name);
  if (x.sessions) eq(r.sessions.map((s) => [s.date, s.start, s.len]), x.sessions, x.name);
}
for (const x of c.options) eq(P.options(x.need, x.from, x.to, x.opts, x.busy, x.earliest).map(({ sessions, ...o }) => o), x.expect, x.name);
for (const x of c.health) {
  const r = P.health(x.p, x.today, x.now), n = P.next(x.p, x.now);
  eq([r.state, r.reasons.map((y) => y.code), n && n.start_ts], [x.state, x.codes, x.next], x.name);
}
for (const [d, n] of Object.entries(c.load.expect)) eq(P.load(c.load.blocks, d, c.load.waiting), n, "load " + d);
const w = require("../../shared/week_cases.json");
eq(P.week(w.tasks, w.focus, w.projects, w.monday), w.expect);
console.log("plan: ok");
