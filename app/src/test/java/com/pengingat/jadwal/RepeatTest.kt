package com.pengingat.jadwal

import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.TimeZone

/** Task berulang: rumus bersama (shared/repeat_cases.json), pengulangan tiruan saat offline, dan alarmnya. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RepeatTest : TestKit() {
    private lateinit var s: FakeServer
    private val c = JSONObject(File("../shared/repeat_cases.json").readText())
    private fun JSONObject.arr(k: String) = getJSONArray(k).let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
    private fun JSONArray.str() = (0 until length()).map { getString(it) }
    @Before fun up() { s = FakeServer(); login(s.url); sync() }
    @After fun down() { s.fail = { null }; settle(); s.stop() }

    private val minute = 60_000L
    private val d0 get() = Repeat.today()
    private fun plus(n: Int) = Plan.addDays(d0, n)
    private fun offline() { online(false); s.fail = { 503 to "" } }
    private fun back() { online(true); s.fail = { null }; sync() }
    private fun ringAt() = shadowOf(ctx.getSystemService(AlarmManager::class.java)).scheduledAlarms.filter { it.operation?.let { p -> shadowOf(p).savedIntent.component?.className } == AlarmReceiver::class.java.name }.map { it.triggerAtMs }
    private fun rings() = Scheduler.candidates(ctx).map { it.triggerAt }
    private fun occ(r: String) = Cloud.tasks(ctx).filter { it.repeatId == r }.sortedBy { it.repeatDate }
    private fun task(id: String) = Cloud.tasks(ctx).first { it.id == id }
    private fun at(d: Int, time: String) = Repeat.atMs(plus(d), time)
    private fun hhmm(ms: Long) = ((ms / 1000 + 7 * 3600) % 86400 / 60).toInt().let { "%02d:%02d".format(it / 60, it % 60) }
    /** Isi tampilan tanpa kolom yang diisi server. */
    private fun view() = listOf("repeats", "tasks", "blocks").map { t -> Cloud.rows(ctx, t).associate { r -> r.getString("id") to r.keys().asSequence().filter { it !in setOf("rev", "created_at", "updated_at", "position") }.associateWith { k -> if (k == "start" || k == "end") LocalDb.ts(r.getString(k)).toString() else r.get(k).let { if (it is Number) it.toDouble().toString() else it.toString() } } } }
    private fun daily(title: String, time: String?, start: Int = 1): String { val t = Cloud.createTask(ctx, title, null, minutes = 30); return Cloud.createRepeat(ctx, task(t), Repeat.Rule("day", time = time, start = plus(start))) }

    @Test fun rumusSamaDenganYangLain() {
        for (x in c.arr("dates")) assertEquals(x.getString("name"), x.getJSONArray("expect").str(), Repeat.dates(Repeat.rule(x.getJSONObject("rule")), x.getString("from"), x.getString("to")))
        for (x in c.arr("label")) assertEquals(x.getString("text"), Repeat.label(Repeat.rule(x.getJSONObject("rule"))))
        val v = c.getJSONObject("visible"); val t = v.arr("tasks").map { Cloud.Task(it.getString("id"), null, "", "", it.getString("status"), null, null, 0.0, 0, null, null, repeatId = if (it.isNull("repeat_id")) null else it.getString("repeat_id"), repeatDate = if (it.isNull("repeat_date")) null else it.getString("repeat_date")) }
        assertEquals(v.getJSONArray("visible").str(), Repeat.visible(t, v.getString("today")).map { it.id }); assertEquals(v.getJSONArray("visible").str().toSet(), Repeat.visible(t.reversed(), v.getString("today")).map { it.id }.toSet())
        // jendela yang mulai di tengah tidak menggeser hitungan "tiap N"
        for (x in c.arr("dates")) { val r = Repeat.rule(x.getJSONObject("rule")); val all = Repeat.dates(r, "2026-12-01", "2027-12-31"); for (n in 0..380 step 7) { val from = Plan.addDays("2026-12-15", n); assertEquals("${x.getString("name")} mulai $from", all.filter { it >= from }, Repeat.dates(r, from, "2027-12-31")); assertEquals(all.lastOrNull { it <= from }, Repeat.last(r, from)) } }
    }

    @Test fun offlineLangsungTerpasangLaluSamaDenganServer() {
        offline(); val r = daily("Olahraga", "06:30"); settle()
        assertEquals((1..13).map { plus(it) }, occ(r).map { it.repeatDate }); assertEquals("rt-$r-${plus(2).replace("-", "")}", occ(r)[1].id); assertEquals(13, Cloud.blocks(ctx).size)
        val first = at(1, "06:20"); assertEquals(listOf(first), ringAt()); assertEquals("pengulangan tidak masuk antrean sendiri", 2, Cloud.pending(ctx))
        File(ctx.filesDir, "cloud.json").let { it.setLastModified(it.lastModified() - 5000) }; assertEquals("bertahan setelah proses mati", 13, occ(r).size)
        val mine = view(); s.log.clear(); back(); assertEquals(0, Cloud.pending(ctx)); assertEquals(mine, view()); assertEquals(listOf(first), ringAt()); assertEquals(listOf("/v1/tasks", "/v1/repeats"), s.writes.map { it.path })
        assertTrue("semua sudah dari server", Cloud.rows(ctx, "blocks").all { it.optLong("rev") > 0 })
    }

    @Test fun balasanAturanHilangTidakMenggandakanAlarm() {
        var n = 0; s.fail = { if (it.method == "POST" && it.path == "/v1/repeats" && n++ < 1) 0 to "putus" else null }
        val r = daily("Minum obat", "07:00"); settle(); sync(); assertEquals(0, Cloud.pending(ctx)); assertEquals(13, occ(r).size); assertEquals(13, Cloud.blocks(ctx).size); assertEquals(rings().distinct(), rings())
    }

    @Test fun berderingSekaliSebelumDanSesudahSinkron() {
        // sesi 5 menit lagi (tepat di menitnya): dering sekarang karena 10 menit sebelumnya
        val start = (System.currentTimeMillis() / minute + 5) * minute; val day = Repeat.today(start)
        offline(); val t = Cloud.createTask(ctx, "Kelas", null, minutes = 30); val r = Cloud.createRepeat(ctx, task(t), Repeat.Rule("day", time = hhmm(start), start = day)); settle()
        assertEquals(listOf("Kelas"), Scheduler.due(ctx).map { it.title }); assertEquals(emptyList<Reminder>(), Scheduler.due(ctx))
        back(); assertEquals("id sama, jadi tidak berdering lagi", emptyList<Reminder>(), Scheduler.due(ctx)); assertEquals(start + 86400_000 - 10 * minute, rings().first()); assertTrue(occ(r).size >= 13)
    }

    @Test fun ubahJedaLanjutHentikan() {
        val r = daily("Lari", "06:30"); settle(); offline()
        val own = occ(r)[2].id; Cloud.updateTask(ctx, own, j("title" to "Lari jauh")); assertTrue(task(own).repeatOwn)
        Cloud.updateRepeat(ctx, r, j("time" to "05:45", "title" to "Lari pagi")); settle()
        assertEquals(at(1, "05:35"), ringAt().single()); assertEquals("Lari pagi", task(occ(r)[0].id).title); assertEquals("Lari jauh", task(own).title); assertEquals("yang diubah sendiri tetap", at(3, "06:30"), Cloud.blocks(ctx).first { it.taskId == own }.startTs * 1000)
        val snooze = rings().first(); val rem = Scheduler.candidates(ctx).first(); Scheduler.addSnoozes(ctx, listOf(rem.copy(key = "snooze|1|${rem.key}", triggerAt = snooze, isSnooze = true)))
        Cloud.updateRepeat(ctx, r, j("paused" to true)); settle(); assertEquals("dijeda: diam, juga tundaannya", emptyList<Long>(), ringAt())
        Cloud.updateRepeat(ctx, r, j("paused" to false)); settle(); assertEquals(at(1, "05:35"), ringAt().single())
        val u = Cloud.deleteRepeat(ctx, r); settle(); assertEquals(emptyList<Long>(), ringAt()); assertEquals(0, occ(r).size); assertTrue(u.run(ctx)); settle(); assertEquals(at(1, "05:35"), ringAt().single())
        assertEquals("yang diubah sendiri kembali seperti semula", "Lari jauh" to at(3, "06:30"), task(own).title to Cloud.blocks(ctx).first { it.taskId == own }.startTs * 1000)
        val mine = view(); back(); assertEquals("", Cloud.notice(ctx)); assertEquals(mine.map { it.keys }, view().map { it.keys })
        val v = Cloud.deleteRepeat(ctx, r); settle(); assertEquals(emptyList<Long>(), ringAt()); s.fail = { 503 to "" }; assertTrue(v.run(ctx)); settle(); assertEquals("sudah terkirim, diurungkan lewat Tempat sampah", at(1, "05:35"), ringAt().single())
    }

    @Test fun dijedaDariPCLaluDilanjutkanOffline() {
        val r = daily("Lari", "06:30"); settle(); val own = occ(r)[2].id; Cloud.updateTask(ctx, own, j("title" to "Lari jauh")); settle()
        // server memberi tanda "~rule" pada yang disembunyikan aturannya
        s.edit("PATCH", "/v1/repeats/$r", j("paused" to true)); s.tag("~rule:$r"); sync(); assertEquals(0, occ(r).size); assertEquals(emptyList<Long>(), ringAt())
        offline(); Cloud.updateRepeat(ctx, r, j("paused" to false)); settle(); assertEquals("Lari jauh", task(own).title); assertEquals(13, occ(r).size); assertEquals(13, Cloud.blocks(ctx).size); assertEquals(at(1, "06:20"), ringAt().single())
        back(); assertEquals("Lari jauh", task(own).title); assertEquals(13, Cloud.blocks(ctx).size); assertTrue(Cloud.rows(ctx, "blocks").all { it.optLong("rev") > 0 })
    }

    @Test fun hapusSatuDilewatiDanTidakMunculLagi() {
        val r = daily("Jurnal", "21:00"); settle(); val x = occ(r).first(); val u = Cloud.deleteTask(ctx, x.id); settle()
        assertEquals(setOf(x.repeatDate), Cloud.repeats(ctx).single().rule.skips); assertEquals(at(2, "20:50"), ringAt().single()); sync(); Cloud.updateRepeat(ctx, r, j("title" to "Jurnal malam")); settle(); assertFalse(occ(r).any { it.repeatDate == x.repeatDate })
        assertTrue(u.run(ctx)); settle(); assertEquals(at(1, "20:50"), ringAt().single()); assertTrue(Cloud.repeats(ctx).single().rule.skips.isEmpty())
    }

    @Test fun terlewatHilangDanTidakBerdering() {
        // pengulangan 2 hari lalu digeser ke nanti; hari ini pengulangan baru sudah tiba
        val r = "R"; s.edit("POST", "/v1/repeats", j("id" to r, "title" to "Vitamin", "freq" to "day", "every" to 2, "start_date" to plus(-2)))
        s.edit("POST", "/v1/tasks", j("id" to "rt-R-lama", "title" to "Vitamin", "repeat_id" to r, "repeat_date" to plus(-2))); val soon = (System.currentTimeMillis() / minute + 60) * minute
        s.edit("POST", "/v1/blocks", j("id" to "rb-lama", "task_id" to "rt-R-lama", "start" to Cloud.iso(soon), "end" to Cloud.iso(soon + 30 * minute), "ring_lead_min" to 10)); sync()
        assertFalse("tidak menumpuk", Cloud.tasks(ctx).any { it.id == "rt-R-lama" }); assertEquals(emptyList<Long>(), ringAt()); assertEquals(plus(0), Cloud.shown(ctx).single().repeatDate)
        // ditandai selesai dari notifikasi yang masih terbuka: tercatat
        offline(); Cloud.updateTask(ctx, "rt-R-lama", j("status" to "done")); settle(); assertEquals("done", task("rt-R-lama").status); assertEquals(emptyList<Long>(), ringAt()); back(); assertEquals("done", s.db.get("tasks", "rt-R-lama")!!.getString("status"))
    }

    @Test fun lamaOfflineTetapBerdering() {
        s.edit("POST", "/v1/repeats", j("id" to "R", "title" to "Obat", "freq" to "day", "time" to "07:00", "start_date" to plus(-30))); sync(); offline()
        // sinkron terakhir 20 hari lalu: server baru menyiapkan sampai 7 hari lalu
        val f = File(ctx.filesDir, "cloud.json"); val o = JSONObject(f.readText()); o.put("syncedAt", System.currentTimeMillis() - 20 * 86400_000L)
        for (t in listOf("tasks", "blocks")) o.put(t, JSONObject()); f.writeText(o.toString()); f.setLastModified(1000)
        for (t in listOf("tasks", "blocks")) s.db.rows(t).map { it.getString("id") }.forEach { s.db.remove(t, it) }
        assertEquals((0..13).map { plus(it) }, occ("R").map { it.repeatDate }); Scheduler.reschedule(ctx); assertTrue(rings().contains(at(1, "06:50"))); assertEquals("hanya tampilan", 0, JSONObject(f.readText()).getJSONObject("tasks").length())
        s.roll(d0); back(); assertEquals(14, occ("R").size); assertEquals(14, Cloud.blocks(ctx).size); assertTrue(Cloud.rows(ctx, "tasks").all { it.optLong("rev") > 0 })
    }

    @Test fun baruSinkronTidakMenghidupkanYangDihapusServer() {
        s.edit("POST", "/v1/repeats", j("id" to "R", "title" to "Obat", "freq" to "day", "time" to "07:00", "start_date" to plus(1))); val id = Repeat.taskId("R", plus(3)); sync(); assertEquals(13, occ("R").size)
        s.db.remove("tasks", id); Cloud.clearCache(ctx); sync(); assertFalse(occ("R").any { it.id == id })
    }

    @Test fun selesaiSetelahServerLupaTetapTercatat() {
        s.fail = { if (it.method == "PATCH" && "/tasks/rt-" in it.path) 404 to "task tidak ditemukan" else null }
        val r = daily("Baca", null, start = 0); settle(); val x = occ(r)[1].id
        Cloud.updateTask(ctx, x, j("title" to "Baca buku")); settle(); assertEquals(0, Cloud.pending(ctx)); assertEquals("bukan urusan pengguna", "", Cloud.notice(ctx))
        s.db.remove("tasks", x); Cloud.updateTask(ctx, x, j("status" to "done")); settle(); assertEquals(0, Cloud.pending(ctx)); assertEquals("", Cloud.notice(ctx)); assertEquals("done", s.db.get("tasks", x)!!.getString("status"))
        s.fail = { if (it.path == "/v1/focus" && it.body?.isNull("task_id") == false) 422 to "task ${it.body.getString("task_id")} tidak ada" else null }
        Cloud.postFocus(ctx, Cloud.Focus("f", x, 1, 1501, 25)); settle(); assertEquals(0, Cloud.pending(ctx)); assertEquals("", Cloud.notice(ctx)); assertEquals(1, Cloud.focus(ctx).size)
    }

    @Test fun satuSajaDiNotifikasiDanPerluPerhatian() {
        val r = daily("Harian", null, start = 0); settle(); assertEquals(1, Cloud.shown(ctx).size); assertEquals(d0, Cloud.shown(ctx).single().repeatDate)
        val now = System.currentTimeMillis(); val x = occ(r)
        // sesi hari ini sudah lewat: ditanya sekali; besok belum tampil jadi tidak ditanya
        s.edit("POST", "/v1/blocks", j("id" to "b0", "task_id" to x[0].id, "start" to Cloud.iso(now - 2 * 60 * minute), "end" to Cloud.iso(now - 60 * minute))); s.edit("POST", "/v1/blocks", j("id" to "b1", "task_id" to x[1].id, "start" to Cloud.iso(now - 4 * 60 * minute), "end" to Cloud.iso(now - 3 * 60 * minute))); sync()
        assertEquals(listOf(x[0].id), Stale.list(ctx).map { it.task.id })
        Cloud.updateTask(ctx, x[2].id, j("chase" to d0)); settle(); assertTrue(Chase.due(ctx).isEmpty())
        Cloud.updateTask(ctx, x[0].id, j("status" to "done")); settle(); val shown = Cloud.shown(ctx); assertEquals(listOf(x[0].id, x[1].id), shown.map { it.id }.sorted())
        val a = Today.attention(shown.map { it.copy(priority = 1) }, emptyList(), d0, now / 1000, listOf(x[1].id), emptyList(), emptyList()) { true }; assertEquals("harinya belum tiba", 0, a.items.size + a.loose.size)
        StaleReceiver().onReceive(ctx, Intent(Stale.A_CHECK)); settle(); assertEquals(0, ctx.getSystemService(NotificationManager::class.java).activeNotifications.count { it.tag == "stale" })
    }

    @Test fun naikDari210LaluServerBaru() {
        settle(); s.stop(); s = FakeServer(repeats = false); s.edit("POST", "/v1/tasks", j("id" to "a", "title" to "Rapat")); val t1 = (System.currentTimeMillis() / minute + 60) * minute
        s.edit("POST", "/v1/blocks", j("id" to "b", "task_id" to "a", "start" to Cloud.iso(t1), "end" to Cloud.iso(t1 + 60 * minute), "ring_lead_min" to 10)); Cloud.clearCache(ctx); login(s.url); sync(); assertEquals(9, Cloud.api(ctx))
        // cloud.json persis 2.10: tanpa tabel repeats
        val f = File(ctx.filesDir, "cloud.json"); f.writeText(JSONObject(f.readText()).apply { remove("repeats") }.toString()); f.setLastModified(1000); offline(); Scheduler.reschedule(ctx)
        assertEquals(listOf(t1 - 10 * minute), ringAt()); Cloud.updateTask(ctx, "a", j("title" to "Rapat lab")); settle()
        val old = s; s = FakeServer(); for (t in LocalDb.TABLES) for (x in old.db.rows(t)) s.db.put(t, x); s.rev = old.rev + 1; s.edit("POST", "/v1/repeats", j("id" to "R", "title" to "Obat", "freq" to "day", "time" to "07:00", "start_date" to plus(1)))
        login(s.url); back(); assertEquals(10, Cloud.api(ctx)); assertEquals("Rapat lab", s.db.get("tasks", "a")!!.getString("title")); assertEquals(13, occ("R").size); assertTrue(rings().containsAll(listOf(t1 - 10 * minute, at(1, "06:50"))))
    }

    @Test fun jamTetapWIBDiZonaLain() {
        TimeZone.setDefault(TimeZone.getTimeZone("America/New_York")); offline(); val r = daily("Rapat WIB", "08:00"); settle()
        assertEquals(at(1, "08:00"), Cloud.blocks(ctx).first { it.taskId == occ(r).first().id }.startTs * 1000); assertEquals(at(1, "07:50"), ringAt().single())
    }
}
