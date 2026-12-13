package com.pengingat.jadwal

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.os.Bundle
import org.json.JSONArray
import org.json.JSONObject

/**
 * Pomodoro di HP. Tanpa service yang hidup terus: akhir tiap fase dijadwalkan lewat AlarmManager,
 * notifikasi memakai hitung mundur bawaan sistem, jadi tetap tepat walau layar mati dan hemat baterai.
 * Catatan 🍅 dikirim ke server (/v1/focus) — antre dulu kalau sedang offline.
 */
object Pomodoro {
    enum class Phase { IDLE, WORK, SHORT, LONG }

    data class State(
        val phase: Phase,
        val taskId: String?,
        val title: String,
        val startedAt: Long,     // awal fase (ms)
        val endAt: Long,         // akhir fase kalau berjalan (ms)
        val pausedLeft: Long,    // sisa ms kalau dijeda, -1 kalau berjalan
        val done: Int,           // 🍅 selesai dalam siklus ini
    ) {
        val active get() = phase != Phase.IDLE
        val paused get() = pausedLeft >= 0
        fun left(now: Long = System.currentTimeMillis()) = if (paused) pausedLeft else (endAt - now).coerceAtLeast(0)
        val total get() = endAt - startedAt
    }

    data class Config(val work: Int, val short: Int, val long: Int, val every: Int)

    private const val CH = "focus_v1"
    private const val CH_ALERT = "focus_alert_v1"
    const val NOTIF = 21
    private const val NOTIF_ALERT = 22
    private const val MIN = 60_000L

    const val A_PAUSE = "pomo_pause"
    const val A_RESUME = "pomo_resume"
    const val A_SKIP = "pomo_skip"
    const val A_STOP = "pomo_stop"
    const val A_END = "pomo_end"

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("pomodoro", Context.MODE_PRIVATE)

    // ------------------------------------------------------------------ pengaturan & status

    fun config(ctx: Context): Config = sp(ctx).let {
        Config(it.getInt("work", 25), it.getInt("short", 5), it.getInt("long", 15), it.getInt("every", 4))
    }

    fun setConfig(ctx: Context, c: Config) = sp(ctx).edit()
        .putInt("work", c.work.coerceIn(1, 180)).putInt("short", c.short.coerceIn(1, 60))
        .putInt("long", c.long.coerceIn(1, 90)).putInt("every", c.every.coerceIn(1, 12)).apply()

    fun state(ctx: Context): State = sp(ctx).let {
        State(
            runCatching { Phase.valueOf(it.getString("phase", "IDLE")!!) }.getOrDefault(Phase.IDLE),
            it.getString("task", null), it.getString("title", "") ?: "",
            it.getLong("start", 0), it.getLong("end", 0), it.getLong("paused", -1), it.getInt("done", 0),
        )
    }

    private fun save(ctx: Context, s: State) = sp(ctx).edit()
        .putString("phase", s.phase.name).putString("task", s.taskId).putString("title", s.title)
        .putLong("start", s.startedAt).putLong("end", s.endAt).putLong("paused", s.pausedLeft).putInt("done", s.done).commit()

    fun minutesOf(ctx: Context, p: Phase) = config(ctx).let {
        when (p) { Phase.WORK -> it.work; Phase.SHORT -> it.short; Phase.LONG -> it.long; Phase.IDLE -> 0 }
    }

    /** Fase berikutnya setelah [s] selesai. */
    fun nextPhase(ctx: Context, s: State): Phase = when (s.phase) {
        Phase.WORK -> if ((s.done + 1) % config(ctx).every == 0) Phase.LONG else Phase.SHORT
        else -> Phase.WORK
    }

    fun label(p: Phase) = when (p) {
        Phase.WORK -> "Fokus"; Phase.SHORT -> "Istirahat"; Phase.LONG -> "Istirahat panjang"; Phase.IDLE -> "Fokus"
    }

    // ------------------------------------------------------------------ aksi

    fun start(ctx: Context, taskId: String?, title: String) {
        val now = System.currentTimeMillis()
        val keepCount = state(ctx).let { if (it.active && it.taskId == taskId) it.done else 0 }
        begin(ctx, State(Phase.WORK, taskId, title, now, now + minutesOf(ctx, Phase.WORK) * MIN, -1, keepCount))
    }

    fun pause(ctx: Context) {
        val s = state(ctx); if (!s.active || s.paused) return
        cancelAlarm(ctx)
        save(ctx, s.copy(pausedLeft = s.left()))
        changed(ctx)
    }

    fun resume(ctx: Context) {
        val s = state(ctx); if (!s.active || !s.paused) return
        val now = System.currentTimeMillis()
        // Geser awal fase supaya progress tetap benar.
        begin(ctx, s.copy(startedAt = now - (s.total - s.pausedLeft), endAt = now + s.pausedLeft, pausedLeft = -1))
    }

    /** Lewati fase ini. Fokus yang dilewati tidak dicatat sebagai 🍅. */
    fun skip(ctx: Context) {
        val s = state(ctx); if (!s.active) return
        advance(ctx, s, completed = false)
    }

