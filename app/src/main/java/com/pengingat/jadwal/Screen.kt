package com.pengingat.jadwal

import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.Dialog
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.net.ConnectivityManager
import android.net.Network
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.util.Calendar

/** Dasar semua layar data: aksi lewat antrean, Urungkan, spanduk offline, detail task, dan komponen kecil. */
abstract class Screen : Activity() {
    abstract fun render()

    // ------------------------------------------------------------------ aksi, Urungkan, status kirim

    /** Aksi langsung berlaku di HP (kirimnya di belakang layar), lalu gambar ulang. */
    fun act(work: () -> Unit, after: (() -> Unit)? = null) {
        try { work() } catch (e: Exception) { toast("Gagal menyimpan di HP: ${e.message}"); return }
        render()
        after?.invoke()
    }

    /** false + pemberitahuan kalau servernya belum 0.9. */
    fun newServer(): Boolean {
        if (Cloud.api(this) >= 9) return true
        toast(if (Cloud.api(this) == 0) "Sinkron sekali dulu, lalu coba lagi." else "Server perlu di-update")
        return false
    }

    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val dialogs = mutableListOf<Dialog>()
    private var bar: View? = null
    companion object { private var undo: Cloud.Undo? = null; private var undoUntil = 0L; private var undoAfter: (() -> Unit)? = null }

    /** Dialog yang sedang tampil: bar Urungkan harus muncul di atasnya. */
    fun track(d: Dialog) { dialogs += d; d.setOnDismissListener { dialogs -= d; showBar() } }

    /** Bar bawah "… dihapus  Urungkan", 10 detik; tetap ada walau pindah layar. */
    fun undoable(u: Cloud.Undo, after: (() -> Unit)? = null) {
        undo = u; undoUntil = System.currentTimeMillis() + Cloud.UNDO_MS; undoAfter = after
        showBar()
    }

