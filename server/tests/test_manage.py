"""Loop, Project (plans), dan pondasinya (server 0.9): idempoten, tempat sampah, versi lain, cadangan."""
import json
import sqlite3
import threading

import pytest
from fastapi.testclient import TestClient

from app import auth, db, store
from app.main import app

PW = "rahasia-panjang-123"
DAY = 86400_000


def login(client, device):
    tok = client.post("/v1/auth/login", json={"username": "tegar", "password": PW, "device": device}).json()["token"]
    c = TestClient(app)
    c.headers["Authorization"] = f"Bearer {tok}"
    return c


@pytest.fixture()
def c(tmp_path, monkeypatch):
    db.reset_for_tests(str(tmp_path / "t.db"))
    monkeypatch.setattr(auth.time, "sleep", lambda s: None)
    monkeypatch.delenv("PHONEREM_BACKUP_STATUS", raising=False)
    auth.create_user("tegar", PW)
    return login(TestClient(app), "PC")


def mk(c, path, **body):
    r = c.post("/v1/" + path, json=body)
    assert r.status_code == 201, r.text
    return r.json()


def sesi(task, day=5, h=9, mins=60, **k):
    e = h * 60 + mins
    return {"task_id": task, "start": f"2099-01-{day:02d}T{h:02d}:00:00+07:00", "end": f"2099-01-{day:02d}T{e // 60:02d}:{e % 60:02d}:00+07:00", **k}


def state(c, since=0):
    s = c.get("/v1/sync", params={"since": since}).json()
    return {t: {r["id"]: r for r in s[t]} for t in store.TABLES} | {"rev": s["rev"]}


def snapshot(c):
    """Isi data tanpa penanda waktu & rev, untuk membandingkan sebelum/sesudah."""
    s = state(c)
    return {t: {i: {k: v for k, v in r.items() if k not in ("rev", "updated_at")} for i, r in s[t].items()} for t in store.TABLES}


def lab(c):
    """Loop berisi satu project (2 milestone, langkah pertama + sesi, catatan) dan satu task lepas (sesi + subtask)."""
    loop = mk(c, "projects", id="L", name="Lab")
    r = mk(c, "plans", id="P", loop_id="L", name="Lab TPS", target="2099-02-15",
           milestones=[{"id": "M1", "title": "Prototipe", "target": "2099-01-15", "estimate_min": 1200}, {"id": "M2", "title": "Integrasi"}],
           first_task={"id": "T1", "title": "Tes baca tag", "start": "2099-01-05T19:00:00+07:00", "end": "2099-01-05T21:00:00+07:00"})
    mk(c, "plans/P/notes", id="N1", body="Warehouse 2 unit", kind="decision", reason="ramping")
    mk(c, "tasks", id="T2", title="Beli kabel", project_id="L")
    mk(c, "blocks", id="B2", **sesi("T2"))
    mk(c, "tasks/T2/subtasks", id="S2", title="cek harga")
    return loop, r


# ------------------------------------------------------------------ migrasi
OLD_08 = """
CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT NOT NULL); INSERT INTO meta VALUES ('rev', '7');
CREATE TABLE projects (id TEXT PRIMARY KEY, name TEXT NOT NULL, color TEXT NOT NULL, position REAL NOT NULL DEFAULT 0,
  archived INTEGER NOT NULL DEFAULT 0, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, rev INTEGER NOT NULL, deleted INTEGER NOT NULL DEFAULT 0);
CREATE TABLE tasks (id TEXT PRIMARY KEY, project_id TEXT, title TEXT NOT NULL, notes TEXT NOT NULL DEFAULT '', status TEXT NOT NULL DEFAULT 'todo',
  due TEXT, estimate_min INTEGER, position REAL NOT NULL DEFAULT 0, done_at INTEGER, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL,
  rev INTEGER NOT NULL, deleted INTEGER NOT NULL DEFAULT 0, priority INTEGER, complexity INTEGER, kind TEXT NOT NULL DEFAULT 'reminder');
CREATE TABLE blocks (id TEXT PRIMARY KEY, task_id TEXT, title TEXT, start TEXT NOT NULL, "end" TEXT NOT NULL, start_ts INTEGER NOT NULL,
  end_ts INTEGER NOT NULL, ring INTEGER NOT NULL DEFAULT 1, ring_lead_min INTEGER NOT NULL DEFAULT 10,
  created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, rev INTEGER NOT NULL, deleted INTEGER NOT NULL DEFAULT 0);
INSERT INTO projects VALUES ('L', 'Tesis', '#D97757', 0, 0, 1, 1, 1, 0);
INSERT INTO tasks VALUES ('T', 'L', 'Bab 3', 'isi', 'doing', '2026-12-30', 90, 1, NULL, 1, 1, 6, 0, 1, 3, 'work');
INSERT INTO tasks VALUES ('X', NULL, 'Dihapus dulu', '', 'todo', NULL, 60, 1, NULL, 1, 1, 5, 1, 2, NULL, 'reminder');
INSERT INTO blocks VALUES ('B', 'T', NULL, '2099-01-05T09:00:00+07:00', '2099-01-05T10:30:00+07:00', 4071002400, 4071007800, 1, 10, 1, 1, 7, 0);
"""


