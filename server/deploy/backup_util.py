#!/usr/bin/env python3
"""Pembantu skrip cadangan (hanya pustaka standar Python): status JSON, salin/periksa SQLite, retensi.
Dipanggil dari backup.sh, restore-test.sh, dan restore.sh."""

import json
import os
import re
import sqlite3
import sys
import uuid
import time
from datetime import date, datetime
from urllib.parse import quote

KEYS = ("last_local", "last_offsite", "last_restore_test", "restore_ok", "offsite_configured", "error")
CORE = ("meta", "users", "projects", "tasks", "blocks")
# phonerem-2026-12-23-030000.db.gz[.age]; juga nama lama dari cron: phonerem-2026-12-23.db
NAME = re.compile(r"^phonerem-(\d{4})-(\d\d)-(\d\d)(?:-(\d{6}))?\.db(?:\.gz(?:\.age)?)?$")


def open_db(path: str, mode: str) -> sqlite3.Connection:
    return sqlite3.connect(f"file:{quote(os.path.abspath(path))}?mode={mode}", uri=True, timeout=30)


def tables(con) -> list[str]:
    return [r[0] for r in con.execute(
        "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' ORDER BY name")]


def columns(con, table: str) -> set[str]:
    return {r[1] for r in con.execute(f'PRAGMA table_info("{table}")')}


def count(con, table: str, where: str = "1", args=()) -> int:
    return con.execute(f'SELECT count(*) FROM "{table}" WHERE {where}', args).fetchone()[0]


# ---------------------------------------------------------------- status
def status(path: str, *changes: str) -> None:
    """status FILE key=json ... [clear=awalan]; nilai lain dipertahankan, ditulis atomik."""
    try:
        with open(path, encoding="utf-8") as f:
            old = json.load(f)
        if not isinstance(old, dict):
            old = {}
    except (OSError, ValueError):
        old = {}
    out = {k: old.get(k) for k in KEYS}
    for change in changes:
        key, _, value = change.partition("=")
        if key == "clear":
            if (out["error"] or "").startswith(value):
                out["error"] = None
        elif key == "error":
            out["error"] = " ".join(value.split())[:200] or None
        elif key in KEYS:
            out[key] = int(time.time()) if value == "now" else json.loads(value)
        else:
            raise SystemExit(f"kunci status tidak dikenal: {key}")
    out["offsite_configured"] = bool(out["offsite_configured"])
    tmp = f"{path}.tmp{os.getpid()}"
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(out, f)
        f.flush()
        os.fsync(f.fileno())
    os.replace(tmp, path)


# ---------------------------------------------------------------- database
def copy(src: str, dst: str) -> None:
    """Salinan konsisten lewat API backup SQLite (sama dengan `.backup`), aman saat API sedang menulis."""
    a, b = open_db(src, "rw"), sqlite3.connect(dst)
    a.backup(b)
    b.execute("PRAGMA journal_mode=DELETE")  # hasil satu berkas, tanpa -wal
    b.close()
    a.close()


def check(path: str) -> None:
    con = open_db(path, "rw")
    result = con.execute("PRAGMA integrity_check").fetchone()[0]
    if result != "ok":
        raise SystemExit("integrity_check gagal: " + result.splitlines()[0][:120])
    missing = sorted(set(CORE) - set(tables(con)))
    if missing:
        raise SystemExit("tabel tidak ada: " + ", ".join(missing))
    con.close()


