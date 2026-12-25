package com.pengingat.jadwal

import android.app.AlertDialog
import android.app.TimePickerDialog
import android.graphics.Color
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import java.util.Calendar

/** Lembar-lembar Project: Berikutnya apa?, Kapan dikerjakan?, Cicil, tidak muat, kesehatan, tinjauan, project & milestone. */

fun Screen.confirm(msg: String, yes: String, no: String = "Nanti", onYes: () -> Unit) {
    AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert).setMessage(msg)
        .setPositiveButton(yes) { _, _ -> onYes() }.setNegativeButton(no, null).show()
}

/** Chip slot kosong + "Lainnya". Mengembalikan pembaca pilihan (ms). */
fun Screen.slotPicker(box: LinearLayout, s: Plans.Snap, minutes: Int): () -> Long? {
    label13(box, "Kapan")
    val holder = column(); box.addView(holder)
    val slots = s.slots(minutes).map { atMs(it.date, it.start) }.toMutableList()
    var pick: Long? = slots.firstOrNull()
    fun paint() {
        holder.removeAllViews()
        choice(holder, slots.map { it to Scheduler.fmt("EEE d, HH.mm", it) } + (-1L to "Lainnya"), pick) {
            if (it != -1L) pick = it else {
                pickDateTime { ms -> if (ms !in slots) { if (slots.size > 2) slots.removeAt(2); slots += ms }; pick = ms; paint() }
                holder.post { paint() }
            }
        }
    }
    paint()
    return { pick }
}

private fun Screen.schedule(t: Cloud.Task, at: Long, minutes: Int) {
    Cloud.createBlock(this, t.id, at, minutes, Prefs(this).leads.first())
}

/** Satu task yang sudah pasti: tinggal waktunya. */
fun Screen.askWhen(t: Cloud.Task, title: String = "Kapan dikerjakan?") {
    val sh = Sheet(this, title); val min = t.estimateMin ?: 60
    sh.text(t.title, C.INK, 16f, true); sh.text("Sekitar ${hours(min)}")
    val at = slotPicker(sh.body, Plans.Snap(this), min)
    sh.footer(smallButton("Nanti") { sh.dismiss() }, smallButton("Jadwalkan", primary = true) {
        val ms = at(); if (ms == null) toast("Pilih waktunya dulu") else withCap(ms, min) { x -> sh.dismiss(); act({ schedule(t, x, min) }) { toast("Dijadwalkan ${Scheduler.fmt("EEE d MMM, HH.mm", x)}") } }
    })
    sh.show()
}

/** Setelah satu langkah Project selesai. Tidak pernah muncul untuk task lepas. */
fun Screen.afterDone(t: Cloud.Task) {
    if (Sfx.dayClear(this, t.id)) Sfx.play(this, R.raw.sfx_naik_level)
    val i = Plans.Snap(this).info(t.planId ?: return) ?: return
    if (i.p.doneAt != null) return
    val m = i.ms.firstOrNull { it.m.id == t.milestoneId }
    if (m != null && m.m.doneAt == null && m.tasks.isNotEmpty() && m.tasks.all { it.status == "done" } && Plans.askOnce(this, m.m.id)) {
        val sh = Sheet(this, "Milestone selesai?")
        sh.text(m.m.title, C.INK, 16f, true); sh.text("Semua task di milestone ini sudah selesai.")
        sh.footer(smallButton("Belum") { sh.dismiss(); askNext(i.p.id) }, smallButton("Selesai", primary = true) {
            sh.dismiss(); act({ Cloud.updateMilestone(this, m.m.id, JSONObject().put("done", true)) }) { askNext(i.p.id) }
        })
        sh.show()
    } else askNext(i.p.id)
}

/** "Berikutnya apa?" kalau project tidak punya langkah berikutnya. [force]: dipanggil dari tombol, bukan otomatis. */
fun Screen.askNext(planId: String, title: String = "Mantap. Berikutnya apa?", force: Boolean = false) {
    val s = Plans.Snap(this); val i = s.info(planId) ?: return
    if (i.p.doneAt != null || (!force && i.next != null)) return
    if (!force && i.ms.isNotEmpty() && i.current == null && i.tasks.all { it.status == "done" }) {
        return confirm("Semua milestone “${i.p.name}” sudah selesai. Tandai project ini selesai?", "Selesai") { act({ Cloud.updatePlan(this, planId, JSONObject().put("done", true)) }) }
    }
    val cur = i.current
    val open = i.tasks.filter { it.status != "done" && !it.waiting && s.nextBlock(it.id) == null }
    val offer = (open.filter { cur == null || it.milestoneId == cur.m.id }.ifEmpty { open }).take(4)
    val sh = Sheet(this, title); var pick: String? = offer.firstOrNull()?.id
    val cards = column(); sh.body.addView(cards)
    val other = input(if (offer.isEmpty()) "Tulis langkah berikutnya" else "Atau tulis langkah lain")
    fun paint() {
        cards.removeAllViews()
        for (t in offer) cards.addView(optionCard(t.title, listOfNotNull(i.ms.firstOrNull { it.m.id == t.milestoneId }?.m?.title, hours(t.estimateMin ?: 60)).joinToString(", "), pick == t.id) { pick = t.id; other.setText(""); paint() })
    }
    paint()
    other.setOnFocusChangeListener { _, f -> if (f && pick != null) { pick = null; paint() } }
    sh.body.addView(other)
    val len = offer.firstOrNull()?.estimateMin ?: s.opts.len
    val at = slotPicker(sh.body, s, len)
    sh.footer(smallButton("Nanti") { sh.dismiss() }, smallButton("Jadwalkan", primary = true) {
        val ms = at(); val txt = other.text.toString().trim(); val t = if (txt.isEmpty()) offer.firstOrNull { it.id == pick } else null
        if (t == null && txt.isEmpty()) toast("Pilih atau tulis langkahnya dulu") else if (ms == null) toast("Pilih waktunya dulu") else withCap(ms, t?.estimateMin ?: len) { x ->
            sh.dismiss()
            act({
                val id = t?.id ?: Cloud.createTask(this, txt, i.p.loopId, planId, cur?.m?.id, len, work = true)
                Cloud.createBlock(this, id, x, t?.estimateMin ?: len, Prefs(this).leads.first())
            }) { toast("Dijadwalkan ${Scheduler.fmt("EEE d MMM, HH.mm", x)}") }
        }
    })
    sh.show()
}

