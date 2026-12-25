package com.pengingat.jadwal

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray

/** Semua pengaturan & status kecil disimpan di SharedPreferences. */
class Prefs(ctx: Context) {
    private val sp: SharedPreferences =
        ctx.applicationContext.getSharedPreferences("cfg", Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = sp.getBoolean("enabled", true)
        set(v) = sp.edit().putBoolean("enabled", v).apply()

    /** Menit sebelum acara, bisa lebih dari satu: "30,10". */
    var leadText: String
        get() = sp.getString("lead", "10") ?: "10"
        set(v) = sp.edit().putString("lead", v).apply()

    val leads: List<Int>
        get() = leadText.split(",", ";", " ")
            .mapNotNull { it.trim().toIntOrNull() }
            .filter { it in 0..1440 }
            .distinct()
            .ifEmpty { listOf(10) }

    var snoozeMinutes: Int
        get() = sp.getInt("snooze", 5)
        set(v) = sp.edit().putInt("snooze", v.coerceIn(1, 120)).apply()

    var ringSeconds: Int
        get() = sp.getInt("ringSec", 60)
        set(v) = sp.edit().putInt("ringSec", v.coerceIn(10, 600)).apply()

    var useTts: Boolean
        get() = sp.getBoolean("tts", true)
        set(v) = sp.edit().putBoolean("tts", v).apply()

    var includeAllDay: Boolean
        get() = sp.getBoolean("allDay", false)
        set(v) = sp.edit().putBoolean("allDay", v).apply()

    /** false = nada dering telepon, true = nada alarm. */
    var useAlarmTone: Boolean
        get() = sp.getBoolean("alarmTone", false)
        set(v) = sp.edit().putBoolean("alarmTone", v).apply()

    /** Nada Timeloo untuk dering dan ganti fase Pomodoro; false = nada bawaan HP. */
    var ownTone: Boolean
        get() = sp.getBoolean("ownTone", true)
        set(v) = sp.edit().putBoolean("ownTone", v).apply()

    var smallSounds: Boolean
        get() = sp.getBoolean("sfx", true)
        set(v) = sp.edit().putBoolean("sfx", v).apply()

    var maxVolume: Boolean
        get() = sp.getBoolean("maxVol", true)
        set(v) = sp.edit().putBoolean("maxVol", v).apply()

    /** Kartu hitung mundur di lock screen 2 jam sebelum dering. */
    var showOngoing: Boolean
        get() = sp.getBoolean("ongoing", true)
        set(v) = sp.edit().putBoolean("ongoing", v).apply()

    /** Kosong = semua kalender yang tampil di Google Calendar. */
    var calendarIds: Set<String>
        get() = HashSet(sp.getStringSet("cals", emptySet()) ?: emptySet())
        set(v) = sp.edit().putStringSet("cals", HashSet(v)).apply()

    /** Kunci pengingat yang sudah berbunyi: "eventId|begin|lead". */
    var fired: Set<String>
        get() = HashSet(sp.getStringSet("fired", emptySet()) ?: emptySet())
        set(v) = sp.edit().putStringSet("fired", HashSet(v)).apply()

    var snoozes: List<Reminder>
        get() {
            val arr = JSONArray(sp.getString("snoozes", "[]") ?: "[]")
            return (0 until arr.length()).map { Reminder.fromJson(arr.getJSONObject(it)) }
        }
        set(v) = sp.edit().putString("snoozes", JSONArray(v.map { it.toJson() }).toString()).apply()

    var serverUrl: String
        get() = sp.getString("server", "https://api.tegariman.my.id") ?: "https://api.tegariman.my.id"
        set(v) = sp.edit().putString("server", v).apply()

    var token: String
        get() = sp.getString("token", "") ?: ""
        set(v) = sp.edit().putString("token", v).apply()

    var username: String
        get() = sp.getString("username", "") ?: ""
        set(v) = sp.edit().putString("username", v).apply()

    var nextInfo: String
        get() = sp.getString("nextInfo", "-") ?: "-"
        set(v) = sp.edit().putString("nextInfo", v).apply()
}
