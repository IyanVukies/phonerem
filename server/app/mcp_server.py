"""Server MCP Timeloo (Tahap 3): Claude bisa membaca dan mengatur task serta jadwal.

- Endpoint: POST/GET {PUBLIC_URL}/mcp (Streamable HTTP), dilindungi OAuth (lihat oauth.py).
- Tool memanggil fungsi API yang sama dengan aplikasi HP/PC, jadi aturan, validasi, sinkronisasi
  (rev), dan durasi dua arah tetap satu sumber. Klasifikasi prioritas memakai app/priority.py,
  kondisi Project dan cicil memakai app/plan.py.
- Istilah mengikuti layar: Loop = tabel `projects`, Project = tabel `plans`.
- Sengaja TIDAK ada tool hapus: Claude hanya membuat, mengubah, menandai selesai, dan menjadwalkan.
"""

import functools
from datetime import date, datetime, timedelta, timezone
from typing import Annotated, Any, Literal

from fastapi import HTTPException
from pydantic import BaseModel, Field

from mcp.server import MCPServer
from mcp.server.auth.settings import AuthSettings, ClientRegistrationOptions, RevocationOptions
from mcp.server.mcpserver.exceptions import ToolError
from mcp.server.transport_security import TransportSecuritySettings
from mcp.types import ToolAnnotations

from . import db, plan as L, repeat as R, store
from . import priority as P
from .oauth import PUBLIC_URL, SCOPE, login_page, logo, provider, wordmark
from .overview import Overview

TZ = timezone(timedelta(hours=7))  # Asia/Jakarta
READ = ToolAnnotations(readOnlyHint=True, openWorldHint=False)
WRITE = ToolAnnotations(readOnlyHint=False, destructiveHint=False, idempotentHint=False, openWorldHint=False)

IMP_IN = {"tinggi": 1, "high": 1, "normal": 2, "sedang": 2, "rendah": 3, "low": 3}
CPX_IN = {"ringan": 1, "easy": 1, "low": 1, "sedang": 2, "medium": 2, "berat": 3, "hard": 3, "high": 3}
STATUS_IN = {"belum": "todo", "todo": "todo", "jalan": "doing", "sedang jalan": "doing", "doing": "doing",
             "selesai": "done", "done": "done"}
KIND_IN = {"pengingat": "reminder", "kerja": "work"}
KIND_OUT = {"reminder": "Pengingat", "work": "Kerja"}
STATUS_OUT = {"todo": "Belum", "doing": "Sedang jalan", "done": "Selesai"}

mcp = MCPServer(
    name="Timeloo",
    title="Timeloo — task & jadwal pribadi",
    instructions=(
        "Timeloo (dulu bernama Pengingat) adalah aplikasi task & jadwal pribadi Tegar (HP Android + PC Windows, satu server). "
        "Zona waktu Asia/Jakarta (+07:00). Bahasa pengguna: Indonesia. "
        "Sesi kerja (jadwal) akan BERDERING seperti telepon di HP & PC sebelum mulai, jadi konfirmasikan "
        "tanggal & jam sebelum menjadwalkan bila permintaan pengguna ambigu. "
        "Susunan: Loop (Kuliah, Lab, OnG, Tesis: jalan terus) berisi Project (punya target, lalu selesai); Project berisi "
        "milestone; task bisa milik milestone, milik Project, atau lepas di Loop. Kalau pengguna menyebut Kuliah/Lab/OnG/Tesis, itu Loop. "
        "Status Project: aman, cek (perlu dicek), macet (7 hari tanpa langkah berikutnya), tunggu (semua task menunggu orang lain), jeda. "
        "Langkah berikutnya = sesi terjadwal terdekat; Project yang sehat selalu punya satu. "
        "Task Menunggu = menunggu orang lain sampai tanggal tagih; tidak dianggap telat. Timeloo tidak pernah mengirim pesan tagihan sendiri. "
        "Mencicil milestone: `usul_cicil` dulu (tidak menyimpan apa pun), tunjukkan ke pengguna, baru `pasang_cicil` setelah disetujui. "
        "Milestone yang mundur tidak menggeser yang lain: tawarkan ke pengguna, target Project jangan diubah sendiri. "
        "Kepentingan: Tinggi/Normal/Rendah (default Normal). Complexity = tingkat kesulitan (Ringan/Sedang/Berat), "
        "bukan durasi. Jenis task: Pengingat (default: acara, meeting, ujian, urusan) atau Kerja (duduk mengerjakan; "
        "alarmnya punya tombol mulai fokus). Durasi (menit) = panjang tiap sesi. Deadline berbeda dengan jadwal. "
        "Task berulang (olahraga, kelas, laporan bulanan): `buat_berulang` membuat aturannya; tiap pengulangan jadi task biasa untuk dua minggu "
        "ke depan, dan daftar hanya menampilkan yang sekarang. Yang terlewat tidak menumpuk: diganti begitu tanggal berikutnya tiba. "
        "Selesai, geser, atau `ubah_task` hanya mengubah satu pengulangan itu; `ubah_berulang` mengubah aturannya dan yang berikutnya, "
        "termasuk jeda dan lanjut. Kapasitas harian = batas jam sesi per hari: `usul_cicil` menghindari hari penuh, sedangkan `jadwalkan` dan "
        "`geser_jadwal` tetap menyimpan tapi membalas `peringatan`; sampaikan ke pengguna dan tawarkan hari lain. "
        "Tidak ada tool hapus: menghapus (dan memulihkan dari Tempat sampah, 30 hari) hanya dilakukan pengguna di aplikasi."
    ),
    version="0.12.0",
    website_url=PUBLIC_URL,
    auth_server_provider=provider,
    auth=AuthSettings(
        issuer_url=PUBLIC_URL,
        resource_server_url=f"{PUBLIC_URL}/mcp",
        validate_token_resource=False,
        required_scopes=[SCOPE],
        client_registration_options=ClientRegistrationOptions(enabled=True, valid_scopes=[SCOPE], default_scopes=[SCOPE]),
        revocation_options=RevocationOptions(enabled=True),
    ),
)
mcp.custom_route("/oauth/login", methods=["GET", "POST"])(login_page)
mcp.custom_route("/oauth/logo.svg", methods=["GET"])(logo)
mcp.custom_route("/oauth/wordmark.svg", methods=["GET"])(wordmark)


async def _prm_root(request):
    """Alias metadata resource di root, untuk klien yang tidak memakai path /mcp."""
    from starlette.responses import JSONResponse
    return JSONResponse({"resource": f"{PUBLIC_URL}/mcp", "authorization_servers": [PUBLIC_URL],
                         "scopes_supported": [SCOPE], "bearer_methods_supported": ["header"]})


mcp.custom_route("/.well-known/oauth-protected-resource", methods=["GET"])(_prm_root)


# ------------------------------------------------------------------ helper
def _tool(**meta):
    """Seperti mcp.tool, tapi pesan kesalahan yang disengaja (ValueError, HTTPException) sampai ke Claude;
    tanpa ini SDK menggantinya dengan "Error executing tool"."""
    def deco(fn):
        @functools.wraps(fn)
        def run(*a, **k):
            try:
                return fn(*a, **k)
            except HTTPException as e:
                raise ToolError(str(e.detail)) from e
            except ValueError as e:
                raise ToolError(str(e)) from e
        mcp.tool(**meta)(run)
        return fn
    return deco


def _api():
    from . import main  # impor terlambat: main mengimpor modul ini di bagian akhir
    return main


def _call(fn, *a, **k):
    try:
        return fn(*a, user=None, **k)
    except HTTPException as e:
        raise ValueError(str(e.detail)) from None


def _now() -> datetime:
    return datetime.now(TZ)


def _all_blocks() -> list[dict]:
    R.fresh()
    return [dict(r) for r in db.get_con().execute("SELECT * FROM blocks WHERE deleted = 0")]


