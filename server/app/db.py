"""SQLite: satu file, cukup untuk satu pengguna. Setiap perubahan menaikkan `rev` global
supaya klien (Android, PC, MCP) bisa sinkron dengan `GET /v1/sync?since=<rev>`."""

import os
import sqlite3
import threading
import time
import uuid
from contextlib import contextmanager

DB_PATH = os.environ.get("PHONEREM_DB", os.path.join(os.path.dirname(__file__), "..", "data", "phonerem.db"))

_lock = threading.RLock()  # reentrant: di dalam tx()/read() masih boleh membaca lewat get_con()

SYNC_TABLES = ("projects", "plans", "milestones", "repeats", "tasks", "notes", "subtasks", "blocks", "focus", "hydration", "sleep", "prefs")

SCHEMA = """
CREATE TABLE IF NOT EXISTS meta (key TEXT PRIMARY KEY, value TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS users (
  id TEXT PRIMARY KEY, username TEXT UNIQUE NOT NULL, pw_hash TEXT NOT NULL, created_at INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS tokens (
  token_hash TEXT PRIMARY KEY, user_id TEXT NOT NULL, device TEXT NOT NULL,
  created_at INTEGER NOT NULL, last_used INTEGER
);
CREATE TABLE IF NOT EXISTS projects (
  id TEXT PRIMARY KEY, name TEXT NOT NULL, color TEXT NOT NULL, position REAL NOT NULL DEFAULT 0,
  archived INTEGER NOT NULL DEFAULT 0,
  created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, rev INTEGER NOT NULL, deleted INTEGER NOT NULL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS tasks (
  id TEXT PRIMARY KEY, project_id TEXT, title TEXT NOT NULL, notes TEXT NOT NULL DEFAULT '',
  status TEXT NOT NULL DEFAULT 'todo', due TEXT, estimate_min INTEGER, position REAL NOT NULL DEFAULT 0,
  done_at INTEGER,
  created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, rev INTEGER NOT NULL, deleted INTEGER NOT NULL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS blocks (
  id TEXT PRIMARY KEY, task_id TEXT, title TEXT, start TEXT NOT NULL, "end" TEXT NOT NULL,
  start_ts INTEGER NOT NULL, end_ts INTEGER NOT NULL,
  ring INTEGER NOT NULL DEFAULT 1, ring_lead_min INTEGER NOT NULL DEFAULT 10,
  created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, rev INTEGER NOT NULL, deleted INTEGER NOT NULL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS focus (
  id TEXT PRIMARY KEY, task_id TEXT, start_ts INTEGER NOT NULL, end_ts INTEGER NOT NULL, minutes INTEGER NOT NULL,
  created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, rev INTEGER NOT NULL, deleted INTEGER NOT NULL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS hydration (
  id TEXT PRIMARY KEY, ts INTEGER NOT NULL, sips INTEGER NOT NULL, ml_per_sip INTEGER NOT NULL,
  created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, rev INTEGER NOT NULL, deleted INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX IF NOT EXISTS idx_hydration_rev ON hydration(rev);
CREATE TABLE IF NOT EXISTS sleep (
  id TEXT PRIMARY KEY, sleep_ts INTEGER NOT NULL, wake_ts INTEGER,
  actual_sleep_ts INTEGER, actual_wake_ts INTEGER, source TEXT NOT NULL DEFAULT 'button',
  created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, rev INTEGER NOT NULL, deleted INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX IF NOT EXISTS idx_sleep_rev ON sleep(rev);
-- paling banyak satu sesi tidur aktif (belum Wake)
CREATE UNIQUE INDEX IF NOT EXISTS uq_sleep_active ON sleep((1)) WHERE deleted = 0 AND wake_ts IS NULL;
CREATE TABLE IF NOT EXISTS prefs (
  id TEXT PRIMARY KEY, value TEXT NOT NULL,
  created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, rev INTEGER NOT NULL, deleted INTEGER NOT NULL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS subtasks (
  id TEXT PRIMARY KEY, task_id TEXT NOT NULL, title TEXT NOT NULL, done INTEGER NOT NULL DEFAULT 0,
  position REAL NOT NULL DEFAULT 0,
  created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, rev INTEGER NOT NULL, deleted INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX IF NOT EXISTS idx_subtasks_task ON subtasks(task_id);
CREATE INDEX IF NOT EXISTS idx_subtasks_rev ON subtasks(rev);
CREATE INDEX IF NOT EXISTS idx_projects_rev ON projects(rev);
CREATE INDEX IF NOT EXISTS idx_tasks_rev ON tasks(rev);
CREATE INDEX IF NOT EXISTS idx_tasks_project ON tasks(project_id);
CREATE INDEX IF NOT EXISTS idx_blocks_rev ON blocks(rev);
CREATE INDEX IF NOT EXISTS idx_blocks_time ON blocks(start_ts, end_ts);
-- Project di layar = `plans` (server 0.9); tabel `projects` di layar bernama Loop. Lihat docs/manage-project.md
CREATE TABLE IF NOT EXISTS plans (
  id TEXT PRIMARY KEY, loop_id TEXT, name TEXT NOT NULL, target TEXT, position REAL NOT NULL DEFAULT 0,
  paused_until TEXT, done_at INTEGER,
  created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, rev INTEGER NOT NULL, deleted INTEGER NOT NULL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS milestones (
  id TEXT PRIMARY KEY, plan_id TEXT NOT NULL, title TEXT NOT NULL, target TEXT, estimate_min INTEGER,
  position REAL NOT NULL DEFAULT 0, done_at INTEGER,
  created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, rev INTEGER NOT NULL, deleted INTEGER NOT NULL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS notes (
  id TEXT PRIMARY KEY, plan_id TEXT NOT NULL, body TEXT NOT NULL DEFAULT '', kind TEXT NOT NULL DEFAULT 'note',
  reason TEXT NOT NULL DEFAULT '', url TEXT, superseded_by TEXT,
  created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, rev INTEGER NOT NULL, deleted INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX IF NOT EXISTS idx_plans_rev ON plans(rev);
CREATE INDEX IF NOT EXISTS idx_milestones_rev ON milestones(rev);
CREATE INDEX IF NOT EXISTS idx_milestones_plan ON milestones(plan_id);
CREATE INDEX IF NOT EXISTS idx_notes_rev ON notes(rev);
CREATE INDEX IF NOT EXISTS idx_notes_plan ON notes(plan_id);
-- aturan task berulang (server 0.10); tiap pengulangannya task biasa. Lihat docs/berulang-kapasitas.md
CREATE TABLE IF NOT EXISTS repeats (
  id TEXT PRIMARY KEY, title TEXT NOT NULL, notes TEXT NOT NULL DEFAULT '', project_id TEXT, plan_id TEXT,
  priority INTEGER, complexity INTEGER, kind TEXT NOT NULL DEFAULT 'reminder', estimate_min INTEGER,
  freq TEXT NOT NULL, every INTEGER NOT NULL DEFAULT 1, days TEXT, month_day INTEGER, time TEXT,
  ring INTEGER NOT NULL DEFAULT 1, ring_lead_min INTEGER NOT NULL DEFAULT 10, start_date TEXT NOT NULL, until TEXT,
  paused INTEGER NOT NULL DEFAULT 0, skips TEXT NOT NULL DEFAULT '',
  created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, rev INTEGER NOT NULL, deleted INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX IF NOT EXISTS idx_repeats_rev ON repeats(rev);
-- tautan yang diputus saat menghapus, supaya bisa disambung lagi saat dipulihkan
CREATE TABLE IF NOT EXISTS trash_links (
  batch TEXT NOT NULL, tbl TEXT NOT NULL, row_id TEXT NOT NULL, col TEXT NOT NULL, target TEXT NOT NULL,
  created_at INTEGER NOT NULL, PRIMARY KEY (batch, tbl, row_id, col)
);
-- siapa terakhir mengubah tiap kolom, untuk mendeteksi dua perangkat mengubah hal yang sama
CREATE TABLE IF NOT EXISTS changes (
  tbl TEXT NOT NULL, row_id TEXT NOT NULL, col TEXT NOT NULL, rev INTEGER NOT NULL, who TEXT NOT NULL, device TEXT NOT NULL,
  PRIMARY KEY (tbl, row_id, col)
);
CREATE TABLE IF NOT EXISTS conflicts (
  id TEXT PRIMARY KEY, tbl TEXT NOT NULL, row_id TEXT NOT NULL, title TEXT NOT NULL, device TEXT NOT NULL,
  fields TEXT NOT NULL, created_at INTEGER NOT NULL, restored_at INTEGER
);
-- OAuth untuk konektor MCP (Claude)
CREATE TABLE IF NOT EXISTS oauth_clients (client_id TEXT PRIMARY KEY, info TEXT NOT NULL, created_at INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS oauth_pending (id TEXT PRIMARY KEY, client_id TEXT NOT NULL, params TEXT NOT NULL, expires_at REAL NOT NULL);
CREATE TABLE IF NOT EXISTS oauth_codes (code_hash TEXT PRIMARY KEY, data TEXT NOT NULL, expires_at REAL NOT NULL);
CREATE TABLE IF NOT EXISTS oauth_tokens (
  token_hash TEXT PRIMARY KEY, kind TEXT NOT NULL, client_id TEXT NOT NULL, subject TEXT NOT NULL,
  scopes TEXT NOT NULL, resource TEXT, pair_hash TEXT, expires_at INTEGER NOT NULL, created_at INTEGER NOT NULL
);
"""


