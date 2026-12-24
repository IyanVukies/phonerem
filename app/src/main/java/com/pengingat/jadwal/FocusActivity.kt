package com.pengingat.jadwal

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** Layar Fokus: timer lingkaran + Toki, tombol Lewati / Jeda / Stop. */
class FocusActivity : Activity() {
    companion object {
        const val EXTRA_TASK = "task_id"
        const val EXTRA_TITLE = "title"

        /** Mulai fokus untuk task (atau umum kalau [taskId] null) lalu buka layar ini. */
        fun startFor(ctx: Context, taskId: String?, title: String) {
            Pomodoro.start(ctx, taskId, title)
            ctx.startActivity(Intent(ctx, FocusActivity::class.java))
        }
    }

    private lateinit var ring: RingView
    private lateinit var toki: ImageView
    private lateinit var timeText: TextView
    private lateinit var ofText: TextView
    private lateinit var phaseText: TextView
    private lateinit var titleText: TextView
    private lateinit var countText: TextView
    private lateinit var dots: LinearLayout
    private lateinit var buttons: LinearLayout
    private lateinit var nextText: TextView

    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() { paint(); handler.postDelayed(this, 500) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Pomodoro.ensureChannels(this)
        val d = { v: Int -> Ui.dp(this, v) }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(C.BG)
        }
        Ui.applyInsets(root, d(16))

