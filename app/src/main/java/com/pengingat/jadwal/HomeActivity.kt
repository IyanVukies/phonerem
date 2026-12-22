package com.pengingat.jadwal

import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.graphics.Typeface
import android.widget.CheckBox
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.util.Calendar

/** Layar utama: Hari ini (timeline + Fokus), Task (daftar per project), Ringkasan (prioritas). */
class HomeActivity : Activity() {

    private enum class Tab { TODAY, TASKS, SUMMARY, DAILY }

    private var tab = Tab.TODAY
    private var projectFilter: String? = null
    private var showDone = false
    private var busy = false

    private lateinit var content: LinearLayout
    private lateinit var syncText: TextView
    private lateinit var tabToday: Button
    private lateinit var tabTasks: Button
    private lateinit var tabSummary: Button
    private lateinit var tabDaily: Button
    private var focusTimeView: TextView? = null
    private val tickHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            val p = Pomodoro.state(this@HomeActivity)
            if (tab == Tab.DAILY && p.active && !p.paused) focusTimeView?.text = Pomodoro.mmss(p.left())
            tickHandler.postDelayed(this, 1000)
        }
    }
    private var summaryProject: String? = null
    private var summaryEis = true

    private val palette = listOf("#D97757", "#6A9BCC", "#55803A", "#B5452E", "#8B6CC1", "#C9A227", "#7A776C")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        RingService.ensureChannels(this)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(C.BG) }
        Ui.applyInsets(root, Ui.dp(this, 16))

        // Header: logo + judul + tombol
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(Ui.appIcon(this@HomeActivity, 40))
            addView(LinearLayout(this@HomeActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(Ui.dp(this@HomeActivity, 10), 0, 0, 0)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                addView(android.widget.ImageView(this@HomeActivity).apply {
                    setImageResource(R.drawable.timeloo_wordmark); contentDescription = "Timeloo"; adjustViewBounds = true
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, Ui.dp(this@HomeActivity, 26))
                })
                syncText = Ui.text(this@HomeActivity, "", 12f, C.MUTED)
                addView(syncText)
            })
            addView(smallButton("Sinkron") { syncNow(quiet = false) })
            addView(smallButton("Pengaturan") { startActivity(Intent(this@HomeActivity, MainActivity::class.java)) })
        })

        // Tab
        val tabs = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, Ui.dp(this@HomeActivity, 12), 0, Ui.dp(this@HomeActivity, 4))
        }
        tabToday = tabButton("Hari ini") { tab = Tab.TODAY; render(); syncNow(quiet = true) }
        tabTasks = tabButton("Task") { tab = Tab.TASKS; render(); syncNow(quiet = true) }
        tabs.addView(tabToday)
        tabSummary = tabButton("Ringkasan") { tab = Tab.SUMMARY; render(); syncNow(quiet = true) }
        tabs.addView(tabTasks, (tabTasks.layoutParams as LinearLayout.LayoutParams).apply { marginStart = Ui.dp(this@HomeActivity, 8) })
        tabs.addView(tabSummary, (tabSummary.layoutParams as LinearLayout.LayoutParams).apply { marginStart = Ui.dp(this@HomeActivity, 8) })
        tabDaily = tabButton("Daily") { tab = Tab.DAILY; render(); syncNow(quiet = true) }
        tabs.addView(tabDaily, (tabDaily.layoutParams as LinearLayout.LayoutParams).apply { marginStart = Ui.dp(this@HomeActivity, 8) })
        root.addView(tabs)

        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, Ui.dp(this@HomeActivity, 24)) }
        root.addView(ScrollView(this).apply {
            addView(content)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        })
        setContentView(root)
    }

    // Selama layar terbuka: sinkron otomatis tiap 20 detik supaya perubahan dari PC cepat terlihat.
    private val poller = android.os.Handler(android.os.Looper.getMainLooper())
    private val poll = object : Runnable {
        override fun run() {
            syncNow(quiet = true)
            poller.postDelayed(this, 20_000)
        }
    }

    override fun onResume() {
        super.onResume()
        Scheduler.ensureJobs(this)
        Pomodoro.flush(this)
        try { Surfaces.refresh(this) } catch (_: Exception) { }
        Daily.flush(this) { runOnUiThread { if (tab == Tab.DAILY) render() } }
        render()
        handleMove()
        tickHandler.removeCallbacks(tick); tickHandler.post(tick)
        poller.removeCallbacks(poll)
        poller.post(poll)
    }

    override fun onPause() {
        super.onPause()
        poller.removeCallbacks(poll)
        tickHandler.removeCallbacks(tick)
    }

    // ------------------------------------------------------------------ sinkron & aksi

    private fun syncNow(quiet: Boolean) {
        if (!Cloud.loggedIn(this) || busy) return
        busy = true
        if (!quiet) syncText.text = "Menyinkron…"
        val before = Cloud.rev(this)
        Cloud.async({ Cloud.sync(this) }) { err ->
            runOnUiThread {
                busy = false
                if (err != null && !quiet) toast(err)
                // Sinkron otomatis: gambar ulang hanya kalau ada data baru dan tidak sedang mengetik.
                val typing = (currentFocus as? EditText)?.text?.isNotEmpty() == true
                if (!quiet || (Cloud.rev(this) != before && !typing)) render() else updateSyncText()
            }
        }
    }

    /** Jalankan aksi ke server di background, lalu gambar ulang layar. */
    private fun act(work: () -> Unit, after: (() -> Unit)? = null) {
        syncText.text = "Menyimpan…"
        Cloud.async(work) { err ->
            runOnUiThread {
                if (err != null) toast(err)
                after?.invoke()
                render()
            }
        }
    }

    private fun updateSyncText() {
        val p = Prefs(this)
        syncText.text = when {
            !Cloud.loggedIn(this) -> "Belum masuk ke server"
            Cloud.lastSync(this) == 0L -> "${p.username} · belum sinkron"
            else -> "${p.username} · sinkron ${Scheduler.fmt("HH.mm", Cloud.lastSync(this))}"
        }
    }

    // ------------------------------------------------------------------ gambar layar

    private fun render() {
        updateSyncText()
        styleTab(tabToday, tab == Tab.TODAY)
        styleTab(tabTasks, tab == Tab.TASKS)
        styleTab(tabSummary, tab == Tab.SUMMARY)
        styleTab(tabDaily, tab == Tab.DAILY)
        content.removeAllViews()
        if (!Cloud.loggedIn(this)) { renderLogin(); return }
        focusStats = Cloud.focusStats(this)
        when (tab) {
            Tab.TODAY -> renderToday()
            Tab.TASKS -> renderTasks()
            Tab.SUMMARY -> renderSummary()
            Tab.DAILY -> renderDaily()
        }
    }

    private fun renderLogin() {
        val p = Prefs(this)
        val card = Ui.card(this)
        card.addView(Ui.title(this, "Masuk ke server"))
        card.addView(Ui.text(this, "Task dan jadwal disimpan di server pribadimu, jadi bisa dibuka dari HP dan PC.", 14f, C.MUTED))
        val server = field(card, "Alamat server", p.serverUrl, InputType.TYPE_TEXT_VARIATION_URI)
        val user = field(card, "Username", p.username, InputType.TYPE_CLASS_TEXT)
        val pass = field(card, "Password", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        card.addView(Ui.button(this, "Masuk") {
            if (user.text.isBlank() || pass.text.isEmpty()) { toast("Isi username dan password"); return@button }
            syncText.text = "Masuk…"
            Cloud.async({
                Cloud.login(this, server.text.toString(), user.text.toString(), pass.text.toString())
                Cloud.sync(this)
            }) { err -> runOnUiThread { if (err != null) toast(err); render() } }
        })
        content.addView(card)
        content.addView(Ui.text(this, "Pengingat dari Google Calendar tetap jalan walaupun belum masuk.", 13f, C.MUTED).apply {
            setPadding(0, Ui.dp(this@HomeActivity, 12), 0, 0)
        })
    }

    // ---- Hari ini
    private data class Item(val start: Long, val end: Long, val title: String, val sub: String, val color: Int, val isTask: Boolean, val taskId: String?)

    private fun renderToday() {
        val now = System.currentTimeMillis()
        val day0 = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val day1 = day0 + 24 * 3600_000L
        val projects = Cloud.projects(this).associateBy { it.id }
        val tasks = Cloud.tasks(this).associateBy { it.id }
        val lead = Prefs(this).leads.first()

        val items = mutableListOf<Item>()
        val allBlocks = Cloud.blocks(this)
        for (b in allBlocks) {
            val s = b.startTs * 1000; val e = b.endTs * 1000
            if (s >= day1 || e <= day0) continue
            val t = b.taskId?.let { tasks[it] }
            val pr = t?.projectId?.let { projects[it] }
            val ring = if (b.ring) "dering ${Scheduler.fmt("HH.mm", s - b.ringLeadMin * 60_000L)}" else "tanpa dering"
            // Bentrok = beririsan (selesai tepat saat yang lain mulai tidak dihitung); hanya penanda, tidak memblokir.
            val doneTask = { id: String? -> id != null && tasks[id]?.status == "done" }
            val clash = if (e <= now || doneTask(b.taskId)) null else allBlocks.filter { o -> o.id != b.id && !doneTask(o.taskId) && o.startTs < b.endTs && b.startTs < o.endTs }
                .maxByOrNull { o -> minOf(o.endTs, b.endTs) - maxOf(o.startTs, b.startTs) }
            val clashText = clash?.let { o ->
                val mins = (minOf(o.endTs, b.endTs) - maxOf(o.startTs, b.startTs)) / 60
                "\n⚠ Bentrok dengan “${o.taskId?.let { id -> tasks[id]?.title } ?: o.title ?: "Blok waktu"}” · $mins mnt"
            } ?: ""
            val isDone = t?.status == "done"
            items += Item(s, e, t?.title ?: b.title ?: "Blok waktu",
                if (isDone) listOfNotNull(pr?.name, "✓ selesai").joinToString(" · ") else listOfNotNull(pr?.name, ring).joinToString(" · ") + clashText,
                pr?.let { parseColor(it.color) } ?: C.ORANGE, true, t?.id)
        }
        val chosen = Prefs(this).calendarIds
        for (ev in CalendarRepo.instances(this, day0, day1)) {
            if (ev.allDay || (chosen.isNotEmpty() && ev.calendarId.toString() !in chosen)) continue
            val ring = "dering ${Scheduler.fmt("HH.mm", ev.begin - lead * 60_000L)}"
            items += Item(ev.begin, ev.end, ev.title, listOf("Kalender", ring).joinToString(" · "), Color.parseColor("#9A9586"), false, null)
        }
        items.sortBy { it.start }

        for (a in Stale.list(this, now).take(5)) content.addView(staleCard(a))
        content.addView(focusCard(day0))

        content.addView(Ui.text(this, Scheduler.fmt("EEEE, d MMMM", now), 20f, C.INK, serif = true).apply {
            setPadding(0, Ui.dp(this@HomeActivity, 8), 0, Ui.dp(this@HomeActivity, 4))
        })

        val card = Ui.card(this)
        if (items.isEmpty()) {
            card.addView(Ui.text(this, "Belum ada jadwal hari ini.", 16f, C.INK, serif = true))
            card.addView(Ui.text(this, "Buka tab Task, ketuk sebuah task, lalu pilih Jadwalkan.", 14f, C.MUTED))
        } else {
            var nowShown = false
            for (it in items) {
                if (!nowShown && it.start > now) { card.addView(nowLine()); nowShown = true }
                card.addView(timelineRow(it, past = it.end <= now || it.sub.contains("✓ selesai")))
            }
            if (!nowShown) card.addView(nowLine())
        }
        content.addView(card)

        val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(now))
        val hiddenProjects = Cloud.archivedIds(this)
        val open = Cloud.tasks(this).filter { it.status != "done" && it.due != null && it.projectId !in hiddenProjects }
        val dueToday = open.filter { it.due == today }
        val late = open.filter { it.due!! < today }
        if (dueToday.isNotEmpty()) taskSection("Deadline hari ini", dueToday)
        if (late.isNotEmpty()) taskSection("Terlambat", late)
    }

    /** Sesi sudah lewat tapi belum ditandai selesai. */
    private fun staleCard(a: Stale.Ask): View = Ui.card(this).apply {
        addView(Ui.text(this@HomeActivity, "“${a.task.title}” sudah?", 16f, C.INK, bold = true))
        addView(Ui.text(this@HomeActivity, "Jadwalnya ${Scheduler.fmt("EEE d MMM, HH.mm", a.block.startTs * 1000)}–${Scheduler.fmt("HH.mm", a.block.endTs * 1000)}", 13f, C.MUTED))
        addView(LinearLayout(this@HomeActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, Ui.dp(this@HomeActivity, 8), 0, 0)
            addView(smallButton("✓ Sudah", primary = true) { act({ Cloud.updateTask(this@HomeActivity, a.task.id, JSONObject().put("status", "done")) }) })
            addView(smallButton("Geser") { moveStale(a) })
        })
        setOnClickListener { openTask(a.task) }
    }

    private fun moveStale(a: Stale.Ask) {
        // tebakan pertama: hari deadline di jam yang sama; kalau tidak ada, jam yang sama terdekat
        val now = System.currentTimeMillis()
        val old = Calendar.getInstance().apply { timeInMillis = a.block.startTs * 1000 }
        fun at(c: Calendar) = c.apply { set(Calendar.HOUR_OF_DAY, old.get(Calendar.HOUR_OF_DAY)); set(Calendar.MINUTE, old.get(Calendar.MINUTE)); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
        var first = a.task.due?.split("-")?.let { d -> at(Calendar.getInstance().apply { set(d[0].toInt(), d[1].toInt() - 1, d[2].toInt()) }) }
        if (first == null || first.timeInMillis <= now) first = at(Calendar.getInstance())
        if (first.timeInMillis <= now) first.add(Calendar.DAY_OF_YEAR, 1)
        pickDateTime(first) { ms -> act({ Cloud.moveStale(this, a.task, a.block, ms) }) { toast("Digeser ke ${Scheduler.fmt("EEE d MMM, HH.mm", ms)}") } }
    }

    /** Dibuka dari tombol "Geser" di notifikasi. */
    private fun handleMove() {
        val id = intent?.getStringExtra(Stale.X_MOVE) ?: return
        intent.removeExtra(Stale.X_MOVE)
        Stale.list(this).firstOrNull { it.task.id == id }?.let { Stale.cancel(this, it.block.id); moveStale(it) }
    }

    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        setIntent(i)
    }

    private fun nowLine() = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, Ui.dp(this@HomeActivity, 4), 0, Ui.dp(this@HomeActivity, 4))
        addView(Ui.text(this@HomeActivity, "Sekarang ${Scheduler.fmt("HH.mm", System.currentTimeMillis())}", 12f, C.ORANGE_DARK, bold = true))
        addView(View(this@HomeActivity).apply { setBackgroundColor(C.ORANGE) },
            LinearLayout.LayoutParams(0, Ui.dp(this@HomeActivity, 2), 1f).apply { marginStart = Ui.dp(this@HomeActivity, 8) })
    }

    private fun timelineRow(it: Item, past: Boolean) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(0, Ui.dp(this@HomeActivity, 8), 0, Ui.dp(this@HomeActivity, 8))
        alpha = if (past) 0.5f else 1f
        addView(LinearLayout(this@HomeActivity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(Ui.dp(this@HomeActivity, 52), LinearLayout.LayoutParams.WRAP_CONTENT)
            addView(Ui.text(this@HomeActivity, Scheduler.fmt("HH.mm", it.start), 14f, C.INK, bold = true))
            addView(Ui.text(this@HomeActivity, Scheduler.fmt("HH.mm", it.end), 12f, C.MUTED))
        })
        addView(dot(it.color, 10), LinearLayout.LayoutParams(Ui.dp(this@HomeActivity, 10), Ui.dp(this@HomeActivity, 10)).apply {
            topMargin = Ui.dp(this@HomeActivity, 7); marginEnd = Ui.dp(this@HomeActivity, 10)
        })
        addView(LinearLayout(this@HomeActivity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            addView(Ui.text(this@HomeActivity, it.title, 15f, C.INK, bold = it.isTask))
            addView(Ui.text(this@HomeActivity, it.sub, 12f, C.MUTED))
        })
        val tid = it.taskId
        if (tid != null) setOnClickListener { Cloud.tasks(this@HomeActivity).find { t -> t.id == tid }?.let { t -> openTask(t) } }
    }

    private fun taskSection(title: String, list: List<Cloud.Task>) {
        val card = Ui.card(this)
        card.addView(Ui.title(this, title))
        val projects = Cloud.projects(this).associateBy { it.id }
        for (t in list) card.addView(taskRow(t, projects))
        content.addView(card)
    }

    // ---- Task
    private fun renderTasks() {
        val projects = Cloud.projects(this)
        val byId = projects.associateBy { it.id }
        if (projectFilter != null && projectFilter !in byId) projectFilter = null

        // Chip project
        val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, Ui.dp(this@HomeActivity, 4), 0, 0) }
        chips.addView(chip("Semua", null, projectFilter == null) { projectFilter = null; render() })
        for (p in projects) chips.addView(chip(p.name, parseColor(p.color), projectFilter == p.id) { projectFilter = p.id; render() })
        byId[projectFilter]?.let { p -> chips.addView(chip("Kelola…", null, false) { projectDialog(p) }) }
        chips.addView(chip("+ Project", null, false) { projectDialog(null) })
        val arch = Cloud.projects(this, archived = true)
        if (arch.isNotEmpty()) chips.addView(chip("Arsip (${arch.size})", null, false) { archiveDialog() })
        content.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chips) })

        // Tambah task cepat
        val add = Ui.card(this)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val input = EditText(this).apply {
            hint = if (projectFilter == null) "Tambah task…" else "Tambah task di ${byId[projectFilter]?.name}…"
            textSize = 16f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_DONE
            Ui.tint(this)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val submit = {
            val title = input.text.toString().trim()
            if (title.isNotEmpty()) {
                input.setText("")
                val pid = projectFilter
                act({ Cloud.createTask(this, title, pid) })
            }
        }
        input.setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_DONE) { submit(); true } else false }
        row.addView(input)
        row.addView(smallButton("Tambah", primary = true) { submit() })
        add.addView(row)
        content.addView(add)

        val hidden = arch.map { it.id }.toSet()
        val all = Cloud.tasks(this).filter { (projectFilter == null || it.projectId == projectFilter) && it.projectId !in hidden }
        val doing = all.filter { it.status == "doing" }
        val todo = all.filter { it.status == "todo" }
        val done = all.filter { it.status == "done" }

        if (doing.isEmpty() && todo.isEmpty()) {
            content.addView(Ui.card(this).apply {
                addView(Ui.text(this@HomeActivity, if (done.isEmpty()) "Belum ada task." else "Semua task selesai.", 16f, C.INK, serif = true))
                addView(Ui.text(this@HomeActivity, "Ketik di atas lalu tekan Tambah.", 14f, C.MUTED))
            })
        }
        if (doing.isNotEmpty()) taskGroup("Sedang jalan", doing, byId)
        if (todo.isNotEmpty()) taskGroup("Belum", todo, byId)
        if (done.isNotEmpty()) {
            content.addView(Ui.text(this, (if (showDone) "▾ " else "▸ ") + "Selesai (${done.size})", 14f, C.MUTED, bold = true).apply {
                setPadding(0, Ui.dp(this@HomeActivity, 16), 0, Ui.dp(this@HomeActivity, 4))
                setOnClickListener { showDone = !showDone; render() }
            })
            if (showDone) taskGroup(null, done.sortedByDescending { it.createdAt }, byId)
        }
    }

    private fun taskGroup(title: String?, list: List<Cloud.Task>, projects: Map<String, Cloud.Project>) {
        val card = Ui.card(this)
        if (title != null) card.addView(Ui.text(this, title, 13f, C.MUTED, bold = true))
        for (t in list) card.addView(taskRow(t, projects))
        content.addView(card)
    }

    private val PRIO = mapOf(1 to "Tinggi", 2 to "Normal", 3 to "Rendah")
    private val COMPLEXITY = mapOf(1 to "Ringan", 2 to "Sedang", 3 to "Berat")
    private fun prioColor(p: Int) = when (p) { 1 -> 0xFFA33A22.toInt(); 2 -> 0xFF7A5C12.toInt(); else -> 0xFF3F6A28.toInt() }

    private var focusStats: Map<String?, Pair<Int, Int>> = emptyMap()

    private fun taskRow(t: Cloud.Task, projects: Map<String, Cloud.Project>): View {
        val subs = Cloud.subtasks(this).filter { it.taskId == t.id }
        val nextBlock = Cloud.blocks(this).filter { it.taskId == t.id && it.endTs * 1000 > System.currentTimeMillis() }.minByOrNull { it.startTs }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, Ui.dp(this@HomeActivity, 8), 0, Ui.dp(this@HomeActivity, 8))
            setOnClickListener { openTask(t) }
        }
        row.addView(checkCircle(t.status) {
            val next = if (t.status == "done") "todo" else "done"
            act({ Cloud.updateTask(this, t.id, JSONObject().put("status", next)) })
        })
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@HomeActivity, 12), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        col.addView(Ui.text(this, t.title, 15f, if (t.status == "done") C.MUTED else C.INK).apply {
            if (t.status == "done") paintFlags = paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
        })
        val sub = SpannableStringBuilder()
        t.priority?.takeIf { it != 2 }?.let { pr ->
            val s = sub.length
            sub.append("⚑ ${PRIO[pr]}")
            sub.setSpan(ForegroundColorSpan(prioColor(pr)), s, sub.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sub.setSpan(StyleSpan(Typeface.BOLD), s, sub.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        t.projectId?.let { projects[it] }?.let { p ->
            if (sub.isNotEmpty()) sub.append("  ·  ")
            val s = sub.length
            sub.append("● ")
            sub.setSpan(ForegroundColorSpan(parseColor(p.color)), s, s + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sub.append(p.name)
        }
        fun part(x: String) { if (sub.isNotEmpty()) sub.append("  ·  "); sub.append(x) }
        if (t.isWork) part("🎯 Kerja")
        if (subs.isNotEmpty()) part("☑ ${subs.count { it.done }}/${subs.size}")
        focusStats[t.id]?.let { part("🍅 ${it.first}") }
        t.due?.let { part("deadline ${prettyDate(it)}") }
        t.estimateMin?.let { part("$it mnt") }
        nextBlock?.let { part("jadwal ${Scheduler.fmt("EEE HH.mm", it.startTs * 1000)}") }
        if (sub.isNotEmpty()) col.addView(Ui.text(this, "", 12f, C.MUTED).apply { text = sub })
        row.addView(col)
        return row
    }

    // ------------------------------------------------------------------ dialog task

    private fun openTask(t: Cloud.Task) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@HomeActivity, 20), Ui.dp(this@HomeActivity, 8), Ui.dp(this@HomeActivity, 20), 0)
        }
        val title = field(box, "Judul", t.title, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        var dlgRef: AlertDialog? = null

        // Jenis: menentukan tombol di layar dering
        var work = t.isWork
        val strip = focusStrip(t) { dlgRef?.dismiss() }
        val mine = Pomodoro.state(this).let { it.active && it.taskId == t.id }
        box.addView(Ui.text(this, "Jenis", 13f, C.MUTED).apply { setPadding(0, Ui.dp(this@HomeActivity, 6), 0, 0) })
        val kindRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val kindChips = mutableListOf<Pair<Boolean, TextView>>()
        fun paintKind() {
            kindChips.forEach { (v, c) -> styleChip(c, v == work) }
            strip.visibility = if (work || mine) View.VISIBLE else View.GONE
        }
        listOf(false to "🔔 Pengingat", true to "🎯 Kerja").forEach { (v, label) ->
            val c = chip(label, null, v == work) { work = v; paintKind() }
            kindChips += v to c; kindRow.addView(c)
        }
        box.addView(kindRow)
        box.addView(strip)
        paintKind()

        // Status
        var status = t.status
        box.addView(Ui.text(this, "Status", 13f, C.MUTED))
        val statusRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val labels = listOf("todo" to "Belum", "doing" to "Jalan", "done" to "Selesai")
        val statusChips = mutableListOf<TextView>()
        fun paintStatus() = statusChips.forEachIndexed { i, c -> styleChip(c, labels[i].first == status) }
        labels.forEach { (key, label) ->
            val c = chip(label, null, key == status) { status = key; paintStatus() }
            statusChips += c; statusRow.addView(c)
        }
        box.addView(statusRow)

        // Project
        var project = t.projectId
        box.addView(Ui.text(this, "Project", 13f, C.MUTED).apply { setPadding(0, Ui.dp(this@HomeActivity, 10), 0, 0) })
        val projRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val projects = Cloud.projects(this)
        val projChips = mutableListOf<Pair<String?, TextView>>()
        fun paintProj() = projChips.forEach { (id, c) -> styleChip(c, id == project) }
        (listOf<Cloud.Project?>(null) + projects + Cloud.projects(this, archived = true).filter { it.id == t.projectId }).forEach { p ->
            val c = chip(p?.name ?: "Tanpa project", p?.let { parseColor(it.color) }, p?.id == project) { project = p?.id; paintProj() }
            projChips += p?.id to c; projRow.addView(c)
        }
        box.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(projRow) })

        // Kepentingan (kolom priority; kosong dianggap Normal)
        var priority: Int = t.priority ?: 2
        box.addView(Ui.text(this, "Kepentingan", 13f, C.MUTED).apply { setPadding(0, Ui.dp(this@HomeActivity, 10), 0, 0) })
        val prioRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val prioChips = mutableListOf<Pair<Int, TextView>>()
        fun paintPrio() = prioChips.forEach { (v, c) -> styleChip(c, v == priority) }
        listOf(3, 2, 1).forEach { v ->
            val c = chip(PRIO[v]!!, null, v == priority) { priority = v; paintPrio() }
            prioChips += v to c; prioRow.addView(c)
        }
        box.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(prioRow) })

        // Complexity: tingkat kesulitan, bukan durasi. Ketuk lagi untuk mengosongkan.
        var complexity = t.complexity
        box.addView(Ui.text(this, "Complexity · seberapa sulit, bukan seberapa lama", 13f, C.MUTED).apply { setPadding(0, Ui.dp(this@HomeActivity, 10), 0, 0) })
        val cxRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val cxChips = mutableListOf<Pair<Int, TextView>>()
        fun paintCx() = cxChips.forEach { (v, c) -> styleChip(c, v == complexity) }
        listOf(1, 2, 3).forEach { v ->
            val c = chip(COMPLEXITY[v]!!, null, v == complexity) { complexity = if (complexity == v) null else v; paintCx() }
            cxChips += v to c; cxRow.addView(c)
        }
        box.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(cxRow) })

        // Subtask (langsung tersimpan)
        val subHead = Ui.text(this, "Subtask", 13f, C.MUTED).apply { setPadding(0, Ui.dp(this@HomeActivity, 12), 0, 0) }
        box.addView(subHead)
        val subList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(subList)
        fun paintSubs() {
            subList.removeAllViews()
            val list = Cloud.subtasks(this).filter { it.taskId == t.id }
            subHead.text = if (list.isEmpty()) "Subtask" else "Subtask  ${list.count { it.done }}/${list.size}"
            for (st in list) subList.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(CheckBox(this@HomeActivity).apply {
                    text = st.title
                    textSize = 15f
                    isChecked = st.done
                    setTextColor(if (st.done) C.MUTED else C.INK)
                    if (st.done) paintFlags = paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
                    buttonTintList = android.content.res.ColorStateList.valueOf(0xFF55803A.toInt())
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    setOnCheckedChangeListener { _, on -> act({ Cloud.setSubtaskDone(this@HomeActivity, st.id, on) }) { paintSubs() } }
                })
                addView(TextView(this@HomeActivity).apply {
                    text = "✕"
                    textSize = 16f
                    setTextColor(C.MUTED)
                    contentDescription = "Hapus subtask ${st.title}"
                    val pd = Ui.dp(this@HomeActivity, 12)
                    setPadding(pd, pd / 2, pd / 2, pd / 2)
                    setOnClickListener { act({ Cloud.deleteSubtask(this@HomeActivity, st.id) }) { paintSubs() } }
                })
            })
        }
        paintSubs()
        val subRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val subInput = EditText(this).apply {
            hint = "Tambah subtask…"
            textSize = 15f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_DONE
            Ui.tint(this)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val addSub = {
            val v = subInput.text.toString().trim()
            if (v.isNotEmpty()) { subInput.setText(""); act({ Cloud.createSubtask(this, t.id, v) }) { paintSubs() } }
        }
        subInput.setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_DONE) { addSub(); true } else false }
        subRow.addView(subInput)
        subRow.addView(smallButton("Tambah") { addSub() })
        box.addView(subRow)

        // Deadline + estimasi
        var due = t.due
        val dueBtn = Ui.button(this, "", Ui.Style.GHOST) {}
        fun paintDue() { dueBtn.text = if (due == null) "Deadline: belum ada" else "Deadline: ${prettyDate(due!!)}" }
        paintDue()
        dueBtn.setOnClickListener {
            val c = Calendar.getInstance()
            due?.let { d -> d.split("-").let { c.set(it[0].toInt(), it[1].toInt() - 1, it[2].toInt()) } }
            DatePickerDialog(this, { _, y, m, d -> due = "%04d-%02d-%02d".format(y, m + 1, d); paintDue() },
                c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH)).apply {
                setButton(DatePickerDialog.BUTTON_NEUTRAL, "Hapus") { _, _ -> due = null; paintDue() }
            }.show()
        }
        box.addView(dueBtn)
        val est = field(box, "Perkiraan durasi (menit)", t.estimateMin?.toString() ?: "", InputType.TYPE_CLASS_NUMBER)

        // Jadwal (blok waktu)
        box.addView(Ui.text(this, "Jadwal (berdering seperti telepon)", 13f, C.MUTED).apply { setPadding(0, Ui.dp(this@HomeActivity, 12), 0, 0) })
        val blockList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(blockList)
        fun paintBlocks() {
            blockList.removeAllViews()
            val bs = Cloud.blocks(this).filter { it.taskId == t.id && it.endTs * 1000 > System.currentTimeMillis() - 24 * 3600_000L }
            if (bs.isEmpty()) blockList.addView(Ui.text(this, "Belum dijadwalkan.", 14f, C.MUTED))
            for (b in bs) blockList.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(Ui.text(this@HomeActivity,
                    "${Scheduler.fmt("EEE d MMM, HH.mm", b.startTs * 1000)}–${Scheduler.fmt("HH.mm", b.endTs * 1000)}\n" +
                        if (b.ring) "dering ${b.ringLeadMin} mnt sebelumnya" else "tanpa dering", 14f, C.INK).apply {
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                })
                addView(smallButton("Hapus") { act({ Cloud.deleteBlock(this@HomeActivity, b.id) }) { paintBlocks() } })
            })
        }
        paintBlocks()
        box.addView(Ui.button(this, "+ Jadwalkan", Ui.Style.OUTLINE) {
            pickDateTime { startMs ->
                val minutes = est.text.toString().toIntOrNull() ?: t.estimateMin ?: 60
                act({ Cloud.createBlock(this, t.id, startMs, minutes, Prefs(this).leads.first()) }) { paintBlocks() }
            }
        })

        val dlg = AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Simpan") { _, _ ->
                val ch = JSONObject()
                val newTitle = title.text.toString().trim()
                if (newTitle.isNotEmpty() && newTitle != t.title) ch.put("title", newTitle)
                if (status != t.status) ch.put("status", status)
                if (work != t.isWork) ch.put("kind", if (work) "work" else "reminder")
                if (priority != (t.priority ?: 2)) ch.put("priority", priority)
                if (complexity != t.complexity) ch.put("complexity", complexity ?: JSONObject.NULL)
                if (project != t.projectId) ch.put("project_id", project ?: JSONObject.NULL)
                if (due != t.due) ch.put("due", due ?: JSONObject.NULL)
                val e = est.text.toString().toIntOrNull()
                if (e != t.estimateMin) ch.put("estimate_min", e ?: JSONObject.NULL)
                if (ch.length() > 0) act({ Cloud.updateTask(this, t.id, ch) })
            }
            .setNegativeButton("Tutup", null)
            .setNeutralButton("Hapus task") { _, _ ->
                AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
                    .setMessage("Hapus \"${t.title}\" beserta jadwalnya?")
                    .setPositiveButton("Hapus") { _, _ -> act({ Cloud.deleteTask(this, t.id) }) }
                    .setNegativeButton("Batal", null).show()
            }
            .create()
        dlgRef = dlg
        dlg.show()
    }

    // ------------------------------------------------------------------ Fokus (Pomodoro)

    /** Kartu kecil di atas Hari ini: 🍅 hari ini + tombol mulai / status timer. */
    private fun focusCard(day0: Long): View {
        val s = Pomodoro.state(this)
        val (n, mins) = Cloud.focusSince(this, day0)
        val card = Ui.card(this)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(android.widget.ImageView(this).apply {
            setImageResource(if (s.active && s.phase == Pomodoro.Phase.WORK) R.drawable.toki_fokus else if (s.active) R.drawable.toki_istirahat else R.drawable.toki_santai)
            contentDescription = null
        }, LinearLayout.LayoutParams(Ui.dp(this, 40), Ui.dp(this, 40)))
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@HomeActivity, 10), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        if (s.active) {
            col.addView(Ui.text(this, "${Pomodoro.label(s.phase)}${if (s.paused) " · dijeda" else ""}", 15f, C.INK, bold = true))
            col.addView(Ui.text(this, if (s.paused) "sisa ${Pomodoro.mmss(s.left())}" else "sampai ${Scheduler.fmt("HH.mm", s.endAt)} · ${s.title.ifBlank { "Fokus umum" }}", 12f, C.MUTED).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
            row.addView(col)
            row.addView(smallButton("Buka", primary = true) { startActivity(Intent(this, FocusActivity::class.java)) })
        } else {
            col.addView(Ui.text(this, "Fokus", 15f, C.INK, bold = true))
            col.addView(Ui.text(this, if (n == 0) "Belum ada 🍅 hari ini" else "$n🍅 hari ini · $mins mnt", 12f, C.MUTED))
            row.addView(col)
            row.addView(smallButton("Mulai ${Pomodoro.config(this).work} mnt", primary = true) { FocusActivity.startFor(this, null, "") })
        }
        card.addView(row)
        card.setOnClickListener { startActivity(Intent(this, FocusActivity::class.java)) }
        return card
    }

    /** Strip 🍅 di detail task + tombol ▶ Fokus. */
    private fun focusStrip(t: Cloud.Task, beforeStart: () -> Unit): View {
        val st = focusStats[t.id]
        val last = (Cloud.focus(this) + Pomodoro.pending(this)).filter { it.taskId == t.id }.maxByOrNull { it.endTs }
        val s = Pomodoro.state(this)
        val running = s.active && s.taskId == t.id
        val strip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply { cornerRadius = Ui.dp(this@HomeActivity, 14).toFloat(); setColor(C.ORANGE_SOFT) }
            setPadding(Ui.dp(this@HomeActivity, 14), Ui.dp(this@HomeActivity, 10), Ui.dp(this@HomeActivity, 10), Ui.dp(this@HomeActivity, 10))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = Ui.dp(this@HomeActivity, 10) }
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val dark = Color.parseColor("#7E3820")
        col.addView(Ui.text(this, if (st == null) "Belum ada 🍅" else "🍅 ${st.first} · ${st.second} mnt fokus", 15f, dark, bold = true))
        col.addView(Ui.text(this, when {
            running -> "Sedang berjalan · ${Pomodoro.label(s.phase)}"
            last != null -> "Terakhir: ${Scheduler.fmt("EEE d MMM, HH.mm", last.endTs * 1000)}"
            else -> "${Pomodoro.config(this).work} mnt fokus, lalu istirahat"
        }, 12f, dark))
        strip.addView(col)
        strip.addView(smallButton(if (running) "Buka" else "▶ Fokus", primary = true) {
            beforeStart()
            if (running) startActivity(Intent(this, FocusActivity::class.java)) else FocusActivity.startFor(this, t.id, t.title)
        })
        return strip
    }

    // ------------------------------------------------------------------ Daily Life

    /** Satu baris aktivitas: ikon · nama · info utama · info pendukung · tombol; ketuk baris untuk detail. */
    private fun activityRow(iconRes: Int, tint: Int, name: String, primary: String, support: String, pct: Int?,
                            actions: List<View>, onDetail: () -> Unit, primaryRef: ((TextView) -> Unit)? = null): View {
        val d = { v: Int -> Ui.dp(this, v) }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(d(4), d(14), d(4), d(14))
            isClickable = true
            setOnClickListener { onDetail() }
        }
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(android.widget.ImageView(this).apply {
            setImageResource(iconRes); setColorFilter(tint); contentDescription = null
            setPadding(d(9), d(9), d(9), d(9))
            background = GradientDrawable().apply { cornerRadius = d(12).toFloat(); setColor(Color.argb(38, Color.red(tint), Color.green(tint), Color.blue(tint))) }
        }, LinearLayout.LayoutParams(d(40), d(40)))
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(d(12), 0, d(6), 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        col.addView(Ui.text(this, name, 11f, C.MUTED, bold = true).apply { letterSpacing = 0.06f })
        val pv = Ui.text(this, primary, 24f, C.INK, bold = true).apply { fontFeatureSettings = "tnum" }
        primaryRef?.invoke(pv)
        col.addView(pv)
        col.addView(Ui.text(this, support, 13f, C.MUTED).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
        top.addView(col)
        top.addView(Ui.text(this, "›", 22f, C.MUTED).apply { setPadding(d(6), 0, d(2), 0); contentDescription = "Detail $name" })
        row.addView(top)
        val bottom = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(d(52), d(10), 0, 0) }
        if (pct != null) bottom.addView(android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100; progress = pct.coerceIn(0, 100)
            progressTintList = android.content.res.ColorStateList.valueOf(C.ORANGE)
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(C.BORDER)
        }, LinearLayout.LayoutParams(0, d(6), 1f).apply { marginEnd = d(8) })
        else bottom.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        for (a in actions) bottom.addView(a)
        row.addView(bottom)
        return row
    }

    private fun divider() = View(this).apply { setBackgroundColor(C.BORDER) }

    private fun renderDaily() {
        focusTimeView = null
        content.addView(Ui.text(this, Scheduler.fmt("EEEE, d MMMM", System.currentTimeMillis()), 20f, C.INK, serif = true).apply {
            setPadding(0, Ui.dp(this@HomeActivity, 8), 0, Ui.dp(this@HomeActivity, 4))
        })
        val card = Ui.card(this)
        // Hydration
        val today = Daily.sipsToday(this)
        val sips = today.sumOf { it.sips }; val ml = today.sumOf { it.ml }; val tgt = Daily.targetMl(this)
        card.addView(activityRow(R.drawable.ic_daily_drop, C.ORANGE_DARK, "HYDRATION", "$sips teguk",
            "≈ ${"%,d".format(ml).replace(',', '.')} / ${"%,d".format(tgt).replace(',', '.')} ml" + if (ml >= tgt) " · target ✓" else "",
            (ml * 100 / tgt.coerceAtLeast(1)),
            listOf(smallButton("+1 teguk", primary = true) { Daily.addSip(this); render() },
                smallButton("Urungkan") { if (!Daily.undoSip(this)) toast("Belum ada teguk hari ini."); render() }),
            { hydrationDetail() }))
        card.addView(divider(), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1))
        // Sleep
        val a = Daily.activeSleep(this); val last = Daily.doneSleeps(this).firstOrNull()
        val (sp, ss) = when {
            a != null -> Daily.fmtDur(System.currentTimeMillis() / 1000 - a.effSleep) to "Sedang tidur · sejak ${Scheduler.fmt("HH.mm", a.effSleep * 1000)}"
            last != null -> Daily.fmtDur(last.durationS) to "Tidur ${Scheduler.fmt("HH.mm", last.effSleep * 1000)} · Bangun ${Scheduler.fmt("HH.mm", (last.effWake ?: 0) * 1000)}"
            else -> "—" to "Belum ada catatan tidur"
        }
        card.addView(activityRow(R.drawable.ic_daily_moon, Color.parseColor("#3E5675"), "SLEEP", sp, ss, null,
            listOf(darkButton(if (a != null) "Wake" else "Sleep") { toast(Daily.toggleSleep(this)); render() }),
            { sleepDetail() }))
        card.addView(divider(), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1))
        // Focus (Pomodoro yang sama dengan layar Fokus, notifikasi, dan widget)
        val p = Pomodoro.state(this); val cfg = Pomodoro.config(this)
        val (n, mins) = Cloud.focusSince(this, Daily.dayStart() * 1000)
        val focusActions = if (!p.active) listOf(smallButton("Mulai ${cfg.work} mnt", primary = true) { FocusActivity.startFor(this, null, "") })
        else listOf(smallButton(if (p.paused) "Lanjut" else "Jeda") { if (p.paused) Pomodoro.resume(this) else Pomodoro.pause(this); render() },
            smallButton("Stop") { Pomodoro.stop(this); render() })
        val what = if (p.phase == Pomodoro.Phase.WORK) p.title.ifBlank { "Fokus umum" } else Pomodoro.label(p.phase)
        card.addView(activityRow(R.drawable.ic_daily_timer, C.ORANGE_DARK, "FOCUS",
            if (p.active) Pomodoro.mmss(p.left()) else "%02d:00".format(cfg.work),
            if (p.active) "${if (p.paused) "Dijeda · " else ""}🍅 ${if (p.phase == Pomodoro.Phase.WORK) p.done + 1 else p.done}/${cfg.every} · $what"
            else if (n > 0) "Siap fokus · $n 🍅 · $mins mnt hari ini" else "Siap fokus",
            if (p.active) (((p.total - p.left()) * 100) / p.total.coerceAtLeast(1)).toInt() else 0,
            focusActions, { startActivity(Intent(this, FocusActivity::class.java)) }) { focusTimeView = it })
        content.addView(card)
        if (Daily.pending(this) > 0) content.addView(Ui.text(this, "${Daily.pending(this)} catatan menunggu dikirim ke server.", 12f, C.MUTED).apply {
            setPadding(Ui.dp(this@HomeActivity, 4), Ui.dp(this@HomeActivity, 8), 0, 0)
        })
    }

    private fun darkButton(label: String, onClick: () -> Unit) = smallButton(label) { onClick() }.apply {
        setTextColor(Color.WHITE)
        background = GradientDrawable().apply { cornerRadius = Ui.dp(this@HomeActivity, 10).toFloat(); setColor(C.INK) }
        minWidth = Ui.dp(this@HomeActivity, 88); minimumWidth = minWidth
    }

    private fun sheet(title: String, build: (LinearLayout, () -> Unit) -> Unit) {
        val d = { v: Int -> Ui.dp(this, v) }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(d(20), d(8), d(20), d(8)) }
        val scroll = ScrollView(this).apply { addView(box) }
        var dlg: AlertDialog? = null
        val reopen = { dlg?.dismiss(); render(); sheet(title, build) }
        build(box, reopen)
        dlg = AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
            .setTitle(title).setView(scroll).setPositiveButton("Tutup", null).create()
        dlg.setOnDismissListener { render() }
        dlg.show()
    }

    private fun label(box: LinearLayout, s: String) = box.addView(Ui.text(this, s, 11f, C.MUTED, bold = true).apply {
        letterSpacing = 0.06f; setPadding(0, Ui.dp(this@HomeActivity, 14), 0, Ui.dp(this@HomeActivity, 4))
    })

    private fun logRow(box: LinearLayout, left: String, mid: String, right: String, onDelete: (() -> Unit)?) {
        box.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, Ui.dp(this@HomeActivity, 6), 0, Ui.dp(this@HomeActivity, 6))
            addView(Ui.text(this@HomeActivity, left, 14f, C.MUTED), LinearLayout.LayoutParams(Ui.dp(this@HomeActivity, 56), LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(Ui.text(this@HomeActivity, mid, 14f, C.INK), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(Ui.text(this@HomeActivity, right, 13f, C.MUTED))
            if (onDelete != null) addView(Ui.text(this@HomeActivity, "✕", 15f, C.MUTED).apply {
                setPadding(Ui.dp(this@HomeActivity, 14), Ui.dp(this@HomeActivity, 4), Ui.dp(this@HomeActivity, 4), Ui.dp(this@HomeActivity, 4))
                contentDescription = "Hapus $left"; setOnClickListener { onDelete() }
            })
        })
    }

    private fun bars(box: LinearLayout, values: List<Double>, labels: List<String>, color: Int, dim: Int) {
        val d = { v: Int -> Ui.dp(this, v) }
        val max = (values.maxOrNull() ?: 0.0).coerceAtLeast(0.0001)
        box.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            values.forEachIndexed { i, v ->
                addView(LinearLayout(this@HomeActivity).apply {
                    orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM
                    addView(View(this@HomeActivity).apply {
                        background = GradientDrawable().apply { cornerRadius = d(4).toFloat(); setColor(if (i == values.lastIndex) color else dim) }
                    }, LinearLayout.LayoutParams(d(14), maxOf(d(3), (d(52) * (v / max)).toInt())))
                    addView(Ui.text(this@HomeActivity, labels[i], 11f, if (i == values.lastIndex) C.INK else C.MUTED, bold = i == values.lastIndex))
                }, LinearLayout.LayoutParams(0, d(72), 1f))
            }
        })
    }

    private val hariPendek = listOf("Min", "Sen", "Sel", "Rab", "Kam", "Jum", "Sab")
    private fun dayLabel(startS: Long) = hariPendek[Calendar.getInstance().apply { timeInMillis = startS * 1000 }.get(Calendar.DAY_OF_WEEK) - 1]

    private fun hydrationDetail() = sheet("Hydration") { box, reopen ->
        val today = Daily.sipsToday(this); val tgt = Daily.targetMl(this)
        box.addView(Ui.text(this, "${today.sumOf { it.sips }} teguk ≈ ${today.sumOf { it.ml }} ml · ${today.sumOf { it.ml } * 100 / tgt.coerceAtLeast(1)}% dari $tgt ml", 14f, C.INK))
        label(box, "HARI INI")
        if (today.isEmpty()) box.addView(Ui.text(this, "Belum ada teguk hari ini.", 14f, C.MUTED))
        // teguk berdekatan (≤ 2 menit) digabung
        val groups = mutableListOf<MutableList<Daily.Sip>>()
        for (x in today) { val g = groups.lastOrNull(); if (g != null && g.last().ts - x.ts <= 120) g += x else groups += mutableListOf(x) }
        for (g in groups) logRow(box, Scheduler.fmt("HH.mm", g.first().ts * 1000), "+${g.sumOf { it.sips }} teguk", "≈ ${g.sumOf { it.ml }} ml") {
            Daily.removeSips(this, g.map { it.id }); reopen()
        }
        label(box, "7 HARI · ml")
        val all = Daily.sips(this)
        val days = (6 downTo 0).map { Daily.dayStart(-it) }
        bars(box, days.map { d0 -> all.filter { it.ts >= d0 && it.ts < d0 + 86400 }.sumOf { it.ml }.toDouble() }, days.map { dayLabel(it) }, C.ORANGE, Color.parseColor("#EBC9B8"))
        label(box, "PENGATURAN (ikut sinkron ke PC)")
        fun num(title: String, key: String, cur: Int, lo: Int, hi: Int) {
            box.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                addView(Ui.text(this@HomeActivity, title, 14f, C.INK), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(EditText(this@HomeActivity).apply {
                    setText(cur.toString()); inputType = InputType.TYPE_CLASS_NUMBER; imeOptions = EditorInfo.IME_ACTION_DONE
                    gravity = Gravity.END; Ui.tint(this)
                    setOnEditorActionListener { v, _, _ ->
                        val n = v.text.toString().toIntOrNull()
                        if (n == null || n !in lo..hi) toast("Nilai harus $lo–$hi") else { Daily.setPref(this@HomeActivity, key, n); reopen() }
                        true
                    }
                }, LinearLayout.LayoutParams(Ui.dp(this@HomeActivity, 90), LinearLayout.LayoutParams.WRAP_CONTENT))
            })
        }
        num("1 teguk ≈ (ml)", "hydration.ml_per_sip", Daily.mlPerSip(this), 1, 500)
        num("Target harian (ml)", "hydration.target_ml", tgt, 100, 10000)
        box.addView(Ui.text(this, "Estimasi pribadi, bukan ukuran pasti atau rekomendasi medis. Catatan lama tidak ikut berubah.", 12f, C.MUTED))
    }

    private fun pickTime(initialS: Long, done: (Long) -> Unit) {
        val c = Calendar.getInstance().apply { timeInMillis = initialS * 1000 }
        TimePickerDialog(this, { _, h, m ->
            // waktu terdekat dengan acuan (boleh melewati tengah malam)
            val t = Calendar.getInstance().apply { timeInMillis = initialS * 1000; set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, m); set(Calendar.SECOND, 0) }
            var ts = t.timeInMillis / 1000
            if (ts - initialS > 12 * 3600) ts -= 86400 else if (initialS - ts > 12 * 3600) ts += 86400
            done(ts)
        }, c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), true).show()
    }

    private fun sleepDetail() = sheet("Sleep") { box, reopen ->
        val a = Daily.activeSleep(this); val done = Daily.doneSleeps(this); val cur = a ?: done.firstOrNull()
        if (cur == null) box.addView(Ui.text(this, "Tekan Sleep sebelum tidur dan Wake setelah bangun.", 14f, C.MUTED))
        else {
            label(box, if (a != null) "SESI BERJALAN" else "SESI TERAKHIR")
            fun timeRow(title: String, field: String, value: Long, pressed: Long?, edited: Boolean) {
                box.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, Ui.dp(this@HomeActivity, 4), 0, Ui.dp(this@HomeActivity, 4))
                    addView(Ui.text(this@HomeActivity, title, 14f, C.MUTED), LinearLayout.LayoutParams(Ui.dp(this@HomeActivity, 64), LinearLayout.LayoutParams.WRAP_CONTENT))
                    addView(smallButton(Scheduler.fmt("HH.mm", value * 1000)) {
                        pickTime(value) { ts -> Daily.patchSleep(this@HomeActivity, cur, field, ts)?.let { toast(it) }; reopen() }
                    })
                    addView(Ui.text(this@HomeActivity, pressed?.let { "  ditekan ${Scheduler.fmt("HH.mm", it * 1000)}" } ?: "", 12f, C.MUTED),
                        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    if (edited) addView(Ui.text(this@HomeActivity, "pakai tombol", 12f, C.ORANGE_DARK).apply {
                        setPadding(Ui.dp(this@HomeActivity, 8), Ui.dp(this@HomeActivity, 6), 0, Ui.dp(this@HomeActivity, 6))
                        setOnClickListener { Daily.patchSleep(this@HomeActivity, cur, field, null)?.let { toast(it) }; reopen() }
                    })
                })
            }
            timeRow("Tidur", "actual_sleep_ts", cur.effSleep, cur.sleepTs, cur.actualSleepTs != null)
            if (a == null) {
                timeRow("Bangun", "actual_wake_ts", cur.effWake ?: 0, cur.wakeTs, cur.actualWakeTs != null)
                box.addView(Ui.text(this, "Durasi ${Daily.fmtDur(cur.durationS)}", 14f, C.INK))
            }
        }
        label(box, "RIWAYAT")
        for (r in done.take(6)) logRow(box, "${dayLabel(r.effSleep)} →", dayLabel(r.effWake ?: r.effSleep), Daily.fmtDur(r.durationS)) {
            Daily.deleteSleep(this, r); reopen()
        }
        box.addView(Ui.text(this, "+ Tambah sesi yang lupa dicatat", 14f, C.ORANGE_DARK).apply {
            setPadding(0, Ui.dp(this@HomeActivity, 10), 0, Ui.dp(this@HomeActivity, 4))
            setOnClickListener {
                val y = Calendar.getInstance().apply { add(Calendar.DAY_OF_MONTH, -1) }
                DatePickerDialog(this@HomeActivity, { _, yy, mm, dd ->
                    val base = Calendar.getInstance().apply { set(yy, mm, dd, 23, 0, 0) }.timeInMillis / 1000
                    pickTime(base) { sTs ->
                        pickTime(base + 7 * 3600 + 1800) { wTs0 ->
                            val wTs = if (wTs0 <= sTs) wTs0 + 86400 else wTs0
                            Daily.addManualSleep(this@HomeActivity, sTs, wTs)?.let { toast(it) }; reopen()
                        }
                    }
                }, y.get(Calendar.YEAR), y.get(Calendar.MONTH), y.get(Calendar.DAY_OF_MONTH)).apply { setTitle("Tanggal tidur") }.show()
            }
        })
        label(box, "7 MALAM · jam")
        val nights = (6 downTo 0).map { Daily.dayStart(-it) }
        bars(box, nights.map { d0 -> done.filter { (it.effWake ?: 0) >= d0 && (it.effWake ?: 0) < d0 + 86400 }.sumOf { it.durationS } / 3600.0 },
            nights.map { dayLabel(it) }, Color.parseColor("#4F6A8A"), Color.parseColor("#C4CFDC"))
    }

    // ------------------------------------------------------------------ Ringkasan

    private fun renderSummary() {
        val projects = Cloud.projects(this)
        val byId = projects.associateBy { it.id }
        if (summaryProject != null && summaryProject !in byId) summaryProject = null
        val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, Ui.dp(this@HomeActivity, 4), 0, 0) }
        chips.addView(chip("Semua", null, summaryProject == null) { summaryProject = null; render() })
        for (p in projects) chips.addView(chip(p.name, parseColor(p.color), summaryProject == p.id) { summaryProject = p.id; render() })
        content.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chips) })

        val hidden = Cloud.archivedIds(this)
        val all = Cloud.tasks(this).filter { (summaryProject == null || it.projectId == summaryProject) && it.projectId !in hidden }
        val blocks = Cloud.blocks(this)
        val open = all.filter { it.status != "done" }
        val doing = all.count { it.status == "doing" }

        // 4 angka
        val stats = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = Ui.dp(this@HomeActivity, 12) }
        }
        fun stat(num: String, label: String, color: Int = C.INK, extra: String? = null, extraColor: Int = C.MUTED) {
            stats.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply { cornerRadius = Ui.dp(this@HomeActivity, 12).toFloat(); setColor(C.CARD); setStroke(Ui.dp(this@HomeActivity, 1), C.BORDER) }
                setPadding(Ui.dp(this@HomeActivity, 10), Ui.dp(this@HomeActivity, 8), Ui.dp(this@HomeActivity, 6), Ui.dp(this@HomeActivity, 8))
                val sb = SpannableStringBuilder(num)
                if (extra != null) { val s0 = sb.length; sb.append(extra); sb.setSpan(ForegroundColorSpan(extraColor), s0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); sb.setSpan(android.text.style.RelativeSizeSpan(0.55f), s0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
                addView(Ui.text(this@HomeActivity, "", 22f, color).apply { text = sb })
                addView(Ui.text(this@HomeActivity, label, 11f, C.MUTED))
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { if (stats.childCount > 0) marginStart = Ui.dp(this@HomeActivity, 8) })
        }
        val wip = Priority.WIP_LIMIT_DEFAULT
        stat("${all.size}", "Total")
        stat("${all.count { it.status == "todo" }}", "Belum")
        stat("$doing", "Jalan", extra = "/$wip", extraColor = if (doing > wip) C.BAD else C.MUTED)
        stat("${all.count { it.status == "done" }}", "Selesai", C.OK)
        content.addView(stats)

        // Priority Analysis
        val card = Ui.card(this)
        card.addView(Ui.title(this, "Priority Analysis"))
        val seg = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable().apply { cornerRadius = Ui.dp(this@HomeActivity, 999).toFloat(); setColor(Color.parseColor("#EFEDE4")) }
            setPadding(Ui.dp(this@HomeActivity, 3), Ui.dp(this@HomeActivity, 3), Ui.dp(this@HomeActivity, 3), Ui.dp(this@HomeActivity, 3))
        }
        fun segBtn(label: String, on: Boolean, click: () -> Unit) = TextView(this).apply {
            text = label; textSize = 13f; gravity = Gravity.CENTER
            setTextColor(if (on) C.INK else C.MUTED)
            typeface = Typeface.create(Typeface.SANS_SERIF, if (on) Typeface.BOLD else Typeface.NORMAL)
            if (on) background = GradientDrawable().apply { cornerRadius = Ui.dp(this@HomeActivity, 999).toFloat(); setColor(Color.WHITE) }
            setOnClickListener { click() }
            layoutParams = LinearLayout.LayoutParams(0, Ui.dp(this@HomeActivity, 38), 1f)
        }
        seg.addView(segBtn("Eisenhower", summaryEis) { summaryEis = true; render() })
        seg.addView(segBtn("Impact–Complexity", !summaryEis) { summaryEis = false; render() })
        card.addView(seg)

        val quads: List<Triple<String, String, Int>> = if (summaryEis) listOf(
            Triple("do", "Kerjakan", Color.parseColor("#F7E1DB")), Triple("schedule", "Jadwalkan", Color.parseColor("#F6E3D9")),
            Triple("minimize", "Minimalkan", Color.parseColor("#EFEDE4")), Triple("review", "Tinjau ulang", Color.parseColor("#EFEDE4")),
        ) else listOf(
            Triple("quick", "Quick Wins", Color.parseColor("#E4EDDC")), Triple("major", "Major Work", Color.parseColor("#F6E3D9")),
            Triple("fill", "Fill-ins", Color.parseColor("#EFEDE4")), Triple("low", "Low Value", Color.parseColor("#EFEDE4")),
        )
        val quadOf = { t: Cloud.Task -> if (summaryEis) Priority.eisQuadrant(t, blocks) else Priority.icQuadrant(t) }
        val order = if (summaryEis) Priority.byDue else Priority.byImportanceThenDue
        val grouped = open.groupBy(quadOf)
        for (r in 0..1) {
            val line = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = Ui.dp(this@HomeActivity, 8) }
            }
            for (c in 0..1) {
                val (key, name, bg) = quads[r * 2 + c]
                val list = grouped[key].orEmpty().sortedWith(order)
                line.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = GradientDrawable().apply { cornerRadius = Ui.dp(this@HomeActivity, 12).toFloat(); setColor(bg) }
                    setPadding(Ui.dp(this@HomeActivity, 10), Ui.dp(this@HomeActivity, 8), Ui.dp(this@HomeActivity, 10), Ui.dp(this@HomeActivity, 8))
                    minimumHeight = Ui.dp(this@HomeActivity, 84)
                    addView(Ui.text(this@HomeActivity, "$name · ${list.size}", 12f, C.INK, bold = true))
                    for (t in list.take(3)) addView(Ui.text(this@HomeActivity, t.title, 12f, C.INK).apply {
                        maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                        setOnClickListener { openTask(t) }
                    })
                    if (list.size > 3) addView(Ui.text(this@HomeActivity, "+${list.size - 3} lainnya", 12f, C.MUTED))
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply { if (c == 1) marginStart = Ui.dp(this@HomeActivity, 8) })
            }
            card.addView(line)
        }
        val restKey = if (summaryEis) "nodeadline" else "unclassified"
        val rest = grouped[restKey].orEmpty().sortedWith(Priority.byImportanceThenDue)
        if (rest.isNotEmpty()) {
            card.addView(Ui.text(this, if (summaryEis) "Belum ada deadline · ${rest.size}" else "Unclassified (complexity kosong) · ${rest.size}", 12f, C.MUTED, bold = true).apply {
                setPadding(0, Ui.dp(this@HomeActivity, 10), 0, 0)
            })
            for (t in rest.take(5)) card.addView(Ui.text(this, "• ${t.title}", 13f, C.ORANGE_DARK).apply {
                setOnClickListener { openTask(t) }; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            })
            if (rest.size > 5) card.addView(Ui.text(this, "+${rest.size - 5} lainnya", 12f, C.MUTED))
        }
        content.addView(card)

        // Deadline dekat: lewat + 7 hari ke depan
        val soon = open.filter { val d = Priority.daysLeft(it); d != null && d <= 7 }.sortedWith(Priority.byDue)
        val dl = Ui.card(this)
        dl.addView(Ui.title(this, "Deadline dekat"))
        if (soon.isEmpty()) dl.addView(Ui.text(this, "Tidak ada deadline 7 hari ke depan.", 14f, C.MUTED))
        for (t in soon) dl.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, Ui.dp(this@HomeActivity, 4), 0, Ui.dp(this@HomeActivity, 4))
            addView(Ui.text(this@HomeActivity, t.title, 14f, C.INK).apply {
                maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            val late = (Priority.daysLeft(t) ?: 0) < 0
            addView(Ui.text(this@HomeActivity, Priority.dueText(t, blocks), 13f, if (late) C.BAD else C.MUTED, bold = late).apply { setPadding(Ui.dp(this@HomeActivity, 8), Ui.dp(this@HomeActivity, 3), 0, Ui.dp(this@HomeActivity, 3)) })
            setOnClickListener { openTask(t) }
        })
        content.addView(dl)
    }

    private fun pickDateTime(initial: Calendar? = null, done: (Long) -> Unit) {
        val c = initial ?: Calendar.getInstance().apply { add(Calendar.HOUR_OF_DAY, 1); set(Calendar.MINUTE, 0) }
        DatePickerDialog(this, { _, y, m, d ->
            TimePickerDialog(this, { _, h, min ->
                val pick = Calendar.getInstance().apply { set(y, m, d, h, min, 0); set(Calendar.MILLISECOND, 0) }
                if (pick.timeInMillis <= System.currentTimeMillis()) toast("Waktunya sudah lewat") else done(pick.timeInMillis)
            }, c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), true).show()
        }, c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH)).show()
    }

    private fun archiveDialog() {
        val list = Cloud.projects(this, archived = true)
        val counts = Cloud.tasks(this).groupingBy { it.projectId }.eachCount()
        AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
            .setTitle("Arsip project")
            .setItems(list.map { "${it.name} · ${counts[it.id] ?: 0} task" }.toTypedArray()) { _, i ->
                val p = list[i]
                AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
                    .setTitle(p.name).setMessage("Kembalikan project ini ke daftar?")
                    .setPositiveButton("Kembalikan") { _, _ -> act({ Cloud.updateProject(this, p.id, JSONObject().put("archived", false)) }) }
                    .setNeutralButton("Hapus…") { _, _ -> deleteProjectDialog(p) }
                    .setNegativeButton("Batal", null).show()
            }
            .setNegativeButton("Tutup", null).show()
    }

    private fun deleteProjectDialog(p: Cloud.Project) {
        val n = Cloud.tasks(this).count { it.projectId == p.id }
        val b = AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert).setTitle("Hapus “${p.name}”?")
        fun del(withTasks: Boolean) = act({ Cloud.deleteProject(this, p.id, withTasks) })
        if (n == 0) {
            b.setMessage("Project ini kosong.").setPositiveButton("Hapus") { _, _ -> del(false) }.setNegativeButton("Batal", null).show()
            return
        }
        var withTasks = false
        b.setSingleChoiceItems(arrayOf("Simpan $n task (pindah ke Tanpa project)", "Hapus $n task beserta jadwal dan catatan fokusnya"), 0) { _, i -> withTasks = i == 1 }
            .setPositiveButton("Hapus project") { _, _ ->
                if (!withTasks) del(false)
                else AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
                    .setMessage("Yakin hapus $n task di “${p.name}”? Tidak bisa dibatalkan.")
                    .setPositiveButton("Hapus semua") { _, _ -> del(true) }.setNegativeButton("Batal", null).show()
            }
            .setNegativeButton("Batal", null).show()
    }

    /** p = null: project baru. */
    private fun projectDialog(p: Cloud.Project?) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@HomeActivity, 20), Ui.dp(this@HomeActivity, 8), Ui.dp(this@HomeActivity, 20), 0)
        }
        val name = field(box, "Nama project", p?.name ?: "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS)
        box.addView(Ui.text(this, "Warna", 13f, C.MUTED))
        var color = p?.color ?: palette.first()
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, Ui.dp(this@HomeActivity, 6), 0, 0) }
        val swatches = mutableListOf<Pair<String, View>>()
        fun paint() = swatches.forEach { (c, v) -> v.background = swatch(c, c == color) }
        for (c in palette) {
            val v = View(this).apply { setOnClickListener { color = c; paint() }; contentDescription = "Warna $c" }
            swatches += c to v
            row.addView(v, LinearLayout.LayoutParams(Ui.dp(this, 36), Ui.dp(this, 36)).apply { marginEnd = Ui.dp(this@HomeActivity, 8) })
        }
        paint()
        box.addView(row)
        var ref: AlertDialog? = null
        if (p != null) {
            val open = Cloud.tasks(this).count { it.projectId == p.id && it.status != "done" }
            box.addView(Ui.text(this, if (open > 0) "Arsipkan: $open task yang belum selesai ikut tersembunyi, tapi jadwalnya tetap berdering."
                else "Arsipkan: project disembunyikan, task dan riwayatnya tetap ada.", 13f, C.MUTED).apply { setPadding(0, Ui.dp(this@HomeActivity, 16), 0, Ui.dp(this@HomeActivity, 6)) })
            box.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(smallButton("Arsipkan") { ref?.dismiss(); projectFilter = null; act({ Cloud.updateProject(this@HomeActivity, p.id, JSONObject().put("archived", true)) }) })
                addView(smallButton("Hapus…") { ref?.dismiss(); deleteProjectDialog(p) })
            })
        }
        ref = AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
            .setTitle(if (p == null) "Project baru" else "Kelola project")
            .setView(box)
            .setPositiveButton(if (p == null) "Buat" else "Simpan") { _, _ ->
                val n = name.text.toString().trim()
                if (n.isNotEmpty()) act({
                    if (p == null) Cloud.createProject(this, n, color)
                    else Cloud.updateProject(this, p.id, JSONObject().put("name", n).put("color", color))
                })
            }
            .setNegativeButton("Batal", null).show()
    }

    // ------------------------------------------------------------------ komponen kecil

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun parseColor(hex: String) = try { Color.parseColor(hex) } catch (_: Exception) { C.ORANGE }

    private fun prettyDate(iso: String): String = try {
        val p = iso.split("-")
        val c = Calendar.getInstance().apply { set(p[0].toInt(), p[1].toInt() - 1, p[2].toInt()) }
        Scheduler.fmt("EEE d MMM", c.timeInMillis)
    } catch (_: Exception) { iso }

    private fun field(parent: LinearLayout, label: String, value: String, type: Int): EditText {
        parent.addView(Ui.text(this, label, 13f, C.MUTED).apply { setPadding(0, Ui.dp(this@HomeActivity, 8), 0, 0) })
        return EditText(this).apply { setText(value); inputType = type; textSize = 16f; Ui.tint(this); parent.addView(this) }
    }

    private fun smallButton(label: String, primary: Boolean = false, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 13f
        stateListAnimator = null
        minHeight = Ui.dp(this@HomeActivity, 40); minimumHeight = minHeight
        minWidth = 0; minimumWidth = 0
        setPadding(Ui.dp(this@HomeActivity, 12), 0, Ui.dp(this@HomeActivity, 12), 0)
        setTextColor(if (primary) Color.WHITE else C.INK)
        background = GradientDrawable().apply {
            cornerRadius = Ui.dp(this@HomeActivity, 10).toFloat()
            setColor(if (primary) C.ORANGE else C.ORANGE_SOFT)
        }
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, Ui.dp(this@HomeActivity, 40)).apply {
            marginStart = Ui.dp(this@HomeActivity, 6)
        }
    }

    private fun tabButton(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 15f
        stateListAnimator = null
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(0, Ui.dp(this@HomeActivity, 44), 1f)
    }

    private fun styleTab(b: Button, on: Boolean) {
        b.setTextColor(if (on) Color.WHITE else C.INK)
        b.background = GradientDrawable().apply {
            cornerRadius = Ui.dp(this@HomeActivity, 12).toFloat()
            setColor(if (on) C.INK else C.CARD)
            if (!on) setStroke(Ui.dp(this@HomeActivity, 1), C.BORDER)
        }
    }

    private fun chip(label: String, dotColor: Int?, selected: Boolean, onClick: () -> Unit): TextView = TextView(this).apply {
        val sb = SpannableStringBuilder()
        if (dotColor != null) {
            sb.append("● ")
            sb.setSpan(ForegroundColorSpan(dotColor), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        sb.append(label)
        text = sb
        textSize = 14f
        gravity = Gravity.CENTER
        minHeight = Ui.dp(this@HomeActivity, 40)
        setPadding(Ui.dp(this@HomeActivity, 14), 0, Ui.dp(this@HomeActivity, 14), 0)
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, Ui.dp(this@HomeActivity, 40)).apply {
            marginEnd = Ui.dp(this@HomeActivity, 8); topMargin = Ui.dp(this@HomeActivity, 6)
        }
        styleChip(this, selected)
    }

    private fun styleChip(c: TextView, on: Boolean) {
        c.setTextColor(if (on) C.ORANGE_DARK else C.INK)
        c.background = GradientDrawable().apply {
            cornerRadius = Ui.dp(this@HomeActivity, 999).toFloat()
            setColor(if (on) C.ORANGE_SOFT else C.CARD)
            setStroke(Ui.dp(this@HomeActivity, 1), if (on) C.ORANGE else C.BORDER)
        }
    }

    private fun checkCircle(status: String, onClick: () -> Unit) = TextView(this).apply {
        val size = Ui.dp(this@HomeActivity, 28)
        layoutParams = LinearLayout.LayoutParams(size, size)
        gravity = Gravity.CENTER
        textSize = 14f
        contentDescription = if (status == "done") "Tandai belum selesai" else "Tandai selesai"
        text = if (status == "done") "✓" else ""
        setTextColor(Color.WHITE)
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            when (status) {
                "done" -> setColor(C.OK)
                "doing" -> { setColor(C.ORANGE_SOFT); setStroke(Ui.dp(this@HomeActivity, 2), C.ORANGE) }
                else -> { setColor(Color.TRANSPARENT); setStroke(Ui.dp(this@HomeActivity, 2), C.MUTED) }
            }
        }
        setOnClickListener { onClick() }
    }

    private fun dot(color: Int, sizeDp: Int) = View(this).apply {
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }
        minimumWidth = Ui.dp(this@HomeActivity, sizeDp)
    }

    private fun swatch(hex: String, selected: Boolean) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(parseColor(hex))
        if (selected) setStroke(Ui.dp(this@HomeActivity, 3), C.INK)
    }
}
