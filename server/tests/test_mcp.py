"""Alur lengkap konektor Claude: OAuth (DCR + PKCE + login) lalu panggil tool MCP."""
import base64
import hashlib
import json
import secrets
from datetime import datetime
from urllib.parse import parse_qs, urlparse

import pytest
from fastapi.testclient import TestClient

from app import auth, db, plan as L, repeat
from app.main import app
from app.mcp_server import TZ

CB = "https://claude.ai/api/mcp/auth_callback"
MCP_HEADERS = {"Accept": "application/json, text/event-stream", "Content-Type": "application/json",
               "MCP-Protocol-Version": "2025-06-18"}


@pytest.fixture()
def c(tmp_path, monkeypatch):
    db.reset_for_tests(str(tmp_path / "t.db"))
    monkeypatch.setattr(auth.time, "sleep", lambda s: None)
    auth.create_user("tegar", "rahasia-panjang-123")
    with TestClient(app) as client:
        yield client


def _oauth(c) -> dict:
    reg = c.post("/register", json={"redirect_uris": [CB], "client_name": "Claude", "token_endpoint_auth_method": "none",
                                    "grant_types": ["authorization_code", "refresh_token"], "response_types": ["code"]})
    assert reg.status_code == 201, reg.text
    cid = reg.json()["client_id"]
    verifier = secrets.token_urlsafe(48)
    challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).rstrip(b"=").decode()
    r = c.get("/authorize", params={"response_type": "code", "client_id": cid, "redirect_uri": CB, "state": "abc",
                                    "code_challenge": challenge, "code_challenge_method": "S256", "scope": "pengingat"},
              follow_redirects=False)
    assert r.status_code == 302, r.text
    req = parse_qs(urlparse(r.headers["location"]).query)["req"][0]
    page = c.get("/oauth/login", params={"req": req})
    assert page.status_code == 200 and "Izinkan" in page.text
    bad = c.post("/oauth/login", data={"req": req, "username": "tegar", "password": "salah"}, follow_redirects=False)
    assert bad.status_code == 200 and "salah" in bad.text
    ok = c.post("/oauth/login", data={"req": req, "username": "tegar", "password": "rahasia-panjang-123"}, follow_redirects=False)
    assert ok.status_code == 302 and ok.headers["location"].startswith(CB)
    q = parse_qs(urlparse(ok.headers["location"]).query)
    assert q["state"] == ["abc"]
    tok = c.post("/token", data={"grant_type": "authorization_code", "code": q["code"][0], "redirect_uri": CB,
                                 "client_id": cid, "code_verifier": verifier})
    assert tok.status_code == 200, tok.text
    # kode hanya sekali pakai
    again = c.post("/token", data={"grant_type": "authorization_code", "code": q["code"][0], "redirect_uri": CB,
                                   "client_id": cid, "code_verifier": verifier})
    assert again.status_code == 400
    return {"client_id": cid, **tok.json()}


def _rpc(c, token, method, params=None, id_=1):
    r = c.post("/mcp", headers={**MCP_HEADERS, "Authorization": f"Bearer {token}"},
               json={"jsonrpc": "2.0", "id": id_, "method": method, "params": params or {}})
    assert r.status_code == 200, r.text
    return r.json()


def _tool(c, token, name, args=None):
    res = _rpc(c, token, "tools/call", {"name": name, "arguments": args or {}})["result"]
    assert not res.get("isError"), res
    return res.get("structuredContent") or json.loads(res["content"][0]["text"])


def test_discovery_and_unauthorized(c):
    r = c.post("/mcp", headers=MCP_HEADERS, json={"jsonrpc": "2.0", "id": 1, "method": "tools/list"})
    assert r.status_code == 401 and "resource_metadata" in r.headers["www-authenticate"]
    prm = c.get("/.well-known/oauth-protected-resource/mcp").json()
    assert prm["authorization_servers"] and prm["resource"].endswith("/mcp")
    meta = c.get("/.well-known/oauth-authorization-server").json()
    assert meta["code_challenge_methods_supported"] == ["S256"]
    assert meta["registration_endpoint"].endswith("/register")
    # redirect selain Claude/localhost ditolak
    bad = c.post("/register", json={"redirect_uris": ["https://evil.example/cb"], "token_endpoint_auth_method": "none"})
    assert bad.status_code == 400
    # REST API HP/PC tetap jalan di proses yang sama
    assert c.get("/health").json()["ok"] is True