def test_migration_from_08(tmp_path, monkeypatch):
    path = str(tmp_path / "lama.db")
    con = sqlite3.connect(path)
    con.executescript(OLD_08)
    con.commit(); con.close()
    db.reset_for_tests(path)
    monkeypatch.setattr(auth.time, "sleep", lambda s: None)
    auth.create_user("tegar", PW)
    c = login(TestClient(app), "PC")
    s = state(c)
    assert s["rev"] == 7 and s["plans"] == s["milestones"] == s["notes"] == {}
    t = s["tasks"]["T"]
    assert (t["title"], t["notes"], t["project_id"], t["status"], t["priority"], t["kind"], t["rev"]) == ("Bab 3", "isi", "L", "doing", 1, "work", 6)
    assert t["plan_id"] is None and t["chase"] is None and t["chase_count"] == 0
    assert s["tasks"]["X"]["deleted"] is True
    # migrasi kedua kali aman, dan data lama bisa dipakai fitur baru
    db.reset_for_tests(path)
    mk(c, "plans", id="P", loop_id="L", name="Sidang")
    assert c.patch("/v1/tasks/T", json={"plan_id": "P"}).json()["project_id"] == "L"
    assert c.delete("/v1/tasks/T?batch=b").status_code == 204
    assert c.post("/v1/trash/b/restore").json() == {"restored": 2}


# ------------------------------------------------------------------ plans, milestones, notes, task
def test_create_plan_nested(c):
    _, r = lab(c)
    assert r["plan"]["loop_id"] == "L" and [m["id"] for m in r["milestones"]] == ["M1", "M2"]
    assert r["milestones"][0]["position"] < r["milestones"][1]["position"]
    assert (r["task"]["plan_id"], r["task"]["project_id"], r["task"]["milestone_id"], r["task"]["estimate_min"]) == ("P", "L", "M1", 120)
    assert r["block"]["task_id"] == "T1"
    s = state(c)
    assert set(s["plans"]) == {"P"} and set(s["milestones"]) == {"M1", "M2"} and set(s["notes"]) == {"N1"}
    # tanpa milestone / langkah pertama juga boleh
    r = mk(c, "plans", name="Kosong")
    assert r["milestones"] == [] and r["task"] is None and r["block"] is None and r["plan"]["loop_id"] is None
    assert c.post("/v1/plans", json={"name": "x", "loop_id": "tidak-ada"}).status_code == 422
    assert c.post("/v1/plans", json={"name": "x", "target": "besok"}).status_code == 422


def test_create_plan_is_atomic(c):
    lab(c)
    before = snapshot(c)
    slot = {"title": "x", "start": "2099-01-05T19:00:00+07:00", "end": "2099-01-05T18:00:00+07:00"}
    assert c.post("/v1/plans", json={"name": "Gagal", "milestones": [{"title": "a"}], "first_task": slot}).status_code == 422
    assert c.post("/v1/plans", json={"name": "Gagal", "milestones": [{"id": "M1", "title": "milik project lain"}]}).status_code == 409
    assert snapshot(c) == before


def test_done_flag_and_list(c):
    lab(c)
    p = c.patch("/v1/plans/P", json={"done": True}).json()
    assert p["done_at"] and c.patch("/v1/plans/P", json={"done": True}).json()["done_at"] == p["done_at"]
    assert c.get("/v1/plans").json() == [] and len(c.get("/v1/plans?include_done=true").json()) == 1
    assert c.patch("/v1/plans/P", json={"done": False}).json()["done_at"] is None
    m = c.patch("/v1/milestones/M1", json={"done": True, "target": None, "estimate_min": 60_000}).json()
    assert m["done_at"] and m["target"] is None
    assert c.patch("/v1/milestones/M1", json={"estimate_min": 60_001}).status_code == 422
    assert c.patch("/v1/plans/P", json={"name": None}).json()["name"] == "Lab TPS"


