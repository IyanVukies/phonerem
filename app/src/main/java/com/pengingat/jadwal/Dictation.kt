package com.pengingat.jadwal

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/** Pengenal suara di balik antarmuka kecil supaya bisa ditiru di tes. Semua panggilan dan kabar di main thread. */
interface Speech {
    interface Events {
        fun partial(s: String)
        /** Satu bagian selesai, sesinya masih jalan (API 33+). */
        fun segment(s: String)
        /** Hasil akhir; sesinya selesai. */
        fun result(s: String)
        fun end()
        fun error(code: Int)
    }
    fun start(segmented: Boolean, ev: Events)
    /** Berhenti mendengar; hasil terakhir masih menyusul. */
    fun stop()
    /** Lepas mikrofon sekarang juga. Boleh [start] lagi. */
    fun close()
}

class AndroidSpeech(private val ctx: Context) : Speech {
    private var rec: SpeechRecognizer? = null

    override fun start(segmented: Boolean, ev: Speech.Events) {
        fun text(b: Bundle?) = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
        try {
            val r = rec ?: SpeechRecognizer.createSpeechRecognizer(ctx).also { rec = it }
            r.setRecognitionListener(object : RecognitionListener {
                override fun onPartialResults(b: Bundle?) = ev.partial(text(b))
                override fun onSegmentResults(b: Bundle) = ev.segment(text(b))
                override fun onEndOfSegmentedSession() = ev.end()
                override fun onResults(b: Bundle?) = ev.result(text(b))
                override fun onError(code: Int) = ev.error(code)
                override fun onReadyForSpeech(b: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(v: Float) {}
                override fun onBufferReceived(b: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onEvent(t: Int, b: Bundle?) {}
            })
            r.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "id-ID"); putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "id-ID")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true); putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                if (segmented && Build.VERSION.SDK_INT >= 33) {
                    putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 10_000)
                }
            })
        } catch (_: Exception) { ev.error(SpeechRecognizer.ERROR_CLIENT) }
    }
    override fun stop() { try { rec?.stopListening() } catch (_: Exception) { } }
    override fun close() { try { rec?.cancel(); rec?.destroy() } catch (_: Exception) { }; rec = null }
}

/**
 * Dikte panjang: satu sesi pengenal hanya beberapa detik sampai menit, jadi disambung terus sampai Selesai.
 * Yang sudah tampil sebagai hasil sementara tidak pernah hilang: kalau sesinya putus tanpa hasil akhir, hasil sementaranya yang dipakai.
 */
class Dictation(private val eng: Speech, private var segmented: Boolean, private val onText: (String) -> Unit, private val onChange: () -> Unit, /** Aba-aba sebelum mendengar; kembaliannya lama bunyinya (ms). */ private val cue: () -> Long = { 0L }, private val onEnd: (String?) -> Unit) {
    enum class State { IDLE, REC, STOPPING }
    companion object {
        const val MAX_MS = 10 * 60_000L
        private const val QUICK_MS = 700L
        private const val TRIES = 4
        private var live: Dictation? = null
        /** Alarm akan berbunyi: lepas mikrofon dulu. */
        fun hush() { live?.abort("Rekaman berhenti karena alarm berbunyi. Teksnya tersimpan.") }
    }

    var state = State.IDLE; private set
    var partial = ""; private set
    private val h = Handler(Looper.getMainLooper())
    private var begun = 0L
    private var sid = 0            // kabar dari sesi lama diabaikan
    private var open = false       // ada sesi yang sedang mendengar
    private var at = 0L; private var got = false
    private var segs = ""          // yang sudah diterima lewat segment() di sesi ini
    private var fails = 0
    private var why: String? = null
    val seconds get() = ((SystemClock.elapsedRealtime() - begun) / 1000).toInt()

    fun start() {
        if (state != State.IDLE) return
        live?.abort(null); live = this; state = State.REC; begun = SystemClock.elapsedRealtime(); why = null; fails = 0
        h.postDelayed({ why = "Sudah 10 menit, rekaman berhenti. Bisa direkam lagi, teksnya menyambung."; stop() }, MAX_MS)
        val wait = cue(); if (wait <= 0) session() else h.postDelayed({ if (state == State.REC && !open) session() }, wait + 40) // aba-abanya selesai dulu, supaya tidak ikut terdengar
        onChange()
    }

