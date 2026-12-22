"""Server MCP Timeloo (Tahap 3): Claude bisa membaca dan mengatur task serta jadwal.

- Endpoint: POST/GET {PUBLIC_URL}/mcp (Streamable HTTP), dilindungi OAuth (lihat oauth.py).
- Tool memanggil fungsi API yang sama dengan aplikasi HP/PC, jadi aturan, validasi, sinkronisasi
  (rev), dan durasi dua arah tetap satu sumber. Klasifikasi prioritas memakai app/priority.py.
- Sengaja TIDAK ada tool hapus: Claude hanya membuat, mengubah, menandai selesai, dan menjadwalkan.
"""

from datetime import date, datetime, timedelta, timezone
from typing import Annotated, Any, Literal

from fastapi import HTTPException
from pydantic import Field

from mcp.server import MCPServer
from mcp.server.auth.settings import AuthSettings, ClientRegistrationOptions, RevocationOptions
from mcp.server.transport_security import TransportSecuritySettings
from mcp.types import ToolAnnotations

from . import db
from . import priority as P
from .oauth import PUBLIC_URL, SCOPE, login_page, logo, provider, wordmark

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
        "Kepentingan: Tinggi/Normal/Rendah (default Normal). Complexity = tingkat kesulitan (Ringan/Sedang/Berat), "
        "bukan durasi. Jenis task: Pengingat (default: acara, meeting, ujian, urusan) atau Kerja (duduk mengerjakan; "
        "alarmnya punya tombol mulai fokus). Durasi (menit) = panjang tiap sesi. Deadline berbeda dengan jadwal. "
        "Tidak ada tool hapus; untuk menghapus, minta pengguna melakukannya di aplikasi."
    ),
    version="0.8.0",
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
    return [dict(r) for r in db.get_con().execute("SELECT * FROM blocks WHERE deleted = 0")]


def _projects() -> dict[str, dict]:
    """Termasuk yang diarsipkan, supaya nama project di riwayat tetap terbaca."""
    return {p["id"]: p for p in _call(_api().list_projects, include_archived=True)}


def _project_id(name_or_id: str | None) -> str | None:
    if not name_or_id:
        return None
    ps = _projects()
    if name_or_id in ps:
        return name_or_id
    ps = {k: p for k, p in ps.items() if not p["archived"]}
    q = name_or_id.strip().lower()
    hits = [p for p in ps.values() if p["name"].lower() == q] or [p for p in ps.values() if q in p["name"].lower()]
    if len(hits) == 1:
        return hits[0]["id"]
    names = ", ".join(p["name"] for p in ps.values()) or "(belum ada project)"
    raise ValueError(f"Project '{name_or_id}' {'ambigu' if hits else 'tidak ditemukan'}. Project yang ada: {names}")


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


def _task_view(t: dict, blocks: list[dict], projects: dict, now: datetime, focus: dict | None = None) -> dict:
    up = sorted((b for b in blocks if b.get("task_id") == t["id"] and b["end_ts"] > now.timestamp()), key=lambda b: b["start_ts"])
    p = projects.get(t.get("project_id") or "")
    v = {
        "id": t["id"], "judul": t["title"], "project": p["name"] if p else None,
        "status": STATUS_OUT.get(t["status"], t["status"]),
        "kepentingan": P.IMPORTANCE[P.importance(t)],
        "complexity": P.COMPLEXITY.get(t.get("complexity")) if t.get("complexity") else None,
        "jenis": KIND_OUT.get(t.get("kind"), "Pengingat"),
        "deadline": t.get("due"), "durasi_menit": t.get("estimate_min"),
    }
    if t.get("subtasks_total"):
        v["subtask"] = f"{t.get('subtasks_done', 0)}/{t['subtasks_total']}"
    if up:
        v["sesi_berikutnya"] = f"{_fmt(up[0]['start_ts'])}–{datetime.fromtimestamp(up[0]['end_ts'], TZ).strftime('%H.%M')}"
    if t["status"] != "done":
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


def _view_by_id(task_id: str) -> dict:
    t = next((x for x in _tasks_raw(include_done=True) if x["id"] == task_id), None)
    if t is None:
        raise ValueError("Task tidak ditemukan")
    return _task_view(t, _all_blocks(), _projects(), _now())


