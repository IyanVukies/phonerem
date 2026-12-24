package com.pengingat.jadwal

import android.content.Context
import java.util.Calendar

// ---- tulisan tanggal & jam yang dipakai di mana-mana
private fun ms(iso: String): Long = iso.split("-").map { it.toInt() }.let { (y, m, d) -> Calendar.getInstance().apply { set(y, m - 1, d, 12, 0, 0) }.timeInMillis }
/** "Sen 28 Des" */
fun prettyDay(iso: String): String = try { Scheduler.fmt("EEE d MMM", ms(iso)) } catch (_: Exception) { iso }
/** "15 Jan", dengan tahun kalau bukan dalam setahun ke depan. */
fun shortDay(iso: String): String = try { Scheduler.fmt(if (Plan.daysBetween(Cloud.day(), iso) in -180..364) "d MMM" else "d MMM yyyy", ms(iso)) } catch (_: Exception) { iso }
fun relDay(t: Long): String = when (Plan.daysBetween(Cloud.day(), Cloud.day(t))) { 0 -> "Hari ini"; 1 -> "Besok"; else -> Scheduler.fmt("EEE d MMM", t) }
fun hm(min: Int) = "%02d.%02d".format(min / 60, min % 60)
fun hours(min: Int): String = when {
    min % 60 == 0 -> "${min / 60} jam"
    min < 60 -> "$min mnt"
    min % 30 == 0 -> "${min / 60},5 jam"
    else -> "${min / 60} jam ${min % 60} mnt"
}
fun atMs(date: String, min: Int): Long = date.split("-").map { it.toInt() }.let { (y, m, d) -> Calendar.getInstance().apply { set(y, m - 1, d, min / 60, min % 60, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis }

/** Menyambungkan data (Cloud, kalender HP) ke rumus di [Plan]. Cara memberi masukan: docs/manage-project.md. */
object Plans {
    class Ms(val m: Cloud.Milestone, val tasks: List<Cloud.Task>, val effort: Plan.Effort, val from: String, val earliest: String, val suggest: Plan.Suggest?, val busy: List<Plan.Busy>) {
        /** Menit terpakai per tanggal, termasuk usulan milestone sebelumnya. */
        var load: Map<String, Int> = emptyMap()
        val shortMin get() = suggest?.shortMin ?: 0
    }
    class Info(val p: Cloud.Proj, val loop: Cloud.Project?, val tasks: List<Cloud.Task>, val ms: List<Ms>, val health: Plan.Health, val next: Cloud.Block?) {
        val nextTask get() = next?.let { b -> tasks.firstOrNull { it.id == b.taskId } }
        /** Milestone berjalan = yang pertama belum selesai. */
        val current get() = ms.firstOrNull { it.m.doneAt == null }
        val waiting get() = tasks.filter { it.waiting }.sortedBy { it.chase }
    }

    fun opts(ctx: Context): Plan.Opts {
        val d = Plan.Opts()
        fun i(k: String, def: Int) = Cloud.pref(ctx, k)?.toIntOrNull() ?: def
        return Plan.Opts(i("cicil.len", d.len).coerceIn(30, 480), Cloud.pref(ctx, "cicil.days")?.split(",")?.mapNotNull { it.trim().toIntOrNull() }?.filter { it in 0..6 }?.toSet()?.ifEmpty { null } ?: d.days,
            i("cicil.weekday_start", d.weekdayStart), i("cicil.weekend_start", d.weekendStart), capWeekday = i("cap.weekday", CAP).coerceIn(0, 1440), capWeekend = i("cap.weekend", CAP).coerceIn(0, 1440))
    }
    const val CAP = 360

    /** Menit terpakai per tanggal, hanya sesi Timeloo. [skip]: sesi yang sedang dipindah. */
    fun loads(ctx: Context, blocks: List<Cloud.Block> = Cloud.blocks(ctx), tasks: List<Cloud.Task> = Cloud.tasks(ctx), skip: String? = null) =
        Plan.loads(blocks.filter { it.id != skip }.map { Plan.B(it.taskId, it.startTs, it.endTs) }, tasks.filter { it.waiting }.map { it.id }.toSet())

    /** Sesi baru membuat hari itu lewat kapasitas? null = tidak. [extra]: sesi lain yang belum tersimpan. */
    fun over(ctx: Context, at: Long, minutes: Int, skip: String? = null, extra: List<Cloud.Block> = emptyList()): Plan.Over? {
        val d = Cloud.day(at); val start = ((at - atMs(d, 0)) / 60_000).toInt(); val o = opts(ctx); val load = loads(ctx, Cloud.blocks(ctx) + extra, skip = skip)
        if (Plan.over(d, start, minutes, o, load, emptyList()) == null) return null // biasanya berhenti di sini, tanpa membaca kalender HP
        val to = atMs(Plan.addDays(d, 16), 0)
        return Plan.over(d, start, minutes, o, load, (Cloud.blocks(ctx) + extra).filter { it.id != skip && it.endTs * 1000 > at && it.startTs * 1000 < to }.flatMap { split(it.startTs * 1000, it.endTs * 1000) } + calendar(ctx, at, to))
    }
    private fun calendar(ctx: Context, from: Long, to: Long): List<Plan.Busy> = try {
        val cals = Prefs(ctx).calendarIds
        CalendarRepo.instances(ctx, from, to).filter { !it.allDay && it.end > it.begin && (cals.isEmpty() || it.calendarId.toString() in cals) }.flatMap { split(it.begin, it.end) }
    } catch (_: Exception) { emptyList() }

    /** Potret sekali pakai supaya satu layar tidak membaca data berulang-ulang. */
    class Snap(private val ctx: Context, val now: Long = System.currentTimeMillis()) {
        val today = Cloud.day(now); val tomorrow = Plan.addDays(today, 1)
        val loops = (Cloud.projects(ctx) + Cloud.projects(ctx, archived = true)).associateBy { it.id }
        val archived = Cloud.archivedIds(ctx)
        val plans = Cloud.plans(ctx); private val every: List<Cloud.Task> = Cloud.tasks(ctx); val tasks: List<Cloud.Task> = Repeat.visible(every, today); val blocks: List<Cloud.Block> = Cloud.blocks(ctx)
        val load: Map<String, Int> by lazy { loads(ctx, blocks, every) }
        private val milestones = Cloud.milestones(ctx).groupBy { it.planId }
        val opts = opts(ctx)
        private val byTask = blocks.groupBy { it.taskId }
        /** Semua sesi lain + kalender HP (acara seharian tidak dihitung). */
        val busy: List<Plan.Busy> by lazy {
            val out = blocks.filter { it.endTs * 1000 > now }.flatMap { split(it.startTs * 1000, it.endTs * 1000) }
            val far = plans.filter { it.doneAt == null }.flatMap { p -> milestones[p.id].orEmpty().mapNotNull { it.target } }.maxOrNull() ?: today
            val to = atMs(Plan.addDays(minOf(maxOf(far, today), Plan.addDays(today, 550)), 181), 0)
            out + calendar(ctx, now, to)
        }

        fun blocksOf(id: String) = byTask[id].orEmpty()
        fun nextBlock(id: String) = blocksOf(id).filter { it.endTs * 1000 > now }.minByOrNull { it.startTs }
        fun open(loop: String?) = plans.filter { it.doneAt == null && (loop == null && it.loopId !in archived || loop != null && it.loopId == loop) }

        fun info(id: String): Info? = plans.firstOrNull { it.id == id }?.let { info(it) }
        fun info(p: Cloud.Proj): Info {
            val mine = tasks.filter { it.planId == p.id }
            fun t(x: Cloud.Task) = Plan.T(x.id, x.status == "done", x.waiting, x.estimateMin, x.doneAt?.div(1000), x.chaseCount)
            fun b(l: List<Cloud.Task>) = l.flatMap { blocksOf(it.id) }.map { Plan.B(it.taskId, it.startTs, it.endTs) }
            val taken = mutableListOf<Plan.Busy>(); val ms = mutableListOf<Ms>()
            var prev: Ms? = null
            for (m in milestones[p.id].orEmpty()) {
                val own = mine.filter { it.milestoneId == m.id }; val bl = b(own)
                val eff = Plan.effort(m.estimateMin, own.map { t(it) }, bl, now / 1000)
                if (m.doneAt != null) { ms += Ms(m, own, eff, tomorrow, tomorrow, null, emptyList()); continue }
                val pv = prev
                // sama dengan server (overview.py): hanya sesi terjadwal milik task yang masih terbuka
                val last = pv?.tasks?.filter { it.status != "done" && !it.waiting }?.flatMap { blocksOf(it.id) }?.filter { it.endTs * 1000 > now }?.maxOfOrNull { it.startTs }?.let { Cloud.day(it * 1000) }
                fun after(d: String?) = if (d == null) tomorrow else maxOf(tomorrow, Plan.addDays(d, 1))
                val from = if (pv == null) tomorrow else after(pv.m.target ?: last)
                val busyNow = if (m.estimateMin != null) busy + taken else emptyList()
                val loadNow = if (m.estimateMin == null) emptyMap() else if (taken.isEmpty()) load else HashMap(load).apply { for (x in taken) merge(x.date, x.end - x.start, Int::plus) }
                val s = if (m.target != null && m.estimateMin != null) Plan.suggest(eff.unscheduledMin, from, m.target, opts, busyNow, loadNow) else null
                s?.sessions?.forEach { taken += Plan.Busy(it.date, it.start, it.start + it.len) }
                ms += Ms(m, own, eff, from, after(last), s, busyNow).also { it.load = loadNow; prev = it }
            }
            val input = Plan.P(p.createdAt / 1000, p.pausedUntil, p.doneAt != null, mine.map { t(it) }, b(mine), ms.map { Plan.M(it.m.id, it.m.doneAt != null, it.m.target, it.shortMin) })
            val nx = Plan.next(input, now / 1000)
            return Info(p, loops[p.loopId], mine, ms, Plan.health(input, today, now / 1000), nx?.let { n -> blocks.firstOrNull { it.taskId == n.taskId && it.startTs == n.startTs } })
        }

        /** Dua slot kosong terdekat untuk satu langkah. */
        fun slots(minutes: Int, n: Int = 2): List<Plan.Session> {
            val len = minutes.coerceIn(30, 180)
            return Plan.suggest(len * n, tomorrow, Plan.addDays(today, 28), opts.copy(len = len), busy, load).sessions.take(n)
        }
    }

    private fun split(from: Long, to: Long): List<Plan.Busy> {
        val out = mutableListOf<Plan.Busy>(); var d = Cloud.day(from); val last = Cloud.day(to - 1)
        while (d <= last && out.size < 60) {
            val c0 = atMs(d, 0)
            out += Plan.Busy(d, ((from - c0) / 60_000).coerceAtLeast(0).toInt(), ((to - c0 + 59_999) / 60_000).coerceAtMost(1440).toInt())
            d = Plan.addDays(d, 1)
        }
        return out
    }

    fun label(state: String) = when (state) { "macet" -> "Macet"; "cek" -> "Perlu dicek"; "tunggu" -> "Menunggu"; "jeda" -> "Dijeda"; "selesai" -> "Selesai"; else -> "Aman" }

    /** Baris kedua di daftar: langkah berikutnya, atau kenapa tidak ada. */
    fun line(i: Info): String = when {
        i.p.doneAt != null -> "Selesai"
        i.health.state == "jeda" -> "Dijeda sampai ${prettyDay(i.p.pausedUntil!!)}"
        i.next != null -> "Berikutnya: ${i.nextTask?.title}, ${relDay(i.next.startTs * 1000).lowercase0()} ${Scheduler.fmt("HH.mm", i.next.startTs * 1000)}"
        i.health.state == "tunggu" -> i.waiting.first().let { "Menunggu ${it.waitingFor?.ifBlank { null } ?: it.waitingWhat ?: it.title}, tagih ${prettyDay(it.chase!!)}" }
        else -> "Belum ada langkah berikutnya"
    }
    fun String.lowercase0() = if (this == "Besok" || this == "Hari ini") lowercase() else this

    /** Judul + penjelasan satu alasan. */
    fun reason(i: Info, r: Plan.Reason): Pair<String, String> {
        val m = i.ms.firstOrNull { it.m.id == r.milestoneId }
        return when (r.code) {
            "stuck" -> "Sudah ${r.days} hari tanpa langkah berikutnya" to "Pilih satu hal kecil supaya project jalan lagi."
            "late" -> "${m?.m?.title} lewat target ${r.days} hari" to "Targetnya ${m?.m?.target?.let { prettyDay(it) }}."
            "short" -> "${m?.m?.title} kurang ${hours(r.shortMin)}" to "Butuh ${hours(m!!.effort.unscheduledMin)} lagi, slot kosong sampai ${shortDay(m.m.target!!)} baru ${hours(m.suggest!!.capacityMin)}."
            else -> "“${i.tasks.firstOrNull { it.id == r.taskId }?.title}” belum ada balasan" to "Sudah ditagih ${r.count} kali."
        }
    }

    // ---- "Berikutnya apa?" yang ditunda (task ditandai Selesai dari notifikasi)
    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("plans", Context.MODE_PRIVATE)
    fun askLater(ctx: Context, taskId: String) { if (Cloud.tasks(ctx).any { it.id == taskId && it.planId != null }) sp(ctx).edit().putString("ask", taskId).apply() }
    fun takeAsk(ctx: Context): Cloud.Task? = sp(ctx).getString("ask", null)?.let { id -> sp(ctx).edit().remove("ask").apply(); Cloud.tasks(ctx).firstOrNull { it.id == id } }
    /** true hanya sekali per milestone. */
    fun askOnce(ctx: Context, milestoneId: String): Boolean {
        val s = sp(ctx).getStringSet("asked", emptySet()).orEmpty()
        if (milestoneId in s) return false
        sp(ctx).edit().putStringSet("asked", s + milestoneId).apply(); return true
    }

    // ---- Tinjauan mingguan: Minggu 18.00 sampai Senin malam, angka minggu itu lalu project yang macet / perlu dicek
    fun reviewKey(now: Long): String? {
        val c = Calendar.getInstance().apply { timeInMillis = now }; val d = Cloud.day(now)
        return when (c.get(Calendar.DAY_OF_WEEK)) { Calendar.SUNDAY -> d.takeIf { c.get(Calendar.HOUR_OF_DAY) >= 18 }; Calendar.MONDAY -> Plan.addDays(d, -1); else -> null }
    }
    private fun seen(ctx: Context, k: String) = sp(ctx).getString("review", "").orEmpty().split(",").let { l -> if (l.first() == k) l.drop(1) else emptyList() }
    private val OCC = Regex("rt-(.+)-\\d{8}")
    const val NUMBERS = "angka"
    /** Senin minggu yang ditinjau. */
    fun monday(now: Long) = reviewKey(now)?.let { Plan.addDays(it, -6) }
    /** Langkah pertama Tinjauan; null = bukan waktunya atau sudah dilihat. */
    fun numbers(ctx: Context, now: Long): Plan.Week? {
        val k = reviewKey(now) ?: return null
        if (NUMBERS in seen(ctx, k)) return null
        // pengulangan yang terlewat tidak ada lagi di sini, tapi fokusnya tetap milik Loop aturannya
        val tasks = Cloud.tasks(ctx); val focus = Cloud.focus(ctx); val have = tasks.map { it.id }.toSet(); val reps = Cloud.repeats(ctx).associateBy { it.id }
        val gone = focus.mapNotNull { it.taskId }.distinct().filter { it !in have }.mapNotNull { id -> reps[OCC.matchEntire(id)?.groupValues?.get(1)]?.let { Cloud.Task(id, it.projectId, it.title, "", "todo", null, null, 0.0, 0, null, null) } }
        return Plan.week(tasks + gone, focus, Cloud.projects(ctx) + Cloud.projects(ctx, archived = true), monday(now)!!)
    }
    fun review(ctx: Context, s: Snap): List<Info> {
        val seen = seen(ctx, reviewKey(s.now) ?: return emptyList())
        return s.open(null).filter { it.id !in seen }.map { s.info(it) }.filter { it.health.state == "macet" || it.health.state == "cek" }
    }
    fun reviewed(ctx: Context, planId: String, now: Long = System.currentTimeMillis()) {
        val k = reviewKey(now) ?: return
        val old = sp(ctx).getString("review", "").orEmpty()
        sp(ctx).edit().putString("review", (if (old.startsWith(k)) old else k) + ",$planId").apply()
    }
}
