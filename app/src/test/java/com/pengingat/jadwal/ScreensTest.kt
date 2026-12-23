package com.pengingat.jadwal

import android.app.AlarmManager
import android.app.NotificationManager
import android.content.ClipboardManager
import android.content.Intent
import android.view.View
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Calendar

/** Layar baru dengan data contoh rancangan; gambar di build/shots, tata letak diperiksa di 360dp, 411dp, dan huruf 1,3×. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h1100dp-xhdpi")
class ScreensTest : TestKit() {
    private lateinit var s: FakeServer
    private var tag = "411"
    @Before fun up() { s = FakeServer(); seed(s); login(s.url); sync(); assertEquals(9, Cloud.api(ctx)) }
    @After fun down() { settle(); s.stop() }

    private fun home() = Robolectric.buildActivity(HomeActivity::class.java).setup().get().also { settle() }
    private fun project(id: String) = Robolectric.buildActivity(ProjectActivity::class.java, Intent(ctx, ProjectActivity::class.java).putExtra("plan", id)).setup().get().also { settle() }
    private val bad = mutableListOf<String>()
    private fun look(v: View, name: String) { shot(v, "$name-$tag"); bad += problems(v).map { "$name-$tag: $it" } }
    private fun task(id: String) = Cloud.tasks(ctx).first { it.id == id }

    /** Semua layar sekali jalan. */
    private fun tour() {
        var a = home(); look(root(a), "hariini"); tap(root(a), "Task"); look(root(a), "task")
        has(root(a), "Lab TPS"); has(root(a), "Perlu dicek"); has(root(a), "Macet"); has(root(a), "Menunggu data suplai dari klien, tagih"); has(root(a), "Belum ada langkah berikutnya"); has(root(a), "Rapikan meja workstation")
        assertFalse(texts(root(a)).any { it == "Program update stok" })
        tap(root(a), "Lab"); look(root(a), "task_lab"); assertFalse(texts(root(a)).contains("Proposal tesis"))
        tap(root(a), "+ Project"); val np = dialog(); edits(root(np)).let { it[0].setText("Lab TPS 2"); it[1].setText("Desain rak"); it[2].setText("Prototipe RFID") }; look(root(np), "project_baru"); np.dismiss()
        tap(root(a), "Rapikan meja workstation"); val d = dialog(); tap(root(d), "Menunggu"); has(root(d), "Menunggu siapa"); look(root(d), "detail_task"); d.dismiss()
        tap(root(a), "Ringkasan"); look(root(a), "ringkasan"); tap(root(a), "Daily"); look(root(a), "daily")
        val b = project("tps"); look(root(b), "project")
        for (x in listOf("54 hari lagi", "Tes baca tag di rak", "Besok 19.00–21.00", "Prototipe RFID", "8 dari 20 jam", "Kurang", "Tag stiker dari tim", "Catatan (3)")) has(root(b), x)
        tap(root(b), "Perlu dicek"); has(root(dialog()), "Integrasi Digital TPS kurang"); look(root(dialog()), "kesehatan"); tap(root(dialog()), "Lihat pilihannya"); has(root(dialog()), "Mundurkan milestone ke"); look(root(dialog()), "tidak_muat"); dialog().dismiss()
        tap(root(b), "Prototipe RFID"); has(root(dialog()), "Belum dijadwalkan"); look(root(dialog()), "milestone"); tap(root(dialog()), "Cicil 10 jam sisanya"); has(root(dialog()), "Muat. Selesai"); look(root(dialog()), "cicil"); dialog().dismiss()
        tap(root(b), "+ Milestone"); look(root(dialog()), "milestone_baru"); dialog().dismiss()
        tap(root(b), "Atur project"); look(root(dialog()), "atur_project"); dialog().dismiss()
        tap(root(b), "Selesai"); has(root(dialog()), "Mantap. Berikutnya apa?"); has(root(dialog()), "Program update stok"); has(root(dialog()), "Lainnya"); look(root(dialog()), "berikutnya"); dialog().dismiss()
        tap(root(b), "Buka semua catatan"); has(root(b), "Alasan: lebih ramping untuk GAME 7"); has(root(b), "github.com"); look(root(b), "catatan")
        val t = Robolectric.buildActivity(TrashActivity::class.java).setup().get(); settle(); has(root(t), "Percobaan"); has(root(t), "Versi lain"); look(root(t), "sampah")
        a.reviewSheet(sunday()); has(root(dialog()), "hari tanpa langkah berikutnya"); look(root(dialog()), "tinjau"); dialog().dismiss()
        Cloud.updateTask(ctx, "tag", j("chase" to today)); settle(); a = home(); has(root(a), "Tag stiker 20 lembar sudah ada?"); assertFalse("kartu tagih tidak mencuri fokus", a.typing()); look(root(a), "tagih")
        online(false); s.fail = { 503 to "" }; Cloud.updateTask(ctx, "rapat", j("status" to "doing")); Cloud.createTask(ctx, "Cek slide kick-off", "ong"); settle(); a = home(); has(root(a), "Tanpa internet."); tap(root(a), "Task"); has(root(a), "Belum terkirim"); has(root(a), "2 perubahan menunggu"); look(root(a), "offline")
        val m = Robolectric.buildActivity(MainActivity::class.java).setup().get(); settle(); has(root(m), "Data dan cadangan"); look(root(m), "pengaturan")
        assertEquals("masalah tata letak:\n" + bad.joinToString("\n"), 0, bad.size)
    }
    private fun sunday() = Calendar.getInstance().apply { while (get(Calendar.DAY_OF_WEEK) != Calendar.SUNDAY) add(Calendar.DAY_OF_YEAR, -1); set(Calendar.HOUR_OF_DAY, 19) }.timeInMillis

    @Test fun lebar411() = tour()
    @Test @Config(qualifiers = "w360dp-h1100dp-xhdpi") fun lebar360() { tag = "360"; tour() }
    @Test @Config(qualifiers = "w360dp-h1100dp-xhdpi") fun lebar360HurufBesar() { tag = "360x13"; RuntimeEnvironment.setFontScale(1.3f); tour() }

    @Test fun selesaiLaluJadwalkanBerikutnya() {
        val b = project("tps"); tap(root(b), "Selesai"); assertEquals("done", task("baca").status)
        tap(root(dialog()), "Pasang pembaca di rak kedua"); tap(root(dialog()), "Jadwalkan"); settle()
        assertEquals(1, Cloud.blocks(ctx).count { it.taskId == "rak2" }); assertEquals("rak2", Plans.Snap(ctx).info("tps")!!.nextTask?.id); assertNotNull(s.db.rows("blocks").firstOrNull { it.optString("task_id") == "rak2" })
        has(root(b), "Pasang pembaca di rak kedua")
    }

    @Test fun taskLepasTidakPernahDitanyaBerikutnya() {
        val a = home(); org.robolectric.shadows.ShadowDialog.reset(); a.toggleDone(task("meja")); assertNull(org.robolectric.shadows.ShadowDialog.getLatestDialog()); assertEquals("done", task("meja").status)
    }

    @Test fun projectBaruCukupNamaDanLoop() {
        val a = home(); tap(root(a), "Task"); tap(root(a), "+ Project"); val d = dialog(); edits(root(d))[0].setText("Proposal Toyota"); tap(root(d), "Buat project"); assertTrue("Loop wajib", d.isShowing)
        tap(root(d), "OnG"); edits(root(d)).last().setText("Kirim email"); tap(root(d), "Buat project"); settle()
        val p = Cloud.plans(ctx).first { it.name == "Proposal Toyota" }; assertEquals("ong", p.loopId); assertEquals("ong", Cloud.tasks(ctx).first { it.title == "Kirim email" }.projectId); assertNotNull(s.db.get("plans", p.id))
        assertEquals(p.id, shadowOf(a).nextStartedActivity.getStringExtra("plan"))
    }

    @Test fun cicilPasangLaluUrungkan() {
        val b = project("tps"); val n = Cloud.blocks(ctx).size; b.cicil("m2"); tap(root(dialog()), "Pasang 5 sesi"); settle(); assertEquals(n + 5, Cloud.blocks(ctx).size); assertEquals(1, s.writes.count { it.path == "/v1/blocks/bulk" })
        val e = Plans.Snap(ctx).info("tps")!!.ms.first { it.m.id == "m2" }; assertEquals(0, e.effort.unscheduledMin)
        has(root(b), "5 sesi dipasang"); shot(root(b), "urungkan"); tap(root(b), "Urungkan"); settle(); assertEquals(n, Cloud.blocks(ctx).size); assertFalse(Cloud.tasks(ctx).any { it.title == "Prototipe RFID" }); assertEquals(n, s.db.rows("blocks").size)
    }

    @Test fun mundurkanMilestoneMenggeserYangSesudahnya() {
        val b = project("tps"); val x = Plans.Snap(ctx).info("tps")!!.ms.first { it.m.id == "m3" }; assertTrue(x.shortMin > 0); b.noFit(x.m, x, Plans.opts(ctx))
        tap(root(dialog()), texts(root(dialog())).first { it.startsWith("Mundurkan milestone") }); tap(root(dialog()), "Pakai pilihan ini")
        val ask = dialog() as android.app.AlertDialog; ask.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick(); settle()
        val ms = Cloud.milestones(ctx).associateBy { it.id }; val d = Plan.daysBetween(day(37), ms["m3"]!!.target!!); assertTrue(d > 0); assertEquals(day(47 + d), ms["m4"]!!.target); assertEquals("target project tetap", day(54), Cloud.plans(ctx).first { it.id == "tps" }.target)
    }

    @Test fun hapusTaskBisaDiurungkanDariBar() {
        val a = home(); a.act({ a.undoable(Cloud.deleteTask(a, "meja")) }); settle(); has(root(a), "Task “Rapikan meja workstation” dihapus"); shot(root(a), "bar_urungkan"); assertFalse(Cloud.tasks(ctx).any { it.id == "meja" })
        tap(root(a), "Urungkan"); settle(); assertTrue(Cloud.tasks(ctx).any { it.id == "meja" }); assertTrue(s.writes.last().path.endsWith("/restore")); assertFalse(texts(root(a)).contains("Urungkan"))
    }

    // ------------------------------------------------------------------ Menunggu

    @Test fun menungguTidakTelatTidakBasiTidakPrioritas() {
        Cloud.updateTask(ctx, "meja", j("due" to day(-3))); s.block("lalu", "meja", day(-1), 600, 60); sync()
        assertTrue(Stale.list(ctx).any { it.task.id == "meja" }); val a = home(); has(root(a), "Terlambat")
        Cloud.updateTask(ctx, "meja", Chase.waitChanges("Pak Budi", "", day(3), null)); settle()
        assertFalse(Stale.list(ctx).any { it.task.id == "meja" }); val b = home(); assertFalse(texts(root(b)).contains("Terlambat")); tap(root(b), "Ringkasan"); assertFalse(texts(root(b)).any { it.contains("Rapikan meja") })
        tap(root(b), "Task"); has(root(b), "Menunggu Pak Budi")
        Cloud.updateTask(ctx, "meja", j("status" to "done")); assertNull(task("meja").chase); assertNull(task("meja").waitingFor)
    }

    @Test fun notifikasiTagih() {
        val nm = ctx.getSystemService(NotificationManager::class.java); val sh = shadowOf(nm); nm.cancelAll()
        fun n() = nm.activeNotifications.filter { it.tag == "chase" }.map { it.notification }
        val nine = atMs(day(5), 540)
        Chase.check(ctx, nine - 60_000); assertEquals(0, n().size); assertTrue("dibangunkan jam 09.00", shadowOf(ctx.getSystemService(AlarmManager::class.java)).scheduledAlarms.any { it.triggerAtMs == nine + 1000 })
        Chase.check(ctx, nine); assertEquals(2, n().size); val x = n().first { it.extras.getString("android.title") == "Tag stiker 20 lembar sudah ada?" }
        assertEquals("Menunggu Tim Lab TPS sejak ${prettyDay(day(-2))}", x.extras.getString("android.text")); assertEquals(listOf("Sudah", "Tagih", "Nanti"), x.actions.map { it.title.toString() })
        nm.cancelAll(); Chase.check(ctx, nine + 60_000); assertEquals("sekali saja", 0, n().size)

        // Tagih: pesan disalin, tanggal tagih mundur 3 hari kerja
        Cloud.updateTask(ctx, "tag", j("chase" to today)); settle(); assertEquals(listOf("tag"), Chase.due(ctx).map { it.id })
        ChaseReceiver().onReceive(ctx, Intent(Chase.A_TAGIH).putExtra("task", "tag")); settle()
        assertEquals("Halo, mau cek tag stiker 20 lembar, sudah ada kabar belum ya?", ctx.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString())
        assertEquals(Plan.addWorkdays(today, 3), task("tag").chase); assertEquals(1, task("tag").chaseCount); assertEquals(1, s.db.get("tasks", "tag")!!.getInt("chase_count"))

        // Nanti: diam 3 jam
        Cloud.updateTask(ctx, "tag", j("chase" to today)); settle(); ChaseReceiver().onReceive(ctx, Intent(Chase.A_LATER).putExtra("task", "tag")); settle()
        assertTrue(Chase.isLater(ctx, task("tag"))); assertEquals(0, n().size); val h = home(); assertFalse(texts(root(h)).any { it == "Tag stiker 20 lembar sudah ada?" })

        // Sudah: kembali ke daftar kerja, lalu ditanya kapan
        val a = Robolectric.buildActivity(HomeActivity::class.java, Intent(ctx, HomeActivity::class.java).putExtra(Chase.X_ARRIVED, "tag")).setup().get(); settle()
        assertFalse(task("tag").waiting); assertEquals(0, task("tag").chaseCount); has(root(dialog()), "Kapan dikerjakan?"); assertNotNull(a)
    }

    @Test fun setMenungguDariDetailTask() {
        val a = home(); a.openTask(task("meja")); val d = dialog() as android.app.AlertDialog; tap(root(d), "Menunggu"); edits(root(d)).first { it.hint == "Mis. Tim Lab" }.setText("Bu Sari")
        d.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick(); settle(); val t = task("meja"); assertTrue(t.waiting); assertEquals("Bu Sari", t.waitingFor); assertEquals(Plan.addWorkdays(today, 3), t.chase); assertEquals(today, t.waitingSince)
        a.openTask(t); val e = dialog() as android.app.AlertDialog; tap(root(e), "Belum"); e.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick(); settle(); assertFalse(task("meja").waiting); assertNull(task("meja").waitingFor)
    }

    @Test fun tinjauanHanyaMingguMalamSampaiSenin() {
        fun at(d: Int, h: Int) = Calendar.getInstance().apply { while (get(Calendar.DAY_OF_WEEK) != d) add(Calendar.DAY_OF_YEAR, 1); set(Calendar.HOUR_OF_DAY, h) }.timeInMillis
        assertNull(Plans.reviewKey(at(Calendar.SUNDAY, 17))); assertNotNull(Plans.reviewKey(at(Calendar.SUNDAY, 18))); assertNotNull(Plans.reviewKey(at(Calendar.MONDAY, 23))); assertNull(Plans.reviewKey(at(Calendar.TUESDAY, 1)))
        val now = sunday(); assertEquals(listOf("tps", "prop").sorted(), Plans.review(ctx, Plans.Snap(ctx, now)).map { it.p.id }.sorted())
        Plans.reviewed(ctx, "prop", now); assertEquals(listOf("tps"), Plans.review(ctx, Plans.Snap(ctx, now)).map { it.p.id })
    }

    @Test fun selesaiDariNotifikasiDitanyaSaatDibuka() {
        StaleReceiver().onReceive(ctx, Intent(Stale.A_DONE).putExtra(Stale.X_TASK, "baca").putExtra(Stale.X_BLOCK, "b1")); settle(); assertEquals("done", s.db.get("tasks", "baca")!!.getString("status"))
        home(); has(root(dialog()), "Mantap. Berikutnya apa?")
    }
}