def compare(backup: str, live: str, name: str) -> None:
    """Server tidak pernah menghapus baris data (hanya deleted=1), jadi semua baris yang sudah ada
    di database asli sebelum cadangan dibuat harus ada juga di cadangan."""
    m = NAME.match(name)
    if not m:
        raise SystemExit("nama berkas cadangan tidak dikenal")
    made = datetime.strptime("".join(m.group(1, 2, 3)) + (m.group(4) or "000000"), "%Y%m%d%H%M%S")
    before = int(made.timestamp() * 1000) - 60_000
    b, a = open_db(backup, "ro"), open_db(live, "rw")
    live_tables = set(tables(a))
    lost = [t for t in tables(b) if t not in live_tables]
    if lost:
        raise SystemExit("tabel cadangan tidak ada di database asli: " + ", ".join(lost)[:120])
    if count(a, "users") and not count(b, "users"):
        raise SystemExit("tabel users di cadangan kosong")
    total = 0
    for t in tables(b):
        n = count(b, t)
        total += n
        if {"created_at", "deleted"} <= columns(a, t):
            need = count(a, t, "created_at < ?", (before,))
            if n < need:
                raise SystemExit(f"tabel {t}: cadangan {n} baris, seharusnya minimal {need}")
    print(f"{len(tables(b))} tabel, {total} baris cocok")


def bump_rev(restored: str, live: str) -> None:
    """HP & PC sinkron dengan `rev > rev terakhir`. Database lama punya rev lebih kecil, jadi tanpa ini
    perangkat tidak akan melihat hasil pemulihan. Semua baris dinaikkan melewati rev yang sekarang."""
    q = "SELECT CAST(value AS INTEGER) FROM meta WHERE key = 'rev'"
    con = open_db(restored, "rw")
    mine = (con.execute(q).fetchone() or (0,))[0]
    try:
        a = open_db(live, "rw")
        base = max(mine, (a.execute(q).fetchone() or (0,))[0]) + 1000
        a.close()
    except sqlite3.Error:
        base = mine + 1_000_000  # database sekarang rusak/tidak ada
    with con:
        for t in tables(con):
            if {"rev", "deleted"} <= columns(con, t):
                con.execute(f'UPDATE "{t}" SET rev = rev + ?', (base,))
        con.execute("INSERT OR REPLACE INTO meta(key, value) VALUES ('rev', ?)", (str(base + mine),))
        # epoch baru: klien membuang salinan lokalnya (sisa data setelah cadangan) dan mengambil ulang semuanya
        con.execute("INSERT OR REPLACE INTO meta(key, value) VALUES ('epoch', ?)", (uuid.uuid4().hex,))
    con.close()


# ---------------------------------------------------------------- retensi
def sorted_names(names) -> list[tuple[str, date]]:
    found = []
    for n in names:
        if m := NAME.match(n):
            try:
                found.append((m.group(1, 2, 3) + (m.group(4) or "000000",), n, date(*map(int, m.group(1, 2, 3)))))
            except ValueError:
                pass
    return [(n, d) for _, n, d in sorted(found, reverse=True)]


def expired(names, daily: int, weekly: int, monthly: int, newest: int = 10) -> list[str]:
    """Nama yang boleh dihapus. Disimpan: terbaru per hari/minggu/bulan + `newest` berkas terakhir
    (cadangan manual atau sebelum update di hari yang sama tidak langsung hilang). Nama asing tidak disentuh."""
    items = sorted_names(names)
    keep = {n for n, _ in items[:newest]}
    rules = ((daily, lambda d: d), (weekly, lambda d: d.isocalendar()[:2]), (monthly, lambda d: (d.year, d.month)))
    for limit, bucket in rules:
        seen = set()
        for n, d in items:
            if bucket(d) not in seen and len(seen) < limit:
                seen.add(bucket(d))
                keep.add(n)
    return [n for n, _ in items if n not in keep]


def main(argv: list[str]) -> None:
    cmd, args = argv[0], argv[1:]
    if cmd == "expired":  # daily weekly monthly, nama dari stdin
        print("\n".join(expired(sys.stdin.read().split("\n"), *map(int, args))))
    elif cmd == "sort":  # terbaru dulu
        print("\n".join(n for n, _ in sorted_names(sys.stdin.read().split("\n"))))
    else:
        {"status": status, "copy": copy, "check": check, "compare": compare, "bump-rev": bump_rev}[cmd](*args)


if __name__ == "__main__":
    try:
        main(sys.argv[1:])
    except (sqlite3.Error, OSError) as e:
        raise SystemExit(f"{type(e).__name__}: {e}")
