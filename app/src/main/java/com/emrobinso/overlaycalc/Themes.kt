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
    const val COUNT = 6

    /** Label pendek untuk toggle multi-state. */
    val names = arrayOf("Modern", "Maroon", "Hutan", "Samudra", "Senja", "Gray")

    /** Nama lengkap untuk keterangan. */
    val labels = arrayOf("Modern", "Pastel Maroon", "Hutan", "Samudra", "Senja", "Gray")

    /** Pengali saturasi tema pastel maroon: 500%. Hasil di-clamp ke 1.0 oleh hsv(). */
    const val PASTEL_SATURATION = 5f
    private const val MAROON_HUE = 350f

    private fun hsv(h: Float, s: Float, v: Float): Int =
        Color.HSVToColor(floatArrayOf(h, s.coerceIn(0f, 1f), v.coerceIn(0f, 1f)))

    /** Warna maroon pastel (saturasi dasar rendah) lalu saturasinya dikali 500%. */
    private fun maroon(baseSat: Float, value: Float): Int =
        hsv(MAROON_HUE, baseSat * PASTEL_SATURATION, value)

    private fun c(hex: String): Int = Color.parseColor(hex)

    val modern: Palette by lazy {
        Palette(
            bg = c("#12141A"),
            display = c("#FFFFFF"),
            displaySub = c("#8B93A7"),
            digitBg = c("#232733"),
            digitFg = c("#F1F3F9"),
            funcBg = c("#31374A"),
            funcFg = c("#9FB0FF"),
            opBg = c("#5468FF"),
            opFg = c("#FFFFFF"),
            eqBg = c("#8B5CF6"),
            eqFg = c("#FFFFFF"),
            barBg = c("#0C0D12"),
            barFg = c("#C9CEDD"),
            ripple = c("#33FFFFFF"),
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
            ripple = c("#33000000"),
            cornerDp = 20
        )
    }

    /** Hutan: gelap hijau zamrud. */
    val hutan: Palette by lazy {
        Palette(
            bg = c("#0F1A14"),
            display = c("#EAF7EE"),
            displaySub = c("#86A893"),
            digitBg = c("#1B2B22"),
            digitFg = c("#E3F3E8"),
            funcBg = c("#2A4033"),
            funcFg = c("#8FE0A8"),
            opBg = c("#2FA866"),
            opFg = c("#FFFFFF"),
            eqBg = c("#E8A317"),
            eqFg = c("#1A1200"),
            barBg = c("#0A120D"),
            barFg = c("#BCD9C6"),
            ripple = c("#33FFFFFF"),
            cornerDp = 20
        )
    }

    /** Samudra: terang biru laut. */
    val samudra: Palette by lazy {
        Palette(
            bg = c("#E8F4FA"),
            display = c("#0B2F45"),
            displaySub = c("#5B8197"),
            digitBg = c("#FFFFFF"),
            digitFg = c("#0B2F45"),
            funcBg = c("#CBE6F3"),
            funcFg = c("#0B5E85"),
            opBg = c("#1C8FC7"),
            opFg = c("#FFFFFF"),
            eqBg = c("#0F4C75"),
            eqFg = c("#FFFFFF"),
            barBg = c("#0F4C75"),
            barFg = c("#E8F4FA"),
            ripple = c("#33000000"),
            cornerDp = 24
        )
    }

    /** Senja: gelap ungu plum dengan aksen jingga. */
    val senja: Palette by lazy {
        Palette(
            bg = c("#1E1424"),
            display = c("#FFEFE0"),
            displaySub = c("#B79AA8"),
            digitBg = c("#33223A"),
            digitFg = c("#FFEFE0"),
            funcBg = c("#4A3150"),
            funcFg = c("#FFC38A"),
            opBg = c("#FF8A3D"),
            opFg = c("#2A1200"),
            eqBg = c("#E0457B"),
            eqFg = c("#FFFFFF"),
            barBg = c("#150D1A"),
            barFg = c("#E6CFE0"),
            ripple = c("#33FFFFFF"),
            cornerDp = 20
        )
    }

    /** Gray: abu-abu netral. */
    val gray: Palette by lazy {
        Palette(
            bg = c("#26282C"),
            display = c("#F2F3F5"),
            displaySub = c("#9AA0A6"),
            digitBg = c("#3A3D42"),
            digitFg = c("#F2F3F5"),
            funcBg = c("#4A4E54"),
            funcFg = c("#D0D4D9"),
            opBg = c("#7A828C"),
            opFg = c("#FFFFFF"),
            eqBg = c("#E8EAED"),
            eqFg = c("#202124"),
            barBg = c("#1C1D20"),
            barFg = c("#C4C7CC"),
            ripple = c("#33FFFFFF"),
            cornerDp = 20
        )
    }

    fun get(theme: Int): Palette = when (theme) {
        5 -> gray
        1 -> pastel
        2 -> hutan
        3 -> samudra
        4 -> senja
        else -> modern
    }
}
