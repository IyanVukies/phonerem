"""Aset brand Timeloo: ikon (tile putih fillet 26% + logo), wordmark "Timel∞", lockup, gambar installer.

Jalankan dari root repo:  python3 branding/timeloo/make.py
Butuh: fonttools, brotli, cairosvg, Pillow. Font: Source Serif 4 Bold (branding/timeloo/SourceSerif4-Bold.woff2).
"""
import io
import os
import re

import cairosvg
from fontTools.pens.svgPathPen import SVGPathPen
from fontTools.pens.transformPen import TransformPen
from fontTools.ttLib import TTFont
from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.abspath(os.path.join(HERE, "..", ".."))
ORANGE, CREAM, INK = "#D87756", "#FAFBF8", "#141414"
RADIUS = 0.26          # opsi B
PAD = 10 / 88          # jarak logo ke tepi tile (sama dengan mockup)

# ---------------------------------------------------------------- logo (blob + ∞ + batang)
MARK_SRC = open(os.path.join(ROOT, "branding", "Logo Pengingat.svg")).read()
MARK_BODY = MARK_SRC[MARK_SRC.index(">") + 1: MARK_SRC.rindex("</svg>")]
MARK_VB = (40, 60, 1160, 1160)


def mark_group(x, y, size, ink=INK):
    s = size / MARK_VB[2]
    body = MARK_BODY.replace('stroke="#141414"', f'stroke="{ink}"')
    return f'<g transform="translate({x:.3f},{y:.3f}) scale({s:.6f}) translate({-MARK_VB[0]},{-MARK_VB[1]})">{body}</g>'


def tile(x, y, size, edge=True):
    r = size * RADIUS
    stroke = f' stroke="#D6D2C4" stroke-width="{max(size / 160, 0.6):.2f}"' if edge else ""
    pad = size * PAD
    return (f'<rect x="{x:.3f}" y="{y:.3f}" width="{size:.3f}" height="{size:.3f}" rx="{r:.3f}" fill="{CREAM}"{stroke}/>'
            + mark_group(x + pad, y + pad, size - 2 * pad))


# ---------------------------------------------------------------- wordmark "Timel" + ∞
FONT = TTFont(os.path.join(HERE, "SourceSerif4-Bold.woff2"))
UPM = FONT["head"].unitsPerEm
GS = FONT.getGlyphSet()
CMAP = FONT.getBestCmap()
HMTX = FONT["hmtx"]
TRACK = -0.5 / 46 * UPM          # letter-spacing -0.5px @ 46px

# ∞ dengan tebal-tipis ala serif: digambar sempit lalu ditarik melebar 2.4×
INF_PTS = "M628,650 C707.3,404.48 933,404.48 933,650 C933,895.52 707.3,895.52 628,650 C548.7,404.48 323,404.48 323,650 C323,895.52 548.7,895.52 628,650Z"
K, SW, IW, IH = 2.4, 2.8, 44.0, 23.0        # dalam px @ font 46px
IU = UPM / 46                               # px → unit font


def _inf_path():
    cw, ch = IW / K - SW, IH - SW

    def mp(m):
        x = (float(m.group(1)) - 323) / 610 * cw + SW / 2
        y = (float(m.group(2)) - 466) / 368 * ch + SW / 2
        return f"{x:.3f},{y:.3f}"
    return re.sub(r"(-?\d+\.?\d*),(-?\d+\.?\d*)", mp, INF_PTS)


INF_D = _inf_path()


def wordmark(color, x0=0.0, baseline=0.0, size=46.0):
    """SVG <g> wordmark. Asal (x0, baseline) dalam px; tinggi huruf mengikuti `size` (px font)."""
    s = size / UPM
    parts, pen_x = [], 0.0
    for ch in "Timel":
        g = CMAP[ord(ch)]
        pen = SVGPathPen(GS)
        GS[g].draw(TransformPen(pen, (1, 0, 0, -1, pen_x, 0)))
        parts.append(pen.getCommands())
        pen_x += HMTX[g][0] + TRACK
    glyphs = f'<path d="{" ".join(parts)}" fill="{color}"/>'
    inf_x = pen_x - TRACK + 3 * IU             # margin-left 3px
    inf = (f'<g transform="translate({inf_x:.2f},{-IH * IU:.2f}) scale({IU:.4f}) scale({K},1)">'
           f'<path d="{INF_D}" fill="none" stroke="{color}" stroke-width="{SW}" stroke-linejoin="round"/></g>')
    width = (inf_x + IW * IU) * s
    return f'<g transform="translate({x0:.3f},{baseline:.3f}) scale({s:.6f})">{glyphs}{inf}</g>', width


