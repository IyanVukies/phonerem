package com.pengingat.jadwal

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.json.JSONObject

/**
 * "Jadwal basi": sesi terakhir sebuah task sudah lewat, task belum selesai, dan tidak ada sesi berikutnya.
 * Aturan sama dengan PC (desktop/ui/stale.js; kasus tes shared/stale_cases.json).
 * Saat sesi selesai, muncul notifikasi "sudah?" dengan tombol Sudah / Geser / Nanti.
 */
object Stale {
    const val A_CHECK = "stale_check"
    const val A_DONE = "stale_done"
    const val A_LATER = "stale_later"
    const val X_TASK = "task"
    const val X_BLOCK = "block"
    const val X_MOVE = "move_task"
    private const val TAG = "stale"
    private const val LATER_MS = 3 * 3600_000L
    private const val DAY = 24 * 3600_000L

    class Ask(val task: Cloud.Task, val block: Cloud.Block)

    fun list(tasks: List<Cloud.Task>, blocks: List<Cloud.Block>, nowMs: Long): List<Ask> {
        val now = nowMs / 1000.0
        val byId = tasks.associateBy { it.id }
        return blocks.filter { it.taskId != null }.groupBy { it.taskId }.values
            .map { l -> l.maxBy { it.endTs } }
            .filter { it.endTs <= now && now - it.endTs <= 14 * 86400 }
            .mapNotNull { b -> byId[b.taskId]?.takeIf { it.status != "done" }?.let { Ask(it, b) } }
            .sortedByDescending { it.block.endTs }
    }

    fun list(ctx: Context, nowMs: Long = System.currentTimeMillis()): List<Ask> {
        val hidden = Cloud.archivedIds(ctx)
        return list(Cloud.tasks(ctx).filter { it.projectId !in hidden }, Cloud.blocks(ctx), nowMs)
    }

    // --- "Nanti" dan "sudah diberi tahu" (per HP): kunci "<blok>|<selesai>" → waktu ms
    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("stale", Context.MODE_PRIVATE)
    private fun map(ctx: Context, k: String) = try { JSONObject(sp(ctx).getString(k, "{}") ?: "{}") } catch (_: Exception) { JSONObject() }
    private fun put(ctx: Context, k: String, key: String, v: Long?) {
        val m = map(ctx, k)
        val old = System.currentTimeMillis() - 20 * DAY
        m.keys().asSequence().toList().forEach { if (m.optLong(it) < old) m.remove(it) }
        if (v == null) m.remove(key) else m.put(key, v)
        sp(ctx).edit().putString(k, m.toString()).commit()
    }
    private fun key(b: Cloud.Block) = "${b.id}|${b.endTs}"

    fun later(ctx: Context, b: Cloud.Block) {
        put(ctx, "later", key(b), System.currentTimeMillis() + LATER_MS)
        put(ctx, "told", key(b), null)
    }

    fun isLater(ctx: Context, b: Cloud.Block, now: Long) = map(ctx, "later").optLong(key(b)) > now