    private fun showBar() {
        bar?.let { (it.parent as? ViewGroup)?.removeView(it) }; bar = null
        val u = undo ?: return; val left = undoUntil - System.currentTimeMillis()
        if (left <= 0) return
        val host = (dialogs.lastOrNull { it.isShowing }?.window?.decorView ?: findViewById<View>(android.R.id.content)) as? FrameLayout ?: return
        val v = row(
            Ui.text(this, u.text, 14f, Color.WHITE).apply { layoutParams = grow(); maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END },
            smallButton("Urungkan") {
                undo = null; showBar()
                if (!u.run(this)) toast("Sudah terhapus di server, dan server ini belum punya Tempat sampah.")
                render(); undoAfter?.invoke()
            }.apply { setTextColor(Color.parseColor("#F0A083")); typeface = Typeface.DEFAULT_BOLD; inset(this, shape(Color.parseColor("#3A3834"), 10, Color.parseColor("#55524C"))) },
        ).apply { background = shape(Color.parseColor("#2B2A27"), 12); setPadding(dp(16), dp(4), dp(8), dp(4)); elevation = dp(6).toFloat() }
        val nav = window.decorView.rootWindowInsets?.let { @Suppress("DEPRECATION") it.systemWindowInsetBottom } ?: 0
        host.addView(v, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
            val m = dp(14); setMargins(m, m, m, m + if (dialogs.any { it.isShowing }) 0 else nav)
        })
        bar = v
        main.postDelayed({ if (bar === v) { (v.parent as? ViewGroup)?.removeView(v); bar = null } }, left)
    }

    private val changed: () -> Unit = { onPushed() }
    /** Dipanggil setelah tiap percobaan kirim/sinkron. */
    open fun onPushed() { if (!typing() && sign() != drawn) render() }
    private var drawn = ""
    private fun sign() = listOf(Cloud.rev(this), Cloud.pending(this), Cloud.online(this), Cloud.lastError == null, Cloud.notice(this), Cloud.loggedIn(this), Cloud.api(this)).joinToString("|")
    /** Panggil di awal render(): penanda "Belum terkirim" hanya tampil kalau pengirimannya memang tertahan. */
    fun drawing() {
        drawn = sign(); focusStats = Cloud.focusStats(this)
        unsent = if (Cloud.pending(this) > 0 && (!Cloud.online(this) || Cloud.lastError != null || Cloud.unsentNew(this))) Cloud.unsent(this) else emptySet()
    }
    /** Kolom isian tidak boleh fokus sendiri saat layar dibuka: dikira sedang mengetik, lalu layar berhenti menyegarkan. */
    fun noAutoFocus(v: ViewGroup) { v.isFocusableInTouchMode = true; v.descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS }
    /** Jangan menggambar ulang layar saat pengguna sedang mengetik. */
    fun typing() = (currentFocus as? EditText)?.text?.isNotEmpty() == true

    private val net = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { main.postDelayed({ Cloud.push(applicationContext) }, 1500) } // beri waktu Android memastikan internetnya jalan
        override fun onLost(network: Network) { main.post { changed() } }
    }

    override fun onResume() {
        super.onResume()
        Cloud.listeners += changed
        try { getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(net) } catch (_: Exception) { }
        showBar()
    }

    override fun onPause() {
        super.onPause()
        Cloud.listeners -= changed
        try { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(net) } catch (_: Exception) { }
    }

    /** Spanduk di atas layar: tanpa internet, server tidak menjawab, server lama, atau perubahan yang ditolak. */
    fun banner(): View? {
        val n = Cloud.pending(this); val notice = Cloud.notice(this)
        fun box(icon: Int, bold: String, rest: String, onClick: (() -> Unit)? = null) = row(icon(icon, C.INK, 18), Ui.text(this, "", 14f, C.INK).apply {
            text = SpannableStringBuilder(bold).apply { setSpan(StyleSpan(Typeface.BOLD), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); append(" $rest") }
            layoutParams = grow().apply { marginStart = dp(10) }
        }).apply {
            background = shape(Color.parseColor("#E9E5D9"), 12); setPadding(dp(14), dp(8), dp(14), dp(8)); layoutParams = wide().apply { topMargin = dp(8) }
            if (onClick != null) { minimumHeight = dp(48); setOnClickListener { onClick() } }
        }
        val wait = if (n > 0) "$n perubahan menunggu, dikirim otomatis saat tersambung." else ""
        return when {
            notice.isNotBlank() -> box(R.drawable.ic_t_warn, "Tidak tersimpan di server.", "$notice\nKetuk untuk menutup.") { Cloud.clearNotice(this); render() }
            !Cloud.online(this) -> box(R.drawable.ic_t_cloud, "Tanpa internet.", wait.ifEmpty { "Alarm tetap berbunyi." })
            n > 0 && Cloud.lastError != null -> box(R.drawable.ic_t_cloud, "Server tidak menjawab.", wait)
            n > 0 && Cloud.api(this) in 1..8 && Cloud.unsentNew(this) -> box(R.drawable.ic_t_cloud, "Server perlu di-update.", "$n perubahan disimpan di HP dulu.")
            else -> null
        }
    }

    // ------------------------------------------------------------------ menandai selesai

    fun toggleDone(t: Cloud.Task) = act({ Cloud.updateTask(this, t.id, JSONObject().put("status", if (t.status == "done") "todo" else "done")) }) { if (t.status != "done") afterDone(t) }

    val PRIO = mapOf(1 to "Tinggi", 2 to "Normal", 3 to "Rendah")
    val COMPLEXITY = mapOf(1 to "Ringan", 2 to "Sedang", 3 to "Berat")
    fun prioColor(p: Int) = when (p) { 1 -> 0xFFA33A22.toInt(); 2 -> 0xFF7A5C12.toInt(); else -> 0xFF3F6A28.toInt() }

    var focusStats: Map<String?, Pair<Int, Int>> = emptyMap()
    /** Baris yang masih menunggu dikirim ke server. */
    var unsent: Set<String> = emptySet()

    fun taskRow(t: Cloud.Task, projects: Map<String, Cloud.Project>): View {
        val subs = Cloud.subtasks(this).filter { it.taskId == t.id }
        val nextBlock = Cloud.blocks(this).filter { it.taskId == t.id && it.endTs * 1000 > System.currentTimeMillis() }.minByOrNull { it.startTs }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = Ui.dp(this@Screen, 48)
            setPadding(0, Ui.dp(this@Screen, 2), 0, Ui.dp(this@Screen, 2))
            setOnClickListener { openTask(t) }
        }
        row.addView(checkCircle(if (t.waiting) "wait" else t.status) { toggleDone(t) })
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@Screen, 4), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        col.addView(Ui.text(this, t.mark + t.title, 15f, if (t.status == "done") C.MUTED else C.INK).apply {
            if (t.status == "done") paintFlags = paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
        })
        val sub = SpannableStringBuilder()
        t.priority?.takeIf { it != 2 }?.let { pr ->
            val s = sub.length
            sub.append("${Ic.FLAG} ${PRIO[pr]}")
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
        if (t.id in unsent) part("Belum terkirim")
        if (t.waiting) { part("${Chase.since(t)}, tagih ${prettyDay(t.chase!!)}"); col.addView(Ui.text(this, "", 12f, C.MUTED).apply { text = Ic.of(context, sub) }); row.addView(col); return row }
        if (t.isWork) part("${Ic.KERJA} Kerja")
        if (subs.isNotEmpty()) part("${subs.count { it.done }}/${subs.size} subtask")
        focusStats[t.id]?.let { part("${Ic.TOMAT} ${it.first}") }
        t.due?.let { part("deadline ${prettyDate(it)}") }
        t.estimateMin?.let { part("$it mnt") }
        nextBlock?.let { part("jadwal ${Scheduler.fmt("EEE HH.mm", it.startTs * 1000)}") }
        if (sub.isNotEmpty()) col.addView(Ui.text(this, "", 12f, C.MUTED).apply { text = Ic.of(context, sub) })
        row.addView(col)
        return row
    }

    // ------------------------------------------------------------------ dialog task

    fun openTask(t: Cloud.Task) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@Screen, 20), Ui.dp(this@Screen, 8), Ui.dp(this@Screen, 20), 0)
        }
        val title = field(box, "Judul", t.title, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        var dlgRef: AlertDialog? = null

        // Jenis: menentukan tombol di layar dering
        var work = t.isWork
        val strip = focusStrip(t) { dlgRef?.dismiss() }
        val mine = Pomodoro.state(this).let { it.active && it.taskId == t.id }
        box.addView(Ui.text(this, "Jenis", 13f, C.MUTED).apply { setPadding(0, Ui.dp(this@Screen, 6), 0, 0) })
        val kindRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val kindChips = mutableListOf<Pair<Boolean, TextView>>()
        fun paintKind() {
            kindChips.forEach { (v, c) -> styleChip(c, v == work) }
            strip.visibility = if (work || mine) View.VISIBLE else View.GONE
        }
        listOf(false to "${Ic.RING} Pengingat", true to "${Ic.KERJA} Kerja").forEach { (v, label) ->
            val c = chip(label, null, v == work) { work = v; paintKind() }
            kindChips += v to c; kindRow.addView(c)
        }
        box.addView(kindRow)
        box.addView(strip)
        paintKind()

        // Status; Menunggu = tertahan orang lain, ditagih di tanggalnya
        var status = if (t.waiting) "wait" else t.status
        box.addView(Ui.text(this, "Status", 13f, C.MUTED))
        val waitBox = WaitBox(this, t)
        choice(box, listOf("todo" to "Belum", "doing" to "Jalan", "wait" to "Menunggu", "done" to "Selesai"), status) { status = it; waitBox.view.visibility = if (it == "wait") View.VISIBLE else View.GONE }
        waitBox.view.visibility = if (status == "wait") View.VISIBLE else View.GONE
        box.addView(waitBox.view)

        // Loop, lalu Project dan milestone di dalamnya
        var project = t.projectId; var plan = t.planId; var milestone = t.milestoneId
        val planBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun paintPlan() {
            planBox.removeAllViews()
            val list = Cloud.plans(this).filter { it.id == plan || (it.doneAt == null && it.loopId == project && project != null) }
            if (list.isEmpty()) return
            label13(planBox, "Project")
            choice(planBox, listOf<Pair<String?, String>>(null to "Tanpa Project") + list.map { it.id to it.name }, plan) { plan = it; milestone = null; planBox.post { paintPlan() } }
            val ms = Cloud.milestones(this).filter { it.planId == plan && (it.doneAt == null || it.id == milestone) }
            if (ms.isEmpty()) return
            label13(planBox, "Milestone")
            choice(planBox, listOf<Pair<String?, String>>(null to "Tanpa milestone") + ms.map { it.id to it.title }, milestone) { milestone = it }
        }
        label13(box, "Loop")
        choice(box, listOf<Pair<String?, String>>(null to "Tanpa Loop") + (Cloud.projects(this) + Cloud.projects(this, archived = true).filter { it.id == t.projectId }).map { it.id to it.name }, project,
            Cloud.projects(this).associate { it.id to parseColor(it.color) }) { project = it; if (Cloud.plans(this).none { p -> p.id == plan && p.loopId == it }) { plan = null; milestone = null }; paintPlan() }
        paintPlan()
        box.addView(planBox)

        // Kepentingan (kolom priority; kosong dianggap Normal)
        var priority: Int = t.priority ?: 2
        box.addView(Ui.text(this, "Kepentingan", 13f, C.MUTED).apply { setPadding(0, Ui.dp(this@Screen, 10), 0, 0) })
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
        box.addView(Ui.text(this, "Complexity · seberapa sulit, bukan seberapa lama", 13f, C.MUTED).apply { setPadding(0, Ui.dp(this@Screen, 10), 0, 0) })
        val cxRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val cxChips = mutableListOf<Pair<Int, TextView>>()
        fun paintCx() = cxChips.forEach { (v, c) -> styleChip(c, v == complexity) }
        listOf(1, 2, 3).forEach { v ->
            val c = chip(COMPLEXITY[v]!!, null, v == complexity) { complexity = if (complexity == v) null else v; paintCx() }
            cxChips += v to c; cxRow.addView(c)
        }
        box.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(cxRow) })

        // Subtask (langsung tersimpan)
        val subHead = Ui.text(this, "Subtask", 13f, C.MUTED).apply { setPadding(0, Ui.dp(this@Screen, 12), 0, 0) }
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
                addView(CheckBox(this@Screen).apply {
                    text = st.title
                    textSize = 15f
                    isChecked = st.done
                    setTextColor(if (st.done) C.MUTED else C.INK)
                    if (st.done) paintFlags = paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
                    buttonTintList = android.content.res.ColorStateList.valueOf(0xFF55803A.toInt())
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    setOnCheckedChangeListener { _, on -> act({ Cloud.setSubtaskDone(this@Screen, st.id, on) }) { paintSubs() } }
                })
                addView(TextView(this@Screen).apply {
                    text = Ic.of(context, Ic.X)
                    textSize = 16f
                    setTextColor(C.MUTED)
                    contentDescription = "Hapus subtask ${st.title}"
                    val pd = Ui.dp(this@Screen, 12)
                    gravity = Gravity.CENTER; minWidth = pd * 4; minHeight = pd * 4
                    setOnClickListener { act({ undoable(Cloud.deleteSubtask(this@Screen, st.id)) { paintSubs() } }) { paintSubs() } }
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

        // Ulangi: aturan baru atau yang sudah ada; baru berlaku setelah Simpan
        val rep = Cloud.repeats(this).firstOrNull { it.id == t.repeatId }; var rule = rep?.rule
        if (rep != null || t.status != "done") {
            val b = Ui.button(this, "", Ui.Style.GHOST) {}
            fun paintRule() { b.text = "Ulangi: ${rule?.let { Repeat.label(it) } ?: "Tidak"}" + if (rep?.paused == true) " (dijeda)" else "" }
            paintRule(); box.addView(b)
            b.setOnClickListener { if (repeatServer()) repeatSheet(rule ?: suggestRule(t), rep == null, "Pakai") { r, _ -> rule = r; paintRule() } }
        }
        val est = field(box, "Perkiraan durasi (menit)", t.estimateMin?.toString() ?: "", InputType.TYPE_CLASS_NUMBER)

        // Jadwal (blok waktu)
        box.addView(Ui.text(this, "Jadwal (berdering seperti telepon)", 13f, C.MUTED).apply { setPadding(0, Ui.dp(this@Screen, 12), 0, 0) })
        val blockList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(blockList)
        fun paintBlocks() {
            blockList.removeAllViews()
            val bs = Cloud.blocks(this).filter { it.taskId == t.id && it.endTs * 1000 > System.currentTimeMillis() - 24 * 3600_000L }
            if (bs.isEmpty()) blockList.addView(Ui.text(this, "Belum dijadwalkan.", 14f, C.MUTED))
            for (b in bs) blockList.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(Ui.text(this@Screen,
                    "${Scheduler.fmt("EEE d MMM, HH.mm", b.startTs * 1000)}–${Scheduler.fmt("HH.mm", b.endTs * 1000)}\n" +
                        if (b.ring) "dering ${b.ringLeadMin} mnt sebelumnya" else "tanpa dering", 14f, C.INK).apply {
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                })
                addView(smallButton("Hapus") { act({ undoable(Cloud.deleteBlock(this@Screen, b.id)) { paintBlocks() } }) { paintBlocks() } })
            })
        }
        paintBlocks()
        box.addView(Ui.button(this, "+ Jadwalkan", Ui.Style.OUTLINE) {
            pickDateTime { at -> val minutes = est.text.toString().toIntOrNull() ?: t.estimateMin ?: 60; withCap(at, minutes) { startMs ->
                act({ Cloud.createBlock(this, t.id, startMs, minutes, Prefs(this).leads.first()) }) { paintBlocks() }
            } }
        })

        val dlg = AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Simpan", null) // dipasang di bawah: tidak menutup sebelum pertanyaannya dijawab
            .setNegativeButton("Tutup", null)
            .setNeutralButton("Hapus task") { _, _ -> if (rep != null && t.status != "done") askDelete(t) else act({ undoable(Cloud.deleteTask(this, t.id)) }) }
            .create()
        dlgRef = dlg
        track(dlg)
        dlg.show()
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val ch = JSONObject()
                val newTitle = title.text.toString().trim()
                if (newTitle.isNotEmpty() && newTitle != t.title) ch.put("title", newTitle)
                if (status != "wait" && status != t.status) ch.put("status", status)
                if (status == "wait") waitBox.changes()?.let { w -> for (k in w.keys()) ch.put(k, w.get(k)); if (t.status == "done") ch.put("status", "todo") }
                else if (t.waiting && status != "done") ch.put("chase", JSONObject.NULL)
                if (work != t.isWork) ch.put("kind", if (work) "work" else "reminder")
                if (priority != (t.priority ?: 2)) ch.put("priority", priority)
                if (complexity != t.complexity) ch.put("complexity", complexity ?: JSONObject.NULL)
                if (project != t.projectId) ch.put("project_id", project ?: JSONObject.NULL)
                if (plan != t.planId) ch.put("plan_id", plan ?: JSONObject.NULL)
                if (milestone != t.milestoneId) ch.put("milestone_id", milestone ?: JSONObject.NULL)
                if (due != t.due) ch.put("due", due ?: JSONObject.NULL)
                val e = est.text.toString().toIntOrNull()
                if (e != t.estimateMin) ch.put("estimate_min", e ?: JSONObject.NULL)
                if ((ch.has("plan_id") || ch.has("milestone_id") || ch.has("chase")) && !newServer()) return@setOnClickListener
                fun save(work: () -> Unit) { dlg.dismiss(); act(work) { if (ch.optString("status") == "done") afterDone(t) } }
                val r = rule; val only = { if (ch.length() > 0) Cloud.updateTask(this, t.id, ch) }
                if (rep == null) return@setOnClickListener if (ch.length() == 0 && r == null) dlg.dismiss() else save { only(); if (r != null) makeRepeat(t.id, r) }
                // Pengulangan: isi yang dimiliki aturannya bisa berlaku untuk yang ini saja, atau ini dan berikutnya
                val shared = REPEATED.filter { ch.has(it) }; val rc = Cloud.ruleChanges(rep.rule, r!!)
                val all = {
                    val next = LocalDb.copy(rc); for (k in shared) next.put(k, ch.get(k))
                    if (next.length() > 0) Cloud.updateRepeat(this, rep.id, next)
                    // yang sudah lewat harinya atau pernah diubah sendiri tidak ikut aturan, jadi diubah langsung
                    if (!t.repeatOwn && t.repeatDate.orEmpty() >= Repeat.today()) for (k in shared) ch.remove(k)
                    only(); Unit
                }
                if (rc.length() > 0) save(all) else if (shared.isNotEmpty()) askScope("Ubah yang mana?", "Ini dan berikutnya", { save { only() } }) { save(all) } else if (ch.length() > 0) save { only() } else dlg.dismiss()
        }
    }
    /** Isian task yang juga dimiliki aturan pengulangannya. */
    private val REPEATED = listOf("title", "project_id", "plan_id", "priority", "complexity", "kind", "estimate_min")

    /** Strip 🍅 di detail task + tombol ▶ Fokus. */
    fun focusStrip(t: Cloud.Task, beforeStart: () -> Unit): View {
        val st = focusStats[t.id]
        val last = Cloud.focus(this).filter { it.taskId == t.id }.maxByOrNull { it.endTs }
        val s = Pomodoro.state(this)
        val running = s.active && s.taskId == t.id
        val strip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply { cornerRadius = Ui.dp(this@Screen, 14).toFloat(); setColor(C.ORANGE_SOFT) }
            setPadding(Ui.dp(this@Screen, 14), Ui.dp(this@Screen, 10), Ui.dp(this@Screen, 10), Ui.dp(this@Screen, 10))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = Ui.dp(this@Screen, 10) }
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val dark = Color.parseColor("#7E3820")
        col.addView(Ui.text(this, if (st == null) "Belum ada ${Ic.TOMAT}" else "${Ic.TOMAT} ${st.first} · ${st.second} mnt fokus", 15f, dark, bold = true))
        col.addView(Ui.text(this, when {
            running -> "Sedang berjalan · ${Pomodoro.label(s.phase)}"
            last != null -> "Terakhir: ${Scheduler.fmt("EEE d MMM, HH.mm", last.endTs * 1000)}"
            else -> "${Pomodoro.config(this).work} mnt fokus, lalu istirahat"
        }, 12f, dark))
        strip.addView(col)
        strip.addView(smallButton(if (running) "Buka" else "${Ic.PLAY} Fokus", primary = true) {
            beforeStart()
            if (running) startActivity(Intent(this, FocusActivity::class.java)) else FocusActivity.startFor(this, t.id, t.title)
        })
        return strip
    }

    fun pickDateTime(initial: Calendar? = null, done: (Long) -> Unit) {
        val c = initial ?: Calendar.getInstance().apply { add(Calendar.HOUR_OF_DAY, 1); set(Calendar.MINUTE, 0) }
        DatePickerDialog(this, { _, y, m, d ->
            TimePickerDialog(this, { _, h, min ->
                val pick = Calendar.getInstance().apply { set(y, m, d, h, min, 0); set(Calendar.MILLISECOND, 0) }
                if (pick.timeInMillis <= System.currentTimeMillis()) toast("Waktunya sudah lewat") else done(pick.timeInMillis)
            }, c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), true).show()
        }, c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH)).show()
    }

    // ------------------------------------------------------------------ komponen kecil

    fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
    fun dp(v: Int) = Ui.dp(this, v)
    fun parseColor(hex: String) = try { Color.parseColor(hex) } catch (_: Exception) { C.ORANGE }
    fun prettyDate(iso: String): String = prettyDay(iso)
    fun column(vararg v: View) = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; v.forEach { addView(it) } }
    fun row(vararg v: View) = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; v.forEach { addView(it) } }
    fun grow() = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    fun wide() = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
    fun shape(color: Int, radius: Int, stroke: Int? = null, width: Int = 1) = GradientDrawable().apply { cornerRadius = dp(radius).toFloat(); setColor(color); if (stroke != null) setStroke(dp(width), stroke) }
    /** Latar lebih kecil dari area sentuh (48dp) tanpa mengubah padding isinya. */
    fun inset(v: View, d: android.graphics.drawable.Drawable, y: Int = 4) {
        val p = intArrayOf(v.paddingLeft, v.paddingTop, v.paddingRight, v.paddingBottom)
        v.background = InsetDrawable(d, 0, dp(y), 0, dp(y)); v.setPadding(p[0], p[1], p[2], p[3])
    }
    fun icon(res: Int, tint: Int, size: Int = 20) = ImageView(this).apply { setImageResource(res); setColorFilter(tint); contentDescription = null; layoutParams = LinearLayout.LayoutParams(dp(size), dp(size)) }
    fun iconButton(res: Int, desc: String, onClick: () -> Unit) = ImageView(this).apply {
        setImageResource(res); setColorFilter(C.INK); contentDescription = desc; setPadding(dp(13), dp(13), dp(13), dp(13)); layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)); setOnClickListener { onClick() }
    }
    fun label13(box: LinearLayout, s: String) = box.addView(Ui.text(this, s, 13f, C.MUTED).apply { setPadding(0, dp(10), 0, 0) })

    fun field(parent: LinearLayout, label: String, value: String, type: Int): EditText {
        label13(parent, label)
        return EditText(this).apply { setText(value); inputType = type; textSize = 16f; Ui.tint(this); parent.addView(this) }
    }
    /** Kolom isian berkotak seperti di rancangan. */
    fun input(hint: String, value: String = "", type: Int = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES) = EditText(this).apply {
        setText(value); this.hint = hint; inputType = type; textSize = 16f; setTextColor(C.INK); setHintTextColor(C.MUTED)
        background = shape(Color.WHITE, 10, Color.parseColor("#CFCBBC")); setPadding(dp(12), dp(10), dp(12), dp(10)); minHeight = dp(48)
        layoutParams = wide().apply { topMargin = dp(6) }
    }

    fun smallButton(label: String, primary: Boolean = false, onClick: () -> Unit) = Button(this).apply {
        text = Ic.of(context, label); isAllCaps = false; textSize = 14f; stateListAnimator = null; maxLines = 1
        minHeight = dp(48); minimumHeight = dp(48); minWidth = dp(48); minimumWidth = dp(48)
        setPadding(dp(12), 0, dp(12), 0)
        setTextColor(if (primary) C.DARK_BG else C.INK)
        if (primary) typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        inset(this, if (primary) shape(C.ORANGE, 10) else shape(C.CARD, 10, Color.parseColor("#DAD6C8")))
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(6) }
    }
    /** Dua tombol sama lebar di kaki kartu/lembar. */
    fun buttons(vararg v: View) = row(*v).apply { v.forEachIndexed { i, b -> if (b is Button) { b.maxLines = 2; b.setPadding(dp(8), dp(6), dp(8), dp(6)) }; b.layoutParams = grow().apply { if (i > 0) marginStart = dp(8) } }; layoutParams = wide().apply { topMargin = dp(8) } }
    fun textLink(label: String, onClick: () -> Unit) = Ui.text(this, label, 15f, C.ORANGE_DARK).apply {
        minHeight = dp(48); gravity = Gravity.CENTER_VERTICAL; setPadding(dp(4), 0, dp(12), 0); setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
    }

    fun chip(label: String, dotColor: Int?, selected: Boolean, onClick: () -> Unit): TextView = TextView(this).apply {
        val sb = SpannableStringBuilder()
        if (dotColor != null) { sb.append("● "); sb.setSpan(ForegroundColorSpan(dotColor), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
        sb.append(label)
        text = Ic.of(context, sb); textSize = 14f; gravity = Gravity.CENTER; minHeight = dp(48); minWidth = dp(48); maxLines = 2
        setPadding(dp(14), 0, dp(14), 0)
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8) }
        styleChip(this, selected)
    }
    fun styleChip(c: TextView, on: Boolean) {
        c.setTextColor(if (on) Color.parseColor("#8F3A1D") else C.INK)
        c.isSelected = on
        c.typeface = Typeface.create(Typeface.SANS_SERIF, if (on) Typeface.BOLD else Typeface.NORMAL)
        inset(c, shape(if (on) C.ORANGE_SOFT else C.CARD, 999, if (on) C.ORANGE else C.BORDER))
    }
    /** Pilihan satu dari beberapa chip; pindah baris sendiri kalau tidak muat. */
    fun <T> choice(box: LinearLayout, items: List<Pair<T, String>>, selected: T, dots: Map<T, Int> = emptyMap(), onPick: (T) -> Unit): Flow {
        val f = Flow(this); val chips = mutableListOf<Pair<T, TextView>>()
        for ((v, label) in items) chip(label, dots[v], v == selected) { chips.forEach { (x, c) -> styleChip(c, x == v) }; onPick(v) }.let { chips += v to it; f.addView(it) }
        box.addView(f); return f
    }

    fun checkCircle(status: String, onClick: () -> Unit) = ImageView(this).apply {
        layoutParams = LinearLayout.LayoutParams(dp(44), dp(48))
        contentDescription = when (status) { "done" -> "Tandai belum selesai"; "wait" -> "Menunggu, tandai selesai"; else -> "Tandai selesai" }
        val g = shape(Color.TRANSPARENT, 999)
        when (status) {
            "done" -> { g.setColor(C.OK); setImageResource(R.drawable.ic_t_check); setColorFilter(Color.WHITE) }
            "wait" -> { setImageResource(R.drawable.ic_t_wait); setColorFilter(C.MUTED) }
            "doing" -> { g.setColor(C.ORANGE_SOFT); g.setStroke(dp(2), C.ORANGE) }
            "now" -> { g.setColor(Color.WHITE); g.setStroke(dp(6), C.ORANGE) }
            else -> g.setStroke(dp(2), Color.parseColor("#A09D8E"))
        }
        background = InsetDrawable(g, 0, dp(12), dp(20), dp(12))
        if (status == "wait") setPadding(0, dp(12), dp(20), dp(12)) else setPadding(dp(4), dp(16), dp(24), dp(16))
        setOnClickListener { onClick() }
    }

    fun dot(color: Int, sizeDp: Int) = View(this).apply { background = shape(color, 999); minimumWidth = dp(sizeDp) }
    fun swatch(hex: String, selected: Boolean) = shape(parseColor(hex), 999, if (selected) C.INK else null, 3)

    /** Penanda kesehatan project; null = aman, tidak perlu ditampilkan. */
    fun healthChip(state: String, onClick: (() -> Unit)? = null): View? {
        val (bg, fg, ic) = when (state) {
            "macet" -> Triple(Color.parseColor("#F7E1DB"), Color.parseColor("#8E2F1B"), R.drawable.ic_t_warn)
            "cek" -> Triple(Color.parseColor("#F3E6C2"), Color.parseColor("#6B4E0B"), R.drawable.ic_t_warn)
            "tunggu" -> Triple(Color.parseColor("#E9E5D9"), Color.parseColor("#5F5C50"), R.drawable.ic_t_wait)
            "jeda" -> Triple(Color.parseColor("#E9E5D9"), Color.parseColor("#5F5C50"), R.drawable.ic_t_pause)
            "selesai" -> Triple(Color.parseColor("#E4EDDC"), Color.parseColor("#3E6528"), R.drawable.ic_t_check)
            else -> return null
        }
        return row(icon(ic, fg, 13), Ui.text(this, Plans.label(state), 12.5f, fg, bold = true).apply { setPadding(dp(6), 0, 0, 0); maxLines = 1 }).apply {
            setPadding(dp(10), 0, dp(10), 0); minimumHeight = dp(if (onClick != null) 48 else 28)
            if (onClick != null) { inset(this, shape(bg, 999), 10); setOnClickListener { onClick() }; contentDescription = "${Plans.label(state)}, lihat alasannya" } else background = shape(bg, 999)
        }
    }

    /** Kartu pilihan dengan bulatan radio. */
    fun optionCard(title: String, sub: String, selected: Boolean, onClick: () -> Unit) = row(
        android.widget.RadioButton(this).apply { isChecked = selected; isClickable = false; isFocusable = false; buttonTintList = android.content.res.ColorStateList.valueOf(if (selected) C.ORANGE else C.MUTED) },
        column(Ui.text(this, title, 15f, C.INK, bold = true)).apply { if (sub.isNotBlank()) addView(Ui.text(this@Screen, sub, 14f, if (selected) Color.parseColor("#7E3820") else C.MUTED)); layoutParams = grow().apply { marginStart = dp(6) } },
    ).apply {
        background = if (selected) shape(C.ORANGE_SOFT, 12, C.ORANGE) else shape(C.CARD, 12, C.BORDER)
        setPadding(dp(10), dp(8), dp(12), dp(8)); minimumHeight = dp(56); isSelected = selected
        setOnClickListener { onClick() }; layoutParams = wide().apply { topMargin = dp(8) }
    }

    /** Pilih tanggal; [clear] menambah tombol Hapus. */
    fun pickDate(initial: String?, clear: Boolean = false, done: (String?) -> Unit) {
        val d = (initial ?: Cloud.day()).split("-").map { it.toInt() }
        DatePickerDialog(this, { _, y, m, day -> done("%04d-%02d-%02d".format(y, m + 1, day)) }, d[0], d[1] - 1, d[2]).apply {
            if (clear) setButton(DatePickerDialog.BUTTON_NEUTRAL, "Hapus") { _, _ -> done(null) }
        }.show()
    }
}

