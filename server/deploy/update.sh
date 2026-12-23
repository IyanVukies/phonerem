#!/usr/bin/env bash
# Ambil versi terbaru dari GitHub, cadangkan database, lalu restart API.
#   cd ~/phonerem && git pull && bash server/deploy/update.sh
set -euo pipefail

# Skrip ini ikut berubah saat `git pull`, padahal bash membaca skrip sedikit demi sedikit. Karena itu
# semuanya di dalam main() (terbaca penuh dulu), lalu setelah pull pindah ke update.sh yang baru.
main() {
  local repo sebelum="${2:-}" head cadangan="" catatan
  repo="$(cd "$(dirname "$0")/../.." && pwd)"
  cd "$repo"
  # shellcheck source=lib.sh
  source "$repo/server/deploy/lib.sh"
  umask 022   # berkas repo & venv tetap berizin biasa; skrip cadangan mengatur umask-nya sendiri
  catatan="$DATA_DIR/versi-terpasang"   # commit terakhir yang terbukti jalan

  if [ "${1:-}" != "--lanjut" ]; then
    head="$(git rev-parse HEAD)"
    git pull --ff-only
    sebelum="$(cat "$catatan" 2>/dev/null || true)"
    if [ -z "$sebelum" ]; then
      if [ "$(git rev-parse HEAD)" != "$head" ]; then
        sebelum="$head"
      else
        sebelum="$(git rev-parse --verify --quiet 'HEAD@{1}' || true)"   # posisi sebelum `git pull` manual
      fi
    fi
    exec bash "$repo/server/deploy/update.sh" --lanjut "$sebelum"
  fi

  # Dicatat sebelum mencoba: kalau update ini gagal lalu perbaikannya gagal juga, tujuan mundurnya tetap versi yang pernah jalan.
  if [ -n "$sebelum" ] && [ ! -s "$catatan" ]; then echo "$sebelum" >"$catatan"; fi

  echo "==> 1/4 Cadangan sebelum update"
  if [ -s "$DB" ]; then
    cadangan="$(bash server/deploy/backup.sh --local-only)" || {
      echo "BATAL: cadangan gagal, jadi API tidak di-restart. Versi lama masih berjalan." >&2
      exit 1
    }
  fi
  echo "==> 2/4 Paket Python"
  server/.venv/bin/pip install -q -r server/requirements.txt
  echo "==> 3/4 Jadwal cadangan"
  bash server/deploy/pasang-unit.sh \
    || echo "PERINGATAN: jadwal cadangan gagal dipasang. Ulangi: bash $repo/server/deploy/pasang-unit.sh" >&2
  echo "==> 4/4 Restart API"
  if "${SYSTEMCTL[@]}" restart phonerem-api && sleep 2 && tunggu_sehat; then
    git rev-parse HEAD >"$catatan"
    echo "API sudah versi terbaru."
    if ! offsite_aktif; then
      echo "Cadangan ke Google Drive belum disiapkan. Sekali saja: bash $repo/server/deploy/setup-offsite.sh"
    fi
    return 0
  fi

  {
    echo
    echo "GAGAL: API tidak menjawab setelah update."
    echo "  Lihat penyebabnya : sudo journalctl -u phonerem-api -n 50"
    if [ -n "$sebelum" ] && [ -n "$cadangan" ] && [ "$sebelum" != "$(git rev-parse HEAD)" ]; then
      echo "  Kembali ke versi sebelumnya (database juga), cukup satu perintah:"
      echo "    bash $repo/server/deploy/restore.sh --versi $sebelum $cadangan"
    elif [ -n "$cadangan" ]; then
      echo "  Kembalikan database ke sebelum update:"
      echo "    bash $repo/server/deploy/restore.sh $cadangan"
    fi
  } >&2
  return 1
}

main "$@"
exit
