"""Aturan data: buat, ubah, hapus, pulihkan. Semua fungsi menerima `con` dari `db.tx()`, jadi satu permintaan
(berapa pun barisnya) = satu transaksi. Dipakai REST API dan MCP.

- Baris yang berubah selalu dapat `rev` baru supaya ikut terkirim lewat /v1/sync.
- `updated_at` baris yang terhapus = waktu dihapus; jangan disentuh lagi setelahnya.
"""

import json
import time
from dataclasses import dataclass
from datetime import datetime, timedelta, timezone
from typing import Any

from fastapi import HTTPException

from . import db, repeat

TABLES = {
    "projects": ["id", "name", "color", "position", "archived"],  # di layar: Loop
    "plans": ["id", "loop_id", "name", "target", "position", "paused_until", "done_at"],  # di layar: Project
    "milestones": ["id", "plan_id", "title", "target", "estimate_min", "position", "done_at"],
    "repeats": ["id", "title", "notes", "project_id", "plan_id", "priority", "complexity", "kind", "estimate_min", "freq", "every", "days",
                "month_day", "time", "ring", "ring_lead_min", "start_date", "until", "paused", "skips"],
    "tasks": ["id", "project_id", "title", "notes", "status", "due", "estimate_min", "priority", "complexity", "kind", "position",
              "done_at", "plan_id", "milestone_id", "waiting_for", "waiting_what", "waiting_since", "chase", "chase_count",
              "repeat_id", "repeat_date", "repeat_own", "missed"],
    "notes": ["id", "plan_id", "body", "kind", "reason", "url", "superseded_by"],
    "subtasks": ["id", "task_id", "title", "done", "position"],
    "blocks": ["id", "task_id", "title", "start", "end", "start_ts", "end_ts", "ring", "ring_lead_min"],
    "focus": ["id", "task_id", "start_ts", "end_ts", "minutes"],
    # Daily Life (server 0.7): catatan teguk, sesi tidur, dan preferensi pribadi yang ikut sinkron
    "hydration": ["id", "ts", "sips", "ml_per_sip"],
    "sleep": ["id", "sleep_ts", "wake_ts", "actual_sleep_ts", "actual_wake_ts", "source"],
    "prefs": ["id", "value"],
}
BOOL_COLS = {"archived", "ring", "deleted", "done", "paused", "repeat_own", "missed"}
LABEL = {"projects": "Loop", "plans": "Project", "milestones": "milestone", "repeats": "pengulangan", "tasks": "task", "notes": "catatan",
         "subtasks": "subtask", "blocks": "sesi", "focus": "catatan fokus", "hydration": "catatan", "sleep": "sesi tidur"}
# Induk wajib: tanpa ini barisnya tidak berarti. Tautan lain boleh putus (jadi null).
PARENT = {"milestones": ("plan_id", "plans"), "notes": ("plan_id", "plans"), "subtasks": ("task_id", "tasks"),
          "blocks": ("task_id", "tasks"), "focus": ("task_id", "tasks")}
LINKS = [("plans", "loop_id", "projects"), ("repeats", "project_id", "projects"), ("repeats", "plan_id", "plans"),
         ("tasks", "project_id", "projects"), ("tasks", "plan_id", "plans"),
         ("tasks", "milestone_id", "milestones"), ("notes", "superseded_by", "notes")]  # urutan pemulihan
WAITING = ("waiting_for", "waiting_what", "waiting_since", "chase")
KEEP_MS = 30 * 86400 * 1000
WIB = timezone(timedelta(hours=7))


@dataclass
class Who:
    """Perangkat yang mengubah. base_rev = rev baris yang terakhir dilihat perangkat itu."""
    key: str = "mcp"
    device: str = "Claude"
    base_rev: int | None = None


def row(r) -> dict[str, Any]:
    d = dict(r)
    for k in BOOL_COLS & d.keys():
        d[k] = bool(d[k])
    return d


def _q(col: str) -> str:
    return f'"{col}"'


def find(con, table: str, id_: str | None) -> dict | None:
    """Baris apa pun keadaannya (juga yang sudah dihapus)."""
    r = con.execute(f"SELECT * FROM {table} WHERE id = ?", (id_,)).fetchone() if id_ else None
    return row(r) if r else None


