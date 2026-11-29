package com.emrobinso.overlaycalc

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView

/** Mode Volume: atur volume per jenis suara dengan slider dan pintasan persen. */
class VolumePanel(
    private val ctx: Context,
    private val p: Palette
) : Panel {
    private val density = ctx.resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * density).toInt()
    private val handler = Handler(Looper.getMainLooper())
    private val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val names = arrayOf("Media", "Dering", "Alarm", "Notifikasi", "Panggilan")
    private val streams = intArrayOf(
        AudioManager.STREAM_MUSIC,
        AudioManager.STREAM_RING,
        AudioManager.STREAM_ALARM,
        AudioManager.STREAM_NOTIFICATION,
        AudioManager.STREAM_VOICE_CALL
    )
    private var sel = 0
    private var dragging = false
    private var running = false

    private val bigView = TextView(ctx)
    private val subView = TextView(ctx)
    private val seek = SeekBar(ctx)
    private val streamRow = LinearLayout(ctx)
    private val noteView = TextView(ctx)

    private val loop = object : Runnable {
        override fun run() {
            if (!running) return
            if (!dragging) sync()
            handler.postDelayed(this, 500)
        }
    }

    override val view: View = build()

    init {
        renderStreams()
        sync()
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

    private fun stream(): Int = streams[sel]
    private fun maxV(): Int = maxOf(1, am.getStreamMaxVolume(stream()))
    private fun curV(): Int = am.getStreamVolume(stream())
    private fun pctOf(level: Int): Int = Math.round(level * 100f / maxV())

    private fun sync() {
        val cur = curV()
        val pct = pctOf(cur)
        bigView.text = "$pct%"
        subView.text = "${names[sel]} · tingkat $cur dari ${maxV()}"
        seek.progress = pct
    }

    private fun setPercent(pct: Int) {
        val m = maxV()
        var level = Math.round(pct.coerceIn(0, 100) * m / 100f)
        level = level.coerceIn(0, m)
        try {
            am.setStreamVolume(stream(), level, 0)
            noteView.text = if (pct in 1..99 && pctOf(level) != pct) "Dibulatkan ke langkah terdekat (${pctOf(level)}%)" else ""
        } catch (e: SecurityException) {
            noteView.text = "Tidak diizinkan (mode Jangan Ganggu aktif?)"
        } catch (e: Exception) {
            noteView.text = "Gagal mengatur volume"
        }
        sync()
    }

    private fun step(dir: Int) {
        val m = maxV()
        val level = (curV() + dir).coerceIn(0, m)
        try {
            am.setStreamVolume(stream(), level, 0)
        } catch (e: Exception) {
            noteView.text = "Gagal mengatur volume"
        }
        sync()
    }

    // ---------- UI ----------

    private fun round(color: Int, radius: Float): GradientDrawable {
        val g = GradientDrawable()
        g.setColor(color)
        g.cornerRadius = radius
        return g
    }

    private fun chip(label: String, accent: Boolean, onClick: () -> Unit): TextView {
        val tv = TextView(ctx)
        tv.text = label
        tv.gravity = Gravity.CENTER
        tv.setTextColor(if (accent) p.opFg else p.funcFg)
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        tv.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        tv.maxLines = 1
        tv.setPadding(dp(10), 0, dp(10), 0)
        tv.background = round(if (accent) p.opBg else p.funcBg, dp(10).toFloat())
        tv.isClickable = true
        tv.setOnClickListener { onClick() }
        return tv
    }

    private fun lp(): LinearLayout.LayoutParams {
        val l = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32))
        l.setMargins(dp(2), dp(2), dp(2), dp(2))
        return l
    }

    private fun renderStreams() {
        streamRow.removeAllViews()
        for (i in names.indices) {
            streamRow.addView(chip(names[i], i == sel) {
                sel = i
                noteView.text = ""
                renderStreams()
                sync()
            }, lp())
        }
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

        root.addView(scroller(streamRow), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(38)))

        bigView.gravity = Gravity.CENTER
        bigView.setTextColor(p.display)
        bigView.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        bigView.maxLines = 1
        bigView.setAutoSizeTextTypeUniformWithConfiguration(16, 64, 1, TypedValue.COMPLEX_UNIT_SP)
        root.addView(bigView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 2f))

        subView.gravity = Gravity.CENTER
        subView.setTextColor(p.displaySub)
        subView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        root.addView(subView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val sliderRow = LinearLayout(ctx)
        sliderRow.orientation = LinearLayout.HORIZONTAL
        sliderRow.gravity = Gravity.CENTER_VERTICAL
        sliderRow.addView(chip("−", false) { step(-1) }, lp())
        seek.max = 100
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) setPercent(progress)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                dragging = true
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                dragging = false
            }
        })
        sliderRow.addView(seek, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        sliderRow.addView(chip("+", false) { step(1) }, lp())
        root.addView(sliderRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)))

        noteView.gravity = Gravity.CENTER
        noteView.setTextColor(p.displaySub)
        noteView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
        noteView.maxLines = 2
        root.addView(noteView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val quick = LinearLayout(ctx)
        val marks = intArrayOf(0, 10, 20, 30, 40, 50, 60, 70, 80, 90, 100)
        for (m in marks) {
            quick.addView(chip(if (m == 0) "Senyap" else "$m%", m in 10..40) { setPercent(m) }, lp())
        }
        root.addView(scroller(quick), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40)))
        return root
    }
}
