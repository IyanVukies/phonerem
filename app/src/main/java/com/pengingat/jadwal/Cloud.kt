package com.pengingat.jadwal

import android.content.BroadcastReceiver
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.AtomicFile
import com.pengingat.jadwal.LocalDb.Companion.objs
import com.pengingat.jadwal.LocalDb.Companion.s
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Koneksi ke server + salinan lokal datanya. Model "HP dulu":
 * semua perubahan lewat [write] → langsung berlaku di sini (tampilan, widget, alarm) dan masuk antrean tersimpan,
 * lalu dikirim berurutan oleh [push] saat ada internet, baru sinkron.
 *
 * cloud.json = data server terakhir; queue.json = operasi yang belum terkirim.
 * Yang dibaca aplikasi selalu "data server + antrean diputar ulang", jadi hasil sync tidak pernah menimpa perubahan yang belum terkirim.
 */
object Cloud {
    class ApiError(val code: Int, msg: String) : Exception(msg)

    /** Di layar bernama Loop (tabel lama `projects`). */
    data class Project(val id: String, val name: String, val color: String, val position: Double)
    data class Task(
        val id: String, val projectId: String?, val title: String, val notes: String, val status: String,
        val due: String?, val estimateMin: Int?, val position: Double, val createdAt: Long,
        val priority: Int?,      // Kepentingan: 1 Tinggi, 2 Normal, 3 Rendah (kosong = Normal)
        val complexity: Int?,    // Tingkat kesulitan: 1 Ringan, 2 Sedang, 3 Berat (kosong = belum diklasifikasi)
        val isWork: Boolean = false, // jenis: true = Kerja (alarm menawarkan fokus), false = Pengingat/acara
        val planId: String? = null, val milestoneId: String? = null, val doneAt: Long? = null,
        val waitingFor: String? = null, val waitingWhat: String? = null, val waitingSince: String? = null,
        val chase: String? = null, val chaseCount: Int = 0,
        val repeatId: String? = null, val repeatDate: String? = null, val repeatOwn: Boolean = false, // pengulangan dari satu aturan
    ) {
        /** Menunggu orang lain: bukan telat, bukan jadwal basi, tidak ikut prioritas. */
        val waiting get() = chase != null && status != "done"
        /** Penanda task berulang di depan judul. */
        val mark get() = if (repeatId != null) "↻ " else ""
        /** Sesinya tidak berdering dan tidak dianggap berjalan: sudah selesai, atau masih menunggu orang lain. */
        val quiet get() = status == "done" || waiting
    }
    /** Aturan task berulang; pengulangannya task biasa dengan repeatId. */
    data class Rep(
        val id: String, val title: String, val notes: String, val projectId: String?, val planId: String?, val priority: Int, val complexity: Int?, val isWork: Boolean,
        val estimateMin: Int?, val rule: Repeat.Rule, val paused: Boolean, val createdAt: Long,
    )
    data class Subtask(val id: String, val taskId: String, val title: String, val done: Boolean, val position: Double, val createdAt: Long)
    data class Focus(val id: String, val taskId: String?, val startTs: Long, val endTs: Long, val minutes: Int)
    data class Block(
        val id: String, val taskId: String?, val title: String?, val start: String, val end: String,
        val startTs: Long, val endTs: Long, val ring: Boolean, val ringLeadMin: Int,
    )
    /** Di layar bernama Project: punya target, lalu selesai. */
    data class Proj(val id: String, val loopId: String?, val name: String, val target: String?, val position: Double, val pausedUntil: String?, val doneAt: Long?, val createdAt: Long)
    data class Milestone(val id: String, val planId: String, val title: String, val target: String?, val estimateMin: Int?, val position: Double, val doneAt: Long?, val createdAt: Long)
    data class Note(val id: String, val planId: String, val body: String, val kind: String, val reason: String, val url: String?, val supersededBy: String?, val createdAt: Long)

    private val io = Executors.newSingleThreadScheduledExecutor()  // satu-satunya thread yang menyentuh jaringan
    private val bg = Executors.newSingleThreadScheduledExecutor()  // pasang ulang alarm, tidak pernah menunggu jaringan
    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()
    const val UNDO_MS = 10_000L

    // ------------------------------------------------------------------ akun

    fun loggedIn(ctx: Context) = Prefs(ctx).token.isNotBlank()

    fun login(ctx: Context, server: String, username: String, password: String) {
        val p = Prefs(ctx)
        val url = server.trim().trimEnd('/'); val user = username.trim()
        val same = user == p.username && url == p.serverUrl
        val device = "Android ${Build.MANUFACTURER} ${Build.MODEL}".take(60)
        val res = request(ctx, "POST", "/v1/auth/login",
            JSONObject().put("username", user).put("password", password).put("device", device), auth = false, base = url) as JSONObject
        // Sesi berakhir lalu masuk lagi sebagai orang yang sama: antrean yang belum terkirim tetap dipakai.
        if (!same) clearCache(ctx, draft = p.username.isNotBlank()) // masuk pertama kali: teks yang sudah ditulis di Catat suara tetap ada
        p.serverUrl = url; p.username = user; p.token = res.getString("token")
    }

    fun logout(ctx: Context) {
        try { flush(ctx) } catch (_: Exception) { }
        try { request(ctx, "POST", "/v1/auth/logout") } catch (_: Exception) { }
        Prefs(ctx).token = ""
        clearCache(ctx)
    }

    // ------------------------------------------------------------------ HTTP