def get(con, table: str, id_: str) -> dict:
    r = find(con, table, id_)
    if r is None or r["deleted"]:
        raise HTTPException(404, f"{LABEL.get(table, table)} tidak ditemukan")
    return r


def ref(con, table: str, id_: str | None) -> dict | None:
    """Tujuan tautan; 422 kalau diisi tapi tidak ada."""
    if id_ is None:
        return None
    r = find(con, table, id_)
    if r is None or r["deleted"]:
        raise HTTPException(422, f"{LABEL.get(table, table)} {id_} tidak ada")
    return r


def _write(con, table: str, id_: str, vals: dict, rev: int) -> None:
    sets = ", ".join(f"{_q(k)} = ?" for k in vals)
    con.execute(f"UPDATE {table} SET {sets}{', ' if sets else ''}updated_at = ?, rev = ? WHERE id = ?",
                [*vals.values(), db.now_ms(), rev, id_])


def parse_dt(v: str) -> datetime:
    d = datetime.fromisoformat(v)
    if d.tzinfo is None:
        raise ValueError("waktu wajib pakai zona waktu, mis. 2026-12-14T13:00:00+07:00")
    return d


# ------------------------------------------------------------------ aturan per tabel
def _task_rules(con, v: dict, cur: dict | None) -> None:
    """milestone -> project -> Loop selalu selaras; task selesai tidak menunggu siapa pun."""
    cur = cur or {}
    if v.get("milestone_id"):
        v["plan_id"] = ref(con, "milestones", v["milestone_id"])["plan_id"]
    elif "plan_id" in v and v["plan_id"] != cur.get("plan_id"):
        v["milestone_id"] = None
    _home_rules(con, v, cur)
    if "status" in v and v["status"] != cur.get("status", "todo"):
        v["done_at"] = db.now_ms() if v["status"] == "done" else None
    if v.get("status", cur.get("status")) == "done":
        if cur.get("status") != "done" or any(v.get(k) for k in WAITING):
            v.update(dict.fromkeys(WAITING), chase_count=0)
    elif "chase" in v and v["chase"] is None and cur.get("chase"):  # tidak menunggu lagi
        for k in WAITING:
            v.setdefault(k, None)
        v.setdefault("chase_count", 0)


def _home_rules(con, v: dict, cur: dict) -> None:
    """Task dan aturan berulang: Loop selalu mengikuti Project-nya."""
    if v.get("plan_id"):
        v["project_id"] = ref(con, "plans", v["plan_id"])["loop_id"]
    elif cur.get("plan_id") and "plan_id" not in v and "project_id" in v \
            and v["project_id"] != get(con, "plans", cur["plan_id"])["loop_id"]:
        v["plan_id"] = None  # dipindah ke Loop lain (mis. dari aplikasi lama): lepas dari project-nya
        if "milestone_id" in cur:
            v["milestone_id"] = None
    if v.get("project_id") and v["project_id"] != cur.get("project_id"):
        ref(con, "projects", v["project_id"])


def _block_rules(con, v: dict, cur: dict | None) -> None:
    if v.get("task_id"):
        ref(con, "tasks", v["task_id"])
    for a, b in (("start", "start_ts"), ("end", "end_ts")):
        if v.get(a):
            v[b] = int(parse_dt(v[a]).timestamp())
    m = {**(cur or {}), **v}
    if not m.get("task_id") and not m.get("title"):
        raise HTTPException(422, "blok butuh task_id atau title")
    if m["end_ts"] <= m["start_ts"]:
        raise HTTPException(422, "jam selesai harus setelah jam mulai")


def _note_rules(con, v: dict, cur: dict | None) -> None:
    m = {**(cur or {}), **v}
    if not (m.get("body") or "").strip() and not m.get("url"):
        raise HTTPException(422, "catatan masih kosong")
    if v.get("superseded_by"):
        n = ref(con, "notes", v["superseded_by"])
        if n["plan_id"] != m["plan_id"] or n["id"] == m.get("id"):
            raise HTTPException(422, "pengganti harus catatan lain di Project yang sama")


