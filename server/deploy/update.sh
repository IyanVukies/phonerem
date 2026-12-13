#!/usr/bin/env bash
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
