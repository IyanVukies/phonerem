package com.pengingat.jadwal

import android.app.AlarmManager
import android.app.NotificationManager
import android.content.ClipboardManager
import android.content.Intent
import android.view.View
import org.json.JSONObject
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
    @Before fun up() { s = FakeServer(); seed(s); login(s.url); sync(); assertEquals(10, Cloud.api(ctx)) }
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
        a.reviewSheet(sunday()); has(root(dialog()), "Task selesai"); tap(root(dialog()), "Lanjut"); has(root(dialog()), "hari tanpa langkah berikutnya"); look(root(dialog()), "tinjau"); dialog().dismiss()
        Cloud.updateTask(ctx, "tag", j("chase" to today)); settle(); a = home(); has(root(a), "Tag stiker 20 lembar sudah ada?"); assertFalse("kartu tagih tidak mencuri fokus", a.typing()); look(root(a), "tagih"); tap(root(a), "Tagih"); has(root(dialog()), "Salin pesan"); look(root(dialog()), "tagih_lembar"); dialog().dismiss()
        online(false); s.fail = { 503 to "" }; Cloud.updateTask(ctx, "rapat", j("status" to "doing")); Cloud.createTask(ctx, "Cek slide kick-off", "ong"); settle(); a = home(); has(root(a), "Tanpa internet."); tap(root(a), "Task"); has(root(a), "Belum terkirim"); has(root(a), "2 perubahan menunggu"); look(root(a), "offline")
        val m = Robolectric.buildActivity(MainActivity::class.java).setup().get(); settle(); has(root(m), "Data dan cadangan"); look(root(m), "pengaturan")
        assertEquals("masalah tata letak:\n" + bad.joinToString("\n"), 0, bad.size)
    }
    /** Minggu malam dan Senin project dibahas di Tinjauan: tandai sudah ditinjau supaya tes ini tidak tergantung hari. */
    private fun sudahDitinjau() { for (p in listOf("tps", "prop", "fs")) Plans.reviewed(ctx, p) }

    @Test fun hariIniPerluPerhatian() {
        sudahDitinjau()
        s.edit("PATCH", "/v1/tasks/meja", j("due" to day(-2))); s.edit("POST", "/v1/tasks", j("id" to "pen", "title" to "Review paper", "priority" to 1, "estimate_min" to 60)); s.edit("POST", "/v1/tasks", j("id" to "biasa", "title" to "Biasa saja"))
        s.block("lalu", "rapat", day(-1), 600, 60); s.edit("PATCH", "/v1/tasks/tag", j("chase" to today)); sync()
        val a = home(); until("project macet") { texts(root(a)).any { it.startsWith("Lihat ") && it.endsWith(" lagi") } }
        has(root(a), "sudah?"); has(root(a), "Tag stiker 20 lembar sudah ada?"); has(root(a), "Rapikan meja workstation"); assertFalse(texts(root(a)).contains("Biasa saja")); assertFalse(texts(root(a)).contains("Proposal tesis")); look(root(a), "hariini_perhatian")
        tap(root(a), texts(root(a)).first { it.startsWith("Lihat ") && it.endsWith(" lagi") }); has(root(a), "Proposal tesis"); has(root(a), "Pilih langkah"); look(root(a), "hariini_semua")
        has(root(a), "Penting, belum dijadwalkan"); has(root(a), "Review paper"); assertEquals("masalah tata letak:\n" + bad.joinToString("\n"), 0, bad.size)
        tap(root(a), "Pilih langkah"); has(root(dialog()), "Berikutnya apa?"); dialog().dismiss()
    }

    @Test fun pilihTaskSaatFokus() {
        val a = home(); a.focusSheet(); val d = dialog(); has(root(d), "Tes baca tag di rak"); has(root(d), "Fokus umum"); look(root(d), "fokus_pilih"); tap(root(d), "Tes baca tag di rak"); assertEquals("baca", Pomodoro.state(ctx).taskId); Pomodoro.stop(ctx)
        a.focusSheet(); tap(root(dialog()), "Fokus umum"); assertNull(Pomodoro.state(ctx).taskId); assertTrue(Pomodoro.state(ctx).active); Pomodoro.stop(ctx)
        val now = System.currentTimeMillis(); Cloud.createBlock(ctx, "stok", now - 300_000, 60, 10); settle(); org.robolectric.shadows.ShadowDialog.reset(); a.focusSheet()
        assertNull("sesi sedang jalan: tanpa bertanya", org.robolectric.shadows.ShadowDialog.getLatestDialog()); assertEquals("stok", Pomodoro.state(ctx).taskId); Pomodoro.stop(ctx); assertEquals(0, bad.size)
    }

    @Test fun cariTanpaInternet() {
        online(false); s.fail = { 503 to "" }; val a = home(); a.searchSheet(); val d = dialog(); edits(root(d))[0].setText("rfid"); has(root(d), "Milestone"); has(root(d), "Prototipe RFID"); look(root(d), "cari")
        edits(root(d))[0].setText("zzzz"); has(root(d), "Tidak ketemu"); edits(root(d))[0].setText("workstation"); tap(root(d), "Rapikan meja workstation"); assertTrue(edits(root(dialog())).any { it.text.toString() == "Rapikan meja workstation" }); assertEquals("masalah tata letak:\n" + bad.joinToString("\n"), 0, bad.size)
    }

    @Test fun gantiFasePomodoroBerbunyiSampaiDitutup() {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        fun ring() = nm.activeNotifications.firstOrNull { it.id == 22 }?.notification
        Pomodoro.start(ctx, null, ""); assertNull(ring()); ctx.getSharedPreferences("pomodoro", 0).let { p -> p.edit().putLong("start", p.getLong("start", 0) - 3_600_000).putLong("end", System.currentTimeMillis() - 1000).commit() }
        Pomodoro.onPhaseEnd(ctx); val n = ring()!!
         assertTrue("berulang", (n.flags and android.app.Notification.FLAG_INSISTENT) != 0); assertEquals(20_000L, n.timeoutAfter); assertEquals(listOf("Oke", "Lewati", "Stop"), n.actions.map { it.title.toString() })
        PomodoroReceiver().onReceive(ctx, Intent(Pomodoro.A_OK)); settle(); assertNull(ring()); assertTrue("Oke tidak menghentikan istirahat", Pomodoro.state(ctx).active); Pomodoro.stop(ctx)
    }

    @Test fun statusProjectDimintaSaatMasihMenghitungTidakHilang() {
        val now = System.currentTimeMillis(); val later = now + 10 * 86400_000L; var told = false
        until("hitungan awal") { Today.planStates(ctx, now) {}.any { it.first == "tps" && it.second != "macet" } }
        Today.planStates(ctx, now + 700_000) {}; Today.planStates(ctx, later) { told = true }
        until("layar kedua diberi tahu") { told }; until("status terbaru") { Today.planStates(ctx, later) {}.toMap()["tps"] == "macet" }
    }

    @Test fun cariTanpaLoopArsipDanLinkTanpaNama() {
        s.edit("POST", "/v1/plans/prop/notes", j("id" to "n4", "body" to "", "kind" to "link", "url" to "https://contoh.id/tanpa-nama")); s.edit("PATCH", "/v1/projects/lab", j("archived" to true)); sync()
        val a = home(); a.searchSheet(); val d = dialog(); edits(root(d))[0].setText("tanpa-nama"); has(root(d), "https://contoh.id/tanpa-nama")
        for (q in listOf("rfid", "workstation", "Lab TPS")) { edits(root(d))[0].setText(q); has(root(d), "Tidak ketemu") }
    }

    @Test fun mulaiFokusMendiamkanAlarmGantiFase() {
        val nm = ctx.getSystemService(NotificationManager::class.java); fun ring() = nm.activeNotifications.any { it.id == 22 }
        Pomodoro.start(ctx, null, ""); ctx.getSharedPreferences("pomodoro", 0).edit().putLong("end", System.currentTimeMillis() - 1000).commit(); Pomodoro.onPhaseEnd(ctx); assertTrue(ring())
        Pomodoro.start(ctx, "baca", "Tes baca tag di rak"); assertFalse("fokus baru sudah mulai, alarm lama harus diam", ring()); Pomodoro.stop(ctx)
    }

    @Test fun aturanTodaySamaDenganPC() {
        val c = JSONObject(java.io.File("../shared/today_cases.json").readText())
        fun JSONObject.l(k: String) = getJSONArray(k).let { a -> (0 until a.length()).map { a.getString(it) } }
        fun JSONObject.o(k: String) = getJSONArray(k).let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        fun t(o: JSONObject) = Cloud.Task(o.getString("id"), null, "x", "", o.getString("status"), if (o.has("due")) o.getString("due") else null, null, 0.0, 0, if (o.has("priority")) o.getInt("priority") else null, null, isWork = o.optString("kind") == "work", chase = if (o.has("chase")) o.getString("chase") else null)
        fun b(o: JSONObject) = Cloud.Block("b" + o.getLong("start_ts"), o.getString("task_id"), null, "", "", o.getLong("start_ts"), o.getLong("end_ts"), true, 10)
        for (x in c.o("attention")) { val u = x.l("urgent"); val r = Today.attention(x.o("tasks").map(::t), x.o("blocks").map(::b), x.getString("today"), x.getLong("now"), x.l("stale"), x.l("chase"), x.o("plans").map { it.getString("id") to it.getString("state") }) { it.id in u }
            assertEquals(x.l("items"), r.items.map { "${it.kind}:${it.id}" }); assertEquals(x.l("loose"), r.loose) }
        val f = c.getJSONObject("focus"); val ts = f.o("tasks").map(::t); val bs = f.o("blocks").map(::b)
        assertEquals(f.getString("running"), Today.running(ts, bs, f.getLong("now"))); assertNull(Today.running(ts, bs, 150_000)); assertEquals(f.l("picks"), Today.focusPicks(ts, bs, f.getLong("day_end")))
        val q = c.getJSONObject("search"); val rows = q.o("rows").map { Today.Row(it.getString("kind"), it.getString("id"), it.getString("title"), it.optString("more"), it.optBoolean("done")) }
        for (x in q.o("cases")) assertEquals(x.getString("q"), x.l("ids"), Today.search(rows, x.getString("q")).map { it.id })
    }

    private fun fine() = assertEquals("masalah tata letak:\n" + bad.joinToString("\n"), 0, bad.size)
    private fun save(d: android.app.Dialog) { (d as android.app.AlertDialog).getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick(); settle() }
    private fun occ() = Cloud.tasks(ctx).filter { it.repeatId != null }.sortedBy { it.repeatDate }

    /** Dari task biasa jadi berulang, ubah, daftar, lalu hentikan. */
    private fun repeatTour() {
        val a = home(); tap(root(a), "Task"); assertFalse(texts(root(a)).any { it.startsWith("Berulang (") })
        a.openTask(task("meja")); val d = dialog(); tap(root(d), "Ulangi: Tidak"); val r = dialog(); has(root(r), "Tiap minggu"); look(root(r), "ulangi")
        val now = Plan.dow(Repeat.today()); val other = Repeat.DAYS.first { it.first != now }
        tap(root(r), other.second); tap(root(r), "Lainnya"); tap(root(r), "+"); has(root(r), "Tiap 2 minggu di ${Repeat.dayNames(setOf(now, other.first))}"); look(root(r), "ulangi_lainnya"); tap(root(r), "−")
        tap(root(r), "Tiap bulan"); has(root(r), "Tiap bulan tanggal"); look(root(r), "ulangi_bulan"); tap(root(r), "Tiap minggu"); tap(root(r), "Pakai")
        val label = "Tiap ${Repeat.dayNames(setOf(now, other.first))}"; has(root(d), "Ulangi: $label"); look(root(d), "detail_ulangi"); assertEquals("belum disimpan", 0, Cloud.repeats(ctx).size); save(d); assertFalse(d.isShowing)
        assertEquals(1, Cloud.repeats(ctx).size); assertEquals("meja", occ().first().id); assertEquals(4, occ().size); assertEquals(1, s.db.rows("repeats").size)
        has(root(a), "↻ Rapikan meja workstation"); assertEquals("satu saja yang tampil", 1, texts(root(a)).count { it.contains("Rapikan meja") }); has(root(a), "Berulang (1)"); look(root(a), "task_berulang")
        // ubah judul: ditanya; lembar detail tetap terbuka sampai dijawab
        a.openTask(task("meja")); val e = dialog(); edits(root(e))[0].setText("Rapikan meja"); save(e); has(root(dialog()), "Ubah yang mana?"); assertTrue(e.isShowing); look(root(dialog()), "tanya_ubah")
        tap(root(dialog()), "Ini dan berikutnya"); settle(); assertFalse(e.isShowing); assertEquals(setOf("Rapikan meja"), occ().map { it.title }.toSet()); assertTrue(occ().none { it.repeatOwn })
        a.openTask(task("meja")); val f = dialog(); edits(root(f))[0].setText("Rapikan rak"); save(f); tap(root(dialog()), "Yang ini saja"); settle(); assertEquals("Rapikan rak", task("meja").title); assertTrue(task("meja").repeatOwn); assertEquals("Rapikan meja", occ()[1].title)
        // selesai: tidak bertanya, yang berikutnya tampil
        a.toggleDone(task("meja")); settle(); has(root(a), "↻ Rapikan meja"); assertEquals(occ()[1].id, Cloud.shown(ctx).first { it.repeatId != null && it.status != "done" }.id)
        tap(root(a), "Berulang (1)"); val l = dialog(); has(root(l), label); look(root(l), "berulang"); tap(root(l), "Jeda"); settle(); has(root(l), "Dijeda"); assertTrue(occ().none { it.status != "done" }); tap(root(l), "Lanjut"); settle(); assertEquals(4, occ().size)
        tap(root(l), "Ubah"); look(root(dialog()), "ubah_berulang"); edits(root(dialog()))[0].setText("Bersih-bersih"); tap(root(dialog()), "Simpan"); settle(); has(root(l), "Bersih-bersih"); l.dismiss()
        a.askDelete(occ()[1]); has(root(dialog()), "Hentikan pengulangan"); look(root(dialog()), "tanya_hapus"); val gone = occ()[1]; tap(root(dialog()), "Yang ini saja"); settle(); assertFalse(occ().any { it.id == gone.id }); assertEquals(setOf(gone.repeatDate), Cloud.repeats(ctx)[0].rule.skips)
        tap(root(a), "Urungkan"); settle(); assertTrue(occ().any { it.id == gone.id }); assertTrue(Cloud.repeats(ctx)[0].rule.skips.isEmpty())
        a.askDelete(gone); tap(root(dialog()), "Hentikan pengulangan"); settle(); assertEquals(listOf("meja"), occ().map { it.id }); assertEquals(0, Cloud.repeats(ctx).size); tap(root(a), "Urungkan"); settle(); assertEquals(4, occ().size)
        assertEquals("", Cloud.notice(ctx)); fine()
    }
    @Test fun berulang411() = repeatTour()
    @Test @Config(qualifiers = "w360dp-h1100dp-xhdpi") fun berulang360HurufBesar() { tag = "360x13"; RuntimeEnvironment.setFontScale(1.3f); repeatTour() }

    /** Peringatan, baris di atas jadwal, pengaturan. */
    private fun capTour() {
        s.block("p1", "rapat", day(2), 540, 300); s.block("p2", "meja", today, 0, 240); s.block("p3", "stok", today, 120, 180); Cloud.setPref(ctx, "cap.weekend", 360); sync()
        val a = home(); has(root(a), "2 sesi, 5 dari 6 jam"); look(root(a), "hariini_kapasitas")
        var got = 0L; val at = atMs(day(2), 900); a.withCap(at, 60) { got = it }; assertEquals("masih muat: langsung", at, got)
        a.withCap(at, 120) { got = it }; has(root(dialog()), "${prettyDay(day(2))} sudah 5 jam. Dengan ini jadi 7 dari 6 jam."); look(root(dialog()), "lewat_kapasitas"); tap(root(dialog()), "Pindah ke ${prettyDay(day(3))}"); assertEquals(atMs(day(3), 900), got)
        a.withCap(at, 120) { got = it }; tap(root(dialog()), "Tetap di sini"); assertEquals(at, got)
        assertTrue("slot usulan melewati hari penuh", Plans.Snap(ctx).slots(120, 6).none { it.date == day(2) })
        val m = Robolectric.buildActivity(MainActivity::class.java).setup().get(); settle(); has(root(m), "Kapasitas harian"); look(root(m), "pengaturan_kapasitas")
        edits(root(m)).filter { it.text.toString() == "6" }.let { assertEquals(2, it.size); it[0].setText("7,5"); it[1].setText("0") }; tap(root(m), "Simpan & jadwalkan ulang"); settle()
        assertEquals("450", s.db.get("prefs", "cap.weekday")!!.getString("value")); assertEquals(0, Plans.opts(ctx).capWeekend); fine()
    }
    @Test fun kapasitas411() = capTour()
    @Test @Config(qualifiers = "w360dp-h1100dp-xhdpi") fun kapasitas360HurufBesar() { tag = "360x13"; RuntimeEnvironment.setFontScale(1.3f); capTour() }

    private fun weekTour() {
        val sun = sunday(); fun f(id: String, task: String?, back: Int, min: Int) { val e = sun / 1000 - back * 86400; s.edit("POST", "/v1/focus", j("id" to id, "task_id" to task, "start_ts" to e - min * 60, "end_ts" to e, "minutes" to min)) }
        f("x1", "baca", 1, 150); f("x2", "suplai", 2, 50); f("x3", null, 3, 25); f("x4", "baca", 8, 90); s.db.put("tasks", LocalDb.copy(s.db.get("tasks", "rc")!!).put("done_at", sun - 86400_000L).put("rev", ++s.rev)); sync()
        val a = home(); a.reviewSheet(sun); val d = root(dialog())
        for (x in listOf("Task selesai", "1", "minggu lalu 0", "Fokus tercatat", "3 jam 45 mnt", "minggu lalu 1,5 jam", "Lab", "OnG", "Umum")) has(d, x); look(d, "tinjau_angka")
        assertTrue(texts(d).indexOf("Lab") < texts(d).indexOf("OnG") && texts(d).indexOf("OnG") < texts(d).indexOf("Umum"))
        tap(d, "Lanjut"); has(root(dialog()), "Tinjauan minggu ini"); has(root(dialog()), "Lewati"); assertNull("angka cukup sekali", Plans.numbers(ctx, sun)); fine()
    }
    @Test fun angkaMinggu411() = weekTour()
    @Test @Config(qualifiers = "w360dp-h1100dp-xhdpi") fun angkaMinggu360HurufBesar() { tag = "360x13"; RuntimeEnvironment.setFontScale(1.3f); weekTour() }

    @Test fun serverLamaMemberiTahuTaskBerulang() {
        settle(); s.stop(); s = FakeServer(repeats = false); seed(s); Cloud.clearCache(ctx); login(s.url); sync(); assertEquals(9, Cloud.api(ctx))
        val a = home(); a.openTask(task("meja")); tap(root(dialog()), "Ulangi: Tidak"); assertEquals("Server perlu di-update supaya task bisa diulang.", org.robolectric.shadows.ShadowToast.getTextOfLatestToast())
        edits(root(dialog()))[0].setText("Rapikan"); save(dialog()); assertEquals("Rapikan", s.db.get("tasks", "meja")!!.getString("title")); assertEquals(0, Cloud.pending(ctx)); assertEquals("", Cloud.notice(ctx))
    }

    /** Catat suara: tiap keadaan layarnya, dari kosong sampai tersimpan. */
    private fun voiceTour() {
        val mic = FakeSpeech(); Voice.speech = { mic }; shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        val a0 = home(); look(root(a0), "header_mikrofon"); a0.startActivity(Intent(ctx, VoiceActivity::class.java)); shadowOf(a0).nextStartedActivity
        val a = Robolectric.buildActivity(VoiceActivity::class.java).setup().get(); settle(); has(root(a), "Suara diproses layanan suara HP ini."); look(root(a), "suara_kosong")
        tap(root(a), "Rekam"); mic.ev!!.result("besok malam aku mau revisi bab 3 sekitar dua jam"); org.robolectric.shadows.ShadowLooper.idleMainLooper(12, java.util.concurrent.TimeUnit.SECONDS); mic.ev!!.partial("terus tiap Jumat sore kirim laporan"); settle()
        has(root(a), "Merekam 00.12"); has(root(a), "revisi bab 3 sekitar dua jam terus tiap Jumat"); look(root(a), "suara_merekam"); tap(root(a), "Selesai"); look(root(a), "suara_berhenti"); mic.ev!!.result("terus tiap Jumat sore kirim laporan mingguan ke klien, dan aku masih menunggu data suplai dari Pak Budi"); settle(); look(root(a), "suara_teks")
        val go = java.util.concurrent.CountDownLatch(1); s.voice = { go.await(); 504 to """{"detail":"AI tidak menjawab dalam 60 detik."}""" }
        tap(root(a), "Susun task"); has(root(a), "Menyusun task"); look(root(a), "suara_menyusun"); go.countDown(); until("galat") { texts(root(a)).contains("Coba lagi") }; has(root(a), "AI tidak menjawab dalam 60 detik."); look(root(a), "suara_galat")
        s.block("lain", "stok", day(2), 1200, 60); sync(); s.voice = { 200 to VoiceTest.reply(::day).toString() }; tap(root(a), "Coba lagi"); until("usulan") { texts(root(a)).contains("Cek dulu") }
        for (x in listOf("Revisi bab 3", "Proposal tesis · Kerja", "Cek: waktu, durasi", "Bentrok dengan “Program update stok”, 1 jam.", "↻ Tiap Jum, 16.00", "Menunggu Pak Budi: data suplai", "Kepentingan tinggi", "Simpan 4 task")) has(root(a), x); look(root(a), "suara_cek")
        tap(root(a), "Revisi bab 3"); look(root(dialog()), "suara_ubah"); tap(root(dialog()), "Selesai"); tap(root(a), "Data suplai pabrik"); has(root(dialog()), "Menunggu siapa"); look(root(dialog()), "suara_ubah_menunggu"); tap(root(dialog()), "Selesai")
        tap(root(a), "Kirim laporan mingguan"); has(root(dialog()), "Tiap Jum, 16.00"); look(root(dialog()), "suara_ubah_ulang"); tap(root(dialog()), "Selesai")
        tap(root(a), "Buang"); has(root(a), "“Revisi bab 3” dibuang"); has(root(a), "Simpan 3 task"); look(root(a), "suara_dibuang"); tap(root(a), "Simpan 3 task"); settle(); has(root(a), "3 task disimpan"); has(root(a), "Urungkan"); look(root(a), "suara_tersimpan")
        tap(root(a), "Urungkan"); settle(); has(root(a), "Diurungkan"); look(root(a), "suara_diurungkan"); fine()
    }
    @Test fun suara411() = voiceTour()
    @Test @Config(qualifiers = "w360dp-h1100dp-xhdpi") fun suara360() { tag = "360"; voiceTour() }
    @Test @Config(qualifiers = "w360dp-h1100dp-xhdpi") fun suara360HurufBesar() { tag = "360x13"; RuntimeEnvironment.setFontScale(1.3f); voiceTour() }
    @Test @Config(qualifiers = "w360dp-h640dp-xhdpi") fun suaraLayarPendek() { tag = "360x640x13"; RuntimeEnvironment.setFontScale(1.3f); voiceTour() }

    @Test @Config(qualifiers = "w360dp-h1100dp-xhdpi") fun suaraTanpaMikrofonAtauServerLama() {
        tag = "360x13"; RuntimeEnvironment.setFontScale(1.3f); Voice.speech = { null }; s.voice = null
        val a = Robolectric.buildActivity(VoiceActivity::class.java).setup().get(); until("status") { texts(root(a)).any { it.startsWith("Server perlu di-update") } }
        has(root(a), "HP ini tidak punya layanan suara."); look(root(a), "suara_tanpa_mikrofon"); fine()
    }

    @Test @Config(qualifiers = "w360dp-h1100dp-xhdpi") fun suaraIzinAlarmDanPeringatan() {
        tag = "360x13"; RuntimeEnvironment.setFontScale(1.3f); val mic = FakeSpeech(); Voice.speech = { mic }; val app = shadowOf(RuntimeEnvironment.getApplication()); val rec = android.Manifest.permission.RECORD_AUDIO; app.denyPermissions(rec)
        val a = Robolectric.buildActivity(VoiceActivity::class.java).setup().get(); settle(); tap(root(a), "Rekam"); a.onRequestPermissionsResult(7, arrayOf(rec), intArrayOf(-1)); has(root(a), "Buka izin aplikasi"); look(root(a), "suara_izin_ditolak")
        app.grantPermissions(rec); tap(root(a), "Rekam"); mic.ev!!.partial("besok pagi rapat"); Dictation.hush(); settle(); has(root(a), "karena alarm berbunyi"); look(root(a), "suara_kena_alarm")
        s.block("p", "rapat", day(2), 480, 300); sync(); s.voice = { 200 to VoiceTest.reply(::day).also { r -> r.getJSONArray("items").getJSONObject(3).put("start", "${day(-1)}T10:00") }.toString() }; tap(root(a), "Susun task"); until("usulan") { texts(root(a)).contains("Cek dulu") }
        has(root(a), "sudah 5 jam. Dengan ini jadi 7 dari 6 jam."); has(root(a), "Pindah ke ${prettyDay(day(3))}"); has(root(a), "Waktunya sudah lewat"); fun box(v: View): View? = if (v is android.widget.CheckBox) v else if (v is android.view.ViewGroup) (0 until v.childCount).reversed().firstNotNullOfOrNull { box(v.getChildAt(it)) } else null
        look(root(a), "suara_peringatan"); box(root(a))!!.performClick(); has(root(a), "Simpan 3 task"); look(root(a), "suara_tidak_dicentang"); fine()
    }

    private fun sunday() = Calendar.getInstance().apply { while (get(Calendar.DAY_OF_WEEK) != Calendar.SUNDAY) add(Calendar.DAY_OF_YEAR, -1); set(Calendar.HOUR_OF_DAY, 19) }.timeInMillis

    @Test fun lebar411() = tour()
    @Test @Config(qualifiers = "w360dp-h1100dp-xhdpi") fun perhatian360HurufBesar() { tag = "360x13"; RuntimeEnvironment.setFontScale(1.3f); hariIniPerluPerhatian() }
    @Test @Config(qualifiers = "w360dp-h1100dp-xhdpi") fun fokus360HurufBesar() { tag = "360x13"; RuntimeEnvironment.setFontScale(1.3f); pilihTaskSaatFokus() }
    @Test @Config(qualifiers = "w360dp-h1100dp-xhdpi") fun cari360HurufBesar() { tag = "360x13"; RuntimeEnvironment.setFontScale(1.3f); cariTanpaInternet() }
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
        assertTrue(Stale.list(ctx).any { it.task.id == "meja" }); val a = home(); has(root(a), "“Rapikan meja workstation” sudah?")
        Cloud.updateTask(ctx, "meja", Chase.waitChanges("Pak Budi", "", day(3), null)); settle()
        assertFalse(Stale.list(ctx).any { it.task.id == "meja" }); val b = home(); assertFalse(texts(root(b)).any { it.contains("Rapikan meja") }); tap(root(b), "Ringkasan"); assertFalse(texts(root(b)).any { it.contains("Rapikan meja") })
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
