# Patch Notes — Timeloo

> Mulai 13 Des 2026 aplikasi **Pengingat** berganti nama menjadi **Timeloo**.

Satu sistem, tiga bagian yang saling sinkron:

| Bagian | Versi terbaru | Isi |
|---|---|---|
| 🖥️ **PC (Windows)** | **0.19.0** | Aplikasi Tauri: Projects, Calendar, Today, widget, Toki, Pomodoro |
| 📱 **HP (Android)** | **2.15** | Dering ala telepon, widget, Toki, Pomodoro, Ringkasan |
| ☁️ **Server** | **0.12.0** | API + sinkronisasi (`api.tegariman.my.id`), konektor Claude (MCP) |

Urutan: terbaru di atas. Semua tanggal 2026.

---

## 🖥️ PC (Windows)

### 0.19.0 — 25 Des · Suara sendiri
- **Nada dering Timeloo:** marimba untuk jadwal, fokus selesai, dan istirahat selesai. Mulai pelan, makin keras sampai dijawab. Nada Windows masih bisa dipilih di Settings › Notifications, ada tombol **Dengar**.
- **Toki bersuara saat membalas**, seperti kotak dialog visual novel. Klik balonnya untuk melewati.
- **Bunyi kecil:** mulai dan selesai merekam, tersimpan, gagal, dan naik level saat task terakhir hari ini selesai. Diam selama merekam, bisa dimatikan sendiri.

### 0.18.0 — 25 Des · Ikon sendiri dan Toki bicara
- **Emoji diganti ikon Timeloo:** tomat, pensil, lonceng, bendera, dan lainnya, satu keluarga dengan ikon di sidebar.
- **Toki bicara saat membalas:** mulutnya bergerak dan teksnya muncul huruf demi huruf, paling lama 1,8 detik. Klik balonnya untuk langsung lengkap.
- **Toki tidak lagi pindah atau berkedip saat diajak ngobrol.** Balon dan kotak ketiknya jendela sendiri. Kalau Toki ada di pinggir atas, balonnya muncul di bawah. Balon juga ikut saat Toki diseret.

### 0.17.0 — 25 Des · Ngobrol dengan Toki
- **Tombol mikrofon di widget dan Toki sekarang membuka obrolan.** Toki membalas dengan teks, menampilkan usulannya, dan bertanya kalau ada yang kurang jelas (paling banyak dua kali). Jawab dengan tombol, suara, atau ketikan.
- **Langsung di Tokinya:** arahkan kursor ke Toki, muncul tombol ketik dan mikrofon. Balasannya jadi balon di atas Toki, tanpa pindah ke widget. Esc untuk menutup.
- **Ralat sambil ngobrol:** "yang pertama malam jam 8 aja". Tidak ada yang tersimpan sebelum **Simpan**, dan satu Urungkan membatalkan semuanya.
- **Bisa membuat yang belum ada:** Loop dan Project (dengan milestone) diusulkan bersama task-nya.
- **Bisa ditanya soal jadwal:** "besok ngapain?"
- **Settings › Toki:** aturan buat AI dengan bahasa bebas, keterangan tiap Loop, dan saklar boleh dibaca AI atau tidak. Loop pekerjaan migas tertutup sampai dinyalakan.
- Widget meninggi selama mengobrol. Obrolan yang ditutup tanpa disimpan masih ada saat dibuka lagi.
- **Usulan sudah ada jamnya.** Kalau jamnya tidak disebut, Timeloo memilihkan dari waktu kosong. Di kartunya tertulis "Jamnya dipilihkan dari waktu kosongmu".
- **Memilih tanggal saja cukup:** jamnya terisi sendiri dan tetap bisa diganti.
- Layar Catat suara memberi tahu kalau suara masih diproses di PC karena Groq belum dipasang.

### 0.16.0 — 25 Des · Suara lebih teliti lewat Groq
- **Suara jadi teks lewat Groq** (Whisper large-v3), tanpa mengunduh apa pun di PC. Perlu server 0.12 dan `pasang-suara.sh`.
- **Cadangan otomatis:** kalau internet putus atau jatah habis, pengenal di PC yang dipakai (kalau sudah diunduh), dan layarnya memberi tahu.
- **Pilihan "PC ini"** di Settings › Catat suara, untuk ucapan yang tidak boleh keluar dari laptop.
- **Istilah yang sering disebut** di Settings: nama tempat, orang, dan singkatan dikirim sebagai petunjuk, bersama nama Loop dan Project.

### 0.15.0 — 24 Des · Catat suara dari widget dan Toki
- **Widget punya tombol Catat.** Sekali tekan langsung merekam: jam dan teksnya tampil di widget, dengan tombol Batal dan Selesai. Saat ada jadwal atau pertanyaan, tombolnya jadi ikon mikrofon.
- **Toki: klik kanan → Catat suara.** Klik Toki sekali untuk selesai.
- Setelah Selesai, jendela Timeloo terbuka di **Cek dulu**. Tidak ada yang tersimpan sebelum disetujui.
- Rekaman dari widget tetap jalan walau jendela utama tertutup. Kalau masih ada draf atau usulan yang belum disimpan, yang dibuka adalah draf itu.
- Menu klik kanan Toki dirapatkan supaya semua pilihannya muat, juga di ukuran 0,75×.

