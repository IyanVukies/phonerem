package com.pengingat.jadwal

import android.content.Context
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors

/**
 * Koneksi ke server (api.tegariman.my.id) + salinan lokal datanya.
 * Model "online dulu": setiap perubahan dikirim ke server, lalu disinkron balik.
 * Salinan lokal dipakai untuk tampilan dan untuk menjadwalkan dering tanpa internet.
 */
object Cloud {
    class ApiError(val code: Int, msg: String) : Exception(msg)

    data class Project(val id: String, val name: String, val color: String, val position: Double)
    data class Task(
        val id: String, val projectId: String?, val title: String, val notes: String, val status: String,
        val due: String?, val estimateMin: Int?, val position: Double, val createdAt: Long,
        val priority: Int?,      // Kepentingan: 1 Tinggi, 2 Normal, 3 Rendah (kosong = Normal)
        val complexity: Int?,    // Tingkat kesulitan: 1 Ringan, 2 Sedang, 3 Berat (kosong = belum diklasifikasi)
        val isWork: Boolean = false, // jenis: true = Kerja (alarm menawarkan fokus), false = Pengingat/acara
    )
    data class Subtask(val id: String, val taskId: String, val title: String, val done: Boolean, val position: Double, val createdAt: Long)
    data class Focus(val id: String, val taskId: String?, val startTs: Long, val endTs: Long, val minutes: Int)
    data class Block(
        val id: String, val taskId: String?, val title: String?, val start: String, val end: String,
        val startTs: Long, val endTs: Long, val ring: Boolean, val ringLeadMin: Int,
    )

    private val io = Executors.newSingleThreadExecutor()
    private val lock = Any()

    // ------------------------------------------------------------------ akun

    fun loggedIn(ctx: Context) = Prefs(ctx).token.isNotBlank()

    fun login(ctx: Context, server: String, username: String, password: String) {
        val p = Prefs(ctx)
        p.serverUrl = server.trim().trimEnd('/')
        val device = "Android ${Build.MANUFACTURER} ${Build.MODEL}".take(60)
        val res = request(ctx, "POST", "/v1/auth/login",
            JSONObject().put("username", username.trim()).put("password", password).put("device", device), auth = false) as JSONObject
        p.token = res.getString("token")
        p.username = username.trim()
        clearCache(ctx)
    }

    fun logout(ctx: Context) {
        try { request(ctx, "POST", "/v1/auth/logout") } catch (_: Exception) { }
        Prefs(ctx).token = ""
        clearCache(ctx)
    }

    // ------------------------------------------------------------------ HTTP

    /** Kirim permintaan; hasilnya JSONObject, JSONArray, atau null (204). */
    fun request(ctx: Context, method: String, path: String, body: JSONObject? = null, auth: Boolean = true): Any? {
        val p = Prefs(ctx)
        val url = URL(p.serverUrl.trimEnd('/') + path)
        val con = url.openConnection() as HttpURLConnection
        try {
            con.connectTimeout = 10_000
            con.readTimeout = 15_000
            // HttpURLConnection tidak mendukung PATCH: pakai POST + header override.
            if (method == "PATCH" || method == "DELETE") {
                con.requestMethod = "POST"
                con.setRequestProperty("X-HTTP-Method-Override", method)
            } else con.requestMethod = method
            con.setRequestProperty("Accept", "application/json")
            if (auth) con.setRequestProperty("Authorization", "Bearer ${p.token}")
            if (body != null || con.requestMethod == "POST") {
                con.doOutput = true
                con.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                con.outputStream.use { it.write((body ?: JSONObject()).toString().toByteArray()) }
            }
            val code = con.responseCode
            val text = (if (code >= 400) con.errorStream else con.inputStream)?.bufferedReader()?.use { it.readText() } ?: ""
            if (code == 401 && auth) {
                p.token = ""
                throw ApiError(401, "Sesi berakhir, silakan masuk lagi")
            }
            if (code >= 400) {
                val detail = try { JSONObject(text).opt("detail")?.toString() } catch (_: Exception) { null }
                throw ApiError(code, detail ?: "Server menjawab $code")
            }
            if (text.isBlank()) return null
            return if (text.trimStart().startsWith("[")) JSONArray(text) else JSONObject(text)
        } finally {
            con.disconnect()
        }
    }

