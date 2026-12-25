//! Dering dan alarm Pomodoro. Nada Timeloo (sounds/*.wav, dibuat branding/suara/buat.py) atau nada bawaan Windows, sesuai Settings.

/// Dering jadwal diam sendiri setelah ini bila belum ditanggapi.
pub const RING_SECONDS: u64 = 60;

#[derive(Clone, Copy, PartialEq, Debug)]
pub enum Tone {
    Ring,
    FocusDone,
    BreakDone,
}

/// Awalan 44 byte buatan ffmpeg: PCM 16-bit mono.
const HEAD: usize = 44;
const RATE: usize = 32_000;

fn pcm(t: Tone) -> &'static [u8] {
    let w: &[u8] = match t {
        Tone::Ring => include_bytes!("../sounds/dering.wav"),
        Tone::FocusDone => include_bytes!("../sounds/fokus-selesai.wav"),
        Tone::BreakDone => include_bytes!("../sounds/istirahat-selesai.wav"),
    };
    &w[HEAD..]
}

fn wav(pcm: &[u8], secs: f64, gain: impl Fn(f64) -> f64) -> Vec<u8> {
    let n = (secs * RATE as f64) as usize * 2;
    let mut out = Vec::with_capacity(HEAD + n);
    out.extend_from_slice(b"RIFF");
    out.extend_from_slice(&((n + 36) as u32).to_le_bytes());
    out.extend_from_slice(b"WAVEfmt ");
    out.extend_from_slice(&16u32.to_le_bytes());
    for v in [1u16, 1] {
        out.extend_from_slice(&v.to_le_bytes());
    }
    out.extend_from_slice(&(RATE as u32).to_le_bytes());
    out.extend_from_slice(&(RATE as u32 * 2).to_le_bytes());
    for v in [2u16, 16] {
        out.extend_from_slice(&v.to_le_bytes());
    }
    out.extend_from_slice(b"data");
    out.extend_from_slice(&(n as u32).to_le_bytes());
    for (i, s) in pcm.chunks_exact(2).cycle().take(n / 2).enumerate() {
        let v = i16::from_le_bytes([s[0], s[1]]) as f64 * gain(i as f64 / RATE as f64);
        out.extend_from_slice(&(v as i16).to_le_bytes());
    }
    out
}

/// Putaran penuh yang makin keras: mulai 35%, penuh setelah `rise` detik. Panjangnya dibulatkan ke putaran utuh.
fn swell(t: Tone) -> Vec<u8> {
    let p = pcm(t);
    let lap = p.len() as f64 / 2.0 / RATE as f64;
    let (least, rise) = if t == Tone::Ring { (RING_SECONDS as f64, 25.0) } else { (20.0, 8.0) };
    wav(p, (least / lap).ceil() * lap, |s| 0.35 + 0.65 * (s / rise).min(1.0))
}

/// Awalnya saja, untuk yang mematikan Alarm Pomodoro.
fn brief(t: Tone) -> Vec<u8> {
    const S: f64 = 2.4;
    wav(pcm(t), S, |s| 0.6 * ((S - s) / 0.7).clamp(0.0, 1.0))
}

#[cfg(windows)]
mod out {
    use super::Tone;
    use std::sync::OnceLock;
    #[link(name = "winmm")]
    extern "system" {
        fn PlaySoundW(psz: *const u16, hmod: *mut core::ffi::c_void, flags: u32) -> i32;
    }
    const SND_ASYNC: u32 = 0x0001;
    const SND_NODEFAULT: u32 = 0x0002;
    const SND_MEMORY: u32 = 0x0004;
    const SND_LOOP: u32 = 0x0008;
    const SND_FILENAME: u32 = 0x0002_0000;
    const SND_ALIAS: u32 = 0x0001_0000;

    /// SND_ASYNC membaca memorinya selama berbunyi, jadi harus hidup sepanjang aplikasi.
    fn mem(cell: &'static OnceLock<Vec<u8>>, make: impl FnOnce() -> Vec<u8>, flags: u32) -> bool {
        let w = cell.get_or_init(make);
        unsafe { PlaySoundW(w.as_ptr().cast(), std::ptr::null_mut(), SND_MEMORY | SND_ASYNC | SND_NODEFAULT | flags) != 0 }
    }
    fn system(files: &[&str], alias: &str, flags: u32) {
        let windir = std::env::var("WINDIR").unwrap_or_else(|_| "C:\\Windows".into());
        let file = files.iter().map(|f| format!("{windir}\\Media\\{f}")).find(|p| std::path::Path::new(p).exists());
        let (name, kind) = match &file {
            Some(p) => (p.as_str(), SND_FILENAME | SND_NODEFAULT),
            None => (alias, SND_ALIAS),
        };
        let w: Vec<u16> = name.encode_utf16().chain(Some(0)).collect();
        unsafe {
            PlaySoundW(w.as_ptr(), std::ptr::null_mut(), kind | SND_ASYNC | flags);
        }
    }
    pub fn start(t: Tone, own: bool) {
        static LOUD: [OnceLock<Vec<u8>>; 3] = [OnceLock::new(), OnceLock::new(), OnceLock::new()];
        if !(own && mem(&LOUD[t as usize], || super::swell(t), SND_LOOP)) {
            system(&["Ring05.wav", "Ring01.wav", "Alarm01.wav"], "SystemExclamation", SND_LOOP);
        }
    }
    pub fn chime(t: Tone, own: bool) {
        static SHORT: [OnceLock<Vec<u8>>; 3] = [OnceLock::new(), OnceLock::new(), OnceLock::new()];
        if !(own && mem(&SHORT[t as usize], || super::brief(t), 0)) {
            system(&["Windows Notify Calendar.wav", "Windows Notify System Generic.wav", "Alarm02.wav"], "SystemAsterisk", 0);
        }
    }
    pub fn stop() {
        unsafe {
            PlaySoundW(std::ptr::null(), std::ptr::null_mut(), 0);
        }
    }
}
#[cfg(not(windows))]
mod out {
    use super::Tone;
    pub fn start(t: Tone, _own: bool) {
        let _ = super::swell(t);
    }
    pub fn chime(t: Tone, _own: bool) {
        let _ = super::brief(t);
    }
    pub fn stop() {}
}
pub use out::{chime, start, stop};

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn nada_makin_keras_dan_utuh() {
        for (t, least) in [(Tone::Ring, RING_SECONDS), (Tone::FocusDone, 20), (Tone::BreakDone, 20)] {
            let w = swell(t);
            let num = |i: usize| u32::from_le_bytes(w[i..i + 4].try_into().unwrap()) as usize;
            assert_eq!((&w[..4], &w[8..16], &w[36..40]), (&b"RIFF"[..], &b"WAVEfmt "[..], &b"data"[..]));
            assert_eq!((num(4) + 8, num(24), num(40) + 44), (w.len(), 32_000, w.len()));
            let s: Vec<f64> = w[44..].chunks_exact(2).map(|b| i16::from_le_bytes([b[0], b[1]]) as f64).collect();
            assert!(s.len() >= least as usize * 32_000, "{t:?} lebih pendek dari lama deringnya");
            let rms = |a: &[f64]| (a.iter().map(|v| v * v).sum::<f64>() / a.len() as f64).sqrt();
            assert!(rms(&s[s.len() - 128_000..]) > 1.4 * rms(&s[..64_000]), "{t:?} tidak makin keras");
            assert!(brief(t).len() < 44 + 5 * 32_000);
        }
    }
}
