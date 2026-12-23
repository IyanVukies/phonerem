package com.pengingat.jadwal

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import org.json.JSONObject

/**
 * Pemantauan dari HP: server yang mati tidak bisa melapor sendiri. Tidak ada alarm atau pengecekan tambahan;
 * yang dinilai hanya hasil sinkron biasa (berkala sekitar 15 menit, bisa ditunda Android saat HP lama diam).
 */
object Guard {
    private const val DOWN_MS = 5 * 60_000L
    private const val DAY = 24 * 3600_000L
    private const val N_SERVER = 31
    private const val N_BACKUP = 32
    const val ABOUT = "Diperiksa bersama sinkron berkala, sekitar tiap 15 menit. Android bisa menundanya saat HP lama tidak dipakai. Dikabari kalau dua pemeriksaan berjarak minimal 5 menit sama-sama gagal, padahal HP punya internet."

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("guard", Context.MODE_PRIVATE)
    fun enabled(ctx: Context) = sp(ctx).getBoolean("on", true)
    fun setEnabled(ctx: Context, on: Boolean) {
        sp(ctx).edit().putBoolean("on", on).remove("since").apply()
        if (!on) nm(ctx).run { cancel(N_SERVER); cancel(N_BACKUP) }
    }
    private fun nm(ctx: Context) = ctx.getSystemService(NotificationManager::class.java)

    /** Server menjawab. */
    fun alive(ctx: Context) {
        if (sp(ctx).contains("since")) { sp(ctx).edit().remove("since").remove("told").apply(); nm(ctx).cancel(N_SERVER) }
    }

    /** Server gagal dihubungi. Tanpa internet = bukan salah server, tidak dihitung. */
    fun failed(ctx: Context, now: Long = System.currentTimeMillis()) {
        if (!enabled(ctx) || !Cloud.online(ctx)) return
        val since = sp(ctx).getLong("since", 0)
        if (since == 0L || since > now) { sp(ctx).edit().putLong("since", now).apply(); return }
        if (now - since < DOWN_MS || sp(ctx).getBoolean("told", false)) return
        sp(ctx).edit().putBoolean("told", true).apply()
        post(ctx, N_SERVER, "Server Timeloo tidak menjawab", "Gagal sejak ${Scheduler.fmt("HH.mm", since)}. Alarm tetap berbunyi, perubahan disimpan di HP dulu.")
    }

    /** Cadangan server: diperiksa paling sering tiap 6 jam, saat sinkron berkala. Panggil di background. */
    fun checkBackup(ctx: Context, now: Long = System.currentTimeMillis()) {
        if (!enabled(ctx) || Cloud.api(ctx) < 9 || now - sp(ctx).getLong("backupAt", 0) in 0 until DAY / 4) return
        val s = Cloud.request(ctx, "GET", "/v1/backup/status") as? JSONObject ?: return
        sp(ctx).edit().putLong("backupAt", now).apply()
        val late = lateBackup(s, now)
        if (late == null) { nm(ctx).cancel(N_BACKUP); sp(ctx).edit().remove("backupTold").apply(); return }
        if (sp(ctx).getString("backupTold", null) == late.first) return
        sp(ctx).edit().putString("backupTold", late.first).apply()
        post(ctx, N_BACKUP, late.first, late.second)
    }

    /** Judul + isi kalau cadangan lebih tua dari 3 hari; null = aman atau memang belum disiapkan. */
    fun lateBackup(s: JSONObject, now: Long): Pair<String, String>? {
        fun old(k: String) = !s.isNull(k) && now - s.getDouble(k) * 1000 > 3 * DAY
        fun at(k: String) = "Terakhir ${Scheduler.fmt("EEE d MMM HH.mm", (s.getDouble(k) * 1000).toLong())}."
        return when {
            s.optBoolean("offsite_configured") && old("last_offsite") -> "Cadangan di luar VPS terlambat" to at("last_offsite")
            old("last_local") -> "Cadangan server terlambat" to at("last_local")
            else -> null
        }
    }

    private fun post(ctx: Context, id: Int, title: String, text: String) {
        RingService.ensureChannels(ctx)
        nm(ctx).notify(id, Notification.Builder(ctx, RingService.CH_INFO)
            .setSmallIcon(R.drawable.ic_stat).setColor(C.ORANGE).setContentTitle(title).setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text)).setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(ctx, id, Intent(ctx, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build())
    }
}
