import pytest
from fastapi.testclient import TestClient

from app import auth, db
from app.main import app


@pytest.fixture()
def c(tmp_path, monkeypatch):
    db.reset_for_tests(str(tmp_path / "t.db"))
    monkeypatch.setattr(auth.time, "sleep", lambda s: None)
    auth.create_user("tegar", "rahasia-panjang-123")
    client = TestClient(app)
    tok = client.post("/v1/auth/login", json={"username": "tegar", "password": "rahasia-panjang-123", "device": "tes"}).json()["token"]
    client.headers["Authorization"] = f"Bearer {tok}"
    return client


def test_health_and_auth_required(c):
    assert c.get("/health").json()["ok"] is True
    anon = TestClient(app)
    assert anon.get("/v1/projects").status_code == 401
    assert anon.get("/v1/projects", headers={"Authorization": "Bearer salah"}).status_code == 401
    assert anon.post("/v1/auth/login", json={"username": "tegar", "password": "salah"}).status_code == 401
    assert c.get("/v1/me").json()["username"] == "tegar"


def test_project_task_flow(c):
    p = c.post("/v1/projects", json={"name": "Tesis", "color": "#D97757"}).json()
    assert c.post("/v1/projects", json={"name": "x", "color": "oranye"}).status_code == 422
    t = c.post("/v1/tasks", json={"project_id": p["id"], "title": "Revisi bab 3", "due": "2026-12-15", "estimate_min": 90}).json()
    assert t["status"] == "todo" and t["due"] == "2026-12-15"
    assert c.post("/v1/tasks", json={"project_id": "tidak-ada", "title": "x"}).status_code == 422

    t2 = c.patch(f"/v1/tasks/{t['id']}", json={"status": "done"}).json()
    assert t2["status"] == "done" and t2["done_at"]
    assert len(c.get("/v1/tasks", params={"include_done": False}).json()) == 0
    assert len(c.get("/v1/tasks", params={"project_id": p["id"]}).json()) == 1

    # Hapus project: task tetap ada, tapi lepas dari project
    assert c.delete(f"/v1/projects/{p['id']}").status_code == 204
    assert c.get("/v1/tasks").json()[0]["project_id"] is None
    assert c.get("/v1/projects").json() == []


def test_blocks_today_and_sync(c):
    t = c.post("/v1/tasks", json={"title": "Bimbingan tesis", "due": "2026-12-14"}).json()
    b = c.post("/v1/blocks", json={"task_id": t["id"], "start": "2026-12-14T13:00:00+07:00",
                                   "end": "2026-12-14T14:00:00+07:00", "ring_lead_min": 10}).json()
    assert b["ring"] is True and b["start_ts"] < b["end_ts"]
    assert c.post("/v1/blocks", json={"title": "x", "start": "2026-12-14T13:00:00", "end": "2026-12-14T14:00:00+07:00"}).status_code == 422
    assert c.post("/v1/blocks", json={"title": "x", "start": "2026-12-14T14:00:00+07:00", "end": "2026-12-14T13:00:00+07:00"}).status_code == 422
    assert c.post("/v1/blocks", json={"start": "2026-12-14T14:00:00+07:00", "end": "2026-12-14T15:00:00+07:00"}).status_code == 422

    day = c.get("/v1/today", params={"date": "2026-12-14", "tz": "+07:00"}).json()
    assert [x["task_title"] for x in day["blocks"]] == ["Bimbingan tesis"]
    assert [x["title"] for x in day["due"]] == ["Bimbingan tesis"]
    assert c.get("/v1/today", params={"date": "2026-12-15"}).json()["overdue"][0]["title"] == "Bimbingan tesis"
    assert len(c.get("/v1/blocks", params={"from": "2026-12-14T00:00:00+07:00", "to": "2026-12-15T00:00:00+07:00"}).json()) == 1

    s0 = c.get("/v1/sync").json()
    rev = s0["rev"]
    assert len(s0["tasks"]) == 1 and len(s0["blocks"]) == 1
    c.patch(f"/v1/blocks/{b['id']}", json={"start": "2026-12-14T13:30:00+07:00"})
    s1 = c.get("/v1/sync", params={"since": rev}).json()
    assert [x["id"] for x in s1["blocks"]] == [b["id"]] and len(s1["tasks"]) <= 1  # resize ikut ubah estimate task
    assert c.patch(f"/v1/blocks/{b['id']}", json={"end": "2026-12-14T13:00:00+07:00"}).status_code == 422

    # Hapus task: bloknya ikut terhapus dan muncul di sync sebagai deleted
    c.delete(f"/v1/tasks/{t['id']}")
    s2 = c.get("/v1/sync", params={"since": s1["rev"]}).json()
    assert s2["tasks"][0]["deleted"] is True and s2["blocks"][0]["deleted"] is True


