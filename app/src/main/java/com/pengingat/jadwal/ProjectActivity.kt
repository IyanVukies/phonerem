package com.pengingat.jadwal

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import org.json.JSONObject

/** Satu Project: langkah berikutnya, milestone, yang ditunggu, catatan. */
class ProjectActivity : Screen() {
    companion object {
        private const val X_PLAN = "plan"
        private const val X_ASK = "ask"
        private const val X_NOTES = "notes"
        /** [ask]: task yang langsung ditanya kapan dikerjakan (langkah pertama project baru). */
        fun open(ctx: Context, plan: String, ask: String? = null, notes: Boolean = false) =
            ctx.startActivity(Intent(ctx, ProjectActivity::class.java).putExtra(X_PLAN, plan).putExtra(X_ASK, ask).putExtra(X_NOTES, notes))
    }

    private val planId get() = intent.getStringExtra(X_PLAN).orEmpty()
    private var notes = false
    private var onlyDecisions = false
    private lateinit var content: LinearLayout
    private lateinit var scroll: ScrollView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        notes = savedInstanceState?.getBoolean("notes") ?: intent.getBooleanExtra(X_NOTES, false)
        content = column().apply { setPadding(0, 0, 0, dp(80)) }
        scroll = ScrollView(this).apply { addView(content); setBackgroundColor(C.BG) }
        Ui.applyInsets(scroll, dp(16)); noAutoFocus(scroll)
        setContentView(scroll)
    }
    override fun onSaveInstanceState(o: Bundle) { super.onSaveInstanceState(o); o.putBoolean("notes", notes) }
    override fun onNewIntent(i: Intent) { super.onNewIntent(i); setIntent(i); notes = i.getBooleanExtra(X_NOTES, false) }

    override fun onResume() {
        super.onResume()
        render()
        Cloud.push(this)
        intent.getStringExtra(X_ASK)?.let { id -> intent.removeExtra(X_ASK); Cloud.tasks(this).firstOrNull { it.id == id }?.let { askWhen(it, "Langkah pertama, kapan?") } }
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onBackPressed() { if (notes) { notes = false; render(); scroll.scrollTo(0, 0) } else super.onBackPressed() }

    override fun render() {
        val s = Plans.Snap(this); val i = s.info(planId)
        if (i == null) { finish(); return } // dihapus, mungkin dari PC
        drawing(); content.removeAllViews()
        val p = i.p
        content.addView(row(
            ImageView(this).apply { setImageResource(R.drawable.ic_t_back); setColorFilter(C.INK); setPadding(dp(4), dp(12), dp(20), dp(12)); contentDescription = "Kembali"; layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)); @Suppress("DEPRECATION") setOnClickListener { onBackPressed() } },
            column(Ui.text(this, p.name, 23f, C.INK, bold = true, serif = true).apply { setPadding(0, 0, 0, 0); maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END },
                Ui.text(this, if (notes) "Catatan" else listOfNotNull(p.target?.let { t -> shortDay(t) + ", " + Plan.daysBetween(s.today, t).let { d -> if (d > 0) "$d hari lagi" else if (d == 0) "hari ini" else "lewat ${-d} hari" } } ?: "Tanpa target", i.loop?.name).joinToString(" · "), 13.5f, C.MUTED).apply { setPadding(0, 0, 0, 0) }).apply {
                layoutParams = grow().apply { marginEnd = dp(8) }; minimumHeight = dp(48); gravity = Gravity.CENTER_VERTICAL; setOnClickListener { planSheet(p) }
            },
        ).apply { healthChip(i.health.state, if (i.health.reasons.isEmpty()) null else ({ healthSheet(i) }))?.let { addView(it) } })
        banner()?.let { content.addView(it) }
        if (notes) renderNotes() else renderPlan(s, i)
    }

    private fun renderPlan(s: Plans.Snap, i: Plans.Info) {
        // Langkah berikutnya
        val nx = i.next; val t = i.nextTask; val brown = Color.parseColor("#7E3820")
        if (i.p.doneAt == null) content.addView(column(Ui.text(this, "Langkah berikutnya", 13f, brown)).apply {
            background = shape(C.ORANGE_SOFT, 16); setPadding(dp(16), dp(12), dp(16), dp(12)); layoutParams = wide().apply { topMargin = dp(12) }
            if (nx != null && t != null) {
                addView(Ui.text(this@ProjectActivity, t.title, 18f, C.INK, bold = true)); setOnClickListener { openTask(t) }
                addView(Ui.text(this@ProjectActivity, "${relDay(nx.startTs * 1000)} ${Scheduler.fmt("HH.mm", nx.startTs * 1000)}–${Scheduler.fmt("HH.mm", nx.endTs * 1000)}" + if (t.id in unsent || nx.id in unsent) " · Belum terkirim" else "", 14.5f, brown))
                addView(buttons(smallButton("Selesai", primary = true) { toggleDone(t) }, smallButton("Mulai fokus") { FocusActivity.startFor(this@ProjectActivity, t.id, t.title) }))
            } else {
                val wait = i.health.state == "tunggu"
                addView(Ui.text(this@ProjectActivity, if (wait) "Semua sedang menunggu orang lain" else if (i.health.state == "jeda") "Dijeda sampai ${prettyDay(i.p.pausedUntil!!)}" else "Belum ada langkah berikutnya", 18f, C.INK, bold = true))
                addView(buttons(smallButton("Pilih langkah", primary = !wait) { askNext(i.p.id, "Berikutnya apa?", force = true) }))
            }
        })

        // Milestone
        val card = Ui.card(this).apply { setPadding(dp(16), dp(10), dp(8), dp(6)) }
        card.addView(Ui.text(this, "Milestone", 16f, C.INK, bold = true))
        val cur = i.current?.m?.id
        for (x in i.ms) {
            val m = x.m; val done = m.doneAt != null
            val right = if (done) "Selesai" else m.target?.let { shortDay(it) } ?: ""
            card.addView(column(row(
                checkCircle(if (done) "done" else if (m.id == cur) "now" else "todo") { act({ Cloud.updateMilestone(this, m.id, JSONObject().put("done", !done)) }) },
                Ui.text(this, m.title, 16f, if (done) C.MUTED else C.INK, bold = m.id == cur).apply { layoutParams = grow() },
                Ui.text(this, right, 14.5f, C.MUTED).apply { setPadding(dp(8), 0, dp(8), 0) },
            )).apply {
                minimumHeight = dp(52); gravity = Gravity.CENTER_VERTICAL
                if (!done && m.estimateMin != null && (m.id == cur || x.effort.progressMin > 0)) {
                    addView(ProgressBar(this@ProjectActivity, null, android.R.attr.progressBarStyleHorizontal).apply {
                        max = m.estimateMin.coerceAtLeast(1); progress = x.effort.progressMin
                        progressDrawable = bar(); contentDescription = "${hours(x.effort.progressMin)} dari ${hours(m.estimateMin)}"
                    }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(6)).apply { marginStart = dp(44); marginEnd = dp(8) })
                    addView(Ui.text(this@ProjectActivity, "${hours(x.effort.progressMin).removeSuffix(" jam")} dari ${hours(m.estimateMin)}", 12.5f, C.MUTED).apply { setPadding(dp(44), dp(2), 0, dp(6)) })
                }
                if (!done && x.shortMin > 0) addView(row(icon(R.drawable.ic_t_warn, Color.parseColor("#6B4E0B"), 14), Ui.text(this@ProjectActivity, "Kurang ${hours(x.shortMin)}", 13f, Color.parseColor("#6B4E0B"), bold = true).apply { setPadding(dp(5), 0, 0, 0) }).apply { setPadding(dp(44), 0, 0, dp(8)) })
                setOnClickListener { milestoneSheet(m.id) }
            })
        }
        if (i.ms.isEmpty()) card.addView(Ui.text(this, "Titik antara sebelum target, 3 sampai 5 cukup.", 14f, C.MUTED))
        card.addView(textLink("+ Milestone") { milestoneEdit(i.p.id, null) })
        content.addView(card)

        // Task project yang belum masuk milestone
        val loose = i.tasks.filter { it.milestoneId == null && it.status != "done" && !it.waiting }
        if (loose.isNotEmpty()) content.addView(Ui.card(this).apply {
            addView(Ui.text(this@ProjectActivity, "Di luar milestone", 13f, C.MUTED, bold = true))
            for (x in loose) addView(taskRow(x, emptyMap()))
        })

        for (w in i.waiting) content.addView(Ui.card(this).apply {
            val due = w.chase!! <= s.today
            setPadding(dp(16), dp(8), dp(16), dp(8))
            addView(row(icon(R.drawable.ic_t_wait, C.MUTED, 18), column(Ui.text(this@ProjectActivity, w.title, 15.5f, C.INK),
                Ui.text(this@ProjectActivity, if (due) "${Chase.since(w)}, waktunya ditagih" else "Menunggu${w.waitingFor?.let { " $it" } ?: ""}, tagih ${prettyDay(w.chase)}", 13.5f, C.MUTED)).apply { layoutParams = grow().apply { marginStart = dp(14) } }).apply { minimumHeight = dp(48) })
            if (due) addView(buttons(smallButton("Sudah ada") { arrived(w) }, smallButton("Tagih") { tagihSheet(w) }))
            setOnClickListener { openTask(w) }
        })

        val list = Cloud.notes(this).filter { it.planId == i.p.id && it.supersededBy == null }
        content.addView(Ui.card(this).apply {
            setPadding(dp(16), dp(10), dp(16), dp(6))
            addView(Ui.text(this@ProjectActivity, "Catatan" + if (list.isNotEmpty()) " (${list.size})" else "", 16f, C.INK, bold = true))
            for (n in list.take(2)) addView(Ui.text(this@ProjectActivity, (if (n.kind == "decision") "Keputusan: " else "") + n.body.ifBlank { n.url.orEmpty() }, 14f, C.INK).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END })
            if (list.isEmpty()) addView(Ui.text(this@ProjectActivity, "Keputusan, alasan, dan link penting disimpan di sini.", 14f, C.MUTED))
            addView(textLink(if (list.isEmpty()) "Tulis catatan" else "Buka semua catatan") { notes = true; render(); scroll.scrollTo(0, 0) })
        })
        content.addView(textLink("Atur project") { planSheet(i.p) })
    }

    private fun bar() = android.graphics.drawable.LayerDrawable(arrayOf(shape(Color.parseColor("#EAE4DB"), 99),
        android.graphics.drawable.ClipDrawable(shape(C.ORANGE, 99), Gravity.START, android.graphics.drawable.ClipDrawable.HORIZONTAL))).apply { setId(0, android.R.id.background); setId(1, android.R.id.progress) }

    // ------------------------------------------------------------------ catatan

    private val url = Regex("https?://\\S+")
    private var draft = ""

    private fun renderNotes() {
        val card = Ui.card(this).apply { setPadding(dp(12), dp(6), dp(12), dp(8)) }
        val e = input("Tulis catatan atau tempel link", draft, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        val why = input("Alasannya, boleh kosong").apply { visibility = View.GONE }
        val cb = CheckBox(this).apply { text = "Ini keputusan"; textSize = 14.5f; minHeight = dp(48); Ui.tint(this); layoutParams = grow(); setOnCheckedChangeListener { _, on -> why.visibility = if (on) View.VISIBLE else View.GONE } }
        card.addView(e); card.addView(why)
        card.addView(row(cb, smallButton("Simpan", primary = true) {
            val txt = e.text.toString().trim()
            if (txt.isNotEmpty() && newServer()) { e.setText(""); draft = ""; saveNote(null, txt, cb.isChecked, why.text.toString().trim()) }
        }))
        content.addView(card)
        val all = Cloud.notes(this).filter { it.planId == planId }
        content.addView(column().apply { choice(this, listOf(false to "Semua", true to "Keputusan"), onlyDecisions) { onlyDecisions = it; render() }; setPadding(0, dp(8), 0, 0) })
        val links = all.filter { it.kind == "link" }
        if (links.isNotEmpty() && !onlyDecisions) content.addView(Ui.card(this).apply {
            setPadding(dp(16), dp(10), dp(16), dp(6)); addView(Ui.text(this@ProjectActivity, "Link", 15f, C.INK, bold = true))
            for (n in links) addView(row(icon(R.drawable.ic_t_link, C.MUTED, 18), column(Ui.text(this@ProjectActivity, n.body.ifBlank { host(n) }, 15f, C.INK, bold = true), Ui.text(this@ProjectActivity, host(n), 13f, C.MUTED)).apply { layoutParams = grow().apply { marginStart = dp(12) } }).apply {
                minimumHeight = dp(48); setOnClickListener { openLink(n) }; setOnLongClickListener { editNote(n); true }
            })
            addView(Ui.text(this@ProjectActivity, "Tekan lama untuk mengubah.", 12f, C.MUTED))
        })
        val shown = all.filter { if (onlyDecisions) it.kind == "decision" else it.kind != "link" }
        for (n in shown) content.addView(Ui.card(this).apply {
            val old = n.supersededBy != null
            addView(row(Ui.text(this@ProjectActivity, Scheduler.fmt("EEE d MMM", n.createdAt), 13f, C.MUTED)).apply {
                if (n.kind == "decision") addView(Ui.text(this@ProjectActivity, if (old) "Keputusan lama" else "Keputusan", 13f, if (old) C.MUTED else C.ORANGE_DARK, bold = true).apply { setPadding(dp(10), 0, 0, 0) })
                if (n.id in unsent) addView(Ui.text(this@ProjectActivity, "Belum terkirim", 13f, C.MUTED).apply { setPadding(dp(10), 0, 0, 0) })
            })
            addView(Ui.text(this@ProjectActivity, n.body, 15.5f, if (old) C.MUTED else C.INK, bold = n.kind == "decision" && !old).apply { if (old) paintFlags = paintFlags or android.graphics.Paint.STRIKE_THRU_TEXT_FLAG })
            if (n.reason.isNotBlank()) addView(Ui.text(this@ProjectActivity, "Alasan: ${n.reason}", 14f, C.MUTED))
            if (n.url != null) addView(textLink(host(n)) { openLink(n) })
            setOnClickListener { editNote(n) }
        })
        if (all.isEmpty()) content.addView(Ui.text(this, "Belum ada catatan.", 14f, C.MUTED).apply { setPadding(dp(4), dp(12), 0, 0) })
    }

    private fun host(n: Cloud.Note) = n.url?.let { u -> try { Uri.parse(u).host?.removePrefix("www.") } catch (_: Exception) { null } ?: "Di laptop" } ?: ""

    /** [old] diisi: keputusan baru menggantikan yang lama. */
    private fun saveNote(old: Cloud.Note?, txt: String, decision: Boolean, reason: String) {
        val u = url.find(txt)?.value; val rest = if (u == null) txt else txt.replace(u, "").trim()
        act({
            val id = Cloud.createNote(this, planId, rest.ifBlank { u?.let { Uri.parse(it).host } ?: txt }, if (decision) "decision" else if (u != null) "link" else "note", if (decision) reason else "", u)
            if (old != null) Cloud.updateNote(this, old.id, JSONObject().put("superseded_by", id))
        })
    }

    private fun openLink(n: Cloud.Note) {
        val u = n.url ?: return
        if (u.startsWith("http://") || u.startsWith("https://")) try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))) } catch (_: Exception) { toast("Tidak ada aplikasi untuk membuka link ini") }
        else toast("Ada di laptop: $u")
    }

    private fun editNote(n: Cloud.Note) {
        val sh = Sheet(this, if (n.kind == "decision") "Keputusan" else if (n.kind == "link") "Link" else "Catatan")
        val multi = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        val b = input("Isi", n.body, multi); sh.body.addView(b)
        val r = input("Alasan", n.reason, multi); if (n.kind == "decision") sh.body.addView(r)
        val l = input("Alamat link", n.url.orEmpty(), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI); if (n.url != null) sh.body.addView(l)
        if (n.kind == "decision" && n.supersededBy == null) sh.body.addView(textLink("Ganti dengan keputusan baru") {
            sh.dismiss()
            val s2 = Sheet(this, "Keputusan baru"); s2.text("Menggantikan: ${n.body}"); val nb = input("Keputusannya"); val nr = input("Alasannya, boleh kosong"); s2.body.addView(nb); s2.body.addView(nr)
            s2.footer(smallButton("Batal") { s2.dismiss() }, smallButton("Simpan", primary = true) { val x = nb.text.toString().trim(); if (x.isNotEmpty()) { s2.dismiss(); saveNote(n, x, true, nr.text.toString().trim()) } })
            s2.show()
        })
        sh.body.addView(textLink("Hapus") { sh.dismiss(); act({ undoable(Cloud.deleteNote(this, n.id)) }) })
        sh.footer(smallButton("Batal") { sh.dismiss() }, smallButton("Simpan", primary = true) {
            val c = JSONObject(); val x = b.text.toString().trim()
            if (x.isNotEmpty() && x != n.body) c.put("body", x)
            if (n.kind == "decision" && r.text.toString().trim() != n.reason) c.put("reason", r.text.toString().trim())
            if (n.url != null && l.text.toString().trim().let { it.isNotEmpty() && it != n.url }) c.put("url", l.text.toString().trim())
            sh.dismiss(); if (c.length() > 0) act({ Cloud.updateNote(this, n.id, c) })
        })
        sh.show()
    }
}