def _projects() -> dict[str, dict]:
    """Termasuk yang diarsipkan, supaya nama project di riwayat tetap terbaca."""
    return {p["id"]: p for p in _call(_api().list_projects, include_archived=True)}


def _pick(rows: list[dict], q: str, label: str) -> str:
    """Cari berdasarkan id, nama persis, lalu potongan nama."""
    if any(r["id"] == q for r in rows):
        return q
    rows = [r for r in rows if not r.get("archived")]
    name = lambda r: r.get("name") or r.get("title") or ""  # noqa: E731
    k = q.strip().lower()
    hits = [r for r in rows if name(r).lower() == k] or [r for r in rows if k in name(r).lower()]
    if len(hits) == 1:
        return hits[0]["id"]
    names = ", ".join(name(r) for r in rows) or "(belum ada)"
    raise ValueError(f"{label} '{q}' {'ambigu' if hits else 'tidak ditemukan'}. {label} yang ada: {names}")


def _loop_id(q: str) -> str:
    return _pick(list(_projects().values()), q, "Loop")


def _plans(done: bool = True) -> list[dict]:
    """Yang belum selesai dulu, supaya nama yang sama tidak ambigu dengan project lama."""
    return _call(_api().list_plans, include_done=done)


def _plan_id(q: str) -> str:
    rows = _plans()
    if any(r["id"] == q for r in rows):
        return q
    active = [r for r in rows if not r["done_at"]]
    try:
        return _pick(active, q, "Project")
    except ValueError:
        done = [r for r in rows if r["done_at"] and r["name"].lower() == q.strip().lower()]
        if len(done) == 1:
            return done[0]["id"]
        raise


def _place(loop: str | None, project: str | None) -> tuple[str | None, str | None]:
    """(loop_id, plan_id). Nama Loop yang dikirim lewat `project` (istilah lama) tetap diterima."""
    if project and not loop:
        try:
            return None, _plan_id(project)
        except ValueError as e:
            try:
                return _loop_id(project), None
            except ValueError:
                raise e from None
    return _loop_id(loop) if loop else None, _plan_id(project) if project else None


def _milestone_id(q: str, plan_id: str | None) -> str:
    rows = [dict(r) for r in db.get_con().execute("SELECT * FROM milestones WHERE deleted = 0 ORDER BY position, created_at")]
    if any(r["id"] == q for r in rows):
        return q
    if not plan_id:
        raise ValueError("Sebutkan project-nya, atau pakai id milestone")
    return _pick([r for r in rows if r["plan_id"] == plan_id], q, "Milestone")


def _parse_when(s: str) -> datetime:
    """Terima ISO dengan/tanpa zona ('2026-12-15T09:30', '2026-12-15 09:30', '...+07:00')."""
    s = s.strip().replace(" ", "T")
    try:
        d = datetime.fromisoformat(s)
    except ValueError:
        raise ValueError("Format waktu: YYYY-MM-DDTHH:MM, mis. 2026-12-15T09:30 (zona +07:00)") from None
    return d if d.tzinfo else d.replace(tzinfo=TZ)


def _fmt(ts: int) -> str:
    d = datetime.fromtimestamp(ts, TZ)
    hari = ["Sen", "Sel", "Rab", "Kam", "Jum", "Sab", "Min"][d.weekday()]
    return f"{hari} {d.day:02d}/{d.month:02d} {d.strftime('%H.%M')}"


def _focus_stats() -> dict[str, tuple[int, int]]:
    rows = db.get_con().execute(
        "SELECT task_id, COUNT(*) n, SUM(minutes) m FROM focus WHERE deleted = 0 AND task_id IS NOT NULL GROUP BY task_id")
    return {r["task_id"]: (r["n"], r["m"] or 0) for r in rows}


def _home(t: dict, projects: dict) -> dict:
    """Loop, Project, dan milestone tempat task berada (Project & milestone hanya kalau ada)."""
    con, v = db.get_con(), {"loop": (projects.get(t.get("project_id") or "") or {}).get("name")}
    if t.get("plan_id"):
        v["project"] = (store.find(con, "plans", t["plan_id"]) or {}).get("name")
    if t.get("milestone_id"):
        v["milestone"] = (store.find(con, "milestones", t["milestone_id"]) or {}).get("title")
    return v


def _task_view(t: dict, blocks: list[dict], projects: dict, now: datetime, focus: dict | None = None) -> dict:
    up = sorted((b for b in blocks if b.get("task_id") == t["id"] and b["end_ts"] > now.timestamp()), key=lambda b: b["start_ts"])
    waiting = bool(t.get("chase")) and t["status"] != "done"
    v = {
        "id": t["id"], "judul": t["title"], **_home(t, projects),
        "status": STATUS_OUT.get(t["status"], t["status"]),
        "kepentingan": P.IMPORTANCE[P.importance(t)],
        "complexity": P.COMPLEXITY.get(t.get("complexity")) if t.get("complexity") else None,
        "jenis": KIND_OUT.get(t.get("kind"), "Pengingat"),
        "deadline": t.get("due"), "durasi_menit": t.get("estimate_min"),
    }
    if t.get("repeat_id"):
        rep = store.find(db.get_con(), "repeats", t["repeat_id"])
        if rep and not rep["deleted"]:
            v["berulang"] = {"berulang_id": rep["id"], "aturan": R.label(rep), "tanggal": t["repeat_date"]}
    if t.get("subtasks_total"):
        v["subtask"] = f"{t.get('subtasks_done', 0)}/{t['subtasks_total']}"
    if up:
        v["sesi_berikutnya"] = f"{_fmt(up[0]['start_ts'])}–{datetime.fromtimestamp(up[0]['end_ts'], TZ).strftime('%H.%M')}"
    if waiting:
        v["menunggu"] = {"siapa": t.get("waiting_for"), "apa": t.get("waiting_what"), "sejak": t.get("waiting_since"),
                         "tagih": t["chase"], "sudah_ditagih": t.get("chase_count") or 0}
    elif t["status"] != "done":
        v["eisenhower"] = P.EIS_TITLES[P.eis_quadrant(t, blocks, now)]
        v["impact_complexity"] = P.IC_TITLES[P.ic_quadrant(t)]
        dt = P.due_text(t, blocks, now)
        if dt:
            v["keterangan_deadline"] = dt
    n, m = (focus if focus is not None else _focus_stats()).get(t["id"], (0, 0))
    if n:
        v["pomodoro"] = f"{n}🍅 · {m} mnt fokus"
    if t.get("notes"):
        v["catatan"] = t["notes"]
    return v


def _tasks_raw(project_id: str | None = None, include_done: bool = False) -> list[dict]:
    return _call(_api().list_tasks, project_id=project_id, status=None, include_done=include_done)


def _tasks_shown(project_id: str | None = None, include_done: bool = False) -> list[dict]:
    """Untuk daftar dan hitungan: dari tiap task berulang cukup pengulangan yang sekarang."""
    return R.visible(_tasks_raw(project_id, include_done), R.today())


def _view_by_id(task_id: str) -> dict:
    t = next((x for x in _tasks_raw(include_done=True) if x["id"] == task_id), None)
    if t is None:
        raise ValueError("Task tidak ditemukan")
    return _task_view(t, _all_blocks(), _projects(), _now())


def _session_view(b: dict, tasks: dict, projects: dict) -> dict:
    t = tasks.get(b.get("task_id") or "")
    return {"sesi_id": b["id"], "task_id": b.get("task_id"), "judul": (t or {}).get("title") or b.get("title"),
            **_home(t or {}, projects), "mulai": _fmt(b["start_ts"]),
            "selesai": datetime.fromtimestamp(b["end_ts"], TZ).strftime("%H.%M"),
            "dering": f"{b['ring_lead_min']} menit sebelum" if b.get("ring") else "tanpa dering"}


