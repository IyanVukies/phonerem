"""Task berulang (server 0.10): tanggal, pembuatan, yang terlewat, ubah/hapus/pulihkan, perangkat offline."""
import json
import os
import subprocess
import sys
import threading
from datetime import datetime
from pathlib import Path

import pytest
from fastapi.testclient import TestClient
from test_manage import lab, login, mk, sesi, snapshot, state

from app import auth, db, repeat, store
from app.main import app

ROOT = Path(__file__).resolve().parents[2]
CASES = json.loads((ROOT / "shared" / "repeat_cases.json").read_text())
MON = "2099-01-05"  # Senin
PW = "rahasia-panjang-123"


@pytest.mark.parametrize("k", CASES["dates"], ids=lambda k: k["name"])
def test_dates(k):
    assert repeat.dates(k["rule"], k["from"], k["to"]) == k["expect"]
    if k["rule"].get("days"):  # bentuk teks seperti di database
        assert repeat.dates({**k["rule"], "days": ",".join(map(str, k["rule"]["days"]))}, k["from"], k["to"]) == k["expect"]
    assert repeat.last(k["rule"], k["to"]) == (k["expect"][-1] if k["expect"] else None)


@pytest.mark.parametrize("k", CASES["label"], ids=lambda k: k["text"])
def test_label(k):
    assert repeat.label(k["rule"]) == k["text"]


def test_visible():
    v = CASES["visible"]
    assert [t["id"] for t in repeat.visible(v["tasks"], v["today"])] == v["visible"]
    assert {t["id"] for t in repeat.visible(v["tasks"][::-1], v["today"])} == set(v["visible"])


def test_last_jauh_ke_belakang():
    r = {"freq": "month", "every": 12, "month_day": 31, "start_date": "2020-02-01"}
    assert repeat.last(r, "2027-01-15") == "2026-02-28" and repeat.last(r, "2020-02-28") is None
    assert repeat.last({"freq": "day", "every": 1, "start_date": "2000-01-01", "until": "2001-01-01"}, "2027-01-01") == "2001-01-01"


# ------------------------------------------------------------------ alat bantu
class Clock:
    def __init__(self, mp):
        self.mp = mp
        self(MON)

    def __call__(self, day, jam="08:00"):
        ts = int(datetime.fromisoformat(f"{day}T{jam}:00+07:00").timestamp() * 1000)
        self.mp.setattr(repeat, "today", lambda: day)
        self.mp.setattr(db, "now_ms", lambda: ts)


@pytest.fixture()
def at(monkeypatch):
    return Clock(monkeypatch)


@pytest.fixture()
def c(tmp_path, monkeypatch, at):
    db.reset_for_tests(str(tmp_path / "t.db"))
    monkeypatch.setattr(auth.time, "sleep", lambda s: None)
    auth.create_user("tegar", PW)
    return login(TestClient(app), "PC")


def rule(c, **k):
    return mk(c, "repeats", **{"id": "R", "title": "Olahraga", "freq": "day", **k})


def occ(c, rid="R", **want):
    """{tanggal: task} yang masih ada."""
    return {t["repeat_date"]: t for t in state(c)["tasks"].values()
            if t["repeat_id"] == rid and not t["deleted"] and all(t[k] == v for k, v in want.items())}


def tid(d, rid="R"):
    return repeat.ids(rid, d)[0]


def bid(d, rid="R"):
    return repeat.ids(rid, d)[1]


def ok(r):
    assert r.status_code < 300, r.text
    return r.json() if r.content else None


# ------------------------------------------------------------------ buat
def test_buat_dengan_jam(c):
    r = mk(c, "repeats", id="R", title="Kelas", freq="week", days=[4, 1], time="19:00", estimate_min=90, ring_lead_min=5, notes="bawa laptop", priority=1)
    assert r["repeat"]["days"] == "1,4" and r["repeat"]["start_date"] == MON and r["repeat"]["skips"] == "" and r["repeat"]["paused"] is False
    assert [t["id"] for t in r["tasks"]] == ["rt-R-20990105", "rt-R-20990108", "rt-R-20990112", "rt-R-20990115"]
    t, b = r["tasks"][0], r["blocks"][0]
    assert (t["due"], t["estimate_min"], t["notes"], t["priority"], t["repeat_own"], t["missed"]) == (None, 90, "bawa laptop", 1, False, False)
    assert (b["id"], b["task_id"], b["start"], b["end"], b["ring"], b["ring_lead_min"]) == (
        "rb-R-20990105", t["id"], "2099-01-05T19:00:00+07:00", "2099-01-05T20:30:00+07:00", True, 5)
    assert b["end_ts"] - b["start_ts"] == 5400 and len(r["blocks"]) == 4
    assert [x["id"] for x in ok(c.get("/v1/repeats"))] == ["R"]
    # aplikasi lama: task dan sesi biasa
    assert len(ok(c.get("/v1/tasks"))) == 4
    assert [x["task_title"] for x in ok(c.get("/v1/today", params={"date": MON}))["blocks"]] == ["Kelas"]
    # kiriman ulang tidak membuat apa pun
    rev = state(c)["rev"]
    again = c.post("/v1/repeats", json={"id": "R", "title": "lain", "freq": "day"})
    assert again.status_code == 200 and again.json() == r and state(c)["rev"] == rev


