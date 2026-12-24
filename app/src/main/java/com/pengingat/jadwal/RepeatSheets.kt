package com.pengingat.jadwal

import android.app.AlertDialog
import android.app.TimePickerDialog
import android.graphics.Color
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject

/** Lembar task berulang, peringatan kapasitas, dan angka mingguan. Kontrak: docs/berulang-kapasitas.md. */

/** false + pemberitahuan kalau servernya belum mengenal task berulang. */
fun Screen.repeatServer(): Boolean {
    if (Cloud.api(this) >= 10) return true
    toast(if (Cloud.rev(this) == 0L) "Sinkron sekali dulu, lalu coba lagi." else "Server perlu di-update supaya task bisa diulang.")
    return false
}

/** Pertanyaan "yang ini saja" atau semuanya; menutup lembar = tidak jadi. */
fun Screen.askScope(title: String, all: String, only: () -> Unit, run: () -> Unit) {
    val sh = Sheet(this, title); val stop = all.startsWith("Hentikan")
    sh.footer(smallButton("Yang ini saja", primary = stop) { sh.dismiss(); only() }, smallButton(all, primary = !stop) { sh.dismiss(); run() })
    sh.show()
}

fun Screen.askDelete(t: Cloud.Task) = askScope("Hapus “${t.title}”?", "Hentikan pengulangan", { act({ undoable(Cloud.deleteTask(this, t.id)) }) }) { act({ undoable(Cloud.deleteRepeat(this, t.repeatId!!)) }) }

/** Sesi task yang akan datang, kalau ada. */
private fun Screen.upcoming(taskId: String) = Cloud.blocks(this).filter { it.taskId == taskId && it.endTs * 1000 > System.currentTimeMillis() }.minByOrNull { it.startTs }

/** Tebakan awal dari jadwal atau deadline task-nya: tiap minggu di hari dan jam itu. */
fun Screen.suggestRule(t: Cloud.Task): Repeat.Rule {
    val b = upcoming(t.id); val today = Repeat.today(); val d = b?.let { Repeat.today(it.startTs * 1000) } ?: t.due?.takeIf { it >= today } ?: today
    val time = b?.let { ((it.startTs + 7 * 3600) % 86400 / 60).toInt().let { m -> "%02d:%02d".format(m / 60, m % 60) } }
    return Repeat.Rule("week", days = setOf(Plan.dow(d)), monthDay = d.takeLast(2).toInt(), time = time, start = d)
}

/** Task yang ada menjadi pengulangan pertama; sesi yang sudah terpasang digeser ke jam aturannya. */
fun Screen.makeRepeat(taskId: String, r0: Repeat.Rule) {
    val t = Cloud.tasks(this).firstOrNull { it.id == taskId } ?: return; val now = System.currentTimeMillis(); val b = upcoming(taskId)
    // jam hari ini sudah lewat dan belum terjadwal: mulai besok, supaya tidak langsung ditanya "sudah?"
    val r = if (r0.time != null && b == null && r0.start == Repeat.today() && Repeat.atMs(r0.start, r0.time) <= now) r0.copy(start = Plan.addDays(r0.start, 1)) else r0
    val first = Repeat.dates(r, Repeat.today(), Plan.addDays(maxOf(r.start, Repeat.today()), 400)).firstOrNull()
    if (b != null && first != null && r.time != null) Repeat.atMs(first, r.time).let { at -> if (at != b.startTs * 1000 && at > now) Cloud.write(this, t.title, Cloud.op("PATCH", "/v1/blocks/${b.id}", JSONObject().put("start", Cloud.iso(at)).put("end", Cloud.iso(at + (b.endTs - b.startTs) * 1000)))) }
    Cloud.createRepeat(this, t, r)
}

private val FREQ = listOf("day" to "Tiap hari", "week" to "Tiap minggu", "month" to "Tiap bulan")