// ------------------------------------------------------------------ Cicil

private val HARI = Repeat.DAYS
private fun hari(days: Set<Int>) = Repeat.dayNames(days)

/** Pasang sesi. Task: yang dipilih, atau satu task Kerja per milestone. */
private fun Screen.install(m: Cloud.Milestone, taskId: String?, sessions: List<Plan.Session>, extra: List<JSONObject> = emptyList(), revert: List<JSONObject> = emptyList()) {
    val own = taskId ?: Cloud.tasks(this).firstOrNull { it.milestoneId == m.id && it.isWork && it.status != "done" && !it.waiting && it.title == m.title }?.id // satu task senama milestone, sama dengan server
    act({ undoable(Cloud.installSessions(this, m, own, m.title, sessions.map { atMs(it.date, it.start) to it.len }, extra, revert)) })
}

fun Screen.askHours(m: Cloud.Milestone, then: () -> Unit) {
    val sh = Sheet(this, "Butuh berapa jam?"); sh.text("Perkiraan total untuk ${m.title}, termasuk yang sudah dikerjakan.")
    val e = input("Mis. 20", m.estimateMin?.let { if (it % 60 == 0) "${it / 60}" else "%.1f".format(it / 60.0) } ?: "", InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL); sh.body.addView(e)
    sh.footer(smallButton("Batal") { sh.dismiss() }, smallButton("Simpan", primary = true) {
        val h = e.text.toString().replace(',', '.').toDoubleOrNull()
        if (h == null || h <= 0 || h > 1000) toast("Isi jam 1–1000") else { sh.dismiss(); act({ Cloud.updateMilestone(this, m.id, JSONObject().put("estimate_min", Math.round(h * 60).toInt())) }, then) }
    })
    sh.show()
}

fun Screen.cicil(milestoneId: String) {
    if (!newServer()) return
    val s = Plans.Snap(this); val m = Cloud.milestones(this).firstOrNull { it.id == milestoneId } ?: return
    if (m.estimateMin == null) return askHours(m) { cicil(milestoneId) }
    val x = s.info(m.planId)?.ms?.firstOrNull { it.m.id == milestoneId } ?: return
    if (x.effort.unscheduledMin == 0) return toast(if (x.effort.needMin == 0) "Jamnya sudah terpenuhi." else "Semua jam sudah terjadwal.")
    val need = x.effort.unscheduledMin; val to = m.target ?: Plan.addDays(x.from, 180)
    var o = s.opts; var task: String? = null
    val sh = Sheet(this, "Cicil ${m.title}")
    sh.text("Sisa ${hours(need)}" + (m.target?.let { ", target ${prettyDay(it)}" } ?: ", tanpa target") + if (x.effort.scheduledMin > 0) ". Sesi yang sudah terpasang tidak dihitung lagi." else "")
    val out = column()
    val go = smallButton("Pasang", primary = true) {}
    fun paint() {
        out.removeAllViews()
        val r = Plan.suggest(need, x.from, to, o, x.busy, x.load)
        val sess = r.sessions
        if (sess.isNotEmpty()) out.addView(grid(sess, x.from))
        val ok = r.fits
        out.addView(row(icon(if (ok) R.drawable.ic_t_check else R.drawable.ic_t_warn, if (ok) Color.parseColor("#3E6528") else Color.parseColor("#6B4E0B")), Ui.text(this, when {
            ok && m.target != null -> Plan.daysBetween(sess.last().date, m.target).let { d -> "Muat. Selesai ${prettyDay(sess.last().date)}, " + if (d == 0) "pas di hari target." else "$d hari sebelum target." }
            ok -> "Selesai ${prettyDay(sess.last().date)}."
            else -> "Kurang ${hours(r.shortMin)} sampai ${prettyDay(to)}."
        }, 14f, if (ok) Color.parseColor("#3E6528") else Color.parseColor("#6B4E0B"), bold = true).apply { layoutParams = grow().apply { marginStart = dp(8) } }).apply { setPadding(0, dp(10), 0, 0) })
        go.text = if (ok) "Pasang ${sess.size} sesi" else "Lihat pilihan"
        go.setOnClickListener {
            sh.dismiss()
            saveOpts(s.opts, o)
            if (ok) install(m, task, sess) else noFit(m, x, o, task)
        }
    }
    label13(sh.body, "Panjang sesi")
    choice(sh.body, (listOf(60, 120, 180) + o.len).distinct().sorted().map { it to hours(it) }, o.len) { o = o.copy(len = it); paint() }
    label13(sh.body, "Hari")
    val days = Flow(this)
    for ((d, n) in HARI) days.addView(chip(n, null, d in o.days) {}.apply { setOnClickListener {
        val nw = if (d in o.days) o.days - d else o.days + d
        if (nw.isEmpty()) toast("Pilih minimal satu hari") else { o = o.copy(days = nw); styleChip(this, d in nw); paint() }
    } })
    sh.body.addView(days)
    label13(sh.body, "Mulai jam")
    fun start(label: String, get: () -> Int, set: (Int) -> Unit) = chip("$label ${hm(get())}", null, false) {}.apply { setOnClickListener {
        TimePickerDialog(this@cicil, { _, h, mi -> set(h * 60 + mi); text = "$label ${hm(get())}"; paint() }, get() / 60, get() % 60, true).show()
    } }
    sh.body.addView(Flow(this).apply { addView(start("Hari kerja", { o.weekdayStart }) { o = o.copy(weekdayStart = it) }); addView(start("Akhir pekan", { o.weekendStart }) { o = o.copy(weekendStart = it) }) })
    val open = x.tasks.filter { it.status != "done" && !it.waiting }
    if (open.isNotEmpty()) { label13(sh.body, "Untuk"); choice(sh.body, listOf<Pair<String?, String>>(null to "Milestone ini") + open.take(5).map { it.id to it.title }, task) { task = it } }
    sh.body.addView(out); paint()
    sh.footer(smallButton("Batal") { sh.dismiss() }, go)
    sh.show()
}

