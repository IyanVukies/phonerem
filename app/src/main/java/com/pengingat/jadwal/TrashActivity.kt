package com.pengingat.jadwal

import android.os.Bundle
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import com.pengingat.jadwal.LocalDb.Companion.objs
import com.pengingat.jadwal.LocalDb.Companion.s
import org.json.JSONArray
import org.json.JSONObject

/** Tempat sampah (30 hari) dan "Versi lain" (dua perangkat mengubah hal yang sama). Daftarnya langsung dari server. */
class TrashActivity : Screen() {
    private lateinit var content: LinearLayout
    private var trash: List<JSONObject>? = null
    private var other: List<JSONObject> = emptyList()
    private var error: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        content = column().apply { setPadding(0, 0, 0, dp(80)) }
        val sc = ScrollView(this).apply { addView(content); setBackgroundColor(C.BG) }
        Ui.applyInsets(sc, dp(16)); setContentView(sc)
    }

    override fun onResume() { super.onResume(); render(); load() }

    private fun load() {
        var a: List<JSONObject> = emptyList(); var b: List<JSONObject> = emptyList(); val app = applicationContext
        Cloud.async({
            a = (Cloud.request(app, "GET", "/v1/trash") as? JSONArray ?: JSONArray()).objs()
            b = (Cloud.request(app, "GET", "/v1/conflicts") as? JSONArray ?: JSONArray()).objs()
        }) { err -> runOnUiThread {
            if (isDestroyed) return@runOnUiThread
            error = when { err == null -> null; Cloud.api(this) in 1..8 || err == "Not Found" -> "Server perlu di-update"; !Cloud.online(this) -> "Tanpa internet. Isi tempat sampah ada di server, buka lagi saat tersambung."; else -> err }
            if (err == null) { trash = a; other = b }
            render()
        } }
    }

    override fun render() {
        drawing(); content.removeAllViews()
        content.addView(row(ImageView(this).apply { setImageResource(R.drawable.ic_t_back); setColorFilter(C.INK); setPadding(dp(4), dp(12), dp(20), dp(12)); contentDescription = "Kembali"; layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)); setOnClickListener { finish() } },
            Ui.text(this, "Tempat sampah", 23f, C.INK, bold = true, serif = true)))
        content.addView(Ui.text(this, "Terhapus permanen setelah 30 hari.", 14f, C.MUTED))
        error?.let { content.addView(Ui.text(this, it, 15f, C.BAD).apply { setPadding(0, dp(12), 0, 0) }) }
        val list = trash ?: run { if (error == null) content.addView(Ui.text(this, "Memuat…", 14f, C.MUTED)); return }
        if (list.isEmpty()) content.addView(Ui.card(this).apply { addView(Ui.text(this@TrashActivity, "Kosong.", 16f, C.INK, serif = true)) })
        else content.addView(Ui.card(this).apply {
            setPadding(dp(14), dp(4), dp(10), dp(4))
            for (o in list) item(this, when (o.optString("kind")) { "project", "plan", "milestone" -> R.drawable.ic_t_board; "block" -> R.drawable.ic_t_cal; else -> R.drawable.ic_t_check },
                o.optString("title"), "${o.optString("detail")} · ${ago(o.optLong("deleted_at"))}") {
                trash = list - o
                act({ Cloud.restoreBatch(this@TrashActivity, o.getString("batch"), o.optString("title")) }) { toast("“${o.optString("title")}” dipulihkan") }
            }
        })
        if (other.isNotEmpty()) {
            content.addView(Ui.text(this, "Versi lain", 19f, C.INK, serif = true).apply { setPadding(0, dp(22), 0, 0) })
            content.addView(Ui.text(this, "HP dan PC sempat mengubah hal yang sama. Yang terakhir dipakai, yang tertimpa disimpan di sini.", 14f, C.MUTED))
            content.addView(Ui.card(this).apply {
                setPadding(dp(14), dp(4), dp(10), dp(4))
                for (o in other) item(this, R.drawable.ic_t_board, o.optString("title"), describe(o) + " · ${o.optString("device")}, ${ago(o.optLong("created_at"))}", "Pakai ini") {
                    other = other - o
                    act({ Cloud.write(this@TrashActivity, o.optString("title"), Cloud.op("POST", "/v1/conflicts/${o.getString("id")}/restore")) }) { toast("Versi itu dipakai lagi") }
                }
            })
        }
    }

    private fun item(box: LinearLayout, ic: Int, title: String, sub: String, action: String = "Pulihkan", run: () -> Unit) = box.addView(row(
        icon(ic, C.MUTED, 18),
        column(Ui.text(this, title, 15f, C.INK, bold = true), Ui.text(this, sub, 13f, C.MUTED)).apply { layoutParams = grow().apply { marginStart = dp(12); marginEnd = dp(4) } },
        smallButton(action) { run() },
    ).apply { setPadding(0, dp(6), 0, dp(6)) })

    private val names = mapOf("title" to "judul", "name" to "nama", "status" to "status", "due" to "deadline", "target" to "target", "start" to "mulai", "end" to "selesai", "notes" to "catatan", "body" to "isi", "estimate_min" to "durasi", "chase" to "tanggal tagih", "priority" to "kepentingan", "complexity" to "complexity")
    private val status = mapOf("todo" to "Belum", "doing" to "Jalan", "done" to "Selesai")
    /** "status: Belum (sekarang Selesai)" */
    private fun describe(o: JSONObject): String {
        val f = o.optJSONObject("fields") ?: return ""; val c = o.optJSONObject("current") ?: JSONObject()
        fun v(k: String, x: String?): String = when { x == null -> "kosong"; k == "status" -> status[x] ?: x; k == "start" || k == "end" -> try { Scheduler.fmt("d MMM HH.mm", LocalDb.ts(x) * 1000) } catch (_: Exception) { x }; k == "due" || k == "target" || k == "chase" -> prettyDay(x); else -> x.take(40) }
        return f.keys().asSequence().filter { it in names }.take(2).joinToString("; ") { "${names[it]}: ${v(it, f.s(it))} (sekarang ${v(it, c.s(it))})" }.ifEmpty { "Beberapa isian" }
    }

    private fun ago(t: Long): String { val d = Plan.daysBetween(Cloud.day(t), Cloud.day()); val m = (System.currentTimeMillis() - t) / 60_000; return when { m < 5 -> "Baru saja"; d == 0 -> "Hari ini"; d == 1 -> "Kemarin"; else -> "$d hari lalu" } }
    override fun onPushed() { super.onPushed(); if (Cloud.pending(this) == 0 && trash != null) load() }
}
