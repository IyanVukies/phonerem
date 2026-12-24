"use strict";
/* Tampilan task berulang, kapasitas harian, dan angka mingguan. Rumus ada di repeat.js dan plan.js. */

/* ------------------------------------------------------------------ berulang */
const repOk = () => { if (S.rep === false) { toast("Server perlu di-update supaya task bisa diulang."); return false; } return true; };
const ruleOf = (t) => (t && t.repeat_id && S.repeats[t.repeat_id]) || null;
const repIcon = (t) => (t && t.repeat_id ? h("span", { class: "rep", svg: ICON.repeat, title: ruleOf(t) ? Repeat.label(ruleOf(t)) : "Berulang", role: "img", "aria-label": "Berulang" }) : null);
const rulesOf = (loopId) => Object.values(S.repeats).filter((r) => (loopId ? r.project_id === loopId : !(S.projects[r.project_id] || {}).archived) && !(r.until && r.until < today())).sort((a, b) => a.title.localeCompare(b.title));
/** Panel task tetap terbuka di pengulangan yang masih ada setelah aturannya berubah. */
const keepOpen = (rid) => { if (UI.open && !S.tasks[UI.open]) UI.open = (tasks().find((t) => t.repeat_id === rid && t.status !== "done") || {}).id || null; };

/** Isian aturan. v = { freq, every, days, month_day, time, until }, from = tanggal paling awal. o: { none, noTime }. get() → aturan, false = salah isi, null = Tidak. */
function repeatForm(v, from, o = {}) {
  v = { every: 1, days: [Repeat.dow(from)], month_day: Number(from.slice(8)), time: null, until: null, ...v }; let more = v.every > 1;
  const UNIT = { day: "hari", week: "minggu", month: "bulan" }, el = h("div", { class: "rep-form" });
  const num = (k, max, label) => h("input", { class: "input", type: "number", min: "1", max: String(max), value: String(v[k]), "aria-label": label, oninput: (e) => { v[k] = Number(e.target.value); hint(); } });
  const every = num("every", 12, "Tiap berapa"), md = num("month_day", 31, "Tanggal"), note = h("div", { class: "muted small" });
  const time = h("input", { class: "input", value: v.time || "", placeholder: "hh:mm", inputmode: "numeric", "aria-label": "Jam pengulangan (hh:mm)", oninput: hint });
  const until = datePicker(v.until, (d) => { v.until = d; hint(); }, { clear: true, placeholder: "Boleh kosong", label: "Sampai" });
  const read = () => {
    const r = { freq: v.freq, every: v.every, days: v.freq === "week" ? v.days : [], month_day: v.freq === "month" ? v.month_day : null, time: v.time, until: v.until }, ok = (n, hi) => Number.isInteger(n) && n >= 1 && n <= hi;
    if (!ok(r.every, 12)) return "Isi angka 1 sampai 12.";
    if (r.freq === "month" && !ok(r.month_day, 31)) return "Isi tanggal 1 sampai 31.";
    if (!o.noTime) { const s = time.value.trim(), p = s ? parseTyped("1/1/2030", s) : null; if (p && p.error) return p.error; r.time = p ? `${pad(p.date.getHours())}:${pad(p.date.getMinutes())}` : null; }
    if (!Repeat.first({ ...r, start_date: from }, from)) return "Tidak ada tanggal yang cocok sebelum batasnya.";
    return r;
  };
  function hint() { if (!v.freq) return; const r = read(); note.textContent = typeof r === "string" ? r : `${Repeat.label(r)}. ${o.word || "Mulai"} ${fmtDate(Repeat.first({ ...r, start_date: from, ...(o.anchor ? { start_date: o.anchor } : {}) }, from) || from)}.`; }
  const set = (f) => () => { if (f && !repOk()) return; v.freq = f; paint(); };
  function paint() {
    hint();
    swapKids(el, h("div", { class: "pills" + (o.none ? " tight" : "") }, o.none ? pill("Tidak", !v.freq, set(null)) : null, [["day", "Tiap hari"], ["week", "Tiap minggu"], ["month", "Tiap bulan"]].map(([f, l]) => pill(l, v.freq === f, set(f)))),
      ...(!v.freq ? [] : [
        v.freq === "week" ? h("div", { class: "pills days7", role: "group", "aria-label": "Hari" }, DAY_ORDER.map((k) => pill(HARI[k], v.days.includes(k), () => { const d = v.days.includes(k) ? v.days.filter((x) => x !== k) : [...v.days, k].sort(); if (d.length) v.days = d; else toast("Pilih minimal satu hari."); paint(); }))) : null,
        v.freq === "month" ? h("div", { class: "row" }, h("span", {}, "Tanggal"), md, h("span", { class: "muted small" }, "31 = hari terakhir bulan")) : null,
        more ? h("div", { class: "row" }, h("span", {}, "Tiap"), every, h("span", {}, UNIT[v.freq] + " sekali")) : null,
        h("div", { class: o.noTime ? "" : "grid2" }, o.noTime ? null : field("Jam, boleh kosong", time), h("div", { class: "field" }, h("span", {}, "Sampai, boleh kosong"), until)),
        h("div", { class: "row" }, h("div", { class: "grow" }, note), more ? null : h("button", { type: "button", class: "linkbtn small", onclick: () => { more = true; paint(); } }, "Lainnya"))].filter(Boolean)));
  }
  paint();
  return { el, get: () => { if (!v.freq) return null; const r = read(); if (typeof r === "string") { toast(r); return false; } return r; } };
}
/** Kolom aturan baru dari sebuah task. */
const ruleBody = (t, r, start, ring = {}) => ({ id: Store.newId("pcr"), ...Object.fromEntries(Repeat.COPY.map((k) => [k, t[k] ?? null])), notes: t.notes || "", priority: t.priority || 2, kind: t.kind || "reminder", ring: true, ring_lead_min: 10, ...ring, ...r, start_date: start });
/** Panel task → Ulangi. r = aturan yang sudah ada (dari daftar Berulang: t kosong, judul ikut bisa diubah). */
function repeatModal(t, r = ruleOf(t)) {
  if (!repOk()) return;
  const now = new Date(), nb = t && nextBlock(t.id), base = nb && bStart(nb) > now ? isoDate(bStart(nb)) : t && t.due && t.due > today() ? t.due : today();
  const f = repeatForm(r ? { ...r, days: Repeat.days(r).length ? Repeat.days(r) : [Repeat.dow(r.start_date)], month_day: r.month_day || Number(r.start_date.slice(8)) } : { freq: "week", time: nb ? hm(bStart(nb)).replace(".", ":") : null }, r ? today() : base, r ? { word: "Berikutnya", anchor: r.start_date } : {});
  const name = r && !t ? h("input", { class: "input", id: "rep-name", value: r.title }) : null;
  const go = () => {
    const v = f.get(); if (!v) return;
    if (r) {
      const ch = Object.fromEntries(Object.entries({ ...v, ...(name && name.value.trim() ? { title: name.value.trim() } : {}) }).filter(([k, x]) => (k === "days" ? x.join() !== Repeat.days(r).join() : (x ?? null) !== (r[k] ?? null)))); m.close();
      if (Object.keys(ch).length) { undoToast(`Pengulangan diubah. ${Repeat.label({ ...r, ...ch })}`, write(W("PATCH", "/v1/repeats/" + r.id, ch, r.title))); keepOpen(r.id); }
      render(true); return;
    }
    let first = Repeat.first({ ...v, start_date: base }, base);
    if (v.time && !nb && Repeat.span({ time: v.time }, first).start_ts * 1000 <= Date.now()) first = Repeat.first({ ...v, start_date: base }, Repeat.add(base, 1)); // jamnya hari ini sudah lewat
    if (!first) { toast("Tidak ada tanggal yang cocok sebelum batasnya."); return; }
    const b = ruleBody(t, v, first, nb ? { ring: nb.ring, ring_lead_min: nb.ring_lead_min } : {}), sp = v.time && Repeat.span(b, first); m.close();
    // sesi yang sudah ada dipakai sebagai yang pertama, jadi harinya disamakan dulu
    write([nb && sp && (sp.start_ts !== nb.start_ts || sp.end_ts !== nb.end_ts) ? W("PATCH", "/v1/blocks/" + nb.id, { start: sp.start, end: sp.end }, t.title) : null, W("POST", "/v1/repeats", { ...b, task_id: t.id }, t.title)]);
    toast(`${Repeat.label(v)}. Mulai ${fmtDate(first)}.`); render(true);
  };
  const m = sheet(r && !t ? "Ubah pengulangan" : "Ulangi", 460, () => [name ? field("Judul", name) : h("div", { class: "muted" }, (t || r).title), f.el,
    h("div", { class: "row" }, r ? h("button", { class: "btn danger", onclick: () => { m.close(); stopRepeat(r); } }, "Hentikan") : null, h("span", { class: "grow" }), h("button", { class: "btn", onclick: () => m.close() }, "Batal"), h("button", { class: "btn primary", onclick: go }, "Simpan"))]);
}
function stopRepeat(r) { undoToast(`“${r.title}” tidak diulang lagi`, write(W("DELETE", "/v1/repeats/" + r.id, undefined, r.title))); keepOpen(r.id); render(true); }
/** Baris "Ulangi" di panel task. */
const repeatField = (t) => (t.status === "done" && !ruleOf(t) ? null : h("div", { class: "field" }, h("span", {}, "Ulangi"),
  h("button", { type: "button", class: "input pick-btn", "aria-label": "Ulangi", onclick: () => repeatModal(t) }, h("span", { class: "chev", svg: ICON.repeat }), h("span", { class: "grow" + (ruleOf(t) ? "" : " muted") }, ruleOf(t) ? Repeat.label(ruleOf(t)) + (ruleOf(t).paused ? ", dijeda" : "") : "Tidak"))));