private fun Screen.saveOpts(a: Plan.Opts, b: Plan.Opts) {
    if (a.len != b.len) Cloud.setPref(this, "cicil.len", b.len)
    if (a.days != b.days) Cloud.setPref(this, "cicil.days", b.days.sorted().joinToString(","))
    if (a.weekdayStart != b.weekdayStart) Cloud.setPref(this, "cicil.weekday_start", b.weekdayStart)
    if (a.weekendStart != b.weekendStart) Cloud.setPref(this, "cicil.weekend_start", b.weekendStart)
}

/** Kalender mini Senin–Minggu berisi sesi usulan. Panjang sekali: dipotong 6 minggu, sisanya disebut. */
private fun Screen.grid(sess: List<Plan.Session>, from: String): View {
    fun cell(t: String, c: Int, b: Boolean = false) = Ui.text(this, t, 11f, c, bold = b).apply { setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 11f); maxLines = 1; setPadding(0, 0, 0, 0) } // 7 kolom: ukuran tetap
    fun range(s: Plan.Session) = (s.start + s.len).let { e -> if (s.start % 60 == 0 && e % 60 == 0) "%02d–%02d".format(s.start / 60, e / 60) else hm(s.start) }
    val box = column().apply { setPadding(0, dp(10), 0, 0) }
    box.addView(LinearLayout(this).apply { for ((_, n) in HARI) addView(cell(n, C.MUTED), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(4) }) })
    val by = sess.associateBy { it.date }
    var d = Plan.addDays(from, -((Plan.dow(from) + 6) % 7)); val end = sess.last().date; var w = 0
    while (d <= end && w < 6) {
        val line = LinearLayout(this)
        for (k in 0..6) {
            val x = by[d]
            line.addView(column(
                cell(if (d.endsWith("-01")) Scheduler.fmt("d MMM", atMs(d, 720)) else d.takeLast(2).trimStart('0'), if (x != null) Color.parseColor("#7E3820") else C.MUTED),
                cell(x?.let { range(it) } ?: "", Color.parseColor("#8F3A1D"), true),
            ).apply { background = if (x != null) shape(C.ORANGE_SOFT, 8, C.ORANGE) else shape(C.CARD, 8, C.BORDER); setPadding(dp(3), dp(4), dp(2), dp(4)) },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply { setMargins(dp(1), dp(2), dp(1), dp(2)) })
            d = Plan.addDays(d, 1)
        }
        box.addView(line); w++
    }
    if (d <= end) box.addView(Ui.text(this, "… sampai ${prettyDay(end)}, ${sess.size} sesi", 12f, C.MUTED))
    return box
}

