package com.pengingat.jadwal

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.text.Html
import android.view.View
import android.widget.RemoteViews
import java.util.Calendar

/**
 * Semua yang tampil DI LUAR aplikasi: widget home screen, notifikasi "Menunggu"
 * (Live Update di Android 16+) dan notifikasi "Tidak dijawab".
 */
object Surfaces {
    private const val MIN = 60_000L
    private const val HOUR = 60 * MIN
    /** Notifikasi "Menunggu" muncul 2 jam sebelum dering. */
    private const val WINDOW = 2 * HOUR
    const val CH_NEXT = "next_v1"
    const val NOTIF_NEXT = 12
    const val NOTIF_MISSED = 11

    fun refresh(ctx: Context) {
        val now = System.currentTimeMillis()
        val list = try { Scheduler.candidates(ctx, now) } catch (e: Exception) { emptyList() }
        val next = list.firstOrNull()
        try { updateOngoing(ctx, next, now) } catch (_: Exception) { }
        try { updateWidgets(ctx, list, now) } catch (_: Exception) { }
        scheduleRefresh(ctx, next, now)
    }

    private fun hm(t: Long) = Scheduler.fmt("HH.mm", t)

    private fun openMain(ctx: Context): PendingIntent = PendingIntent.getActivity(
        ctx, 3, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun openAlarm(ctx: Context): PendingIntent = PendingIntent.getActivity(
        ctx, 4, Intent(ctx, AlarmActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    // ------------------------------------------------------------------ notifikasi "Menunggu"

    private fun ensureNextChannel(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CH_NEXT) != null) return
        val ch = NotificationChannel(CH_NEXT, "Pengingat berikutnya (lock screen)", NotificationManager.IMPORTANCE_LOW)
        ch.description = "Kartu hitung mundur 2 jam sebelum dering"
        ch.lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        ch.setShowBadge(false)
        nm.createNotificationChannel(ch)
    }

    private fun updateOngoing(ctx: Context, next: Reminder?, now: Long) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val p = Prefs(ctx)
        if (next == null || !p.showOngoing || !p.enabled || RingService.current.isNotEmpty() ||
            next.triggerAt - now > WINDOW || !nm.areNotificationsEnabled()
        ) {
            nm.cancel(NOTIF_NEXT); return
        }
        ensureNextChannel(ctx)
        val ring = next.triggerAt
        val mins = ((ring - now + MIN - 1) / MIN).coerceAtLeast(0)
        val parts = mutableListOf("Dering ${hm(ring)}")
        if (next.lead >= 0) parts += "mulai ${hm(next.begin)}"
        if (next.location.isNotBlank()) parts += next.location

        val b = Notification.Builder(ctx, CH_NEXT)
            .setSmallIcon(R.drawable.ic_stat)
            .setColor(C.ORANGE)
            .setContentTitle(next.title)
            .setContentText(parts.joinToString(" · "))
            .setSubText(if (mins > 0) "berdering $mins mnt lagi" else "segera berdering")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_REMINDER)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentIntent(openMain(ctx))
            .addAction(Notification.Action.Builder(null, "Lewati dering", ActionReceiver.pi(ctx, ActionReceiver.SKIP)).build())
        if (next.lead > 5 && next.begin - 5 * MIN > now) {
            b.addAction(Notification.Action.Builder(null, "Ubah jadi 5 mnt", ActionReceiver.pi(ctx, ActionReceiver.MOVE5)).build())
        }
        // Minta dijadikan Live Update (Android 16+). Diabaikan di versi lebih lama.
        // = Notification.EXTRA_REQUEST_PROMOTED_ONGOING; ditulis langsung supaya aman di semua versi.
        b.addExtras(Bundle().apply { putBoolean("android.requestPromotedOngoing", true) })

