package com.pengingat.jadwal

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.CalendarContract
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Inti logika: hitung semua pengingat yang akan datang, lalu pasang SATU alarm
 * (AlarmManager.setAlarmClock) untuk yang paling dekat. Setelah berbunyi,
 * alarm berikutnya dipasang lagi.
 */
object Scheduler {
    private const val MIN = 60_000L
    private const val HOUR = 60 * MIN
    private const val DAY = 24 * HOUR
    /** Pengingat yang telat (HP mati/terlambat) masih dibunyikan bila telatnya <= 10 menit. */
    private const val GRACE = 10 * MIN
    const val JOB_PERIODIC = 1001
    const val JOB_CONTENT = 1002
    const val JOB_FLUSH = 1003

    val ID = Locale("id", "ID")

    fun candidates(ctx: Context, now: Long = System.currentTimeMillis()): List<Reminder> {
        val p = Prefs(ctx)
        val out = mutableListOf<Reminder>()
        val ghosts = ghosts(ctx, p.snoozes)
        out += p.snoozes.filter { it !in ghosts }
        if (!p.enabled) return out.sortedBy { it.triggerAt }
        out += try { blockReminders(ctx, now, p.fired) } catch (_: Exception) { emptyList() }
        if (!CalendarRepo.hasPermission(ctx)) return out.sortedBy { it.triggerAt }

        val leads = p.leads
        val maxLead = leads.max()
        val cals = p.calendarIds
        val fired = p.fired
        val insts = CalendarRepo.instances(ctx, now - DAY, now + 2 * DAY + maxLead * MIN)

        for (i in insts) {
            if (cals.isNotEmpty() && i.calendarId.toString() !in cals) continue
            if (i.allDay) {
                if (!p.includeAllDay) continue
                // Acara seharian disimpan pada 00:00 UTC; ubah ke 07:00 waktu lokal pada hari itu.
                val localMidnight = i.begin - TimeZone.getDefault().getOffset(i.begin)
                val t = localMidnight + 7 * HOUR
                val key = "${i.eventId}|${i.begin}|ad"
                if (t >= now - GRACE && key !in fired) {
                    out += Reminder(key, t, i.eventId, localMidnight, i.title, i.location, -1, end = i.end)
                }
                continue
            }
            if (i.begin < now - MIN) continue
            for (lead in leads) {
                val t = i.begin - lead * MIN
                val key = "${i.eventId}|${i.begin}|$lead"
                if (t >= now - GRACE && key !in fired) {
                    out += Reminder(key, t, i.eventId, i.begin, i.title, i.location, lead, end = i.end)
                }
            }
        }
        return out.sortedBy { it.triggerAt }
    }

    /** Tundaan untuk sesi yang sudah dihapus atau task-nya sudah selesai: tidak berdering, tapi kembali kalau diurungkan. */
    private fun ghosts(ctx: Context, l: List<Reminder>): Set<Reminder> {
        val mine = l.filter { "blk:" in it.key }.ifEmpty { return emptySet() }
        val done = Cloud.tasks(ctx).filter { it.status == "done" }.map { it.id }.toSet()
        val live = Cloud.blocks(ctx).filter { it.taskId !in done }.map { it.id }.toSet()
        return mine.filter { it.key.substringAfter("blk:").substringBefore("|") !in live }.toSet()
    }

    /** Blok waktu (task yang dijadwalkan) -> pengingat telepon. Dari salinan lokal: tetap berdering walau offline atau sesi login berakhir. */
    private fun blockReminders(ctx: Context, now: Long, fired: Set<String>): List<Reminder> {
        val tasks = Cloud.tasks(ctx).associateBy { it.id }
        return Cloud.blocks(ctx).mapNotNull { b ->
            if (!b.ring) return@mapNotNull null
            val begin = b.startTs * 1000
            if (begin < now - MIN || begin > now + 3 * DAY) return@mapNotNull null
            val t = begin - b.ringLeadMin * MIN
            // Format kunci "<id>|<mulai ms>|<lead>" supaya pembersihan kunci lama tetap bekerja.
            val key = "blk:${b.id}|$begin|${b.ringLeadMin}"
            if (t < now - GRACE || key in fired) return@mapNotNull null
            val task = b.taskId?.let { tasks[it] }
            if (task?.status == "done") return@mapNotNull null
            Reminder(
                key, t, "blk:${b.id}".hashCode().toLong(), begin,
                task?.title ?: b.title ?: "Blok waktu", "", b.ringLeadMin, end = b.endTs * 1000,
                workTaskId = task?.takeIf { it.isWork }?.id,
            )
        }
    }

    /** Dipanggil saat alarm berbunyi: ambil yang sudah jatuh tempo & tandai sudah berbunyi. */
    @Synchronized fun due(ctx: Context, now: Long = System.currentTimeMillis()): List<Reminder> {
        val p = Prefs(ctx)
        val due = candidates(ctx, now).filter { it.triggerAt <= now + 30_000 }
        if (due.isEmpty()) return emptyList()

        val fired = p.fired.toMutableSet()
        due.filter { !it.isSnooze }.forEach { fired += it.key }
        // Bersihkan kunci lama (> 2 hari) supaya tidak menumpuk.
        fired.removeAll { k -> k.split("|").getOrNull(1)?.toLongOrNull()?.let { it < now - 2 * DAY } ?: true }
        p.fired = fired

        val dueKeys = due.map { it.key }.toSet()
        p.snoozes = p.snoozes.filter { it.key !in dueKeys }

        // Satu acara cukup sekali bunyi walau beberapa "lead" jatuh tempo bersamaan.
        return due.groupBy { it.eventKey }.map { (_, list) -> list.minBy { if (it.lead < 0) 0 else it.lead } }
    }

