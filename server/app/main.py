"""API Timeloo (dulu Pengingat Telepon).

Jenis data (kontrak lengkap: docs/manage-project.md; aturannya di store.py):
- project   : nama + warna; di layar bernama **Loop**
- plan      : punya target lalu selesai; di layar bernama **Project**. Isinya milestone dan note
- task      : judul, status (todo/doing/done), deadline, estimasi menit
- block     : task (atau judul bebas) yang ditaruh di jam tertentu -> menjadi pengingat telepon di HP

Semua endpoint di bawah /v1 butuh `Authorization: Bearer <token>` dari /v1/auth/login.
"""

import asyncio
import functools
import json
import logging
import os
import re
from contextlib import suppress
from datetime import date as Date, datetime, timedelta, timezone
from enum import Enum
from typing import Annotated, Any, Literal

from fastapi import Depends, FastAPI, HTTPException, Query, Response
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import JSONResponse
from pydantic import BaseModel, Field, field_validator

from . import auth, db, repeat, store, toki, voice
from .store import TABLES, Who, parse_dt as _parse_dt, row as _row

api = FastAPI(title="Timeloo API", version="0.12.0")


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


@api.exception_handler(UnicodeEncodeError)
async def _broken_text(request, exc):
    """Separuh emoji (surrogate tunggal) tidak bisa disimpan. 422, bukan 500: klien mengulang 500 terus dan antreannya macet."""
    return JSONResponse({"detail": "ada huruf atau emoji yang rusak di teksnya"}, status_code=422)