CAP = 0.66      # tinggi huruf kapital ≈ 0.66 em (Source Serif 4)


def svg(w, h, body, bg=None):
    b = f'<rect width="{w}" height="{h}" fill="{bg}"/>' if bg else ""
    return f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {w:.2f} {h:.2f}" width="{w:.0f}" height="{h:.0f}">{b}{body}</svg>'


def png(svgtext, path, w=None, h=None):
    cairosvg.svg2png(bytestring=svgtext.encode(), write_to=path, output_width=w, output_height=h)


def raster(svgtext, w, h):
    return Image.open(io.BytesIO(cairosvg.svg2png(bytestring=svgtext.encode(), output_width=w, output_height=h))).convert("RGBA")


def main():
    out = HERE
    # 1) Ikon
    icon = svg(1024, 1024, tile(24, 24, 976))
    open(os.path.join(out, "timeloo-icon.svg"), "w").write(icon)
    png(icon, os.path.join(out, "timeloo-icon-1024.png"), 1024, 1024)

    # 2) Wordmark & lockup (terang = teks gelap, gelap = teks terang)
    for name, color in (("", INK), ("-gelap", CREAM)):
        size = 46
        wm, ww = wordmark(color, 0, size * 0.98, size)
        h = size * 1.25
        open(os.path.join(out, f"timeloo-wordmark{name}.svg"), "w").write(svg(ww + 2, h, wm))
        t = 88
        wm2, ww2 = wordmark(color, t + 16, t / 2 + size * CAP / 2, size)
        open(os.path.join(out, f"timeloo-lockup{name}.svg"), "w").write(svg(t + 16 + ww2 + 2, t, tile(0, 0, t, edge=(color == INK)) + wm2))
    png(open(os.path.join(out, "timeloo-lockup.svg")).read(), os.path.join(out, "timeloo-lockup.png"), 1200)
    png(svg(1300, 360, f'<g transform="translate(40,40) scale(2.6)">{tile(0, 0, 88, edge=False)}{wordmark(CREAM, 104, 44 + 46 * CAP / 2, 46)[0]}</g>', bg=INK),
        os.path.join(out, "timeloo-lockup-gelap.png"))

    # 3) Ikon PC (Tauri)
    icons = os.path.join(ROOT, "desktop", "src-tauri", "icons")
    big = raster(icon, 1024, 1024)
    for name, s in [("32x32.png", 32), ("64x64.png", 64), ("128x128.png", 128), ("128x128@2x.png", 256), ("icon.png", 512),
                    ("Square30x30Logo.png", 30), ("Square44x44Logo.png", 44), ("Square71x71Logo.png", 71), ("Square89x89Logo.png", 89),
                    ("Square107x107Logo.png", 107), ("Square142x142Logo.png", 142), ("Square150x150Logo.png", 150),
                    ("Square284x284Logo.png", 284), ("Square310x310Logo.png", 310), ("StoreLogo.png", 50)]:
        raster(icon, s, s).save(os.path.join(icons, name))
    big.save(os.path.join(icons, "icon.ico"), sizes=[(16, 16), (24, 24), (32, 32), (48, 48), (64, 64), (128, 128), (256, 256)])
    big.save(os.path.join(icons, "icon.icns"))

    # 4) Gambar installer (NSIS: header 150×57, sidebar 164×314) — digambar 4× lalu diperkecil
    S = 4
    hdr_wm, hdr_w = wordmark(INK, 0, 0, 20)
    hdr = svg(150 * S, 57 * S, f'<g transform="scale({S})"><g transform="translate({150 - 12 - 34 - 10 - hdr_w:.2f},{28.5 + 20 * CAP / 2:.2f})">{hdr_wm}</g>{tile(150 - 12 - 34, 11.5, 34)}</g>', bg=CREAM)
    raster(hdr, 150 * S, 57 * S).resize((150, 57), Image.LANCZOS).convert("RGB").save(os.path.join(icons, "installer-header.bmp"))
    sb_wm, sb_w = wordmark(INK, 0, 0, 30)
    tag = ('<text x="82" y="218" text-anchor="middle" font-family="Source Serif 4, DejaVu Serif, serif" font-size="11" fill="#5F5B4E">'
           'jadwal &amp; task pribadi</text>')
    side = svg(164 * S, 314 * S, f'<g transform="scale({S})">{tile(37, 62, 90)}<g transform="translate({82 - sb_w / 2:.2f},{190})">{sb_wm}</g>{tag}'
               f'<rect y="304" width="164" height="10" fill="{ORANGE}"/></g>', bg=CREAM)
    raster(side, 164 * S, 314 * S).resize((164, 314), Image.LANCZOS).convert("RGB").save(os.path.join(icons, "installer-sidebar.bmp"))

    # 5) Logo untuk UI PC (sidebar/login/widget) dan halaman login server
    ui = os.path.join(ROOT, "desktop", "ui")
    open(os.path.join(ui, "logo.svg"), "w").write(svg(1024, 1024, tile(24, 24, 976)))
    open(os.path.join(ui, "logo-dark.svg"), "w").write(svg(1024, 1024, tile(24, 24, 976, edge=False)))
    for name, color in (("wordmark.svg", INK), ("wordmark-dark.svg", CREAM)):
        wm, ww = wordmark(color, 0, 46 * 0.98, 46)
        open(os.path.join(ui, name), "w").write(svg(ww + 2, 46 * 1.25, wm))
    srv = os.path.join(ROOT, "server", "app", "logo.svg")
    open(srv, "w").write(svg(1024, 1024, tile(24, 24, 976)))
    wm, ww = wordmark(INK, 0, 46 * 0.98, 46)
    open(os.path.join(ROOT, "server", "app", "wordmark.svg"), "w").write(svg(ww + 2, 46 * 1.25, wm))

    # 6) Android: wordmark sebagai VectorDrawable (header aplikasi)
    android_wordmark(os.path.join(ROOT, "app", "src", "main", "res", "drawable", "timeloo_wordmark.xml"))
    print("selesai")


