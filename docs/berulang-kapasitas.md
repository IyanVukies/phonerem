# Kontrak: Task berulang, Kapasitas, Angka mingguan

Sumber kebenaran untuk server 0.10.0, PC 0.13.0, HP 2.11. Melengkapi `manage-project.md` (idempoten, urungkan, offline, istilah, prinsip UI tetap berlaku).
Kalau kontrak ini ternyata salah, laporkan; jangan diubah diam-diam. Perubahan server hanya boleh menambah; HP 2.8-2.10 dan PC 0.10-0.12 harus tetap jalan.

## 1. Task berulang

### Ide dasar
Aturan disimpan di tabel baru `repeats`. Setiap pengulangan adalah **task biasa** (plus satu sesi biasa kalau ada jamnya), jadi alarm, Selesai, fokus, dan aplikasi lama jalan tanpa perubahan.
**Yang terlewat tidak menumpuk**: begitu tanggal pengulangan berikutnya tiba, yang lama dan belum selesai hilang dari daftar. Paling banyak satu yang "sekarang".

### Data
- `repeats`: id, title, notes, project_id, plan_id, priority, complexity, kind, estimate_min, freq `day|week|month`, every (int 1-12, default 1), days (teks "0,3"; 0 = Minggu; hanya week), month_day (1-31, hanya month; lewat akhir bulan → hari terakhir), time ("HH:MM"|null), ring (bool), ring_lead_min, start_date, until (tanggal|null, inklusif), paused (bool), skips (teks tanggal dipisah koma), created_at, updated_at, rev, deleted, del_batch. Ikut `/v1/sync`, trash, conflicts, ekspor.
- `tasks` tambah: repeat_id, repeat_date (tanggal), repeat_own (bool: pernah diubah sendiri), missed (bool).
- Pengulangan **dengan jam**: task tanpa due + sesi `time` sepanjang `estimate_min` (kosong = 60). **Tanpa jam**: task dengan `due = repeat_date`, tanpa sesi.
- Id tetap, sama di semua perangkat: task `rt-<repeat_id>-<YYYYMMDD>`, sesi `rb-<repeat_id>-<YYYYMMDD>`.

### Tanggal
`dates(rule, from, to)` inklusif, kasus uji di `shared/repeat_cases.json`. day: tiap `every` hari dari start_date. week: hari di `days`, pada minggu (Senin-Minggu) yang selisihnya dari minggu start_date kelipatan `every`. month: tiap `every` bulan dari bulan start_date. Tidak sebelum start_date, tidak sesudah until, tidak termasuk skips.

### Pembuatan (server, zona Asia/Jakarta)
`roll(con, today)`: untuk tiap repeat hidup dan tidak dijeda, pastikan ada baris untuk tiap tanggal di `[today, today+13]` yang belum punya task dengan (repeat_id, repeat_date) itu, **termasuk yang sudah dihapus atau selesai**. Lalu yang terlewat: task terbuka dengan repeat_date < tanggal pengulangan terakhir yang ≤ today → `deleted=1, missed=1` beserta sesinya, tanpa muncul di Tempat sampah.
Kecuali yang masih menunggu orang, atau sesinya digeser ke hari ini atau nanti: dilepas dari pengulangan dan menjadi task biasa (`repeat_id = null`), supaya sesi dan alarmnya tidak hilang.
Dipanggil saat server mulai, dalam transaksi yang mengubah repeats, dan di `/v1/sync` serta `/v1/today` kalau tanggal WIB berganti sejak roll terakhir (cukup sekali per tanggal). Idempoten.
PATCH `status=done` pada task `missed` → dihidupkan lagi lalu selesai (HP yang offline tidak kehilangan catatannya).

### Endpoint
- `GET /v1/repeats`
- `POST /v1/repeats` semua kolom di atas (kecuali skips) + `id?`, `task_id?`. `days` dikirim sebagai daftar angka. `task_id`: task yang ada menjadi pengulangan pertama (id-nya tetap; repeat_date = tanggal pertama; kalau punya sesi mendatang, sesi itu dipakai dan tidak dibuat lagi). Kalau tanggal pertamanya sudah lewat, task itu tetap task biasa. Balasan 201 `{repeat, tasks, blocks}`; idempoten.
- `PATCH /v1/repeats/{id}` (`?base_rev=`): pengulangan terbuka dengan tanggal ≥ hari ini dan `repeat_own=0` disesuaikan: yang tidak cocok lagi dihapus, yang cocok diperbarui, yang kurang dibuat. `repeat_own=1` dibiarkan. paused=true menghapus yang tanggalnya > hari ini; false membuat lagi.
- `DELETE /v1/repeats/{id}?batch=`: aturan + semua pengulangan yang masih terbuka. Yang selesai tetap jadi riwayat. Bisa dipulihkan utuh.
- PATCH task/sesi pengulangan yang mengubah selain `status`, `position`, dan kolom menunggu → `repeat_own=1`; kembali 0 kalau isinya persis aturan lagi (mis. setelah Urungkan).
- DELETE task pengulangan (satu saja) → tanggalnya masuk `skips`; dipulihkan → keluar lagi.
- Loop/Project dihapus: `delete` ikut menghapus repeats-nya, `keep` melepas tautannya.

