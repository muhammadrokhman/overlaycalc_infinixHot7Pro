package com.emrobinso.overlaycalc

import android.content.Context
import android.content.SharedPreferences

object Prefs {
    const val DEF_W = 80
    const val DEF_H = 70
    const val MIN_PCT = 30
    const val MAX_PCT = 100

    const val K_W = "w_pct"
    const val K_H = "h_pct"
    const val K_THEME = "theme"
    const val K_FM_SORT = "fm_sort"
    const val K_FM_HIDDEN = "fm_hidden"

    const val MODERN = 0
    const val PASTEL = 1

    private const val FILE = "overlaycalc_prefs"

    fun sp(c: Context): SharedPreferences = c.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun widthPct(c: Context): Int = sp(c).getInt(K_W, DEF_W).coerceIn(MIN_PCT, MAX_PCT)
    fun heightPct(c: Context): Int = sp(c).getInt(K_H, DEF_H).coerceIn(MIN_PCT, MAX_PCT)
    fun theme(c: Context): Int = sp(c).getInt(K_THEME, MODERN)

    fun setWidth(c: Context, v: Int) {
        sp(c).edit().putInt(K_W, v.coerceIn(MIN_PCT, MAX_PCT)).apply()
    }

    fun setHeight(c: Context, v: Int) {
        sp(c).edit().putInt(K_H, v.coerceIn(MIN_PCT, MAX_PCT)).apply()
    }

    fun setSize(c: Context, w: Int, h: Int) {
        sp(c).edit()
            .putInt(K_W, w.coerceIn(MIN_PCT, MAX_PCT))
            .putInt(K_H, h.coerceIn(MIN_PCT, MAX_PCT))
            .apply()
    }

    fun setTheme(c: Context, t: Int) {
        sp(c).edit().putInt(K_THEME, t).apply()
    }

    fun fmSort(c: Context): Int = sp(c).getInt(K_FM_SORT, 0).coerceIn(0, 7)
    fun fmShowHidden(c: Context): Boolean = sp(c).getBoolean(K_FM_HIDDEN, false)

    fun setFmSort(c: Context, v: Int) {
        sp(c).edit().putInt(K_FM_SORT, v.coerceIn(0, 7)).apply()
    }

    fun setFmShowHidden(c: Context, v: Boolean) {
        sp(c).edit().putBoolean(K_FM_HIDDEN, v).apply()
    }
}