def test_full_flow_tools_and_refresh(c):
    t = _oauth(c)
    at = t["access_token"]
    _rpc(c, at, "initialize", {"protocolVersion": "2025-06-18", "capabilities": {}, "clientInfo": {"name": "tes", "version": "1"}})
    names = {x["name"] for x in _rpc(c, at, "tools/list")["result"]["tools"]}
    assert {"hari_ini", "daftar_task", "buat_task", "ubah_task", "jadwalkan", "geser_jadwal", "analisis_prioritas", "rekap_minggu",
            "daftar_loop", "daftar_project", "detail_project", "tinjau_project", "buat_project", "ubah_project", "tambah_milestone", "ubah_milestone",
            "catat_project", "tandai_menunggu", "selesai_menunggu", "usul_cicil", "pasang_cicil"} <= names
    assert not any("hapus" in n or "delete" in n for n in names)

    # task buatan Claude muncul di REST API (sumber yang sama dengan HP & PC)
    rest_tok = c.post("/v1/auth/login", json={"username": "tegar", "password": "rahasia-panjang-123", "device": "tes"}).json()["token"]
    c.post("/v1/projects", json={"name": "Tesis", "color": "#D97757"}, headers={"Authorization": f"Bearer {rest_tok}"})
    task = _tool(c, at, "buat_task", {"judul": "Revisi Bab 3", "project": "tesis", "deadline": "2099-01-09",
                                      "kepentingan": "tinggi", "complexity": "berat"})
    # `project` berisi nama Loop (istilah lama) tetap diterima; balasannya memakai istilah baru
    assert task["loop"] == "Tesis" and "project" not in task and task["durasi_menit"] == 60 and task["impact_complexity"] == "Major Work"
    rest = c.get("/v1/tasks", headers={"Authorization": f"Bearer {rest_tok}"}).json()
    assert [x["title"] for x in rest] == ["Revisi Bab 3"] and rest[0]["priority"] == 1 and rest[0]["complexity"] == 3

    s = _tool(c, at, "jadwalkan", {"task_id": task["id"], "mulai": "2099-01-05T09:30", "durasi_menit": 90})
    assert s["mulai"].endswith("09.30") and s["selesai"] == "11.00"
    moved = _tool(c, at, "geser_jadwal", {"sesi_id": s["sesi_id"], "mulai": "2099-01-05T13:00"})
    assert moved["selesai"] == "14.30"
    sub = _tool(c, at, "tambah_subtask", {"task_id": task["id"], "judul": "Diagram alir"})
    assert _tool(c, at, "centang_subtask", {"subtask_id": sub["id"]})["selesai"] is True
    upd = _tool(c, at, "ubah_task", {"task_id": task["id"], "status": "jalan", "kepentingan": "rendah"})
    assert upd["status"] == "Sedang jalan" and upd["subtask"] == "1/1"
    pa = _tool(c, at, "analisis_prioritas", {})
    assert [x["judul"] for x in pa["impact_complexity"]["Low Value"]] == ["Revisi Bab 3"]
    assert pa["progress"] == {"done": 0, "total": 1, "pct": 0}
    assert _tool(c, at, "detail_task", {"task_id": task["id"]})["sesi"][0]["sesi_id"] == s["sesi_id"]
    assert "minggu" in _tool(c, at, "rekap_minggu", {})
    assert "tanggal" in _tool(c, at, "hari_ini", {})

    prompts = _rpc(c, at, "prompts/list")["result"]["prompts"]
    assert any(p["name"] == "weekly_review" for p in prompts)

    # refresh token diputar; yang lama tidak bisa dipakai lagi, access lama ikut dicabut
    r1 = c.post("/token", data={"grant_type": "refresh_token", "refresh_token": t["refresh_token"], "client_id": t["client_id"]})
    assert r1.status_code == 200, r1.text
    r2 = c.post("/token", data={"grant_type": "refresh_token", "refresh_token": t["refresh_token"], "client_id": t["client_id"]})
    assert r2.status_code == 400
    old = c.post("/mcp", headers={**MCP_HEADERS, "Authorization": f"Bearer {at}"}, json={"jsonrpc": "2.0", "id": 9, "method": "tools/list"})
    assert old.status_code == 401
    assert _rpc(c, r1.json()["access_token"], "tools/list")["result"]["tools"]


