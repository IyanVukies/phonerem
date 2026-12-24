package com.pengingat.jadwal

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import org.json.JSONObject
import java.util.Calendar

/**
 * Menunggu orang lain: di hari tagih pukul 09.00 muncul notifikasi "… sudah ada?" dengan tombol Sudah / Tagih / Nanti.
 * Pesan tidak pernah dikirim sendiri, hanya disalin.
 */
object Chase {
    const val A_CHECK = "chase_check"
    const val A_TAGIH = "chase_tagih"
    const val A_LATER = "chase_later"
    const val X_TASK = "task"
    const val X_ARRIVED = "chase_arrived"
    private const val TAG = "chase"
    private const val HOUR = 9
    private const val LATER_MS = 3 * 3600_000L

    fun due(ctx: Context, today: String = Cloud.day()): List<Cloud.Task> {
        val hidden = Cloud.archivedIds(ctx)
        return Cloud.shown(ctx, today).filter { it.waiting && it.chase!! <= today && it.projectId !in hidden }.sortedBy { it.chase }
    }

    fun title(t: Cloud.Task) = "${t.waitingWhat?.takeIf { it.isNotBlank() } ?: t.title} sudah ada?"
    fun since(t: Cloud.Task): String = "Menunggu" + (t.waitingFor?.takeIf { it.isNotBlank() }?.let { " $it" } ?: "") + (t.waitingSince?.let { " sejak ${prettyDay(it)}" } ?: "")
    fun message(t: Cloud.Task) = "Halo, mau cek ${(t.waitingWhat?.takeIf { it.isNotBlank() } ?: t.title).replaceFirstChar { it.lowercase() }}, sudah ada kabar belum ya?"

    /** Task mulai menunggu. */
    fun waitChanges(who: String, what: String, chase: String, old: Cloud.Task?): JSONObject = JSONObject()
        .put("waiting_for", who.ifBlank { null } ?: JSONObject.NULL).put("waiting_what", what.ifBlank { null } ?: JSONObject.NULL)
        .put("waiting_since", old?.waitingSince ?: Cloud.day()).put("chase", chase)

    /** Yang ditunggu sudah ada: kembali ke daftar kerja. */
    fun arrived(ctx: Context, t: Cloud.Task) {
        val n = JSONObject.NULL
        Cloud.updateTask(ctx, t.id, JSONObject().put("waiting_for", n).put("waiting_what", n).put("waiting_since", n).put("chase", n).put("chase_count", 0))
        cancel(ctx, t.id)
    }

    /** Salin pesan, lalu tagih lagi 3 hari kerja kemudian. */
    fun tagih(ctx: Context, t: Cloud.Task, text: String = message(t)) {
        ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Pesan tagih", text))
        Cloud.updateTask(ctx, t.id, JSONObject().put("chase", Plan.addWorkdays(Cloud.day(), Plan.CHASE_WORKDAYS)).put("chase_count", t.chaseCount + 1))
        cancel(ctx, t.id)
    }

    // --- "Nanti" dan "sudah diberi tahu" (per HP): kunci "<task>|<tanggal tagih>" → waktu ms
    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("chase", Context.MODE_PRIVATE)
    private fun map(ctx: Context, k: String) = try { JSONObject(sp(ctx).getString(k, "{}") ?: "{}") } catch (_: Exception) { JSONObject() }
    @Synchronized private fun put(ctx: Context, k: String, key: String, v: Long?) {
        val m = map(ctx, k); val old = System.currentTimeMillis() - 60 * 24 * 3600_000L
        m.keys().asSequence().toList().forEach { if (m.optLong(it) < old) m.remove(it) }
        if (v == null) m.remove(key) else m.put(key, v)
        sp(ctx).edit().putString(k, m.toString()).commit()
    }
    private fun key(t: Cloud.Task) = "${t.id}|${t.chase}"
    fun later(ctx: Context, t: Cloud.Task) { put(ctx, "later", key(t), System.currentTimeMillis() + LATER_MS); put(ctx, "told", key(t), null); cancel(ctx, t.id) }
    fun isLater(ctx: Context, t: Cloud.Task, now: Long = System.currentTimeMillis()) = map(ctx, "later").optLong(key(t)) > now

