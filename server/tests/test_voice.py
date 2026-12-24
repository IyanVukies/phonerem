"""Catat dengan suara: teks -> usulan. AI-nya ditiru dengan server HTTP kecil."""
import http.client
import json
import os
import stat
import subprocess
import sys
import threading
import time
from datetime import datetime
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

import pytest
from fastapi.testclient import TestClient

from app import auth, db, store, voice
from app.main import app

KEY = "sk-rahasia-sekali-123"
NOW = datetime(2099, 1, 5, 10, 0, tzinfo=store.WIB)  # Senin
SERVER = Path(__file__).resolve().parents[1]


class Clock(datetime):
    @classmethod
    def now(cls, tz=None):
        return NOW


@pytest.fixture()
def ai():
    seen, box = [], {"reply": lambda b: (200, {"items": [], "note": ""})}

    class H(BaseHTTPRequestHandler):
        def do_POST(self):
            body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
            seen.append((self.path, dict(self.headers), body))
            code, out = box["reply"](body)
            raw = out if isinstance(out, bytes) else json.dumps({"choices": [{"message": {"content": out if isinstance(out, str) else json.dumps(out)}}]}).encode()
            self.send_response(code); self.send_header("Content-Length", str(len(raw))); self.end_headers()
            try:
                self.wfile.write(raw)
            except OSError:
                pass

        def log_message(self, *a):
            pass

    s = ThreadingHTTPServer(("127.0.0.1", 0), H)
    threading.Thread(target=s.serve_forever, daemon=True).start()
    box.update(seen=seen, url=f"http://127.0.0.1:{s.server_port}")
    yield box
    s.shutdown()


@pytest.fixture()
def c(tmp_path, monkeypatch, ai):
    db.reset_for_tests(str(tmp_path / "t.db"))
    monkeypatch.setattr(db, "DB_PATH", str(tmp_path / "t.db"))
    monkeypatch.setattr(voice, "datetime", Clock)
    monkeypatch.setattr(voice, "arrange", lambda items, now: [i.update(due=i["due"] or i["day"]) or i.pop("day") for i in items])  # diuji tersendiri di bawah
    voice._used.update(day="", n=0)
    auth.create_user("tegar", "rahasia-panjang-123")
    k = TestClient(app)
    k.headers["Authorization"] = "Bearer " + k.post("/v1/auth/login", json={"username": "tegar", "password": "rahasia-panjang-123", "device": "HP"}).json()["token"]
    voice.save(ai["url"], KEY, "uji")
    return k


def say(c, ai, *items, text="ucapan", note="", code=200):
    ai["reply"] = lambda b: (200, {"items": list(items), "note": note})
    r = c.post("/v1/voice/parse", json={"text": text})
    assert r.status_code == code, r.text
    return r.json()


def one(c, ai, **x):
    return say(c, ai, {"title": "Uji", **x})["items"][0]


def test_lengkap_dan_tidak_menyimpan_apa_pun(c, ai):
    lab = c.post("/v1/projects", json={"name": "Lab"}).json()["id"]
    ong = c.post("/v1/projects", json={"name": "OnG"}).json()["id"]
    c.post("/v1/projects", json={"name": "Arsip rahasia"}); arsip = c.get("/v1/projects").json()[-1]["id"]; c.patch(f"/v1/projects/{arsip}", json={"archived": True})
    tps = c.post("/v1/plans", json={"loop_id": lab, "name": "Lab TPS"}).json()["plan"]["id"]
    c.post("/v1/tasks", json={"title": "Task pribadi", "notes": "jangan bocor"})
    rev = c.get("/v1/sync").json()["rev"]
    r = say(c, ai, {"title": " Pasang  rak ", "loop": "L2", "project": "P1", "kind": "work", "priority": 1, "estimate_min": 90, "due": None, "start": "2099-01-06T09:00", "repeat": None, "waiting": None, "unsure": [], "quote": "besok jam 9 pasang rak"},
            {"title": "Kirim laporan", "loop": "l2", "project": None, "due": "2099-01-09", "unsure": ["due", "ngawur", 3]}, text="besok jam 9 pasang rak, terus kirim laporan")
    a, b = r["items"]
    assert a == {"title": "Pasang rak", "notes": "", "project_id": lab, "plan_id": tps, "kind": "work", "priority": 1, "estimate_min": 90, "due": None, "start": "2099-01-06T09:00",
                 "repeat": None, "waiting": None, "unsure": [], "quote": "besok jam 9 pasang rak", "auto": False}  # Project menentukan Loop-nya
    assert (b["project_id"], b["plan_id"], b["due"], b["kind"], b["priority"], b["unsure"]) == (ong, None, "2099-01-09", "reminder", 2, ["due"])
    assert c.get("/v1/sync").json()["rev"] == rev
    path, head, body = ai["seen"][-1]
    sent = json.dumps(body, ensure_ascii=False)
    assert path == "/chat/completions" and head["Authorization"] == "Bearer " + KEY and body["messages"][1]["content"] == "besok jam 9 pasang rak, terus kirim laporan"
    assert "L1 = Lab" in sent and "P1 = Lab TPS (di L1)" in sent and "2099-01-06 Selasa (besok)" in sent
    assert not any(x in sent for x in ("Arsip rahasia", "Task pribadi", "jangan bocor", lab, tps)) and "thinking" not in body


