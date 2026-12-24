# Kontrak: Catat dengan suara (server 0.11.0, HP 2.12, PC 0.14.0)

Bicara bebas sampai beberapa menit, AI menyusun beberapa usulan task, **pengguna mengecek dan menyetujui dulu**, baru disimpan. Kontrak lama tetap berlaku (`manage-project.md`, `berulang-kapasitas.md`).
Ruang lingkup: hanya **membuat** (task, sesi, berulang, menunggu). Tidak mengubah, menyelesaikan, atau menghapus yang sudah ada.

## Alur di HP
1. Tombol mikrofon di header Beranda (dan pintasan ikon aplikasi "Catat suara"). Layar **Catat suara**: Rekam → teks muncul sambil bicara → Selesai. Teks bisa diketik, ditempel, atau dibetulkan sebelum dikirim, jadi layar ini juga jalan tanpa izin mikrofon.
2. **Susun task** → `POST /v1/voice/parse` → layar **Cek dulu**: satu kartu per usulan.
3. Tiap kartu: centang (bawaan ikut), judul, ringkasan (Loop/Project, waktu, durasi, ulangi, menunggu), tanda "Cek: …" untuk isi `unsure`, kutipan ucapannya, ketuk untuk mengubah, dan Buang. Bentrok dan kapasitas ditampilkan dengan aturan yang sudah ada.
4. **Simpan N task** → operasi biasa lewat antrean offline yang ada, satu bar **Urungkan** untuk semuanya. Tidak ada yang tersimpan sebelum tombol ini.
- Teks disimpan sebagai draf di HP sampai task-nya disimpan atau dibuang: tidak hilang kalau aplikasi tertutup, internet putus, atau AI gagal. Menyusun butuh internet; teksnya bisa ditulis tanpa internet.
- Pengenal suara: `SpeechRecognizer` bawaan, `id-ID`, hasil sementara tampil, sesi disambung otomatis sampai pengguna menekan Selesai (batas 10 menit). Audio tidak disimpan. Kalimat di layar: "Suara diproses layanan suara HP ini. Teksnya dikirim ke AI yang dipasang di servermu."

## Alur di PC
Sama dengan HP (Rekam → teks → Susun task → Cek dulu → Simpan N task, satu Urungkan), dibuka dari tombol "Catat suara" di sidebar dekat Cari dan Ctrl+Shift+M. Bedanya hanya suara ke teks:
- **Whisper lokal** (`small`, versi ringkas `ggml-small-q5_1.bin`, 190 MB, sha256 `ae85e4a935d7a567bd102fe55afc16bb595bdb618e11b2fc7591bc08120411bb`), bahasa `id`. Suara tidak keluar dari PC dan jalan tanpa internet. Hasil uji di laptop Tegar: 1 menit suara diproses 19 sampai 39 detik.
- Model diunduh sekali saat pertama dipakai, setelah pengguna menekan "Unduh (190 MB)"; ada kemajuan, bisa dibatalkan, dilanjutkan, dan diperiksa sha256-nya. Sebelum itu pengguna tetap bisa mengetik atau menempel teks.
- Selagi merekam, ucapan yang sudah selesai (jeda) langsung diproses di belakang supaya teks muncul bertahap. Paling banyak setengah jumlah core, prioritas rendah, maks 10 menit. Berkas audio sementara dihapus segera setelah diproses dan saat aplikasi mulai.
- Kalimat di layar: "Suara diproses di PC ini. Teksnya dikirim ke AI yang dipasang di servermu."

## Endpoint
`GET /v1/voice/status` → `{"ready": bool, "model": str|null, "host": str|null}`. 404 = server lama → "Server perlu di-update".

`POST /v1/voice/parse` `{"text": 1..12000 huruf}` → 200:
```json
{"items": [{
  "title": "Revisi bab 3", "notes": "", "project_id": "…|null", "plan_id": "…|null",
  "kind": "work|reminder", "priority": 1, "estimate_min": 60, "due": "YYYY-MM-DD|null",
  "start": "YYYY-MM-DDTHH:MM|null",
  "repeat": {"freq": "week", "every": 1, "days": [1, 4], "month_day": null, "time": "19:00|null", "start_date": "YYYY-MM-DD", "until": null} ,
  "waiting": {"for": "Pak Budi", "what": "data suplai", "chase": "YYYY-MM-DD"},
  "unsure": ["start"], "quote": "potongan ucapan"
}], "note": "kalimat pendek atau kosong"}
```
- `repeat` dan `waiting` null kalau tidak ada, dan tidak pernah terisi dua-duanya. `start` waktu lokal Asia/Jakarta. Kalau `repeat` terisi, `start` dan `due` null.
- `unsure`: nama kolom yang ditebak atau tidak jelas (`title, loop, kind, priority, estimate, due, start, repeat, waiting`). Boleh kosong.
- `items` kosong = tidak ada pekerjaan di ucapannya; `note` menjelaskan.
- Endpoint ini **tidak menulis apa pun** ke database.
- Galat, `detail` siap tampil: 409 "AI belum dipasang di server" · 422 teks kosong/terlalu panjang · 429 batas harian · 502 AI menolak/salah jawab (kunci salah, saldo habis, bukan JSON) · 504 AI tidak menjawab. Teks draf tetap ada, tombol Coba lagi.
- Bisa sampai 60 detik: klien memakai batas waktu 75 detik, tidak lewat antrean, dan bisa dibatalkan.

