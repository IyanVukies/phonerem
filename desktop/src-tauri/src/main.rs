// Timeloo untuk Windows: jendela utama, ikon tray, widget desktop, dan dering jadwal.
#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod voice;

use serde::{Deserialize, Serialize};
use std::{collections::{HashMap, HashSet}, fs, path::PathBuf, sync::Mutex, thread, time::Duration};
use tauri::{
    menu::{CheckMenuItem, Menu, MenuItem, PredefinedMenuItem},
    tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent},
    AppHandle, Emitter, Manager, WebviewUrl, WebviewWindowBuilder, WindowEvent, Wry,
};
use tauri_plugin_autostart::{MacosLauncher, ManagerExt};
use tauri_plugin_notification::NotificationExt;
use tauri_plugin_window_state::StateFlags;

const SNOOZE_MS: i64 = 5 * 60_000;
const GRACE_MS: i64 = 2 * 60_000;
const RING_SECONDS: u64 = 60;

#[derive(Clone, Serialize, Deserialize, Debug)]
struct Alarm {
    key: String,
    title: String,
    subtitle: String,
    start_ms: i64,
    end_ms: i64,
    ring_at_ms: i64,
    #[serde(default)]
    task_id: Option<String>,
    /// "reminder" (acara) | "work" (duduk mengerjakan; jendela dering menawarkan fokus)
    #[serde(default)]
    kind: String,
}

// ------------------------------------------------------------------ Pomodoro
#[derive(Clone, Serialize, Deserialize, Debug)]
#[serde(default)]
struct PomoConfig {
    focus_min: u32,
    break_min: u32,
    long_min: u32,
    every: u32, // istirahat panjang tiap N 🍅
}
impl Default for PomoConfig {
    fn default() -> Self {
        PomoConfig { focus_min: 25, break_min: 5, long_min: 15, every: 4 }
    }
}

#[derive(Clone, Serialize, Debug, Default)]
struct PomoState {
    active: bool,
    phase: String, // focus | break | long
    task_id: Option<String>,
    title: String,
    started_ms: i64,
    ends_ms: i64,
    done: u32, // 🍅 selesai dalam rangkaian ini
    config: PomoConfig,
    /// Sisa waktu saat dijeda (ms); 0 = sedang berjalan
    paused_left_ms: i64,
}

/// Satu 🍅 selesai, menunggu dikirim ke server oleh jendela utama.
#[derive(Clone, Serialize, Deserialize, Debug)]
struct FocusLog {
    id: String,
    task_id: Option<String>,
    start_ts: i64,
    end_ts: i64,
    minutes: u32,
}

#[derive(Clone, Serialize, Deserialize)]
#[serde(default)]
struct Settings {
    ring: bool,
    widget: bool,
    /// Widget sedang diperkecil jadi Toki (maskot slime)
    pet: bool,
    pomo: PomoConfig,
    first_run_done: bool,
    /// Tombol ✕ jendela utama hanya menyembunyikan ke tray (false = keluar aplikasi)
    close_to_tray: bool,
    /// Ukuran Toki relatif terhadap 120 px: 0.75 / 1.0 / 1.5 (lokal per perangkat)
    toki_scale: f64,
    /// Alarm (bunyi + jendela kecil) saat fokus atau istirahat Pomodoro selesai
    pomo_alarm: bool,
    /// Pengguna ingin Timeloo jalan saat Windows mulai. Disimpan sendiri karena installer menghapus
    /// entri autostart di registry saat versi lama di-uninstall; dipulihkan di repair_autostart().
    autostart: bool,
    /// Versi arti pengaturan widget/autostart (lihat setup): <1 = "widget" pernah dimatikan oleh Sembunyikan
    surface_v: u32,
}
impl Default for Settings {
    fn default() -> Self {
        Settings { ring: true, widget: true, pet: false, pomo: PomoConfig::default(), first_run_done: false, close_to_tray: true, toki_scale: 1.0, pomo_alarm: true, autostart: true, surface_v: 0 }
    }
}

const WIDGET_W: f64 = 300.0;
const WIDGET_H: f64 = 276.0; // + baris Daily Life (teguk & tidur)
const WIDGET_TALL: f64 = 470.0; // selama mengobrol dengan Toki
const PET_W: f64 = 210.0;
const PET_H: f64 = 240.0; // 40 px di bawah Toki untuk pil ketik/rekam
const TALK_W: f64 = 330.0; // balon dan kotak ketik selama mengobrol
const ASK_H: f64 = 46.0;

/// Ukuran jendela Toki untuk skala tertentu: sprite 120 px × skala, ditambah ruang untuk kotak dialog.
fn pet_size(scale: f64) -> (f64, f64) {
    let cell = 120.0 * scale;
    (PET_W.max(cell + 60.0), cell + PET_H - 120.0)
}
fn toki_scale(app: &AppHandle) -> f64 {
    let k = app.state::<AppState>().settings.lock().unwrap().toki_scale;
    if [0.75, 1.0, 1.5].iter().any(|v| (v - k).abs() < 1e-6) { k } else { 1.0 }
}

#[derive(Default)]
struct AppState {
    alarms: Mutex<Vec<Alarm>>,
    snoozes: Mutex<Vec<Alarm>>,
    fired: Mutex<HashSet<String>>,
    current: Mutex<Option<Alarm>>,
    pomo: Mutex<PomoState>,
    pomo_logs: Mutex<Vec<FocusLog>>,
    settings: Mutex<Settings>,
    /// Alarm Pomodoro yang sedang tampil (judul, isi, fase baru) + nomor urut untuk auto-diam
    pomo_alert: Mutex<Option<PomoAlert>>,
    /// Disembunyikan sementara (menu Toki / tray): berlaku sampai aplikasi dibuka lagi, tidak disimpan ke disk
    hidden: Mutex<bool>,
    /// Denyut halaman widget/Toki, untuk mengenali jendela transparan yang gagal dimuat
    pulse: Mutex<HashMap<String, Pulse>>,
}

#[derive(Default, Clone, Copy)]
struct Pulse {
    /// detik sejak denyut terakhir (dihitung dari putaran penjaga, jadi aman terhadap laptop sleep)
    quiet: u64,
    ever: bool,
    rebuilt: u32,
}

#[derive(Clone, Serialize)]
struct PomoAlert {
    seq: u64,
    title: String,
    body: String,
    /// fase yang baru dimulai: "break" | "long" | "focus"
    phase: String,
}

struct TrayItems {
    widget: CheckMenuItem<Wry>,
    ring: CheckMenuItem<Wry>,
    autostart: CheckMenuItem<Wry>,
}

fn now_ms() -> i64 {
    std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_millis() as i64).unwrap_or(0)
}

// ------------------------------------------------------------------ pengaturan di disk
fn settings_path(app: &AppHandle) -> Option<PathBuf> {
    app.path().app_config_dir().ok().map(|d| d.join("settings.json"))
}
fn load_settings(app: &AppHandle) -> Settings {
    settings_path(app).and_then(|p| fs::read_to_string(p).ok()).and_then(|s| serde_json::from_str(&s).ok()).unwrap_or_default()
}
fn save_settings(app: &AppHandle) {
    let s = app.state::<AppState>().settings.lock().unwrap().clone();
    if let Some(p) = settings_path(app) {
        if let Some(dir) = p.parent() {
            let _ = fs::create_dir_all(dir);
        }
        let _ = fs::write(p, serde_json::to_string_pretty(&s).unwrap_or_default());
    }
}

