package com.pengingat.jadwal

import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.text.InputType
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.Toast

@Suppress("UseSwitchCompatOrMaterialCode")
class MainActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var nextText: android.widget.TextView
    private lateinit var statusBox: LinearLayout
    private lateinit var calBox: LinearLayout
    private lateinit var upcomingBox: LinearLayout

    private lateinit var swEnabled: Switch
    private lateinit var edLead: EditText
    private val edCap = LinkedHashMap<String, Pair<String, EditText>>()
    private lateinit var edSnooze: EditText
    private lateinit var edRing: EditText
    private lateinit var swTts: Switch
    private lateinit var swAlarmTone: Switch
    private lateinit var swMaxVol: Switch
    private lateinit var swOwnTone: Switch
    private lateinit var swSfx: Switch
    private lateinit var swAllDay: Switch
    private lateinit var swOngoing: Switch

    private var ttsChecker: TextToSpeech? = null
    private var ttsIndonesiaOk: Boolean? = null
    private val calChecks = mutableListOf<Pair<Long, CheckBox>>()

    private val grey = C.MUTED

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        RingService.ensureChannels(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(C.BG)
        }
        val scroll = ScrollView(this).apply { addView(root); setBackgroundColor(C.BG) }
        Ui.applyInsets(scroll, Ui.dp(this, 18))

        // Header: logo + judul serif
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, Ui.dp(this@MainActivity, 8), 0, Ui.dp(this@MainActivity, 4))
            addView(Ui.appIcon(this@MainActivity, 52))
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setPadding(Ui.dp(this@MainActivity, 12), 0, 0, 0)
                addView(android.widget.ImageView(this@MainActivity).apply {
                    setImageResource(R.drawable.timeloo_wordmark); contentDescription = "Timeloo"; adjustViewBounds = true
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, Ui.dp(this@MainActivity, 30))
                })
                addView(Ui.text(this@MainActivity, "Berdering sebelum acara Google Calendar", 14f, grey))
            })
        })

        nextText = Ui.text(this, "", 17f, C.INK, serif = true)
        root.addView(Ui.card(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = Ui.dp(this@MainActivity, 16).toFloat()
                setColor(C.ORANGE_SOFT)
                setStroke(Ui.dp(this@MainActivity, 1), Color.parseColor("#EDC9B8"))
            }
            addView(Ui.text(this@MainActivity, "Pengingat berikutnya", 13f, C.ORANGE_DARK, bold = true))
            addView(nextText)
        })

        // 0. Akun server
        if (Cloud.loggedIn(this)) root.addView(Ui.card(this).apply {
            addView(Ui.title(this@MainActivity, "Akun server"))
            addView(Ui.text(this@MainActivity, "${prefs.username} · ${prefs.serverUrl.removePrefix("https://")}", 14f, grey))
            addView(Ui.button(this@MainActivity, "Keluar dari server", Ui.Style.GHOST) {
                val out = { Cloud.async({ Cloud.logout(applicationContext); Scheduler.reschedule(applicationContext) }) { runOnUiThread { toast("Sudah keluar"); recreate() } } }
                val n = Cloud.pending(this@MainActivity)
                if (n == 0) out() else android.app.AlertDialog.Builder(this@MainActivity, android.R.style.Theme_Material_Light_Dialog_Alert)
                    .setMessage("$n perubahan belum terkirim. Kalau server tidak bisa dihubungi, perubahan itu hilang.")
                    .setPositiveButton("Tetap keluar") { _, _ -> out() }.setNegativeButton("Batal", null).show()
            })
        })
        if (Cloud.loggedIn(this)) root.addView(dataCard())

        // 1. Checklist izin
        statusBox = Ui.card(this)
        root.addView(statusBox)

        // 2. Pengaturan
        val set = Ui.card(this)
        set.addView(Ui.title(this, "Pengaturan"))
        swEnabled = switch(set, "Aktifkan pengingat", prefs.enabled)
        edLead = field(set, "Menit sebelum acara (boleh lebih dari satu, pisahkan koma, mis. 30,10)", prefs.leadText, InputType.TYPE_CLASS_TEXT)
        edSnooze = field(set, "Tunda berapa menit", prefs.snoozeMinutes.toString(), InputType.TYPE_CLASS_NUMBER)
        edRing = field(set, "Lama berdering (detik)", prefs.ringSeconds.toString(), InputType.TYPE_CLASS_NUMBER)
        swTts = switch(set, "Bacakan jadwal dengan suara (TTS)", prefs.useTts)
        swOwnTone = switch(set, "Pakai nada Timeloo (mati = nada bawaan HP)", prefs.ownTone)
        swAlarmTone = switch(set, "Nada bawaan: pakai nada alarm (mati = nada dering telepon)", prefs.useAlarmTone)
        swAlarmTone.isEnabled = !prefs.ownTone; swOwnTone.setOnCheckedChangeListener { _, on -> swAlarmTone.isEnabled = !on }
        swMaxVol = switch(set, "Naikkan volume alarm ke maksimum saat berdering", prefs.maxVolume)
        swSfx = switch(set, "Bunyi kecil: merekam, tersimpan, gagal, naik level", prefs.smallSounds)
        swAllDay = switch(set, "Ingatkan acara seharian (pukul 07:00)", prefs.includeAllDay)
        swOngoing = switch(set, "Kartu hitung mundur di lock screen (2 jam sebelum dering)", prefs.showOngoing)
        if (Cloud.loggedIn(this)) {
            fun jam(k: String) = (Cloud.pref(this, k)?.toIntOrNull() ?: Plans.CAP).let { if (it % 60 == 0) "${it / 60}" else "%.2f".format(java.util.Locale.US, it / 60.0).trimEnd('0') }
            set.addView(Ui.title(this, "Kapasitas harian").apply { setPadding(0, Ui.dp(this@MainActivity, 14), 0, 0) })
            set.addView(Ui.text(this, "Timeloo memberi tahu kalau jadwal sehari lewat dari ini. 0 = tanpa batas.", 13f, grey))
            for ((k, label) in listOf("cap.weekday" to "Hari kerja (jam)", "cap.weekend" to "Akhir pekan (jam)")) edCap[k] = jam(k).let { it to field(set, label, it, InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL) }
        }
        root.addView(set)

        // 3. Pilihan kalender
        calBox = Ui.card(this)
        root.addView(calBox)

        root.addView(Ui.button(this, "Simpan & jadwalkan ulang", Ui.Style.PRIMARY) { save() })
        root.addView(Ui.button(this, "Tes dering (10 detik lagi)", Ui.Style.OUTLINE) { test() })

        // 4. Daftar pengingat terdekat
        upcomingBox = Ui.card(this)
        root.addView(upcomingBox)

        // 5. Tips Infinix
        root.addView(Ui.card(this).apply {
            addView(Ui.title(this@MainActivity, "Tips khusus Infinix (XOS)"))
            addView(Ui.text(this@MainActivity,
                "1. Buka Info aplikasi → Baterai → pilih \"Tanpa batasan\".\n" +
                "2. Cari menu Auto-start / Peluncuran aplikasi (di Pengaturan atau aplikasi Phone Master) → aktifkan Timeloo.\n" +
                "3. Di layar Recent apps, kunci (gembok) aplikasi ini.\n" +
                "4. Pastikan volume Alarm tidak nol & Mode Jangan Ganggu mengizinkan Alarm.\n" +
                "5. Lakukan Tes dering dengan layar HP terkunci.", 14f, grey))
            addView(Ui.button(this@MainActivity, "Buka Info aplikasi", Ui.Style.GHOST) {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            })
        })

        setContentView(scroll)

        ttsChecker = TextToSpeech(this) { status ->
            val t = ttsChecker
            ttsIndonesiaOk = status == TextToSpeech.SUCCESS && t != null &&
                t.isLanguageAvailable(Scheduler.ID) >= TextToSpeech.LANG_AVAILABLE
            runOnUiThread { refreshStatus() }
        }

        if (!CalendarRepo.hasPermission(this)) requestBasicPermissions()
    }

    /** Data dan cadangan: status cadangan server, pemantauan, tempat sampah. */
    private fun dataCard() = Ui.card(this).apply {
        addView(Ui.title(this@MainActivity, "Data dan cadangan"))
        val last = Ui.text(this@MainActivity, "Memeriksa cadangan…", 14f, grey); addView(last)
        val test = Ui.text(this@MainActivity, "", 14f, grey).apply { visibility = android.view.View.GONE }; addView(test)
        val app = applicationContext; var s: org.json.JSONObject? = null
        Cloud.async({ s = Cloud.request(app, "GET", "/v1/backup/status") as? org.json.JSONObject }) { err -> runOnUiThread {
            val o = s
            fun at(k: String) = if (o == null || o.isNull(k)) null else Scheduler.fmt("EEE d MMM HH.mm", (o.getDouble(k) * 1000).toLong())
            last.text = when {
                err != null || o == null -> if (err == "Not Found" || Cloud.api(app) in 1..8) "Server perlu di-update untuk melihat cadangan." else "Status cadangan belum bisa dibaca."
                at("last_local") == null -> "Belum ada cadangan yang tercatat."
                else -> "Cadangan terakhir: ${at("last_local")} di VPS, " + if (!o.optBoolean("offsite_configured")) "luar VPS belum disiapkan." else at("last_offsite")?.let { "$it di luar VPS." } ?: "belum pernah di luar VPS."
            }
            at("last_restore_test")?.let { test.visibility = android.view.View.VISIBLE; test.text = "Uji pulih berhasil terakhir: $it." }
            if (o != null && !o.isNull("restore_ok") && !o.optBoolean("restore_ok")) { test.visibility = android.view.View.VISIBLE; test.setTextColor(C.BAD); test.text = listOf("Uji pulih terbaru gagal.", test.text).joinToString(" ").trim() }
        } }
        switch(this, "Kabari kalau server mati atau cadangan terlambat lebih dari 3 hari", Guard.enabled(this@MainActivity)).setOnCheckedChangeListener { _, on -> Guard.setEnabled(this@MainActivity, on) }
        addView(Ui.text(this@MainActivity, Guard.ABOUT, 13f, grey))
        addView(Ui.button(this@MainActivity, "Tempat sampah", Ui.Style.OUTLINE) { startActivity(Intent(this@MainActivity, TrashActivity::class.java)) })
    }

    override fun onResume() {
        super.onResume()
        Scheduler.ensureJobs(this)
        Scheduler.reschedule(this)
        refreshAll()
    }

    override fun onDestroy() {
        ttsChecker?.shutdown()
        super.onDestroy()
    }

    private fun refreshAll() {
        nextText.text = prefs.nextInfo
        refreshStatus()
        refreshCalendars()
        refreshUpcoming()
    }

    // ---------------- izin ----------------
    private fun requestBasicPermissions() {
        val perms = mutableListOf(Manifest.permission.READ_CALENDAR)
        if (Build.VERSION.SDK_INT >= 33) perms += Manifest.permission.POST_NOTIFICATIONS
        requestPermissions(perms.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        Scheduler.reschedule(this)
        refreshAll()
    }

    private fun refreshStatus() {
        statusBox.removeAllViews()
        statusBox.addView(Ui.title(this, "Checklist"))

        val nm = getSystemService(NotificationManager::class.java)
        val am = getSystemService(AlarmManager::class.java)
        val pm = getSystemService(PowerManager::class.java)

        val notifOk = nm.areNotificationsEnabled() && (Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)

        row("Akses kalender", CalendarRepo.hasPermission(this)) { requestBasicPermissions() }
        row("Notifikasi", notifOk) {
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestBasicPermissions()
            } else {
                startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
            }
        }
        row("Layar penuh saat terkunci", Build.VERSION.SDK_INT < 34 || nm.canUseFullScreenIntent()) {
            if (Build.VERSION.SDK_INT >= 34) open(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, true)
        }
        row("Alarm tepat waktu", Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) {
            if (Build.VERSION.SDK_INT >= 31) open(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, true)
        }
        row("Bebas optimasi baterai", pm.isIgnoringBatteryOptimizations(packageName)) {
            open(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, true)
        }
        if (Build.VERSION.SDK_INT >= 36 && prefs.showOngoing) {
            val live = try { nm.canPostPromotedNotifications() } catch (_: Throwable) { true }
            row("Live Update di lock screen (Android 16)", live) {
                startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
            }
        }
        val ttsOk = ttsIndonesiaOk
        row(if (ttsOk == null) "Suara Bahasa Indonesia (mengecek…)" else "Suara Bahasa Indonesia", ttsOk != false) {
            try { startActivity(Intent("com.android.settings.TTS_SETTINGS")) }
            catch (_: Exception) { startActivity(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)) }
        }
    }

    private fun row(label: String, ok: Boolean, fix: () -> Unit) {
        val t = Ui.text(this, (if (ok) "${Ic.OK}   " else "○   ") + label + if (ok) "" else "  ·  ketuk untuk atur", 15f,
            if (ok) C.OK else C.BAD, bold = !ok)
        t.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 6))
        if (!ok) { t.minHeight = Ui.dp(this, 48); t.gravity = android.view.Gravity.CENTER_VERTICAL }
        if (!ok) t.setOnClickListener {
            try { fix() } catch (e: Exception) { toast("Tidak bisa membuka pengaturan: ${e.message}") }
        }
        statusBox.addView(t)
    }

    private fun open(action: String, withPackage: Boolean) {
        val i = Intent(action)
        if (withPackage) i.data = Uri.parse("package:$packageName")
        startActivity(i)
    }

    // ---------------- kalender ----------------
    private fun refreshCalendars() {
        calBox.removeAllViews()
        calChecks.clear()
        calBox.addView(Ui.title(this, "Kalender yang dipantau"))
        val cals = CalendarRepo.calendars(this)
        if (cals.isEmpty()) {
            calBox.addView(Ui.text(this, "Belum ada kalender terbaca. Beri izin kalender dan pastikan akun Google tersinkron.", 14f, grey))
            return
        }
        val chosen = prefs.calendarIds
        for (c in cals) {
            val cb = CheckBox(this).apply {
                text = "${c.name}\n${c.account}" + if (!c.visible) "  (disembunyikan di Google Calendar)" else ""
                isChecked = chosen.isEmpty() || c.id.toString() in chosen
                isEnabled = c.visible
                Ui.tint(this)
            }
            calChecks += c.id to cb
            calBox.addView(cb)
        }
    }

    private fun refreshUpcoming() {
        upcomingBox.removeAllViews()
        upcomingBox.addView(Ui.title(this, "Akan berbunyi (2 hari ke depan)"))
        val list = try { Scheduler.candidates(this).take(12) } catch (e: Exception) { emptyList() }
        if (list.isEmpty()) {
            upcomingBox.addView(Ui.text(this, "Belum ada.", 14f, grey))
            return
        }
        for (r in list) {
            val what = when {
                r.isSnooze -> "tunda"
                r.lead < 0 -> "seharian"
                else -> "${r.lead} mnt sebelum"
            }
            upcomingBox.addView(Ui.text(this, "${Scheduler.fmt("EEE dd/MM HH:mm", r.triggerAt)}  •  ${r.title}  ($what)", 14f))
        }
    }

    // ---------------- aksi ----------------
    private fun save() {
        prefs.enabled = swEnabled.isChecked
        prefs.leadText = edLead.text.toString().ifBlank { "10" }
        prefs.snoozeMinutes = edSnooze.text.toString().toIntOrNull() ?: 5
        prefs.ringSeconds = edRing.text.toString().toIntOrNull() ?: 60
        prefs.useTts = swTts.isChecked
        prefs.useAlarmTone = swAlarmTone.isChecked
        prefs.maxVolume = swMaxVol.isChecked
        prefs.ownTone = swOwnTone.isChecked
        prefs.smallSounds = swSfx.isChecked
        prefs.includeAllDay = swAllDay.isChecked
        prefs.showOngoing = swOngoing.isChecked
        if (calChecks.isNotEmpty()) {
            val checked = calChecks.filter { it.second.isChecked && it.second.isEnabled }.map { it.first.toString() }.toSet()
            val all = calChecks.filter { it.second.isEnabled }.map { it.first.toString() }.toSet()
            prefs.calendarIds = if (checked == all) emptySet() else checked
        }
        edLead.setText(prefs.leads.joinToString(","))
        Scheduler.reschedule(this)
        refreshAll()
        toast(saveCap() ?: "Tersimpan. Menit sebelum acara: ${prefs.leads.joinToString(", ")}")
    }

    /** Kapasitas ikut sinkron ke PC. Kembaliannya pesan kalau tidak bisa disimpan. */
    private fun saveCap(): String? {
        for ((k, v) in edCap.toMap()) {
            val s = v.second.text.toString().trim(); if (s == v.first) continue
            val h = s.replace(',', '.').toDoubleOrNull()?.takeIf { it in 0.0..24.0 } ?: return "Kapasitas harian: isi 0 sampai 24 jam"
            if (Cloud.api(this) < 10) return if (Cloud.rev(this) == 0L) "Sinkron sekali dulu, lalu coba lagi." else "Server perlu di-update supaya kapasitas bisa diatur."
            Cloud.setPref(this, k, Math.round(h * 60).toInt()); edCap[k] = s to v.second
        }
        return null
    }

    private fun test() {
        val now = System.currentTimeMillis()
        Scheduler.addSnoozes(this, listOf(
            Reminder(
                key = "test|$now", triggerAt = now + 10_000, eventId = -1, begin = now + 10 * 60_000L,
                title = "Tes pengingat", location = "Ruang uji coba", lead = 10, isSnooze = true,
            )
        ))
        Scheduler.reschedule(this)
        refreshAll()
        toast("Kunci layar HP sekarang. Dering dalam 10 detik.")
    }

    // ---------------- widget kecil ----------------
    private fun switch(parent: LinearLayout, label: String, value: Boolean): Switch = Switch(this).apply {
        text = label
        textSize = 15f
        isChecked = value
        setPadding(0, Ui.dp(this@MainActivity, 8), 0, Ui.dp(this@MainActivity, 8))
        Ui.tint(this)
        parent.addView(this)
    }

    private fun field(parent: LinearLayout, label: String, value: String, type: Int): EditText {
        parent.addView(Ui.text(this, label, 13f, grey))
        return EditText(this).apply {
            setText(value); inputType = type; textSize = 16f
            Ui.tint(this)
            parent.addView(this)
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