/** Chip yang pindah baris kalau tidak muat. */
class Flow(ctx: Context) : ViewGroup(ctx) {
    private fun place(width: Int, put: Boolean): Int {
        var x = 0; var y = 0; var h = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i); if (c.visibility == View.GONE) continue
            val gap = (c.layoutParams as? MarginLayoutParams)?.marginEnd ?: 0
            if (x > 0 && x + c.measuredWidth > width) { x = 0; y += h; h = 0 }
            if (put) (paddingLeft + x).let { l -> (paddingTop + y).let { t -> c.layout(l, t, l + c.measuredWidth, t + c.measuredHeight) } }
            x += c.measuredWidth + gap; h = maxOf(h, c.measuredHeight)
        }
        return y + h
    }
    override fun onMeasure(w: Int, h: Int) {
        val width = MeasureSpec.getSize(w) - paddingLeft - paddingRight
        for (i in 0 until childCount) getChildAt(i).measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        setMeasuredDimension(MeasureSpec.getSize(w), place(width, false) + paddingTop + paddingBottom)
    }
    override fun onLayout(ch: Boolean, l: Int, t: Int, r: Int, b: Int) { place(r - l - paddingLeft - paddingRight, true) }
    override fun generateDefaultLayoutParams() = MarginLayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
    override fun generateLayoutParams(p: LayoutParams) = if (p is MarginLayoutParams) MarginLayoutParams(p) else MarginLayoutParams(p)
    override fun checkLayoutParams(p: LayoutParams) = p is MarginLayoutParams
}