/// Catatan start & pemulihan widget: %APPDATA%\id.tegariman.pengingat\start.log (waktu WIB).
fn log_start(app: &AppHandle, msg: &str) {
    use std::io::Write;
    let Ok(dir) = app.path().app_config_dir() else { return };
    let _ = fs::create_dir_all(&dir);
    let p = dir.join("start.log");
    if fs::metadata(&p).map(|m| m.len() > 64_000).unwrap_or(false) {
        let _ = fs::rename(&p, dir.join("start.old.log"));
    }
    let t = now_ms() / 1000 + 7 * 3600;
    let (z, sec) = (t.div_euclid(86400) + 719_468, t.rem_euclid(86400));
    let era = z.div_euclid(146_097);
    let doe = z.rem_euclid(146_097);
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let (d, m) = (doy - (153 * mp + 2) / 5 + 1, if mp < 10 { mp + 3 } else { mp - 9 });
    let y = yoe + era * 400 + if m <= 2 { 1 } else { 0 };
    if let Ok(mut f) = fs::OpenOptions::new().create(true).append(true).open(p) {
        let _ = writeln!(f, "{y}-{m:02}-{d:02} {:02}:{:02}:{:02} {msg}", sec / 3600, sec / 60 % 60, sec % 60);
    }
}

// ------------------------------------------------------------------ suara dering (file bawaan Windows)
#[cfg(windows)]
mod sound {
    #[link(name = "winmm")]
    extern "system" {
        fn PlaySoundW(psz: *const u16, hmod: *mut core::ffi::c_void, flags: u32) -> i32;
    }
    const SND_ASYNC: u32 = 0x0001;
    const SND_NODEFAULT: u32 = 0x0002;
    const SND_LOOP: u32 = 0x0008;
    const SND_FILENAME: u32 = 0x0002_0000;
    const SND_ALIAS: u32 = 0x0001_0000;

    pub fn start() {
        let windir = std::env::var("WINDIR").unwrap_or_else(|_| "C:\\Windows".into());
        let file = ["Ring05.wav", "Ring01.wav", "Alarm01.wav"]
            .iter()
            .map(|f| format!("{}\\Media\\{}", windir, f))
            .find(|p| std::path::Path::new(p).exists());
        unsafe {
            match file {
                Some(p) => {
                    let w: Vec<u16> = p.encode_utf16().chain(Some(0)).collect();
                    PlaySoundW(w.as_ptr(), std::ptr::null_mut(), SND_FILENAME | SND_ASYNC | SND_LOOP | SND_NODEFAULT);
                }
                None => {
                    let w: Vec<u16> = "SystemExclamation".encode_utf16().chain(Some(0)).collect();
                    PlaySoundW(w.as_ptr(), std::ptr::null_mut(), SND_ALIAS | SND_ASYNC | SND_LOOP);
                }
            }
        }
    }
    pub fn stop() {
        unsafe {
            PlaySoundW(std::ptr::null(), std::ptr::null_mut(), 0);
        }
    }

    /// Bunyi pendek sekali (pergantian fokus/istirahat), bukan dering telepon.
    pub fn chime() {
        let windir = std::env::var("WINDIR").unwrap_or_else(|_| "C:\\Windows".into());
        let file = ["Windows Notify Calendar.wav", "Windows Notify System Generic.wav", "Alarm02.wav"]
            .iter()
            .map(|f| format!("{}\\Media\\{}", windir, f))
            .find(|p| std::path::Path::new(p).exists());
        unsafe {
            match file {
                Some(p) => {
                    let w: Vec<u16> = p.encode_utf16().chain(Some(0)).collect();
                    PlaySoundW(w.as_ptr(), std::ptr::null_mut(), SND_FILENAME | SND_ASYNC | SND_NODEFAULT);
                }
                None => {
                    let w: Vec<u16> = "SystemAsterisk".encode_utf16().chain(Some(0)).collect();
                    PlaySoundW(w.as_ptr(), std::ptr::null_mut(), SND_ALIAS | SND_ASYNC);
                }
            }
        }
    }
}
#[cfg(not(windows))]
mod sound {
    pub fn start() {}
    pub fn stop() {}
    pub fn chime() {}
}

// ------------------------------------------------------------------ jendela
// ------------------------------------------------------------------ link & ekspor
/// Hanya alamat web tanpa spasi/karakter kontrol. Berkas, folder, dan skema lain tidak pernah dijalankan.
fn is_web_url(url: &str) -> bool {
    let l = url.to_ascii_lowercase();
    let host = l.strip_prefix("https://").or_else(|| l.strip_prefix("http://"));
    host.is_some_and(|r| r.starts_with(|c: char| c.is_alphanumeric() || c == '[')) && url.len() <= 2000
        && !url.chars().any(|c| c.is_whitespace() || c.is_control() || c == '"')
}

/// Buka link di browser bawaan.
#[tauri::command]
fn open_link(url: String) -> Result<(), String> {
    if !is_web_url(&url) {
        return Err("Link ini tidak bisa dibuka.".into());
    }
    #[cfg(windows)]
    {
        #[link(name = "shell32")]
        extern "system" {
            fn ShellExecuteW(hwnd: *mut core::ffi::c_void, op: *const u16, file: *const u16, args: *const u16, dir: *const u16, show: i32) -> isize;
        }
        let w = |s: &str| s.encode_utf16().chain(Some(0)).collect::<Vec<u16>>();
        let (op, file) = (w("open"), w(&url));
        let r = unsafe { ShellExecuteW(std::ptr::null_mut(), op.as_ptr(), file.as_ptr(), std::ptr::null(), std::ptr::null(), 1) };
        if r <= 32 {
            return Err("Browser tidak bisa dibuka.".into());
        }
    }
    Ok(())
}

/// Simpan ekspor data ke folder Downloads; nama berkas ditentukan di sini, tidak menimpa yang lama.
#[tauri::command]
async fn save_export(app: AppHandle, text: String) -> Result<String, String> {
    let dir = app.path().download_dir().map_err(|e| e.to_string())?;
    let path = dir.join(format!("timeloo-data-{}.json", now_ms() / 1000));
    fs::write(&path, text).map_err(|e| format!("Gagal menyimpan: {e}"))?;
    Ok(path.display().to_string())
}

fn show_main(app: &AppHandle) {
    if let Some(w) = app.get_webview_window("main") {
        let _ = w.unminimize();
        let _ = w.show();
        let _ = w.set_focus();
    }
}

fn place_widget_default(app: &AppHandle, w: &tauri::WebviewWindow) {
    if let Ok(Some(m)) = w.primary_monitor() {
        let scale = m.scale_factor();
        let size = m.size().to_logical::<f64>(scale);
        let _ = w.set_position(tauri::LogicalPosition::new(size.width - 340.0, 80.0));
    }
    let _ = app;
}

fn widget_window(app: &AppHandle) -> Option<tauri::WebviewWindow> {
    if let Some(w) = app.get_webview_window("widget") {
        return Some(w);
    }
    let fresh = !app.path().app_config_dir().map(|d| d.join(".window-state.json").exists()).unwrap_or(false);
    let w = WebviewWindowBuilder::new(app, "widget", WebviewUrl::App("widget.html".into()))
        .title("Timeloo · Widget")
        .inner_size(WIDGET_W, WIDGET_H)
        .resizable(false)
        .decorations(false)
        .transparent(true)
        .shadow(false)
        .skip_taskbar(true)
        .always_on_top(true)
        .focused(false)
        .visible(false)
        .build()
        .map_err(|e| log_start(app, &format!("widget gagal dibuat: {e}")))
        .ok()?;
    // ukuran lama dari window-state (236 px) diganti: widget kini lebih tinggi
    let _ = w.set_size(tauri::LogicalSize::new(WIDGET_W, WIDGET_H));
    if fresh {
        place_widget_default(app, &w);
    }
    Some(w)
}

