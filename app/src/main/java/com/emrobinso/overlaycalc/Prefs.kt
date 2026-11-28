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
    const val K_COLS = "sec_cols"
    const val K_SORT = "sec_sort"
    const val K_HIDDEN = "sec_hidden"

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

    fun secretCols(c: Context): Int = if (sp(c).getInt(K_COLS, 3) == 5) 5 else 3
    fun secretSort(c: Context): Int = sp(c).getInt(K_SORT, 0).coerceIn(0, 3)

    fun setSecretCols(c: Context, v: Int) {
        sp(c).edit().putInt(K_COLS, if (v == 5) 5 else 3).apply()
    }

    fun setSecretSort(c: Context, v: Int) {
        sp(c).edit().putInt(K_SORT, v.coerceIn(0, 3)).apply()
    }

    fun hiddenApps(c: Context): Set<String> {
        val s: Set<String> = sp(c).getStringSet(K_HIDDEN, emptySet()) ?: emptySet()
        return HashSet<String>(s)
    }

    fun setHidden(c: Context, pkg: String, hidden: Boolean) {
        val s = HashSet<String>(hiddenApps(c))
        if (hidden) s.add(pkg) else s.remove(pkg)
        sp(c).edit().putStringSet(K_HIDDEN, s).apply()
    }

    fun setTheme(c: Context, t: Int) {
        sp(c).edit().putInt(K_THEME, t).apply()
    }
}
