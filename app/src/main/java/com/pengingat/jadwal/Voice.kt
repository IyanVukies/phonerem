package com.pengingat.jadwal

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.SpeechRecognizer
import com.pengingat.jadwal.LocalDb.Companion.objs
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.concurrent.CopyOnWriteArraySet

/** Catat dengan suara: draf teks, usulan dari server, dan peringatannya. Tidak ada yang tersimpan sebagai task sebelum disetujui. Kontrak: docs/suara.md. */
object Voice {
    const val MAX = 12_000
    private const val WAIT_MS = 75_000L

    /** Satu usulan. [id] dan [block] sudah tetap sejak disusun, jadi menyimpan dua kali tidak membuat dobel. */
    data class Item(
        val id: String, val block: String, val title: String, val notes: String = "", val loop: String? = null, val plan: String? = null, val work: Boolean = false, val priority: Int = 2,
        val min: Int? = null, val due: String? = null, val start: Long? = null, val rule: Repeat.Rule? = null, val who: String = "", val what: String = "", val chase: String? = null,
        val unsure: Set<String> = emptySet(), val quote: String = "", val on: Boolean = true, val gone: Boolean = false,
    ) {
        val use get() = on && !gone
        val len get() = min ?: 60
    }
    data class Draft(val text: String = "", val items: List<Item> = emptyList(), val review: Boolean = false, val note: String = "", /** Teks yang disusun jadi [items]. */ val from: String = "") {
        val live get() = items.filter { !it.gone }
        /** Teks yang ditambahkan sesudah disusun, jadi belum ada usulannya. */
        val rest get() = text.trimStart().let { if (from.isNotEmpty() && it.startsWith(from)) it.drop(from.length).trim() else "" }
    }

    fun join(a: String, b: String) = if (a.isBlank()) b.trim() else if (b.isBlank()) a else if (a.last().isWhitespace()) a + b.trim() else "$a ${b.trim()}"

    // ------------------------------------------------------------------ draf di HP

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("voice", Context.MODE_PRIVATE)
    fun load(ctx: Context): Draft = try {
        val o = JSONObject(sp(ctx).getString("draft", null) ?: "{}")
        Draft(o.optString("text"), o.optJSONArray("items")?.objs().orEmpty().mapNotNull { try { read(it) } catch (_: Exception) { null } }, o.optBoolean("review"), o.optString("note"), o.optString("from"))
    } catch (_: Exception) { Draft() }
    fun save(ctx: Context, d: Draft) = sp(ctx).edit().putString("draft", JSONObject().put("text", d.text).put("items", JSONArray(d.items.map { write(it) })).put("review", d.review).put("note", d.note).put("from", d.from).toString()).apply()
    fun clear(ctx: Context) { cancel(); error = null; sp(ctx).edit().clear().apply() }

    /** Usulannya sudah jadi task: buang drafnya, kecuali teks yang belum disusun. */
    fun done(ctx: Context, d: Draft): Draft { clear(ctx); return Draft(d.rest).also { if (it.text.isNotEmpty()) save(ctx, it) } }

    private fun write(i: Item) = JSONObject().put("id", i.id).put("block", i.block).put("title", i.title).put("notes", i.notes).put("loop", i.loop).put("plan", i.plan).put("work", i.work).put("priority", i.priority)
        .put("min", i.min).put("due", i.due).put("start", i.start).put("rule", i.rule?.let { Cloud.body(it) }).put("who", i.who).put("what", i.what).put("chase", i.chase)
        .put("unsure", JSONArray(i.unsure)).put("quote", i.quote).put("on", i.on).put("gone", i.gone)
    private fun read(o: JSONObject) = Item(o.getString("id"), o.getString("block"), o.getString("title"), o.optString("notes"), str(o, "loop"), str(o, "plan"), o.optBoolean("work"), o.optInt("priority", 2),
        int(o, "min"), str(o, "due"), if (o.isNull("start")) null else o.getLong("start"), o.optJSONObject("rule")?.let { Repeat.rule(it) }, o.optString("who"), o.optString("what"), str(o, "chase"),
        words(o.optJSONArray("unsure")), o.optString("quote"), o.optBoolean("on", true), o.optBoolean("gone"))