fn pet_window(app: &AppHandle) -> Option<tauri::WebviewWindow> {
    if let Some(w) = app.get_webview_window("pet") {
        return Some(w);
    }
    let (pw, ph) = pet_size(toki_scale(app));
    let w = WebviewWindowBuilder::new(app, "pet", WebviewUrl::App("pet.html".into()))
        .title("Toki")
        .inner_size(pw, ph)
        .resizable(false)
        .decorations(false)
        .transparent(true)
        .shadow(false)
        .skip_taskbar(true)
        .always_on_top(true)
        .focused(false)
        .visible(false)
        .build()
        .map_err(|e| log_start(app, &format!("Toki gagal dibuat: {e}")))
        .ok()?;
    // ukuran lama dari window-state diganti: versi baru butuh ruang untuk pil di bawah Toki
    let _ = w.set_size(tauri::LogicalSize::new(pw, ph));
    Some(w)
}

/// Tampilkan / matikan widget secara permanen (Settings, atau menyalakan lagi dari tray).
fn set_widget(app: &AppHandle, on: bool) {
    app.state::<AppState>().settings.lock().unwrap().widget = on;
    *app.state::<AppState>().hidden.lock().unwrap() = false;
    save_settings(app);
    apply_surface(app);
}

/// Sembunyikan sementara: muncul lagi saat Timeloo dibuka atau Windows mulai berikutnya.
fn hide_for_now(app: &AppHandle) {
    *app.state::<AppState>().hidden.lock().unwrap() = true;
    apply_surface(app);
}

/// (seharusnya tampil?, label jendelanya)
fn wanted_surface(app: &AppHandle) -> (bool, &'static str) {
    let st = app.state::<AppState>();
    let hidden = *st.hidden.lock().unwrap();
    let s = st.settings.lock().unwrap();
    (s.widget && !hidden, if s.pet { "pet" } else { "widget" })
}

/// Samakan jendela widget/Toki dan centang tray dengan keadaan yang seharusnya.
fn apply_surface(app: &AppHandle) {
    let (on, show) = wanted_surface(app);
    if let Some(t) = app.try_state::<TrayItems>() {
        let _ = t.widget.set_checked(on);
    }
    if let Some(w) = app.get_webview_window(if show == "pet" { "widget" } else { "pet" }) {
        let _ = w.hide();
    }
    if on {
        if let Some(w) = if show == "pet" { pet_window(app) } else { widget_window(app) } {
            let _ = w.show();
            rescue_offscreen(app, &w);
        }
    } else if let Some(w) = app.get_webview_window(show) {
        let _ = w.hide();
    }
    place_room(app); // pindah ke widget atau disembunyikan: balonnya ikut hilang
}

/// Pindah widget ↔ Toki di tempat yang sama (tepi kanan atas sejajar).
fn switch_pet(app: &AppHandle, to_pet: bool) {
    let pw = pet_size(toki_scale(app)).0;
    let (from, dx) = if to_pet { ("widget", WIDGET_W - pw) } else { ("pet", pw - WIDGET_W) };
    let anchor = app.get_webview_window(from).and_then(|w| {
        let sf = w.scale_factor().unwrap_or(1.0);
        w.outer_position().ok().map(|p| (p.x as f64 + dx * sf, p.y as f64))
    });
    app.state::<AppState>().settings.lock().unwrap().pet = to_pet;
    let target = if to_pet { pet_window(app) } else { widget_window(app) };
    if let (Some(w), Some((x, y))) = (target.as_ref(), anchor) {
        let _ = w.set_position(tauri::PhysicalPosition::new(x as i32, y as i32));
    }
    set_widget(app, true);
}

fn reset_widget_position(app: &AppHandle) {
    for label in ["widget", "pet"] {
        if let Some(w) = app.get_webview_window(label) {
            if let Ok(Some(m)) = w.primary_monitor() {
                let size = m.size().to_logical::<f64>(m.scale_factor());
                let width = if label == "pet" { pet_size(toki_scale(app)).0 } else { WIDGET_W };
                let _ = w.set_position(tauri::LogicalPosition::new(size.width - width - 40.0, 80.0));
            }
        }
    }
    set_widget(app, true);
}

/// Pastikan widget/Toki berada di dalam layar (mis. setelah ganti monitor atau ukuran Toki).
fn keep_on_screen(w: &tauri::WebviewWindow) {
    let (Ok(pos), Ok(size)) = (w.outer_position(), w.outer_size()) else { return };
    let mon = w.current_monitor().ok().flatten().or_else(|| w.primary_monitor().ok().flatten());
    let Some(m) = mon else { return };
    let (mp, ms) = (m.position(), m.size());
    let max_x = mp.x + ms.width as i32 - size.width as i32;
    let max_y = mp.y + ms.height as i32 - size.height as i32;
    let x = pos.x.clamp(mp.x, max_x.max(mp.x));
    let y = pos.y.clamp(mp.y, max_y.max(mp.y));
    if x != pos.x || y != pos.y {
        let _ = w.set_position(tauri::PhysicalPosition::new(x, y));
    }
}

/// Ubah ukuran Toki: jendela diperbesar/diperkecil dengan sudut kanan-bawah tetap, lalu dijaga di dalam layar.
fn apply_toki_scale(app: &AppHandle, scale: f64) {
    app.state::<AppState>().settings.lock().unwrap().toki_scale = scale;
    save_settings(app);
    if let Some(w) = app.get_webview_window("pet") {
        let (nw, nh) = pet_size(scale);
        let sf = w.scale_factor().unwrap_or(1.0);
        if let (Ok(pos), Ok(size)) = (w.outer_position(), w.outer_size()) {
            let right = pos.x + size.width as i32;
            let bottom = pos.y + size.height as i32;
            let _ = w.set_size(tauri::LogicalSize::new(nw, nh));
            let _ = w.set_position(tauri::PhysicalPosition::new(right - (nw * sf) as i32, bottom - (nh * sf) as i32));
        }
        keep_on_screen(&w);
        let _ = w.emit("toki-scale", scale);
    }
}

/// Kalau titik tengah jendela tidak berada di monitor mana pun (monitor dicabut, resolusi berubah), tarik kembali.
fn rescue_offscreen(app: &AppHandle, w: &tauri::WebviewWindow) {
    let (Ok(pos), Ok(size), Ok(mons)) = (w.outer_position(), w.outer_size(), w.available_monitors()) else { return };
    let (cx, cy) = (pos.x + size.width as i32 / 2, pos.y + size.height as i32 / 2);
    let seen = mons.iter().any(|m| {
        let (p, s) = (m.position(), m.size());
        cx >= p.x && cx < p.x + s.width as i32 && cy >= p.y && cy < p.y + s.height as i32
    });
    if mons.is_empty() || seen {
        return;
    }
    log_start(app, &format!("{} di luar layar ({}, {}), ditarik kembali", w.label(), pos.x, pos.y));
    keep_on_screen(w);
}

/// Penjaga widget/Toki: tiap 2 detik selama menit pertama, lalu tiap 15 detik. Menggantikan percobaan
/// terbatas saat boot, supaya start yang lambat atau WebView yang gagal tetap berakhir dengan widget tampil.
fn guard_surface(app: AppHandle) {
    thread::spawn(move || {
        let mut n: u32 = 0;
        loop {
            let dt = if n < 30 { 2 } else { 15 };
            thread::sleep(Duration::from_secs(dt));
            n = n.saturating_add(1);
            let h = app.clone();
            let _ = app.run_on_main_thread(move || guard_tick(&h, n, dt));
        }
    });
}

