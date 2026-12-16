// Timeloo untuk Windows: jendela utama, ikon tray, widget desktop, dan dering jadwal.
#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

use serde::{Deserialize, Serialize};
use std::{collections::HashSet, fs, path::PathBuf, sync::Mutex, thread, time::Duration};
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
}
impl Default for Settings {
    fn default() -> Self {
        Settings { ring: true, widget: true, pet: false, pomo: PomoConfig::default(), first_run_done: false, close_to_tray: true, toki_scale: 1.0, pomo_alarm: true }
    }
}

const WIDGET_W: f64 = 300.0;
const WIDGET_H: f64 = 276.0; // + baris Daily Life (teguk & tidur)
const PET_W: f64 = 210.0;
const PET_H: f64 = 200.0;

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
    WebviewWindowBuilder::new(app, "pet", WebviewUrl::App("pet.html".into()))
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
        .ok()
}

/// Tampilkan widget atau Toki sesuai mode; `on=false` menyembunyikan keduanya.
fn set_widget(app: &AppHandle, on: bool) {
    let pet = {
        let st = app.state::<AppState>();
        let mut s = st.settings.lock().unwrap();
        s.widget = on;
        s.pet
    };
    save_settings(app);
    if let Some(t) = app.try_state::<TrayItems>() {
        let _ = t.widget.set_checked(on);
    }
    let (show, hide) = if pet { ("pet", "widget") } else { ("widget", "pet") };
    if let Some(w) = app.get_webview_window(hide) {
        let _ = w.hide();
    }
    if on {
        let w = if show == "pet" { pet_window(app) } else { widget_window(app) };
        if let Some(w) = w {
            let _ = w.show();
        }
    } else if let Some(w) = app.get_webview_window(show) {
        let _ = w.hide();
    }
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
        let _ = w.set_position(tauri::PhysicalPosition::new(x.max(0.0) as i32, y.max(0.0) as i32));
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

/// Saat Windows mulai (autostart), Toki langsung muncul — diulang beberapa kali karena desktop belum tentu siap.
fn popup_toki_on_boot(app: AppHandle) {
    thread::spawn(move || {
        for wait in [1u64, 4, 10] {
            thread::sleep(Duration::from_secs(wait));
            let h = app.clone();
            let _ = app.run_on_main_thread(move || {
                if !h.state::<AppState>().settings.lock().unwrap().widget {
                    return;
                }
                h.state::<AppState>().settings.lock().unwrap().pet = true;
                if let Some(w) = h.get_webview_window("widget") {
                    let _ = w.hide();
                }
                if let Some(w) = pet_window(&h) {
                    let _ = w.show();
                    keep_on_screen(&w);
                }
                save_settings(&h);
            });
        }
    });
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
            ("🍅 Fokus selesai".to_string(), format!("{} · istirahat {} menit dimulai", name, m), p.phase.clone())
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
    set_widget(&app, false);
}

// async: membuat jendela dari command sinkron bisa deadlock di Windows
#[tauri::command]
async fn widget_to_pet(app: AppHandle) {
    switch_pet(&app, true);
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
        widget: s.widget,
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
            let on = b()?;
            let al = app.autolaunch();
            let _ = if on { al.enable() } else { al.disable() };
            if let Some(t) = app.try_state::<TrayItems>() {
                let _ = t.autostart.set_checked(al.is_enabled().unwrap_or(on));
            }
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
                let on = !app.state::<AppState>().settings.lock().unwrap().widget;
                set_widget(app, on);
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
                let al = app.autolaunch();
                let on = !al.is_enabled().unwrap_or(false);
                let _ = if on { al.enable() } else { al.disable() };
                if let Some(t) = app.try_state::<TrayItems>() {
                    let _ = t.autostart.set_checked(al.is_enabled().unwrap_or(on));
                }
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
        .plugin(tauri_plugin_single_instance::init(|app, _args, _cwd| show_main(app)))
        .plugin(tauri_plugin_autostart::init(MacosLauncher::LaunchAgent, Some(vec!["--minimized"])))
        .plugin(tauri_plugin_notification::init())
        .plugin(
            tauri_plugin_window_state::Builder::default()
                .with_state_flags(StateFlags::POSITION | StateFlags::SIZE | StateFlags::MAXIMIZED)
                .with_denylist(&["ring"])
                .build(),
        )
        .manage(AppState::default())
        .invoke_handler(tauri::generate_handler![set_alarms, ring_info, ring_action, open_main, hide_widget, widget_to_pet, pet_to_widget,
            pomo_state, pomo_start, pomo_stop, pomo_skip, pomo_pause, pomo_resume, pomo_config, pomo_take_logs, app_settings, set_setting, toki_size, pomo_alert_info, pomo_alert_close])
        .on_window_event(|w, ev| {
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
                } else {
                    let _ = w.hide();
                }
            }
        })
        .setup(|app| {
            let handle = app.handle().clone();
            let mut s = load_settings(&handle);
            if !s.first_run_done {
                let _ = handle.autolaunch().enable();
                s.first_run_done = true;
            }
            let widget_on = s.widget;
            *app.state::<AppState>().settings.lock().unwrap() = s;
            save_settings(&handle);

            build_tray(&handle)?;
            if widget_on {
                set_widget(&handle, true);
            }
            if std::env::args().any(|a| a == "--minimized") {
                popup_toki_on_boot(handle.clone());
            } else {
                show_main(&handle);
            }
            let h2 = handle.clone();
            thread::spawn(move || alarm_loop(h2));
            Ok(())
        })
        .run(tauri::generate_context!())
        .expect("gagal menjalankan Timeloo");
}
