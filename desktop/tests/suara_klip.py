"""Klip bicara Indonesia untuk CI: FLEURS id_id (CC BY 4.0), diubah ke 16 kHz mono 16-bit. python suara_klip.py <folder> [jumlah]"""
import array, csv, io, sys, tarfile, urllib.request, wave
from pathlib import Path

URL = "https://huggingface.co/datasets/google/fleurs/resolve/main/data/id_id/"
out, want = Path(sys.argv[1]), int(sys.argv[2]) if len(sys.argv) > 2 else 6
out.mkdir(parents=True, exist_ok=True)
rows = csv.reader(io.TextIOWrapper(urllib.request.urlopen(URL + "dev.tsv"), "utf-8"), delimiter="\t", quoting=csv.QUOTE_NONE)
text, seen, n, every = {r[1]: r[2] for r in rows}, set(), 0, array.array("h")


def pcm(raw):
    i, fmt = 12, None
    while i < len(raw):
        tag, size = raw[i:i + 4], int.from_bytes(raw[i + 4:i + 8], "little")
        if tag == b"fmt ": fmt = [int.from_bytes(raw[i + a:i + b], "little") for a, b in ((8, 10), (10, 12), (12, 16), (22, 24))]
        if tag == b"data": break
        i += 8 + size + size % 2
    kind, ch, rate, bits = fmt; assert (ch, rate) == (1, 16000), fmt
    data = raw[i + 8:i + 8 + size]
    if kind == 3 and bits == 32: return array.array("h", (int(max(-1, min(1, x)) * 32767) for x in array.array("f", data)))
    assert (kind, bits) == (1, 16), fmt
    return array.array("h", data)


def save(name, a):
    with wave.open(str(out / name), "wb") as w: w.setnchannels(1); w.setsampwidth(2); w.setframerate(16000); w.writeframes(a.tobytes())


with tarfile.open(fileobj=urllib.request.urlopen(URL + "audio/dev.tar.gz"), mode="r|gz") as t:  # berhenti begitu cukup
    for m in t:
        s = text.get(Path(m.name).name)
        if not m.isfile() or not s or s in seen: continue
        a = pcm(t.extractfile(m).read()); seen.add(s); n += 1
        save(f"{n}.wav", a); (out / f"{n}.txt").write_text(s, encoding="utf-8")
        if n <= 2: every.extend(a); every.extend([0] * 24000)  # rekaman mikrofon: dua ucapan dengan jeda 1,5 detik
        if n == want: break
(out / "mik").mkdir(exist_ok=True); save("mik/mik.wav", every); print(n, "klip,", round(len(every) / 16000, 1), "detik untuk mikrofon")