def test_buat_tanpa_jam(c):
    r = rule(c, every=3, until="2099-01-11")
    assert [(t["repeat_date"], t["due"], t["estimate_min"]) for t in r["tasks"]] == [(d, d, None) for d in ("2099-01-05", "2099-01-08", "2099-01-11")]
    assert r["blocks"] == []
    assert mk(c, "repeats", title="x", freq="day", time="07:00")["blocks"][0]["end"] == "2099-01-05T08:00:00+07:00"  # kosong = 60 menit


@pytest.mark.parametrize("body", [
    {"freq": "week"}, {"freq": "week", "days": []}, {"freq": "week", "days": [7]}, {"freq": "month"}, {"freq": "year"}, {"every": 0}, {"every": 13},
    {"time": "24:00"}, {"time": "7:00"}, {"until": "2099-01-01"}, {"start_date": "9999-12-31"}, {"project_id": "tidak-ada"}, {"task_id": "tidak-ada"}])
def test_masukan_salah(c, body):
    assert c.post("/v1/repeats", json={"title": "x", "freq": "day", **body}).status_code == 422
    assert ok(c.get("/v1/repeats")) == [] and ok(c.get("/v1/tasks")) == []


def test_akhir_bulan(c, at):
    rule(c, freq="month", month_day=31)
    assert occ(c) == {}
    at("2099-01-18")
    assert list(occ(c)) == ["2099-01-31"]
    at("2099-02-15")
    assert sorted(occ(c)) == ["2099-01-31", "2099-02-28"]
    at("2099-02-28")
    assert sorted(occ(c)) == ["2099-02-28"]


def test_jadikan_task_yang_ada(c):
    lab(c)  # T2 di Loop L dengan sesi Sen 5 Jan 09.00-10.00
    t = {"title": "Beli kabel", "project_id": "L", "task_id": "T2", "estimate_min": 60}
    r = rule(c, freq="week", days=[1], time="09:00", **t)
    assert [(x["id"], x["repeat_date"], x["repeat_own"]) for x in r["tasks"]] == [("T2", MON, False), (tid("2099-01-12"), "2099-01-12", False)]
    assert [b["id"] for b in r["blocks"]] == ["B2", bid("2099-01-12")]
    assert c.post("/v1/repeats", json={"id": "R", "freq": "week", "days": [1], **t}).status_code == 200
    assert c.post("/v1/repeats", json={"freq": "day", **t}).status_code == 422  # sudah berulang
    # sesinya ikut aturan seperti yang lain
    ok(c.patch("/v1/repeats/R", json={"time": "10:00"}))
    assert {b["start"][11:16] for b in state(c)["blocks"].values() if b["task_id"] in ("T2", tid("2099-01-12")) and not b["deleted"]} == {"10:00"}
    assert len([b for b in state(c)["blocks"].values() if b["task_id"] == "T2"]) == 1


def test_jadikan_task_sesi_beda_jam_dan_tanpa_sesi(c):
    lab(c)
    r = rule(c, task_id="T2", time="20:00")
    assert r["tasks"][0]["id"] == "T2" and r["tasks"][0]["repeat_own"] is True and [b["id"] for b in r["blocks"] if b["task_id"] == "T2"] == ["B2"]
    mk(c, "tasks", id="T9", title="polos", due="2099-03-01")
    r = rule(c, id="Q", task_id="T9", time="06:00", start_date="2099-01-07")
    assert (r["tasks"][0]["id"], r["tasks"][0]["repeat_date"], r["tasks"][0]["due"], r["blocks"][0]["id"]) == ("T9", "2099-01-07", None, bid("2099-01-07", "Q"))
    mk(c, "tasks", id="T8", title="polos")
    r = rule(c, id="S", task_id="T8")
    assert r["tasks"][0]["due"] == MON and r["blocks"] == []