def _rules(con, table: str, v: dict, cur: dict | None) -> None:
    if table == "tasks":
        _task_rules(con, v, cur)
    elif table == "blocks":
        _block_rules(con, v, cur)
    elif table == "repeats":
        _home_rules(con, v, cur or {})
        repeat.check(con, v, cur)
    elif table == "plans" and v.get("loop_id"):
        ref(con, "projects", v["loop_id"])
    elif table == "notes":
        _note_rules(con, v, cur)
    elif table == "subtasks" and cur is None:
        ref(con, "tasks", v["task_id"])
    elif table == "focus" and v.get("task_id") and not repeat._hidden(repeat.recover(con, v["task_id"])):
        ref(con, "tasks", v["task_id"])  # fokus di pengulangan yang keburu terlewat tetap tercatat
    if cur is None and table in ("milestones", "notes"):
        ref(con, "plans", v["plan_id"])
    if cur is None and table == "milestones" and v.get("position") is None:
        v["position"] = con.execute("SELECT COALESCE(MAX(position), 0) + 1 FROM milestones WHERE plan_id = ? AND deleted = 0",
                                    (v["plan_id"],)).fetchone()[0]


# ------------------------------------------------------------------ buat & ubah
def insert(con, table: str, values: dict) -> tuple[dict, bool]:
    """Idempoten: id yang sudah ada mengembalikan baris itu apa adanya (juga kalau sudah dihapus)."""
    v = {k: x for k, x in values.items() if k in TABLES[table]}
    v["id"] = v.get("id") or db.new_id()
    old = find(con, table, v["id"])
    if old:
        return old, False
    if table == "blocks":
        repeat.reopen(con, v.get("task_id"), v)
    _rules(con, table, v, None)
    t = db.now_ms()
    v.update(created_at=t, updated_at=t, rev=db.next_rev(con))
    con.execute(f"INSERT INTO {table} ({', '.join(map(_q, v))}) VALUES ({', '.join('?' * len(v))})", list(v.values()))
    if table == "blocks":
        _estimate_from_blocks(con, [v])
        repeat.settle(con, v.get("task_id"))
    return get(con, table, v["id"]), True


def insert_blocks(con, items: list[dict]) -> tuple[list[dict], bool]:
    """Banyak sesi sekaligus. Durasi task = sesi terpanjang (sesi cicil terakhir biasanya cuma sisa)."""
    res = [insert(con, "blocks", b) for b in items]
    new = [b for b, created in res if created]
    _estimate_from_blocks(con, new)
    return [b for b, _ in res], bool(new)


def update(con, table: str, id_: str, changes: dict, who: Who | None = None) -> dict:
    if table == "tasks" and changes.get("status") == "done":
        repeat.revive(con, id_)
    elif table in ("tasks", "blocks"):
        repeat.reopen(con, id_, changes, table)
    cur = get(con, table, id_)
    required = {r[1] for r in con.execute(f"PRAGMA table_info({table})") if r[3]}
    v = {k: x for k, x in changes.items() if k in TABLES[table] and k != "id" and not (x is None and k in required)}
    if not v:
        return cur
    sent = {k: x for k, x in v.items() if k != "position" and x != cur[k]}
    _rules(con, table, v, cur)
    rev = db.next_rev(con)
    if who:
        _track(con, table, cur, sent, rev, who)
    _write(con, table, id_, v, rev)
    if table in ("tasks", "blocks"):
        repeat.own(con, table, cur, sent, rev)
    # Durasi task dan panjang blok terhubung dua arah:
    # - estimate_min diubah  -> semua blok task itu yang belum selesai ikut panjang/pendek
    # - blok di-resize/dibuat -> estimate_min task ikut jadi durasi blok itu
    if table == "tasks" and v.get("estimate_min"):
        for b in con.execute("SELECT * FROM blocks WHERE task_id = ? AND deleted = 0 AND end_ts > ?", (id_, int(time.time()))).fetchall():
            end = parse_dt(b["start"]) + timedelta(minutes=v["estimate_min"])
            if b["end_ts"] != int(end.timestamp()):
                _write(con, "blocks", b["id"], {"end": end.isoformat(timespec="seconds"), "end_ts": int(end.timestamp())}, rev)
    new = get(con, table, id_)
    if table == "blocks" and new["end_ts"] - new["start_ts"] != cur["end_ts"] - cur["start_ts"]:
        _estimate_from_blocks(con, [new])
    if table == "plans" and new["loop_id"] != cur["loop_id"]:
        _align_loops(con, rev)
    if table == "repeats":
        repeat.apply(con, cur, new, lambda: rev)
    elif table in ("tasks", "blocks") and sent:
        repeat.settle(con, id_ if table == "tasks" else new["task_id"])
        new = get(con, table, id_)
    return new


