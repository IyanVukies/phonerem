package com.pengingat.jadwal

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.TimeZone

/** Server tiruan kecil di localhost: menyimpan data dengan rev, idempoten, dan bisa disuruh gagal. */
class FakeServer(private val new: Boolean = true, private val repeats: Boolean = new) {
    class Req(val method: String, val path: String, val body: JSONObject?)
    val log = java.util.Collections.synchronizedList(mutableListOf<Req>())
    val db = LocalDb()
    @Volatile var rev = 1L
    @Volatile var epoch = "e1"
    /** Kembalikan kode HTTP + detail untuk menggagalkan; null = layani biasa. "putus" = data diterima tapi balasannya hilang, "kosong" = dijawab tanpa isi (proxy tanpa aplikasi di belakangnya). */
    @Volatile var fail: (Req) -> Pair<Int, String>? = { null }
    /** Balasan /v1/voice/parse; null = server lama (404). */
    @Volatile var voice: ((JSONObject) -> Pair<Int, String>)? = { 200 to """{"items":[],"note":""}""" }
    @Volatile var ready = true
    private val gone = LocalDb.TABLES.associateWith { LinkedHashMap<String, JSONObject>() }
    private val ss = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val url = "http://127.0.0.1:${ss.localPort}"
    val writes get() = log.filter { it.method != "GET" }

