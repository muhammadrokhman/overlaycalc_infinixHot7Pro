package com.emrobinso.overlaycalc

import android.graphics.Color

class Palette(
    val bg: Int,
    val display: Int,
    val displaySub: Int,
    val digitBg: Int,
    val digitFg: Int,
    val funcBg: Int,
    val funcFg: Int,
    val opBg: Int,
    val opFg: Int,
    val eqBg: Int,
    val eqFg: Int,
    val barBg: Int,
    val barFg: Int,
    val ripple: Int,
    val cornerDp: Int
)

object Themes {
    /** Pengali saturasi tema pastel maroon: 500%. Hasil di-clamp ke 1.0 oleh hsv(). */
    const val PASTEL_SATURATION = 5f
    private const val MAROON_HUE = 350f

    private fun hsv(h: Float, s: Float, v: Float): Int =
        Color.HSVToColor(floatArrayOf(h, s.coerceIn(0f, 1f), v.coerceIn(0f, 1f)))

    /** Warna maroon pastel (saturasi dasar rendah) lalu saturasinya dikali 500%. */
    private fun maroon(baseSat: Float, value: Float): Int =
        hsv(MAROON_HUE, baseSat * PASTEL_SATURATION, value)

    val modern: Palette by lazy {
        Palette(
            bg = Color.parseColor("#12141A"),
            display = Color.parseColor("#FFFFFF"),
            displaySub = Color.parseColor("#8B93A7"),
            digitBg = Color.parseColor("#232733"),
            digitFg = Color.parseColor("#F1F3F9"),
            funcBg = Color.parseColor("#31374A"),
            funcFg = Color.parseColor("#9FB0FF"),
            opBg = Color.parseColor("#5468FF"),
            opFg = Color.parseColor("#FFFFFF"),
            eqBg = Color.parseColor("#8B5CF6"),
            eqFg = Color.parseColor("#FFFFFF"),
            barBg = Color.parseColor("#0C0D12"),
            barFg = Color.parseColor("#C9CEDD"),
            ripple = Color.parseColor("#33FFFFFF"),
            cornerDp = 20
        )
    }

    val pastel: Palette by lazy {
        Palette(
            bg = maroon(0.04f, 1.00f),
            display = hsv(MAROON_HUE, 1f, 0.30f),
            displaySub = maroon(0.12f, 0.55f),
            digitBg = maroon(0.06f, 1.00f),
            digitFg = hsv(MAROON_HUE, 1f, 0.35f),
            funcBg = maroon(0.12f, 0.98f),
            funcFg = hsv(MAROON_HUE, 1f, 0.35f),
            opBg = maroon(0.18f, 0.90f),
            opFg = Color.WHITE,
            eqBg = maroon(0.20f, 0.55f),
            eqFg = Color.WHITE,
            barBg = maroon(0.20f, 0.50f),
            barFg = Color.WHITE,
            ripple = Color.parseColor("#33000000"),
            cornerDp = 20
        )
    }

    fun get(theme: Int): Palette = if (theme == Prefs.PASTEL) pastel else modern
}