def test_rest_token_cannot_use_mcp(c):
    rest_tok = c.post("/v1/auth/login", json={"username": "tegar", "password": "rahasia-panjang-123", "device": "tes"}).json()["token"]
    r = c.post("/mcp", headers={**MCP_HEADERS, "Authorization": f"Bearer {rest_tok}"}, json={"jsonrpc": "2.0", "id": 1, "method": "tools/list"})
    assert r.status_code == 401


# ------------------------------------------------------------------ Loop & Project (0.9)
@pytest.fixture()
def m(c):
    """(tool, rest, err): panggil tool, REST API, dan tool yang diharapkan gagal."""
    at = _oauth(c)["access_token"]
    tok = c.post("/v1/auth/login", json={"username": "tegar", "password": "rahasia-panjang-123", "device": "tes"}).json()["token"]
    h = {"Authorization": f"Bearer {tok}"}

    def tool(name, **a):
        r = _tool(c, at, name, a)
        return r["result"] if isinstance(r, dict) and set(r) == {"result"} else r

    def err(name, **a):
        r = _rpc(c, at, "tools/call", {"name": name, "arguments": a})["result"]
        assert r.get("isError"), r
        return r["content"][0]["text"]
    rest = lambda method, path, body=None: c.request(method, "/v1/" + path, json=body, headers=h).json()
    rest("POST", "projects", {"id": "L", "name": "Lab"})
    rest("POST", "projects", {"id": "K", "name": "Kuliah"})
    return tool, rest, err


def _in(days):
    return L.add_days(datetime.now(TZ).date().isoformat(), days)


def _age(days):
    """Tuakan semua data supaya kondisi macet bisa diuji."""
    with db.tx() as con:
        for t in ("plans", "tasks"):
            con.execute(f"UPDATE {t} SET created_at = created_at - ?", (days * 86400_000,))
        con.execute("UPDATE blocks SET start_ts = start_ts - ?, end_ts = end_ts - ?", (days * 86400, days * 86400))


