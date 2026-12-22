"""API Timeloo (dulu Pengingat Telepon).

Tiga jenis data:
- project : nama + warna
- task    : judul, status (todo/doing/done), deadline, estimasi menit
- block   : task (atau judul bebas) yang ditaruh di jam tertentu -> menjadi pengingat telepon di HP

Semua endpoint di bawah /v1 butuh `Authorization: Bearer <token>` dari /v1/auth/login.
"""

from datetime import date as Date, datetime, timedelta, timezone
from enum import Enum
import sqlite3
from typing import Any, Literal

import os
import time

from fastapi import Depends, FastAPI, HTTPException, Query, Response
from fastapi.middleware.cors import CORSMiddleware
from pydantic import BaseModel, Field, field_validator

from . import auth, db

api = FastAPI(title="Timeloo API", version="0.8.0")


class MethodOverride:
    """HttpURLConnection di Android tidak bisa PATCH: klien boleh kirim POST +
    header `X-HTTP-Method-Override: PATCH` (atau DELETE)."""

    def __init__(self, app):
        self.app = app

    async def __call__(self, scope, receive, send):
        if scope["type"] == "http" and scope["method"] == "POST":
            for k, v in scope.get("headers", []):
                if k == b"x-http-method-override" and v.upper() in (b"PATCH", b"DELETE", b"PUT"):
                    scope = dict(scope, method=v.decode().upper())
                    break
        await self.app(scope, receive, send)


api.add_middleware(MethodOverride)

# Aplikasi PC (Tauri) memanggil API dari origin webview-nya sendiri. Login memakai token Bearer,
# bukan cookie, jadi mengizinkan origin ini tidak membuka celah CSRF.
_ORIGINS = ["http://tauri.localhost", "https://tauri.localhost", "tauri://localhost"]
_ORIGINS += [o.strip() for o in os.environ.get("PHONEREM_CORS", "").split(",") if o.strip()]
api.add_middleware(
    CORSMiddleware,
    allow_origins=_ORIGINS,
    allow_methods=["GET", "POST", "PATCH", "DELETE", "OPTIONS"],
    allow_headers=["Authorization", "Content-Type", "X-HTTP-Method-Override"],
    max_age=86400,
)

HEX = r"^#[0-9A-Fa-f]{6}$"


# ------------------------------------------------------------------ model

class Status(str, Enum):
    todo = "todo"
    doing = "doing"
    done = "done"


class Kind(str, Enum):
    reminder = "reminder"  # acara / sekadar pengingat
    work = "work"          # duduk mengerjakan: alarm & widget menawarkan fokus


class LoginIn(BaseModel):
    username: str
    password: str
    device: str = "perangkat"


class ProjectIn(BaseModel):
    id: str | None = Field(None, max_length=64)
    name: str = Field(min_length=1, max_length=120)
    color: str = Field("#D97757", pattern=HEX)
    position: float = 0
    archived: bool = False


class ProjectPatch(BaseModel):
    name: str | None = Field(None, min_length=1, max_length=120)
    color: str | None = Field(None, pattern=HEX)
    position: float | None = None
    archived: bool | None = None


class TaskIn(BaseModel):
    id: str | None = Field(None, max_length=64)
    project_id: str | None = None
    title: str = Field(min_length=1, max_length=300)
    notes: str = Field("", max_length=10_000)
    status: Status = Status.todo
    due: Date | None = None
    estimate_min: int | None = Field(60, ge=1, le=24 * 60, description="durasi (menit); task baru default 60")
    # Kepentingan (kolom lama "priority"): 1 tinggi, 2 normal, 3 rendah. Task baru default Normal.
    priority: int | None = Field(2, ge=1, le=3, description="kepentingan: 1 tinggi, 2 normal, 3 rendah")
    # Tingkat kesulitan (bukan durasi): 1 ringan, 2 sedang, 3 berat. Kosong = belum diklasifikasi.
    complexity: int | None = Field(None, ge=1, le=3, description="1 ringan, 2 sedang, 3 berat")
    kind: Kind = Kind.reminder
    position: float = 0


