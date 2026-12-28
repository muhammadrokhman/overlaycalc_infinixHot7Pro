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
    const val K_FAVS = "fm_favs"
    const val K_BK_GRID = "bk_grid"
    const val K_BK_SORT = "bk_sort"
    const val K_MODE = "mode"
    const val K_BK_VIEW = "bk_view"
    const val K_CLOCK_ON = "clock_on"
    const val K_CLOCK_FPS = "clock_fps"
    const val K_CLOCK = "clock_flags"
    const val K_CLOCK24 = "clock_24"

    const val MODERN = 0
    const val PASTEL = 1

    private const val FILE = "overlaycalc_prefs"

    fun sp(c: Context): SharedPreferences = c.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun widthPct(c: Context): Int = sp(c).getInt(K_W, DEF_W).coerceIn(MIN_PCT, MAX_PCT)
    fun heightPct(c: Context): Int = sp(c).getInt(K_H, DEF_H).coerceIn(MIN_PCT, MAX_PCT)
    fun theme(c: Context): Int = sp(c).getInt(K_THEME, MODERN).coerceIn(0, Themes.COUNT - 1)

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

    fun favorites(c: Context): List<String> {
        val s = sp(c).getString(K_FAVS, "") ?: ""
        return s.split("\n").filter { it.isNotEmpty() }
    }

    fun setFavorites(c: Context, list: List<String>) {
        sp(c).edit().putString(K_FAVS, list.joinToString("\n")).apply()
    }

    fun bkGrid(c: Context): Boolean = sp(c).getBoolean(K_BK_GRID, false)
    fun bkSort(c: Context): Int = sp(c).getInt(K_BK_SORT, 0).coerceIn(0, 7)

    fun setBkGrid(c: Context, v: Boolean) {
        sp(c).edit().putBoolean(K_BK_GRID, v).apply()
    }

    fun setBkSort(c: Context, v: Int) {
        sp(c).edit().putInt(K_BK_SORT, v.coerceIn(0, 7)).apply()
    }

    fun setFmSort(c: Context, v: Int) {
        sp(c).edit().putInt(K_FM_SORT, v.coerceIn(0, 7)).apply()
    }

    fun setFmShowHidden(c: Context, v: Boolean) {
        sp(c).edit().putBoolean(K_FM_HIDDEN, v).apply()
    }

    fun mode(c: Context): Int = sp(c).getInt(K_MODE, 0).coerceIn(0, 10)
    fun setMode(c: Context, v: Int) {
        sp(c).edit().putInt(K_MODE, v.coerceIn(0, 10)).apply()
    }

    /** Tab terakhir di dalam grup Support (mode 1..10). */
    fun supportTab(c: Context): Int = sp(c).getInt("support_tab", 1).coerceIn(1, 10)
    fun setSupportTab(c: Context, v: Int) {
        sp(c).edit().putInt("support_tab", v.coerceIn(1, 10)).apply()
    }

    fun clockFlags(c: Context): Int = sp(c).getInt(K_CLOCK, 255)
    fun clock24(c: Context): Boolean = sp(c).getBoolean(K_CLOCK24, true)
    fun setClock(c: Context, flags: Int, is24: Boolean) {
        sp(c).edit().putInt(K_CLOCK, flags).putBoolean(K_CLOCK24, is24).apply()
    }

    fun clockOn(c: Context): Boolean = sp(c).getBoolean(K_CLOCK_ON, false)
    fun clockFps(c: Context): Int = sp(c).getInt(K_CLOCK_FPS, 15).coerceIn(1, 30)
    fun setClockRun(c: Context, on: Boolean, fps: Int) {
        sp(c).edit().putBoolean(K_CLOCK_ON, on).putInt(K_CLOCK_FPS, fps.coerceIn(1, 30)).apply()
    }

    /** 0 = daftar, 1 = grid 3, 2 = grid 5, 3 = grid 6 */
    fun bkView(c: Context): Int {
        val s = sp(c)
        if (s.contains(K_BK_VIEW)) return s.getInt(K_BK_VIEW, 0).coerceIn(0, 3)
        return if (s.getBoolean(K_BK_GRID, false)) 1 else 0
    }

    fun setBkView(c: Context, v: Int) {
        sp(c).edit().putInt(K_BK_VIEW, v.coerceIn(0, 3)).apply()
    }
}
