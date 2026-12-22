package com.pengingat.jadwal

import org.json.JSONArray
import org.json.JSONObject

data class Reminder(
    val key: String,
    val triggerAt: Long,
    val eventId: Long,
    val begin: Long,
    val title: String,
    val location: String,
    /** Menit sebelum acara; -1 = acara seharian. */
    val lead: Int,
    val isSnooze: Boolean = false,
    /** Jam selesai acara (0 = tidak diketahui). */
    val end: Long = 0,
    /** Task jenis Kerja: layar dering menawarkan "Mulai fokus". Kosong = acara/pengingat biasa. */
    val workTaskId: String? = null,
) {
    val eventKey: String get() = "$eventId|$begin"

    fun toJson(): JSONObject = JSONObject()
        .put("key", key).put("t", triggerAt).put("id", eventId).put("b", begin)
        .put("title", title).put("loc", location).put("lead", lead).put("snz", isSnooze).put("e", end).put("work", workTaskId ?: JSONObject.NULL)

    companion object {
        fun fromJson(o: JSONObject) = Reminder(
            key = o.getString("key"),
            triggerAt = o.getLong("t"),
            eventId = o.getLong("id"),
            begin = o.getLong("b"),
            title = o.optString("title"),
            location = o.optString("loc"),
            lead = o.optInt("lead", 0),
            isSnooze = o.optBoolean("snz", false),
            end = o.optLong("e", 0),
            workTaskId = if (o.isNull("work")) null else o.optString("work"),
        )

        fun listToJson(list: List<Reminder>): String = JSONArray(list.map { it.toJson() }).toString()

        fun listFromJson(s: String?): List<Reminder> {
            if (s.isNullOrBlank()) return emptyList()
            val arr = JSONArray(s)
            return (0 until arr.length()).map { fromJson(arr.getJSONObject(it)) }
        }
    }
}
