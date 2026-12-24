"""Toki — slime oranye pixel art (32×32 dasar), digambar piksel per piksel.

Menghasilkan sprite tiap kondisi (kanvas 40×40 supaya muat efek seperti "!" dan Zzz),
lembar pratinjau, dan GIF animasi."""
from PIL import Image, ImageDraw, ImageFont

# ------------------------------------------------------------------ palet
OUT = (20, 20, 20, 255)        # #141414 outline
BASE = (216, 119, 86, 255)     # #D87756
DARK = (176, 86, 58, 255)      # bayangan
DEEP = (128, 59, 38, 255)      # bayangan bawah
LIGHT = (240, 163, 131, 255)   # pantulan
SHINE = (250, 251, 248, 255)   # #FAFBF8
BLUSH = (238, 140, 120, 255)
GOLD = (242, 193, 78, 255)
GREEN = (98, 170, 78, 255)
BARBG = (70, 62, 54, 255)
SWEAT = (142, 200, 232, 255)
SHADOW = (20, 20, 20, 60)
T = (0, 0, 0, 0)
W = H = 40

# setengah lebar badan per baris (relatif ke dasar), simetris di x=19.5
BODY = [4, 6, 8, 9, 10, 11, 11, 12, 12, 13, 13, 13, 13, 13, 13, 12, 12, 11, 9]


def blank():
    return Image.new("RGBA", (W, H), T)


