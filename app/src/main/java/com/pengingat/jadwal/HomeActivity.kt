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

    private enum class Tab { TODAY, TASKS, SUMMARY }

    private var tab = Tab.TODAY
    private var projectFilter: String? = null
    private var showDone = false
    private var busy = false

    private lateinit var content: LinearLayout
    private lateinit var syncText: TextView
    private lateinit var tabToday: Button
    private lateinit var tabTasks: Button
    private lateinit var tabSummary: Button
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
        render()
        poller.removeCallbacks(poll)
        poller.post(poll)
    }

    override fun onPause() {
        super.onPause()
        poller.removeCallbacks(poll)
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
        content.removeAllViews()
        if (!Cloud.loggedIn(this)) { renderLogin(); return }
        focusStats = Cloud.focusStats(this)
        when (tab) {
            Tab.TODAY -> renderToday()
            Tab.TASKS -> renderTasks()
            Tab.SUMMARY -> renderSummary()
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
        for (b in Cloud.blocks(this)) {
            val s = b.startTs * 1000; val e = b.endTs * 1000
            if (s >= day1 || e <= day0) continue
            val t = b.taskId?.let { tasks[it] }
            val pr = t?.projectId?.let { projects[it] }
            val ring = if (b.ring) "dering ${Scheduler.fmt("HH.mm", s - b.ringLeadMin * 60_000L)}" else "tanpa dering"
            items += Item(s, e, t?.title ?: b.title ?: "Blok waktu", listOfNotNull(pr?.name, ring).joinToString(" · "),
                pr?.let { parseColor(it.color) } ?: C.ORANGE, true, t?.id)
        }
        val chosen = Prefs(this).calendarIds
        for (ev in CalendarRepo.instances(this, day0, day1)) {
            if (ev.allDay || (chosen.isNotEmpty() && ev.calendarId.toString() !in chosen)) continue
            val ring = "dering ${Scheduler.fmt("HH.mm", ev.begin - lead * 60_000L)}"
            items += Item(ev.begin, ev.end, ev.title, listOf("Kalender", ring).joinToString(" · "), Color.parseColor("#9A9586"), false, null)
        }
        items.sortBy { it.start }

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
                card.addView(timelineRow(it, past = it.end <= now))
            }
            if (!nowShown) card.addView(nowLine())
        }
        content.addView(card)

        val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(now))
        val open = Cloud.tasks(this).filter { it.status != "done" && it.due != null }
        val dueToday = open.filter { it.due == today }
        val late = open.filter { it.due!! < today }
        if (dueToday.isNotEmpty()) taskSection("Deadline hari ini", dueToday)
        if (late.isNotEmpty()) taskSection("Terlambat", late)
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
        chips.addView(chip("+ Project", null, false) { newProjectDialog() })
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

        val all = Cloud.tasks(this).filter { projectFilter == null || it.projectId == projectFilter }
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
        box.addView(focusStrip(t) { dlgRef?.dismiss() })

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
        (listOf<Cloud.Project?>(null) + projects).forEach { p ->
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
            setImageResource(if (s.active && s.phase == Pomodoro.Phase.WORK) R.drawable.toki_fokus else R.drawable.toki_santai)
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

    // ------------------------------------------------------------------ Ringkasan

    private fun renderSummary() {
        val projects = Cloud.projects(this)
        val byId = projects.associateBy { it.id }
        if (summaryProject != null && summaryProject !in byId) summaryProject = null
        val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, Ui.dp(this@HomeActivity, 4), 0, 0) }
        chips.addView(chip("Semua", null, summaryProject == null) { summaryProject = null; render() })
        for (p in projects) chips.addView(chip(p.name, parseColor(p.color), summaryProject == p.id) { summaryProject = p.id; render() })
        content.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chips) })

        val all = Cloud.tasks(this).filter { summaryProject == null || it.projectId == summaryProject }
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

    private fun pickDateTime(done: (Long) -> Unit) {
        val c = Calendar.getInstance().apply { add(Calendar.HOUR_OF_DAY, 1); set(Calendar.MINUTE, 0) }
        DatePickerDialog(this, { _, y, m, d ->
            TimePickerDialog(this, { _, h, min ->
                val pick = Calendar.getInstance().apply { set(y, m, d, h, min, 0); set(Calendar.MILLISECOND, 0) }
                if (pick.timeInMillis <= System.currentTimeMillis()) toast("Waktunya sudah lewat") else done(pick.timeInMillis)
            }, c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), true).show()
        }, c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH)).show()
    }

    private fun newProjectDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@HomeActivity, 20), Ui.dp(this@HomeActivity, 8), Ui.dp(this@HomeActivity, 20), 0)
        }
        val name = field(box, "Nama project", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS)
        box.addView(Ui.text(this, "Warna", 13f, C.MUTED))
        var color = palette.first()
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
        AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
            .setTitle("Project baru")
            .setView(box)
            .setPositiveButton("Buat") { _, _ ->
                val n = name.text.toString().trim()
                if (n.isNotEmpty()) act({ Cloud.createProject(this, n, color) })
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