class TaskPatch(BaseModel):
    project_id: str | None = None
    title: str | None = Field(None, min_length=1, max_length=300)
    notes: str | None = Field(None, max_length=10_000)
    status: Status | None = None
    due: Date | None = None
    estimate_min: int | None = Field(None, ge=1, le=24 * 60)
    priority: int | None = Field(None, ge=1, le=3)
    complexity: int | None = Field(None, ge=1, le=3)
    kind: Kind | None = None
    position: float | None = None


class SubtaskIn(BaseModel):
    id: str | None = Field(None, max_length=64)
    title: str = Field(min_length=1, max_length=300)
    done: bool = False
    position: float = 0


class SubtaskPatch(BaseModel):
    title: str | None = Field(None, min_length=1, max_length=300)
    done: bool | None = None
    position: float | None = None


def _parse_dt(v: str) -> datetime:
    d = datetime.fromisoformat(v)
    if d.tzinfo is None:
        raise ValueError("waktu wajib pakai zona waktu, mis. 2026-12-14T13:00:00+07:00")
    return d


class BlockIn(BaseModel):
    id: str | None = Field(None, max_length=64)
    task_id: str | None = None
    title: str | None = Field(None, max_length=300)
    start: str
    end: str
    ring: bool = True
    ring_lead_min: int = Field(10, ge=0, le=24 * 60)

    @field_validator("start", "end")
    @classmethod
    def _iso(cls, v: str) -> str:
        return _parse_dt(v).isoformat()


class BlockPatch(BaseModel):
    task_id: str | None = None
    title: str | None = Field(None, max_length=300)
    start: str | None = None
    end: str | None = None
    ring: bool | None = None
    ring_lead_min: int | None = Field(None, ge=0, le=24 * 60)

    @field_validator("start", "end")
    @classmethod
    def _iso(cls, v: str | None) -> str | None:
        return None if v is None else _parse_dt(v).isoformat()


# ------------------------------------------------------------------ util

TABLES = {
    "projects": ["id", "name", "color", "position", "archived"],
    "tasks": ["id", "project_id", "title", "notes", "status", "due", "estimate_min", "priority", "complexity", "kind", "position", "done_at"],
    "subtasks": ["id", "task_id", "title", "done", "position"],
    "blocks": ["id", "task_id", "title", "start", "end", "start_ts", "end_ts", "ring", "ring_lead_min"],
    "focus": ["id", "task_id", "start_ts", "end_ts", "minutes"],
    # Daily Life (server 0.7): catatan teguk, sesi tidur, dan preferensi pribadi yang ikut sinkron
    "hydration": ["id", "ts", "sips", "ml_per_sip"],
    "sleep": ["id", "sleep_ts", "wake_ts", "actual_sleep_ts", "actual_wake_ts", "source"],
    "prefs": ["id", "value"],
}
BOOL_COLS = {"archived", "ring", "deleted", "done"}


def _row(r) -> dict[str, Any]:
    d = dict(r)
    for k in BOOL_COLS & d.keys():
        d[k] = bool(d[k])
    return d


def _q(col: str) -> str:
    return f'"{col}"'


def _get(table: str, id_: str, include_deleted: bool = False) -> dict:
    r = db.get_con().execute(f"SELECT * FROM {table} WHERE id = ?", (id_,)).fetchone()
    if r is None or (r["deleted"] and not include_deleted):
        raise HTTPException(404, f"{table[:-1]} tidak ditemukan")
    return _row(r)


def _exists(con, table: str, id_: str | None) -> None:
    if id_ is None:
        return
    r = con.execute(f"SELECT deleted FROM {table} WHERE id = ?", (id_,)).fetchone()
    if r is None or r["deleted"]:
        raise HTTPException(422, f"{table[:-1]} {id_} tidak ada")


def _insert(table: str, values: dict) -> dict:
    values = {k: v for k, v in values.items() if k in TABLES[table]}
    values["id"] = values.get("id") or db.new_id()
    t = db.now_ms()
    with db.tx() as con:
        if con.execute(f"SELECT 1 FROM {table} WHERE id = ?", (values["id"],)).fetchone():
            raise HTTPException(409, "id sudah dipakai")
        if table == "tasks":
            _exists(con, "projects", values.get("project_id"))
        if table in ("blocks", "subtasks") or (table == "focus" and values.get("task_id")):
            _exists(con, "tasks", values.get("task_id"))
        rev = db.next_rev(con)
        cols = list(values) + ["created_at", "updated_at", "rev"]
        con.execute(
            f"INSERT INTO {table} ({', '.join(map(_q, cols))}) VALUES ({', '.join('?' * len(cols))})",
            [*values.values(), t, t, rev],
        )
    return _get(table, values["id"])


