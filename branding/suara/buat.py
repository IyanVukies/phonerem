"""Rekaman asli (mp3 di folder ini, dari ElevenLabs) → berkas yang dipakai aplikasi PC dan HP.
   Dering dipotong tepat di batas birama supaya sambungannya rapi saat diulang; bunyi kecil dibuang jeda kosongnya dan disamakan kerasnya.
   python3 branding/suara/buat.py   (butuh ffmpeg dan numpy)"""
import subprocess, tempfile, wave
from pathlib import Path
import numpy as np

HERE = Path(__file__).parent; ROOT = HERE.parent.parent; SR = 44100
PC, WEB, HP = ROOT / "desktop/src-tauri/sounds", ROOT / "desktop/ui/sfx", ROOT / "app/src/main/res/raw"
RINGS = {"dering": 10 * 4 * 60 / 118, "fokus-selesai": 4 * 4 * 60 / 112, "istirahat-selesai": 5 * 4 * 60 / 132}  # detik per putaran = birama penuh
SMALL = {"simpan": .16, "rekam-mulai": .12, "rekam-selesai": .12, "gagal": .13, "naik-level": .19}  # keras di 50 ms terkerasnya


def load(name):
    r = subprocess.run(["ffmpeg", "-v", "error", "-i", HERE / f"{name}.mp3", "-ac", "1", "-ar", str(SR), "-f", "f32le", "-"], capture_output=True, check=True).stdout
    return np.frombuffer(r, np.float32).copy()

def save(path, a, sr=SR):
    with wave.open(str(path), "wb") as w: w.setnchannels(1); w.setsampwidth(2); w.setframerate(sr); w.writeframes((np.clip(a, -1, 1) * 32767).astype("<i2").tobytes())

def loud(a, win=SR // 20):
    c = np.cumsum(np.concatenate([[0], a.astype(np.float64) ** 2])); return float(np.sqrt((c[win:] - c[:-win]).max() / win)) if len(a) > win else float(np.sqrt((a ** 2).sum() / win))

def fade(a, i, o):
    i, o = int(i * SR), int(o * SR); a[:i] *= np.linspace(0, 1, i); a[-o:] *= np.linspace(1, 0, o); return a

for name, sec in RINGS.items():
    a, n = load(name), round(sec * SR); a = fade(a[:n], .002, .012); a = np.pad(a, (0, n - len(a)))
    a = a / np.abs(a).max() * .92
    with tempfile.TemporaryDirectory() as d:
        t, raw = Path(d) / "a.wav", Path(d) / "0.wav"; save(raw, a)  # ketiganya sama keras, puncaknya ditahan supaya tidak pecah
        subprocess.run(["ffmpeg", "-v", "error", "-i", raw, "-af", f"volume={.2 / loud(a, SR):.4f}:precision=float,alimiter=limit=0.92:attack=3:release=60:level=0", "-c:a", "pcm_s16le", t], check=True)
        subprocess.run(["ffmpeg", "-v", "error", "-y", "-i", t, "-ar", "32000", "-map_metadata", "-1", "-fflags", "+bitexact", "-flags:a", "+bitexact", PC / f"{name}.wav"], check=True)
        subprocess.run(["ffmpeg", "-v", "error", "-y", "-i", t, "-c:a", "libvorbis", "-q:a", "5", "-map_metadata", "-1", HP / f"{name.replace('-', '_')}.ogg"], check=True)
    print(f"{name:18} {len(a) / SR:.3f} dtk, keras {loud(a, SR):.3f}")
for name, want in SMALL.items():
    a = load(name); e = np.sqrt(np.convolve(a ** 2, np.ones(220) / 220, "same")); on = np.where(e > e.max() * .03)[0]
    a = fade(a[max(0, on[0] - 60):on[-1] + 600].copy(), .001, .012); a *= want / loud(a); p = np.abs(a).max(); a *= min(1, .9 / p)
    save(WEB / f"{name}.wav", a); save(HP / f"sfx_{name.replace('-', '_')}.wav", a); print(f"{name:18} {len(a) / SR:.3f} dtk, puncak {min(p, .9):.2f}")
