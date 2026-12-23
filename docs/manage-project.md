# Kontrak: Loop, Project, dan Pondasi

Sumber kebenaran untuk server, PC, dan Android. Kalau kontrak ini ternyata salah, laporkan; jangan diubah diam-diam.
Gambar rancangan: `docs/rancangan/*.png` (Main = peta). Teks UI mengikuti gambar, bahasa Indonesia, tanpa emoji baru.

## Istilah (penting)

| Di layar | Di data / API | Arti |
|---|---|---|
| **Loop** | tabel lama `projects`, `/v1/projects`, `tasks.project_id` | Kuliah, Lab, OnG, Tesis: jalan terus |
| **Project** | tabel baru `plans`, `/v1/plans`, `tasks.plan_id` | punya target, lalu selesai |
| **Milestone** | tabel baru `milestones`, `tasks.milestone_id` | titik antara di dalam Project |

Tabel lama tidak diganti nama supaya aplikasi versi lama tetap jalan selama masa peralihan. **Perubahan server hanya boleh menambah.**
Klien baru di server lama: fitur baru memberi tahu "Server perlu di-update", fitur lama tetap jalan.

## Prinsip UI
Sederhana di permukaan, detail di panel kanan. Aksi harian satu ketukan. Satu tombol oranye per layar. Toki bertanya sekali dan selalu ada Nanti.
Loop tanpa Project tetap berjalan persis seperti sekarang (papan Belum/Jalan/Selesai).

## Skema (server 0.9.0)
Semua tabel punya `created_at, updated_at (ms), rev, deleted` dan ikut `/v1/sync`.

- `plans`: id, loop_id (→projects.id, null boleh), name, target (YYYY-MM-DD|null), position, paused_until (tanggal|null), done_at (ms|null)
- `milestones`: id, plan_id, title, target (tanggal|null), estimate_min (int|null, ≤ 60000), position, done_at (ms|null)
- `notes`: id, plan_id, body (≤ 10000), kind `note|decision|link`, reason (text ''), url (text|null), superseded_by (note id|null)
- `tasks` tambah: plan_id, milestone_id, waiting_for (text|null), waiting_what (text|null), waiting_since (tanggal|null), chase (tanggal|null), chase_count (int, 0)
  - **Menunggu** = `chase` tidak null dan status != done. `status` tetap todo/doing/done.
  - milestone_id terisi → plan_id otomatis plan milik milestone; plan_id terisi → project_id otomatis loop plan itu. Mengganti loop plan ikut memindahkan project_id semua task-nya.
  - Task jadi done → waiting_*, chase dikosongkan.
- `prefs` kunci baru (nilai string): `cicil.len`, `cicil.days` ("1,3,4,6"), `cicil.weekday_start`, `cicil.weekend_start` (menit).

## Endpoint baru
- `GET /v1/plans?include_done=`, `POST /v1/plans`, `PATCH /v1/plans/{id}`, `DELETE /v1/plans/{id}?tasks=keep|delete` (keep: task jadi task lepas di Loop)
  - POST menerima `milestones: [{id?, title, target?, estimate_min?}]` dan `first_task: {id?, title, start?, end?}|null`; satu transaksi; balasan `{plan, milestones, task, block}`.
- `POST /v1/plans/{id}/milestones`, `PATCH|DELETE /v1/milestones/{id}` (hapus: task-nya tetap di plan)
- `POST /v1/plans/{id}/notes`, `PATCH|DELETE /v1/notes/{id}`
- `POST /v1/blocks/bulk` `{blocks:[BlockIn...]}` ≤ 60, satu transaksi, balasan daftar blok (dipakai Cicil). Sesi cicil memakai satu task Kerja per milestone kalau tidak ada task yang dipilih.
- PATCH `done: bool` tersedia di plans dan milestones (mengatur done_at).

## Pondasi
### Idempoten
Semua POST menerima `id` dari klien. Id yang sudah ada di tabel itu → kembalikan baris yang ada dengan 200 (bukan 409), tidak membuat duplikat, juga kalau baris itu sudah dihapus.
DELETE baris yang sudah terhapus → 204. PATCH baris yang terhapus → 404.

### Urungkan dan Tempat sampah
- Semua DELETE menerima `?batch=<id klien>`; kalau kosong server membuat sendiri. Semua baris yang terhapus dalam satu operasi (anak-anaknya juga) memakai `del_batch` yang sama. Tautan yang diputus (mis. project_id jadi null) dicatat di tabel `trash_links` supaya bisa dikembalikan.
- `GET /v1/trash` → `[{batch, deleted_at, kind, title, detail, counts:{tasks,blocks,...}}]`, terbaru dulu, ≤ 30 hari. Baris hydration/sleep/focus/prefs yang dihapus sendiri tidak muncul.
- `POST /v1/trash/{batch}/restore` → `{restored:n}`; idempoten. Tautan hanya dikembalikan kalau kolomnya masih null dan tujuannya masih ada.
- Setelah 30 hari isi teksnya dikosongkan (baris tetap ada sebagai penanda hapus untuk sinkron). Dijalankan saat server mulai dan sekali sehari.