def test_mcp_project_flow(m):
    tool, rest, err = m
    p = tool("buat_project", loop="lab", nama="Lab TPS", target=_in(60),
             milestones=[{"judul": "Prototipe", "jam": 12}, {"judul": "Integrasi", "jam": 8}, {"judul": "Trial"}],
             langkah_pertama="Tes baca tag", langkah_pertama_mulai=_in(1) + "T19:00", langkah_pertama_menit=120)
    assert (p["loop"], p["status"], p["langkah_berikutnya"]["judul"], p["sisa_hari"]) == ("Lab", "aman", "Tes baca tag", 60)
    assert [x["target"] for x in p["milestones"]] == [_in(20), _in(40), _in(60)]
    assert p["milestones"][0]["jam"] == {"estimasi": 12.0, "sudah": 0.0, "terjadwal": 2.0, "belum_terjadwal": 10.0}
    assert "tidak ditemukan" in err("buat_project", loop="Rumah", nama="x")
    assert err("buat_project", loop="Lab", nama="x", langkah_pertama="y", langkah_pertama_mulai="2020-01-01T09:00")
    assert len(rest("GET", "plans")) == 1

    assert {x["nama"]: (x["task_aktif"], x["project_aktif"]) for x in tool("daftar_loop")} == {"Lab": (1, 1), "Kuliah": (0, 0)}
    assert [x["nama"] for x in tool("daftar_project")] == ["Lab TPS"] and tool("daftar_project", loop="Kuliah") == []

    t = tool("buat_task", judul="Program stok", project="lab tps", milestone="proto")
    assert (t["loop"], t["project"], t["milestone"]) == ("Lab", "Lab TPS", "Prototipe")
    assert [x["judul"] for x in tool("daftar_task", project="Lab TPS", cari="stok")] == ["Program stok"]
    assert tool("ubah_task", task_id=t["id"], milestone="integrasi")["milestone"] == "Integrasi"
    lepas = tool("ubah_task", task_id=t["id"], project="")
    assert lepas["loop"] == "Lab" and "project" not in lepas

    a = tool("catat_project", project="Lab TPS", isi="Satu rak", jenis="keputusan", alasan="hemat")
    b = tool("catat_project", project="Lab TPS", isi="Dua rak", jenis="keputusan", menggantikan=a["id"])
    assert err("catat_project", project="Lab TPS", isi="Repo", jenis="tautan")
    assert err("catat_project", project="Lab TPS", isi="x", menggantikan="tidak-ada") and len(rest("GET", "sync")["notes"]) == 2
    d = tool("detail_project", project="Lab TPS")
    assert {n["isi"]: n.get("digantikan_oleh") for n in d["catatan"]} == {"Satu rak": b["id"], "Dua rak": None}

    ms = tool("tambah_milestone", project="Lab TPS", judul="Laporan", jam=1.5)
    assert ms["jam"]["estimasi"] == 1.5 and ms["target"] is None
    assert tool("ubah_milestone", milestone_id=ms["id"], target=_in(70), selesai=True)["selesai"] is True
    assert tool("detail_project", project="Lab TPS")["milestone_selesai"] == "1/4"

    u = tool("ubah_project", project="Lab TPS", nama="Lab TPS 2", target=_in(90), jeda_sampai=_in(10))
    assert (u["nama"], u["sisa_hari"], u["status"]) == ("Lab TPS 2", 90, "jeda")
    assert tool("ubah_project", project="Lab TPS 2", jeda_sampai="")["status"] != "jeda"
    assert tool("ubah_project", project="Lab TPS 2", loop="Kuliah")["loop"] == "Kuliah"
    tool("ubah_project", project="Lab TPS 2", selesai=True)
    assert rest("GET", "sync")["plans"][0]["done_at"] and err("ubah_project", project="Lab TPS 2")


def test_mcp_waiting(m):
    tool, rest, err = m
    t = tool("buat_task", judul="Tag stiker", loop="Lab", deadline=_in(-2))
    assert len(tool("hari_ini")["lewat_deadline"]) == 1
    assert "siapa" in err("tandai_menunggu", task_id=t["id"])
    w = tool("tandai_menunggu", task_id=t["id"], siapa="Budi", apa="tag stiker")["menunggu"]
    assert w == {"siapa": "Budi", "apa": "tag stiker", "sejak": _in(0), "tagih": L.add_workdays(_in(0), 3), "sudah_ditagih": 0}
    h = tool("hari_ini")
    assert h["lewat_deadline"] == [] and h["perlu_ditagih"] == []
    pa = tool("analisis_prioritas")
    assert not any(pa["eisenhower"].values()) and not any(pa["impact_complexity"].values())
    tool("tandai_menunggu", task_id=t["id"], tagih=_in(0))
    assert [x["judul"] for x in tool("hari_ini")["perlu_ditagih"]] == ["Tag stiker"]
    w = tool("tandai_menunggu", task_id=t["id"], sudah_ditagih=True)["menunggu"]
    assert w["sudah_ditagih"] == 1 and w["tagih"] == L.add_workdays(_in(0), 3) and w["siapa"] == "Budi"
    assert "menunggu" not in tool("selesai_menunggu", task_id=t["id"])
    assert err("tandai_menunggu", task_id="tidak-ada", siapa="x")


