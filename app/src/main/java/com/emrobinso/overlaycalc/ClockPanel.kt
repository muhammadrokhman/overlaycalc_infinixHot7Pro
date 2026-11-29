package com.emrobinso.overlaycalc

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Calendar
import java.util.Locale

/** Mode Jam: jam realtime dengan milidetik, tiap bagian bisa diatur. */
class ClockPanel(
    private val ctx: Context,
    private val p: Palette
) : Panel {
    companion object {
        const val H = 1
        const val M = 2
        const val S = 4
        const val MS = 8
        const val DAY_NAME = 16
        const val DAY = 32
        const val MONTH = 64
        const val YEAR = 128
        const val ALL = 255
    }

    private val density = ctx.resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * density).toInt()

    private var flags = Prefs.clockFlags(ctx)
    private var is24 = Prefs.clock24(ctx)
    private val handler = Handler(Looper.getMainLooper())
    private val fpsSteps = intArrayOf(1, 2, 5, 10, 15, 20, 25, 30)
    private var on = Prefs.clockOn(ctx)
    private var fps = Prefs.clockFps(ctx)
    private var lastShown = ""
    private var running = false

    private val timeView = TextView(ctx)
    private val dateView = TextView(ctx)
    private val noteView = TextView(ctx)
    private val toggles = LinearLayout(ctx)
    private val presets = LinearLayout(ctx)
    private val cal = Calendar.getInstance()

    private val loop = object : Runnable {
        override fun run() {
            if (!running) return
            tick()
            handler.postDelayed(this, (1000 / fps).toLong())
        }
    }

    override val view: View = build()

    init {
        renderChips()
        tick()
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                start()
            }

            override fun onViewDetachedFromWindow(v: View) {
                stop()
            }
        })
    }

    private fun start() {
        stop()
        tick()
        if (!on) return
        running = true
        handler.postDelayed(loop, (1000 / fps).toLong())
    }

    private fun stop() {
        running = false
        handler.removeCallbacks(loop)
    }

    override fun handleBack(): Boolean = false
    override fun endInput() {}
    override fun dispose() {
        stop()
    }

    // ---------- format ----------

    private fun has(bit: Int): Boolean = flags and bit != 0

    private fun two(n: Int): String = if (n < 10) "0$n" else n.toString()

    private fun timeText(c: Calendar): String {
        val parts = ArrayList<String>()
        var suffix = ""
        if (has(H)) {
            var h = c.get(Calendar.HOUR_OF_DAY)
            if (!is24) {
                suffix = if (h < 12) " AM" else " PM"
                h %= 12
                if (h == 0) h = 12
            }
            parts.add(two(h))
        }
        if (has(M)) parts.add(two(c.get(Calendar.MINUTE)))
        if (has(S)) parts.add(two(c.get(Calendar.SECOND)))
        var s = parts.joinToString(":")
        if (has(MS)) {
            val ms = c.get(Calendar.MILLISECOND)
            val t = String.format(Locale.US, "%03d", ms)
            s = if (has(S)) "$s.$t" else if (s.isEmpty()) t else "$s $t"
        }
        if (s.isEmpty()) return "--"
        return s + suffix
    }

    private fun dateText(c: Calendar): String {
        val loc = Locale.getDefault()
        val sb = StringBuilder()
        if (has(DAY_NAME)) {
            sb.append(c.getDisplayName(Calendar.DAY_OF_WEEK, Calendar.LONG, loc) ?: "")
        }
        val dp = ArrayList<String>()
        if (has(DAY)) dp.add(c.get(Calendar.DAY_OF_MONTH).toString())
        if (has(MONTH)) dp.add(c.getDisplayName(Calendar.MONTH, Calendar.LONG, loc) ?: "")
        if (has(YEAR)) dp.add(c.get(Calendar.YEAR).toString())
        if (dp.isNotEmpty()) {
            if (sb.isNotEmpty()) sb.append(", ")
            sb.append(dp.joinToString(" "))
        }
        return sb.toString()
    }

    private fun tick() {
        cal.timeInMillis = System.currentTimeMillis()
        val t = timeText(cal)
        val d = dateText(cal)
        val key = t + "|" + d
        if (key == lastShown) return
        lastShown = key
        timeView.text = t
        dateView.text = d
        dateView.visibility = if (d.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun full(): String {
        val d = dateText(cal)
        val t = timeText(cal)
        return if (d.isEmpty()) t else "$d $t"
    }

    // ---------- aksi ----------

    private fun setFlags(f: Int, is24New: Boolean = is24) {
        flags = f
        is24 = is24New
        Prefs.setClock(ctx, flags, is24)
        lastShown = ""
        tick()
        renderChips()
    }

    private fun toggle(bit: Int) {
        setFlags(flags xor bit)
    }

    private fun updateNote() {
        noteView.text = if (on) "Aktif · $fps fps" else "Nonaktif · ketuk jam untuk segarkan"
    }

    private fun toggleOn() {
        on = !on
        Prefs.setClockRun(ctx, on, fps)
        start()
        updateNote()
        renderChips()
    }

    private fun cycleFps() {
        val i = fpsSteps.indexOf(fps)
        fps = fpsSteps[(i + 1) % fpsSteps.size]
        Prefs.setClockRun(ctx, on, fps)
        if (on) start()
        updateNote()
        renderChips()
    }

    private fun refreshOnce() {
        lastShown = ""
        tick()
    }

    private fun copyNow() {
        try {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("waktu", full()))
            noteView.text = "Tersalin: ${full()}"
        } catch (e: Exception) {
            noteView.text = "Gagal menyalin"
        }
    }

    // ---------- UI ----------

    private fun round(color: Int, radius: Float): GradientDrawable {
        val g = GradientDrawable()
        g.setColor(color)
        g.cornerRadius = radius
        return g
    }

    private fun chip(label: String, on: Boolean, onClick: () -> Unit): TextView {
        val tv = TextView(ctx)
        tv.text = label
        tv.gravity = Gravity.CENTER
        tv.setTextColor(if (on) p.opFg else p.funcFg)
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        tv.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        tv.maxLines = 1
        tv.setPadding(dp(10), 0, dp(10), 0)
        tv.background = round(if (on) p.opBg else p.funcBg, dp(10).toFloat())
        tv.isClickable = true
        tv.setOnClickListener { onClick() }
        return tv
    }

    private fun lp(): LinearLayout.LayoutParams {
        val l = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(30))
        l.setMargins(dp(2), dp(2), dp(2), dp(2))
        return l
    }

    private fun renderChips() {
        presets.removeAllViews()
        presets.addView(chip(if (on) "⏸ Nonaktifkan" else "▶ Aktifkan", on) { toggleOn() }, lp())
        presets.addView(chip("FPS: $fps", false) { cycleFps() }, lp())
        if (!on) presets.addView(chip("↻", false) { refreshOnce() }, lp())
        presets.addView(chip("Salin", false) { copyNow() }, lp())
        presets.addView(chip("Penuh", flags == ALL) { setFlags(ALL, true) }, lp())
        presets.addView(chip("Tanpa jam", false) { setFlags((flags or M or S or MS) and H.inv()) }, lp())
        presets.addView(chip("Tanpa jam & menit", false) { setFlags((flags or S or MS) and (H or M).inv()) }, lp())
        presets.addView(chip("Tanpa ms", false) { setFlags((flags or H or M or S) and MS.inv()) }, lp())
        presets.addView(chip("Jam:Menit", false) { setFlags((flags or H or M) and (S or MS).inv()) }, lp())
        presets.addView(chip("Waktu saja", false) { setFlags(flags and (DAY_NAME or DAY or MONTH or YEAR).inv()) }, lp())

        toggles.removeAllViews()
        toggles.addView(chip("Jam", has(H)) { toggle(H) }, lp())
        toggles.addView(chip("Menit", has(M)) { toggle(M) }, lp())
        toggles.addView(chip("Detik", has(S)) { toggle(S) }, lp())
        toggles.addView(chip("ms", has(MS)) { toggle(MS) }, lp())
        toggles.addView(chip(if (is24) "24 jam" else "12 jam", false) { setFlags(flags, !is24) }, lp())
        toggles.addView(chip("Hari", has(DAY_NAME)) { toggle(DAY_NAME) }, lp())
        toggles.addView(chip("Tgl", has(DAY)) { toggle(DAY) }, lp())
        toggles.addView(chip("Bulan", has(MONTH)) { toggle(MONTH) }, lp())
        toggles.addView(chip("Tahun", has(YEAR)) { toggle(YEAR) }, lp())
    }

    private fun scroller(inner: LinearLayout): HorizontalScrollView {
        val sv = HorizontalScrollView(ctx)
        sv.isHorizontalScrollBarEnabled = false
        inner.orientation = LinearLayout.HORIZONTAL
        sv.addView(inner, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return sv
    }

    private fun build(): View {
        val root = LinearLayout(ctx)
        root.orientation = LinearLayout.VERTICAL

        val center = LinearLayout(ctx)
        center.orientation = LinearLayout.VERTICAL
        center.gravity = Gravity.CENTER
        center.isClickable = true
        center.setOnClickListener { if (!on) refreshOnce() }

        timeView.gravity = Gravity.CENTER
        timeView.setTextColor(p.display)
        timeView.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        timeView.maxLines = 1
        timeView.setAutoSizeTextTypeUniformWithConfiguration(14, 64, 1, TypedValue.COMPLEX_UNIT_SP)
        center.addView(timeView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 2f))

        dateView.gravity = Gravity.CENTER_HORIZONTAL or Gravity.TOP
        dateView.setTextColor(p.displaySub)
        dateView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        dateView.maxLines = 2
        center.addView(dateView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(center, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        noteView.gravity = Gravity.CENTER
        noteView.setTextColor(p.displaySub)
        noteView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
        noteView.maxLines = 1
        updateNote()
        root.addView(noteView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        root.addView(scroller(presets), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(36)))
        root.addView(scroller(toggles), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(36)))
        return root
    }
}
