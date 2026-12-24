"use strict";
/* Pondasi yang terlihat: pita tanpa internet, Urungkan, Tempat sampah, Data dan cadangan. */

/* ------------------------------------------------------------------ pita status antrean */
function netBanner() {
  const parked = Store.parked(S).size, n = Store.unsent(S).length, bar = (b, t) => h("div", { class: "net", role: "status" }, icon("cloud"), h("span", {}, h("b", {}, b), " " + t));
  const many = `${n} perubahan menunggu, dikirim otomatis saat tersambung.`;
  if (UI.full) return bar("Penyimpanan PC penuh.", `${n} perubahan belum terkirim dan bisa hilang kalau Timeloo ditutup. Sambungkan internet dulu.`);
  if (UI.net === "offline") return bar("Tanpa internet.", n ? many : "Semua tetap bisa diubah, dikirim otomatis saat tersambung.");
  if (UI.net === "server") return bar("Server bermasalah.", n ? many : "Data di PC tetap bisa dipakai.");
  if (parked) return bar("Server perlu di-update.", `${parked} perubahan disimpan di PC dan dikirim setelah server diperbarui.`);
  return null;
}

/* ------------------------------------------------------------------ Urungkan (10 detik) */
let undoTimer = null;
function hideUndo() { clearTimeout(undoTimer); document.getElementById("undo").classList.remove("show"); }
function undoToast(msg, hnd, after) {
  const el = document.getElementById("undo");
  const btn = h("button", { onclick: () => { hideUndo(); Store.undo(S, hnd, Queue.inflight); if (after) after(); UI.open = S.tasks[UI.open] ? UI.open : null; applied(); render(true); toast("Dikembalikan."); } }, "Urungkan");
  el.replaceChildren(h("span", {}, msg), btn); el.classList.add("show");
  clearTimeout(undoTimer); undoTimer = setTimeout(hideUndo, 10_000);
}

/** Pita bawah yang sama untuk satu aksi lain, mis. pindah hari. */
function actToast(msg, label, fn) {
  const el = document.getElementById("undo"); el.replaceChildren(h("span", {}, msg), h("button", { onclick: () => { hideUndo(); fn(); } }, label)); el.classList.add("show");
  clearTimeout(undoTimer); undoTimer = setTimeout(hideUndo, 10_000);
}

