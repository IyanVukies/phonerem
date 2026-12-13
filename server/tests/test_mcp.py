"""Alur lengkap konektor Claude: OAuth (DCR + PKCE + login) lalu panggil tool MCP."""
import base64
import hashlib
import json
import secrets
from urllib.parse import parse_qs, urlparse

import pytest
from fastapi.testclient import TestClient

from app import auth, db
from app.main import app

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
    assert {"hari_ini", "daftar_task", "buat_task", "ubah_task", "jadwalkan", "geser_jadwal", "analisis_prioritas", "rekap_minggu"} <= names
    assert not any("hapus" in n or "delete" in n for n in names)

    # task buatan Claude muncul di REST API (sumber yang sama dengan HP & PC)
    rest_tok = c.post("/v1/auth/login", json={"username": "tegar", "password": "rahasia-panjang-123", "device": "tes"}).json()["token"]
    c.post("/v1/projects", json={"name": "Tesis", "color": "#D97757"}, headers={"Authorization": f"Bearer {rest_tok}"})
    task = _tool(c, at, "buat_task", {"judul": "Revisi Bab 3", "project": "tesis", "deadline": "2099-01-09",
                                      "kepentingan": "tinggi", "complexity": "berat"})
    assert task["project"] == "Tesis" and task["durasi_menit"] == 60 and task["impact_complexity"] == "Major Work"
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
