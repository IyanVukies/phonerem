"""Rumus Project di server harus identik dengan desktop/ui/plan.js."""
import json
import re
import shutil
import subprocess
from pathlib import Path

import pytest

from app import plan as L

ROOT = Path(__file__).resolve().parents[2]
JS = ROOT / "desktop" / "ui" / "plan.js"
CASES = json.loads((ROOT / "shared" / "plan_cases.json").read_text())


def test_constants_same_as_js():
    js = JS.read_text()
    for k in ("STUCK_DAYS", "CHASE_LIMIT", "CHASE_WORKDAYS"):
        assert int(re.search(rf"{k}: (\d+)", js).group(1)) == getattr(L, k)


def test_dates():
    for s, n, want in CASES["add_workdays"]:
        assert L.add_workdays(s, n) == want
    for today, target, n, want in CASES["spread"]:
        assert L.spread(today, target, n) == want


@pytest.mark.parametrize("k", CASES["effort"], ids=lambda k: k["name"])
def test_effort(k):
    assert L.effort(k["estimate"], k["tasks"], k["blocks"], k["now"]) == k["expect"]


@pytest.mark.parametrize("k", CASES["suggest"], ids=lambda k: k["name"])
def test_suggest(k):
    r = L.suggest(k["need"], k["from"], k["to"], k["opts"], k["busy"])
    assert r["fits"] == k["fits"] and r["short_min"] == k["short_min"]
    if "sessions" in k:
        assert [[s["date"], s["start"], s["len"]] for s in r["sessions"]] == k["sessions"]
    if "capacity_min" in k:
        assert r["capacity_min"] == k["capacity_min"]


@pytest.mark.parametrize("k", CASES["options"], ids=lambda k: k["name"])
def test_options(k):
    r = L.options(k["need"], k["from"], k["to"], k["opts"], k["busy"], k["earliest"])
    assert [{f: o[f] for f in e} for o, e in zip(r, k["expect"], strict=True)] == k["expect"]


@pytest.mark.parametrize("k", CASES["health"], ids=lambda k: k["name"])
def test_health(k):
    h = L.health(k["p"], k["today"], k["now"])
    assert h["state"] == k["state"] and [r["code"] for r in h["reasons"]] == k["codes"]
    n = L.next_block(k["p"], k["now"])
    assert (n and n["start_ts"]) == k["next"]


@pytest.mark.skipif(not shutil.which("node"), reason="butuh node")
def test_random_inputs_same_as_js(tmp_path):
    """Kasus acak dibandingkan langsung dengan plan.js, di luar shared/plan_cases.json."""
    import random
    rnd, cases = random.Random(7), []
    day = lambda: L.add_days("2026-12-20", rnd.randint(0, 40))
    for _ in range(150):
        busy = [{"date": day(), "start": (s := rnd.randrange(480, 1300, 10)), "end": s + rnd.randrange(20, 200, 10)} for _ in range(12)]
        opts = {"len": rnd.choice([45, 60, 120]), "days": rnd.sample(range(7), 4)}
        tasks = [{"id": str(i), "done": rnd.random() < .4, "done_ts": rnd.choice([None, 100_000]), "waiting": rnd.random() < .3,
                  "chase_count": rnd.randint(0, 3), "estimate_min": rnd.choice([None, 45, 90])} for i in range(4)]
        blocks = [{"task_id": str(rnd.randint(0, 3)), "start_ts": (s := rnd.randint(0, 2_000_000)), "end_ts": s + rnd.randint(60, 9000)} for _ in range(4)]
        ms = [{"id": "m", "done": rnd.random() < .3, "target": rnd.choice([None, day()]), "short_min": rnd.choice([0, 60])}]
        p = {"created_ts": rnd.randint(0, 900_000), "done": False, "paused_until": rnd.choice([None, day()]), "tasks": tasks, "blocks": blocks, "milestones": ms}
        cases.append({"need": rnd.randint(0, 1500), "from": day(), "to": day(), "opts": opts, "busy": busy, "earliest": day(), "today": day(), "p": p,
                      "n": rnd.randint(1, 6)})
    f = tmp_path / "c.json"
    f.write_text(json.dumps(cases))
    js = """const P=require(process.argv[1]),C=JSON.parse(require('fs').readFileSync(process.argv[2]));
      console.log(JSON.stringify(C.map(c=>[P.suggest(c.need,c.from,c.to,c.opts,c.busy),P.options(c.need,c.from,c.to,c.opts,c.busy,c.earliest),
      P.effort(c.need,c.p.tasks,c.p.blocks,1000000),P.health(c.p,c.today,1000000),P.spread(c.from,c.to,c.n),P.addWorkdays(c.from,c.n)])))"""
    want = json.loads(subprocess.run(["node", "-e", js, str(JS), str(f)], capture_output=True, text=True, check=True).stdout)
    for c, w in zip(cases, want, strict=True):
        assert [L.suggest(c["need"], c["from"], c["to"], c["opts"], c["busy"]),
                L.options(c["need"], c["from"], c["to"], c["opts"], c["busy"], c["earliest"]),
                L.effort(c["need"], c["p"]["tasks"], c["p"]["blocks"], 1000000), L.health(c["p"], c["today"], 1000000),
                L.spread(c["from"], c["to"], c["n"]), L.add_workdays(c["from"], c["n"])] == w


# ------------------------------------------------------------------ kapasitas & angka mingguan (0.10)
@pytest.mark.parametrize("k", CASES["suggest_cap"], ids=lambda k: k["name"])
def test_suggest_cap(k):
    r = L.suggest(k["need"], k["from"], k["to"], k["opts"], k["busy"], k["load"])
    assert [[s["date"], s["start"], s["len"]] for s in r["sessions"]] == k["sessions"]
    assert {f: r[f] for f in ("fits", "short_min", "capacity_min")} == {f: k[f] for f in ("fits", "short_min", "capacity_min")}


def test_load():
    k = CASES["load"]
    assert {d: L.load(k["blocks"], d, set(k["waiting"])) for d in k["expect"]} == k["expect"]
    assert L.load(k["blocks"][::-1], "2026-12-28", k["waiting"]) == k["expect"]["2026-12-28"]
    a = {"task_id": None, "start_ts": 1798423200, "end_ts": 1798423200 + 3600}
    assert L.load([a, a, {**a, "end_ts": a["end_ts"] + 1800}, {**a, "start_ts": a["start_ts"] + 60}], "2026-12-28") == 90


def test_options_cap():
    """Pilihan 'tidak muat' juga menghormati kapasitas: sesi 3 jam tidak ditawarkan di hari yang sudah berisi 4 jam."""
    load = {L.add_days("2026-12-28", i): 240 for i in range(5)}
    a = ("2026-12-28", "2027-01-01", {"cap_weekday": 360, "cap_weekend": 360}, [], None)
    assert [o["kind"] for o in L.options(540, *a)] == ["longer", "later"]
    assert [o["kind"] for o in L.options(540, *a, load)] == ["later"]


def test_week():
    k = json.loads((ROOT / "shared" / "week_cases.json").read_text())
    assert L.week(k["tasks"], k["focus"], k["projects"], k["monday"]) == k["expect"]
    assert L.week([], [], [], k["monday"]) == {"done": 0, "done_prev": 0, "focus_min": 0, "focus_prev": 0, "loops": []}