    /** Jalankan [work] di background, lalu [done] dengan pesan error (null kalau sukses). */
    fun async(work: () -> Unit, done: (String?) -> Unit) {
        io.execute {
            val err = try { work(); null } catch (e: ApiError) { e.message } catch (e: Exception) {
                "Tidak bisa menghubungi server (${e.javaClass.simpleName})"
            }
            done(err)
        }
    }

    // ------------------------------------------------------------------ cache lokal

    private fun file(ctx: Context) = File(ctx.filesDir, "cloud.json")

    private val TABLES = listOf("projects", "tasks", "subtasks", "blocks", "focus", "hydration", "sleep", "prefs")

    private fun empty() = JSONObject().put("rev", 0).apply { for (t in TABLES) put(t, JSONObject()) }

    private fun load(ctx: Context): JSONObject = synchronized(lock) {
        val f = file(ctx)
        if (!f.exists()) return empty()
        val o = try { JSONObject(f.readText()) } catch (_: Exception) { return empty() }
        // Cache dari versi lama belum punya tabel subtasks: mulai ulang dari rev 0 supaya semuanya terunduh.
        if (TABLES.any { !o.has(it) }) return empty()
        o
    }

    private fun save(ctx: Context, o: JSONObject) = synchronized(lock) {
        val tmp = File(ctx.filesDir, "cloud.json.tmp")
        tmp.writeText(o.toString())
        tmp.renameTo(file(ctx))
    }

    fun clearCache(ctx: Context) = synchronized(lock) { file(ctx).delete() }

    /** Ambil perubahan sejak rev terakhir lalu jadwalkan ulang dering. Panggil di background. */
    fun sync(ctx: Context) {
        if (!loggedIn(ctx)) return
        val cache = load(ctx)
        val res = request(ctx, "GET", "/v1/sync?since=${cache.optLong("rev", 0)}") as JSONObject
        synchronized(lock) {
            val cur = load(ctx)
            for (table in TABLES) {
                val map = cur.getJSONObject(table)
                val rows = res.optJSONArray(table) ?: JSONArray()
                for (i in 0 until rows.length()) {
                    val r = rows.getJSONObject(i)
                    if (r.optBoolean("deleted")) map.remove(r.getString("id")) else map.put(r.getString("id"), r)
                }
            }
            cur.put("rev", res.getLong("rev"))
            cur.put("syncedAt", System.currentTimeMillis())
            save(ctx, cur)
        }
        Scheduler.reschedule(ctx)
    }

    // --- akses mentah untuk Daily Life (Daily.kt): baris tabel & perubahan lokal sebelum terkirim
    fun rows(ctx: Context, table: String): List<JSONObject> {
        val m = load(ctx).optJSONObject(table) ?: return emptyList()
        return m.keys().asSequence().map { m.getJSONObject(it) }.toList()
    }

    fun putLocal(ctx: Context, table: String, row: JSONObject) = synchronized(lock) {
        val cur = load(ctx); cur.getJSONObject(table).put(row.getString("id"), row); save(ctx, cur)
    }

    fun removeLocal(ctx: Context, table: String, id: String) = synchronized(lock) {
        val cur = load(ctx); cur.getJSONObject(table).remove(id); save(ctx, cur)
    }

    fun lastSync(ctx: Context): Long = load(ctx).optLong("syncedAt", 0)
    fun rev(ctx: Context): Long = load(ctx).optLong("rev", 0)

    // ------------------------------------------------------------------ baca

    private fun JSONObject.str(k: String): String? = if (isNull(k)) null else optString(k)