# ------------------------------------------------------------------ hari berganti
def test_tengah_malam_dan_tidak_menumpuk(c, at):
    rule(c, freq="week", days=[1, 4], time="19:00")
    mk(c, f"tasks/{tid(MON)}/subtasks", id="s", title="pemanasan")
    at("2099-01-07", "23:59")
    assert list(occ(c)) == [MON, "2099-01-08", "2099-01-12", "2099-01-15", "2099-01-19"]  # masih yang Senin sampai Kamis tiba
    rev = state(c)["rev"]
    at("2099-01-08", "00:00")
    s = state(c, rev)
    old = s["tasks"][tid(MON)]
    assert old["deleted"] and old["missed"] and s["blocks"][bid(MON)]["deleted"] and tid("2099-01-19") not in s["tasks"]
    assert ok(c.get("/v1/trash")) == [] and c.post(f"/v1/trash/{old['del_batch']}/restore").json() == {"restored": 0}
    rev = state(c)["rev"]
    state(c); c.get("/v1/today"); c.get("/v1/tasks")
    assert state(c)["rev"] == rev  # cukup sekali per tanggal
    # server lama tidak dibuka tiga minggu: paling banyak satu yang sekarang, tidak ada tumpukan
    at("2099-02-01")
    assert [d for d in occ(c) if d <= "2099-02-01"] == []
    assert [t for t in repeat.visible(list(occ(c).values()), "2099-02-01")][0]["repeat_date"] == "2099-02-02"


def test_roll_idempoten_dan_yang_dihapus_tidak_kembali(c):
    rule(c, time="07:00")
    ok(c.patch(f"/v1/tasks/{tid('2099-01-06')}", json={"status": "done"}))
    ok(c.delete(f"/v1/tasks/{tid('2099-01-07')}"))
    ok(c.delete(f"/v1/blocks/{bid('2099-01-08')}"))
    before = state(c)
    for _ in range(3):
        repeat.fresh(True)
    assert state(c) == before
    assert before["repeats"]["R"]["skips"] == "2099-01-07"
    # sesi yang dihapus pengguna juga tidak kembali walau aturannya diubah
    ok(c.patch("/v1/repeats/R", json={"title": "Lari"}))
    assert state(c)["blocks"][bid("2099-01-08")]["deleted"] and tid("2099-01-07") not in {t["id"] for t in occ(c).values()}


def test_yang_selesai_tetap_ada(c, at):
    rule(c)
    ok(c.patch(f"/v1/tasks/{tid(MON)}", json={"status": "done"}))
    at("2099-01-06")
    assert occ(c)[MON]["status"] == "done"


def test_bersamaan_tepat_tengah_malam(c, at):
    for i in range(3):
        rule(c, id=f"R{i}", time="07:00")
    at("2099-01-06")
    clients, out = [login(TestClient(app), f"HP{i}") for i in range(6)], []
    go = threading.Barrier(6)

    def work(x):
        go.wait()
        s = x.get("/v1/sync").json()
        out.append((s["rev"], sum(1 for t in s["tasks"] if not t["deleted"]), sum(1 for b in s["blocks"] if not b["deleted"])))
    ts = [threading.Thread(target=work, args=(x,)) for x in clients]
    [t.start() for t in ts]; [t.join() for t in ts]
    assert set(out) == {(out[0][0], 42, 42)} and len(out) == 6


def test_kiriman_sama_bersamaan(c):
    clients, codes = [login(TestClient(app), f"HP{i}") for i in range(6)], []
    ts = [threading.Thread(target=lambda x=x: codes.append(x.post("/v1/repeats", json={"id": "R", "title": "x", "freq": "day"}).status_code)) for x in clients]
    [t.start() for t in ts]; [t.join() for t in ts]
    assert sorted(codes) == [200] * 5 + [201] and len(occ(c)) == 14


# ------------------------------------------------------------------ perangkat offline
def test_selesai_setelah_terlewat(c, at):
    rule(c, freq="week", days=[1, 4], time="19:00")
    at("2099-01-08")
    state(c)
    assert c.patch(f"/v1/tasks/{tid(MON)}", json={"title": "telat"}).status_code == 404
    mk(c, "focus", id="f", task_id=tid(MON), start_ts=1, end_ts=1501, minutes=25)  # fokusnya juga tidak hilang
    t = ok(c.patch(f"/v1/tasks/{tid(MON)}", json={"status": "done"}))
    assert (t["status"], t["deleted"], t["missed"], t["repeat_own"]) == ("done", False, False, False) and t["done_at"]
    s = state(c)
    assert not s["blocks"][bid(MON)]["deleted"] and s["blocks"][bid(MON)]["del_batch"] is None
    repeat.fresh(True)
    assert occ(c)[MON]["status"] == "done"


def test_selesai_setelah_30_hari_dan_yang_belum_sempat_dibuat(c, at):
    rule(c, notes="catatan")
    at("2099-01-06"); state(c)
    at("2099-02-20")
    assert store.purge() and state(c)["tasks"][tid(MON)]["title"] == ""
    t = ok(c.patch(f"/v1/tasks/{tid(MON)}", json={"status": "done"}))
    assert (t["title"], t["notes"]) == ("Olahraga", "catatan")
    # server mati 1-19 Februari: tanggal itu tidak pernah dibuat, tapi HP sempat menyelesaikannya
    assert tid("2099-02-10") not in state(c)["tasks"]
    assert ok(c.patch(f"/v1/tasks/{tid('2099-02-10')}", json={"status": "done"}))["repeat_date"] == "2099-02-10"
    for bad in (tid("2098-12-01"), "rt-R-20990230", "rt-X-20990210"):
        assert c.patch(f"/v1/tasks/{bad}", json={"status": "done"}).status_code == 404