fn guard_tick(app: &AppHandle, n: u32, dt: u64) {
    let (on, label) = wanted_surface(app);
    if !on {
        return;
    }
    let Some(w) = app.get_webview_window(label) else {
        log_start(app, &format!("{label} belum ada, dibuat lagi"));
        apply_surface(app);
        return;
    };
    if w.is_minimized().unwrap_or(false) {
        let _ = w.unminimize();
    }
    if !w.is_visible().unwrap_or(true) {
        log_start(app, &format!("{label} tidak tampil, ditampilkan lagi"));
        // kalau disembunyikan pihak lain, tao masih mengira jendelanya tampil dan show() saja diabaikan
        let _ = w.hide();
        let _ = w.show();
    }
    rescue_offscreen(app, &w);
    if n == 5 || n == 20 {
        // Explorer yang baru selesai dimuat bisa menaruh jendela lain di atas; pasang ulang "selalu di atas"
        let _ = w.set_always_on_top(false);
        let _ = w.set_always_on_top(true);
        log_start(app, &format!("cek start: {label} tampil={}", w.is_visible().unwrap_or(false)));
    }
    // Jendela ada tapi halamannya tidak pernah hidup = transparan, tidak terlihat. Buat ulang.
    let dead = {
        let st = app.state::<AppState>();
        let mut all = st.pulse.lock().unwrap();
        let p = all.entry(label.to_string()).or_default();
        p.quiet += dt;
        let dead = p.quiet > if p.ever { 180 } else { 30 } && p.rebuilt < 5;
        if dead {
            *p = Pulse { quiet: 0, ever: false, rebuilt: p.rebuilt + 1 };
        }
        dead
    };
    if dead {
        log_start(app, &format!("halaman {label} tidak merespons, dibuat ulang"));
        let _ = w.destroy();
    }
}

/// Dipanggil halaman widget/Toki secara berkala sebagai tanda halamannya hidup.
#[tauri::command]
fn surface_alive(app: AppHandle, window: tauri::WebviewWindow) {
    let first = app.state::<AppState>().pulse.lock().unwrap()
        .insert(window.label().to_string(), Pulse { quiet: 0, ever: true, rebuilt: 0 })
        .map(|p| !p.ever)
        .unwrap_or(true);
    if first {
        log_start(&app, &format!("halaman {} siap", window.label()));
    }
}

/// Entri autostart di registry mengarah ke .exe ini?
#[cfg(windows)]
fn autostart_registered(app: &AppHandle) -> bool {
    let exe = std::env::current_exe().map(|p| p.display().to_string().to_lowercase()).unwrap_or_default();
    // dijalankan sebagai admin, plugin menulis ke HKLM; biasanya HKCU
    [windows_registry::CURRENT_USER, windows_registry::LOCAL_MACHINE].iter().any(|root| {
        root.open(r"Software\Microsoft\Windows\CurrentVersion\Run")
            .and_then(|k| k.get_string(&app.package_info().name))
            .map(|v| v.to_lowercase().contains(&exe))
            .unwrap_or(false)
    })
}
#[cfg(not(windows))]
fn autostart_registered(app: &AppHandle) -> bool {
    app.autolaunch().is_enabled().unwrap_or(false)
}

/// Uninstall versi lama ikut menghapus autostart; pasang lagi kalau pengguna memang menginginkannya.
/// Entri yang masih ada tapi dimatikan lewat Task Manager tidak disentuh.
fn repair_autostart(app: &AppHandle) {
    if !app.state::<AppState>().settings.lock().unwrap().autostart || autostart_registered(app) {
        return;
    }
    match app.autolaunch().enable() {
        Ok(_) => log_start(app, "autostart hilang, dipasang lagi"),
        Err(e) => log_start(app, &format!("autostart gagal dipasang: {e}")),
    }
}

fn set_autostart(app: &AppHandle, on: bool) {
    let al = app.autolaunch();
    let _ = if on { al.enable() } else { al.disable() };
    app.state::<AppState>().settings.lock().unwrap().autostart = on;
    save_settings(app);
    if let Some(t) = app.try_state::<TrayItems>() {
        let _ = t.autostart.set_checked(al.is_enabled().unwrap_or(on));
    }
}

fn open_ring_window(app: &AppHandle, a: &Alarm) {
    if let Some(w) = app.get_webview_window("ring") {
        let _ = w.emit("ring", a);
        let _ = w.show();
        let _ = w.unminimize();
        let _ = w.set_focus();
        return;
    }
    let _ = WebviewWindowBuilder::new(app, "ring", WebviewUrl::App("ring.html".into()))
        .title("Timeloo · Jadwal")
        .inner_size(440.0, 300.0)
        .resizable(false)
        .decorations(false)
        .always_on_top(true)
        .center()
        .focused(true)
        .build();
}

fn fire(app: &AppHandle, a: Alarm) {
    let st = app.state::<AppState>();
    *st.current.lock().unwrap() = Some(a.clone());
    let _ = app.notification().builder().title(&a.title).body(&a.subtitle).show();
    sound::start();
    let handle = app.clone();
    let a2 = a.clone();
    let _ = app.run_on_main_thread(move || open_ring_window(&handle, &a2));
    // berhenti bunyi sendiri setelah 60 detik bila belum ditanggapi
    let handle = app.clone();
    let key = a.key.clone();
    thread::spawn(move || {
        thread::sleep(Duration::from_secs(RING_SECONDS));
        let cur = handle.state::<AppState>().current.lock().unwrap().as_ref().map(|c| c.key.clone());
        if cur.as_deref() == Some(key.as_str()) {
            sound::stop();
        }
    });
}

fn alarm_loop(app: AppHandle) {
    loop {
        thread::sleep(Duration::from_secs(2));
        let st = app.state::<AppState>();
        let pomo_due = {
            let p = st.pomo.lock().unwrap();
            p.active && p.paused_left_ms == 0 && now_ms() >= p.ends_ms
        };
        if pomo_due {
            pomo_advance(&app, true);
        }
        if !st.settings.lock().unwrap().ring {
            continue;
        }
        let now = now_ms();
        let due = {
            let fired = st.fired.lock().unwrap();
            let alarms = st.alarms.lock().unwrap();
            let snoozes = st.snoozes.lock().unwrap();
            alarms
                .iter()
                .chain(snoozes.iter())
                .filter(|a| !fired.contains(&a.key))
                .filter(|a| a.ring_at_ms <= now && now < a.start_ms.max(a.ring_at_ms + GRACE_MS))
                .min_by_key(|a| a.ring_at_ms)
                .cloned()
        };
        if let Some(a) = due {
            st.fired.lock().unwrap().insert(a.key.clone());
            st.snoozes.lock().unwrap().retain(|s| s.key != a.key);
            fire(&app, a);
        }
    }
}

// ------------------------------------------------------------------ Pomodoro: mesin keadaan
fn pomo_emit(app: &AppHandle) {
    let st = app.state::<AppState>();
    let mut p = st.pomo.lock().unwrap().clone();
    p.config = st.settings.lock().unwrap().pomo.clone();
    let _ = app.emit("pomo", p);
}