    // ------------------------------------------------------------------ jawaban server → usulan; isinya tidak dipercaya begitu saja

    private fun str(o: JSONObject?, k: String): String? = (o?.opt(k) as? String)?.trim()?.ifEmpty { null }
    private fun int(o: JSONObject, k: String): Int? = when (val v = o.opt(k)) { is Number -> v.toInt(); is String -> v.trim().toIntOrNull(); else -> null }
    private fun words(a: JSONArray?): Set<String> = (0 until (a?.length() ?: 0)).mapNotNull { a!!.opt(it) as? String }.toSet()
    private fun date(s: String?): String? = try { LocalDate.parse(s!!.take(10)).takeIf { it.year in 2000..2199 }?.toString() } catch (_: Exception) { null }
    private val CLOCK = Regex("([01]\\d|2[0-3]):[0-5]\\d")

    private fun rule(o: JSONObject, today: String): Repeat.Rule? {
        val freq = str(o, "freq")?.takeIf { it in setOf("day", "week", "month") } ?: return null
        val start = date(str(o, "start_date")) ?: today; val a = o.optJSONArray("days")
        val days = (0 until (a?.length() ?: 0)).mapNotNull { (a!!.opt(it) as? Number)?.toInt() }.filter { it in 0..6 }.toSet()
        return Repeat.Rule(freq, (int(o, "every") ?: 1).coerceIn(1, 12), if (freq == "week") days.ifEmpty { setOf(Plan.dow(start)) } else emptySet(),
            if (freq == "month") int(o, "month_day")?.takeIf { it in 1..31 } ?: start.takeLast(2).toInt() else null, str(o, "time")?.takeIf { CLOCK.matches(it) }, start, date(str(o, "until")))
    }

    /** Kolom yang hilang atau tidak masuk akal dikosongkan dan ditandai "Cek". */
    fun item(o: JSONObject, today: String = Repeat.today()): Item {
        val bad = words(o.optJSONArray("unsure")).toMutableSet(); val quote = str(o, "quote").orEmpty().take(500)
        fun <T> need(k: String, col: String, v: T?): T? { if (v == null && !o.isNull(k)) bad += col; return v }
        val title = str(o, "title") ?: quote.take(60).ifEmpty { "Tanpa judul" }.also { bad += "title" }
        val rule = need("repeat", "repeat", o.optJSONObject("repeat")?.let { rule(it, today) })
        val start = if (rule != null) null else need("start", "start", try { LocalDateTime.parse(str(o, "start")!!.take(16)).takeIf { it.year in 2000..2199 }?.let { Repeat.atMs(it.toLocalDate().toString(), it.toLocalTime().toString()) } } catch (_: Exception) { null })
        val w = o.optJSONObject("waiting"); val who = str(w, "for").orEmpty().take(200); val what = str(w, "what").orEmpty().take(1000)
        var notes = str(o, "notes").orEmpty(); var chase: String? = null
        // aturan berulang tidak punya kolom menunggu: jangan sampai hilang diam-diam
        if (w != null && rule != null) notes = listOf(notes, "Menunggu " + listOf(who, what).filter { it.isNotEmpty() }.joinToString(": ")).filter { it.isNotBlank() }.joinToString("\n")
        else if (w != null) chase = date(str(w, "chase")) ?: Plan.addWorkdays(today, Plan.CHASE_WORKDAYS).also { bad += "waiting" }
        return Item(Cloud.newId(), Cloud.newId(), title.take(300), notes.take(10_000), str(o, "project_id"), str(o, "plan_id"), str(o, "kind") == "work", need("priority", "priority", int(o, "priority")?.takeIf { it in 1..3 }) ?: 2,
            need("estimate_min", "estimate", int(o, "estimate_min")?.takeIf { it in 1..1440 }), if (rule != null) null else need("due", "due", date(str(o, "due"))), start, rule, if (chase != null) who else "", if (chase != null) what else "", chase, bad, quote)
    }