/** Pilih aturan. [none]: ada pilihan Tidak. [rep]: dari daftar Berulang, nama dan durasinya juga bisa diubah. */
fun Screen.repeatSheet(init: Repeat.Rule, none: Boolean, ok: String, rep: Cloud.Rep? = null, done: (Repeat.Rule?, JSONObject) -> Unit) {
    var r = init; var off = false; var more = init.every > 1; val sh = Sheet(this, if (rep == null) "Ulangi" else "Ubah pengulangan")
    val name = input("", rep?.title.orEmpty()); val est = input("Mis. 60", rep?.estimateMin?.toString().orEmpty(), InputType.TYPE_CLASS_NUMBER)
    if (rep != null) { label13(sh.body, "Nama"); sh.body.addView(name); label13(sh.body, "Durasi (menit)"); sh.body.addView(est); label13(sh.body, "Ulangi") }
    val box = column(); val line = Ui.text(this, "", 16f, C.INK, bold = true).apply { setPadding(0, dp(12), 0, 0) }; val next = Ui.text(this, "", 14f, C.MUTED)
    fun first() = Repeat.dates(r, Repeat.today(), Plan.addDays(maxOf(r.start, Repeat.today()), 400)).firstOrNull()
    fun say() {
        val v = if (off) View.GONE else View.VISIBLE; line.visibility = v; next.visibility = v
        val d = if (r.freq == "week" && r.days.isEmpty()) null else first()
        line.text = if (r.freq == "week" && r.days.isEmpty()) "Pilih minimal satu hari" else Repeat.label(r); next.text = d?.let { "Berikutnya ${prettyDay(it)}" } ?: "Tidak ada tanggal yang cocok."
    }
    fun paint() {
        box.removeAllViews(); say(); if (off) return
        if (r.freq == "week") {
            label13(box, "Hari"); val f = Flow(this)
            for ((d, n) in Repeat.DAYS) f.addView(chip(n, null, d in r.days) {}.apply { setOnClickListener { r = r.copy(days = if (d in r.days) r.days - d else r.days + d); styleChip(this, d in r.days); say() } })
            box.addView(f)
        }
        fun day(d: Int?) = if (d == 31) "Hari terakhir" else "Tanggal $d"
        fun pick(label: String, run: (TextView) -> Unit) = chip(label, null, false) {}.apply { setOnClickListener { run(this) } }
        if (r.freq == "month") { label13(box, "Tanggal"); box.addView(Flow(this).apply { addView(pick(day(r.monthDay)) { v -> AlertDialog.Builder(this@repeatSheet, android.R.style.Theme_Material_Light_Dialog_Alert).setItems((1..31).map { day(it) }.toTypedArray()) { _, i -> r = r.copy(monthDay = i + 1); v.text = day(i + 1); say() }.show() }) }) }
        label13(box, "Jam, boleh kosong")
        box.addView(Flow(this).apply { addView(pick(r.time?.replace(':', '.') ?: "Pilih jam") { v ->
            val c = (r.time ?: "19:00").split(":").map { it.toInt() }
            fun set(x: String?) { r = r.copy(time = x); v.text = x?.replace(':', '.') ?: "Pilih jam"; say() }
            TimePickerDialog(this@repeatSheet, { _, h, m -> set("%02d:%02d".format(h, m)) }, c[0], c[1], true).apply { setButton(TimePickerDialog.BUTTON_NEUTRAL, "Hapus") { _, _ -> set(null) } }.show()
        }) })
        label13(box, "Sampai, boleh kosong")
        box.addView(Flow(this).apply { addView(pick(r.until?.let { prettyDay(it) } ?: "Pilih tanggal") { v -> pickDate(r.until ?: Plan.addDays(Repeat.today(), 30), clear = true) { r = r.copy(until = it); v.text = it?.let { d -> prettyDay(d) } ?: "Pilih tanggal"; say() } }) })
        if (!more) box.addView(textLink("Lainnya") { more = true; paint() }) else {
            label13(box, "Jarak"); val n = Ui.text(this, "", 15f, C.INK, bold = true).apply { gravity = Gravity.CENTER; layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f) }
            fun show() { n.text = "Tiap ${if (r.every > 1) "${r.every} " else ""}${when (r.freq) { "week" -> "minggu"; "month" -> "bulan"; else -> "hari" }}" }
            fun step(s: String, by: Int, what: String) = smallButton(s) { r = r.copy(every = (r.every + by).coerceIn(1, 12)); show(); say() }.apply { contentDescription = what }
            show(); box.addView(row(step("−", -1, "Lebih sering"), n, step("+", 1, "Lebih jarang")))
        }
    }
    choice(sh.body, (if (none) listOf("" to "Tidak") else emptyList()) + FREQ, r.freq) { off = it.isEmpty(); if (!off) r = r.copy(freq = it, days = if (it == "week") r.days.ifEmpty { setOf(Plan.dow(r.start)) } else r.days, monthDay = r.monthDay ?: r.start.takeLast(2).toInt()); paint() }
    sh.body.addView(box); sh.body.addView(line); sh.body.addView(next); paint()
    sh.footer(smallButton("Batal") { sh.dismiss() }, smallButton(ok, primary = true) {
        // kolom yang tidak dipakai jenis ini dikosongkan
        val x = r.copy(days = if (r.freq == "week") r.days else emptySet(), monthDay = if (r.freq == "month") r.monthDay else null)
        if (!off && r.freq == "week" && r.days.isEmpty()) toast("Pilih minimal satu hari") else if (!off && first() == null) toast("Tidak ada tanggal yang cocok. Cek hari dan batasnya.") else {
            val c = JSONObject()
            if (rep != null) { val n = name.text.toString().trim(); val e = est.text.toString().toIntOrNull()?.takeIf { it in 1..1440 }; if (n.isNotEmpty() && n != rep.title) c.put("title", n); if (e != rep.estimateMin) c.put("estimate_min", e ?: JSONObject.NULL) }
            sh.dismiss(); done(if (off) null else x, c)
        }
    })
    sh.show()
}