/** Mengubah pengulangan: yang ini saja (one), atau aturannya juga (rule). Task biasa langsung diubah. */
function askScope(t, rule, one) {
  const r = ruleOf(t); if (!r || t.status === "done" || !Object.keys(rule).length) { write(one); return render(true); }
  // aturan tidak menyentuh pengulangan yang pernah diubah sendiri atau yang harinya sudah lewat, jadi yang ini diubah langsung
  const direct = t.repeat_own || t.repeat_date < today();
  const m = sheet("Ubah yang mana?", 440, () => [h("div", { class: "muted" }, `“${r.title}” diulang ${low1(Repeat.label(r))}. Pilihan kedua mengubah semua yang belum selesai mulai hari ini.`),
    h("div", { class: "row" }, h("button", { class: "btn ghost", onclick: () => m.close() }, "Batal"), h("span", { class: "grow" }), h("button", { class: "btn", onclick: () => { m.close(); write(one); render(true); } }, "Yang ini saja"),
      h("button", { class: "btn primary", onclick: () => { m.close(); undoToast("Pengulangan diubah", write([W("PATCH", "/v1/repeats/" + r.id, rule, r.title), direct ? one : null])); keepOpen(r.id); render(true); } }, "Ini dan berikutnya"))]);
}
const low1 = (s) => s[0].toLowerCase() + s.slice(1);
const patchAsk = (t, ch) => askScope(t, Object.fromEntries(Object.entries(ch).filter(([k]) => Repeat.COPY.includes(k))), patchTask(t, ch));
function deleteTask(t) {
  const one = () => { UI.open = null; write(W("DELETE", "/v1/tasks/" + t.id, undefined, t.title), `Task “${t.title}” dihapus`); render(true); }, r = ruleOf(t);
  if (!r || t.status === "done") return one();
  const m = sheet(`Hapus “${t.title}”?`, 440, () => [h("div", { class: "muted" }, `Diulang ${low1(Repeat.label(r))}. Kalau dihentikan, yang belum selesai ikut terhapus dan riwayat yang selesai tetap ada.`),
    h("div", { class: "row" }, h("button", { class: "btn ghost", onclick: () => m.close() }, "Batal"), h("span", { class: "grow" }), h("button", { class: "btn", onclick: () => { m.close(); one(); } }, "Yang ini saja"), h("button", { class: "btn danger", onclick: () => { UI.open = null; m.close(); stopRepeat(r); } }, "Hentikan pengulangan"))]);
}
/** Halaman Loop → Berulang (n). */
function repeatsModal(loopId) {
  const m = sheet("Berulang", 600, () => { const l = rulesOf(loopId);
    return [h("div", { class: "lcard" }, l.map((r) => { const nx = !r.paused && Repeat.first(r, today());
      return h("div", { class: "rep-row" }, h("div", { class: "grow" }, h("b", {}, r.title), h("div", { class: "muted small" }, Repeat.label(r)), h("div", { class: "muted small" }, r.paused ? "Dijeda" : nx ? `Berikutnya ${fmtDate(nx)}` : "Tidak ada lagi")),
        h("button", { class: "btn", onclick: () => { write(W("PATCH", "/v1/repeats/" + r.id, { paused: !r.paused }, r.title)); m.paint(); } }, r.paused ? "Lanjut" : "Jeda"),
        h("button", { class: "btn", onclick: () => repeatModal(null, S.repeats[r.id]) }, "Ubah"), h("button", { class: "btn danger", onclick: () => { m.close(); stopRepeat(r); } }, "Hentikan")); })),
    l.length ? null : h("div", { class: "muted" }, "Belum ada yang diulang."), h("div", { class: "row end" }, h("button", { class: "btn", onclick: () => m.close() }, "Tutup"))]; });
}
const repeatsLink = (loopId) => { const n = rulesOf(loopId).length; return n ? h("button", { class: "linkbtn", onclick: () => repeatsModal(loopId) }, `Berulang (${n})`) : null; };