def test_task_consistency(c):
    lab(c)
    mk(c, "projects", id="K", name="Kuliah")
    mk(c, "plans", id="Q", loop_id="K", name="Tugas besar", milestones=[{"id": "QM", "title": "Draf"}])
    p = lambda **b: c.patch("/v1/tasks/T2", json=b).json()
    t = p(milestone_id="M2")
    assert (t["plan_id"], t["project_id"]) == ("P", "L")
    t = p(plan_id="Q")  # pindah project: milestone lama lepas, Loop ikut
    assert (t["plan_id"], t["milestone_id"], t["project_id"]) == ("Q", None, "K")
    assert p(milestone_id="QM")["milestone_id"] == "QM"
    assert p(project_id="K", title="sama")["plan_id"] == "Q"  # aplikasi lama mengirim Loop yang sama
    t = p(project_id="L")  # aplikasi lama memindah ke Loop lain
    assert (t["plan_id"], t["milestone_id"], t["project_id"]) == (None, None, "L")
    assert c.patch("/v1/tasks/T2", json={"milestone_id": "tidak-ada"}).status_code == 422
    t = mk(c, "tasks", title="baru", milestone_id="QM", project_id="L")
    assert (t["plan_id"], t["project_id"]) == ("Q", "K")
    # Loop project diganti: semua task-nya ikut, dengan rev baru
    rev = state(c)["rev"]
    c.patch("/v1/plans/P", json={"loop_id": "K"})
    s = state(c, rev)
    assert s["tasks"]["T1"]["project_id"] == "K" and "T2" not in s["tasks"]


def test_waiting(c):
    lab(c)
    t = c.patch("/v1/tasks/T2", json={"waiting_for": "Pak Budi", "waiting_what": "tag", "waiting_since": "2026-12-21", "chase": "2026-12-24",
                                      "chase_count": 1, "due": "2026-12-20"}).json()
    assert t["status"] == "todo" and t["chase"] == "2026-12-24"
    day = c.get("/v1/today?date=2026-12-24").json()
    assert day["overdue"] == [] and [x["id"] for x in day["chase"]] == ["T2"]
    assert c.get("/v1/today?date=2026-12-23").json()["chase"] == []
    t = c.patch("/v1/tasks/T2", json={"status": "done"}).json()
    assert [t[k] for k in store.WAITING] == [None] * 4 and t["chase_count"] == 0 and t["done_at"]
    assert c.patch("/v1/tasks/T2", json={"chase": "2026-12-30"}).json()["chase"] is None  # sudah selesai: tidak menunggu
    c.patch("/v1/tasks/T2", json={"status": "todo", "chase": "2026-12-30", "waiting_for": "Bu Ani"})
    assert c.patch("/v1/tasks/T2", json={"chase": None}).json()["waiting_for"] is None


def test_notes(c):
    lab(c)
    n = mk(c, "plans/P/notes", id="N2", body="Satu rak", kind="decision")
    assert n["reason"] == ""
    assert c.patch("/v1/notes/N1", json={"superseded_by": "N2"}).json()["superseded_by"] == "N2"
    assert c.patch("/v1/notes/N1", json={"superseded_by": "N1"}).status_code == 422
    assert mk(c, "plans/P/notes", kind="link", url="D:\\Lab", body="Folder")["url"] == "D:\\Lab"
    assert c.post("/v1/plans/P/notes", json={"kind": "link", "url": "java\nscript:alert(1)"}).status_code == 422
    assert c.post("/v1/plans/P/notes", json={"body": " "}).status_code == 422
    assert c.post("/v1/plans/P/notes", json={"body": "x" * 10_001}).status_code == 422
    # hapus pengganti: tautan putus, lalu tersambung lagi saat dipulihkan
    c.delete("/v1/notes/N2?batch=n")
    assert state(c)["notes"]["N1"]["superseded_by"] is None
    c.post("/v1/trash/n/restore")
    assert state(c)["notes"]["N1"]["superseded_by"] == "N2"