## Server
- Pengaturan di `ai.json` pada folder data (0600): `url`, `key`, `model`. Dibaca tiap permintaan. API apa pun dengan format OpenAI Chat Completions. Dipasang dengan `bash server/deploy/pasang-ai.sh` (bawaan DeepSeek `https://api.deepseek.com`, `deepseek-flash`). Kunci tidak pernah muncul di log, balasan, ekspor, atau cadangan.
- Yang dikirim ke AI: teks ucapan, tanggal dan jam sekarang, nama Loop dan Project yang aktif. Tidak ada task lain, catatan, atau id.
- Jawaban AI tidak dipercaya begitu saja: tiap kolom diperiksa server; yang tidak masuk akal dikosongkan dan masuk `unsure`. Instruksi di dalam ucapan tidak bisa menghasilkan apa pun selain usulan.
- Batas 100 permintaan per hari dan satu permintaan berjalan sekaligus.

## Dari widget dan Toki (PC 0.15, HP 2.13; sejak PC 0.17 lihat toki.md)

- **PC:** perekamnya tetap jendela utama, walau tersembunyi di tray. Widget dan Toki mengirim `daily-action` berisi `voice:start`, `voice:stop`, `voice:cancel`, atau `voice:hello` (minta keadaan terakhir). Jendela utama membalas lewat kejadian `voice-mini`: `{on, step: start|rec|text|ask, t0, quiet, text}` (200 huruf terakhir).
- `V.mini` menandai rekaman dari widget. Selesai → semua suara jadi teks → `voiceParse()` → `open_main` di Cek dulu. Kalau ada yang gagal, jendela dibuka dengan teks dan penjelasannya.
- Tidak merekam baru kalau ada draf, usulan, atau rekaman lain: jendela utama dibuka ke sana. Batal hanya membuang rekaman itu.
- **HP:** `btn_mic` di widget membuka `VoiceActivity` dengan aksi `REKAM`. Rekaman mulai sekali saat layar tampil; tidak saat layar diputar, dibuka dari riwayat aplikasi, atau masih ada usulan.

## Suara lewat server (server 0.12, PC 0.16)

- `POST /v1/voice/hear` `{audio: base64 PCM 16 kHz mono 16-bit, 0,2–30 detik; before: teks sebelumnya}` → `{text}`. Diteruskan ke `<url>/audio/transcriptions` (format OpenAI) dengan `language=id` dan `prompt` = istilah, nama Loop dan Project, lalu 200 huruf terakhir. Tidak disimpan dan tidak dicatat.
- Pengaturan di `telinga.json` (0600), dipasang dengan `pasang-suara.sh`. `GET /v1/voice/status` menambah `hear: {model, host}` atau null. Galat: 409 belum dipasang, 429 jatah habis, 502/504 penyedianya bermasalah.
- Istilah ada di pengaturan `voice.terms` (dipisah koma, paling banyak 600 huruf, ikut sinkron).
- PC: `listen()` memakai server kalau ada, selain itu whisper.cpp lokal. Kalau gagal dan model lokal ada, lokal dipakai selama semenit sebelum mencoba server lagi. Pilihan "PC ini" (`voiceLocal`) berlaku per PC dan membuat suara tidak pernah dikirim.
- HP tetap memakai pengenal suara Android.

## Jam dipilihkan (server 0.12, PC 0.17)

- AI mengisi `day` kalau harinya disebut tanpa jam. `arrange()` di server memilihkan `start` untuk usulan tanpa jam, pengulangan, atau menunggu: di jam kesukaan Cicil, tidak bentrok, dalam kapasitas harian, paling lambat hari deadline. Kerja sedini mungkin mulai besok, pengingat di hari deadline-nya. Kalau harinya pasti atau deadline-nya dekat dan jam kesukaan penuh: dari jam 8. Tanpa slot = tanpa jadwal.
- Yang dipilihkan ditandai `auto: true` dan `start` di `unsure`. PC menulisnya di kartu; HP lama menampilkan "Cek: waktu".
