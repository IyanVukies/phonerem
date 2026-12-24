#!/usr/bin/env bash
# Pasang atau ganti pengenal suara (Groq) untuk "Catat suara" di PC (interaktif, aman diulang). Kunci hanya disimpan di server ini.
#   bash server/deploy/pasang-suara.sh
set -euo pipefail
umask 077
cd "$(dirname "$0")/.."
export PHONEREM_DB="${PHONEREM_DB:-/var/lib/phonerem/phonerem.db}"
[ -d "$(dirname "$PHONEREM_DB")" ] || { echo "Folder data $(dirname "$PHONEREM_DB") tidak ada. Jalankan ini di server Timeloo." >&2; exit 1; }
PY=.venv/bin/python
[ -x "$PY" ] || PY=python3
exec "$PY" -m app.voice telinga