# ------------------------------------------------------------------ tool baca
@_tool(annotations=READ, description="Ringkasan hari ini (atau tanggal tertentu): sesi kerja terjadwal, deadline hari itu, task yang lewat deadline, dan yang perlu ditagih.")
def hari_ini(tanggal: Annotated[str | None, Field(description="YYYY-MM-DD; kosong = hari ini")] = None) -> dict:
    day = date.fromisoformat(tanggal) if tanggal else _now().date()
    r = _call(_api().today, date=day, tz="+07:00")
    projects, now = _projects(), _now()
    tasks = {t["id"]: t for t in _tasks_raw(include_done=True)}
    blocks = _all_blocks()
    return {
        "tanggal": r["date"],
        "sesi": [_session_view(b, tasks, projects) for b in r["blocks"]],
        "deadline_hari_ini": [_task_view(tasks.get(t["id"], t), blocks, projects, now) for t in r["due"]],
        "lewat_deadline": [_task_view(tasks.get(t["id"], t), blocks, projects, now) for t in r["overdue"]],
        "perlu_ditagih": [_task_view(tasks.get(t["id"], t), blocks, projects, now) for t in r["chase"]],
    }


@_tool(annotations=READ, description="Daftar Loop (bidang yang jalan terus: Kuliah, Lab, OnG, Tesis) beserta jumlah task dan Project yang aktif.")
def daftar_loop() -> list[dict]:
    tasks, plans = _tasks_shown(), _plans(done=False)
    return [{"id": p["id"], "nama": p["name"], "task_aktif": sum(1 for t in tasks if t.get("project_id") == p["id"]),
             "project_aktif": sum(1 for x in plans if x["loop_id"] == p["id"])}
            for p in _projects().values() if not p["archived"]]


def _dur(minutes: int) -> str:
    h, m = divmod(int(minutes), 60)
    return " ".join(x for x in (f"{h} jam" if h else "", f"{m} menit" if m or not h else "") if x)


def _reason(o: Overview, r: dict) -> str:
    if r["code"] == "stuck":
        return f"Sudah {r['days']} hari tanpa langkah berikutnya"
    if r["code"] == "no_reply":
        t = o.tasks[r["task_id"]]
        return f"“{t['title']}” sudah {r['count']} kali ditagih{' ke ' + t['waiting_for'] if t['waiting_for'] else ''}, belum ada balasan"
    m = o.milestones[r["milestone_id"]]
    if r["code"] == "late":
        return f"Milestone “{m['title']}” lewat target {r['days']} hari"
    return f"Milestone “{m['title']}” kurang {_dur(r['short_min'])}: slot sampai {m['target']} tidak cukup"


def _plan_view(o: Overview, p: dict, h: dict) -> dict:
    ms = [m for m in o.milestones.values() if m["plan_id"] == p["id"]]
    current = next((m for m in ms if not m["done_at"]), None)
    nxt, v = h["next"], {"id": p["id"], "nama": p["name"], "loop": (o.loops.get(p["loop_id"] or "") or {}).get("name"), "status": h["state"]}
    if h["reasons"]:
        v["alasan"] = [_reason(o, r) for r in h["reasons"]]
    v["langkah_berikutnya"] = {"task_id": nxt["task_id"], "judul": o.tasks[nxt["task_id"]]["title"], "mulai": _fmt(nxt["start_ts"])} if nxt else None
    v["target"] = p["target"]
    if p["target"] and not p["done_at"]:
        v["sisa_hari"] = L.days_between(o.today, p["target"])
    if h["state"] == "jeda":
        v["jeda_sampai"] = p["paused_until"]
    if ms:
        v["milestone_selesai"] = f"{sum(1 for m in ms if m['done_at'])}/{len(ms)}"
        v["milestone_berjalan"] = current["title"] if current else None
    return v


def _milestone_view(o: Overview, m: dict, w: dict) -> dict:
    v = {"id": m["id"], "judul": m["title"], "target": m["target"], "selesai": bool(m["done_at"])}
    if m["estimate_min"]:
        v["jam"] = {"estimasi": round(m["estimate_min"] / 60, 1), "sudah": round(w["progress_min"] / 60, 1),
                    "terjadwal": round(w["scheduled_min"] / 60, 1), "belum_terjadwal": round(w["unscheduled_min"] / 60, 1)}
    if w.get("short_min"):
        v["kurang"] = _dur(w["short_min"])
    return v


@_tool(annotations=READ, description=(
    "Daftar Project (punya target, lalu selesai) dengan status aman/cek/macet/tunggu/jeda, alasannya, langkah berikutnya, dan target."))
def daftar_project(
    loop: Annotated[str | None, Field(description="nama/id Loop; kosong = semua")] = None,
    termasuk_selesai: bool = False,
) -> list[dict]:
    lid, o = _loop_id(loop) if loop else None, Overview(_now())
    return [_plan_view(o, p, o.health(p["id"])) for p in o.plans.values()
            if (termasuk_selesai or not p["done_at"]) and (not lid or p["loop_id"] == lid)]


@_tool(annotations=READ, description=(
    "Detail satu Project: milestone dengan jam kerja (estimasi/sudah/terjadwal/belum terjadwal), task terbuka, yang menunggu orang lain, dan catatan."))
def detail_project(project: Annotated[str, Field(description="nama/id Project")]) -> dict:
    pid, now = _plan_id(project), _now()
    o = Overview(now)
    h = o.health(pid)
    tasks, _, ms = o.of_plan(pid)
    projects, focus = _projects(), _focus_stats()
    views = {t["id"]: _task_view(t, o.blocks, projects, now, focus) for t in R.visible(tasks, o.today) if t["status"] != "done"}
    v = _plan_view(o, o.plans[pid], h)
    v["milestones"] = [_milestone_view(o, m, h["work"][m["id"]]) for m in ms]
    v["task_terbuka"] = [x for x in views.values() if "menunggu" not in x]
    v["menunggu"] = [x for x in views.values() if "menunggu" in x]
    v["task_selesai"] = sum(1 for t in tasks if t["status"] == "done")
    v["catatan"] = [_note_view(n) for n in o.notes if n["plan_id"] == pid]
    return v


@_tool(annotations=READ, description="Tinjauan: hanya Project yang macet atau perlu dicek, dengan alasannya. Kosong = semuanya baik-baik saja.")
def tinjau_project() -> list[dict]:
    o = Overview(_now())
    rows = [(p, o.health(p["id"])) for p in o.plans.values() if not p["done_at"]]
    rows = [(p, h) for p, h in rows if h["state"] in ("macet", "cek")]
    return [_plan_view(o, p, h) for p, h in sorted(rows, key=lambda x: x[1]["state"] != "macet")]


@_tool(annotations=READ, description="Daftar task, bisa difilter Loop, Project, status, atau kata kunci. Default tanpa task Selesai.")
def daftar_task(
    loop: Annotated[str | None, Field(description="nama/id Loop")] = None,
    project: Annotated[str | None, Field(description="nama/id Project")] = None,
    status: Annotated[Literal["belum", "jalan", "selesai"] | None, Field(description="filter status")] = None,
    cari: Annotated[str | None, Field(description="kata kunci di judul/catatan")] = None,
    termasuk_selesai: bool = False,
) -> list[dict]:
    lid, pid = _place(loop, project)
    rows = [t for t in _tasks_shown(lid, include_done=termasuk_selesai or status == "selesai") if not pid or t["plan_id"] == pid]
    if status:
        rows = [t for t in rows if t["status"] == STATUS_IN[status]]
    if cari:
        q = cari.lower()
        rows = [t for t in rows if q in t["title"].lower() or q in (t.get("notes") or "").lower()]
    projects, blocks, now = _projects(), _all_blocks(), _now()
    return [_task_view(t, blocks, projects, now) for t in rows]