def _update(table: str, id_: str, changes: dict) -> dict:
    changes = {k: v for k, v in changes.items() if k in TABLES[table] and k != "id"}
    _get(table, id_)
    if not changes:
        return _get(table, id_)
    with db.tx() as con:
        if table == "tasks" and "project_id" in changes:
            _exists(con, "projects", changes["project_id"])
        if table == "blocks" and "task_id" in changes:
            _exists(con, "tasks", changes["task_id"])
        rev = db.next_rev(con)
        sets = ", ".join(f"{_q(k)} = ?" for k in changes)
        con.execute(
            f"UPDATE {table} SET {sets}, updated_at = ?, rev = ? WHERE id = ?",
            [*changes.values(), db.now_ms(), rev, id_],
        )
    return _get(table, id_)


def _soft_delete(table: str, id_: str) -> None:
    _get(table, id_)
    with db.tx() as con:
        rev = db.next_rev(con)
        con.execute(f"UPDATE {table} SET deleted = 1, updated_at = ?, rev = ? WHERE id = ?", (db.now_ms(), rev, id_))
        # Anak-anaknya ikut terlepas supaya klien tidak menunjuk ke data yang sudah dihapus.
        if table == "projects":
            con.execute("UPDATE tasks SET project_id = NULL, updated_at = ?, rev = ? WHERE project_id = ?",
                        (db.now_ms(), rev, id_))
        if table == "tasks":
            for child in ("blocks", "subtasks", "focus"):
                con.execute(f"UPDATE {child} SET deleted = 1, updated_at = ?, rev = ? WHERE task_id = ? AND deleted = 0",
                            (db.now_ms(), rev, id_))


def _block_values(data: dict) -> dict:
    if "start" in data and data["start"] is not None:
        data["start_ts"] = int(_parse_dt(data["start"]).timestamp())
    if "end" in data and data["end"] is not None:
        data["end_ts"] = int(_parse_dt(data["end"]).timestamp())
    return data


def _check_block_order(start_ts: int, end_ts: int) -> None:
    if end_ts <= start_ts:
        raise HTTPException(422, "jam selesai harus setelah jam mulai")


# ------------------------------------------------------------------ endpoint

@api.get("/health")
def health():
    return {"ok": True, "rev": db.current_rev()}


@api.post("/v1/auth/login")
def login(body: LoginIn):
    token = auth.login(body.username, body.password, body.device)
    if token is None:
        raise HTTPException(401, "username atau password salah")
    return {"token": token}


@api.post("/v1/auth/logout", status_code=204)
def logout(user=Depends(auth.current_user)):
    auth.logout(user["token"])
    return Response(status_code=204)


@api.get("/v1/me")
def me(user=Depends(auth.current_user)):
    return {"username": user["username"], "device": user["device"]}


# --- project
@api.get("/v1/projects")
def list_projects(include_archived: bool = False, user=Depends(auth.current_user)):
    sql = "SELECT * FROM projects WHERE deleted = 0" + ("" if include_archived else " AND archived = 0")
    return [_row(r) for r in db.get_con().execute(sql + " ORDER BY position, created_at")]


@api.post("/v1/projects", status_code=201)
def create_project(body: ProjectIn, user=Depends(auth.current_user)):
    return _insert("projects", body.model_dump())


@api.patch("/v1/projects/{id_}")
def update_project(id_: str, body: ProjectPatch, user=Depends(auth.current_user)):
    return _update("projects", id_, body.model_dump(exclude_unset=True))


@api.delete("/v1/projects/{id_}", status_code=204)
def delete_project(id_: str, tasks: Literal["keep", "delete"] = "keep", user=Depends(auth.current_user)):
    """keep: task pindah ke "Tanpa project". delete: task beserta sesi, subtask, dan catatan fokusnya ikut terhapus."""
    _get("projects", id_)
    if tasks == "delete":
        for r in db.get_con().execute("SELECT id FROM tasks WHERE project_id = ? AND deleted = 0", (id_,)).fetchall():
            _soft_delete("tasks", r["id"])
    _soft_delete("projects", id_)
    return Response(status_code=204)


