#!/usr/bin/env bash
# Pulihkan database dari cadangan (dipandu, harus mengetik PULIHKAN).
#   bash server/deploy/restore.sh                        # pilih dari daftar
#   bash server/deploy/restore.sh BERKAS                 # .db, .db.gz, atau .db.gz.age (mis. unduhan dari Drive)
#   bash server/deploy/restore.sh --versi COMMIT BERKAS  # sekaligus kembali ke versi aplikasi lama
set -euo pipefail
# shellcheck source=lib.sh
source "$(dirname "$0")/lib.sh"

REPO_DIR="$(cd "$DEPLOY_DIR/../.." && pwd)"
LAMA=""        # folder tempat database sekarang disimpan
BERHENTI=""    # service sudah dihentikan, belum dijalankan lagi

# Kalau terputus sebelum database baru terpasang: kembalikan yang tadi, lalu jalankan lagi service-nya.
# shellcheck disable=SC2329  # dipanggil lewat trap
batal() {
  local rc=$?
  trap - EXIT
  if [ -n "$BERHENTI" ]; then
    if [ -n "$LAMA" ] && [ ! -e "$DB" ]; then
      mv "$LAMA"/phonerem.db* "$DATA_DIR/" 2>/dev/null || true
    fi
    "${SYSTEMCTL[@]}" start phonerem-api || true
    echo "Pemulihan terputus. Service dijalankan lagi; periksa dengan: curl $HEALTH_URL" >&2
  fi
  hapus_tmp
  exit "$rc"
}

pilih() {
  local daftar=() i jawab nama
  while read -r nama; do
    if [ -n "$nama" ]; then daftar+=("$BACKUP_DIR/$nama"); fi
  done < <(find "$BACKUP_DIR" -maxdepth 1 -type f -printf '%f\n' | util sort)
  if offsite_aktif; then
    if rc lsf --files-only "$(remote)" >"$TMP/daftar"; then
      while read -r nama; do
        if [ -n "$nama" ]; then daftar+=("Drive:$nama"); fi
      done < <(util sort <"$TMP/daftar")
    else
      echo "Google Drive tidak bisa dibaca; hanya cadangan lokal yang ditampilkan." >&2
    fi
  fi
  [ "${#daftar[@]}" -gt 0 ] || { echo "Tidak ada cadangan." >&2; return 1; }
  echo "Cadangan yang ada (terbaru dulu):" >&2
  for i in "${!daftar[@]}"; do printf '  %2d) %s\n' "$((i + 1))" "${daftar[$i]}" >&2; done
  read -rp "Pilih nomor: " jawab || true
  if ! [[ "$jawab" =~ ^[0-9]{1,4}$ ]] || [ "$((10#$jawab))" -lt 1 ] || [ "$((10#$jawab))" -gt "${#daftar[@]}" ]; then
    echo "Nomor tidak ada di daftar." >&2
    return 1
  fi
  echo "${daftar[$((10#$jawab - 1))]}"
}

main() {
  local versi="" sumber berkas alasan jawab="" f
  if [ "${1:-}" = "--versi" ]; then
    versi="$(git -C "$REPO_DIR" rev-parse --verify --quiet "${2:-}^{commit}")" \
      || { echo "Versi itu tidak ada di repo." >&2; exit 1; }
    shift 2
    git -C "$REPO_DIR" diff --quiet HEAD \
      || { echo "Ada berkas repo yang diubah di server; simpan dulu sebelum kembali ke versi lama." >&2; exit 1; }
  fi
  mulai
  trap batal EXIT
  sumber="${1:-}"
  if [ -z "$sumber" ]; then sumber="$(pilih)"; fi

  berkas="$sumber"
  if [[ "$sumber" == Drive:* ]]; then
    berkas="$TMP/${sumber#Drive:}"
    echo "Mengunduh dari Google Drive..."
    rc copyto "$(remote)/${sumber#Drive:}" "$berkas" || { alasan_rclone >&2; exit 1; }
  fi
  [ -s "$berkas" ] || { echo "Berkas tidak ada: $berkas" >&2; exit 1; }
  echo "Memeriksa cadangan sebelum menyentuh apa pun..."
  alasan="$(buka_cadangan "$berkas" "$TMP/pulih.db")" \
    || { echo "Cadangan ini tidak bisa dipakai: $alasan. Tidak ada yang diubah." >&2; exit 1; }

  echo
  echo "Database sekarang akan DIGANTI dengan: $sumber"
  echo "Perubahan setelah cadangan itu dibuat tidak ikut. Database sekarang disimpan, tidak dihapus."
  if [ -n "$versi" ]; then echo "Aplikasi juga kembali ke versi ${versi:0:7}."; fi
  read -rp "Ketik PULIHKAN untuk lanjut: " jawab || true
  [ "$jawab" = "PULIHKAN" ] || { echo "Dibatalkan. Tidak ada yang diubah."; exit 1; }

  BERHENTI=1
  "${SYSTEMCTL[@]}" stop phonerem-api
  util bump-rev "$TMP/pulih.db" "$DB"
  sync "$TMP/pulih.db"
  LAMA="$DATA_DIR/sebelum-pulih-$(date +%F-%H%M%S)"
  mkdir "$LAMA"
  # -wal ikut dipindah: kalau tertinggal di sebelah database baru, isinya bisa tercampur.
  for f in "" -wal -shm; do
    if [ -e "$DB$f" ]; then mv "$DB$f" "$LAMA/phonerem.db$f"; fi
  done
  mv "$TMP/pulih.db" "$DB"
  if [ -n "$versi" ]; then
    # `git reset` bisa mengganti skrip ini juga; aman karena main() sudah terbaca seluruhnya.
    git -C "$REPO_DIR" reset -q --hard "$versi"
    "$REPO_DIR/server/.venv/bin/pip" install -q -r "$REPO_DIR/server/requirements.txt" \
      || echo "PERINGATAN: paket Python versi lama gagal dipasang." >&2
  fi
  "${SYSTEMCTL[@]}" start phonerem-api
  BERHENTI=""

  echo "Database sebelumnya disimpan di: $LAMA"
  if ! tunggu_sehat; then
    echo "API belum menjawab. Lihat log: sudo journalctl -u phonerem-api -n 50" >&2
    echo "Untuk membatalkan pemulihan: bash $DEPLOY_DIR/restore.sh $LAMA/phonerem.db" >&2
    exit 1
  fi
  if [ -n "$versi" ]; then
    echo "$versi" >"$DATA_DIR/versi-terpasang"
    if [ ! -e "$DEPLOY_DIR/backup.sh" ]; then
      echo "Catatan: versi lama ini belum punya cadangan otomatis; aktif lagi setelah update berikutnya."
    fi
  fi
  echo "Pemulihan selesai. HP dan PC akan mengambil ulang semua data saat sinkron berikutnya."
  echo "Item yang dibuat setelah cadangan mungkin masih tampak di HP/PC sampai kamu keluar lalu login lagi."
}

main "$@"
exit