    fun projects(ctx: Context, archived: Boolean = false): List<Project> {
        val m = load(ctx).getJSONObject("projects")
        return m.keys().asSequence().map { m.getJSONObject(it) }.filter { it.optBoolean("archived") == archived }.map {
            Project(it.getString("id"), it.getString("name"), it.optString("color", "#D97757"), it.optDouble("position", 0.0))
        }.sortedWith(compareBy({ it.position }, { it.name })).toList()
    }

    fun archivedIds(ctx: Context): Set<String> = projects(ctx, archived = true).map { it.id }.toSet()

    fun tasks(ctx: Context): List<Task> {
        val m = load(ctx).getJSONObject("tasks")
        return m.keys().asSequence().map { m.getJSONObject(it) }.map {
            Task(
                it.getString("id"), it.str("project_id"), it.getString("title"), it.optString("notes"),
                it.optString("status", "todo"), it.str("due"), if (it.isNull("estimate_min")) null else it.optInt("estimate_min"),
                it.optDouble("position", 0.0), it.optLong("created_at"),
                if (it.isNull("priority")) null else it.optInt("priority").takeIf { p -> p in 1..3 },
                if (it.isNull("complexity")) null else it.optInt("complexity").takeIf { c -> c in 1..3 },
                it.optString("kind") == "work",
            )
        }.sortedWith(compareBy({ it.position }, { it.createdAt })).toList()
    }

    fun subtasks(ctx: Context): List<Subtask> {
        val m = load(ctx).getJSONObject("subtasks")
        return m.keys().asSequence().map { m.getJSONObject(it) }.map {
            Subtask(it.getString("id"), it.getString("task_id"), it.getString("title"), it.optBoolean("done"),
                it.optDouble("position", 0.0), it.optLong("created_at"))
        }.sortedWith(compareBy({ it.position }, { it.createdAt })).toList()
    }

    fun blocks(ctx: Context): List<Block> {
        val m = load(ctx).getJSONObject("blocks")
        return m.keys().asSequence().map { m.getJSONObject(it) }.map {
            Block(
                it.getString("id"), it.str("task_id"), it.str("title"), it.getString("start"), it.getString("end"),
                it.getLong("start_ts"), it.getLong("end_ts"), it.optBoolean("ring", true), it.optInt("ring_lead_min", 10),
            )
        }.sortedBy { it.startTs }.toList()
    }

    fun focus(ctx: Context): List<Focus> {
        val m = load(ctx).getJSONObject("focus")
        return m.keys().asSequence().map { m.getJSONObject(it) }.map {
            Focus(it.getString("id"), it.str("task_id"), it.optLong("start_ts"), it.optLong("end_ts"), it.optInt("minutes"))
        }.toList()
    }

    /** Jumlah 🍅 dan total menit fokus per task (catatan yang belum terkirim ikut dihitung). */
    fun focusStats(ctx: Context): Map<String?, Pair<Int, Int>> {
        val all = focus(ctx).associateBy { it.id }.toMutableMap()
        for (f in Pomodoro.pending(ctx)) all.putIfAbsent(f.id, f)
        return all.values.groupBy { it.taskId }.mapValues { (_, l) -> l.size to l.sumOf { it.minutes } }
    }

    /** 🍅 yang selesai sejak [sinceMs] (semua task). */
    fun focusSince(ctx: Context, sinceMs: Long): Pair<Int, Int> {
        val all = focus(ctx).associateBy { it.id }.toMutableMap()
        for (f in Pomodoro.pending(ctx)) all.putIfAbsent(f.id, f)
        val l = all.values.filter { it.endTs * 1000 >= sinceMs }
        return l.size to l.sumOf { it.minutes }
    }

    // ------------------------------------------------------------------ tulis (lalu sinkron)

    /** Kirim satu catatan 🍅 (aman dikirim ulang: server memakai id yang sama). */
    fun postFocus(ctx: Context, f: Focus) {
        val body = JSONObject().put("id", f.id).put("start_ts", f.startTs).put("end_ts", f.endTs).put("minutes", f.minutes)
        body.put("task_id", f.taskId ?: JSONObject.NULL)
        request(ctx, "POST", "/v1/focus", body)
    }