def android_wordmark(path):
    """VectorDrawable 'Timel∞' (tinggi 46 unit). ∞ dibuat sebagai garis berkontras lewat group scaleX."""
    size = 46
    s = size / UPM
    parts, pen_x = [], 0.0
    for ch in "Timel":
        g = CMAP[ord(ch)]
        pen = SVGPathPen(GS)
        GS[g].draw(TransformPen(pen, (s, 0, 0, -s, pen_x * s, size * 0.98)))
        parts.append(pen.getCommands())
        pen_x += HMTX[g][0] + TRACK
    inf_x = (pen_x - TRACK) * s + 3
    w = inf_x + IW + 2
    h = size * 1.25
    top = size * 0.98 - IH
    xml = f'''<?xml version="1.0" encoding="utf-8"?>
<!-- Wordmark Timeloo (dibuat oleh branding/timeloo/make.py) -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="{w / h * 24:.2f}dp" android:height="24dp"
    android:viewportWidth="{w:.2f}" android:viewportHeight="{h:.2f}">
    <path android:fillColor="#141414" android:pathData="{" ".join(parts)}"/>
    <group android:translateX="{inf_x:.3f}" android:translateY="{top:.3f}" android:scaleX="{K}">
        <path android:strokeColor="#141414" android:strokeWidth="{SW}" android:strokeLineJoin="round" android:pathData="{INF_D}"/>
    </group>
</vector>
'''
    open(path, "w").write(xml)


if __name__ == "__main__":
    main()