def test_waktu_yang_aneh_ditandai(c, ai):
    assert (one(c, ai, start="2099-01-05T09:00")["start"], one(c, ai, start="2099-01-05T09:00")["unsure"]) == ("2099-01-05T09:00", ["start"])  # sudah lewat
    for bad in ("besok", "2099-02-30T09:00", "2150-01-01T09:00", 5):
        i = one(c, ai, start=bad); assert (i["start"], i["unsure"]) == (None, ["start"]), bad
    for v in ("2099-01-06", "2099-01-06T25:00"):
        i = one(c, ai, start=v); assert (i["start"], i["due"], i["unsure"]) == (None, "2099-01-06", ["due", "start"])  # harinya tidak hilang
    assert one(c, ai, start="2099-01-06 09:00:00+07:00")["start"] == "2099-01-06T09:00"
    assert one(c, ai, due="2099-13-01")["unsure"] == ["due"] and one(c, ai, due="2099-01-01")["unsure"] == ["due"]
    assert one(c, ai, unsure=["start", "due", "repeat", "waiting"])["unsure"] == []  # kosong: tidak ada yang perlu dicek


def test_berulang_dan_menunggu(c, ai):
    i = one(c, ai, start="2099-01-08T19:00", due="2099-01-08", repeat={"freq": "week", "days": [4, 1, 1, 9, True], "every": 1, "time": "19:00"})
    assert i["start"] is None and i["due"] is None and i["repeat"] == {"freq": "week", "every": 1, "days": [1, 4], "month_day": None, "time": "19:00", "start_date": "2099-01-08", "until": None} and i["unsure"] == ["repeat"]  # 9 bukan hari
    i = one(c, ai, repeat={"freq": "week", "days": [], "time": "7 malam"}); assert (i["repeat"]["days"], i["repeat"]["time"], i["unsure"]) == ([1], None, ["repeat"])
    i = one(c, ai, repeat={"freq": "month", "month_day": 31, "until": "2098-01-01", "every": 99}); assert (i["repeat"]["month_day"], i["repeat"]["until"], i["repeat"]["every"], i["unsure"]) == (31, None, 1, ["repeat"])
    i = one(c, ai, repeat={"freq": "year"}, start="2099-01-08T19:00"); assert (i["repeat"], i["start"], i["unsure"]) == (None, "2099-01-08T19:00", ["repeat"])
    i = one(c, ai, start="2099-01-06T09:00", waiting={"for": "Pak Budi", "what": "data", "chase": None}); assert (i["waiting"], i["start"], i["unsure"]) == ({"for": "Pak Budi", "what": "data", "chase": "2099-01-08"}, None, ["waiting"])
    assert one(c, ai, waiting={"for": None, "chase": "2099-01-07"})["waiting"] == {"for": "", "what": "", "chase": "2099-01-07"}
    # hasilnya benar-benar diterima endpoint berulang
    r = one(c, ai, repeat={"freq": "week", "days": [1], "time": "19:00"})["repeat"]
    assert c.post("/v1/repeats", json={"title": "x", **r}).status_code == 201


