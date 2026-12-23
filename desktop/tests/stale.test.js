// node desktop/tests/stale.test.js
const assert = require("assert"), S = require("../ui/stale.js"), c = require("../../shared/stale_cases.json");
const by = (l) => Object.fromEntries(l.map((x) => [x.id, x]));
assert.deepStrictEqual(S.list(by(c.tasks), by(c.blocks), c.now * 1000).map((x) => x.block.id), c.expect);
// Menunggu orang lain: bukan jadwal basi; ditagih mulai hari tagihnya
global.localStorage = { getItem: () => null, setItem() {} };
const d = (n) => { const x = new Date(Date.now() + n * 864e5); return `${x.getFullYear()}-${String(x.getMonth() + 1).padStart(2, "0")}-${String(x.getDate()).padStart(2, "0")}`; }, now = Date.now() / 1000;
const w = { a: { id: "a", status: "todo", chase: d(0) }, b: { id: "b", status: "todo", chase: d(1) }, c: { id: "c", status: "done", chase: d(0) }, e: { id: "e", status: "todo", chase: d(-2) } };
assert.deepStrictEqual(S.list(w, { x: { id: "x", task_id: "a", start_ts: now - 7200, end_ts: now - 3600 } }, Date.now()), []);
assert.deepStrictEqual(S.chases({ tasks: w }, Date.now()).map((t) => t.id), ["e", "a"]);
console.log("stale: ok");
