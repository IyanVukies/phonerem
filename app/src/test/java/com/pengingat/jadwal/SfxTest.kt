package com.pengingat.jadwal

import android.app.NotificationManager
import android.content.Context
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SfxTest {
    private val ctx: Context get() = RuntimeEnvironment.getApplication()

    @Test fun deringMakinKeras() {
        assertEquals(0.35f, RingService.loudness(0), 0.001f); assertTrue(RingService.loudness(12_000) in 0.6f..0.7f)
        assertEquals(1f, RingService.loudness(25_000), 0.001f); assertEquals(1f, RingService.loudness(600_000), 0.001f)
    }

    @Test fun berkasnyaAda() {
        for (r in listOf(R.raw.dering, R.raw.fokus_selesai, R.raw.istirahat_selesai)) assertEquals("OggS", String(ctx.resources.openRawResource(r).use { it.readNBytes(4) }))
        for (r in listOf(R.raw.sfx_simpan, R.raw.sfx_rekam_mulai, R.raw.sfx_rekam_selesai, R.raw.sfx_gagal, R.raw.sfx_naik_level)) assertEquals("RIFF", String(ctx.resources.openRawResource(r).use { it.readNBytes(4) }))
        assertEquals("android.resource://${ctx.packageName}/raw/dering", Sfx.uri(ctx, R.raw.dering).toString())
    }

    @Test fun bisaDimatikan() {
        Sfx.last = null; Prefs(ctx).smallSounds = false; assertEquals(0, Sfx.play(ctx, R.raw.sfx_simpan)); assertNull(Sfx.last)
        Prefs(ctx).smallSounds = true; Sfx.play(ctx, R.raw.sfx_simpan); assertEquals(R.raw.sfx_simpan, Sfx.last)
    }

    @Test fun salurannyaIkutPilihanNada() {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        fun end() { Pomodoro.start(ctx, null, "Uji"); ctx.getSharedPreferences("pomodoro", 0); val s = Pomodoro.state(ctx); assertTrue(s.active); Pomodoro::class.java.getDeclaredMethod("alert", Context::class.java, Pomodoro.Phase::class.java, String::class.java).apply { isAccessible = true }.invoke(Pomodoro, ctx, Pomodoro.Phase.SHORT, "Uji"); Pomodoro.stop(ctx) }
        Prefs(ctx).ownTone = true; end(); assertTrue(nm.getNotificationChannel("focus_done_v1").sound.toString().endsWith("/raw/fokus_selesai")); assertNull(nm.getNotificationChannel("focus_alert_v1"))
        Prefs(ctx).ownTone = false; end(); assertNotNull(nm.getNotificationChannel("focus_alert_v1"))
    }

    @Test fun naikLevelHanyaKalauSemuaBeres() {
        Prefs(ctx).token = "t"; Prefs(ctx).serverUrl = "http://127.0.0.1:9"; Prefs(ctx).username = "tegar"
        fun seed(a: String, b: String) {
            fun t(id: String, st: String, due: Any) = id to JSONObject().put("id", id).put("title", id).put("kind", "work").put("status", st).put("project_id", JSONObject.NULL).put("priority", 2).put("due", due).put("notes", "").put("position", 0).put("created_at", 0)
            val o = JSONObject().put("rev", 5).put("tasks", JSONObject().apply { for ((k, v) in listOf(t("a", a, Cloud.day()), t("b", b, Cloud.day()), t("c", "todo", "2999-01-01"))) put(k, v) })
            for (x in listOf("projects", "blocks", "subtasks", "focus", "hydration", "sleep", "prefs")) o.put(x, JSONObject())
            File(ctx.filesDir, "cloud.json").writeText(o.toString())
        }
        seed("done", "todo"); assertFalse(Sfx.dayClear(ctx, "a"))
        seed("done", "done"); assertTrue(Sfx.dayClear(ctx, "b")); assertFalse("task lain hari tidak dihitung", Sfx.dayClear(ctx, "c"))
    }
}