def test_jawaban_ngawur_tidak_merusak(c, ai):
    r = say(c, ai, None, "x", {}, {"title": ""}, {"title": 5}, {"title": "Aman\x00 \ud83d", "notes": 7, "loop": "L9", "project": ["P1"], "kind": "hapus", "priority": 9, "estimate_min": "lama", "unsure": "start", "quote": 1, "repeat": 3, "waiting": "Budi"})
    assert len(r["items"]) == 1
    i = r["items"][0]
    assert (i["title"], i["notes"], i["project_id"], i["plan_id"], i["kind"], i["priority"], i["estimate_min"], i["repeat"], i["waiting"], i["quote"]) == ("Aman", "", None, None, "reminder", 2, 60, None, None, "")
    assert set(i["unsure"]) == {"loop", "repeat", "kind", "priority", "estimate", "waiting"}
    assert len(say(c, ai, *[{"title": f"t{n}"} for n in range(80)])["items"]) == voice.MAX_ITEMS
    assert say(c, ai) == {"items": [], "note": "Tidak ada pekerjaan yang ketemu di teks itu."}
    ai["reply"] = lambda b: (200, 'Ini hasilnya:\n```json\n{"items": [{"title": "Dalam pagar"}]}\n```')
    assert c.post("/v1/voice/parse", json={"text": "x"}).json()["items"][0]["title"] == "Dalam pagar"


def test_galat_siap_tampil_dan_kunci_tidak_bocor(c, ai, caplog, monkeypatch):
    def go():
        r = c.post("/v1/voice/parse", json={"text": "x"}); assert KEY not in r.text and KEY not in caplog.text; return r.status_code, r.json()["detail"]
    for code, word in ((401, "Kunci AI ditolak"), (402, "Saldo AI habis"), (404, "nama model"), (429, "penuh"), (500, "kode 500")):
        ai["reply"] = lambda b, k=code: (k, {"error": KEY}); s, d = go(); assert s == 502 and word in d
    ai["reply"] = lambda b: (200, "maaf"); n = len(ai["seen"]); assert go() == (502, "Jawaban AI tidak bisa dibaca. Coba lagi.") and len(ai["seen"]) == n + 3
    ai["reply"] = lambda b: (400, "tidak kenal") if "response_format" in b else (200, {"items": [{"title": "Tetap jalan"}]}); assert c.post("/v1/voice/parse", json={"text": "x"}).json()["items"]
    monkeypatch.setattr(voice, "TIMEOUT", 1); ai["reply"] = lambda b: time.sleep(2) or (200, {}); assert go()[0] == 504
    voice.save("http://127.0.0.1:9", KEY, "uji"); assert go()[0] == 502
    for t in ("", "  \n"): assert c.post("/v1/voice/parse", json={"text": t}).status_code == 422
    assert "terlalu panjang" in c.post("/v1/voice/parse", json={"text": "a" * 12_001}).json()["detail"]


def test_status_belum_dipasang_dan_wajib_login(c, ai):
    assert c.get("/v1/voice/status").json() == {"ready": True, "model": "uji", "host": "127.0.0.1", "hear": None}
    assert stat.S_IMODE(os.stat(voice.conf_path()).st_mode) == 0o600
    voice.save("http://contoh.com", KEY, "uji"); assert c.get("/v1/voice/status").json()["ready"] is False  # kunci tidak boleh lewat http
    os.remove(voice.conf_path()); assert c.get("/v1/voice/status").json() == {"ready": False, "model": None, "host": None, "hear": None}
    r = c.post("/v1/voice/parse", json={"text": "x"}); assert r.status_code == 409 and "belum dipasang" in r.json()["detail"]
    assert KEY not in json.dumps(c.get("/v1/export").json())
    k = TestClient(app); assert k.get("/v1/voice/status").status_code == 401 and k.post("/v1/voice/parse", json={"text": "x"}).status_code == 401


