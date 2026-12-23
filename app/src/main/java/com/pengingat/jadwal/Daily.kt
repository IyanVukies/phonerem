package com.pengingat.jadwal

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.json.JSONObject
import java.util.Calendar

/**
 * Daily Life di HP: hidrasi (teguk) dan tidur (Sleep/Wake). Sama dengan PC:
 * dicatat langsung di HP, lalu dikirim lewat antrean bersama ([Cloud.write]) supaya aman offline dan tidak dobel.
 */
object Daily {
    data class Sip(val id: String, val ts: Long, val sips: Int, val mlPerSip: Int) { val ml get() = sips * mlPerSip }
    data class Sleep(val id: String, val sleepTs: Long, val wakeTs: Long?, val actualSleepTs: Long?, val actualWakeTs: Long?, val source: String) {
        val effSleep get() = actualSleepTs ?: sleepTs
        val effWake get() = actualWakeTs ?: wakeTs
        val active get() = wakeTs == null
        val durationS get() = effWake?.let { it - effSleep } ?: 0L
    }

    const val A_SIP = "daily_sip"
    const val A_UNDO = "daily_undo"
    const val A_SLEEP = "daily_sleep"

    private fun nowS() = System.currentTimeMillis() / 1000
    private fun uid(p: String) = p + java.lang.Long.toString(System.currentTimeMillis(), 36) + (1000..9999).random()

    // ------------------------------------------------------------------ baca
    private fun JSONObject.lng(k: String): Long? = if (isNull(k) || !has(k)) null else optLong(k)

    fun prefInt(ctx: Context, key: String, def: Int): Int =
        Cloud.rows(ctx, "prefs").firstOrNull { it.optString("id") == key }?.optString("value")?.toIntOrNull()?.takeIf { it > 0 } ?: def
    fun mlPerSip(ctx: Context) = prefInt(ctx, "hydration.ml_per_sip", 20)
    fun targetMl(ctx: Context) = prefInt(ctx, "hydration.target_ml", 2000)

    fun sips(ctx: Context): List<Sip> = Cloud.rows(ctx, "hydration").map {
        Sip(it.getString("id"), it.optLong("ts"), it.optInt("sips", 1), it.optInt("ml_per_sip", 20))
    }.sortedByDescending { it.ts }

    fun dayStart(offsetDays: Int = 0): Long = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        add(Calendar.DAY_OF_MONTH, offsetDays)
    }.timeInMillis / 1000

    fun sipsToday(ctx: Context) = sips(ctx).filter { it.ts >= dayStart() }

    fun sleeps(ctx: Context): List<Sleep> = Cloud.rows(ctx, "sleep").map {
        Sleep(it.getString("id"), it.optLong("sleep_ts"), it.lng("wake_ts"), it.lng("actual_sleep_ts"), it.lng("actual_wake_ts"), it.optString("source", "button"))
    }
    fun activeSleep(ctx: Context) = sleeps(ctx).firstOrNull { it.active }
    fun doneSleeps(ctx: Context) = sleeps(ctx).filter { !it.active }.sortedByDescending { it.effWake }

    fun fmtDur(sec: Long): String { val m = (sec / 60).coerceAtLeast(0); return "${m / 60} j %02d m".format(m % 60) }

    // ------------------------------------------------------------------ aksi
    fun addSip(ctx: Context) = Cloud.write(ctx, "Teguk", Cloud.op("POST", "/v1/hydration",
        JSONObject().put("id", uid("anh")).put("ts", nowS()).put("sips", 1).put("ml_per_sip", mlPerSip(ctx))))

    fun removeSips(ctx: Context, ids: Collection<String>) = Cloud.write(ctx, "Teguk", *ids.map { Cloud.op("DELETE", "/v1/hydration/$it") }.toTypedArray())

    /** Urungkan teguk terakhir hari ini; false kalau tidak ada. */
    fun undoSip(ctx: Context): Boolean {
        val last = sipsToday(ctx).firstOrNull() ?: return false
        removeSips(ctx, listOf(last.id)); return true
    }

    /** Sleep kalau belum tidur, Wake kalau sesi sedang berjalan. Mengembalikan pesan singkat untuk ditampilkan. */
    fun toggleSleep(ctx: Context): String {
        val a = activeSleep(ctx)
        return if (a != null) {
            val ts = nowS()
            if (ts <= a.effSleep) return "Waktu bangun harus setelah waktu tidur."
            Cloud.write(ctx, "Tidur", Cloud.op("POST", "/v1/sleep/${a.id}/wake", JSONObject().put("ts", ts)))
            "Tidur tercatat · ${fmtDur(ts - a.effSleep)}"
        } else {
            Cloud.write(ctx, "Tidur", Cloud.op("POST", "/v1/sleep/start", JSONObject().put("id", uid("ans")).put("ts", nowS())))
            "Selamat tidur · sesi dimulai"
        }
    }

    /** Koreksi waktu aktual (null = kembali ke waktu tombol). Mengembalikan pesan error atau null. */
    fun patchSleep(ctx: Context, s: Sleep, field: String, ts: Long?): String? {
        val sleepAt = if (field == "actual_sleep_ts") ts ?: s.sleepTs else s.effSleep
        val wakeAt = if (field == "actual_wake_ts") ts ?: s.wakeTs else s.effWake
        if (wakeAt != null && (wakeAt <= sleepAt || wakeAt - sleepAt > 86400)) return "Waktu bangun harus setelah waktu tidur (maks. 24 jam)."
        Cloud.write(ctx, "Tidur", Cloud.op("PATCH", "/v1/sleep/${s.id}", JSONObject().put(field, ts ?: JSONObject.NULL)))
        return null
    }

    fun addManualSleep(ctx: Context, sleepTs: Long, wakeTs: Long): String? {
        if (wakeTs <= sleepTs || wakeTs - sleepTs > 86400) return "Waktu bangun harus setelah waktu tidur (maks. 24 jam)."
        Cloud.write(ctx, "Tidur", Cloud.op("POST", "/v1/sleep", JSONObject().put("id", uid("anm")).put("sleep_ts", sleepTs).put("wake_ts", wakeTs)))
        return null
    }

    fun deleteSleep(ctx: Context, s: Sleep) = Cloud.write(ctx, "Tidur", Cloud.op("DELETE", "/v1/sleep/${s.id}"))

    fun setPref(ctx: Context, key: String, value: Int) = Cloud.setPref(ctx, key, value)
}

/** Tombol widget Daily: +1 teguk, urungkan, Sleep/Wake — tanpa membuka aplikasi. */
class DailyReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (!Cloud.loggedIn(ctx)) return
        val pending = goAsync()
        try {
            when (intent.action) {
                Daily.A_SIP -> Daily.addSip(ctx)
                Daily.A_UNDO -> Daily.undoSip(ctx)
                Daily.A_SLEEP -> Daily.toggleSleep(ctx)
            }
        } finally {
            try { Surfaces.refresh(ctx) } catch (_: Exception) { }
            Cloud.finish(ctx, pending)
        }
    }
}
