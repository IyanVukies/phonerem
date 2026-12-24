"""Task berulang: hitungan tanggal (padanan klien, kasus uji shared/repeat_cases.json) dan pembuatan pengulangannya di database.
Kontrak: docs/berulang-kapasitas.md. Tiap pengulangan = task biasa (+ sesi biasa kalau ada jamnya) dengan id tetap.

Baris yang dihapus oleh server sendiri (terlewat, dijeda, tidak cocok lagi) diberi del_batch berawalan "~": tidak muncul di
Tempat sampah, dan hanya baris seperti itu yang boleh dihidupkan lagi oleh aturan. Yang dihapus pengguna tidak pernah dibuat ulang."""

import re
from calendar import monthrange
from datetime import date, datetime, timedelta

from fastapi import HTTPException

from . import db, store

AHEAD = 13  # hari ke depan yang disiapkan
SYS = "~"
GROUP = ("freq", "every", "days", "month_day")  # hanya bermakna bersama-sama
_FREE = {"status", "position", "waiting_for", "waiting_what", "waiting_since", "chase", "chase_count"}  # bukan "diubah sendiri"
_DAY = ("Min", "Sen", "Sel", "Rab", "Kam", "Jum", "Sab")
_MONTH = ("Jan", "Feb", "Mar", "Apr", "Mei", "Jun", "Jul", "Agu", "Sep", "Okt", "Nov", "Des")


# ------------------------------------------------------------------ rumus (tanpa database)
def today() -> str:
    return datetime.now(store.WIB).date().isoformat()


def add(d: str, n: int) -> str:
    return (date.fromisoformat(d) + timedelta(days=n)).isoformat()


def days_of(rule: dict) -> list[int]:
    v = rule.get("days") or []
    return sorted({int(x) for x in (v.split(",") if isinstance(v, str) else v)})