    fun stop(ctx: Context) {
        val s = state(ctx)
        cancelAlarm(ctx)
        // Sama seperti di PC: 🍅 yang dihentikan di tengah jalan tidak dicatat.
        if (!s.active) return
        save(ctx, State(Phase.IDLE, null, "", 0, 0, -1, 0))
        ctx.getSystemService(NotificationManager::class.java).cancel(NOTIF)
        changed(ctx)
    }

    /** Dipanggil alarm saat fase habis. */
    fun onPhaseEnd(ctx: Context) {
        val s = state(ctx)
        if (!s.active || s.paused) return
        if (System.currentTimeMillis() < s.endAt - 2_000) { scheduleAlarm(ctx, s.endAt); return }
        advance(ctx, s, completed = true)
    }

    private fun advance(ctx: Context, s: State, completed: Boolean) {
        val now = System.currentTimeMillis()
        var done = s.done
        if (s.phase == Phase.WORK && completed) {
            log(ctx, s, minutesOf(ctx, Phase.WORK), now)
            done += 1
        }
        val next = when {
            s.phase != Phase.WORK -> Phase.WORK
            completed && done % config(ctx).every == 0 -> Phase.LONG
            else -> Phase.SHORT
        }
        if (s.phase == Phase.LONG) done = 0
        if (completed) alert(ctx, next, s.title)
        begin(ctx, State(next, s.taskId, s.title, now, now + minutesOf(ctx, next) * MIN, -1, done))
    }

    private fun begin(ctx: Context, s: State) {
        save(ctx, s)
        scheduleAlarm(ctx, s.endAt)
        changed(ctx)
    }

    private fun changed(ctx: Context) {
        try { notifyOngoing(ctx) } catch (_: Exception) { }
        try { Surfaces.refresh(ctx) } catch (_: Exception) { }
    }

    // ------------------------------------------------------------------ alarm akhir fase

    private fun endIntent(ctx: Context) = PendingIntent.getBroadcast(
        ctx, 21, Intent(ctx, PomodoroReceiver::class.java).setAction(A_END),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun scheduleAlarm(ctx: Context, at: Long) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val pi = endIntent(ctx)
        if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        else am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
    }

    private fun cancelAlarm(ctx: Context) = ctx.getSystemService(AlarmManager::class.java).cancel(endIntent(ctx))

    /** Setelah HP restart: pasang lagi alarm, atau selesaikan fase yang sudah lewat. */
    fun restore(ctx: Context) {
        val s = state(ctx)
        if (!s.active) return
        if (s.paused) { changed(ctx); return }
        if (s.endAt <= System.currentTimeMillis()) onPhaseEnd(ctx) else begin(ctx, s)
    }

    // ------------------------------------------------------------------ catatan 🍅 (antre lalu kirim)

    private fun log(ctx: Context, s: State, minutes: Int, end: Long) {
        val f = Cloud.Focus("and$end", s.taskId, (end - minutes * MIN) / 1000, end / 1000, minutes.coerceIn(1, 240))
        val q = queue(ctx).apply { put(JSONObject().put("id", f.id).put("task_id", f.taskId ?: JSONObject.NULL)
            .put("start_ts", f.startTs).put("end_ts", f.endTs).put("minutes", f.minutes)) }
        sp(ctx).edit().putString("queue", q.toString()).commit()
        flush(ctx)
    }

    private fun queue(ctx: Context) = try { JSONArray(sp(ctx).getString("queue", "[]")) } catch (_: Exception) { JSONArray() }

    fun pending(ctx: Context): List<Cloud.Focus> {
        val q = queue(ctx)
        return (0 until q.length()).map { q.getJSONObject(it) }.map {
            Cloud.Focus(it.getString("id"), if (it.isNull("task_id")) null else it.optString("task_id"),
                it.optLong("start_ts"), it.optLong("end_ts"), it.optInt("minutes"))
        }
    }

    /** Kirim antrean ke server; yang gagal tetap di antrean. Aman dipanggil kapan saja. */
    fun flush(ctx: Context) {
        if (!Cloud.loggedIn(ctx) || pending(ctx).isEmpty()) return
        Cloud.async({
            val sent = mutableSetOf<String>()
            for (f in pending(ctx)) {
                try { Cloud.postFocus(ctx, f); sent += f.id } catch (e: Cloud.ApiError) { if (e.code in 400..499 && e.code != 401) sent += f.id }
            }
            if (sent.isNotEmpty()) {
                synchronized(this) {
                    val keep = JSONArray()
                    val q = queue(ctx)
                    for (i in 0 until q.length()) if (q.getJSONObject(i).getString("id") !in sent) keep.put(q.getJSONObject(i))
                    sp(ctx).edit().putString("queue", keep.toString()).commit()
                }
                Cloud.sync(ctx)
            }
        }) { }
    }

    // ------------------------------------------------------------------ notifikasi