def _estimate_from_blocks(con, blocks: list[dict]) -> None:
    longest: dict[str, int] = {}
    for b in blocks:
        if b.get("task_id"):
            longest[b["task_id"]] = max(longest.get(b["task_id"], 1), round((b["end_ts"] - b["start_ts"]) / 60))
    for tid, minutes in longest.items():
        t = find(con, "tasks", tid)
        if t and not t["deleted"] and t["estimate_min"] != minutes:
            _write(con, "tasks", tid, {"estimate_min": minutes}, db.next_rev(con))


def _align_loops(con, rev: int) -> None:
    """Task dan aturan berulang milik project selalu berada di Loop project itu (yang terhapus juga, supaya benar saat dipulihkan)."""
    for t in ("tasks", "repeats"):
        con.execute(f"UPDATE {t} SET project_id = (SELECT loop_id FROM plans p WHERE p.id = {t}.plan_id), rev = ?, "
                    "updated_at = CASE WHEN deleted = 0 THEN ? ELSE updated_at END WHERE plan_id IN (SELECT id FROM plans) "
                    f"AND project_id IS NOT (SELECT loop_id FROM plans p WHERE p.id = {t}.plan_id)", (rev, db.now_ms()))


# ------------------------------------------------------------------ dua perangkat mengubah hal yang sama
def _title(con, table: str, r: dict) -> str:
    if table == "blocks":
        t = find(con, "tasks", r.get("task_id"))
        return r.get("title") or (t or {}).get("title") or "Sesi"
    return r.get("name") or r.get("title") or r.get("body") or r.get("url") or LABEL.get(table, table).capitalize()


def _track(con, table: str, cur: dict, sent: dict, rev: int, who: Who) -> None:
    lost, device = {}, ""
    if who.base_rev is not None and cur["rev"] > who.base_rev:
        for k in sent:
            c = con.execute("SELECT * FROM changes WHERE tbl = ? AND row_id = ? AND col = ?", (table, cur["id"], k)).fetchone()
            # perangkat yang sama = antreannya sendiri, bukan versi lain
            if c and c["rev"] > who.base_rev and c["who"] != who.key:
                lost[k], device = cur[k], c["device"]
                if table == "blocks" and k in ("start", "end"):  # jam dipulihkan sepasang supaya tidak terbalik
                    lost.update(start=cur["start"], end=cur["end"])
                if table == "repeats" and k in repeat.GROUP:
                    lost.update({g: cur[g] for g in repeat.GROUP})
    if lost:
        con.execute("INSERT INTO conflicts (id, tbl, row_id, title, device, fields, created_at) VALUES (?,?,?,?,?,?,?)",
                    (db.new_id(), table, cur["id"], _title(con, table, cur)[:300], device, json.dumps(lost), db.now_ms()))
    con.executemany("INSERT OR REPLACE INTO changes (tbl, row_id, col, rev, who, device) VALUES (?,?,?,?,?,?)",
                    [(table, cur["id"], k, rev, who.key, who.device) for k in sent])


def conflicts(con) -> list[dict]:
    out = []
    for c in con.execute("SELECT * FROM conflicts WHERE restored_at IS NULL AND created_at >= ? ORDER BY created_at DESC",
                         (db.now_ms() - KEEP_MS,)).fetchall():
        now = find(con, c["tbl"], c["row_id"])
        if now and not now["deleted"]:
            fields = json.loads(c["fields"])
            out.append({"id": c["id"], "created_at": c["created_at"], "kind": c["tbl"][:-1], "row_id": c["row_id"], "title": c["title"],
                        "device": c["device"], "fields": fields, "current": {k: now[k] for k in fields}})
    return out


def restore_conflict(con, id_: str, who: Who | None) -> int:
    c = con.execute("SELECT * FROM conflicts WHERE id = ?", (id_,)).fetchone()
    if c is None:
        raise HTTPException(404, "versi lain tidak ditemukan")
    if c["restored_at"]:
        return 0
    update(con, c["tbl"], c["row_id"], json.loads(c["fields"]), who)
    con.execute("UPDATE conflicts SET restored_at = ? WHERE id = ?", (db.now_ms(), id_))
    return 1


