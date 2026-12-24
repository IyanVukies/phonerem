//! Suara ke teks di PC ini: whisper.cpp (whisper-cli.exe bawaan installer) dan model yang diunduh sekali.
//! Tanpa Tauri, supaya CI menguji jalur yang sama persis (examples/suara.rs).
use serde::Serialize;
use sha2::{Digest, Sha256};
use std::{
    fs, io::{self, Read, Write}, path::{Path, PathBuf}, process::{Child, Command, Stdio},
    sync::{atomic::{AtomicU64, Ordering::SeqCst}, Arc, Mutex}, thread, time::{Duration, Instant},
};

const URL: &str = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-small-q5_1.bin";
const SHA: &str = "ae85e4a935d7a567bd102fe55afc16bb595bdb618e11b2fc7591bc08120411bb";
const SIZE: u64 = 190_085_487;
const FILE: &str = "ggml-small-q5_1.bin";
const RATE: usize = 16_000;
/// Whisper membaca 30 detik sekaligus; halaman memotong di 28 detik.
const MAX_SECONDS: usize = 30;
const TIMEOUT: Duration = Duration::from_secs(180);
/// Dibatalkan pengguna: bukan galat, tidak ditampilkan.
pub const CANCELED: &str = "batal";

pub struct Voice {
    dir: PathBuf,
    cli: PathBuf,
    url: String,
    sha: String,
    size: u64,
    /// Nomor pembatalan: pekerjaan yang dimulai sebelum nomornya naik harus berhenti.
    dl_stop: AtomicU64,
    run_stop: AtomicU64,
    /// Satu unduhan dan satu pengenalan sekaligus.
    dl: Mutex<()>,
    run: Mutex<()>,
    child: Mutex<Option<Child>>,
}

#[derive(Serialize, Debug)]
pub struct Status {
    /// whisper-cli ada di instalasi ini
    engine: bool,
    model: bool,
    /// byte yang sudah terunduh kalau belum selesai
    part: u64,
    size: u64,
}

impl Voice {
    pub fn new(dir: PathBuf, cli: PathBuf) -> Self {
        Voice { dir, cli, url: URL.into(), sha: SHA.into(), size: SIZE, dl_stop: AtomicU64::new(0), run_stop: AtomicU64::new(0), dl: Mutex::new(()), run: Mutex::new(()), child: Mutex::new(None) }
    }
    fn model(&self) -> PathBuf {
        self.dir.join(FILE)
    }
    fn part(&self) -> PathBuf {
        self.dir.join(format!("{FILE}.part"))
    }
    /// sha256 diperiksa saat mengunduh; setelah itu cukup ukurannya.
    fn ready(&self) -> bool {
        len(&self.model()) == self.size
    }
    pub fn status(&self) -> Status {
        Status { engine: self.cli.is_file(), model: self.ready(), part: len(&self.part()), size: self.size }
    }

