"""Skrip cadangan dijalankan sungguhan di folder sementara: tanpa sudo, systemd, atau Google Drive.
Drive diganti remote rclone lokal (rclone, age, dan enkripsinya asli)."""

import fcntl
import gzip
import json
import os
import pty
import re
import select
import shutil
import socket
import sqlite3
import subprocess
import sys
import time
from datetime import date, timedelta
from pathlib import Path

import pytest

DEPLOY = Path(__file__).resolve().parents[1] / "deploy"
SERVER = DEPLOY.parent
sys.path.insert(0, str(DEPLOY))
import backup_util  # noqa: E402

offsite = pytest.mark.skipif(not (shutil.which("rclone") and shutil.which("age")), reason="butuh rclone dan age")
KEYS = {"last_local", "last_offsite", "last_restore_test", "restore_ok", "offsite_configured", "error"}
DATA = ("projects", "tasks", "blocks")


def script(path: Path, text: str) -> Path:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text)
    path.chmod(0o755)
    return path


def make_db(path: Path, tasks: int = 5, rev: int = 50) -> None:
    con = sqlite3.connect(path)
    con.execute("PRAGMA journal_mode=WAL")
    con.executescript("CREATE TABLE meta(key TEXT PRIMARY KEY, value TEXT NOT NULL); CREATE TABLE users(id TEXT);")
    for t in DATA:
        con.execute(f"CREATE TABLE {t}(id TEXT PRIMARY KEY, title TEXT, created_at INT, rev INT, deleted INT DEFAULT 0)")
    con.execute("INSERT INTO meta VALUES ('rev', ?)", (str(rev),))
    con.execute("INSERT INTO users VALUES ('u')")
    old = int(time.time() * 1000) - 3_600_000
    con.executemany("INSERT INTO tasks VALUES (?,?,?,?,0)", [(f"t{i}", "x" * 200, old, i + 1) for i in range(tasks)])
    con.commit()
    con.close()


class Box:
    def __init__(self, root: Path):
        self.root, self.data = root, root / "data"
        self.db = self.data / "phonerem.db"
        self.backups = self.data / "backups"
        self.conf, self.drive, self.bin = root / "conf", root / "drive", root / "bin"
        self.units, self.log = root / "units", root / "systemctl.log"
        self.health = root / "health"
        for d in (self.data, self.bin, self.units, self.drive):
            d.mkdir()
        make_db(self.db)
        self.health.write_text('{"ok":true}')
        script(self.bin / "systemctl", f'#!/bin/bash\necho "$*" >>"{self.log}"\n')
        self.env = {
            "PATH": f"{self.bin}:{os.environ['PATH']}", "HOME": str(root), "PHONEREM_DB": str(self.db),
            "PHONEREM_CONF_DIR": str(self.conf), "PHONEREM_SUDO": "", "PHONEREM_SYSTEMCTL": str(self.bin / "systemctl"),
            "PHONEREM_UNIT_DIR": str(self.units), "PHONEREM_OLD_CRON": str(root / "cron"),
            "PHONEREM_HEALTH_URL": self.health.as_uri(), "PHONEREM_HEALTH_WAIT": "2", "PHONEREM_LOCK_WAIT": "30",
            "GIT_CONFIG_GLOBAL": "/dev/null", "GIT_AUTHOR_NAME": "t", "GIT_AUTHOR_EMAIL": "t@t",
            "GIT_COMMITTER_NAME": "t", "GIT_COMMITTER_EMAIL": "t@t",
        }

    def run(self, name: str, *args, stdin: str = "", deploy: Path = DEPLOY, **env) -> subprocess.CompletedProcess:
        return subprocess.run(["bash", str(deploy / name), *map(str, args)], input=stdin, text=True,
                              capture_output=True, env={**self.env, **env}, timeout=90)

    def status(self) -> dict:
        st = json.loads((self.data / "backup-status.json").read_text())
        assert set(st) == KEYS
        return st

    def set_status(self, **kw) -> None:
        base = dict.fromkeys(KEYS) | {"offsite_configured": True}
        (self.data / "backup-status.json").write_text(json.dumps(base | kw))

    def local(self) -> list[str]:
        return sorted(p.name for p in self.backups.iterdir())

    def remote(self) -> list[str]:
        return sorted(p.name for p in self.drive.iterdir())

    def setup_offsite(self) -> None:
        self.conf.mkdir()
        subprocess.run(["age-keygen", "-o", self.conf / "backup.key"], check=True, capture_output=True)
        (self.conf / "rclone.conf").write_text("[gdrive]\ntype = local\n")
        (self.conf / "offsite.conf").write_text(f"REMOTE=gdrive:{self.drive}\n")

    def break_rclone(self, message: str) -> None:
        script(self.bin / "rclone", f"#!/bin/bash\necho '{message}' >&2\nexit 1\n")

    def exec(self, sql: str) -> None:
        con = sqlite3.connect(self.db)
        con.execute(sql)
        con.commit()
        con.close()

    def titles(self) -> list:
        con = sqlite3.connect(self.db)
        rows = con.execute("SELECT id, title, rev FROM tasks ORDER BY id").fetchall()
        con.close()
        return rows

    def no_leftovers(self) -> None:
        assert not list(self.data.glob(".tmp-cadangan*")) and not list(self.data.glob("*.tmp*"))