### 0.14.0 — 24 Des · Catat suara
- **Catat suara** di sidebar, atau Ctrl+Shift+M: bicara bebas sampai 10 menit, teksnya muncul bertahap dan bisa dibetulkan. Mengetik atau menempel teks juga bisa.
- **Susun task** membuat usulan, lalu **Cek dulu**: ubah, buang, atau hilangkan centangnya. Yang ditebak diberi tanda "Cek: …". Tidak ada yang tersimpan sebelum **Simpan N task**, dan satu Urungkan membatalkan semuanya.
- **Suara diproses di PC ini** (Whisper), tidak dikirim ke mana pun dan tidak ditulis ke disk. Pengenal suaranya diunduh sekali (190 MB) dan bisa dihapus di Settings.
- Teks dan usulan tetap ada kalau Timeloo tertutup, internet putus, atau AI gagal.
- Menyusun task perlu server 0.11 dengan AI yang sudah dipasang.

### 0.13.0 — 24 Des · Berulang, kapasitas, angka mingguan
- **Task berulang**: baris **Ulangi** di panel task. Harian, mingguan, atau bulanan, boleh dengan jam dan tanggal akhir. Yang terlewat tidak menumpuk.
  - Mengubah atau menghapus: pilih "Yang ini saja" atau semua berikutnya. Semua aturan ada di halaman Loop, "Berulang".
- **Kapasitas harian** (Settings, bawaan 6 jam): peringatan saat hari itu kepenuhan, dengan tombol pindah ke hari terdekat yang muat. Tidak pernah melarang. Cicil otomatis melewati hari penuh. Kalender menampilkan "5 / 6 jam".
- **Tinjauan mingguan** dibuka dengan angka: task selesai, jam fokus, dan pembagiannya per Loop.
- Perbaikan Cari: teks "+ Tambah" yang sedang diketik tidak hilang, Tab tetap di dalam dialog, link tanpa nama tampil alamatnya.
- Task berulang perlu server 0.10.

### 0.12.0 — 24 Des · Today dan fokus
- **Perlu perhatian** di Today: paling banyak 3 hal, tiap baris punya tombol aksi (Sudah, Tagih, Jadwalkan, Pilih langkah). Jenisnya digilir, jadi satu jenis tidak memenuhi semuanya. Sisanya di "Lihat lagi".
- **Penting, belum dijadwalkan**: task Tinggi, atau Normal yang sudah mendesak, yang belum punya sesi.
- **Pilih task saat fokus**: sesi Kerja yang sedang berjalan langsung dipakai. Selain itu bisa pilih task atau Fokus umum.
- **Cari dengan Ctrl+K**: Loop, Project, milestone, task, dan catatan. Jalan juga tanpa internet.
- Bagian "Terlambat" pindah ke Perlu perhatian.

### 0.12.0 — 25 Des · Pengenal suara Groq
- `POST /v1/voice/hear`: satu potongan suara jadi teks, lewat Groq atau API lain dengan format OpenAI. Suara tidak disimpan di server. Paling banyak 4 jam per hari.
- `POST /v1/voice/chat`: satu giliran ngobrol dengan Toki. Tidak menyimpan apa pun, percakapannya dipegang aplikasi.
- Aturan pribadi dan keterangan Loop juga dipakai saat Susun task di HP. Batas AI jadi 300 kali per hari.
- Usulan tanpa jam dipilihkan jamnya: tidak bentrok, dalam kapasitas harian, sebelum deadline. Berlaku juga untuk HP tanpa pembaruan aplikasi, di sana ditandai "Cek: waktu".
- `pasang-suara.sh`: memasang kuncinya, terpisah dari kunci penyusun task.
- Penyusun task membetulkan salah dengar yang jelas ("hari keinggu" jadi hari Minggu) dan menandainya untuk dicek.

### 0.11.0 — 24 Des · Manage Project
- **Loop**: pengelompokan di kiri (Lab, Tesis, OnG, Kuliah) sekarang bernama Loop. Isinya tidak berubah.
- **Project** (baru): pekerjaan panjang dengan target, milestone, dan **langkah berikutnya**. Tiga tab: Rencana, Papan, Catatan.
  - Selesai satu langkah, Timeloo bertanya **"Berikutnya apa?"** dan menawarkan jamnya.
  - **Status dihitung sendiri**: Aman, Perlu dicek, Macet (7 hari tanpa langkah berikutnya), Menunggu. Klik untuk melihat alasannya.
  - **Cicil**: bagi sisa jam milestone ke slot kosong. Kalau tidak muat, ada pilihan mulai lebih awal, sesi lebih panjang, atau mundurkan target.
  - **Menunggu**: catat siapa, apa, dan kapan ditagih. Toki dan Today mengingatkan, pesannya tinggal disalin.
  - **Tinjauan mingguan** hari Minggu, hanya untuk project yang butuh keputusan.
  - Catatan, keputusan (dengan alasan), dan link per project.