        if (Build.VERSION.SDK_INT >= 36) {
            b.setShowWhen(false)
            try { b.setShortCriticalText(hm(ring)) } catch (_: Throwable) { }
            try { b.setStyle(progressStyle(next, now)) } catch (_: Throwable) { }
        } else {
            // Versi lama: hitung mundur berjalan sendiri tanpa perlu update.
            b.setWhen(ring).setShowWhen(true).setUsesChronometer(true).setChronometerCountDown(true)
        }
        nm.notify(NOTIF_NEXT, b.build())
    }

    /** Garis waktu: [mulai jendela] --oranye-- (titik dering) --abu-- [mulai acara]. */
    @android.annotation.TargetApi(36)
    private fun progressStyle(next: Reminder, now: Long): Notification.Style {
        val ring = next.triggerAt
        val start = ring - WINDOW
        val end = maxOf(next.begin, ring)
        val total = ((end - start) / MIN).toInt().coerceAtLeast(2)
        val ringPos = ((ring - start) / MIN).toInt().coerceIn(1, total)
        val prog = ((now - start) / MIN).toInt().coerceIn(0, total)
        val segs = mutableListOf(Notification.ProgressStyle.Segment(ringPos).setColor(C.ORANGE))
        if (total - ringPos > 0) segs += Notification.ProgressStyle.Segment(total - ringPos).setColor(Color.parseColor("#9A9586"))
        return Notification.ProgressStyle()
            .setStyledByProgress(true)
            .setProgressSegments(segs)
            .setProgressPoints(listOf(Notification.ProgressStyle.Point(ringPos).setColor(C.INK)))
            .setProgress(prog)
    }

    // ------------------------------------------------------------------ notifikasi "Tidak dijawab"

    fun postMissed(ctx: Context, list: List<Reminder>) {
        if (list.isEmpty()) return
        RingService.ensureChannels(ctx)
        val p = Prefs(ctx)
        val first = list.first()
        val now = System.currentTimeMillis()
        val more = if (list.size > 1) " (+${list.size - 1})" else ""
        val sub = if (first.lead < 0) "Acara seharian hari ini" else {
            val m = (first.begin - now + 30_000) / MIN
            if (m > 0) "Mulai ${hm(first.begin)} · $m menit lagi" else "Mulai ${hm(first.begin)}"
        }
        val n = Notification.Builder(ctx, RingService.CH_INFO)
            .setSmallIcon(R.drawable.ic_stat)
            .setColor(Color.parseColor("#B4532F"))
            .setContentTitle("Tidak dijawab: ${first.title}$more")
            .setContentText(sub)
            .setCategory(Notification.CATEGORY_REMINDER)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentIntent(openMain(ctx))
            .setAutoCancel(true)
            .addAction(Notification.Action.Builder(null, "Sudah tahu", ActionReceiver.pi(ctx, ActionReceiver.MISSED_ACK)).build())
            .addAction(
                Notification.Action.Builder(
                    null, "Bunyikan lagi ${p.snoozeMinutes} mnt",
                    ActionReceiver.pi(ctx, ActionReceiver.MISSED_SNOOZE, Reminder.listToJson(list)),
                ).build()
            )
            .build()
        ctx.getSystemService(NotificationManager::class.java).notify(NOTIF_MISSED, n)
    }

    // ------------------------------------------------------------------ widget

    private fun sameDay(a: Long, b: Long): Boolean {
        val x = Calendar.getInstance().apply { timeInMillis = a }
        val y = Calendar.getInstance().apply { timeInMillis = b }
        return x.get(Calendar.YEAR) == y.get(Calendar.YEAR) && x.get(Calendar.DAY_OF_YEAR) == y.get(Calendar.DAY_OF_YEAR)
    }

    fun updateWidgets(ctx: Context, list: List<Reminder>, now: Long) {
        val mgr = AppWidgetManager.getInstance(ctx) ?: return
        val ids = mgr.getAppWidgetIds(ComponentName(ctx, NextWidgetProvider::class.java))
        if (ids.isEmpty()) return
        mgr.updateAppWidget(ids, buildWidget(ctx, list, now))
    }

    private fun buildWidget(ctx: Context, list: List<Reminder>, now: Long): RemoteViews {
        val pkg = ctx.packageName
        val p = Prefs(ctx)

        // 1) Sedang berdering
        val ringing = RingService.current.toList()
        if (ringing.isNotEmpty()) {
            val r = ringing.first()
            return RemoteViews(pkg, R.layout.widget_ring).apply {
                setTextViewText(R.id.tv_title, r.title + if (ringing.size > 1) "  +${ringing.size - 1}" else "")
                setTextViewText(R.id.tv_sub, RingService.describe(r, now))
                setTextViewText(R.id.btn_snooze, "Tunda ${p.snoozeMinutes} mnt")
                setOnClickPendingIntent(R.id.btn_snooze, RingService.command(ctx, RingService.ACTION_SNOOZE))
                setOnClickPendingIntent(R.id.btn_stop, RingService.command(ctx, RingService.ACTION_DISMISS))
                setOnClickPendingIntent(R.id.w_root, openAlarm(ctx))
            }
        }

        // 2) Belum siap
        val missing = Readiness.missing(ctx)
        if (!p.enabled || missing.isNotEmpty()) {
            val body = if (!p.enabled) "Pengingat sedang <b>dinonaktifkan</b> di aplikasi."
            else {
                val names = missing.map { "<b>$it</b>" }
                val joined = if (names.size == 1) names[0] else names.dropLast(1).joinToString(", ") + " dan " + names.last()
                "${missing.size} pengaturan belum beres: $joined. Dering bisa telat."
            }
            return RemoteViews(pkg, R.layout.widget_warn).apply {
                setTextViewText(R.id.tv_body, Html.fromHtml(body, Html.FROM_HTML_MODE_LEGACY))
                setOnClickPendingIntent(R.id.btn_fix, openMain(ctx))
                setOnClickPendingIntent(R.id.w_root, openMain(ctx))
            }
        }

        // 3) Ada dering hari ini
        val next = list.firstOrNull()
        if (next != null && sameDay(next.triggerAt, now)) {
            val mins = ((next.triggerAt - now + MIN - 1) / MIN).coerceAtLeast(0)
            val (num, unit) = if (mins < 60) "$mins" to "mnt lagi" else "${mins / 60}" to "jam lagi"
            val time = when {
                next.lead < 0 -> "Seharian"
                next.end > next.begin -> "${hm(next.begin)}–${hm(next.end)}"
                else -> hm(next.begin)
            }
            return RemoteViews(pkg, R.layout.widget_next).apply {
                setTextViewText(R.id.tv_label, if (next.isSnooze) "DERING DITUNDA" else "PENGINGAT BERIKUTNYA")
                setTextViewText(R.id.tv_title, next.title)
                setTextViewText(R.id.tv_time, time)
                setTextViewText(R.id.tv_loc, next.location)
                setViewVisibility(R.id.row_loc, if (next.location.isBlank()) View.GONE else View.VISIBLE)
                setTextViewText(R.id.tv_num, num)
                setTextViewText(R.id.tv_unit, unit)
                setOnClickPendingIntent(R.id.btn_skip, ActionReceiver.pi(ctx, ActionReceiver.SKIP))
                setOnClickPendingIntent(R.id.btn_open, openMain(ctx))
                setOnClickPendingIntent(R.id.w_root, openMain(ctx))
            }
        }

        // 4) Kosong hari ini
        val sub = when {
            next == null -> "Tidak ada jadwal 2 hari ke depan"
            sameDay(next.triggerAt, now + 24 * HOUR) -> "Besok · pertama ${hm(next.triggerAt)} — ${next.title}"
            else -> "${Scheduler.fmt("EEE dd/MM HH.mm", next.triggerAt)} — ${next.title}"
        }
        return RemoteViews(pkg, R.layout.widget_empty).apply {
            setTextViewText(R.id.tv_sub, sub)
            setOnClickPendingIntent(R.id.w_root, openMain(ctx))
        }
    }

    // ------------------------------------------------------------------ penyegaran berkala

    /** Hitung mundur di widget/notifikasi diperbarui: tiap menit (<1 jam), tiap 5 menit (<3 jam). */
    private fun scheduleRefresh(ctx: Context, next: Reminder?, now: Long) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getBroadcast(
            ctx, 7, Intent(ctx, RefreshReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        if (next == null) { am.cancel(pi); return }
        val d = next.triggerAt - now
        when {
            d <= 0 -> am.cancel(pi)
            d <= HOUR -> am.set(AlarmManager.RTC, now + MIN, pi)
            d <= WINDOW + HOUR -> am.set(AlarmManager.RTC, now + 5 * MIN, pi)
            // Bangunkan tepat saat jendela 2 jam dimulai agar kartu lock screen muncul.
            else -> am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.triggerAt - WINDOW, pi)
        }
    }
}

