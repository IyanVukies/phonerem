package com.pengingat.jadwal

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri

/**
 * Bunyi kecil: simpan, mulai/selesai merekam, gagal, naik level. Ikut volume dan mode senyap HP, bisa dimatikan di Pengaturan.
 * Dering jadwal (RingService) dan ganti fase Pomodoro terpisah. Berkasnya dibuat branding/suara/buat.py. Kontrak: docs/bunyi.md.
 */
object Sfx {
    private var now: MediaPlayer? = null
    /** Yang terakhir diminta, untuk tes. */
    internal var last: Int? = null

    /** Lama bunyinya (ms); 0 kalau tidak berbunyi. Panggil dari main thread. */
    fun play(ctx: Context, res: Int): Long {
        if (!Prefs(ctx).smallSounds || RingService.current.isNotEmpty()) return 0
        last = res
        return try {
            now?.release(); now = null
            val a = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
            val p = MediaPlayer.create(ctx.applicationContext, res, a, 0) ?: return 0
            now = p; p.setOnCompletionListener { it.release(); if (now === it) now = null }
            p.start(); p.duration.toLong().coerceIn(0, 1000)
        } catch (_: Exception) { 0 }
    }

    fun uri(ctx: Context, res: Int): Uri = Uri.parse("android.resource://${ctx.packageName}/raw/${ctx.resources.getResourceEntryName(res)}")

    /** [id] baru saja selesai dan itu yang terakhir untuk hari ini. Syaratnya sama dengan LEVEL UP Toki di PC. */
    fun dayClear(ctx: Context, id: String, now: Long = System.currentTimeMillis()): Boolean {
        val today = Cloud.day(now); val blocks = Cloud.blocks(ctx).filter { Cloud.day(it.startTs * 1000) == today }; val ids = blocks.mapNotNull { it.taskId }.toSet()
        val list = Repeat.visible(Cloud.tasks(ctx), today).filter { (it.due == today || it.id in ids) && !it.waiting }
        return list.any { it.id == id } && list.all { it.status == "done" } && blocks.none { it.taskId == null && it.endTs * 1000 > now }
    }
}