# ------------------------------------------------------------------ idempoten
def test_idempotent_posts(c):
    lab(c)
    posts = {
        "projects": {"id": "a", "name": "x"}, "tasks": {"id": "a", "title": "x"}, "tasks/T1/subtasks": {"id": "a", "title": "x"},
        "blocks": {"id": "a", **sesi("T1", 8)}, "focus": {"id": "a", "start_ts": 1, "end_ts": 2, "minutes": 1},
        "hydration": {"id": "a", "ts": 1, "ml_per_sip": 20}, "sleep": {"id": "a", "sleep_ts": 1, "wake_ts": 2},
        "plans/P/milestones": {"id": "a", "title": "x"}, "plans/P/notes": {"id": "a", "body": "x"},
    }
    for path, body in posts.items():
        first = mk(c, path, **body)
        rev = state(c)["rev"]
        again = c.post("/v1/" + path, json=body)
        assert again.status_code == 200 and again.json()["id"] == "a" and again.json()["rev"] <= first["rev"], path
        assert state(c)["rev"] == rev, path
    for path in ("tasks", "blocks", "subtasks", "notes", "milestones", "hydration", "sleep", "projects"):  # juga setelah dihapus
        assert c.delete(f"/v1/{path}/a").status_code == 204
        assert c.delete(f"/v1/{path}/a").status_code == 204
    for path in ("tasks", "tasks/T1/subtasks", "blocks", "plans/P/notes", "projects"):
        r = c.post("/v1/" + path, json=posts[path])
        assert r.status_code == 200 and r.json()["deleted"] is True
    assert c.patch("/v1/tasks/a", json={"title": "y"}).status_code == 404

    body = {"id": "P9", "name": "Ulang", "milestones": [{"title": "tanpa id"}],
            "first_task": {"id": "T9", "title": "langkah", "start": "2099-01-05T19:00:00+07:00"}}
    one = mk(c, "plans", **body)
    r = c.post("/v1/plans", json=body)
    assert r.status_code == 200 and r.json() == one
    assert len([m for m in state(c)["milestones"].values() if m["plan_id"] == "P9"]) == 1


# ------------------------------------------------------------------ cicil
def test_bulk_atomic_and_idempotent(c):
    lab(c)
    before = snapshot(c)
    bad = [{"id": "x1", **sesi("T1", 6)}, {"id": "x2", **sesi("tidak-ada", 7)}]
    assert c.post("/v1/blocks/bulk", json={"blocks": bad}).status_code == 422
    bad[1] = {"id": "x2", "task_id": "T1", "start": "2099-01-07T10:00:00+07:00", "end": "2099-01-07T09:00:00+07:00"}
    assert c.post("/v1/blocks/bulk", json={"blocks": bad}).status_code == 422
    assert snapshot(c) == before
    good = [{"id": f"x{i}", **sesi("T1", 6 + i, mins=120 if i < 3 else 30)} for i in range(4)]
    r = c.post("/v1/blocks/bulk", json={"blocks": good})
    assert r.status_code == 201 and [b["id"] for b in r.json()] == ["x0", "x1", "x2", "x3"]
    assert state(c)["tasks"]["T1"]["estimate_min"] == 120  # bukan 30 dari sesi sisa
    assert c.post("/v1/blocks/bulk", json={"blocks": good}).status_code == 200
    assert len(state(c)["blocks"]) == 6
    assert c.post("/v1/blocks/bulk", json={"blocks": [sesi("T1")] * 61}).status_code == 422
    # Urungkan: beberapa DELETE satu batch = satu baris di tempat sampah
    for i in range(4):
        c.delete(f"/v1/blocks/x{i}?batch=cicil")
    [t] = c.get("/v1/trash").json()
    assert (t["batch"], t["kind"], t["counts"]["blocks"], t["title"]) == ("cicil", "block", 4, "4 sesi Tes baca tag")
    assert c.post("/v1/trash/cicil/restore").json() == {"restored": 4}


# ------------------------------------------------------------------ tempat sampah
@pytest.mark.parametrize("path", ["projects/L", "projects/L?tasks=delete", "plans/P", "plans/P?tasks=delete", "milestones/M1", "tasks/T1", "tasks/T2",
                                  "notes/N1", "blocks/B2", "subtasks/S2"])