- **Offline**: semua perubahan tersimpan di laptop dulu dan dikirim saat tersambung. Yang belum terkirim diberi tanda.
- **Urungkan** 10 detik setelah menghapus, lalu **Tempat sampah** 30 hari. Kalau HP dan PC mengubah hal yang sama, versi yang tertimpa tetap bisa dipakai lagi.
- **Settings › Data dan cadangan**: status cadangan, uji pulih, cadangkan sekarang, unduh semua data.
- Perlu server 0.9. Dengan server lama, fitur baru ditahan sampai server diperbarui.

### 0.10.0 — 23 Des · Pengingat vs Kerja, jadwal basi, kelola project
- **Task punya jenis: 🔔 Pengingat atau 🎯 Kerja** (default Pengingat, termasuk semua task lama).
  - Alarm: tombol utamanya sekarang **Oke**. Tombol **🍅 Mulai fokus** hanya muncul untuk Kerja.
  - Selama acara Pengingat berlangsung, Toki santai (bukan mode juken) dan widget tidak menawarkan fokus.
- **Jadwal basi**: kalau sesi sudah lewat tapi task belum selesai, Toki, widget, dan Today bertanya **"sudah?"**.
  - **✓ Sudah** menandai selesai. **Geser** memindahkan jadwal, dengan tebakan awal hari deadline di jam yang sama. **Nanti** bertanya lagi 3 jam kemudian.
  - Pengingat: sesinya dipindah, dan deadline yang terlewati ikut mundur. Kerja: dibuat sesi baru, sesi lama tetap jadi riwayat.
- **Kelola project**: ganti nama dan warna, **Arsipkan** (bisa dikembalikan dari Arsip), atau **Hapus** dengan pilihan simpan atau hapus task-nya.
- Perbaikan: widget yang disembunyikan program lain sekarang benar-benar dimunculkan lagi.
- Perlu server 0.8.

### 0.9.3 — 23 Des · Widget selalu muncul saat start
- Perbaikan: Toki/widget kadang tidak muncul saat Windows mulai atau aplikasi dibuka.
  - **Sembunyikan** di Toki dulu tersimpan permanen, jadi start berikutnya ikut tersembunyi. Sekarang **Sembunyikan sementara**: muncul lagi saat Timeloo dibuka atau Windows mulai. Centang di tray juga sementara. Untuk mematikan permanen: Settings › Tampilkan di desktop.
  - **Autostart** hilang kalau versi lama di-uninstall saat update. Sekarang dipasang lagi otomatis saat Timeloo dibuka, kecuali memang dimatikan.
  - Widget dijaga terus selama aplikasi jalan: kalau hilang, gagal dimuat, atau berada di luar layar, dimunculkan lagi. Sebelumnya hanya dicoba 3 kali dalam 15 detik pertama.
- Update ini sekali menyalakan kembali widget dan autostart.
- Riwayat start dicatat di `%APPDATA%\id.tegariman.pengingat\start.log`.
- Setiap build sekarang dites dengan menyalakan aplikasi di Windows sungguhan.

### 0.9.2 — 17 Des · Toki istirahat ocha
- **Animasi baru saat istirahat Pomodoro**: Toki santai menyeruput ocha (teh hijau) dengan uap yang mengepul. Sebelumnya istirahat memakai animasi santai biasa.
- Kartu alarm "Fokus selesai" juga memakai Toki ocha.
- Api semangat di mode fokus dibuat lebih penuh, jadi tidak lagi terlihat seperti rambut.

### 0.9.1 — 17 Des · Toki mode juken
- **Animasi fokus Toki diganti gaya "juken"**: hachimaki putih dengan bulatan merah dan simpul yang berkibar, mata penuh tekad, pensil menulis di buku, dan **api semangat** yang berkobar di belakang. Animasinya sedikit lebih cepat. Bar sisa waktu tetap ada.

### 0.9.0 — 16 Des · Pomodoro dari widget + alarm
- **Mulai Pomodoro dari widget** dengan tombol **▶ Fokus 25**, tanpa membuka aplikasi.
  - Kalau ada sesi yang sedang berlangsung, fokus langsung untuk task itu. Kalau tidak, fokus umum.
- **Toki**: klik kanan › **Mulai fokus / Stop fokus**.
- **Alarm saat fokus (25 mnt) dan istirahat (5 mnt) selesai**:
  - Berdering, lalu diam sendiri setelah 20 detik.
  - Jendela kecil muncul di atas semua jendela dengan tombol **OK** · **Lewati** · **Stop**.
  - Alarm tidak memotong dering jadwal.
  - Bisa dimatikan di Settings › Notifications › Alarm Pomodoro. Kalau dimatikan, kembali ke bunyi pendek + notifikasi.