/* ------------------------------------------------------------------ kapasitas harian */
const waitIds = () => Object.values(S.tasks).filter(Stale.isWaiting).map((t) => t.id);
const dayLoads = (extra = [], except) => Plan.loads([...Object.values(S.blocks).filter((b) => b.id !== except), ...extra], waitIds());
/** Menit jadi angka jam tanpa satuan: 330 → "5,5". */
const jamN = (m) => String(Math.round(m / 6) / 10).replace(".", ",");
/** Sesi baru membuat harinya lewat batas (more = sesi lain yang belum tersimpan) → { text, alt }; alt = hari terdekat berikutnya di jam yang sama yang muat dan kosong. */
function capCheck(start, min, except, more = []) {
  const o = cicilOpts(), date = isoDate(start), cap = Plan.cap(date, o); if (!cap) return null;
  const at = (d) => ({ task_id: null, start_ts: d / 1000, end_ts: d / 1000 + min * 60 }), had = dayLoads(more, except), used = had[date] || 0, total = dayLoads([...more, at(start)], except)[date] || 0; if (total <= cap) return null;
  let alt = null;
  for (let i = 1; i <= 14 && !alt; i++) { const d = addDays(start, i), k = isoDate(d), c = Plan.cap(k, o), x = at(d); if (d > new Date() && (!c || (dayLoads([...more, x], except)[k] || 0) <= c) && !clashes(x.start_ts, x.end_ts, except).length && !more.some((m) => m.start_ts < x.end_ts && x.start_ts < m.end_ts)) alt = d; }
  return { alt, text: `${used ? `${fmtDate(date)} sudah ${jam(used)}. Dengan ini` : `Dengan ini ${fmtDate(date)}`} jadi ${jamN(total)} dari ${jamN(cap)} jam.` };
}
/** Peringatan di dalam dialog atau panel. get() → [mulai, menit, kecuali] atau null; move(Date) memindah pilihannya. */
function capBox(get, move) {
  const el = h("div", { class: "cap-box" });
  el.refresh = () => { const a = get(), c = a && a[0] > new Date() && capCheck(...a); el.replaceChildren(...(c ? [h("span", { class: "grow" }, c.text), c.alt ? h("button", { type: "button", class: "btn", onclick: () => { move(c.alt); el.refresh(); } }, `Pindah ke ${fmtDate(isoDate(c.alt))}`) : null].filter(Boolean) : [])); return el; };
  return el.refresh();
}
/** Setelah menyeret di Calendar: sudah disimpan, tinggal dipindah kalau mau. */
function capToast(c, blockId, min) {
  if (!c) return; if (!c.alt) { toast(c.text); return; }
  actToast(c.text, `Pindah ke ${fmtDate(isoDate(c.alt))}`, () => { if (S.blocks[blockId]) write(W("PATCH", "/v1/blocks/" + blockId, { start: iso(c.alt), end: iso(new Date(c.alt.getTime() + min * 60e3)) }, blockName(S.blocks[blockId]))); UI.week = mondayOf(c.alt); render(true); });
}
function capSettings() {
  const o = cicilOpts(), inp = (key, val, label) => h("label", { class: "row muted" }, h("input", { class: "input snum", style: { width: "76px" }, inputmode: "decimal", value: jamN(val), "aria-label": label, onchange: (e) => {
    const s = e.target.value.trim().replace(",", "."), v = Math.round(Number(s) * 60);
    if (!s || !(v >= 0 && v <= 1440)) toast("Isi jam 0 sampai 24."); else if (S.rep === false) toast("Server perlu di-update supaya kapasitas bisa diatur."); else setPref(key, v); render(true); } }), "jam");
  return sgroup("Kapasitas harian", [srow("Hari kerja", "Dipakai saat mengusulkan jadwal dan memberi peringatan. 0 = tanpa batas.", inp("cap.weekday", o.cap_weekday, "Kapasitas hari kerja")), srow("Akhir pekan", "Sabtu dan Minggu.", inp("cap.weekend", o.cap_weekend, "Kapasitas akhir pekan"))]);
}

