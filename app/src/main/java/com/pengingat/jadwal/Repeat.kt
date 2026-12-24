package com.pengingat.jadwal

import com.pengingat.jadwal.LocalDb.Companion.s
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.time.DayOfWeek

/**
 * Aturan task berulang: tanggal, tulisan, dan mana yang ditampilkan. Kontrak: docs/berulang-kapasitas.md, kasus uji: shared/repeat_cases.json.
 * Pengulangan dibuat server untuk 14 hari; [LocalDb] menirunya di HP dengan id yang sama supaya alarm terpasang walau offline.
 */
object Repeat {
    const val AHEAD = 13 // pengulangan tersedia dari hari ini sampai sekian hari lagi
    data class Rule(
        val freq: String, val every: Int = 1, val days: Set<Int> = emptySet(), val monthDay: Int? = null, // 0 = Minggu; 31 = hari terakhir
        val time: String? = null, val start: String = "", val until: String? = null, val skips: Set<String> = emptySet(),
    )

    fun days(v: Any?): Set<Int> = when (v) { is JSONArray -> (0 until v.length()).map { v.getInt(it) }.toSet(); is String -> v.split(",").mapNotNull { it.trim().toIntOrNull() }.toSet(); else -> emptySet() }
    fun rule(o: JSONObject) = Rule(o.getString("freq").also { require(it in setOf("day", "week", "month")) { "jenis tidak dikenal" } }, o.optInt("every", 1).coerceAtLeast(1), days(o.opt("days")), if (o.isNull("month_day")) null else o.getInt("month_day"),
        o.s("time")?.ifBlank { null }, o.optString("start_date"), o.s("until")?.ifBlank { null }, o.s("skips").orEmpty().split(",").filter { it.isNotBlank() }.toSet())

    /** Pengulangan dihitung di WIB seperti server, di mana pun HP-nya berada. */
    fun today(ms: Long = System.currentTimeMillis()): String = LocalDate.ofEpochDay(Math.floorDiv(ms + 7 * 3600_000L, 86_400_000L)).toString()
    fun atMs(date: String, time: String): Long = LocalDate.parse(date).atTime(java.time.LocalTime.parse(time)).toInstant(ZoneOffset.ofHours(7)).toEpochMilli()
    fun taskId(repeat: String, date: String) = "rt-$repeat-${date.replace("-", "")}"
    fun blockId(repeat: String, date: String) = "rb-$repeat-${date.replace("-", "")}"

    /** Tanggal pengulangan di from..to (inklusif). */
    fun dates(r: Rule, from: String, to: String): List<String> {
        val start = LocalDate.parse(r.start); val a = maxOf(start, LocalDate.parse(from)); val b = LocalDate.parse(to).let { if (r.until == null) it else minOf(it, LocalDate.parse(r.until)) }
        if (a > b) return emptyList()
        val out = mutableListOf<LocalDate>(); val n = r.every.toLong()
        when (r.freq) {
            "week" -> {
                val w0 = start.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)); var w = w0.plusWeeks(ChronoUnit.WEEKS.between(w0, a) / n * n)
                while (w <= b) { for (k in 0L..6L) w.plusDays(k).let { if (it.dayOfWeek.value % 7 in r.days) out += it }; w = w.plusWeeks(n) }
            }
            "month" -> {
                val m0 = start.withDayOfMonth(1); var m = m0.plusMonths(ChronoUnit.MONTHS.between(m0, a) / n * n)
                while (m <= b) { out += m.withDayOfMonth(minOf(r.monthDay ?: start.dayOfMonth, m.lengthOfMonth())); m = m.plusMonths(n) }
            }
            else -> { var d = start.plusDays((ChronoUnit.DAYS.between(start, a) + n - 1) / n * n); while (d <= b) { out += d; d = d.plusDays(n) } }
        }
        return out.filter { it in a..b }.map { it.toString() }.filter { it !in r.skips }
    }

    /** Tanggal pengulangan terakhir yang sudah tiba. */
    fun last(r: Rule, today: String): String? {
        var to = today
        while (to >= r.start) { val from = Plan.addDays(to, -400); dates(r, from, to).lastOrNull()?.let { return it }; to = Plan.addDays(from, -1) }
        return null
    }

    /** Dari pengulangan terbuka satu aturan hanya satu yang tampil: yang terakhir sudah tiba, atau yang terdekat berikutnya. Yang selesai tetap tampil. */
    fun visible(tasks: List<Cloud.Task>, today: String): List<Cloud.Task> {
        if (tasks.none { it.repeatId != null }) return tasks
        val show = tasks.filter { it.repeatId != null && it.status != "done" }.groupBy { it.repeatId }.values
            .mapNotNull { l -> (l.filter { it.repeatDate.orEmpty() <= today }.maxByOrNull { it.repeatDate.orEmpty() } ?: l.minByOrNull { it.repeatDate.orEmpty() })?.id }.toSet()
        return tasks.filter { it.repeatId == null || it.status == "done" || it.id in show }
    }

    /** Pengulangan yang harinya belum tiba: belum perlu perhatian. */
    fun later(t: Cloud.Task, today: String) = t.repeatId != null && t.status != "done" && t.repeatDate.orEmpty() > today

    val DAYS = listOf(1 to "Sen", 2 to "Sel", 3 to "Rab", 4 to "Kam", 5 to "Jum", 6 to "Sab", 0 to "Min")
    private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "Mei", "Jun", "Jul", "Agu", "Sep", "Okt", "Nov", "Des")
    /** "Sen", "Sen dan Kam", "Sen, Rab, dan Jum" */
    fun dayNames(days: Set<Int>) = DAYS.filter { it.first in days }.map { it.second }.let { if (it.size < 2) it.joinToString() else it.dropLast(1).joinToString(", ") + (if (it.size > 2) "," else "") + " dan " + it.last() }

    /** "Tiap Sen dan Kam, 19.00" */
    fun label(r: Rule): String {
        val n = r.every
        val base = when (r.freq) {
            "week" -> if (n > 1) "Tiap $n minggu di ${dayNames(r.days)}" else if (r.days.size == 7) "Tiap hari" else if (r.days == setOf(1, 2, 3, 4, 5)) "Tiap hari kerja" else "Tiap ${dayNames(r.days)}"
            "month" -> (if (n > 1) "Tiap $n bulan" else "Tiap bulan").let { if (r.monthDay == 31) (if (n > 1) "$it di akhir bulan" else "Tiap akhir bulan") else "$it tanggal ${r.monthDay}" }
            else -> if (n > 1) "Tiap $n hari" else "Tiap hari"
        }
        return base + (r.time?.let { ", " + it.take(5).replace(':', '.') } ?: "") + (r.until?.let { u -> LocalDate.parse(u).let { ", sampai ${it.dayOfMonth} ${MONTHS[it.monthValue - 1]} ${it.year}" } } ?: "")
    }
}