def test_method_override_for_android(c):
    t = c.post("/v1/tasks", json={"title": "Coba override"}).json()
    r = c.post(f"/v1/tasks/{t['id']}", json={"status": "doing"}, headers={"X-HTTP-Method-Override": "PATCH"})
    assert r.status_code == 200 and r.json()["status"] == "doing"
    r = c.post(f"/v1/tasks/{t['id']}", headers={"X-HTTP-Method-Override": "DELETE"})
    assert r.status_code == 204 and c.get("/v1/tasks").json() == []


def test_client_ids_and_logout(c):
    pid = "11111111-2222-3333-4444-555555555555"
    assert c.post("/v1/projects", json={"id": pid, "name": "Lab"}).json()["id"] == pid
    r = c.post("/v1/projects", json={"id": pid, "name": "Lain"})  # kiriman ulang: baris yang ada, bukan 409
    assert r.status_code == 200 and r.json()["name"] == "Lab"
    assert c.post("/v1/auth/logout").status_code == 204
    assert c.get("/v1/me").status_code == 401


def test_priority_and_subtasks(c):
    t = c.post("/v1/tasks", json={"title": "Revisi bab 3", "priority": 1}).json()
    assert t["priority"] == 1
    assert c.post("/v1/tasks", json={"title": "x", "priority": 5}).status_code == 422
    assert c.patch(f"/v1/tasks/{t['id']}", json={"priority": None}).json()["priority"] is None

    a = c.post(f"/v1/tasks/{t['id']}/subtasks", json={"title": "Baca ulang"}).json()
    c.post(f"/v1/tasks/{t['id']}/subtasks", json={"title": "Perbaiki tabel"})
    assert c.patch(f"/v1/subtasks/{a['id']}", json={"done": True}).json()["done"] is True
    row = c.get("/v1/tasks").json()[0]
    assert (row["subtasks_done"], row["subtasks_total"]) == (1, 2)
    assert len(c.get(f"/v1/tasks/{t['id']}/subtasks").json()) == 2
    assert c.post("/v1/tasks/tidak-ada/subtasks", json={"title": "x"}).status_code == 422

    rev = c.get("/v1/sync").json()["rev"]
    c.delete(f"/v1/tasks/{t['id']}")
    s = c.get("/v1/sync", params={"since": rev}).json()
    assert all(x["deleted"] for x in s["subtasks"]) and len(s["subtasks"]) == 2


def test_migration_adds_priority(tmp_path):
    import sqlite3
    p = tmp_path / "lama.db"
    con = sqlite3.connect(p)
    con.executescript("CREATE TABLE tasks (id TEXT PRIMARY KEY, project_id TEXT, title TEXT NOT NULL, notes TEXT NOT NULL DEFAULT '', "
                      "status TEXT NOT NULL DEFAULT 'todo', due TEXT, estimate_min INTEGER, position REAL NOT NULL DEFAULT 0, done_at INTEGER, "
                      "created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, rev INTEGER NOT NULL, deleted INTEGER NOT NULL DEFAULT 0);"
                      "INSERT INTO tasks(id,title,created_at,updated_at,rev) VALUES ('t1','lama',0,0,1);")
    con.commit(); con.close()
    db.reset_for_tests(str(p))
    cols = {r[1] for r in db.get_con().execute("PRAGMA table_info(tasks)")}
    assert "priority" in cols
    assert db.get_con().execute("SELECT title FROM tasks").fetchone()[0] == "lama"


def test_cors_for_desktop_app(c):
    r = c.options("/v1/tasks", headers={"Origin": "http://tauri.localhost", "Access-Control-Request-Method": "PATCH",
                                         "Access-Control-Request-Headers": "authorization,content-type"})
    assert r.status_code == 200 and r.headers["access-control-allow-origin"] == "http://tauri.localhost"
    r = c.options("/v1/prefs/cicil.len", headers={"Origin": "http://tauri.localhost", "Access-Control-Request-Method": "PUT"})
    assert r.status_code == 200  # preferensi dikirim dengan PUT
    r = c.get("/v1/me", headers={"Origin": "https://evil.example"})
    assert "access-control-allow-origin" not in r.headers