def test_mcp_health_reasons(m):
    tool, rest, err = m
    tool("buat_project", loop="Kuliah", nama="Sehat", langkah_pertama="a", langkah_pertama_mulai=_in(20) + "T09:00")
    tool("buat_project", loop="Kuliah", nama="Macet", langkah_pertama="b")
    kurang = tool("buat_project", loop="Lab", nama="Kurang", milestones=[{"judul": "Integrasi", "jam": 400, "target": _in(5)}],
                  langkah_pertama="c", langkah_pertama_mulai=_in(20) + "T13:00")
    tunggu = tool("buat_project", loop="Lab", nama="Tunggu", langkah_pertama="d")
    tool("tandai_menunggu", task_id=tunggu["task_terbuka"][0]["id"], siapa="Budi")
    jeda = tool("buat_project", loop="Lab", nama="Jeda")
    rest("PATCH", f"plans/{jeda['id']}", {"paused_until": _in(30)})
    status = lambda: {x["nama"]: x["status"] for x in tool("daftar_project")}
    assert status() == {"Sehat": "aman", "Macet": "aman", "Kurang": "cek", "Tunggu": "tunggu", "Jeda": "jeda"}
    _age(9)
    assert status() == {"Sehat": "aman", "Macet": "macet", "Kurang": "cek", "Tunggu": "tunggu", "Jeda": "jeda"}
    r = tool("tinjau_project")
    assert [x["nama"] for x in r] == ["Macet", "Kurang"]
    assert r[0]["alasan"] == ["Sudah 9 hari tanpa langkah berikutnya"] and r[0]["langkah_berikutnya"] is None
    assert r[1]["alasan"][0].startswith("Milestone “Integrasi” kurang ")
    rest("PATCH", f"milestones/{kurang['milestones'][0]['id']}", {"target": _in(-3)})
    for _ in range(2):
        tool("tandai_menunggu", task_id=tunggu["task_terbuka"][0]["id"], sudah_ditagih=True)
    r = {x["nama"]: x["alasan"] for x in tool("tinjau_project")}
    assert r["Kurang"] == ["Milestone “Integrasi” lewat target 3 hari"]
    assert r["Tunggu"] == ["“d” sudah 2 kali ditagih ke Budi, belum ada balasan"]


def test_mcp_cicil(m):
    tool, rest, err = m
    p = tool("buat_project", loop="Lab", nama="TPS", milestones=[{"judul": "Prototipe", "jam": 7, "target": _in(21)},
                                                                {"judul": "Integrasi", "jam": 60, "target": _in(35)}, {"judul": "Trial"}])
    a, b, trial = p["milestones"]
    # hari pertama yang mungkin sudah terisi: usulan harus menghindarinya
    first = tool("usul_cicil", milestone_id=a["id"])["sesi"][0]["mulai"]
    rest("POST", "blocks", {"title": "Rapat", "start": first + ":00+07:00", "end": first[:11] + "23:59:00+07:00"})
    before = rest("GET", "sync")
    u = tool("usul_cicil", milestone_id=a["id"])
    assert rest("GET", "sync") == before  # usulan tidak menyimpan apa pun
    assert u["muat"] and [s["durasi_menit"] for s in u["sesi"]] == [120, 120, 120, 60] and first not in [s["mulai"] for s in u["sesi"]]
    x = tool("usul_cicil", milestone_id=b["id"])
    assert not x["muat"] and x["kurang"] and x["pilihan"][-1]["cara"].startswith("Target milestone mundur")
    assert min(s["mulai"] for s in x["sesi"]) > a["target"]  # setelah target milestone sebelumnya
    assert "perkiraan jam" in err("usul_cicil", milestone_id=trial["id"])
    kecil = tool("usul_cicil", milestone_id=a["id"], menit_per_sesi=60, hari=["senin"])
    assert {s["hari"] for s in kecil["sesi"]} == {"Senin"} and not kecil["muat"]

    # satu sesi salah = tidak ada yang masuk
    sesi = [{k: s[k] for k in ("mulai", "durasi_menit")} for s in u["sesi"]]
    assert err("pasang_cicil", milestone_id=a["id"], sesi=[*sesi, {"mulai": "2020-01-01T09:00", "durasi_menit": 60}])
    assert rest("GET", "sync")["rev"] == before["rev"]
    r = tool("pasang_cicil", milestone_id=a["id"], sesi=sesi)
    assert r["terpasang"] == 4 and r["milestone"]["jam"]["belum_terjadwal"] == 0
    again = tool("pasang_cicil", milestone_id=a["id"], sesi=sesi)
    assert (again["terpasang"], again["sudah_ada"], again["task_id"]) == (0, 4, r["task_id"])
    [t] = [t for t in rest("GET", "tasks") if t["milestone_id"] == a["id"]]
    assert (t["title"], t["kind"], t["estimate_min"], t["plan_id"], t["project_id"]) == ("Prototipe", "work", 120, p["id"], "L")
    lain = tool("buat_task", judul="lepas", loop="Lab")
    assert "bukan milik" in err("pasang_cicil", milestone_id=a["id"], sesi=sesi, task_id=lain["id"])