    /** Loop/Project yang dihapus, diarsipkan, atau selesai dilepas; Project menentukan Loop. */
    fun valid(ctx: Context, l: List<Item>): List<Item> {
        val loops = Cloud.projects(ctx).map { it.id }.toSet(); val plans = Cloud.plans(ctx).filter { it.doneAt == null && (it.loopId == null || it.loopId in loops) }.associateBy { it.id }
        return l.map { i ->
            val p = plans[i.plan]; val loop = (p?.loopId ?: i.loop)?.takeIf { it in loops }
            val lost = i.plan != null && p == null || i.loop != null && loop == null
            if (!lost && loop == i.loop) i else i.copy(loop = loop, plan = p?.id, unsure = if (lost) i.unsure + "loop" else i.unsure)
        }
    }

    // ------------------------------------------------------------------ menyusun: satu per satu, tidak lewat antrean tulis, tetap jalan walau layarnya diputar

    private class Job { @Volatile var con: HttpURLConnection? = null }
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var job: Job? = null
    val busy get() = job != null
    /** Kegagalan terakhir, siap tampil. */
    var error: String? = null
    val listeners = CopyOnWriteArraySet<() -> Unit>()
    const val OLD = "Server perlu di-update supaya bisa menyusun task dari teks."
    const val LOGIN = "Masuk ke server dulu di layar utama. Teksnya tetap bisa ditulis di sini."