def test_delete_restore_roundtrip(c, path):
    lab(c)
    mk(c, "tasks", id="T3", title="di milestone 2", milestone_id="M2")
    before, rev = snapshot(c), state(c)["rev"]
    sep = "&" if "?" in path else "?"
    assert c.delete(f"/v1/{path}{sep}batch=b1").status_code == 204
    gone = state(c, rev)
    changed = {(t, i) for t in store.TABLES for i in gone[t]}
    assert {(t, i) for t in store.TABLES for i, r in snapshot(c)[t].items() if r != before[t][i]} == changed  # semua yang berubah tersinkron
    [item] = c.get("/v1/trash").json()
    assert item["batch"] == "b1" and item["title"]
    n = sum(r["deleted"] for t in store.TABLES for r in gone[t].values())
    assert sum(item["counts"].values()) == n
    r = c.post("/v1/trash/b1/restore")
    assert r.json() == {"restored": n}
    assert snapshot(c) == before
    assert {(t, i) for t in store.TABLES for i in state(c, gone["rev"])[t]} == changed  # termasuk task yang tersambung lagi
    end = state(c)["rev"]
    assert c.post("/v1/trash/b1/restore").json() == {"restored": 0} and state(c)["rev"] == end
    assert c.get("/v1/trash").json() == []


def test_delete_modes(c):
    lab(c)
    c.delete("/v1/plans/P")  # keep: task jadi task lepas di Loop yang sama
    s = state(c)
    assert s["milestones"]["M1"]["deleted"] and s["notes"]["N1"]["deleted"] and not s["blocks"]["B2"]["deleted"]
    t = s["tasks"]["T1"]
    assert (t["deleted"], t["plan_id"], t["milestone_id"], t["project_id"]) == (False, None, None, "L")


def test_earlier_batches_stay_deleted(c):
    lab(c)
    before = snapshot(c)
    c.delete("/v1/blocks/B2?batch=blok")
    c.delete("/v1/milestones/M1?batch=ms")
    c.delete("/v1/tasks/T1?batch=task")
    c.delete("/v1/projects/L?tasks=delete&batch=loop")
    assert len(c.get("/v1/trash").json()) == 4
    c.post("/v1/trash/loop/restore")
    s = state(c)
    assert s["blocks"]["B2"]["deleted"] and s["milestones"]["M1"]["deleted"] and s["tasks"]["T1"]["deleted"]
    assert not s["tasks"]["T2"]["deleted"] and not s["milestones"]["M2"]["deleted"]
    # urutan bebas: akhirnya persis seperti semula, termasuk tautan T1 -> M1
    for b in ("task", "ms", "blok"):
        c.post(f"/v1/trash/{b}/restore")
    assert snapshot(c) == before


def test_restore_child_before_parent(c):
    lab(c)
    before = snapshot(c)
    c.delete("/v1/blocks/B2?batch=blok")
    c.delete("/v1/tasks/T1?batch=task")
    c.delete("/v1/projects/L?tasks=delete&batch=loop")
    r = c.post("/v1/trash/blok/restore")
    assert r.status_code == 409 and "Beli kabel" in r.json()["detail"]
    assert state(c)["blocks"]["B2"]["deleted"]
    assert c.post("/v1/trash/task/restore").json() == {"restored": 2}  # task boleh pulih tanpa Loop dan project
    t = state(c)["tasks"]["T1"]
    assert (t["project_id"], t["plan_id"], t["milestone_id"]) == (None, None, None)
    c.post("/v1/trash/loop/restore")
    c.post("/v1/trash/blok/restore")
    assert snapshot(c) == before


def test_restore_keeps_newer_choice(c):
    lab(c)
    mk(c, "projects", id="K", name="Kuliah")
    c.delete("/v1/projects/L?batch=b")
    c.patch("/v1/tasks/T2", json={"project_id": "K"})
    c.post("/v1/trash/b/restore")
    s = state(c)
    assert s["tasks"]["T2"]["project_id"] == "K" and s["tasks"]["T1"]["project_id"] == "L" and s["plans"]["P"]["loop_id"] == "L"
    # milestone dipulihkan setelah task-nya pindah ke project lain
    mk(c, "plans", id="Q", loop_id="K", name="Lain")
    c.delete("/v1/milestones/M1?batch=m")
    c.patch("/v1/tasks/T1", json={"plan_id": "Q"})
    c.post("/v1/trash/m/restore")
    t = state(c)["tasks"]["T1"]
    assert (t["plan_id"], t["milestone_id"], t["project_id"]) == ("Q", None, "K")


