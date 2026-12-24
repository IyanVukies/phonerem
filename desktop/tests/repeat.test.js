// node desktop/tests/repeat.test.js
const eq = require("assert").deepStrictEqual, R = require("../ui/repeat.js"), c = require("../../shared/repeat_cases.json");
for (const x of c.dates) eq(R.dates(x.rule, x.from, x.to), x.expect, x.name);
for (const x of c.label) eq(R.label(x.rule), x.text);
eq(R.visible(c.visible.tasks, c.visible.today).map((t) => t.id), c.visible.visible);
eq(R.visible([...c.visible.tasks].reverse(), c.visible.today).map((t) => t.id), [...c.visible.visible].reverse()); // urutan masukan tidak berpengaruh
const r = { id: "k", title: "K", freq: "week", days: "1,4", every: 1, start_date: "2026-12-24", time: "23:30", estimate_min: null };
const b = R.block(r, "2026-12-31", "rt-k-20261231");
eq([b.id, b.start, b.end, b.end_ts - b.start_ts], ["rb-k-20261231", "2026-12-31T23:30:00+07:00", "2027-01-01T00:30:00+07:00", 3600]);
eq([R.task(r, "2026-12-31").due, R.task({ ...r, time: null }, "2026-12-31").due], [null, "2026-12-31"]);
eq([R.first(r, "2026-12-25"), R.first({ ...r, until: "2026-12-26" }, "2026-12-25")], ["2026-12-28", null]);
eq(R.today(Date.parse("2026-12-24T17:30:00Z")), "2026-12-25");
console.log("repeat: ok");
