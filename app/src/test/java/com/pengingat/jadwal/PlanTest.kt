package com.pengingat.jadwal

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Rumus Plan.kt = plan.js: shared/plan_cases.json. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlanTest {
    private val c = JSONObject(File("../shared/plan_cases.json").readText())
    private fun arr(a: JSONArray) = (0 until a.length()).map { a.getJSONObject(it) }
    private fun arr(o: JSONObject, k: String) = arr(o.getJSONArray(k))
    private fun s(o: JSONObject, k: String) = if (o.isNull(k)) null else o.getString(k)
    private fun tasks(o: JSONObject) = arr(o, "tasks").map { Plan.T(it.getString("id"), it.optBoolean("done"), it.optBoolean("waiting"), if (it.has("estimate_min")) it.getInt("estimate_min") else null, if (it.has("done_ts")) it.getLong("done_ts") else null, it.optInt("chase_count")) }
    private fun blocks(o: JSONObject) = arr(o, "blocks").map { Plan.B(it.getString("task_id"), it.getLong("start_ts"), it.getLong("end_ts")) }
    private fun busy(o: JSONObject) = arr(o, "busy").map { Plan.Busy(it.getString("date"), it.getInt("start"), it.getInt("end")) }

    @Test fun tanggal() {
        c.getJSONArray("add_workdays").let { a -> for (i in 0 until a.length()) a.getJSONArray(i).let { assertEquals(it.getString(2), Plan.addWorkdays(it.getString(0), it.getInt(1))) } }
        c.getJSONArray("spread").let { a -> for (i in 0 until a.length()) a.getJSONArray(i).let { x -> assertEquals(x.getJSONArray(3).let { e -> (0 until e.length()).map { e.getString(it) } }, Plan.spread(x.getString(0), x.getString(1), x.getInt(2))) } }
    }

    @Test fun jamKerja() { for (x in arr(c, "effort")) x.getJSONObject("expect").let { e ->
        assertEquals(x.getString("name"), Plan.Effort(e.getInt("progress_min"), e.getInt("need_min"), e.getInt("scheduled_min"), e.getInt("unscheduled_min")), Plan.effort(x.getInt("estimate"), tasks(x), blocks(x), x.getLong("now"))) } }

    @Test fun cicil() { for (x in arr(c, "suggest")) {
        assertEquals("kasus memakai opsi yang belum dibaca tes", 0, x.getJSONObject("opts").length())
        val r = Plan.suggest(x.getInt("need"), x.getString("from"), x.getString("to"), Plan.Opts(), busy(x)); val n = x.getString("name")
        assertEquals(n, x.getBoolean("fits"), r.fits); assertEquals(n, x.getInt("short_min"), r.shortMin)
        if (x.has("capacity_min")) assertEquals(n, x.getInt("capacity_min"), r.capacityMin)
        if (x.has("sessions")) x.getJSONArray("sessions").let { e -> assertEquals(n, (0 until e.length()).map { e.getJSONArray(it).let { q -> Plan.Session(q.getString(0), q.getInt(1), q.getInt(2)) } }, r.sessions) }
    } }

    @Test fun jalanKeluar() { for (x in arr(c, "options")) {
        val r = Plan.options(x.getInt("need"), x.getString("from"), x.getString("to"), Plan.Opts(), busy(x), s(x, "earliest")); val e = arr(x, "expect")
        assertEquals(e.map { it.getString("kind") }, r.map { it.kind })
        e.zip(r).forEach { (a, b) -> if (a.has("from")) assertEquals(a.getString("from"), b.from); if (a.has("len")) assertEquals(a.getInt("len"), b.len); if (a.has("target")) assertEquals(a.getString("target"), b.target) }
    } }

    @Test fun kesehatan() { for (x in arr(c, "health")) {
        val o = x.getJSONObject("p"); val n = x.getString("name")
        val p = Plan.P(o.getLong("created_ts"), s(o, "paused_until"), o.optBoolean("done"), tasks(o), blocks(o), arr(o, "milestones").map { Plan.M(it.getString("id"), it.optBoolean("done"), s(it, "target"), it.optInt("short_min")) })
        val h = Plan.health(p, x.getString("today"), x.getLong("now"))
        assertEquals(n, x.getString("state"), h.state)
        assertEquals(n, x.getJSONArray("codes").let { e -> (0 until e.length()).map { e.getString(it) } }, h.reasons.map { it.code })
        assertEquals(n, if (x.isNull("next")) null else x.getLong("next"), Plan.next(p, x.getLong("now"))?.startTs)
    } }
}
