package com.pengingat.jadwal

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView

/** Palet warna bergaya hangat: krem, oranye, tinta gelap kecokelatan. */
object C {
    val BG = Color.parseColor("#F5F4ED")
    val CARD = Color.parseColor("#FAF9F5")
    val BORDER = Color.parseColor("#E3E0D4")
    val INK = Color.parseColor("#3D3929")
    val MUTED = Color.parseColor("#7A776C")
    val ORANGE = Color.parseColor("#D97757")
    val ORANGE_DARK = Color.parseColor("#C15F3C")
    val ORANGE_SOFT = Color.parseColor("#F6E3D9")
    val OK = Color.parseColor("#55803A")
    val BAD = Color.parseColor("#B5452E")

    val DARK_BG = Color.parseColor("#1F1E1D")
    val DARK_CARD = Color.parseColor("#2B2A27")
    val DARK_BORDER = Color.parseColor("#3D3B37")
    val DARK_INK = Color.parseColor("#F5F4ED")
    val DARK_MUTED = Color.parseColor("#B7B5A9")
}

/** Helper kecil untuk membangun UI lewat kode (tanpa library tambahan). */
object Ui {
    enum class Style { PRIMARY, OUTLINE, GHOST }

    fun dp(ctx: Context, v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), ctx.resources.displayMetrics).toInt()

    fun text(
        ctx: Context, s: String, sizeSp: Float = 15f, color: Int = C.INK,
        bold: Boolean = false, serif: Boolean = false,
    ) = TextView(ctx).apply {
        text = Ic.of(ctx, s)
        textSize = sizeSp
        setTextColor(color)
        val family = if (serif) serifFont(ctx) else Typeface.SANS_SERIF
        typeface = Typeface.create(family, if (bold) Typeface.BOLD else Typeface.NORMAL)
        setLineSpacing(0f, 1.15f)
        setPadding(0, dp(ctx, 3), 0, dp(ctx, 3))
    }

    /** Source Serif 4 yang ditanam di aplikasi (font tema HP tidak bisa menggantinya). */
    fun serifFont(ctx: Context): Typeface =
        try { ctx.resources.getFont(R.font.source_serif) } catch (_: Exception) { Typeface.SERIF }

    fun title(ctx: Context, s: String, dark: Boolean = false) =
        text(ctx, s, 19f, if (dark) C.DARK_INK else C.INK, serif = true).apply {
            setPadding(0, 0, 0, dp(ctx, 6))
        }

    fun button(ctx: Context, label: String, style: Style = Style.PRIMARY, dark: Boolean = false, onClick: () -> Unit) =
        Button(ctx).apply {
            text = Ic.of(ctx, label)
            isAllCaps = false
            textSize = 16f
            stateListAnimator = null
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            val bg = GradientDrawable().apply { cornerRadius = dp(ctx, 12).toFloat() }
            when (style) {
                Style.PRIMARY -> { bg.setColor(C.ORANGE); setTextColor(C.DARK_BG) }
                Style.OUTLINE -> {
                    bg.setColor(if (dark) C.DARK_CARD else C.CARD)
                    bg.setStroke(dp(ctx, 1), C.ORANGE)
                    setTextColor(if (dark) C.DARK_INK else C.ORANGE_DARK)
                }
                Style.GHOST -> {
                    bg.setColor(if (dark) C.DARK_CARD else C.ORANGE_SOFT)
                    setTextColor(if (dark) C.DARK_MUTED else C.INK)
                }
            }
            background = bg
            minHeight = dp(ctx, 52)
            setPadding(dp(ctx, 16), dp(ctx, 12), dp(ctx, 16), dp(ctx, 12))
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(ctx, 10) }
        }

    fun card(ctx: Context, dark: Boolean = false): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            cornerRadius = dp(ctx, 16).toFloat()
            setColor(if (dark) C.DARK_CARD else C.CARD)
            setStroke(dp(ctx, 1), if (dark) C.DARK_BORDER else C.BORDER)
        }
        setPadding(dp(ctx, 16), dp(ctx, 14), dp(ctx, 16), dp(ctx, 14))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(ctx, 12) }
        gravity = Gravity.START
    }

    /** Ikon Timeloo: tile putih bersudut membulat (radius 26%) berisi logo. */
    fun appIcon(ctx: Context, sizeDp: Int) = ImageView(ctx).apply {
        setImageResource(R.mipmap.ic_launcher)
        contentDescription = null
        val r = dp(ctx, sizeDp) * 0.26f
        outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(v: android.view.View, o: android.graphics.Outline) = o.setRoundRect(0, 0, v.width, v.height, r)
        }
        clipToOutline = true
        foreground = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = r; setStroke(maxOf(1, dp(ctx, 1) / 2 + 1), Color.parseColor("#D6D2C4"))
        }
        layoutParams = LinearLayout.LayoutParams(dp(ctx, sizeDp), dp(ctx, sizeDp))
    }

    private val orangeTint get() = ColorStateList(
        arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
        intArrayOf(C.ORANGE, Color.parseColor("#B9B5A8")),
    )

    fun tint(sw: Switch) {
        sw.thumbTintList = orangeTint
        sw.trackTintList = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(Color.parseColor("#EFB9A2"), Color.parseColor("#DEDAD0")),
        )
        sw.setTextColor(C.INK)
    }

    fun tint(cb: CheckBox) { cb.buttonTintList = orangeTint; cb.setTextColor(C.INK) }

    fun tint(ed: EditText) {
        ed.backgroundTintList = ColorStateList.valueOf(C.ORANGE)
        ed.setTextColor(C.INK)
        if (Build.VERSION.SDK_INT >= 29) ed.textCursorDrawable?.setTint(C.ORANGE)
    }

    fun space(ctx: Context, hDp: Int) = View(ctx).apply {
        layoutParams = LinearLayout.LayoutParams(1, dp(ctx, hDp))
    }

    /** Android 15+ memaksa tampilan edge-to-edge: beri padding sesuai status/nav bar. */
    @Suppress("DEPRECATION")
    fun applyInsets(view: View, basePad: Int, top: Boolean = true) {
        view.setPadding(basePad, basePad, basePad, basePad)
        view.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val b = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
                v.setPadding(basePad + b.left, basePad + if (top) b.top else 0, basePad + b.right, basePad + b.bottom)
            } else {
                v.setPadding(
                    basePad + insets.systemWindowInsetLeft, basePad + if (top) insets.systemWindowInsetTop else 0,
                    basePad + insets.systemWindowInsetRight, basePad + insets.systemWindowInsetBottom,
                )
            }
            insets
        }
    }
}
