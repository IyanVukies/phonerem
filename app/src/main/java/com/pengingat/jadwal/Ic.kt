package com.pengingat.jadwal

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ReplacementSpan
import kotlin.math.roundToInt

/** Ikon Timeloo di dalam teks, sama dengan icons.js di PC. Ditulis sebagai huruf Private Use Area, jadi emoji yang diketik pengguna tidak ikut berubah. */
object Ic {
    const val TOMAT = "\uE001"; const val KERJA = "\uE002"; const val RING = "\uE003"; const val FLAG = "\uE004"; const val PLAY = "\uE005"
    const val WARN = "\uE006"; const val OK = "\uE007"; const val X = "\uE008"; const val PIN = "\uE00A"; const val GEAR = "\uE00B"
    private val ART = mapOf(TOMAT to R.drawable.ic_g_tomat, KERJA to R.drawable.ic_g_kerja, RING to R.drawable.ic_g_ring, FLAG to R.drawable.ic_g_flag, PLAY to R.drawable.ic_g_play,
        WARN to R.drawable.ic_g_warn, OK to R.drawable.ic_t_check, X to R.drawable.ic_g_x, PIN to R.drawable.ic_w_pin, GEAR to R.drawable.ic_t_gear)

    fun of(ctx: Context, s: CharSequence): CharSequence {
        if (s.none { it in '\uE001'..'\uE00B' }) return s
        val b = SpannableStringBuilder(s)
        for (i in s.indices) ART[s[i].toString()]?.let { b.setSpan(Glyph(ctx, it, s[i].toString() == TOMAT), i, i + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
        return b
    }

    /** Seukuran huruf dan sewarna teksnya; tomat selalu merah bata. */
    private class Glyph(ctx: Context, res: Int, val red: Boolean) : ReplacementSpan() {
        private val art = ctx.getDrawable(res)!!.mutate()
        private fun side(p: Paint) = (p.textSize * 1.15f).roundToInt()
        override fun getSize(p: Paint, t: CharSequence?, a: Int, b: Int, fm: Paint.FontMetricsInt?) = side(p)
        override fun draw(c: Canvas, t: CharSequence?, a: Int, b: Int, x: Float, top: Int, y: Int, bottom: Int, p: Paint) {
            val n = side(p); val up = y - (p.textSize * 0.36f).roundToInt() - n / 2
            art.setTint(if (red && p.color != C.DARK_BG) RED else p.color); art.setBounds(x.roundToInt(), up, x.roundToInt() + n, up + n); art.draw(c)
        }
    }
    private const val RED = 0xFFC4532F.toInt()
}