def test_trash_text_and_hidden_kinds(c):
    lab(c)
    mk(c, "hydration", id="h", ts=1, ml_per_sip=20)
    c.delete("/v1/hydration/h?batch=air")
    assert c.get("/v1/trash").json() == []
    assert c.post("/v1/trash/air/restore").json() == {"restored": 1}
    c.delete("/v1/blocks/B2")
    c.delete("/v1/plans/P?tasks=delete")
    got = {x["kind"]: (x["title"], x["detail"]) for x in c.get("/v1/trash").json()}
    assert got == {"block": ("Sesi Sen 5 Jan 09.00", "Sesi dari Lab"),
                   "plan": ("Lab TPS", "Project dari Lab, 2 milestone, 1 task, 1 catatan dan 1 sesi ikut kembali")}
    assert c.post("/v1/trash/tidak-ada/restore").json() == {"restored": 0}


def test_restore_active_sleep_conflict(c):
    c.post("/v1/sleep/start", json={"id": "s1", "ts": 1000})
    c.delete("/v1/sleep/s1?batch=s")
    c.post("/v1/sleep/start", json={"id": "s2", "ts": 2000})
    assert c.post("/v1/trash/s/restore").status_code == 409


def test_purge_after_30_days(c, monkeypatch):
    lab(c)
    c.patch("/v1/tasks/T2", json={"notes": "rahasia", "waiting_for": "Budi", "chase": "2099-01-01"})
    c.delete("/v1/projects/L?tasks=delete&batch=lama")
    now = db.now_ms()
    monkeypatch.setattr(db, "now_ms", lambda: now + 29 * DAY)
    mk(c, "tasks", id="baru", title="Baru dihapus")
    c.delete("/v1/tasks/baru?batch=baru")
    assert store.purge() == 0
    monkeypatch.setattr(db, "now_ms", lambda: now + 31 * DAY)
    assert [x["batch"] for x in c.get("/v1/trash").json()] == ["baru"]
    assert store.purge() == 10 and store.purge() == 0
    s = state(c)
    t = s["tasks"]["T2"]
    assert t["deleted"] and (t["title"], t["notes"], t["waiting_for"]) == ("", "", None)
    assert s["notes"]["N1"]["body"] == s["plans"]["P"]["name"] == s["projects"]["L"]["name"] == s["subtasks"]["S2"]["title"] == ""
    assert s["tasks"]["baru"]["title"] == "Baru dihapus"
    assert c.post("/v1/trash/lama/restore").json() == {"restored": 0}
    assert c.post("/v1/trash/baru/restore").json() == {"restored": 1}


def test_purge_runs_at_startup(c, monkeypatch):
    called = threading.Event()
    monkeypatch.setattr(store, "purge", called.set)
    with TestClient(app):
        assert called.wait(5)


# ------------------------------------------------------------------ dua perangkat
def test_conflicts(c):
    hp = login(TestClient(app), "HP")
    t = mk(c, "tasks", id="t", title="Asli")
    base = t["rev"]
    q = {"base_rev": base}
    c.patch("/v1/tasks/t", json={"title": "Dari PC", "position": 5}, params=q)
    # kolom lain, posisi, atau nilai yang sama: bukan konflik
    hp.patch("/v1/tasks/t", json={"notes": "catatan HP", "position": 9}, params=q)
    hp.patch("/v1/tasks/t", json={"title": "Dari PC"}, params=q)
    c.patch("/v1/tasks/t", json={"title": "Dari PC 2"}, params=q)  # antrean perangkat itu sendiri
    assert c.get("/v1/conflicts").json() == []
    assert hp.patch("/v1/tasks/t", json={"title": "Dari HP"}, params=q).json()["title"] == "Dari HP"  # terakhir menang
    [x] = c.get("/v1/conflicts").json()
    assert (x["kind"], x["row_id"], x["device"], x["fields"], x["current"]) == ("task", "t", "PC", {"title": "Dari PC 2"}, {"title": "Dari HP"})
    rev = state(c)["rev"]
    assert c.post(f"/v1/conflicts/{x['id']}/restore").json() == {"restored": 1}
    assert state(c, rev)["tasks"]["t"]["title"] == "Dari PC 2"
    assert c.post(f"/v1/conflicts/{x['id']}/restore").json() == {"restored": 0}
    assert c.get("/v1/conflicts").json() == [] and c.post("/v1/conflicts/x/restore").status_code == 404
    # klien lama tanpa base_rev tidak pernah membuat konflik
    c.patch("/v1/tasks/t", json={"title": "a"}); hp.patch("/v1/tasks/t", json={"title": "b"})
    assert c.get("/v1/conflicts").json() == []


