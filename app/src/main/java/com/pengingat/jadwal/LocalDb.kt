package com.pengingat.jadwal

import org.json.JSONArray
import org.json.JSONObject
import java.time.OffsetDateTime

/**
 * Salinan data server di memori + tiruan efek samping server untuk tiap operasi tulis.
 * Baris tidak pernah diubah di tempat (selalu diganti salinan baru), jadi aman dibaca thread lain.
 * [apply] harus deterministik dan boleh diulang: tampilan = data server terakhir + semua operasi yang belum terkirim.
 */
class LocalDb(var rev: Long = 0, var syncedAt: Long = 0, var api: Int = 0, var epoch: String = "") {
    companion object {
        val TABLES = listOf("projects", "tasks", "subtasks", "blocks", "focus", "hydration", "sleep", "prefs", "plans", "milestones", "notes", "repeats")
        private val NEW = setOf("plans", "milestones", "notes")
        private val FREE = setOf("status", "position", "waiting_for", "waiting_what", "waiting_since", "chase", "chase_count") // tidak membuat pengulangan jadi "diubah sendiri"
        private val COPY = listOf("title", "notes", "project_id", "plan_id", "priority", "complexity", "kind") // isi pengulangan mengikuti aturannya
        private val WAITING = listOf("waiting_for", "waiting_what", "waiting_since", "chase")
        private val OCC = Regex("r[tb]-(.+)-(\\d{4})(\\d\\d)(\\d\\d)")
        val N: Any = JSONObject.NULL

        fun fromJson(o: JSONObject): LocalDb {
            // Cache dari versi lama belum punya tabel baru: pakai dulu isinya, tapi unduh ulang semuanya dari rev 0.
            val db = LocalDb(if (TABLES.any { !o.has(it) }) 0 else o.optLong("rev"), o.optLong("syncedAt"), o.optInt("api"), o.optString("epoch"))
            for (t in TABLES) o.optJSONObject(t)?.let { m -> for (k in m.keys()) db.t.getValue(t)[k] = m.getJSONObject(k) }
            o.optJSONObject("hidden")?.let { m -> for (k in m.keys()) db.hidden[k] = m.getJSONObject(k) }
            return db
        }

        fun ts(iso: String): Long = OffsetDateTime.parse(iso).toEpochSecond()
        fun copy(o: JSONObject) = JSONObject().also { n -> for (k in o.keys()) n.put(k, o.get(k)) }
        fun JSONObject.s(k: String): String? = if (isNull(k)) null else optString(k)
        fun JSONArray.objs(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }
    }

    val t: Map<String, MutableMap<String, JSONObject>> = TABLES.associateWith { LinkedHashMap() }
    /** Pengulangan yang disembunyikan aturannya (dijeda, tidak cocok lagi): id task → task + sesinya. Kembali persis seperti semula kalau aturannya cocok lagi, juga saat offline. */
    private val hidden = LinkedHashMap<String, JSONObject>()
    /** Kalau diisi: baris sebelum diubah, kunci "tabel/id" (null = belum ada). Dipakai untuk Urungkan. */
    var before: MutableMap<Pair<String, String>, JSONObject?>? = null

    fun clone() = LocalDb(rev, syncedAt, api, epoch).also { n -> for ((k, m) in t) n.t.getValue(k).putAll(m); n.hidden.putAll(hidden) }
    fun toJson() = JSONObject().put("rev", rev).put("syncedAt", syncedAt).put("api", api).put("epoch", epoch).also { o ->
        for ((k, m) in t) o.put(k, JSONObject().also { j -> for ((id, r) in m) j.put(id, r) })
        o.put("hidden", JSONObject().also { j -> for ((id, r) in hidden) j.put(id, r) })
    }

    fun rows(table: String): Collection<JSONObject> = t.getValue(table).values
    fun get(table: String, id: String?): JSONObject? = id?.let { t.getValue(table)[it] }
    fun put(table: String, row: JSONObject) {
        val id = row.getString("id")
        before?.let { if (table to id !in it) it[table to id] = t.getValue(table)[id] }
        t.getValue(table)[id] = row
    }
    fun remove(table: String, id: String) {
        val old = t.getValue(table).remove(id) ?: return
        before?.let { if (table to id !in it) it[table to id] = old }
    }
    private fun set(table: String, id: String, vararg kv: Pair<String, Any?>) {
        val row = copy(get(table, id) ?: return)
        for ((k, v) in kv) row.put(k, v ?: N)
        put(table, row)
    }
    private fun ids(table: String, col: String, v: String) = rows(table).filter { it.s(col) == v }.map { it.getString("id") }