fun EditText.changed(run: (String) -> Unit) = addTextChangedListener(object : android.text.TextWatcher {
    override fun afterTextChanged(x: android.text.Editable?) = run(x.toString())
    override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
    override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
})

/** Isian "Menunggu siapa / apa / tagih kapan" di detail task. */
class WaitBox(s: Screen, private val t: Cloud.Task, private val onEdit: () -> Unit = {}) {
    private val today = Cloud.day()
    private var chase = t.chase ?: Plan.addWorkdays(today, Plan.CHASE_WORKDAYS)
    private val who: EditText; private val what: EditText
    val view = s.column().apply { background = s.shape(C.ORANGE_SOFT, 12); setPadding(s.dp(14), s.dp(4), s.dp(14), s.dp(10)); layoutParams = s.wide().apply { topMargin = s.dp(8) } }
    init {
        s.label13(view, "Menunggu siapa"); who = s.input("Mis. Tim Lab", t.waitingFor.orEmpty()); view.addView(who)
        s.label13(view, "Menunggu apa"); what = s.input("Mis. tag stiker 20 lembar", t.waitingWhat.orEmpty()); view.addView(what)
        s.label13(view, "Tagih kapan")
        val holder = s.column(); view.addView(holder)
        fun paint() {
            holder.removeAllViews()
            val std = listOf(Plan.addDays(today, 1), Plan.addWorkdays(today, Plan.CHASE_WORKDAYS))
            val days = (std + chase).distinct().sorted()
            s.choice(holder, days.map { it to if (it == std[0]) "Besok" else prettyDay(it) } + ("" to "Pilih"), chase) { if (it.isEmpty()) s.pickDate(chase) { d -> if (d != null) chase = d; paint(); onEdit() } else { chase = it; onEdit() } }
        }
        paint()
        for (e in listOf(who, what)) e.changed { onEdit() }
    }
    /** null = tidak ada yang berubah. */
    fun changes(): JSONObject? {
        val a = who.text.toString().trim(); val b = what.text.toString().trim()
        if (t.waiting && a == t.waitingFor.orEmpty() && b == t.waitingWhat.orEmpty() && chase == t.chase) return null
        return Chase.waitChanges(a, b, chase, t.takeIf { it.waiting })
    }
}

