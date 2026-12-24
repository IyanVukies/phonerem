package com.pengingat.jadwal

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * Logika inti Project (milestone, langkah berikutnya, cicil, kesehatan): port persis dari desktop/ui/plan.js.
 * Tanggal = "YYYY-MM-DD", jam = menit sejak 00.00. Kasus uji bersama: shared/plan_cases.json. Ubah rumus = ubah di ketiganya.
 */
object Plan {
    const val STUCK_DAYS = 7      // Macet: selama ini tanpa langkah berikutnya
    const val CHASE_LIMIT = 2     // sudah ditagih sebanyak ini tanpa balasan = Perlu dicek
    const val CHASE_WORKDAYS = 3  // tagih lagi setelah sekian hari kerja

    data class Opts(
        val len: Int = 120, val days: Set<Int> = setOf(1, 3, 4, 6), // 0 = Minggu
        val weekdayStart: Int = 19 * 60, val weekendStart: Int = 9 * 60, val dayEnd: Int = 22 * 60,
        val capWeekday: Int = 0, val capWeekend: Int = 0, // kapasitas harian (menit); 0 = tanpa batas
    )
    data class T(
        val id: String, val done: Boolean = false, val waiting: Boolean = false, val estimateMin: Int? = null,
        val doneTs: Long? = null, val chaseCount: Int = 0,
    )
    data class B(val taskId: String?, val startTs: Long, val endTs: Long)
    data class M(val id: String, val done: Boolean = false, val target: String? = null, val shortMin: Int = 0)
    data class P(
        val createdTs: Long, val pausedUntil: String? = null, val done: Boolean = false,
        val tasks: List<T> = emptyList(), val blocks: List<B> = emptyList(), val milestones: List<M> = emptyList(),
    )
    data class Effort(val progressMin: Int, val needMin: Int, val scheduledMin: Int, val unscheduledMin: Int)
    data class Busy(val date: String, val start: Int, val end: Int)
    data class Session(val date: String, val start: Int, val len: Int)
    data class Suggest(val sessions: List<Session>, val fits: Boolean, val capacityMin: Int, val shortMin: Int)
    data class Option(val kind: String, val sessions: List<Session>, val from: String? = null, val len: Int? = null, val target: String? = null)
    data class Reason(val code: String, val days: Int = 0, val milestoneId: String? = null, val shortMin: Int = 0, val taskId: String? = null, val count: Int = 0)
    data class Health(val state: String, val reasons: List<Reason>)

    // ---- tanggal
    fun addDays(s: String, n: Int): String = LocalDate.parse(s).plusDays(n.toLong()).toString()
    /** 0 = Minggu … 6 = Sabtu, sama dengan JavaScript. */
    fun dow(s: String): Int = LocalDate.parse(s).dayOfWeek.value % 7
    fun daysBetween(a: String, b: String): Int = ChronoUnit.DAYS.between(LocalDate.parse(a), LocalDate.parse(b)).toInt()
    private fun weekend(s: String) = dow(s).let { it == 0 || it == 6 }
    fun addWorkdays(s: String, n: Int): String { var x = s; var k = n; while (k > 0) { x = addDays(x, 1); if (!weekend(x)) k-- }; return x }
    /** Bagi rata n milestone dari hari ini sampai target; milestone terakhir = target. */
    fun spread(today: String, target: String, n: Int): List<String> {
        val span = maxOf(0, daysBetween(today, target))
        return (0 until n).map { addDays(today, jsRound(span * (it + 1) / n.toDouble())) }
    }
    private fun jsRound(x: Double) = Math.floor(x + 0.5).toInt()

    // ---- jam kerja milestone (tasks & blocks hanya milik milestone itu)
    fun effort(estimateMin: Int?, tasks: List<T>, blocks: List<B>, nowTs: Long): Effort {
        var progress = 0; var scheduled = 0
        fun mins(l: List<B>) = l.sumOf { jsRound((it.endTs - it.startTs) / 60.0) }
        for (t in tasks) {
            val own = blocks.filter { it.taskId == t.id }
            val past = mins(own.filter { it.endTs <= nowTs })
            progress += if (t.done && past == 0) t.estimateMin ?: 0 else past
            if (!t.done && !t.waiting) scheduled += mins(own.filter { it.endTs > nowTs })
        }
        val est = estimateMin ?: 0
        progress = minOf(progress, est)
        val need = maxOf(0, est - progress)
        return Effort(progress, need, minOf(scheduled, need), maxOf(0, need - scheduled))
    }

