#!/usr/bin/env bash
# Tes pulih mingguan: ambil cadangan terbaru, buka, periksa, bandingkan dengan database asli.
# Database asli tidak diubah.
#   bash server/deploy/restore-test.sh
set -euo pipefail
# shellcheck source=lib.sh
source "$(dirname "$0")/lib.sh"

main() {
  local nama berkas alasan
  JENIS="Tes pulih"
  mulai
  if offsite_aktif; then
    command -v rclone >/dev/null || gagal "rclone tidak terpasang"
    command -v age >/dev/null || gagal "age tidak terpasang"
    # Gagal mengunduh = tes belum terjadi: hasil tes terakhir (restore_ok) dibiarkan.
    rc lsf --files-only "$(remote)" >"$TMP/daftar" || { alasan="$(alasan_rclone)"; gagal "$alasan"; }
    grep '\.age$' "$TMP/daftar" >"$TMP/age" || true
    nama="$(util sort <"$TMP/age" | sed -n 1p)"
    [ -n "$nama" ] || gagal "belum ada cadangan di Google Drive" restore_ok=false
    rc copyto "$(remote)/$nama" "$TMP/$nama" || { alasan="$(alasan_rclone)"; gagal "$alasan"; }
    berkas="$TMP/$nama"
    log "Menguji cadangan Google Drive: $nama"
  else
    nama="$(find "$BACKUP_DIR" -maxdepth 1 -type f -printf '%f\n' | util sort | sed -n 1p)"
    [ -n "$nama" ] || gagal "belum ada cadangan lokal" restore_ok=false
    berkas="$BACKUP_DIR/$nama"
    log "Menguji cadangan lokal: $nama"
  fi
  alasan="$(buka_cadangan "$berkas" "$TMP/tes.db")" || gagal "$alasan" restore_ok=false
  [ -s "$DB" ] || gagal "database asli tidak ditemukan"
  alasan="$(util compare "$TMP/tes.db" "$DB" "$nama" 2>&1)" || gagal "$alasan" restore_ok=false
  catat last_restore_test=now restore_ok=true "clear=Tes pulih"
  log "Tes pulih berhasil: $alasan"
}

main "$@"
exit