/// Lanjut ke fase berikutnya. `completed=false` berarti dilewati (fokus yang dilewati tidak dicatat).
fn pomo_advance(app: &AppHandle, completed: bool) {
    let st = app.state::<AppState>();
    let cfg = st.settings.lock().unwrap().pomo.clone();
    let now = now_ms();
    let (title, body, new_phase) = {
        let mut p = st.pomo.lock().unwrap();
        if !p.active {
            return;
        }
        p.paused_left_ms = 0;
        let name = if p.title.is_empty() { "Fokus umum".to_string() } else { p.title.clone() };
        if p.phase == "focus" {
            if completed {
                p.done += 1;
                st.pomo_logs.lock().unwrap().push(FocusLog {
                    id: format!("pc{}", now),
                    task_id: p.task_id.clone(),
                    start_ts: p.started_ms / 1000,
                    end_ts: now / 1000,
                    minutes: ((now - p.started_ms) / 60_000).max(1) as u32,
                });
            }
            let long = p.done > 0 && cfg.every > 0 && p.done % cfg.every == 0 && completed;
            let m = if long { cfg.long_min } else { cfg.break_min };
            p.phase = if long { "long".into() } else { "break".into() };
            p.started_ms = now;
            p.ends_ms = now + m as i64 * 60_000;
            ("Fokus selesai".to_string(), format!("{} · istirahat {} menit dimulai", name, m), p.phase.clone())
        } else {
            p.phase = "focus".into();
            p.started_ms = now;
            p.ends_ms = now + cfg.focus_min as i64 * 60_000;
            ("Istirahat selesai".to_string(), format!("Lanjut fokus: {} ({} menit)", name, cfg.focus_min), "focus".to_string())
        }
    };
    if completed {
        let ringing = st.current.lock().unwrap().is_some(); // jangan memotong dering jadwal yang sedang bunyi
        let alarm = st.settings.lock().unwrap().pomo_alarm;
        if alarm && !ringing {
            pomo_alarm(app, title.clone(), body.clone(), new_phase);
        } else {
            if !ringing {
                sound::chime();
            }
            let _ = app.notification().builder().title(&title).body(&body).show();
        }
    }
    pomo_emit(app);
}

/// Alarm akhir fase: dering berulang (maks. 20 detik) + jendela kecil di atas semua jendela.
fn pomo_alarm(app: &AppHandle, title: String, body: String, phase: String) {
    static SEQ: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(1);
    let seq = SEQ.fetch_add(1, std::sync::atomic::Ordering::SeqCst);
    let alert = PomoAlert { seq, title: title.clone(), body: body.clone(), phase };
    *app.state::<AppState>().pomo_alert.lock().unwrap() = Some(alert.clone());
    let _ = app.notification().builder().title(&title).body(&body).show();
    sound::start();
    let h = app.clone();
    let _ = app.run_on_main_thread(move || {
        if let Some(w) = h.get_webview_window("pomo-alert") {
            let _ = w.emit("pomo-alert", &alert);
            let _ = w.show();
            let _ = w.set_focus();
        } else {
            let _ = WebviewWindowBuilder::new(&h, "pomo-alert", WebviewUrl::App("pomo_alert.html".into()))
                .title("Timeloo · Pomodoro")
                .inner_size(380.0, 200.0)
                .resizable(false)
                .decorations(false)
                .always_on_top(true)
                .skip_taskbar(true)
                .center()
                .focused(true)
                .build();
        }
    });
    // diam sendiri setelah 20 detik kalau belum ditutup (jendelanya tetap tampil)
    let h = app.clone();
    thread::spawn(move || {
        thread::sleep(Duration::from_secs(20));
        let st = h.state::<AppState>();
        let same = st.pomo_alert.lock().unwrap().as_ref().map(|a| a.seq) == Some(seq);
        if same && st.current.lock().unwrap().is_none() {
            sound::stop();
        }
    });
}

#[tauri::command]
fn pomo_alert_info(app: AppHandle) -> Option<PomoAlert> {
    app.state::<AppState>().pomo_alert.lock().unwrap().clone()
}

/// Tutup alarm Pomodoro: "ok" | "skip" (lewati fase yang baru mulai) | "stop" (hentikan Pomodoro)
#[tauri::command]
fn pomo_alert_close(app: AppHandle, action: String) {
    let st = app.state::<AppState>();
    *st.pomo_alert.lock().unwrap() = None;
    if st.current.lock().unwrap().is_none() {
        sound::stop();
    }
    if let Some(w) = app.get_webview_window("pomo-alert") {
        let _ = w.hide();
    }
    match action.as_str() {
        "skip" => pomo_advance(&app, false),
        "stop" => pomo_stop(app.clone()),
        _ => {}
    }
}

fn pomo_begin(app: &AppHandle, task_id: Option<String>, title: String) {
    let st = app.state::<AppState>();
    let cfg = st.settings.lock().unwrap().pomo.clone();
    let now = now_ms();
    {
        let mut p = st.pomo.lock().unwrap();
        let same = p.active && p.task_id == task_id;
        *p = PomoState {
            active: true,
            phase: "focus".into(),
            task_id,
            title,
            started_ms: now,
            ends_ms: now + cfg.focus_min as i64 * 60_000,
            done: if same { p.done } else { 0 },
            config: cfg,
            paused_left_ms: 0,
        };
    }
    pomo_emit(app);
}

#[tauri::command]
fn pomo_state(app: AppHandle) -> PomoState {
    let st = app.state::<AppState>();
    let mut p = st.pomo.lock().unwrap().clone();
    p.config = st.settings.lock().unwrap().pomo.clone();
    p
}

#[tauri::command]
fn pomo_start(app: AppHandle, task_id: Option<String>, title: String) {
    pomo_begin(&app, task_id, title);
}

#[tauri::command]
fn pomo_stop(app: AppHandle) {
    app.state::<AppState>().pomo.lock().unwrap().active = false;
    pomo_emit(&app);
}

#[tauri::command]
fn pomo_pause(app: AppHandle) {
    {
        let st = app.state::<AppState>();
        let mut p = st.pomo.lock().unwrap();
        if !p.active || p.paused_left_ms > 0 {
            return;
        }
        p.paused_left_ms = (p.ends_ms - now_ms()).max(1000);
    }
    pomo_emit(&app);
}

#[tauri::command]
fn pomo_resume(app: AppHandle) {
    {
        let st = app.state::<AppState>();
        let mut p = st.pomo.lock().unwrap();
        if !p.active || p.paused_left_ms == 0 {
            return;
        }
        // geser awal & akhir fase sebesar lama jeda, supaya durasi fokus tetap benar
        let new_end = now_ms() + p.paused_left_ms;
        p.started_ms += new_end - p.ends_ms;
        p.ends_ms = new_end;
        p.paused_left_ms = 0;
    }
    pomo_emit(&app);
}

#[tauri::command]
fn pomo_skip(app: AppHandle) {
    pomo_advance(&app, false);
}

#[tauri::command]
fn pomo_config(app: AppHandle, focus_min: u32, break_min: u32, long_min: u32, every: Option<u32>) {
    {
        let st = app.state::<AppState>();
        let mut s = st.settings.lock().unwrap();
        s.pomo.focus_min = focus_min.clamp(1, 180);
        s.pomo.break_min = break_min.clamp(1, 60);
        s.pomo.long_min = long_min.clamp(1, 90);
        if let Some(e) = every {
            s.pomo.every = e.clamp(1, 12);
        }
    }
    save_settings(&app);
    pomo_emit(&app);
}

#[tauri::command]
fn pomo_take_logs(app: AppHandle) -> Vec<FocusLog> {
    std::mem::take(&mut *app.state::<AppState>().pomo_logs.lock().unwrap())
}