    /** Kirim permintaan; hasilnya JSONObject, JSONArray, atau null (204). [hold]: pegangan untuk membatalkan dari thread lain. */
    fun request(ctx: Context, method: String, path: String, body: JSONObject? = null, auth: Boolean = true, base: String? = null, readMs: Int = 15_000, hold: (HttpURLConnection) -> Unit = {}): Any? {
        val p = Prefs(ctx)
        val token = p.token
        val url = URL((base ?: p.serverUrl).trimEnd('/') + path)
        val con = url.openConnection() as HttpURLConnection
        try {
            con.connectTimeout = 10_000
            con.readTimeout = readMs
            hold(con)
            // HttpURLConnection tidak mendukung PATCH: pakai POST + header override.
            if (method == "PATCH" || method == "DELETE") {
                con.requestMethod = "POST"
                con.setRequestProperty("X-HTTP-Method-Override", method)
            } else con.requestMethod = method
            con.setRequestProperty("Accept", "application/json")
            if (auth) con.setRequestProperty("Authorization", "Bearer $token")
            if (body != null || con.requestMethod == "POST") {
                con.doOutput = true
                con.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                con.outputStream.use { it.write((body ?: JSONObject()).toString().toByteArray()) }
            }
            val code = con.responseCode
            val text = (if (code >= 400) con.errorStream else con.inputStream)?.bufferedReader()?.use { it.readText() } ?: ""
            if (code == 401 && auth) {
                if (p.token == token) p.token = ""
                throw ApiError(401, "Sesi berakhir, silakan masuk lagi")
            }
            val detail = if (code < 400) null else try { JSONObject(text).opt("detail")?.let { d -> if (d is JSONArray) d.optJSONObject(0)?.optString("msg") else d.toString() } } catch (_: Exception) { null }
            // Bukan jawaban aplikasi server (mis. proxy yang salah atur): jangan dianggap terkirim atau ditolak, coba lagi nanti.
            if (if (code < 400) text.isBlank() && code != 204 else code < 500 && detail == null) throw java.io.IOException("Server menjawab $code")
            if (code >= 400) throw ApiError(code, detail ?: "Server menjawab $code")
            if (text.isBlank()) return null
            return if (text.trimStart().startsWith("[")) JSONArray(text) else JSONObject(text)
        } finally {
            con.disconnect()
        }
    }

    private fun errText(e: Exception) = if (e is ApiError) e.message else "Tidak bisa menghubungi server (${e.javaClass.simpleName})"

    /** Jalankan [work] di background, lalu [done] dengan pesan error (null kalau sukses). */
    fun async(work: () -> Unit, done: (String?) -> Unit) = io.execute { done(try { work(); null } catch (e: Exception) { errText(e) }) }

    /** HP benar-benar punya internet (sudah diperiksa Android), bukan sekadar tersambung ke Wi-Fi. */
    fun online(ctx: Context): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return true
        val caps = try { cm.getNetworkCapabilities(cm.activeNetwork ?: return false) } catch (_: Exception) { return true } ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    // ------------------------------------------------------------------ penyimpanan

    private class Store(val dir: File, var base: LocalDb, val q: MutableList<JSONObject>, var notice: String, var stamp: Long) {
        var view = base; var day = ""
        /** Lama offline: pengulangan yang belum sempat dibuat server ditambahkan, yang terlewat dibuang. Hanya di tampilan, dengan id yang sama. */
        fun rebuild() {
            view = base.clone(); for (o in q) try { view.apply(o) } catch (_: Exception) { }
            val now = System.currentTimeMillis(); day = Repeat.today(now)
            try { view.roll(day, now, if (base.syncedAt > 0) maxOf(day, Plan.addDays(Repeat.today(base.syncedAt), Repeat.AHEAD + 1)) else day) } catch (_: Exception) { }
        }
        fun saveQueue() = write(File(dir, "queue.json"), JSONObject().put("ops", JSONArray(q)).put("notice", notice))
        fun saveBase() { val f = File(dir, "cloud.json"); write(f, base.toJson()); stamp = stamp(f) }
    }

    private fun stamp(f: File) = f.lastModified() * 31 + f.length()
    /** Tulis utuh atau tidak sama sekali (tahan proses dimatikan di tengah jalan). */
    private fun write(f: File, o: JSONObject) {
        val a = AtomicFile(f); val s = a.startWrite()
        try { s.write(o.toString().toByteArray()); a.finishWrite(s) } catch (e: Exception) { a.failWrite(s); throw e }
    }
    private fun read(f: File): JSONObject? = try { JSONObject(String(AtomicFile(f).readFully())) } catch (_: java.io.FileNotFoundException) { null } catch (_: Exception) {
        f.renameTo(File(f.path + ".rusak")); null
    }

    private var store: Store? = null
    private fun st(ctx: Context): Store {
        val dir = ctx.filesDir; val f = File(dir, "cloud.json")
        store?.let { if (it.dir == dir && it.stamp == stamp(f)) { if (it.day != Repeat.today()) it.rebuild(); return it } }
        val base = read(f)?.let { try { LocalDb.fromJson(it) } catch (_: Exception) { null } } ?: LocalDb()
        val qf = read(File(dir, "queue.json"))
        val s = Store(dir, base, qf?.optJSONArray("ops")?.objs().orEmpty().toMutableList(), qf?.optString("notice").orEmpty(), stamp(f))
        if (migrate(ctx, s)) s.saveQueue()
        s.rebuild()
        store = s
        return s
    }

    /** Versi < 2.9 punya antrean sendiri untuk Daily dan Pomodoro: pindahkan isinya ke antrean bersama. */
    private fun migrate(ctx: Context, s: Store): Boolean {
        val d = ctx.applicationContext.getSharedPreferences("daily", Context.MODE_PRIVATE); val p = ctx.applicationContext.getSharedPreferences("pomodoro", Context.MODE_PRIVATE)
        val dq = d.getString("queue", null); val pq = p.getString("queue", null)
        if (dq == null && pq == null) return false
        fun arr(x: String?) = try { JSONArray(x ?: "[]").objs() } catch (_: Exception) { emptyList() }
        for (o in arr(dq)) {
            val id = o.optString("id"); val b = o.optJSONObject("body")
            s.q += when (o.optString("op")) {
                "hyd_add" -> op("POST", "/v1/hydration", b)
                "hyd_del" -> op("DELETE", "/v1/hydration/$id")
                "sleep_start" -> op("POST", "/v1/sleep/start", b)
                "sleep_wake" -> op("POST", "/v1/sleep/$id/wake", JSONObject().put("ts", o.optLong("ts")))
                "sleep_patch" -> op("PATCH", "/v1/sleep/$id", b)
                "sleep_manual" -> op("POST", "/v1/sleep", b)
                "sleep_del" -> op("DELETE", "/v1/sleep/$id")
                "pref" -> op("PUT", "/v1/prefs/${o.optString("key")}", JSONObject().put("value", o.optInt("value")))
                else -> continue
            }.put("tried", true)
        }
        for (b in arr(pq)) s.q += op("POST", "/v1/focus", b).put("tried", true)
        s.saveQueue()
        d.edit().remove("queue").commit(); p.edit().remove("queue").commit()
        return true
    }

