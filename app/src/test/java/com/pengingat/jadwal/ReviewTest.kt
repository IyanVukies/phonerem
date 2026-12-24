package com.pengingat.jadwal

import android.app.AlarmManager
import android.app.Application
import android.app.NotificationManager
import android.content.Intent
import android.os.Looper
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
import java.util.concurrent.atomic.AtomicReference

/** Alarm, pindah dari 2.8, dan penerima siaran: kasus dari tinjauan 2.9. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReviewTest : TestKit() {
    private lateinit var s: FakeServer
    private val app get() = ctx as Application
    private val minute = 60_000L
    @Before fun up() { s = FakeServer(); login(s.url) }
    @After fun down() { s.fail = { null }; settle(); s.stop() }

    private fun soon(ms: Long) = (System.currentTimeMillis() + ms) / 1000 * 1000
    private fun alarms() = shadowOf(ctx.getSystemService(AlarmManager::class.java)).scheduledAlarms
    private fun ringAt() = alarms().filter { it.operation?.let { p -> shadowOf(p).savedIntent.component?.className } == AlarmReceiver::class.java.name }.map { it.triggerAtMs }
    private fun send(c: Class<*>, action: String? = null) { ctx.sendBroadcast(Intent(ctx, c).setAction(action)); shadowOf(Looper.getMainLooper()).idle() }
    private fun titles() = shadowOf(ctx.getSystemService(NotificationManager::class.java)).allNotifications.map { it.extras.getString("android.title") }

    @Test fun tundaanTaskYangDihapusAtauSelesaiTidakBerdering() {
        sync()
        val a = Cloud.createTask(ctx, "Rapat", null); Cloud.createBlock(ctx, a, soon(5 * minute), 60, 10); settle()
        val r = Scheduler.due(ctx).single(); assertEquals("Rapat", r.title)
        val at = soon(5 * minute); Scheduler.addSnoozes(ctx, listOf(r.copy(key = "snooze|1|${r.key}", triggerAt = at, isSnooze = true)))
        Scheduler.reschedule(ctx); assertEquals(listOf(at), ringAt())
        val u = Cloud.deleteTask(ctx, a); settle(); assertEquals("task sudah dihapus", emptyList<Long>(), ringAt())
        assertTrue(u.run(ctx)); settle(); assertEquals("diurungkan: tundaannya kembali", listOf(at), ringAt())
        Cloud.updateTask(ctx, a, j("status" to "done")); settle(); assertEquals("task sudah selesai", emptyList<Long>(), ringAt())
        Prefs(ctx).snoozes = Prefs(ctx).snoozes.map { it.copy(triggerAt = System.currentTimeMillis() - minute) }; Scheduler.reschedule(ctx)
        Cloud.updateTask(ctx, a, j("status" to "todo")); settle(); assertEquals("dibuka lagi setelah lewat: tidak mendadak berdering", emptyList<Long>(), ringAt())
    }

    @Test fun taskMenungguTidakBerderingLaluKembali() {
        sync()
        val a = Cloud.createTask(ctx, "Pasang rak", null); val t1 = soon(60 * minute); Cloud.createBlock(ctx, a, t1, 60, 10); settle()
        assertEquals(listOf(t1 - 10 * minute), ringAt())
        Cloud.updateTask(ctx, a, Chase.waitChanges("Pak Budi", "baut", Cloud.day(), null)); settle(); assertEquals("menunggu", emptyList<Long>(), ringAt())
        Cloud.updateTask(ctx, a, j("chase" to JSONObject.NULL)); settle(); assertEquals("selesai menunggu", listOf(t1 - 10 * minute), ringAt())
    }

    @Test fun loopSudahDihapusTaskOfflineTetapTersimpan() {
        s.edit("POST", "/v1/projects", j("id" to "loop-lama", "name" to "Lab", "color" to "#D97757")); sync()
        s.fail = { if (it.body?.optString("project_id") == "loop-lama") 422 to "Loop loop-lama tidak ada" else null }
        val a = Cloud.createTask(ctx, "Dibuat offline", "loop-lama"); settle()
        val t = Cloud.tasks(ctx).single { it.id == a }
        assertEquals("Dibuat offline", t.title); assertEquals(null, t.projectId)
    }

    @Test fun geserJadwalDitolakServerAlarmLamaDipasangLagi() {
        sync()
        val a = Cloud.createTask(ctx, "Kuis", null); val t1 = soon(60 * minute); Cloud.createBlock(ctx, a, t1, 60, 10); settle(); assertEquals(listOf(t1 - 10 * minute), ringAt())
        s.fail = { if (it.method == "PATCH") 422 to "jam tidak valid" else if (it.method == "GET") 503 to "mati" else null }
        Cloud.moveStale(ctx, Cloud.tasks(ctx).single(), Cloud.blocks(ctx).single(), soon(300 * minute)); settle()
        assertEquals(t1, Cloud.blocks(ctx).single().startTs * 1000); assertEquals(listOf(t1 - 10 * minute), ringAt())
    }

    @Test fun serverMenggantungTidakMenahanPemeriksaanSesiSelesai() {
        s.edit("POST", "/v1/tasks", j("id" to "a", "title" to "Baca paper")); val end = soon(3000)
        s.edit("POST", "/v1/blocks", j("id" to "b", "task_id" to "a", "start" to Cloud.iso(end - 3600_000), "end" to Cloud.iso(end))); sync()
        Thread.sleep(maxOf(0, end + 1100 - System.currentTimeMillis()))
        s.fail = { Thread.sleep(14_000); 503 to "" }
        send(StaleReceiver::class.java, Stale.A_CHECK)
        val t0 = System.currentTimeMillis(); while (titles().isEmpty() && System.currentTimeMillis() - t0 < 10_000) Thread.sleep(100)
        assertEquals("selesai dalam 10 detik walau server menggantung", listOf("“Baca paper” sudah?"), titles())
    }

    @Test fun naikDariVersi28LengkapDenganAntreanDanAlarm() {
        // cloud.json, daily/queue, dan pomodoro/queue persis seperti yang ditulis 2.8
        val start = soon(120 * minute)
        fun rows(vararg r: JSONObject) = JSONObject().apply { r.forEach { put(it.getString("id"), it) } }
        val n = null
        val task = j("id" to "a", "project_id" to n, "title" to "Rapat", "notes" to "", "status" to "todo", "due" to n, "estimate_min" to 60, "position" to 1.0, "priority" to n, "complexity" to n, "kind" to "work", "created_at" to 1, "updated_at" to 1, "rev" to 7, "deleted" to false)
        val block = j("id" to "b", "task_id" to "a", "title" to n, "start" to Cloud.iso(start), "end" to Cloud.iso(start + 3600_000), "start_ts" to start / 1000, "end_ts" to start / 1000 + 3600, "ring" to true, "ring_lead_min" to 10, "rev" to 8, "deleted" to false)
        fun sl(id: String, a: Long, w: Long?) = j("id" to id, "sleep_ts" to a, "wake_ts" to w, "actual_sleep_ts" to n, "actual_wake_ts" to n, "source" to "button")
        val hyd = j("id" to "h1", "ts" to 100, "sips" to 1, "ml_per_sip" to 20)
        File(ctx.filesDir, "cloud.json").writeText(JSONObject().put("rev", 40).put("syncedAt", 123L).put("projects", JSONObject()).put("tasks", rows(task)).put("subtasks", JSONObject()).put("blocks", rows(block)).put("focus", JSONObject())
            .put("hydration", rows(hyd)).put("sleep", rows(sl("s1", 1000, 9000), sl("m1", 100, 900))).put("prefs", rows(j("id" to "hydration.ml_per_sip", "value" to "30"))).toString())
        ctx.getSharedPreferences("daily", 0).edit().putString("queue", JSONArray(listOf(
            j("op" to "hyd_add", "body" to hyd), j("op" to "hyd_del", "id" to "h0"),
            j("op" to "sleep_start", "body" to j("id" to "s1", "ts" to 1000)), j("op" to "sleep_wake", "id" to "s1", "ts" to 9000), j("op" to "sleep_patch", "id" to "s1", "body" to j("actual_wake_ts" to 8000)),
            j("op" to "sleep_manual", "body" to j("id" to "m1", "sleep_ts" to 100, "wake_ts" to 900)), j("op" to "sleep_del", "id" to "s0"), j("op" to "pref", "key" to "hydration.ml_per_sip", "value" to 30))).toString()).commit()
        ctx.getSharedPreferences("pomodoro", 0).edit().putString("queue", JSONArray(listOf(j("id" to "and1", "task_id" to "a", "start_ts" to 1, "end_ts" to 1501, "minutes" to 25))).toString()).commit()
        val snooze = soon(30 * minute); Prefs(ctx).snoozes = listOf(Reminder("snooze|1|77|$start|10", snooze, 77, start, "Kuliah", "", 10, true))
        for (x in listOf("tasks" to task, "blocks" to block)) s.db.put(x.first, x.second); s.rev = 40
        s.fail = { 503 to "" }; online(false)
        send(BootReceiver::class.java, Intent.ACTION_MY_PACKAGE_REPLACED); settle()
        assertEquals(listOf(snooze), ringAt()); assertEquals(listOf(snooze, start - 10 * minute), Scheduler.candidates(ctx).map { it.triggerAt }); assertEquals("a", Scheduler.candidates(ctx).last().workTaskId)
        assertEquals(9, Cloud.pending(ctx)); assertEquals(1, Daily.sips(ctx).size); assertEquals(30, Daily.mlPerSip(ctx)); assertEquals(1, Cloud.focus(ctx).size); assertNull(Daily.activeSleep(ctx))
        online(true); s.fail = { null }; sync()
        assertEquals("", Cloud.notice(ctx)); assertEquals(0, Cloud.pending(ctx)); assertEquals(8000L, s.db.get("sleep", "s1")!!.getLong("actual_wake_ts")); assertNotNull(s.db.get("sleep", "m1")); assertNotNull(s.db.get("focus", "and1")); assertNotNull(s.db.get("hydration", "h1"))
        assertEquals(1, Cloud.blocks(ctx).size); assertEquals(listOf(snooze), ringAt())
    }

    @Test fun alarmSekaliSajaDanTanpaInternet() {
        s.fail = { 503 to "" }; online(false)
        val a = Cloud.createTask(ctx, "Offline", null); Cloud.createBlock(ctx, a, soon(5 * minute), 60, 10); settle()
        send(AlarmReceiver::class.java); val i = shadowOf(app).nextStartedService
        assertEquals(RingService::class.java.name, i.component!!.className); assertEquals("Offline", Reminder.listFromJson(i.getStringExtra("reminders")).single().title)
        send(AlarmReceiver::class.java); assertNull("tidak dobel", shadowOf(app).nextStartedService)
        online(true); s.fail = { null }; sync(); send(AlarmReceiver::class.java); assertNull("sesudah terkirim juga tidak dobel", shadowOf(app).nextStartedService)
    }

    @Test fun gantiZonaWaktuEpochBaruDanKeluar() {
        sync(); val t = soon(600 * minute); val d2 = day(2) // sebelum ganti zona: pukul 22 ke atas, di Jayapura sudah besok
        val a = Cloud.createTask(ctx, "Rapat", null); Cloud.createBlock(ctx, a, t, 60, 10); val w = Cloud.createTask(ctx, "Data", null); Cloud.updateTask(ctx, w, j("chase" to d2)); settle()
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Jayapura")); send(BootReceiver::class.java, Intent.ACTION_TIMEZONE_CHANGED); settle()
        assertEquals(listOf(t - 10 * minute), ringAt()); assertTrue(alarms().any { it.triggerAtMs == atMs(d2, 540) + 1000 })
        s.db.remove("blocks", Cloud.blocks(ctx).single().id); s.epoch = "e2"; sync(); assertEquals("sesi hilang di cadangan", emptyList<Long>(), ringAt())
        Cloud.createBlock(ctx, a, t, 60, 10); settle(); assertEquals(1, ringAt().size)
        Thread { Cloud.logout(ctx); Scheduler.reschedule(ctx) }.apply { start(); join() }; assertEquals(emptyList<Long>(), ringAt())
    }

    @Test fun banyakThreadTidakSalingMengunci() {
        sync(); val err = AtomicReference<Throwable>(); val a = Cloud.createTask(ctx, "x", null)
        val jobs = listOf<() -> Unit>({ Scheduler.reschedule(ctx) }, { Scheduler.due(ctx) }, { Cloud.createBlock(ctx, a, soon(500 * minute), 30, 10) }, { Chase.check(ctx); Stale.check(ctx) }, { Daily.addSip(ctx); Surfaces.refresh(ctx) }, { Cloud.api(ctx); Scheduler.skipNext(ctx) })
        val l = jobs.map { f -> Thread { try { repeat(15) { f() } } catch (e: Throwable) { err.set(e) } }.apply { isDaemon = true; start() } }
        l.forEach { it.join(60_000); assertFalse("macet: ${it.stackTrace.take(5)}", it.isAlive) }; assertNull(err.get()?.stackTraceToString(), err.get())
        settle(); sync(); assertEquals(0, Cloud.pending(ctx)); assertEquals(15, s.db.rows("blocks").size); assertEquals(15, s.db.rows("hydration").size)
    }

    @Test fun balasanKosongBukanTandaTerkirim() {
        sync(); s.fail = { if (it.method == "POST") 200 to "kosong" else null }
        val a = Cloud.createTask(ctx, "Jangan hilang", null); settle(); assertEquals(1, Cloud.pending(ctx))
        s.fail = { if (it.method == "POST") 404 to "kosong" else null }; sync(); assertEquals("404 tanpa isi bukan penolakan", 1, Cloud.pending(ctx)); assertEquals("", Cloud.notice(ctx))
        s.fail = { null }; sync(); assertEquals(0, Cloud.pending(ctx)); assertEquals("Jangan hilang", s.db.get("tasks", a)!!.getString("title"))
    }

    @Test fun berkasRusakTidakMembuatAplikasiMati() {
        sync(); Cloud.createTask(ctx, "Aman", null); settle(); Cloud.clearCache(ctx)
        File(ctx.filesDir, "cloud.json").writeText("{\"rev\":5,"); File(ctx.filesDir, "queue.json").writeText("[")
        assertEquals(0, Cloud.tasks(ctx).size); send(BootReceiver::class.java, Intent.ACTION_BOOT_COMPLETED); sync(); assertEquals(1, Cloud.tasks(ctx).size)
    }
}
