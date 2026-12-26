package com.emrobinso.overlaycalc

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.provider.Settings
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
    private val chips = ChipBar(ctx, 4, true)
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
    private val autostartHint =
        "Infinix Hot 7 Pro (XOS): buka Pengaturan → Aplikasi (atau Manajemen aplikasi) → " +
            "Overlay Calc → aktifkan 'Mulai otomatis' / 'Autostart'. Lalu di Baterai pilih 'Tanpa batasan'. " +
            "Nama menu bisa sedikit berbeda, cari kata 'Autostart' atau 'Mulai otomatis'."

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
        val bar = ChipBar(ctx)
        for (c in chips) bar.addView(c, lp())
        return bar
    }

    private fun quick(label: String, minutes: Int, accent: Boolean): TextView = chip(label, accent) {
        val at = System.currentTimeMillis() + minutes * 60_000L
        alarmNote = addAlarm(at, label, false, "Alarm $label")
        renderAlarm()
    }

    /** Pasang alarm dan kembalikan pesan yang jelas, termasuk bila penjadwalan gagal. */
    private fun addAlarm(at: Long, label: String, daily: Boolean, ok: String): String {
        Alarms.add(ctx, at, label, daily)
        val err = Alarms.lastError
        return if (err == null) {
            "$ok → ${alarmFmt.format(Date(at))}"
        } else {
            "⚠ Alarm disimpan tetapi GAGAL dijadwalkan ($err). Cek izin di bawah."
        }
    }

    private fun openSettings(action: String) {
        try {
            val i = Intent(action)
                .setData(Uri.parse("package:${ctx.packageName}"))
                .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(i)
            alarmNote = "Pengaturan dibuka. Kembali ke app setelah mengubah izin."
        } catch (e: Exception) {
            alarmNote = "HP ini tidak bisa membuka menu tersebut. Buka Pengaturan secara manual."
        }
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

        // Status izin: notifikasi (Android 13+), alarm tepat (Android 12+), baterai
        alarmBox.addView(aText("Status izin:", 11f, p.displaySub))
        alarmBox.addView(aText(
            (if (notifOk()) "✔ Notifikasi: diizinkan" else "⚠ Notifikasi: BELUM diizinkan, alarm tidak akan terlihat/terdengar") +
                "\n" + (if (Alarms.exactOk(ctx)) "✔ Alarm tepat: diizinkan" else "⚠ Alarm tepat: BELUM diizinkan, alarm tidak bisa dijadwalkan") +
                "\n" + (if (Alarms.batteryOk(ctx)) "✔ Baterai: tanpa batasan" else "⚠ Baterai: dibatasi, alarm bisa ditunda saat layar mati"),
            11f, p.display
        ))
        val izinChips = ArrayList<TextView>()
        izinChips.add(chip("Notifikasi", !notifOk()) { openSettings(Settings.ACTION_APP_NOTIFICATION_SETTINGS) })
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            izinChips.add(chip("Alarm tepat", !Alarms.exactOk(ctx)) { openSettings(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM) })
        }
        izinChips.add(chip("Baterai", !Alarms.batteryOk(ctx)) { openSettings(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS) })
        izinChips.add(chip("Petunjuk autostart", false) {
            alarmNote = autostartHint
            renderAlarm()
        })
        alarmBox.addView(aRow(*izinChips.toTypedArray()))

        alarmBox.addView(aRow(chip("⏱ Tes alarm 10 detik", true) {
            val err = Alarms.testRing(ctx)
            alarmNote = if (err == null) {
                "Tes alarm berbunyi dalam 10 detik. Alarm yang tersimpan tidak berubah."
            } else {
                "⚠ $err"
            }
            renderAlarm()
        }))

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
                    alarmNote = addAlarm(at, two(setH) + ":" + two(setM), setDaily, "Alarm dipasang")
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
        chips.removeAllViews()
        chips.addView(chip("⏰ Alarm", false) { openAlarm() }, lp())
        chips.addView(chip(if (on) "⏸ Nonaktifkan" else "▶ Aktifkan", on) { toggleOn() }, lp())
        chips.addView(chip("FPS: $fps", false) { cycleFps() }, lp())
        if (!on) chips.addView(chip("↻", false) { refreshOnce() }, lp())
        chips.addView(chip("Salin", false) { copyNow() }, lp())
        chips.addView(chip("Penuh", flags == ALL) { setFlags(ALL, true) }, lp())
        chips.addView(chip("Tanpa jam", false) { setFlags((flags or M or S or MS) and H.inv()) }, lp())
        chips.addView(chip("Tanpa jam & menit", false) { setFlags((flags or S or MS) and (H or M).inv()) }, lp())
        chips.addView(chip("Tanpa ms", false) { setFlags((flags or H or M or S) and MS.inv()) }, lp())
        chips.addView(chip("Jam:Menit", false) { setFlags((flags or H or M) and (S or MS).inv()) }, lp())
        chips.addView(chip("Waktu saja", false) { setFlags(flags and (DAY_NAME or DAY or MONTH or YEAR).inv()) }, lp())

        chips.addView(chip("Jam", has(H)) { toggle(H) }, lp())
        chips.addView(chip("Menit", has(M)) { toggle(M) }, lp())
        chips.addView(chip("Detik", has(S)) { toggle(S) }, lp())
        chips.addView(chip("ms", has(MS)) { toggle(MS) }, lp())
        chips.addView(chip(if (is24) "24 jam" else "12 jam", false) { setFlags(flags, !is24) }, lp())
        chips.addView(chip("Hari", has(DAY_NAME)) { toggle(DAY_NAME) }, lp())
        chips.addView(chip("Tgl", has(DAY)) { toggle(DAY) }, lp())
        chips.addView(chip("Bulan", has(MONTH)) { toggle(MONTH) }, lp())
        chips.addView(chip("Tahun", has(YEAR)) { toggle(YEAR) }, lp())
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

        root.addView(chips, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        clockParts.add(chips)

        alarmBox.orientation = LinearLayout.VERTICAL
        alarmBox.setPadding(dp(4), dp(4), dp(4), dp(4))
        alarmScroll.addView(alarmBox, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        alarmScroll.visibility = View.GONE
        root.addView(alarmScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        return root
    }
}
