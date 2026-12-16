/* Alarm akhir fase Pomodoro: muncul di atas semua jendela, berbunyi sampai ditutup (maks. 20 detik). */
const T = window.__TAURI__;
const $ = (id) => document.getElementById(id);
const close = (action) => T && T.core.invoke("pomo_alert_close", { action });

function show(a) {
  if (!a) return;
  const breakStarted = a.phase === "break" || a.phase === "long";
  $("label").textContent = breakStarted ? "FOKUS SELESAI" : "ISTIRAHAT SELESAI";
  $("title").textContent = breakStarted ? (a.phase === "long" ? "Istirahat panjang dulu~" : "Istirahat dulu~") : "Waktunya fokus lagi";
  $("sub").textContent = a.body;
  // baris Toki di sprite: 7 = istirahat (ocha), 3 = fokus
  $("toki").style.backgroundPosition = `0 ${breakStarted ? -280 : -120}px`;
  $("skip").textContent = "Lewati";
  $("skip").title = breakStarted ? "Langsung fokus lagi" : "Langsung istirahat";
  $("ok").focus();
}

$("ok").onclick = () => close("ok");
$("skip").onclick = () => close("skip");
$("stop").onclick = () => close("stop");
window.addEventListener("keydown", (e) => { if (e.key === "Escape" || e.key === "Enter") close("ok"); });
if (T) {
  T.core.invoke("pomo_alert_info").then(show).catch(() => {});
  T.event.listen("pomo-alert", (e) => show(e.payload));
}