### 0.8.2 — 14 Des
- Sesi task yang sudah Selesai tidak lagi dihitung bentrok jadwal.

### 0.8.1 — 14 Des
- Perbaikan: sesi milik task yang sudah **Selesai** tidak lagi muncul di widget ("SEKARANG"/"BERIKUTNYA") maupun Toki, dan tidak berdering lagi.

### 0.8.0 — 14 Des · Hydration & Sleep (Patch 2)
- **Hydration** di Daily Life, dicatat per teguk:
  - Sekali klik **+1 teguk** langsung tercatat, tanpa dialog. Ada tombol **Urungkan**.
  - Baris menampilkan jumlah teguk, estimasi ml terhadap target, dan progress.
  - Panel detail berisi riwayat hari ini (teguk berdekatan digabung, bisa dihapus ✕) dan grafik 7 hari.
- **Sleep** di Daily Life, cukup tombol **Sleep** lalu **Wake**:
  - Baris menampilkan durasi tidur terakhir, atau "Sedang tidur" kalau sesi masih berjalan.
  - Panel detail: koreksi waktu **Tidur/Bangun aktual** (jam tombol ditekan tetap disimpan), "pakai waktu tombol", tambah sesi yang lupa dicatat, hapus sesi, dan grafik 7 malam.
  - Sesi yang melewati tengah malam didukung. Bangun sebelum tidur atau sesi lebih dari 24 jam ditolak.
- **Widget**: baris baru di bawah berisi jumlah teguk dengan bar mini, **+1**, ↶ urungkan, dan **Sleep/Wake**. Widget sedikit lebih tinggi.
- **Toki**: tidur selama sesi tidur berjalan. Klik kanan sekarang ada **+1 teguk** dan **Sleep/Wake**.
- **Settings › Daily Life**: atur "1 teguk ≈ … ml" dan target hidrasi harian. Keduanya ikut sinkron ke HP.
- Semua catatan tersimpan dulu di PC lalu dikirim ke server, jadi aman saat offline dan tidak dobel.

### 0.7.0 — 14 Des · Settings & Daily Life (Patch 1)
- **Daily Life** (menu baru di bawah Calendar): pusat kendali aktivitas harian. Patch ini baru berisi **Focus**:
  - Baris aktivitas menampilkan timer, task yang dikerjakan, progress, dan tombol Jeda/Lanjut · Lewati · Stop.
  - Panel detail di kanan berisi total 🍅 dan menit fokus hari ini, plus riwayatnya.
  - Hydration dan Sleep menyusul di Patch 2.
- **Settings** (di bawah sidebar): satu tempat untuk semua pengaturan.
  - General: autostart, ✕ ke tray atau keluar, batas WIP.
  - Toki & Widget: tampil/sembunyi, bentuk, **ukuran Toki**, kembalikan posisi.
  - Notifications: dering PC, peringatan bentrok jadwal.
  - Daily Life: durasi Pomodoro, termasuk "istirahat panjang tiap … 🍅".
  - About.
- **Ukuran Toki**: Small 75% · Normal · Large 150%. Gambar tetap tajam, Toki tetap di dalam layar, dan ukurannya tersimpan di PC ini.
- **Deteksi bentrok jadwal** di Calendar:
  - Sesi yang beririsan diberi tanda ⚠ dan ditaruh berdampingan.
  - Muncul peringatan saat membuat, menggeser, atau mengubah durasi sesi. Sesinya tetap disimpan dan tidak digeser otomatis.
  - Keterangan bentrok juga tampil di panel task dan Today.
  - Sesi yang selesai tepat saat sesi lain mulai tidak dihitung bentrok.
- **Pomodoro bisa dijeda** (Jeda/Lanjut), dari Daily Life, sidebar, maupun widget.
- **Toki langsung muncul saat Windows mulai** (autostart). Kalau desktop belum siap, Toki dicoba dimunculkan lagi.
- Logo di kiri atas sedikit lebih besar.

### 0.6.0 — 13 Des · Timeloo
- **Nama baru: Timeloo**, tampil di title bar, sidebar, login, tray, widget, dan jendela dering.
- **Logo baru**: logo lama di dalam tile putih bersudut membulat (radius 26%), plus tulisan **Timel∞** serif bold dengan "oo" diganti ∞.
- Ikon `.exe`, taskbar, dan tray memakai tile baru. Installer bertema Timeloo; file aplikasinya sekarang `timeloo.exe`.
- ⚠️ **Uninstall Pengingat dulu** sebelum memasang Timeloo, supaya tidak ada dua aplikasi dan dua autostart. Data tetap ada di server.

### 0.5.1 — 13 Des
- **Calendar 24 jam** (00.00–24.00) yang bisa di-scroll; sesi malam tidak lagi jatuh di luar grid.
- Saat dibuka, Calendar otomatis menggulir ke sekitar jam sekarang; posisi scroll diingat.
- **Nomor versi** tampil di bawah sidebar (`tegar · 20.18 · v0.5.1`).

