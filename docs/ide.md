# Ide yang disimpan (belum dikerjakan)

## Catat dengan suara (24 Des 2026, ide Tegar): sedang dibuat, lihat suara.md
Masalah: malas menata task sendiri. Cukup bicara, mis. rekam 3 menit berisi 4 pekerjaan, lalu AI menyusun 4 task. **Tidak langsung dibuat**: semuanya ditampilkan dulu untuk dicek dan dikonfirmasi. Tidak perlu live. API AI-nya bebas dipilih (sudah punya DeepSeek).

Alur: rekam → teks → AI menyusun usulan → layar cek (ubah, buang, setujui) → disimpan, dengan satu Urungkan.

Usulan teknis:
- Dua langkah terpisah: suara ke teks (Whisper `small` di PC, sudah diuji: 1 menit suara butuh 19-39 detik; atau pengenal suara HP), lalu teks ke usulan task (API gaya OpenAI: alamat + model + kunci, jadi bisa DeepSeek atau lainnya).
- AI hanya mengusulkan lewat bentuk data tetap: task, Loop/Project, deadline, durasi, jenis, jadwal, menunggu. Tidak ada hapus. Yang tidak pasti ditandai, tidak ditebak.
- Kunci API disimpan di server, bukan di aplikasi. Yang dikirim ke AI hanya teks ucapan dan nama Loop/Project.
- Tombol rekam di HP paling berguna (widget/tile), PC menyusul.

## Transkrip meeting (24 Des 2026, diparkir)
Live per kalimat yang bisa dikoreksi, `small` untuk live, daftar istilah per Loop, Loop OnG "lokal saja", uji ambil caption Zoom/Teams. Mesin suara-ke-teksnya bisa dipakai bersama "Catat dengan suara".

## SFX dan nada dering sendiri (selesai, 25 Des 2026)
Lihat `docs/bunyi.md`.
