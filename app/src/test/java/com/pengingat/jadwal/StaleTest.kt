package com.pengingat.jadwal

import android.app.NotificationManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h1600dp-xhdpi")
class StaleTest {
    private val ctx: Context get() = RuntimeEnvironment.getApplication()
    private fun texts(v: View): List<String> = when {
        v.visibility != View.VISIBLE -> emptyList()
        v is ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
        v is TextView -> listOf(v.text.toString())
        else -> emptyList()
    }
    private fun shot(v: View, name: String) {
        val b = Bitmap.createBitmap(v.width.coerceAtLeast(1), v.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b)); File("build/shots").apply { mkdirs() }.resolve("$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    @Test fun aturanSamaDenganPC() {
        val c = JSONObject(File("../shared/stale_cases.json").readText())
        fun arr(k: String) = c.getJSONArray(k).let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        val tasks = arr("tasks").map { Cloud.Task(it.getString("id"), null, "x", "", it.getString("status"), null, null, 0.0, 0, null, null) }
        val blocks = arr("blocks").map { Cloud.Block(it.getString("id"), if (it.isNull("task_id")) null else it.getString("task_id"), null, "", "", it.getLong("start_ts"), it.getLong("end_ts"), true, 10) }
        val exp = c.getJSONArray("expect")
        assertEquals((0 until exp.length()).map { exp.getString(it) }, Stale.list(tasks, blocks, c.getLong("now") * 1000).map { it.block.id })
    }

    private fun seed() {
        val now = System.currentTimeMillis() / 1000
        Prefs(ctx).token = "t"; Prefs(ctx).serverUrl = "http://127.0.0.1:9"; Prefs(ctx).username = "tegar"
        fun t(id: String, title: String, kind: String, p: String?) = JSONObject().put("id", id).put("title", title).put("kind", kind).put("status", "todo").put("project_id", p ?: JSONObject.NULL).put("due", JSONObject.NULL).put("created_at", now)
        fun b(id: String, t: String, s: Long, e: Long) = JSONObject().put("id", id).put("task_id", t).put("title", JSONObject.NULL).put("start", "").put("end", "").put("start_ts", s).put("end_ts", e).put("ring", true).put("ring_lead_min", 10)
        fun m(vararg r: JSONObject) = JSONObject().apply { r.forEach { put(it.getString("id"), it) } }
        val o = JSONObject().put("rev", 5)
            .put("projects", m(JSONObject().put("id", "p").put("name", "Kuliah").put("color", "#6A9BCC").put("archived", false), JSONObject().put("id", "z").put("name", "Lama").put("color", "#55803A").put("archived", true)))
            .put("tasks", m(t("a", "Ambil data SPBU Coco", "reminder", "p"), t("k", "PPT kick-off", "work", null), t("z1", "Task arsip", "reminder", "z")))
            .put("blocks", m(b("b1", "a", now - 7200, now - 3600), b("b2", "k", now + 1200, now + 4800), b("b3", "z1", now - 7200, now - 3600)))
        for (x in listOf("subtasks", "focus", "hydration", "sleep", "prefs")) o.put(x, JSONObject())
        File(ctx.filesDir, "cloud.json").writeText(o.toString())
    }

    @Test fun notifikasiSekaliDanNanti() {
        seed(); val nm = shadowOf(ctx.getSystemService(NotificationManager::class.java))
        Stale.check(ctx); assertEquals(1, nm.size()) // task di project arsip tidak ditanyakan
        val n = nm.allNotifications.single(); assertEquals(listOf("Sudah", "Geser", "Nanti"), n.actions.map { it.title.toString() })
        ctx.getSystemService(NotificationManager::class.java).cancelAll()
        Stale.check(ctx); assertEquals("tidak diulang", 0, nm.size())
        val ask = Stale.list(ctx).single(); Stale.later(ctx, ask.block)
        Stale.check(ctx); assertEquals("Nanti: diam dulu", 0, nm.size()); assertTrue(Stale.isLater(ctx, ask.block, System.currentTimeMillis()))
    }

    @Test fun layarUtama() {
        seed()
        val a = Robolectric.buildActivity(HomeActivity::class.java).setup().get()
        val root = a.window.decorView
        assertTrue(texts(root).toString(), texts(root).any { it.contains("SPBU Coco” sudah?") }); assertFalse(texts(root).any { it.contains("Task arsip” sudah?") })
        shot(root, "hp_hariini")
        fun click(v: View, s: String): Boolean = when { v is ViewGroup -> (0 until v.childCount).any { click(v.getChildAt(it), s) }; v is TextView && v.isClickable && v.text.toString().endsWith(s) -> v.performClick(); else -> false }
        assertTrue(click(root, "Task")); shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue(texts(root).any { it == "Arsip (1)" }); assertFalse(texts(root).any { it == "Task arsip" }); assertTrue(texts(root).any { it.contains("${Ic.KERJA} Kerja") })
        shot(root, "hp_task")
        assertTrue(click(root, "Kuliah")); assertTrue(click(root, "Kelola…"))
        var d = org.robolectric.shadows.ShadowDialog.getLatestDialog(); shot(d.window!!.decorView, "hp_kelola")
        assertTrue(texts(d.window!!.decorView).contains("Arsipkan")); assertTrue(click(d.window!!.decorView, "Hapus…"))
        d = org.robolectric.shadows.ShadowDialog.getLatestDialog(); shot(d.window!!.decorView, "hp_hapus")
        assertTrue(texts(d.window!!.decorView).any { it.startsWith("Hapus “Kuliah”") })
    }

    @Test fun layarDering() {
        fun ring(work: String?) : List<String> {
            RingService.current.clear(); RingService.current += Reminder("k", 0, 1, System.currentTimeMillis() + 600_000, if (work == null) "Ambil data SPBU" else "PPT kick-off", "", 10, workTaskId = work)
            val a = Robolectric.buildActivity(AlarmActivity::class.java).setup().get(); shot(a.window.decorView, "hp_dering_" + (work ?: "acara")); return texts(a.window.decorView)
        }
        assertFalse(ring(null).contains("${Ic.TOMAT} Mulai fokus")); assertTrue(ring("k").contains("${Ic.TOMAT} Mulai fokus")); assertTrue(ring(null).contains("Oke"))
        val r = Reminder("k", 0, 1, 2, "x", "", 10, workTaskId = "k"); assertEquals("k", Reminder.fromJson(r.toJson()).workTaskId); assertNull(Reminder.fromJson(r.copy(workTaskId = null).toJson()).workTaskId)
    }
}