# --- task
@api.get("/v1/tasks")
def list_tasks(
    project_id: str | None = None,
    status: Status | None = None,
    include_done: bool = True,
    user=Depends(auth.current_user),
):
    sql = ("SELECT t.*, "
           "(SELECT COUNT(*) FROM subtasks s WHERE s.task_id = t.id AND s.deleted = 0) AS subtasks_total, "
           "(SELECT COUNT(*) FROM subtasks s WHERE s.task_id = t.id AND s.deleted = 0 AND s.done = 1) AS subtasks_done "
           "FROM tasks t WHERE t.deleted = 0")
    args: list = []
    if project_id:
        sql += " AND t.project_id = ?"; args.append(project_id)
    if status:
        sql += " AND t.status = ?"; args.append(status.value)
    elif not include_done:
        sql += " AND t.status != 'done'"
    return [_row(r) for r in db.get_con().execute(sql + " ORDER BY t.position, t.created_at", args)]


def _task_values(data: dict) -> dict:
    if isinstance(data.get("due"), Date):
        data["due"] = data["due"].isoformat()
    if isinstance(data.get("status"), Status):
        data["status"] = data["status"].value
    if "kind" in data:
        if data["kind"] is None:
            data.pop("kind")
        elif isinstance(data["kind"], Kind):
            data["kind"] = data["kind"].value
    if "status" in data:
        data["done_at"] = db.now_ms() if data["status"] == "done" else None
    return data


@api.post("/v1/tasks", status_code=201)
def create_task(body: TaskIn, user=Depends(auth.current_user)):
    return _insert("tasks", _task_values(body.model_dump()))


# Durasi task dan panjang blok terhubung dua arah:
# - estimate_min diubah  -> semua blok task itu yang belum selesai ikut panjang/pendek
# - blok di-resize/dibuat -> estimate_min task ikut jadi durasi blok itu
def _sync_blocks_to_estimate(task_id: str, minutes: int) -> None:
    now = int(time.time())
    rows = db.get_con().execute(
        "SELECT id, start FROM blocks WHERE task_id = ? AND deleted = 0 AND end_ts > ?", (task_id, now)).fetchall()
    for r in rows:
        start = _parse_dt(r["start"])
        end = start + timedelta(minutes=minutes)
        cur = _get("blocks", r["id"])
        if cur["end_ts"] != int(end.timestamp()):
            _update("blocks", r["id"], {"end": end.isoformat(timespec="seconds"), "end_ts": int(end.timestamp())})


def _sync_estimate_to_block(block: dict) -> None:
    if not block.get("task_id"):
        return
    minutes = max(1, round((block["end_ts"] - block["start_ts"]) / 60))
    task = _get("tasks", block["task_id"])
    if task.get("estimate_min") != minutes:
        _update("tasks", block["task_id"], {"estimate_min": minutes})


@api.patch("/v1/tasks/{id_}")
def update_task(id_: str, body: TaskPatch, user=Depends(auth.current_user)):
    changes = _task_values(body.model_dump(exclude_unset=True))
    res = _update("tasks", id_, changes)
    if changes.get("estimate_min"):
        _sync_blocks_to_estimate(id_, int(changes["estimate_min"]))
    return res


@api.delete("/v1/tasks/{id_}", status_code=204)
def delete_task(id_: str, user=Depends(auth.current_user)):
    _soft_delete("tasks", id_)
    return Response(status_code=204)


# --- subtask (checklist di dalam task)
@api.get("/v1/tasks/{task_id}/subtasks")
def list_subtasks(task_id: str, user=Depends(auth.current_user)):
    _get("tasks", task_id)
    rows = db.get_con().execute(
        "SELECT * FROM subtasks WHERE task_id = ? AND deleted = 0 ORDER BY position, created_at", (task_id,))
    return [_row(r) for r in rows]


@api.post("/v1/tasks/{task_id}/subtasks", status_code=201)
def create_subtask(task_id: str, body: SubtaskIn, user=Depends(auth.current_user)):
    return _insert("subtasks", {**body.model_dump(), "task_id": task_id})


@api.patch("/v1/subtasks/{id_}")
def update_subtask(id_: str, body: SubtaskPatch, user=Depends(auth.current_user)):
    return _update("subtasks", id_, body.model_dump(exclude_unset=True))