/** Lembar dari bawah: judul, isi yang bisa digulir, dan tombol di kaki yang selalu terlihat. */
class Sheet(private val s: Screen, title: String) : Dialog(s, android.R.style.Theme_Material_Light_Dialog) {
    val body = s.column()
    val foot = s.column()
    val head = Ui.text(s, title, 21f, C.INK, serif = true).apply { setPadding(0, 0, 0, s.dp(6)) }
    private val panel = s.column(head, ScrollView(s).apply { addView(body); isVerticalScrollBarEnabled = false; layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT, 1f) }, foot)
    init {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        val r = s.dp(24).toFloat()
        panel.background = GradientDrawable().apply { setColor(C.BG); cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f) }
        Ui.applyInsets(panel, s.dp(18), top = false)
        panel.isFocusableInTouchMode = true; panel.requestFocus() // jangan langsung membuka keyboard atau mencuri pilihan
        setContentView(panel, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        window!!.apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT); setGravity(Gravity.BOTTOM); setDimAmount(0.35f)
            decorView.setPadding(0, 0, 0, 0)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        setCanceledOnTouchOutside(true)
        s.track(this)
    }
    fun text(t: String, color: Int = C.MUTED, size: Float = 14f, bold: Boolean = false) = Ui.text(s, t, size, color, bold = bold).also { body.addView(it) }
    fun footer(vararg v: View) { foot.removeAllViews(); foot.addView(s.buttons(*v)) }
}