def now_ms() -> int:
    return int(time.time() * 1000)


def new_id() -> str:
    return str(uuid.uuid4())


def connect() -> sqlite3.Connection:
    os.makedirs(os.path.dirname(os.path.abspath(DB_PATH)), exist_ok=True)
    con = sqlite3.connect(DB_PATH, check_same_thread=False, isolation_level=None)
    con.row_factory = sqlite3.Row
    con.execute("PRAGMA journal_mode=WAL")
    con.execute("PRAGMA foreign_keys=ON")
    con.execute("PRAGMA busy_timeout=5000")
    return con


_con: sqlite3.Connection | None = None


class _Rows:
    """Hasil yang sudah diambil semuanya, jadi tidak lagi memegang statement SQLite."""

    def __init__(self, cur: sqlite3.Cursor):
        self.rowcount, self._it = cur.rowcount, iter(cur.fetchall())

    def __iter__(self):
        return self._it

    def fetchone(self):
        return next(self._it, None)

    def fetchall(self) -> list:
        return list(self._it)


class _Shared:
    """Koneksi bersama untuk pemakaian di luar tx()/read(). Endpoint berjalan di banyak thread, sedangkan modul sqlite3 memakai ulang
    statement untuk SQL yang sama: tanpa kunci, parameter dua permintaan tertukar (token sah dijawab 401, data yang ada dijawab 404)."""

    def execute(self, sql: str, args=()) -> _Rows:
        with _lock:
            return _Rows(_raw().execute(sql, args))