    // -------------------------------------------------------------- model
    pub fn cancel_download(&self) {
        self.dl_stop.fetch_add(1, SeqCst);
    }
    /// Unduh, atau lanjutkan yang terputus. tick(byte, total); byte = total berarti sedang diperiksa.
    pub fn download(&self, mut tick: impl FnMut(u64, u64)) -> Result<(), String> {
        let ticket = self.dl_stop.load(SeqCst);
        let _one = self.dl.lock().unwrap_or_else(|e| e.into_inner());
        if self.ready() {
            return Ok(());
        }
        fs::create_dir_all(&self.dir).map_err(disk)?;
        if len(&self.part()) < self.size {
            self.fetch(ticket, &mut tick)?;
        }
        tick(self.size, self.size);
        if !self.checked(&self.part()).map_err(disk)? {
            let _ = fs::remove_file(self.part());
            return Err("Berkas yang terunduh rusak. Unduh lagi dari awal.".into());
        }
        fs::rename(self.part(), self.model()).map_err(disk)
    }
    fn fetch(&self, ticket: u64, tick: &mut impl FnMut(u64, u64)) -> Result<(), String> {
        const OFFLINE: &str = "Unduhan terputus. Cek internet, lalu lanjutkan.";
        let tls = native_tls::TlsConnector::new().map_err(|e| e.to_string())?;
        let agent = ureq::AgentBuilder::new().tls_connector(Arc::new(tls)).timeout_connect(Duration::from_secs(15)).timeout_read(Duration::from_secs(15)).build();
        let have = len(&self.part());
        let req = agent.get(&self.url);
        let res = match if have > 0 { req.set("Range", &format!("bytes={have}-")) } else { req }.call() {
            Ok(r) => r,
            Err(ureq::Error::Status(416, _)) => {
                let _ = fs::remove_file(self.part());
                return Err("Unduhan tidak bisa dilanjutkan. Coba lagi dari awal.".into());
            }
            Err(ureq::Error::Status(c, _)) => return Err(format!("Tempat unduhan menjawab {c}. Coba lagi nanti.")),
            Err(_) => return Err(OFFLINE.into()),
        };
        // 206 = dilanjutkan; jawaban lain berarti dikirim dari awal
        let mut got = if res.status() == 206 { have } else { 0 };
        let mut out = fs::OpenOptions::new().create(true).write(true).truncate(got == 0).append(got > 0).open(self.part()).map_err(disk)?;
        let (mut src, mut buf, mut last) = (res.into_reader(), vec![0u8; 128 * 1024], Instant::now());
        tick(got, self.size);
        loop {
            if self.dl_stop.load(SeqCst) != ticket {
                return Err(CANCELED.into());
            }
            let n = src.read(&mut buf).map_err(|_| OFFLINE.to_string())?;
            if n == 0 {
                break;
            }
            out.write_all(&buf[..n]).map_err(disk)?;
            got += n as u64;
            if got > self.size {
                break; // bukan berkas yang diharapkan: ditolak saat diperiksa
            }
            if last.elapsed() > Duration::from_millis(250) {
                last = Instant::now();
                tick(got, self.size);
            }
        }
        out.sync_all().map_err(disk)?;
        if got < self.size { Err(OFFLINE.into()) } else { Ok(()) }
    }
    fn checked(&self, p: &Path) -> io::Result<bool> {
        let (mut f, mut h, mut buf) = (fs::File::open(p)?, Sha256::new(), vec![0u8; 1 << 20]);
        loop {
            let n = f.read(&mut buf)?;
            if n == 0 {
                break;
            }
            h.update(&buf[..n]);
        }
        Ok(h.finalize().iter().map(|b| format!("{b:02x}")).collect::<String>() == self.sha)
    }
    pub fn remove(&self) -> Result<(), String> {
        self.cancel_download();
        self.cancel();
        let _dl = self.dl.lock().unwrap_or_else(|e| e.into_inner());
        let _run = self.run.lock().unwrap_or_else(|e| e.into_inner());
        for p in [self.model(), self.part()] {
            if p.exists() {
                fs::remove_file(p).map_err(|e| format!("Tidak bisa dihapus: {e}"))?;
            }
        }
        Ok(())
    }

    // -------------------------------------------------------------- pengenalan
    /// Hentikan yang sedang jalan dan yang masih mengantre.
    pub fn cancel(&self) {
        self.run_stop.fetch_add(1, SeqCst);
        if let Some(c) = self.child.lock().unwrap().as_mut() {
            let _ = c.kill();
        }
    }
    /// pcm: 16 kHz mono, 16-bit little endian. Dikirim lewat stdin, jadi rekaman tidak pernah ditulis ke disk.
    pub fn transcribe(&self, pcm: Vec<u8>) -> Result<String, String> {
        let ticket = self.run_stop.load(SeqCst);
        if pcm.len() < RATE / 5 || pcm.len() % 2 != 0 || pcm.len() > MAX_SECONDS * RATE * 2 {
            return Err("Potongan suara tidak valid.".into());
        }
        if !self.cli.is_file() {
            return Err("Pengenal suara tidak ada di instalasi ini. Pasang ulang Timeloo.".into());
        }
        let _one = self.run.lock().unwrap_or_else(|e| e.into_inner());
        if !self.ready() {
            return Err("Pengenal suara belum diunduh.".into());
        }
        let threads = (thread::available_parallelism().map(|n| n.get()).unwrap_or(2) / 2).clamp(1, 8);
        let mut cmd = Command::new(&self.cli);
        // cwd = folder model: nama berkasnya ASCII, jadi nama pengguna Windows dengan huruf lain tetap jalan
        // -of: tanpa ini "-f -" menulis hasilnya ke konsol, bukan stdout (tidak ada berkas yang dibuat tanpa -otxt)
        cmd.current_dir(&self.dir).args(["-m", FILE, "-f", "-", "-of", "x", "-l", "id", "-nt", "-np", "-sns", "-t", &threads.to_string(), "-ac", &audio_ctx(pcm.len() / 2).to_string()])
            .stdin(Stdio::piped()).stdout(Stdio::piped()).stderr(Stdio::null());
        quiet(&mut cmd);
        let mut child = cmd.spawn().map_err(|e| format!("Pengenal suara tidak bisa dijalankan: {e}"))?;
        leash(&child);
        let (mut stdin, mut stdout) = (child.stdin.take().unwrap(), child.stdout.take().unwrap());
        *self.child.lock().unwrap() = Some(child);
        thread::spawn(move || {
            let _ = stdin.write_all(&wav_header(pcm.len())).and_then(|_| stdin.write_all(&pcm));
        });
        let text = thread::spawn(move || {
            let mut b = Vec::new();
            let _ = stdout.read_to_end(&mut b);
            String::from_utf8_lossy(&b).split_whitespace().collect::<Vec<_>>().join(" ")
        });
        let (began, mut late) = (Instant::now(), false);
        let code = loop {
            {
                let mut slot = self.child.lock().unwrap();
                let c = slot.as_mut().unwrap();
                if let Some(st) = c.try_wait().map_err(|e| e.to_string())? {
                    *slot = None;
                    break st.code();
                }
                late = late || began.elapsed() > TIMEOUT;
                if late || self.run_stop.load(SeqCst) != ticket {
                    let _ = c.kill();
                }
            }
            thread::sleep(Duration::from_millis(40));
        };
        let text = text.join().unwrap_or_default();
        if self.run_stop.load(SeqCst) != ticket {
            return Err(CANCELED.into());
        }
        if late {
            return Err("Suara terlalu lama diproses. PC mungkin sedang sibuk.".into());
        }
        match code {
            Some(0) => Ok(text),
            // 3 = model tidak bisa dibuka
            Some(3) if !self.checked(&self.model()).unwrap_or(false) => {
                let _ = fs::remove_file(self.model());
                Err("Berkas pengenal suara rusak. Unduh lagi.".into())
            }
            c => Err(format!("Pengenal suara gagal (kode {}).", c.unwrap_or(-1))),
        }
    }
}

