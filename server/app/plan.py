"""Logika inti Project (milestone, langkah berikutnya, cicil, kesehatan) — padanan persis desktop/ui/plan.js.

Tanpa database dan tanpa zona waktu: tanggal = "YYYY-MM-DD", jam = menit sejak 00.00.
Kasus uji bersama: shared/plan_cases.json. Ubah rumus = ubah di plan.js, Plan.kt, dan di sini."""

from datetime import date, timedelta
from math import floor

STUCK_DAYS = 7      # Macet: selama ini tanpa langkah berikutnya
CHASE_LIMIT = 2     # sudah ditagih sebanyak ini tanpa balasan = Perlu dicek
CHASE_WORKDAYS = 3  # tagih lagi setelah sekian hari kerja
DEFAULTS = {"len": 120, "days": [1, 3, 4, 6], "weekday_start": 19 * 60, "weekend_start": 9 * 60, "day_end": 22 * 60}  # days: 0 = Minggu


def _jsround(x: float) -> int:
    return floor(x + 0.5)


# ---- tanggal ----
def add_days(s: str, n: int) -> str:
    return (date.fromisoformat(s) + timedelta(days=n)).isoformat()


def dow(s: str) -> int:
    return date.fromisoformat(s).isoweekday() % 7


def days_between(a: str, b: str) -> int:
    return (date.fromisoformat(b) - date.fromisoformat(a)).days


def add_workdays(s: str, n: int) -> str:
    while n > 0:
        s = add_days(s, 1)
        if dow(s) not in (0, 6):
            n -= 1
    return s


def spread(today: str, target: str, n: int) -> list[str]:
    """Bagi rata n milestone dari hari ini sampai target; milestone terakhir = target."""
    span = max(0, days_between(today, target))
    return [add_days(today, _jsround(span * (i + 1) / n)) for i in range(n)]


# ---- jam kerja milestone ----
def effort(estimate_min: int | None, tasks: list[dict], blocks: list[dict], now_ts: int) -> dict:
    """tasks: [{id, done, waiting, estimate_min}], blocks: [{task_id, start_ts, end_ts}] (hanya milik milestone itu)."""
    def mins(rows):
        return sum(_jsround((b["end_ts"] - b["start_ts"]) / 60) for b in rows)

    progress = scheduled = 0
    for t in tasks:
        own = [b for b in blocks if b["task_id"] == t["id"]]
        past = mins(b for b in own if b["end_ts"] <= now_ts)
        progress += (t.get("estimate_min") or 0) if t.get("done") and not past else past
        if not t.get("done") and not t.get("waiting"):
            scheduled += mins(b for b in own if b["end_ts"] > now_ts)
    est = estimate_min or 0
    progress = min(progress, est)
    need = max(0, est - progress)
    return {"progress_min": progress, "need_min": need, "scheduled_min": min(scheduled, need), "unscheduled_min": max(0, need - scheduled)}


# ---- cicil ----
def _slot(d: str, length: int, o: dict, busy: list[dict]) -> int | None:
    """Mulai di jam kesukaan, mundur per 30 menit kalau bentrok."""
    mine = [b for b in busy if b["date"] == d]
    s = o["weekend_start"] if dow(d) in (0, 6) else o["weekday_start"]
    while s + length <= o["day_end"]:
        if not any(b["start"] < s + length and b["end"] > s for b in mine):
            return s
        s += 30
    return None


def suggest(need: int, from_: str, to: str, opts: dict, busy: list[dict]) -> dict:
    """need menit antara from_..to (inklusif), satu sesi per hari pilihan. busy: [{date, start, end}] menit."""
    o = {**DEFAULTS, **opts}
    sessions, left, cap, d = [], need, 0, from_
    while d <= to:
        s = _slot(d, o["len"], o, busy) if dow(d) in o["days"] else None
        if s is not None:
            cap += o["len"]
            if left > 0:
                length = max(30, min(o["len"], left))
                sessions.append({"date": d, "start": s, "len": length})
                left -= length
        d = add_days(d, 1)
    return {"sessions": sessions, "fits": left <= 0, "capacity_min": cap, "short_min": max(0, left)}


def options(need: int, from_: str, to: str, opts: dict, busy: list[dict], earliest: str | None) -> list[dict]:
    """Jalan keluar kalau tidak muat. earliest = tanggal paling awal boleh mulai (None = tidak ditawarkan)."""
    o, out = {**DEFAULTS, **opts}, []
    if earliest and earliest < from_:
        r = suggest(need, earliest, to, o, busy)
        if r["fits"]:
            out.append({"kind": "earlier", "from": r["sessions"][0]["date"], "sessions": r["sessions"]})
    for length in (60, 120, 180, 240):
        if length > o["len"]:
            r = suggest(need, from_, to, {**o, "len": length}, busy)
            if r["fits"]:
                out.append({"kind": "longer", "len": length, "sessions": r["sessions"]})
                break
    far = suggest(need, from_, add_days(to, 180), o, busy)
    if far["fits"]:
        out.append({"kind": "later", "target": far["sessions"][-1]["date"], "sessions": far["sessions"]})
    return out


# ---- langkah berikutnya & kesehatan ----
def next_block(p: dict, now_ts: int) -> dict | None:
    open_ = {t["id"] for t in p["tasks"] if not t.get("done") and not t.get("waiting")}
    return min((b for b in p["blocks"] if b["task_id"] in open_ and b["end_ts"] > now_ts), key=lambda b: b["start_ts"], default=None)


def health(p: dict, today: str, now_ts: int) -> dict:
    """p: {created_ts, paused_until, done, tasks: [{id, done, done_ts, waiting, chase, chase_count}], blocks, milestones: [{id, done, target, short_min}]}
    state: selesai | jeda | macet | cek | tunggu | aman. reasons urut dari yang paling penting."""
    if p.get("done"):
        return {"state": "selesai", "reasons": []}
    if p.get("paused_until") and p["paused_until"] > today:
        return {"state": "jeda", "reasons": []}
    open_ = [t for t in p["tasks"] if not t.get("done")]
    wait = [t for t in open_ if t.get("waiting")]
    all_wait, reasons = bool(open_) and len(wait) == len(open_), []
    if not next_block(p, now_ts) and not all_wait:
        past = [b["end_ts"] for b in p["blocks"] if b["end_ts"] <= now_ts]
        done = [t["done_ts"] for t in p["tasks"] if t.get("done") and t.get("done_ts")]
        days = floor((now_ts - max([p["created_ts"], *past, *done])) / 86400)
        if days >= STUCK_DAYS:
            reasons.append({"code": "stuck", "days": days})
    stuck = bool(reasons)
    for m in p["milestones"]:
        if m.get("done"):
            continue
        if m.get("target") and m["target"] < today:
            reasons.append({"code": "late", "milestone_id": m["id"], "days": days_between(m["target"], today)})
        elif (m.get("short_min") or 0) > 0:
            reasons.append({"code": "short", "milestone_id": m["id"], "short_min": m["short_min"]})
    for t in wait:
        if (t.get("chase_count") or 0) >= CHASE_LIMIT:
            reasons.append({"code": "no_reply", "task_id": t["id"], "count": t["chase_count"]})
    return {"state": "macet" if stuck else "cek" if reasons else "tunggu" if all_wait else "aman", "reasons": reasons}
