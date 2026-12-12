# Pengingat Telepon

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

## Build
- Lokal: `./gradlew assembleRelease` (butuh JDK 17+ dan Android SDK 35).
- GitHub: push repo ini, lalu buka tab **Actions** → unduh artifact `PengingatTelepon-apk`.

Keystore ada di `keystore/release.jks` (password `pengingat123`). **Jangan hilangkan file ini**:
update APK hanya bisa di-install di atas versi lama jika ditandatangani dengan keystore yang sama.
Simpan repo sebagai **privat**.
