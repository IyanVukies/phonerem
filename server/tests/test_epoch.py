"""epoch: penanda bagi klien bahwa cadangan baru saja dipulihkan."""
import importlib.util
import os
import sqlite3

from app import db

spec = importlib.util.spec_from_file_location("bu", os.path.join(os.path.dirname(__file__), "..", "deploy", "backup_util.py"))
bu = importlib.util.module_from_spec(spec); spec.loader.exec_module(bu)


def test_epoch_tetap_lalu_berganti_setelah_pulih(tmp_path):
    a = str(tmp_path / "a.db"); db.reset_for_tests(a)
    first = db.epoch(db.get_con())
    db.reset_for_tests(a)
    assert db.epoch(db.get_con()) == first
    b = str(tmp_path / "b.db")
    con = sqlite3.connect(b); db.get_con().backup(con); con.close()
    bu.bump_rev(b, a)
    assert sqlite3.connect(b).execute("SELECT value FROM meta WHERE key='epoch'").fetchone()[0] != first