def test_yang_dihapus_pengguna_tidak_hidup_lagi(c):
    rule(c)
    ok(c.delete(f"/v1/tasks/{tid(MON)}"))
    assert c.patch(f"/v1/tasks/{tid(MON)}", json={"status": "done"}).status_code == 404


# ------------------------------------------------------------------ ubah
def test_ubah_aturan(c):
    rule(c, freq="week", days=[1, 4], time="19:00")
    ok(c.patch(f"/v1/tasks/{tid('2099-01-08')}", json={"title": "Khusus"}))
    ok(c.patch(f"/v1/blocks/{bid('2099-01-12')}", json={"start": "2099-01-13T07:00:00+07:00", "end": "2099-01-13T08:00:00+07:00"}))
    assert set(occ(c, repeat_own=True)) == {"2099-01-08", "2099-01-12"}
    r = ok(c.patch("/v1/repeats/R", json={"title": "Baru", "days": [1, 3], "time": "20:30", "estimate_min": 30}))
    assert (r["days"], r["time"], r["title"]) == ("1,3", "20:30", "Baru")
    assert {d: t["title"] for d, t in occ(c).items()} == {
        MON: "Baru", "2099-01-07": "Baru", "2099-01-08": "Khusus", "2099-01-12": "Olahraga", "2099-01-14": "Baru"}
    b = {k: v for k, v in state(c)["blocks"].items() if not v["deleted"]}
    assert (b[bid(MON)]["start"][11:16], b[bid(MON)]["end"][11:16], b[bid("2099-01-12")]["start"][:16]) == ("20:30", "21:00", "2099-01-13T07:00")
    assert state(c)["tasks"][tid("2099-01-15")]["missed"] is False and ok(c.get("/v1/trash")) == []
    # dikembalikan: yang tadi dihapus aturan hidup lagi dengan id yang sama
    ok(c.patch("/v1/repeats/R", json={"days": [1, 4]}))
    assert set(occ(c)) == {MON, "2099-01-08", "2099-01-12", "2099-01-15"} and not state(c)["blocks"][bid("2099-01-15")]["deleted"]


def test_jam_dilepas_lalu_dipasang(c):
    rule(c, freq="week", days=[1], time="19:00")
    ok(c.patch("/v1/repeats/R", json={"time": None}))
    assert occ(c)[MON]["due"] == MON and all(b["deleted"] for b in state(c)["blocks"].values())
    ok(c.patch("/v1/repeats/R", json={"time": "06:00"}))
    s = state(c)
    assert occ(c)[MON]["due"] is None and (s["blocks"][bid(MON)]["deleted"], s["blocks"][bid(MON)]["start"][11:16]) == (False, "06:00")
    ok(c.patch("/v1/repeats/R", json={"freq": "month", "month_day": 12}))
    assert set(occ(c)) == {"2099-01-12"} and state(c)["repeats"]["R"]["days"] is None
    assert c.patch("/v1/repeats/R", json={"freq": "week"}).status_code == 422
    assert c.patch("/v1/repeats/R", json={"until": "2098-01-01"}).status_code == 422


def test_bukan_diubah_sendiri(c):
    rule(c, time="19:00")
    t = tid(MON)
    for ch in ({"status": "doing"}, {"position": 5}, {"waiting_for": "Budi", "chase": "2099-01-09", "chase_count": 1}, {"title": "Olahraga"},
               {"chase": None}):
        ok(c.patch(f"/v1/tasks/{t}", json=ch))
    b = state(c)["blocks"][bid(MON)]
    ok(c.patch(f"/v1/blocks/{bid(MON)}", json={"start": "2099-01-05T12:00:00+00:00", "end": b["end"], "ring": True}))  # saat yang sama, zona lain
    assert occ(c)[MON]["repeat_own"] is False
    ok(c.patch(f"/v1/blocks/{bid(MON)}", json={"ring": False}))
    assert occ(c)[MON]["repeat_own"] is True


def test_ubah_tidak_menyentuh_yang_lewat_dan_selesai(c, at):
    rule(c, freq="week", days=[1])
    ok(c.patch(f"/v1/tasks/{tid('2099-01-12')}", json={"status": "done"}))
    at("2099-01-07")
    ok(c.patch("/v1/repeats/R", json={"title": "Baru"}))
    assert {d: t["title"] for d, t in occ(c).items()} == {MON: "Olahraga", "2099-01-12": "Olahraga", "2099-01-19": "Baru"}