def _session_view(b: dict, tasks: dict, projects: dict) -> dict:
    t = tasks.get(b.get("task_id") or "")
    p = projects.get((t or {}).get("project_id") or "")
    return {"sesi_id": b["id"], "task_id": b.get("task_id"), "judul": (t or {}).get("title") or b.get("title"),
            "project": p["name"] if p else None, "mulai": _fmt(b["start_ts"]),
            "selesai": datetime.fromtimestamp(b["end_ts"], TZ).strftime("%H.%M"),
            "dering": f"{b['ring_lead_min']} menit sebelum" if b.get("ring") else "tanpa dering"}


# ------------------------------------------------------------------ tool baca
@mcp.tool(annotations=READ, description="Ringkasan hari ini (atau tanggal tertentu): sesi kerja terjadwal, deadline hari itu, dan task yang lewat deadline.")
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
    }


@mcp.tool(annotations=READ, description="Daftar project beserta jumlah task aktif (Belum + Sedang jalan).")
def daftar_project() -> list[dict]:
    tasks = _tasks_raw()
    return [{"id": p["id"], "nama": p["name"], "task_aktif": sum(1 for t in tasks if t.get("project_id") == p["id"])}
            for p in _projects().values() if not p["archived"]]


@mcp.tool(annotations=READ, description="Daftar task, bisa difilter project, status, atau kata kunci. Default tanpa task Selesai.")
def daftar_task(
    project: Annotated[str | None, Field(description="nama atau id project")] = None,
    status: Annotated[Literal["belum", "jalan", "selesai"] | None, Field(description="filter status")] = None,
    cari: Annotated[str | None, Field(description="kata kunci di judul/catatan")] = None,
    termasuk_selesai: bool = False,
) -> list[dict]:
    pid = _project_id(project)
    rows = _tasks_raw(pid, include_done=termasuk_selesai or status == "selesai")
    if status:
        rows = [t for t in rows if t["status"] == STATUS_IN[status]]
    if cari:
        q = cari.lower()
        rows = [t for t in rows if q in t["title"].lower() or q in (t.get("notes") or "").lower()]
    projects, blocks, now = _projects(), _all_blocks(), _now()
    return [_task_view(t, blocks, projects, now) for t in rows]


@mcp.tool(annotations=READ, description="Detail satu task: atribut, subtask, dan semua sesi kerja yang belum lewat.")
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


@mcp.tool(annotations=READ, description=(
    "Priority Analysis — sama persis dengan halaman Ringkasan di aplikasi. Eisenhower: Kerjakan/Jadwalkan/Minimalkan/"
    "Tinjau ulang (+ Belum ada deadline); Impact–Complexity: Quick Wins/Major Work/Fill-ins/Low Value (+ Unclassified). "
    "Penting = Kepentingan Tinggi/Normal. Kompleks = Complexity Sedang/Berat. Mendesak = deadline lewat atau "
    "sisa hari ≤ 2 + sisa durasi ÷ 4 jam. Task selesai tidak dihitung."))
def analisis_prioritas(
    project: Annotated[str | None, Field(description="nama/id project; kosong = semua")] = None,
    matrix: Literal["eisenhower", "impact_complexity", "keduanya"] = "keduanya",
) -> dict:
    pid = _project_id(project)
    all_rows = _tasks_raw(pid, include_done=True)
    open_rows = [t for t in all_rows if t["status"] != "done"]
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


