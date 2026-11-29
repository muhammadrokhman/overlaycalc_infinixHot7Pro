package com.emrobinso.overlaycalc

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Typeface
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale

/** Mode Baterai: level, status isi daya, arus, suhu, tegangan; diperbarui tiap detik. */
class BatteryPanel(
    private val ctx: Context,
    private val p: Palette
) : Panel {
    private val density = ctx.resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * density).toInt()
    private val handler = Handler(Looper.getMainLooper())
    private val bm = ctx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
    private var running = false

    private val bigView = TextView(ctx)
    private val statusView = TextView(ctx)
    private val infoView = TextView(ctx)
    private val updView = TextView(ctx)

    private val loop = object : Runnable {
        override fun run() {
            if (!running) return
            update()
            handler.postDelayed(this, 1000)
        }
    }

    override val view: View = build()

    init {
        update()
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                running = true
                handler.post(loop)
            }

            override fun onViewDetachedFromWindow(v: View) {
                running = false
                handler.removeCallbacks(loop)
            }
        })
    }

    override fun handleBack(): Boolean = false
    override fun endInput() {}
    override fun dispose() {
        running = false
        handler.removeCallbacksAndMessages(null)
    }

    private fun healthText(h: Int): String = when (h) {
        BatteryManager.BATTERY_HEALTH_GOOD -> "Baik"
        BatteryManager.BATTERY_HEALTH_OVERHEAT -> "Terlalu panas"
        BatteryManager.BATTERY_HEALTH_DEAD -> "Rusak"
        BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> "Tegangan berlebih"
        BatteryManager.BATTERY_HEALTH_COLD -> "Terlalu dingin"
        BatteryManager.BATTERY_HEALTH_UNSPECIFIED_FAILURE -> "Gangguan"
        else -> "Tidak diketahui"
    }

    private fun update() {
        val i: Intent? = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        var level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        var status = BatteryManager.BATTERY_STATUS_UNKNOWN
        var plugged = 0
        var tempC = Float.NaN
        var mv = 0
        var health = BatteryManager.BATTERY_HEALTH_UNKNOWN
        if (i != null) {
            val l = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val sc = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            if (level <= 0 && l >= 0 && sc > 0) level = l * 100 / sc
            status = i.getIntExtra(BatteryManager.EXTRA_STATUS, status)
            plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
            val t = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            if (t != Int.MIN_VALUE) tempC = t / 10f
            mv = i.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0)
            health = i.getIntExtra(BatteryManager.EXTRA_HEALTH, health)
        }

        // arus: satuan µA di sebagian besar perangkat, mA di sebagian lain
        val raw = bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        val hasCurrent = raw != Long.MIN_VALUE && raw != 0L
        val ma = if (!hasCurrent) 0f else {
            val a = Math.abs(raw).toFloat()
            if (a >= 20000f) a / 1000f else a
        }

        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING
        val full = status == BatteryManager.BATTERY_STATUS_FULL
        val statusText = when {
            charging -> "⚡ Mengisi daya"
            full -> "✔ Penuh"
            status == BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "Tidak mengisi"
            status == BatteryManager.BATTERY_STATUS_DISCHARGING -> "Menggunakan baterai"
            else -> "Status tidak diketahui"
        }
        val src = when {
            plugged and BatteryManager.BATTERY_PLUGGED_AC != 0 -> "AC"
            plugged and BatteryManager.BATTERY_PLUGGED_USB != 0 -> "USB"
            plugged and BatteryManager.BATTERY_PLUGGED_WIRELESS != 0 -> "Nirkabel"
            else -> ""
        }

        bigView.text = "$level%"
        statusView.text = statusText + if (src.isNotEmpty()) " · $src" else ""

        val sb = StringBuilder()
        if (hasCurrent) {
            val dir = if (charging) "Arus masuk" else "Arus keluar"
            sb.append(String.format(Locale.US, "%s: %.0f mA\n", dir, ma))
        } else {
            sb.append("Arus: tidak tersedia di perangkat ini\n")
        }
        if (!tempC.isNaN()) {
            val warn = if (tempC >= 45f) " ⚠ panas" else if (tempC >= 40f) " · hangat" else ""
            sb.append(String.format(Locale.US, "Suhu: %.1f °C%s\n", tempC, warn))
        }
        if (mv > 0) {
            sb.append(String.format(Locale.US, "Tegangan: %.3f V\n", mv / 1000f))
            if (hasCurrent) sb.append(String.format(Locale.US, "Daya: %.2f W\n", mv / 1000f * ma / 1000f))
        }
        sb.append("Kondisi: ").append(healthText(health))
        infoView.text = sb.toString()
        updView.text = "Diperbarui tiap 1 detik"
    }

    private fun build(): View {
        val root = LinearLayout(ctx)
        root.orientation = LinearLayout.VERTICAL

        bigView.gravity = Gravity.CENTER
        bigView.setTextColor(p.display)
        bigView.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        bigView.maxLines = 1
        bigView.setAutoSizeTextTypeUniformWithConfiguration(16, 64, 1, TypedValue.COMPLEX_UNIT_SP)
        root.addView(bigView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 2f))

        statusView.gravity = Gravity.CENTER
        statusView.setTextColor(p.opBg)
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        statusView.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        root.addView(statusView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        infoView.gravity = Gravity.CENTER
        infoView.setTextColor(p.display)
        infoView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        infoView.setLineSpacing(0f, 1.2f)
        infoView.setPadding(dp(8), dp(8), dp(8), dp(4))
        root.addView(infoView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 3f))

        updView.gravity = Gravity.CENTER
        updView.setTextColor(p.displaySub)
        updView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
        root.addView(updView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return root
    }
}