def test_conflict_block_times_and_auto_columns(c):
    hp = login(TestClient(app), "HP")
    t = mk(c, "tasks", id="t", title="x")
    b = mk(c, "blocks", id="b", **sesi("t"))
    # durasi berubah karena blok di-resize = kolom otomatis
    c.patch("/v1/blocks/b", json={"end": "2099-01-05T11:00:00+07:00"}, params={"base_rev": b["rev"]})
    hp.patch("/v1/tasks/t", json={"estimate_min": 30}, params={"base_rev": t["rev"]})
    assert c.get("/v1/conflicts").json() == []
    hp.patch("/v1/blocks/b", json={"start": "2099-01-06T09:00:00+07:00", "end": "2099-01-06T10:00:00+07:00"}, params={"base_rev": b["rev"]})
    [x] = c.get("/v1/conflicts").json()
    assert set(x["fields"]) == {"start", "end"}
    c.post(f"/v1/conflicts/{x['id']}/restore")
    r = state(c)["blocks"]["b"]
    assert r["start"].startswith("2099-01-05") and r["end_ts"] > r["start_ts"]


# ------------------------------------------------------------------ preferensi, cadangan, ekspor
def test_cicil_prefs(c):
    for k, v in {"cicil.len": "90", "cicil.days": "6,1,3", "cicil.weekday_start": "1140", "cicil.weekend_start": 540}.items():
        assert c.put(f"/v1/prefs/{k}", json={"value": v}).status_code == 200
    assert {k: r["value"] for k, r in state(c)["prefs"].items()} == {
        "cicil.len": "90", "cicil.days": "1,3,6", "cicil.weekday_start": "1140", "cicil.weekend_start": "540"}
    for k, v in {"cicil.len": "abc", "cicil.days": "7", "cicil.weekday_start": 1500}.items():
        assert c.put(f"/v1/prefs/{k}", json={"value": v}).status_code == 422
    assert c.put("/v1/prefs/cicil.days", json={"value": ""}).status_code == 422


def test_backup_status_and_run(c, tmp_path, monkeypatch):
    empty = c.get("/v1/backup/status").json()
    assert empty == {"last_local": None, "last_offsite": None, "last_restore_test": None, "restore_ok": None, "offsite_configured": False, "error": None}
    (tmp_path / "backup-status.json").write_text(json.dumps({"last_local": 123, "restore_ok": True, "lain": 1}))
    assert c.get("/v1/backup/status").json() == {**empty, "last_local": 123, "restore_ok": True}
    monkeypatch.setenv("PHONEREM_BACKUP_STATUS", str(tmp_path / "lain.json"))
    (tmp_path / "lain.json").write_text("{rusak")
    assert c.get("/v1/backup/status").json()["error"]
    assert c.post("/v1/backup/run").status_code == 202 and (tmp_path / "backup-request").exists()
    assert TestClient(app).post("/v1/backup/run").status_code == 401


def test_export(c):
    lab(c)
    c.delete("/v1/tasks/T2")
    r = c.get("/v1/export")
    d = r.json()
    assert "attachment" in r.headers["content-disposition"]
    assert {t: len(d[t]) for t in ("projects", "plans", "milestones", "tasks", "notes", "blocks", "subtasks")} == {
        "projects": 1, "plans": 1, "milestones": 2, "tasks": 2, "notes": 1, "blocks": 2, "subtasks": 1}
    assert not {"users", "tokens", "oauth_tokens"} & d.keys() and "pw_hash" not in r.text and "scrypt" not in r.text


def test_broken_emoji_is_rejected_not_500(c):
    """Klien mengulang 5xx selamanya, jadi teks yang tidak mungkin tersimpan harus 4xx dan tidak menyisakan apa pun."""
    r = c.post("/v1/tasks", content=b'{"id":"x1","title":"Rapat \\ud83d"}', headers={"Content-Type": "application/json"})
    assert r.status_code == 422 and "emoji" in r.json()["detail"]
    assert c.get("/v1/tasks").json() == []
    assert mk(c, "tasks", title="Rapat 🍅")["title"] == "Rapat 🍅"