# ------------------------------------------------------------------ hapus, tempat sampah, pulihkan
def delete(con, table: str, id_: str, batch: str | None = None, tasks: str = "keep") -> None:
    """Hapus satu baris beserta anaknya. tasks (Loop & Project): keep = task tetap ada, delete = isinya ikut terhapus."""
    r = find(con, table, id_)
    if r is None:
        raise HTTPException(404, f"{LABEL.get(table, table)} tidak ditemukan")
    if r["deleted"]:
        return
    batch, rev = batch or db.new_id(), db.next_rev(con)

    def mark(t: str, col: str, val: str) -> None:
        con.execute(f"UPDATE {t} SET deleted = 1, del_batch = ?, updated_at = ?, rev = ? WHERE {col} = ? AND deleted = 0",
                    (batch, db.now_ms(), rev, val))

    def ids(t: str, col: str, val: str) -> list[str]:
        return [x[0] for x in con.execute(f"SELECT id FROM {t} WHERE {col} = ? AND deleted = 0", (val,)).fetchall()]

    def drop_task(tid: str) -> None:
        for child in ("blocks", "subtasks", "focus"):
            mark(child, "task_id", tid)
        mark("tasks", "id", tid)

    def drop_repeat(rid: str) -> None:
        """Aturan + pengulangan yang masih terbuka; yang selesai tetap jadi riwayat."""
        for x in con.execute("SELECT id FROM tasks WHERE repeat_id = ? AND deleted = 0 AND status != 'done'", (rid,)).fetchall():
            drop_task(x["id"])
        mark("repeats", "id", rid)

    def drop_plan(pid: str) -> None:
        if tasks == "delete":
            for rid in ids("repeats", "plan_id", pid):
                drop_repeat(rid)
            for tid in ids("tasks", "plan_id", pid):
                drop_task(tid)
        for mid in ids("milestones", "plan_id", pid):
            mark("milestones", "id", mid)
            _unlink(con, "milestones", mid, batch, rev)
        mark("notes", "plan_id", pid)
        mark("plans", "id", pid)
        _unlink(con, "plans", pid, batch, rev)

    if table == "tasks":
        drop_task(id_)
    elif table == "plans":
        drop_plan(id_)
    elif table == "repeats":
        drop_repeat(id_)
    else:
        if table == "projects" and tasks == "delete":
            for pid in ids("plans", "loop_id", id_):
                drop_plan(pid)
            for rid in ids("repeats", "project_id", id_):
                drop_repeat(rid)
            for tid in ids("tasks", "project_id", id_):
                drop_task(tid)
        mark(table, "id", id_)
        _unlink(con, table, id_, batch, rev)
    # satu pengulangan dihapus sedangkan aturannya masih jalan: tanggal itu dilewati
    for t in con.execute("SELECT repeat_id, repeat_date FROM tasks WHERE del_batch = ? AND rev = ? AND repeat_id IN (SELECT id FROM repeats "
                         "WHERE deleted = 0)", (batch, rev)).fetchall():
        repeat.skip(con, t["repeat_id"], t["repeat_date"], True, rev)


def _unlink(con, target_table: str, target: str, batch: str, rev: int) -> None:
    """Putus tautan ke baris yang dihapus dan catat. Baris yang terhapus di batch yang sama dibiarkan (nanti pulih bersama)."""
    for tbl, col, to in LINKS:
        if to != target_table:
            continue
        for r in con.execute(f"SELECT id FROM {tbl} WHERE {col} = ? AND (deleted = 0 OR del_batch IS NOT ?)", (target, batch)).fetchall():
            _cut(con, tbl, r["id"], col, target, batch, rev)


def _cut(con, tbl: str, id_: str, col: str, target: str, batch: str | None, rev: int) -> None:
    if batch:
        con.execute("INSERT OR REPLACE INTO trash_links (batch, tbl, row_id, col, target, created_at) VALUES (?,?,?,?,?,?)",
                    (batch, tbl, id_, col, target, db.now_ms()))
    _set_link(con, tbl, id_, col, None, rev)


def _set_link(con, tbl: str, id_: str, col: str, val: str | None, rev: int) -> None:
    con.execute(f"UPDATE {tbl} SET {col} = ?, rev = ?, updated_at = CASE WHEN deleted = 0 THEN ? ELSE updated_at END WHERE id = ?",
                (val, rev, db.now_ms(), id_))