# ------------------------------------------------------------------ berulang, kapasitas, angka mingguan (0.10)
def test_mcp_berulang(m, monkeypatch):
    tool, rest, err = m
    r = tool("buat_berulang", judul="Olahraga", ulangi="harian", jam="23:30", durasi_menit=15, loop="Lab", dering_menit_sebelum=5)
    assert (r["aturan"], r["loop"], r["berikutnya"], r["dering"]) == ("Tiap hari, 23.30", "Lab", [_in(0), _in(1), _in(2)], "5 menit sebelum")
    assert len(rest("GET", "tasks")) == 14
    [t] = tool("daftar_task")  # hanya yang sekarang
    assert t["berulang"] == {"berulang_id": r["id"], "aturan": "Tiap hari, 23.30", "tanggal": _in(0)}
    assert {x["nama"]: x["task_aktif"] for x in tool("daftar_loop")} == {"Lab": 1, "Kuliah": 0}
    pa = tool("analisis_prioritas")
    assert pa["progress"]["total"] == 1 and sum(map(len, pa["eisenhower"].values())) == 1
    assert [s["judul"] for s in tool("hari_ini", tanggal=_in(3))["sesi"]] == ["Olahraga"]  # jadwal tetap memakai semua sesi
    tool("ubah_task", task_id=t["id"], status="selesai")
    assert [x["berulang"]["tanggal"] for x in tool("daftar_task")] == [_in(1)]

    u = tool("ubah_berulang", berulang="olah", judul="Lari", ulangi="mingguan", hari=["senin", "kamis"], jam="06:00", dering_menit_sebelum=0)
    assert (u["judul"], u["aturan"], u["dering"]) == ("Lari", "Tiap Sen dan Kam, 06.00", "tanpa dering")
    assert tool("ubah_berulang", berulang="Lari", jeda=True)["berikutnya"] == [] and tool("daftar_berulang")[0]["dijeda"] is True
    assert len(tool("ubah_berulang", berulang="Lari", jeda=False, jam="")["berikutnya"]) == 3 and tool("daftar_berulang", loop="Kuliah") == []
    assert "hari" in err("buat_berulang", judul="x", ulangi="mingguan") and "Tidak ada yang diubah" in err("ubah_berulang", berulang="Lari")
    assert "tidak ditemukan" in err("ubah_berulang", berulang="Renang", jeda=True)

    a = tool("buat_task", judul="Laporan", loop="Kuliah", catatan="isi", durasi_menit=45)
    b = tool("buat_berulang", judul="Laporan bulanan", ulangi="bulanan", tanggal=31, task_id=a["id"])
    assert (b["aturan"], b["loop"], b["catatan"], b["durasi_menit"]) == ("Tiap akhir bulan", "Kuliah", "isi", 45)
    assert tool("detail_task", task_id=a["id"])["berulang"]["berulang_id"] == b["id"]
    assert err("buat_berulang", judul="x", ulangi="harian", task_id="tidak-ada")


