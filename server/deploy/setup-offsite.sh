#!/usr/bin/env bash
# Siapkan cadangan terenkripsi ke Google Drive (interaktif, cukup sekali; aman diulang).
#   bash server/deploy/setup-offsite.sh
set -euo pipefail
# shellcheck source=lib.sh
source "$(dirname "$0")/lib.sh"

FOLDER="Timeloo-Cadangan"
KUNCI_BARU="$CONF_DIR/backup.key.baru"   # belum dikonfirmasi, belum pernah dipakai mengenkripsi
KUNCI_LAMA_DIPAKAI=""

judul() { printf '\n==> %s\n' "$*"; }
enter() { read -rp "$1" _; }

siapkan_kunci() {
  local jawab isi i
  if [ -s "$KEY_FILE" ]; then
    echo "Kunci cadangan sudah ada di server ini dan tetap dipakai (tidak ditampilkan lagi)."
    return
  fi
  echo "Cadangan dikunci dulu di server ini sebelum dikirim, jadi Google tidak bisa membaca isinya."
  read -rp "Punya kunci cadangan lama, misalnya karena pindah server? (y/T) " jawab
  rm -f "${KUNCI_BARU:?}"
  if [[ "$jawab" == [yY]* ]]; then
    read -rsp "Tempel kunci lama (tidak akan tampil), lalu Enter: " isi; echo
    printf '%s\n' "${isi//[[:space:]]/}" >"$KUNCI_BARU"   # printf bawaan bash: tidak muncul di `ps`
    unset isi
    if ! age-keygen -y "$KUNCI_BARU" >/dev/null 2>&1; then
      rm -f "${KUNCI_BARU:?}"
      echo "Kunci itu tidak valid. Harus diawali AGE-SECRET-KEY-1. Jalankan lagi skrip ini." >&2
      exit 1
    fi
    mv "$KUNCI_BARU" "$KEY_FILE"
    KUNCI_LAMA_DIPAKAI=1
    return
  fi

  age-keygen -o "$KUNCI_BARU" 2>/dev/null
  isi="$(grep '^AGE-SECRET-KEY-' "$KUNCI_BARU")"
  # Ditulis ke /dev/tty, bukan stdout, supaya tidak ikut tersimpan kalau keluaran skrip direkam.
  {
    echo
    echo "=================== KUNCI CADANGAN ==================="
    echo
    echo "$isi"
    echo
    echo "======================================================"
    echo "Kunci ini hanya tampil SEKALI. Simpan di password manager, beri nama"
    echo "\"Kunci cadangan Timeloo\". Kalau VPS hilang dan kunci ini tidak ada,"
    echo "cadangan di Google Drive TIDAK BISA dibuka oleh siapa pun."
    echo "Jangan simpan di Google Drive yang sama."
  } >/dev/tty
  enter "Sudah tersimpan? Tekan Enter, layar akan dibersihkan. "
  printf '\033[H\033[2J\033[3J' >/dev/tty
  for i in 1 2 3; do
    read -rp "Buka password manager, lalu ketik 6 karakter TERAKHIR kunci itu: " jawab
    if [ "${jawab^^}" = "${isi: -6}" ]; then
      unset isi
      mv "$KUNCI_BARU" "$KEY_FILE"
      echo "Cocok. Kunci tersimpan."
      return
    fi
    echo "Belum cocok ($i dari 3)."
  done
  rm -f "${KUNCI_BARU:?}"
  echo "Kunci tadi dibatalkan karena belum terbukti tersimpan. Hapus dari password manager," >&2
  echo "lalu jalankan lagi skrip ini untuk mendapat kunci baru." >&2
  exit 1
}