    fun createProject(ctx: Context, name: String, color: String) {
        request(ctx, "POST", "/v1/projects", JSONObject().put("name", name).put("color", color).put("position", System.currentTimeMillis() / 1000.0))
        sync(ctx)
    }

    fun updateProject(ctx: Context, id: String, changes: JSONObject) {
        request(ctx, "PATCH", "/v1/projects/$id", changes)
        sync(ctx)
    }

    /** [withTasks] false: task pindah ke "Tanpa project"; true: task, jadwal, dan catatan fokusnya ikut terhapus. */
    fun deleteProject(ctx: Context, id: String, withTasks: Boolean) {
        request(ctx, "DELETE", "/v1/projects/$id?tasks=${if (withTasks) "delete" else "keep"}")
        sync(ctx)
    }

    /** Geser sesi yang sudah lewat. Pengingat: sesinya dipindah (deadline ikut mundur). Kerja: sesi baru, yang lama jadi riwayat. */
    fun moveStale(ctx: Context, t: Task, b: Block, startMs: Long) {
        val end = startMs + (b.endTs - b.startTs) * 1000
        val body = JSONObject().put("start", iso(startMs)).put("end", iso(end))
        if (t.isWork) {
            request(ctx, "POST", "/v1/blocks", body.put("task_id", t.id).put("ring", b.ring).put("ring_lead_min", b.ringLeadMin))
        } else {
            request(ctx, "PATCH", "/v1/blocks/${b.id}", body)
            val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(startMs))
            if (t.due != null && t.due < day) request(ctx, "PATCH", "/v1/tasks/${t.id}", JSONObject().put("due", day))
        }
        sync(ctx)
    }

    fun createTask(ctx: Context, title: String, projectId: String?) {
        val body = JSONObject().put("title", title).put("position", System.currentTimeMillis() / 1000.0)
        if (projectId != null) body.put("project_id", projectId)
        request(ctx, "POST", "/v1/tasks", body)
        sync(ctx)
    }

    fun updateTask(ctx: Context, id: String, changes: JSONObject) {
        request(ctx, "PATCH", "/v1/tasks/$id", changes)
        sync(ctx)
    }

    fun deleteTask(ctx: Context, id: String) {
        request(ctx, "DELETE", "/v1/tasks/$id")
        sync(ctx)
    }

    fun createSubtask(ctx: Context, taskId: String, title: String) {
        request(ctx, "POST", "/v1/tasks/$taskId/subtasks", JSONObject().put("title", title).put("position", System.currentTimeMillis() / 1000.0))
        sync(ctx)
    }

    fun setSubtaskDone(ctx: Context, id: String, done: Boolean) {
        request(ctx, "PATCH", "/v1/subtasks/$id", JSONObject().put("done", done))
        sync(ctx)
    }

    fun deleteSubtask(ctx: Context, id: String) {
        request(ctx, "DELETE", "/v1/subtasks/$id")
        sync(ctx)
    }

    fun createBlock(ctx: Context, taskId: String, startMs: Long, durationMin: Int, leadMin: Int) {
        val body = JSONObject().put("task_id", taskId).put("start", iso(startMs)).put("end", iso(startMs + durationMin * 60_000L))
            .put("ring", true).put("ring_lead_min", leadMin)
        request(ctx, "POST", "/v1/blocks", body)
        sync(ctx)
    }

    fun deleteBlock(ctx: Context, id: String) {
        request(ctx, "DELETE", "/v1/blocks/$id")
        sync(ctx)
    }

    /** Waktu ISO 8601 dengan zona waktu HP, mis. 2026-12-14T13:00:00+07:00. */
    fun iso(ms: Long): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).apply {
        timeZone = TimeZone.getDefault()
    }.format(Date(ms))
}
