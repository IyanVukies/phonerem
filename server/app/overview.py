"""Menyambungkan database ke rumus plan.py: kondisi Project, jam kerja milestone, dan usulan cicil (dipakai MCP).
Cara memberi masukan ke rumus: docs/manage-project.md bagian "Rumus". Tanggal & jam = +07:00."""

from datetime import datetime

from . import db, plan as L
from .store import WIB, row


def _day(ts: int) -> str:
    return datetime.fromtimestamp(ts, WIB).date().isoformat()


def busy_of(blocks: list[dict]) -> list[dict]:
    """Blok -> [{date, start, end}] menit; yang melewati tengah malam dipecah per hari."""
    out = []
    for b in blocks:
        a, z = (datetime.fromtimestamp(b[k], WIB) for k in ("start_ts", "end_ts"))
        d, last = a.date().isoformat(), z.date().isoformat()
        while d <= last:
            s = a.hour * 60 + a.minute if d == a.date().isoformat() else 0
            e = z.hour * 60 + z.minute if d == last else 24 * 60
            if e > s:
                out.append({"date": d, "start": s, "end": e})
            d = L.add_days(d, 1)
    return out


class Overview:
    """Potret data sekali baca; semua hitungan memakai `now` yang sama."""

    def __init__(self, now: datetime):
        self.now_ts, self.today = int(now.timestamp()), now.astimezone(WIB).date().isoformat()
        self.tomorrow = L.add_days(self.today, 1)
        with db.read() as con:
            def rows(sql):
                return [row(r) for r in con.execute(sql)]
            self.loops = {r["id"]: r for r in rows("SELECT * FROM projects WHERE deleted = 0 ORDER BY position, created_at")}
            self.plans = {r["id"]: r for r in rows("SELECT * FROM plans WHERE deleted = 0 ORDER BY position, created_at")}
            self.milestones = {r["id"]: r for r in rows("SELECT * FROM milestones WHERE deleted = 0 ORDER BY position, created_at")}
            self.tasks = {r["id"]: r for r in rows("SELECT * FROM tasks WHERE deleted = 0 ORDER BY position, created_at")}
            self.blocks = rows("SELECT * FROM blocks WHERE deleted = 0 ORDER BY start_ts")
            self.notes = rows("SELECT * FROM notes WHERE deleted = 0 ORDER BY created_at DESC")
            prefs = {r["id"]: r["value"] for r in rows("SELECT * FROM prefs WHERE deleted = 0 AND id LIKE 'cicil.%'")}
        self.opts: dict = {k: int(prefs[f"cicil.{k}"]) for k in ("len", "weekday_start", "weekend_start") if f"cicil.{k}" in prefs}
        if "cicil.days" in prefs:
            self.opts["days"] = [int(d) for d in prefs["cicil.days"].split(",")]

    def of_plan(self, plan_id: str) -> tuple[list[dict], list[dict], list[dict]]:
        tasks = [t for t in self.tasks.values() if t["plan_id"] == plan_id]
        ids = {t["id"] for t in tasks}
        return tasks, [b for b in self.blocks if b["task_id"] in ids], [m for m in self.milestones.values() if m["plan_id"] == plan_id]

    @staticmethod
    def _t(t: dict) -> dict:
        done = t["status"] == "done"
        return {"id": t["id"], "done": done, "done_ts": t["done_at"] // 1000 if t["done_at"] else None, "waiting": bool(t["chase"]) and not done,
                "chase": t["chase"], "chase_count": t["chase_count"], "estimate_min": t["estimate_min"]}

    def work(self, plan_id: str, opts: dict | None = None) -> dict[str, dict]:
        """Per milestone: jam kerja (effort) dan, untuk yang belum selesai, jendela waktu + usulan sesi.
        Milestone diproses berurutan: slot milestone sebelumnya sudah dianggap terpakai."""
        tasks, blocks, milestones = self.of_plan(plan_id)
        o, busy = {**self.opts, **(opts or {})}, busy_of([b for b in self.blocks if b["end_ts"] > self.now_ts])
        out, prev = {}, None
        for m in milestones:
            own = [self._t(t) for t in tasks if t["milestone_id"] == m["id"]]
            open_ = {t["id"] for t in own if not t["done"] and not t["waiting"]}
            w = L.effort(m["estimate_min"], own, blocks, self.now_ts)
            out[m["id"]] = w
            if m["done_at"]:
                continue
            last = max((_day(b["start_ts"]) for b in blocks if b["task_id"] in open_ and b["end_ts"] > self.now_ts), default=None)
            start, earliest = self.tomorrow, None
            if prev:
                before = prev["target"] or prev["last"]
                start = max(start, L.add_days(before, 1)) if before else start
                earliest = max(self.tomorrow, L.add_days(prev["last"], 1)) if prev["last"] else self.tomorrow
            w.update({"from": start, "earliest": earliest, "opts": o, "busy": list(busy), "short_min": 0, "sessions": []})
            if m["target"] and m["estimate_min"]:
                r = L.suggest(w["unscheduled_min"], start, m["target"], o, busy)
                w.update(short_min=r["short_min"], sessions=r["sessions"])
                busy += [{"date": s["date"], "start": s["start"], "end": s["start"] + s["len"]} for s in r["sessions"]]
            prev = {"target": m["target"], "last": last}
        return out

    def health(self, plan_id: str) -> dict:
        """Hasil Plan.health + `next` (blok langkah berikutnya) + `work` per milestone."""
        p = self.plans[plan_id]
        tasks, blocks, milestones = self.of_plan(plan_id)
        work = self.work(plan_id)
        data = {"created_ts": p["created_at"] // 1000, "paused_until": p["paused_until"], "done": bool(p["done_at"]),
                "tasks": [self._t(t) for t in tasks], "blocks": blocks,
                "milestones": [{"id": m["id"], "done": bool(m["done_at"]), "target": m["target"],
                                "short_min": work[m["id"]].get("short_min", 0)} for m in milestones]}
        return {**L.health(data, self.today, self.now_ts), "next": L.next_block(data, self.now_ts), "work": work}