def test_satu_per_satu_dan_batas_harian(c, ai, monkeypatch):
    go, done = threading.Event(), []
    ai["reply"] = lambda b: go.wait(5) and (200, {"items": []})
    t = threading.Thread(target=lambda: done.append(c.post("/v1/voice/parse", json={"text": "x"}).status_code)); t.start()
    while not voice._busy.locked(): time.sleep(.01)
    assert c.post("/v1/voice/parse", json={"text": "x"}).status_code == 429
    t0 = time.time(); assert c.get("/v1/tasks").status_code == 200 and time.time() - t0 < 1  # API lain tidak ikut menunggu
    go.set(); t.join(); assert done == [200]
    voice._used["n"] = voice.PER_DAY; assert "hari ini" in c.post("/v1/voice/parse", json={"text": "x"}).json()["detail"]


def test_skrip_pasang(c, ai, tmp_path):
    os.remove(voice.conf_path())
    def run(answers):  # getpass membaca stdin kalau tidak ada terminal
        return subprocess.run([sys.executable, "-W", "ignore", "-m", "app.voice"], cwd=SERVER, input=answers, text=True, capture_output=True, start_new_session=True, env=dict(os.environ, PHONEREM_DB=str(tmp_path / "t.db")))
    ai["reply"] = lambda b: (200, {"items": [{"title": "Telepon bengkel", "start": "2099-01-06T09:00"}]})
    r = run(f"{ai['url']}\nuji-2\n{KEY}\n"); assert r.returncode == 0 and "Berhasil" in r.stdout and KEY not in r.stdout + r.stderr, r.stdout + r.stderr
    assert voice.conf() == {"url": ai["url"], "key": KEY, "model": "uji-2"}
    ai["reply"] = lambda b: (401, "")
    r = run(f"\n\nsalah\n"); assert r.returncode == 1 and "ditolak" in r.stdout and voice.conf()["key"] == KEY
    r = run(f"https://lain.contoh\n\n\n"); assert r.returncode == 1 and "kosong" in r.stdout  # kunci lama tidak dikirim ke penyedia lain


# ------------------------------------------------------------------ temuan tinjauan
def test_jawaban_penyedia_yang_rusak_tidak_jadi_500(c, ai, monkeypatch):
    def go(raw):
        ai["reply"] = lambda b: (200, raw if isinstance(raw, bytes) else json.dumps(raw).encode()); r = TestClient(app, raise_server_exceptions=False, headers=c.headers).post("/v1/voice/parse", json={"text": "x"}); return r.status_code
    for content in (None, [{"type": "text", "text": "{}"}], 5):  # penolakan model, isi berbentuk daftar
        assert go({"choices": [{"message": {"content": content}}]}) == 502, content
    assert go(b"[" * 200_000) == 502
    post = lambda *a: (_ for _ in ()).throw(http.client.IncompleteRead(b"x"))  # sambungan putus di tengah jawaban
    monkeypatch.setattr(voice, "_post", post); assert go({}) == 502


def test_jawaban_terpotong_tidak_diulang(c, ai):
    ai["reply"] = lambda b: (200, json.dumps({"choices": [{"finish_reason": "length", "message": {"content": '{"items": [{"title": "Se'}}]}).encode())
    n = len(ai["seen"]); r = c.post("/v1/voice/parse", json={"text": "x"}); assert r.status_code == 502 and "Bagi jadi dua" in r.json()["detail"] and len(ai["seen"]) == n + 1


def test_kolom_berisi_objek(c, ai):
    i = one(c, ai, due={"date": "2099-01-06"}, repeat={"freq": "day", "until": {}, "start_date": {"a": 1}}, waiting=None); assert i["repeat"]["start_date"] == "2099-01-05"
    assert one(c, ai, due={"date": "2099-01-06"})["unsure"] == ["due"]


def test_batas_waktu_total(c, ai, monkeypatch):
    """Penyedia yang mengirim sebagian lalu diam: tidak boleh memegang giliran sampai dua kali batasnya."""
    import socket
    s = socket.create_server(("127.0.0.1", 0)); monkeypatch.setattr(voice, "TIMEOUT", 2)
    def serve():
        k, _ = s.accept(); k.recv(65536); k.sendall(b"HTTP/1.1 200 OK\r\nContent-Length: 999\r\n\r\n"); time.sleep(1.8); k.sendall(b"\n"); time.sleep(3); k.close()
    threading.Thread(target=serve, daemon=True).start(); voice.save(f"http://127.0.0.1:{s.getsockname()[1]}", KEY, "uji")
    t0 = time.time(); assert c.post("/v1/voice/parse", json={"text": "x"}).status_code == 504 and time.time() - t0 < 3; s.close()


