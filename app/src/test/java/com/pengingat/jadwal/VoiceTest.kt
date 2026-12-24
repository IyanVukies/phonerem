package com.pengingat.jadwal

import android.Manifest
import android.content.pm.PackageManager
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.EditText
import org.json.JSONArray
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
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Catat dengan suara: dikte menyambung, jawaban server yang aneh, draf, simpan, urungkan. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h1100dp-xhdpi")
class VoiceTest : TestKit() {
    companion object {
        fun o(vararg kv: Pair<String, Any?>) = JSONObject().apply { for ((k, v) in kv) put(k, v ?: JSONObject.NULL) }
        fun items(vararg i: JSONObject) = JSONObject().put("items", JSONArray(i.toList())).put("note", "")
        fun reply(day: (Int) -> String) = items(
            o("title" to "Revisi bab 3", "notes" to "", "project_id" to "tesis", "plan_id" to "prop", "kind" to "work", "priority" to 2, "estimate_min" to 120, "due" to null, "start" to "${day(2)}T19:00", "repeat" to null, "waiting" to null, "unsure" to JSONArray(listOf("start", "estimate")), "quote" to "lusa malam aku mau revisi bab 3 sekitar dua jam"),
            o("title" to "Kirim laporan mingguan", "project_id" to "ong", "kind" to "reminder", "estimate_min" to 30, "repeat" to o("freq" to "week", "every" to 1, "days" to JSONArray(listOf(5)), "month_day" to null, "time" to "16:00", "start_date" to day(0), "until" to null), "unsure" to JSONArray(), "quote" to "tiap Jumat sore kirim laporan mingguan ke klien"),
            o("title" to "Data suplai pabrik", "project_id" to "ong", "kind" to "reminder", "waiting" to o("for" to "Pak Budi", "what" to "data suplai", "chase" to day(3)), "quote" to "masih menunggu data suplai dari Pak Budi"),
            o("title" to "Daftar seminar nasional", "kind" to "reminder", "priority" to 1, "due" to day(10), "unsure" to JSONArray(listOf("loop"))))
    }
    private lateinit var s: FakeServer
    private val mic = FakeSpeech()
    @Before fun up() { s = FakeServer(); seed(s); login(s.url); sync(); Voice.speech = { mic }; shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.RECORD_AUDIO) }
    @After fun down() { settle(); s.stop() }

    private fun open(): ActivityController<VoiceActivity> = Robolectric.buildActivity(VoiceActivity::class.java).setup().also { settle() }
    private fun later(ms: Long) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)
    private fun edit(a: VoiceActivity): EditText = edits(root(a))[0]
    private fun boxes(v: View): List<CheckBox> = if (v is CheckBox) listOf(v) else if (v is ViewGroup) (0 until v.childCount).flatMap { boxes(v.getChildAt(it)) } else emptyList()
    private fun posts() = s.writes.filter { !it.path.startsWith("/v1/voice") }
    private fun propose(vararg i: JSONObject): VoiceActivity = open().get().also { a -> if (i.isNotEmpty()) s.voice = { 200 to items(*i).toString() } else s.voice = { 200 to reply(::day).toString() }
        edit(a).setText("teks"); tap(root(a), "Susun task"); until("usulan") { texts(root(a)).contains("Cek dulu") } }

    // ------------------------------------------------------------------ dikte

    private class Heard { var text = ""; var end: String? = "belum" }
    private fun dict(seg: Boolean = false, hd: Heard = Heard()) = Dictation(mic, seg, { hd.text = Voice.join(hd.text, it) }, {}) { hd.end = it } to hd

    @Test fun sesiDisambungTanpaHilangAtauDobel() {
        val (d, h) = dict(); d.start(); val old = mic.ev!!
        old.partial("satu"); old.result("satu dua"); assertEquals("satu dua", h.text); old.result("satu dua"); old.partial("hantu"); assertEquals("kabar sesi lama diabaikan", "", d.partial)
        later(100); assertEquals(2, mic.starts.size); later(3000); mic.ev!!.error(7); later(100); assertEquals("hening: dengarkan lagi", 3, mic.starts.size)
        mic.ev!!.partial("tiga empat"); mic.ev!!.error(7); assertEquals("hasil sementara tidak hilang", "satu dua tiga empat", h.text); later(100)
        mic.ev!!.partial("lima"); mic.ev!!.result(""); assertEquals("satu dua tiga empat lima", h.text); later(100)
        mic.ev!!.partial("enam"); d.stop(); assertEquals(Dictation.State.STOPPING, d.state); assertEquals(1, mic.stops); mic.ev!!.result("enam tujuh")
        assertEquals("satu dua tiga empat lima enam tujuh", h.text); assertNull(h.end); assertEquals(Dictation.State.IDLE, d.state); val n = mic.starts.size; later(5000); assertEquals("tidak merekam lagi", n, mic.starts.size)
    }
    @Test fun sesiBersegmen() {
        val (d, h) = dict(true); d.start(); assertTrue(mic.starts[0]); mic.ev!!.partial("a"); mic.ev!!.segment("a b"); mic.ev!!.partial("c"); mic.ev!!.segment("c d"); assertEquals("a b c d", h.text)
        mic.ev!!.result("a b c d e"); assertEquals("teks penuh dikirim ulang di akhir", "a b c d e", h.text); later(100); assertTrue("tetap bersegmen", mic.starts.last())
        mic.ev!!.partial("f"); mic.ev!!.end(); assertEquals("a b c d e f", h.text); later(100); d.stop(); mic.ev!!.segment("g"); mic.ev!!.end(); assertEquals("a b c d e f g", h.text); assertNull(h.end)
    }
    @Test fun mesinTanpaSegmenPindahKeCaraBiasa() {
        val (d, h) = dict(true); d.start(); mic.ev!!.error(5); later(100); assertEquals(listOf(true, false), mic.starts); mic.ev!!.result("halo"); later(100); assertEquals("halo", h.text); assertEquals(Dictation.State.REC, d.state); d.abort(null)
        val (e, g) = dict(true); e.start(); mic.ev!!.result("apa kabar"); later(100); assertFalse("menjawab cara biasa", mic.starts.last()); assertEquals("apa kabar", g.text); e.abort(null)
    }
    @Test fun galatTerusMenerusBerhentiDenganPenjelasan() {
        val (d, h) = dict(); mic.onStart = { it.error(2) }; d.start(); later(10_000); assertEquals(Dictation.State.IDLE, d.state); assertTrue(h.end!!.contains("butuh internet")); assertEquals(5, mic.starts.size)
        mic.onStart = { it.error(7) }; val (e, g) = dict(); e.start(); later(10_000); assertEquals("mesin menolak terus: jangan berputar selamanya", Dictation.State.IDLE, e.state); assertTrue(g.end!!.contains("berhenti menjawab"))
        mic.onStart = { it.error(12) }; val (f, k) = dict(); f.start(); assertTrue(k.end!!.contains("bahasa Indonesia"))
    }
    @Test fun batasSepuluhMenitDanSelesaiTanpaJawaban() {
        val (d, h) = dict(); d.start(); mic.ev!!.partial("akhir"); later(Dictation.MAX_MS + 100); assertEquals(Dictation.State.STOPPING, d.state); later(2600); assertEquals("akhir", h.text); assertTrue(h.end!!.contains("10 menit"))
    }
    @Test fun alarmMelepasMikrofon() {
        val a = open().get(); tap(root(a), "Rekam"); assertTrue(a.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0); mic.ev!!.partial("belum selesai"); val c = mic.closed
        RingService.start(ctx, emptyList()); Robolectric.buildService(RingService::class.java, shadowOf(RuntimeEnvironment.getApplication()).nextStartedService).create().startCommand(0, 1)
        assertTrue(mic.closed > c); assertEquals("belum selesai", Voice.load(ctx).text); has(root(a), "karena alarm berbunyi"); has(root(a), "Rekam lagi"); assertEquals(0, a.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
    @Test fun jedaDanKembaliMenghentikanRekaman() {
        val c = open(); val a = c.get(); tap(root(a), "Rekam"); mic.ev!!.partial("satu"); assertFalse("tidak bisa diketik selagi merekam", edit(a).isEnabled)
        c.pause(); assertEquals("satu", Voice.load(ctx).text); c.resume(); settle(); assertTrue(edit(a).isEnabled); tap(root(a), "Rekam lagi"); mic.ev!!.partial("dua")
        @Suppress("DEPRECATION") a.onBackPressed(); assertFalse(a.isFinishing); assertEquals("satu dua", edit(a).text.toString()); @Suppress("DEPRECATION") a.onBackPressed(); assertTrue(a.isFinishing)
    }
    @Test fun izinDitolakTetapBisaMengetik() {
        shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(Manifest.permission.RECORD_AUDIO); val a = open().get(); assertNull("tidak meminta saat dibuka", shadowOf(a).lastRequestedPermission)
        tap(root(a), "Rekam"); assertEquals(0, mic.starts.size); assertNotNull(shadowOf(a).lastRequestedPermission)
        a.onRequestPermissionsResult(7, arrayOf(Manifest.permission.RECORD_AUDIO), intArrayOf(PackageManager.PERMISSION_DENIED)); has(root(a), "tetap bisa diketik"); has(root(a), "Buka izin aplikasi"); edit(a).setText("ketik"); has(root(a), "Susun task")
    }

    // ------------------------------------------------------------------ tombol di widget

    private fun tapped() = android.content.Intent(ctx, VoiceActivity::class.java).setAction(VoiceActivity.RECORD)
    @Test fun tombolWidgetLangsungMerekam() {
        val c = Robolectric.buildActivity(VoiceActivity::class.java, tapped()).setup(); settle(); val a = c.get(); assertEquals(1, mic.starts.size); has(root(a), "Selesai"); mic.ev!!.partial("beli tinta")
        c.pause(); c.resume(); settle(); assertEquals("kembali ke layar tidak merekam sendiri", 1, mic.starts.size); assertEquals("beli tinta", Voice.load(ctx).text)
        c.pause(); c.newIntent(tapped()); c.resume(); settle(); assertEquals("ditekan lagi saat layarnya sudah terbuka", 2, mic.starts.size)
        val b = android.os.Bundle(); c.pause().saveInstanceState(b); Robolectric.buildActivity(VoiceActivity::class.java, tapped()).create(b).start().restoreInstanceState(b).resume().visible(); settle(); assertEquals("layar diputar", 2, mic.starts.size)
    }
    @Test fun tombolWidgetTidakMenimpaUsulanDanTidakJalanDariRiwayat() {
        Robolectric.buildActivity(VoiceActivity::class.java, tapped().addFlags(android.content.Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)).setup(); settle(); assertEquals(0, mic.starts.size)
        propose(); val a = Robolectric.buildActivity(VoiceActivity::class.java, tapped()).setup().get(); settle(); assertEquals(0, mic.starts.size); has(root(a), "Cek dulu")
        shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(Manifest.permission.RECORD_AUDIO); Voice.save(ctx, Voice.Draft())
        val d = Robolectric.buildActivity(VoiceActivity::class.java, tapped()).setup().get(); settle(); assertNotNull("izin ditanya", shadowOf(d).lastRequestedPermission); assertEquals(0, mic.starts.size)
    }
    /** Semua widget yang punya tombolnya: digambar di ukuran biasa, tombolnya membuka layar suara di atas Home. */
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun widgetPunyaTombolMikrofon() {
        val now = System.currentTimeMillis(); val r = Reminder("k", now + 47 * 60_000, 1, now + 57 * 60_000, "Bimbingan tesis dengan Pak Dosen", "Lab Sistem Produksi", 10, end = now + 117 * 60_000)
        val cls = Class.forName("com.pengingat.jadwal.Surfaces\$WState"); val con = cls.declaredConstructors[0].apply { isAccessible = true }
        fun st(n: Reminder?) = con.newInstance(emptyList<Reminder>(), emptyList<String>(), true, listOfNotNull(n), n, n != null)
        val act = Robolectric.buildActivity(android.app.Activity::class.java).setup().get(); val dp = ctx.resources.displayMetrics.density
        run { val v = android.view.LayoutInflater.from(act).inflate(R.layout.widget_toki_wide, null); v.measure(View.MeasureSpec.makeMeasureSpec((360 * dp).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec((150 * dp).toInt(), View.MeasureSpec.EXACTLY)); v.layout(0, 0, v.measuredWidth, v.measuredHeight); shot(v, "widget_mic_toki") }
        for ((fn, w, hh) in listOf(Triple("buildMedium", 360, 170), Triple("buildMedium", 250, 170), Triple("buildSmall", 172, 170), Triple("buildSmall", 150, 150), Triple("buildSlim", 360, 72), Triple("buildSlim", 250, 60), Triple("buildLarge", 360, 380))) for (n in listOf(r, null)) {
            val m = Surfaces::class.java.getDeclaredMethod(fn, android.content.Context::class.java, cls, Long::class.javaPrimitiveType).apply { isAccessible = true }
            val rv = m.invoke(Surfaces, ctx, st(n), now) as android.widget.RemoteViews; val v = rv.apply(act, android.widget.FrameLayout(act)); val name = "widget_mic_${fn}_${w}_${if (n == null) "kosong" else "ada"}"
            v.measure(View.MeasureSpec.makeMeasureSpec((w * dp).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec((hh * dp).toInt(), View.MeasureSpec.EXACTLY)); v.layout(0, 0, v.measuredWidth, v.measuredHeight); shot(v, name)
            val b = v.findViewById<View>(R.id.btn_mic); assertNotNull(name, b); assertEquals("Catat suara", b.contentDescription); val box = android.graphics.Rect(); assertTrue(name, b.getGlobalVisibleRect(box) || b.width > 0)
            var x = 0; var y = 0; var q: View = b; while (q !== v) { x += q.left; y += q.top; q = q.parent as View }
            assertTrue("$name keluar: $x,$y", x >= 0 && y >= 0 && x + b.width <= v.width && y + b.height <= v.height && b.width >= 32 * dp)
            val app = shadowOf(RuntimeEnvironment.getApplication()); while (app.nextStartedActivity != null) Unit
            b.performClick(); settle(); val seen = generateSequence { app.nextStartedActivity ?: shadowOf(act).nextStartedActivity }.toList(); assertTrue("$name: $seen", seen.any { it.component?.className == VoiceActivity::class.java.name && it.action == VoiceActivity.RECORD })
        }
    }

    // ------------------------------------------------------------------ jawaban server

    @Test fun jawabanAnehTidakMembuatMacet() {
        val t = Repeat.today()
        val a = Voice.item(JSONObject()); assertEquals("Tanpa judul", a.title); assertTrue("title" in a.unsure); assertNull(a.start)
        val b = Voice.item(o("title" to 5, "notes" to null, "project_id" to 7, "priority" to 9, "estimate_min" to -3, "due" to "besok", "start" to "2026-13-40T99:99", "repeat" to o("freq" to "tahun"), "waiting" to "x", "unsure" to "start", "quote" to "beli kabel"))
        assertEquals("beli kabel", b.title); assertEquals(setOf("title", "priority", "estimate", "due", "start", "repeat"), b.unsure); assertEquals(2, b.priority); assertNull(b.rule); assertNull(b.chase); assertNull(b.loop)
        val c = Voice.item(o("title" to "x", "repeat" to o("freq" to "week", "every" to 99, "days" to JSONArray(listOf(9, "a")), "time" to "25:00", "start_date" to "kapan"), "start" to "${t}T10:00", "due" to t, "waiting" to o("for" to "Budi", "what" to "file")))
        assertEquals(12, c.rule!!.every); assertEquals(setOf(Plan.dow(t)), c.rule!!.days); assertNull(c.rule!!.time); assertNull("aturan menggantikan jadwal", c.start); assertNull(c.due); assertEquals("Menunggu Budi: file", c.notes)
        val d = Voice.item(o("title" to "y", "start" to "2027-01-04T19:00", "waiting" to o("for" to null, "chase" to "?"))); assertEquals(Repeat.atMs("2027-01-04", "19:00"), d.start); assertTrue(d.chase != null && "waiting" in d.unsure)
        Voice.save(ctx, Voice.Draft("t", listOf(a, b, c, d), true, "n")); assertEquals("utuh setelah aplikasi dimatikan", Voice.Draft("t", listOf(a, b, c, d), true, "n"), Voice.load(ctx)); Voice.warn(ctx, listOf(a, b, c, d))
        ctx.getSharedPreferences("voice", 0).edit().putString("draft", "{rusak").commit(); assertEquals(Voice.Draft(), Voice.load(ctx))
    }
    @Test fun idYangSudahTidakAdaDilepas() {
        s.edit("PATCH", "/v1/projects/kuliah", o("archived" to true)); sync()
        fun v(vararg kv: Pair<String, Any?>) = Voice.valid(ctx, listOf(Voice.item(o("title" to "x", *kv)))).single()
        v("project_id" to "hilang").let { assertNull(it.loop); assertTrue("loop" in it.unsure) }; v("project_id" to "kuliah").let { assertNull("diarsipkan", it.loop) }
        v("project_id" to "ong", "plan_id" to "hilang").let { assertEquals("ong", it.loop); assertNull(it.plan); assertTrue("loop" in it.unsure) }; v("project_id" to "ong", "plan_id" to "prop").let { assertEquals("Project menentukan Loop", "tesis", it.loop); assertFalse("loop" in it.unsure) }
    }
    @Test fun galatDibacaDanTeksTetapAda() {
        val a = open().get(); edit(a).setText("beli kabel"); s.voice = { 409 to """{"detail":"AI belum dipasang di server"}""" }; tap(root(a), "Susun task"); until("409") { texts(root(a)).contains("AI belum dipasang di server") }
        s.voice = { 200 to """{"hasil":1}""" }; tap(root(a), "Coba lagi"); until("json lain") { texts(root(a)).any { it.contains("tidak terbaca") } }; s.voice = null; tap(root(a), "Coba lagi"); until("404") { texts(root(a)).contains(Voice.OLD) }
        s.voice = { 200 to """{"items":[],"note":"Isinya cerita."}""" }; tap(root(a), "Coba lagi"); until("kosong") { texts(root(a)).any { it.startsWith("Tidak ada pekerjaan") && it.endsWith("Isinya cerita.") } }; assertEquals("beli kabel", edit(a).text.toString()); assertEquals("beli kabel", Voice.load(ctx).text)
        edit(a).setText("x".repeat(12_001)); val n = s.log.size; tap(root(a), "Susun task"); has(root(a), "terlalu panjang"); assertFalse(s.log.drop(n).any { it.path.endsWith("parse") }); assertEquals("tidak pernah masuk antrean", 0, Cloud.pending(ctx))
    }
    @Test fun aiBelumDipasang() { s.ready = false; val a = open().get(); until("status") { texts(root(a)).any { it.startsWith("AI belum dipasang di server") } } }
    @Test fun dibatalkanSatuPerSatuDanTahanDiputar() {
        val go = CountDownLatch(1); s.voice = { go.await(); 200 to reply(::day).toString() }; val c = open(); val a = c.get(); edit(a).setText("teks"); tap(root(a), "Susun task"); Voice.parse(ctx, "lagi")
        c.pause().stop().destroy(); val b = open().get(); has(root(b), "Menyusun task"); go.countDown(); until("usulan") { texts(root(b)).contains("Cek dulu") }; assertEquals(1, s.log.count { it.path.endsWith("parse") })
        @Suppress("DEPRECATION") b.onBackPressed(); has(root(b), "Lihat 4 usulan tadi"); val stay = CountDownLatch(1); s.voice = { stay.await(); 200 to items().toString() }; tap(root(b), "Susun task"); tap(root(b), "Batal"); assertFalse(Voice.busy); has(root(b), "Susun task"); stay.countDown(); settle(); Thread.sleep(100); settle(); assertEquals("jawaban yang dibatalkan diabaikan", 4, Voice.load(ctx).items.size)
    }
    @Test fun tidakMenjawab75Detik() {
        val go = CountDownLatch(1); s.voice = { go.await(); 200 to items().toString() }; val a = open().get(); edit(a).setText("teks"); tap(root(a), "Susun task"); later(74_000); assertTrue(Voice.busy); later(1_100); assertFalse(Voice.busy); has(root(a), "AI belum menjawab"); go.countDown()
    }

    // ------------------------------------------------------------------ cek, simpan, urungkan

    @Test fun simpanLewatAntreanLaluUrungkan() {
        val a = propose(); assertEquals("belum ada yang disimpan", 0, posts().size); val n = Cloud.tasks(ctx).size
        boxes(root(a))[3].performClick(); has(root(a), "Simpan 3 task"); val b = find(root(a), "Simpan 3 task")!!; b.performClick(); b.performClick(); settle()
        assertEquals(listOf("/v1/tasks", "/v1/blocks", "/v1/repeats", "/v1/tasks"), posts().map { it.path }); assertEquals(0, Cloud.pending(ctx)); assertEquals("", Cloud.notice(ctx)); assertEquals(Voice.Draft(), Voice.load(ctx))
        val t = Cloud.tasks(ctx).first { it.title == "Revisi bab 3" }; assertEquals("prop", t.planId); assertEquals("tesis", t.projectId); assertTrue(t.isWork); assertEquals(120, t.estimateMin); val bl = Cloud.blocks(ctx).single { it.taskId == t.id }; assertEquals(Repeat.atMs(day(2), "19:00"), bl.startTs * 1000); assertEquals(7200, bl.endTs - bl.startTs); assertTrue(bl.ring)
        Cloud.tasks(ctx).first { it.title == "Data suplai pabrik" }.let { assertTrue(it.waiting); assertEquals("Pak Budi", it.waitingFor); assertEquals(day(3), it.chase); assertEquals(today, it.waitingSince) }
        assertEquals("Tiap Jum, 16.00", Repeat.label(Cloud.repeats(ctx).single().rule)); assertFalse(Cloud.tasks(ctx).any { it.title.startsWith("Daftar seminar") })
        tap(root(a), "Urungkan"); settle(); assertEquals(n, Cloud.tasks(ctx).size); assertEquals(0, Cloud.repeats(ctx).size); assertEquals("satu batch", 1, posts().filter { it.method == "DELETE" }.map { it.path.substringAfter("batch=") }.distinct().size); has(root(a), "Diurungkan")
        tap(root(a), "Catat lagi"); has(root(a), "Rekam")
    }
    @Test fun simpanTanpaInternetTerkirimNanti() {
        val a = propose(); online(false); s.fail = { 503 to "" }; tap(root(a), "Simpan 4 task"); settle(); assertEquals(5, Cloud.pending(ctx)); has(root(a), "Dikirim ke server saat tersambung"); s.fail = { null }; online(true); sync(); assertEquals(0, Cloud.pending(ctx)); assertEquals(1, s.db.rows("repeats").size)
        assertNotNull(s.db.rows("tasks").firstOrNull { it.optString("title") == "Revisi bab 3" })
    }
    @Test fun matiTepatSetelahSimpanTidakDobel() {
        val a = propose(); val d = Voice.load(ctx); tap(root(a), "Simpan 4 task"); settle(); Voice.save(ctx, d); val b = open().get(); has(root(b), "Rekam"); assertEquals(Voice.Draft(), Voice.load(ctx))
    }
    @Test fun ubahanBertahanDanTandaCekHilang() {
        val c = open(); val a = c.get(); s.voice = { 200 to reply(::day).toString() }; edit(a).setText("teks"); tap(root(a), "Susun task"); until("usulan") { texts(root(a)).contains("Cek dulu") }; has(root(a), "Cek: waktu, durasi")
        tap(root(a), "Revisi bab 3"); val e = edits(root(dialog())); e[0].setText("Revisi bab 4"); e.first { it.hint == "Mis. 60" }.setText("90"); val b = android.os.Bundle(); c.saveInstanceState(b).pause().stop().destroy()
        val n = Robolectric.buildActivity(VoiceActivity::class.java).create(b).start().restoreInstanceState(b).resume().visible().get(); settle(); assertEquals("lembarnya terbuka lagi", "Revisi bab 4", edits(root(dialog()))[0].text.toString()); tap(root(dialog()), "Tanpa jadwal"); tap(root(dialog()), "Tesis"); tap(root(dialog()), "Selesai")
        has(root(n), "Revisi bab 4"); has(root(n), "Perkiraan 1,5 jam"); has(root(n), "Belum dijadwalkan"); assertFalse(texts(root(n)).any { it.startsWith("Cek: waktu") }); assertEquals("prop", Voice.load(ctx).items[0].plan)
        tap(root(n), "Data suplai pabrik"); edits(root(dialog())).first { it.hint == "Mis. Tim Lab" }.setText("Bu Sari"); tap(root(dialog()), "Selesai"); has(root(n), "Menunggu Bu Sari: data suplai"); tap(root(n), "Buang"); has(root(n), "Simpan 3 task"); tap(root(n), "Kembalikan"); has(root(n), "Simpan 4 task")
    }
    @Test fun peringatanLewatBentrokDanKapasitas() {
        s.block("p", "rapat", day(2), 480, 300); sync()
        val a = propose(o("title" to "Kemarin", "start" to "${day(-1)}T10:00", "estimate_min" to 60), o("title" to "Panjang", "start" to "${day(2)}T19:00", "estimate_min" to 120), o("title" to "Bareng", "start" to "${day(2)}T20:30", "estimate_min" to 60), o("title" to "Telat", "due" to day(-1)))
        val t = texts(root(a)); assertTrue(t.contains("Waktunya sudah lewat, jadi tidak berdering.")); assertTrue(t.contains("Deadline-nya sudah lewat.")); assertTrue(t.contains("Bentrok dengan “Bareng”, 30 mnt.")); assertTrue(t.contains("Bentrok dengan “Panjang”, 30 mnt.")); assertTrue(t.toString(), t.contains("${prettyDay(day(2))} sudah 5 jam. Dengan ini jadi 7 dari 6 jam."))
        tap(root(a), "Pindah ke ${prettyDay(day(3))}"); assertEquals(Repeat.atMs(day(3), "19:00"), Voice.load(ctx).items[1].start); assertFalse(texts(root(a)).any { it.startsWith("Bentrok") })
        tap(root(a), "Simpan 4 task"); settle(); assertEquals(0, Cloud.pending(ctx)); assertEquals("", Cloud.notice(ctx))
    }
    @Test fun headerSinkronDanPintasan() {
        val a = Robolectric.buildActivity(HomeActivity::class.java).setup().get(); settle(); val n = s.log.count { it.path.startsWith("/v1/sync") }; val v = find(root(a), "Sinkron ")!!; (v.parent as View).performClick(); settle(); assertTrue(s.log.count { it.path.startsWith("/v1/sync") } > n)
        fun mic(x: View): View? = if (x.contentDescription == "Catat suara") x else if (x is ViewGroup) (0 until x.childCount).firstNotNullOfOrNull { mic(x.getChildAt(it)) } else null
        mic(root(a))!!.performClick(); assertEquals(VoiceActivity::class.java.name, shadowOf(a).nextStartedActivity.component!!.className)
    }
    // ------------------------------------------------------------------ temuan tinjauan

    @Test fun hasilSementaraYangMulaiDariAwalTidakHilang() {
        val (d, h) = dict(); d.start(); mic.ev!!.partial("besok jam sembilan rapat"); mic.ev!!.partial("beli"); mic.ev!!.partial("beli kabel"); mic.ev!!.result("beli kabel"); assertEquals("besok jam sembilan rapat beli kabel", h.text); later(100)
        mic.ev!!.partial("telepon pak budi soal data"); mic.ev!!.result("soal data"); assertEquals("hasil akhir hanya ekornya", "besok jam sembilan rapat beli kabel telepon pak budi soal data", h.text); later(100)
        val n = h.text; mic.ev!!.partial("satu dua tiga empat"); mic.ev!!.partial("lima"); mic.ev!!.result("Satu dua, tiga empat lima"); assertEquals("teks penuh di akhir tidak dobel", "$n satu dua tiga empat lima", h.text); later(100)
        val m = h.text; mic.ev!!.partial("ini ti"); mic.ev!!.partial("inisial"); mic.ev!!.result("inisial"); assertEquals("ralat biasa bukan mulai baru", "$m inisial", h.text); d.abort(null)
    }
    @Test fun hasilSementaraSisaSegmenTidakDobel() {
        val (d, h) = dict(true); d.start(); mic.ev!!.segment("beli kabel"); mic.ev!!.partial("beli kabel"); mic.ev!!.end(); assertEquals("beli kabel", h.text); later(100)
        mic.ev!!.segment("satu"); mic.ev!!.partial("satu dua"); mic.ev!!.error(7); assertEquals("beli kabel satu dua", h.text); later(100)
        mic.ev!!.segment("satu"); mic.ev!!.result("satuan baru"); assertEquals("kata utuh", "beli kabel satu dua satu satuan baru", h.text); d.abort(null)
    }
    @Test fun tombolSelesaiTetapKenaSaatTeksBergerak() {
        val a = open().get(); tap(root(a), "Rekam"); mic.ev!!.partial("beli"); settle(); val b = find(root(a), "Selesai")!!; val p = IntArray(2).also { b.getLocationInWindow(it) }; val t = android.os.SystemClock.uptimeMillis()
        fun touch(act: Int) { root(a).dispatchTouchEvent(android.view.MotionEvent.obtain(t, android.os.SystemClock.uptimeMillis(), act, p[0] + b.width / 2f, p[1] + b.height / 2f, 0)); settle() }
        touch(android.view.MotionEvent.ACTION_DOWN); mic.ev!!.partial("beli kabel"); settle(); touch(android.view.MotionEvent.ACTION_UP); assertEquals(1, mic.stops); assertEquals("beli kabel", edit(a).text.toString())
    }
    @Test fun teksSebelumMasukPertamaKaliTidakHilang() {
        Prefs(ctx).run { token = ""; username = "" }; Voice.save(ctx, Voice.Draft("beli kabel")); Cloud.login(ctx, s.url, "tegar", "x"); settle(); assertEquals("beli kabel", Voice.load(ctx).text)
        Cloud.login(ctx, s.url, "lain", "x"); settle(); assertEquals("orang lain", "", Voice.load(ctx).text)
    }
    @Test fun catatanAiTerlihatDiCekDulu() {
        val a = open().get(); edit(a).setText("teks"); s.voice = { 200 to """{"items":[],"note":"Tidak ada pekerjaan yang ketemu di teks itu."}""" }; tap(root(a), "Susun task"); until("kosong") { texts(root(a)).any { it.startsWith("Tidak ada pekerjaan") } }; assertFalse("dua kali", texts(root(a)).any { it.split("Tidak ada pekerjaan").size > 2 })
        s.voice = { 200 to items(o("title" to "x")).put("note", "Hapus rapat lama dilakukan di aplikasi.").toString() }; tap(root(a), "Susun task"); until("usulan") { texts(root(a)).contains("Cek dulu") }; has(root(a), "Hapus rapat lama dilakukan di aplikasi.")
    }
    @Test fun teksTambahanSesudahDisusunTidakIkutTerhapus() {
        val a = propose(); @Suppress("DEPRECATION") a.onBackPressed(); tap(root(a), "Rekam lagi"); mic.ev!!.result("besok beli kabel"); tap(root(a), "Selesai"); settle(); assertEquals("teks besok beli kabel", Voice.load(ctx).text)
        tap(root(a), "Lihat 4 usulan tadi"); tap(root(a), "Simpan 4 task"); settle(); assertEquals("besok beli kabel", Voice.load(ctx).text); assertTrue(Voice.load(ctx).items.isEmpty()); has(root(a), "belum disusun"); tap(root(a), "Catat lagi"); assertEquals("besok beli kabel", edit(a).text.toString())
    }
    @Test fun ulanganYangBerakhirHariIniTetapDiterimaServer() {
        val r = Repeat.Rule("day", time = "00:00", start = today, until = today); assertEquals("sampai tidak boleh sebelum mulai (server: 422)", today, Voice.startable(r).start); assertEquals(day(1), Voice.startable(r.copy(until = null)).start)
    }
    private fun find(v: View, t: String): View? = if (v is android.widget.TextView && v.text.startsWith(t)) v else if (v is ViewGroup) (0 until v.childCount).firstNotNullOfOrNull { find(v.getChildAt(it), t) } else null
}
