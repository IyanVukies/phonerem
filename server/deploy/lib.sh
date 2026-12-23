# shellcheck shell=bash
# Bagian bersama skrip cadangan. Dimuat dengan `source`, tidak dijalankan langsung.
# Semua lokasi bisa diganti lewat variabel lingkungan (dipakai tests/test_ops.py).
# shellcheck disable=SC2034  # sebagian variabel dipakai skrip yang memuat berkas ini
umask 077
export TZ=Asia/Jakarta

DEPLOY_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
DB="${PHONEREM_DB:-/var/lib/phonerem/phonerem.db}"
DATA_DIR="$(dirname "$DB")"
BACKUP_DIR="${PHONEREM_BACKUP_DIR:-$DATA_DIR/backups}"
STATUS_FILE="${PHONEREM_BACKUP_STATUS:-$DATA_DIR/backup-status.json}"
MARKER="$DATA_DIR/backup-request"
LOCK_FILE="$DATA_DIR/.backup.lock"
CONF_DIR="${PHONEREM_CONF_DIR:-$HOME/.config/phonerem}"
KEY_FILE="$CONF_DIR/backup.key"
RCLONE_CONF="$CONF_DIR/rclone.conf"
OFFSITE_CONF="$CONF_DIR/offsite.conf"
HEALTH_URL="${PHONEREM_HEALTH_URL:-http://127.0.0.1:8100/health}"
HEALTH_WAIT="${PHONEREM_HEALTH_WAIT:-30}"
read -ra SUDO <<<"${PHONEREM_SUDO-sudo}"
read -ra SYSTEMCTL <<<"${PHONEREM_SYSTEMCTL-sudo systemctl}"

JENIS="Cadangan"   # awalan pesan error; diganti per tahap
TERKUNCI=""
TERCATAT=""
TMP=""

log() { printf '%s %s\n' "$(date +%H:%M:%S)" "$*" >&2; }
util() { python3 "$DEPLOY_DIR/backup_util.py" "$@"; }

offsite_aktif() { [ -s "$OFFSITE_CONF" ]; }
remote() { sed -n 's/^REMOTE=//p' "$OFFSITE_CONF" | head -n 1; }

catat() {
  local aktif=false
  if offsite_aktif; then aktif=true; fi
  util status "$STATUS_FILE" "offsite_configured=$aktif" "$@"
}

# Catat pesan pendek ke status (tanpa mengubah waktu sukses sebelumnya), lalu berhenti.
gagal() {
  log "GAGAL: $JENIS: $1"
  if [ -n "$TERKUNCI" ]; then catat "error=$JENIS: $1" "${@:2}" || true; fi
  TERCATAT=1
  exit 1
}

hapus_tmp() { if [ -n "$TMP" ]; then rm -rf "${TMP:?}"; fi; }

bersihkan() {
  local rc=$?
  trap - EXIT
  hapus_tmp
  if [ "$rc" -ne 0 ] && [ -n "$TERKUNCI" ] && [ -z "$TERCATAT" ]; then
    catat "error=$JENIS: berhenti di tengah jalan (kode $rc)" || true
  fi
  exit "$rc"
}

# Satu proses cadangan/tes/pemulihan pada satu waktu.
mulai() {
  [ -d "$DATA_DIR" ] || { log "Folder data $DATA_DIR tidak ada."; exit 1; }
  exec 9>"$LOCK_FILE"
  if ! flock -w "${PHONEREM_LOCK_WAIT:-600}" 9; then
    log "Cadangan lain masih berjalan; yang ini dilewati."
    exit 75
  fi
  TERKUNCI=1
  trap bersihkan EXIT
  trap 'exit 130' INT HUP
  trap 'exit 143' TERM
  mkdir -p "$BACKUP_DIR"
  rm -rf "${DATA_DIR:?}"/.tmp-cadangan.*   # sisa proses yang mati mendadak
  TMP="$(mktemp -d "$DATA_DIR/.tmp-cadangan.XXXXXX")"
}

rc() {
  timeout -k 10 "${PHONEREM_RCLONE_TIMEOUT:-1200}" \
    rclone --config "$RCLONE_CONF" --contimeout 30s --timeout 3m --retries 3 --low-level-retries 5 "$@" \
    2>"$TMP/rclone.err"
}

# Alasan singkat untuk status. Keluaran rclone hanya ke log, dan bagian mirip token disamarkan.
alasan_rclone() {
  local err="$TMP/rclone.err"
  tail -n 3 "$err" 2>/dev/null | sed -E 's/[A-Za-z0-9_.\/+=-]{30,}/***/g' >&2 || true
  if grep -qiE 'invalid_grant|invalid_client|deleted_client|empty token|token expired|unauthorized' "$err"; then
    echo "login Google Drive tidak berlaku, jalankan setup-offsite.sh lagi"
  elif grep -qiE 'storageQuota|quota has been exceeded' "$err"; then echo "Google Drive penuh"
  elif grep -qiE 'no such host|dial tcp|timeout|connection|unreachable' "$err"; then echo "tidak bisa menghubungi Google Drive"
  else echo "Google Drive menolak, lihat log server"; fi
}

# buka_cadangan BERKAS HASIL.db : dekripsi (.age), buka gzip (.gz), atau salin (.db). Alasan gagal di stdout.
buka_cadangan() {
  local src="$1" out="$2"
  case "$src" in
    *.age)
      command -v age >/dev/null || { echo "age belum terpasang (sudo apt install age)"; return 1; }
      [ -s "$KEY_FILE" ] || { echo "kunci cadangan tidak ada di server"; return 1; }
      age -d -i "$KEY_FILE" -o "$TMP/buka.gz" "$src" 2>/dev/null \
        || { echo "berkas rusak atau kuncinya salah"; return 1; }
      src="$TMP/buka.gz" ;;
  esac
  case "$src" in
    *.gz) gzip -dc "$src" >"$out" 2>/dev/null || { echo "berkas gzip rusak"; return 1; } ;;
    *) util copy "$src" "$out" 2>/dev/null || { echo "berkas database rusak"; return 1; } ;;
  esac
  util check "$out" 2>&1 || return 1
}

tunggu_sehat() {
  local i
  for ((i = 0; i < HEALTH_WAIT; i++)); do
    if curl -fsS --noproxy '*' --max-time 5 "$HEALTH_URL" 2>/dev/null; then echo; return 0; fi
    sleep 1
  done
  return 1
}