login_drive() {
  local jawab id rahasia
  if [ -s "$RCLONE_CONF" ]; then
    read -rp "Google Drive sudah pernah disambungkan. Sambungkan ulang? (y/T) " jawab
    if [[ "$jawab" != [yY]* ]]; then return; fi
  fi
  # rclone menghentikan client ID bersama miliknya selama 2026, jadi client ID sendiri wajib.
  cat <<'TEKS'
Google meminta tiap orang memakai "client ID" sendiri. Gratis, sekitar 5 menit, di browser laptop:

  1. Buka https://console.cloud.google.com lalu buat project baru, misalnya "Timeloo Cadangan".
  2. Menu APIs & Services > Library > cari "Google Drive API" > Enable.
  3. Menu APIs & Services > OAuth consent screen > Get started. Isi nama aplikasi dan emailmu,
     pilih Audience: External, lalu simpan.
  4. Di halaman Audience, tekan "Publish app" sampai statusnya "In production".
     Penting: kalau dibiarkan "Testing", login putus sendiri setelah 7 hari.
  5. Di halaman Clients > Create client > jenis "Desktop app" > Create.
     Salin Client ID dan Client secret (simpan juga di password manager).

TEKS
  read -rp "Client ID: " id
  read -rsp "Client secret (tidak akan tampil): " rahasia; echo
  id="${id//[[:space:]]/}"; rahasia="${rahasia//[[:space:]]/}"
  if [[ "$id" != *.apps.googleusercontent.com ]] || [ -z "$rahasia" ]; then
    echo "Client ID harus berakhiran .apps.googleusercontent.com dan secret tidak boleh kosong." >&2
    exit 1
  fi
  # drive.file: rclone hanya bisa melihat berkas yang ia buat sendiri, bukan seluruh isi Drive.
  printf '[gdrive]\ntype = drive\nscope = drive.file\nclient_id = %s\nclient_secret = %s\n' "$id" "$rahasia" >"$RCLONE_CONF.baru"
  unset rahasia

  cat <<TEKS

Sekarang login. Server ini tidak punya browser, jadi pinjam browser laptop:

  1. Buka terminal/PowerShell BARU di laptop, jalankan (alamat VPS = yang biasa kamu pakai untuk ssh):
       ssh -N -L 53682:127.0.0.1:53682 $(id -un)@ALAMAT-VPS
     Biarkan terbuka. Memang tidak menampilkan apa-apa.
  2. Kembali ke sini dan tekan Enter. Akan muncul link http://127.0.0.1:53682/auth?...
  3. Buka link itu di browser laptop, pilih akun Google-mu, lalu Allow.
     Kalau muncul "Google hasn't verified this app": Advanced > Go to ... (itu aplikasimu sendiri).

TEKS
  enter "Tekan Enter kalau terminal di laptop sudah tersambung. "
  if ! rclone --config "$RCLONE_CONF.baru" config reconnect gdrive: --auto-confirm \
    || ! grep -q '^token = ' "$RCLONE_CONF.baru"; then
    rm -f "${RCLONE_CONF:?}.baru"
    echo "Login belum berhasil. Jalankan lagi skrip ini." >&2
    exit 1
  fi
  mv "$RCLONE_CONF.baru" "$RCLONE_CONF"
  echo "Google Drive tersambung. Terminal ssh di laptop boleh ditutup."
}

main() {
  if [ ! -t 0 ]; then echo "Jalankan langsung di terminal (interaktif)." >&2; exit 1; fi
  if [ "$(id -u)" -eq 0 ] && [ -z "${PHONEREM_IZIN_ROOT:-}" ]; then
    echo "Jalankan sebagai user biasa yang memasang Timeloo, tanpa sudo." >&2; exit 1
  fi
  judul "1/4 Alat"
  if ! command -v rclone >/dev/null || ! command -v age >/dev/null; then
    "${SUDO[@]}" apt-get update -qq
    "${SUDO[@]}" apt-get install -y -qq rclone age >/dev/null
  fi
  echo "rclone dan age siap."
  mkdir -p "$CONF_DIR"
  chmod 700 "$CONF_DIR"

  judul "2/4 Kunci cadangan"
  siapkan_kunci
  chmod 600 "$KEY_FILE"

  judul "3/4 Google Drive"
  login_drive
  chmod 600 "$RCLONE_CONF"
  if ! rclone --config "$RCLONE_CONF" mkdir "gdrive:$FOLDER"; then
    echo "Folder $FOLDER tidak bisa dibuat di Drive. Jalankan lagi dan pilih sambungkan ulang." >&2
    exit 1
  fi
  printf 'REMOTE=gdrive:%s\n' "$FOLDER" >"$OFFSITE_CONF.baru"
  mv "$OFFSITE_CONF.baru" "$OFFSITE_CONF"

  if [ -n "$KUNCI_LAMA_DIPAKAI" ]; then
    judul "4/4 Pindah server"
    echo "Kamu memakai kunci lama, jadi pulihkan data dulu sebelum membuat cadangan baru:"
    echo "  bash $DEPLOY_DIR/restore.sh"
    echo "Kalau cadangan Drive tidak muncul (client ID-nya berbeda), unduh berkas .age terbaru dari"
    echo "drive.google.com folder $FOLDER, kirim ke server, lalu: bash $DEPLOY_DIR/restore.sh BERKAS.age"
    return 0
  fi
  judul "4/4 Cadangan pertama dan tes pulih"
  bash "$DEPLOY_DIR/backup.sh" >/dev/null || { echo "Cadangan pertama gagal, lihat pesan di atas." >&2; exit 1; }
  bash "$DEPLOY_DIR/restore-test.sh" || { echo "Tes pulih gagal, lihat pesan di atas." >&2; exit 1; }
  echo
  echo "Selesai. Cadangan terkunci dikirim ke Google Drive (folder $FOLDER) tiap 03.00,"
  echo "dan dites pulih tiap Minggu 04.00."
}

main "$@"
exit