    fun ensureChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CH) == null) nm.createNotificationChannel(
            NotificationChannel(CH, "Pomodoro (timer berjalan)", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Hitung mundur fokus & istirahat"
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                setShowBadge(false)
            })
        if (nm.getNotificationChannel(CH_ALERT) == null) nm.createNotificationChannel(
            NotificationChannel(CH_ALERT, "Pomodoro (ganti fase)", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Bunyi singkat saat fokus atau istirahat selesai"
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT).build())
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 250, 150, 250)
            })
    }

    private fun action(ctx: Context, a: String) = PendingIntent.getBroadcast(
        ctx, a.hashCode(), Intent(ctx, PomodoroReceiver::class.java).setAction(a),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun openFocus(ctx: Context): PendingIntent = PendingIntent.getActivity(
        ctx, 23, Intent(ctx, FocusActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun mmss(ms: Long): String { val s = (ms + 999) / 1000; return "%02d:%02d".format(s / 60, s % 60) }

    private fun notifyOngoing(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val s = state(ctx)
        if (!s.active) { nm.cancel(NOTIF); return }
        ensureChannels(ctx)
        val every = config(ctx).every
        val count = if (s.phase == Phase.WORK) "🍅 ${s.done + 1}/$every" else "🍅 ${s.done}/$every"
        val b = Notification.Builder(ctx, CH)
            .setSmallIcon(R.drawable.ic_stat)
            .setColor(C.ORANGE)
            .setContentTitle(if (s.phase == Phase.WORK) s.title.ifBlank { "Fokus umum" } else label(s.phase))
            .setSubText("${label(s.phase)} · $count")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentIntent(openFocus(ctx))
        if (s.paused) {
            b.setContentText("Dijeda · sisa ${mmss(s.pausedLeft)}").setShowWhen(false)
            b.addAction(Notification.Action.Builder(null, "Lanjut", action(ctx, A_RESUME)).build())
        } else {
            b.setContentText(if (s.phase == Phase.WORK) "Fokus sampai ${Scheduler.fmt("HH.mm", s.endAt)}" else "Lalu fokus lagi: ${s.title.ifBlank { "Fokus umum" }}")
            b.setWhen(s.endAt).setShowWhen(true).setUsesChronometer(true).setChronometerCountDown(true)
            b.addAction(Notification.Action.Builder(null, "Jeda", action(ctx, A_PAUSE)).build())
        }
        b.addAction(Notification.Action.Builder(null, "Lewati", action(ctx, A_SKIP)).build())
        b.addAction(Notification.Action.Builder(null, "Stop", action(ctx, A_STOP)).build())
        b.addExtras(Bundle().apply { putBoolean("android.requestPromotedOngoing", true) })
        if (Build.VERSION.SDK_INT >= 36) {
            try { b.setShortCriticalText(if (s.paused) "Jeda" else Scheduler.fmt("HH.mm", s.endAt)) } catch (_: Throwable) { }
            try {
                val total = (s.total / 1000).toInt().coerceAtLeast(1)
                b.setStyle(Notification.ProgressStyle().setStyledByProgress(true)
                    .setProgressSegments(listOf(Notification.ProgressStyle.Segment(total).setColor(C.ORANGE)))
                    .setProgress((total - s.left() / 1000).toInt().coerceIn(0, total)))
            } catch (_: Throwable) { }
        }
        nm.notify(NOTIF, b.build())
    }

    private fun alert(ctx: Context, next: Phase, title: String) {
        ensureChannels(ctx)
        val text = when (next) {
            Phase.WORK -> "Istirahat selesai. Lanjut fokus ${minutesOf(ctx, next)} mnt: ${title.ifBlank { "Fokus umum" }}"
            Phase.LONG -> "🍅 selesai! Istirahat panjang ${minutesOf(ctx, next)} mnt."
            else -> "🍅 selesai! Istirahat ${minutesOf(ctx, next)} mnt."
        }
        val n = Notification.Builder(ctx, CH_ALERT)
            .setSmallIcon(R.drawable.ic_stat)
            .setColor(C.ORANGE)
            .setContentTitle(if (next == Phase.WORK) "Waktunya fokus" else "Waktunya istirahat")
            .setContentText(text)
            .setAutoCancel(true)
            .setTimeoutAfter(60_000)
            .setCategory(Notification.CATEGORY_REMINDER)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentIntent(openFocus(ctx))
            .build()
        ctx.getSystemService(NotificationManager::class.java).notify(NOTIF_ALERT, n)
    }
}

/** Tombol notifikasi & alarm akhir fase. */
class PomodoroReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.action) {
            Pomodoro.A_END -> Pomodoro.onPhaseEnd(ctx)
            Pomodoro.A_PAUSE -> Pomodoro.pause(ctx)
            Pomodoro.A_RESUME -> Pomodoro.resume(ctx)
            Pomodoro.A_SKIP -> Pomodoro.skip(ctx)
            Pomodoro.A_STOP -> Pomodoro.stop(ctx)
        }
    }
}