/* ------------------------------------------------------------------ angka mingguan (langkah pertama Tinjauan) */
/** sunday = kunci minggu tinjauan (reviewWeek). */
function weekStats(sunday) {
  // pengulangan yang terlewat tidak ada lagi di sini, tapi fokusnya tetap milik Loop aturannya (id: rt-<aturan>-<tanggal>)
  const gone = Object.values(S.focus).filter((f) => f.task_id && !S.tasks[f.task_id]).map((f) => [f.task_id, S.repeats[(/^rt-(.+)-\d{8}$/.exec(f.task_id) || [])[1]]]).filter(([, r]) => r).map(([id, r]) => ({ id, project_id: r.project_id, status: "todo" }));
  return Plan.week([...Object.values(S.tasks), ...gone], Object.values(S.focus), Object.values(S.projects), Plan.addDays(sunday, -6));
}
function weekCard(w) {
  const top = Math.max(1, ...w.loops.map((l) => l.minutes)), num = (label, now, prev) => h("div", { class: "wk-n" }, h("span", { class: "muted" }, label), h("b", {}, now), h("span", { class: "muted" }, `minggu lalu ${prev}`));
  return [h("div", { class: "wk-ns" }, num("Task selesai", w.done, w.done_prev), num("Fokus tercatat", jam(w.focus_min), jam(w.focus_prev))),
    w.loops.length ? h("div", { class: "wk-ls" }, w.loops.map((l) => { const p = S.projects[l.id]; return h("div", { class: "wk-l" }, h("span", { class: "ellip" }, p ? p.name : "Umum"), h("span", { class: "wk-bar" }, h("i", { style: { width: Math.max(2, Math.round((l.minutes / top) * 100)) + "%", background: p ? safeColor(p.color) : "#B8B3A4" } })), h("span", { class: "muted" }, jam(l.minutes))); })) : null];
}