    fun clearCache(ctx: Context, draft: Boolean = true) = synchronized(lock) {
        for (n in listOf("cloud.json", "queue.json")) AtomicFile(File(ctx.filesDir, n)).delete()
        store = null
        if (draft) Voice.clear(ctx)
    }

    // ------------------------------------------------------------------ tulis: satu jalur untuk semua perubahan

    fun newId(): String = UUID.randomUUID().toString()
    fun op(m: String, p: String, b: JSONObject? = null): JSONObject = JSONObject().put("oid", newId()).put("t", System.currentTimeMillis()).put("m", m).put("p", p).also { if (b != null) it.put("b", b) }

    private val NEW_PATH = Regex("^/v1/(plans|milestones|notes|trash|conflicts|blocks/bulk|prefs/cicil)\\b.*")
    private val NEW_COLS = listOf("plan_id", "milestone_id", "waiting_for", "waiting_what", "waiting_since", "chase", "chase_count")
    /** Operasi yang butuh server 0.9: server lama akan menjawab 404 atau diam-diam membuang kolomnya. */
    private fun needNew(o: JSONObject) = needRepeat(o) || NEW_PATH.matches(o.getString("p")) || o.optJSONObject("b")?.let { b -> NEW_COLS.any { b.has(it) } } == true
    /** Butuh server 0.10. */
    private val REPEAT_PATH = Regex("^/v1/(repeats|prefs/cap)\\b.*")
    private fun needRepeat(o: JSONObject) = REPEAT_PATH.matches(o.getString("p"))
    private fun tooOld(o: JSONObject, api: Int) = api < 10 && needRepeat(o) || api < 9 && needNew(o)
    /** Id baris yang dibuat/diubah operasi; [links]: termasuk baris yang cuma ditunjuk (project_id, task_id, ...). */
    private fun ids(o: JSONObject, links: Boolean): Set<String> {
        val out = HashSet<String>()
        o.getString("p").substringBefore('?').split("/").getOrNull(3)?.let { out += it }
        fun walk(b: JSONObject) { for (k in b.keys()) { val v = b.opt(k); if (v is String && (k == "id" || links && k.endsWith("_id"))) out += v else if (v is JSONObject) walk(v) else if (v is JSONArray) v.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let { walk(it) } } } }
        o.optJSONObject("b")?.let { walk(it) }
        return out - setOf("bulk", "start", "")
    }
    private val PATCHED = setOf("projects", "tasks", "subtasks", "blocks", "sleep", "plans", "milestones", "notes", "repeats")

    /** Terapkan di HP sekarang juga, simpan di antrean, pasang ulang alarm, lalu kirim di belakang layar. [label] muncul kalau server menolak. */
    fun write(ctx: Context, label: String, vararg ops: JSONObject) {
        apply(ctx, label, ops.toList())
        after(ctx)
    }

    /** Sebelum → sesudah, untuk Urungkan. */
    private fun apply(ctx: Context, label: String, ops: List<JSONObject>): Map<Pair<String, String>, JSONObject?> = synchronized(lock) {
        val s = st(ctx); val before = LinkedHashMap<Pair<String, String>, JSONObject?>(); var again = false
        s.view.before = before
        try {
            for (o in ops) {
                if (!o.has("label")) o.put("label", label)
                val seg = o.getString("p").substringBefore('?').split("/")
                if (o.getString("m") == "PATCH" && seg[2] in PATCHED) s.view.get(seg[2], seg[3])?.optLong("rev")?.takeIf { it > 0 }?.let { o.put("base", it) }
                // Selesai dari notifikasi untuk pengulangan yang sudah lewat: di tampilan sudah hilang, di data masih ada.
                if (seg[2] == "tasks" && o.getString("m") == "PATCH" && s.view.get("tasks", seg[3]) == null && s.base.get("tasks", seg[3]) != null) again = true
                s.view.apply(o)
                s.q += o
            }
        } finally { s.view.before = null }
        if (again) s.rebuild()
        s.saveQueue()
        before
    }

    private fun after(ctx: Context) {
        val app = ctx.applicationContext
        bg.execute { try { Scheduler.reschedule(app) } catch (_: Exception) { } }
        push(app)
    }

    /** Untuk receiver: tahan proses sampai alarm terpasang dan pengiriman selesai, paling lama 8 detik. */
    fun finish(ctx: Context, p: BroadcastReceiver.PendingResult?, last: () -> Unit = {}) {
        val once = AtomicBoolean()
        fun end() { if (once.compareAndSet(false, true)) try { last() } catch (_: Exception) { } finally { p?.finish() } }
        bg.execute { push(ctx) { end() } }
        bg.schedule({ end() }, 8, TimeUnit.SECONDS)
    }

    // ---- Urungkan
    class Undo(val text: String, val run: (Context) -> Boolean)

    /** Hapus lewat antrean; kembaliannya bisa dipakai untuk mengurungkan. Semua operasi memakai satu batch. */
    private fun delete(ctx: Context, text: String, label: String, vararg paths: String): Undo {
        val batch = newId()
        val old = api(ctx) in 1..8
        val ops = paths.map { p -> op("DELETE", p + (if ('?' in p) "&" else "?") + "batch=$batch") }
        // Server lama belum punya Tempat sampah: tahan dulu selama tombol Urungkan masih tampil.
        if (old) ops.forEach { it.put("hold", System.currentTimeMillis() + UNDO_MS + 500) }
        val before = apply(ctx, label, ops)
        val rows = JSONArray(); val links = JSONArray()
        synchronized(lock) {
            val v = st(ctx).view
            for ((k, o) in before) if (o != null) {
                val n = v.get(k.first, k.second)
                if (n == null) rows.put(JSONObject().put("table", k.first).put("row", o))
                else for (c in listOf("project_id", "plan_id", "milestone_id", "loop_id")) if (o.s(c) != null && n.s(c) == null)
                    links.put(JSONObject().put("table", k.first).put("id", k.second).put("col", c).put("val", o.s(c)))
            }
        }
        after(ctx)
        val oids = ops.map { it.getString("oid") }
        return Undo(text) { c ->
            val ok = synchronized(lock) {
                val s = st(c); val left = s.q.filter { it.getString("oid") in oids }
                if (left.size == oids.size && left.none { it.optBoolean("tried") }) { s.q.removeAll(left); s.rebuild(); s.saveQueue(); true }
                else if (s.base.api in 1..8) false
                else {
                    val o = op("POST", "/v1/trash/$batch/restore").put("label", label).put("rows", rows).put("links", links)
                    s.view.apply(o); s.q += o; s.saveQueue(); true
                }
            }
            if (ok) after(c)
            ok
        }
    }

    // ------------------------------------------------------------------ kirim & sinkron

    /** Dipanggil di main thread setelah tiap percobaan kirim/sinkron. */
    val listeners = CopyOnWriteArraySet<() -> Unit>()
    private val waiters = mutableListOf<(String?) -> Unit>()
    @Volatile var lastError: String? = null; private set

    /** Kirim antrean lalu ambil perubahan. Panggilan beruntun digabung jadi satu. */
    fun push(ctx: Context, done: ((String?) -> Unit)? = null) {
        val app = ctx.applicationContext
        synchronized(waiters) { waiters += done ?: {}; if (waiters.size > 1) return }
        io.execute {
            val w = synchronized(waiters) { waiters.toList().also { waiters.clear() } }
            val err = round(app)
            main.post { for (l in listeners) l() }
            for (d in w) try { d(err) } catch (_: Exception) { }
        }
    }

    private fun round(ctx: Context): String? {
        if (!loggedIn(ctx)) return null
        val err = try { flush(ctx); sync(ctx); Guard.alive(ctx); null } catch (e: Exception) {
            if (e !is ApiError || e.code >= 500) { Guard.failed(ctx); if (pending(ctx) > 0 && !online(ctx)) Scheduler.scheduleFlushJob(ctx) }
            errText(e)
        }
        lastError = err
        return err
    }

    /** Kirim operasi satu per satu sesuai urutan. Melempar kalau jaringan/server bermasalah (sisanya tetap di antrean). */
    private fun flush(ctx: Context) {
        if (pending(ctx) > 0 && api(ctx) == 0) sync(ctx) // belum tahu versi servernya: tanya dulu, supaya kolom baru tidak terbuang diam-diam
        val skip = HashSet<String>(); val held = HashSet<String>()
        while (loggedIn(ctx)) {
            val o = synchronized(lock) {
                val s = st(ctx); val now = System.currentTimeMillis()
                var pick: JSONObject? = null
                for (x in s.q) {
                    if (x.getString("oid") in skip) continue
                    // operasi yang tertahan juga menahan operasi lain yang bergantung padanya; sisanya tetap jalan
                    if (tooOld(x, s.base.api) || x.optLong("hold") > now || ids(x, true).any { it in held }) { skip += x.getString("oid"); held += ids(x, false); continue }
                    pick = x; break
                }
                // Tandai dulu sebelum dikirim: kalau balasannya hilang, kita tahu server mungkin sudah menerimanya.
                pick?.also { if (!it.optBoolean("tried")) { it.put("tried", true); s.saveQueue() } }
            } ?: break
            val path = o.getString("p").let { p -> if (o.has("base")) p + (if ('?' in p) "&" else "?") + "base_rev=${o.getLong("base")}" else p }
            val m = o.getString("m")
            try {
                ack(ctx, o, request(ctx, m, path, o.optJSONObject("b")))
            } catch (e: ApiError) {
                when {
                    e.code == 401 || e.code == 408 || e.code == 429 || e.code >= 500 -> throw e
                    e.code == 404 && e.message == "Not Found" -> { skip += o.getString("oid"); held += ids(o, false) } // rute belum ada di server lama: simpan
                    (e.code == 404 && m == "DELETE") || (e.code == 409 && m == "POST" && api(ctx) < 9) -> ack(ctx, o, null) // sudah terkirim sebelumnya
                    e.code == 422 && unlink(ctx, o, e.message.orEmpty()) -> {}
                    e.code == 404 && gone(ctx, o) -> {}
                    else -> synchronized(lock) {
                        val s = st(ctx); s.q.removeAll { it === o || it.getString("oid") == o.getString("oid") }
                        s.notice = listOf(s.notice, "“${o.optString("label")}” ditolak server: ${e.message}").filter { it.isNotBlank() }.takeLast(4).joinToString("\n")
                        s.rebuild(); s.saveQueue()
                        bg.execute { try { Scheduler.reschedule(ctx) } catch (_: Exception) { } } // jadwalnya kembali ke versi server
                    }
                }
            }
        }
        val hold = synchronized(lock) { st(ctx).q.mapNotNull { x -> x.optLong("hold").takeIf { it > System.currentTimeMillis() } }.minOrNull() }
        if (hold != null) io.schedule({ push(ctx) }, hold - System.currentTimeMillis() + 200, TimeUnit.MILLISECONDS)
    }

    /** Pengulangan yang sudah lewat tidak ada di server (dibuat saat offline). Kalau sudah dikerjakan, catatannya disimpan sebagai task biasa; selain itu tidak perlu dikabarkan. */
    private fun gone(ctx: Context, o: JSONObject): Boolean = synchronized(lock) {
        val seg = o.getString("p").substringBefore('?').split("/"); val id = seg.getOrNull(3).orEmpty()
        if (!(seg[2] == "tasks" && id.startsWith("rt-") || seg[2] == "blocks" && id.startsWith("rb-"))) return false
        val s = st(ctx); val t = s.view.get(seg[2], id)
        if (o.optJSONObject("b")?.s("status") == "done" && t != null && seg.size == 4) {
            val b = JSONObject().put("id", id); for (k in listOf("title", "notes", "project_id", "plan_id", "estimate_min", "priority", "complexity", "kind", "due", "position")) if (!t.isNull(k)) b.put(k, t.get(k))
            o.put("m", "POST").put("p", "/v1/tasks").put("b", b.put("status", "done")); o.remove("base")
        } else s.q.removeAll { it.getString("oid") == o.getString("oid") }
        s.rebuild(); s.saveQueue(); true
    }

    /** Loop/Project/milestone tujuannya sudah dihapus di perangkat lain: lepas tautannya lalu kirim ulang, supaya isinya tidak ikut hilang. */
    private fun unlink(ctx: Context, o: JSONObject, msg: String): Boolean = synchronized(lock) {
        val b = o.optJSONObject("b") ?: return false
        if (o.getString("m") != "POST" || o.getString("p") !in setOf("/v1/tasks", "/v1/plans", "/v1/repeats", "/v1/focus")) return false
        val gone = listOf("task_id", "milestone_id", "plan_id", "project_id", "loop_id").filter { k -> b.s(k).let { !it.isNullOrBlank() && it in msg } }.ifEmpty { return false }
        for (k in gone) b.put(k, JSONObject.NULL)
        val s = st(ctx)
        if ("task_id" !in gone) s.notice = listOf(s.notice, "Tempat “${o.optString("label")}” sudah dihapus di perangkat lain. Isinya tetap disimpan.").filter { it.isNotBlank() }.takeLast(4).joinToString("\n")
        s.rebuild(); s.saveQueue(); true
    }

    private fun ack(ctx: Context, o: JSONObject, res: Any?) = synchronized(lock) {
        val s = st(ctx); val oid = o.getString("oid")
        s.q.removeAll { it.getString("oid") == oid }
        if (needRepeat(o)) o.put("t", System.currentTimeMillis()) // server menghitung pengulangan dari hari saat menerima
        val seg = o.getString("p").substringBefore('?').split("/")
        // aturan yang diubah dua perangkat: pakai hasil gabungan server, supaya pengulangan yang masih cocok tidak ikut hilang di sini
        try { s.base.apply(if (seg[2] == "repeats" && o.getString("m") == "PATCH" && res is JSONObject) LocalDb.copy(o).put("b", res) else o) } catch (_: Exception) { }
        val table = if (seg[2] == "trash") null else seg.getOrNull(4)?.takeIf { it in LocalDb.TABLES } ?: seg[2]
        fun take(t: String, r: JSONObject?) {
            val id = r?.s("id") ?: return
            if (r.optBoolean("deleted")) s.base.remove(t, id) else s.base.put(t, r)
            // operasi berikutnya untuk baris yang sama dibuat di atas versi ini, jadi bukan "versi lain"
            for (x in s.q) if (x.has("base") && x.getString("p").startsWith("/v1/$t/$id")) x.put("base", maxOf(x.getLong("base"), r.optLong("rev")))
        }
        when {
            table == null -> {}
            res is JSONArray -> res.objs().forEach { take(table, it) }
            res is JSONObject && res.has("repeat") -> { take("repeats", res.optJSONObject("repeat")); for (k in listOf("tasks", "blocks")) res.optJSONArray(k)?.objs()?.forEach { take(k, it) } }
            res is JSONObject && res.has("plan") -> { take("plans", res.optJSONObject("plan")); res.optJSONArray("milestones")?.objs()?.forEach { take("milestones", it) } }
            res is JSONObject -> take(table, res)
        }
        // Perangkat lain sudah menekan Sleep lebih dulu: pakai sesi itu untuk operasi berikutnya.
        if (o.getString("p") == "/v1/sleep/start" && res is JSONObject) {
            val mine = o.getJSONObject("b").getString("id"); val real = res.getString("id")
            if (mine != real) { s.base.remove("sleep", mine); for (x in s.q) x.put("p", x.getString("p").replace("/sleep/$mine", "/sleep/$real")) }
        }
        s.rebuild(); s.saveBase(); s.saveQueue()
    }

    /** Ambil perubahan sejak rev terakhir lalu jadwalkan ulang dering. Panggil di background. */
    fun sync(ctx: Context) {
        if (!loggedIn(ctx)) return
        var (since, epoch) = synchronized(lock) { st(ctx).base.let { it.rev to it.epoch } }
        var res = request(ctx, "GET", "/v1/sync?since=$since") as JSONObject
        // Server dipulihkan dari cadangan (epoch ganti / rev mundur): buang salinan lokal, ambil ulang. Antrean tidak disentuh.
        val replaced = epoch.isNotEmpty() && res.s("epoch").let { it != null && it != epoch }
        if (since > 0 && (replaced || res.getLong("rev") < since)) { since = 0; res = request(ctx, "GET", "/v1/sync?since=0") as JSONObject }
        synchronized(lock) { val s = st(ctx); s.base.merge(res, since == 0L, System.currentTimeMillis()); s.saveBase(); s.rebuild() }
        Scheduler.reschedule(ctx)
    }

    /** Untuk tes: tunggu semua pekerjaan di belakang layar selesai. */
    internal fun idle() { repeat(3) { bg.submit {}.get(20, TimeUnit.SECONDS); io.submit {}.get(20, TimeUnit.SECONDS) } }

    // ------------------------------------------------------------------ status

    /** 0 = belum tahu, 8 = server lama, 9 = server 0.9 (Project, Tempat sampah, Menunggu), 10 = task berulang. */
    fun api(ctx: Context): Int = synchronized(lock) { st(ctx).base.api }
    fun pending(ctx: Context): Int = synchronized(lock) { st(ctx).q.size }
    /** Id baris yang masih menunggu dikirim. */
    fun unsent(ctx: Context): Set<String> = synchronized(lock) { st(ctx).q.flatMap { ids(it, false) }.toSet() }
    /** Ada operasi yang tertahan karena servernya belum di-update. */
    fun unsentNew(ctx: Context): Boolean = synchronized(lock) { st(ctx).let { s -> s.q.any { tooOld(it, s.base.api) } } }
    fun notice(ctx: Context): String = synchronized(lock) { st(ctx).notice }
    fun clearNotice(ctx: Context) = synchronized(lock) { st(ctx).let { it.notice = ""; it.saveQueue() } }
    fun lastSync(ctx: Context): Long = synchronized(lock) { st(ctx).base.syncedAt }
    fun rev(ctx: Context): Long = synchronized(lock) { st(ctx).base.rev }

    // ------------------------------------------------------------------ baca

    /** Baris mentah; jangan diubah di tempat. */
    fun rows(ctx: Context, table: String): List<JSONObject> = synchronized(lock) { st(ctx).view.rows(table).toList() }

    private fun JSONObject.int(k: String): Int? = if (isNull(k)) null else optInt(k)
    private fun JSONObject.lng(k: String): Long? = if (isNull(k)) null else optLong(k)

    fun projects(ctx: Context, archived: Boolean = false): List<Project> = rows(ctx, "projects").filter { it.optBoolean("archived") == archived }.map {
        Project(it.getString("id"), it.getString("name"), it.optString("color", "#D97757"), it.optDouble("position", 0.0))
    }.sortedWith(compareBy({ it.position }, { it.name }))

    fun archivedIds(ctx: Context): Set<String> = projects(ctx, archived = true).map { it.id }.toSet()

    fun tasks(ctx: Context): List<Task> = rows(ctx, "tasks").map {
        Task(
            it.getString("id"), it.s("project_id"), it.getString("title"), it.optString("notes"),
            it.optString("status", "todo"), it.s("due"), it.int("estimate_min"), it.optDouble("position", 0.0), it.optLong("created_at"),
            it.int("priority")?.takeIf { p -> p in 1..3 }, it.int("complexity")?.takeIf { c -> c in 1..3 }, it.optString("kind") == "work",
            it.s("plan_id"), it.s("milestone_id"), it.lng("done_at"), it.s("waiting_for"), it.s("waiting_what"), it.s("waiting_since"), it.s("chase"), it.optInt("chase_count"),
            it.s("repeat_id"), it.s("repeat_date"), it.optBoolean("repeat_own"),
        )
    }.sortedWith(compareBy({ it.position }, { it.createdAt }))
    /** Untuk daftar, hitungan, prioritas, dan pertanyaan: satu pengulangan per aturan. Kalender dan alarm memakai [tasks]. */
    fun shown(ctx: Context, today: String = day()): List<Task> = Repeat.visible(tasks(ctx), today)

    fun repeats(ctx: Context): List<Rep> = rows(ctx, "repeats").mapNotNull { try {
        Rep(it.getString("id"), it.getString("title"), it.optString("notes"), it.s("project_id"), it.s("plan_id"), it.int("priority") ?: 2, it.int("complexity"), it.optString("kind") == "work",
            it.int("estimate_min"), Repeat.rule(it), it.optBoolean("paused"), it.optLong("created_at")).also { r -> Repeat.label(r.rule); r.rule.time?.let { x -> Repeat.atMs(day(), x) }; Repeat.dates(r.rule, day(), day()) }
    } catch (_: Exception) { null } }.sortedBy { it.createdAt }

    fun subtasks(ctx: Context): List<Subtask> = rows(ctx, "subtasks").map {
        Subtask(it.getString("id"), it.getString("task_id"), it.getString("title"), it.optBoolean("done"), it.optDouble("position", 0.0), it.optLong("created_at"))
    }.sortedWith(compareBy({ it.position }, { it.createdAt }))

    fun blocks(ctx: Context): List<Block> = rows(ctx, "blocks").map {
        Block(it.getString("id"), it.s("task_id"), it.s("title"), it.getString("start"), it.getString("end"),
            it.getLong("start_ts"), it.getLong("end_ts"), it.optBoolean("ring", true), it.optInt("ring_lead_min", 10))
    }.sortedBy { it.startTs }

    fun focus(ctx: Context): List<Focus> = rows(ctx, "focus").map { Focus(it.getString("id"), it.s("task_id"), it.optLong("start_ts"), it.optLong("end_ts"), it.optInt("minutes")) }

    fun plans(ctx: Context): List<Proj> = rows(ctx, "plans").map {
        Proj(it.getString("id"), it.s("loop_id"), it.getString("name"), it.s("target"), it.optDouble("position", 0.0), it.s("paused_until"), it.lng("done_at"), it.optLong("created_at"))
    }.sortedWith(compareBy({ it.position }, { it.createdAt }))

    fun milestones(ctx: Context): List<Milestone> = rows(ctx, "milestones").map {
        Milestone(it.getString("id"), it.getString("plan_id"), it.getString("title"), it.s("target"), it.int("estimate_min"), it.optDouble("position", 0.0), it.lng("done_at"), it.optLong("created_at"))
    }.sortedWith(compareBy({ it.position }, { it.createdAt }))

    fun notes(ctx: Context): List<Note> = rows(ctx, "notes").map {
        Note(it.getString("id"), it.getString("plan_id"), it.optString("body"), it.optString("kind", "note"), it.optString("reason"), it.s("url"), it.s("superseded_by"), it.optLong("created_at"))
    }.sortedByDescending { it.createdAt }

    /** Jumlah 🍅 dan total menit fokus per task (catatan yang belum terkirim ikut dihitung). */
    fun focusStats(ctx: Context): Map<String?, Pair<Int, Int>> = focus(ctx).groupBy { it.taskId }.mapValues { (_, l) -> l.size to l.sumOf { it.minutes } }

    /** 🍅 yang selesai sejak [sinceMs] (semua task). */
    fun focusSince(ctx: Context, sinceMs: Long): Pair<Int, Int> = focus(ctx).filter { it.endTs * 1000 >= sinceMs }.let { l -> l.size to l.sumOf { it.minutes } }

    // ------------------------------------------------------------------ aksi

    private fun pos() = System.currentTimeMillis() / 1000.0
    private fun JSONObject.opt2(k: String, v: Any?): JSONObject = if (v == null) this else put(k, v)
    private fun name(ctx: Context, table: String, id: String): String = rows(ctx, table).firstOrNull { it.optString("id") == id }?.let { it.s("name") ?: it.s("title") ?: it.s("body") } ?: "Perubahan"

    fun postFocus(ctx: Context, f: Focus) = write(ctx, "Catatan fokus", op("POST", "/v1/focus", JSONObject().put("id", f.id).put("start_ts", f.startTs).put("end_ts", f.endTs)
        .put("minutes", f.minutes).put("task_id", f.taskId ?: JSONObject.NULL)))

    fun createProject(ctx: Context, name: String, color: String) =
        write(ctx, name, op("POST", "/v1/projects", JSONObject().put("id", newId()).put("name", name).put("color", color).put("position", pos())))

    fun updateProject(ctx: Context, id: String, changes: JSONObject) = write(ctx, name(ctx, "projects", id), op("PATCH", "/v1/projects/$id", changes))

    /** [withTasks] false: task pindah ke "Tanpa Loop"; true: isinya ikut terhapus. */
    fun deleteProject(ctx: Context, id: String, withTasks: Boolean): Undo = name(ctx, "projects", id).let { delete(ctx, "Loop “$it” dihapus", it, "/v1/projects/$id?tasks=${if (withTasks) "delete" else "keep"}") }

    /** Geser sesi yang sudah lewat. Pengingat: sesinya dipindah (deadline ikut mundur). Kerja: sesi baru, yang lama jadi riwayat. */
    fun moveStale(ctx: Context, t: Task, b: Block, startMs: Long) {
        val body = JSONObject().put("start", iso(startMs)).put("end", iso(startMs + (b.endTs - b.startTs) * 1000))
        if (t.isWork) return write(ctx, t.title, op("POST", "/v1/blocks", body.put("id", newId()).put("task_id", t.id).put("ring", b.ring).put("ring_lead_min", b.ringLeadMin)))
        val ops = mutableListOf(op("PATCH", "/v1/blocks/${b.id}", body))
        val day = day(startMs)
        if (t.due != null && t.due < day) ops += op("PATCH", "/v1/tasks/${t.id}", JSONObject().put("due", day))
        write(ctx, t.title, *ops.toTypedArray())
    }

    fun createTask(ctx: Context, title: String, projectId: String?, planId: String? = null, milestoneId: String? = null, minutes: Int? = null, work: Boolean = false): String {
        val id = newId()
        val b = JSONObject().put("id", id).put("title", title).put("position", pos()).opt2("project_id", projectId).opt2("plan_id", planId).opt2("milestone_id", milestoneId).opt2("estimate_min", minutes)
        if (work) b.put("kind", "work")
        write(ctx, title, op("POST", "/v1/tasks", b))
        return id
    }

    fun updateTask(ctx: Context, id: String, changes: JSONObject) = write(ctx, name(ctx, "tasks", id), op("PATCH", "/v1/tasks/$id", changes))
    fun deleteTask(ctx: Context, id: String): Undo = name(ctx, "tasks", id).let { delete(ctx, "Task “$it” dihapus", it, "/v1/tasks/$id") }

    // ---- task berulang
    fun body(r: Repeat.Rule) = JSONObject().put("freq", r.freq).put("every", r.every).put("days", JSONArray(r.days.sorted())).put("month_day", r.monthDay ?: JSONObject.NULL)
        .put("time", r.time ?: JSONObject.NULL).put("start_date", r.start).put("until", r.until ?: JSONObject.NULL)
    /** [t] menjadi pengulangan pertama. */
    fun createRepeat(ctx: Context, t: Task, r: Repeat.Rule): String {
        val id = newId()
        write(ctx, t.title, op("POST", "/v1/repeats", body(r).put("id", id).put("task_id", t.id).put("title", t.title).put("notes", t.notes).put("priority", t.priority ?: 2).put("kind", if (t.isWork) "work" else "reminder")
            .put("ring", true).put("ring_lead_min", blocks(ctx).filter { it.taskId == t.id }.maxByOrNull { it.startTs }?.ringLeadMin ?: Prefs(ctx).leads.first())
            .opt2("project_id", t.projectId).opt2("plan_id", t.planId).opt2("complexity", t.complexity).opt2("estimate_min", t.estimateMin)))
        return id
    }
    fun updateRepeat(ctx: Context, id: String, changes: JSONObject) = write(ctx, name(ctx, "repeats", id), op("PATCH", "/v1/repeats/$id", changes))
    /** Kolom yang berbeda saja, supaya tidak menimpa perubahan dari PC. */
    fun ruleChanges(old: Repeat.Rule, new: Repeat.Rule): JSONObject { val a = body(old); val b = body(new); for (k in b.keys().asSequence().toList()) if (a.get(k).toString() == b.get(k).toString()) b.remove(k); return b }
    fun deleteRepeat(ctx: Context, id: String): Undo = name(ctx, "repeats", id).let { delete(ctx, "“$it” tidak diulang lagi", it, "/v1/repeats/$id") }

    fun createSubtask(ctx: Context, taskId: String, title: String) =
        write(ctx, title, op("POST", "/v1/tasks/$taskId/subtasks", JSONObject().put("id", newId()).put("title", title).put("position", pos())))
    fun setSubtaskDone(ctx: Context, id: String, done: Boolean) = write(ctx, name(ctx, "subtasks", id), op("PATCH", "/v1/subtasks/$id", JSONObject().put("done", done)))
    fun deleteSubtask(ctx: Context, id: String): Undo = name(ctx, "subtasks", id).let { delete(ctx, "Subtask “$it” dihapus", it, "/v1/subtasks/$id") }

    private fun block(taskId: String, startMs: Long, durationMin: Int, leadMin: Int) = JSONObject().put("id", newId()).put("task_id", taskId)
        .put("start", iso(startMs)).put("end", iso(startMs + durationMin * 60_000L)).put("ring", true).put("ring_lead_min", leadMin)

    fun createBlock(ctx: Context, taskId: String, startMs: Long, durationMin: Int, leadMin: Int) =
        write(ctx, name(ctx, "tasks", taskId), op("POST", "/v1/blocks", block(taskId, startMs, durationMin, leadMin)))
    fun deleteBlock(ctx: Context, id: String): Undo = delete(ctx, "Sesi dihapus", "Sesi", "/v1/blocks/$id")

    // ---- Project (plan), milestone, catatan

    fun createPlan(ctx: Context, name: String, loopId: String, target: String?, milestones: List<Triple<String, String?, Int?>>): String {
        val id = newId(); val ms = JSONArray()
        milestones.forEachIndexed { i, (t, d, e) -> ms.put(JSONObject().put("id", newId()).put("title", t).put("position", i + 1).opt2("target", d).opt2("estimate_min", e)) }
        write(ctx, name, op("POST", "/v1/plans", JSONObject().put("id", id).put("name", name).put("loop_id", loopId).put("position", pos()).opt2("target", target).put("milestones", ms)))
        return id
    }
    fun updatePlan(ctx: Context, id: String, changes: JSONObject) = write(ctx, name(ctx, "plans", id), op("PATCH", "/v1/plans/$id", changes))
    fun deletePlan(ctx: Context, id: String, withTasks: Boolean): Undo = name(ctx, "plans", id).let { delete(ctx, "Project “$it” dihapus", it, "/v1/plans/$id?tasks=${if (withTasks) "delete" else "keep"}") }

    fun createMilestone(ctx: Context, planId: String, title: String, target: String?, estimateMin: Int?) = write(ctx, title, op("POST", "/v1/plans/$planId/milestones",
        JSONObject().put("id", newId()).put("title", title).put("position", (milestones(ctx).filter { it.planId == planId }.maxOfOrNull { it.position } ?: 0.0) + 1).opt2("target", target).opt2("estimate_min", estimateMin)))
    fun updateMilestone(ctx: Context, id: String, changes: JSONObject) = write(ctx, name(ctx, "milestones", id), op("PATCH", "/v1/milestones/$id", changes))
    fun deleteMilestone(ctx: Context, id: String): Undo = name(ctx, "milestones", id).let { delete(ctx, "Milestone “$it” dihapus", it, "/v1/milestones/$id") }

    fun createNote(ctx: Context, planId: String, body: String, kind: String, reason: String = "", url: String? = null): String {
        val id = newId()
        write(ctx, body.take(40), op("POST", "/v1/plans/$planId/notes", JSONObject().put("id", id).put("body", body).put("kind", kind).put("reason", reason).opt2("url", url)))
        return id
    }
    fun updateNote(ctx: Context, id: String, changes: JSONObject) = write(ctx, name(ctx, "notes", id).take(40), op("PATCH", "/v1/notes/$id", changes))
    fun deleteNote(ctx: Context, id: String): Undo = delete(ctx, "Catatan dihapus", "Catatan", "/v1/notes/$id")

    /** Pasang semua sesi cicil sekaligus. [newTask]: judul task Kerja baru untuk milestone itu; null = pakai [taskId]. Urungkan menghapus semuanya dalam satu batch. */
    fun installSessions(ctx: Context, m: Milestone, taskId: String?, newTask: String?, sessions: List<Pair<Long, Int>>, extra: List<JSONObject> = emptyList(), revert: List<JSONObject> = emptyList()): Undo {
        val ops = extra.toMutableList(); val tid = taskId ?: newId()
        if (taskId == null) ops += op("POST", "/v1/tasks", JSONObject().put("id", tid).put("title", newTask).put("kind", "work").put("position", pos()).put("milestone_id", m.id).put("plan_id", m.planId))
        val lead = Prefs(ctx).leads.first()
        val bl = sessions.map { (s, len) -> block(tid, s, len, lead) }
        for (c in bl.chunked(60)) ops += op("POST", "/v1/blocks/bulk", JSONObject().put("blocks", JSONArray(c)))
        write(ctx, m.title, *ops.toTypedArray())
        return Undo("${bl.size} sesi dipasang") { c ->
            // task yang tadi dibuat ikut dihapus bersama sesinya
            val paths = if (taskId == null) listOf("/v1/tasks/$tid") else bl.map { "/v1/blocks/${it.getString("id")}" }
            if (revert.isNotEmpty()) write(c, m.title, *revert.toTypedArray())
            delete(c, "", m.title, *paths.toTypedArray()); true
        }
    }

    /** Simpan usulan suara sekaligus: satu tulisan ke antrean (utuh atau tidak sama sekali), satu Urungkan. */
    fun createAll(ctx: Context, items: List<Voice.Item>): Undo {
        val lead = Prefs(ctx).leads.first(); val ops = mutableListOf<JSONObject>(); val text = "${items.size} task disimpan"
        items.forEachIndexed { n, i ->
            val b = JSONObject().put("id", i.id).put("title", i.title).put("notes", i.notes).put("priority", i.priority).put("kind", if (i.work) "work" else "reminder").opt2("project_id", i.loop).opt2("plan_id", i.plan).opt2("estimate_min", i.min)
            fun add(p: String, x: JSONObject) { ops += op("POST", p, x).put("label", i.title) }
            if (i.rule != null) { val r = body(Voice.startable(i.rule)); for (k in r.keys()) b.put(k, r.get(k)); add("/v1/repeats", b.put("ring", true).put("ring_lead_min", lead)); return@forEachIndexed }
            if (i.chase != null) { val w = Chase.waitChanges(i.who, i.what, i.chase, null); for (k in w.keys()) b.put(k, w.get(k)) }
            add("/v1/tasks", b.put("position", pos() + n * 0.001).opt2("due", i.due))
            if (i.start != null) add("/v1/blocks", block(i.id, i.start, i.len, lead).put("id", i.block))
        }
        write(ctx, text, *ops.toTypedArray())
        return Undo(text) { c -> delete(c, "", text, *items.map { "/v1/${if (it.rule != null) "repeats" else "tasks"}/${it.id}" }.toTypedArray()); true }
    }

    fun setPref(ctx: Context, key: String, value: Any) = write(ctx, "Pengaturan", op("PUT", "/v1/prefs/$key", JSONObject().put("value", value)))
    fun pref(ctx: Context, key: String): String? = rows(ctx, "prefs").firstOrNull { it.optString("id") == key }?.optString("value")

    /** Pulihkan satu batch dari Tempat sampah; isinya datang lewat sync. */
    fun restoreBatch(ctx: Context, batch: String, title: String) = write(ctx, title, op("POST", "/v1/trash/$batch/restore"))

    /** Waktu ISO 8601 dengan zona waktu HP, mis. 2026-12-14T13:00:00+07:00. */
    fun iso(ms: Long): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).apply { timeZone = TimeZone.getDefault() }.format(Date(ms))
    fun day(ms: Long = System.currentTimeMillis()): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(ms))
}
