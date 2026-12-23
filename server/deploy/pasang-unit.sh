#!/usr/bin/env bash
# Pasang/perbarui jadwal cadangan di systemd. Aman diulang; dipanggil install.sh dan update.sh.
set -euo pipefail
# shellcheck source=lib.sh
source "$(dirname "$0")/lib.sh"

UNIT_DIR="${PHONEREM_UNIT_DIR:-/etc/systemd/system}"
CRON_LAMA="${PHONEREM_OLD_CRON:-/etc/cron.d/phonerem-backup}"
RUN_USER="$(id -un)"

tulis() {
  "${SUDO[@]}" tee "$UNIT_DIR/$1" >/dev/null
  "${SUDO[@]}" chmod 644 "$UNIT_DIR/$1"
}

service() { # nama, deskripsi, skrip, baris tambahan
  tulis "$1.service" <<UNIT
[Unit]
Description=$2
Wants=network-online.target
After=network-online.target
# Tombol cadangan yang ditekan berkali-kali tidak boleh mematikan path unit.
StartLimitIntervalSec=0

[Service]
Type=oneshot
User=$RUN_USER
Environment=PHONEREM_DB=$DB
Environment=PHONEREM_CONF_DIR=$CONF_DIR
${4:-}
ExecStart=/usr/bin/env bash $DEPLOY_DIR/$3
TimeoutStartSec=2h
Nice=10
IOSchedulingClass=idle
UMask=0077
NoNewPrivileges=true
PrivateTmp=true
UNIT
}

timer() { # nama, deskripsi, jadwal
  tulis "$1.timer" <<UNIT
[Unit]
Description=$2

[Timer]
OnCalendar=$3
Persistent=true

[Install]
WantedBy=timers.target
UNIT
}

# Penanda dihapus juga di sini: kalau skripnya bermasalah, path unit tidak berputar terus.
service phonerem-backup "Cadangan Timeloo" backup.sh "ExecStartPre=-/bin/rm -f $MARKER"
timer phonerem-backup "Cadangan Timeloo tiap 03.00 WIB" "*-*-* 03:00:00 Asia/Jakarta"
service phonerem-restore-test "Tes pulih cadangan Timeloo" restore-test.sh
timer phonerem-restore-test "Tes pulih Timeloo tiap Minggu 04.00 WIB" "Sun *-*-* 04:00:00 Asia/Jakarta"
tulis phonerem-backup.path <<UNIT
[Unit]
Description=Cadangan Timeloo saat diminta dari aplikasi

[Path]
PathExists=$MARKER

[Install]
WantedBy=multi-user.target
UNIT

"${SYSTEMCTL[@]}" daemon-reload
"${SYSTEMCTL[@]}" reset-failed phonerem-backup.path phonerem-backup.service 2>/dev/null || true
"${SYSTEMCTL[@]}" enable phonerem-backup.timer phonerem-restore-test.timer phonerem-backup.path
"${SYSTEMCTL[@]}" restart phonerem-backup.timer phonerem-restore-test.timer phonerem-backup.path
# Cron lama dilepas terakhir, setelah penggantinya aktif.
"${SUDO[@]}" rm -f "${CRON_LAMA:?}"
echo "    Jadwal cadangan aktif: tiap 03.00, tes pulih Minggu 04.00 (WIB)."
