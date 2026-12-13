"use strict";
/* Title bar sendiri untuk jendela tanpa bingkai bawaan Windows (hanya di aplikasi Tauri). */
(function () {
  const T = window.__TAURI__;
  if (!T || !T.window) return;
  const win = T.window.getCurrentWindow();
  document.documentElement.classList.add("framed");
  const bar = document.getElementById("titlebar");
  bar.hidden = false;
  const MAX = '<svg width="10" height="10" viewBox="0 0 10 10" aria-hidden="true"><rect x="0.5" y="0.5" width="9" height="9" rx="1.5" fill="none" stroke="currentColor" stroke-width="1.1"/></svg>';
  const RESTORE = '<svg width="10" height="10" viewBox="0 0 10 10" aria-hidden="true"><rect x="0.5" y="2.5" width="7" height="7" rx="1.2" fill="none" stroke="currentColor" stroke-width="1.1"/><path d="M2.5 2.5V1.8A1.3 1.3 0 0 1 3.8 0.5h4.4a1.3 1.3 0 0 1 1.3 1.3v4.4a1.3 1.3 0 0 1-1.3 1.3H7.5" fill="none" stroke="currentColor" stroke-width="1.1"/></svg>';
  const maxBtn = document.getElementById("tb-max");
  const sync = async () => {
    const m = await win.isMaximized().catch(() => false);
    maxBtn.innerHTML = m ? RESTORE : MAX;
    maxBtn.setAttribute("aria-label", m ? "Kembalikan ukuran" : "Perbesar");
    maxBtn.title = maxBtn.getAttribute("aria-label");
    document.documentElement.classList.toggle("maximized", m);
  };
  document.getElementById("tb-min").onclick = () => win.minimize();
  maxBtn.onclick = () => win.toggleMaximize();
  document.getElementById("tb-close").onclick = () => win.close(); // ditangkap Rust: sembunyikan ke tray
  win.onResized(sync);
  sync();
})();