    // ---- cicil: satu sesi per hari pilihan; mulai di jam kesukaan, mundur per 30 menit kalau bentrok
    private fun slot(date: String, len: Int, o: Opts, busy: List<Busy>): Int? {
        var s = if (weekend(date)) o.weekendStart else o.weekdayStart
        while (s + len <= o.dayEnd) {
            if (busy.none { it.start < s + len && it.end > s }) return s
            s += 30
        }
        return null
    }

    /** need menit antara from..to (inklusif). sessions = usulan, capacityMin = semua slot yang ada, shortMin = kekurangannya. [load]: menit terpakai per tanggal; hari yang akan lewat kapasitas dilewati. */
    fun suggest(need: Int, from: String, to: String, o: Opts, busy: List<Busy>, load: Map<String, Int> = emptyMap()): Suggest {
        val byDate = busy.groupBy { it.date }
        val sessions = mutableListOf<Session>(); var left = need; var cap = 0; var d = from
        while (d <= to) {
            if (dow(d) in o.days && (load[d] ?: 0).let { it == 0 || fits(d, it + o.len, o) }) slot(d, o.len, o, byDate[d].orEmpty())?.let { s ->
                cap += o.len
                if (left > 0) { val len = maxOf(30, minOf(o.len, left)); sessions += Session(d, s, len); left -= len }
            }
            d = addDays(d, 1)
        }
        return Suggest(sessions, left <= 0, cap, maxOf(0, left))
    }

    /** Jalan keluar kalau tidak muat. earliest = tanggal paling awal boleh mulai (null = tidak ditawarkan). */
    fun options(need: Int, from: String, to: String, o: Opts, busy: List<Busy>, earliest: String?, load: Map<String, Int> = emptyMap()): List<Option> {
        val out = mutableListOf<Option>()
        if (earliest != null && earliest < from) {
            val r = suggest(need, earliest, to, o, busy, load)
            if (r.fits && r.sessions.isNotEmpty()) out += Option("earlier", r.sessions, from = r.sessions.first().date)
        }
        for (len in listOf(60, 120, 180, 240)) if (len > o.len) {
            val r = suggest(need, from, to, o.copy(len = len), busy, load)
            if (r.fits) { out += Option("longer", r.sessions, len = len); break }
        }
        val far = suggest(need, from, addDays(to, 180), o, busy, load)
        if (far.fits && far.sessions.isNotEmpty()) out += Option("later", far.sessions, target = far.sessions.last().date)
        return out
    }

    // ---- kapasitas harian
    fun cap(date: String, o: Opts) = if (weekend(date)) o.capWeekend else o.capWeekday
    private fun fits(date: String, min: Int, o: Opts) = cap(date, o).let { it <= 0 || min <= it }

    /** Menit terpakai per tanggal. Sesi yang bertabrakan dihitung sekali, dipotong tengah malam, sesi task Menunggu tidak dihitung. */
    fun loads(blocks: List<B>, waiting: Set<String>): Map<String, Int> {
        val z = ZoneId.systemDefault(); val by = HashMap<LocalDate, MutableList<LongRange>>()
        for (b in blocks) if (b.taskId !in waiting && b.endTs > b.startTs) {
            var a = b.startTs
            while (a < b.endTs) { val d = Instant.ofEpochSecond(a).atZone(z).toLocalDate(); val e = minOf(b.endTs, d.plusDays(1).atStartOfDay(z).toEpochSecond()); by.getOrPut(d) { mutableListOf() } += a..e; a = e }
        }
        return by.entries.associate { (d, l) ->
            var sec = 0L; var end = Long.MIN_VALUE
            for (r in l.sortedBy { it.first }) { sec += maxOf(0, r.last - maxOf(end, r.first)); end = maxOf(end, r.last) }
            d.toString() to jsRound(sec / 60.0)
        }
    }

