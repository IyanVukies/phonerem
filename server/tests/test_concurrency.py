"""Banyak permintaan bersamaan (HP, PC, Claude) dan migrasi yang gagal di tengah jalan."""
import sqlite3
import threading

import pytest

from app import auth, db, store


def test_permintaan_bersamaan_tidak_tertukar(tmp_path):
    """Dulu token sah kadang dijawab 401 (aplikasi lama langsung keluar) dan data yang ada dijawab 404 (antrean dibuang)."""
    db.reset_for_tests(str(tmp_path / "t.db"))
    auth.create_user("tegar", "rahasia-panjang-123")
    creds = [auth.HTTPAuthorizationCredentials(scheme="Bearer", credentials=auth.login("tegar", "rahasia-panjang-123", f"HP{i}"))
             for i in range(8)]
    with db.tx() as con:
        for i in range(8):
            store.insert(con, "tasks", {"id": f"T{i}", "title": "x"})
    wrong = []

    def work(i):
        for _ in range(400):
            try:
                if auth.current_user(creds[i])["device"] != f"HP{i}" or store.get(db.get_con(), "tasks", f"T{i}")["id"] != f"T{i}":
                    wrong.append("tertukar")
            except Exception as e:
                wrong.append(repr(e))
    ts = [threading.Thread(target=work, args=(i,)) for i in range(8)]
    [t.start() for t in ts]
    [t.join() for t in ts]
    assert not wrong, (len(wrong), wrong[:3])


def test_migrasi_gagal_tidak_dianggap_sehat(tmp_path, monkeypatch):
    db.reset_for_tests(str(tmp_path / "t.db"))
    asli = db._migrate

    def penuh(con):
        raise sqlite3.OperationalError("database or disk is full")
    monkeypatch.setattr(db, "_migrate", penuh)
    for _ in range(2):  # dulu panggilan kedua berhasil dengan database setengah jadi
        with pytest.raises(sqlite3.OperationalError):
            db.current_rev()
    monkeypatch.setattr(db, "_migrate", asli)
    assert db.current_rev() == 0


@pytest.mark.parametrize("url", ["\x01javascript:alert(1)", "java\tscript:alert(1)", " \x1fData:text/html,x"])
def test_link_berbahaya_dengan_karakter_kontrol(url):
    from app.main import NoteIn
    with pytest.raises(ValueError):
        NoteIn(url=url)
    assert NoteIn(url="https://a.b/c d").url == "https://a.b/c d"