### 0.5.0 — 13 Des · Pomodoro
- **Pomodoro** dengan default 25 menit fokus / 5 menit istirahat, dan istirahat panjang 15 menit tiap 4🍅. Semua durasi bisa diatur.
- Mulai dari: tombol **▶ Fokus** di panel task, kartu **🍅 Fokus** di sidebar (tanpa task), atau **🍅 Mulai fokus** di jendela dering.
- Timer berjalan di proses utama, jadi tetap tepat walau jendela disembunyikan ke tray.
- Pergantian fase berjalan otomatis, ditandai bunyi pendek dan notifikasi Windows. Bunyinya tidak memotong dering jadwal.
- Riwayat 🍅 tersimpan di server: chip `🍅 3` di kartu task, dan `🍅 3 · 75 mnt fokus` di panel task.
- Tampil juga di widget (hitung mundur + progress) dan Toki (mode fokus dengan bar).
- Antrean offline: catatan 🍅 dikirim otomatis begitu tersambung lagi.

### 0.4.0 — 13 Des · Toki
- **Toki**, maskot slime oranye pixel art. Widget bisa diperkecil (**▾**) jadi Toki, dan klik Toki mengembalikan widget.
- 7 kondisi mengikuti jadwal: santai, "!" 10 menit lagi, berdering, fokus (bar waktu), lewat deadline (poisoned), level up, tidur (Zzz).
- Hover memunculkan kotak dialog ala RPG. Klik kanan: Tampilkan widget · Buka Pengingat · Sembunyikan.
- Toki bisa digeser; posisi dan mode diingat setelah restart.
- Menu tray baru: **Kembalikan posisi widget**.

### 0.3.3 — 13 Des
- **Jendela tanpa bingkai Windows**, dengan title bar sendiri (minimize, maximize, tutup ke tray) yang menyatu dengan tampilan.
- **Installer bertema**: ikon baru, gambar samping Welcome/Finish, dan header bergaya Pengingat.
- Teks penjelasan permanen dihapus supaya tampilan lebih bersih.
- Perbaikan:
  - Panel Priority Analysis sekarang sama lebar di kedua tab.
  - Tidak ada lagi garis di atas saat panel task terbuka.
  - Logo sidebar sejajar title bar.
  - PC mengunduh ulang semua data saat server menambah kolom baru, supaya tidak menampilkan nilai yang tidak tersimpan.
  - Ikon `.exe` dipastikan memakai logo baru.

### 0.3.2 — 13 Des
- **Kalender dan dropdown custom**: Deadline dan tanggal sesi memakai kalender bergaya Pengingat; Project memakai dropdown dengan titik warna.
- Judul halaman dan panel dibuat semibold.
- Durasi task baru otomatis 60 menit.

### 0.3.1 — 13 Des
- **Logo resmi** di ikon PC, taskbar, tray, login, sidebar, widget, dan jendela dering (varian gelap).

### 0.3.0 — 13 Des · Ringkasan & prioritas
- Projects punya tampilan **Board / Ringkasan**.
- Isi Ringkasan:
  - Total, Belum, Sedang jalan, Selesai, dan progress per task.
  - Panel Lewat deadline dan Deadline 7 hari.
  - **Priority Analysis**: tab Impact–Complexity (+ Unclassified) dan Eisenhower otomatis (+ Belum ada deadline, dengan chip "Tetapkan deadline").
- **Kepentingan** (Tinggi/Normal/Rendah, menggantikan label "Prioritas") dan **Complexity** (Ringan/Sedang/Berat) di panel task.
- **WIP limit** di kolom Sedang jalan (`4/3`), hanya peringatan, dan batasnya bisa diubah.
- Semua aturan prioritas terpusat di `priority.js`.

### 0.2.2 — 13 Des
- Bagian Jadwal di panel task diberi status jelas (**✓ Terjadwal** / **Belum dijadwalkan**) dan kartu sesi.
- Durasi ↔ panjang blok di Calendar terhubung dua arah.

### 0.2.1 — 13 Des
- Sinkron otomatis saat pindah menu dan tiap 30 detik.
- Pengecekan dering tiap 2 detik.

### 0.2.0 — 13 Des · Tray, widget, dering
- Aplikasi jalan di **tray**; tombol ✕ hanya menyembunyikan jendela.
- **Autostart** saat Windows menyala.
- **Widget desktop**: jadwal berikutnya, hitung mundur, dan sisa jadwal hari ini.
- **Dering di PC**: jendela dering, suara, dan notifikasi Windows, dengan tombol Tutup / Tunda 5 menit / Buka.

### 0.1.2 — 13 Des
- Jadwal diketik (`dd/mm/yyyy` + `hh:mm`).
- Durasi diubah dengan menarik tepi blok di Calendar, per 30 menit.

### 0.1.1 — 13 Des
- Buat task langsung dari Calendar: **+ Task baru**, atau klik dua kali di jam kosong.

