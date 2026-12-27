package com.emrobinso.overlaycalc

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Tab claudeculator: pantau perkiraan token chat Claude. */
class ClaudePanel(
    private val ctx: Context,
    private val p: Palette,
    private val setWindowFocusable: (Boolean) -> Unit
) : Panel {

    private val handler = Handler(Looper.getMainLooper())
    private val store = ClaudeStore(File(ctx.filesDir, "claudeculator.jsonl"))
    private var records = store.load()
    private var showHistory = false
    private var page = 1
    private var focused = false
    private var alarmNote = ""
    private var clipText: String? = null

    private val content = LinearLayout(ctx)
    private val scroll = ScrollView(ctx)

    // tampilan utama
    private val card = TextView(ctx)
    private val barFill = View(ctx)
    private val barRest = View(ctx)
    private val barText = TextView(ctx)
    private val countdown = TextView(ctx)
    private val endBtn = TextView(ctx)
    private val plusBtn = TextView(ctx)
    private val cancelBtn = TextView(ctx)
    private val alarmInfo = TextView(ctx)
    private val pasteBtn = TextView(ctx)
    private val pasteNote = TextView(ctx)

    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener { scan() }
    private val tick = object : Runnable {
        override fun run() {
            updateCountdown()
            handler.postDelayed(this, 1000)
        }
    }
    private val grabFocus = Runnable { focus() }

    private val root = object : FrameLayout(ctx) {
        override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_DOWN) focus()
            return false
        }

        // Android 10+ hanya mengizinkan baca clipboard saat jendela punya fokus
        override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
            super.onWindowFocusChanged(hasWindowFocus)
            if (hasWindowFocus) scan()
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            clipboard().addPrimaryClipChangedListener(clipListener)
            handler.post(tick)
            handler.postDelayed(grabFocus, 150)
        }

        override fun onDetachedFromWindow() {
            stop()
            focused = false
            super.onDetachedFromWindow()
        }
    }

    override val view: View get() = root

    init {
        content.orientation = LinearLayout.VERTICAL
        scroll.addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        render()
    }

    private fun dp(v: Int): Int = (v * ctx.resources.displayMetrics.density).toInt()

    private fun clipboard(): ClipboardManager =
        ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    // ---------- siklus hidup ----------

    override fun handleBack(): Boolean {
        if (!showHistory) return false
        showHistory = false
        render()
        return true
    }

    override fun endInput() {
        handler.removeCallbacks(grabFocus)
        if (!focused) return
        focused = false
        setWindowFocusable(false)
    }

    override fun dispose() {
        stop()
    }

    private fun stop() {
        handler.removeCallbacksAndMessages(null)
        clipboard().removePrimaryClipChangedListener(clipListener)
    }

    private fun focus() {
        if (!focused) {
            focused = true
            setWindowFocusable(true)
        }
        if (root.hasWindowFocus()) scan()
    }

    // ---------- clipboard ----------

    /** Baca clipboard, simpan otomatis jika valid dan baru. */
    private fun scan() {
        if (!root.hasWindowFocus()) return
        clipText = try {
            clipboard().primaryClip
                ?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)?.coerceToText(ctx)?.toString()
        } catch (e: Exception) {
            null
        }
        if (!save()) updatePaste()
    }

    private fun save(): Boolean {
        val r = ClaudeData.parse(clipText ?: return false) ?: return false
        val added = try {
            store.add(r)
        } catch (e: Exception) {
            false
        }
        if (!added) return false
        records = store.load()
        page = 1
        render()
        return true
    }

    private fun updatePaste() {
        val state = ClaudeData.state(clipText, records)
        val ready = state == PasteState.READY
        pasteBtn.isEnabled = ready
        pasteBtn.alpha = if (ready) 1f else 0.4f
        pasteNote.text = when (state) {
            PasteState.EMPTY -> "Clipboard kosong"
            PasteState.INVALID -> "Format tidak valid"
            PasteState.DUPLICATE -> "Data sudah ada"
            PasteState.READY -> ""
        }
    }

    // ---------- UI ----------

    private fun round(color: Int, radius: Float): GradientDrawable {
        val g = GradientDrawable()
        g.setColor(color)
        g.cornerRadius = radius
        return g
    }

    private fun text(t: String, size: Float, color: Int, bold: Boolean = false): TextView {
        val tv = TextView(ctx)
        style(tv, size, color, bold)
        tv.text = t
        return tv
    }

    private fun style(tv: TextView, size: Float, color: Int, bold: Boolean = false) {
        tv.setTextColor(color)
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        if (bold) tv.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        tv.gravity = Gravity.CENTER
    }

    private fun chip(tv: TextView, label: String, accent: Boolean, onClick: () -> Unit): TextView {
        style(tv, 12f, if (accent) p.opFg else p.funcFg, true)
        tv.text = label
        tv.setPadding(dp(10), 0, dp(10), 0)
        tv.background = round(if (accent) p.opBg else p.funcBg, dp(10).toFloat())
        tv.setOnClickListener { onClick() }
        return tv
    }

    private fun add(v: View, height: Int = ViewGroup.LayoutParams.WRAP_CONTENT) {
        (v.parent as? ViewGroup)?.removeView(v)
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height)
        lp.setMargins(dp(2), dp(3), dp(2), dp(3))
        content.addView(v, lp)
    }

    private fun render() {
        content.removeAllViews()
        if (showHistory) renderHistory() else renderMain()
        scroll.scrollTo(0, 0)
    }

    private fun renderMain() {
        val last = ClaudeData.latest(records)
        val (bg, fg, title) = when (last?.saran) {
            "lanjut" -> Triple(0xFF2E7D32.toInt(), 0xFFFFFFFF.toInt(), "Lanjut")
            "siapkan_chat_baru" -> Triple(0xFFF9A825.toInt(), 0xFF000000.toInt(), "Siapkan chat baru")
            "chat_baru" -> Triple(0xFFC62828.toInt(), 0xFFFFFFFF.toInt(), "Buat chat baru")
            else -> Triple(p.funcBg, p.funcFg, "Belum ada data")
        }
        style(card, 16f, fg, true)
        card.text = if (last == null) title else "$title\n${last.idChat} · giliran ${last.giliran}"
        card.background = round(bg, dp(12).toFloat())
        card.setPadding(dp(8), dp(10), dp(8), dp(10))
        add(card)

        val used = last?.tokenChat ?: 0L
        val frac = (used.toFloat() / ClaudeData.TOKEN_LIMIT).coerceIn(0f, 1f)
        val bar = LinearLayout(ctx)
        bar.background = round(p.funcBg, dp(5).toFloat())
        barFill.background = round(if (last == null) p.opBg else bg, dp(5).toFloat())
        (barFill.parent as? ViewGroup)?.removeView(barFill)
        (barRest.parent as? ViewGroup)?.removeView(barRest)
        bar.addView(barFill, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, frac))
        bar.addView(barRest, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f - frac))
        add(bar, dp(10))

        style(barText, 12f, p.display)
        barText.text = "Token chat: $used / ${ClaudeData.TOKEN_LIMIT}"
        add(barText)

        style(countdown, 13f, p.display, true)
        add(countdown)
        renderAlarm()

        add(chip(pasteBtn, "Paste", true) { scan() }, dp(34))
        style(pasteNote, 11f, p.displaySub)
        add(pasteNote)
        updatePaste()

        add(chip(TextView(ctx), "Lihat history", false) {
            showHistory = true
            page = 1
            render()
        }, dp(34))
    }

    private fun updateCountdown() {
        if (showHistory) return
        val s = ClaudeData.sessions(records).lastOrNull()
        val left = if (s == null) 0L else s.end - System.currentTimeMillis()
        countdown.text = when {
            s == null -> "Sesi 5 jam (perkiraan): -"
            left <= 0 -> "Sesi 5 jam (perkiraan): sudah berakhir"
            else -> {
                val sec = left / 1000
                String.format(
                    Locale.US, "Sisa sesi (perkiraan): %d:%02d:%02d",
                    sec / 3600, sec / 60 % 60, sec % 60
                )
            }
        }
        updateAlarm(s, left)
    }

    // ---------- alarm akhir sesi ----------

    private fun sessionAlarm(): Alarms.Alarm? {
        val id = Prefs.sp(ctx).getInt(K_ALARM, -1)
        return Alarms.list(ctx).firstOrNull { it.id == id && it.label == ALARM_LABEL }
    }

    private fun setSessionAlarm(at: Long, followSession: Boolean): Alarms.Alarm {
        sessionAlarm()?.let { Alarms.remove(ctx, it.id) }
        val a = Alarms.add(ctx, at, ALARM_LABEL, false)
        Prefs.sp(ctx).edit().putInt(K_ALARM, a.id).putBoolean(K_FOLLOW, followSession).apply()
        return a
    }

    private fun schedule(at: Long, followSession: Boolean) {
        setSessionAlarm(at, followSession)
        alarmNote = alarmProblem()
        render()
    }

    /** Sama seperti tab Jam: dipasang dari jam HP, tidak bergantung pada "waktu" di JSON. */
    private fun renderAlarm() {
        val row = LinearLayout(ctx)
        chip(plusBtn, "⏰ +5 jam", true) { schedule(System.currentTimeMillis() + ClaudeData.SESSION_MS, false) }
        chip(endBtn, "⏰ Akhir sesi", false) {
            val s = ClaudeData.sessions(records).lastOrNull()
            if (s != null && s.end > System.currentTimeMillis()) schedule(s.end, true)
        }
        for (b in listOf(plusBtn, endBtn)) {
            (b.parent as? ViewGroup)?.removeView(b)
            val lp = LinearLayout.LayoutParams(0, dp(32), 1f)
            lp.setMargins(dp(2), 0, dp(2), 0)
            row.addView(b, lp)
        }
        add(row)

        style(alarmInfo, 12f, p.display, true)
        add(alarmInfo)
        add(chip(cancelBtn, "Batalkan alarm", false) {
            sessionAlarm()?.let { Alarms.remove(ctx, it.id) }
            alarmNote = ""
            render()
        }, dp(30))
        add(chip(TextView(ctx), "⏱ Tes alarm 10 detik", false) {
            alarmNote = Alarms.testRing(ctx) ?: alarmProblem().ifEmpty { "Tes alarm berbunyi dalam 10 detik." }
            render()
        }, dp(30))

        val warn = ArrayList<String>()
        if (!Alarms.exactOk(ctx)) warn.add("alarm tepat belum diizinkan")
        if (!Alarms.batteryOk(ctx)) warn.add("baterai masih dibatasi")
        if (warn.isNotEmpty()) add(text("⚠ ${warn.joinToString(", ")}. Atur di tab Jam → Alarm.", 11f, p.displaySub))
        if (alarmNote.isNotEmpty()) add(text(alarmNote, 11f, p.display))
        updateCountdown()
    }

    /** Pesan bila alarm tidak akan berbunyi; meminta izin notifikasi bila belum ada. */
    private fun alarmProblem(): String {
        val err = Alarms.lastError
        if (err != null) return "⚠ Alarm GAGAL dijadwalkan ($err). Cek tab Jam → Alarm."
        if (Build.VERSION.SDK_INT >= 33 &&
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            try {
                ctx.startActivity(
                    Intent(ctx, PermissionActivity::class.java)
                        .putExtra(PermissionActivity.EXTRA_NOTIF, true)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (e: Exception) {
            }
            return "⚠ Izinkan notifikasi supaya alarm berbunyi."
        }
        return ""
    }

    /** Alarm "akhir sesi" ikut pindah bila akhir sesi berubah. Alarm tidak pernah dihapus otomatis. */
    private fun updateAlarm(s: ClaudeSession?, left: Long) {
        val running = s != null && left > 0
        var a = sessionAlarm()?.takeIf { it.on }
        if (a != null && s != null && running && Prefs.sp(ctx).getBoolean(K_FOLLOW, true) && a.at != s.end) {
            a = setSessionAlarm(s.end, true)
        }
        endBtn.isEnabled = running
        endBtn.alpha = if (running) 1f else 0.4f
        endBtn.text = if (s != null && running) "⏰ Akhir sesi " + SimpleDateFormat("HH:mm", Locale.US).format(Date(s.end)) else "⏰ Akhir sesi"
        alarmInfo.text = if (a != null) "Alarm aktif: " + SimpleDateFormat("EEE HH:mm", Locale.getDefault()).format(Date(a.at)) else "Alarm belum dipasang"
        cancelBtn.visibility = if (a != null) View.VISIBLE else View.GONE
    }

    private companion object {
        const val K_ALARM = "claude_alarm_id"
        const val K_FOLLOW = "claude_alarm_follow"
        const val ALARM_LABEL = "Sesi Claude berakhir"
    }

    private fun renderHistory() {
        add(chip(TextView(ctx), "Kembali", false) {
            showHistory = false
            render()
        }, dp(32))

        if (records.isEmpty()) {
            add(text("History masih kosong", 13f, p.displaySub))
            return
        }

        val day = SimpleDateFormat("dd/MM HH:mm", Locale.US)
        val hour = SimpleDateFormat("HH:mm", Locale.US)
        val data = ClaudeData.page(records, page)
        page = data.page
        val sessions = ClaudeData.sessions(records)
        var shown: ClaudeSession? = null
        for (r in data.records) {
            val s = sessions.first { r in it.records }
            if (s !== shown) {
                shown = s
                val head = "Sesi ${day.format(Date(s.start))} – ${hour.format(Date(s.end))} (perkiraan)"
                add(text(head, 12f, p.display, true))
            }
            val row = text(
                "${hour.format(Date(r.millis))} · ${r.idChat} · giliran ${r.giliran}\n" +
                    "jawaban ${r.tokenJawaban} · chat ${r.tokenChat} · ${r.saran}",
                11f, p.digitFg
            )
            row.gravity = Gravity.START
            row.background = round(p.digitBg, dp(8).toFloat())
            row.setPadding(dp(8), dp(4), dp(8), dp(4))
            add(row)
        }

        val nav = LinearLayout(ctx)
        fun navChip(label: String, target: Int) {
            val c = chip(TextView(ctx), label, false) {
                page = target
                render()
            }
            val enabled = target in 1..data.pageCount
            c.isEnabled = enabled
            c.alpha = if (enabled) 1f else 0.4f
            nav.addView(c, LinearLayout.LayoutParams(0, dp(32), 1f))
        }
        navChip("Sebelumnya", page - 1)
        nav.addView(
            text("$page / ${data.pageCount}", 12f, p.display),
            LinearLayout.LayoutParams(0, dp(32), 0.7f)
        )
        navChip("Berikutnya", page + 1)
        add(nav)
    }
}