/* ------------------------------------------------------------------ Tempat sampah */
function ago(ms) {
  const m = Math.floor((Date.now() - ms) / 60e3);
  return m < 2 ? "Baru saja" : m < 60 ? `${m} mnt lalu` : m < 1440 ? `${Math.floor(m / 60)} jam lalu` : `${Math.floor(m / 1440)} hari lalu`;
}
const needNew = (e) => (e.message === "Not Found" ? "Server perlu di-update supaya Tempat sampah bisa dipakai." : e.message);
async function loadTrash() {
  UI.trash = { ...(UI.trash || {}), busy: true };
  try { await Queue.flush(); const [items, conf] = await Promise.all([api("GET", "/v1/trash"), api("GET", "/v1/conflicts")]); UI.trash = { items, conf }; } catch (e) { UI.trash = { err: needNew(e) }; }
  render();
}
const TRASH_ICON = { project: "goals", plan: "projects", milestone: "goals", task: "check", block: "calendar", note: "doc", subtask: "check", repeat: "repeat" };
const FIELD = { title: "judul", name: "nama", notes: "catatan", due: "deadline", status: "status", start: "jam mulai", end: "jam selesai", target: "target", body: "isi", reason: "alasan", estimate_min: "durasi", priority: "kepentingan", complexity: "complexity", kind: "jenis", project_id: "Loop", plan_id: "project", milestone_id: "milestone", chase: "hari tagih", done: "selesai", done_at: "selesai", ring: "dering", ring_lead_min: "waktu dering", color: "warna", archived: "arsip", paused_until: "jeda", url: "alamat", freq: "ulangi", every: "tiap berapa", days: "hari", month_day: "tanggal", time: "jam", until: "sampai", start_date: "mulai", paused: "jeda" };
/** Nilai kolom untuk dibaca orang, bukan kode. */
function showVal(k, v) {
  if (v == null || v === "") return "kosong";
  if (typeof v === "boolean") return v ? "ya" : "tidak";
  if (k === "freq") return { day: "tiap hari", week: "tiap minggu", month: "tiap bulan" }[v] || v; if (k === "days") return joinDan(Repeat.days({ days: v }).map((d) => HARI[d]));
  if (k === "status") return (STATUS.find((s) => s[0] === v) || [0, v])[1];
  if (k === "priority") return IMPORTANCE[v] || v; if (k === "complexity") return COMPLEXITY[v] || v; if (k === "kind") return { work: "Kerja", reminder: "Pengingat", decision: "Keputusan", note: "Catatan", link: "Link" }[v] || v;
  const tb = { project_id: "projects", plan_id: "plans", milestone_id: "milestones" }[k]; if (tb) return (S[tb][v] || {}).name || (S[tb][v] || {}).title || "yang sudah dihapus";
  if (k === "start" || k === "end") return fmtWhen(new Date(v)); if (k === "done_at") return "ya"; if (/^\d{4}-\d\d-\d\d$/.test(v)) return fmtDate(v);
  if (k === "estimate_min") return jam(v);
  const s = String(v); return `“${s.length > 60 ? s.slice(0, 59) + "…" : s}”`;
}
function trashView() {
  const T0 = UI.trash || {}; if (!UI.trash) loadTrash();
  const call = (path) => async (e) => { e.target.disabled = true; try { await api("POST", path); await sync(); toast("Dipulihkan."); } catch (x) { toast(x.message); } loadTrash(); };
  const row = (ic, t, d, when, go) => h("div", { class: "trow" }, h("span", { class: "trow-i" }, icon(ic)), h("div", { class: "grow" }, h("b", {}, t), h("div", { class: "muted" }, d)), h("span", { class: "muted trow-w" }, when), h("button", { class: "btn", onclick: go }, "Pulihkan"));
  const local = Store.unsent(S).filter((o) => o.m === "DELETE" && o.l !== "Urungkan" && !/hydration|sleep/.test(o.p)); // dihapus saat offline
  const items = T0.items || [], conf = T0.conf || [];
  return h("div", {}, h("div", { class: "head" }, h("div", { class: "grow" }, h("h1", {}, "Tempat sampah"), h("div", { class: "head-s" }, "Terhapus permanen setelah 30 hari.")), h("button", { class: "btn", onclick: () => { UI.view = "settings"; render(true); } }, "Kembali")),
    T0.err ? h("div", { class: "hint" }, T0.err) : null,
    local.length || items.length ? h("div", { class: "lcard" }, local.map((o) => row("check", o.l || "Item", "Belum terkirim ke server", ago(o.t), () => { Store.undo(S, { ops: [o], log: [[]] }, Queue.inflight); applied(); render(true); })),
      items.map((x) => row(TRASH_ICON[x.kind] || "doc", x.title, x.detail, ago(x.deleted_at), call(`/v1/trash/${encodeURIComponent(x.batch)}/restore`))))
      : T0.items ? h("div", { class: "empty-card" }, h("b", {}, "Kosong"), h("span", { class: "muted" }, "Yang dihapus dalam 30 hari terakhir muncul di sini.")) : T0.err ? null : h("div", { class: "muted" }, "Memuat…"),
    conf.length ? h("section", { class: "lsec" }, h("div", { class: "lsec-h" }, h("h2", {}, "Versi lain"), h("span", { class: "muted" }, "Diubah di dua perangkat, yang terakhir dipakai")),
      h("div", { class: "lcard" }, conf.map((c) => row("doc", c.title, `Versi ${c.device || "perangkat lain"}: ${Object.entries(c.fields).filter(([k]) => FIELD[k]).map(([k, v]) => `${FIELD[k]} ${showVal(k, v)}, sekarang ${showVal(k, (c.current || {})[k])}`).join("; ")}`, ago(c.created_at), call(`/v1/conflicts/${encodeURIComponent(c.id)}/restore`))))) : null);
}