    private fun session() {
        val id = ++sid; open = true; got = false; why = null; segs = ""; at = SystemClock.elapsedRealtime()
        fun mine(work: () -> Unit) { if (id == sid && open) work() }
        eng.start(segmented, object : Speech.Events {
            override fun partial(s: String) = mine { if (s.isNotBlank()) { hold(s); partial = s.trim(); fails = 0; onChange() } }
            override fun segment(s: String) = mine { val x = if (s.isNotBlank() && hold(s)) rest(s) else s.ifBlank { partial }.trim(); segs = Voice.join(segs, x); commit(x) }
            override fun result(s: String) = mine { if (s.isNotBlank()) hold(s); commit(rest(s)); segmented = segmented && segs.isNotEmpty(); next(false) }
            override fun end() = mine { commit(rest(partial)); next(false) }
            override fun error(code: Int) = mine { commit(rest(partial)); failed(code) }
        })
    }

    private fun words(s: String) = s.split(' ', '\n').filter { it.isNotBlank() }
    private fun key(l: List<String>) = l.map { w -> w.lowercase().filter { it.isLetterOrDigit() } }

    /** Sebagian mesin mulai dari awal lagi sesudah jeda: teksnya mendadak jauh lebih pendek. Yang lama disimpan dulu. */
    private fun hold(s: String): Boolean {
        val old = words(partial).size
        if (old < 3 || words(s).size * 2 > old) return false
        val x = rest(partial); segs = Voice.join(segs, x); commit(x); return true
    }

    /** Sebagian mesin mengirim seluruh teks sekali lagi di akhir sesi: ambil yang belum diterima saja. */
    private fun rest(s: String): String {
        val x = words(s.ifBlank { partial }); val a = key(x); val b = key(words(segs))
        return (if (b.isNotEmpty() && b.takeLast(a.size) == a) emptyList() else if (b.isNotEmpty() && a.take(b.size) == b) x.drop(b.size) else x).joinToString(" ")
    }

    private fun commit(s: String) {
        partial = ""
        if (s.isNotBlank()) { got = true; fails = 0; onText(s.trim()) }
        onChange()
    }

    private fun failed(code: Int) {
        when (code) {
            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> return next(false) // hening: dengarkan lagi
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> return finish("Izin mikrofon belum diberikan. Teksnya bisa diketik.")
            12, 13 -> if (!segmented) return finish("Pengenal suara HP ini belum punya bahasa Indonesia. Unduh bahasanya di pengaturan suara HP, atau ketik saja.")
        }
        eng.close()
        if (segmented && !got && segs.isEmpty()) { segmented = false; return next(false, true) } // mungkin tidak mengenal sesi bersegmen: cara biasa
        why = when (code) {
            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Layanan suara butuh internet. Teksnya tersimpan, bisa dilanjutkan dengan mengetik."
            SpeechRecognizer.ERROR_AUDIO -> "Mikrofon tidak bisa dipakai, mungkin sedang dipakai aplikasi lain. Teksnya tersimpan."
            else -> "Layanan suara HP berhenti menjawab. Teksnya tersimpan, coba rekam lagi."
        }
        next(true)
    }

    private fun next(bad: Boolean, free: Boolean = false) {
        open = false; sid++
        if (state == State.STOPPING) return finish(if (bad) null else why)
        val quick = !got && SystemClock.elapsedRealtime() - at < QUICK_MS
        if ((bad || quick) && !free) fails++ else fails = 0
        if (fails > TRIES) return finish(why ?: "Layanan suara HP berhenti menjawab. Teksnya tersimpan, coba rekam lagi.")
        if (!bad) why = null
        h.postDelayed({ if (state == State.REC && !open) session() }, if (fails == 0) 60 else 300L * fails)
    }

    /** Selesai: tunggu kalimat terakhir sebentar. */
    fun stop() {
        if (state != State.REC) return
        if (!open) return finish(why)
        state = State.STOPPING; eng.stop(); onChange()
        h.postDelayed({ if (state == State.STOPPING) { commit(partial); finish(why) } }, 2500)
    }

    fun abort(msg: String?) { if (state != State.IDLE) { commit(partial); finish(msg) } }

    private fun finish(msg: String?) {
        state = State.IDLE; sid++; open = false; partial = ""; h.removeCallbacksAndMessages(null); eng.close()
        if (live === this) live = null
        onEnd(msg)
    }
}
