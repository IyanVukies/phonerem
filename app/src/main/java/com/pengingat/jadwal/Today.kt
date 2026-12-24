package com.pengingat.jadwal

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.text.Normalizer

/**
 * Isi "Perlu perhatian", "Penting, belum dijadwalkan", pilihan task saat fokus, dan pencarian.
 * Salinan Kotlin dari desktop/ui/today.js; ubah keduanya sekaligus (kasus tes: shared/today_cases.json).
 */
object Today {
    const val MAX = 3
    data class Need(val kind: String, val id: String)
    class Out(val items: List<Need>, val loose: List<String>)
    class Row(val kind: String, val id: String, val title: String, val more: String = "", val done: Boolean = false, val sub: String = "", val open: () -> Unit = {})

    /** Digilir per jenis, supaya satu jenis yang banyak tidak menutupi yang lain. */
    private fun <T> interleave(l: List<List<T>>) = (0 until (l.maxOfOrNull { it.size } ?: 0)).flatMap { i -> l.mapNotNull { it.getOrNull(i) } }

    /** [all] sudah tanpa task di Loop yang diarsipkan; [plans] = id Project → status kesehatan. */
    fun attention(all: List<Cloud.Task>, blocks: List<Cloud.Block>, today: String, nowS: Long, stale0: List<String>, chase0: List<String>, plans: List<Pair<String, String>>, urgent: (Cloud.Task) -> Boolean): Out {
        val later = all.filter { Repeat.later(it, today) }.map { it.id }.toSet(); val tasks = all.filter { it.id !in later }; val stale = stale0 - later; val chase = chase0 - later // pengulangan yang harinya belum tiba
        val next = blocks.filter { it.taskId != null && it.endTs > nowS }.map { it.taskId!! }.toSet(); val used = (stale + chase).toMutableSet()
        val open = tasks.filter { it.status != "done" && !it.waiting }
        val late = open.filter { it.due != null && it.due < today && it.id !in used }.sortedWith(compareBy({ it.priority ?: 2 }, { it.due }, { it.id })).map { it.id }
        used += late
        fun plan(st: String) = plans.filter { it.second == st }.map { Need(st, it.first) }
        val items = interleave(listOf(stale.map { Need("stale", it) }, chase.map { Need("chase", it) }, late.map { Need("late", it) }, plan("macet"), plan("cek")))
        // Normal adalah nilai bawaan, jadi baru dianggap penting kalau juga mendesak
        val loose = open.filter { it.id !in used && it.id !in next && (it.priority == 1 || (it.priority ?: 2) == 2 && urgent(it)) }.sortedWith(compareBy({ it.priority ?: 2 }, { it.due ?: "9999" }, { it.id })).map { it.id }
        return Out(items, loose)
    }

    /** Sesi Kerja yang sedang berjalan: fokus langsung ke sini tanpa bertanya. */
    fun running(tasks: List<Cloud.Task>, blocks: List<Cloud.Block>, nowS: Long): String? {
        val ok = tasks.filter { it.isWork && !it.quiet }.map { it.id }.toSet()
        return blocks.filter { it.startTs <= nowS && it.endTs > nowS && it.taskId in ok }.maxByOrNull { it.startTs }?.taskId
    }

    /** Task Kerja untuk pilihan fokus: sesi hari ini, lalu yang sedang jalan, lalu sesi terdekat. */
    fun focusPicks(tasks: List<Cloud.Task>, blocks: List<Cloud.Block>, dayEnd: Long, max: Int = 5): List<String> {
        val ok = tasks.filter { it.isWork && !it.quiet }.map { it.id }.toSet(); val own = blocks.filter { it.taskId in ok }.sortedBy { it.startTs }
        return (own.filter { it.endTs > dayEnd - 86400 && it.startTs < dayEnd }.map { it.taskId!! } + tasks.filter { it.id in ok && it.status == "doing" }.map { it.id } + own.filter { it.startTs >= dayEnd }.map { it.taskId!! }).distinct().take(max)
    }

    private val MARKS = Regex("[\\u0300-\\u036f]"); private val SEP = Regex("[^\\p{L}\\p{N}]+")
    private fun norm(s: String) = MARKS.replace(Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD), "")

    /** Semua kata harus ada (di judul atau more); judul yang cocok lebih dulu, yang selesai belakangan. */
    fun search(rows: List<Row>, q: String, max: Int = 6): List<Row> {
        val words = norm(q).split(Regex("\\s+")).filter { it.isNotEmpty() }.ifEmpty { return emptyList() }
        val hit = rows.mapNotNull { r ->
            val t = norm(r.title); val all = t + "\n" + norm(r.more)
            if (!words.all { it in all }) return@mapNotNull null
            val s = if (!words.all { it in t }) 3 else if (t.startsWith(words[0])) 0 else if (t.split(SEP).any { it.startsWith(words[0]) }) 1 else 2
            r to s + (if (r.done) 10 else 0)
        }.sortedBy { it.second }.map { it.first }
        val n = HashMap<String, Int>(); return hit.filter { r -> (n[r.kind] ?: 0).let { n[r.kind] = it + 1; it < max } }
    }

    // ---- status Project dihitung di belakang: bisa membaca kalender HP sampai berbulan-bulan ke depan
    @Volatile private var states: Pair<String, List<Pair<String, String>>> = "" to emptyList()
    @Volatile private var busy = false
    private var again: (() -> Unit)? = null // diminta saat masih menghitung: hanya dipakai di thread utama
    private val main = Handler(Looper.getMainLooper())
    /** Untuk tes: layar dari tes sebelumnya (datanya lain) jangan ikut dipanggil lagi. */
    internal fun forget() { while (busy) Thread.sleep(5); again = null; states = "" to emptyList() }
    /** Hasil terakhir; kalau sudah usang dihitung ulang, lalu [changed] dipanggil di thread utama bila berbeda. */
    fun planStates(ctx: Context, now: Long, changed: () -> Unit): List<Pair<String, String>> {
        val app = ctx.applicationContext; val key = "${Cloud.rev(app)}|${Cloud.pending(app)}|${now / 600_000}"
        if (states.first != key && busy) again = changed
        else if (states.first != key) {
            busy = true
            Thread {
                try {
                    val old = states.second; val s = Plans.Snap(app, now); val new = s.open(null).map { it.id to s.info(it).health.state }
                    states = key to new; if (new != old) main.post(changed)
                } catch (_: Exception) { } finally { busy = false; main.post { again?.let { again = null; it() } } }
            }.start()
        }
        return states.second
    }
}
