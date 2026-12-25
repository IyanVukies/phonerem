package com.pengingat.jadwal

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.lang.ref.WeakReference

/**
 * Foreground service yang "menelepon": nada dering berulang + getar + suara (TTS)
 * membacakan jadwal, dengan layar penuh di atas lock screen.
 */
class RingService : Service(), TextToSpeech.OnInitListener {

    companion object {
        const val ACTION_RING = "ring"
        const val ACTION_SNOOZE = "snooze"
        const val ACTION_DISMISS = "dismiss"
        const val ACTION_REPEAT = "repeat"
        private const val EXTRA = "reminders"
        private const val NOTIF_RING = 10
        const val CH_RING = "ring_v1"
        const val CH_INFO = "info_v1"
        private const val TONE_MS = 7_000L
        private const val RISE_MS = 25_000L
        /** Nada Timeloo makin keras: mulai 35%, penuh setelah 25 detik. */
        fun loudness(ms: Long) = 0.35f + 0.65f * (ms.toFloat() / RISE_MS).coerceIn(0f, 1f)

        /** Pengingat yang sedang berbunyi (diakses dari main thread). */
        val current = mutableListOf<Reminder>()
        var activity: WeakReference<AlarmActivity>? = null

        fun start(ctx: Context, list: List<Reminder>) {
            val i = Intent(ctx, RingService::class.java)
                .setAction(ACTION_RING)
                .putExtra(EXTRA, Reminder.listToJson(list))
            ctx.startForegroundService(i)
        }

        fun command(ctx: Context, action: String): PendingIntent =
            PendingIntent.getService(
                ctx, action.hashCode(),
                Intent(ctx, RingService::class.java).setAction(action),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )

        fun ensureChannels(ctx: Context) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CH_RING) == null) {
                val ch = NotificationChannel(CH_RING, "Pengingat berdering", NotificationManager.IMPORTANCE_HIGH)
                ch.description = "Layar penuh saat pengingat jadwal berbunyi"
                ch.setSound(null, null) // suara diputar sendiri oleh service
                ch.enableVibration(false)
                ch.lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                ch.setBypassDnd(true)
                nm.createNotificationChannel(ch)
            }
            if (nm.getNotificationChannel(CH_INFO) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CH_INFO, "Pengingat terlewat", NotificationManager.IMPORTANCE_DEFAULT)
                )
            }
        }

        fun describe(r: Reminder, now: Long = System.currentTimeMillis()): String {
            if (r.lead < 0) return "Hari ini (acara seharian)"
            val mins = ((r.begin - now + 30_000) / 60_000).coerceAtLeast(0)
            val jam = Scheduler.fmt("HH:mm", r.begin)
            return if (mins > 0) "Mulai $jam · $mins menit lagi" else "Mulai sekarang ($jam)"
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var prefs: Prefs
    private var running = false
    private var player: MediaPlayer? = null
    private var melody: MediaPlayer? = null // nada Timeloo: dijeda selama jadwal dibacakan, lalu lanjut, bukan mulai dari awal
    private var begun = 0L
    private var toneGen: ToneGenerator? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var vibrator: Vibrator? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var focusRequest: AudioFocusRequest? = null
    private var savedAlarmVolume = -1

    private val cycleRunnable = Runnable { cycle() }
    private val afterToneRunnable = Runnable { afterTone() }
    private val louder = object : Runnable {
        override fun run() { val m = melody ?: return; val v = loudness(SystemClock.elapsedRealtime() - begun); try { m.setVolume(v, v) } catch (_: Exception) { }; if (v < 1f) handler.postDelayed(this, 250) }
    }
    private val timeoutRunnable = Runnable { stopAll(missed = true) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        ensureChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_RING -> {
                Dictation.hush() // lepas mikrofon dulu supaya suaranya tidak terganggu
                val incoming = Reminder.listFromJson(intent.getStringExtra(EXTRA))
                incoming.forEach { r -> if (current.none { it.key == r.key }) current += r }
                goForeground()
                if (!running) beginRinging() else activity?.get()?.refresh()
            }
            ACTION_SNOOZE -> snooze()
            ACTION_DISMISS -> stopAll(missed = false)
            ACTION_REPEAT -> if (running) {
                handler.removeCallbacks(afterToneRunnable)
                handler.removeCallbacks(cycleRunnable)
                stopTone()
                speakOrContinue()
            }
            else -> if (!running) stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun buildNotification(): Notification {
        val full = PendingIntent.getActivity(
            this, 1,
            Intent(this, AlarmActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val first = current.firstOrNull()
        val more = if (current.size > 1) " (+${current.size - 1} lainnya)" else ""
        return Notification.Builder(this, CH_RING)
            .setSmallIcon(R.drawable.ic_stat)
            .setColor(C.ORANGE)
            .setContentTitle((first?.title ?: "Pengingat jadwal") + more)
            .setContentText(first?.let { describe(it) } ?: "")
            .setCategory(Notification.CATEGORY_ALARM)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setFullScreenIntent(full, true)
            .setContentIntent(full)
            .addAction(Notification.Action.Builder(null, "Tunda ${prefs.snoozeMinutes} mnt", command(this, ACTION_SNOOZE)).build())
            .addAction(Notification.Action.Builder(null, "Matikan", command(this, ACTION_DISMISS)).build())
            .build()
    }

    private fun goForeground() {
        val n = buildNotification()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_RING, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_RING, n)
        }
    }

    private fun beginRinging() {
        running = true; begun = SystemClock.elapsedRealtime()
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pengingat:ring").apply {
            setReferenceCounted(false)
            acquire(prefs.ringSeconds * 1000L + 15_000L)
        }
        requestFocus()
        raiseVolume()
        startVibrate()
        if (prefs.useTts) tts = TextToSpeech(this, this)
        cycle()
        handler.postDelayed(timeoutRunnable, prefs.ringSeconds * 1000L)
        Surfaces.refresh(this)
    }

    // ---- siklus: nada dering ~7 detik -> suara membacakan jadwal -> ulang ----
    private fun cycle() {
        if (!running) return
        playTone()
        handler.postDelayed(afterToneRunnable, TONE_MS)
    }

    private fun afterTone() {
        stopTone()
        speakOrContinue()
    }

    private fun speakOrContinue() {
        if (!running) return
        val t = tts
        if (prefs.useTts && t != null && ttsReady) {
            t.speak(spokenText(), TextToSpeech.QUEUE_FLUSH, null, "rem")
        } else {
            handler.postDelayed(cycleRunnable, 400)
        }
    }

    override fun onInit(status: Int) {
        val t = tts ?: return
        if (status != TextToSpeech.SUCCESS) return
        val res = t.setLanguage(Scheduler.ID)
        if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) return
        t.setAudioAttributes(alarmAttributes())
        t.setSpeechRate(0.95f)
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) { handler.postDelayed(cycleRunnable, 800) }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) { handler.postDelayed(cycleRunnable, 800) }
        })
        ttsReady = true
    }

    private fun spokenText(): String {
        val now = System.currentTimeMillis()
        return current.joinToString(" ") { r ->
            buildString {
                append("Pengingat. ${r.title}. ")
                if (r.lead < 0) {
                    append("Hari ini. ")
                } else {
                    val mins = ((r.begin - now + 30_000) / 60_000).coerceAtLeast(0)
                    val jam = Scheduler.fmt("HH.mm", r.begin)
                    if (mins > 0) append("Mulai $mins menit lagi, pukul $jam. ")
                    else append("Dimulai sekarang, pukul $jam. ")
                }
                if (r.location.isNotBlank()) append("Lokasi: ${r.location}. ")
            }
        }
    }

    private fun alarmAttributes(): AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ALARM)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()

    private fun playTone() {
        stopTone()
        if (prefs.ownTone && playMelody()) return
        val types = if (prefs.useAlarmTone)
            intArrayOf(RingtoneManager.TYPE_ALARM, RingtoneManager.TYPE_RINGTONE)
        else intArrayOf(RingtoneManager.TYPE_RINGTONE, RingtoneManager.TYPE_ALARM)
        for (type in types) {
            try {
                val uri = RingtoneManager.getDefaultUri(type) ?: continue
                player = MediaPlayer().apply {
                    setAudioAttributes(alarmAttributes())
                    setDataSource(this@RingService, uri)
                    isLooping = true
                    prepare()
                    start()
                }
                return
            } catch (_: Exception) {
                player?.release(); player = null
            }
        }
        // Cadangan terakhir: nada bawaan sistem.
        try {
            toneGen = ToneGenerator(AudioManager.STREAM_ALARM, 100).also {
                it.startTone(ToneGenerator.TONE_SUP_RINGTONE, TONE_MS.toInt())
            }
        } catch (_: Exception) { }
    }

    private fun playMelody(): Boolean = try {
        val m = melody ?: MediaPlayer.create(this, R.raw.dering, alarmAttributes(), 0)?.also { it.isLooping = true; melody = it }
        if (m == null) false else { handler.removeCallbacks(louder); louder.run(); m.start(); true }
    } catch (_: Exception) { dropMelody(); false } // jangan sampai jadwal tidak berbunyi: pakai nada bawaan HP

    private fun dropMelody() { try { melody?.release() } catch (_: Exception) { }; melody = null; handler.removeCallbacks(louder) }

    private fun stopTone() {
        try { melody?.let { if (it.isPlaying) it.pause() } } catch (_: Exception) { dropMelody() }
        try { player?.stop() } catch (_: Exception) { }
        player?.release(); player = null
        try { toneGen?.stopTone(); toneGen?.release() } catch (_: Exception) { }
        toneGen = null
    }

    @Suppress("DEPRECATION")
    private fun startVibrate() {
        vibrator = if (Build.VERSION.SDK_INT >= 31)
            getSystemService(VibratorManager::class.java).defaultVibrator
        else getSystemService(Vibrator::class.java)
        val effect = VibrationEffect.createWaveform(longArrayOf(0, 900, 700), 0)
        val v = vibrator ?: return
        if (Build.VERSION.SDK_INT >= 33) {
            v.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
        } else {
            v.vibrate(effect, alarmAttributes())
        }
    }

    private fun requestFocus() {
        val am = getSystemService(AudioManager::class.java)
        focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(alarmAttributes())
            .build().also { am.requestAudioFocus(it) }
    }

    private fun raiseVolume() {
        if (!prefs.maxVolume) return
        try {
            val am = getSystemService(AudioManager::class.java)
            savedAlarmVolume = am.getStreamVolume(AudioManager.STREAM_ALARM)
            am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
        } catch (_: Exception) { savedAlarmVolume = -1 }
    }

    private fun restoreVolume() {
        if (savedAlarmVolume < 0) return
        try {
            getSystemService(AudioManager::class.java)
                .setStreamVolume(AudioManager.STREAM_ALARM, savedAlarmVolume, 0)
        } catch (_: Exception) { }
        savedAlarmVolume = -1
    }

    private fun snooze() {
        val now = System.currentTimeMillis()
        val mins = prefs.snoozeMinutes
        val list = current.map {
            it.copy(key = "snooze|$now|${it.key}", triggerAt = now + mins * 60_000L, isSnooze = true)
        }
        if (list.isNotEmpty()) Scheduler.addSnoozes(this, list)
        stopAll(missed = false)
        Scheduler.reschedule(this)
    }

    private fun stopAll(missed: Boolean) {
        val wasRinging = current.toList()
        running = false
        handler.removeCallbacksAndMessages(null)
        stopTone(); dropMelody()
        try { tts?.stop(); tts?.shutdown() } catch (_: Exception) { }
        tts = null; ttsReady = false
        vibrator?.cancel()
        restoreVolume()
        focusRequest?.let { getSystemService(AudioManager::class.java).abandonAudioFocusRequest(it) }
        focusRequest = null
        try { wakeLock?.release() } catch (_: Exception) { }
        wakeLock = null
        current.clear()
        activity?.get()?.finish()
        if (missed && wasRinging.isNotEmpty()) Surfaces.postMissed(this, wasRinging)
        Surfaces.refresh(this)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (running) {
            running = false
            handler.removeCallbacksAndMessages(null)
            stopTone(); dropMelody()
            try { tts?.shutdown() } catch (_: Exception) { }
            vibrator?.cancel()
            restoreVolume()
            try { wakeLock?.release() } catch (_: Exception) { }
        }
        super.onDestroy()
    }
}