def test_ulangan_yang_diganti_server_ditandai(c, ai):
    assert one(c, ai, repeat={"freq": "day", "every": 14})["unsure"] == ["repeat"]  # tiap 14 hari jangan diam-diam jadi tiap hari
    assert one(c, ai, repeat={"freq": "day", "every": 2})["unsure"] == [] and one(c, ai, repeat={"freq": "day", "every": None})["unsure"] == []
    assert one(c, ai, repeat={"freq": "week", "days": [1], "start_date": "2099-02-02"})["repeat"]["start_date"] == "2099-02-02"
    i = one(c, ai, repeat={"freq": "week", "days": [6, 7], "every": "2"}, estimate_min=2400); assert (i["repeat"]["days"], i["repeat"]["every"], i["unsure"]) == ([0, 6], 2, ["estimate"])
    assert one(c, ai, repeat={"freq": "week", "days": [1], "start_date": "bulan depan"})["unsure"] == ["repeat"]


def test_menunggu_pada_yang_berulang_jadi_catatan(c, ai):
    i = one(c, ai, notes="kirim ke klien", repeat={"freq": "day"}, waiting={"for": "Pak Budi", "what": "data suplai"}); assert i["waiting"] is None and i["notes"] == "kirim ke klien\nMenunggu Pak Budi: data suplai"


def test_lebih_dari_30_dikabarkan(c, ai):
    assert "30" in say(c, ai, *[{"title": f"t{n}"} for n in range(31)])["note"] and say(c, ai, *[{"title": f"t{n}"} for n in range(30)])["note"] == ""


def test_perintah_ai_tidak_bertentangan(c, ai):
    say(c, ai); p = ai["seen"][-1][2]["messages"][0]["content"]
    for x in ('"start_date"', "31 = akhir bulan", "hari mengerjakannya disebut tanpa jam", "15:00", "jam disebut tanpa hari"): assert x in p, x


@pytest.mark.skipif(os.getuid() != 0, reason="butuh root")
def test_dipasang_sebagai_root_tetap_terbaca_layanan(c, ai, tmp_path):
    os.chown(tmp_path, 65534, 65534); voice.save(ai["url"], KEY, "uji"); s = os.stat(voice.conf_path()); assert (s.st_uid, s.st_gid, stat.S_IMODE(s.st_mode)) == (65534, 65534, 0o600)


# ------------------------------------------------------------------ suara jadi teks
class Ear:
    """Penyedia tiruan berformat OpenAI: mencatat isi multipart, menjawab sesuai `reply`."""
    def __init__(self):
        me = self
        self.seen, self.reply = [], (200, {"text": "Pelajari FT Bangka."})

        class H(BaseHTTPRequestHandler):
            def do_POST(self):
                raw = self.rfile.read(int(self.headers["Content-Length"]))
                mark = b"--" + self.headers["Content-Type"].split("boundary=")[1].encode()
                parts = {}
                for x in raw.split(mark)[1:-1]:
                    head, body = x.strip(b"\r\n").split(b"\r\n\r\n", 1) if b'name="file"' not in x else x[2:-2].split(b"\r\n\r\n", 1)
                    parts[head.split(b'name="')[1].split(b'"')[0].decode()] = body
                me.seen.append((self.path, self.headers["Authorization"], parts))
                code, out = me.reply
                b = out if isinstance(out, bytes) else json.dumps(out).encode()
                self.send_response(code); self.send_header("Content-Length", str(len(b))); self.end_headers(); self.wfile.write(b)

            def log_message(self, *a):
                pass
        self.s = ThreadingHTTPServer(("127.0.0.1", 0), H)
        threading.Thread(target=self.s.serve_forever, daemon=True).start()
        self.url = f"http://127.0.0.1:{self.s.server_port}"


@pytest.fixture()
def ear(c):
    e = Ear()
    voice._heard.update(day="", s=0.0)
    voice.save(e.url, KEY, "whisper-large-v3", "telinga")
    yield e
    e.s.shutdown()