/** Pengecekan izin & pengaturan penting (dipakai widget). */
object Readiness {
    fun missing(ctx: Context): List<String> {
        val out = mutableListOf<String>()
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val am = ctx.getSystemService(AlarmManager::class.java)
        val pm = ctx.getSystemService(PowerManager::class.java)
        if (!CalendarRepo.hasPermission(ctx)) out += "izin kalender"
        if (!nm.areNotificationsEnabled()) out += "notifikasi"
        if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) out += "alarm tepat waktu"
        if (Build.VERSION.SDK_INT >= 34 && !nm.canUseFullScreenIntent()) out += "layar penuh"
        if (!pm.isIgnoringBatteryOptimizations(ctx.packageName)) out += "optimasi baterai"
        return out
    }
}

class NextWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) = Surfaces.refresh(ctx)
    override fun onEnabled(ctx: Context) { Scheduler.ensureJobs(ctx); Surfaces.refresh(ctx) }
    override fun onAppWidgetOptionsChanged(ctx: Context, mgr: AppWidgetManager, id: Int, opts: Bundle?) = Surfaces.refresh(ctx)
}

class RefreshReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) = Surfaces.refresh(ctx)
}

/** Tombol di widget & notifikasi. */
class ActionReceiver : BroadcastReceiver() {
    companion object {
        const val SKIP = "skip"
        const val MOVE5 = "move5"
        const val MISSED_ACK = "missed_ack"
        const val MISSED_SNOOZE = "missed_snooze"
        private const val EXTRA = "list"

        fun pi(ctx: Context, action: String, extra: String? = null): PendingIntent =
            PendingIntent.getBroadcast(
                ctx, action.hashCode(),
                Intent(ctx, ActionReceiver::class.java).setAction(action).apply { if (extra != null) putExtra(EXTRA, extra) },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        when (intent.action) {
            SKIP -> Scheduler.skipNext(ctx)
            MOVE5 -> Scheduler.moveNext(ctx, 5)
            MISSED_ACK -> nm.cancel(Surfaces.NOTIF_MISSED)
            MISSED_SNOOZE -> {
                val now = System.currentTimeMillis()
                val mins = Prefs(ctx).snoozeMinutes
                val list = Reminder.listFromJson(intent.getStringExtra(EXTRA)).map {
                    it.copy(key = "snooze|$now|${it.key}", triggerAt = now + mins * 60_000L, isSnooze = true)
                }
                if (list.isNotEmpty()) Scheduler.addSnoozes(ctx, list)
                nm.cancel(Surfaces.NOTIF_MISSED)
            }
            else -> return
        }
        Scheduler.reschedule(ctx)
    }
}