### 0.1.0 — 13 Des · Rilis pertama
- Login ke server, **Projects** (board drag antar kolom, subtask), **Calendar** (tarik task ke jam), **Today**.
- Installer Windows dibuat otomatis lewat GitHub Actions.

---

## 📱 HP (Android)

### 2.15 — 25 Des · Suara sendiri
- **Nada dering Timeloo:** marimba untuk jadwal dan ganti fase Pomodoro. Dering jadwal makin keras sampai dijawab. Nada bawaan HP masih bisa dipilih di Pengaturan.
- **Bunyi kecil:** mulai dan selesai merekam, tersimpan, gagal, dan naik level. Mengikuti mode senyap HP dan bisa dimatikan.

### 2.14 — 25 Des · Ikon sendiri
- Emoji di aplikasi diganti ikon Timeloo, sama dengan di PC.

### 2.13 — 24 Des · Mikrofon di widget
- **Tombol mikrofon di widget** kecil, sedang, tipis, besar, dan Toki lebar: membuka Catat suara dan langsung merekam.
- Kalau masih ada usulan yang belum disimpan, yang dibuka adalah usulan itu, bukan rekaman baru.
- Widget tipis: ikonnya tidak lagi menempel di tepi.

### 2.12 — 24 Des · Catat suara
- **Catat suara**: ikon mikrofon di Beranda, atau tekan lama ikon aplikasi. Bicara bebas sampai 10 menit, betulkan teksnya, lalu **Susun task**.
- **Cek dulu** sebelum disimpan: ubah, buang, atau hilangkan centangnya. Yang ditebak AI diberi tanda "Cek: …", bentrok dan kapasitas ikut diperingatkan. Satu Urungkan untuk semuanya.
- Teks tetap ada kalau internet putus atau AI gagal. Rekaman berhenti sendiri kalau alarm berbunyi.
- Suara diproses layanan suara HP, dan teksnya dikirim ke AI yang dipasang di server. Perlu server 0.11.
- Tombol Sinkron di Beranda diganti: ketuk tulisan "Sinkron" di bawah logo.

### 2.11 — 24 Des · Berulang, kapasitas, angka mingguan
- **Task berulang, kapasitas harian, angka mingguan**: sama dengan PC 0.13.0. Alarm pengulangan tetap berbunyi tanpa internet.
- Perbaikan: status project di Perlu perhatian selalu terbaru, dan alarm Pomodoro lama berhenti saat fokus baru dimulai.
- Task berulang perlu server 0.10.

### 2.10 — 24 Des · Today dan fokus
- **Perlu perhatian, Penting belum dijadwalkan, pilih task saat fokus, Cari**: sama dengan PC 0.12.0. Cari ada di ikon kaca pembesar.
- **Alarm Pomodoro seperti di PC**: berbunyi berulang sampai ditutup, paling lama 20 detik, dengan tombol Oke, Lewati, Stop. Tetap mengikuti mode senyap HP.

### 2.9 — 24 Des · Manage Project
- **Loop, Project, milestone, Berikutnya apa?, Menunggu, Cicil, Tinjauan mingguan, catatan**: sama dengan PC 0.11.0, di tab Task.
- Notifikasi **tagih** pagi hari sekitar jam 09.00.
- **Offline** penuh, **Urungkan** 10 detik, **Tempat sampah** 30 hari, dan versi lain kalau tabrakan dengan PC.
- **Alarm tetap berbunyi** walau login server habis. Sebelumnya ikut berhenti.
- Kabar di HP kalau server mati atau cadangan terlambat lebih dari 3 hari. Diperiksa sekitar tiap 15 menit.
- Perlu server 0.9.

### 2.8 — 23 Des · Pengingat vs Kerja, jadwal basi, kelola project
- **Jenis Pengingat / Kerja** di detail task. Layar dering task Kerja punya tombol **🍅 Mulai fokus**; Pengingat cukup **Oke** atau Tunda.
- **Jadwal basi**: begitu sesi selesai dan task belum ditandai, muncul notifikasi **"sudah?"** dengan tombol Sudah / Geser / Nanti, plus kartu di Hari ini.
- **Kelola project** di tab Task: pilih project, lalu Kelola… untuk ganti nama, warna, arsipkan, atau hapus.
- Perlu server 0.8.

### 2.7.4 — 17 Des · Toki istirahat ocha
- Saat istirahat Pomodoro, Toki di widget, kartu Fokus dan tab Hari ini menyeruput ocha.
- Gambar Toki fokus ikut diperbarui (api lebih penuh).

### 2.7.3 — 17 Des
- Gambar Toki fokus (widget, kartu Fokus, layar Fokus) memakai gaya "juken" yang baru.

### 2.7.2 — 14 Des
- Widget diperbarui setiap kali aplikasi dibuka, jadi tidak tertinggal setelah update atau sinkron.
- Di timeline Hari ini, sesi task yang sudah Selesai ditampilkan pudar dengan tanda "✓ selesai" dan tidak dihitung bentrok.