// ------------------------------------------------------------------ perintah dari halaman web
#[tauri::command]
fn set_alarms(state: tauri::State<AppState>, alarms: Vec<Alarm>) {
    *state.alarms.lock().unwrap() = alarms;
}

#[tauri::command]
fn ring_info(state: tauri::State<AppState>) -> Option<Alarm> {
    state.current.lock().unwrap().clone()
}

#[tauri::command]
fn ring_action(app: AppHandle, action: String) {
    sound::stop();
    let st = app.state::<AppState>();
    let cur = st.current.lock().unwrap().take();
    let focused_alarm = cur.clone();
    if let (Some(a), "snooze") = (cur, action.as_str()) {
        let at = now_ms() + SNOOZE_MS;
        st.snoozes.lock().unwrap().push(Alarm {
            key: format!("snooze:{}:{}", a.key, at),
            ring_at_ms: at,
            start_ms: a.start_ms.max(at),
            ..a
        });
    }
    if let Some(w) = app.get_webview_window("ring") {
        let _ = w.hide();
    }
    if action == "open" {
        show_main(&app);
    }
    if action == "focus" {
        if let Some(a) = focused_alarm {
            pomo_begin(&app, a.task_id.clone(), a.title.clone());
        }
    }
}

#[tauri::command]
fn open_main(app: AppHandle) {
    show_main(&app);
}

#[tauri::command]
fn hide_widget(app: AppHandle) {
    hide_for_now(&app);
}

// async: membuat jendela dari command sinkron bisa deadlock di Windows
#[tauri::command]
async fn widget_to_pet(app: AppHandle) {
    switch_pet(&app, true);
}

/// Widget ditinggikan selama mengobrol dengan Toki. Kalau mentok tepi bawah layar, digeser naik lalu dikembalikan.
#[tauri::command]
async fn widget_tall(app: AppHandle, on: bool) {
    static MOVED: Mutex<Option<(i32, i32)>> = Mutex::new(None); // (y semula, y sesudah digeser)
    let Some(w) = app.get_webview_window("widget") else { return };
    let _ = w.set_size(tauri::LogicalSize::new(WIDGET_W, if on { WIDGET_TALL } else { WIDGET_H }));
    let (Ok(pos), Ok(Some(m))) = (w.outer_position(), w.current_monitor()) else { return };
    let mut moved = MOVED.lock().unwrap_or_else(|e| e.into_inner());
    if on {
        let area = m.work_area();
        let bottom = area.position.y + area.size.height as i32;
        let high = (WIDGET_TALL * m.scale_factor()) as i32;
        if pos.y + high > bottom {
            let y = (bottom - high).max(area.position.y);
            *moved = Some((pos.y, y));
            let _ = w.set_position(tauri::PhysicalPosition::new(pos.x, y));
        }
    } else if let Some((from, to)) = moved.take() {
        if (pos.y - to).abs() <= 2 {
            let _ = w.set_position(tauri::PhysicalPosition::new(pos.x, from)); // tidak dipindah pengguna selama itu
        }
    }
}

/// Obrolan di sekitar Toki: balon (talk) dan kotak ketik (ask) adalah jendela sendiri, jadi jendela Toki tidak pernah diubah.
struct Room {
    on: bool,
    panel: bool,
    height: f64,
    /// Balon di atas Toki? Dipertahankan selama mengobrol, kecuali tidak muat lagi.
    up: Option<bool>,
}
static ROOM: Mutex<Room> = Mutex::new(Room { on: false, panel: false, height: 120.0, up: None });

fn room_window(app: &AppHandle, label: &str) -> Option<tauri::WebviewWindow> {
    if let Some(w) = app.get_webview_window(label) {
        return Some(w);
    }
    WebviewWindowBuilder::new(app, label, WebviewUrl::App(format!("{label}.html").into()))
        .title(if label == "talk" { "Toki · Balon" } else { "Toki · Ketik" })
        .inner_size(TALK_W, ASK_H)
        .resizable(false)
        .decorations(false)
        .transparent(true)
        .shadow(false)
        .skip_taskbar(true)
        .always_on_top(true)
        .focused(false)
        .visible(false)
        .build()
        .map_err(|e| log_start(app, &format!("{label} gagal dibuat: {e}")))
        .ok()
}

#[cfg(windows)]
fn set_window_pos(w: &tauri::WebviewWindow, r: [i32; 4], flags: u32) -> bool {
    #[link(name = "user32")]
    extern "system" {
        fn SetWindowPos(hwnd: isize, after: isize, x: i32, y: i32, cx: i32, cy: i32, flags: u32) -> i32;
    }
    // -1 = HWND_TOPMOST, 0x10 = SWP_NOACTIVATE
    w.hwnd().map(|h| unsafe { SetWindowPos(h.0 as isize, -1, r[0], r[1], r[2], r[3], flags | 0x0010) != 0 }).unwrap_or(false)
}
/// Pindah, ubah ukuran, dan tampilkan dalam satu langkah tanpa mengambil fokus (orang bisa sedang mengetik di aplikasi lain).
fn put_window(w: &tauri::WebviewWindow, r: [i32; 4]) {
    #[cfg(windows)]
    if set_window_pos(w, r, 0x0040) {
        return; // SWP_SHOWWINDOW
    }
    let _ = w.set_size(tauri::PhysicalSize::new(r[2] as u32, r[3] as u32));
    let _ = w.set_position(tauri::PhysicalPosition::new(r[0], r[1]));
    let _ = w.show();
}
/// Pasangan put_window: hide() milik Tauri tidak tahu jendelanya sudah tampil.
fn drop_window(app: &AppHandle, label: &str) {
    if let Some(w) = app.get_webview_window(label) {
        #[cfg(windows)]
        set_window_pos(&w, [0; 4], 0x0080 | 0x0001 | 0x0002); // SWP_HIDEWINDOW | NOSIZE | NOMOVE
        let _ = w.hide();
    }
}
fn room() -> std::sync::MutexGuard<'static, Room> {
    ROOM.lock().unwrap_or_else(|e| e.into_inner())
}

/// Letakkan balon dan kotak ketik mengikuti Toki. Balon di atas kalau muat, selain itu di bawah kotak ketik.
/// ROOM tidak pernah dikunci selama memanggil jendela: panggilan itu bisa menunggu thread utama, yang mungkin sedang masuk ke sini juga.
fn place_room(app: &AppHandle) {
    let (on, panel, tall, was) = {
        let r = room();
        (r.on, r.panel, r.height, r.up)
    };
    let Some(pet) = app.get_webview_window("pet").filter(|w| on && w.is_visible().unwrap_or(false)) else {
        room().up = None;
        drop_window(app, "talk");
        drop_window(app, "ask");
        return;
    };
    let mon = pet.current_monitor().ok().flatten().or_else(|| pet.primary_monitor().ok().flatten());
    let (Ok(pos), Some(m)) = (pet.outer_position(), mon) else { return };
    let sf = pet.scale_factor().unwrap_or(1.0);
    let px = |v: f64| (v * sf).round() as i32;
    let scale = toki_scale(app);
    let (pw, ph) = pet_size(scale);
    let area = m.work_area();
    let (left, top) = (area.position.x, area.position.y);
    let (right, bottom) = (left + area.size.width as i32, top + area.size.height as i32);
    let x = (pos.x + px(pw / 2.0) - px(TALK_W / 2.0)).min(right - px(TALK_W)).max(left);
    let ask_y = (pos.y + px(ph - ASK_H)).min(bottom - px(ASK_H)).max(top);
    if let Some(w) = room_window(app, "ask") {
        put_window(&w, [x, ask_y, px(TALK_W), px(ASK_H)]);
    }
    if !panel {
        room().up = None;
        drop_window(app, "talk");
        return;
    }
    let edge = pos.y + px(ph - 54.0 - 88.0 * scale); // sedikit di atas kepala Toki
    let (above, below, need) = (edge - top, bottom - (ask_y + px(ASK_H)), px(tall.clamp(60.0, 440.0)));
    let up = match was {
        Some(true) if above >= need => true,
        Some(false) if below >= need => false,
        _ => above >= need || above >= below,
    };
    let height = need.min(if up { above } else { below }).max(px(60.0));
    room().up = Some(up);
    let _ = app.emit("room-side", up);
    if let Some(w) = room_window(app, "talk") {
        put_window(&w, [x, if up { edge - height } else { ask_y + px(ASK_H) }, px(TALK_W), height]);
    }
}

