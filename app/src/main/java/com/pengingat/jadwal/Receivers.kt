package com.pengingat.jadwal

import android.app.job.JobParameters
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Dipicu AlarmManager tepat pada waktu pengingat. */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val due = try { Scheduler.due(ctx) } catch (e: Exception) { emptyList() }
        if (due.isNotEmpty()) RingService.start(ctx, due)
        Scheduler.reschedule(ctx)
    }
}

/** HP menyala ulang, aplikasi di-update, atau jam/zona waktu berubah. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED -> {
                Scheduler.reschedule(ctx)
                Scheduler.ensureJobs(ctx)
                Pomodoro.restore(ctx)
            }
        }
    }
}

class SyncJobService : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        try { Scheduler.reschedule(this) } catch (_: Exception) { }
        if (params.jobId == Scheduler.JOB_CONTENT) Scheduler.scheduleContentJob(this)
        if (params.jobId == Scheduler.JOB_PERIODIC && Cloud.loggedIn(this)) {
            // Kirim yang belum terkirim, ambil yang terbaru, sekalian periksa cadangan server.
            Cloud.push(this) { err -> if (err == null) try { Guard.checkBackup(this) } catch (_: Exception) { }; jobFinished(params, false) }
            return true
        }
        if (params.jobId == Scheduler.JOB_FLUSH && Cloud.loggedIn(this)) {
            Cloud.push(this) { jobFinished(params, false) }
            return true
        }
        return false
    }

    override fun onStopJob(params: JobParameters): Boolean = false
}
