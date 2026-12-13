"""Daily Life (server 0.7): hidrasi, tidur, preferensi."""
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


def test_hydration_idempotent_and_undo(c):
    a = c.post("/v1/hydration", json={"id": "h1", "ts": 1000, "sips": 1, "ml_per_sip": 20})
    assert a.status_code == 201 and a.json()["ml_per_sip"] == 20
    # kirim ulang dari antrean offline: tidak dobel
    again = c.post("/v1/hydration", json={"id": "h1", "ts": 1000, "sips": 1, "ml_per_sip": 20})
    assert again.status_code in (200, 201) and again.json()["id"] == "h1"
    c.post("/v1/hydration", json={"id": "h2", "ts": 1010, "sips": 3, "ml_per_sip": 25})
    rows = [r for r in c.get("/v1/sync").json()["hydration"] if not r["deleted"]]
    assert sorted(r["id"] for r in rows) == ["h1", "h2"]
    # ml per catatan tersimpan apa adanya (histori tidak ikut berubah)
    assert {r["id"]: r["ml_per_sip"] for r in rows} == {"h1": 20, "h2": 25}
    assert c.delete("/v1/hydration/h2").status_code == 204
    assert c.delete("/v1/hydration/h2").status_code == 204  # undo dua kali aman
    assert c.delete("/v1/hydration/tidak-ada").status_code == 404
    assert c.post("/v1/hydration", json={"ts": 1, "sips": 0, "ml_per_sip": 20}).status_code == 422


def test_sleep_single_active_and_wake(c):
    s1 = c.post("/v1/sleep/start", json={"id": "s-hp", "ts": 1_000_000}).json()
    # PC menekan Sleep juga (offline lalu sinkron): dapat sesi yang sama
    s2 = c.post("/v1/sleep/start", json={"id": "s-pc", "ts": 1_000_060}).json()
    assert s2["id"] == "s-hp" and s1["wake_ts"] is None
    assert c.post("/v1/sleep/s-hp/wake", json={"ts": 999_000}).status_code == 422  # bangun sebelum tidur
    w = c.post("/v1/sleep/s-hp/wake", json={"ts": 1_000_000 + 7 * 3600}).json()
    assert w["wake_ts"] == 1_000_000 + 7 * 3600
    # Wake dari perangkat lain setelahnya: tidak mengubah apa-apa
    assert c.post("/v1/sleep/s-hp/wake", json={"ts": 1_100_000}).json()["wake_ts"] == w["wake_ts"]
    # sesi baru boleh dimulai setelah yang lama selesai
    assert c.post("/v1/sleep/start", json={"id": "s3", "ts": 1_200_000}).json()["id"] == "s3"


def test_sleep_correction_and_manual(c):
    c.post("/v1/sleep/start", json={"id": "s", "ts": 23 * 3600})          # tombol 23.00
    c.post("/v1/sleep/s/wake", json={"ts": 30 * 3600 + 1800})              # tombol 06.30 (lewat tengah malam)
    r = c.patch("/v1/sleep/s", json={"actual_sleep_ts": 23 * 3600 + 1800, "actual_wake_ts": 30 * 3600 + 900}).json()
    assert r["actual_wake_ts"] - r["actual_sleep_ts"] == 6 * 3600 + 45 * 60  # 6 j 45 m
    assert r["sleep_ts"] == 23 * 3600  # waktu tombol asli tetap disimpan
    assert c.patch("/v1/sleep/s", json={"actual_wake_ts": 22 * 3600}).status_code == 422
    assert c.patch("/v1/sleep/s", json={"actual_sleep_ts": None}).json()["actual_sleep_ts"] is None
    # koreksi waktu bangun saat sesi masih berjalan ditolak
    c.post("/v1/sleep/start", json={"id": "aktif", "ts": 50 * 3600})
    assert c.patch("/v1/sleep/aktif", json={"actual_wake_ts": 56 * 3600}).status_code == 422
    # tambah sesi yang lupa dicatat
    m = c.post("/v1/sleep", json={"id": "m", "sleep_ts": 100 * 3600, "wake_ts": 107 * 3600}).json()
    assert m["source"] == "manual"
    assert c.post("/v1/sleep", json={"sleep_ts": 100, "wake_ts": 50}).status_code == 422
    assert c.post("/v1/sleep", json={"sleep_ts": 0, "wake_ts": 30 * 3600}).status_code == 422  # > 24 jam
    assert c.delete("/v1/sleep/m").status_code == 204


def test_prefs(c):
    assert c.put("/v1/prefs/hydration.ml_per_sip", json={"value": 25}).json()["value"] == "25"
    assert c.put("/v1/prefs/hydration.ml_per_sip", json={"value": 30}).json()["value"] == "30"
    assert c.put("/v1/prefs/hydration.target_ml", json={"value": 50}).status_code == 422
    assert c.put("/v1/prefs/lain", json={"value": 1}).status_code == 404
    prefs = {r["id"]: r["value"] for r in c.get("/v1/sync").json()["prefs"]}
    assert prefs == {"hydration.ml_per_sip": "30"}