def test_mcp_peringatan_kapasitas(m):
    tool, rest, err = m
    d = next(_in(i) for i in range(2, 9) if L.dow(_in(i)) == 3)  # Rabu
    n = L.add_days(d, 1)
    t = tool("buat_task", judul="Bab 3")["id"]
    rest("POST", "blocks", {"title": "Kelas", "start": f"{d}T08:00:00+07:00", "end": f"{d}T13:00:00+07:00"})
    assert "peringatan" not in tool("jadwalkan", task_id=t, mulai=f"{d}T13:00", durasi_menit=60)  # pas 6 jam
    rest("POST", "blocks", {"title": "Bentrok", "start": f"{n}T19:30:00+07:00", "end": f"{n}T20:00:00+07:00"})
    s = tool("jadwalkan", task_id=t, mulai=f"{d}T19:00", durasi_menit=90)
    lain = L.add_days(d, 2)
    assert "sudah 6 jam. Dengan ini jadi 7,5 dari 6 jam." in s["peringatan"] and s["peringatan"].endswith(f"({lain}).")
    assert "peringatan" not in tool("geser_jadwal", sesi_id=s["sesi_id"], mulai=f"{lain}T19:00")
    assert "peringatan" in tool("geser_jadwal", sesi_id=s["sesi_id"], mulai=f"{d}T20:00")
    assert rest("PUT", "prefs/cap.weekday", {"value": 0})["value"] == "0"
    assert "peringatan" not in tool("geser_jadwal", sesi_id=s["sesi_id"], mulai=f"{d}T21:00")
    assert "detail" in rest("PUT", "prefs/cap.weekend", {"value": 1441})


def test_mcp_cicil_kapasitas(m):
    tool, rest, err = m
    p = tool("buat_project", loop="Lab", nama="TPS", milestones=[{"judul": "A", "jam": 4, "target": _in(30)}])
    a = p["milestones"][0]["id"]
    first = tool("usul_cicil", milestone_id=a)["sesi"][0]["mulai"]
    # pagi sudah 5 jam: tidak bentrok dengan jam cicil, tapi 5 + 2 lewat dari 6
    h = "14" if first.endswith("09:00") else "08"
    rest("POST", "blocks", {"title": "Kelas", "start": f"{first[:10]}T{h}:00:00+07:00", "end": f"{first[:10]}T{int(h) + 5}:00:00+07:00"})
    assert first[:10] not in [s["mulai"][:10] for s in tool("usul_cicil", milestone_id=a)["sesi"]]
    for k in ("cap.weekday", "cap.weekend"):
        rest("PUT", f"prefs/{k}", {"value": 480})
    assert tool("usul_cicil", milestone_id=a)["sesi"][0]["mulai"] == first


def test_mcp_rekap_angka(m, monkeypatch):
    tool, rest, err = m
    t = tool("buat_berulang", judul="Baca", ulangi="harian", loop="Lab") and tool("daftar_task")[0]
    now = int(datetime.now(TZ).timestamp())
    rest("POST", "focus", {"task_id": t["id"], "start_ts": now - 1500, "end_ts": now, "minutes": 25})
    rest("POST", "focus", {"start_ts": now - 60, "end_ts": now, "minutes": 1})
    rest("POST", "focus", {"start_ts": now - 7 * 86400 - 60, "end_ts": now - 7 * 86400, "minutes": 9})
    x = tool("buat_task", judul="x")
    tool("ubah_task", task_id=x["id"], status="selesai")
    want = {"task_selesai": 1, "task_selesai_minggu_lalu": 0, "menit_fokus": 26, "menit_fokus_minggu_lalu": 9,
            "fokus_per_loop": [{"loop": "Lab", "menit": 25}, {"loop": "Umum", "menit": 1}]}
    r = tool("rekap_minggu")
    assert r["angka"] == want and r["pomodoro"]["menit_fokus"] == 26
    with db.tx() as con:  # besoknya pengulangan itu terlewat: fokusnya tetap milik Lab
        repeat.roll(con, _in(1))
    assert rest("GET", "sync")["tasks"] and tool("rekap_minggu")["angka"] == want


def test_mcp_berulang_dari_task_dengan_mulai_lampau(m):
    tool, rest, _ = m
    t = tool("buat_task", judul="Lari")
    tool("buat_berulang", judul="Lari", ulangi="harian", tiap=3, mulai=_in(-7), task_id=t["id"])  # iramanya tetap: -7, -4, -1, 2
    assert next(x for x in rest("GET", "tasks") if x["id"] == t["id"])["repeat_date"] == _in(2)