fun Screen.repeatsOf(loop: String?): List<Cloud.Rep> = Cloud.archivedIds(this).let { hidden -> Cloud.repeats(this).filter { if (loop == null) it.projectId !in hidden else it.projectId == loop } }

/** Daftar aturan: jeda atau lanjut, ubah, hentikan. */
fun Screen.repeatList(loop: String?) {
    val sh = Sheet(this, "Berulang"); val loops = Cloud.projects(this).associateBy { it.id }
    fun paint() {
        sh.body.removeAllViews(); val l = repeatsOf(loop)
        if (l.isEmpty()) sh.text("Belum ada task berulang.")
        for (r in l) sh.body.addView(column(Ui.text(this, r.title, 15f, if (r.paused) C.MUTED else C.INK, bold = true),
            Ui.text(this, listOfNotNull(if (r.paused) "Dijeda" else null, Repeat.label(r.rule), loops[r.projectId]?.name).joinToString(" · "), 13f, C.MUTED),
            buttons(
                smallButton(if (r.paused) "Lanjut" else "Jeda") { act({ Cloud.updateRepeat(this, r.id, JSONObject().put("paused", !r.paused)) }) { paint() } },
                smallButton("Ubah") { repeatSheet(r.rule, false, "Simpan", r) { x, c -> Cloud.ruleChanges(r.rule, x!!).let { d -> for (k in d.keys()) c.put(k, d.get(k)) }; if (c.length() > 0) act({ Cloud.updateRepeat(this, r.id, c) }) { paint() } } },
                smallButton("Hentikan") { act({ undoable(Cloud.deleteRepeat(this, r.id)) { paint() } }) { paint() } },
            )).apply { background = shape(C.CARD, 12, C.BORDER); setPadding(dp(14), dp(8), dp(14), dp(6)); layoutParams = wide().apply { topMargin = dp(8) } })
    }
    paint(); sh.footer(smallButton("Tutup") { sh.dismiss() }); sh.show()
}

// ------------------------------------------------------------------ kapasitas

