package com.pengingat.jadwal

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Instances

/** Membaca kalender yang sudah tersinkron di HP (akun Google) — tanpa OAuth. */
object CalendarRepo {

    data class Cal(val id: Long, val name: String, val account: String, val visible: Boolean)

    data class Inst(
        val eventId: Long,
        val begin: Long,
        val end: Long,
        val title: String,
        val location: String,
        val allDay: Boolean,
        val calendarId: Long,
    )

    fun hasPermission(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    fun calendars(ctx: Context): List<Cal> {
        if (!hasPermission(ctx)) return emptyList()
        val out = mutableListOf<Cal>()
        val proj = arrayOf(Calendars._ID, Calendars.CALENDAR_DISPLAY_NAME, Calendars.ACCOUNT_NAME, Calendars.VISIBLE)
        ctx.contentResolver.query(Calendars.CONTENT_URI, proj, null, null, Calendars.ACCOUNT_NAME + " ASC")
            ?.use { c ->
                while (c.moveToNext()) {
                    out += Cal(c.getLong(0), c.getString(1) ?: "(tanpa nama)", c.getString(2) ?: "", c.getInt(3) == 1)
                }
            }
        return out
    }

    fun instances(ctx: Context, from: Long, to: Long): List<Inst> {
        if (!hasPermission(ctx)) return emptyList()
        val builder = Instances.CONTENT_URI.buildUpon()
        ContentUris.appendId(builder, from)
        ContentUris.appendId(builder, to)
        val proj = arrayOf(
            Instances.EVENT_ID, Instances.BEGIN, Instances.END, Instances.TITLE,
            Instances.EVENT_LOCATION, Instances.ALL_DAY, Instances.CALENDAR_ID,
            Instances.STATUS, Instances.SELF_ATTENDEE_STATUS, Instances.VISIBLE,
        )
        val out = mutableListOf<Inst>()
        ctx.contentResolver.query(builder.build(), proj, null, null, Instances.BEGIN + " ASC")?.use { c ->
            while (c.moveToNext()) {
                val status = if (c.isNull(7)) -1 else c.getInt(7)
                val self = if (c.isNull(8)) -1 else c.getInt(8)
                val visible = c.getInt(9) == 1
                if (!visible) continue
                if (status == Events.STATUS_CANCELED) continue
                if (self == android.provider.CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED) continue
                out += Inst(
                    eventId = c.getLong(0),
                    begin = c.getLong(1),
                    end = c.getLong(2),
                    title = c.getString(3)?.takeIf { it.isNotBlank() } ?: "(Tanpa judul)",
                    location = c.getString(4) ?: "",
                    allDay = c.getInt(5) == 1,
                    calendarId = c.getLong(6),
                )
            }
        }
        return out
    }
}
