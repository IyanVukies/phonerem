"use strict";
/* Ikon Timeloo di dalam teks. Satu keluarga dengan ikon sidebar: garis 2 px, ujung bulat, diisi warna tipis.
   Dipakai sebagai huruf: `${GL.tomat} 3` → h() menggantinya dengan gambar. Hurufnya dari Private Use Area, jadi emoji yang diketik pengguna tidak ikut berubah. */
const GL = { tomat: "\uE001", kerja: "\uE002", ring: "\uE003", flag: "\uE004", play: "\uE005", warn: "\uE006", ok: "\uE007", x: "\uE008", redo: "\uE009" };
const GL_ART = {
  tomat: '<path class="f" d="M12 7.5c4.8-1.6 9 1.2 9 6 0 4.700-3.800 7.500-9 7.500s-9-2.800-9-7.500c0-4.800 4.200-7.600 9-6z"/><path d="M12 7.500c-1.500-2-3.500-2.500-5-2M12 7.500c1.500-2 3.500-2.500 5-2M12 7.500V3"/>',
  kerja: '<path class="f" d="M4 20l1-4.500L16 4.500a2.100 2.100 0 0 1 3 0l.5.5a2.100 2.100 0 0 1 0 3L8.500 19z"/><path d="M14 6.500l3.500 3.500"/>',
  ring: '<path class="f" d="M6 9a6 6 0 0 1 12 0c0 6 2.500 8 2.500 8h-17S6 15 6 9z"/><path d="M10 20.500a2.200 2.200 0 0 0 4 0"/>',
  flag: '<path class="f" d="M6 4.500c4-2 7 2 12 0v9c-5 2-8-2-12 0z"/><path d="M6 21V4"/>',
  play: '<path class="f" d="M8 5.500v13a.8.8 0 0 0 1.200.7l10-6.500a.8.8 0 0 0 0-1.400l-10-6.500A.8.8 0 0 0 8 5.500z"/>',
  warn: '<path class="f" d="M10.800 4.500 3 18.300A1.400 1.400 0 0 0 4.200 20.400h15.600a1.400 1.400 0 0 0 1.200-2.100L13.200 4.500a1.400 1.400 0 0 0-2.400 0z"/><path d="M12 10v3.500M12 17v.01"/>',
  ok: '<path d="M5 12.500l4.500 4.500L19 7.500"/>', x: '<path d="M6.500 6.500l11 11M17.500 6.500l-11 11"/>', redo: '<path d="M4.500 12a7.500 7.500 0 1 0 2.400-5.500L4 9M4 4.500V9h4.500"/>',
};
const GL_RE = /([\uE001-\uE009])/, GL_NAME = Object.fromEntries(Object.entries(GL).map(([k, v]) => [v, k]));
/** Teks → simpul teks dan ikon. Pembaca layar hanya membaca teksnya. */
function glyphs(s) {
  s = String(s); if (!GL_RE.test(s)) return [document.createTextNode(s)];
  return s.split(GL_RE).filter(Boolean).map((t) => { const n = GL_NAME[t]; if (!n) return document.createTextNode(t); const i = document.createElement("span"); i.className = "gl gl-" + n; i.setAttribute("aria-hidden", "true");
    i.innerHTML = `<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">${GL_ART[n]}</svg>`; return i; });
}
/* Lama balasan Toki muncul huruf demi huruf (chat.js), sekaligus lama bunyinya (sfx.js). */
const STILL = window.matchMedia("(prefers-reduced-motion: reduce)").matches;
const talkMs = (text) => (STILL ? 0 : Math.min(1800, 150 + text.length * 17)); // sekitar 60 huruf per detik, paling lama 1,8 detik
