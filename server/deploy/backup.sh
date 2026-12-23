#!/usr/bin/env bash
# Cadangan database. Dijalankan systemd tiap 03.00 dan saat diminta dari aplikasi.
#   bash server/deploy/backup.sh                 # lokal + Google Drive (kalau sudah disiapkan)
#   bash server/deploy/backup.sh --local-only    # hanya lokal (dipakai update.sh)
# Keluaran stdout hanya lokasi berkas lokal; catatan proses ke stderr.
set -euo pipefail
# shellcheck source=lib.sh
source "$(dirname "$0")/lib.sh"

main() {
  local hanya_lokal="" nama berkas alasan lama n
  case "${1:-}" in
    "") ;;
    --local-only) hanya_lokal=1 ;;
    *) echo "Pilihan tidak dikenal: $1" >&2; exit 2 ;;
  esac
  # Penanda dihapus di awal: permintaan yang datang saat proses berjalan akan memicu cadangan berikutnya.
  if [ -z "$hanya_lokal" ]; then rm -f "${MARKER:?}"; fi
  mulai

  # ---- 1. Lokal
  JENIS="Cadangan lokal"
  [ -s "$DB" ] || gagal "database tidak ditemukan"
  nama="phonerem-$(date +%F-%H%M%S).db.gz"
  berkas="$BACKUP_DIR/$nama"
  timeout 600 python3 "$DEPLOY_DIR/backup_util.py" copy "$DB" "$TMP/salinan.db" \
    || gagal "database tidak bisa disalin (rusak atau disk penuh)"
  util check "$TMP/salinan.db" || gagal "database rusak, cadangan lama dipertahankan"
  gzip -c "$TMP/salinan.db" >"$TMP/$nama" || gagal "tidak bisa menulis, mungkin disk penuh"
  gzip -t "$TMP/$nama" || gagal "hasil gzip rusak"
  sync "$TMP/$nama"
  mv "$TMP/$nama" "$berkas"
  catat last_local=now "clear=Cadangan lokal"
  log "Cadangan lokal selesai: $berkas"
  find "$BACKUP_DIR" -maxdepth 1 -type f -printf '%f\n' | util expired 14 8 0 | while read -r lama; do
    if [ -n "$lama" ]; then rm -f "${BACKUP_DIR:?}/${lama:?}"; fi
  done
  echo "$berkas"
  if [ -n "$hanya_lokal" ]; then return 0; fi

  # ---- 2. Google Drive
  if ! offsite_aktif; then
    catat "clear=Unggah" "clear=Cadangan"
    log "Google Drive belum disiapkan (setup-offsite.sh); hanya cadangan lokal."
    return 0
  fi
  JENIS="Unggah"
  command -v rclone >/dev/null || gagal "rclone tidak terpasang"
  command -v age >/dev/null || gagal "age tidak terpasang"
  [ -s "$KEY_FILE" ] || gagal "kunci cadangan tidak ada di server"
  # age (ChaCha20-Poly1305): isi rusak/diubah pasti ketahuan saat dibuka. `openssl enc` tidak bisa begitu
  # (tanpa autentikasi). Kunci dibaca dari berkas, jadi tidak pernah tampak di `ps`.
  age -e -i "$KEY_FILE" -o "$TMP/$nama.age" "$berkas" || gagal "enkripsi gagal"
  age -d -i "$KEY_FILE" "$TMP/$nama.age" | cmp -s - "$berkas" || gagal "hasil enkripsi tidak bisa dibuka lagi"
  # copyto membandingkan ukuran + checksum setelah mengunggah.
  rc copyto "$TMP/$nama.age" "$(remote)/$nama.age" || { alasan="$(alasan_rclone)"; gagal "$alasan"; }
  catat last_offsite=now "clear=Unggah" "clear=Cadangan"
  log "Terunggah ke Google Drive: $nama.age"

  rc lsf --files-only "$(remote)" >"$TMP/daftar" || gagal "berhasil, tapi daftar cadangan lama tidak terbaca"
  util expired 30 0 12 <"$TMP/daftar" >"$TMP/hapus"
  n=0
  while read -r lama; do
    [ -n "$lama" ] || continue
    rc deletefile "$(remote)/$lama" </dev/null || gagal "berhasil, tapi cadangan lama tidak bisa dihapus"
    n=$((n + 1))
  done <"$TMP/hapus"
  if [ "$n" -gt 0 ]; then log "$n cadangan lama di Drive dihapus."; fi
}

main "$@"
exit