fn len(p: &Path) -> u64 {
    fs::metadata(p).map(|m| m.len()).unwrap_or(0)
}
fn disk(e: io::Error) -> String {
    if e.kind() == io::ErrorKind::StorageFull { "Disk penuh. Sisakan 200 MB, lalu lanjutkan.".into() } else { format!("Berkas tidak bisa disimpan: {e}") }
}
/// Bagian yang dibaca Whisper disamakan dengan panjang suaranya (50 per detik + cadangan): jauh lebih cepat
/// daripada selalu 30 detik, dan di klip FLEURS id_id salah katanya sama.
fn audio_ctx(samples: usize) -> usize {
    (samples * 50 / RATE + 128).clamp(768, 1500)
}
fn wav_header(bytes: usize) -> Vec<u8> {
    let (n, r) = (bytes as u32, RATE as u32);
    let mut h = Vec::with_capacity(44);
    h.extend(b"RIFF");
    h.extend((36 + n).to_le_bytes());
    h.extend(b"WAVEfmt ");
    h.extend(16u32.to_le_bytes());
    h.extend([1, 0, 1, 0]); // PCM, mono
    h.extend(r.to_le_bytes());
    h.extend((r * 2).to_le_bytes());
    h.extend([2, 0, 16, 0]);
    h.extend(b"data");
    h.extend(n.to_le_bytes());
    h
}

/// Tanpa jendela konsol dan prioritas di bawah normal, supaya dering dan jendela lain tidak tersendat.
#[cfg(windows)]
fn quiet(cmd: &mut Command) {
    use std::os::windows::process::CommandExt;
    cmd.creation_flags(0x0800_0000 | 0x0000_4000); // CREATE_NO_WINDOW | BELOW_NORMAL_PRIORITY_CLASS
}
#[cfg(not(windows))]
fn quiet(_: &mut Command) {}

