#!/usr/bin/env bash
# Pasang API Pengingat Telepon di Ubuntu 24.04 (dijalankan sekali, sebagai user biasa yang punya sudo).
#   bash server/deploy/install.sh api.tegariman.my.id
set -euo pipefail

DOMAIN="${1:-api.tegariman.my.id}"
REPO_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
SERVER_DIR="$REPO_DIR/server"
DATA_DIR=/var/lib/phonerem
PORT=8100
RUN_USER="$(id -un)"

echo "==> Domain   : $DOMAIN"
echo "==> Repo     : $REPO_DIR"
echo "==> Data     : $DATA_DIR"

echo "==> 1/6 Paket sistem (python venv, sqlite3, caddy)"
sudo apt-get update -qq
sudo apt-get install -y -qq python3-venv sqlite3 >/dev/null
if ! command -v caddy >/dev/null; then
  sudo apt-get install -y -qq caddy >/dev/null
else
  echo "    Caddy sudah terpasang; konfigurasi situs lain dipertahankan."
fi

echo "==> 2/6 Lingkungan Python"
python3 -m venv "$SERVER_DIR/.venv"
"$SERVER_DIR/.venv/bin/pip" install -q --upgrade pip
"$SERVER_DIR/.venv/bin/pip" install -q -r "$SERVER_DIR/requirements.txt"

echo "==> 3/6 Folder data + backup"
sudo mkdir -p "$DATA_DIR/backups"
sudo chown -R "$RUN_USER:$RUN_USER" "$DATA_DIR"
chmod 700 "$DATA_DIR"

echo "==> 4/6 Service systemd (phonerem-api)"
sudo tee /etc/systemd/system/phonerem-api.service >/dev/null <<EOF
[Unit]
Description=Pengingat Telepon API
After=network.target

[Service]
User=$RUN_USER
WorkingDirectory=$SERVER_DIR
Environment=PHONEREM_DB=$DATA_DIR/phonerem.db
ExecStart=$SERVER_DIR/.venv/bin/uvicorn app.main:app --host 127.0.0.1 --port $PORT --workers 1 --proxy-headers
Restart=always
RestartSec=3
MemoryMax=300M
NoNewPrivileges=true
PrivateTmp=true

[Install]
WantedBy=multi-user.target
EOF
sudo systemctl daemon-reload
sudo systemctl enable --now phonerem-api

echo "==> 5/6 Caddy (HTTPS otomatis) — situs lain di Caddyfile TIDAK diubah"
CADDYFILE=/etc/caddy/Caddyfile
sudo mkdir -p /etc/caddy/sites
[ -f "$CADDYFILE" ] || sudo touch "$CADDYFILE"
[ -f "$CADDYFILE.sebelum-phonerem" ] || sudo cp "$CADDYFILE" "$CADDYFILE.sebelum-phonerem"
sudo tee /etc/caddy/sites/phonerem.caddy >/dev/null <<EOF
$DOMAIN {
	encode gzip
	reverse_proxy 127.0.0.1:$PORT
}
EOF
if ! sudo grep -q 'import /etc/caddy/sites/\*.caddy' "$CADDYFILE"; then
  printf '\n# Situs tambahan (Pengingat Telepon, dll.)\nimport /etc/caddy/sites/*.caddy\n' | sudo tee -a "$CADDYFILE" >/dev/null
fi
if command -v ufw >/dev/null && sudo ufw status | grep -q "Status: active"; then
  sudo ufw allow 80/tcp >/dev/null
  sudo ufw allow 443/tcp >/dev/null
fi
if sudo caddy validate --config "$CADDYFILE" --adapter caddyfile >/tmp/caddy-validate.log 2>&1; then
  sudo systemctl reload caddy
else
  echo "    Konfigurasi Caddy tidak valid; dikembalikan seperti semula:"
  tail -5 /tmp/caddy-validate.log
  sudo cp "$CADDYFILE.sebelum-phonerem" "$CADDYFILE"
  sudo rm -f /etc/caddy/sites/phonerem.caddy
  exit 1
fi

echo "==> 6/6 Backup harian 03.00 (disimpan 14 hari)"
sudo tee /etc/cron.d/phonerem-backup >/dev/null <<EOF
0 3 * * * $RUN_USER sqlite3 $DATA_DIR/phonerem.db ".backup '$DATA_DIR/backups/phonerem-\$(date +\%F).db'" && find $DATA_DIR/backups -name 'phonerem-*.db' -mtime +14 -delete
EOF

sleep 2
if curl -fsS "http://127.0.0.1:$PORT/health" >/dev/null; then
  echo
  echo "API jalan di server. Langkah berikutnya:"
  echo "  1) Buat akun   : cd $SERVER_DIR && PHONEREM_DB=$DATA_DIR/phonerem.db .venv/bin/python -m app.cli set-user tegar"
  echo "  2) Tes dari luar: curl https://$DOMAIN/health"
else
  echo "API belum menjawab. Lihat log: sudo journalctl -u phonerem-api -n 50"
  exit 1
fi
