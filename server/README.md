# Server Timeloo (dulu: Pengingat Telepon)

API pusat untuk Android, aplikasi PC, dan (nanti) Claude lewat MCP.
FastAPI + SQLite, satu proses, ±60 MB RAM. Alamat: `https://api.tegariman.my.id`.

## Data
| Data | Isi |
|---|---|
| `projects` | nama, warna (`#RRGGBB`), urutan, arsip |
| `tasks` | judul, catatan, status `todo`/`doing`/`done`, deadline, estimasi menit, prioritas (1 tinggi · 2 sedang · 3 rendah · kosong), project |
| `subtasks` | checklist di dalam task: judul, selesai/belum, urutan |
| `blocks` | task (atau judul bebas) di jam tertentu + `ring_lead_min` → jadi pengingat telepon |

Hapus = *soft delete* (`deleted: true`) supaya perangkat lain ikut tahu lewat sinkronisasi.

## Endpoint
| Method | Path | Fungsi |
|---|---|---|
| GET | `/health` | cek hidup (tanpa login) |
| POST | `/v1/auth/login` | `{username, password, device}` → `{token}` |
| POST | `/v1/auth/logout` | keluarkan perangkat ini |
| GET/POST | `/v1/projects` | daftar / buat project |
| PATCH/DELETE | `/v1/projects/{id}` | ubah / hapus |
| GET/POST | `/v1/tasks` | filter `project_id`, `status`, `include_done` |
| PATCH/DELETE | `/v1/tasks/{id}` | ubah / hapus (blok miliknya ikut terhapus) |
| GET/POST | `/v1/tasks/{id}/subtasks` | daftar / tambah subtask (daftar task menyertakan `subtasks_done`/`subtasks_total`) |
| PATCH/DELETE | `/v1/subtasks/{id}` | centang / ubah / hapus subtask |
| GET | `/v1/blocks?from=&to=` | blok dalam rentang waktu (ISO 8601 + zona waktu) |
| POST/PATCH/DELETE | `/v1/blocks[/{id}]` | buat / ubah / hapus blok |
| GET | `/v1/today?date=&tz=+07:00` | blok hari itu + task deadline hari itu + yang terlambat |
| GET | `/v1/sync?since=<rev>` | semua perubahan sejak `rev` (untuk sinkron perangkat) |

Semua `/v1/*` (selain login) butuh header `Authorization: Bearer <token>`.
Dokumentasi interaktif: `https://api.tegariman.my.id/docs`.

## Pasang di VPS (Ubuntu 24.04)
1. Arahkan DNS: A record `api` → IP publik VPS. Buka port **80** dan **443** di firewall Lighthouse.
2. Beri VPS akses baca ke repo (deploy key, sekali saja):
   ```bash
   ssh-keygen -t ed25519 -f ~/.ssh/phonerem_deploy -N "" -C phonerem-vps
   cat ~/.ssh/phonerem_deploy.pub     # tempel di GitHub: repo → Settings → Deploy keys → Add (read-only)
   printf 'Host github-phonerem\n  HostName github.com\n  User git\n  IdentityFile ~/.ssh/phonerem_deploy\n' >> ~/.ssh/config
   git clone git@github-phonerem:IyanVukies/phonerem.git ~/phonerem
   ```
3. Pasang: `bash ~/phonerem/server/deploy/install.sh api.tegariman.my.id`
   (Kalau Caddy sudah dipakai situs lain, misalnya Digital TPS, Caddyfile-nya tidak ditimpa: domain API ditambah lewat `/etc/caddy/sites/phonerem.caddy`, dicek dengan `caddy validate`, dan dikembalikan otomatis kalau gagal.)
4. Buat akun: `cd ~/phonerem/server && PHONEREM_DB=/var/lib/phonerem/phonerem.db .venv/bin/python -m app.cli set-user tegar`
5. Tes: `curl https://api.tegariman.my.id/health`

Update berikutnya: `bash ~/phonerem/server/deploy/update.sh`.
Backup otomatis tiap 03.00 ke `/var/lib/phonerem/backups` (14 hari).

## Admin
```bash
cd ~/phonerem/server && export PHONEREM_DB=/var/lib/phonerem/phonerem.db
.venv/bin/python -m app.cli devices      # perangkat yang login
.venv/bin/python -m app.cli revoke-all   # keluarkan semua perangkat
```

## Pengembangan
```bash
python3 -m venv .venv && .venv/bin/pip install -r requirements-dev.txt
.venv/bin/python -m pytest -q
```

## Konektor Claude (MCP) — Tahap 3
- Endpoint: `https://api.tegariman.my.id/mcp` (Streamable HTTP), login OAuth 2.1 (DCR + PKCE) dengan akun Pengingat.
- Tambah di Claude: **Customize → Connectors → Add custom connector** → isi URL di atas → login.
- Tool baca: `hari_ini`, `daftar_project`, `daftar_task`, `detail_task`, `analisis_prioritas`, `rekap_minggu`.
- Tool tulis: `buat_task`, `ubah_task`, `tambah_subtask`, `centang_subtask`, `jadwalkan`, `geser_jadwal`. **Tidak ada tool hapus.**
- Prompt: `weekly_review`.
- Aturan prioritas: `app/priority.py`, padanan `desktop/ui/priority.js`; kasus tes bersama di `shared/priority_cases.json`.
- Cabut akses Claude: `sqlite3 data/phonerem.db "DELETE FROM oauth_tokens"`.