def _alive(con, table: str, id_: str) -> bool:
    return con.execute(f"SELECT 1 FROM {table} WHERE id = ? AND deleted = 0", (id_,)).fetchone() is not None


def restore(con, batch: str) -> int:
    """Kembalikan tepat baris yang dihapus di batch ini. Yang sudah dihapus lebih dulu (batch lain) tetap terhapus."""
    if batch.startswith(repeat.SYS):  # disembunyikan server, bukan dihapus pengguna
        return 0
    rows = [(t, row(r)) for t in db.SYNC_TABLES  # induk selalu sebelum anak
            for r in con.execute(f"SELECT * FROM {t} WHERE del_batch = ? AND deleted = 1", (batch,)).fetchall()]
    links = con.execute("SELECT * FROM trash_links WHERE batch = ?", (batch,)).fetchall()
    if not rows and not links:
        return 0
    rev, done, blocked = db.next_rev(con), [], None
    for t, r in rows:
        col, parent = PARENT.get(t, (None, None))
        if col and r[col] and not _alive(con, parent, r[col]):
            p = find(con, parent, r[col])
            blocked = blocked or f"Pulihkan {LABEL[parent]} “{_title(con, parent, p) if p else ''}” dulu"
            continue
        if t == "sleep" and r["wake_ts"] is None and con.execute("SELECT 1 FROM sleep WHERE deleted = 0 AND wake_ts IS NULL").fetchone():
            blocked = blocked or "Masih ada sesi tidur lain yang berjalan"
            continue
        con.execute(f"UPDATE {t} SET deleted = 0, del_batch = NULL, updated_at = ?, rev = ? WHERE id = ?", (db.now_ms(), rev, r["id"]))
        done.append((t, r["id"]))
        if t == "tasks" and r["repeat_id"]:
            repeat.skip(con, r["repeat_id"], r["repeat_date"], False, rev)
    if blocked and not done:
        raise HTTPException(409, blocked)

    for tbl, col, to in LINKS:
        for x in (x for x in links if x["tbl"] == tbl and x["col"] == col):
            if not _alive(con, to, x["target"]):
                continue
            cur = find(con, tbl, x["row_id"])
            ok = cur is not None and cur[col] is None
            if ok and col == "milestone_id":  # task-nya sudah dipindah ke project lain
                ok = cur["plan_id"] == find(con, "milestones", x["target"])["plan_id"]
            if ok:
                _set_link(con, tbl, x["row_id"], col, x["target"], rev)
            con.execute("DELETE FROM trash_links WHERE batch = ? AND tbl = ? AND row_id = ? AND col = ?", (batch, tbl, x["row_id"], col))
    # Baris yang pulih tidak boleh menunjuk ke sesuatu yang masih terhapus.
    for t, id_ in done:
        cur = find(con, t, id_)
        for tbl, col, to in LINKS:
            if tbl == t and cur[col] and not _alive(con, to, cur[col]):
                target = find(con, to, cur[col])
                _cut(con, t, id_, col, cur[col], (target or {}).get("del_batch"), rev)
    _align_loops(con, rev)
    for t, id_ in done:
        if t == "repeats":  # mungkin baru dipulihkan berhari-hari kemudian
            rep = find(con, t, id_)
            repeat.apply(con, rep, rep, lambda: rev)
    return len(done)


_KINDS = ("projects", "plans", "milestones", "repeats", "tasks", "notes", "blocks", "subtasks")  # urutan = apa yang jadi judul
_COUNT = {"plans": "project", "milestones": "milestone", "repeats": "pengulangan", "tasks": "task", "notes": "catatan", "blocks": "sesi", "subtasks": "subtask"}
_DAY = ("Sen", "Sel", "Rab", "Kam", "Jum", "Sab", "Min")
_MONTH = ("Jan", "Feb", "Mar", "Apr", "Mei", "Jun", "Jul", "Agu", "Sep", "Okt", "Nov", "Des")


def _join(parts: list[str]) -> str:
    return parts[0] if len(parts) == 1 else ", ".join(parts[:-1]) + " dan " + parts[-1]


