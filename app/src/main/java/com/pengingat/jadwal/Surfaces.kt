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
        ctx, 3, Intent(ctx, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun openSettings(ctx: Context): PendingIntent = PendingIntent.getActivity(
        ctx, 5, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** Tombol mikrofon: layar Catat suara dan langsung merekam. Kembali = ke Home, seperti pintasan ikonnya. */
    private fun RemoteViews.mic(ctx: Context) = setOnClickPendingIntent(R.id.btn_mic, PendingIntent.getActivities(
        ctx, 6, arrayOf(Intent(ctx, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP), Intent(ctx, VoiceActivity::class.java).setAction(VoiceActivity.RECORD)),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    ))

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

    private class WState(
        val ringing: List<Reminder>,
        val missing: List<String>,
        val enabled: Boolean,
        val list: List<Reminder>,
        val next: Reminder?,
        val nextToday: Boolean,
    ) {
        val warn get() = !enabled || missing.isNotEmpty()
    }

    fun updateWidgets(ctx: Context, list: List<Reminder>, now: Long) {
        val mgr = AppWidgetManager.getInstance(ctx) ?: return
        val next = list.firstOrNull()
        val st = WState(
            RingService.current.toList(), Readiness.missing(ctx), Prefs(ctx).enabled,
            list, next, next != null && sameDay(next.triggerAt, now),
        )
        fun push(cls: Class<*>, build: () -> RemoteViews) {
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, cls))
            if (ids.isNotEmpty()) try { mgr.updateAppWidget(ids, build()) } catch (_: Exception) { }
        }
        push(NextWidgetProvider::class.java) { buildMedium(ctx, st, now) }
        push(SmallWidgetProvider::class.java) { buildSmall(ctx, st, now) }
        push(SlimWidgetProvider::class.java) { buildSlim(ctx, st, now) }
        push(LargeWidgetProvider::class.java) { buildLarge(ctx, st, now) }
        push(DailyWidgetProvider::class.java) { buildDaily(ctx) }
        val hasToki = listOf(TokiWidgetProvider::class.java, TokiWideWidgetProvider::class.java)
            .any { mgr.getAppWidgetIds(ComponentName(ctx, it)).isNotEmpty() }
        if (hasToki) {
            val mood = toki(ctx, st, now)
            push(TokiWidgetProvider::class.java) { buildToki(ctx, mood, wide = false) }
            push(TokiWideWidgetProvider::class.java) { buildToki(ctx, mood, wide = true) }
        }
    }

    private fun countdown(r: Reminder, now: Long): Pair<String, String> {
        val mins = ((r.triggerAt - now + MIN - 1) / MIN).coerceAtLeast(0)
        return if (mins < 60) "$mins" to "mnt lagi" else "${mins / 60}" to "jam lagi"
    }

    private fun eventTime(r: Reminder) = when {
        r.lead < 0 -> "Seharian"
        r.end > r.begin -> "${hm(r.begin)}–${hm(r.end)}"
        else -> hm(r.begin)
    }

    private fun emptySub(next: Reminder?, now: Long, short: Boolean = false) = when {
        next == null -> "Tidak ada jadwal 2 hari ke depan"
        sameDay(next.triggerAt, now + 24 * HOUR) ->
            if (short) "Besok ${hm(next.triggerAt)} — ${next.title}" else "Besok · pertama ${hm(next.triggerAt)} — ${next.title}"
        else -> "${Scheduler.fmt("EEE dd/MM HH.mm", next.triggerAt)} — ${next.title}"
    }

    private fun warnHtml(st: WState): String {
        if (!st.enabled) return "Pengingat sedang <b>dinonaktifkan</b> di aplikasi."
        val names = st.missing.map { "<b>$it</b>" }
        val joined = if (names.size == 1) names[0] else names.dropLast(1).joinToString(", ") + " dan " + names.last()
        return "${st.missing.size} pengaturan belum beres: $joined. Dering bisa telat."
    }

    private fun warnShort(st: WState) =
        if (!st.enabled) "Dinonaktifkan di aplikasi" else "${st.missing.size} pengaturan belum beres"

    // ---- Sedang 4×2
    private fun buildMedium(ctx: Context, st: WState, now: Long): RemoteViews {
        val pkg = ctx.packageName
        val p = Prefs(ctx)
        if (st.ringing.isNotEmpty()) {
            val r = st.ringing.first()
            return RemoteViews(pkg, R.layout.widget_ring).apply {
                setTextViewText(R.id.tv_title, r.title + if (st.ringing.size > 1) "  +${st.ringing.size - 1}" else "")
                setTextViewText(R.id.tv_sub, RingService.describe(r, now))
                setTextViewText(R.id.btn_snooze, "Tunda ${p.snoozeMinutes} mnt")
                setOnClickPendingIntent(R.id.btn_snooze, RingService.command(ctx, RingService.ACTION_SNOOZE))
                setOnClickPendingIntent(R.id.btn_stop, RingService.command(ctx, RingService.ACTION_DISMISS))
                setOnClickPendingIntent(R.id.w_root, openAlarm(ctx))
            }
        }
        if (st.warn) {
            return RemoteViews(pkg, R.layout.widget_warn).apply {
                setTextViewText(R.id.tv_body, Html.fromHtml(warnHtml(st), Html.FROM_HTML_MODE_LEGACY))
                setOnClickPendingIntent(R.id.btn_fix, openSettings(ctx))
                setOnClickPendingIntent(R.id.w_root, openMain(ctx))
            }
        }
        val next = st.next
        if (next != null && st.nextToday) {
            val (num, unit) = countdown(next, now)
            return RemoteViews(pkg, R.layout.widget_next).apply {
                mic(ctx)
                setTextViewText(R.id.tv_label, if (next.isSnooze) "DERING DITUNDA" else "PENGINGAT BERIKUTNYA")
                setTextViewText(R.id.tv_title, next.title)
                setTextViewText(R.id.tv_time, eventTime(next))
                setTextViewText(R.id.tv_loc, next.location)
                setViewVisibility(R.id.row_loc, if (next.location.isBlank()) View.GONE else View.VISIBLE)
                setTextViewText(R.id.tv_num, num)
                setTextViewText(R.id.tv_unit, unit)
                setOnClickPendingIntent(R.id.btn_skip, ActionReceiver.pi(ctx, ActionReceiver.SKIP))
                setOnClickPendingIntent(R.id.btn_open, openMain(ctx))
                setOnClickPendingIntent(R.id.w_root, openMain(ctx))
            }
        }
        return RemoteViews(pkg, R.layout.widget_empty).apply {
            mic(ctx)
            setTextViewText(R.id.tv_sub, emptySub(next, now))
            setOnClickPendingIntent(R.id.w_root, openMain(ctx))
        }
    }

    // ---- Kecil 2×2
    private fun buildSmall(ctx: Context, st: WState, now: Long): RemoteViews {
        val pkg = ctx.packageName
        if (st.ringing.isNotEmpty()) return RemoteViews(pkg, R.layout.widget_s_ring).apply {
            setTextViewText(R.id.tv_title, st.ringing.first().title)
            setOnClickPendingIntent(R.id.btn_stop, RingService.command(ctx, RingService.ACTION_DISMISS))
            setOnClickPendingIntent(R.id.w_root, openAlarm(ctx))
        }
        if (st.warn) return RemoteViews(pkg, R.layout.widget_s_warn).apply {
            setTextViewText(R.id.tv_body, warnShort(st))
            setOnClickPendingIntent(R.id.btn_fix, openSettings(ctx))
            setOnClickPendingIntent(R.id.w_root, openMain(ctx))
        }
        val next = st.next
        if (next != null && st.nextToday) return RemoteViews(pkg, R.layout.widget_s_next).apply {
            mic(ctx)
            setTextViewText(R.id.tv_label, if (next.isSnooze) "Ditunda" else "Berikutnya")
            setTextViewText(R.id.tv_time, if (next.lead < 0) "Hari ini" else hm(next.begin))
            setTextViewText(R.id.tv_title, next.title)
            setTextViewText(R.id.tv_pill, "Dering ${hm(next.triggerAt)}")
            setOnClickPendingIntent(R.id.w_root, openMain(ctx))
        }
        return RemoteViews(pkg, R.layout.widget_s_empty).apply {
            mic(ctx)
            setTextViewText(R.id.tv_sub, if (next == null) "2 hari ke depan kosong" else emptySub(next, now, short = true))
            setOnClickPendingIntent(R.id.w_root, openMain(ctx))
        }
    }

    // ---- Tipis 4×1
    private fun buildSlim(ctx: Context, st: WState, now: Long): RemoteViews {
        val pkg = ctx.packageName
        if (st.ringing.isNotEmpty()) return RemoteViews(pkg, R.layout.widget_l1_ring).apply {
            setTextViewText(R.id.tv_title, st.ringing.first().title)
            setOnClickPendingIntent(R.id.btn_stop, RingService.command(ctx, RingService.ACTION_DISMISS))
            setOnClickPendingIntent(R.id.w_root, openAlarm(ctx))
        }
        if (st.warn) return RemoteViews(pkg, R.layout.widget_l1_warn).apply {
            setTextViewText(R.id.tv_body, warnShort(st) + " · ketuk untuk perbaiki")
            setOnClickPendingIntent(R.id.w_root, openMain(ctx))
        }
        val next = st.next
        if (next != null && st.nextToday) {
            val (num, unit) = countdown(next, now)
            return RemoteViews(pkg, R.layout.widget_l1_next).apply {
                mic(ctx)
                setTextViewText(R.id.tv_title, next.title)
                setTextViewText(R.id.tv_sub, "${if (next.lead < 0) "Seharian" else hm(next.begin)} · berdering ${hm(next.triggerAt)}")
                setTextViewText(R.id.tv_num, num)
                setTextViewText(R.id.tv_unit, unit)
                setOnClickPendingIntent(R.id.w_root, openMain(ctx))
            }
        }
        return RemoteViews(pkg, R.layout.widget_l1_empty).apply {
            mic(ctx)
            setTextViewText(R.id.tv_sub, emptySub(next, now, short = true))
            setOnClickPendingIntent(R.id.w_root, openMain(ctx))
        }
    }

    // ---- Besar 4×4: agenda hari ini
    private val ROWS = intArrayOf(R.id.row0, R.id.row1, R.id.row2, R.id.row3, R.id.row4)
    private val TS = intArrayOf(R.id.t0, R.id.t1, R.id.t2, R.id.t3, R.id.t4)
    private val NS = intArrayOf(R.id.n0, R.id.n1, R.id.n2, R.id.n3, R.id.n4)
    private val SS = intArrayOf(R.id.s0, R.id.s1, R.id.s2, R.id.s3, R.id.s4)
    private val IS = intArrayOf(R.id.i0, R.id.i1, R.id.i2, R.id.i3, R.id.i4)

    private fun dayStart(t: Long): Long = Calendar.getInstance().apply {
        timeInMillis = t; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    /** Acara (bukan pengingat) pada hari yang dimulai di [start], sesuai pilihan kalender. */
    private fun dayEvents(ctx: Context, start: Long): Pair<List<CalendarRepo.Inst>, List<CalendarRepo.Inst>> {
        val end = start + 24 * HOUR
        val cals = Prefs(ctx).calendarIds
        val all = CalendarRepo.instances(ctx, start - 24 * HOUR, end + 24 * HOUR)
            .filter { cals.isEmpty() || it.calendarId.toString() in cals }
        val utc = java.util.TimeZone.getTimeZone("UTC")
        val local = Calendar.getInstance().apply { timeInMillis = start }
        val allDay = all.filter { it.allDay }.filter {
            val c = Calendar.getInstance(utc).apply { timeInMillis = it.begin }
            c.get(Calendar.YEAR) == local.get(Calendar.YEAR) && c.get(Calendar.DAY_OF_YEAR) == local.get(Calendar.DAY_OF_YEAR)
        }
        val timed = all.filter { !it.allDay && it.begin < end && maxOf(it.end, it.begin + 1) > start }.sortedBy { it.begin }
        return allDay to timed
    }

    private fun buildLarge(ctx: Context, st: WState, now: Long): RemoteViews {
        if (st.ringing.isNotEmpty() || st.warn) return buildMedium(ctx, st, now)
        val rv = RemoteViews(ctx.packageName, R.layout.widget_xl)
        rv.mic(ctx)
        val today = dayStart(now)
        val (allDay, timedAll) = dayEvents(ctx, today)
        val (_, tomorrowTimed) = dayEvents(ctx, today + 24 * HOUR)
        val (tomorrowAllDay, _) = dayEvents(ctx, today + 24 * HOUR)

        rv.setTextViewText(R.id.tv_date, Scheduler.fmt("EEE, d MMM", now))
        rv.setTextViewText(R.id.tv_allday, "Seharian · " + allDay.joinToString(", ") { it.title })
        rv.setViewVisibility(R.id.tv_allday, if (allDay.isEmpty()) View.GONE else View.VISIBLE)

        // Maksimal 5 baris: buang acara yang sudah selesai lebih dulu.
        val timed = timedAll.toMutableList()
        while (timed.size > ROWS.size && timed.first().end <= now) timed.removeAt(0)
        val hidden = (timed.size - ROWS.size).coerceAtLeast(0) + (timedAll.size - timed.size)
        val shown = timed.take(ROWS.size)

        rv.setViewVisibility(R.id.tv_none, if (shown.isEmpty()) View.VISIBLE else View.GONE)
        rv.setTextViewText(R.id.tv_none, if (timedAll.isEmpty() && allDay.isEmpty()) "Tidak ada acara hari ini" else "Tidak ada acara terjadwal")

        val ink = ctx.getColor(R.color.w_ink)
        val muted = ctx.getColor(R.color.w_muted)
        val label = ctx.getColor(R.color.w_label)
        val ok = ctx.getColor(R.color.w_ok_fg)
        val accent = ctx.getColor(R.color.w_accent)
        val nextKey = st.next?.takeIf { st.nextToday }?.eventKey

        for (i in ROWS.indices) {
            val e = shown.getOrNull(i)
            if (e == null) { rv.setViewVisibility(ROWS[i], View.GONE); continue }
            rv.setViewVisibility(ROWS[i], View.VISIBLE)
            rv.setInt(ROWS[i], "setBackgroundResource", 0)
            rv.setTextViewText(TS[i], hm(e.begin))
            val cand = st.list.filter { it.eventId == e.eventId && it.begin == e.begin }.minByOrNull { it.triggerAt }
            val past = e.end in 1..now
            val ongoing = !past && e.begin <= now
            when {
                past -> {
                    rv.setTextColor(TS[i], muted)
                    rv.setTextViewText(NS[i], android.text.SpannableString(e.title).apply {
                        setSpan(android.text.style.StrikethroughSpan(), 0, length, 0)
                    })
                    rv.setTextColor(NS[i], muted)
                    rv.setTextViewText(SS[i], "Selesai")
                    rv.setImageViewResource(IS[i], R.drawable.ic_w_check)
                    rv.setInt(IS[i], "setColorFilter", ok)
                    rv.setViewVisibility(IS[i], View.VISIBLE)
                }
                else -> {
                    val isNext = cand != null && "${cand.eventId}|${cand.begin}" == nextKey
                    rv.setTextColor(TS[i], if (isNext) label else ink)
                    rv.setTextViewText(NS[i], e.title)
                    rv.setTextColor(NS[i], ink)
                    val sub = when {
                        isNext -> "Berdering ${hm(cand!!.triggerAt)} · ${countdown(cand, now).let { "${it.first} ${it.second}" }}"
                        cand != null -> "Berdering ${hm(cand.triggerAt)}"
                        ongoing -> "Sedang berlangsung"
                        else -> "Tanpa dering"
                    }
                    rv.setTextViewText(SS[i], sub)
                    rv.setTextColor(SS[i], if (isNext) label else muted)
                    if (isNext) {
                        rv.setInt(ROWS[i], "setBackgroundResource", R.drawable.w_row_hl)
                        rv.setImageViewResource(IS[i], R.drawable.ic_w_bell_ring)
                        rv.setInt(IS[i], "setColorFilter", accent)
                        rv.setViewVisibility(IS[i], View.VISIBLE)
                    } else rv.setViewVisibility(IS[i], View.GONE)
                }
            }
        }

        val tCount = tomorrowTimed.size + tomorrowAllDay.size
        val foot = buildString {
            if (hidden > 0) append("+$hidden acara lain · ")
            append(
                when {
                    tCount == 0 -> "Besok kosong"
                    tomorrowTimed.isEmpty() -> "Besok · $tCount acara seharian"
                    else -> "Besok · $tCount acara, pertama ${hm(tomorrowTimed.first().begin)}"
                }
            )
        }
        rv.setTextViewText(R.id.tv_foot, foot)
        rv.setOnClickPendingIntent(R.id.w_root, openMain(ctx))
        return rv
    }

    // ------------------------------------------------------------------ Toki

    /** Kondisi Toki — aturan sama dengan Toki di PC (desktop/ui/pet.js). */
    class Mood(val img: Int, val label: String, val title: String, val sub: String, val timerEnd: Long? = null, val timerLabel: String = "")

    private const val SOON_MIN = 10

    private fun toki(ctx: Context, st: WState, now: Long): Mood {
        val short = { s: String -> if (s.length > 28) s.take(27) + "…" else s }
        st.ringing.firstOrNull()?.let { return Mood(R.drawable.toki_berdering, "BERDERING", short(it.title), "Waktunya! Angkat dering di HP.") }
        val next = st.next
        val minsTo = next?.let { ((it.triggerAt - now + MIN - 1) / MIN).toInt() } ?: Int.MAX_VALUE
        if (next != null && minsTo in 0..SOON_MIN)
            return Mood(R.drawable.toki_siap, "$minsTo MNT LAGI", short(next.title), "Dering ${hm(next.triggerAt)} · ${eventTime(next)}")
        Daily.activeSleep(ctx)?.let { z ->
            return Mood(R.drawable.toki_tidur, "SEDANG TIDUR", "Selamat tidur~", "sejak ${hm(z.effSleep * 1000)} · ketuk Wake di widget")
        }
        val p = Pomodoro.state(ctx)
        if (p.active) {
            val name = short(p.title.ifBlank { "Fokus umum" })
            val work = p.phase == Pomodoro.Phase.WORK
            return if (p.paused) Mood(if (work) R.drawable.toki_fokus else R.drawable.toki_istirahat, "DIJEDA", name, "Sisa ${Pomodoro.mmss(p.pausedLeft)}")
            else if (work) Mood(R.drawable.toki_fokus, "FOKUS ${p.done + 1}", name, "", p.endAt, "Fokus ")
            else Mood(R.drawable.toki_istirahat, Pomodoro.label(p.phase).uppercase(), "Istirahat dulu~", "lalu $name", p.endAt, "Istirahat ")
        }
        val loggedIn = Cloud.loggedIn(ctx)
        val tasks = if (loggedIn) Cloud.tasks(ctx) else emptyList()
        val blocks = if (loggedIn) Cloud.blocks(ctx) else emptyList()
        val doneIds = tasks.filter { it.quiet }.map { it.id }.toSet()
        val live = blocks.firstOrNull { it.startTs * 1000 <= now && it.endTs * 1000 > now && it.taskId !in doneIds }
        if (live != null) {
            val t = tasks.firstOrNull { it.id == live.taskId }
            val left = ((live.endTs * 1000 - now) / MIN).coerceAtLeast(1)
            // acara (Pengingat): Toki santai; hanya task Kerja yang memakai mode fokus
            if (t?.isWork != true) return Mood(R.drawable.toki_santai, "BERLANGSUNG", short(t?.title ?: live.title ?: "Sesi"), "Sisa $left mnt · sampai ${hm(live.endTs * 1000)}")
            return Mood(R.drawable.toki_fokus, "SEDANG JALAN", short(t?.title ?: live.title ?: "Sesi"), "Sisa $left mnt · sampai ${hm(live.endTs * 1000)}")
        }
        val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(now))
        if (loggedIn) Stale.list(ctx, now).firstOrNull { !Stale.isLater(ctx, it.block, now) }?.let {
            return Mood(R.drawable.toki_santai, "SUDAH?", short(it.task.title), "Ketuk untuk tandai selesai atau geser")
        }
        if (loggedIn) Chase.due(ctx, today).firstOrNull { !Chase.isLater(ctx, it, now) }?.let {
            return Mood(R.drawable.toki_santai, "TAGIH?", short(Chase.title(it)), Chase.since(it))
        }
        val hidden = if (loggedIn) Cloud.archivedIds(ctx) else emptySet()
        val shown = Repeat.visible(tasks, today)
        val late = shown.filter { it.status != "done" && !it.waiting && it.due != null && it.due < today && it.projectId !in hidden }
        if (late.isNotEmpty()) return Mood(R.drawable.toki_poisoned, "LEWAT DEADLINE", "${late.size} task belum selesai", short(late.first().title))
        val todayIds = shown.filter { it.due == today }.map { it.id }.toSet() +
            blocks.filter { sameDay(it.startTs * 1000, now) }.mapNotNull { it.taskId }
        val todayTasks = shown.filter { it.id in todayIds && !it.waiting }
        if (todayTasks.isNotEmpty() && todayTasks.all { it.status == "done" } && !st.nextToday)
            return Mood(R.drawable.toki_level_up, "LEVEL UP!", "Semua task hari ini beres", "Mantap!")
        val h = Calendar.getInstance().apply { timeInMillis = now }.get(Calendar.HOUR_OF_DAY)
        if (h >= 21 || h < 6 || (!st.nextToday && h >= 17))
            return Mood(R.drawable.toki_tidur, "ZZZ…", if (next != null) "Berikutnya ${short(next.title)}" else "Tidak ada jadwal",
                next?.let { Scheduler.fmt("EEE HH.mm", it.begin) } ?: "")
        if (next == null) return Mood(R.drawable.toki_santai, "SANTAI", "Belum ada jadwal", "Ketuk untuk buka Timeloo")
        return Mood(R.drawable.toki_santai, "SANTAI", short(next.title),
            "${if (st.nextToday) "Hari ini" else Scheduler.fmt("EEE", next.begin)} ${eventTime(next)} · dering ${hm(next.triggerAt)}")
    }

    private fun buildToki(ctx: Context, m: Mood, wide: Boolean): RemoteViews =
        RemoteViews(ctx.packageName, if (wide) R.layout.widget_toki_wide else R.layout.widget_toki).apply {
            setImageViewResource(R.id.iv_toki, m.img)
            setContentDescription(R.id.iv_toki, "Toki: ${m.label.lowercase()}")
            if (wide) { setTextViewText(R.id.tv_label, m.label); mic(ctx) }
            setTextViewText(R.id.tv_title, if (wide) m.title else m.label.lowercase().replaceFirstChar { it.uppercase() })
            val sub = if (wide) m.sub else m.title
            setTextViewText(R.id.tv_sub, sub)
            setViewVisibility(R.id.tv_sub, if (sub.isBlank() || (m.timerEnd != null && wide)) View.GONE else View.VISIBLE)
            if (m.timerEnd != null) {
                val base = android.os.SystemClock.elapsedRealtime() + (m.timerEnd - System.currentTimeMillis())
                setChronometer(R.id.ch_timer, base, m.timerLabel + "%s", true)
                setChronometerCountDown(R.id.ch_timer, true)
                setViewVisibility(R.id.ch_timer, View.VISIBLE)
            } else {
                setChronometer(R.id.ch_timer, android.os.SystemClock.elapsedRealtime(), null, false)
                setViewVisibility(R.id.ch_timer, View.GONE)
            }
            val open = if (Pomodoro.state(ctx).active) Pomodoro.openFocus(ctx) else openMain(ctx)
            setOnClickPendingIntent(R.id.w_root, open)
        }

    private fun dailyAction(ctx: Context, action: String, code: Int) = PendingIntent.getBroadcast(
        ctx, code, Intent(ctx, DailyReceiver::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** Widget Daily 4×1: jumlah teguk + progress, +1, urungkan, Sleep/Wake. */
    private fun buildDaily(ctx: Context): RemoteViews = RemoteViews(ctx.packageName, R.layout.widget_daily).apply {
        val today = Daily.sipsToday(ctx)
        val sips = today.sumOf { it.sips }; val ml = today.sumOf { it.ml }; val tgt = Daily.targetMl(ctx)
        setTextViewText(R.id.tv_sips, if (ml >= tgt) "$sips teguk, target tercapai" else "$sips teguk · ≈ $ml ml")
        setProgressBar(R.id.pb_hyd, 100, (ml * 100 / tgt.coerceAtLeast(1)).coerceIn(0, 100), false)
        val asleep = Daily.activeSleep(ctx) != null
        setTextViewText(R.id.bt_sleep, if (asleep) "Wake" else "Sleep")
        setContentDescription(R.id.bt_sleep, if (asleep) "Akhiri sesi tidur" else "Mulai sesi tidur")
        val logged = Cloud.loggedIn(ctx)
        setOnClickPendingIntent(R.id.bt_sip, if (logged) dailyAction(ctx, Daily.A_SIP, 31) else openMain(ctx))
        setOnClickPendingIntent(R.id.bt_undo, if (logged) dailyAction(ctx, Daily.A_UNDO, 32) else openMain(ctx))
        setOnClickPendingIntent(R.id.bt_sleep, if (logged) dailyAction(ctx, Daily.A_SLEEP, 33) else openMain(ctx))
        setOnClickPendingIntent(R.id.w_root, openMain(ctx))
    }

    private fun hasToki(ctx: Context): Boolean {
        val mgr = AppWidgetManager.getInstance(ctx) ?: return false
        return listOf(TokiWidgetProvider::class.java, TokiWideWidgetProvider::class.java)
            .any { mgr.getAppWidgetIds(ComponentName(ctx, it)).isNotEmpty() }
    }

    // ------------------------------------------------------------------ penyegaran berkala

    /** Hitung mundur di widget/notifikasi diperbarui: tiap menit (<1 jam), tiap 5 menit (<3 jam). */
    private fun scheduleRefresh(ctx: Context, next: Reminder?, now: Long) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getBroadcast(
            ctx, 7, Intent(ctx, RefreshReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        // Toki berganti kondisi mengikuti jam (tidur, sesi berjalan): segarkan paling lambat tiap 15 menit.
        if (hasToki(ctx) && (next == null || next.triggerAt - now > 15 * MIN)) { am.set(AlarmManager.RTC, now + 15 * MIN, pi); return }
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

open class BaseWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) = Surfaces.refresh(ctx)
    override fun onEnabled(ctx: Context) { Scheduler.ensureJobs(ctx); Surfaces.refresh(ctx) }
    override fun onAppWidgetOptionsChanged(ctx: Context, mgr: AppWidgetManager, id: Int, opts: Bundle?) = Surfaces.refresh(ctx)
}

/** Sedang 4×2 (nama kelas dipertahankan agar widget yang sudah terpasang tetap jalan). */
class NextWidgetProvider : BaseWidgetProvider()
/** Kecil 2×2 */
class SmallWidgetProvider : BaseWidgetProvider()
/** Tipis 4×1 */
class SlimWidgetProvider : BaseWidgetProvider()
/** Besar 4×4 */
class LargeWidgetProvider : BaseWidgetProvider()
/** Daily 4×1 (teguk & tidur) */
class DailyWidgetProvider : BaseWidgetProvider()
/** Toki 2×2 */
class TokiWidgetProvider : BaseWidgetProvider()
/** Toki 4×2 */
class TokiWideWidgetProvider : BaseWidgetProvider()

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