    /** Hari itu lewat kapasitas kalau sesi ini ditambahkan. [move]: hari terdekat berikutnya di jam yang sama yang kosong dan muat. */
    data class Over(val load: Int, val total: Int, val cap: Int, val move: String?)
    fun over(date: String, start: Int, len: Int, o: Opts, load: Map<String, Int>, busy: List<Busy>): Over? {
        val now = load[date] ?: 0; val len = minOf(len, 1440 - start) // yang lewat tengah malam milik besok
        if (fits(date, now + len, o)) return null
        val by = busy.groupBy { it.date }
        val move = (1..14).map { addDays(date, it) }.firstOrNull { d -> fits(d, (load[d] ?: 0) + len, o) && by[d].orEmpty().none { it.start < start + len && it.end > start } }
        return Over(now, now + len, cap(date, o), move)
    }

    // ---- angka mingguan
    data class LoopMin(val id: String?, val minutes: Int)
    data class Week(val done: Int, val donePrev: Int, val focusMin: Int, val focusPrev: Int, val loops: List<LoopMin>) { val empty get() = done == 0 && focusMin == 0 }
    /** [monday]: hari Senin minggu itu. Fokus tanpa task atau Loop yang sudah tidak ada = null (Umum), selalu terakhir. */
    fun week(tasks: List<Cloud.Task>, focus: List<Cloud.Focus>, projects: List<Cloud.Project>, monday: String): Week {
        val z = ZoneId.systemDefault(); fun at(n: Int) = LocalDate.parse(addDays(monday, n)).atStartOfDay(z).toEpochSecond()
        val prev = at(-7) until at(0); val cur = at(0) until at(7)
        fun done(r: LongRange) = tasks.count { it.status == "done" && it.doneAt != null && Math.floorDiv(it.doneAt, 1000L) in r }
        val mine = focus.filter { it.endTs in cur }; val loopOf = tasks.associate { it.id to it.projectId }; val live = projects.map { it.id }.toSet()
        val by = mine.groupBy { f -> loopOf[f.taskId]?.takeIf { it in live } }.map { (k, l) -> LoopMin(k, l.sumOf { it.minutes }) }
        return Week(done(cur), done(prev), mine.sumOf { it.minutes }, focus.filter { it.endTs in prev }.sumOf { it.minutes }, by.sortedWith(compareBy({ it.id == null }, { -it.minutes })))
    }

    // ---- langkah berikutnya & kesehatan
    fun next(p: P, nowTs: Long): B? {
        val open = p.tasks.filter { !it.done && !it.waiting }.map { it.id }.toSet()
        return p.blocks.filter { it.taskId in open && it.endTs > nowTs }.minByOrNull { it.startTs }
    }

    /** state: selesai | jeda | macet | cek | tunggu | aman. reasons urut dari yang paling penting. */
    fun health(p: P, today: String, nowTs: Long): Health {
        if (p.done) return Health("selesai", emptyList())
        if (p.pausedUntil != null && p.pausedUntil > today) return Health("jeda", emptyList())
        val open = p.tasks.filter { !it.done }; val wait = open.filter { it.waiting }; val reasons = mutableListOf<Reason>()
        val allWait = open.isNotEmpty() && wait.size == open.size
        if (next(p, nowTs) == null && !allWait) {
            val past = p.blocks.filter { it.endTs <= nowTs }.map { it.endTs }
            val done = p.tasks.filter { it.done }.mapNotNull { it.doneTs?.takeIf { x -> x != 0L } }
            val days = Math.floorDiv(nowTs - (past + done + p.createdTs).max(), 86400L).toInt()
            if (days >= STUCK_DAYS) reasons += Reason("stuck", days = days)
        }
        val stuck = reasons.isNotEmpty()
        for (m in p.milestones) if (!m.done) {
            if (m.target != null && m.target < today) reasons += Reason("late", daysBetween(m.target, today), m.id)
            else if (m.shortMin > 0) reasons += Reason("short", milestoneId = m.id, shortMin = m.shortMin)
        }
        for (t in wait) if (t.chaseCount >= CHASE_LIMIT) reasons += Reason("no_reply", taskId = t.id, count = t.chaseCount)
        return Health(if (stuck) "macet" else if (reasons.isNotEmpty()) "cek" else if (allWait) "tunggu" else "aman", reasons)
    }
}