/// Proses anak ikut mati saat Timeloo keluar, macet, atau diperbarui installer (job object).
#[cfg(windows)]
fn leash(child: &Child) {
    use std::{ffi::c_void, os::windows::io::AsRawHandle, sync::OnceLock};
    #[repr(C)]
    #[derive(Default)]
    struct Limits { user: [i64; 2], flags: u32, set: [usize; 2], active: u32, affinity: usize, priority: u32, sched: u32, io: [u64; 6], mem: [usize; 4] }
    #[link(name = "kernel32")]
    extern "system" {
        fn CreateJobObjectW(sec: *const c_void, name: *const u16) -> *mut c_void;
        fn SetInformationJobObject(job: *mut c_void, class: i32, info: *const c_void, len: u32) -> i32;
        fn AssignProcessToJobObject(job: *mut c_void, process: *mut c_void) -> i32;
    }
    static JOB: OnceLock<usize> = OnceLock::new();
    unsafe {
        let job = *JOB.get_or_init(|| {
            let j = CreateJobObjectW(std::ptr::null(), std::ptr::null());
            let l = Limits { flags: 0x2000, ..Default::default() }; // KILL_ON_JOB_CLOSE
            SetInformationJobObject(j, 9, &l as *const _ as *const c_void, std::mem::size_of::<Limits>() as u32);
            j as usize
        });
        AssignProcessToJobObject(job as *mut c_void, child.as_raw_handle() as *mut c_void);
    }
}
#[cfg(not(windows))]
fn leash(_: &Child) {}

#[cfg(test)]
mod tests {
    use super::*;
    use std::net::TcpListener;