/// typing: baru dibuka lewat tombol ketik, jadi kotaknya langsung siap diketik.
#[tauri::command]
async fn pet_room(app: AppHandle, on: bool, panel: bool, typing: bool) {
    {
        let mut r = room();
        (r.on, r.panel) = (on, panel);
    }
    place_room(&app);
    if typing {
        if let Some(w) = app.get_webview_window("ask").filter(|w| w.is_visible().unwrap_or(false)) {
            let _ = w.show(); // set_focus() Tauri hanya bekerja kalau ia tahu jendelanya tampil
            let _ = w.set_focus();
            let _ = AsRef::<tauri::Webview>::as_ref(&w).set_focus(); // halamannya, bukan hanya bingkai jendelanya
        }
    }
}

/// Tinggi balon sesuai isinya, diukur halamannya.
#[tauri::command]
async fn talk_fit(app: AppHandle, height: f64) {
    room().height = height;
    place_room(&app);
}

#[tauri::command]
async fn pet_to_widget(app: AppHandle) {
    switch_pet(&app, false);
}

// ------------------------------------------------------------------ halaman Settings
#[derive(Serialize)]
struct SettingsView {
    ring: bool,
    widget: bool,
    pet: bool,
    close_to_tray: bool,
    toki_scale: f64,
    autostart: bool,
    pomo_alarm: bool,
    pomo: PomoConfig,
}

#[tauri::command]
fn app_settings(app: AppHandle) -> SettingsView {
    let s = app.state::<AppState>().settings.lock().unwrap().clone();
    SettingsView {
        ring: s.ring,
        widget: wanted_surface(&app).0,
        pet: s.pet,
        close_to_tray: s.close_to_tray,
        toki_scale: toki_scale(&app),
        pomo_alarm: s.pomo_alarm,
        autostart: app.autolaunch().is_enabled().unwrap_or(false),
        pomo: s.pomo,
    }
}

/// Satu pintu untuk mengubah pengaturan dari halaman Settings (menu tray ikut diperbarui).
#[tauri::command]
async fn set_setting(app: AppHandle, key: String, value: serde_json::Value) -> Result<(), String> {
    let b = || value.as_bool().ok_or_else(|| "nilai harus true/false".to_string());
    match key.as_str() {
        "ring" => {
            let on = b()?;
            app.state::<AppState>().settings.lock().unwrap().ring = on;
            save_settings(&app);
            if let Some(t) = app.try_state::<TrayItems>() {
                let _ = t.ring.set_checked(on);
            }
        }
        "widget" => set_widget(&app, b()?),
        "pet" => switch_pet(&app, b()?),
        "close_to_tray" => {
            app.state::<AppState>().settings.lock().unwrap().close_to_tray = b()?;
            save_settings(&app);
        }
        "autostart" => {
            set_autostart(&app, b()?);
        }
        "pomo_alarm" => {
            app.state::<AppState>().settings.lock().unwrap().pomo_alarm = b()?;
            save_settings(&app);
        }
        "toki_scale" => {
            let k = value.as_f64().ok_or("nilai harus angka")?;
            if ![0.75, 1.0, 1.5].iter().any(|v| (v - k).abs() < 1e-6) {
                return Err("ukuran tidak dikenal".into());
            }
            apply_toki_scale(&app, k);
        }
        "reset_position" => reset_widget_position(&app),
        _ => return Err(format!("pengaturan tidak dikenal: {key}")),
    }
    Ok(())
}

// ------------------------------------------------------------------ Catat suara (voice.rs)
type Voice = std::sync::Arc<voice::Voice>;

/// Pekerjaan berat di luar thread jendela, supaya dering, widget, dan Toki tidak ikut menunggu.
async fn off_main<T: Send + 'static>(f: impl FnOnce() -> Result<T, String> + Send + 'static) -> Result<T, String> {
    tauri::async_runtime::spawn_blocking(f).await.map_err(|e| e.to_string())?
}
#[tauri::command]
fn voice_status(v: tauri::State<Voice>) -> voice::Status {
    v.status()
}
/// Kemajuan dikirim sebagai event "voice-dl": [byte, total].
#[tauri::command]
async fn voice_download(app: AppHandle, v: tauri::State<'_, Voice>) -> Result<(), String> {
    let v = v.inner().clone();
    off_main(move || v.download(|got, all| { let _ = app.emit_to("main", "voice-dl", (got, all)); })).await
}
#[tauri::command]
fn voice_download_cancel(v: tauri::State<Voice>) {
    v.cancel_download();
}
#[tauri::command]
async fn voice_remove(v: tauri::State<'_, Voice>) -> Result<(), String> {
    let v = v.inner().clone();
    off_main(move || v.remove()).await
}
/// Isi permintaan = PCM 16 kHz mono 16-bit mentah.
#[tauri::command]
async fn voice_transcribe(v: tauri::State<'_, Voice>, request: tauri::ipc::Request<'_>) -> Result<String, String> {
    let tauri::ipc::InvokeBody::Raw(pcm) = request.body() else { return Err("Potongan suara tidak valid.".into()) };
    let (v, pcm) = (v.inner().clone(), pcm.clone());
    off_main(move || v.transcribe(pcm)).await
}
#[tauri::command]
fn voice_cancel(v: tauri::State<Voice>) {
    v.cancel();
}

/// Tombol Rekam di Timeloo sudah cukup sebagai persetujuan: WebView2 tidak bertanya lagi, dan hanya untuk mikrofon
/// di halaman Timeloo sendiri. Izin mikrofon Windows tetap berlaku.
#[cfg(windows)]
fn allow_microphone(w: &tauri::WebviewWindow) {
    use webview2_com::{take_pwstr, Microsoft::Web::WebView2::Win32::*, PermissionRequestedEventHandler};
    let _ = w.with_webview(|v| unsafe {
        let Ok(core) = v.controller().CoreWebView2() else { return };
        let ask = PermissionRequestedEventHandler::create(Box::new(|_, args| {
            if let Some(a) = args {
                let (mut kind, mut uri) = (COREWEBVIEW2_PERMISSION_KIND::default(), windows_core::PWSTR::null());
                a.PermissionKind(&mut kind)?;
                a.Uri(&mut uri)?;
                if kind == COREWEBVIEW2_PERMISSION_KIND_MICROPHONE && take_pwstr(uri).starts_with("http://tauri.localhost/") {
                    a.SetState(COREWEBVIEW2_PERMISSION_STATE_ALLOW)?;
                }
            }
            Ok(())
        }));
        let _ = core.add_PermissionRequested(&ask, &mut 0);
    });
}
#[cfg(not(windows))]
fn allow_microphone(_: &tauri::WebviewWindow) {}

