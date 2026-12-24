// node desktop/tests/today.test.js
const assert = require("assert"), T = require("../ui/today.js"), c = require("../../shared/today_cases.json");
for (const x of c.attention) {
  const r = T.attention({ ...x, urgent: (t) => x.urgent.includes(t.id) });
  assert.deepStrictEqual(r.items.map((i) => `${i.kind}:${i.id}`), x.items, x.name); assert.deepStrictEqual(r.loose, x.loose, x.name);
}
const f = c.focus;
assert.strictEqual(T.running(f.tasks, f.blocks, f.now), f.running); assert.strictEqual(T.running(f.tasks, f.blocks, 150000), null);
assert.deepStrictEqual(T.focusPicks(f.tasks, f.blocks, f.now, f.day_end), f.picks);
for (const x of c.search.cases) assert.deepStrictEqual(T.search(c.search.rows, x.q).map((r) => r.id), x.ids, x.q);
assert.strictEqual(T.search(Array.from({ length: 20 }, (_, i) => ({ kind: "task", id: i, title: "a" })), "a").length, 6);
console.log("today: ok");