### Klien
- Server mengirim `repeats` di sync = fitur tersedia; kalau tidak ada: "Server perlu di-update supaya task bisa diulang."
- Offline: saat POST/PATCH/DELETE repeats diterapkan ke salinan lokal, pengulangan dibuat/diubah lokal dengan aturan dan id yang sama (hanya tampilan dan alarm lokal, tidak masuk antrean sendiri). Setelah sync hasilnya identik.
- `Repeat.visible(tasks, today)`: dari pengulangan terbuka satu repeat, tampilkan yang repeat_date terakhir ≤ hari ini; kalau tidak ada, yang terdekat berikutnya. Berlaku di semua daftar, papan, hitungan, prioritas, Today, cari, pilihan fokus. **Kalender dan alarm memakai semua sesi.** Pengulangan yang tanggalnya > hari ini tidak masuk "Perlu perhatian" dan "Penting, belum dijadwalkan".
- Panel task: baris **Ulangi** = `Tidak`, atau teks aturan ("Tiap Sen dan Kam, 19.00"). Pilihan: Tiap hari, Tiap minggu (chip hari), Tiap bulan (tanggal), Jam (boleh kosong), Sampai (boleh kosong), dan "tiap N" di balik "Lainnya". Bisa juga saat membuat task dari Kalender.
- Mengubah judul/catatan/jam/durasi/Loop pengulangan → tanya **"Yang ini saja"** atau **"Ini dan berikutnya"**. Selesai, Geser, menunggu: tidak bertanya, hanya yang ini.
- Menghapus → **"Yang ini saja"** atau **"Hentikan pengulangan"**, dengan Urungkan.
- Ikon ↻ kecil di kartu/baris. Halaman Loop: tautan "Berulang (n)" membuka daftar aturan: jeda/lanjut, ubah, hentikan.
- `label(rule)`: kasus uji di file yang sama. Tiap N bulan tanggal 31: "Tiap 3 bulan di akhir bulan".
- "Ini dan berikutnya" berlaku mulai hari ini, juga kalau dibuka dari pengulangan yang lebih jauh.

## 2. Kapasitas harian
- `prefs`: `cap.weekday`, `cap.weekend` (menit, bawaan 360 dan 360, 0 = tanpa batas). Diatur di Settings: "Kapasitas harian", hari kerja dan akhir pekan.
- `load(blocks, date)`: menit terpakai di tanggal itu, gabungan interval (yang bertabrakan tidak dihitung dua kali), dipotong tengah malam. Sesi task Menunggu tidak dihitung; sesi task selesai tetap dihitung. Hanya sesi Timeloo, supaya angkanya sama di semua perangkat.
- `suggest` menerima `opts.cap_weekday/cap_weekend` (tidak ada atau 0 = seperti sekarang) dan argumen `load` {tanggal: menit}. Hari dilewati kalau load > 0 dan load + len > cap. Kasus uji: `shared/plan_cases.json` bagian `suggest_cap`, `load`. Sesi usulan milestone sebelumnya ikut menambah load, seperti busy.
- Dipakai di Cicil, tiga pilihan "tidak muat", kesehatan, "Berikutnya apa?", dan slot "Kapan dikerjakan?".
- **Peringatan saat menjadwalkan** (panel task, Kalender, Geser, Kapan dikerjakan): kalau load hari itu + sesi baru > cap: "Rab 30 Des sudah 5 jam. Dengan ini jadi 7 dari 6 jam." + tombol "Pindah ke Kam 31 Des" (hari terdekat berikutnya, jam sama, tidak bentrok, muat; cari sampai 14 hari). Tidak pernah melarang.
- Kepala hari di Kalender PC: "5 / 6 jam", berwarna peringatan kalau lewat. HP: di atas jadwal hari ini "4 sesi, 5 dari 6 jam".
- MCP: `usul_cicil` memakai kapasitas, `jadwalkan` dan `geser_jadwal` mengembalikan `peringatan` kalau lewat.

## 3. Angka mingguan
- `week(tasks, focus, projects, monday)`: jumlah task selesai (done_at dalam Senin 00.00 sampai Senin berikutnya), menit fokus (menurut end_ts), per Loop terurut terbanyak (`Umum` untuk fokus tanpa task atau Loop yang sudah tidak ada, selalu terakhir), dan angka minggu sebelumnya. Kasus uji: `shared/week_cases.json`.
- Tampil sebagai **langkah pertama Tinjauan mingguan** (Minggu 18.00 sampai Senin malam): dua angka (Task selesai, Fokus tercatat) dengan pembanding "minggu lalu 14", lalu batang per Loop warna Loop. Lalu project yang butuh keputusan seperti sekarang.
- Kartu Tinjauan sekarang muncul juga kalau tidak ada project yang butuh keputusan tapi minggu itu ada task selesai atau fokus. Tidak ada menu baru, tidak ada KPI lain.
- MCP `rekap_minggu`: tambah angka yang sama kalau belum ada.
