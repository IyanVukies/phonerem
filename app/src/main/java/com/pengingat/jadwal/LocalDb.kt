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
        val TABLES = listOf("projects", "tasks", "subtasks", "blocks", "focus", "hydration", "sleep", "prefs", "plans", "milestones", "notes")
        private val NEW = setOf("plans", "milestones", "notes")
        private val WAITING = listOf("waiting_for", "waiting_what", "waiting_since", "chase")
        val N: Any = JSONObject.NULL

        fun fromJson(o: JSONObject): LocalDb {
            // Cache dari versi lama belum punya tabel baru: pakai dulu isinya, tapi unduh ulang semuanya dari rev 0.
            val db = LocalDb(if (TABLES.any { !o.has(it) }) 0 else o.optLong("rev"), o.optLong("syncedAt"), o.optInt("api"), o.optString("epoch"))
            for (t in TABLES) o.optJSONObject(t)?.let { m -> for (k in m.keys()) db.t.getValue(t)[k] = m.getJSONObject(k) }
            return db
        }

        fun ts(iso: String): Long = OffsetDateTime.parse(iso).toEpochSecond()
        fun copy(o: JSONObject) = JSONObject().also { n -> for (k in o.keys()) n.put(k, o.get(k)) }
        fun JSONObject.s(k: String): String? = if (isNull(k)) null else optString(k)
        fun JSONArray.objs(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }
    }

    val t: Map<String, MutableMap<String, JSONObject>> = TABLES.associateWith { LinkedHashMap() }
    /** Kalau diisi: baris sebelum diubah, kunci "tabel/id" (null = belum ada). Dipakai untuk Urungkan. */
    var before: MutableMap<Pair<String, String>, JSONObject?>? = null

    fun clone() = LocalDb(rev, syncedAt, api, epoch).also { n -> for ((k, m) in t) n.t.getValue(k).putAll(m) }
    fun toJson() = JSONObject().put("rev", rev).put("syncedAt", syncedAt).put("api", api).put("epoch", epoch).also { o ->
        for ((k, m) in t) o.put(k, JSONObject().also { j -> for ((id, r) in m) j.put(id, r) })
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

    /** Gabungkan balasan /v1/sync. [full]: balasan berisi semua data (since = 0), jadi baris lama yang tidak ada di situ dibuang. */
    fun merge(res: JSONObject, full: Boolean, now: Long) {
        for (table in TABLES) {
            val rows = res.optJSONArray(table)
            if (full) t.getValue(table).clear()
            for (r in rows?.objs().orEmpty()) if (r.optBoolean("deleted")) t.getValue(table).remove(r.getString("id")) else t.getValue(table)[r.getString("id")] = r
        }
        rev = res.getLong("rev"); syncedAt = now; res.s("epoch")?.let { epoch = it }
        api = if (NEW.all { res.has(it) }) 9 else 8
    }

    // ------------------------------------------------------------------ tiruan server

    fun apply(op: JSONObject) {
        val now = op.optLong("t")
        val path = op.getString("p"); val b = op.optJSONObject("b") ?: JSONObject()
        val seg = path.substringBefore('?').removePrefix("/v1/").split("/")
        val q = path.substringAfter('?', "").split("&").mapNotNull { x -> x.split("=", limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
        val id = seg.getOrNull(1).orEmpty(); val sub = seg.getOrNull(2)
        when (op.getString("m") + " " + seg[0] + if (sub != null) "/$sub" else "") {
            "POST projects" -> add("projects", b, now, "color" to "#D97757", "position" to 0, "archived" to false)
            "PATCH projects" -> patch("projects", id, b)
            "DELETE projects" -> {
                if (q["tasks"] == "delete") ids("tasks", "project_id", id).forEach { delTask(it) } else ids("tasks", "project_id", id).forEach { set("tasks", it, "project_id" to null) }
                for (p in ids("plans", "loop_id", id)) if (q["tasks"] == "delete") delPlan(p, true) else set("plans", p, "loop_id" to null)
                remove("projects", id)
            }
            "POST tasks" -> addTask(b, now)
            "PATCH tasks" -> patchTask(id, b, now)
            "DELETE tasks" -> delTask(id)
            "POST tasks/subtasks" -> add("subtasks", copy(b).put("task_id", id), now, "done" to false, "position" to 0)
            "PATCH subtasks" -> patch("subtasks", id, b)
            "DELETE subtasks", "DELETE blocks", "DELETE hydration", "DELETE sleep", "DELETE notes" -> remove(seg[0], id)
            "POST blocks" -> addBlocks(if (id == "bulk") b.getJSONArray("blocks").objs() else listOf(b), now)
            "PATCH blocks" -> {
                val old = get("blocks", id) ?: return
                patch("blocks", id, times(copy(b)))
                val n = get("blocks", id)!!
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
                if (b.has("loop_id") && b.s("loop_id") != old.s("loop_id")) ids("tasks", "plan_id", id).forEach { set("tasks", it, "project_id" to b.s("loop_id")) }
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
                for (l in op.optJSONArray("links")?.objs().orEmpty()) {
                    val row = get(l.getString("table"), l.getString("id")) ?: continue
                    if (row.isNull(l.getString("col"))) set(l.getString("table"), l.getString("id"), l.getString("col") to l.get("val"))
                }
            }
        }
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
            "waiting_for" to null, "waiting_what" to null, "waiting_since" to null, "chase" to null, "chase_count" to 0)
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

    private fun delTask(id: String) {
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
        remove("plans", id)
    }

    private fun sleep(id: String, s: Long, w: Long?, src: String, now: Long) = add("sleep", JSONObject().put("id", id), now, "sleep_ts" to s, "wake_ts" to w,
        "actual_sleep_ts" to if (w != null) s else null, "actual_wake_ts" to w, "source" to src)
}
