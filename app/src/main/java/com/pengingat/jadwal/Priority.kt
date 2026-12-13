package com.pengingat.jadwal

import java.util.Calendar
import kotlin.math.roundToInt

/**
 * Aturan prioritas — salinan Kotlin dari desktop/ui/priority.js (dan server/app/priority.py).
 * Ubah di ketiganya sekaligus; kasus ujinya ada di shared/priority_cases.json.
 */
object Priority {
    const val URGENT_BUFFER_DAYS = 2
    const val WORK_HOURS_PER_DAY = 4
    const val WIP_LIMIT_DEFAULT = 3

    val IC_TITLE = mapOf("quick" to "Quick Wins", "major" to "Major Work", "fill" to "Fill-ins", "low" to "Low Value")
    val EIS_TITLE = mapOf("do" to "Kerjakan", "schedule" to "Jadwalkan", "minimize" to "Minimalkan", "review" to "Tinjau ulang")

    fun importance(t: Cloud.Task) = t.priority ?: 2
    fun isImportant(t: Cloud.Task) = importance(t) != 3
    fun isComplex(t: Cloud.Task): Boolean? = t.complexity?.let { it >= 2 }

    private fun midnight(c: Calendar) = c.apply {
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }

    /** Hari kalender dari hari ini ke deadline (negatif = lewat); null kalau tanpa deadline. */
    fun daysLeft(t: Cloud.Task, now: Long = System.currentTimeMillis()): Int? {
        val due = t.due ?: return null
        val p = due.split("-").mapNotNull { it.toIntOrNull() }
        if (p.size != 3) return null
        val today = midnight(Calendar.getInstance().apply { timeInMillis = now })
        val d = midnight(Calendar.getInstance().apply { set(p[0], p[1] - 1, p[2]) })
        return ((d.timeInMillis - today.timeInMillis) / 86_400_000.0).roundToInt()
    }

    /** Sisa durasi (menit): total sesi yang belum lewat; kalau belum ada sesi → Durasi; kosong → 0. */
    fun remainingMin(t: Cloud.Task, blocks: List<Cloud.Block>, now: Long = System.currentTimeMillis()): Double {
        val up = blocks.filter { it.taskId == t.id && it.endTs * 1000 > now }
        if (up.isNotEmpty()) return up.sumOf { (it.endTs * 1000 - maxOf(it.startTs * 1000, now)) / 60_000.0 }
        return (t.estimateMin ?: 0).toDouble()
    }

    fun isUrgent(t: Cloud.Task, blocks: List<Cloud.Block>, now: Long = System.currentTimeMillis()): Boolean? {
        val dl = daysLeft(t, now) ?: return null
        if (dl < 0) return true
        val needDays = remainingMin(t, blocks, now) / 60 / WORK_HOURS_PER_DAY
        return dl <= URGENT_BUFFER_DAYS + needDays
    }

    /** quick | major | fill | low | unclassified */
    fun icQuadrant(t: Cloud.Task): String {
        val c = isComplex(t) ?: return "unclassified"
        return if (isImportant(t)) (if (c) "major" else "quick") else (if (c) "low" else "fill")
    }

    /** do | schedule | minimize | review | nodeadline */
    fun eisQuadrant(t: Cloud.Task, blocks: List<Cloud.Block>, now: Long = System.currentTimeMillis()): String {
        val u = isUrgent(t, blocks, now) ?: return "nodeadline"
        return if (isImportant(t)) (if (u) "do" else "schedule") else (if (u) "minimize" else "review")
    }

    fun dueText(t: Cloud.Task, blocks: List<Cloud.Block>, now: Long = System.currentTimeMillis()): String {
        val dl = daysLeft(t, now) ?: return ""
        var s = when {
            dl < -1 -> "lewat ${-dl} hari"
            dl == -1 -> "lewat 1 hari"
            dl == 0 -> "hari ini"
            dl == 1 -> "besok"
            else -> "$dl hari"
        }
        val rem = remainingMin(t, blocks, now)
        if (dl >= 0 && rem >= 60 && isUrgent(t, blocks, now) == true && dl > URGENT_BUFFER_DAYS) s += " · sisa ${jsRound(rem / 60)} j"
        return s
    }

    /** Math.round versi JavaScript (0.5 dibulatkan ke atas), supaya teks sama persis dengan PC. */
    private fun jsRound(x: Double) = kotlin.math.floor(x + 0.5).toInt()

    private fun dueKey(t: Cloud.Task) = t.due?.replace("-", "")?.toIntOrNull() ?: 99_999_999
    val byImportanceThenDue = compareBy<Cloud.Task>({ importance(it) }, { dueKey(it) })
    val byDue = compareBy<Cloud.Task>({ dueKey(it) }, { importance(it) })
}
