// node desktop/tests/stale.test.js
const assert = require("assert"), S = require("../ui/stale.js"), c = require("../../shared/stale_cases.json");
const by = (l) => Object.fromEntries(l.map((x) => [x.id, x]));
assert.deepStrictEqual(S.list(by(c.tasks), by(c.blocks), c.now * 1000).map((x) => x.block.id), c.expect);
console.log("stale: ok");