# Aplikasi PC (Tauri) memanggil API dari origin webview-nya sendiri. Login memakai token Bearer,
# bukan cookie, jadi mengizinkan origin ini tidak membuka celah CSRF.
_ORIGINS = ["http://tauri.localhost", "https://tauri.localhost", "tauri://localhost"]
_ORIGINS += [o.strip() for o in os.environ.get("PHONEREM_CORS", "").split(",") if o.strip()]
api.add_middleware(
    CORSMiddleware,
    allow_origins=_ORIGINS,
    allow_methods=["GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"],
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
    plan_id: str | None = None
    milestone_id: str | None = None
    # Menunggu orang lain = chase (tanggal tagih) terisi dan belum selesai
    waiting_for: str | None = Field(None, max_length=200)
    waiting_what: str | None = Field(None, max_length=1000)
    waiting_since: Date | None = None
    chase: Date | None = None
    chase_count: int = Field(0, ge=0, le=1000)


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
    plan_id: str | None = None
    milestone_id: str | None = None
    waiting_for: str | None = Field(None, max_length=200)
    waiting_what: str | None = Field(None, max_length=1000)
    waiting_since: Date | None = None
    chase: Date | None = None
    chase_count: int | None = Field(None, ge=0, le=1000)


def _days(v):
    """[4, 0] -> "0,4"; teks "0,4" juga diterima."""
    if v is None:
        return None
    try:
        d = {int(x) for x in (v.split(",") if isinstance(v, str) else v)}
    except (TypeError, ValueError):
        d = {-1}
    if not d <= set(range(7)):
        raise ValueError("hari berupa angka 0 (Minggu) sampai 6 (Sabtu)")
    return ",".join(map(str, sorted(d))) or None


CLOCK = r"^([01]\d|2[0-3]):[0-5]\d$"
StartDate = Annotated[Date, Field(ge=Date(2000, 1, 1), le=Date(2200, 1, 1))]


class RepeatIn(BaseModel):
    """Aturan task berulang; docs/berulang-kapasitas.md"""
    id: str | None = Field(None, max_length=50)  # id pengulangan = rt-<id>-<tanggal>, tetap <= 64
    task_id: str | None = Field(None, description="task yang ada, dijadikan pengulangan pertama")
    title: str = Field(min_length=1, max_length=300)
    notes: str = Field("", max_length=10_000)
    project_id: str | None = None
    plan_id: str | None = None
    priority: int | None = Field(2, ge=1, le=3)
    complexity: int | None = Field(None, ge=1, le=3)
    kind: Kind = Kind.reminder
    estimate_min: int | None = Field(None, ge=1, le=24 * 60, description="kosong = sesi 60 menit")
    freq: Literal["day", "week", "month"]
    every: int = Field(1, ge=1, le=12)
    days: str | None = Field(None, description="dikirim sebagai daftar angka, 0 = Minggu; hanya freq week")
    month_day: int | None = Field(None, ge=1, le=31)
    time: str | None = Field(None, pattern=CLOCK)
    ring: bool = True
    ring_lead_min: int = Field(10, ge=0, le=24 * 60)
    start_date: StartDate | None = Field(None, description="kosong = hari ini")
    until: Date | None = None
    paused: bool = False

    _d = field_validator("days", mode="before")(_days)


class RepeatPatch(BaseModel):
    title: str | None = Field(None, min_length=1, max_length=300)
    notes: str | None = Field(None, max_length=10_000)
    project_id: str | None = None
    plan_id: str | None = None
    priority: int | None = Field(None, ge=1, le=3)
    complexity: int | None = Field(None, ge=1, le=3)
    kind: Kind | None = None
    estimate_min: int | None = Field(None, ge=1, le=24 * 60)
    freq: Literal["day", "week", "month"] | None = None
    every: int | None = Field(None, ge=1, le=12)
    days: str | None = None
    month_day: int | None = Field(None, ge=1, le=31)
    time: str | None = Field(None, pattern=CLOCK)
    ring: bool | None = None
    ring_lead_min: int | None = Field(None, ge=0, le=24 * 60)
    start_date: StartDate | None = None
    until: Date | None = None
    paused: bool | None = None

    _d = field_validator("days", mode="before")(_days)


class SubtaskIn(BaseModel):
    id: str | None = Field(None, max_length=64)
    title: str = Field(min_length=1, max_length=300)
    done: bool = False
    position: float = 0


class SubtaskPatch(BaseModel):
    title: str | None = Field(None, min_length=1, max_length=300)
    done: bool | None = None
    position: float | None = None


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


class BulkIn(BaseModel):
    blocks: list[BlockIn] = Field(min_length=1, max_length=60)


class MilestoneIn(BaseModel):
    id: str | None = Field(None, max_length=64)
    title: str = Field(min_length=1, max_length=300)
    target: Date | None = None
    estimate_min: int | None = Field(None, ge=0, le=60_000)
    position: float | None = Field(None, description="kosong = paling akhir")


class MilestonePatch(BaseModel):
    title: str | None = Field(None, min_length=1, max_length=300)
    target: Date | None = None
    estimate_min: int | None = Field(None, ge=0, le=60_000)
    position: float | None = None
    done: bool | None = None


class FirstTaskIn(BaseModel):
    """Langkah pertama: task Kerja di milestone pertama; `start` membuat sesinya sekalian."""
    id: str | None = Field(None, max_length=64)
    title: str = Field(min_length=1, max_length=300)
    start: str | None = None
    end: str | None = None
    block_id: str | None = Field(None, max_length=64)

    @field_validator("start", "end")
    @classmethod
    def _iso(cls, v: str | None) -> str | None:
        return None if v is None else _parse_dt(v).isoformat()


class PlanIn(BaseModel):
    id: str | None = Field(None, max_length=64)
    loop_id: str | None = None
    name: str = Field(min_length=1, max_length=200)
    target: Date | None = None
    position: float = 0
    paused_until: Date | None = None
    milestones: list[MilestoneIn] = Field([], max_length=100)
    first_task: FirstTaskIn | None = None


class PlanPatch(BaseModel):
    loop_id: str | None = None
    name: str | None = Field(None, min_length=1, max_length=200)
    target: Date | None = None
    position: float | None = None
    paused_until: Date | None = None
    done: bool | None = None


def _safe_url(v: str | None) -> str | None:
    """Link boleh alamat web atau folder di laptop, tapi bukan yang bisa menjalankan kode saat diklik."""
    # browser membuang spasi dan karakter kontrol di alamat, jadi di sini juga dibuang sebelum diperiksa
    if v and "".join(ch for ch in v if ch > " ").lower().startswith(("javascript:", "data:", "vbscript:")):
        raise ValueError("jenis link ini tidak didukung")
    return v or None


class NoteIn(BaseModel):
    id: str | None = Field(None, max_length=64)
    body: str = Field("", max_length=10_000)
    kind: Literal["note", "decision", "link"] = "note"
    reason: str = Field("", max_length=10_000)
    url: str | None = Field(None, max_length=2000)
    superseded_by: str | None = None

    _url = field_validator("url")(_safe_url)


class NotePatch(BaseModel):
    body: str | None = Field(None, max_length=10_000)
    kind: Literal["note", "decision", "link"] | None = None
    reason: str | None = Field(None, max_length=10_000)
    url: str | None = Field(None, max_length=2000)
    superseded_by: str | None = None

    _url = field_validator("url")(_safe_url)


# ------------------------------------------------------------------ util

Batch = Annotated[str | None, Query(max_length=64, description="id penghapusan dari klien, dipakai untuk memulihkan")]
BaseRev = Annotated[int | None, Query(ge=0, description="rev baris yang terakhir dilihat klien")]


def _who(user: dict | None, base_rev: int | None = None) -> Who:
    return Who(auth._token_hash(user["token"])[:16], user["device"], base_rev) if user else Who(base_rev=base_rev)


def _plain(data: dict) -> dict:
    """Tanggal dan enum jadi teks, siap disimpan."""
    return {k: v.isoformat() if isinstance(v, Date) else v.value if isinstance(v, Enum) else v for k, v in data.items()}


def _get(table: str, id_: str) -> dict:
    return store.get(db.get_con(), table, id_)


def _status(response: Response | None, created: bool) -> None:
    if response is not None and not created:  # kiriman ulang: baris yang sudah ada
        response.status_code = 200


def _insert(table: str, values: dict, response: Response | None = None) -> dict:
    with db.tx() as con:
        res, created = store.insert(con, table, _plain(values))
    _status(response, created)
    return res


def _update(table: str, id_: str, body: BaseModel, user: dict | None, base_rev: int | None) -> dict:
    ch = _plain(body.model_dump(exclude_unset=True))
    repeat.fresh()
    with db.tx() as con:
        done = ch.pop("done", None) if "done_at" in TABLES[table] else None
        if done is not None and done != bool(store.get(con, table, id_)["done_at"]):
            ch["done_at"] = db.now_ms() if done else None
        return store.update(con, table, id_, ch, _who(user, base_rev))


def _delete(table: str, id_: str, batch: str | None, tasks: str = "keep") -> Response:
    repeat.fresh()
    with db.tx() as con:
        store.delete(con, table, id_, batch, tasks)
    return Response(status_code=204)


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
def create_project(body: ProjectIn, response: Response = None, user=Depends(auth.current_user)):
    return _insert("projects", body.model_dump(), response)


@api.patch("/v1/projects/{id_}")
def update_project(id_: str, body: ProjectPatch, base_rev: BaseRev = None, user=Depends(auth.current_user)):
    return _update("projects", id_, body, user, base_rev)


@api.delete("/v1/projects/{id_}", status_code=204)
def delete_project(id_: str, tasks: Literal["keep", "delete"] = "keep", batch: Batch = None, user=Depends(auth.current_user)):
    """keep: task dan Project (plan) di dalamnya tetap ada tanpa Loop. delete: semua isinya ikut terhapus."""
    return _delete("projects", id_, batch, tasks)


# --- plan (di layar: Project)
@api.get("/v1/plans")
def list_plans(include_done: bool = False, user=Depends(auth.current_user)):
    sql = "SELECT * FROM plans WHERE deleted = 0" + ("" if include_done else " AND done_at IS NULL")
    return [_row(r) for r in db.get_con().execute(sql + " ORDER BY position, created_at")]


@api.post("/v1/plans", status_code=201)
def create_plan(body: PlanIn, response: Response = None, user=Depends(auth.current_user)):
    """Project + milestone + langkah pertama dalam satu transaksi. Kiriman ulang membalas isi yang sudah ada."""
    ft = body.first_task
    if ft and ft.end and not ft.start:
        raise HTTPException(422, "jam selesai butuh jam mulai")
    with db.tx() as con:
        plan, created = store.insert(con, "plans", _plain(body.model_dump(exclude={"milestones", "first_task"})))
        if created:
            pid = plan["id"]
            ms = [_new(con, "milestones", {**_plain(m.model_dump()), "plan_id": pid,
                                          "position": i + 1 if m.position is None else m.position})
                  for i, m in enumerate(body.milestones)]
            task = block = None
            if ft:
                task = _new(con, "tasks", {**_plain(TaskIn(id=ft.id, title=ft.title, kind=Kind.work).model_dump()),
                                           "plan_id": pid, "milestone_id": ms[0]["id"] if ms else None})
                if ft.start:
                    end = ft.end or (_parse_dt(ft.start) + timedelta(minutes=60)).isoformat()
                    block = _new(con, "blocks", BlockIn(id=ft.block_id, task_id=task["id"], start=ft.start, end=end).model_dump())
                    task = store.get(con, "tasks", task["id"])
        else:
            ms = [_row(r) for r in con.execute(
                "SELECT * FROM milestones WHERE plan_id = ? AND deleted = 0 ORDER BY position, created_at", (plan["id"],)).fetchall()]
            task = store.find(con, "tasks", ft.id if ft else None)
            r = con.execute("SELECT * FROM blocks WHERE task_id = ? ORDER BY created_at LIMIT 1", (task["id"],)).fetchone() if task else None
            block = _row(r) if r else None
    _status(response, created)
    return {"plan": plan, "milestones": ms, "task": task, "block": block}


def _new(con, table: str, values: dict) -> dict:
    res, created = store.insert(con, table, values)
    if not created:  # id anak milik data lain: jangan diam-diam memakai baris orang
        raise HTTPException(409, "id sudah dipakai")
    return res


@api.patch("/v1/plans/{id_}")
def update_plan(id_: str, body: PlanPatch, base_rev: BaseRev = None, user=Depends(auth.current_user)):
    return _update("plans", id_, body, user, base_rev)


@api.delete("/v1/plans/{id_}", status_code=204)
def delete_plan(id_: str, tasks: Literal["keep", "delete"] = "keep", batch: Batch = None, user=Depends(auth.current_user)):
    """keep: task jadi task lepas di Loop. delete: task ikut terhapus. Milestone dan catatan selalu ikut terhapus."""
    return _delete("plans", id_, batch, tasks)


@api.post("/v1/plans/{plan_id}/milestones", status_code=201)
def create_milestone(plan_id: str, body: MilestoneIn, response: Response = None, user=Depends(auth.current_user)):
    return _insert("milestones", {**body.model_dump(), "plan_id": plan_id}, response)


@api.patch("/v1/milestones/{id_}")
def update_milestone(id_: str, body: MilestonePatch, base_rev: BaseRev = None, user=Depends(auth.current_user)):
    return _update("milestones", id_, body, user, base_rev)


@api.delete("/v1/milestones/{id_}", status_code=204)
def delete_milestone(id_: str, batch: Batch = None, user=Depends(auth.current_user)):
    return _delete("milestones", id_, batch)


@api.post("/v1/plans/{plan_id}/notes", status_code=201)
def create_note(plan_id: str, body: NoteIn, response: Response = None, user=Depends(auth.current_user)):
    return _insert("notes", {**body.model_dump(), "plan_id": plan_id}, response)


@api.patch("/v1/notes/{id_}")
def update_note(id_: str, body: NotePatch, base_rev: BaseRev = None, user=Depends(auth.current_user)):
    return _update("notes", id_, body, user, base_rev)


@api.delete("/v1/notes/{id_}", status_code=204)
def delete_note(id_: str, batch: Batch = None, user=Depends(auth.current_user)):
    return _delete("notes", id_, batch)


# --- task
@api.get("/v1/tasks")
def list_tasks(
    project_id: str | None = None,
    status: Status | None = None,
    include_done: bool = True,
    user=Depends(auth.current_user),
):
    repeat.fresh()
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


@api.post("/v1/tasks", status_code=201)
def create_task(body: TaskIn, response: Response = None, user=Depends(auth.current_user)):
    return _insert("tasks", body.model_dump(), response)


@api.patch("/v1/tasks/{id_}")
def update_task(id_: str, body: TaskPatch, base_rev: BaseRev = None, user=Depends(auth.current_user)):
    return _update("tasks", id_, body, user, base_rev)


@api.delete("/v1/tasks/{id_}", status_code=204)
def delete_task(id_: str, batch: Batch = None, user=Depends(auth.current_user)):
    return _delete("tasks", id_, batch)


# --- task berulang: aturannya; tiap pengulangan muncul sebagai task biasa
@api.get("/v1/repeats")
def list_repeats(user=Depends(auth.current_user)):
    return [_row(r) for r in db.get_con().execute("SELECT * FROM repeats WHERE deleted = 0 ORDER BY created_at")]


@api.post("/v1/repeats", status_code=201)
def create_repeat(body: RepeatIn, response: Response = None, user=Depends(auth.current_user)):
    """Balasan {repeat, tasks, blocks}: aturan + semua pengulangan yang sudah disiapkan."""
    repeat.fresh()
    v = _plain(body.model_dump(exclude={"task_id"}))
    v["start_date"] = v["start_date"] or repeat.today()
    with db.tx() as con:
        res, created = repeat.create(con, v, body.task_id)
    _status(response, created)
    return res


@api.patch("/v1/repeats/{id_}")
def update_repeat(id_: str, body: RepeatPatch, base_rev: BaseRev = None, user=Depends(auth.current_user)):
    """Ini dan berikutnya: pengulangan terbuka mulai hari ini ikut berubah, kecuali yang pernah diubah sendiri."""
    return _update("repeats", id_, body, user, base_rev)


@api.delete("/v1/repeats/{id_}", status_code=204)
def delete_repeat(id_: str, batch: Batch = None, user=Depends(auth.current_user)):
    return _delete("repeats", id_, batch)


# --- subtask (checklist di dalam task)
@api.get("/v1/tasks/{task_id}/subtasks")
def list_subtasks(task_id: str, user=Depends(auth.current_user)):
    _get("tasks", task_id)
    rows = db.get_con().execute(
        "SELECT * FROM subtasks WHERE task_id = ? AND deleted = 0 ORDER BY position, created_at", (task_id,))
    return [_row(r) for r in rows]


@api.post("/v1/tasks/{task_id}/subtasks", status_code=201)
def create_subtask(task_id: str, body: SubtaskIn, response: Response = None, user=Depends(auth.current_user)):
    return _insert("subtasks", {**body.model_dump(), "task_id": task_id}, response)


@api.patch("/v1/subtasks/{id_}")
def update_subtask(id_: str, body: SubtaskPatch, base_rev: BaseRev = None, user=Depends(auth.current_user)):
    return _update("subtasks", id_, body, user, base_rev)


@api.delete("/v1/subtasks/{id_}", status_code=204)
def delete_subtask(id_: str, batch: Batch = None, user=Depends(auth.current_user)):
    return _delete("subtasks", id_, batch)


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
    repeat.fresh()
    rows = db.get_con().execute(
        "SELECT * FROM blocks WHERE deleted = 0 AND start_ts < ? AND end_ts > ? ORDER BY start_ts", (b, a)
    )
    return [_row(r) for r in rows]


@api.post("/v1/blocks", status_code=201)
def create_block(body: BlockIn, response: Response = None, user=Depends(auth.current_user)):
    return _insert("blocks", body.model_dump(), response)


@api.post("/v1/blocks/bulk", status_code=201)
def create_blocks(body: BulkIn, response: Response = None, user=Depends(auth.current_user)):
    """Banyak sesi sekaligus (Cicil): semuanya masuk atau tidak sama sekali."""
    with db.tx() as con:
        res, created = store.insert_blocks(con, [b.model_dump() for b in body.blocks])
    _status(response, created)
    return res


@api.patch("/v1/blocks/{id_}")
def update_block(id_: str, body: BlockPatch, base_rev: BaseRev = None, user=Depends(auth.current_user)):
    return _update("blocks", id_, body, user, base_rev)


@api.delete("/v1/blocks/{id_}", status_code=204)
def delete_block(id_: str, batch: Batch = None, user=Depends(auth.current_user)):
    return _delete("blocks", id_, batch)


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
    repeat.fresh()
    con = db.get_con()
    blocks = [_row(r) for r in con.execute(
        "SELECT b.*, t.title AS task_title, t.status AS task_status, t.project_id, p.name AS project_name, "
        "p.color AS project_color FROM blocks b "
        "LEFT JOIN tasks t ON t.id = b.task_id LEFT JOIN projects p ON p.id = t.project_id AND p.deleted = 0 "
        "WHERE b.deleted = 0 AND b.start_ts < ? AND b.end_ts > ? ORDER BY b.start_ts", (b, a))]
    due = [_row(r) for r in con.execute(
        "SELECT * FROM tasks WHERE deleted = 0 AND status != 'done' AND due = ? ORDER BY position", (day.isoformat(),))]
    overdue = [_row(r) for r in con.execute(
        "SELECT * FROM tasks WHERE deleted = 0 AND status != 'done' AND chase IS NULL AND due < ? ORDER BY due", (day.isoformat(),))]
    chase = [_row(r) for r in con.execute(  # menunggu orang lain dan sudah waktunya ditagih
        "SELECT * FROM tasks WHERE deleted = 0 AND status != 'done' AND chase <= ? ORDER BY chase", (day.isoformat(),))]
    return {"date": day.isoformat(), "tz": tz, "blocks": blocks, "due": due, "overdue": overdue, "chase": chase}


# --- pomodoro: satu baris per 🍅 (sesi fokus) yang selesai
class FocusIn(BaseModel):
    id: str | None = Field(None, max_length=64)
    task_id: str | None = None
    start_ts: int = Field(ge=0)
    end_ts: int = Field(ge=0)
    minutes: int = Field(ge=1, le=240)


@api.post("/v1/focus", status_code=201)
def create_focus(body: FocusIn, response: Response = None, user=Depends(auth.current_user)):
    if body.end_ts <= body.start_ts:
        raise HTTPException(422, "end_ts harus setelah start_ts")
    return _insert("focus", body.model_dump(), response)


# --- Daily Life: hidrasi (satuan teguk; ml disimpan per catatan supaya histori tidak berubah)
class HydrationIn(BaseModel):
    id: str | None = Field(None, max_length=64)
    ts: int = Field(ge=0)
    sips: int = Field(1, ge=1, le=50)
    ml_per_sip: int = Field(ge=1, le=500)


@api.post("/v1/hydration", status_code=201)
def create_hydration(body: HydrationIn, response: Response = None, user=Depends(auth.current_user)):
    return _insert("hydration", body.model_dump(), response)


@api.delete("/v1/hydration/{id_}", status_code=204)
def delete_hydration(id_: str, batch: Batch = None, user=Depends(auth.current_user)):
    return _delete("hydration", id_, batch)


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
    with db.tx() as con:
        known = store.find(con, "sleep", body.id) or _active_sleep(con)
        return known or store.insert(con, "sleep", {"id": body.id, "sleep_ts": body.ts or db.now_ms() // 1000, "source": "button"})[0]


class SleepWakeIn(BaseModel):
    ts: int | None = Field(None, ge=0)


@api.post("/v1/sleep/{id_}/wake")
def sleep_wake(id_: str, body: SleepWakeIn, user=Depends(auth.current_user)):
    with db.tx() as con:
        row = store.get(con, "sleep", id_)
        if row["wake_ts"] is not None:  # sudah diakhiri (mungkin dari perangkat lain)
            return row
        w = body.ts or db.now_ms() // 1000
        _check_sleep(_eff(row)[0], w)
        return store.update(con, "sleep", id_, {"wake_ts": w})


class SleepManualIn(BaseModel):
    id: str | None = Field(None, max_length=64)
    sleep_ts: int = Field(ge=0)
    wake_ts: int = Field(ge=0)


@api.post("/v1/sleep", status_code=201)
def sleep_manual(body: SleepManualIn, response: Response = None, user=Depends(auth.current_user)):
    """Tambah sesi yang lupa dicatat (tidak lewat tombol)."""
    _check_sleep(body.sleep_ts, body.wake_ts)
    return _insert("sleep", {"id": body.id, "sleep_ts": body.sleep_ts, "wake_ts": body.wake_ts,
                             "actual_sleep_ts": body.sleep_ts, "actual_wake_ts": body.wake_ts, "source": "manual"}, response)


class SleepPatch(BaseModel):
    actual_sleep_ts: int | None = Field(None, ge=0)
    actual_wake_ts: int | None = Field(None, ge=0)


@api.patch("/v1/sleep/{id_}")
def sleep_patch(id_: str, body: SleepPatch, base_rev: BaseRev = None, user=Depends(auth.current_user)):
    """Koreksi waktu aktual. Kirim null untuk kembali memakai waktu tombol."""
    changes = body.model_dump(exclude_unset=True)
    with db.tx() as con:
        row = store.get(con, "sleep", id_)
        if changes.get("actual_wake_ts") is not None and row["wake_ts"] is None:
            raise HTTPException(422, "sesi masih berjalan: tekan Wake dulu")
        _check_sleep(*_eff({**row, **changes}))
        return store.update(con, "sleep", id_, changes, _who(user, base_rev))


@api.delete("/v1/sleep/{id_}", status_code=204)
def sleep_delete(id_: str, batch: Batch = None, user=Depends(auth.current_user)):
    return _delete("sleep", id_, batch)


# --- preferensi pribadi yang ikut sinkron (HP & PC)
PREFS = {"hydration.ml_per_sip": (1, 500), "hydration.target_ml": (100, 10000),
         "cicil.len": (30, 480), "cicil.weekday_start": (0, 1410), "cicil.weekend_start": (0, 1410),
         "cap.weekday": (0, 1440), "cap.weekend": (0, 1440)}  # kapasitas harian (menit, 0 = tanpa batas); jam = menit sejak 00.00


class PrefIn(BaseModel):
    value: int | str


@api.put("/v1/prefs/{key}")
def put_pref(key: str, body: PrefIn, user=Depends(auth.current_user)):
    if key == "cicil.days":  # 0 = Minggu
        days = str(body.value).replace(" ", "").split(",")
        if not all(d in tuple("0123456") for d in days):
            raise HTTPException(422, "hari berupa angka 0 (Minggu) sampai 6 (Sabtu), dipisah koma")
        value = ",".join(sorted(set(days)))
    elif key == "voice.terms":  # istilah yang sering disebut, dipisah koma
        value = " ".join(str(body.value).replace("\x00", "").split())
        if len(value) > 600:
            raise HTTPException(422, "paling banyak 600 huruf")
    elif m := re.fullmatch(r"ai\.(rules|loop|read)(?:\.([\w-]{1,64}))?", key):  # aturan pribadi, keterangan dan izin baca per Loop
        value, most = str(body.value).replace("\x00", "").strip(), {"rules": 2000, "loop": 300, "read": 1}[m[1]]
        if (m[1] == "rules") == bool(m[2]):
            raise HTTPException(404, "pengaturan tidak dikenal")
        if len(value) > most or m[1] == "read" and value not in ("0", "1"):
            raise HTTPException(422, "nilai harus 0 atau 1" if m[1] == "read" else f"paling banyak {most} huruf")
    elif key in PREFS:
        lo, hi = PREFS[key]
        try:
            value = str(int(body.value))
        except ValueError:
            raise HTTPException(422, "nilai harus angka") from None
        if not lo <= int(value) <= hi:
            raise HTTPException(422, f"nilai harus {lo}–{hi}")
    else:
        raise HTTPException(404, "pengaturan tidak dikenal")
    with db.tx() as con:
        rev = db.next_rev(con)
        t = db.now_ms()
        con.execute("INSERT INTO prefs (id, value, created_at, updated_at, rev, deleted) VALUES (?, ?, ?, ?, ?, 0) "
                    "ON CONFLICT(id) DO UPDATE SET value = excluded.value, updated_at = excluded.updated_at, rev = excluded.rev, deleted = 0, del_batch = NULL",
                    (key, value, t, t, rev))
    return _get("prefs", key)


# --- sinkronisasi
@api.get("/v1/sync")
def sync(since: int = Query(0, ge=0), user=Depends(auth.current_user)):
    """Semua perubahan (termasuk yang dihapus, deleted=true) sejak rev tertentu.
    epoch berganti setelah pemulihan cadangan: klien membuang salinannya lalu mengambil ulang dari since=0."""
    repeat.fresh()
    with db.read() as con:
        out: dict[str, Any] = {"rev": db.current_rev(), "epoch": db.epoch(con)}
        for table in TABLES:
            out[table] = [_row(r) for r in con.execute(f"SELECT * FROM {table} WHERE rev > ? ORDER BY rev", (since,))]
    return out


# --- tempat sampah & versi lain
@api.get("/v1/trash")
def list_trash(user=Depends(auth.current_user)):
    """kind memakai nama tabel: project (Loop), plan (Project), milestone, task, note, block (sesi), subtask."""
    with db.read() as con:
        return store.trash(con)


@api.post("/v1/trash/{batch}/restore")
def restore_trash(batch: str, user=Depends(auth.current_user)):
    with db.tx() as con:
        return {"restored": store.restore(con, batch)}


@api.get("/v1/conflicts")
def list_conflicts(user=Depends(auth.current_user)):
    """fields = nilai yang tertimpa, current = nilai sekarang, device = perangkat yang menulis nilai yang tertimpa."""
    with db.read() as con:
        return store.conflicts(con)


@api.post("/v1/conflicts/{id_}/restore")
def restore_conflict(id_: str, user=Depends(auth.current_user)):
    with db.tx() as con:
        return {"restored": store.restore_conflict(con, id_, _who(user))}


# --- cadangan
BACKUP_STATUS = {"last_local": None, "last_offsite": None, "last_restore_test": None, "restore_ok": None,
                 "offsite_configured": False, "error": None}


def _data_file(name: str) -> str:
    return os.path.join(os.path.dirname(os.path.abspath(db.DB_PATH)), name)


class VoiceIn(BaseModel):
    text: str = Field(max_length=200_000)


@api.get("/v1/voice/status")
def voice_status(user=Depends(auth.current_user)):
    return voice.status()


class SoundIn(BaseModel):
    audio: str = Field(max_length=1_400_000)  # base64 dari 30 detik
    before: str = Field("", max_length=2_000)


@api.post("/v1/voice/hear")
def voice_hear(body: SoundIn, user=Depends(auth.current_user)):
    """Satu potongan suara (PCM 16 kHz mono 16-bit, base64) -> teks. Tidak menyimpan apa pun. docs/suara.md"""
    return {"text": voice.hear(body.audio, body.before)}


class ChatIn(BaseModel):
    text: str = Field(max_length=200_000)
    state: dict | None = Field(None, description="dari balasan sebelumnya, dikirim balik apa adanya")


@api.post("/v1/voice/chat")
def voice_chat(body: ChatIn, user=Depends(auth.current_user)):
    """Satu giliran ngobrol dengan Toki -> balasan dan usulan. Tidak menyimpan apa pun. docs/toki.md"""
    return toki.chat(body.text, body.state)


@api.post("/v1/voice/parse")
def voice_parse(body: VoiceIn, user=Depends(auth.current_user)):
    """Teks ucapan -> usulan task untuk dicek pengguna. Tidak menyimpan apa pun. docs/suara.md"""
    return voice.parse(body.text)


@api.get("/v1/backup/status")
def backup_status(user=Depends(auth.current_user)):
    try:
        with open(os.environ.get("PHONEREM_BACKUP_STATUS") or _data_file("backup-status.json"), encoding="utf-8") as f:
            data = dict(json.load(f))
    except FileNotFoundError:
        return BACKUP_STATUS
    except (OSError, ValueError, TypeError):
        return {**BACKUP_STATUS, "error": "berkas status cadangan tidak terbaca"}
    return {k: data.get(k, v) for k, v in BACKUP_STATUS.items()}


@api.post("/v1/backup/run", status_code=202)
def backup_run(user=Depends(auth.current_user)):
    """Menaruh berkas penanda; systemd path unit yang menjalankan cadangannya."""
    with open(_data_file("backup-request"), "w", encoding="utf-8") as f:
        f.write(str(db.now_ms() // 1000))
    return {"requested": True}


@api.get("/v1/export")
def export(user=Depends(auth.current_user)):
    """Semua data pengguna, termasuk isi tempat sampah (deleted=true). Tanpa akun, token, dan OAuth."""
    with db.read() as con:
        out: dict[str, Any] = {"app": "Timeloo", "version": api.version, "exported_at": db.now_ms(), "rev": db.current_rev()}
        for table in (*TABLES, "trash_links", "conflicts"):
            out[table] = [_row(r) for r in con.execute(f"SELECT * FROM {table}")]
    name = f"timeloo-{datetime.now(store.WIB):%Y-%m-%d}.json"
    return JSONResponse(out, headers={"Content-Disposition": f'attachment; filename="{name}"'})


# ------------------------------------------------------------------ Tahap 3: MCP + OAuth
from . import oauth  # noqa: E402
from .mcp_server import build_app  # noqa: E402

oauth.ensure_schema()
_MCP_PREFIXES = ("/mcp", "/.well-known/", "/register", "/authorize", "/token", "/revoke", "/oauth/")


async def _purge_daily() -> None:
    """Siapkan task berulang dan kosongkan isi tempat sampah yang lewat 30 hari: saat server mulai, lalu sekali sehari."""
    while True:
        for job in (functools.partial(repeat.fresh, True), store.purge):
            try:
                await asyncio.to_thread(job)
            except Exception:  # jangan sampai server ikut mati
                logging.getLogger("uvicorn.error").exception("tugas harian gagal")
        await asyncio.sleep(86400)


class _Router:
    """Satu proses, dua aplikasi: /mcp + OAuth ke server MCP, sisanya ke REST API (HP & PC)."""

    def __init__(self):
        self.mcp_app = build_app()

    async def __call__(self, scope, receive, send):
        if scope["type"] == "lifespan":
            self.mcp_app = build_app()  # session manager MCP hanya bisa dijalankan sekali per instance
            job = asyncio.create_task(_purge_daily())
            try:
                await self.mcp_app(scope, receive, send)
            finally:
                job.cancel()
                with suppress(asyncio.CancelledError):
                    await job
            return
        path = scope.get("path", "")
        target = self.mcp_app if path.startswith(_MCP_PREFIXES) else api
        await target(scope, receive, send)


app = _Router()