#[tauri::command]
fn toki_size(app: AppHandle) -> f64 {
    toki_scale(&app)
}

// ------------------------------------------------------------------ tray
fn build_tray(app: &AppHandle) -> tauri::Result<()> {
    let s = app.state::<AppState>().settings.lock().unwrap().clone();
    let auto_on = app.autolaunch().is_enabled().unwrap_or(false);
    let open = MenuItem::with_id(app, "open", "Buka Timeloo", true, None::<&str>)?;
    let widget = CheckMenuItem::with_id(app, "widget", "Widget desktop", true, s.widget, None::<&str>)?;
    let ring = CheckMenuItem::with_id(app, "ring", "Dering di PC", true, s.ring, None::<&str>)?;
    let autostart = CheckMenuItem::with_id(app, "autostart", "Jalan saat Windows mulai", true, auto_on, None::<&str>)?;
    let reset = MenuItem::with_id(app, "reset_widget", "Kembalikan posisi widget", true, None::<&str>)?;
    let quit = MenuItem::with_id(app, "quit", "Keluar", true, None::<&str>)?;
    let sep = PredefinedMenuItem::separator(app)?;
    let sep2 = PredefinedMenuItem::separator(app)?;
    let menu = Menu::with_items(app, &[&open, &sep, &widget, &reset, &ring, &autostart, &sep2, &quit])?;
    app.manage(TrayItems { widget: widget.clone(), ring: ring.clone(), autostart: autostart.clone() });

    let mut tray = TrayIconBuilder::with_id("main")
        .tooltip("Timeloo")
        .menu(&menu)
        .show_menu_on_left_click(false)
        .on_menu_event(|app, ev| match ev.id().as_ref() {
            "open" => show_main(app),
            "widget" => {
                if wanted_surface(app).0 {
                    hide_for_now(app);
                } else {
                    set_widget(app, true);
                }
            }
            "ring" => {
                let on = {
                    let st = app.state::<AppState>();
                    let mut s = st.settings.lock().unwrap();
                    s.ring = !s.ring;
                    s.ring
                };
                save_settings(app);
                if let Some(t) = app.try_state::<TrayItems>() {
                    let _ = t.ring.set_checked(on);
                }
            }
            "autostart" => {
                let on = !app.autolaunch().is_enabled().unwrap_or(false);
                set_autostart(app, on);
            }
            "reset_widget" => reset_widget_position(app),
            "quit" => {
                sound::stop();
                app.exit(0);
            }
            _ => {}
        })
        .on_tray_icon_event(|tray, ev| {
            if let TrayIconEvent::Click { button: MouseButton::Left, button_state: MouseButtonState::Up, .. } = ev {
                show_main(tray.app_handle());
            }
        });
    if let Some(icon) = app.default_window_icon() {
        tray = tray.icon(icon.clone());
    }
    tray.build(app)?;
    Ok(())
}

fn main() {
    tauri::Builder::default()
        .plugin(tauri_plugin_single_instance::init(|app, _args, _cwd| {
            // ikon Timeloo diklik saat aplikasi sudah jalan: widget yang disembunyikan sementara ikut kembali
            *app.state::<AppState>().hidden.lock().unwrap() = false;
            let h = app.clone();
            let _ = app.run_on_main_thread(move || apply_surface(&h));
            show_main(app);
        }))
        .plugin(tauri_plugin_autostart::init(MacosLauncher::LaunchAgent, Some(vec!["--minimized"])))
        .plugin(tauri_plugin_notification::init())
        .plugin(
            tauri_plugin_window_state::Builder::default()
                .with_state_flags(StateFlags::POSITION | StateFlags::SIZE | StateFlags::MAXIMIZED)
                .with_denylist(&["ring", "talk", "ask"])
                .build(),
        )
        .manage(AppState::default())
        .invoke_handler(tauri::generate_handler![set_alarms, ring_info, ring_action, open_main, hide_widget, widget_to_pet, pet_to_widget, widget_tall, pet_room, talk_fit,
            pomo_state, pomo_start, pomo_stop, pomo_skip, pomo_pause, pomo_resume, pomo_config, pomo_take_logs, app_settings, set_setting, toki_size, surface_alive, pomo_alert_info, pomo_alert_close, open_link, save_export,
            voice_status, voice_download, voice_download_cancel, voice_remove, voice_transcribe, voice_cancel])
        .on_window_event(|w, ev| {
            if matches!(ev, WindowEvent::Moved(_)) && w.label() == "pet" && room().on {
                place_room(w.app_handle()); // balon ikut saat Toki diseret
            }
            if let WindowEvent::CloseRequested { api, .. } = ev {
                // tombol X hanya menyembunyikan; aplikasi tetap jalan di tray supaya dering tetap bunyi
                api.prevent_close();
                if w.label() == "ring" {
                    let _ = w.app_handle().clone();
                    ring_action(w.app_handle().clone(), "dismiss".into());
                } else if w.label() == "main" && !w.app_handle().state::<AppState>().settings.lock().unwrap().close_to_tray {
                    // pengguna memilih ✕ = keluar
                    sound::stop();
                    w.app_handle().exit(0);
                } else if w.label() == "widget" || w.label() == "pet" {
                    hide_for_now(w.app_handle());
                } else {
                    let _ = w.hide();
                    if w.label() == "main" {
                        let _ = w.emit("main-hidden", ()); // mikrofon tidak dibiarkan menyala tanpa jendela
                    }
                }
            }
        })
        .setup(|app| {
            let handle = app.handle().clone();
            let mut s = load_settings(&handle);
            s.first_run_done = true;
            if s.surface_v < 1 {
                // Sebelum 0.9.3 tombol Sembunyikan ikut mematikan widget untuk start berikutnya; mulai bersih sekali.
                s.widget = true;
                s.autostart = true;
                s.surface_v = 1;
            }
            let boot = std::env::args().any(|a| a == "--minimized");
            if boot {
                s.pet = true; // saat Windows mulai selalu tampil sebagai Toki
            }
            log_start(&handle, &format!("--- start v{} boot={boot} widget={} pet={} autostart={}", app.package_info().version, s.widget, s.pet, s.autostart));
            *app.state::<AppState>().settings.lock().unwrap() = s;
            save_settings(&handle);
            repair_autostart(&handle);

            let cli = handle.path().resource_dir().unwrap_or_default().join("whisper").join(if cfg!(windows) { "whisper-cli.exe" } else { "whisper-cli" });
            app.manage(Voice::new(voice::Voice::new(handle.path().app_local_data_dir()?.join("suara"), cli)));
            if let Some(w) = handle.get_webview_window("main") {
                allow_microphone(&w);
            }

            build_tray(&handle)?;
            apply_surface(&handle);
            guard_surface(handle.clone());
            if !boot {
                show_main(&handle);
            }
            let h2 = handle.clone();
            thread::spawn(move || alarm_loop(h2));
            Ok(())
        })
        .run(tauri::generate_context!())
        .expect("gagal menjalankan Timeloo");
}

#[cfg(test)]
mod tests {
    #[test]
    fn hanya_alamat_web() {
        for ok in ["https://github.com/x/y?a=1#b", "http://localhost:80/", "HTTPS://Claude.ai"] {
            assert!(super::is_web_url(ok), "{ok}");
        }
        for no in ["file:///C:/Windows/System32/calc.exe", "C:\\a.exe", "javascript:alert(1)", "https://", "https:// x", "https://a\" b", "ms-settings:"] {
            assert!(!super::is_web_url(no), "{no}");
        }
    }
}