@_tool(annotations=READ, description="Detail satu task: atribut, subtask, dan semua sesi kerja yang belum lewat.")
def detail_task(task_id: str) -> dict:
    t = next((x for x in _tasks_raw(include_done=True) if x["id"] == task_id), None)
    if t is None:
        raise ValueError("Task tidak ditemukan")
    projects, blocks, now = _projects(), _all_blocks(), _now()
    v = _task_view(t, blocks, projects, now)
    v["subtasks"] = [{"id": s["id"], "judul": s["title"], "selesai": bool(s["done"])} for s in _call(_api().list_subtasks, task_id)]
    tasks = {t["id"]: t}
    v["sesi"] = [_session_view(b, tasks, projects) for b in sorted(blocks, key=lambda b: b["start_ts"])
                 if b.get("task_id") == task_id and b["end_ts"] > now.timestamp()]
    return v


@_tool(annotations=READ, description=(
    "Priority Analysis — sama persis dengan halaman Ringkasan di aplikasi. Eisenhower: Kerjakan/Jadwalkan/Minimalkan/"
    "Tinjau ulang (+ Belum ada deadline); Impact–Complexity: Quick Wins/Major Work/Fill-ins/Low Value (+ Unclassified). "
    "Penting = Kepentingan Tinggi/Normal. Kompleks = Complexity Sedang/Berat. Mendesak = deadline lewat atau "
    "sisa hari ≤ 2 + sisa durasi ÷ 4 jam. Task selesai dan yang menunggu orang lain tidak masuk matrix."))
def analisis_prioritas(
    loop: Annotated[str | None, Field(description="nama/id Loop; kosong = semua")] = None,
    project: Annotated[str | None, Field(description="nama/id Project; kosong = semua")] = None,
    matrix: Literal["eisenhower", "impact_complexity", "keduanya"] = "keduanya",
) -> dict:
    lid, pid = _place(loop, project)
    all_rows = [t for t in _tasks_shown(lid, include_done=True) if not pid or t["plan_id"] == pid]
    open_rows = [t for t in all_rows if t["status"] != "done" and not t["chase"]]
    projects, blocks, now = _projects(), _all_blocks(), _now()
    out: dict[str, Any] = {"progress": P.progress(all_rows),
                           "sedang_jalan": sum(1 for t in all_rows if t["status"] == "doing"),
                           "batas_wip": P.RULES["WIP_LIMIT_DEFAULT"]}
    if matrix in ("eisenhower", "keduanya"):
        q: dict[str, list] = {v: [] for v in P.EIS_TITLES.values()}
        for t in sorted(open_rows, key=P.by_due):
            q[P.EIS_TITLES[P.eis_quadrant(t, blocks, now)]].append(_task_view(t, blocks, projects, now))
        out["eisenhower"] = q
    if matrix in ("impact_complexity", "keduanya"):
        q2: dict[str, list] = {v: [] for v in P.IC_TITLES.values()}
        for t in sorted(open_rows, key=P.by_importance_then_due):
            q2[P.IC_TITLES[P.ic_quadrant(t)]].append(_task_view(t, blocks, projects, now))
        out["impact_complexity"] = q2
    return out


@_tool(annotations=READ, description="Rekap satu minggu (Senin–Minggu) untuk weekly review: angka minggu ini dibanding minggu lalu, task selesai, sesi kerja, lewat deadline, dan deadline minggu depan.")
def rekap_minggu(senin: Annotated[str | None, Field(description="YYYY-MM-DD hari Senin; kosong = minggu ini")] = None) -> dict:
    now = _now()
    start = date.fromisoformat(senin) if senin else now.date() - timedelta(days=now.weekday())
    a = datetime(start.year, start.month, start.day, tzinfo=TZ)
    b = a + timedelta(days=7)
    every = _tasks_raw(include_done=True)
    projects, blocks, rows = _projects(), _all_blocks(), R.visible(every, now.date().isoformat())
    tasks = {t["id"]: t for t in every}
    done = [t for t in rows if t["status"] == "done" and t.get("done_at") and a.timestamp() * 1000 <= t["done_at"] < b.timestamp() * 1000]
    sess = sorted((x for x in blocks if a.timestamp() <= x["start_ts"] < b.timestamp()), key=lambda x: x["start_ts"])
    next_a, next_b = b.date(), (b + timedelta(days=7)).date()
    nxt = [t for t in rows if t["status"] != "done" and t.get("due") and next_a.isoformat() <= t["due"] < next_b.isoformat()]
    late = [t for t in rows if t["status"] != "done" and not t["chase"] and t.get("due") and t["due"] < now.date().isoformat()]
    fr = [dict(r) for r in db.get_con().execute(
        "SELECT task_id, minutes, end_ts FROM focus WHERE deleted = 0 AND end_ts >= ? AND end_ts < ?",
        (int(a.timestamp()) - 7 * 86400, int(b.timestamp())))]
    # fokus di pengulangan yang kemudian terlewat tetap milik Loop-nya
    tasks.update({r["id"]: dict(r) for r in db.get_con().execute("SELECT * FROM tasks WHERE missed = 1")})
    w = L.week(list(tasks.values()), fr, list(projects.values()), start.isoformat())
    fr = [r for r in fr if r["end_ts"] >= a.timestamp()]
    per: dict[str, int] = {}
    for r in fr:
        key = (tasks.get(r["task_id"] or "") or {}).get("title") or "Fokus umum"
        per[key] = per.get(key, 0) + r["minutes"]
    return {
        "minggu": f"{start.isoformat()} s.d. {(b - timedelta(days=1)).date().isoformat()}",
        "angka": {"task_selesai": w["done"], "task_selesai_minggu_lalu": w["done_prev"],
                  "menit_fokus": w["focus_min"], "menit_fokus_minggu_lalu": w["focus_prev"],
                  "fokus_per_loop": [{"loop": projects[x["id"]]["name"] if x["id"] else "Umum", "menit": x["minutes"]} for x in w["loops"]]},
        "pomodoro": {"jumlah": len(fr), "menit_fokus": sum(r["minutes"] for r in fr),
                     "per_task_menit": dict(sorted(per.items(), key=lambda kv: -kv[1]))},
        "selesai": [_task_view(t, blocks, projects, now) for t in done],
        "jam_terjadwal": round(sum(x["end_ts"] - x["start_ts"] for x in sess) / 3600, 1),
        "sesi": [_session_view(x, tasks, projects) for x in sess],
        "lewat_deadline": [_task_view(t, blocks, projects, now) for t in sorted(late, key=P.by_due)],
        "deadline_minggu_depan": [_task_view(t, blocks, projects, now) for t in sorted(nxt, key=P.by_due)],
        "sedang_jalan": [_task_view(t, blocks, projects, now) for t in rows if t["status"] == "doing"],
    }


# ------------------------------------------------------------------ tool tulis (tanpa hapus)
def _attrs(kepentingan, complexity, status) -> dict:
    ch: dict[str, Any] = {}
    if kepentingan:
        ch["priority"] = IMP_IN[kepentingan.lower()]
    if complexity:
        ch["complexity"] = None if complexity.lower() in ("kosong", "none", "") else CPX_IN[complexity.lower()]
    if status:
        ch["status"] = STATUS_IN[status.lower()]
    return ch


@_tool(annotations=WRITE, description="Buat task baru. Hanya judul yang wajib; durasi default 60 menit, kepentingan default Normal.")
def buat_task(
    judul: str,
    loop: Annotated[str | None, Field(description="nama/id Loop; tidak perlu kalau project diisi")] = None,
    project: Annotated[str | None, Field(description="nama/id Project")] = None,
    milestone: Annotated[str | None, Field(description="nama milestone di Project itu, atau id")] = None,
    deadline: Annotated[str | None, Field(description="YYYY-MM-DD")] = None,
    kepentingan: Literal["tinggi", "normal", "rendah"] | None = None,
    complexity: Literal["ringan", "sedang", "berat"] | None = None,
    durasi_menit: Annotated[int | None, Field(ge=5, le=24 * 60)] = None,
    status: Literal["belum", "jalan"] | None = None,
    catatan: str | None = None,
    jenis: Annotated[Literal["pengingat", "kerja"] | None, Field(description="kosong = pengingat")] = None,
) -> dict:
    api = _api()
    body: dict[str, Any] = {"title": judul, "position": _now().timestamp()}
    lid, pid = _place(loop, project)
    body.update(project_id=lid, plan_id=pid, milestone_id=_milestone_id(milestone, pid) if milestone else None)
    if deadline:
        body["due"] = deadline
    if durasi_menit:
        body["estimate_min"] = durasi_menit
    if catatan:
        body["notes"] = catatan
    if jenis:
        body["kind"] = KIND_IN[jenis]
    body.update(_attrs(kepentingan, complexity, status))
    t = _call(api.create_task, api.TaskIn(**body))
    return _view_by_id(t["id"])


