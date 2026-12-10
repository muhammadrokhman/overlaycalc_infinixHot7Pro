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
import android.widget.ScrollView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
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

    // alarm
    private var alarmMode = false
    private val alarmBox = LinearLayout(ctx)
    private val alarmScroll = ScrollView(ctx)
    private val clockParts = ArrayList<View>()
    private var setH = 7
    private var setM = 0
    private var setDaily = false
    private var alarmNote = ""
    private val alarmFmt = SimpleDateFormat("EEE d MMM HH:mm", Locale.getDefault())

    private val loop = object : Runnable {
        override fun run() {
            if (!running) return
            tick()
            handler.postDelayed(this, (1000 / fps).toLong())
        }
    }

    override val view: View = build()

    init {
        val d = Calendar.getInstance()
        d.add(Calendar.HOUR_OF_DAY, 1)
        setH = d.get(Calendar.HOUR_OF_DAY)
        setM = (d.get(Calendar.MINUTE) / 5) * 5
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

    override fun handleBack(): Boolean {
        if (alarmMode) {
            closeAlarm()
            return true
        }
        return false
    }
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

    // ---------- alarm ----------

    private fun openAlarm() {
        alarmMode = true
        for (v in clockParts) v.visibility = View.GONE
        alarmScroll.visibility = View.VISIBLE
        renderAlarm()
    }

    private fun closeAlarm() {
        alarmMode = false
        alarmScroll.visibility = View.GONE
        for (v in clockParts) v.visibility = View.VISIBLE
    }

    private fun aText(t: String, size: Float, color: Int, bold: Boolean = false): TextView {
        val tv = TextView(ctx)
        tv.text = t
        tv.setTextColor(color)
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        if (bold) tv.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        tv.setPadding(dp(4), dp(2), dp(4), dp(2))
        return tv
    }

    private fun aRow(vararg chips: TextView): View {
        val row = LinearLayout(ctx)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        for (c in chips) row.addView(c, lp())
        val sv = HorizontalScrollView(ctx)
        sv.isHorizontalScrollBarEnabled = false
        sv.addView(row, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return sv
    }

    private fun quick(label: String, minutes: Int, accent: Boolean): TextView = chip(label, accent) {
        val at = System.currentTimeMillis() + minutes * 60_000L
        Alarms.add(ctx, at, label, false)
        alarmNote = "Alarm $label → ${alarmFmt.format(Date(at))}"
        renderAlarm()
    }

    private fun notifOk(): Boolean {
        if (android.os.Build.VERSION.SDK_INT < 33) return true
        return ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    private fun renderAlarm() {
        alarmBox.removeAllViews()
        alarmBox.addView(aRow(chip("← Jam", true) { closeAlarm() }))
        alarmBox.addView(aText("⏰ Alarm", 15f, p.display, true))
        if (!notifOk()) {
            alarmBox.addView(aText("⚠ Izin notifikasi belum diberikan, alarm tidak akan terlihat/terdengar. Beri izin di aplikasi utama.", 11f, p.display))
        }
        if (alarmNote.isNotEmpty()) alarmBox.addView(aText(alarmNote, 11f, p.displaySub))

        alarmBox.addView(aText("Dari sekarang:", 11f, p.displaySub))
        alarmBox.addView(
            aRow(
                quick("+15 mnt", 15, false),
                quick("+30 mnt", 30, false),
                quick("+1 jam", 60, false),
                quick("+5 jam", 300, true),
                quick("+8 jam", 480, false)
            )
        )

        alarmBox.addView(aText("Atur jam:", 11f, p.displaySub))
        alarmBox.addView(aText(two(setH) + ":" + two(setM) + if (setDaily) "  · harian" else "", 22f, p.display, true))
        alarmBox.addView(
            aRow(
                chip("Jam −", false) {
                    setH = (setH + 23) % 24
                    renderAlarm()
                },
                chip("Jam +", false) {
                    setH = (setH + 1) % 24
                    renderAlarm()
                },
                chip("Mnt −5", false) {
                    setM = (setM + 55) % 60
                    renderAlarm()
                },
                chip("Mnt +5", false) {
                    setM = (setM + 5) % 60
                    renderAlarm()
                },
                chip(if (setDaily) "Harian: Ya" else "Harian: Tdk", setDaily) {
                    setDaily = !setDaily
                    renderAlarm()
                },
                chip("Set alarm", true) {
                    val at = Alarms.nextTimeOfDay(setH, setM)
                    Alarms.add(ctx, at, two(setH) + ":" + two(setM), setDaily)
                    alarmNote = "Alarm dipasang → ${alarmFmt.format(Date(at))}"
                    renderAlarm()
                }
            )
        )

        val l = Alarms.list(ctx).sortedBy { it.at }
        alarmBox.addView(aText(if (l.isEmpty()) "Belum ada alarm." else "Daftar alarm:", 11f, p.displaySub))
        for (a in l) {
            val whenText = if (a.daily) "Harian " + two(Calendar.getInstance().also { it.timeInMillis = a.at }.get(Calendar.HOUR_OF_DAY)) + ":" +
                two(Calendar.getInstance().also { it.timeInMillis = a.at }.get(Calendar.MINUTE))
            else alarmFmt.format(Date(a.at))
            alarmBox.addView(
                aText(
                    whenText + (if (a.label.isNotEmpty() && a.label != whenText) " · ${a.label}" else "") + if (a.on) "" else " (mati)",
                    13f, if (a.on) p.display else p.displaySub, a.on
                )
            )
            alarmBox.addView(
                aRow(
                    chip(if (a.on) "Matikan" else "Hidupkan", false) {
                        Alarms.setOn(ctx, a.id, !a.on)
                        renderAlarm()
                    },
                    chip("Hapus", false) {
                        Alarms.remove(ctx, a.id)
                        renderAlarm()
                    }
                )
            )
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
        presets.addView(chip("⏰ Alarm", false) { openAlarm() }, lp())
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
        clockParts.add(center)

        noteView.gravity = Gravity.CENTER
        noteView.setTextColor(p.displaySub)
        noteView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
        noteView.maxLines = 1
        updateNote()
        root.addView(noteView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        clockParts.add(noteView)

        val ps = scroller(presets)
        val ts = scroller(toggles)
        root.addView(ps, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(36)))
        root.addView(ts, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(36)))
        clockParts.add(ps)
        clockParts.add(ts)

        alarmBox.orientation = LinearLayout.VERTICAL
        alarmBox.setPadding(dp(4), dp(4), dp(4), dp(4))
        alarmScroll.addView(alarmBox, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        alarmScroll.visibility = View.GONE
        root.addView(alarmScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        return root
    }
}