@api.delete("/v1/subtasks/{id_}", status_code=204)
def delete_subtask(id_: str, user=Depends(auth.current_user)):
    _soft_delete("subtasks", id_)
    return Response(status_code=204)


# --- blok waktu
@api.get("/v1/blocks")
def list_blocks(
    from_: str = Query(..., alias="from", description="ISO 8601 dengan zona waktu"),
    to: str = Query(..., description="ISO 8601 dengan zona waktu"),
    user=Depends(auth.current_user),
):
    try:
        a, b = int(_parse_dt(from_).timestamp()), int(_parse_dt(to).timestamp())
    except ValueError as e:
        raise HTTPException(422, str(e))
    rows = db.get_con().execute(
        "SELECT * FROM blocks WHERE deleted = 0 AND start_ts < ? AND end_ts > ? ORDER BY start_ts", (b, a)
    )
    return [_row(r) for r in rows]


@api.post("/v1/blocks", status_code=201)
def create_block(body: BlockIn, user=Depends(auth.current_user)):
    data = _block_values(body.model_dump())
    if not data.get("task_id") and not data.get("title"):
        raise HTTPException(422, "blok butuh task_id atau title")
    _check_block_order(data["start_ts"], data["end_ts"])
    res = _insert("blocks", data)
    _sync_estimate_to_block(res)
    return res


@api.patch("/v1/blocks/{id_}")
def update_block(id_: str, body: BlockPatch, user=Depends(auth.current_user)):
    cur = _get("blocks", id_)
    data = _block_values(body.model_dump(exclude_unset=True))
    _check_block_order(data.get("start_ts", cur["start_ts"]), data.get("end_ts", cur["end_ts"]))
    res = _update("blocks", id_, data)
    if res["end_ts"] - res["start_ts"] != cur["end_ts"] - cur["start_ts"]:
        _sync_estimate_to_block(res)
    return res


@api.delete("/v1/blocks/{id_}", status_code=204)
def delete_block(id_: str, user=Depends(auth.current_user)):
    _soft_delete("blocks", id_)
    return Response(status_code=204)


# --- ringkasan satu hari (dipakai layar "Hari ini" dan Claude)
def _tz(offset: str) -> timezone:
    sign = -1 if offset.startswith("-") else 1
    h, m = offset.lstrip("+-").split(":")
    return timezone(sign * timedelta(hours=int(h), minutes=int(m)))


@api.get("/v1/today")
def today(
    date: Date | None = None,
    tz: str = Query("+07:00", pattern=r"^[+-]\d{2}:\d{2}$"),
    user=Depends(auth.current_user),
):
    zone = _tz(tz)
    day = date or datetime.now(zone).date()
    start = datetime(day.year, day.month, day.day, tzinfo=zone)
    a, b = int(start.timestamp()), int((start + timedelta(days=1)).timestamp())
    con = db.get_con()
    blocks = [_row(r) for r in con.execute(
        "SELECT b.*, t.title AS task_title, t.status AS task_status, t.project_id, p.name AS project_name, "
        "p.color AS project_color FROM blocks b "
        "LEFT JOIN tasks t ON t.id = b.task_id LEFT JOIN projects p ON p.id = t.project_id AND p.deleted = 0 "
        "WHERE b.deleted = 0 AND b.start_ts < ? AND b.end_ts > ? ORDER BY b.start_ts", (b, a))]
    due = [_row(r) for r in con.execute(
        "SELECT * FROM tasks WHERE deleted = 0 AND status != 'done' AND due = ? ORDER BY position", (day.isoformat(),))]
    overdue = [_row(r) for r in con.execute(
        "SELECT * FROM tasks WHERE deleted = 0 AND status != 'done' AND due < ? ORDER BY due", (day.isoformat(),))]
    return {"date": day.isoformat(), "tz": tz, "blocks": blocks, "due": due, "overdue": overdue}


# --- pomodoro: satu baris per 🍅 (sesi fokus) yang selesai
class FocusIn(BaseModel):
    id: str | None = Field(None, max_length=64)
    task_id: str | None = None
    start_ts: int = Field(ge=0)
    end_ts: int = Field(ge=0)
    minutes: int = Field(ge=1, le=240)