    /** Pengulangan tiruan (dibuat [apply]) yang belum dipastikan server: belum punya rev. */
    private fun guess(table: String, r: JSONObject) = r.optLong("rev") == 0L && (r.s("repeat_id") != null || r.getString("id").startsWith(if (table == "tasks") "rt-" else "rb-") || r.has("guess"))

    /** Gabungkan balasan /v1/sync. [full]: balasan berisi semua data (since = 0), jadi baris lama yang tidak ada di situ dibuang. */
    fun merge(res: JSONObject, full: Boolean, now: Long) {
        if (full) hidden.clear() else for (r in res.optJSONArray("tasks")?.objs().orEmpty()) if (!r.optBoolean("deleted")) hidden.remove(r.getString("id")) else if (r.s("del_batch").orEmpty().startsWith("~rule")) stash(r.getString("id"))
        Repeat.today(now).let { d -> hidden.values.removeAll { it.getJSONObject("task").s("repeat_date").orEmpty() < d } }
        for (table in TABLES) {
            val rows = res.optJSONArray(table)
            if (full) t.getValue(table).clear() else if (table == "tasks" || table == "blocks") t.getValue(table).values.removeAll { guess(table, it) } // yang benar ada di balasan ini
            for (r in rows?.objs().orEmpty()) if (r.optBoolean("deleted")) t.getValue(table).remove(r.getString("id")) else t.getValue(table)[r.getString("id")] = r
        }
        rev = res.getLong("rev"); syncedAt = now; res.s("epoch")?.let { epoch = it }
        api = if (res.has("repeats")) 10 else if (NEW.all { res.has(it) }) 9 else 8
    }

    // ------------------------------------------------------------------ tiruan server