@_tool(annotations=WRITE, description=(
    "Ubah task: judul, status (belum/jalan/selesai), kepentingan, complexity, deadline, durasi, Loop, Project, milestone, catatan. "
    "Task berulang: hanya pengulangan ini yang berubah (semuanya: ubah_berulang). "
    "Durasi yang diubah ikut mengubah panjang sesi yang belum lewat. deadline='' untuk menghapus deadline."))
def ubah_task(
    task_id: str,
    judul: str | None = None,
    status: Literal["belum", "jalan", "selesai"] | None = None,
    kepentingan: Literal["tinggi", "normal", "rendah"] | None = None,
    complexity: Literal["ringan", "sedang", "berat", "kosong"] | None = None,
    deadline: Annotated[str | None, Field(description="YYYY-MM-DD, atau '' untuk menghapus")] = None,
    durasi_menit: Annotated[int | None, Field(ge=5, le=24 * 60)] = None,
    loop: Annotated[str | None, Field(description="nama/id Loop, atau '' untuk tanpa Loop. Pindah ke Loop lain melepas task dari Project-nya")] = None,
    project: Annotated[str | None, Field(description="nama/id Project (Loop ikut otomatis), atau '' untuk melepas dari Project")] = None,
    milestone: Annotated[str | None, Field(description="nama/id milestone, atau '' untuk melepas dari milestone")] = None,
    catatan: str | None = None,
    jenis: Literal["pengingat", "kerja"] | None = None,
) -> dict:
    api = _api()
    ch = _attrs(kepentingan, complexity, status)
    if jenis:
        ch["kind"] = KIND_IN[jenis]
    if judul:
        ch["title"] = judul
    if deadline is not None:
        ch["due"] = deadline or None
    if durasi_menit:
        ch["estimate_min"] = durasi_menit
    lid, pid = _place(loop, project)
    if loop == "" or lid:
        ch["project_id"] = lid
    if project == "" or pid:
        ch["plan_id"] = pid
    if milestone is not None:
        ch["milestone_id"] = _milestone_id(milestone, pid or api._get("tasks", task_id)["plan_id"]) if milestone else None
    if catatan is not None:
        ch["notes"] = catatan
    if not ch:
        raise ValueError("Tidak ada yang diubah")
    _call(api.update_task, task_id, api.TaskPatch(**ch))
    return _view_by_id(task_id)


@_tool(annotations=WRITE, description="Tambah subtask (checklist) ke sebuah task.")
def tambah_subtask(task_id: str, judul: str) -> dict:
    api = _api()
    s = _call(api.create_subtask, task_id, api.SubtaskIn(title=judul, position=_now().timestamp()))
    return {"id": s["id"], "judul": s["title"], "selesai": bool(s["done"])}


@_tool(annotations=WRITE, description="Centang atau batalkan centang subtask.")
def centang_subtask(subtask_id: str, selesai: bool = True) -> dict:
    api = _api()
    s = _call(api.update_subtask, subtask_id, api.SubtaskPatch(done=selesai))
    return {"id": s["id"], "judul": s["title"], "selesai": bool(s["done"])}


@_tool(annotations=WRITE, description=(
    "Jadwalkan sesi kerja untuk task. Sesi akan BERDERING di HP & PC sebelum mulai (default 10 menit). "
    "Durasi default = durasi task (atau 60 menit). `peringatan` = hari itu lewat kapasitas harian: sampaikan ke pengguna."))
def jadwalkan(
    task_id: str,
    mulai: Annotated[str, Field(description="YYYY-MM-DDTHH:MM (zona +07:00), mis. 2026-12-15T09:30")],
    durasi_menit: Annotated[int | None, Field(ge=5, le=24 * 60)] = None,
    dering_menit_sebelum: Annotated[int, Field(ge=0, le=180)] = 10,
) -> dict:
    api = _api()
    start = _parse_when(mulai)
    if start <= _now():
        raise ValueError("Waktu mulai sudah lewat")
    t = next((x for x in _tasks_raw(include_done=True) if x["id"] == task_id), None)
    if t is None:
        raise ValueError("Task tidak ditemukan")
    m = durasi_menit or t.get("estimate_min") or 60
    b = _call(api.create_block, api.BlockIn(task_id=task_id, start=start.isoformat(), end=(start + timedelta(minutes=m)).isoformat(),
                                            ring=dering_menit_sebelum > 0, ring_lead_min=dering_menit_sebelum or 10))
    return _with_warning(_session_view(b, {t["id"]: t}, _projects()), b)


@_tool(annotations=WRITE, description=(
    "Geser sesi kerja ke waktu lain dan/atau ubah durasinya. `peringatan` = hari itu lewat kapasitas harian: sampaikan ke pengguna."))
def geser_jadwal(
    sesi_id: str,
    mulai: Annotated[str | None, Field(description="YYYY-MM-DDTHH:MM (+07:00)")] = None,
    durasi_menit: Annotated[int | None, Field(ge=5, le=24 * 60)] = None,
) -> dict:
    api = _api()
    cur = api._get("blocks", sesi_id)
    start = _parse_when(mulai) if mulai else datetime.fromtimestamp(cur["start_ts"], TZ)
    if mulai and start <= _now():
        raise ValueError("Waktu mulai sudah lewat")
    m = durasi_menit or (cur["end_ts"] - cur["start_ts"]) // 60
    b = _call(api.update_block, sesi_id, api.BlockPatch(start=start.isoformat(), end=(start + timedelta(minutes=m)).isoformat()))
    tasks = {t["id"]: t for t in _tasks_raw(include_done=True)}
    return _with_warning(_session_view(b, tasks, _projects()), b)


def _with_warning(v: dict, b: dict) -> dict:
    text = Overview(_now()).over(b)
    return {**v, "peringatan": text} if text else v


# ------------------------------------------------------------------ task berulang
_HARI = ("minggu", "senin", "selasa", "rabu", "kamis", "jumat", "sabtu")
Hari = Literal["senin", "selasa", "rabu", "kamis", "jumat", "sabtu", "minggu"]
FREQ_IN = {"harian": "day", "mingguan": "week", "bulanan": "month"}


def _repeats() -> list[dict]:
    return _call(_api().list_repeats)


def _repeat_view(r: dict) -> dict:
    today = R.today()
    v = {"id": r["id"], "judul": r["title"], "aturan": R.label(r), **_home(r, _projects()), "durasi_menit": r["estimate_min"],
         "mulai": r["start_date"], "sampai": r["until"], "dijeda": r["paused"]}
    v["berikutnya"] = [] if r["paused"] else R.dates(r, max(today, r["start_date"]), L.add_days(max(today, r["start_date"]), 1200))[:3]
    if r["time"]:
        v["dering"] = f"{r['ring_lead_min']} menit sebelum" if r["ring"] else "tanpa dering"
    if r["notes"]:
        v["catatan"] = r["notes"]
    return v


@_tool(annotations=READ, description="Daftar aturan task berulang: jadwalnya, tiga tanggal berikutnya, dan yang sedang dijeda.")
def daftar_berulang(loop: Annotated[str | None, Field(description="nama/id Loop; kosong = semua")] = None) -> list[dict]:
    lid = _loop_id(loop) if loop else None
    return [_repeat_view(r) for r in _repeats() if not lid or r["project_id"] == lid]