    fun parse(ctx: Context, text: String) {
        if (busy) return
        val app = ctx.applicationContext; error = when { !Cloud.loggedIn(app) -> LOGIN; text.length > MAX -> "Teksnya terlalu panjang, paling banyak 12.000 huruf. Sekarang ${"%,d".format(java.util.Locale.GERMANY, text.length)}."; else -> null }
        if (error != null) return tell()
        val j = Job(); job = j; tell()
        fun end(work: () -> Unit) { if (job === j) { job = null; work(); tell() } }
        main.postDelayed({ end { error = LATE; drop(j) } }, WAIT_MS)
        Thread {
            val r = runCatching {
                val o = Cloud.request(app, "POST", "/v1/voice/parse", JSONObject().put("text", text), readMs = WAIT_MS.toInt()) { j.con = it; if (job !== j) throw java.io.IOException("batal") } as JSONObject
                val a = o.getJSONArray("items"); val note = str(o, "note").orEmpty()
                valid(app, (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { item(it) }) to note
            }
            main.post { end { r.fold({ (l, note) -> save(app, load(app).copy(items = l, review = l.isNotEmpty(), from = text, note = if (l.isEmpty() && !note.startsWith("Tidak ada pekerjaan")) "Tidak ada pekerjaan yang ketemu di teks ini. $note".trim() else note)) }) { error = explain(app, it) } } }
        }.start()
    }
    private const val LATE = "AI belum menjawab. Teksnya aman, coba lagi sebentar lagi."
    private fun explain(ctx: Context, e: Throwable) = when {
        e is Cloud.ApiError && e.code == 404 -> OLD
        e is Cloud.ApiError -> e.message
        e is java.net.SocketTimeoutException -> LATE
        e is java.io.IOException -> if (Cloud.online(ctx)) "Tidak bisa menghubungi server. Teksnya aman, coba lagi." else "Tanpa internet. Teksnya aman, susun lagi saat tersambung."
        else -> "Jawaban server tidak terbaca. Teksnya aman, coba lagi."
    }
    fun cancel() { val j = job ?: return; job = null; drop(j); tell() }
    private fun drop(j: Job) { Thread { try { j.con?.disconnect() } catch (_: Exception) { } }.start() }
    private fun tell() { if (Looper.myLooper() == Looper.getMainLooper()) for (l in listeners) l() else main.post { for (l in listeners) l() } }

    /** Server siap menyusun? [done] di main thread: null = siap (atau belum bisa ditanya), selain itu penjelasannya. */
    fun status(ctx: Context, done: (String?) -> Unit) {
        val app = ctx.applicationContext
        if (!Cloud.loggedIn(app)) return done(LOGIN)
        Thread {
            val m = try { if ((Cloud.request(app, "GET", "/v1/voice/status") as JSONObject).optBoolean("ready", true)) null else "AI belum dipasang di server, jadi teksnya belum bisa disusun. Menulis dan merekam tetap bisa." }
                catch (e: Cloud.ApiError) { if (e.code == 404) OLD else null } catch (_: Exception) { null }
            main.post { done(m) }
        }.start()
    }

    /** Diganti tiruan di tes; null = HP ini tidak punya pengenal suara. */
    var speech: (Context) -> Speech? = { c -> if (SpeechRecognizer.isRecognitionAvailable(c)) AndroidSpeech(c.applicationContext) else null }

    // ------------------------------------------------------------------ peringatan, dengan aturan yang sama dengan jadwal biasa

    class Warn(val lines: List<String>, val move: Long?)

    /** Jam hari ini sudah lewat: mulai besok, sama dengan [makeRepeat]. Kecuali berakhir hari ini: mulai sesudah berakhir ditolak server. */
    fun startable(r: Repeat.Rule, now: Long = System.currentTimeMillis()) = if (r.time != null && r.start == Repeat.today(now) && r.until != r.start && Repeat.atMs(r.start, r.time) <= now) r.copy(start = Plan.addDays(r.start, 1)) else r

    private fun sessions(i: Item, now: Long): List<Cloud.Block> {
        val today = Repeat.today(now)
        val at = i.rule?.let { r0 -> startable(r0, now).let { r -> r.time?.let { t -> Repeat.dates(r, today, Plan.addDays(today, Repeat.AHEAD)).map { Repeat.atMs(it, t) } } } } ?: listOfNotNull(i.start)
        return at.map { Cloud.Block(i.block, i.id, i.title, "", "", it / 1000, it / 1000 + i.len * 60L, true, 0) }.filter { it.endTs * 1000 > now }
    }

    fun warn(ctx: Context, items: List<Item>, now: Long = System.currentTimeMillis()): Map<String, Warn> {
        val tasks = Cloud.tasks(ctx).associateBy { it.id }; val have = Cloud.blocks(ctx).filter { it.endTs * 1000 > now && tasks[it.taskId]?.status != "done" }
        val today = Repeat.today(now); val mine = items.filter { it.use }.associate { it.id to sessions(it, now) }; val before = mutableListOf<Cloud.Block>()
        return items.filter { it.use }.associate { i ->
            val out = mutableListOf<String>(); val s = mine.getValue(i.id); var move: Long? = null
            if (i.start != null && i.start <= now) out += "Waktunya sudah lewat, jadi tidak berdering."
            if (i.due != null && i.due < today) out += "Deadline-nya sudah lewat."
            if (i.rule != null && Repeat.dates(startable(i.rule, now), today, Plan.addDays(maxOf(today, i.rule.start), 400)).isEmpty()) out += "Tidak ada tanggal yang cocok, jadi tidak akan muncul."
            val others = have + mine.filterKeys { it != i.id }.values.flatten()
            s.firstNotNullOfOrNull { b -> others.filter { it.startTs < b.endTs && b.startTs < it.endTs }.maxByOrNull { minOf(it.endTs, b.endTs) - maxOf(it.startTs, b.startTs) }?.let { b to it } }?.let { (b, o) ->
                out += "Bentrok dengan “${tasks[o.taskId]?.title ?: o.title ?: "Blok waktu"}”, ${hours(((minOf(o.endTs, b.endTs) - maxOf(o.startTs, b.startTs)) / 60).toInt().coerceAtLeast(1))}" + if (i.rule != null) " di ${prettyDay(Cloud.day(b.startTs * 1000))}." else "."
            }
            if (i.chase == null) s.firstOrNull()?.let { b -> Plans.over(ctx, b.startTs * 1000, i.len, extra = before)?.let { x ->
                val d = Cloud.day(b.startTs * 1000); val total = loadText(x.total, x.cap)
                out += if (x.load > 0) "${prettyDay(d)} sudah ${hours(x.load)}. Dengan ini jadi $total." else "${prettyDay(d)} jadi $total."
                if (i.rule == null && x.move != null) move = i.start!! - atMs(d, 0) + atMs(x.move, 0)
            } }
            if (i.chase == null) before += s
            i.id to Warn(out, move)
        }
    }
}