### 2.7.1 — 14 Des
- Perbaikan: Toki tidak lagi menampilkan "Sedang jalan" untuk sesi yang task-nya sudah Selesai. Dering untuk task Selesai memang sudah dilewati sejak sebelumnya.

### 2.7 — 14 Des · Daily Life (Patch 3)
- **Tab Daily** berisi tiga baris aktivitas dengan tombol langsung:
  - **Hydration**: +1 teguk, Urungkan.
  - **Sleep**: Sleep/Wake.
  - **Focus**: Pomodoro yang sama dengan layar Fokus.
- Ketuk baris untuk membuka detail:
  - Hydration: riwayat yang bisa dihapus, grafik 7 hari, serta atur ml/teguk dan target (ikut sinkron ke PC).
  - Sleep: koreksi jam tidur/bangun lewat pemilih jam, tambah sesi yang lupa dicatat, riwayat, grafik 7 malam.
- **Widget Daily 4×1**: jumlah teguk + progress, **+1**, ↶ urungkan, dan **Sleep/Wake**, tanpa membuka aplikasi.
- **Toki** tidur selama sesi tidur berjalan.
- **Tanda bentrok jadwal** (⚠ + nama sesi + menit) di timeline Hari ini.
- Data Daily Life sinkron dengan PC (server 0.7). Pencatatan aman saat offline, dan kalau Sleep ditekan di HP dan PC tetap jadi satu sesi.

### 2.6 — 13 Des · Timeloo
- **Nama aplikasi Timeloo** dan tulisan **Timel∞** di header Hari ini dan Pengaturan.
- Ikon di dalam aplikasi berupa tile putih bersudut membulat. Ikon launcher tetap mengikuti bentuk ikon HP.
- Bisa dipasang menimpa 2.5; data dan pengaturan tetap.

### 2.5 — 13 Des · Pomodoro, Ringkasan, Toki
- **Pomodoro di HP** (25/5, istirahat panjang 15 mnt tiap 4🍅, bisa diatur):
  - Mulai dari kartu **Fokus** di Hari ini, atau tombol **▶ Fokus** di detail task.
  - **Layar Fokus**: timer lingkaran, Toki, titik 🍅, dan tombol Lewati / Jeda / Stop.
  - Timer tetap jalan saat layar mati: notifikasi berjalan dengan hitung mundur dan tombol Jeda/Lewati/Stop, tampil juga di lock screen.
  - Bunyi singkat saat fase berganti.
  - Catatan 🍅 dikirim ke server (sama dengan PC) dan antre dulu kalau offline.
  - Pomodoro dipulihkan setelah HP restart.
- 🍅 tampil di daftar task (`🍅 3`) dan di detail task (`🍅 3 · 75 mnt fokus`).
- **Tab Ringkasan**:
  - Filter project, 4 angka (Total/Belum/Jalan/Selesai, dengan WIP `x/3`).
  - **Priority Analysis** (Eisenhower ⇄ Impact–Complexity), memakai aturan yang sama dengan PC.
  - Daftar "Deadline dekat". Ketuk task untuk membukanya.
- **Widget Toki** (2×2 indikator, 4×2 Toki + jadwal) dengan kondisi yang sama seperti di PC: santai, siap, berdering, fokus (hitung mundur), lewat deadline, level up, tidur.

### 2.4 — 13 Des
- **Logo resmi**: ikon adaptif, ikon bertema (Android 13+), dan ikon notifikasi.

### 2.3 — 13 Des
- Label **Kepentingan** (Rendah/Normal/Tinggi) dan pilihan **Complexity** di dialog task.

### 2.2 — 13 Des
- Sinkron otomatis tiap 20 detik selama aplikasi terbuka, dan saat pindah tab.
- Layar hanya digambar ulang kalau ada data baru, dan tidak saat sedang mengetik.

### 2.1 — 13 Des
- **Prioritas dan subtask** tampil di daftar task (⚑, ☑ 1/3) dan bisa diatur di dialog task.

### 2.0 — 13 Des · Tersambung ke server
- Tab **Hari ini** (timeline jadwal + Calendar) dan **Task** (project, quick add, status).
- Sesi dari server ikut berdering seperti telepon.

### 1.6 — 13 Des
- 4 ukuran widget home screen; font serif bawaan.

### 1.5 — 13 Des
- Widget 4×2 dan notifikasi lock screen (Live Update).

### 1.4 — 12 Des · Rilis pertama di repo
- Alarm bergaya telepon dari Google Calendar: layar penuh, nada dering, suara pembaca (bahasa Indonesia).
- Logo dan tampilan bergaya Claude.

---

## ☁️ Server

### 0.11.0 — 24 Des · Catat suara
- Menyusun usulan task dari teks ucapan lewat AI pilihan sendiri (bawaan DeepSeek). Dipasang sekali: `bash server/deploy/pasang-ai.sh`. Kuncinya hanya ada di server.
- Yang dikirim ke AI hanya teks ucapan, tanggal, dan nama Loop serta Project. Tidak ada yang disimpan sebelum disetujui di aplikasi.