@_tool(annotations=WRITE, description=(
    "Buat task yang berulang tiap hari, minggu, atau bulan. Dengan jam: tiap pengulangan punya sesi yang akan BERDERING. "
    "Tanpa jam: jatuh tempo di tanggalnya. task_id menjadikan task yang sudah ada sebagai pengulangan pertama."))
def buat_berulang(
    judul: str,
    ulangi: Literal["harian", "mingguan", "bulanan"],
    hari: Annotated[list[Hari] | None, Field(description="wajib untuk mingguan")] = None,
    tanggal: Annotated[int | None, Field(ge=1, le=31, description="wajib untuk bulanan; 31 = akhir bulan")] = None,
    tiap: Annotated[int, Field(ge=1, le=12, description="2 = dua hari/minggu/bulan sekali")] = 1,
    jam: Annotated[str | None, Field(description="HH:MM (+07:00); kosong = tanpa jam")] = None,
    durasi_menit: Annotated[int | None, Field(ge=5, le=24 * 60, description="kosong = 60 menit kalau ada jamnya")] = None,
    mulai: Annotated[str | None, Field(description="YYYY-MM-DD; kosong = hari ini")] = None,
    sampai: Annotated[str | None, Field(description="YYYY-MM-DD; kosong = terus")] = None,
    loop: Annotated[str | None, Field(description="nama/id Loop; tidak perlu kalau project diisi")] = None,
    project: Annotated[str | None, Field(description="nama/id Project")] = None,
    kepentingan: Literal["tinggi", "normal", "rendah"] | None = None,
    complexity: Literal["ringan", "sedang", "berat"] | None = None,
    jenis: Annotated[Literal["pengingat", "kerja"] | None, Field(description="kosong = pengingat")] = None,
    catatan: str | None = None,
    dering_menit_sebelum: Annotated[int, Field(ge=0, le=180, description="0 = tanpa dering")] = 10,
    task_id: str | None = None,
) -> dict:
    api = _api()
    lid, pid = _place(loop, project)
    body: dict[str, Any] = {}
    if task_id:  # yang tidak disebut mengikuti task-nya
        t = _try(lambda: api._get("tasks", task_id))
        body.update({k: t[k] for k in ("notes", "project_id", "plan_id", "priority", "complexity", "kind", "estimate_min")}, task_id=task_id)
    if lid or pid:
        body.update(project_id=lid, plan_id=pid)
    body.update(title=judul, freq=FREQ_IN[ulangi], every=tiap, days=[_HARI.index(h) for h in hari] if hari else None, month_day=tanggal,
                time=jam or None, start_date=mulai or None, until=sampai or None, ring=dering_menit_sebelum > 0,
                ring_lead_min=dering_menit_sebelum or 10, **_attrs(kepentingan, complexity, None))
    if task_id and mulai and mulai < R.today() and (tanggal or ulangi != "bulanan"):  # task-nya mewakili tanggal pertama yang belum lewat
        body["start_date"] = next(iter(R.dates(body, R.today(), L.add_days(R.today(), 400))), mulai)
    if durasi_menit:
        body["estimate_min"] = durasi_menit
    if catatan is not None:
        body["notes"] = catatan
    if jenis:
        body["kind"] = KIND_IN[jenis]
    return _repeat_view(_call(api.create_repeat, api.RepeatIn(**body))["repeat"])


@_tool(annotations=WRITE, description=(
    "Ubah aturan berulang: pengulangan hari ini dan berikutnya ikut berubah, kecuali yang pernah diubah sendiri. "
    "jeda=true menghentikan sementara, jeda=false melanjutkan. Menghapus aturan hanya bisa di aplikasi."))
def ubah_berulang(
    berulang: Annotated[str, Field(description="id atau judul aturan")],
    judul: str | None = None,
    ulangi: Literal["harian", "mingguan", "bulanan"] | None = None,
    hari: list[Hari] | None = None,
    tanggal: Annotated[int | None, Field(ge=1, le=31)] = None,
    tiap: Annotated[int | None, Field(ge=1, le=12)] = None,
    jam: Annotated[str | None, Field(description="HH:MM, atau '' untuk tanpa jam")] = None,
    durasi_menit: Annotated[int | None, Field(ge=5, le=24 * 60)] = None,
    sampai: Annotated[str | None, Field(description="YYYY-MM-DD, atau '' untuk terus")] = None,
    loop: Annotated[str | None, Field(description="nama/id Loop, atau '' untuk tanpa Loop")] = None,
    project: Annotated[str | None, Field(description="nama/id Project, atau '' untuk melepas")] = None,
    kepentingan: Literal["tinggi", "normal", "rendah"] | None = None,
    complexity: Literal["ringan", "sedang", "berat", "kosong"] | None = None,
    jenis: Literal["pengingat", "kerja"] | None = None,
    catatan: str | None = None,
    dering_menit_sebelum: Annotated[int | None, Field(ge=0, le=180, description="0 = tanpa dering")] = None,
    jeda: Annotated[bool | None, Field(description="true = jeda, false = lanjutkan")] = None,
) -> dict:
    api, ch = _api(), _attrs(kepentingan, complexity, None)
    ch.update({k: x for k, x in (("title", judul), ("month_day", tanggal), ("every", tiap), ("estimate_min", durasi_menit)) if x})
    ch.update({k: x or None for k, x in (("time", jam), ("until", sampai)) if x is not None})
    if ulangi:
        ch["freq"] = FREQ_IN[ulangi]
    if hari:
        ch["days"] = [_HARI.index(h) for h in hari]
    lid, pid = _place(loop, project)
    if loop == "" or lid:
        ch["project_id"] = lid
    if project == "" or pid:
        ch["plan_id"] = pid
    if jenis:
        ch["kind"] = KIND_IN[jenis]
    if catatan is not None:
        ch["notes"] = catatan
    if dering_menit_sebelum is not None:
        ch.update(ring=dering_menit_sebelum > 0, **({"ring_lead_min": dering_menit_sebelum} if dering_menit_sebelum else {}))
    if jeda is not None:
        ch["paused"] = jeda
    if not ch:
        raise ValueError("Tidak ada yang diubah")
    rid = _pick(_repeats(), berulang, "Task berulang")
    return _repeat_view(_call(api.update_repeat, rid, api.RepeatPatch(**ch)))


# ------------------------------------------------------------------ Project: milestone, catatan, menunggu, cicil
class MilestoneBaru(BaseModel):
    judul: str
    target: str | None = Field(None, description="YYYY-MM-DD")
    jam: float | None = Field(None, ge=0, le=1000, description="perkiraan jam kerja")


class Sesi(BaseModel):
    mulai: str = Field(description="YYYY-MM-DDTHH:MM (+07:00)")
    durasi_menit: int = Field(ge=5, le=24 * 60)


def _future(when: str) -> datetime:
    d = _parse_when(when)
    if d <= _now():
        raise ValueError(f"Waktu mulai sudah lewat: {when}")
    return d


def _min(jam: float | None) -> int | None:
    return None if jam is None else round(jam * 60)


def _note_view(n: dict) -> dict:
    v = {"id": n["id"], "jenis": {"note": "catatan", "decision": "keputusan", "link": "tautan"}.get(n["kind"], n["kind"]), "isi": n["body"],
         "tanggal": datetime.fromtimestamp(n["created_at"] / 1000, TZ).date().isoformat()}
    v.update({k: n[c] for k, c in (("alasan", "reason"), ("url", "url"), ("digantikan_oleh", "superseded_by")) if n[c]})
    return v


def _one_milestone(milestone_id: str) -> dict:
    o = Overview(_now())
    m = o.milestones[milestone_id]
    return {"project": o.plans[m["plan_id"]]["name"], **_milestone_view(o, m, o.work(m["plan_id"])[milestone_id])}


@_tool(annotations=WRITE, description=(
    "Buat Project baru di sebuah Loop, sekalian milestone dan langkah pertamanya. Kalau target Project diisi tapi tidak satu pun milestone "
    "punya target, tanggalnya dibagi rata. langkah_pertama_mulai membuat sesi yang akan BERDERING."))
