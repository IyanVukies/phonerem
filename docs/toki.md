# Ngobrol dengan Toki (server 0.12, PC 0.17)

Satu giliran = satu permintaan `POST /v1/voice/chat` `{text, state}`. Balasannya:

`{say, ask, options[≤3], items[], new_loops[{id, name}], new_projects[{id, loop_id, name, target, milestones[]}], state}`

- **Tidak menulis apa pun.** Simpan dilakukan aplikasi lewat antrean biasa, jadi satu grup = satu Urungkan.
- `items` sama bentuknya dengan `/v1/voice/parse` dan selalu lengkap: menggantikan usulan sebelumnya. `project_id`/`plan_id` bisa `new:N1`/`new:Q1`; aplikasi menggantinya dengan id sungguhan.
- `state` dikirim balik apa adanya. Isinya giliran sebelumnya dan sidik daftar Loop/Project; kalau daftarnya berubah: 409, mulai lagi. Hanya peran user dan assistant yang diteruskan ke AI.
- AI tidak punya alat yang bisa ia panggil. Jadwal 14 hari dan task terbuka ditulis di perintahnya. Mengubah atau menghapus yang sudah tersimpan belum bisa.
- Paling banyak 2 pertanyaan per obrolan. Setelah itu pertanyaannya dibuang di server juga.

## Pengaturan (ikut sinkron)

| Kunci | Isi |
|---|---|
| `ai.rules` | Aturan bebas, ≤ 2000 huruf |
| `ai.loop.<id>` | Keterangan Loop, ≤ 300 huruf |
| `ai.read.<id>` | `1`/`0`. Kosong: tertutup kalau namanya mengandung ong, ft, fuel, migas, oil, gas |

Loop tertutup: judul task tidak dikirim, sesinya tampil sebagai "(sibuk)". Nama Loop dan Project tetap dikirim. `ai.rules` dan `ai.loop.*` juga dipakai `/v1/voice/parse`.

## PC

`toki.js` di jendela utama memegang obrolan; widget dan Toki hanya mengirim `daily-action` `voice:…` (`start`, `stop`, `cancel`, `type`, `say:<teks>`, `save`, `edit`, `undo`, `close`, `reset`, `go:<aksi>`, `hello`) dan menggambar kejadian `voice-mini`. Gambarnya sama di kedua tempat (`chat.js`, `chat.css`). `widget_tall` meninggikan jendela widget; Di sekitar Toki, balon (`talk.html`) dan kotak ketik (`ask.html`) adalah jendela sendiri yang diletakkan `place_room`: di atas Toki kalau muat, selain itu di bawah kotak ketik. Jendela Toki tidak pernah diubah. Balasan muncul huruf demi huruf (`typeOut`), waktunya dihitung dari `at` supaya balon dan mulut Toki serempak. Server lama (404): kembali ke Susun task dan Cek dulu.