/* ------------------------------------------------------------------ Settings: Cicil, Data dan cadangan */
function cicilSettings() {
  const o = cicilOpts(), t = (m) => `${pad(Math.floor(m / 60))}:${pad(m % 60)}`;
  const inp = (key, val, label) => h("input", { class: "input snum", style: { width: "76px" }, value: t(val), "aria-label": label, onchange: (e) => {
    const m = /^(\d{1,2})[:.]?(\d{2})?$/.exec(e.target.value.trim()), v = m ? Number(m[1]) * 60 + Number(m[2] || 0) : -1;
    if (v < 0 || v > 1410 || Number(m[2] || 0) > 59) toast("Isi jam, mis. 19:00"); else if (S.v9 === false) toast("Server perlu di-update supaya Cicil bisa dipakai."); else setPref(key, v); render(true); } });
  return sgroup("Cicil", [srow("Jam mulai hari kerja", "Dipakai saat Timeloo mengusulkan sesi. Panjang sesi dan hari diingat dari layar Cicil.", inp("cicil.weekday_start", o.weekday_start, "Jam mulai hari kerja")),
    srow("Jam mulai Sabtu dan Minggu", "Sesi mundur 30 menit kalau jamnya sudah terisi, paling malam sampai 22.00.", inp("cicil.weekend_start", o.weekend_start, "Jam mulai akhir pekan"))]);
}
async function loadBackup() {
  UI.backup = { ...(UI.backup || {}), busy: true };
  try { const [st, tr] = await Promise.all([api("GET", "/v1/backup/status"), api("GET", "/v1/trash")]); UI.backup = { st, trash: tr.length }; }
  catch (e) { UI.backup = { err: e.message === "Not Found" ? "Server perlu di-update supaya status cadangan terlihat." : "Status cadangan belum bisa dibaca. " + e.message }; }
  if (UI.view === "settings") render();
}
async function backupNow() {
  const before = UI.backup && UI.backup.st && UI.backup.st.last_local;
  try { await api("POST", "/v1/backup/run"); } catch (e) { toast(e.message === "Not Found" ? "Server perlu di-update dulu." : e.message); return; }
  toast("Cadangan sedang dibuat di server.");
  for (const s of [5, 15, 40]) setTimeout(async () => { if (UI.backup && UI.backup.st && UI.backup.st.last_local !== before) return; await loadBackup(); if (UI.backup.st && UI.backup.st.last_local !== before) toast("Cadangan baru selesai."); }, s * 1000);
}
async function exportAll() {
  let text; try { text = JSON.stringify(await api("GET", "/v1/export"), null, 1); } catch (e) { toast(e.message === "Not Found" ? "Server perlu di-update dulu." : e.message); return; }
  if (TAURI) { TAURI.invoke("save_export", { text }).then((p) => toast(`Tersimpan di ${p}`)).catch((e) => toast(String(e))); return; }
  const url = URL.createObjectURL(new Blob([text], { type: "application/json" })), a = h("a", { href: url, download: `timeloo-${today()}.json` });
  document.body.append(a); a.click(); a.remove(); setTimeout(() => URL.revokeObjectURL(url), 10_000);
}
function backupGroup() {
  if (!UI.backup || (UI.backupAt || 0) < Date.now() - 60e3) { UI.backupAt = Date.now(); loadBackup(); }
  const { st, err, trash } = UI.backup || {}, now = Date.now() / 1000, dt = (t) => fmtWhen(new Date(t * 1000)), chip = (ok) => h("span", { class: "hchip " + (ok ? "ok" : "warn") }, icon(ok ? "check" : "warn"), ok ? "Aman" : "Perlu dicek");
  const fresh = st && st.last_local && now - st.last_local < 36 * 3600, off = st && st.last_offsite && now - st.last_offsite < 36 * 3600;
  const where = !st ? "" : off ? "tersimpan di VPS dan di luar VPS" : st.offsite_configured ? "salinan di luar VPS belum terkirim" : "baru tersimpan di VPS, belum ada salinan di luar";
  const wait = err || "Memuat…", tested = st && st.last_restore_test && fmtDate(isoDate(new Date(st.last_restore_test * 1000)));
  return sgroup("Data dan cadangan", [
    srow("Cadangan terakhir", !st ? wait : [st.last_local ? `${dt(st.last_local)}, ${where}` : "Belum pernah dibuat", st.error].filter(Boolean).join(". "), st ? chip(fresh && off && !st.error) : null),
    srow("Uji pulih terakhir", !st ? wait : st.restore_ok === false ? `Uji terakhir gagal${tested ? `, terakhir berhasil ${tested}` : ""}` : tested ? `${tested}, semua data terbaca` : "Belum pernah diuji", st ? chip(st.restore_ok && now - st.last_restore_test < 10 * 86400) : null),
    srow("Pemantauan server", "Kabari di HP kalau server mati lebih dari 5 menit. Dijalankan dan diatur di aplikasi HP.", h("span", { class: "muted" }, "Di HP")),
    srow("Tempat sampah", trash == null ? "Disimpan 30 hari" : `${trash} item, disimpan 30 hari`, h("button", { class: "btn", onclick: () => { UI.view = "trash"; UI.trash = null; render(true); } }, "Buka")),
  ], h("div", { class: "row", style: { marginTop: "14px" } }, h("button", { class: "btn primary", onclick: backupNow }, "Cadangkan sekarang"), h("button", { class: "btn", onclick: exportAll }, "Unduh semua data")));
}