### 0.10.0 — 24 Des
- **Task berulang**: pengulangan disiapkan dua minggu ke depan sebagai task biasa, jadi aplikasi versi lama pun ikut berdering.
- Cicil dan penjadwalan lewat Claude memperhitungkan kapasitas harian.
- Konektor Claude: membuat, mengubah, dan menjeda task berulang, serta angka mingguan. Tetap tanpa alat hapus.

### 0.9.0 — 24 Des
- **Perbaikan penting**: permintaan yang datang bersamaan bisa saling tertukar. Akibatnya HP atau PC kadang ter-logout sendiri atau gagal sinkron. Bug ini sudah ada sejak versi sebelumnya.
- Data baru: Project, milestone, catatan, status menunggu, tempat sampah, versi tertimpa. Database lama ditambah otomatis.
- **Cadangan harian** otomatis di VPS, **uji pulih** mingguan, dan salinan terenkripsi ke Google Drive (dipasang sekali dengan `setup-offsite.sh`).
- `update.sh`: mencadangkan dulu, lalu kembali ke versi sebelumnya sendiri kalau update gagal.
- Konektor Claude: membaca dan mengatur Loop, Project, milestone, menunggu, cicil, dan catatan. Tetap tidak ada alat hapus.

### 0.8.0 — 23 Des
- Kolom **`kind`** di task (`reminder` / `work`). Database lama ditambah otomatis, semua task lama jadi `reminder`.
- `DELETE /v1/projects/{id}?tasks=keep|delete`: simpan task-nya (default) atau ikut hapus.
- Konektor Claude: `jenis` bisa dibaca, diisi, dan diubah. Project arsip tidak muncul di daftar, tapi namanya tetap terbaca di riwayat.

### 0.7.0 — 14 Des · Daily Life
- **Tabel baru: `hydration`** (teguk + ml per catatan, supaya histori tidak berubah saat ml/teguk diganti).
  - `POST /v1/hydration` aman dikirim ulang, `DELETE` untuk urungkan.
- **Tabel baru: `sleep`**:
  - `POST /v1/sleep/start` dijaga **hanya satu sesi aktif**: kalau HP sudah menekan Sleep, PC mendapat sesi yang sama.
  - `POST /v1/sleep/{id}/wake` untuk mengakhiri sesi.
  - `PATCH` untuk koreksi waktu aktual, `POST /v1/sleep` untuk sesi manual, `DELETE` untuk menghapus.
- **Tabel baru: `prefs`** (ml per teguk, target harian), diatur lewat `PUT /v1/prefs/{key}`.
- Ketiganya ikut `/v1/sync`. Aplikasi HP lama tetap jalan normal.

### 0.6.1 — 13 Des
- Halaman login Claude (OAuth) dan konektor MCP memakai nama dan logo **Timeloo**.

### 0.6.0 — 13 Des
- Tabel **`focus`** untuk catatan 🍅, beserta endpoint `POST /v1/focus` (aman dikirim ulang) dan ikut sinkronisasi.
- Claude (MCP) menampilkan 🍅 per task dan total menit fokus di `rekap_minggu`.

### 0.5.0 — 13 Des · Konektor Claude (MCP)
- Server MCP di `/mcp`, dengan login **OAuth 2.1** (pendaftaran otomatis, PKCE) memakai halaman login Pengingat.
- Tool baca: `hari_ini`, `daftar_project`, `daftar_task`, `detail_task`, `analisis_prioritas`, `rekap_minggu`.
- Tool tulis: `buat_task`, `ubah_task`, `tambah_subtask`, `centang_subtask`, `jadwalkan`, `geser_jadwal`. **Tidak ada tool hapus.**
- Prompt **Weekly review**.
- Aturan prioritas Python identik dengan PC, dicek dengan kasus tes bersama (`shared/priority_cases.json`).

### 0.4.1 — 13 Des
- Durasi task baru default 60 menit.

### 0.4.0 — 13 Des
- Kolom **`complexity`**; kepentingan (`priority`) default Normal.

### 0.3.0 — 13 Des
- Durasi task ↔ panjang sesi terhubung dua arah.

### 0.2.1 — 13 Des
- CORS untuk aplikasi PC.

### 0.2.0 — 13 Des
- Prioritas dan subtask.

### 0.1.0 — 13 Des · Tahap 1
- FastAPI + SQLite: login per perangkat, project, task, sesi (blok jadwal), Today, sinkronisasi `rev`.
- Deploy: systemd, Caddy (HTTPS, tidak menimpa situs lain), dan backup harian.

---

## Rencana
- **Manage Project** (fitur besar): termasuk cicil otomatis, yaitu usulan sesi dari deadline dan total jam di slot kosong.
- **Insight**: ditunda. Goals tidak jadi dibuat.
- Belum diputuskan: memilih task saat mulai "Fokus umum", dan alarm Pomodoro di Android seperti di PC.