### Offline
- Klien menulis lokal dulu (optimistis), masuk antrean tersimpan, dikirim berurutan, lalu sync. Gagal jaringan/5xx/429 → berhenti, coba lagi. 4xx selain 401/408/429 **dengan JSON `detail` dari server** → operasi dibuang (tanpa `detail` = jawaban proxy/portal wifi: coba lagi; 422 karena Loop/Project/milestone induknya sudah terhapus: buang tautannya saja, kirim ulang), beri tahu pengguna, sync ulang. 401 → antrean disimpan sampai login lagi.
- Saat antrean tidak kosong, data sync jangan menimpa perubahan yang belum terkirim (terapkan ulang antrean di atas hasil sync).

### Dua perangkat mengubah hal yang sama
- PATCH menerima `?base_rev=<rev baris yang dilihat klien>`. Kalau rev server > base_rev dan ada kolom yang sama-sama berubah nilainya, versi server disimpan ke `conflicts` lalu PATCH tetap diterapkan (terakhir menang). Kolom otomatis (position, estimate dari blok) tidak dihitung.
- `GET /v1/conflicts` (30 hari), `POST /v1/conflicts/{id}/restore`. Tampil di Tempat sampah sebagai "Versi lain".

- `/v1/sync` mengembalikan `epoch`. Kalau berbeda dari yang tersimpan di klien (cadangan baru dipulihkan): kosongkan salinan lokal, ambil ulang `since=0`, antrean yang belum terkirim tetap dipertahankan. Server lama tidak mengirim `epoch`: abaikan. Belum punya epoch tersimpan: simpan saja.

### Cadangan
- `GET /v1/backup/status` membaca berkas JSON `PHONEREM_BACKUP_STATUS` (default: folder db + `/backup-status.json`):
  `{"last_local": ts|null, "last_offsite": ts|null, "last_restore_test": ts|null, "restore_ok": bool|null, "offsite_configured": bool, "error": text|null}` (detik unix). Tidak ada berkas → semua null/false.
- `POST /v1/backup/run` → menaruh berkas penanda `backup-request` di folder db (diproses systemd path unit); balasan 202.
- `GET /v1/export` → JSON semua data pengguna (tanpa users/tokens/oauth).
- Pemantauan server dilakukan HP (server mati tidak bisa melapor sendiri).

## Rumus
`desktop/ui/plan.js` = acuan; port Android `Plan.kt`, server `app/plan.py`; semuanya lolos `shared/plan_cases.json`. Cara memberi masukan:
- Task milik milestone: `tasks.milestone_id`. `created_ts` = created_at/1000. Tanggal/jam = waktu lokal perangkat (server: +07:00).
- `short_min` milestone = `suggest(unscheduled_min, from, target, prefs, busy).short_min`; hanya untuk milestone belum selesai yang punya target dan estimate_min.
- `from` = besok, atau sehari setelah sesi terakhir/target milestone sebelumnya yang belum selesai: pakai target milestone sebelumnya kalau ada.
- `earliest` (opsi mulai lebih awal) = maks(besok, sehari setelah sesi terakhir yang terjadwal di milestone sebelumnya).
- `busy` = semua blok lain (Loop mana pun) + di HP kalender luar. Jam tidur tidak perlu dihitung karena `day_end` 22.00.
- Kapasitas milestone berurutan: slot yang sudah diusulkan/terjadwal untuk milestone sebelumnya dianggap sibuk.

## Perilaku
- **Berikutnya apa?** muncul setelah task milik Project ditandai Selesai dan `Plan.next` jadi null dan project belum selesai. Usulan: task terbuka tanpa jadwal di milestone berjalan. Slot usulan dari `suggest`. Tidak pernah muncul untuk task lepas.
- Semua task milestone selesai → tanya sekali "Milestone selesai?".
- Milestone mundur → tawarkan menggeser milestone sesudahnya sejumlah hari yang sama; target Project tidak pernah berubah sendiri.
- **Menunggu**: tidak masuk telat/overdue, tidak dianggap jadwal basi, tidak muncul di prioritas. Sesi yang sudah terjadwal tidak berdering di HP maupun PC selama menunggu, dan berdering lagi begitu selesai menunggu. Default tagih `addWorkdays(today, 3)`. Di hari `chase` ≤ hari ini: Today, widget, Toki, notifikasi HP. **Sudah** → kosongkan waiting, kembali ke daftar kerja, tanya kapan dikerjakan. **Tagih** → salin pesan (bisa diedit), chase = +3 hari kerja, chase_count+1. **Nanti** = 3 jam (lokal). Pesan tidak pernah dikirim sendiri.
- **Cicil** tidak menyimpan apa pun sebelum ditekan. Setelah dipasang ada Urungkan (hapus semua sesi itu, satu batch).
- **Tinjauan mingguan**: kartu di Today mulai Minggu 18.00 sampai Senin malam, hanya project macet/cek; tidak ada → tidak muncul.
- Undo: toast 10 detik "Urungkan" setelah menghapus apa pun.