@api.post("/v1/focus", status_code=201)
def create_focus(body: FocusIn, user=Depends(auth.current_user)):
    if body.end_ts <= body.start_ts:
        raise HTTPException(422, "end_ts harus setelah start_ts")
    if body.id:  # klien bisa mengirim ulang (antrean offline): abaikan kalau sudah ada
        try:
            return _get("focus", body.id)
        except HTTPException:
            pass
    return _insert("focus", body.model_dump())


# --- Daily Life: hidrasi (satuan teguk; ml disimpan per catatan supaya histori tidak berubah)
class HydrationIn(BaseModel):
    id: str | None = Field(None, max_length=64)
    ts: int = Field(ge=0)
    sips: int = Field(1, ge=1, le=50)
    ml_per_sip: int = Field(ge=1, le=500)


@api.post("/v1/hydration", status_code=201)
def create_hydration(body: HydrationIn, user=Depends(auth.current_user)):
    if body.id:  # aman dikirim ulang dari antrean offline
        r = db.get_con().execute("SELECT * FROM hydration WHERE id = ?", (body.id,)).fetchone()
        if r is not None:
            return _row(r)
    return _insert("hydration", body.model_dump())


@api.delete("/v1/hydration/{id_}", status_code=204)
def delete_hydration(id_: str, user=Depends(auth.current_user)):
    r = db.get_con().execute("SELECT deleted FROM hydration WHERE id = ?", (id_,)).fetchone()
    if r is None:
        raise HTTPException(404, "catatan tidak ditemukan")
    if not r["deleted"]:  # undo dua kali tidak error
        _soft_delete("hydration", id_)


# --- Daily Life: tidur (tombol Sleep/Wake + koreksi waktu aktual)
MAX_SLEEP_S = 24 * 3600


def _eff(row: dict) -> tuple[int, int | None]:
    """Waktu tidur & bangun yang dipakai untuk durasi: aktual kalau ada, kalau tidak waktu tombol."""
    s = row["actual_sleep_ts"] if row["actual_sleep_ts"] is not None else row["sleep_ts"]
    w = row["actual_wake_ts"] if row["actual_wake_ts"] is not None else row["wake_ts"]
    return s, w


def _check_sleep(s: int, w: int | None) -> None:
    if w is None:
        return
    if w <= s:
        raise HTTPException(422, "waktu bangun harus setelah waktu tidur")
    if w - s > MAX_SLEEP_S:
        raise HTTPException(422, "sesi tidur lebih dari 24 jam")


def _active_sleep(con) -> dict | None:
    r = con.execute("SELECT * FROM sleep WHERE deleted = 0 AND wake_ts IS NULL ORDER BY sleep_ts DESC LIMIT 1").fetchone()
    return _row(r) if r else None


class SleepStartIn(BaseModel):
    id: str | None = Field(None, max_length=64)
    ts: int | None = Field(None, ge=0)


