"""Perintah admin di VPS.

  python -m app.cli set-user <username>     # buat user / ganti password (diminta tanpa terlihat)
  python -m app.cli devices                 # daftar perangkat yang login
  python -m app.cli revoke-all              # keluarkan semua perangkat
"""

import getpass
import sys
from datetime import datetime

from . import auth, db


def main(argv: list[str]) -> int:
    if not argv:
        print(__doc__)
        return 1
    cmd = argv[0]
    if cmd == "set-user" and len(argv) == 2:
        pw = getpass.getpass("Password baru: ")
        if len(pw) < 10:
            print("Password minimal 10 karakter.")
            return 1
        if getpass.getpass("Ulangi password: ") != pw:
            print("Password tidak sama.")
            return 1
        auth.create_user(argv[1], pw)
        print(f"User '{argv[1]}' siap.")
        return 0
    if cmd == "devices":
        rows = db.get_con().execute("SELECT device, created_at, last_used FROM tokens ORDER BY created_at")
        for r in rows:
            last = datetime.fromtimestamp(r["last_used"] / 1000).strftime("%Y-%m-%d %H:%M") if r["last_used"] else "-"
            print(f"{r['device']:<24} login {datetime.fromtimestamp(r['created_at'] / 1000):%Y-%m-%d}  terakhir {last}")
        return 0
    if cmd == "revoke-all":
        with db.tx() as con:
            n = con.execute("DELETE FROM tokens").rowcount
        print(f"{n} perangkat dikeluarkan.")
        return 0
    print(__doc__)
    return 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