def buat_project(
    loop: Annotated[str, Field(description="nama/id Loop")],
    nama: str,
    target: Annotated[str | None, Field(description="YYYY-MM-DD; kosong = tanpa target")] = None,
    milestones: Annotated[list[MilestoneBaru] | None, Field(description="berurutan")] = None,
    langkah_pertama: Annotated[str | None, Field(description="judul task pertama")] = None,
    langkah_pertama_mulai: Annotated[str | None, Field(description="YYYY-MM-DDTHH:MM (+07:00)")] = None,
    langkah_pertama_menit: Annotated[int, Field(ge=5, le=24 * 60)] = 60,
) -> dict:
    api, ms = _api(), milestones or []
    targets = [m.target for m in ms]
    if target and ms and not any(targets):
        targets = L.spread(_now().date().isoformat(), date.fromisoformat(target).isoformat(), len(ms))
    first = None
    if langkah_pertama_mulai and not langkah_pertama:
        raise ValueError("Isi langkah_pertama kalau ingin menjadwalkannya")
    if langkah_pertama:
        first = {"title": langkah_pertama}
        if langkah_pertama_mulai:
            start = _future(langkah_pertama_mulai)
            first.update(start=start.isoformat(), end=(start + timedelta(minutes=langkah_pertama_menit)).isoformat())
    r = _call(api.create_plan, api.PlanIn(
        name=nama, loop_id=_loop_id(loop), target=target, position=_now().timestamp(), first_task=first,
        milestones=[{"title": m.judul, "target": t, "estimate_min": _min(m.jam)} for m, t in zip(ms, targets)]))
    return detail_project(r["plan"]["id"])


@_tool(annotations=WRITE, description="Ubah Project: nama, target, Loop, jeda sampai tanggal tertentu, atau tandai selesai. Milestone tidak ikut bergeser.")
def ubah_project(
    project: Annotated[str, Field(description="nama/id Project")],
    nama: str | None = None,
    target: Annotated[str | None, Field(description="YYYY-MM-DD, atau '' untuk menghapus")] = None,
    loop: Annotated[str | None, Field(description="nama/id Loop tujuan")] = None,
    jeda_sampai: Annotated[str | None, Field(description="YYYY-MM-DD, atau '' untuk melanjutkan sekarang")] = None,
    selesai: bool | None = None,
) -> dict:
    api, ch = _api(), {}
    if nama:
        ch["name"] = nama
    if target is not None:
        ch["target"] = target or None
    if loop:
        ch["loop_id"] = _loop_id(loop)
    if jeda_sampai is not None:
        ch["paused_until"] = jeda_sampai or None
    if selesai is not None:
        ch["done"] = selesai
    if not ch:
        raise ValueError("Tidak ada yang diubah")
    pid = _plan_id(project)
    _call(api.update_plan, pid, api.PlanPatch(**ch))
    return detail_project(pid)


@_tool(annotations=WRITE, description="Tambah milestone di akhir sebuah Project.")
def tambah_milestone(
    project: Annotated[str, Field(description="nama/id Project")],
    judul: str,
    target: Annotated[str | None, Field(description="YYYY-MM-DD")] = None,
    jam: Annotated[float | None, Field(ge=0, le=1000, description="perkiraan jam kerja")] = None,
) -> dict:
    api = _api()
    m = _call(api.create_milestone, _plan_id(project), api.MilestoneIn(title=judul, target=target, estimate_min=_min(jam)))
    return _one_milestone(m["id"])


@_tool(annotations=WRITE, description="Ubah milestone: judul, target, perkiraan jam, atau tandai selesai. Milestone lain tidak ikut bergeser.")
def ubah_milestone(
    milestone_id: str,
    judul: str | None = None,
    target: Annotated[str | None, Field(description="YYYY-MM-DD, atau '' untuk menghapus")] = None,
    jam: Annotated[float | None, Field(ge=0, le=1000, description="perkiraan jam kerja")] = None,
    selesai: bool | None = None,
) -> dict:
    api, ch = _api(), {}
    if judul:
        ch["title"] = judul
    if target is not None:
        ch["target"] = target or None
    if jam is not None:
        ch["estimate_min"] = _min(jam)
    if selesai is not None:
        ch["done"] = selesai
    if not ch:
        raise ValueError("Tidak ada yang diubah")
    _call(api.update_milestone, milestone_id, api.MilestonePatch(**ch))
    return _one_milestone(milestone_id)


@_tool(annotations=WRITE, description=(
    "Simpan catatan, keputusan (dengan alasannya), atau tautan ke sebuah Project. Keputusan baru bisa menggantikan catatan lama: "
    "yang lama tetap tersimpan dan ditandai digantikan."))
def catat_project(
    project: Annotated[str, Field(description="nama/id Project")],
    isi: Annotated[str, Field(description="isi catatan; untuk tautan = namanya")],
    jenis: Literal["catatan", "keputusan", "tautan"] = "catatan",
    alasan: Annotated[str | None, Field(description="alasan keputusan")] = None,
    url: Annotated[str | None, Field(description="wajib untuk tautan")] = None,
    menggantikan: Annotated[str | None, Field(description="id catatan lama yang digantikan")] = None,
) -> dict:
    api = _api()
    if jenis == "tautan" and not url:
        raise ValueError("Tautan butuh url")
    body = api.NoteIn(body=isi, kind={"catatan": "note", "keputusan": "decision", "tautan": "link"}[jenis], reason=alasan or "", url=url)
    pid = _plan_id(project)

    def save() -> dict:
        with db.tx() as con:
            n, _ = store.insert(con, "notes", {**body.model_dump(), "plan_id": pid})
            if menggantikan:
                store.update(con, "notes", menggantikan, {"superseded_by": n["id"]}, store.Who())
            return n
    return _note_view(_try(save))


def _try(fn):
    try:
        return fn()
    except HTTPException as e:
        raise ValueError(str(e.detail)) from None


@_tool(annotations=WRITE, description=(
    "Tandai task sedang menunggu orang lain sampai tanggal tagih (default 3 hari kerja lagi). Panggil lagi dengan sudah_ditagih=true "
    "setelah pengguna menagih: tanggal tagih maju 3 hari kerja. Timeloo tidak mengirim pesan apa pun."))
def tandai_menunggu(
    task_id: str,
    siapa: Annotated[str | None, Field(description="yang ditunggu; wajib kalau belum pernah diisi")] = None,
    apa: Annotated[str | None, Field(description="apa yang ditunggu")] = None,
    tagih: Annotated[str | None, Field(description="YYYY-MM-DD")] = None,
    sudah_ditagih: bool = False,
) -> dict:
    api, today = _api(), _now().date().isoformat()
    t = _try(lambda: api._get("tasks", task_id))
    if t["status"] == "done":
        raise ValueError("Task sudah selesai")
    if not (siapa or t["waiting_for"]):
        raise ValueError("Isi siapa yang ditunggu")
    if sudah_ditagih and not t["chase"]:
        raise ValueError("Task ini belum ditandai menunggu")
    ch: dict[str, Any] = {"chase": tagih or (L.add_workdays(today, L.CHASE_WORKDAYS) if sudah_ditagih or not t["chase"] else t["chase"])}
    if not t["chase"]:
        ch.update(waiting_since=today, chase_count=0)
    if sudah_ditagih:
        ch["chase_count"] = t["chase_count"] + 1
    if siapa:
        ch["waiting_for"] = siapa
    if apa:
        ch["waiting_what"] = apa
    _call(api.update_task, task_id, api.TaskPatch(**ch))
    return _view_by_id(task_id)


@_tool(annotations=WRITE, description="Yang ditunggu sudah datang: task kembali ke daftar kerja. Setelah ini tanyakan kapan mau dikerjakan.")
def selesai_menunggu(task_id: str) -> dict:
    api = _api()
    _call(api.update_task, task_id, api.TaskPatch(chase=None))
    return _view_by_id(task_id)


