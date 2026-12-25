package com.pengingat.jadwal

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Catat suara: bicara atau ketik, disusun AI jadi usulan, dicek dulu, baru disimpan. Kontrak: docs/suara.md. */
class VoiceActivity : Screen() {
    private var d = Voice.Draft()
    private var saved: ArrayList<String>? = null   // sesudah Simpan: id, lalu ringkasannya
    private var editing: String? = null
    private var sheet: Sheet? = null
    private var talk: Dictation? = null
    private var hint: String? = null               // keadaan server
    private var note: String? = null               // kenapa rekaman berhenti, izin
    private var toSettings = false
    private var ask = false; private var front = false

    private lateinit var head: LinearLayout
    private lateinit var body: LinearLayout
    private lateinit var foot: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var edit: EditText
    private lateinit var bar: LinearLayout
    private lateinit var barText: TextView
    private lateinit var below: LinearLayout
    private var mine = false; private var shown = ""; private var steady = false
    private val h = Handler(Looper.getMainLooper())
    private val tick = object : Runnable { override fun run() { if (talk?.state == Dictation.State.REC) { barText.text = clock(); h.postDelayed(this, 500) } } }
    private val parsed: () -> Unit = { val was = d.review; d = Voice.load(this); render(); if (Voice.error != null && front) Sfx.play(this, R.raw.sfx_gagal); if (d.review != was) scroll.scrollTo(0, 0) }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        saved = b?.getStringArrayList("saved"); editing = b?.getString("editing"); note = b?.getString("note")
        head = column(); body = column(); foot = column()
        scroll = ScrollView(this).apply { isFillViewport = true; addView(body); layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f) }
        bar = row(dot(C.BAD, 10).apply { layoutParams = LinearLayout.LayoutParams(dp(10), dp(10)).apply { marginEnd = dp(10) } }, Ui.text(this, "", 16f, C.INK, bold = true).also { barText = it }).apply { minimumHeight = dp(40) }
        edit = input("Ceritakan yang perlu dikerjakan. Boleh beberapa sekaligus, sebut hari dan jamnya.", type = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES).apply {
            gravity = Gravity.TOP; minHeight = dp(160); layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(6) }; isSaveEnabled = false
            changed { if (!mine) { val blank = d.text.isBlank(); val told = Voice.error != null || d.note.isNotEmpty(); d = d.copy(text = it, note = ""); Voice.error = null; Voice.save(this@VoiceActivity, d); if (told || blank != it.isBlank()) paintWrite() } }
        }
        below = column()
        val root = column(head, scroll, foot).apply { setBackgroundColor(C.BG) }
        Ui.applyInsets(root, dp(16)); noAutoFocus(root); setContentView(root)
        // dimatikan tepat sesudah Simpan: usulannya sudah jadi task, jangan ditawarkan lagi
        d = Voice.load(this)
        if (d.items.isNotEmpty()) { val have = (Cloud.rows(this, "tasks") + Cloud.rows(this, "repeats")).map { it.optString("id") }.toSet(); if (d.items.any { it.id in have }) { d = Voice.done(this, d) } }
        if (b == null) fromWidget(intent)
    }

    companion object { const val RECORD = "com.pengingat.jadwal.REKAM" }
    /** Dari tombol mikrofon di widget: merekam begitu layarnya tampil. Usulan yang belum disimpan dan layar yang dibuka lagi dari daftar aplikasi terakhir tidak ikut merekam. */
    private fun fromWidget(i: Intent?) { if (i?.action != RECORD || i.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return; saved = null; d = Voice.load(this); ask = !(d.review && d.items.isNotEmpty()) }
    override fun onNewIntent(i: Intent) { super.onNewIntent(i); fromWidget(i) }

    override fun onSaveInstanceState(o: Bundle) { super.onSaveInstanceState(o); o.putStringArrayList("saved", saved); o.putString("editing", editing); o.putString("note", note) }

    override fun onResume() {
        super.onResume(); front = true
        Voice.listeners += parsed; d = Voice.load(this); render(); Cloud.push(this)
        Voice.status(this) { hint = it; if (!isDestroyed && front && talk == null) render() }
        editing?.let { id -> if (sheet == null) editSheet(id) }
        if (ask) { ask = false; record() }
    }
    override fun onPause() {
        front = false; talk?.abort("Rekaman berhenti, teksnya tersimpan.")
        super.onPause(); Voice.listeners -= parsed
    }
    override fun onDestroy() { sheet?.dismiss(); h.removeCallbacksAndMessages(null); super.onDestroy() }

    override fun onPushed() { if (sheet == null && (saved != null || d.review)) super.onPushed() }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onBackPressed() = when {
        talk != null -> talk!!.abort(null)
        saved == null && d.review -> { put(d.copy(review = false)); render(); scroll.scrollTo(0, 0) }
        else -> super.onBackPressed()
    }

    private fun put(n: Voice.Draft) { d = n; Voice.save(this, n) }

    override fun render() {
        if (!::edit.isInitialized) return
        drawing(); head.removeAllViews()
        val review = saved == null && d.review && d.items.isNotEmpty()
        head.addView(row(android.widget.ImageView(this).apply { setImageResource(R.drawable.ic_t_back); setColorFilter(C.INK); setPadding(dp(4), dp(12), dp(20), dp(12)); contentDescription = "Kembali"; layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)); @Suppress("DEPRECATION") setOnClickListener { onBackPressed() } },
            Ui.text(this, if (review) "Cek dulu" else "Catat suara", 23f, C.INK, bold = true, serif = true)))
        if (saved != null) paintSaved() else if (review) paintReview() else {
            if (edit.parent == null) { body.removeAllViews(); body.addView(edit); body.addView(below) }
            paintWrite()
        }
    }

    // ------------------------------------------------------------------ menulis & merekam

    private fun clock() = "Merekam " + talk!!.seconds.let { "%02d.%02d".format(it / 60, it % 60) }
    private fun info(s: String) = row(icon(R.drawable.ic_t_warn, AMBER, 18), Ui.text(this, s, 14f, AMBER).apply { layoutParams = grow().apply { marginStart = dp(10) } }).apply {
        background = shape(Color.parseColor("#F3E6C2"), 12); setPadding(dp(14), dp(8), dp(14), dp(8)); layoutParams = wide().apply { topMargin = dp(8) }
    }
    private val AMBER = Color.parseColor("#6B4E0B")

    private fun paintWrite() {
        val t = talk; val st = t?.state ?: Dictation.State.IDLE; val rec = st != Dictation.State.IDLE; val busy = Voice.busy
        if (bar.parent == null && (rec || busy)) head.addView(bar) else if (!rec && !busy) head.removeView(bar)
        bar.getChildAt(0).visibility = if (st == Dictation.State.REC) View.VISIBLE else View.GONE
        barText.text = when { st == Dictation.State.REC -> clock(); rec -> "Menunggu kalimat terakhir…"; else -> "Menyusun task, bisa sampai 1 menit…" }
        // teks: yang sudah pasti + hasil sementara berwarna redup
        val all = if (t == null || t.partial.isEmpty()) d.text else Voice.join(d.text, t.partial)
        if (edit.text.toString() != all || shown != t?.partial.orEmpty()) {
            mine = true
            val at = if (edit.isFocused && !rec) edit.selectionStart.coerceIn(0, all.length) else all.length
            edit.setText(SpannableStringBuilder(all).apply { if (all.length > d.text.length) setSpan(ForegroundColorSpan(C.MUTED), d.text.length, all.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }); edit.setSelection(at)
            mine = false; shown = t?.partial.orEmpty()
            if (rec) scroll.post { scroll.scrollTo(0, body.height) }
        }
        edit.isEnabled = !rec && !busy
        if (rec) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        // selagi merekam hanya teksnya yang berubah: tombol yang sedang ditekan jangan diganti, nanti ketukannya hilang
        if (steady && st == Dictation.State.REC) return
        steady = st == Dictation.State.REC
        below.removeAllViews(); foot.removeAllViews()
        val has = d.text.isNotBlank(); val mic = Voice.speech(this) != null
        if (!rec && !busy) {
            (Voice.error ?: note ?: d.note.ifEmpty { null } ?: hint)?.let { below.addView(info(it)) }
            val links = Flow(this)
            if (toSettings) links.addView(textLink("Buka izin aplikasi") { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) })
            if (d.live.isNotEmpty()) links.addView(textLink("Lihat ${d.live.size} usulan tadi") { put(d.copy(review = true)); render(); scroll.scrollTo(0, 0) })
            if (has) links.addView(textLink("Hapus teks") { confirm(if (d.live.isEmpty()) "Hapus semua teksnya?" else "Hapus semua teks dan usulannya?", "Hapus", "Batal") { Voice.clear(this); note = null; d = Voice.Draft(); render() } })
            if (links.childCount > 0) below.addView(links)
            if (!mic) below.addView(Ui.text(this, "HP ini tidak punya layanan suara. Ketik saja, atau pakai mikrofon di keyboard.", 13f, C.MUTED))
        }
        below.addView(Ui.text(this, (if (mic) "Suara diproses layanan suara HP ini. " else "") + "Teksnya dikirim ke AI yang dipasang di servermu.", 13f, C.MUTED))
        when {
            busy -> foot.addView(buttons(smallButton("Batal") { Voice.cancel() }))
            rec -> foot.addView(buttons(smallButton("Selesai", primary = st == Dictation.State.REC) { talk?.stop() }.apply { isEnabled = st == Dictation.State.REC }))
            else -> {
                val go = smallButton(if (Voice.error != null) "Coba lagi" else "Susun task", primary = true) { note = null; put(d.copy(note = "")); Voice.parse(this, d.text.trim()) }
                val say = smallButton(if (has) "Rekam lagi" else "Rekam", primary = !has) { record() }
                foot.addView(if (!mic && !has) buttons(go.apply { isEnabled = false; alpha = 0.5f }) else if (!mic) buttons(go) else if (!has) buttons(say) else buttons(say, go))
            }
        }
    }

    private fun record() {
        if (talk != null || Voice.busy) return
        if (RingService.current.isNotEmpty()) { note = "Matikan alarmnya dulu, lalu rekam."; return render() }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 7)
        val eng = Voice.speech(this) ?: return render()
        note = null; toSettings = false; Voice.error = null; put(d.copy(note = ""))
        getSystemService(android.view.inputmethod.InputMethodManager::class.java).hideSoftInputFromWindow(edit.windowToken, 0); edit.clearFocus()
        talk = Dictation(eng, android.os.Build.VERSION.SDK_INT >= 33, { put(d.copy(text = Voice.join(d.text, it))) }, { if (talk != null) paintWrite() }, { Sfx.play(this, R.raw.sfx_rekam_mulai) }) { why -> talk = null; h.removeCallbacks(tick); if (why != null) note = why; render(); if (front) Sfx.play(this, if (why == null) R.raw.sfx_rekam_selesai else R.raw.sfx_gagal) }
        talk!!.start(); h.post(tick)
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(code, perms, res)
        if (res.isEmpty()) return // dibatalkan sistem, mis. layar diputar
        if (res[0] == PackageManager.PERMISSION_GRANTED) { if (front) record() else ask = true; return }
        note = "Tanpa izin mikrofon, teksnya tetap bisa diketik di sini."; toSettings = !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO); render()
    }

    // ------------------------------------------------------------------ Cek dulu

    private val COLS = linkedMapOf("title" to "judul", "loop" to "Loop", "kind" to "jenis", "priority" to "kepentingan", "start" to "waktu", "estimate" to "durasi", "due" to "deadline", "repeat" to "pengulangan", "waiting" to "menunggu")

    private fun paintReview() {
        Voice.valid(this, d.items).let { if (it != d.items) put(d.copy(items = it)) }
        body.removeAllViews(); foot.removeAllViews(); window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        body.addView(Ui.text(this, "Belum ada yang disimpan. Ketuk usulan untuk mengubahnya.", 14f, C.MUTED))
        if (d.note.isNotBlank()) body.addView(info(d.note))
        val loops = Cloud.projects(this).associate { it.id to it.name }; val plans = Cloud.plans(this).associate { it.id to it.name }; val warn = Voice.warn(this, d.items)
        for (i in d.items) body.addView(if (i.gone) row(Ui.text(this, "“${i.title}” dibuang", 14f, C.MUTED).apply { layoutParams = grow(); maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END }, textLink("Kembalikan") { up(i.id) { it.copy(gone = false) }; render() }).apply { layoutParams = wide().apply { topMargin = dp(12) } }
            else card(i, listOfNotNull(plans[i.plan] ?: loops[i.loop], "Kerja".takeIf { i.work }, if (i.priority != 2) "Kepentingan ${PRIO[i.priority]!!.lowercase()}" else null), warn[i.id]))
        val n = d.items.count { it.use }
        foot.addView(buttons(smallButton(if (n > 0) "Simpan $n task" else "Centang minimal satu", primary = n > 0) { save() }.apply { isEnabled = n > 0 }))
    }

    private fun times(i: Voice.Item): List<String> = listOfNotNull(
        i.rule?.let { "↻ " + Repeat.label(it) + if (it.start > Repeat.today()) ", mulai ${prettyDay(it.start)}" else "" },
        i.start?.let { "${Scheduler.fmt("EEE d MMM, HH.mm", it)}–${Scheduler.fmt("HH.mm", it + i.len * 60_000L)}" } ?: "Belum dijadwalkan".takeIf { i.rule == null && i.chase == null },
        i.min?.takeIf { i.start == null }?.let { "Perkiraan ${hours(it)}" }, i.due?.let { "Deadline ${prettyDay(it)}" },
        i.chase?.let { c -> "Menunggu" + listOf(i.who, i.what).filter { it.isNotBlank() }.joinToString(": ").let { if (it.isEmpty()) "" else " $it" } + ", tagih ${prettyDay(c)}" })

    private fun card(i: Voice.Item, where: List<String>, w: Voice.Warn?) = Ui.card(this).apply {
        setPadding(dp(8), dp(8), dp(14), dp(4)); alpha = if (i.on) 1f else 0.6f
        val text = column(Ui.text(this@VoiceActivity, i.title, 16f, C.INK, bold = true)).apply { layoutParams = grow(); minimumHeight = dp(48); setPadding(0, dp(8), 0, 0); setOnClickListener { editSheet(i.id) } }
        fun line(s: String, c: Int = C.INK, size: Float = 14f) = text.addView(Ui.text(this@VoiceActivity, s, size, c).apply { setPadding(0, dp(1), 0, dp(1)) })
        if (where.isNotEmpty()) line(where.joinToString(" · "), C.MUTED)
        for (x in times(i)) line(x)
        if (i.notes.isNotBlank()) line(i.notes.take(200), C.MUTED)
        val cek = COLS.filterKeys { it in i.unsure }.values
        if (cek.isNotEmpty()) text.addView(row(icon(R.drawable.ic_t_warn, AMBER, 16), Ui.text(this@VoiceActivity, "Cek: ${cek.joinToString(", ")}", 14f, AMBER, bold = true).apply { layoutParams = grow().apply { marginStart = dp(6) } }))
        for (x in w?.lines.orEmpty()) line(x, C.BAD)
        if (i.quote.isNotBlank()) line("“${i.quote}”", C.MUTED, 13f)
        addView(LinearLayout(this@VoiceActivity).apply {
            addView(CheckBox(this@VoiceActivity).apply { Ui.tint(this); isChecked = i.on; contentDescription = "Ikutkan ${i.title}"; layoutParams = LinearLayout.LayoutParams(dp(44), dp(48)); setOnClickListener { up(i.id) { it.copy(on = !it.on) }; render() } }); addView(text)
        })
        addView(Flow(this@VoiceActivity).apply {
            setPadding(dp(40), 0, 0, 0)
            addView(textLink("Ubah") { editSheet(i.id) }); addView(textLink("Buang") { up(i.id) { it.copy(gone = true) }; render() })
            w?.move?.let { m -> addView(textLink("Pindah ke ${prettyDay(Cloud.day(m))}") { up(i.id, "start") { it.copy(start = m) }; render() }) }
        })
    }

    /** Ubah satu usulan, langsung tersimpan di draf. [clear]: kolom yang tidak perlu dicek lagi. */
    private fun up(id: String, vararg clear: String, f: (Voice.Item) -> Voice.Item) = put(d.copy(items = d.items.map { if (it.id == id) f(it).let { n -> n.copy(unsure = n.unsure - clear.toSet()) } else it }))

    /** Tiap ubahan langsung masuk draf, jadi layar diputar atau aplikasi tertutup tidak menghilangkannya. */
    private fun editSheet(id: String) {
        val first = d.items.firstOrNull { it.id == id && !it.gone } ?: run { editing = null; return }
        if (sheet != null) return
        val sh = Sheet(this, "Ubah usulan"); sheet = sh; editing = id; val b = sh.body
        fun cur() = d.items.firstOrNull { it.id == id } ?: first
        fun close() { sheet = null; editing = null; sh.dismiss(); render() }
        sh.setOnCancelListener { close() }
        label13(b, "Judul"); b.addView(input("", first.title).apply { changed { s -> if (s.isNotBlank()) up(id, "title") { it.copy(title = s.trim().take(300)) } } })
        val plan = column()
        fun paintPlan() {
            plan.removeAllViews(); val i = cur(); val l = Cloud.plans(this).filter { it.doneAt == null && it.loopId == i.loop && i.loop != null }; if (l.isEmpty()) return
            label13(plan, "Project"); choice(plan, listOf<Pair<String?, String>>(null to "Tanpa Project") + l.map { it.id to it.name }, i.plan) { p -> up(id, "loop") { it.copy(plan = p) } }
        }
        val loops = Cloud.projects(this)
        label13(b, "Loop"); choice(b, listOf<Pair<String?, String>>(null to "Tanpa Loop") + loops.map { it.id to it.name }, first.loop, loops.associate { it.id to parseColor(it.color) }) { l -> up(id, "loop") { if (it.loop == l) it else it.copy(loop = l, plan = null) }; paintPlan() }
        paintPlan(); b.addView(plan)
        label13(b, "Jenis"); choice(b, listOf(false to "${Ic.RING} Pengingat", true to "${Ic.KERJA} Kerja"), first.work) { w -> up(id, "kind") { it.copy(work = w) } }

        val time = column(); b.addView(time)
        fun pick(label: String, run: () -> Unit) = smallButton(label) { run() }.apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT) }
        fun paintTime() {
            time.removeAllViews(); val i = cur()
            if (i.rule == null) {
                label13(time, "Kapan, boleh kosong"); val f = Flow(this)
                f.addView(pick(i.start?.let { Scheduler.fmt("EEE d MMM, HH.mm", it) } ?: "Pilih waktu") {
                    pickDateTime(i.start?.takeIf { it > System.currentTimeMillis() }?.let { java.util.Calendar.getInstance().apply { timeInMillis = it } }) { at -> up(id, "start") { it.copy(start = at) }; paintTime() } })
                if (i.start != null) f.addView(textLink("Tanpa jadwal") { up(id, "start") { it.copy(start = null) }; paintTime() }.apply { setPadding(dp(12), 0, dp(12), 0) })
                time.addView(f)
                label13(time, "Deadline, boleh kosong"); time.addView(pick(i.due?.let { prettyDay(it) } ?: "Pilih tanggal") { pickDate(cur().due, clear = true) { x -> up(id, "due") { it.copy(due = x) }; paintTime() } })
            }
            label13(time, "Ulangi"); time.addView(pick(i.rule?.let { Repeat.label(it) } ?: "Tidak") {
                if (repeatServer()) repeatSheet(cur().let { c -> c.rule ?: (c.start?.let { Repeat.today(it) } ?: c.due ?: Repeat.today()).let { s -> Repeat.Rule("week", days = setOf(Plan.dow(s)), monthDay = s.takeLast(2).toInt(), time = c.start?.let { (((it / 1000 + 7 * 3600) % 86400) / 60).toInt().let { m -> "%02d:%02d".format(m / 60, m % 60) } }, start = s) } }, true, "Pakai") { r, _ ->
                    // aturan punya jam dan tanggalnya sendiri
                    up(id, "repeat") { if (r == null) it.copy(rule = null) else it.copy(rule = r, start = null, due = null, chase = null, unsure = it.unsure - setOf("start", "due", "waiting")) }; paintTime()
                }
            })
            if (i.rule == null) {
                label13(time, "Menunggu orang lain"); val w = column()
                fun paintWait() {
                    w.removeAllViews(); val c = cur(); if (c.chase == null) return
                    lateinit var box: WaitBox
                    box = WaitBox(this, Cloud.Task(id, null, "", "", "todo", null, null, 0.0, 0, null, null, waitingFor = c.who, waitingWhat = c.what, chase = c.chase)) {
                        val x = box.changes() // null = sama seperti semula
                        fun s(k: String) = if (x!!.isNull(k)) "" else x.getString(k)
                        up(id, "waiting") { if (x == null) it.copy(who = c.who, what = c.what, chase = c.chase) else it.copy(who = s("waiting_for").take(200), what = s("waiting_what").take(1000), chase = s("chase")) }
                    }
                    w.addView(box.view)
                }
                choice(time, listOf(false to "Tidak", true to "Ya"), i.chase != null) { on -> up(id, "waiting") { it.copy(chase = if (on) it.chase ?: Plan.addWorkdays(Cloud.day(), Plan.CHASE_WORKDAYS) else null) }; paintWait() }
                paintWait(); time.addView(w)
            }
        }
        paintTime()
        label13(b, "Durasi (menit)"); b.addView(input("Mis. 60", first.min?.toString().orEmpty(), InputType.TYPE_CLASS_NUMBER).apply { changed { s -> s.toIntOrNull().let { m -> if (s.isEmpty() || m in 1..1440) up(id, "estimate") { it.copy(min = m) } } } })
        label13(b, "Kepentingan"); choice(b, listOf(3, 2, 1).map { it to PRIO[it]!! }, first.priority) { p -> up(id, "priority") { it.copy(priority = p) } }
        label13(b, "Catatan, boleh kosong"); b.addView(input("", first.notes, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES).apply { changed { s -> up(id) { it.copy(notes = s.take(10_000)) } } })
        sh.footer(smallButton("Selesai", primary = true) { close() }); sh.show()
    }

    // ------------------------------------------------------------------ simpan

    private fun save() {
        val l = Voice.valid(this, d.items).filter { it.use }
        if (l.isEmpty() || saved != null) return // ketukan kedua
        act({
            val u = Cloud.createAll(this, l)
            d = Voice.done(this, d); note = null
            saved = ArrayList(l.map { it.id } + l.map { i -> i.title + (times(i).firstOrNull { it != "Belum dijadwalkan" }?.let { "\n$it" } ?: "") })
            undoable(u)
        }) { Sfx.play(this, R.raw.sfx_simpan); scroll.scrollTo(0, 0) }
    }

    private fun paintSaved() {
        val s = saved!!; val ids = s.take(s.size / 2); val lines = s.drop(s.size / 2); body.removeAllViews(); foot.removeAllViews()
        val have = (Cloud.rows(this, "tasks") + Cloud.rows(this, "repeats")).map { it.optString("id") }.toSet(); val ok = ids.any { it in have }
        body.addView(Ui.card(this).apply {
            addView(Ui.title(this@VoiceActivity, if (ok) "${ids.size} task disimpan" else "Diurungkan"))
            if (!ok) addView(Ui.text(this@VoiceActivity, "Task-nya dipindah ke Tempat sampah dan bisa dipulihkan dalam 30 hari.", 14f, C.MUTED))
            else for (x in lines) addView(row(icon(R.drawable.ic_t_check, C.OK, 18), column(Ui.text(this@VoiceActivity, x.substringBefore('\n'), 15f, C.INK)).apply { if ('\n' in x) addView(Ui.text(this@VoiceActivity, x.substringAfter('\n'), 13f, C.MUTED)); layoutParams = grow().apply { marginStart = dp(10) } }).apply { setPadding(0, dp(4), 0, dp(4)) })
            if (ok && !Cloud.online(this@VoiceActivity)) addView(Ui.text(this@VoiceActivity, "Dikirim ke server saat tersambung. Alarm tetap berbunyi.", 13f, C.MUTED))
        })
        if (d.text.isNotBlank()) body.addView(info("Teks yang ditambahkan terakhir belum disusun. Teksnya masih ada di Catat lagi."))
        body.addView(buttons(smallButton("Catat lagi") { saved = null; render() }, smallButton("Selesai", primary = true) { finish() }))
    }
}