/** Milestone tidak muat: tiga jalan keluar. */
fun Screen.noFit(m: Cloud.Milestone, x: Plans.Ms, o: Plan.Opts, task: String? = null) {
    val need = x.effort.unscheduledMin; val target = m.target ?: return
    val r = Plan.suggest(need, x.from, target, o, x.busy, x.load)
    val opts = Plan.options(need, x.from, target, o, x.busy, x.earliest, x.load)
    val sibs = Cloud.milestones(this).filter { it.planId == m.planId }; val at = sibs.indexOfFirst { it.id == m.id }
    val prev = sibs.take(at).lastOrNull { it.doneAt == null }; val next = sibs.drop(at + 1).firstOrNull { it.doneAt == null && it.target != null }
    val sh = Sheet(this, "${m.title} kurang ${hours(r.shortMin)}")
    sh.text("Butuh ${hours(need)}. Slot kosong ${shortDay(x.from)} sampai ${shortDay(target)} cuma ${hours(r.capacityMin)}, dengan ritme ${hours(o.len)} di ${hari(o.days)}.")
    var pick = opts.firstOrNull()?.kind; val cards = column(); sh.body.addView(cards)
    fun paint() {
        cards.removeAllViews()
        for (c in opts) cards.addView(optionCard(when (c.kind) {
            "earlier" -> "Mulai lebih awal, ${prettyDay(c.from!!)}"
            "longer" -> "Perpanjang sesi jadi ${hours(c.len!!)}"
            else -> "Mundurkan milestone ke ${prettyDay(c.target!!)}"
        }, when (c.kind) {
            "earlier" -> "Muat pas." + (prev?.let { " Dikerjakan sebelum target ${it.title} lewat." } ?: "")
            "longer" -> "Muat pas, ${c.sessions.size} sesi. Hari kerjanya jadi lebih berat."
            else -> next?.let { n -> Plan.daysBetween(c.target!!, n.target!!).let { g -> if (g > 0) "${n.title} tetap ${prettyDay(n.target)}, tinggal $g hari jeda." else "${n.title} ${prettyDay(n.target)} jadi terlewati, nanti ditanya ikut digeser." } } ?: "Target project tidak ikut berubah."
        }, pick == c.kind) { pick = c.kind; paint() })
        if (opts.isEmpty()) cards.addView(Ui.text(this, "Belum ada jalan keluar otomatis. Kurangi jamnya atau pilih hari lebih banyak.", 14f, C.INK))
    }
    paint()
    val less = smallButton("Kurangi jamnya") { sh.dismiss(); askHours(m) { cicil(m.id) } }
    if (opts.isEmpty()) sh.footer(less) else sh.footer(less, smallButton("Pakai pilihan ini", primary = true) {
        val c = opts.first { it.kind == pick }; sh.dismiss()
        if (c.kind != "later") install(m, task, c.sessions) else {
            install(m, task, c.sessions, listOf(Cloud.op("PATCH", "/v1/milestones/${m.id}", JSONObject().put("target", c.target))), listOf(Cloud.op("PATCH", "/v1/milestones/${m.id}", JSONObject().put("target", target))))
            offerShift(m, Plan.daysBetween(target, c.target!!))
        }
    })
    sh.show()
}

/** Milestone mundur: tawarkan menggeser yang sesudahnya. Target project tidak pernah berubah sendiri. */
fun Screen.offerShift(m: Cloud.Milestone, days: Int) {
    if (days <= 0) return
    val after = Cloud.milestones(this).filter { it.planId == m.planId }.let { l -> l.drop(l.indexOfFirst { it.id == m.id } + 1) }.filter { it.doneAt == null && it.target != null }
    if (after.isEmpty()) return
    confirm("${m.title} mundur $days hari. Geser ${after.size} milestone sesudahnya $days hari juga? Target project tidak berubah.", "Geser", "Biarkan") {
        act({ Cloud.write(this, "Geser milestone", *after.map { Cloud.op("PATCH", "/v1/milestones/${it.id}", JSONObject().put("target", Plan.addDays(it.target!!, days))) }.toTypedArray()) })
    }
}

// ------------------------------------------------------------------ kesehatan & tinjauan

private fun Screen.reasonAction(i: Plans.Info, r: Plan.Reason, close: () -> Unit): Button2 = when (r.code) {
    "stuck" -> Button2("Pilih langkah") { close(); askNext(i.p.id, "Berikutnya apa?", force = true) }
    "short" -> Button2("Lihat pilihannya") { close(); i.ms.first { it.m.id == r.milestoneId }.let { noFit(it.m, it, Plans.opts(this)) } }
    "late" -> Button2("Geser target") { i.ms.first { it.m.id == r.milestoneId }.m.let { m -> pickDate(m.target) { d -> if (d != null && d != m.target) { close(); act({ Cloud.updateMilestone(this, m.id, JSONObject().put("target", d)) }) { offerShift(m, Plan.daysBetween(m.target!!, d)) } } } } }
    else -> Button2("Tagih lagi") { close(); i.tasks.firstOrNull { it.id == r.taskId }?.let { tagihSheet(it) } }
}
private class Button2(val label: String, val run: () -> Unit)

fun Screen.healthSheet(i: Plans.Info) {
    if (i.health.reasons.isEmpty()) return
    val sh = Sheet(this, if (i.health.state == "macet") "Kenapa macet" else "Kenapa perlu dicek")
    sh.text("Dihitung dari jadwal dan sisa jam")
    i.health.reasons.forEachIndexed { k, r ->
        val (t, d) = Plans.reason(i, r); val a = reasonAction(i, r) { sh.dismiss() }
        sh.body.addView(column(Ui.text(this, t, 15f, C.INK, bold = true), Ui.text(this, d, 14f, C.INK), smallButton(a.label, primary = k == 0) { a.run() }.apply { layoutParams = wide() }).apply {
            background = shape(Color.parseColor("#F3E6C2"), 12); setPadding(dp(14), dp(10), dp(14), dp(8)); layoutParams = wide().apply { topMargin = dp(10) }
        })
    }
    val ok = mutableListOf<String>()
    i.next?.let { ok += "Ada langkah berikutnya, ${with(Plans) { relDay(it.startTs * 1000).lowercase0() }} ${Scheduler.fmt("HH.mm", it.startTs * 1000)}" }
    for (m in i.ms) if (m.m.doneAt == null && m.suggest?.fits == true && i.health.reasons.none { it.milestoneId == m.m.id }) ok += "${m.m.title} muat sebelum ${shortDay(m.m.target!!)}"
    if (i.waiting.none { it.chase!! <= Cloud.day() }) ok += "Tidak ada tagihan yang terlewat"
    if (ok.isNotEmpty()) {
        sh.text("Yang sudah aman", C.INK, 15f, true).setPadding(0, dp(14), 0, 0)
        for (x in ok) sh.body.addView(row(icon(R.drawable.ic_t_check, C.OK, 18), Ui.text(this, x, 14f, C.MUTED).apply { layoutParams = grow().apply { marginStart = dp(10) } }).apply { setPadding(0, dp(4), 0, dp(4)) })
    }
    sh.footer(smallButton("Tutup") { sh.dismiss() })
    sh.show()
}