def dates(rule: dict, from_: str, to: str) -> list[str]:
    """Tanggal pengulangan di from_..to (inklusif), tanpa yang dilewati."""
    start, every = date.fromisoformat(rule["start_date"]), rule.get("every") or 1
    lo, hi = max(date.fromisoformat(from_), start), date.fromisoformat(min(to, rule.get("until") or to))
    out = []
    if rule["freq"] == "day":
        d = lo + timedelta(days=-(lo - start).days % every)
        while d <= hi:
            out.append(d)
            d += timedelta(days=every)
    elif rule["freq"] == "week":
        days, monday = set(days_of(rule)), start - timedelta(days=start.weekday())
        out = [d for d in (lo + timedelta(days=i) for i in range((hi - lo).days + 1))
               if d.isoweekday() % 7 in days and (d - monday).days // 7 % every == 0]
    else:
        first, m = start.year * 12 + start.month - 1, lo.year * 12 + lo.month - 1
        m += -(m - first) % every
        while m <= hi.year * 12 + hi.month - 1:
            y, mm = divmod(m, 12)
            d = date(y, mm + 1, min(rule["month_day"], monthrange(y, mm + 1)[1]))
            if lo <= d <= hi:
                out.append(d)
            m += every
    skips = set((rule.get("skips") or "").split(","))
    return [s for s in (d.isoformat() for d in out) if s not in skips]


def last(rule: dict, day: str) -> str | None:
    """Tanggal pengulangan terakhir yang <= day."""
    while day >= rule["start_date"]:
        a = add(day, -400)
        if ds := dates(rule, a, day):
            return ds[-1]
        day = add(a, -1)
    return None


def label(rule: dict) -> str:
    n, freq = rule.get("every") or 1, rule["freq"]
    if freq == "day":
        s = f"Tiap {n} hari" if n > 1 else "Tiap hari"
    elif freq == "week":
        days = days_of(rule)
        names = [_DAY[d] for d in sorted(days, key=lambda d: (d + 6) % 7)]
        text = " dan ".join(names) if len(names) < 3 else ", ".join(names[:-1]) + ", dan " + names[-1]
        s = (f"Tiap {n} minggu di {text}" if n > 1 else "Tiap hari" if len(days) == 7
             else "Tiap hari kerja" if days == [1, 2, 3, 4, 5] else f"Tiap {text}")
    elif rule["month_day"] == 31:
        s = f"Tiap {n} bulan di akhir bulan" if n > 1 else "Tiap akhir bulan"
    else:
        s = f"Tiap {f'{n} ' if n > 1 else ''}bulan tanggal {rule['month_day']}"
    if rule.get("time"):
        s += ", " + rule["time"].replace(":", ".")
    if rule.get("until"):
        d = date.fromisoformat(rule["until"])
        s += f", sampai {d.day} {_MONTH[d.month - 1]} {d.year}"
    return s


def visible(tasks: list[dict], day: str) -> list[dict]:
    """Dari pengulangan terbuka satu aturan hanya satu yang tampil: yang terakhir <= hari ini, kalau tidak ada yang terdekat berikutnya."""
    pick: dict[str, dict] = {}
    rep = lambda t: t.get("repeat_id") and t["status"] != "done"  # noqa: E731
    for t in tasks:
        if rep(t):
            old, d = pick.get(t["repeat_id"]), t["repeat_date"]
            if old is None or (old["repeat_date"] < d <= day) or (d < old["repeat_date"] and old["repeat_date"] > day):
                pick[t["repeat_id"]] = t
    return [t for t in tasks if not rep(t) or pick[t["repeat_id"]] is t]


# ------------------------------------------------------------------ baris di database
def ids(rid: str, d: str) -> tuple[str, str]:
    return f"rt-{rid}-{d.replace('-', '')}", f"rb-{rid}-{d.replace('-', '')}"


class _Rev:
    """Satu rev per transaksi, dan hanya kalau memang ada yang ditulis."""

    def __init__(self, con):
        self.con, self.v = con, None

    def __call__(self) -> int:
        self.v = self.v or db.next_rev(self.con)
        return self.v


def check(con, v: dict, cur: dict | None) -> None:
    """Aturan harus utuh; kolom yang tidak dipakai jenisnya dikosongkan."""
    m = {**(cur or {}), **v}
    if m["freq"] == "week" and not m.get("days"):
        raise HTTPException(422, "pilih minimal satu hari")
    if m["freq"] == "month" and not m.get("month_day"):
        raise HTTPException(422, "pilih tanggalnya")
    if m.get("until") and m["until"] < m["start_date"]:
        raise HTTPException(422, "tanggal sampai harus setelah tanggal mulai")
    for k, freq in (("days", "week"), ("month_day", "month")):
        if m["freq"] != freq and m.get(k) is not None:
            v[k] = None


def _fields(rep: dict, d: str) -> dict:
    f = {k: rep[k] for k in ("title", "notes", "project_id", "plan_id", "priority", "complexity", "kind", "estimate_min")}
    f["estimate_min"] = f["estimate_min"] or (60 if rep["time"] else None)
    return {**f, "due": None if rep["time"] else d}


def _session(rep: dict, d: str) -> dict:
    a = datetime.fromisoformat(f"{d}T{rep['time']}:00+07:00")
    z = a + timedelta(minutes=rep["estimate_min"] or 60)
    return {"start": a.isoformat(), "end": z.isoformat(), "start_ts": int(a.timestamp()), "end_ts": int(z.timestamp()),
            "ring": rep["ring"], "ring_lead_min": rep["ring_lead_min"]}


def _put(con, table: str, vals: dict, rev: int) -> None:
    t = db.now_ms()
    vals = {**vals, "created_at": t, "updated_at": t, "rev": rev}
    con.execute(f"INSERT INTO {table} ({', '.join(map(store._q, vals))}) VALUES ({', '.join('?' * len(vals))})", list(vals.values()))


def _make(con, rep: dict, d: str, rev: int) -> None:
    tid, bid = ids(rep["id"], d)
    if store.find(con, "tasks", tid) is None:
        _put(con, "tasks", {"id": tid, **_fields(rep, d), "status": "todo", "position": rep["created_at"] / 1000,
                            "repeat_id": rep["id"], "repeat_date": d}, rev)
        if rep["time"] and store.find(con, "blocks", bid) is None:
            _put(con, "blocks", {"id": bid, "task_id": tid, **_session(rep, d)}, rev)


def _hide(con, tid: str, tag: str, rev: int, missed: bool = False) -> None:
    """Dihapus oleh server: sesinya ikut, subtask dan catatan fokus dibiarkan."""
    tag, t = SYS + tag, db.now_ms()
    con.execute("UPDATE blocks SET deleted = 1, del_batch = ?, updated_at = ?, rev = ? WHERE task_id = ? AND deleted = 0", (tag, t, rev, tid))
    con.execute("UPDATE tasks SET deleted = 1, del_batch = ?, missed = ?, updated_at = ?, rev = ? WHERE id = ?", (tag, missed, t, rev, tid))


def _hidden(r: dict | None) -> bool:
    return bool(r and r["deleted"] and (r.get("missed") or (r["del_batch"] or "").startswith(SYS)))


def _unhide(con, t: dict, rev: int) -> None:
    if t["del_batch"]:
        con.execute("UPDATE blocks SET deleted = 0, del_batch = NULL, updated_at = ?, rev = ? WHERE task_id = ? AND deleted = 1 AND del_batch = ?",
                    (db.now_ms(), rev, t["id"], t["del_batch"]))
    vals = {"deleted": 0, "del_batch": None, "missed": 0}
    if not t["title"]:  # teksnya sudah dikosongkan setelah 30 hari
        vals.update({k: v for k, v in (store.find(con, "repeats", t["repeat_id"]) or {}).items() if k in ("title", "notes")})
    store._write(con, "tasks", t["id"], vals, rev)


def recover(con, tid: str) -> dict | None:
    """Pengulangan yang masih hidup menurut HP yang offline: terlewat atau disembunyikan server, atau belum sempat dibuat."""
    t = store.find(con, "tasks", tid)
    m = re.fullmatch(r"rt-(.+)-(\d{4})(\d\d)(\d\d)", tid) if t is None else None
    rep = store.find(con, "repeats", m[1]) if m else None
    if rep and not rep["deleted"]:
        d = "-".join(m.groups()[1:])
        try:
            fits = dates(rep, d, d)
        except ValueError:  # bukan tanggal
            fits = []
        if fits:
            _make(con, rep, d, db.next_rev(con))
            t = store.find(con, "tasks", tid)
    return t


def revive(con, tid: str) -> None:
    t = recover(con, tid)
    if _hidden(t):
        _unhide(con, t, db.next_rev(con))


def reopen(con, id_: str | None, ch: dict, table: str = "tasks") -> None:
    """Dari perangkat offline: pengulangan yang keburu terlewat digeser (atau diberi sesi) ke hari ini atau nanti, atau menunggu orang.
    Dihidupkan dulu supaya perubahannya tidak ditolak; settle() lalu melepasnya seperti saat ganti hari."""
    start = int(datetime.fromisoformat(today() + "T00:00:00+07:00").timestamp())
    if not id_ or not (ch.get("chase") or (ch.get("start") and store.parse_dt(ch["start"]).timestamp() >= start)):
        return
    if table == "blocks":
        b = store.find(con, "blocks", id_)
        id_ = b["task_id"] if b else "rt-" + id_[3:] if id_.startswith("rb-") else None
    t = recover(con, id_) if id_ else None
    if t and t["deleted"] and t["missed"]:
        _unhide(con, t, db.next_rev(con))


def settle(con, tid: str | None) -> None:
    """Setelah satu pengulangan diubah. Kembali persis seperti aturannya (mis. Urungkan) = ikut aturan lagi; yang harinya sudah lewat tapi masih dipakai dilepas."""
    t = store.find(con, "tasks", tid)
    rep = store.find(con, "repeats", t["repeat_id"]) if t and not t["deleted"] and t["status"] != "done" else None
    if rep is None or rep["deleted"]:
        return
    d = t["repeat_date"]
    if t["repeat_own"] and not t["milestone_id"] and not _differs(t, {k: v for k, v in _fields(rep, d).items() if v is not None or k != "estimate_min"}):
        bs = [store.row(b) for b in con.execute("SELECT * FROM blocks WHERE task_id = ? AND deleted = 0", (tid,)).fetchall()] if rep["time"] else []
        want = {k: v for k, v in _session(rep, d).items() if k not in ("start", "end")} if rep["time"] else {}
        if len(bs) == bool(rep["time"]) and not any(_differs(b, want) for b in bs):
            store._write(con, "tasks", tid, {"repeat_own": 0}, db.next_rev(con))
    if d < today() and not rep["paused"] and _held(con, tid, today()):
        _miss(con, rep, [(tid, d)], today(), lambda: db.next_rev(con))


def _differs(cur: dict, want: dict) -> dict:
    return {k: x for k, x in want.items() if cur[k] != x}


def _adjust(con, t: dict, old: dict, rep: dict, rev) -> None:
    """Samakan satu pengulangan (belum pernah diubah sendiri) dengan aturannya."""
    d = t["repeat_date"]
    ch = _differs(t, {k: v for k, v in _fields(rep, d).items() if v is not None or k != "estimate_min"})
    if "plan_id" in ch:
        ch["milestone_id"] = None
    if ch:
        store._write(con, "tasks", t["id"], ch, rev())
    # sesinya: rb-..., atau sesi milik task yang dijadikan pengulangan pertama
    bid, was = ids(rep["id"], d)[1], _session(old, d)["start_ts"] if old["time"] else None
    rows = [store.row(r) for r in con.execute("SELECT * FROM blocks WHERE task_id = ? ORDER BY id = ? DESC, deleted, start_ts", (t["id"], bid)).fetchall()]
    now = db.now_ms() // 1000
    b = next((b for b in rows if b["id"] == bid or b["start_ts"] == was
              or (rep["time"] and b["end_ts"] > now and datetime.fromtimestamp(b["start_ts"], store.WIB).date().isoformat() == d)), None)
    if not rep["time"]:
        if b and not b["deleted"]:
            store._write(con, "blocks", b["id"], {"deleted": 1, "del_batch": f"{SYS}time:{rep['id']}"}, rev())
    elif b is None:
        _put(con, "blocks", {"id": bid, "task_id": t["id"], **_session(rep, d)}, rev())
    elif not b["deleted"] or (b["del_batch"] or "").startswith(SYS):  # yang dihapus pengguna dibiarkan
        if ch := _differs(b, {**_session(rep, d), "deleted": False, "del_batch": None}):
            store._write(con, "blocks", b["id"], ch, rev())


def _miss(con, rep: dict, open_dates: list[tuple[str, str]], day: str, rev) -> None:
    """Yang terlewat tidak menumpuk: begitu tanggal berikutnya tiba, yang lama hilang dari daftar."""
    now = last(rep, day) if open_dates else None
    for tid, d in open_dates:
        if now and d < now:
            # digeser ke hari ini atau nanti, atau masih menunggu orang: jangan hilang bersama alarmnya, jadikan task biasa
            if _held(con, tid, day):
                store._write(con, "tasks", tid, {"repeat_id": None, "repeat_date": None, "repeat_own": 0}, rev())
            else:
                _hide(con, tid, f"missed:{tid}", rev(), missed=True)


def _held(con, tid: str, day: str) -> bool:
    start = int(datetime.fromisoformat(day + "T00:00:00+07:00").timestamp())
    return con.execute("SELECT 1 FROM tasks t WHERE t.id = ? AND (t.chase IS NOT NULL OR EXISTS "
                       "(SELECT 1 FROM blocks b WHERE b.task_id = t.id AND b.deleted = 0 AND b.start_ts >= ?))", (tid, start)).fetchone() is not None


def _open_before(con, day: str, rid: str | None = None) -> dict[str, list[tuple[str, str]]]:
    out: dict[str, list] = {}
    for r in con.execute("SELECT id, repeat_id, repeat_date FROM tasks WHERE repeat_id IS NOT NULL AND repeat_date < ? AND deleted = 0 AND status != 'done'"
                         + (" AND repeat_id = ?" if rid else ""), (day, *([rid] if rid else []))).fetchall():
        out.setdefault(r["repeat_id"], []).append((r["id"], r["repeat_date"]))
    return out


def apply(con, old: dict, rep: dict, rev) -> None:
    """Setelah aturan dibuat atau diubah: pengulangan hari ini dan sesudahnya disesuaikan, yang kurang dibuat."""
    day, have = today(), set()
    for r in con.execute("SELECT * FROM tasks WHERE repeat_id = ? AND repeat_date >= ? ORDER BY repeat_date", (rep["id"], day)).fetchall():
        t, d = store.row(r), r["repeat_date"]
        have.add(d)
        off = rep["paused"] and d > day
        fits = not off and bool(dates(rep, d, d))
        if t["deleted"]:
            if off or not _hidden(t) or not (fits or t["repeat_own"]):
                continue
            _unhide(con, t, rev())
            t = store.find(con, "tasks", t["id"])
        elif t["status"] == "done":
            continue
        elif off or not (fits or t["repeat_own"]):
            _hide(con, t["id"], f"rule:{rep['id']}", rev())
            continue
        if not t["repeat_own"]:
            _adjust(con, t, old, rep, rev)
    if not rep["paused"]:
        for d in dates(rep, day, add(day, AHEAD)):
            if d not in have:
                _make(con, rep, d, rev())
        _miss(con, rep, _open_before(con, day, rep["id"]).get(rep["id"], []), day, rev)


def roll(con, day: str) -> None:
    """Siapkan dua minggu ke depan dan sembunyikan yang terlewat. Idempoten; panggil dari dalam db.tx()."""
    rev, have = _Rev(con), {}
    for r in con.execute("SELECT repeat_id, repeat_date FROM tasks WHERE repeat_id IS NOT NULL AND repeat_date >= ?", (day,)).fetchall():
        have.setdefault(r[0], set()).add(r[1])
    late = _open_before(con, day)
    for r in con.execute("SELECT * FROM repeats WHERE deleted = 0 AND paused = 0").fetchall():
        rep = store.row(r)
        for d in dates(rep, day, add(day, AHEAD)):
            if d not in have.get(rep["id"], ()):
                _make(con, rep, d, rev())
        _miss(con, rep, late.get(rep["id"], []), day, rev)
    con.execute("INSERT OR REPLACE INTO meta (key, value) VALUES ('rolled', ?)", (day,))


def _rolled(con) -> str | None:
    r = con.execute("SELECT value FROM meta WHERE key = 'rolled'").fetchone()
    return r[0] if r else None


def fresh(force: bool = False) -> None:
    """roll() sekali per tanggal WIB. Diperiksa lagi di dalam transaksi: dua permintaan tepat setelah tengah malam cukup satu yang bekerja.
    Jangan dipanggil dari dalam db.tx()."""
    day = today()
    if force or _rolled(db.get_con()) != day:
        with db.tx() as con:
            if force or _rolled(con) != day:
                roll(con, day)


# ------------------------------------------------------------------ dipakai store.py dan API
def create(con, values: dict, task_id: str | None = None) -> tuple[dict, bool]:
    rep, created = store.insert(con, "repeats", values)
    if created:
        if task_id:
            _adopt(con, rep, task_id)
        apply(con, rep, rep, _Rev(con))
    return view(con, rep["id"]), created


def view(con, rid: str) -> dict:
    tasks = [store.row(r) for r in con.execute("SELECT * FROM tasks WHERE repeat_id = ? AND deleted = 0 ORDER BY repeat_date", (rid,)).fetchall()]
    blocks = [store.row(r) for r in con.execute("SELECT b.* FROM blocks b JOIN tasks t ON t.id = b.task_id WHERE t.repeat_id = ? AND t.deleted = 0 "
                                               "AND b.deleted = 0 ORDER BY b.start_ts", (rid,)).fetchall()]
    return {"repeat": store.find(con, "repeats", rid), "tasks": tasks, "blocks": blocks}


def _adopt(con, rep: dict, task_id: str) -> None:
    """Task yang ada menjadi pengulangan pertama, dengan sesi mendatangnya kalau punya."""
    t = store.ref(con, "tasks", task_id)
    if t["repeat_id"] and store._alive(con, "repeats", t["repeat_id"]):
        raise HTTPException(422, "task ini sudah berulang")
    a = max(rep["start_date"], today())
    ds = dates(rep, a, add(a, 800))
    if not ds:
        raise HTTPException(422, "tidak ada tanggal yang cocok dengan aturan ini")
    if dates(rep, rep["start_date"], add(a, -1)):  # baru terkirim setelah harinya lewat: tetap task biasa, jangan mewakili tanggal lain
        return
    v = {k: x for k, x in _fields(rep, ds[0]).items() if x is not None or k not in ("estimate_min", "plan_id")}
    if rep["plan_id"] is None and t["plan_id"]:
        v["plan_id"] = None
    store.update(con, "tasks", task_id, {**v, "repeat_id": rep["id"], "repeat_date": ds[0], "repeat_own": 0, "missed": 0})
    if rep["time"]:
        b = con.execute("SELECT start_ts, end_ts FROM blocks WHERE task_id = ? AND deleted = 0 AND end_ts > ? ORDER BY start_ts LIMIT 1",
                        (task_id, db.now_ms() // 1000)).fetchone()
        want = _session(rep, ds[0])
        if b and (b["start_ts"], b["end_ts"]) != (want["start_ts"], want["end_ts"]):  # jamnya pilihan pengguna: jangan digeser aturan
            con.execute("UPDATE tasks SET repeat_own = 1 WHERE id = ?", (task_id,))


def own(con, table: str, cur: dict, sent: dict, rev: int) -> None:
    """Pengulangan yang diubah sendiri tidak lagi mengikuti perubahan aturan."""
    if table == "blocks":
        changed = {k for k in sent if k not in ("start", "end")} | {k for k in ("start", "end") if k in sent
                   and int(store.parse_dt(sent[k]).timestamp()) != cur[k + "_ts"]}
        tid = cur["task_id"]
    else:
        changed, tid = sent.keys() - _FREE, cur["id"]
    if changed and tid and "repeat_id" not in sent:
        con.execute("UPDATE tasks SET repeat_own = 1, rev = ?, updated_at = ? WHERE id = ? AND repeat_id IS NOT NULL AND repeat_own = 0 AND deleted = 0",
                    (rev, db.now_ms(), tid))


def skip(con, rid: str, d: str, on: bool, rev: int) -> None:
    """Satu tanggal dilewati, atau tidak jadi dilewati (dipulihkan)."""
    rep = store.find(con, "repeats", rid)
    if rep is None:
        return
    old = {x for x in rep["skips"].split(",") if x}
    new = old | {d} if on else old - {d}
    if new != old:
        con.execute("UPDATE repeats SET skips = ?, rev = ?, updated_at = CASE WHEN deleted = 0 THEN ? ELSE updated_at END WHERE id = ?",
                    (",".join(sorted(new)), rev, db.now_ms(), rid))