@pytest.fixture
def box(tmp_path):
    return Box(tmp_path)


# ------------------------------------------------------------------ cadangan
def test_syntax():
    for f in DEPLOY.glob("*.sh"):
        subprocess.run(["bash", "-n", f], check=True)


def test_local_backup_includes_wal(box):
    con = sqlite3.connect(box.db)  # dibiarkan terbuka: data terbaru masih di -wal
    con.execute("PRAGMA wal_autocheckpoint=0")
    con.execute("INSERT INTO tasks VALUES ('baru', 'di wal', 0, 9, 0)")
    con.commit()
    assert Path(f"{box.db}-wal").stat().st_size > 0
    (box.data / "backup-request").touch()
    r = box.run("backup.sh")
    assert r.returncode == 0, r.stderr
    path = Path(r.stdout.strip())
    out = box.root / "x.db"
    out.write_bytes(gzip.decompress(path.read_bytes()))
    assert sqlite3.connect(out).execute("SELECT count(*) FROM tasks").fetchone()[0] == 6
    st = box.status()
    assert abs(st["last_local"] - time.time()) < 30
    assert (st["last_offsite"], st["offsite_configured"], st["error"], st["restore_ok"]) == (None, False, None, None)
    assert not (box.data / "backup-request").exists()
    assert path.stat().st_mode & 0o077 == 0
    box.no_leftovers()
    con.close()


def test_corrupt_db_keeps_old_backups_and_timestamps(box):
    assert box.run("backup.sh").returncode == 0
    names = box.local()
    box.set_status(last_local=111, last_offsite=222)
    for mode in ("acak", "terpotong", "kosong", "hilang"):
        if mode == "acak":
            make_big = "WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i+1 FROM n WHERE i<2000) " \
                       "INSERT INTO tasks SELECT 'z'||i, hex(randomblob(100)), 0, 1, 0 FROM n"
            box.exec(make_big)
            raw = bytearray(box.db.read_bytes())
            raw[8192:40960] = os.urandom(32768)
            box.db.write_bytes(raw)
        elif mode == "terpotong":
            box.db.write_bytes(box.db.read_bytes()[:3000])
        elif mode == "kosong":
            box.db.write_bytes(b"")
        else:
            box.db.unlink()
        r = box.run("backup.sh")
        st = box.status()
        assert r.returncode == 1, mode
        assert (st["last_local"], st["last_offsite"]) == (111, 222)
        assert st["error"].startswith("Cadangan lokal:")
        assert box.local() == names
    assert not box.db.exists()  # tidak membuat database kosong
    box.no_leftovers()