def get_con() -> _Shared:
    _raw()
    return _Shared()


def _raw() -> sqlite3.Connection:
    global _con
    if _con is None:
        with _lock:
            if _con is None:  # dipakai hanya kalau migrasi tuntas; kalau gagal, /health ikut gagal dan update.sh tahu
                con = connect()
                try:
                    con.executescript(SCHEMA)
                    con.execute("INSERT OR IGNORE INTO meta(key, value) VALUES ('rev', '0')")
                    con.execute("INSERT OR IGNORE INTO meta(key, value) VALUES ('epoch', ?)", (new_id(),))
                    _migrate(con)
                except Exception:
                    con.close()
                    raise
                _con = con
    return _con


def _migrate(con: sqlite3.Connection) -> None:
    """Tambah kolom baru ke database lama tanpa menghapus data."""
    cols = {r[1] for r in con.execute("PRAGMA table_info(tasks)")}
    if "priority" not in cols:
        con.execute("ALTER TABLE tasks ADD COLUMN priority INTEGER")
    if "complexity" not in cols:
        con.execute("ALTER TABLE tasks ADD COLUMN complexity INTEGER")
    if "kind" not in cols:  # reminder = acara/pengingat, work = kerja (alarmnya punya tombol fokus)
        con.execute("ALTER TABLE tasks ADD COLUMN kind TEXT NOT NULL DEFAULT 'reminder'")
    for col, typ in (("plan_id", "TEXT"), ("milestone_id", "TEXT"), ("waiting_for", "TEXT"), ("waiting_what", "TEXT"),
                     ("waiting_since", "TEXT"), ("chase", "TEXT"), ("chase_count", "INTEGER NOT NULL DEFAULT 0"),
                     ("repeat_id", "TEXT"), ("repeat_date", "TEXT"), ("repeat_own", "INTEGER NOT NULL DEFAULT 0"),
                     ("missed", "INTEGER NOT NULL DEFAULT 0")):
        if col not in cols:
            con.execute(f"ALTER TABLE tasks ADD COLUMN {col} {typ}")
    con.execute("CREATE INDEX IF NOT EXISTS idx_tasks_plan ON tasks(plan_id)")
    con.execute("CREATE INDEX IF NOT EXISTS idx_tasks_repeat ON tasks(repeat_id, repeat_date) WHERE repeat_id IS NOT NULL")
    for table in SYNC_TABLES:  # semua baris yang terhapus dalam satu operasi punya del_batch yang sama
        if "del_batch" not in {r[1] for r in con.execute(f"PRAGMA table_info({table})")}:
            con.execute(f"ALTER TABLE {table} ADD COLUMN del_batch TEXT")
        con.execute(f"CREATE INDEX IF NOT EXISTS idx_{table}_batch ON {table}(del_batch) WHERE del_batch IS NOT NULL")


def reset_for_tests(path: str) -> None:
    global _con, DB_PATH
    if _con is not None:
        _con.close()
    _con = None
    DB_PATH = path


@contextmanager
def tx():
    """Transaksi tulis; semua penulisan lewat satu kunci (SQLite + 1 proses)."""
    con = _raw()
    with _lock:
        con.execute("BEGIN IMMEDIATE")
        try:
            yield con
            con.execute("COMMIT")
        except Exception:
            con.execute("ROLLBACK")
            raise


@contextmanager
def read():
    """Baca beberapa tabel sekaligus tanpa melihat transaksi tulis yang baru setengah jalan (koneksinya sama)."""
    con = _raw()
    with _lock:
        yield con


def next_rev(con: sqlite3.Connection) -> int:
    con.execute("UPDATE meta SET value = CAST(value AS INTEGER) + 1 WHERE key = 'rev'")
    return int(con.execute("SELECT value FROM meta WHERE key = 'rev'").fetchone()[0])


def epoch(con: sqlite3.Connection) -> str:
    return con.execute("SELECT value FROM meta WHERE key = 'epoch'").fetchone()[0]


def current_rev() -> int:
    return int(get_con().execute("SELECT value FROM meta WHERE key = 'rev'").fetchone()[0])