    init {
        Thread { while (!ss.isClosed) try { ss.accept().use { s ->
            val r = s.getInputStream(); val head = StringBuilder()
            while (!head.endsWith("\r\n\r\n")) { val c = r.read(); if (c < 0) break; head.append(c.toChar()) }
            val lines = head.lines(); if (lines[0].isBlank()) return@use
            fun h(n: String) = lines.firstOrNull { it.startsWith("$n:", true) }?.substringAfter(":")?.trim()
            val len = h("Content-Length")?.toInt() ?: 0; val buf = ByteArray(len); var n = 0; while (n < len) n += r.read(buf, n, len - n)
            val (m, p) = lines[0].split(" ")
            val req = Req(h("X-HTTP-Method-Override") ?: m, p, String(buf).takeIf { it.isNotBlank() }?.let { JSONObject(it) })
            val f = fail(req); log += req
            val (code, out) = if (f != null && f.second != "putus") f.first to if (f.second == "kosong") "" else JSONObject().put("detail", f.second).toString() else if (p.startsWith("/v1/voice/")) voice.let { v -> if (v == null) 404 to """{"detail":"Not Found"}""" else if (m == "GET") 200 to """{"ready":$ready,"model":null,"host":null}""" else v(req.body!!) } else serve(req)
            if (f?.second == "putus") return@use // tutup tanpa menjawab
            val b = out.toByteArray()
            s.getOutputStream().apply { write("HTTP/1.1 $code X\r\nContent-Type: application/json\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(b); flush() }
        } } catch (_: Exception) { } }.apply { isDaemon = true }.start()
    }
    fun stop() = ss.close()

    /** Ubah langsung di server, seolah dari PC. */
    @Synchronized fun edit(m: String, p: String, b: JSONObject? = null) { serve(Req(m, p, b)) }

    @Synchronized private fun serve(r: Req): Pair<Int, String> {
        val path = r.path.substringBefore('?'); val seg = path.split("/")
        if (path == "/v1/auth/login") return 200 to """{"token":"baru"}"""
        if (path == "/v1/sync") {
            val since = r.path.substringAfter("since=").toLong(); val o = JSONObject().put("rev", rev).put("epoch", epoch)
            for (t in LocalDb.TABLES) if ((new || t !in setOf("plans", "milestones", "notes")) && (repeats || t != "repeats"))
                o.put(t, JSONArray((db.rows(t) + gone.getValue(t).values).filter { it.optLong("rev") > since }))
            return 200 to o.toString()
        }
        if (path == "/v1/trash") return 200 to """[{"batch":"b1","deleted_at":${System.currentTimeMillis()},"kind":"plan","title":"Percobaan","detail":"Project, 4 task dan 2 sesi ikut kembali","counts":{"tasks":4,"blocks":2}},{"batch":"b2","deleted_at":${System.currentTimeMillis() - 2 * 86400_000L},"kind":"task","title":"Beli kabel jumper","detail":"Task dari Lab TPS","counts":{}}]"""
        if (path == "/v1/conflicts") return 200 to """[{"id":"c1","created_at":${System.currentTimeMillis()},"kind":"task","row_id":"a","title":"Cek slide kick-off","device":"PC Tegar","fields":{"title":"Cek slide pembuka","status":"todo"},"current":{"title":"Cek slide kick-off","status":"done"}}]"""
        if (path == "/v1/backup/status") return 200 to """{"last_local":${System.currentTimeMillis() / 1000},"last_offsite":null,"last_restore_test":null,"restore_ok":null,"offsite_configured":false,"error":null}"""
        if (!new && (seg[2] in setOf("plans", "milestones", "notes", "trash") || path == "/v1/blocks/bulk")) return 404 to """{"detail":"Not Found"}"""
        if (!repeats && seg[2] == "repeats") return 404 to """{"detail":"Not Found"}"""
        if (!repeats && path.startsWith("/v1/prefs/cap")) return 404 to """{"detail":"pengaturan tidak dikenal"}"""
        val table = seg.getOrNull(4)?.takeIf { it in LocalDb.TABLES } ?: seg[2]
        if (r.method == "PATCH" && db.get(table, seg[3]) == null) return 404 to """{"detail":"task tidak ditemukan"}"""
        change { db.apply(JSONObject().put("t", System.currentTimeMillis()).put("m", r.method).put("p", r.path).put("b", r.body ?: JSONObject())) }
        if (r.method == "DELETE") return 204 to ""
        val id = r.body?.optString("id")?.ifEmpty { null } ?: seg.getOrNull(3)
        if (r.method == "POST" && seg[2] == "repeats") { val mine = db.rows("tasks").filter { it.optString("repeat_id") == id }; val ids = mine.map { it.getString("id") }
            return 201 to JSONObject().put("repeat", db.get("repeats", id)).put("tasks", JSONArray(mine)).put("blocks", JSONArray(db.rows("blocks").filter { it.optString("task_id") in ids })).toString() }
        return 200 to (db.get(table, id)?.toString() ?: "{}")
    }
    /** Penanda hapus dari server untuk baris yang baru saja terhapus. */
    @Synchronized fun tag(batch: String) { for (t in listOf("tasks", "blocks")) for (x in gone.getValue(t).values) if (x.optLong("rev") == rev) x.put("del_batch", batch) }
    /** Hari berganti di server. */
    @Synchronized fun roll(today: String) = change { db.roll(today, System.currentTimeMillis()) }
    private fun change(work: () -> Unit) {
        rev++
        db.before = LinkedHashMap(); work()
        val ch = db.before!!; db.before = null
        for ((k, old) in ch) {
            val n = db.get(k.first, k.second)
            if (n == null) gone.getValue(k.first)[k.second] = LocalDb.copy(old!!).put("deleted", true).put("rev", rev)
            else { gone.getValue(k.first).remove(k.second); db.put(k.first, LocalDb.copy(n).put("rev", rev)) }
        }
    }
}

/** Pengenal suara tiruan: tes yang menentukan apa yang "terdengar". */
class FakeSpeech : Speech {
    var ev: Speech.Events? = null; val starts = mutableListOf<Boolean>(); var stops = 0; var closed = 0
    var onStart: (Speech.Events) -> Unit = {}
    override fun start(segmented: Boolean, ev: Speech.Events) { starts += segmented; this.ev = ev; onStart(ev) }
    override fun stop() { stops++ }
    override fun close() { closed++ }
}

abstract class TestKit {
    val ctx: Context get() = RuntimeEnvironment.getApplication()

    @Before fun kit() { TimeZone.setDefault(TimeZone.getTimeZone("Asia/Jakarta")); online(true) }

    private val speech = Voice.speech
    @After fun forget() { Today.forget(); Dictation.hush(); Voice.clear(ctx); Voice.speech = speech }

    /** Pekerjaan di thread lain: tunggu sampai hasilnya terlihat. */
    fun until(what: String, ok: () -> Boolean) { val t0 = System.currentTimeMillis(); while (!ok()) { assertTrue("terlalu lama: $what", System.currentTimeMillis() - t0 < 10_000); Thread.sleep(30); settle() } }

    fun online(on: Boolean) {
        val cm = ctx.getSystemService(ConnectivityManager::class.java); val caps = ShadowNetworkCapabilities.newInstance()
        if (on) for (c in listOf(NetworkCapabilities.NET_CAPABILITY_INTERNET, NetworkCapabilities.NET_CAPABILITY_VALIDATED)) shadowOf(caps).addCapability(c)
        shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, caps)
    }
    fun login(url: String) { val p = Prefs(ctx); p.token = "t"; p.serverUrl = url; p.username = "tegar" }
    fun settle() { repeat(3) { Cloud.idle(); shadowOf(Looper.getMainLooper()).idle() } }
    fun sync() { Cloud.push(ctx); settle() }

    fun texts(v: View): List<String> = when {
        v.visibility != View.VISIBLE -> emptyList()
        v is ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
        v is TextView -> listOf(v.text.toString())
        else -> emptyList()
    }
    fun has(v: View, s: String) = assertTrue("“$s” tidak ada di ${texts(v)}", texts(v).any { it.contains(s) })
    fun click(v: View, s: String): Boolean = when {
        v.visibility != View.VISIBLE -> false
        v is TextView && v.isClickable && v.text.toString().endsWith(s) -> v.performClick()
        v is ViewGroup && (0 until v.childCount).any { click(v.getChildAt(it), s) } -> true
        v is ViewGroup && v.hasOnClickListeners() && texts(v).any { it == s } -> v.performClick()
        else -> false
    }
    fun tap(v: View, s: String) { assertTrue("tidak bisa menekan “$s” di ${texts(v)}", click(v, s)); shadowOf(Looper.getMainLooper()).idle() }
    fun edits(v: View): List<EditText> = when (v) { is EditText -> listOf(v); is ViewGroup -> (0 until v.childCount).flatMap { edits(v.getChildAt(it)) }; else -> emptyList() }
    fun dialog(): Dialog = ShadowDialog.getLatestDialog()
    fun root(a: Activity): View = a.window.decorView
    fun root(d: Dialog): View = d.window!!.decorView

    /** Huruf ikon (Ic) yang lupa dijadikan gambar akan tampil sebagai kotak kosong. */
    fun glyphs(v: View) {
        if (v is android.widget.TextView) v.text.let { t -> t.forEachIndexed { i, ch -> if (ch in '\uE001'..'\uE00B') assertTrue("ikon tidak tergambar: $t", t is android.text.Spanned && t.getSpans(i, i + 1, android.text.style.ReplacementSpan::class.java).isNotEmpty()) } }
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) glyphs(v.getChildAt(i))
    }

