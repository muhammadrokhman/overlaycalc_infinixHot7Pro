package com.emrobinso.overlaycalc

import android.content.Context
import android.view.KeyEvent
import android.widget.LinearLayout

/** Root overlay: meneruskan tombol Back ke panel (untuk menutup keyboard pencarian). */
class OverlayRoot(context: Context) : LinearLayout(context) {
    var onBack: (() -> Boolean)? = null

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
            if (onBack?.invoke() == true) return true
        }
        return super.dispatchKeyEvent(event)
    }
}