def test_jeda(c, at):
    rule(c, time="19:00")
    ok(c.patch(f"/v1/tasks/{tid('2099-01-07')}", json={"title": "Khusus"}))
    before = snapshot(c)
    ok(c.patch("/v1/repeats/R", json={"paused": True}))
    assert list(occ(c)) == [MON] and ok(c.get("/v1/trash")) == []
    assert ok(c.get("/v1/blocks", params={"from": "2099-01-06T00:00:00+07:00", "to": "2099-02-06T00:00:00+07:00"})) == []
    ok(c.patch("/v1/repeats/R", json={"paused": False}))
    assert snapshot(c) == before
    ok(c.patch("/v1/repeats/R", json={"paused": True}))
    at("2099-01-20")
    assert list(occ(c)) == [MON]  # dijeda: tidak ada yang baru dan tidak ada yang terlewat
    ok(c.patch("/v1/repeats/R", json={"paused": False}))
    assert min(occ(c)) == "2099-01-20" and len(occ(c)) == 14


def test_versi_lain(c):
    r = rule(c, freq="week", days=[1])["repeat"]
    hp = login(TestClient(app), "HP")
    q = {"base_rev": r["rev"]}
    ok(c.patch("/v1/repeats/R", json={"days": [2], "title": "PC"}, params=q))
    ok(hp.patch("/v1/repeats/R", json={"freq": "day"}, params=q))
    assert ok(c.get("/v1/conflicts")) == []  # kolom berbeda
    ok(hp.patch("/v1/repeats/R", json={"title": "HP"}, params=q))
    [x] = ok(c.get("/v1/conflicts"))
    assert (x["kind"], x["fields"]) == ("repeat", {"title": "PC"})
    ok(c.post(f"/v1/conflicts/{x['id']}/restore"))
    assert state(c)["repeats"]["R"]["title"] == "PC" and {t["title"] for t in occ(c).values()} == {"PC"}


# ------------------------------------------------------------------ hapus & pulihkan
def test_hapus_satu(c):
    rule(c, time="19:00")
    before = snapshot(c)
    for d in ("2099-01-07", "2099-01-06"):  # dua sekaligus dalam satu batch
        ok(c.delete(f"/v1/tasks/{tid(d)}?batch=b"))
    assert state(c)["repeats"]["R"]["skips"] == "2099-01-06,2099-01-07" and len(occ(c)) == 12
    assert ok(c.get("/v1/trash"))[0]["title"] == "Olahraga dan 1 lainnya"
    ok(c.delete(f"/v1/tasks/{tid('2099-01-09')}?batch=satu"))
    assert next(x for x in ok(c.get("/v1/trash")) if x["batch"] == "satu")["detail"] == "Task 9 Jan, 1 sesi ikut kembali"
    ok(c.post("/v1/trash/satu/restore"))
    ok(c.patch("/v1/repeats/R", json={"title": "Lari"})); ok(c.patch("/v1/repeats/R", json={"title": "Olahraga"}))
    assert len(occ(c)) == 12
    assert ok(c.post("/v1/trash/b/restore")) == {"restored": 4} and snapshot(c) == before


def test_hentikan_pengulangan(c, at):
    lab(c)
    rule(c, time="19:00", project_id="L")
    ok(c.patch(f"/v1/tasks/{tid('2099-01-06')}", json={"status": "done"}))
    ok(c.patch(f"/v1/tasks/{tid('2099-01-07')}", json={"title": "Khusus"}))
    ok(c.delete(f"/v1/tasks/{tid('2099-01-08')}?batch=satu"))
    before = snapshot(c)
    ok(c.delete("/v1/repeats/R?batch=b"))
    ok(c.delete("/v1/repeats/R?batch=c"))
    assert list(occ(c)) == ["2099-01-06"] and ok(c.get("/v1/repeats")) == []
    x = ok(c.get("/v1/trash"))[0] if ok(c.get("/v1/trash"))[0]["batch"] == "b" else ok(c.get("/v1/trash"))[1]
    assert (x["kind"], x["title"], x["detail"]) == ("repeat", "Olahraga", "Pengulangan dari Lab, 12 task dan 12 sesi ikut kembali")
    repeat.fresh(True)
    assert list(occ(c)) == ["2099-01-06"]
    assert ok(c.post("/v1/trash/b/restore")) == {"restored": 25} and snapshot(c) == before
    assert ok(c.post("/v1/trash/b/restore")) == {"restored": 0}
    # satu pengulangan dipulihkan sesudah aturannya dihapus, lalu aturannya
    ok(c.delete("/v1/repeats/R?batch=d"))
    ok(c.post("/v1/trash/satu/restore")); ok(c.post("/v1/trash/d/restore"))
    assert state(c)["repeats"]["R"]["skips"] == "" and "2099-01-08" in occ(c)
    # dipulihkan berhari-hari kemudian: yang terlewat langsung pergi, dua minggu ke depan lengkap
    ok(c.delete("/v1/repeats/R?batch=e"))
    at("2099-01-15")
    ok(c.post("/v1/trash/e/restore"))
    assert [d for d in occ(c, status="todo")][0] == "2099-01-15" and len(occ(c, status="todo")) == 14


