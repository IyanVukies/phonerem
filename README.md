# Timeloo (dulu: Pengingat Telepon)

![Timeloo](branding/timeloo/timeloo-lockup.png)

Aplikasi Android yang **berdering seperti telepon** beberapa menit sebelum acara Google Calendar:
nada dering + getar + suara Bahasa Indonesia yang membacakan jadwal, dengan layar penuh di atas lock screen.
Tidak butuh server, VPS, atau internet saat berbunyi.

## Cara kerja
1. Membaca kalender yang sudah tersinkron di HP (akun Google) lewat `CalendarContract`, tanpa login/OAuth.
2. Menghitung pengingat 2 hari ke depan, lalu memasang satu alarm `AlarmManager.setAlarmClock()` untuk yang terdekat.
3. Jadwal disinkron ulang tiap kalender berubah, tiap 15 menit, saat HP restart, dan saat jam/zona waktu berubah.
4. Saat waktunya tiba: foreground service memutar nada dering (stream alarm) + getar, lalu TTS membacakan
   judul, jam mulai, dan lokasi, bergantian, sampai dijawab atau batas waktu habis (default 60 detik).
5. Pilihan di layar: **Ulangi suara**, **Tunda X menit**, **Oke, matikan**. Kalau tidak dijawab, muncul notifikasi "tidak dijawab".

## Pengaturan
| Opsi | Default |
|---|---|
| Menit sebelum acara (bisa banyak, mis. `30,10`) | 10 |
| Tunda | 5 menit |
| Lama berdering | 60 detik |
| Suara TTS | Aktif |
| Nada | Nada dering telepon (bisa ganti ke nada alarm) |
| Naikkan volume alarm ke maksimum | Aktif (dikembalikan setelah selesai) |
| Acara seharian | Nonaktif (jika aktif: berbunyi 07:00) |
| Kalender | Semua kalender yang tampil |

Acara yang **dibatalkan** atau yang undangannya kamu **tolak** dilewati.

## Setup di HP (Infinix / XOS)
1. Install APK (izinkan "Install dari sumber tidak dikenal").
2. Buka aplikasi → beri izin Kalender & Notifikasi.
3. Selesaikan semua baris ❌ di Checklist (layar penuh, alarm tepat waktu, bebas optimasi baterai, suara Indonesia).
4. Info aplikasi → Baterai → **Tanpa batasan**. Aktifkan **Auto-start** (di Pengaturan atau aplikasi Phone Master).
5. Kunci aplikasi di Recent apps.
6. Tekan **Tes dering**, lalu kunci layar dan tunggu 10 detik.

Jika suara Indonesia belum ada: Pengaturan → Bahasa & input → Output text-to-speech → pilih
"Speech Services by Google" → unduh data suara Bahasa Indonesia.

## Widget & lock screen (v1.5)
**Widget 4×2 "Pengingat berikutnya"** (tahan lama di home screen → Widget → Pengingat Telepon). Isinya berubah sesuai keadaan:
| Kondisi | Tampilan |
|---|---|
| Ada dering hari ini | Judul, jam mulai–selesai, lokasi, hitung mundur ke dering, tombol **Lewati dering ini** |
| Sedang berdering | Oranye tua, tombol **Tunda** & **Matikan** langsung dari home screen |
| Tidak ada dering lagi hari ini | Centang hijau + dering pertama besok |
| Izin belum lengkap | Daftar pengaturan yang belum beres + **Perbaiki sekarang** |

Mode gelap otomatis mengikuti tema HP. Hitung mundur diperbarui tiap menit saat dering < 1 jam lagi, tiap 5 menit saat < 3 jam.

**Lock screen**
- *Menunggu*: kartu hitung mundur muncul 2 jam sebelum dering (bisa dimatikan di Pengaturan). Di Android 16 diminta sebagai **Live Update** (garis waktu + chip jam dering di status bar); di versi lama tampil sebagai notifikasi biasa dengan hitung mundur. Tombol: *Lewati dering*, *Ubah jadi 5 mnt*.
- *Berdering*: layar penuh (seperti sebelumnya).
- *Tidak dijawab*: notifikasi dengan tombol *Sudah tahu* dan *Bunyikan lagi N mnt*.

## Task & jadwal (v2.0)
Aplikasi terhubung ke server pribadi (`server/`, di `https://api.tegariman.my.id`).
- **Hari ini**: timeline gabungan rapat Google Calendar + blok task, garis "Sekarang", deadline hari ini & yang terlambat.
- **Task**: chip project (warna), tambah task cepat, centang selesai, kelompok Sedang jalan / Belum / Selesai.
- Ketuk task → ubah judul, status, project, deadline, estimasi, dan **Jadwalkan** ke jam tertentu.
- Blok jadwal otomatis **berdering seperti telepon** (N menit sebelum, ikut pengaturan) dan tampil di widget & lock screen.
- Sinkron saat aplikasi dibuka, setelah tiap perubahan, dan tiap 15 menit di background. Dering tetap jalan tanpa internet.
- Pengaturan lama pindah ke tombol **Pengaturan** (ada juga kartu Akun server untuk keluar).

## Build
- Lokal: `./gradlew assembleRelease` (butuh JDK 17+ dan Android SDK 35).
- GitHub: push repo ini, lalu buka tab **Actions** → unduh artifact `PengingatTelepon-apk`.

Keystore ada di `keystore/release.jks` (password `pengingat123`). **Jangan hilangkan file ini**:
update APK hanya bisa di-install di atas versi lama jika ditandatangani dengan keystore yang sama.
Simpan repo sebagai **privat**.

## Aplikasi PC (Windows) — `desktop/`

Tauri v2 + HTML/CSS/JS biasa (`desktop/ui`). Isinya: **Today**, **Projects** (board drag antar kolom, prioritas, subtask), dan **Calendar** (tarik task ke jam kosong; blok bisa digeser).

- Installer: tab **Actions → Desktop Windows →** artifact `Pengingat-Windows-Installer` (`Pengingat_x.y.z_x64-setup.exe`).
- Login memakai akun server yang sama dengan HP. Server minimal **0.2.1** (CORS).
- Coba di browser tanpa build: `cd desktop/ui && python -m http.server 5500`, lalu jalankan server dengan `PHONEREM_CORS=http://localhost:5500`.

### Prioritas (enhancement tahap 2)
- **Kepentingan** (kolom `priority`: 1 Tinggi, 2 Normal, 3 Rendah; default Normal) dan **Complexity** (1 Ringan, 2 Sedang, 3 Berat; boleh kosong).
- Aturan ada di satu file: `desktop/ui/priority.js` (konstanta `RULES`). Tes: `node desktop/tests/priority.test.js desktop/ui/priority.js`.
- Projects → **Ringkasan**: angka, progress per task, deadline, Impact–Complexity, dan Eisenhower otomatis. WIP limit di kolom Sedang jalan (klik angkanya untuk ubah).

## Logo
Logo resmi ada di `branding/` (SVG + PNG 1024). Palet: `#D87756` (blob), `#FAFBF8` (∞ & latar), `#141414` (batang). Varian `Logo Pengingat gelap.svg` untuk latar gelap.
Dipakai di: ikon adaptif Android (`ic_launcher_fg/mono/bg`, `ic_stat`), ikon Tauri (`npx tauri icon branding/...1024.png`), dan `desktop/ui/logo.svg`.