def test_overlap(box):
    with open(box.data / ".backup.lock", "w") as f:
        fcntl.flock(f, fcntl.LOCK_EX)
        r = box.run("backup.sh", PHONEREM_LOCK_WAIT="1")
        assert r.returncode == 75 and "masih berjalan" in r.stderr
        assert not (box.data / "backup-status.json").exists()
        p = subprocess.Popen(["bash", DEPLOY / "backup.sh"], env=box.env, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        time.sleep(1)
        assert p.poll() is None and not box.backups.exists()  # menunggu giliran
    p.communicate(timeout=60)
    assert p.returncode == 0 and len(box.local()) == 1


def test_terminated_run_is_reported(box):
    """Kegagalan di luar dugaan tetap tercatat."""
    script(box.bin / "gzip", "#!/bin/bash\nkill -TERM $PPID\nsleep 1\n")
    assert box.run("backup.sh").returncode == 143
    assert "berhenti di tengah jalan" in box.status()["error"]
    box.no_leftovers()


def names_back(days: int, suffix=".db.gz") -> list[str]:
    return [f"phonerem-{date.today() - timedelta(days=i)}-030000{suffix}" for i in range(1, days + 1)]


def test_retention_rules():
    names = [f"phonerem-{date(2026, 12, 23) - timedelta(days=i)}-030000.db.gz" for i in range(400)]
    gone = set(backup_util.expired(names, 14, 8, 0))
    kept = [n for n in names if n not in gone]
    assert kept[:14] == names[:14]
    weeks = {date.fromisoformat(n[9:19]).isocalendar()[:2] for n in kept}
    assert len(weeks) == 8 and 19 <= len(kept) <= 20
    gone = set(backup_util.expired(names, 30, 0, 12))
    kept = [n for n in names if n not in gone]
    assert kept[:30] == names[:30] and len({n[9:16] for n in kept}) == 12
    # banyak cadangan sehari: 10 terakhir + satu per hari; nama asing tidak pernah dihapus
    many = [f"phonerem-2026-12-23-{i:06d}.db.gz" for i in range(20)] + ["phonerem-2026-12-22.db", "foto.jpg"]
    assert sorted(backup_util.expired(many, 14, 8, 0)) == many[:10]


def test_local_retention_on_disk(box):
    box.backups.mkdir()
    for n in names_back(120):
        (box.backups / n).touch()
    old_cron = f"phonerem-{date.today() - timedelta(days=200)}.db"
    for n in (old_cron, "catatan.txt"):
        (box.backups / n).touch()
    assert box.run("backup.sh").returncode == 0
    left = box.local()
    assert "catatan.txt" in left and old_cron not in left
    assert set(names_back(13)) <= set(left) and 14 < len(left) <= 14 + 8 + 1


@offsite
def test_offsite_encrypts_and_prunes(box):
    box.setup_offsite()
    for n in names_back(500, ".db.gz.age") + ["punya-orang.txt"]:
        (box.drive / n).touch()
    r = box.run("backup.sh")
    assert r.returncode == 0, r.stderr
    st = box.status()
    assert st["offsite_configured"] and st["last_offsite"] and st["error"] is None
    left = box.remote()
    newest = max(n for n in left if n.startswith("phonerem"))
    raw = (box.drive / newest).read_bytes()
    assert raw.startswith(b"age-encryption.org/v1") and b"SQLite" not in raw
    assert "punya-orang.txt" in left and 40 <= len(left) - 1 <= 42
    secret = re.search(r"AGE-SECRET-KEY-\w+", (box.conf / "backup.key").read_text())[0]
    assert secret not in r.stdout + r.stderr
    box.no_leftovers()


@offsite
def test_failed_upload_keeps_old_timestamps(box):
    box.setup_offsite()
    token = "ya29.a0AfH6SMBxRahasiaPanjangSekali1234567890"
    box.set_status(last_local=1, last_offsite=222, last_restore_test=333, restore_ok=True)
    box.break_rclone(f"invalid_grant {token}")
    r = box.run("backup.sh")
    st = box.status()
    assert r.returncode == 1
    assert st["last_local"] > 1  # cadangan lokal tetap berhasil
    assert (st["last_offsite"], st["last_restore_test"], st["restore_ok"]) == (222, 333, True)
    assert st["error"].startswith("Unggah: login Google Drive")
    assert token not in json.dumps(st) + r.stderr
    # cadangan lokal sebelum update tidak menyembunyikan masalah unggah; unggah yang berhasil menghapusnya
    assert box.run("backup.sh", "--local-only").returncode == 0
    assert box.status()["error"].startswith("Unggah")
    (box.bin / "rclone").unlink()
    assert box.run("backup.sh").returncode == 0
    assert box.status()["error"] is None and box.status()["last_offsite"] > 222


# ------------------------------------------------------------------ tes pulih
def test_restore_test_local_fallback(box):
    assert box.run("restore-test.sh").returncode == 1
    assert box.status()["restore_ok"] is False
    box.run("backup.sh")
    before = box.db.read_bytes()
    r = box.run("restore-test.sh")
    st = box.status()
    assert r.returncode == 0, r.stderr
    assert st["restore_ok"] is True and st["last_restore_test"] and st["error"] is None
    assert box.db.read_bytes() == before


def test_restore_test_detects_missing_rows(box):
    box.run("backup.sh")
    con = sqlite3.connect(box.db)
    con.execute("INSERT INTO tasks VALUES ('baru', '', ?, 1, 0)", (int(time.time() * 1000),))
    con.commit()
    assert box.run("restore-test.sh").returncode == 0  # dibuat setelah cadangan: wajar
    con.execute("INSERT INTO tasks VALUES ('lama', '', 5, 1, 0)")
    con.commit()
    con.close()
    box.set_status(last_restore_test=333, restore_ok=True)
    assert box.run("restore-test.sh").returncode == 1
    st = box.status()
    assert st["restore_ok"] is False and st["last_restore_test"] == 333 and "tabel tasks" in st["error"]


@offsite
def test_restore_test_offsite(box):
    box.setup_offsite()
    box.run("backup.sh")
    assert box.run("restore-test.sh").returncode == 0
    good = box.status()["last_restore_test"]
    # Drive tidak bisa dihubungi: hasil tes terakhir tidak berubah
    box.break_rclone("dial tcp: no such host")
    assert box.run("restore-test.sh").returncode == 1
    st = box.status()
    assert st["restore_ok"] is True and st["last_restore_test"] == good and "tidak bisa menghubungi" in st["error"]
    (box.bin / "rclone").unlink()
    # satu byte berubah: ketahuan oleh enkripsi terautentikasi
    f = box.drive / box.remote()[-1]
    raw = bytearray(f.read_bytes())
    raw[-20] ^= 1
    f.write_bytes(raw)
    assert box.run("restore-test.sh").returncode == 1
    st = box.status()
    assert st["restore_ok"] is False and st["last_restore_test"] == good and "rusak" in st["error"]


# ------------------------------------------------------------------ pemulihan
def test_restore_needs_confirmation(box):
    path = box.run("backup.sh").stdout.strip()
    box.exec("UPDATE tasks SET title = 'baru'")
    r = box.run("restore.sh", path, stdin="ya\n")
    assert r.returncode == 1 and "Dibatalkan" in r.stdout
    assert not box.log.exists() and box.titles()[0][1] == "baru"
    bad = box.root / "rusak.db.gz"
    bad.write_bytes(Path(path).read_bytes()[:-50])
    r = box.run("restore.sh", bad, stdin="PULIHKAN\n")
    assert r.returncode == 1 and "tidak bisa dipakai" in r.stderr and not box.log.exists()


def test_restore_from_list_and_undo(box):
    box.run("backup.sh")
    box.exec("UPDATE tasks SET title = 'baru', rev = 900")
    box.exec("UPDATE meta SET value = '900' WHERE key = 'rev'")
    r = box.run("restore.sh", stdin="1\nPULIHKAN\n")
    assert r.returncode == 0, r.stderr
    assert box.log.read_text().split("\n")[:2] == ["stop phonerem-api", "start phonerem-api"]
    rows = box.titles()
    assert rows[0][1].startswith("xxx") and len(rows) == 5
    assert all(rev > 900 for *_, rev in rows)  # HP/PC yang sudah di rev 900 mengambil ulang semuanya
    rev = int(sqlite3.connect(box.db).execute("SELECT value FROM meta").fetchone()[0])
    assert rev >= max(r[2] for r in rows)
    aside = next(box.data.glob("sebelum-pulih-*")) / "phonerem.db"
    time.sleep(1.1)
    assert box.run("restore.sh", aside, stdin="PULIHKAN\n").returncode == 0
    assert box.titles()[0][1] == "baru"
    box.no_leftovers()


def test_restore_interrupted_puts_db_back(box):
    path = box.run("backup.sh").stdout.strip()
    box.exec("UPDATE tasks SET title = 'baru'")
    # mv gagal tepat saat memasang database baru
    script(box.bin / "mv", f'#!/bin/bash\n[ "$2" = "{box.db}" ] && exit 1\nexec /bin/mv "$@"\n')
    r = box.run("restore.sh", path, stdin="PULIHKAN\n")
    assert r.returncode == 1 and "terputus" in r.stderr
    assert box.titles()[0][1] == "baru"
    assert box.log.read_text().split() == ["stop", "phonerem-api", "start", "phonerem-api"]


@offsite
def test_restore_offsite_file_and_wrong_key(box):
    box.setup_offsite()
    box.run("backup.sh")
    f = box.drive / box.remote()[-1]
    box.exec("UPDATE tasks SET title = 'baru'")
    r = box.run("restore.sh", stdin="2\nPULIHKAN\n")  # 1 = lokal, 2 = Drive
    assert r.returncode == 0 and "Mengunduh" in r.stdout, r.stderr
    assert box.titles()[0][1].startswith("xxx")
    (box.conf / "backup.key").unlink()
    subprocess.run(["age-keygen", "-o", box.conf / "backup.key"], check=True, capture_output=True)
    r = box.run("restore.sh", f, stdin="PULIHKAN\n")
    assert r.returncode == 1 and "kuncinya salah" in r.stderr


def test_with_real_api(tmp_path):
    """API asli menulis terus selama cadangan; pulihkan; klien lama melihat hasilnya lewat /v1/sync."""
    import httpx
    box = Box(tmp_path)
    for f in box.data.glob("phonerem.db*"):
        f.unlink()
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        port = s.getsockname()[1]
    pid = tmp_path / "pid"
    script(box.bin / "systemctl", f"""#!/bin/bash
exec 9>&-
case "$1" in
  stop) kill "$(cat {pid})"; while kill -0 "$(cat {pid})" 2>/dev/null; do sleep 0.1; done ;;
  start) cd {SERVER}; setsid {sys.executable} -m uvicorn app.main:app --port {port} >>{tmp_path}/api.log 2>&1 </dev/null & echo $! >{pid} ;;
esac
""")
    box.env |= {"PHONEREM_HEALTH_URL": f"http://127.0.0.1:{port}/health", "PHONEREM_HEALTH_WAIT": "30"}
    subprocess.run([sys.executable, "-c", "from app import auth, db; db.get_con(); auth.create_user('tegar', 'rahasia123')"],
                   cwd=SERVER, env=box.env, check=True)
    subprocess.run([box.bin / "systemctl", "start"], env=box.env, check=True)
    try:
        with httpx.Client(base_url=f"http://127.0.0.1:{port}", trust_env=False) as c:
            for _ in range(100):
                try:
                    c.get("/health")
                    break
                except httpx.TransportError:
                    time.sleep(0.2)
            tok = c.post("/v1/auth/login", json={"username": "tegar", "password": "rahasia123", "device": "t"}).json()["token"]
            c.headers["Authorization"] = f"Bearer {tok}"
            t = c.post("/v1/tasks", json={"title": "asli"}).json()
            p = subprocess.Popen(["bash", DEPLOY / "backup.sh"], env=box.env, stdout=subprocess.PIPE, text=True)
            n = 0
            while p.poll() is None:
                assert c.post("/v1/tasks", json={"title": f"n{n}"}).status_code < 300
                n += 1
            path = p.stdout.read().strip()
            assert p.returncode == 0 and n > 0
            c.patch(f"/v1/tasks/{t['id']}", json={"title": "diubah"})
            rev = c.get("/v1/sync").json()["rev"]
        r = box.run("restore.sh", path, stdin="PULIHKAN\n")
        assert r.returncode == 0, r.stderr
        with httpx.Client(base_url=f"http://127.0.0.1:{port}", trust_env=False,
                          headers={"Authorization": f"Bearer {tok}"}) as c:
            got = c.get("/v1/sync", params={"since": rev}).json()
            assert {x["id"]: x["title"] for x in got["tasks"]}[t["id"]] == "asli"
            assert c.post("/v1/tasks", json={"title": "lanjut"}).json()["rev"] > got["rev"]
    finally:
        subprocess.run([box.bin / "systemctl", "stop"], env=box.env)


# ------------------------------------------------------------------ systemd
def test_units_idempotent(box):
    cron = box.root / "cron"
    cron.touch()
    assert box.run("pasang-unit.sh").returncode == 0
    first = {p.name: p.read_text() for p in box.units.iterdir()}
    r = box.run("pasang-unit.sh")
    assert r.returncode == 0 and first == {p.name: p.read_text() for p in box.units.iterdir()}
    assert not cron.exists()
    assert set(first) == {f"phonerem-{n}" for n in (
        "backup.service", "backup.timer", "backup.path", "restore-test.service", "restore-test.timer")}
    assert f"PathExists={box.data}/backup-request" in first["phonerem-backup.path"]
    if shutil.which("systemd-analyze"):
        r = subprocess.run(["systemd-analyze", "verify", "--man=no", *box.units.iterdir()], capture_output=True, text=True)
        assert r.returncode == 0 and "phonerem" not in r.stderr, r.stderr


def test_units_failure_keeps_old_cron(box):
    (box.root / "cron").touch()
    script(box.bin / "systemctl", '#!/bin/bash\n[ "$1" != enable ]\n')
    assert box.run("pasang-unit.sh").returncode != 0
    assert (box.root / "cron").exists()


# ------------------------------------------------------------------ update
OLD_UPDATE = """#!/usr/bin/env bash
# Ambil versi terbaru dari GitHub lalu restart API.
#   bash server/deploy/update.sh
set -euo pipefail
REPO_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$REPO_DIR"
git pull --ff-only
server/.venv/bin/pip install -q -r server/requirements.txt
sudo systemctl restart phonerem-api
sleep 2
curl -fsS http://127.0.0.1:8100/health && echo "  <- API sudah versi terbaru"
"""


class Vps:
    """Repo 'GitHub' + klon di 'VPS' yang masih memakai update.sh lama."""

    def __init__(self, box: Box):
        self.box, self.src, self.repo = box, box.root / "src", box.root / "phonerem"
        script(self.src / "server/deploy/update.sh", OLD_UPDATE)
        (self.src / "server/requirements.txt").write_text("")
        (self.src / ".gitignore").write_text(".venv/\n__pycache__/\n")
        self.git(self.src, "init", "-q", "-b", "main")
        self.old = self.commit("lama")
        self.git(box.root, "clone", "-q", str(self.src), str(self.repo))
        script(self.repo / "server/.venv/bin/pip", "#!/bin/bash\n")
        for f in [*DEPLOY.glob("*.sh"), DEPLOY / "backup_util.py"]:
            shutil.copy2(f, self.src / "server/deploy" / f.name)
        self.new = self.commit("baru")
        self.deploy = self.repo / "server/deploy"
        script(box.bin / "sudo", '#!/bin/bash\nexec "$@"\n')

    def git(self, cwd, *args) -> str:
        return subprocess.run(["git", *args], cwd=cwd, env=self.box.env, check=True, capture_output=True, text=True).stdout.strip()

    def commit(self, msg: str) -> str:
        self.git(self.src, "add", "-A")
        self.git(self.src, "commit", "-q", "-m", msg)
        return self.git(self.src, "rev-parse", "HEAD")

    def head(self) -> str:
        return self.git(self.repo, "rev-parse", "HEAD")


@pytest.fixture
def vps(box):
    return Vps(box)


def test_update_with_git_pull_first(vps):
    """Perintah yang diketik pengguna: git pull && bash server/deploy/update.sh"""
    box = vps.box
    vps.git(vps.repo, "pull")
    r = box.run("update.sh", deploy=vps.deploy)
    assert r.returncode == 0, r.stderr
    assert len(box.local()) == 1 and len(list(box.units.iterdir())) == 5
    assert box.log.read_text().rstrip().endswith("restart phonerem-api")
    assert (box.data / "versi-terpasang").read_text().strip() == vps.new
    assert "setup-offsite.sh" in r.stdout


def test_old_update_script_then_new(vps):
    """update.sh lama dijalankan langsung: API tetap jalan, jadwal baru terpasang di update berikutnya."""
    box = vps.box
    script(box.bin / "curl", "#!/bin/bash\necho ok\n")
    r = box.run("update.sh", deploy=vps.deploy)
    assert r.returncode == 0 and "sudah versi terbaru" in r.stdout and vps.head() == vps.new
    assert not list(box.units.iterdir())
    r = box.run("update.sh", deploy=vps.deploy)
    assert r.returncode == 0 and len(list(box.units.iterdir())) == 5 and len(box.local()) == 1


def test_update_switches_to_pulled_script(vps):
    """update.sh berganti isi di tengah jalan: langkah versi BARU yang dijalankan, tidak tercampur."""
    vps.git(vps.repo, "pull")
    up = vps.src / "server/deploy/update.sh"
    up.write_text("#!/usr/bin/env bash\n" + "# geser\n" * 300 + 'echo "VERSI BARU $1 $2"\n')
    vps.commit("ganti skrip")
    r = vps.box.run("update.sh", deploy=vps.deploy)
    assert r.returncode == 0 and r.stdout.rstrip().endswith(f"VERSI BARU --lanjut {vps.new}"), r.stdout + r.stderr


def test_update_stops_when_backup_fails(vps):
    vps.git(vps.repo, "pull")
    vps.box.db.write_bytes(b"rusak" * 1000)
    r = vps.box.run("update.sh", deploy=vps.deploy)
    assert r.returncode == 1 and "BATAL" in r.stderr and not vps.box.log.exists()


@pytest.mark.parametrize("pull_first", [True, False])
def test_failed_update_prints_working_rollback(vps, pull_first):
    box = vps.box
    vps.git(vps.repo, "pull")
    if pull_first:
        prev = vps.old  # update pertama: belum ada catatan versi, dibaca dari reflog
    else:
        assert box.run("update.sh", deploy=vps.deploy).returncode == 0
        prev = vps.new
        (vps.src / "server/x").write_text("rusak")
        vps.commit("versi rusak")
    box.health.rename(box.root / "mati")
    r = box.run("update.sh", deploy=vps.deploy)
    assert r.returncode == 1 and "GAGAL" in r.stderr
    cmd = re.search(r"bash (\S+restore\.sh) (--versi) (\S+) (\S+)", r.stderr)
    assert cmd[3] == prev
    box.exec("UPDATE tasks SET title = 'migrasi rusak'")
    (box.root / "mati").rename(box.health)
    r = subprocess.run(["bash", *cmd.groups()], input="PULIHKAN\n", text=True, capture_output=True, env=box.env)
    assert r.returncode == 0, r.stderr
    assert vps.head() == prev and box.titles()[0][1].startswith("xxx")
    assert ("belum punya cadangan otomatis" in r.stdout) == pull_first
    vps.git(vps.repo, "pull", "--ff-only")  # update berikutnya tetap bisa


def test_two_failed_first_updates_roll_back_to_working_version(vps):
    """Update pertama gagal, perbaikannya juga gagal: tujuan mundur tetap versi lama yang jalan, bukan versi gagal pertama."""
    box = vps.box
    box.health.rename(box.root / "mati")
    for i in range(2):
        vps.git(vps.repo, "pull")
        r = box.run("update.sh", deploy=vps.deploy)
        assert r.returncode == 1 and f"--versi {vps.old} " in r.stderr, r.stderr
        (vps.src / "server/x").write_text(f"perbaikan {i}")
        vps.commit("perbaikan yang juga rusak")


# ------------------------------------------------------------------ setup
class Terminal:
    def __init__(self, box: Box):
        self.pid, self.fd = pty.fork()
        if self.pid == 0:
            os.execvpe("bash", ["bash", str(DEPLOY / "setup-offsite.sh")], {**box.env, "PHONEREM_IZIN_ROOT": "1"})
        self.out, self.pos = "", 0

    def until(self, text: str) -> str:
        end = time.time() + 40
        while text not in self.out[self.pos:]:
            assert time.time() < end, f"tidak muncul: {text}\n{self.out}"
            if select.select([self.fd], [], [], 1)[0]:
                self.out += os.read(self.fd, 4096).decode(errors="replace")
        start, self.pos = self.pos, self.out.index(text, self.pos) + len(text)
        return self.out[start:self.pos]

    def send(self, line: str) -> None:
        os.write(self.fd, (line + "\n").encode())

    def close(self) -> int:
        try:
            while data := os.read(self.fd, 4096):
                self.out += data.decode(errors="replace")
        except OSError:
            pass
        return os.waitstatus_to_exitcode(os.waitpid(self.pid, 0)[1])


def fake_google(box: Box) -> Path:
    """rclone asli, kecuali login Google (config reconnect) dan remote-nya folder lokal. Semua argumen dicatat."""
    argv = box.root / "argv.log"
    script(box.bin / "rclone", f"""#!/bin/bash
echo "$*" >>"{argv}"
if [ "$3 $4" = "config reconnect" ]; then
  cp "$2" "{box.root}/conf-login"
  printf '[gdrive]\\ntype = alias\\nremote = {box.drive}\\ntoken = rahasia-token\\n' >"$2"
  exit 0
fi
exec {shutil.which('rclone')} "$@"
""")
    return argv


@offsite
def test_setup_full_flow(box):
    argv = fake_google(box)
    t = Terminal(box)
    t.until("pindah server? (y/T) ")
    t.send("")
    shown = t.until("Tekan Enter, layar akan dibersihkan. ")
    key = re.search(r"AGE-SECRET-KEY-\w+", shown)[0]
    t.send("")
    t.until("kunci itu: ")
    assert not (box.conf / "backup.key").exists()
    t.send("salah1")
    t.until("kunci itu: ")
    t.send(key[-6:].lower())
    t.until("Client ID: ")
    t.send("123-abc.apps.googleusercontent.com")
    t.until("tampil): ")
    t.send("rahasia-klien")
    t.until("sudah tersambung. ")
    t.send("")
    t.until("Selesai.")
    assert t.close() == 0
    assert t.out.count(key) == 1 and "\x1b[3J" in t.out
    assert "rahasia-klien" not in t.out
    login = (box.root / "conf-login").read_text()
    assert "scope = drive.file" in login and "client_secret = rahasia-klien" in login
    assert not any(s in argv.read_text() for s in (key, "rahasia-klien", "rahasia-token"))
    for f in ("backup.key", "rclone.conf"):
        assert (box.conf / f).stat().st_mode & 0o777 == 0o600
    st = box.status()
    assert st["last_offsite"] and st["restore_ok"] is True and st["offsite_configured"]
    assert len(list((box.drive / "Timeloo-Cadangan").iterdir())) == 1
    # kunci tidak bocor ke tempat lain di folder data atau Drive
    for base in (box.data, box.drive):
        assert not any(key.encode() in p.read_bytes() for p in base.rglob("*") if p.is_file())
    # dijalankan lagi: kunci lama tetap dan tidak ditampilkan
    t = Terminal(box)
    t.until("Sambungkan ulang? (y/T) ")
    t.send("")
    t.until("Selesai.")
    assert t.close() == 0 and key not in t.out and key in (box.conf / "backup.key").read_text()


@offsite
def test_setup_unconfirmed_key_is_discarded(box):
    fake_google(box)
    t = Terminal(box)
    t.until("(y/T) ")
    t.send("")
    t.until("dibersihkan. ")
    t.send("")
    for _ in range(3):
        t.until("kunci itu: ")
        t.send("xxxxxx")
    assert t.close() == 1
    assert not list(box.conf.iterdir())


@offsite
def test_setup_with_old_key_on_new_server(box):
    fake_google(box)
    key = re.search(r"AGE-SECRET-KEY-\w+", subprocess.run(["age-keygen"], capture_output=True, text=True).stdout)[0]
    t = Terminal(box)
    t.until("(y/T) ")
    t.send("y")
    t.until("lalu Enter: ")
    t.send(key)
    t.until("Client ID: ")
    t.send("1.apps.googleusercontent.com")
    t.until("tampil): ")
    t.send("s")
    t.until("sudah tersambung. ")
    t.send("")
    t.until("restore.sh")
    assert t.close() == 0 and key not in t.out
    assert not box.remote() or not list((box.drive / "Timeloo-Cadangan").iterdir())  # data kosong tidak dikirim