def _sessions_view(sessions: list[dict]) -> list[dict]:
    """Bentuknya bisa langsung dikirim ke pasang_cicil."""
    return [{"mulai": f"{s['date']}T{s['start'] // 60:02d}:{s['start'] % 60:02d}", "durasi_menit": s["len"],
             "hari": _HARI[L.dow(s["date"])].capitalize()} for s in sessions]


@_tool(annotations=READ, description=(
    "Usulkan jadwal cicilan untuk sisa jam sebuah milestone, satu sesi per hari pilihan, menghindari jadwal lain. TIDAK menyimpan apa pun. "
    "Kalau tidak muat, disertakan pilihan jalan keluar: mulai lebih awal, sesi lebih panjang, atau target mundur. "
    "Hari yang sudah penuh menurut kapasitas harian pengguna dilewati. Kalender luar di HP tidak terlihat dari sini. Setelah pengguna setuju, kirim `sesi` pilihannya ke pasang_cicil."))
def usul_cicil(
    milestone_id: str,
    menit_per_sesi: Annotated[int | None, Field(ge=30, le=480, description="kosong = kebiasaan pengguna")] = None,
    hari: Annotated[list[Literal["senin", "selasa", "rabu", "kamis", "jumat", "sabtu", "minggu"]] | None,
                    Field(description="kosong = kebiasaan pengguna")] = None,
) -> dict:
    o = Overview(_now())
    m = o.milestones.get(milestone_id)
    if m is None:
        raise ValueError("Milestone tidak ditemukan")
    if m["done_at"]:
        raise ValueError("Milestone sudah selesai")
    if not m["estimate_min"]:
        raise ValueError("Isi dulu perkiraan jam milestone ini (ubah_milestone)")
    w = o.work(m["plan_id"])[milestone_id]
    opts = {**L.DEFAULTS, **w["opts"], **({"len": menit_per_sesi} if menit_per_sesi else {}),
            **({"days": [_HARI.index(h) for h in hari]} if hari else {})}
    need, to = w["unscheduled_min"], m["target"] or L.add_days(w["from"], 180)
    r = L.suggest(need, w["from"], to, opts, w["busy"], w["load"])
    v = {"project": o.plans[m["plan_id"]]["name"], **_milestone_view(o, m, w), "perlu_dijadwalkan": _dur(need),
         "rentang": f"{w['from']} s.d. {to}", "ritme": f"{_dur(opts['len'])} di {', '.join(_HARI[d].capitalize() for d in sorted(opts['days']))}",
         "muat": r["fits"], "sesi": _sessions_view(r["sessions"])}
    v.pop("kurang", None)  # dihitung dengan ritme kebiasaan, bisa beda dengan ritme yang diminta
    if not r["fits"]:
        v["kurang"] = _dur(r["short_min"])
        v["pilihan"] = [{"cara": {"earlier": f"Mulai lebih awal, {x.get('from')}", "longer": f"Sesi jadi {_dur(x.get('len') or 0)}",
                                  "later": f"Target milestone mundur ke {x.get('target')} (ubah juga lewat ubah_milestone)"}[x["kind"]],
                         "sesi": _sessions_view(x["sessions"])}
                        for x in L.options(need, w["from"], to, opts, w["busy"], w["earliest"], w["load"])]
    return v


@_tool(annotations=WRITE, description=(
    "Pasang sesi cicilan yang SUDAH disetujui pengguna, semuanya sekaligus atau tidak sama sekali. Tiap sesi akan BERDERING di HP & PC. "
    "Tanpa task_id, semua sesi memakai satu task Kerja senama milestone itu (dibuat kalau belum ada)."))
def pasang_cicil(
    milestone_id: str,
    sesi: Annotated[list[Sesi], Field(min_length=1, max_length=60)],
    task_id: Annotated[str | None, Field(description="task di milestone itu; kosong = task Kerja senama milestone")] = None,
) -> dict:
    starts = [(_future(s.mulai), s.durasi_menit) for s in sesi]

    def save() -> tuple[dict, list[dict]]:
        with db.tx() as con:
            m = store.get(con, "milestones", milestone_id)
            if task_id:
                t = store.get(con, "tasks", task_id)
                if t["milestone_id"] != milestone_id:
                    raise HTTPException(422, "Task itu bukan milik milestone ini")
                if t["status"] == "done" or t["chase"]:
                    raise HTTPException(422, "Task itu sudah selesai atau sedang menunggu orang lain")
            else:
                r = con.execute("SELECT * FROM tasks WHERE milestone_id = ? AND title = ? AND kind = 'work' AND status != 'done' "
                                "AND chase IS NULL AND deleted = 0 ORDER BY created_at LIMIT 1", (milestone_id, m["title"])).fetchone()
                t = store.row(r) if r else store.insert(con, "tasks", {
                    "title": m["title"], "kind": "work", "priority": 2, "estimate_min": 60, "milestone_id": milestone_id,
                    "position": _now().timestamp()})[0]
            # panggilan yang terulang tidak menggandakan sesi di jam yang sama
            have = {r[0] for r in con.execute("SELECT start_ts FROM blocks WHERE task_id = ? AND deleted = 0", (t["id"],)).fetchall()}
            new = {int(a.timestamp()): {"task_id": t["id"], "start": a.isoformat(), "end": (a + timedelta(minutes=n)).isoformat()}
                   for a, n in starts if int(a.timestamp()) not in have}
            return t, store.insert_blocks(con, list(new.values()))[0]
    t, blocks = _try(save)
    tasks, projects = {t["id"]: t}, _projects()
    return {"task_id": t["id"], "judul": t["title"], "terpasang": len(blocks), "sudah_ada": len(starts) - len(blocks),
            "sesi": [_session_view(b, tasks, projects) for b in blocks], "milestone": _one_milestone(milestone_id)}


# ------------------------------------------------------------------ prompt
@mcp.prompt(title="Weekly review", description="Review mingguan terpandu: rekap, evaluasi prioritas, lalu rencana & jadwal minggu depan.")
def weekly_review() -> str:
    return (
        "Pandu aku melakukan weekly review di Timeloo, dalam bahasa Indonesia yang santai dan ringkas. Langkah:\n"
        "1. Panggil `rekap_minggu`, `analisis_prioritas`, dan `tinjau_project`. Rangkum: apa yang selesai, jam terjadwal, yang lewat deadline, "
        "dan task yang sedang jalan (ingatkan kalau melebihi batas WIP).\n"
        "2. Untuk tiap task yang lewat deadline, tanyakan satu per satu: geser deadline, kerjakan, atau turunkan kepentingan.\n"
        "3. Untuk tiap Project yang macet atau perlu dicek, jelaskan alasannya dan usulkan satu langkah berikutnya.\n"
        "4. Tunjukkan kuadran Kerjakan & Jadwalkan, lalu task 'Belum ada deadline' dan 'Unclassified' yang perlu dilengkapi.\n"
        "5. Usulkan rencana minggu depan (maksimal 5 fokus utama) dan slot jadwal yang realistis.\n"
        "6. Setelah aku setuju, baru ubah task (`ubah_task`) dan buat sesi (`jadwalkan`). Ingat: sesi akan berdering di HP & PC.\n"
        "Tampilkan ringkasan dalam tabel. Jangan menghapus apa pun."
    )


def build_app():
    """Starlette app: /mcp + endpoint OAuth (/.well-known/*, /register, /authorize, /token, /revoke, /oauth/login)."""
    host = PUBLIC_URL.split("://", 1)[1]
    return mcp.streamable_http_app(
        streamable_http_path="/mcp",
        stateless_http=True,
        json_response=True,
        host="0.0.0.0",
        transport_security=TransportSecuritySettings(
            enable_dns_rebinding_protection=True,
            allowed_hosts=[host, "127.0.0.1:*", "localhost:*", "testserver"],
            allowed_origins=["https://claude.ai", "https://claude.com", f"https://{host}"],
        ),
    )