@pytest.mark.parametrize("path", ["projects/L", "projects/L?tasks=delete", "plans/P", "plans/P?tasks=delete"])
def test_hapus_loop_dan_project(c, path):
    lab(c)
    rule(c, time="19:00", project_id="L")
    r = rule(c, id="Q", plan_id="P", freq="week", days=[2])
    assert r["repeat"]["project_id"] == "L" and r["tasks"][0]["plan_id"] == "P"
    before = snapshot(c)
    ok(c.delete(f"/v1/{path}{'&' if '?' in path else '?'}batch=b"))
    s = state(c)
    gone = "tasks=delete" in path
    if gone:
        assert s["repeats"]["Q"]["deleted"] and s["repeats"]["R"]["deleted"] == ("projects" in path) and occ(c, "Q") == {}
    else:
        assert not s["repeats"]["Q"]["deleted"] and (s["repeats"]["Q"]["plan_id"] is None) == ("plans" in path) and len(occ(c, "Q")) == 2
    assert s["repeats"]["R"]["skips"] == s["repeats"]["Q"]["skips"] == ""
    ok(c.post("/v1/trash/b/restore"))
    assert snapshot(c) == before


def test_pindah_loop(c):
    lab(c)
    mk(c, "projects", id="K", name="Kuliah")
    rule(c, plan_id="P")
    ok(c.patch("/v1/plans/P", json={"loop_id": "K"}))
    assert state(c)["repeats"]["R"]["project_id"] == "K" and {t["project_id"] for t in occ(c).values()} == {"K"}
    ok(c.patch("/v1/repeats/R", json={"project_id": "L"}))
    assert state(c)["repeats"]["R"]["plan_id"] is None and {(t["project_id"], t["plan_id"]) for t in occ(c).values()} == {("L", None)}


def test_ekspor_dan_ikut_kosong_setelah_30_hari(c, at):
    rule(c, notes="rahasia")
    assert ok(c.get("/v1/export"))["repeats"][0]["id"] == "R"
    ok(c.delete("/v1/repeats/R"))
    at("2099-03-01")
    store.purge()
    r = state(c)["repeats"]["R"]
    assert (r["title"], r["notes"], r["del_batch"]) == ("", "", None)


# ------------------------------------------------------------------ database 0.9 sungguhan
SEED = """
import sys
from fastapi.testclient import TestClient
from app import auth, db
from app.main import api, app
assert api.version == "0.9.0"
db.reset_for_tests(sys.argv[1]); auth.create_user("tegar", "rahasia-panjang-123")
c = TestClient(app)
c.headers["Authorization"] = "Bearer " + c.post("/v1/auth/login", json={"username": "tegar", "password": "rahasia-panjang-123", "device": "PC"}).json()["token"]
def p(path, **b): assert c.post("/v1/" + path, json=b).status_code == 201, path
p("projects", id="L", name="Lab")
p("plans", id="P", name="TPS", loop_id="L", milestones=[{"id": "M", "title": "Proto", "estimate_min": 600, "target": "2099-02-01"}],
  first_task={"id": "T1", "title": "Tes", "start": "2099-01-05T19:00:00+07:00"})
p("tasks", id="T2", title="Kabel", project_id="L", notes="isi")
p("blocks", id="B2", task_id="T2", start="2099-01-05T09:00:00+07:00", end="2099-01-05T10:00:00+07:00")
p("focus", id="F", task_id="T2", start_ts=1, end_ts=1501, minutes=25)
assert c.put("/v1/prefs/cicil.len", json={"value": 90}).status_code == 200
p("tasks", id="T3", title="Buang"); assert c.delete("/v1/tasks/T3?batch=lama").status_code == 204
"""