def test_duration_two_way(c):
    t = c.post("/v1/tasks", json={"title": "Durasi"}).json()
    # membuat blok mengisi estimate_min yang kosong
    b = c.post("/v1/blocks", json={"task_id": t["id"], "start": "2099-01-05T09:00:00+07:00",
                                        "end": "2099-01-05T10:30:00+07:00"}).json()
    assert c.get("/v1/tasks").json()[0]["estimate_min"] == 90
    # resize blok -> estimate ikut
    c.patch(f"/v1/blocks/{b['id']}", json={"end": "2099-01-05T11:00:00+07:00"})
    assert [x for x in c.get("/v1/tasks").json() if x["id"] == t["id"]][0]["estimate_min"] == 120
    # geser tanpa ubah durasi -> estimate tetap
    c.patch(f"/v1/blocks/{b['id']}", json={"start": "2099-01-05T13:00:00+07:00", "end": "2099-01-05T15:00:00+07:00"})
    # ketik estimate -> blok ikut
    c.patch(f"/v1/tasks/{t['id']}", json={"estimate_min": 45})
    blk = c.get("/v1/blocks?from=2099-01-01T00:00:00%2B07:00&to=2099-01-10T00:00:00%2B07:00").json()[0]
    assert blk["end"] == "2099-01-05T13:45:00+07:00"
    assert blk["end_ts"] - blk["start_ts"] == 45 * 60


def test_importance_default_and_complexity(c):
    t = c.post("/v1/tasks", json={"title": "Baru"}).json()
    assert t["priority"] == 2 and t["complexity"] is None
    t = c.patch(f"/v1/tasks/{t['id']}", json={"complexity": 3, "priority": 1}).json()
    assert t["complexity"] == 3 and t["priority"] == 1
    assert c.patch(f"/v1/tasks/{t['id']}", json={"complexity": 4}).status_code == 422
    assert c.patch(f"/v1/tasks/{t['id']}", json={"complexity": None}).json()["complexity"] is None


def test_new_task_default_duration(c):
    assert c.post("/v1/tasks", json={"title": "x"}).json()["estimate_min"] == 60
    assert c.post("/v1/tasks", json={"title": "y", "estimate_min": 30}).json()["estimate_min"] == 30


def test_focus_log(c):
    t = c.post("/v1/tasks", json={"title": "Fokus"}).json()
    f = c.post("/v1/focus", json={"id": "f1", "task_id": t["id"], "start_ts": 1000, "end_ts": 2500, "minutes": 25})
    assert f.status_code == 201 and f.json()["minutes"] == 25
    # kirim ulang (antrean offline) tidak menggandakan
    assert c.post("/v1/focus", json={"id": "f1", "task_id": t["id"], "start_ts": 1000, "end_ts": 2500, "minutes": 25}).json()["id"] == "f1"
    assert c.post("/v1/focus", json={"start_ts": 3000, "end_ts": 4500, "minutes": 25}).status_code == 201  # fokus umum
    assert c.post("/v1/focus", json={"start_ts": 3000, "end_ts": 2000, "minutes": 25}).status_code == 422
    s = c.get("/v1/sync", params={"since": 0}).json()
    assert len(s["focus"]) == 2


def test_kind_default_and_patch(c):
    t = c.post("/v1/tasks", json={"title": "Meeting"}).json()
    assert t["kind"] == "reminder"
    assert c.patch(f"/v1/tasks/{t['id']}", json={"kind": "work"}).json()["kind"] == "work"
    assert c.patch(f"/v1/tasks/{t['id']}", json={"kind": None}).json()["kind"] == "work"
    assert c.patch(f"/v1/tasks/{t['id']}", json={"kind": "lain"}).status_code == 422
    assert c.get("/v1/sync").json()["tasks"][0]["kind"] == "work"


def test_kind_migrates_old_db(tmp_path):
    import sqlite3
    path = str(tmp_path / "lama.db")
    con = sqlite3.connect(path)
    con.executescript(db.SCHEMA)
    con.execute("INSERT INTO tasks(id, title, created_at, updated_at, rev) VALUES ('t', 'Lama', 1, 1, 1)")
    con.commit(); con.close()
    db.reset_for_tests(path)
    assert db.get_con().execute("SELECT kind FROM tasks").fetchone()[0] == "reminder"


def test_delete_project_keep_or_delete_tasks(c):
    for mode in ("keep", "delete"):
        p = c.post("/v1/projects", json={"name": mode}).json()["id"]
        t = c.post("/v1/tasks", json={"title": mode, "project_id": p}).json()["id"]
        c.post("/v1/blocks", json={"task_id": t, "start": "2099-01-01T09:00:00+07:00", "end": "2099-01-01T10:00:00+07:00"})
        assert c.delete(f"/v1/projects/{p}" + ("?tasks=delete" if mode == "delete" else "")).status_code == 204
        s = c.get("/v1/sync").json()
        row = next(x for x in s["tasks"] if x["id"] == t)
        blk = next(x for x in s["blocks"] if x["task_id"] == t)
        assert row["deleted"] == blk["deleted"] == (mode == "delete")
        if mode == "keep":
            assert row["project_id"] is None
    assert c.delete(f"/v1/projects/{p}").status_code == 204  # sudah terhapus: aman diulang
    assert c.delete("/v1/projects/tidak-ada").status_code == 404