    fn temp(name: &str) -> PathBuf {
        let d = std::env::temp_dir().join(format!("timeloo-suara-{name}-{}", std::process::id()));
        let _ = fs::remove_dir_all(&d);
        d
    }
    /// Server HTTP kecil: tiap jawaban (status, isi yang dikirim, panjang yang dijanjikan); mencatat header Range.
    fn serve(answers: Vec<(&'static str, Vec<u8>, usize)>) -> (String, Arc<Mutex<Vec<String>>>) {
        let l = TcpListener::bind("127.0.0.1:0").unwrap();
        let (url, seen) = (format!("http://{}/m", l.local_addr().unwrap()), Arc::new(Mutex::new(vec![])));
        let log = seen.clone();
        thread::spawn(move || {
            for (st, body, promised) in answers {
                let (mut s, _) = l.accept().unwrap();
                let (mut req, mut b) = (Vec::new(), [0u8; 1]);
                while !req.ends_with(b"\r\n\r\n") && s.read(&mut b).unwrap_or(0) == 1 {
                    req.push(b[0]);
                }
                let r = String::from_utf8_lossy(&req).lines().find(|x| x.to_lowercase().starts_with("range")).unwrap_or("").to_lowercase();
                log.lock().unwrap().push(r);
                let _ = write!(s, "HTTP/1.1 {st}\r\nContent-Length: {promised}\r\nConnection: close\r\n\r\n").and_then(|_| s.write_all(&body));
            }
        });
        (url, seen)
    }
    fn voice(name: &str, url: String, body: &[u8]) -> Voice {
        let mut v = Voice::new(temp(name), PathBuf::from("tidak-ada"));
        (v.url, v.size, v.sha) = (url, body.len() as u64, Sha256::digest(body).iter().map(|b| format!("{b:02x}")).collect());
        v
    }

    #[test]
    fn unduhan_dilanjutkan_dan_diperiksa() {
        let body: Vec<u8> = (0..300_000u32).map(|i| (i % 251) as u8).collect();
        let (url, seen) = serve(vec![("200 OK", body[..100_000].to_vec(), body.len()), ("206 Partial Content", body[100_000..].to_vec(), 200_000)]);
        let v = voice("lanjut", url, &body);
        assert!(v.download(|_, _| {}).unwrap_err().contains("terputus"));
        assert!(!v.status().model && v.status().part == 100_000, "{:?}", v.status());
        let mut last = 0;
        v.download(|n, _| last = n).unwrap();
        assert!(v.status().model && v.status().part == 0 && last == 300_000);
        assert_eq!(*seen.lock().unwrap(), ["", "range: bytes=100000-"]);
        v.download(|_, _| panic!("sudah ada, tidak diunduh lagi")).unwrap();
        v.remove().unwrap();
        assert!(!v.status().model);
    }
    #[test]
    fn server_tanpa_range_mulai_dari_awal() {
        let body = vec![7u8; 50_000];
        let (url, _) = serve(vec![("200 OK", body[..20_000].to_vec(), 50_000), ("200 OK", body.clone(), 50_000)]);
        let v = voice("awal", url, &body);
        assert!(v.download(|_, _| {}).is_err());
        v.download(|_, _| {}).unwrap();
        assert!(v.status().model);
    }
    #[test]
    fn berkas_salah_ditolak() {
        let (url, _) = serve(vec![("200 OK", vec![1; 1000], 1000), ("404 Not Found", vec![], 0), ("200 OK", vec![2; 5000], 5000)]);
        let v = voice("salah", url, &[2u8; 1000]);
        assert!(v.download(|_, _| {}).unwrap_err().contains("rusak"));
        assert!(!v.status().model && v.status().part == 0);
        assert!(v.download(|_, _| {}).unwrap_err().contains("404"));
        assert!(v.download(|_, _| {}).unwrap_err().contains("rusak")); // lebih panjang dari seharusnya
        assert!(v.download(|_, _| {}).unwrap_err().contains("terputus")); // tidak ada server lagi
    }
    #[test]
    fn unduhan_dibatalkan() {
        let body = vec![3u8; 400_000];
        let (url, _) = serve(vec![("200 OK", body.clone(), 400_000)]);
        let v = voice("batal", url, &body);
        assert_eq!(v.download(|_, _| v.cancel_download()).unwrap_err(), CANCELED);
        assert!(!v.status().model);
    }
    #[test]
    fn potongan_suara_diperiksa() {
        let v = voice("pcm", String::new(), &[1]);
        assert!(v.transcribe(vec![0; 10]).unwrap_err().contains("tidak valid"));
        assert!(v.transcribe(vec![0; 40 * RATE * 2]).unwrap_err().contains("tidak valid"));
        assert!(v.transcribe(vec![0; RATE * 2]).unwrap_err().contains("Pasang ulang"));
        assert_eq!((audio_ctx(RATE), audio_ctx(20 * RATE), audio_ctx(28 * RATE)), (768, 1128, 1500));
        assert_eq!(wav_header(100).len(), 44);
    }
    /// Suara asli dengan program dan model asli: SUARA_CLI, SUARA_DIR (tempat model), SUARA_KLIP (folder .wav 16 kHz mono 16-bit + .txt).
    #[test]
    fn suara_asli() {
        let (Ok(cli), Ok(dir), Ok(clips)) = (std::env::var("SUARA_CLI"), std::env::var("SUARA_DIR"), std::env::var("SUARA_KLIP")) else {
            println!("dilewati: SUARA_CLI belum diisi");
            return;
        };
        let v = Voice::new(dir.into(), cli.into());
        let t = Instant::now();
        v.download(|_, _| {}).unwrap();
        println!("model siap {:.1} dtk", t.elapsed().as_secs_f32());
        let words = |s: &str| s.to_lowercase().split(|c: char| !c.is_alphanumeric()).filter(|w| !w.is_empty()).map(String::from).collect::<Vec<_>>();
        let (mut wrong, mut total, mut audio, mut spent) = (0, 0, 0.0, 0.0);
        let mut files: Vec<_> = fs::read_dir(clips).unwrap().map(|e| e.unwrap().path()).filter(|p| p.extension().is_some_and(|x| x == "wav")).collect();
        files.sort();
        assert!(!files.is_empty());
        for f in &files {
            let pcm = fs::read(f).unwrap()[44..].to_vec();
            let (secs, t) = (pcm.len() as f32 / 32_000.0, Instant::now());
            let got = v.transcribe(pcm).unwrap();
            let took = t.elapsed().as_secs_f32();
            let (a, b) = (words(&fs::read_to_string(f.with_extension("txt")).unwrap()), words(&got));
            let mut row: Vec<usize> = (0..=b.len()).collect();
            for (i, x) in a.iter().enumerate() {
                let mut diag = row[0];
                row[0] = i + 1;
                for (j, y) in b.iter().enumerate() {
                    let c = (row[j + 1] + 1).min(row[j] + 1).min(diag + (x != y) as usize);
                    diag = std::mem::replace(&mut row[j + 1], c);
                }
            }
            (wrong, total, audio, spent) = (wrong + row[b.len()], total + a.len(), audio + secs, spent + took);
            println!("{secs:.1} dtk suara, {took:.1} dtk proses, salah {}/{}: {got}", row[b.len()], a.len());
        }
        println!("TOTAL {audio:.0} dtk suara, {spent:.1} dtk proses, salah kata {:.0}%", 100.0 * wrong as f32 / total as f32);
        assert!(wrong * 10 <= total * 3, "terlalu banyak salah kata");
        // dibatalkan di tengah jalan: segera berhenti, dan yang berikutnya tetap jalan
        let pcm = fs::read(&files[0]).unwrap()[44..].to_vec();
        thread::scope(|s| {
            let job = s.spawn(|| v.transcribe(pcm.clone()));
            thread::sleep(Duration::from_millis(400));
            let t = Instant::now();
            v.cancel();
            assert_eq!(job.join().unwrap().unwrap_err(), CANCELED);
            assert!(t.elapsed() < Duration::from_secs(3));
        });
        assert!(!v.transcribe(pcm).unwrap().is_empty());
    }
}