/** Pesan tagih yang bisa diedit sebelum disalin. */
fun Screen.tagihSheet(t: Cloud.Task) {
    val sh = Sheet(this, Chase.title(t)); sh.text(Chase.since(t))
    val e = input("", Chase.message(t), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES); sh.body.addView(e)
    sh.text("Timeloo tidak mengirimnya sendiri.", size = 13f)
    sh.footer(smallButton("Sudah ada") { sh.dismiss(); arrived(t) }, smallButton("Salin pesan", primary = true) { sh.dismiss(); act({ Chase.tagih(this, t, e.text.toString()) }) { toast("Pesan disalin. Ditagih lagi ${prettyDay(Plan.addWorkdays(Cloud.day(), Plan.CHASE_WORKDAYS))}.") } })
    sh.show()
}

fun Screen.arrived(t: Cloud.Task) = act({ Chase.arrived(this, t) }) { askWhen(t.copy(chase = null)) }

/** Tinjauan mingguan: angka minggu itu, lalu satu project per lembar, hanya yang macet atau perlu dicek. */
fun Screen.reviewSheet(now: Long = System.currentTimeMillis()) {
    val s = Plans.Snap(this, now); val list = Plans.review(this, s)
    Plans.numbers(this, now)?.let { return weekSheet(it, now, list.isNotEmpty()) }
    val i = list.firstOrNull() ?: return render()
    val sh = Sheet(this, i.p.name)
    sh.body.addView(row(Ui.text(this, "Tinjauan minggu ini" + if (list.size > 1) ", masih ${list.size} project" else ", project terakhir", 13f, C.MUTED).apply { layoutParams = grow() }, healthChip(i.health.state) ?: View(this)))
    fun done() { sh.dismiss(); Plans.reviewed(this, i.p.id, now); if (Plans.review(this, Plans.Snap(this, now)).isNotEmpty()) reviewSheet(now) else render() }
    for (r in i.health.reasons) Plans.reason(i, r).let { (a, b) -> sh.text("$a.", C.INK, 16f, true); if (r.code != "stuck") sh.text(b) }
    val stuck = i.health.state == "macet"
    val pause = i.health.state == "macet"
    var go: View
    if (stuck) {
        label13(sh.body, "Satu hal kecil yang bisa dikerjakan minggu depan")
        val e = input("Mis. ringkas 2 paper"); sh.body.addView(e)
        val at = slotPicker(sh.body, s, 60)
        go = smallButton("Jadwalkan", primary = true) {
            val x = e.text.toString().trim(); val ms = at()
            if (x.isEmpty()) toast("Tulis dulu satu hal kecilnya") else if (ms == null) toast("Pilih waktunya dulu") else withCap(ms, 60) { at2 ->
                act({ val id = Cloud.createTask(this, x, i.p.loopId, i.p.id, i.current?.m?.id, 60, work = true); Cloud.createBlock(this, id, at2, 60, Prefs(this).leads.first()) }); done()
            }
        }
    } else {
        val a = reasonAction(i, i.health.reasons.first()) { sh.dismiss(); Plans.reviewed(this, i.p.id, now) }
        go = smallButton(a.label, primary = true) { a.run() }
    }
    if (pause) {
        val first = Calendar.getInstance().apply { set(Calendar.DAY_OF_MONTH, 1); add(Calendar.MONTH, 1) }.timeInMillis
        sh.body.addView(textLink("Jeda dulu sampai ${Scheduler.fmt("MMMM", first)}") { act({ Cloud.updatePlan(this, i.p.id, JSONObject().put("paused_until", Cloud.day(first))) }); done() })
    }
    sh.footer(smallButton("Lewati") { done() }, go)
    sh.show()
}

// ------------------------------------------------------------------ project & milestone

