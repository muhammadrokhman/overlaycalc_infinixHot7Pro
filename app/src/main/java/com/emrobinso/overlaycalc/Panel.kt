package com.emrobinso.overlaycalc

import android.view.View

/** Panel isi kalkulator (mode rahasia, jam, klip). */
interface Panel {
    val view: View
    fun handleBack(): Boolean
    fun endInput()
    fun dispose()
}