    @Synchronized fun addSnoozes(ctx: Context, list: List<Reminder>) {
        val p = Prefs(ctx)
        p.snoozes = p.snoozes + list
    }

    /** Lewati satu dering terdekat saja (lead lain untuk acara yang sama tetap jalan). */
    @Synchronized fun skipNext(ctx: Context): Reminder? {
        val p = Prefs(ctx)
        val next = candidates(ctx).firstOrNull() ?: return null
        if (next.isSnooze) p.snoozes = p.snoozes.filter { it.key != next.key }
        else p.fired = p.fired + next.key
        return next
    }

    /** Geser dering terdekat menjadi N menit sebelum acara. */
    fun moveNext(ctx: Context, minutesBefore: Int) {
        val n = skipNext(ctx) ?: return
        val t = n.begin - minutesBefore * MIN
        if (t > System.currentTimeMillis()) {
            addSnoozes(ctx, listOf(n.copy(key = "moved|${n.key}", triggerAt = t, lead = minutesBefore, isSnooze = true)))
        }
    }

    @Synchronized fun reschedule(ctx: Context) {
        try { rescheduleAlarm(ctx) } finally {
            try { Stale.check(ctx) } catch (_: Exception) { }
            try { Chase.check(ctx) } catch (_: Exception) { }
            Surfaces.refresh(ctx)
        }
    }

    private fun rescheduleAlarm(ctx: Context) {
        val p = Prefs(ctx)
        val now = System.currentTimeMillis()
        val am = ctx.getSystemService(AlarmManager::class.java)
        val pi = alarmPendingIntent(ctx)
        // Yang waktunya sudah lewat dibuang, supaya tidak mendadak berdering kalau task-nya dibuka lagi.
        try { ghosts(ctx, p.snoozes).filter { it.triggerAt < now }.let { if (it.isNotEmpty()) p.snoozes = p.snoozes - it.toSet() } } catch (_: Exception) { }
        val list = try { candidates(ctx, now) } catch (e: Exception) { emptyList() }

        if (list.isEmpty()) {
            am.cancel(pi)
            p.nextInfo = if (!CalendarRepo.hasPermission(ctx)) "Izin kalender belum diberikan"
            else "Tidak ada pengingat dalam 2 hari ke depan"
            return
        }
        val next = list.first()
        val at = maxOf(next.triggerAt, now + 1000)
        if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        } else {
            am.setAlarmClock(AlarmManager.AlarmClockInfo(at, showPendingIntent(ctx)), pi)
        }
        p.nextInfo = "${fmt("EEE dd/MM HH:mm", at)} — ${next.title}"
    }

    fun fmt(pattern: String, t: Long): String = SimpleDateFormat(pattern, ID).format(Date(t))

    private fun alarmPendingIntent(ctx: Context): PendingIntent =
        PendingIntent.getBroadcast(
            ctx, 0, Intent(ctx, AlarmReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    private fun showPendingIntent(ctx: Context): PendingIntent =
        PendingIntent.getActivity(
            ctx, 0, Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    /** Sinkron ulang tiap 15 menit + tiap kali isi kalender berubah. */
    fun ensureJobs(ctx: Context) {
        val js = ctx.getSystemService(JobScheduler::class.java)
        val cn = ComponentName(ctx, SyncJobService::class.java)
        if (js.getPendingJob(JOB_PERIODIC) == null) {
            js.schedule(
                JobInfo.Builder(JOB_PERIODIC, cn)
                    .setPeriodic(15 * MIN)
                    .setPersisted(true)
                    .build()
            )
        }
        scheduleContentJob(ctx)
    }

    /** Ada perubahan yang belum terkirim dan HP sedang tanpa internet: bangunkan sekali saat tersambung lagi. */
    fun scheduleFlushJob(ctx: Context) {
        ctx.getSystemService(JobScheduler::class.java).schedule(
            JobInfo.Builder(JOB_FLUSH, ComponentName(ctx, SyncJobService::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true).build())
    }

    fun scheduleContentJob(ctx: Context) {
        val js = ctx.getSystemService(JobScheduler::class.java)
        val cn = ComponentName(ctx, SyncJobService::class.java)
        js.schedule(
            JobInfo.Builder(JOB_CONTENT, cn)
                .addTriggerContentUri(
                    JobInfo.TriggerContentUri(
                        CalendarContract.CONTENT_URI,
                        JobInfo.TriggerContentUri.FLAG_NOTIFY_FOR_DESCENDANTS,
                    )
                )
                .setTriggerContentUpdateDelay(2_000)
                .setTriggerContentMaxDelay(15_000)
                .build()
        )
    }
}
