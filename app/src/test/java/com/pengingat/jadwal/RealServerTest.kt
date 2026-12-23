package com.pengingat.jadwal

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Semua operasi tulis dicoba ke server asli (folder server/), hanya kalau TIMELOO_REAL berisi alamatnya (workflow GitHub).
 * Setelah tiap langkah, tebakan lokal harus sama dengan data server sesudah sinkron.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RealServerTest : TestKit() {
    private val skip = setOf("created_at", "updated_at", "rev", "done_at", "deleted", "del_batch", "position")
    private fun norm(v: Any?): String = when (v) { null, JSONObject.NULL -> "null"; is Number -> v.toDouble().toString(); else -> v.toString() }
    private fun view() = LocalDb.TABLES.associateWith { t -> Cloud.rows(ctx, t).associate { r -> r.getString("id") to r.keys().asSequence().filter { it !in skip }.associateWith { k -> if (k == "start" || k == "end") LocalDb.ts(r.getString(k)).toString() else norm(r.get(k)) } } }
    private val done = mutableListOf<String>()
    private fun step(name: String, work: () -> Unit) {
        val url = Prefs(ctx).serverUrl; Prefs(ctx).serverUrl = "http://127.0.0.1:9"; work()
        val mine = view(); settle()
        Prefs(ctx).serverUrl = url; sync()
        assertEquals("$name: ${Cloud.lastError}", 0, Cloud.pending(ctx)); assertEquals(name, "", Cloud.notice(ctx))
        val srv = view()
        for (t in LocalDb.TABLES) {
            assertEquals("$name: id $t", srv.getValue(t).keys, mine.getValue(t).keys)
            done += name
            for ((id, r) in srv.getValue(t)) for ((k, v) in r) assertEquals("$name: $t/$id.$k", v, mine.getValue(t).getValue(id)[k] ?: "null")
        }
    }

    @Test fun semuaOperasi() {
        val url = System.getenv("TIMELOO_REAL"); assumeTrue("TIMELOO_REAL kosong", !url.isNullOrBlank())
        Thread { Cloud.login(ctx, url!!, "tegar", "rahasia-tes-123") }.apply { start(); join() }; assertTrue(Cloud.loggedIn(ctx)); sync(); assertEquals(9, Cloud.api(ctx))
        val now = System.currentTimeMillis()
        step("Loop") { Cloud.createProject(ctx, "Lab", "#D97757"); Cloud.createProject(ctx, "Kuliah", "#55803A") }
        val lab = Cloud.projects(ctx).first { it.name == "Lab" }.id; val kul = Cloud.projects(ctx).first { it.name == "Kuliah" }.id
        step("ubah Loop") { Cloud.updateProject(ctx, kul, j("name" to "Kuliah S2", "color" to "#6A9BCC")) }
        lateinit var plan: String; lateinit var t1: String; lateinit var t2: String
        step("Project + langkah pertama") { plan = Cloud.createPlan(ctx, "Lab TPS", lab, day(54), listOf(Triple("Desain rak", day(-1), null), Triple("Prototipe RFID", day(23), 1200)))
            val m = Cloud.milestones(ctx).filter { it.planId == plan }; t1 = Cloud.createTask(ctx, "Tes baca tag", lab, plan, m[1].id, 120, work = true); Cloud.createBlock(ctx, t1, now + 86400_000, 90, 10) }
        val ms = Cloud.milestones(ctx); assertEquals(listOf("Desain rak", "Prototipe RFID"), ms.map { it.title }); val m2 = ms[1]
        step("milestone") { Cloud.createMilestone(ctx, plan, "Uji coba", day(47), 600); Cloud.updateMilestone(ctx, ms[0].id, j("done" to true)); Cloud.updateMilestone(ctx, m2.id, j("target" to day(25), "estimate_min" to 900)) }
        step("task lepas masuk milestone") { t2 = Cloud.createTask(ctx, "Lepas", kul); Cloud.updateTask(ctx, t2, j("milestone_id" to m2.id)) }
        assertEquals(lab, Cloud.tasks(ctx).first { it.id == t2 }.projectId)
        step("durasi mengubah sesi") { Cloud.updateTask(ctx, t1, j("estimate_min" to 45)) }
        step("menunggu") { Cloud.updateTask(ctx, t2, Chase.waitChanges("Tim Lab", "Tag stiker", day(3), null)); Cloud.updateTask(ctx, t2, j("chase" to day(6), "chase_count" to 1)) }
        step("sudah ada") { Chase.arrived(ctx, Cloud.tasks(ctx).first { it.id == t2 }) }
        step("menunggu lalu selesai") { Cloud.updateTask(ctx, t2, Chase.waitChanges("", "", day(1), null)); Cloud.updateTask(ctx, t2, j("status" to "done")) }
        var undo: Cloud.Undo? = null
        step("cicil + milestone mundur") { undo = Cloud.installSessions(ctx, m2, null, m2.title, listOf(now + 2 * 86400_000L to 120, now + 3 * 86400_000L to 120, now + 4 * 86400_000L to 60), listOf(Cloud.op("PATCH", "/v1/milestones/${m2.id}", j("target" to day(30)))), listOf(Cloud.op("PATCH", "/v1/milestones/${m2.id}", j("target" to day(25))))) }
        assertEquals(4, Cloud.blocks(ctx).size); step("urungkan cicil") { undo!!.run(ctx) }; assertEquals(1, Cloud.blocks(ctx).size); assertEquals(day(25), Cloud.milestones(ctx).first { it.id == m2.id }.target)
        step("catatan") { val a = Cloud.createNote(ctx, plan, "Warehouse 2 unit", "decision", "ramping"); val b = Cloud.createNote(ctx, plan, "Warehouse 1 unit", "decision"); Cloud.updateNote(ctx, a, j("superseded_by" to b)); Cloud.createNote(ctx, plan, "Repo", "link", url = "https://github.com/x") }
        step("hapus catatan") { Cloud.deleteNote(ctx, Cloud.notes(ctx).first { it.kind == "link" }.id) }
        step("subtask") { Cloud.createSubtask(ctx, t1, "Kabel"); Cloud.setSubtaskDone(ctx, Cloud.subtasks(ctx).first().id, true) }
        step("pindah Loop project") { Cloud.updatePlan(ctx, plan, j("loop_id" to kul, "paused_until" to day(9))) }
        step("pindah Loop task: lepas dari project") { Cloud.updateTask(ctx, t2, j("project_id" to lab)) }
        assertNull(Cloud.tasks(ctx).first { it.id == t2 }.planId)
        step("geser jadwal basi") { val t = Cloud.tasks(ctx).first { it.id == t2 }; Cloud.updateTask(ctx, t2, j("status" to "todo", "due" to day(-1))); Cloud.createBlock(ctx, t2, now - 7200_000, 60, 5); Cloud.moveStale(ctx, t.copy(due = day(-1), isWork = false), Cloud.blocks(ctx).first { it.taskId == t2 }, now + 7200_000) }
        step("Daily") { Daily.addSip(ctx); Daily.addSip(ctx); Daily.undoSip(ctx); Daily.addManualSleep(ctx, now / 1000 - 30000, now / 1000 - 5000); Daily.setPref(ctx, "hydration.target_ml", 2500); Cloud.setPref(ctx, "cicil.days", "1,3"); Cloud.setPref(ctx, "cicil.len", 60); Cloud.setPref(ctx, "cicil.weekday_start", 1110) }
        step("fokus") { Cloud.postFocus(ctx, Cloud.Focus("f1", t1, now / 1000 - 1500, now / 1000, 25)); Cloud.postFocus(ctx, Cloud.Focus("f2", null, now / 1000 - 1500, now / 1000, 25)) }
        step("tidur") { Daily.toggleSleep(ctx) }
        // hapus lalu urungkan: isi kembali utuh, sama antara HP dan server
        fun undoing(name: String, del: () -> Cloud.Undo) { val before = view(); lateinit var u: Cloud.Undo; step(name) { u = del() }; step("urungkan $name") { assertTrue(u.run(ctx)) }; assertEquals("isi sesudah urungkan $name", before, view()) }
        undoing("hapus task") { Cloud.deleteTask(ctx, t1) }
        undoing("hapus milestone") { Cloud.deleteMilestone(ctx, m2.id) }
        undoing("hapus project, task disimpan") { Cloud.deletePlan(ctx, plan, false) }
        undoing("hapus project + task") { Cloud.deletePlan(ctx, plan, true) }
        undoing("hapus Loop, isi disimpan") { Cloud.deleteProject(ctx, kul, false) }
        undoing("hapus Loop + isi") { Cloud.deleteProject(ctx, kul, true) }
        step("project selesai") { Cloud.updatePlan(ctx, plan, j("done" to true)) }
        // versi lain: PC mengubah hal yang sama
        val old = Prefs(ctx).token; val rev = Cloud.rows(ctx, "tasks").first { it.getString("id") == t2 }.getLong("rev")
        Thread {
            val pc = (Cloud.request(ctx, "POST", "/v1/auth/login", j("username" to "tegar", "password" to "rahasia-tes-123", "device" to "PC"), auth = false) as JSONObject).getString("token")
            Prefs(ctx).token = pc; Cloud.request(ctx, "PATCH", "/v1/tasks/$t2?base_rev=$rev", j("title" to "Judul PC")); Prefs(ctx).token = old
        }.apply { start(); join() }
        Cloud.updateTask(ctx, t2, j("title" to "Judul HP")); settle()
        var c = org.json.JSONArray(); var tr = org.json.JSONArray(); var st: Any? = null
        Thread { c = Cloud.request(ctx, "GET", "/v1/conflicts") as org.json.JSONArray; tr = Cloud.request(ctx, "GET", "/v1/trash") as org.json.JSONArray; st = Cloud.request(ctx, "GET", "/v1/backup/status") }.apply { start(); join() }
        assertEquals(1, c.length()); assertEquals("Judul PC", c.getJSONObject(0).getJSONObject("fields").getString("title")); assertTrue(tr.length() > 0); assertTrue(st is JSONObject)
        Cloud.write(ctx, "versi lain", Cloud.op("POST", "/v1/conflicts/${c.getJSONObject(0).getString("id")}/restore")); settle(); assertEquals("Judul PC", Cloud.tasks(ctx).first { it.id == t2 }.title); assertEquals("", Cloud.notice(ctx))
        java.io.File("build/shots").apply { mkdirs() }.resolve("server_asli.txt").writeText("$url rev ${Cloud.rev(ctx)}\n" + done.distinct().joinToString("\n"))
    }
}