def send(c, n=32_000, before="", audio=None):
    import base64
    return c.post("/v1/voice/hear", json={"audio": base64.b64encode(b"\x01\x02" * (n // 2)).decode() if audio is None else audio, "before": before})


def test_suara_dikirim_dengan_nama_dan_istilah(c, ear):
    loop = c.post("/v1/projects", json={"name": "OnG"}).json()["id"]
    c.post("/v1/plans", json={"loop_id": loop, "name": "FS Kalbar", "milestones": []})
    assert send(c, before="Besok pagi.").json() == {"text": "Pelajari FT Bangka."}
    path, key, f = ear.seen[0]
    assert path == "/audio/transcriptions" and key == "Bearer " + KEY and f["model"] == b"whisper-large-v3" and f["language"] == b"id"
    assert f["file"][:4] == b"RIFF" and len(f["file"]) == 44 + 32_000 and f["file"][44:] == b"\x01\x02" * 16_000
    assert f["prompt"].decode() == "FT Bangka, FT Banggai, FT Kalbar, kertas kerja, OnG, FS Kalbar. Besok pagi."
    assert c.put("/v1/prefs/voice.terms", json={"value": " Banggai,  TMMIN , banggai"}).json()["value"] == "Banggai, TMMIN , banggai"
    send(c)
    assert ear.seen[1][2]["prompt"].decode().strip() == "Banggai, TMMIN, OnG, FS Kalbar."
    c.put("/v1/prefs/voice.terms", json={"value": ""})
    send(c, before="x" * 2000)
    assert len(ear.seen[2][2]["prompt"]) < 650
    assert c.put("/v1/prefs/voice.terms", json={"value": "a" * 601}).status_code == 422


def test_suara_status_dan_salah_bentuk(c, ear):
    assert c.get("/v1/voice/status").json()["hear"] == {"model": "whisper-large-v3", "host": "127.0.0.1"}
    for r in (send(c, audio="bukan base64!"), send(c, audio=""), send(c, n=100), send(c, n=voice.MAX_SECONDS * 32_000 + 2)):
        assert r.status_code == 422
    assert not ear.seen
    assert TestClient(app).post("/v1/voice/hear", json={"audio": ""}).status_code == 401
    os.remove(voice.conf_path("telinga"))
    assert send(c).status_code == 409 and c.get("/v1/voice/status").json()["hear"] is None


@pytest.mark.parametrize("code,out,want,msg", [(401, {}, 502, "pasang-suara.sh"), (404, {}, 502, "nama model"), (429, {}, 429, "Jatah"), (500, {}, 502, "500"), (200, b"<html>", 502, "tidak bisa dibaca"), (200, {"x": 1}, 502, "tidak bisa dibaca")])
def test_suara_galat(c, ear, code, out, want, msg):
    ear.reply = (code, out)
    r = send(c)
    assert r.status_code == want and msg in r.json()["detail"] and KEY not in r.text


def test_suara_mati_petunjuk_bocor_dan_jatah(c, ear, monkeypatch):
    ear.reply = (200, {"text": "FT Bangka, FT Banggai, FT Kalbar."})  # suaranya tidak jelas: Whisper membacakan petunjuknya
    assert send(c).json() == {"text": ""}
    ear.reply = (200, {"text": "FT Bangka."})
    assert send(c).json() == {"text": "FT Bangka."}
    monkeypatch.setattr(voice, "EAR_PER_DAY", 30)
    assert send(c).status_code == 200 and send(c).status_code == 429
    voice._heard.update(s=0.0)
    ear.s.shutdown(); ear.s.server_close()
    r = send(c)
    assert r.status_code == 502 and "tidak bisa menghubungi" in r.json()["detail"]


def test_pasang_pengenal_suara(c, ear, monkeypatch, capsys):
    import getpass
    os.remove(voice.conf_path("telinga"))
    before = open(voice.conf_path()).read()
    monkeypatch.setattr("builtins.input", lambda q: ear.url if "Alamat" in q else "")
    monkeypatch.setattr(getpass, "getpass", lambda q: KEY)
    ear.reply = (401, {})
    assert voice.main("telinga") == 1 and voice.conf("telinga") is None
    ear.reply = (200, {"text": ""})
    assert voice.main("telinga") == 0 and voice.conf("telinga")["model"] == "whisper-large-v3"
    assert stat.S_IMODE(os.stat(voice.conf_path("telinga")).st_mode) == 0o600 and open(voice.conf_path()).read() == before
    assert KEY not in capsys.readouterr().out


def test_istilah_ikut_ke_penyusun(c, ai):
    c.put("/v1/prefs/voice.terms", json={"value": "Banggai, kertas kerja"})
    say(c, ai)
    p = ai["seen"][-1][2]["messages"][0]["content"]
    assert "Istilah yang sering dia sebut: Banggai, kertas kerja" in p and "Salah dengar" in p


# ------------------------------------------------------------------ jam dipilihkan dari waktu kosong
ARRANGE = voice.arrange


@pytest.fixture()
def slot(c, monkeypatch):
    monkeypatch.setattr(voice, "arrange", ARRANGE)  # sekarang Senin 5 Jan 2099 10.00


def _sesi(c, start, end):
    t = c.post("/v1/tasks", json={"title": "Sudah ada"}).json()["id"]
    assert c.post("/v1/blocks", json={"task_id": t, "start": start + ":00+07:00", "end": end + ":00+07:00"}).status_code < 300


def test_jam_dipilihkan(c, ai, slot):
    _sesi(c, "2099-01-06T19:00", "2099-01-06T20:00")
    r = say(c, ai, {"title": "Pelajari kertas kerja", "kind": "work", "estimate_min": 90}, {"title": "Laporan ke teman", "kind": "reminder", "estimate_min": 15, "due": "2099-01-11"},
            {"title": "Rapat", "start": "2099-01-06T20:00", "estimate_min": 60}, {"title": "Belajar", "kind": "work", "day": "2099-01-07", "estimate_min": 60})["items"]
    a, b, d, e = r
    assert (d["start"], d["auto"], d["unsure"]) == ("2099-01-06T20:00", False, [])  # yang disebut tidak diubah
    assert (e["start"], e["auto"], e["unsure"]) == ("2099-01-07T19:00", True, ["start"])
    assert a["start"] == "2099-01-07T20:00" and a["auto"]  # Selasa malam sisa satu jam: tidak bentrok dengan sesi lama maupun usulan lain
    assert b["start"] == "2099-01-11T09:00" and b["due"] == "2099-01-11"  # pengingat di hari deadline-nya
    assert all("day" not in i for i in r)


def test_jam_dipilihkan_batasnya(c, ai, slot):
    i = one(c, ai, day="2099-01-07", estimate_min=300, kind="work"); assert i["start"] == "2099-01-07T08:00"  # tidak muat malam: dari jam 8
    i = one(c, ai, due="2099-01-05", kind="work", estimate_min=60); assert i["start"] == "2099-01-05T19:00"
    i = one(c, ai, day="2099-01-07", estimate_min=1200); assert (i["start"], i["due"], i["auto"]) == (None, "2099-01-07", False)  # tidak ada slot: harinya tetap ada
    i = one(c, ai, repeat={"freq": "day", "every": 1, "time": None}); assert i["start"] is None and i["repeat"]
    i = one(c, ai, waiting={"for": "Budi", "what": "x", "chase": "2099-01-08"}, day="2099-01-07"); assert i["start"] is None and i["waiting"] and i["due"] is None
    i = one(c, ai, due="2099-01-01", kind="work"); assert i["start"] == "2099-01-06T19:00" and "due" in i["unsure"]  # deadline sudah lewat: secepatnya
    c.put("/v1/prefs/cap.weekday", json={"value": 120}); _sesi(c, "2099-01-06T08:00", "2099-01-06T10:00")
    assert one(c, ai, kind="work", estimate_min=60)["start"] == "2099-01-07T19:00"  # Selasa sudah penuh
    many = say(c, ai, *[{"title": f"T{n}", "kind": "work", "estimate_min": 120} for n in range(20)])["items"]
    got = [i["start"] for i in many if i["start"]]
    assert len(got) == len(set(got)) and got
