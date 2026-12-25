"use strict";
const assert = require("node:assert"), Sfx = require("../ui/sfx.js");
const ms = (t) => Math.min(1800, 150 + t.length * 17), gaps = (n) => n.slice(1).map((x, i) => x[0] - n[i][0]);
const s = "Oke, besok jam 9 rapat TMMIN sudah masuk.", a = Sfx.notes(s, ms(s));
assert(a.length >= 6 && a.length <= 12, "jumlah bunyi wajar: " + a.length);
assert(a.every(([t, f]) => t >= 0 && t < ms(s) / 1000 && f > 250 && f < 600));
assert(new Set(a.map((x) => x[1].toFixed(1))).size > 3, "nadanya tidak monoton");
const long = "Ini kalimat panjang sekali. ".repeat(25), b = Sfx.notes(long, ms(long)); // 700 huruf dalam 1,8 detik
assert(Math.min(...gaps(b)) >= Sfx.GAP - 1e-9 && b.length <= 1.8 / Sfx.GAP + 1, "tidak jadi dengung");
const q = Sfx.notes("Mau jam berapa besok paginya?", 640), p = Sfx.notes("Mau jam berapa besok paginya.", 640);
assert(q.at(-1)[1] > p.at(-1)[1] * 1.2 && q[0][1] === p[0][1], "pertanyaan naik di ujung saja");
assert.deepEqual(Sfx.notes("... !!", 300), []); assert.deepEqual(Sfx.notes("", 150), []);
console.log("sfx OK");