def body_mask(bottom=34, squash=0, cx=19.5):
    """squash>0 = lebih pendek & lebar (memantul), <0 = lebih tinggi & ramping (melompat)."""
    rows = BODY[:]
    if squash > 0:
        rows = [min(15, r + 1) for r in rows[squash:]]
    elif squash < 0:
        rows = [max(2, r - 1) for r in rows] + [rows[-1] - 1] * (-squash)
        rows = sorted(rows[: len(rows) // 2]) + rows[len(rows) // 2:]
    top = bottom - len(rows) + 1
    m = set()
    for i, hw in enumerate(rows):
        y = top + i
        for x in range(int(cx - hw + 0.5), int(cx + hw + 0.5)):
            m.add((x, y))
    return m, top


def paint_body(img, mask, top, bottom, palette=None):
    pal = palette or {}
    base, dark, deep, light = (pal.get(k, v) for k, v in (("base", BASE), ("dark", DARK), ("deep", DEEP), ("light", LIGHT)))
    px = img.load()
    xs = [x for x, _ in mask]
    cx = (min(xs) + max(xs)) / 2
    hw = (max(xs) - min(xs)) / 2 + 0.5
    cy = (top + bottom) / 2
    hh = (bottom - top) / 2 + 0.5
    for (x, y) in mask:
        nx, ny = (x - cx) / hw, (y - cy) / hh
        edge = any((x + dx, y + dy) not in mask for dx, dy in ((1, 0), (-1, 0), (0, 1), (0, -1)))
        if edge:
            c = OUT
        else:
            d = nx * 0.55 + ny * 0.85
            c = deep if d > 0.78 else dark if d > 0.42 else base
            if -nx * 0.6 - ny * 0.8 > 0.55:
                c = light
        px[x, y] = c
    # kilau lengkung di kiri atas
    for (x, y) in [(int(cx) - 6, top + 4), (int(cx) - 7, top + 5), (int(cx) - 7, top + 6), (int(cx) - 5, top + 3), (int(cx) - 4, top + 3)]:
        if (x, y) in mask:
            px[x, y] = SHINE
    # gelembung "inti" fantasy di dalam badan
    for (x, y, c) in [(int(cx) + 5, bottom - 6, light), (int(cx) + 6, bottom - 6, light), (int(cx) + 5, bottom - 5, light),
                      (int(cx) + 6, bottom - 5, SHINE), (int(cx) - 6, bottom - 4, light)]:
        if (x, y) in mask:
            px[x, y] = c
    return cx


def ground_shadow(img, cx, bottom, width=11, alpha=60):
    d = ImageDraw.Draw(img)
    d.ellipse([cx - width, bottom - 0.5, cx + width, bottom + 2.5], fill=(20, 20, 20, alpha))


def put(img, pts, c):
    px = img.load()
    for x, y in pts:
        if 0 <= x < W and 0 <= y < H:
            px[x, y] = c


def eyes(img, cx, y, kind="open"):
    L, R = int(cx) - 5, int(cx) + 3
    if kind == "open":
        for ex in (L, R):
            put(img, [(ex, y), (ex + 1, y), (ex, y + 1), (ex + 1, y + 1), (ex, y + 2), (ex + 1, y + 2)], OUT)
            put(img, [(ex, y)], SHINE)
    elif kind == "blink":
        for ex in (L, R):
            put(img, [(ex, y + 2), (ex + 1, y + 2)], OUT)
    elif kind == "focus":  # mata menyipit, alis tegas
        for ex in (L, R):
            put(img, [(ex, y + 1), (ex + 1, y + 1), (ex, y + 2), (ex + 1, y + 2)], OUT)
        put(img, [(L - 1, y - 1), (L, y - 1), (L + 1, y), (R + 2, y - 1), (R + 1, y - 1), (R, y)], OUT)
    elif kind == "worried":
        for ex in (L, R):
            put(img, [(ex, y + 1), (ex + 1, y + 1), (ex, y + 2), (ex + 1, y + 2)], OUT)
            put(img, [(ex, y + 1)], SHINE)
        put(img, [(L, y - 1), (L + 1, y - 2), (R + 1, y - 1), (R, y - 2)], OUT)
    elif kind == "happy":  # ^ ^
        for ex in (L, R):
            put(img, [(ex - 1, y + 2), (ex, y + 1), (ex + 1, y + 1), (ex + 2, y + 2)], OUT)
    elif kind == "sleep":
        for ex in (L, R):
            put(img, [(ex - 1, y + 2), (ex, y + 3), (ex + 1, y + 3), (ex + 2, y + 2)], OUT)
    elif kind == "blink":
        pass


def mouth(img, cx, y, kind="smile"):
    m = int(cx) - 1
    if kind == "smile":
        put(img, [(m, y), (m + 1, y + 1), (m + 2, y)], OUT)
    elif kind == "open":
        put(img, [(m, y), (m + 1, y), (m + 2, y), (m, y + 1), (m + 2, y + 1), (m, y + 2), (m + 1, y + 2), (m + 2, y + 2)], OUT)
        put(img, [(m + 1, y + 1)], DEEP)
    elif kind == "talk":  # terbuka lebar, lebih pendek
        put(img, [(m, y), (m + 1, y), (m + 2, y), (m - 1, y + 1), (m + 3, y + 1), (m, y + 2), (m + 1, y + 2), (m + 2, y + 2)], OUT)
        put(img, [(m, y + 1), (m + 1, y + 1), (m + 2, y + 1)], DEEP)
    elif kind == "flat":
        put(img, [(m, y + 1), (m + 1, y + 1), (m + 2, y + 1)], OUT)
    elif kind == "wobble":
        put(img, [(m - 1, y + 1), (m, y), (m + 1, y + 1), (m + 2, y), (m + 3, y + 1)], OUT)
    elif kind == "big":
        put(img, [(m - 1, y), (m + 3, y), (m, y + 1), (m + 1, y + 1), (m + 2, y + 1)], OUT)
        put(img, [(m, y), (m + 1, y), (m + 2, y)], DEEP)


def blush(img, cx, y):
    put(img, [(int(cx) - 8, y), (int(cx) - 7, y), (int(cx) + 6, y), (int(cx) + 7, y)], BLUSH)


def slime(face="open", mouth_kind="smile", bottom=34, squash=0, dx=0, palette=None, shadow=True, shadow_y=34):
    img = blank()
    mask, top = body_mask(bottom, squash, 19.5 + dx)
    if shadow:
        ground_shadow(img, 19.5, shadow_y, 11 if bottom == shadow_y else 8, 60 if bottom == shadow_y else 35)
    cx = paint_body(img, mask, top, bottom, palette)
    ey = top + 7
    eyes(img, cx, ey, face)
    blush(img, cx, ey + 4)
    mouth(img, cx, ey + 4, mouth_kind)
    return img, cx, top


# ------------------------------------------------------------------ efek
def exclaim(img, x, y):
    put(img, [(x, y + i) for i in range(4)] + [(x + 1, y + i) for i in range(4)] + [(x, y + 5), (x + 1, y + 5)], GOLD)
    out = []
    for i in range(-1, 5):
        out += [(x - 1, y + i), (x + 2, y + i)]
    out += [(x, y - 1), (x + 1, y - 1), (x, y + 4), (x + 1, y + 4), (x - 1, y + 5), (x + 2, y + 5), (x - 1, y + 6), (x, y + 6), (x + 1, y + 6), (x + 2, y + 6)]
    put(img, [p for p in out if img.getpixel(p) == T], OUT)


def waves(img, cx, cy):
    for r, c in ((14, OUT), (17, OUT)):
        for dy in range(-2, 3):
            put(img, [(int(cx - r - abs(dy) // 2), cy + dy), (int(cx + r + abs(dy) // 2), cy + dy)], c)


def bar(img, y, frac, color=GREEN):
    x0, x1 = 8, 31
    put(img, [(x, y) for x in range(x0, x1 + 1)] + [(x, y + 3) for x in range(x0, x1 + 1)] +
        [(x0, y + 1), (x0, y + 2), (x1, y + 1), (x1, y + 2)], OUT)
    fill = int((x1 - x0 - 1) * frac)
    for x in range(x0 + 1, x1):
        c = color if x - x0 <= fill else BARBG
        put(img, [(x, y + 1), (x, y + 2)], c)
    put(img, [(x, y + 1) for x in range(x0 + 1, x0 + fill)], (150, 210, 120, 255))


def sweat(img, x, y):
    put(img, [(x, y), (x, y + 1), (x - 1, y + 2), (x + 1, y + 2), (x, y + 2), (x - 1, y + 3), (x, y + 3), (x + 1, y + 3)], SWEAT)
    put(img, [(x, y - 1), (x - 1, y + 1), (x + 1, y + 1), (x - 2, y + 2), (x + 2, y + 2), (x - 2, y + 3), (x + 2, y + 3), (x - 1, y + 4), (x, y + 4), (x + 1, y + 4)], OUT)
    put(img, [(x, y + 2)], SHINE)


def sparkle(img, x, y, big=False):
    pts = [(x, y), (x - 1, y), (x + 1, y), (x, y - 1), (x, y + 1)]
    if big:
        pts += [(x - 2, y), (x + 2, y), (x, y - 2), (x, y + 2)]
    put(img, pts, GOLD)
    put(img, [(x, y)], SHINE)


def zzz(img, x, y, size):
    n = size + 1  # Z kecil 4x4, besar 5x5: garis atas, diagonal, garis bawah
    pts = [(x + i, y) for i in range(n)] + [(x + n - 1 - k, y + k) for k in range(1, n - 1)] + [(x + i, y + n - 1) for i in range(n)]
    put(img, pts, OUT)


# ------------------------------------------------------------------ mode "juken": hachimaki + pensil + api semangat
RED = (196, 58, 44, 255)          # bulatan di hachimaki
FIRE_O = (172, 52, 34, 255)       # tepi api
FIRE_M = (236, 112, 52, 255)      # api tengah
FIRE_Y = (255, 196, 77, 255)      # inti api
PAPER = (250, 251, 248, 255)
LINE = (196, 190, 176, 255)
WOOD = (242, 193, 78, 255)        # badan pensil
LEAD = (70, 62, 54, 255)


def flames(img, cx, top, k):
    """Aura api utuh di belakang badan: satu kobaran yang membungkus kepala & sisi badan,
    ujung-ujungnya menjilat ke atas dan bergoyang per frame. Warna dari tepi: merah → oranye → kuning."""
    import math
    m = set()
    # kobaran dasar (elips lebar di belakang badan)
    ecx, ecy, rx, ry = cx, top + 9, 17.5, 13
    for y in range(int(ecy - ry), int(ecy + ry) + 1):
        for x in range(int(ecx - rx), int(ecx + rx) + 1):
            if ((x - ecx) / rx) ** 2 + ((y - ecy) / ry) ** 2 <= 1 and y <= top + 16:
                m.add((x, y))
    # lidah api lebar yang saling menyatu
    jig = [0, 3, 1, 4, 2]
    for i, (dx, h, hw) in enumerate(((-14, 8, 4), (-8, 12, 5), (-1, 15, 6), (6, 13, 5), (13, 9, 4))):
        h = h + jig[(i + k) % 5] - 4
        x0, base = cx + dx, top + 2 - abs(dx) // 3
        for j in range(h + 1):
            t = j / max(1, h)
            half = hw * (1 - t) ** 0.8
            sway = round(math.sin((t * 3 + k + i) * 1.6) * 1.2 * t)
            for x in range(int(x0 + sway - half), int(x0 + sway + half) + 1):
                m.add((x, base - j))
    m = {(x, y) for (x, y) in m if 0 <= x < W and 0 <= y < H}
    # jarak ke tepi → warna
    def depth(p):
        x, y = p
        for d in range(1, 6):
            if any((x + ax, y + ay) not in m for ax in range(-d, d + 1) for ay in range(-d, d + 1) if max(abs(ax), abs(ay)) == d):
                return d
        return 6
    for p in m:
        d = depth(p)
        put(img, [p], FIRE_O if d == 1 else FIRE_M if d <= 3 else FIRE_Y)


def hachimaki(img, mask, cx, top, k):
    """Ikat kepala putih + bulatan merah di depan, simpul & ekor berkibar di kanan."""
    band = [top + 4, top + 5]
    for y in band:
        xs = [x for (x, yy) in mask if yy == y]
        if not xs:
            continue
        for x in range(min(xs) + 1, max(xs)):
            put(img, [(x, y)], SHINE)
    for y in (top + 3,):
        xs = [x for (x, yy) in mask if yy == y]
        if xs:
            put(img, [(x, y) for x in range(min(xs) + 1, max(xs))], OUT)
    put(img, [(int(cx) - 1, band[0]), (int(cx), band[0]), (int(cx) - 1, band[1]), (int(cx), band[1])], RED)
    # simpul di sisi kanan + dua ekor kain yang berkibar
    kx = max(x for (x, yy) in mask if yy == band[0])
    up = k % 2
    put(img, [(kx, band[0] - 1), (kx + 1, band[0] - 1), (kx + 1, band[0]), (kx + 1, band[1]), (kx, band[1] + 1), (kx + 1, band[1] + 1)], OUT)
    put(img, [(kx, band[0]), (kx, band[1])], SHINE)
    tail1 = [(kx + 2 + i, band[0] - 1 - (i // 2 if up else 0) + (0 if up else i // 3)) for i in range(5)]
    tail2 = [(kx + 2 + i, band[1] + 1 + (i // 3 if up else i // 2)) for i in range(4)]
    for tail in (tail1, tail2):
        put(img, tail, SHINE)
        put(img, [(x, y - 1) for x, y in tail] + [(x, y + 1) for x, y in tail], OUT)
        put(img, tail, SHINE)


def notebook(img, k):
    """Buku terbuka berbentuk V tajam (dua halaman + sampul) di depan badan, pensil menulis di halaman kanan."""
    xl, xm, xr, depth = 10, 19, 29, 4
    def top_y(x):                    # tepi atas halaman: turun tajam ke punggung buku
        return 29 + round(depth * (x - xl) / (xm - xl)) if x <= xm else 29 + depth - round(depth * (x - xm) / (xr - xm))
    for x in range(xl, xr + 1):
        y0 = top_y(x)
        put(img, [(x, y) for y in range(y0, y0 + 3)], PAPER)       # halaman
        put(img, [(x, y0 + 3)], DEEP)                                # sampul
        put(img, [(x, y0 - 1), (x, y0 + 4)], OUT)
    put(img, [(xl - 1, y) for y in range(top_y(xl), top_y(xl) + 4)] + [(xr + 1, y) for y in range(top_y(xr), top_y(xr) + 4)], OUT)
    put(img, [(xm, top_y(xm) + i) for i in range(0, 3)], LINE)      # punggung buku
    for x in range(xl + 1, xm - 1):                                  # garis tulisan halaman kiri
        put(img, [(x, top_y(x) + 1)], LINE)
    tx = xm + 2 + k * 2                                              # coretan halaman kanan
    for x in range(xm + 2, tx):
        put(img, [(x, top_y(x) + 1)], LEAD)
    ty = top_y(tx)
    pts = [(tx + i, ty - i) for i in range(1, 6)]
    put(img, [(tx, ty + 1)], LEAD)
    put(img, pts[:1], (236, 200, 160, 255))
    put(img, pts[1:4], WOOD)
    put(img, pts[4:], RED)
    put(img, [(x + 1, y) for x, y in pts] + [(x - 1, y) for x, y in pts[1:]], OUT)


def juken(k, with_bar=False):
    img = blank()
    bottom = 31
    mask, top = body_mask(bottom, 1 if k == 2 else 0, 19.5)
    xs = [x for x, _ in mask]
    cx = (min(xs) + max(xs)) / 2
    flames(img, cx, top, k)
    cx = paint_body(img, mask, top, bottom)
    hachimaki(img, mask, cx, top, k)
    ey = top + 7
    eyes(img, cx, ey, "focus")
    blush(img, cx, ey + 4)
    mouth(img, cx, ey + 4, "flat")
    notebook(img, k)
    if with_bar:
        bar(img, 36, 0.6 - k * 0.02)
    return img


# ------------------------------------------------------------------ mode "istirahat": ocha (teh hijau) setelah fokus
STEAM = (226, 228, 222, 255)
CUP = (142, 186, 140, 255); CUP_D = (98, 140, 96, 255); TEA = (176, 196, 96, 255)


def blob(img, pts, fill, edge=OUT):
    """Isi + garis tepi 1px."""
    pts = set(pts)
    ring = {(x + a, y + b) for x, y in pts for a, b in ((1, 0), (-1, 0), (0, 1), (0, -1))} - pts
    put(img, list(ring), edge)
    put(img, list(pts), fill)


def steam(img, x, y, k):
    pts = [(x + [0, 1, 1, 0, -1, -1, 0][(j + k * 2) % 7], y - j) for j in range(7)]
    blob(img, pts[: 4 + (k % 4)], STEAM)        # uap naik bertahap lalu ulang


def cup(img, x, y):
    """Yunomi 10x8 (x, y = pojok kiri atas)."""
    w, h = 10, 8
    put(img, [(x + i, y) for i in range(w)], OUT)
    put(img, [(x + i, y + 1) for i in range(1, w - 1)], TEA)
    for r in range(2, h):
        put(img, [(x + i, y + r) for i in range(1, w - 1)], CUP_D if r in (3, 4) else CUP)
    for r in range(1, h):
        put(img, [(x, y + r), (x + w - 1, y + r)], OUT)
    put(img, [(x + i, y + h) for i in range(1, w - 1)], OUT)
    put(img, [(x + 1, y + 2), (x + 1, y + 5), (x + 1, y + 6)], SHINE)


def ocha(k):
    img, cx, top = slime(face=["happy", "happy", "blink", "happy"][k % 4], mouth_kind="smile", squash=1 if k % 4 == 2 else 0)
    cup(img, 23, 26)
    steam(img, 26, 23, k)
    steam(img, 30, 22, k + 2)
    return img


PALE = {"base": (214, 160, 140, 255), "dark": (178, 126, 112, 255), "deep": (134, 96, 92, 255), "light": (232, 196, 180, 255)}


# ------------------------------------------------------------------ kondisi (frame animasi)
def states(with_bar=True):
    s = {}
    a, _, _ = slime(); b, _, _ = slime(squash=1); c, _, _ = slime(face="blink")
    s["santai"] = [a, a, b, a, a, c, a, b]
    f = []
    for lift, sq in ((0, 1), (3, -1), (6, -1), (3, 0), (0, 1)):
        img, cx, top = slime(mouth_kind="open", bottom=34 - lift, squash=sq)
        exclaim(img, int(cx) - 1, max(0, top - 8))
        f.append(img)
    s["siap"] = f
    f = []
    for dx in (-1, 1, -1, 1):
        img, cx, top = slime(face="worried", mouth_kind="open", dx=dx)
        waves(img, cx, top + 9)
        f.append(img)
    s["berdering"] = f
    s["fokus"] = [juken(k, with_bar) for k in range(4)]
    f = []
    for sq in (0, 0, 1, 0):
        img, cx, top = slime(face="worried", mouth_kind="wobble", palette=PALE, squash=sq)
        sweat(img, int(cx) + 10, top + 2)
        f.append(img)
    s["poisoned"] = f
    f = []
    for lift, sq, sp in ((0, 1, 0), (5, -1, 1), (8, -1, 2), (5, 0, 1), (0, 1, 0)):
        img, cx, top = slime(face="happy", mouth_kind="big", bottom=34 - lift, squash=sq)
        pts = [(5, 8), (33, 6), (3, 22), (35, 20), (19, 2)]
        for i, (x, y) in enumerate(pts):
            if (i + sp) % 2 == 0:
                sparkle(img, x, y, big=(i + sp) % 3 == 0)
        f.append(img)
    s["level_up"] = f
    f = []
    for k in range(4):
        img, cx, top = slime(face="sleep", mouth_kind="flat", squash=1 if k % 2 else 0)
        zzz(img, 29, 9 - k % 2, 3)
        if k >= 2:
            zzz(img, 33, 2, 4)
        f.append(img)
    s["tidur"] = f
    s["istirahat"] = [ocha(k) for k in range(8)]
    # ngobrol: mulut buka-tutup tidak beraturan, badan ikut sedikit, sesekali kedip
    talk = [("open", "open", 0), ("open", "smile", 0), ("open", "talk", 1), ("open", "flat", 0), ("open", "open", 0), ("blink", "talk", 0), ("open", "smile", 1), ("open", "talk", 0)]
    s["bicara"] = [slime(face=f, mouth_kind=m, squash=q)[0] for f, m, q in talk]
    return s


LABELS = {
    "santai": ("Santai", "Idle bounce + kedip"),
    "siap": ("10 menit lagi", 'Encounter alert "!"'),
    "berdering": ("Berdering", "Bergetar + gelombang"),
    "fokus": ("Fokus", "Hachimaki + api semangat"),
    "poisoned": ("Lewat deadline", "Status poisoned"),
    "level_up": ("Semua beres", "Level up!"),
    "tidur": ("Malam / kosong", "Rest at inn · Zzz"),
    "istirahat": ("Istirahat Pomodoro", "Nyeruput ocha"),
    "bicara": ("Membalas obrolan", "Mulut bergerak"),
}

if __name__ == "__main__":
    import os
    out = "/home/claude/toki/out"
    os.makedirs(out, exist_ok=True)
    S = states()
    SC = 3  # 32 px dasar × 3 = 96 px
    # sprite sheet: baris = kondisi, kolom = frame
    maxf = max(len(v) for v in S.values())
    sheet = Image.new("RGBA", (W * maxf, H * len(S)), T)
    for r, (k, frames) in enumerate(S.items()):
        for cidx, fr in enumerate(frames):
            sheet.paste(fr, (cidx * W, r * H))
    sheet.save(f"{out}/toki-sheet.png")
    # versi aplikasi: bar waktu digambar oleh aplikasi (berkurang sesuai sisa waktu sesungguhnya)
    app = Image.new("RGBA", sheet.size, T)
    for r, (k, frames) in enumerate(states(with_bar=False).items()):
        for cidx, fr in enumerate(frames):
            app.paste(fr, (cidx * W, r * H))
    app.save(f"{out}/toki-sheet-app.png")

    # lembar pratinjau
    sans = ImageFont.truetype("/home/claude/PengingatTelepon/desktop/ui/fonts/SourceSerif4-Regular.ttf", 15)
    serif_b = ImageFont.truetype("/tmp/SS4-Semibold.ttf", 34)
    small = ImageFont.truetype("/home/claude/PengingatTelepon/desktop/ui/fonts/SourceSerif4-Regular.ttf", 13)
    from fontTools.ttLib import TTFont
    f2 = TTFont("/tmp/ps2p/package/files/press-start-2p-latin-400-normal.woff"); f2.flavor = None; f2.save("/tmp/ps2p.ttf")
    pix = ImageFont.truetype("/tmp/ps2p.ttf", 10)
    card_w, card_h = 190, 210
    cols = 4
    PW = 40 + cols * (card_w + 16)
    PH = 120 + 2 * (card_h + 16) + 200
    pv = Image.new("RGB", (PW, PH), (245, 244, 237))
    d = ImageDraw.Draw(pv)
    d.text((40, 30), "Toki", font=serif_b, fill=(61, 57, 41))
    d.text((40, 76), "Slime oranye pixel art · sprite 32×32, tampil 96 px · 7 kondisi", font=sans, fill=(107, 104, 88))
    for i, k in enumerate(S):
        x = 40 + (i % cols) * (card_w + 16)
        y = 110 + (i // cols) * (card_h + 16)
        d.rounded_rectangle([x, y, x + card_w, y + card_h], 16, fill=(250, 249, 245), outline=(227, 224, 212))
        key = S[k][1 if k in ("siap", "level_up") else 0] if k not in ("siap", "level_up") else S[k][2]
        big = key.resize((W * SC, H * SC), Image.NEAREST)
        pv.paste(big, (x + (card_w - W * SC) // 2, y + 12), big)
        t, sub = LABELS[k]
        d.text((x + 14, y + card_h - 52), t, font=ImageFont.truetype("/tmp/SS4-Semibold.ttf", 16), fill=(61, 57, 41))
        d.text((x + 14, y + card_h - 28), sub, font=small, fill=(107, 104, 88))
    # mockup dialog RPG
    i = len(S)
    x = 40 + (i % cols) * (card_w + 16)
    y = 110 + (i // cols) * (card_h + 16)
    d.rounded_rectangle([x, y, x + card_w, y + card_h], 16, fill=(250, 249, 245), outline=(227, 224, 212))
    d.text((x + 14, y + 12), "Hover → kotak dialog", font=small, fill=(107, 104, 88))
    bx, by = x + 12, y + 40
    d.rectangle([bx, by, bx + card_w - 24, by + 66], fill=(20, 20, 20))
    d.rectangle([bx + 3, by + 3, bx + card_w - 27, by + 63], outline=(250, 251, 248), width=2)
    d.text((bx + 10, by + 12), "TOKI:", font=pix, fill=GOLD[:3])
    d.text((bx + 10, by + 28), "Olah data IMU", font=pix, fill=(250, 251, 248))
    d.text((bx + 10, by + 44), "10 mnt lagi!", font=pix, fill=(250, 251, 248))
    mini = S["siap"][2].resize((W * 2, H * 2), Image.NEAREST)
    pv.paste(mini, (x + card_w - 92, y + card_h - 86), mini)
    # semua frame (ukuran asli ×2) di bawah
    yy = 110 + 2 * (card_h + 16) + 10
    d.text((40, yy), "Semua frame animasi (sprite sheet)", font=sans, fill=(107, 104, 88))
    yy += 28
    xx = 40
    for k, frames in S.items():
        for fr in frames:
            im = fr.resize((W * 2 - 16, H * 2 - 16), Image.NEAREST)
            if xx + im.width > PW - 40:
                xx = 40; yy += im.height + 6
            pv.paste(im, (xx, yy), im)
            xx += im.width + 2
        xx += 14
    pv.save(f"{out}/Toki pratinjau.png")

    # GIF: semua kondisi berurutan, 96 px
    frames, durs = [], []
    for k, fr in S.items():
        for _ in range(2):
            for f in fr:
                bg = Image.new("RGBA", (W * SC, H * SC), (245, 244, 237, 255))
                big = f.resize((W * SC, H * SC), Image.NEAREST)
                bg.alpha_composite(big)
                frames.append(bg.convert("RGB"))
                durs.append(160 if k in ("santai", "tidur", "fokus", "poisoned") else 110)
    frames[0].save(f"{out}/Toki animasi.gif", save_all=True, append_images=frames[1:], duration=durs, loop=0)
    print("ok", sheet.size, pv.size, len(frames))