    /** Gambar tampilan ke build/shots; isi yang bisa digulir ikut digambar penuh. */
    fun shot(v: View, name: String) {
        glyphs(v)
        shadowOf(Looper.getMainLooper()).idle()
        val b = Bitmap.createBitmap(v.width.coerceAtLeast(1), v.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b)); File("build/shots").apply { mkdirs() }.resolve("$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    /** Teks terpotong, tampilan keluar dari induknya, atau target sentuh di bawah 48dp. */
    fun problems(v: View): List<String> {
        val out = mutableListOf<String>(); val px = ctx.resources.displayMetrics.density
        fun walk(x: View, scroll: Boolean) {
            if (x.visibility != View.VISIBLE) return
            val what = "${x.javaClass.simpleName} “${texts(x).joinToString(" ").take(40)}”"
            (x.parent as? ViewGroup)?.let { p -> if (!scroll && p.width > 0 && (x.left < 0 || x.right > p.width + 1)) out += "$what melebar: ${x.left}..${x.right} dari ${p.width}" }
            (x.parent as? Flow)?.let { p -> if (x.left < p.paddingLeft || x.top < p.paddingTop || x.right > p.width - p.paddingRight + 1) out += "$what terpotong di Flow" }
            if (x is TextView && x !is EditText && x.text.isNotEmpty()) x.layout?.let { l ->
                if (x.ellipsize == null && (0 until l.lineCount).any { l.getLineMax(it) > x.width - x.compoundPaddingLeft - x.compoundPaddingRight + 2 }) out += "$what teksnya terpotong"
                if (x.maxLines in 1 until l.lineCount && x.ellipsize == null) out += "$what lebih dari ${x.maxLines} baris"
                if (l.height > x.height + 2 && x.maxLines > l.lineCount) out += "$what terlalu tinggi"
            }
            if (x.hasOnClickListeners() && x.width > 0 && (x.height < 48 * px - 1 || x.width < 44 * px - 1)) out += "$what target sentuh ${(x.width / px).toInt()}×${(x.height / px).toInt()}dp"
            if (x is ViewGroup) for (i in 0 until x.childCount) walk(x.getChildAt(i), x is HorizontalScrollView || x is ScrollView)
        }
        walk(v, false); return out
    }

    // ---- data contoh dari rancangan: Lab TPS
    val today get() = Cloud.day()
    fun day(n: Int) = Plan.addDays(today, n)
    fun j(vararg kv: Pair<String, Any?>) = JSONObject().apply { for ((k, v) in kv) put(k, v ?: JSONObject.NULL) }
    fun FakeServer.block(id: String, task: String, date: String, min: Int, len: Int) = edit("POST", "/v1/blocks", j("id" to id, "task_id" to task, "start" to Cloud.iso(atMs(date, min)), "end" to Cloud.iso(atMs(date, min) + len * 60_000L), "ring" to true, "ring_lead_min" to 10))
    fun seed(s: FakeServer) {
        for ((i, x) in listOf(Triple("kuliah", "Kuliah", "#55803A"), Triple("lab", "Lab", "#D97757"), Triple("ong", "OnG", "#6A9BCC"), Triple("tesis", "Tesis", "#8B6CC1")).withIndex())
            s.edit("POST", "/v1/projects", j("id" to x.first, "name" to x.second, "color" to x.third, "position" to i))
        s.edit("POST", "/v1/plans", j("id" to "tps", "loop_id" to "lab", "name" to "Lab TPS", "target" to day(54), "milestones" to JSONArray(listOf(
            j("id" to "m1", "title" to "Desain rak", "target" to day(-1)), j("id" to "m2", "title" to "Prototipe RFID", "target" to day(23), "estimate_min" to 1200),
            j("id" to "m3", "title" to "Integrasi Digital TPS", "target" to day(37), "estimate_min" to 1440), j("id" to "m4", "title" to "Uji coba internal", "target" to day(47)), j("id" to "m5", "title" to "On air, trial TMMIN", "target" to day(54))))))
        s.edit("PATCH", "/v1/milestones/m1", j("done" to true))
        fun t(id: String, title: String, m: String?, est: Int, vararg x: Pair<String, Any?>) = s.edit("POST", "/v1/tasks", j("id" to id, "title" to title, "kind" to "work", "estimate_min" to est, "milestone_id" to m, *x))
        t("rc", "Tes RC522 dengan tag kartu", "m2", 480, "status" to "done")
        t("baca", "Tes baca tag di rak", "m2", 120); t("stok", "Program update stok", "m2", 120); t("rak2", "Pasang pembaca di rak kedua", "m2", 120)
        t("tag", "Tag stiker dari tim", "m2", 60, "waiting_for" to "Tim Lab TPS", "waiting_what" to "Tag stiker 20 lembar", "waiting_since" to day(-2), "chase" to day(5))
        s.block("b1", "baca", day(1), 1140, 120)
        s.edit("POST", "/v1/plans", j("id" to "prop", "loop_id" to "tesis", "name" to "Proposal tesis"))
        s.db.put("plans", LocalDb.copy(s.db.get("plans", "prop")!!).put("created_at", System.currentTimeMillis() - 16 * 86400_000L))
        s.edit("POST", "/v1/plans", j("id" to "fs", "loop_id" to "ong", "name" to "FS Kertosono–Boyolali"))
        s.edit("POST", "/v1/tasks", j("id" to "suplai", "title" to "Data suplai", "plan_id" to "fs", "estimate_min" to 60, "waiting_for" to "data suplai dari klien", "waiting_since" to day(-3), "chase" to day(5)))
        s.edit("POST", "/v1/tasks", j("id" to "rapat", "title" to "Siapkan bahan rapat bulanan TMMIN", "project_id" to "lab", "due" to day(16)))
        s.edit("POST", "/v1/tasks", j("id" to "meja", "title" to "Rapikan meja workstation", "project_id" to "lab"))
        s.edit("POST", "/v1/plans/tps/notes", j("id" to "n1", "body" to "Warehouse jadi 2 unit, suplai langsung ke workstation", "kind" to "decision", "reason" to "lebih ramping untuk GAME 7"))
        s.edit("POST", "/v1/plans/tps/notes", j("id" to "n2", "body" to "Repo Digital TPS", "kind" to "link", "url" to "https://github.com/contoh/tps"))
        s.edit("POST", "/v1/plans/tps/notes", j("id" to "n3", "body" to "Satu rak panjang masih menarik, belum diputuskan"))
    }
}
