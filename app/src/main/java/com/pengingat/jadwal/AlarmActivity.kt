package com.pengingat.jadwal

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import java.lang.ref.WeakReference

/** Layar penuh di atas lock screen, mirip panggilan masuk (mode gelap hangat). */
class AlarmActivity : Activity() {

    private lateinit var listBox: LinearLayout
    private var pulse: ObjectAnimator? = null
    private lateinit var focusBtn: android.view.View

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        RingService.activity = WeakReference(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(C.DARK_BG)
        }
        Ui.applyInsets(root, Ui.dp(this, 24))

        root.addView(Ui.space(this, 28))
        val icon = Ui.appIcon(this, 104)
        root.addView(icon)
        pulse = ObjectAnimator.ofPropertyValuesHolder(
            icon,
            PropertyValuesHolder.ofFloat("scaleX", 1f, 1.1f),
            PropertyValuesHolder.ofFloat("scaleY", 1f, 1.1f),
        ).apply {
            duration = 650
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            start()
        }
        root.addView(Ui.space(this, 14))
        root.addView(Ui.text(this, "Pengingat jadwal", 15f, C.ORANGE, bold = true).apply { gravity = Gravity.CENTER })

        listBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        root.addView(listBox)

        val snooze = Prefs(this).snoozeMinutes
        root.addView(Ui.button(this, "Ulangi suara", Ui.Style.GHOST, dark = true) { send(RingService.ACTION_REPEAT) })
        // hanya untuk task Kerja: hentikan dering lalu mulai Pomodoro
        focusBtn = Ui.button(this, "${Ic.TOMAT} Mulai fokus", Ui.Style.OUTLINE, dark = true) {
            val r = RingService.current.firstOrNull { it.workTaskId != null }
            send(RingService.ACTION_DISMISS)
            if (r != null) FocusActivity.startFor(this, r.workTaskId, r.title)
        }
        root.addView(focusBtn)
        root.addView(Ui.button(this, "Tunda $snooze menit", Ui.Style.OUTLINE, dark = true) { send(RingService.ACTION_SNOOZE) })
        root.addView(Ui.button(this, "Oke", Ui.Style.PRIMARY, dark = true) { send(RingService.ACTION_DISMISS) })

        setContentView(root)
        refresh()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        refresh()
    }

    fun refresh() {
        if (RingService.current.isEmpty()) { finish(); return }
        listBox.removeAllViews()
        focusBtn.visibility = if (RingService.current.any { it.workTaskId != null }) android.view.View.VISIBLE else android.view.View.GONE
        for (r in RingService.current) {
            listBox.addView(Ui.text(this, r.title, 30f, C.DARK_INK, serif = true).apply { gravity = Gravity.CENTER })
            listBox.addView(Ui.text(this, RingService.describe(r), 17f, C.DARK_MUTED).apply { gravity = Gravity.CENTER })
            if (r.location.isNotBlank()) {
                listBox.addView(Ui.text(this, "${Ic.PIN} ${r.location}", 15f, C.DARK_MUTED).apply { gravity = Gravity.CENTER })
            }
            listBox.addView(Ui.space(this, 18))
        }
    }

    private fun send(action: String) {
        startService(Intent(this, RingService::class.java).setAction(action))
        if (action != RingService.ACTION_REPEAT) finish()
    }

    override fun onDestroy() {
        pulse?.cancel()
        if (RingService.activity?.get() === this) RingService.activity = null
        super.onDestroy()
    }
}
