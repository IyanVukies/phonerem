# Bunyi (PC 0.19, HP 2.15)

Dua kelompok, saklarnya terpisah: **nada dering** (marimba) harus terdengar, **bunyi kecil** (8-bit halus) boleh dimatikan.

| Bunyi | Kapan | PC | HP |
|---|---|---|---|
| Dering | Jadwal | `sound.rs`, 60 detik | `RingService`, bergantian dengan pembacaan jadwal |
| Fokus / istirahat selesai | Ganti fase Pomodoro | `sound.rs`, 20 detik; 2,4 detik kalau Alarm Pomodoro mati | Saluran notifikasi `focus_done_v1`, `focus_break_done_v1` |
| Mulai / selesai merekam, tersimpan, gagal | Catat suara dan Toki | `sfx.js` | `Sfx.kt` |
| Naik level | Task terakhir hari ini baru ditandai selesai di perangkat itu | `dayClear` di `app.js` | `Sfx.dayClear` |
| Toki ngomong | Selama hurufnya muncul | `Sfx.say`, dibuat dengan kode | belum ada (HP belum punya obrolan) |

- Dering dan alarm fase di PC mulai 35% dan naik sampai penuh (25 detik; Pomodoro 8 detik). Dering HP sama, sebagai pengali volume alarm. Notifikasi Pomodoro HP volumenya tetap, diatur Android.
- Nada bawaan Windows/HP tetap bisa dipilih, dan dipakai sendiri kalau nada Timeloo gagal diputar.
- Bunyi kecil diam selama merekam. Aba-aba mulai selesai dulu, baru mikrofonnya disambungkan.
- Di PC semua bunyi kecil keluar dari jendela utama, juga saat tersembunyi. Yang bersamaan antre, tidak bertumpuk. Bunyi Toki dijadwalkan sekali di muka, jadi tidak terpengaruh pewaktu jendela tersembunyi; `voice:hush` menghentikannya.
- Bunyi saluran notifikasi Android tidak bisa diubah setelah dibuat. Ganti nada = id saluran baru.

## Berkas

Rekaman asli dari ElevenLabs ada di `branding/suara/*.mp3`. `python3 branding/suara/buat.py` memotong dering tepat di batas birama, membuang jeda kosong, menyamakan kerasnya, lalu menulis ke `desktop/src-tauri/sounds`, `desktop/ui/sfx`, dan `app/src/main/res/raw`.