/** Project baru: cukup nama + Loop; milestone dan langkah pertama boleh menyusul. */
fun Screen.newPlan(loopId: String?) {
    if (!newServer()) return
    val loops = Cloud.projects(this)
    if (loops.isEmpty()) return toast("Buat Loop dulu, mis. Kuliah atau Lab.")
    val sh = Sheet(this, "Project baru"); var loop = loopId ?: loops.singleOrNull()?.id; var target: String? = null
    label13(sh.body, "Nama"); val name = input("Mis. Lab TPS"); sh.body.addView(name)
    label13(sh.body, "Target, boleh kosong")
    val tb = smallButton("Pilih tanggal") {}.apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT) }; sh.body.addView(tb)
    label13(sh.body, "Masuk Loop"); choice(sh.body, loops.map { it.id to it.name }, loop, loops.associate { it.id to parseColor(it.color) }) { loop = it }
    label13(sh.body, "Milestone, boleh diisi nanti")
    class Line(val e: EditText, val b: TextView) { var d: String? = null; var own = false }
    val lines = mutableListOf<Line>(); val box = column(); sh.body.addView(box)
    fun dates() {
        val used = lines.filter { it.e.text.isNotBlank() }
        val auto = target?.let { Plan.spread(Cloud.day(), it, used.size) }
        used.forEachIndexed { k, l -> if (!l.own) l.d = auto?.get(k) }
        for (l in lines) l.b.text = l.d?.takeIf { l.e.text.isNotBlank() }?.let { shortDay(it) } ?: "Tanggal"
    }
    fun line() {
        val e = input(if (lines.isEmpty()) "Mis. Desain rak" else "Milestone berikutnya"); lateinit var l: Line
        val b = smallButton("Tanggal") { pickDate(l.d ?: target, clear = true) { l.d = it; l.own = it != null; dates() } }
        l = Line(e, b); lines += l
        e.addTextChangedListener(object : android.text.TextWatcher { override fun afterTextChanged(x: android.text.Editable?) = dates(); override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}; override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {} })
        e.layoutParams = grow(); box.addView(row(e, b).apply { setPadding(0, dp(3), 0, dp(3)) })
    }
    repeat(3) { line() }
    tb.setOnClickListener { pickDate(target, clear = true) { target = it; tb.text = it?.let { d -> Scheduler.fmt("EEE, d MMM yyyy", atMs(d, 720)) } ?: "Pilih tanggal"; dates() } }
    sh.body.addView(textLink("+ Tambah baris") { line() })
    label13(sh.body, "Langkah pertama, boleh kosong"); val first = input("Mis. tes baca tag di rak"); sh.body.addView(first)
    sh.footer(smallButton("Batal") { sh.dismiss() }, smallButton("Buat project", primary = true) {
        val n = name.text.toString().trim(); val lp = loop
        if (n.isEmpty()) toast("Isi nama project") else if (lp == null) toast("Pilih Loop-nya") else {
            sh.dismiss(); dates()
            val ms = lines.filter { it.e.text.isNotBlank() }; val step = first.text.toString().trim(); var t: String? = null
            act({
                val id = Cloud.createPlan(this, n, lp, target, ms.map { Triple(it.e.text.toString().trim(), it.d, null) })
                if (step.isNotEmpty()) t = Cloud.createTask(this, step, lp, id, Cloud.milestones(this).firstOrNull { it.planId == id }?.id, Plans.opts(this).len, work = true)
                ProjectActivity.open(this, id, t)
            })
        }
    })
    sh.show()
}

/** Nama, target, Loop, jeda, selesai, hapus. */
fun Screen.planSheet(p: Cloud.Proj) {
    val loops = Cloud.projects(this); val sh = Sheet(this, "Atur project"); var loop = p.loopId; var target = p.target
    label13(sh.body, "Nama"); val name = input("", p.name); sh.body.addView(name)
    label13(sh.body, "Target, boleh kosong")
    val tb = smallButton(target?.let { prettyDay(it) } ?: "Pilih tanggal") {}.apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT); setOnClickListener { pickDate(target, clear = true) { target = it; text = it?.let { d -> prettyDay(d) } ?: "Pilih tanggal" } } }
    sh.body.addView(tb)
    label13(sh.body, "Masuk Loop"); choice(sh.body, loops.map { it.id to it.name }, loop, loops.associate { it.id to parseColor(it.color) }) { loop = it }
    fun ch(c: JSONObject) { sh.dismiss(); if (newServer()) act({ Cloud.updatePlan(this, p.id, c) }) }
    sh.body.addView(Flow(this).apply {
        setPadding(0, dp(10), 0, 0)
        if (p.pausedUntil != null && p.pausedUntil > Cloud.day()) addView(chip("Lanjutkan sekarang", null, false) { ch(JSONObject().put("paused_until", JSONObject.NULL)) })
        else if (p.doneAt == null) addView(chip("Jeda sampai…", null, false) { pickDate(Plan.addDays(Cloud.day(), 14)) { d -> if (d != null) ch(JSONObject().put("paused_until", d)) } })
        addView(chip(if (p.doneAt == null) "Tandai selesai" else "Buka lagi", null, false) { ch(JSONObject().put("done", p.doneAt == null)) })
        addView(chip("Hapus…", null, false) { sh.dismiss(); if (newServer()) deletePlanDialog(p) })
    })
    sh.footer(smallButton("Batal") { sh.dismiss() }, smallButton("Simpan", primary = true) {
        val c = JSONObject(); val n = name.text.toString().trim()
        if (n.isNotEmpty() && n != p.name) c.put("name", n)
        if (target != p.target) c.put("target", target ?: JSONObject.NULL)
        if (loop != p.loopId) c.put("loop_id", loop)
        if (c.length() == 0) sh.dismiss() else ch(c)
    })
    sh.show()
}

private fun Screen.deletePlanDialog(p: Cloud.Proj) {
    val n = Cloud.shown(this).count { it.planId == p.id }
    fun del(all: Boolean) { act({ undoable(Cloud.deletePlan(this, p.id, all)) }); if (this is ProjectActivity) finish() }
    if (n == 0) return del(false)
    var all = false
    AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert).setTitle("Hapus “${p.name}”?")
        .setSingleChoiceItems(arrayOf("Simpan $n task sebagai task lepas di Loop", "Hapus $n task beserta jadwalnya"), 0) { _, i -> all = i == 1 }
        .setPositiveButton("Hapus project") { _, _ -> del(all) }.setNegativeButton("Batal", null).show()
}