def _home(con, table: str, r: dict) -> str:
    """Nama tempat asalnya: Project kalau ada, kalau tidak Loop."""
    if table in ("blocks", "subtasks"):
        r = find(con, "tasks", r["task_id"]) or {}
    p = find(con, "plans", r.get("plan_id")) or find(con, "projects", r.get("loop_id") or r.get("project_id"))
    return p["name"] if p else ""


def trash(con) -> list[dict]:
    cutoff, batches = db.now_ms() - KEEP_MS, {}
    for t in _KINDS:
        for r in con.execute(f"SELECT * FROM {t} WHERE deleted = 1 AND del_batch IS NOT NULL AND substr(del_batch, 1, 1) != ? AND updated_at >= ?",
                             (repeat.SYS, cutoff)).fetchall():
            batches.setdefault(r["del_batch"], {}).setdefault(t, []).append(row(r))
    out = []
    for batch, by in batches.items():
        kind = next(t for t in _KINDS if t in by)
        heads = sorted(by[kind], key=lambda r: r["created_at"])
        h, label = heads[0], LABEL[kind][0].upper() + LABEL[kind][1:]
        title = _title(con, kind, h)
        if kind == "blocks":
            d = datetime.fromtimestamp(h["start_ts"], WIB)
            when = f"{_DAY[d.weekday()]} {d.day} {_MONTH[d.month - 1]} {d:%H.%M}"
            title = f"{len(heads)} sesi {title}" if len(heads) > 1 else f"Sesi {when}"
        elif len(heads) > 1:
            title += f" dan {len(heads) - 1} lainnya"
        if kind == "tasks" and h["repeat_id"]:
            label += f" {int(h['repeat_date'][8:])} {_MONTH[int(h['repeat_date'][5:7]) - 1]}"
        home = _home(con, kind, h)
        detail = f"{label} dari {home}" if home else label
        inside = [f"{len(by[t])} {n}" for t, n in _COUNT.items() if t in by and t != kind]
        linked = con.execute("SELECT COUNT(DISTINCT row_id) FROM trash_links WHERE batch = ? AND tbl = 'tasks'", (batch,)).fetchone()[0]
        if inside:
            detail += f", {_join(inside)} ikut kembali"
        elif linked:
            detail += f", {linked} task tersambung lagi"
        out.append({"batch": batch, "deleted_at": max(r["updated_at"] for rs in by.values() for r in rs), "kind": kind[:-1],
                    "title": title, "detail": detail, "counts": {"tasks": 0, "blocks": 0, **{t: len(rs) for t, rs in by.items()}}})
    return sorted(out, key=lambda x: -x["deleted_at"])


_TEXT = {"projects": {"name": ""}, "plans": {"name": ""}, "milestones": {"title": ""}, "subtasks": {"title": ""}, "blocks": {"title": None},
         "repeats": {"title": "", "notes": ""}, "tasks": {"title": "", "notes": "", "waiting_for": None, "waiting_what": None}, "notes": {"body": "", "reason": "", "url": None}}


def purge() -> int:
    """Setelah 30 hari isi teksnya dikosongkan dan tidak bisa dipulihkan lagi. Barisnya tetap ada sebagai penanda hapus;
    rev tidak naik karena semua klien sudah tahu baris itu terhapus."""
    cutoff, n = db.now_ms() - KEEP_MS, 0
    # pengulangan yang disembunyikan server (mis. dijeda) dan tanggalnya belum lewat masih bisa muncul lagi
    hold = f"substr(COALESCE(del_batch, ''), 1, 1) = '{repeat.SYS}' AND %s IN (SELECT id FROM tasks WHERE repeat_date >= '{repeat.today()}')"
    keep = {"tasks": hold % "id", "blocks": hold % "COALESCE(task_id, '')"}
    with db.tx() as con:
        for t in db.SYNC_TABLES:
            vals = {**_TEXT.get(t, {}), "del_batch": None}
            n += con.execute(f"UPDATE {t} SET {', '.join(f'{k} = ?' for k in vals)} WHERE deleted = 1 AND updated_at < ? AND NOT ({keep.get(t, '0')}) AND ("
                             + " OR ".join(f"{k} IS NOT ?" for k in vals) + ")", [*vals.values(), cutoff, *vals.values()]).rowcount
        con.execute("DELETE FROM trash_links WHERE created_at < ?", (cutoff,))
        con.execute("DELETE FROM conflicts WHERE created_at < ?", (cutoff,))
    return n