def test_migrasi_dari_09(tmp_path, monkeypatch, at):
    """Database dibuat oleh kode 0.9 yang asli (commit c7616eb)."""
    old, path = tmp_path / "v09", str(tmp_path / "lama.db")
    old.mkdir()
    tar = subprocess.run(["git", "-C", str(ROOT), "archive", "c7616eb", "server/app"], capture_output=True)
    if tar.returncode:
        pytest.skip("butuh riwayat git")
    subprocess.run(["tar", "-x", "-C", str(old)], input=tar.stdout, check=True)
    r = subprocess.run([sys.executable, "-c", SEED, path], cwd=old / "server", capture_output=True, text=True,
                       env={**os.environ, "PHONEREM_DB": path, "PYTHONPATH": str(old / "server")})
    assert r.returncode == 0, r.stderr

    def dump():
        con = db.sqlite3.connect(path)
        con.row_factory = db.sqlite3.Row
        names = [x[0] for x in con.execute("SELECT name FROM sqlite_master WHERE type = 'table'")]
        res = {t: [dict(x) for x in con.execute(f"SELECT * FROM {t}")] for t in names}
        con.close()
        return res
    before = dump()
    assert "repeats" not in before and "repeat_id" not in before["tasks"][0]
    monkeypatch.setattr(auth.time, "sleep", lambda s: None)
    for _ in range(2):  # migrasi kedua kali aman
        db.reset_for_tests(path)
        db.current_rev()
    after = dump()
    for t, rows in before.items():  # hanya menambah: semua isi lama persis sama
        assert [{k: a[k] for k in b} for a, b in zip(after[t], rows, strict=True)] == rows, t
    assert all((t["repeat_id"], t["repeat_own"], t["missed"]) == (None, 0, 0) for t in after["tasks"])
    c = login(TestClient(app), "PC")
    rev = state(c)["rev"]
    assert rev == int(next(m["value"] for m in before["meta"] if m["key"] == "rev"))
    r = rule(c, task_id="T2", project_id="L", freq="week", days=[1], time="09:00")
    assert r["tasks"][0]["id"] == "T2" and r["blocks"][0]["id"] == "B2"
    assert ok(c.post("/v1/trash/lama/restore")) == {"restored": 1}


def test_perubahan_rusak_dibatalkan_semua(c):
    before = snapshot(c)
    lab(c)
    mk(c, "tasks", id="Z", title="z", due="2099-01-06")
    mid = snapshot(c)
    assert c.post("/v1/repeats", json={"id": "R", "title": "x", "freq": "day", "until": "2099-01-06", "start_date": "2099-01-01", "task_id": "Z",
                                       "plan_id": "tidak-ada"}).status_code == 422
    assert snapshot(c) == mid != before


def test_tanpa_tanggal_mendatang(c):
    mk(c, "tasks", id="Z", title="z")
    r = c.post("/v1/repeats", json={"id": "R", "title": "x", "freq": "day", "start_date": "2099-01-01", "until": "2099-01-02", "task_id": "Z"})
    assert r.status_code == 422 and ok(c.get("/v1/repeats")) == []


def test_sesi_tambahan_pengguna(c):
    """Task tanpa jam yang dijadwalkan sendiri tetap punya sesinya saat judul aturan diganti."""
    rule(c)
    mk(c, "blocks", id="x", **sesi(tid(MON)))
    ok(c.patch("/v1/repeats/R", json={"title": "Lari"}))
    s = state(c)
    assert not s["blocks"]["x"]["deleted"] and s["tasks"][tid(MON)]["title"] == "Lari"


def test_menunggu_tidak_terlewat_dan_pindah_loop_sendiri(c, at):
    lab(c)
    mk(c, "projects", id="K", name="Kuliah")
    rule(c, time="19:00", project_id="K")
    ok(c.patch(f"/v1/tasks/{tid('2099-01-07')}", json={"project_id": "L"}))
    before = snapshot(c)
    ok(c.delete("/v1/projects/L?tasks=delete&batch=b"))  # hanya pengulangan yang dipindah ke Loop itu
    assert state(c)["repeats"]["R"]["skips"] == "2099-01-07" and len(occ(c)) == 13
    ok(c.post("/v1/trash/b/restore"))
    assert snapshot(c) == before
    ok(c.patch(f"/v1/tasks/{tid(MON)}", json={"chase": "2099-01-09", "waiting_for": "Budi"}))
    at("2099-01-06")
    t = state(c)["tasks"][tid(MON)]  # masih menunggu: tidak dianggap terlewat
    assert (t["missed"], t["deleted"], t["repeat_id"], t["waiting_for"]) == (False, False, None, "Budi")


def test_server_mulai_menyiapkan_dua_minggu(c, at):
    rule(c)
    at("2099-01-06")
    ready = threading.Event()
    asli = store.purge
    store.purge = ready.set  # dijalankan sesudah pengulangan disiapkan
    try:
        with TestClient(app):
            assert ready.wait(5)
    finally:
        store.purge = asli
    assert db.get_con().execute("SELECT MAX(repeat_date) FROM tasks").fetchone()[0] == "2099-01-19"


def test_digeser_atau_menunggu_tidak_hilang_saat_ganti_hari(c, at):
    """Harian, digeser ke besok atau menunggu orang: jadi task biasa, sesi dan alarmnya tetap. Yang lain tetap tidak menumpuk."""
    rule(c, id="G", freq="day", time="19:00"); rule(c, id="W", freq="day", time="20:00"); rule(c, id="N", freq="day", time="23:30")
    ok(c.patch(f"/v1/blocks/{bid(MON, 'G')}", json={"start": "2099-01-06T08:00:00+07:00", "end": "2099-01-06T09:00:00+07:00"}))
    ok(c.patch(f"/v1/tasks/{tid(MON, 'W')}", json={"chase": "2099-01-09"}))
    at("2099-01-06", "00:01")
    s = state(c)
    g, w = s["tasks"][tid(MON, "G")], s["tasks"][tid(MON, "W")]
    assert (g["deleted"], g["repeat_id"], g["missed"]) == (False, None, False) and not s["blocks"][bid(MON, "G")]["deleted"]
    assert (w["deleted"], w["repeat_id"], w["chase"]) == (False, None, "2099-01-09")
    assert s["tasks"][tid(MON, "N")]["missed"] and not s["tasks"][tid("2099-01-06", "G")]["deleted"]
    at("2099-01-08")
    assert not state(c)["tasks"][tid(MON, "G")]["deleted"] and state(c)["tasks"][tid("2099-01-06", "G")]["missed"]