private fun num(min: Int) = hours(min).removeSuffix(" jam")
/** "5 dari 6 jam", atau "5 jam" kalau tanpa batas. */
fun loadText(load: Int, cap: Int) = if (cap > 0) "${num(load)} dari ${hours(cap)}" else hours(load)

/** Jadwalkan di [at]; kalau harinya jadi lewat kapasitas, tawarkan hari berikutnya dulu. Tidak pernah melarang. */
fun Screen.withCap(at: Long, minutes: Int, skip: String? = null, done: (Long) -> Unit) {
    val x = Plans.over(this, at, minutes, skip) ?: return done(at)
    val d = Cloud.day(at); val total = loadText(x.total, x.cap); val sh = Sheet(this, "Lewat kapasitas")
    sh.text(if (x.load > 0) "${prettyDay(d)} sudah ${hours(x.load)}. Dengan ini jadi $total." else "${prettyDay(d)} jadi $total.", C.INK, 15f)
    if (x.move == null) sh.footer(smallButton("Batal") { sh.dismiss() }, smallButton("Tetap di sini", primary = true) { sh.dismiss(); done(at) })
    else sh.footer(smallButton("Tetap di sini") { sh.dismiss(); done(at) }, smallButton("Pindah ke ${prettyDay(x.move)}", primary = true) { sh.dismiss(); done(at - atMs(d, 0) + atMs(x.move, 0)) })
    sh.show()
}

// ------------------------------------------------------------------ angka mingguan

/** Langkah pertama Tinjauan mingguan. */
fun Screen.weekSheet(w: Plan.Week, now: Long, more: Boolean) {
    val mon = Plans.monday(now)!!; val loops = (Cloud.projects(this) + Cloud.projects(this, archived = true)).associateBy { it.id }; val sh = Sheet(this, "Tinjauan minggu ini")
    sh.text("${shortDay(mon)} sampai ${shortDay(Plan.addDays(mon, 6))}")
    fun big(label: String, v: String, prev: String) = column(Ui.text(this, label, 13f, C.MUTED), Ui.text(this, v, 22f, C.INK, bold = true), Ui.text(this, "minggu lalu $prev", 13f, C.MUTED)).apply { background = shape(C.CARD, 12, C.BORDER); setPadding(dp(12), dp(8), dp(8), dp(8)); layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f) }
    sh.body.addView(LinearLayout(this).apply { isBaselineAligned = false; setPadding(0, dp(8), 0, 0)
        addView(big("Task selesai", "${w.done}", "${w.donePrev}")); addView(big("Fokus tercatat", hours(w.focusMin), hours(w.focusPrev)).apply { (layoutParams as LinearLayout.LayoutParams).marginStart = dp(8) }) })
    val max = w.loops.maxOfOrNull { it.minutes }?.coerceAtLeast(1) ?: 1
    if (w.loops.isNotEmpty()) label13(sh.body, "Fokus per Loop")
    for (l in w.loops) {
        val p = loops[l.id]; val name = p?.name ?: "Umum"
        sh.body.addView(column(row(Ui.text(this, name, 14f, C.INK).apply { layoutParams = grow() }, Ui.text(this, hours(l.minutes), 14f, C.MUTED).apply { setPadding(dp(8), 0, 0, 0) }),
            LinearLayout(this).apply { weightSum = max.toFloat(); background = shape(Color.parseColor("#EAE4DB"), 99); addView(View(context).apply { background = shape(p?.let { parseColor(it.color) } ?: Color.parseColor("#A09D8E"), 99) }, LinearLayout.LayoutParams(0, dp(8), l.minutes.toFloat())) }).apply { setPadding(0, dp(6), 0, 0) })
    }
    fun seen() { sh.dismiss(); Plans.reviewed(this, Plans.NUMBERS, now); if (more) reviewSheet(now) else render() }
    if (more) sh.footer(smallButton("Nanti") { sh.dismiss() }, smallButton("Lanjut", primary = true) { seen() }) else sh.footer(smallButton("Selesai", primary = true) { seen() })
    sh.show()
}
