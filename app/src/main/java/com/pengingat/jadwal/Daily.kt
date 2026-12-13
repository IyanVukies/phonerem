package com.pengingat.jadwal

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

/**
 * Daily Life di HP: hidrasi (teguk) dan tidur (Sleep/Wake). Sama dengan PC:
 * dicatat langsung di cache (optimistis), lalu dikirim lewat antrean supaya aman offline dan tidak dobel.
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

    private val lock = Any()
    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("daily", Context.MODE_PRIVATE)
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
    fun addSip(ctx: Context) {
        val row = JSONObject().put("id", uid("anh")).put("ts", nowS()).put("sips", 1).put("ml_per_sip", mlPerSip(ctx))
        Cloud.putLocal(ctx, "hydration", row)
        enqueue(ctx, JSONObject().put("op", "hyd_add").put("body", row))
    }

    fun removeSips(ctx: Context, ids: Collection<String>) {
        synchronized(lock) {
            val q = queue(ctx)
            for (id in ids) {
                Cloud.removeLocal(ctx, "hydration", id)
                val i = (0 until q.length()).firstOrNull { q.getJSONObject(it).optString("op") == "hyd_add" && q.getJSONObject(it).getJSONObject("body").optString("id") == id }
                if (i != null) q.remove(i) else q.put(JSONObject().put("op", "hyd_del").put("id", id))
            }
            saveQueue(ctx, q)
        }
        flush(ctx)
    }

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
            val row = rawSleep(ctx, a.id) ?: return ""
            Cloud.putLocal(ctx, "sleep", row.put("wake_ts", ts))
            enqueue(ctx, JSONObject().put("op", "sleep_wake").put("id", a.id).put("ts", ts))
            "Tidur tercatat · ${fmtDur(ts - a.effSleep)}"
        } else {
            val id = uid("ans"); val ts = nowS()
            Cloud.putLocal(ctx, "sleep", JSONObject().put("id", id).put("sleep_ts", ts).put("wake_ts", JSONObject.NULL)
                .put("actual_sleep_ts", JSONObject.NULL).put("actual_wake_ts", JSONObject.NULL).put("source", "button"))
            enqueue(ctx, JSONObject().put("op", "sleep_start").put("body", JSONObject().put("id", id).put("ts", ts)))
            "Selamat tidur · sesi dimulai"
        }
    }

    private fun rawSleep(ctx: Context, id: String) = Cloud.rows(ctx, "sleep").firstOrNull { it.optString("id") == id }

    /** Koreksi waktu aktual (null = kembali ke waktu tombol). Mengembalikan pesan error atau null. */
    fun patchSleep(ctx: Context, s: Sleep, field: String, ts: Long?): String? {
        val sleepAt = if (field == "actual_sleep_ts") ts ?: s.sleepTs else s.effSleep
        val wakeAt = if (field == "actual_wake_ts") ts ?: s.wakeTs else s.effWake
        if (wakeAt != null && (wakeAt <= sleepAt || wakeAt - sleepAt > 86400)) return "Waktu bangun harus setelah waktu tidur (maks. 24 jam)."
        val row = rawSleep(ctx, s.id) ?: return null
        Cloud.putLocal(ctx, "sleep", row.put(field, ts ?: JSONObject.NULL))
        enqueue(ctx, JSONObject().put("op", "sleep_patch").put("id", s.id).put("body", JSONObject().put(field, ts ?: JSONObject.NULL)))
        return null
    }

    fun addManualSleep(ctx: Context, sleepTs: Long, wakeTs: Long): String? {
        if (wakeTs <= sleepTs || wakeTs - sleepTs > 86400) return "Waktu bangun harus setelah waktu tidur (maks. 24 jam)."
        val id = uid("anm")
        Cloud.putLocal(ctx, "sleep", JSONObject().put("id", id).put("sleep_ts", sleepTs).put("wake_ts", wakeTs)
            .put("actual_sleep_ts", sleepTs).put("actual_wake_ts", wakeTs).put("source", "manual"))
        enqueue(ctx, JSONObject().put("op", "sleep_manual").put("body", JSONObject().put("id", id).put("sleep_ts", sleepTs).put("wake_ts", wakeTs)))
        return null
    }

    fun deleteSleep(ctx: Context, s: Sleep) {
        Cloud.removeLocal(ctx, "sleep", s.id)
        synchronized(lock) {
            val q = queue(ctx); val keep = JSONArray(); var pending = false
            for (i in 0 until q.length()) {
                val o = q.getJSONObject(i)
                val bodyId = o.optJSONObject("body")?.optString("id")
                if ((o.optString("op") == "sleep_start" || o.optString("op") == "sleep_manual") && bodyId == s.id) pending = true
                if (o.optString("id") == s.id || bodyId == s.id) continue
                keep.put(o)
            }
            if (!pending) keep.put(JSONObject().put("op", "sleep_del").put("id", s.id))
            saveQueue(ctx, keep)
        }
        flush(ctx)
    }

    fun setPref(ctx: Context, key: String, value: Int) {
        Cloud.putLocal(ctx, "prefs", JSONObject().put("id", key).put("value", value.toString()))
        enqueue(ctx, JSONObject().put("op", "pref").put("key", key).put("value", value))
    }

    // ------------------------------------------------------------------ antrean → server
    private fun queue(ctx: Context) = try { JSONArray(sp(ctx).getString("queue", "[]")) } catch (_: Exception) { JSONArray() }
    private fun saveQueue(ctx: Context, q: JSONArray) = sp(ctx).edit().putString("queue", q.toString()).commit()

    private fun enqueue(ctx: Context, op: JSONObject) {
        synchronized(lock) { saveQueue(ctx, queue(ctx).put(op)) }
        try { Surfaces.refresh(ctx) } catch (_: Exception) { }
        flush(ctx)
    }

    fun pending(ctx: Context) = queue(ctx).length()

    @Volatile private var flushing = false

    /** Kirim antrean berurutan. Offline atau server lama (< 0.7): berhenti dan coba lagi nanti. */
    fun flush(ctx: Context, done: (() -> Unit)? = null) {
        if (!Cloud.loggedIn(ctx) || flushing) { done?.invoke(); return }
        flushing = true
        Cloud.async({
            var sent = false
            while (true) {
                val op = synchronized(lock) { queue(ctx).let { if (it.length() == 0) null else it.getJSONObject(0) } } ?: break
                try {
                    send(ctx, op)
                } catch (e: Cloud.ApiError) {
                    if (e.code == 404 && e.message == "Not Found") break // server belum 0.7: simpan dulu
                    if (e.code == 401 || e.code >= 500) break
                    // ditolak (mis. waktu tidak valid): buang supaya antrean tidak macet
                } catch (_: Exception) {
                    break // offline
                }
                synchronized(lock) { val q = queue(ctx); if (q.length() > 0) q.remove(0); saveQueue(ctx, q) }
                sent = true
            }
            if (sent) Cloud.sync(ctx)
        }) { flushing = false; try { Surfaces.refresh(ctx) } catch (_: Exception) { }; done?.invoke() }
    }

    private fun send(ctx: Context, op: JSONObject) {
        when (op.optString("op")) {
            "hyd_add" -> Cloud.request(ctx, "POST", "/v1/hydration", op.getJSONObject("body"))
            "hyd_del" -> try { Cloud.request(ctx, "DELETE", "/v1/hydration/${op.getString("id")}") } catch (e: Cloud.ApiError) { if (e.code != 404 || e.message == "Not Found") throw e }
            "sleep_start" -> {
                val body = op.getJSONObject("body")
                val row = Cloud.request(ctx, "POST", "/v1/sleep/start", body) as JSONObject
                val localId = body.getString("id")
                if (row.getString("id") != localId) { // perangkat lain sudah menekan Sleep: pakai sesi itu
                    Cloud.removeLocal(ctx, "sleep", localId); Cloud.putLocal(ctx, "sleep", row)
                    synchronized(lock) {
                        val q = queue(ctx)
                        for (i in 0 until q.length()) q.getJSONObject(i).let { if (it.optString("id") == localId) it.put("id", row.getString("id")) }
                        saveQueue(ctx, q)
                    }
                }
            }
            "sleep_wake" -> Cloud.request(ctx, "POST", "/v1/sleep/${op.getString("id")}/wake", JSONObject().put("ts", op.getLong("ts")))
            "sleep_patch" -> Cloud.request(ctx, "PATCH", "/v1/sleep/${op.getString("id")}", op.getJSONObject("body"))
            "sleep_manual" -> Cloud.request(ctx, "POST", "/v1/sleep", op.getJSONObject("body"))
            "sleep_del" -> Cloud.request(ctx, "DELETE", "/v1/sleep/${op.getString("id")}")
            "pref" -> Cloud.request(ctx, "PUT", "/v1/prefs/${op.getString("key")}", JSONObject().put("value", op.getInt("value")))
        }
    }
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
            pending.finish()
        }
    }
}