/** Tambah atau ubah milestone. */
fun Screen.milestoneEdit(planId: String, m: Cloud.Milestone?) {
    if (!newServer()) return
    val sh = Sheet(this, if (m == null) "Milestone baru" else "Ubah milestone"); var target = m?.target
    label13(sh.body, "Nama"); val name = input("Mis. Prototipe RFID", m?.title.orEmpty()); sh.body.addView(name)
    label13(sh.body, "Target, boleh kosong")
    sh.body.addView(smallButton(target?.let { prettyDay(it) } ?: "Pilih tanggal") {}.apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT); setOnClickListener { pickDate(target, clear = true) { target = it; text = it?.let { d -> prettyDay(d) } ?: "Pilih tanggal" } } })
    label13(sh.body, "Butuh berapa jam, boleh kosong")
    val e0 = m?.estimateMin?.let { if (it % 60 == 0) "${it / 60}" else "%.1f".format(java.util.Locale.US, it / 60.0) } ?: ""
    val est = input("Mis. 20", e0, InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL); sh.body.addView(est)
    if (m != null) sh.body.addView(textLink("Hapus milestone, task-nya tetap") { sh.dismiss(); act({ undoable(Cloud.deleteMilestone(this, m.id)) }) })
    sh.footer(smallButton("Batal") { sh.dismiss() }, smallButton("Simpan", primary = true) {
        val n = name.text.toString().trim(); val raw = est.text.toString().trim()
        val min = if (raw.isEmpty()) null else if (raw == e0) m?.estimateMin else raw.replace(',', '.').toDoubleOrNull()?.takeIf { it > 0 && it <= 1000 }?.let { Math.round(it * 60).toInt() }
        if (n.isEmpty()) toast("Isi nama milestone") else if (raw.isNotEmpty() && min == null) toast("Isi jam 1–1000") else {
            sh.dismiss()
            if (m == null) act({ Cloud.createMilestone(this, planId, n, target, min) }) else {
                val c = JSONObject(); if (n != m.title) c.put("title", n); if (target != m.target) c.put("target", target ?: JSONObject.NULL); if (min != m.estimateMin) c.put("estimate_min", min ?: JSONObject.NULL)
                if (c.length() > 0) act({ Cloud.updateMilestone(this, m.id, c) }) { if (m.target != null && target != null) offerShift(m, Plan.daysBetween(m.target, target!!)) }
            }
        }
    })
    sh.show()
}

/** Isi satu milestone: task-nya, sisa jam, Cicil. */
fun Screen.milestoneSheet(id: String) {
    val s = Plans.Snap(this); val m = Cloud.milestones(this).firstOrNull { it.id == id } ?: return
    val x = s.info(m.planId)?.ms?.firstOrNull { it.m.id == id } ?: return
    val sh = Sheet(this, m.title); val e = x.effort
    sh.text(listOfNotNull(if (m.doneAt != null) "Selesai ${Scheduler.fmt("EEE d MMM", m.doneAt)}" else m.target?.let { "Target ${prettyDay(it)}" }, if (m.doneAt == null && m.estimateMin != null) "sisa ${hours(e.needMin)}" else null).joinToString(", ").ifEmpty { "Tanpa target" })
    if (m.doneAt == null && x.shortMin > 0) sh.body.addView(row(icon(R.drawable.ic_t_warn, Color.parseColor("#6B4E0B"), 16), Ui.text(this, "Kurang ${hours(x.shortMin)}", 14f, Color.parseColor("#6B4E0B"), bold = true).apply { layoutParams = grow().apply { marginStart = dp(6) } }).apply { minimumHeight = dp(48); setOnClickListener { sh.dismiss(); noFit(m, x, s.opts) } })
    for (t in x.tasks.sortedBy { it.status == "done" }) sh.body.addView(row(
        checkCircle(if (t.waiting) "wait" else t.status) { sh.dismiss(); toggleDone(t) },
        column(Ui.text(this, t.mark + t.title, 15f, if (t.status == "done") C.MUTED else C.INK).apply { if (t.status == "done") paintFlags = paintFlags or android.graphics.Paint.STRIKE_THRU_TEXT_FLAG }).apply {
            val sub = when { t.status == "done" -> null; t.waiting -> "${Chase.since(t)}, tagih ${prettyDay(t.chase!!)}"; else -> s.nextBlock(t.id)?.let { "${relDay(it.startTs * 1000)} ${Scheduler.fmt("HH.mm", it.startTs * 1000)}" } ?: "Belum dijadwalkan" }
            if (sub != null) addView(Ui.text(this@milestoneSheet, sub, 13f, C.MUTED)); layoutParams = grow()
        }).apply { minimumHeight = dp(48); setOnClickListener { sh.dismiss(); openTask(t) } })
    if (x.tasks.isEmpty()) sh.text("Belum ada task di milestone ini.")
    if (m.doneAt == null) {
        val add = input("Tambah task")
        sh.body.addView(row(add.apply { layoutParams = grow() }, smallButton("Tambah") {
            val n = add.text.toString().trim()
            if (n.isNotEmpty()) { sh.dismiss(); act({ Cloud.createTask(this, n, s.plans.first { it.id == m.planId }.loopId, m.planId, m.id, s.opts.len, work = true) }) { milestoneSheet(id) } }
        }).apply { setPadding(0, dp(8), 0, 0) })
    }
    sh.body.addView(Flow(this).apply {
        addView(textLink("Ubah milestone") { sh.dismiss(); milestoneEdit(m.planId, m) })
        addView(textLink(if (m.doneAt == null) "Tandai selesai" else "Buka lagi") { sh.dismiss(); if (newServer()) act({ Cloud.updateMilestone(this@milestoneSheet, m.id, JSONObject().put("done", m.doneAt == null)) }) })
    })
    if (m.doneAt == null && (m.estimateMin == null || e.unscheduledMin > 0)) sh.footer(smallButton("Tutup") { sh.dismiss() }, smallButton(if (m.estimateMin == null) "Isi jam, lalu cicil" else "Cicil ${hours(e.unscheduledMin)} sisanya", primary = true) { sh.dismiss(); cicil(m.id) })
    else sh.footer(smallButton("Tutup") { sh.dismiss() })
    sh.show()
}