    private fun at(day: String): Long = day.split("-").map { it.toInt() }.let { (y, m, d) ->
        Calendar.getInstance().apply { set(y, m - 1, d, HOUR, 0, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
    }

    /** Tampilkan/cabut notifikasi sesuai data terbaru, lalu pasang alarm (tidak presisi, hemat baterai) untuk hari tagih berikutnya. */
    fun check(ctx: Context, now: Long = System.currentTimeMillis()) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val hidden = Cloud.archivedIds(ctx)
        val wait = Cloud.shown(ctx).filter { it.waiting && it.projectId !in hidden }
        val due = wait.filter { at(it.chase!!) <= now }
        val live = due.map { it.id.hashCode() }.toSet()
        for (n in nm.activeNotifications) if (n.tag == TAG && n.id !in live) nm.cancel(TAG, n.id)
        val laterMap = map(ctx, "later"); val told = map(ctx, "told")
        for (t in due) if (!told.has(key(t)) && laterMap.optLong(key(t)) <= now) { put(ctx, "told", key(t), now); notify(ctx, t) }

        val next = (wait.map { at(it.chase!!) } + due.map { laterMap.optLong(key(it)) }).filter { it > now }.minOrNull()
        val am = ctx.getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getBroadcast(ctx, 42, Intent(ctx, ChaseReceiver::class.java).setAction(A_CHECK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        if (next == null) am.cancel(pi) else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next + 1000, pi)
    }

    private fun action(ctx: Context, act: String, t: Cloud.Task) = PendingIntent.getBroadcast(ctx, "$act${t.id}".hashCode(),
        Intent(ctx, ChaseReceiver::class.java).setAction(act).putExtra(X_TASK, t.id), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun notify(ctx: Context, t: Cloud.Task) {
        RingService.ensureChannels(ctx)
        fun home(extra: Boolean) = PendingIntent.getActivity(ctx, "chase$extra${t.id}".hashCode(),
            Intent(ctx, HomeActivity::class.java).apply { if (extra) putExtra(X_ARRIVED, t.id) }
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(ctx, RingService.CH_INFO)
            .setSmallIcon(R.drawable.ic_stat).setColor(C.ORANGE)
            .setContentTitle(title(t)).setContentText(since(t))
            .setCategory(Notification.CATEGORY_REMINDER).setContentIntent(home(false)).setAutoCancel(true)
            // Sudah: buka aplikasi, sekalian ditanya kapan dikerjakan
            .addAction(Notification.Action.Builder(null, "Sudah", home(true)).build())
            .addAction(Notification.Action.Builder(null, "Tagih", action(ctx, A_TAGIH, t)).build())
            .addAction(Notification.Action.Builder(null, "Nanti", action(ctx, A_LATER, t)).build())
            .build()
        ctx.getSystemService(NotificationManager::class.java).notify(TAG, t.id.hashCode(), n)
    }

    fun cancel(ctx: Context, taskId: String) = ctx.getSystemService(NotificationManager::class.java).cancel(TAG, taskId.hashCode())
}

class ChaseReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val pending = goAsync()
        try {
            val t = intent.getStringExtra(Chase.X_TASK)?.let { id -> Cloud.tasks(ctx).firstOrNull { it.id == id && it.waiting } }
            when (intent.action) {
                Chase.A_CHECK -> Chase.check(ctx)
                Chase.A_LATER -> if (t != null) { Chase.later(ctx, t); Chase.check(ctx) }
                Chase.A_TAGIH -> if (t != null) {
                    Chase.tagih(ctx, t)
                    Toast.makeText(ctx, "Pesan disalin, tinggal ditempel. Ditagih lagi ${prettyDay(Plan.addWorkdays(Cloud.day(), Plan.CHASE_WORKDAYS))}.", Toast.LENGTH_LONG).show()
                }
            }
            Surfaces.refresh(ctx)
        } finally { Cloud.finish(ctx, pending) }
    }
}