    /** Tampilkan/cabut notifikasi sesuai data terbaru, lalu pasang alarm untuk sesi berikutnya yang selesai. */
    fun check(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getBroadcast(ctx, 41, Intent(ctx, StaleReceiver::class.java).setAction(A_CHECK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (!Cloud.loggedIn(ctx)) { am.cancel(pi); return }
        val now = System.currentTimeMillis()
        val asks = list(ctx, now)
        val live = asks.associateBy { it.block.id.hashCode() }
        for (n in nm.activeNotifications) if (n.tag == TAG && n.id !in live) nm.cancel(TAG, n.id)

        val laterMap = map(ctx, "later"); val told = map(ctx, "told")
        for (a in asks) {
            val k = key(a.block)
            if (told.has(k) || laterMap.optLong(k) > now) continue
            val again = laterMap.has(k)
            put(ctx, "told", k, now)
            // sesi lama (mis. baru memasang versi ini) cukup tampil di Hari ini, tanpa notifikasi beruntun
            if (again || now - a.block.endTs * 1000 <= DAY) notify(ctx, a)
        }

        val done = Cloud.tasks(ctx).filter { it.status == "done" }.map { it.id }.toSet()
        val nextEnd = Cloud.blocks(ctx).filter { it.taskId != null && it.taskId !in done && it.endTs * 1000 > now }.minOfOrNull { it.endTs * 1000 }
        val nextLater = asks.map { laterMap.optLong(key(it.block)) }.filter { it > now }.minOrNull()
        val at = listOfNotNull(nextEnd, nextLater).minOrNull()
        if (at == null) am.cancel(pi) else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at + 1000, pi)
    }

    private fun action(ctx: Context, act: String, a: Ask) = PendingIntent.getBroadcast(
        ctx, "$act${a.block.id}".hashCode(),
        Intent(ctx, StaleReceiver::class.java).setAction(act).putExtra(X_TASK, a.task.id).putExtra(X_BLOCK, a.block.id),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun notify(ctx: Context, a: Ask) {
        RingService.ensureChannels(ctx)
        val move = PendingIntent.getActivity(ctx, "move${a.block.id}".hashCode(),
            Intent(ctx, HomeActivity::class.java).putExtra(X_MOVE, a.task.id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(ctx, RingService.CH_INFO)
            .setSmallIcon(R.drawable.ic_stat).setColor(C.ORANGE)
            .setContentTitle("“${a.task.title}” sudah?")
            .setContentText("Jadwalnya ${Scheduler.fmt("EEE HH.mm", a.block.startTs * 1000)}–${Scheduler.fmt("HH.mm", a.block.endTs * 1000)}")
            .setCategory(Notification.CATEGORY_REMINDER)
            .setContentIntent(move).setAutoCancel(true)
            .addAction(Notification.Action.Builder(null, "✓ Sudah", action(ctx, A_DONE, a)).build())
            .addAction(Notification.Action.Builder(null, "Geser", move).build())
            .addAction(Notification.Action.Builder(null, "Nanti", action(ctx, A_LATER, a)).build())
            .build()
        ctx.getSystemService(NotificationManager::class.java).notify(TAG, a.block.id.hashCode(), n)
    }

    fun cancel(ctx: Context, blockId: String) =
        ctx.getSystemService(NotificationManager::class.java).cancel(TAG, blockId.hashCode())
}

class StaleReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val blockId = intent.getStringExtra(Stale.X_BLOCK)
        val pending = goAsync()
        when (intent.action) {
            // ambil data terbaru dulu: mungkin sudah ditandai selesai dari PC
            Stale.A_CHECK -> Cloud.async({ Cloud.sync(ctx) }) { finish(ctx, pending) }
            Stale.A_LATER -> {
                Cloud.blocks(ctx).firstOrNull { it.id == blockId }?.let { Stale.later(ctx, it) }
                if (blockId != null) Stale.cancel(ctx, blockId)
                finish(ctx, pending)
            }
            Stale.A_DONE -> {
                val task = intent.getStringExtra(Stale.X_TASK)
                if (task == null) { pending.finish(); return }
                Cloud.async({ Cloud.updateTask(ctx, task, JSONObject().put("status", "done")) }) { err ->
                    if (err == null && blockId != null) Stale.cancel(ctx, blockId)
                    else if (err != null) android.os.Handler(android.os.Looper.getMainLooper()).post {
                        android.widget.Toast.makeText(ctx, err, android.widget.Toast.LENGTH_LONG).show()
                    }
                    finish(ctx, pending)
                }
            }
            else -> pending.finish()
        }
    }

    private fun finish(ctx: Context, p: PendingResult) {
        try { Stale.check(ctx); Surfaces.refresh(ctx) } catch (_: Exception) { } finally { p.finish() }
    }
}