@api.post("/v1/sleep/start")
def sleep_start(body: SleepStartIn, user=Depends(auth.current_user)):
    """Mulai sesi tidur. Hanya boleh ada satu sesi aktif: kalau sudah ada (mis. ditekan di HP), sesi itu yang dikembalikan."""
    con = db.get_con()
    if body.id:
        r = con.execute("SELECT * FROM sleep WHERE id = ?", (body.id,)).fetchone()
        if r is not None:
            return _row(r)
    active = _active_sleep(con)
    if active:
        return active
    try:
        return _insert("sleep", {"id": body.id, "sleep_ts": body.ts or db.now_ms() // 1000, "source": "button"})
    except sqlite3.IntegrityError:  # perangkat lain menekan Sleep di saat yang sama
        return _active_sleep(db.get_con())


class SleepWakeIn(BaseModel):
    ts: int | None = Field(None, ge=0)


@api.post("/v1/sleep/{id_}/wake")
def sleep_wake(id_: str, body: SleepWakeIn, user=Depends(auth.current_user)):
    row = _get("sleep", id_)
    if row["wake_ts"] is not None:  # sudah diakhiri (mungkin dari perangkat lain)
        return row
    w = body.ts or db.now_ms() // 1000
    s, _ = _eff(row)
    _check_sleep(s, w)
    return _update("sleep", id_, {"wake_ts": w})


class SleepManualIn(BaseModel):
    id: str | None = Field(None, max_length=64)
    sleep_ts: int = Field(ge=0)
    wake_ts: int = Field(ge=0)


@api.post("/v1/sleep", status_code=201)
def sleep_manual(body: SleepManualIn, user=Depends(auth.current_user)):
    """Tambah sesi yang lupa dicatat (tidak lewat tombol)."""
    _check_sleep(body.sleep_ts, body.wake_ts)
    if body.id:
        r = db.get_con().execute("SELECT * FROM sleep WHERE id = ?", (body.id,)).fetchone()
        if r is not None:
            return _row(r)
    return _insert("sleep", {"id": body.id, "sleep_ts": body.sleep_ts, "wake_ts": body.wake_ts,
                             "actual_sleep_ts": body.sleep_ts, "actual_wake_ts": body.wake_ts, "source": "manual"})


class SleepPatch(BaseModel):
    actual_sleep_ts: int | None = Field(None, ge=0)
    actual_wake_ts: int | None = Field(None, ge=0)


@api.patch("/v1/sleep/{id_}")
def sleep_patch(id_: str, body: SleepPatch, user=Depends(auth.current_user)):
    """Koreksi waktu aktual. Kirim null untuk kembali memakai waktu tombol."""
    row = _get("sleep", id_)
    changes = body.model_dump(exclude_unset=True)
    if changes.get("actual_wake_ts") is not None and row["wake_ts"] is None:
        raise HTTPException(422, "sesi masih berjalan: tekan Wake dulu")
    merged = {**row, **changes}
    _check_sleep(*_eff(merged))
    return _update("sleep", id_, changes)


@api.delete("/v1/sleep/{id_}", status_code=204)
def sleep_delete(id_: str, user=Depends(auth.current_user)):
    _soft_delete("sleep", id_)


# --- preferensi pribadi yang ikut sinkron (HP & PC)
PREFS = {"hydration.ml_per_sip": (1, 500, 20), "hydration.target_ml": (100, 10000, 2000)}


class PrefIn(BaseModel):
    value: int


@api.put("/v1/prefs/{key}")
def put_pref(key: str, body: PrefIn, user=Depends(auth.current_user)):
    if key not in PREFS:
        raise HTTPException(404, "pengaturan tidak dikenal")
    lo, hi, _ = PREFS[key]
    if not lo <= body.value <= hi:
        raise HTTPException(422, f"nilai harus {lo}–{hi}")
    with db.tx() as con:
        rev = db.next_rev(con)
        t = db.now_ms()
        con.execute("INSERT INTO prefs (id, value, created_at, updated_at, rev, deleted) VALUES (?, ?, ?, ?, ?, 0) "
                    "ON CONFLICT(id) DO UPDATE SET value = excluded.value, updated_at = excluded.updated_at, rev = excluded.rev, deleted = 0",
                    (key, str(body.value), t, t, rev))
    return _get("prefs", key)


# --- sinkronisasi
@api.get("/v1/sync")
def sync(since: int = Query(0, ge=0), user=Depends(auth.current_user)):
    """Semua perubahan (termasuk yang dihapus, deleted=true) sejak rev tertentu."""
    con = db.get_con()
    out: dict[str, Any] = {"rev": db.current_rev()}
    for table in TABLES:
        out[table] = [_row(r) for r in con.execute(f"SELECT * FROM {table} WHERE rev > ? ORDER BY rev", (since,))]
    return out


# ------------------------------------------------------------------ Tahap 3: MCP + OAuth
from . import oauth  # noqa: E402
from .mcp_server import build_app  # noqa: E402

oauth.ensure_schema()
_MCP_PREFIXES = ("/mcp", "/.well-known/", "/register", "/authorize", "/token", "/revoke", "/oauth/")


class _Router:
    """Satu proses, dua aplikasi: /mcp + OAuth ke server MCP, sisanya ke REST API (HP & PC)."""

    def __init__(self):
        self.mcp_app = build_app()

    async def __call__(self, scope, receive, send):
        if scope["type"] == "lifespan":
            self.mcp_app = build_app()  # session manager MCP hanya bisa dijalankan sekali per instance
            await self.mcp_app(scope, receive, send)
            return
        path = scope.get("path", "")
        target = self.mcp_app if path.startswith(_MCP_PREFIXES) else api
        await target(scope, receive, send)


app = _Router()