// ------------------------------------------------------------------ fokus & cari

/** Sesi Kerja yang sedang berjalan langsung dipakai; selain itu boleh pilih task atau Fokus umum. */
fun Screen.focusSheet(now: Long = System.currentTimeMillis()) {
    val hidden = Cloud.archivedIds(this); val tasks = Cloud.tasks(this).filter { it.projectId !in hidden }; val shown = Repeat.visible(tasks, Cloud.day(now)); val blocks = Cloud.blocks(this); val by = tasks.associateBy { it.id }
    Today.running(tasks, blocks, now / 1000)?.let { id -> return FocusActivity.startFor(this, id, by.getValue(id).title) }
    val ids = Today.focusPicks(shown, blocks, atMs(Plan.addDays(Cloud.day(now), 1), 0) / 1000).ifEmpty { return FocusActivity.startFor(this, null, "") }
    val loops = Cloud.projects(this).associateBy { it.id }; val sh = Sheet(this, "Fokus ${Pomodoro.config(this).work} menit")
    for (t in ids.map { by.getValue(it) }) sh.body.addView(optionCard(t.title, loops[t.projectId]?.name.orEmpty(), false) { sh.dismiss(); FocusActivity.startFor(this, t.id, t.title) })
    sh.body.addView(optionCard("Fokus umum", "Tanpa task", false) { sh.dismiss(); FocusActivity.startFor(this, null, "") })
    sh.show()
}

private val FIND = linkedMapOf("loop" to "Loop", "plan" to "Project", "ms" to "Milestone", "task" to "Task", "note" to "Catatan")

/** Cari dari salinan lokal, jadi jalan juga tanpa internet. */
fun Screen.searchSheet() {
    val hidden = Cloud.archivedIds(this); val loops = Cloud.projects(this).associateBy { it.id }; val plans = Cloud.plans(this).filter { it.loopId !in hidden }.associateBy { it.id }; val rows = mutableListOf<Today.Row>()
    val sh = Sheet(this, "Cari")
    fun openPlan(id: String, notes: Boolean = false) = ProjectActivity.open(this, id, notes = notes)
    for (p in plans.values) loops[p.loopId]?.name.orEmpty().let { l -> rows += Today.Row("plan", p.id, p.name, l, p.doneAt != null, l) { openPlan(p.id) } }
    for (m in Cloud.milestones(this)) plans[m.planId]?.let { p -> rows += Today.Row("ms", m.id, m.title, p.name, m.doneAt != null, p.name) { openPlan(p.id) } }
    for (t in Cloud.shown(this).filter { it.projectId !in hidden }.sortedByDescending { it.createdAt }) { val l = loops[t.projectId]?.name.orEmpty(); val p = plans[t.planId]?.name.orEmpty()
        rows += Today.Row("task", t.id, t.title, "$l $p ${t.notes}", t.status == "done", listOf(p.ifEmpty { l }, if (t.status == "done") "selesai" else t.due?.let { "deadline ${prettyDay(it)}" }.orEmpty()).filter { it.isNotEmpty() }.joinToString(", ")) { openTask(t) } }
    for (n in Cloud.notes(this).sortedByDescending { it.createdAt }) plans[n.planId]?.let { p -> rows += Today.Row("note", n.id, n.body.lineSequence().first().ifBlank { n.url.orEmpty() }.take(160), "${n.body} ${n.reason} ${n.url.orEmpty()} ${p.name}", n.supersededBy != null, p.name) { openPlan(p.id, notes = true) } }
    val e = input("Task, project, atau catatan"); val out = column(); sh.body.addView(e); sh.body.addView(out)
    fun paint() {
        out.removeAllViews(); val q = e.text.toString().trim(); val hit = Today.search(rows, q)
        if (q.isNotEmpty() && hit.isEmpty()) out.addView(Ui.text(this, "Tidak ketemu. Coba kata lain.", 14f, C.MUTED).apply { setPadding(0, dp(14), 0, dp(14)) })
        for ((k, label) in FIND) hit.filter { it.kind == k }.takeIf { it.isNotEmpty() }?.let { l ->
            label13(out, label)
            for (r in l) out.addView(column(Ui.text(this, r.title, 15f, if (r.done) C.MUTED else C.INK), Ui.text(this, r.sub, 12f, C.MUTED).apply { if (r.sub.isEmpty()) visibility = android.view.View.GONE }).apply {
                minimumHeight = dp(48); gravity = android.view.Gravity.CENTER_VERTICAL; setPadding(0, dp(4), 0, dp(4)); layoutParams = wide(); setOnClickListener { sh.dismiss(); r.open() } })
        }
    }
    e.addTextChangedListener(object : android.text.TextWatcher { override fun afterTextChanged(x: android.text.Editable?) = paint(); override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}; override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {} })
    sh.footer(smallButton("Tutup") { sh.dismiss() }); sh.show(); e.requestFocus()
    sh.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
}
