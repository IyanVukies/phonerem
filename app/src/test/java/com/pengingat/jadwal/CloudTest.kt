package com.pengingat.jadwal

import android.app.AlarmManager
import android.app.NotificationManager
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

/** Jalur tulis: antrean tersimpan, urutan, rebase, offline, Urungkan, server lama, pemantauan. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CloudTest : TestKit() {
    private lateinit var s: FakeServer
    @Before fun up() { s = FakeServer(); s.edit("POST", "/v1/projects", j("id" to "lab", "name" to "Lab")); login(s.url); sync(); assertEquals(10, Cloud.api(ctx)); s.log.clear() }
    @After fun down() { settle(); s.stop() }
    private fun offline() { online(false); s.fail = { 503 to "mati" } }
    private fun back() { online(true); s.fail = { null }; sync() }
    private fun title(id: String) = Cloud.tasks(ctx).firstOrNull { it.id == id }?.title
    /** Proses mati lalu hidup lagi: baca ulang semuanya dari berkas. */
    private fun restart() { File(ctx.filesDir, "cloud.json").let { it.setLastModified(it.lastModified() - 5000) } }

    @Test fun buatUbahHapusTanpaInternetLaluTerkirimBerurutan() {
        offline()
        val a = Cloud.createTask(ctx, "Olah data", "lab"); Cloud.updateTask(ctx, a, j("title" to "Olah data SPBU")); Cloud.createSubtask(ctx, a, "Bersihkan")
        val mulai = System.currentTimeMillis() / 1000 * 1000 + 3600_000; Cloud.createBlock(ctx, a, mulai, 90, 10)
        val b = Cloud.createTask(ctx, "Sementara", null); Cloud.deleteTask(ctx, b); settle()
        assertEquals("Olah data SPBU", title(a)); assertNull(title(b)); assertEquals(6, Cloud.pending(ctx)); assertEquals(90, Cloud.tasks(ctx).first { it.id == a }.estimateMin)
        assertTrue("alarm terpasang walau offline", shadowOf(ctx.getSystemService(AlarmManager::class.java)).scheduledAlarms.any { it.triggerAtMs == mulai - 600_000 })
        restart(); assertEquals("bertahan setelah proses mati", 6, Cloud.pending(ctx)); assertEquals("Olah data SPBU", title(a)); assertNull(title(b))
        s.log.clear(); back()
        assertEquals(listOf("POST /v1/tasks", "PATCH /v1/tasks/$a", "POST /v1/tasks/$a/subtasks", "POST /v1/blocks", "POST /v1/tasks", "DELETE /v1/tasks/$b"), s.writes.map { it.method + " " + it.path.substringBefore('?') })
        assertEquals(0, Cloud.pending(ctx)); assertEquals("Olah data SPBU", s.db.get("tasks", a)!!.getString("title")); assertNull(s.db.get("tasks", b))
        assertEquals("Olah data SPBU", title(a)); assertEquals(1, Cloud.subtasks(ctx).size); assertEquals(1, Cloud.blocks(ctx).size)
    }

    @Test fun syncTidakMenimpaYangBelumTerkirim() {
        val a = Cloud.createTask(ctx, "Awal", "lab"); settle()
        s.fail = { if (it.method == "PATCH") 503 to "sibuk" else null }
        Cloud.updateTask(ctx, a, j("title" to "Dari HP")); settle(); assertEquals(1, Cloud.pending(ctx))
        s.edit("PATCH", "/v1/tasks/$a", j("title" to "Dari PC", "notes" to "catatan PC")); s.edit("POST", "/v1/tasks", j("id" to "pc", "title" to "Baru di PC"))
        Thread { Cloud.sync(ctx) }.apply { start(); join() }
        assertEquals("Dari HP", title(a)); assertEquals("catatan PC", Cloud.tasks(ctx).first { it.id == a }.notes); assertEquals("Baru di PC", title("pc"))
        restart(); assertEquals("Dari HP", title(a))
        back(); assertEquals("Dari HP", s.db.get("tasks", a)!!.getString("title"))
        assertTrue("base_rev = versi yang dilihat HP", s.writes.last { it.method == "PATCH" }.path.contains("base_rev="))
    }

    @Test fun epochBergantiAmbilUlangTanpaKehilanganAntrean() {
        s.edit("POST", "/v1/tasks", j("id" to "hilang", "title" to "Dibuat setelah cadangan")); sync(); assertNotNull(title("hilang"))
        offline(); val a = Cloud.createTask(ctx, "Belum terkirim", "lab"); settle()
        // server dipulihkan ke cadangan lama: baris hilang tanpa penanda hapus, rev lebih besar, epoch baru
        s.db.remove("tasks", "hilang"); s.epoch = "e2"; s.rev += 50; s.fail = { if (it.method == "GET") null else 503 to "" }
        Thread { Cloud.sync(ctx) }.apply { start(); join() }
        assertNull(title("hilang")); assertEquals("Belum terkirim", title(a)); assertEquals(1, Cloud.pending(ctx)); assertEquals("/v1/sync?since=0", s.log.last().path)
        back(); assertNotNull(s.db.get("tasks", a)); assertFalse("epoch sama: cukup perubahan baru", s.log.last().path.endsWith("since=0"))
    }

    @Test fun pulihkanYangInduknyaMasihTerhapusMenampilkanPesan() {
        s.fail = { if (it.path.endsWith("/restore")) 409 to "Pulihkan Project “Lab TPS” dulu" else null }; Cloud.restoreBatch(ctx, "b9", "Tag stiker"); settle()
        assertEquals(0, Cloud.pending(ctx)); assertTrue(Cloud.notice(ctx), Cloud.notice(ctx).contains("Pulihkan Project “Lab TPS” dulu"))
    }

    @Test fun balasanHilangTidakDobel() {
        var n = 0
        s.fail = { if (it.method == "POST" && n++ < 2) 0 to "putus" else null }
        val a = Cloud.createTask(ctx, "Sekali saja", "lab"); settle(); assertEquals(1, Cloud.pending(ctx))
        sync(); assertEquals(0, Cloud.pending(ctx)); assertEquals(1, Cloud.tasks(ctx).count { it.title == "Sekali saja" }); assertEquals("kiriman ulang memakai id yang sama", 3, s.writes.count { it.body?.optString("id") == a })
    }

    @Test fun ditolakServerDibuangDanDiberiTahu() {
        s.fail = { if (it.body?.optString("title") == "Salah") 422 to "judul tidak boleh" else null }
        val a = Cloud.createTask(ctx, "Salah", "lab"); val b = Cloud.createTask(ctx, "Benar", "lab"); settle()
        assertNull(title(a)); assertEquals("Benar", title(b)); assertEquals(0, Cloud.pending(ctx)); assertTrue(Cloud.notice(ctx), Cloud.notice(ctx).contains("“Salah” ditolak server: judul tidak boleh"))
        restart(); assertTrue(Cloud.notice(ctx).isNotEmpty()); Cloud.clearNotice(ctx); assertEquals("", Cloud.notice(ctx))
    }

    @Test fun sesiBerakhirAntreanDanAlarmTetapAda() {
        val a = Cloud.createTask(ctx, "Rapat", "lab"); Cloud.createBlock(ctx, a, System.currentTimeMillis() + 3600_000, 60, 10); settle()
        s.fail = { 401 to "Token tidak valid" }
        Cloud.updateTask(ctx, a, j("title" to "Rapat besar")); settle()
        assertFalse(Cloud.loggedIn(ctx)); assertEquals(1, Cloud.pending(ctx)); assertEquals("Rapat besar", Scheduler.candidates(ctx).single().title)
        s.fail = { null }; Thread { Cloud.login(ctx, s.url, "tegar", "x") }.apply { start(); join() }; sync()
        assertEquals("Rapat besar", s.db.get("tasks", a)!!.getString("title")); assertEquals(0, Cloud.pending(ctx))
    }

    @Test fun urungkan() {
        val a = Cloud.createTask(ctx, "Beli kabel", "lab"); Cloud.createSubtask(ctx, a, "Jumper"); Cloud.createBlock(ctx, a, System.currentTimeMillis() + 3600_000, 60, 10); settle()
        // belum terkirim: hapusnya dibatalkan saja
        offline(); s.log.clear()
        val b = Cloud.createTask(ctx, "Lokal", null); val u0 = Cloud.deleteTask(ctx, b); settle(); assertNull(title(b)); assertTrue(u0.run(ctx)); settle(); assertEquals("Lokal", title(b))
        back(); assertTrue(s.writes.none { it.method == "DELETE" && it.path.contains(b) })
        // sudah terkirim: lewat Tempat sampah, dan langsung kembali di HP
        val u = Cloud.deleteTask(ctx, a); settle(); assertNull(title(a)); assertTrue(Cloud.blocks(ctx).isEmpty()); assertNull(s.db.get("tasks", a))
        val batch = s.writes.last { it.method == "DELETE" }.path.substringAfter("batch=")
        s.fail = { 503 to "" }; assertTrue(u.run(ctx)); settle(); assertEquals("Beli kabel", title(a)); assertEquals(1, Cloud.blocks(ctx).size); assertEquals(1, Cloud.subtasks(ctx).size)
        s.fail = { null }; sync(); assertEquals("/v1/trash/$batch/restore", s.writes.last().path)
        // Loop dihapus, task disimpan: tautannya kembali
        val v = Cloud.deleteProject(ctx, "lab", false); settle(); assertNull(Cloud.tasks(ctx).first { it.id == b || it.id == a }.projectId)
        s.fail = { 503 to "" }; assertTrue(v.run(ctx)); assertEquals("lab", Cloud.tasks(ctx).first { it.id == a }.projectId)
    }

    @Test fun antreanLamaDailyDanPomodoroDipindahkan() {
        Cloud.clearCache(ctx)
        ctx.getSharedPreferences("daily", 0).edit().putString("queue", JSONArray(listOf(
            j("op" to "hyd_add", "body" to j("id" to "h1", "ts" to 100, "sips" to 1, "ml_per_sip" to 20)), j("op" to "sleep_start", "body" to j("id" to "s1", "ts" to 200)),
            j("op" to "sleep_wake", "id" to "s1", "ts" to 900), j("op" to "pref", "key" to "hydration.target_ml", "value" to 2500))).toString()).commit()
        ctx.getSharedPreferences("pomodoro", 0).edit().putString("queue", JSONArray(listOf(j("id" to "f1", "task_id" to null, "start_ts" to 1, "end_ts" to 1501, "minutes" to 25))).toString()).commit()
        assertEquals(5, Cloud.pending(ctx)); assertEquals(1, Daily.sips(ctx).size); assertEquals(900L, Daily.sleeps(ctx).single().wakeTs); assertEquals(2500, Daily.targetMl(ctx)); assertEquals(1, Cloud.focus(ctx).size)
        assertNull(ctx.getSharedPreferences("daily", 0).getString("queue", null)); s.log.clear(); sync()
        assertEquals(listOf("/v1/hydration", "/v1/sleep/start", "/v1/sleep/s1/wake", "/v1/prefs/hydration.target_ml", "/v1/focus"), s.writes.map { it.path }); assertEquals(0, Cloud.pending(ctx))
    }

    @Test fun cacheVersiLamaTetapTampilLaluDiunduhUlang() {
        val o = JSONObject().put("rev", 77).put("tasks", j("a" to j("id" to "a", "title" to "Lama", "status" to "todo")))
        for (t in listOf("projects", "subtasks", "blocks", "focus", "hydration", "sleep", "prefs")) o.put(t, JSONObject())
        File(ctx.filesDir, "cloud.json").writeText(o.toString())
        assertEquals("Lama", title("a")); assertEquals(0L, Cloud.rev(ctx)); s.edit("POST", "/v1/tasks", j("id" to "a", "title" to "Baru")); sync(); assertEquals("Baru", title("a"))
    }

    @Test fun serverLamaTidakKehilanganApaApa() {
        s.stop(); s = FakeServer(new = false); s.edit("POST", "/v1/projects", j("id" to "lab", "name" to "Lab")); Cloud.clearCache(ctx); login(s.url); sync(); assertEquals(8, Cloud.api(ctx))
        val p = Cloud.createPlan(ctx, "Lab TPS", "lab", null, emptyList()); val t = Cloud.createTask(ctx, "Langkah", "lab", p); val biasa = Cloud.createTask(ctx, "Biasa", "lab"); settle()
        assertEquals("yang butuh server baru ditahan, yang lain jalan", 2, Cloud.pending(ctx)); assertNotNull(s.db.get("tasks", biasa)); assertNull(s.db.get("tasks", t)); assertTrue(Cloud.unsentNew(ctx)); assertEquals("Langkah", title(t))
        assertTrue(s.writes.none { it.path.startsWith("/v1/plans") })
        // server lama tidak punya tempat sampah: hapus ditahan selama Urungkan tampil
        val u = Cloud.deleteTask(ctx, biasa); settle(); assertNull(title(biasa)); assertNotNull(s.db.get("tasks", biasa)); assertTrue(u.run(ctx)); assertEquals("Biasa", title(biasa))
        // server di-update: semuanya terkirim berurutan
        val rows = s; s = FakeServer(); s.edit("POST", "/v1/projects", j("id" to "lab", "name" to "Lab")); s.rev = rows.rev + 5; login(s.url); sync(); sync()
        assertEquals(0, Cloud.pending(ctx)); assertNotNull(s.db.get("plans", p)); assertEquals(p, s.db.get("tasks", t)!!.getString("plan_id"))
    }

    @Test fun dariBanyakThreadTidakAdaYangHilang() {
        offline(); (0 until 8).map { k -> Thread { repeat(10) { Daily.addSip(ctx); Cloud.createTask(ctx, "t$k-$it", null); Cloud.tasks(ctx) } } }.onEach { it.start() }.forEach { it.join() }; settle()
        assertEquals(160, Cloud.pending(ctx)); assertEquals(80, Daily.sips(ctx).size); restart(); assertEquals(80, Cloud.tasks(ctx).size); back(); assertEquals(0, Cloud.pending(ctx)); assertEquals(80, s.db.rows("tasks").size)
    }

    @Test fun pemantauanServer() {
        val nm = shadowOf(ctx.getSystemService(NotificationManager::class.java)); val t0 = System.currentTimeMillis()
        fun titles() = nm.allNotifications.map { it.extras.getString("android.title") }
        Guard.failed(ctx, t0); Guard.failed(ctx, t0 + 4 * 60_000); assertEquals(emptyList<String>(), titles())
        online(false); Guard.failed(ctx, t0 + 9 * 60_000); assertEquals("tanpa internet bukan salah server", emptyList<String>(), titles())
        online(true); Guard.failed(ctx, t0 + 10 * 60_000); assertEquals(listOf("Server Timeloo tidak menjawab"), titles()); Guard.failed(ctx, t0 + 30 * 60_000); assertEquals(1, nm.size())
        Guard.alive(ctx); assertEquals(0, nm.size())
        Guard.setEnabled(ctx, false); Guard.failed(ctx, t0); Guard.failed(ctx, t0 + 3600_000); assertEquals(0, nm.size())
        val d = 86400L; val now = t0 / 1000
        assertNull(Guard.lateBackup(j("last_local" to null, "last_offsite" to null, "offsite_configured" to false), t0)); assertNull(Guard.lateBackup(j("last_local" to now - d, "last_offsite" to now - 9 * d, "offsite_configured" to false), t0))
        assertEquals("Cadangan di luar VPS terlambat", Guard.lateBackup(j("last_local" to now, "last_offsite" to now - 4 * d, "offsite_configured" to true), t0)?.first); assertEquals("Cadangan server terlambat", Guard.lateBackup(j("last_local" to now - 4 * d, "offsite_configured" to false), t0)?.first)
    }
}
