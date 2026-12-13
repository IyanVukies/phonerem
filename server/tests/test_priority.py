"""Aturan prioritas server harus identik dengan desktop/ui/priority.js."""
import json
import re
from datetime import datetime
from pathlib import Path

from app import priority as P

ROOT = Path(__file__).resolve().parents[2]
CASES = json.loads((ROOT / "shared" / "priority_cases.json").read_text())


def test_rules_same_as_js():
    js = (ROOT / "desktop" / "ui" / "priority.js").read_text()
    block = re.search(r"const RULES = \{(.*?)\};", js, re.S).group(1)
    js_rules = {k: int(v) for k, v in re.findall(r"(\w+):\s*(\d+)", block)}
    assert js_rules == P.RULES


def test_shared_cases():
    now = datetime.fromisoformat(CASES["now"])
    for k in CASES["cases"]:
        t, b, e = k["task"], k["blocks"], k["expect"]
        if "eis" in e:
            assert P.eis_quadrant(t, b, now) == e["eis"], k["name"]
        if "ic" in e:
            assert P.ic_quadrant(t) == e["ic"], k["name"]
        if "dueText" in e:
            assert P.due_text(t, b, now) == e["dueText"], k["name"]
        if "remainingMin" in e:
            assert P.remaining_min(t, b, CASES["now_ms"]) == e["remainingMin"], k["name"]
    pr = P.progress([{"status": s} for s in CASES["progress"]["statuses"]])
    assert pr == CASES["progress"]["expect"]