    private val dropped = mutableListOf<JSONObject>()
    fun apply(op: JSONObject) {
        val now = op.optLong("t")
        val path = op.getString("p"); val b = op.optJSONObject("b") ?: JSONObject()
        val seg = path.substringBefore('?').removePrefix("/v1/").split("/")
        val q = path.substringAfter('?', "").split("&").mapNotNull { x -> x.split("=", limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
        val id = seg.getOrNull(1).orEmpty(); val sub = seg.getOrNull(2)
        dropped.clear()
        if (op.getString("m") != "POST" && (seg[0] == "tasks" || seg[0] == "blocks")) recover(id, now) else if (seg[0] == "blocks") b.s("task_id")?.let { recover(it, now) }
        when (op.getString("m") + " " + seg[0] + if (sub != null) "/$sub" else "") {
            "POST projects" -> add("projects", b, now, "color" to "#D97757", "position" to 0, "archived" to false)
            "PATCH projects" -> patch("projects", id, b)
            "DELETE projects" -> {
                if (q["tasks"] == "delete") ids("tasks", "project_id", id).forEach { delTask(it) } else ids("tasks", "project_id", id).forEach { set("tasks", it, "project_id" to null) }
                for (r in ids("repeats", "project_id", id)) if (q["tasks"] == "delete") delRepeat(r) else set("repeats", r, "project_id" to null)
                for (p in ids("plans", "loop_id", id)) if (q["tasks"] == "delete") delPlan(p, true) else set("plans", p, "loop_id" to null)
                remove("projects", id)
            }
            "POST tasks" -> addTask(b, now)
            "PATCH tasks" -> patchTask(id, b, now)
            "DELETE tasks" -> delTask(id)
            "POST repeats" -> addRepeat(b, now)
            "PATCH repeats" -> get("repeats", id)?.let { old -> patch("repeats", id, ruleRow(b, old)); refit(id, old, now) }
            "DELETE repeats" -> delRepeat(id)
            "POST tasks/subtasks" -> add("subtasks", copy(b).put("task_id", id), now, "done" to false, "position" to 0)
            "PATCH subtasks" -> patch("subtasks", id, b)
            "DELETE subtasks", "DELETE blocks", "DELETE hydration", "DELETE sleep", "DELETE notes" -> remove(seg[0], id)
            "POST blocks" -> addBlocks(if (id == "bulk") b.getJSONArray("blocks").objs() else listOf(b), now)
            "PATCH blocks" -> {
                val old = get("blocks", id) ?: return
                patch("blocks", id, times(copy(b)))
                val n = get("blocks", id)!!
                if (b.keys().asSequence().map { if (it == "start" || it == "end") it + "_ts" else it }.any { norm(n.opt(it)) != norm(old.opt(it)) }) own(n.s("task_id"))
                if (len(n) != len(old)) syncEstimate(listOf(n))
            }
            "POST focus" -> add("focus", b, now, "task_id" to null)
            "POST hydration" -> add("hydration", b, now, "sips" to 1)
            "POST sleep" -> if (id == "start") {
                if (rows("sleep").none { it.isNull("wake_ts") }) sleep(b.getString("id"), b.getLong("ts"), null, "button", now)
            } else if (sub == null && id.isEmpty()) sleep(b.getString("id"), b.getLong("sleep_ts"), b.getLong("wake_ts"), "manual", now)
            "POST sleep/wake" -> if (get("sleep", id)?.isNull("wake_ts") == true) set("sleep", id, "wake_ts" to b.getLong("ts"))
            "PATCH sleep" -> patch("sleep", id, b)
            "PUT prefs" -> put("prefs", JSONObject().put("id", id).put("value", b.get("value").toString()))
            "POST plans" -> addPlan(b, now)
            "PATCH plans" -> {
                val old = get("plans", id) ?: return
                patch("plans", id, done(b, now))
                if (b.has("loop_id") && b.s("loop_id") != old.s("loop_id")) for (x in listOf("tasks", "repeats")) ids(x, "plan_id", id).forEach { set(x, it, "project_id" to b.s("loop_id")) }
            }
            "DELETE plans" -> delPlan(id, q["tasks"] == "delete")
            "POST plans/milestones" -> addMilestone(id, b, now)
            "PATCH milestones" -> patch("milestones", id, done(b, now))
            "DELETE milestones" -> { ids("tasks", "milestone_id", id).forEach { set("tasks", it, "milestone_id" to null) }; remove("milestones", id) }
            "POST plans/notes" -> add("notes", copy(b).put("plan_id", id), now, "kind" to "note", "reason" to "", "url" to null, "superseded_by" to null)
            "PATCH notes" -> patch("notes", id, b)
            "POST trash/restore" -> {
                // Baris yang tadi dihapus dari HP ini dikembalikan langsung; sisanya datang lewat sync.
                for (r in op.optJSONArray("rows")?.objs().orEmpty()) r.getJSONObject("row").let { if (get(r.getString("table"), it.getString("id")) == null) put(r.getString("table"), it) }
                for (r in op.optJSONArray("rows")?.objs().orEmpty()) r.getJSONObject("row").let { if (r.getString("table") == "tasks") skip(it, false) else if (r.getString("table") == "repeats") refit(it.getString("id"), it, now) }
                for (l in op.optJSONArray("links")?.objs().orEmpty()) {
                    val row = get(l.getString("table"), l.getString("id")) ?: continue
                    if (row.isNull(l.getString("col"))) set(l.getString("table"), l.getString("id"), l.getString("col") to l.get("val"))
                }
            }
        }
        for (t in dropped.toList()) skip(t, true) // aturannya masih jalan: tanggal itu dilewati
    }

    private fun add(table: String, b: JSONObject, now: Long, vararg def: Pair<String, Any?>) {
        if (get(table, b.getString("id")) != null) return // sudah ada di server: jangan ditimpa
        val row = JSONObject().put("created_at", now).put("updated_at", now)
        for ((k, v) in def) row.put(k, v ?: N)
        for (k in b.keys()) row.put(k, b.get(k))
        put(table, row)
    }

    private fun patch(table: String, id: String, b: JSONObject) {
        val row = copy(get(table, id) ?: return)
        for (k in b.keys()) if (k != "done" || table == "subtasks") row.put(k, b.get(k))
        put(table, row)
    }

    /** `done: bool` di plan & milestone mengatur done_at. */
    private fun done(b: JSONObject, now: Long) = if (!b.has("done")) b else copy(b).put("done_at", if (b.optBoolean("done")) now else N)

    /** Milestone menentukan plan, plan menentukan Loop. */
    private fun links(b: JSONObject): JSONObject {
        val n = copy(b)
        get("milestones", n.s("milestone_id"))?.let { n.put("plan_id", it.s("plan_id") ?: N) }
        get("plans", n.s("plan_id"))?.let { n.put("project_id", it.opt("loop_id") ?: N) }
        return n
    }

    private fun addTask(b: JSONObject, now: Long) {
        add("tasks", links(b), now, "project_id" to null, "notes" to "", "status" to "todo", "due" to null, "estimate_min" to 60, "priority" to 2,
            "complexity" to null, "kind" to "reminder", "position" to 0, "done_at" to null, "plan_id" to null, "milestone_id" to null,
            "waiting_for" to null, "waiting_what" to null, "waiting_since" to null, "chase" to null, "chase_count" to 0,
            "repeat_id" to null, "repeat_date" to null, "repeat_own" to false, "missed" to false)
    }

    private fun patchTask(id: String, b0: JSONObject, now: Long) {
        val old = get("tasks", id) ?: return
        val b = links(b0)
        if (b0.has("plan_id") && b0.isNull("milestone_id")) {
            if (b0.s("plan_id") != old.s("plan_id")) b.put("milestone_id", N)
        } else if (b0.has("project_id") && !b0.has("plan_id") && b0.isNull("milestone_id")) {
            // pindah Loop: lepas dari project yang ada di Loop lain
            if (get("plans", old.s("plan_id"))?.let { it.s("loop_id") != b0.s("project_id") } == true) b.put("plan_id", N).put("milestone_id", N)
        }
        if (b.has("status") && b.getString("status") != old.optString("status", "todo")) b.put("done_at", if (b.getString("status") == "done") now else N)
        if ((b.s("status") ?: old.s("status")) == "done") { for (k in WAITING) b.put(k, N); b.put("chase_count", 0) } // selesai tidak menunggu siapa pun
        else if (b.has("chase") && b.isNull("chase") && old.s("chase") != null) {
            for (k in WAITING) if (!b.has(k)) b.put(k, N)
            if (!b.has("chase_count")) b.put("chase_count", 0)
        }
        patch("tasks", id, b)
        if (b0.keys().asSequence().any { it !in FREE && norm(b0.opt(it)) != norm(old.opt(it)) }) own(id)
        // durasi baru: sesi yang belum selesai ikut panjang/pendek
        val est = if (b.isNull("estimate_min")) 0 else b.getInt("estimate_min")
        if (est > 0) for (x in ids("blocks", "task_id", id)) {
            val bl = get("blocks", x)!!
            if (bl.getLong("end_ts") > now / 1000 && len(bl) != est * 60L) {
                val end = bl.getLong("start_ts") + est * 60L
                set("blocks", x, "end_ts" to end, "end" to Cloud.iso(end * 1000))
            }
        }
    }

    private fun len(b: JSONObject) = b.getLong("end_ts") - b.getLong("start_ts")
    private fun times(b: JSONObject): JSONObject {
        for (k in listOf("start", "end")) if (!b.isNull(k)) b.put("${k}_ts", ts(b.getString(k)))
        return b
    }
    /** Sesi dibuat/diubah panjangnya: durasi task ikut (sesi terpanjang kalau beberapa sekaligus). */
    private fun syncEstimate(l: List<JSONObject>) = l.groupBy { it.s("task_id") }.forEach { (id, bs) ->
        if (id != null) set("tasks", id, "estimate_min" to maxOf(1, bs.maxOf { Math.round(len(it) / 60.0).toInt() }))
    }
    private fun addBlocks(l: List<JSONObject>, now: Long) {
        val new = l.filter { get("blocks", it.getString("id")) == null }
        for (b in new) add("blocks", times(copy(b)), now, "task_id" to null, "title" to null, "ring" to true, "ring_lead_min" to 10)
        syncEstimate(new.map { get("blocks", it.getString("id"))!! })
    }

    private fun delRepeat(id: String) { for (x in ids("tasks", "repeat_id", id)) if (get("tasks", x)!!.s("status") != "done") delTask(x); remove("repeats", id) }
    private fun delTask(id: String) {
        get("tasks", id)?.let { if (it.s("repeat_id") != null) dropped += it }
        for (c in listOf("blocks", "subtasks", "focus")) ids(c, "task_id", id).forEach { remove(c, it) }
        remove("tasks", id)
    }

    private fun addMilestone(plan: String, b: JSONObject, now: Long) =
        add("milestones", copy(b).put("plan_id", plan), now, "target" to null, "estimate_min" to null, "position" to 0, "done_at" to null)

    private fun addPlan(b: JSONObject, now: Long) {
        val row = copy(b); row.remove("milestones")
        add("plans", row, now, "loop_id" to null, "target" to null, "position" to 0, "paused_until" to null, "done_at" to null)
        b.optJSONArray("milestones")?.objs().orEmpty().forEachIndexed { i, m -> addMilestone(b.getString("id"), if (m.has("position")) m else copy(m).put("position", i + 1), now) }
    }

    private fun delPlan(id: String, withTasks: Boolean) {
        for (x in ids("tasks", "plan_id", id)) if (withTasks) delTask(x) else set("tasks", x, "plan_id" to null, "milestone_id" to null)
        for (c in listOf("milestones", "notes")) ids(c, "plan_id", id).forEach { remove(c, it) }
        for (x in ids("repeats", "plan_id", id)) if (withTasks) delRepeat(x) else set("repeats", x, "plan_id" to null)
        remove("plans", id)
    }

    // ------------------------------------------------------------------ task berulang (tiruan roll di server)

    private fun norm(v: Any?): Any? = when (v) { null, JSONObject.NULL -> null; is Number -> v.toDouble(); else -> v.toString() }
    /** Isi aturan seperti disimpan server: hari berupa teks, kolom yang tidak dipakai jenisnya dikosongkan. */
    private fun ruleRow(b: JSONObject, old: JSONObject?): JSONObject {
        val n = links(b); val freq = n.s("freq") ?: old?.s("freq")
        if (n.has("days")) n.put("days", Repeat.days(n.opt("days")).sorted().joinToString(",").ifEmpty { null } ?: N)
        if (freq != "week") n.put("days", N); if (freq != "month") n.put("month_day", N)
        return n
    }
    private fun own(task: String?) { if (get("tasks", task)?.s("repeat_id") != null) set("tasks", task!!, "repeat_own" to true) }
    /** Satu pengulangan dihapus: tanggalnya dilewati, supaya tidak dibuat lagi. Dipulihkan: dikeluarkan lagi. */
    private fun skip(t: JSONObject, on: Boolean) {
        val r = get("repeats", t.s("repeat_id")) ?: return; val d = t.s("repeat_date") ?: return
        val old = Repeat.rule(r).skips; val new = if (on) old + d else old - d
        if (new != old) set("repeats", r.getString("id"), "skips" to new.sorted().joinToString(","))
    }
    /** Disembunyikan aturan (terlewat, dijeda, tidak cocok lagi): subtask dan catatan fokusnya dibiarkan, sama dengan server. */
    private fun hide(task: String) { stash(task); ids("blocks", "task_id", task).forEach { remove("blocks", it) }; remove("tasks", task) }

    private fun stash(task: String) { get("tasks", task)?.let { hidden[task] = JSONObject().put("task", it).put("blocks", JSONArray(ids("blocks", "task_id", task).map { b -> get("blocks", b) })) } }
    private fun unhide(repeat: String, today: String, paused: Boolean, rule: Repeat.Rule) {
        for ((id, h) in hidden.toMap()) h.getJSONObject("task").let { t ->
            val d = t.s("repeat_date").orEmpty()
            if (t.s("repeat_id") != repeat || d < today || paused && d > today || !t.optBoolean("repeat_own") && Repeat.dates(rule, d, d).isEmpty()) return@let
            hidden.remove(id); if (get("tasks", id) != null) return@let
            fun back(r: JSONObject) = copy(r).put("rev", 0).put("guess", true)
            put("tasks", back(t)); for (b in h.getJSONArray("blocks").objs()) put("blocks", back(b))
        }
    }

    private fun addRepeat(b: JSONObject, now: Long) {
        val id = b.getString("id"); if (get("repeats", id) != null) return
        val row = ruleRow(b, null); val first = row.s("task_id"); row.remove("task_id")
        add("repeats", row, now, "notes" to "", "project_id" to null, "plan_id" to null, "priority" to 2, "complexity" to null, "kind" to "reminder", "estimate_min" to null, "every" to 1, "days" to null,
            "month_day" to null, "time" to null, "ring" to true, "ring_lead_min" to 10, "until" to null, "paused" to false, "skips" to "")
        val r = get("repeats", id)!!; val today = Repeat.today(now); val a = maxOf(today, r.getString("start_date"))
        // baru terkirim setelah tanggal pertamanya lewat: tetap task biasa, sama dengan server
        if (get("tasks", first) != null && Repeat.dates(Repeat.rule(r), r.getString("start_date"), Plan.addDays(a, -1)).isEmpty()) Repeat.dates(Repeat.rule(r), a, Plan.addDays(a, 800)).firstOrNull()?.let { d -> adopt(first!!, r, d, now) }
        refit(id, r, now)
    }

    /** Task yang ada menjadi pengulangan pertama. Sesi mendatangnya dipakai; kalau jamnya beda dengan aturan, itu pilihan pengguna. */
    private fun adopt(id: String, r: JSONObject, d: String, now: Long) {
        val t = get("tasks", id)!!; val timed = r.s("time") != null
        set("tasks", id, *COPY.map { it to r.opt(it) }.toTypedArray(), "estimate_min" to (norm(r.opt("estimate_min")) ?: if (timed) 60 else t.opt("estimate_min")), "due" to if (timed) null else d,
            "milestone_id" to if (r.s("plan_id") == t.s("plan_id")) t.opt("milestone_id") else null, "repeat_id" to r.getString("id"), "repeat_date" to d, "repeat_own" to false, "missed" to false)
        if (!timed) return
        val b = ids("blocks", "task_id", id).map { get("blocks", it)!! }.filter { it.getLong("end_ts") > now / 1000 }.minByOrNull { it.getLong("start_ts") } ?: return
        val (s, e) = span(r, d); if (b.getLong("start_ts") != s || b.getLong("end_ts") != e) own(id)
    }

    private fun span(r: JSONObject, d: String): Pair<Long, Long> = (Repeat.atMs(d, r.getString("time")) / 1000).let { it to it + (r.optInt("estimate_min").takeIf { m -> m > 0 } ?: 60) * 60L }
    private fun session(task: String, r: JSONObject, d: String, b: String, now: Long) {
        val (s, e) = span(r, d)
        add("blocks", JSONObject().put("id", b), now, "task_id" to task, "title" to null)
        set("blocks", b, "start" to Cloud.iso(s * 1000), "end" to Cloud.iso(e * 1000), "start_ts" to s, "end_ts" to e, "ring" to r.optBoolean("ring", true), "ring_lead_min" to r.optInt("ring_lead_min", 10))
    }

    /** Aturan dibuat atau berubah: pengulangan terbuka mulai hari ini yang belum pernah diubah sendiri disesuaikan, yang kurang dibuat. */
    private fun refit(id: String, old: JSONObject, now: Long) {
        val r = get("repeats", id)!!; val today = Repeat.today(now); val paused = r.optBoolean("paused"); val rule = Repeat.rule(r); val time = r.s("time"); val was = old.s("time")
        unhide(id, today, paused, rule)
        for (x in ids("tasks", "repeat_id", id)) {
            val t = get("tasks", x)!!; val d = t.s("repeat_date") ?: continue; val mine = t.optBoolean("repeat_own")
            if (t.s("status") == "done" || d < today) continue
            if (paused && d > today || !mine && Repeat.dates(rule, d, d).isEmpty()) { hide(x); continue }
            if (mine) continue
            set("tasks", x, *COPY.map { it to r.opt(it) }.toTypedArray(), "due" to if (time == null) d else null, "estimate_min" to (norm(r.opt("estimate_min")) ?: if (time != null) 60 else t.opt("estimate_min")),
                "milestone_id" to if (r.s("plan_id") == t.s("plan_id")) t.opt("milestone_id") else null)
            // sesinya: rb-..., atau sesi milik task yang dijadikan pengulangan pertama
            val rb = Repeat.blockId(id, d); val before = if (was != null) Repeat.atMs(d, was) / 1000 else null; val l = ids("blocks", "task_id", x).map { get("blocks", it)!! }.sortedBy { it.getLong("start_ts") }
            val b = l.firstOrNull { it.getString("id") == rb } ?: l.firstOrNull { it.getLong("start_ts") == before || time != null && it.getLong("end_ts") > now / 1000 && Repeat.today(it.getLong("start_ts") * 1000) == d }
            if (time == null) b?.let { remove("blocks", it.getString("id")) }
            else if (b != null || was == null || old === r) session(x, r, d, b?.getString("id") ?: rb, now) // sesi yang dulu dihapus pengguna tidak dibuat lagi
        }
        roll(today, now, only = id)
    }

    /** Operasi untuk pengulangan yang belum sempat dibuat (lama offline): buat dulu, supaya ubahannya tidak hilang saat antrean diputar ulang. Sama dengan recover di server. */
    private fun recover(id: String, now: Long) {
        val m = OCC.matchEntire(id)?.groupValues ?: return; val r = get("repeats", m[1]) ?: return; val d = "${m[2]}-${m[3]}-${m[4]}"
        if (get("tasks", Repeat.taskId(m[1], d)) == null && Repeat.dates(Repeat.rule(r), d, d).isNotEmpty() && rows("tasks").none { it.s("repeat_id") == m[1] && it.s("repeat_date") == d }) make(r, d, now)
    }
    private fun make(r: JSONObject, d: String, now: Long) {
        val id = r.getString("id"); val t = Repeat.taskId(id, d); val timed = r.s("time") != null
        val b = JSONObject().put("id", t).put("repeat_id", id).put("repeat_date", d).put("position", r.optLong("created_at") / 1000.0); for (k in COPY) b.put(k, r.opt(k) ?: N)
        addTask(b.put("estimate_min", norm(r.opt("estimate_min")) ?: if (timed) 60 else N).put("due", if (timed) N else d), now)
        if (timed) session(t, r, d, Repeat.blockId(id, d), now)
    }

    /** Lengkapi pengulangan dari [from] sampai 13 hari ke depan, lalu buang yang terlewat: pengulangan berikutnya sudah tiba. */
    fun roll(today: String, now: Long, from: String = today, only: String? = null) {
        for (r in rows("repeats").toList()) try { // satu aturan yang rusak tidak menghentikan yang lain
            val id = r.getString("id"); if (only != null && id != only || r.optBoolean("paused")) continue
            val rule = Repeat.rule(r); val mine = ids("tasks", "repeat_id", id).map { get("tasks", it)!! }; val have = mine.map { it.s("repeat_date") }.toSet()
            for (d in Repeat.dates(rule, from, Plan.addDays(today, Repeat.AHEAD))) if (d !in have) make(r, d, now)
            val open = mine.filter { it.s("status") != "done" && it.s("repeat_date").orEmpty() < today }; if (open.isEmpty()) continue
            val last = Repeat.last(rule, today) ?: continue
            for (t in open) { val x = t.getString("id"); val d = t.s("repeat_date").orEmpty(); if (d < last) if (held(x, rule, d, last)) set("tasks", x, "repeat_id" to null, "repeat_date" to null, "repeat_own" to false) else hide(x) }
        } catch (_: Exception) { }
    }
    /** Saat pengulangan berikutnya tiba masih menunggu orang, atau sesinya sudah digeser ke hari itu atau nanti: jadi task biasa, supaya alarmnya tidak hilang. Sama dengan _held di server. */
    private fun held(task: String, rule: Repeat.Rule, date: String, last: String): Boolean {
        if (get("tasks", task)!!.s("chase") != null) return true
        val from = Repeat.atMs(Repeat.dates(rule, Plan.addDays(date, 1), last).first(), "00:00") / 1000
        return ids("blocks", "task_id", task).any { get("blocks", it)!!.getLong("start_ts") >= from }
    }

    private fun sleep(id: String, s: Long, w: Long?, src: String, now: Long) = add("sleep", JSONObject().put("id", id), now, "sleep_ts" to s, "wake_ts" to w,
        "actual_sleep_ts" to if (w != null) s else null, "actual_wake_ts" to w, "source" to src)
}