# ------------------------------------------------------------------ tinjauan: perangkat offline, urungkan, jeda panjang
@pytest.mark.parametrize("kirim", [
    lambda c: c.patch(f"/v1/blocks/{bid(MON)}", json={"start": "2099-01-06T20:00:00+07:00", "end": "2099-01-06T21:00:00+07:00"}),
    lambda c: c.post("/v1/blocks", json={"id": "baru", **sesi(tid(MON), day=6, h=20)}),
    lambda c: c.patch(f"/v1/tasks/{tid(MON)}", json={"chase": "2099-01-09", "waiting_for": "Budi"})], ids=["geser", "sesi baru", "menunggu"])
def test_diubah_offline_baru_terkirim_setelah_terlewat(c, at, kirim):
    """Senin malam digeser ke Selasa saat offline, terkirim Selasa: tidak ditolak, jadi task biasa seperti kalau online."""
    rule(c, time="19:00")
    at("2099-01-06")
    assert state(c)["tasks"][tid(MON)]["missed"]
    r = kirim(c)
    assert r.status_code in (200, 201), r.text
    s = state(c)
    t = s["tasks"][tid(MON)]
    assert (t["deleted"], t["missed"], t["repeat_id"]) == (False, False, None)
    assert min(occ(c)) == "2099-01-06" and len(occ(c)) == 14
    if t["chase"] is None:
        assert any(b["task_id"] == t["id"] and not b["deleted"] and b["start"] == "2099-01-06T20:00:00+07:00" for b in s["blocks"].values())


def test_ubahan_lain_tidak_menghidupkan_yang_terlewat(c, at):
    rule(c, time="19:00")
    at("2099-01-06")
    state(c)
    assert c.patch(f"/v1/tasks/{tid(MON)}", json={"title": "x"}).status_code == 404
    assert c.patch(f"/v1/blocks/{bid(MON)}", json={"start": "2099-01-05T20:00:00+07:00", "end": "2099-01-05T21:00:00+07:00"}).status_code == 404


def test_adopsi_baru_terkirim_setelah_harinya_lewat(c, at):
    """Dibuat dan diselesaikan Senin saat offline, terkirim Rabu: yang Rabu tidak ikut selesai."""
    mk(c, "tasks", id="A", title="Lari", estimate_min=30)
    mk(c, "blocks", id="B", **sesi("A", h=19, mins=30))
    at("2099-01-07")
    rule(c, task_id="A", start_date=MON, time="19:00", estimate_min=30)
    ok(c.patch("/v1/tasks/A", json={"status": "done"}))
    s = state(c)
    assert s["tasks"]["A"]["status"] == "done" and s["tasks"]["A"]["repeat_id"] is None
    assert occ(c)["2099-01-07"]["status"] == "todo" and not s["blocks"][bid("2099-01-07")]["deleted"]


def test_urungkan_geser_ikut_aturan_lagi(c):
    rule(c, time="19:00")
    b, at_ = f"/v1/blocks/{bid('2099-01-07')}", lambda h: {"start": f"2099-01-07T{h}:00:00+07:00", "end": f"2099-01-07T{h + 1}:00:00+07:00"}
    ok(c.patch(b, json=at_(20)))
    assert occ(c)["2099-01-07"]["repeat_own"]
    ok(c.patch(b, json=at_(19)))
    assert not occ(c)["2099-01-07"]["repeat_own"]
    ok(c.patch("/v1/repeats/R", json={"time": "06:00"}))
    assert state(c)["blocks"][bid("2099-01-07")]["start"] == "2099-01-07T06:00:00+07:00"


def test_dijeda_lebih_dari_30_hari_task_asli_kembali(c, at):
    """Task yang dijadikan pengulangan pertama, tiga bulan lagi: tidak dikosongkan selama dijeda."""
    mk(c, "tasks", id="A", title="Servis AC", notes="nomor teknisi")
    rule(c, task_id="A", title="Servis AC", notes="nomor teknisi", freq="month", every=3, month_day=10, start_date="2099-04-10", time="09:00")
    before = snapshot(c)
    ok(c.patch("/v1/repeats/R", json={"paused": True}))
    at("2099-02-20")
    store.purge()
    ok(c.patch("/v1/repeats/R", json={"paused": False}))
    assert snapshot(c) == before