@mcp.tool(annotations=READ, description="Rekap satu minggu (Senin–Minggu) untuk weekly review: task selesai, sesi kerja, lewat deadline, dan deadline minggu depan.")
def rekap_minggu(senin: Annotated[str | None, Field(description="YYYY-MM-DD hari Senin; kosong = minggu ini")] = None) -> dict:
    now = _now()
    start = date.fromisoformat(senin) if senin else now.date() - timedelta(days=now.weekday())
    a = datetime(start.year, start.month, start.day, tzinfo=TZ)
    b = a + timedelta(days=7)
    rows = _tasks_raw(include_done=True)
    projects, blocks = _projects(), _all_blocks()
    tasks = {t["id"]: t for t in rows}
    done = [t for t in rows if t["status"] == "done" and t.get("done_at") and a.timestamp() * 1000 <= t["done_at"] < b.timestamp() * 1000]
    sess = sorted((x for x in blocks if a.timestamp() <= x["start_ts"] < b.timestamp()), key=lambda x: x["start_ts"])
    next_a, next_b = b.date(), (b + timedelta(days=7)).date()
    nxt = [t for t in rows if t["status"] != "done" and t.get("due") and next_a.isoformat() <= t["due"] < next_b.isoformat()]
    late = [t for t in rows if t["status"] != "done" and t.get("due") and t["due"] < now.date().isoformat()]
    fr = [dict(r) for r in db.get_con().execute(
        "SELECT task_id, minutes FROM focus WHERE deleted = 0 AND start_ts >= ? AND start_ts < ?",
        (int(a.timestamp()), int(b.timestamp())))]
    per: dict[str, int] = {}
    for r in fr:
        key = (tasks.get(r["task_id"] or "") or {}).get("title") or "Fokus umum"
        per[key] = per.get(key, 0) + r["minutes"]
    return {
        "minggu": f"{start.isoformat()} s.d. {(b - timedelta(days=1)).date().isoformat()}",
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


@mcp.tool(annotations=WRITE, description="Buat task baru. Hanya judul yang wajib; durasi default 60 menit, kepentingan default Normal.")
def buat_task(
    judul: str,
    project: Annotated[str | None, Field(description="nama/id project")] = None,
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
    if project:
        body["project_id"] = _project_id(project)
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


@mcp.tool(annotations=WRITE, description=(
    "Ubah task: judul, status (belum/jalan/selesai), kepentingan, complexity, deadline, durasi, project, catatan. "
    "Durasi yang diubah ikut mengubah panjang sesi yang belum lewat. deadline='' untuk menghapus deadline."))
def ubah_task(
    task_id: str,
    judul: str | None = None,
    status: Literal["belum", "jalan", "selesai"] | None = None,
    kepentingan: Literal["tinggi", "normal", "rendah"] | None = None,
    complexity: Literal["ringan", "sedang", "berat", "kosong"] | None = None,
    deadline: Annotated[str | None, Field(description="YYYY-MM-DD, atau '' untuk menghapus")] = None,
    durasi_menit: Annotated[int | None, Field(ge=5, le=24 * 60)] = None,
    project: Annotated[str | None, Field(description="nama/id project, atau '' untuk tanpa project")] = None,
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
    if project is not None:
        ch["project_id"] = _project_id(project) if project else None
    if catatan is not None:
        ch["notes"] = catatan
    if not ch:
        raise ValueError("Tidak ada yang diubah")
    _call(api.update_task, task_id, api.TaskPatch(**ch))
    return _view_by_id(task_id)


@mcp.tool(annotations=WRITE, description="Tambah subtask (checklist) ke sebuah task.")
def tambah_subtask(task_id: str, judul: str) -> dict:
    api = _api()
    s = _call(api.create_subtask, task_id, api.SubtaskIn(title=judul, position=_now().timestamp()))
    return {"id": s["id"], "judul": s["title"], "selesai": bool(s["done"])}


@mcp.tool(annotations=WRITE, description="Centang atau batalkan centang subtask.")
def centang_subtask(subtask_id: str, selesai: bool = True) -> dict:
    api = _api()
    s = _call(api.update_subtask, subtask_id, api.SubtaskPatch(done=selesai))
    return {"id": s["id"], "judul": s["title"], "selesai": bool(s["done"])}


@mcp.tool(annotations=WRITE, description=(
    "Jadwalkan sesi kerja untuk task. Sesi akan BERDERING di HP & PC sebelum mulai (default 10 menit). "
    "Durasi default = durasi task (atau 60 menit)."))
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
    return _session_view(b, {t["id"]: t}, _projects())


@mcp.tool(annotations=WRITE, description="Geser sesi kerja ke waktu lain dan/atau ubah durasinya.")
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
    return _session_view(b, tasks, _projects())


# ------------------------------------------------------------------ prompt
@mcp.prompt(title="Weekly review", description="Review mingguan terpandu: rekap, evaluasi prioritas, lalu rencana & jadwal minggu depan.")
def weekly_review() -> str:
    return (
        "Pandu aku melakukan weekly review di Timeloo, dalam bahasa Indonesia yang santai dan ringkas. Langkah:\n"
        "1. Panggil `rekap_minggu` dan `analisis_prioritas`. Rangkum: apa yang selesai, jam terjadwal, yang lewat deadline, "
        "dan task yang sedang jalan (ingatkan kalau melebihi batas WIP).\n"
        "2. Untuk tiap task yang lewat deadline, tanyakan satu per satu: geser deadline, kerjakan, atau turunkan kepentingan.\n"
        "3. Tunjukkan kuadran Kerjakan & Jadwalkan, lalu task 'Belum ada deadline' dan 'Unclassified' yang perlu dilengkapi.\n"
        "4. Usulkan rencana minggu depan (maksimal 5 fokus utama) dan slot jadwal yang realistis.\n"
        "5. Setelah aku setuju, baru ubah task (`ubah_task`) dan buat sesi (`jadwalkan`). Ingat: sesi akan berdering di HP & PC.\n"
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