        // Baris atas: kembali · hitungan · atur durasi
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(roundIcon("‹", "Kembali") { finish() })
            countText = Ui.text(this@FocusActivity, "", 14f, C.MUTED, bold = true).apply {
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            addView(countText)
            addView(roundIcon(Ic.GEAR, "Atur durasi") { configDialog() })
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        phaseText = Ui.text(this, "", 12f, C.ORANGE_DARK, bold = true).apply {
            letterSpacing = 0.08f; gravity = Gravity.CENTER; setPadding(0, d(18), 0, 0)
        }
        root.addView(phaseText)
        titleText = Ui.text(this, "", 22f, C.INK, serif = true).apply { gravity = Gravity.CENTER; maxLines = 3 }
        root.addView(titleText)

        // Lingkaran timer + Toki
        val size = d(260)
        val frame = FrameLayout(this)
        ring = RingView(this)
        frame.addView(ring, FrameLayout.LayoutParams(size, size))
        frame.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            toki = ImageView(this@FocusActivity).apply { contentDescription = "Toki" }
            addView(toki, LinearLayout.LayoutParams(d(84), d(84)))
            timeText = TextView(this@FocusActivity).apply {
                textSize = 52f; setTextColor(C.INK); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                fontFeatureSettings = "tnum"
            }
            addView(timeText)
            ofText = Ui.text(this@FocusActivity, "", 13f, C.MUTED)
            addView(ofText)
        }, FrameLayout.LayoutParams(size, size))
        root.addView(frame, LinearLayout.LayoutParams(size, size).apply { topMargin = d(18) })

        dots = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        root.addView(dots, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = d(18) })

        buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        root.addView(buttons, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = d(20) })

        root.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))
        nextText = Ui.text(this, "", 13f, C.INK).apply { gravity = Gravity.CENTER }
        root.addView(Ui.card(this).apply { addView(nextText, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)) })
        root.addView(Ui.text(this, "Timer tetap jalan saat layar mati — tampil di notifikasi & lock screen.", 12f, C.MUTED).apply {
            gravity = Gravity.CENTER; setPadding(0, d(8), 0, 0)
        })
        setContentView(root)
    }

    override fun onResume() { super.onResume(); lastKey = ""; handler.post(tick) }
    override fun onPause() { super.onPause(); handler.removeCallbacks(tick) }

    private var lastKey = ""

    private fun paint() {
        val s = Pomodoro.state(this)
        val cfg = Pomodoro.config(this)
        val idle = !s.active
        val left = if (idle) cfg.work * 60_000L else s.left()
        val total = if (idle) cfg.work * 60_000L else s.total.coerceAtLeast(1)
        ring.fraction = (left.toFloat() / total).coerceIn(0f, 1f)
        ring.color = if (s.phase == Pomodoro.Phase.WORK || idle) C.ORANGE else C.OK
        ring.invalidate()
        timeText.text = Pomodoro.mmss(left)

        // Bagian yang jarang berubah: digambar ulang hanya kalau status berganti.
        val key = "${s.phase}|${s.paused}|${s.done}|${s.title}|${cfg}"
        if (key == lastKey) return
        lastKey = key

        val every = cfg.every
        val cur = if (s.phase == Pomodoro.Phase.WORK) s.done + 1 else s.done
        countText.text = Ic.of(this, if (idle) "Fokus" else "Fokus · ${Ic.TOMAT} $cur dari $every")
        phaseText.text = when {
            idle -> "SIAP FOKUS"
            s.paused -> "DIJEDA"
            s.phase == Pomodoro.Phase.WORK -> "SEDANG FOKUS"
            else -> Pomodoro.label(s.phase).uppercase()
        }
        titleText.text = if (idle) "Fokus umum" else s.title.ifBlank { "Fokus umum" }
        toki.setImageResource(when {
            idle -> R.drawable.toki_siap
            s.phase == Pomodoro.Phase.WORK && !s.paused -> R.drawable.toki_fokus
            s.paused -> R.drawable.toki_tidur
            else -> R.drawable.toki_istirahat
        })
        ofText.text = when {
            idle -> "${cfg.work} mnt fokus · ${cfg.short} mnt istirahat"
            else -> "dari ${Pomodoro.minutesOf(this, s.phase)} menit"
        }

        dots.removeAllViews()
        val d = { v: Int -> Ui.dp(this, v) }
        for (i in 0 until every) {
            val doneDot = i < s.done
            val curDot = !idle && s.phase == Pomodoro.Phase.WORK && i == s.done
            dots.addView(View(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(if (doneDot) C.ORANGE else if (curDot) C.ORANGE_SOFT else C.BORDER)
                    if (curDot) setStroke(d(2), C.ORANGE)
                }
            }, LinearLayout.LayoutParams(d(12), d(12)).apply { marginEnd = d(6) })
        }
        dots.addView(Ui.text(this, "istirahat panjang setelah ${Ic.TOMAT} ke-$every", 12f, C.MUTED).apply { setPadding(d(6), 0, 0, 0) })

        buttons.removeAllViews()
        if (idle) {
            buttons.addView(pill("Mulai ${cfg.work} mnt", primary = true) { Pomodoro.start(this, null, "") ; lastKey = "" })
        } else {
            buttons.addView(pill("Lewati") { Pomodoro.skip(this); lastKey = "" })
            buttons.addView(pill(if (s.paused) "Lanjut" else "Jeda", primary = true) {
                if (s.paused) Pomodoro.resume(this) else Pomodoro.pause(this); lastKey = ""
            })
            buttons.addView(pill("Stop", danger = true) { Pomodoro.stop(this); lastKey = "" })
        }

        nextText.text = if (idle) Ic.of(this, "Mulai dari task: buka task lalu ketuk ${Ic.PLAY} Fokus") else {
            val n = Pomodoro.nextPhase(this, s)
            val at = if (s.paused) "" else " · ${Scheduler.fmt("HH.mm", s.endAt)}"
            "Berikutnya: ${Pomodoro.label(n)} ${Pomodoro.minutesOf(this, n)} mnt$at"
        }
    }

    private fun configDialog() {
        val c = Pomodoro.config(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@FocusActivity, 20), Ui.dp(this@FocusActivity, 8), Ui.dp(this@FocusActivity, 20), 0)
        }
        fun num(label: String, v: Int): EditText {
            box.addView(Ui.text(this, label, 13f, C.MUTED))
            return EditText(this).apply { setText(v.toString()); inputType = InputType.TYPE_CLASS_NUMBER; Ui.tint(this); box.addView(this) }
        }
        val w = num("Fokus (menit)", c.work)
        val s = num("Istirahat (menit)", c.short)
        val l = num("Istirahat panjang (menit)", c.long)
        val e = num("Istirahat panjang setiap … ${Ic.TOMAT}", c.every)
        AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
            .setTitle("Atur Pomodoro")
            .setView(box)
            .setPositiveButton("Simpan") { _, _ ->
                Pomodoro.setConfig(this, Pomodoro.Config(
                    w.text.toString().toIntOrNull() ?: c.work, s.text.toString().toIntOrNull() ?: c.short,
                    l.text.toString().toIntOrNull() ?: c.long, e.text.toString().toIntOrNull() ?: c.every,
                ))
                lastKey = ""
            }
            .setNeutralButton("Default 25/5") { _, _ -> Pomodoro.setConfig(this, Pomodoro.Config(25, 5, 15, 4)); lastKey = "" }
            .setNegativeButton("Batal", null).show()
    }

    private fun roundIcon(glyph: String, desc: String, onClick: () -> Unit) = TextView(this).apply {
        text = Ic.of(context, glyph); textSize = 20f; gravity = Gravity.CENTER; setTextColor(C.INK); contentDescription = desc
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor("#EFEDE4")) }
        layoutParams = LinearLayout.LayoutParams(Ui.dp(this@FocusActivity, 44), Ui.dp(this@FocusActivity, 44))
        setOnClickListener { onClick() }
    }

    private fun pill(label: String, primary: Boolean = false, danger: Boolean = false, onClick: () -> Unit) = Button(this).apply {
        text = label; isAllCaps = false; textSize = 15f; stateListAnimator = null
        setTextColor(if (primary) Color.WHITE else if (danger) Color.parseColor("#A33A22") else C.INK)
        background = GradientDrawable().apply {
            cornerRadius = Ui.dp(this@FocusActivity, 999).toFloat()
            setColor(if (primary) C.ORANGE else Color.WHITE)
            if (!primary) setStroke(Ui.dp(this@FocusActivity, 1), if (danger) Color.parseColor("#E8B9A6") else C.BORDER)
        }
        val px = Ui.dp(this@FocusActivity, if (primary) 30 else 20)
        setPadding(px, 0, px, 0)
        minWidth = 0; minimumWidth = 0
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, Ui.dp(this@FocusActivity, 52)).apply {
            marginStart = Ui.dp(this@FocusActivity, 6); marginEnd = Ui.dp(this@FocusActivity, 6)
        }
    }

    /** Lingkaran sisa waktu (penuh = baru mulai). */
    private class RingView(ctx: Context) : View(ctx) {
        var fraction = 1f
        var color = C.ORANGE
        private val stroke = Ui.dp(ctx, 12).toFloat()
        private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = stroke; this.color = Color.parseColor("#EFEDE4") }
        private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = stroke; strokeCap = Paint.Cap.ROUND }
        private val box = RectF()
        override fun onDraw(c: Canvas) {
            val h = stroke / 2
            box.set(h, h, width - h, height - h)
            c.drawOval(box, track)
            arc.color = color
            if (fraction > 0f) c.drawArc(box, -90f, 360f * fraction, false, arc)
        }
    }
}
