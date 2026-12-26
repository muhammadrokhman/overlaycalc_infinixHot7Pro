package com.emrobinso.overlaycalc

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Wadah mode rahasia dengan bottom tab bar.
 * Tab aktif: ikon + label dengan latar aksen. Tab pasif: hanya ikon, tanpa latar.
 */
class SecretHost(
    private val ctx: Context,
    private val p: Palette,
    setWindowFocusable: (Boolean) -> Unit,
    requestPermission: () -> Unit
) : Panel {
    private class Tab(val icon: String, val label: String, val content: View)

    private val density = ctx.resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * density).toInt()

    init {
        DocsSeed.seed(ctx)
    }

    private val files = FileManagerPanel(ctx, p, setWindowFocusable, requestPermission)
    private val vault = BrankasPanel(ctx, p, setWindowFocusable, requestPermission)
    private val notes = ClipPanel(ctx, p, setWindowFocusable, "catatan", "📝", "Catatan", "catatan")
    private val sync = SyncPanel(ctx, p, setWindowFocusable)
    private val share = SharePanel(ctx, p)
    private val chat = ChatPanel(ctx, p, setWindowFocusable)

    private val tabs = listOf(
        Tab("📁", "File", files.view),
        Tab("🔒", "Brankas", vault.view),
        Tab("📝", "Catatan", notes.view),
        Tab("📡", "Sinkron", sync.view),
        Tab("🌐", "Server", share.view),
        Tab("💬", "Chat", chat.view)
    )
    private var active = 0
    private val history = ArrayList<Int>()

    private val content = FrameLayout(ctx)
    private val bar = LinearLayout(ctx)

    override val view: View = build()

    init {
        renderBar()
        chat.onUnread = { renderBar() }
        // permintaan masuk dari HP lain: pindah ke tab Sinkron supaya dialog persetujuan terlihat
        sync.onAttention = { if (active != 3) select(3) }
        share.onAttention = { if (active != 4) select(4) }
        files.onSyncFolder = { d ->
            sync.offer(d, d.name.ifEmpty { d.absolutePath })
            select(3)
        }
        vault.onSyncFolder = { d, label ->
            sync.offer(d, label)
            select(3)
        }
        files.onShareFolder = { d ->
            share.offer(d, d.name.ifEmpty { d.absolutePath })
            select(4)
        }
        vault.onShareFolder = { d, label ->
            share.offer(d, label)
            select(4)
        }
    }

    // ---------- delegasi ----------

    override fun handleBack(): Boolean {
        val handled = when (active) {
            0 -> files.handleBack()
            1 -> vault.handleBack()
            2 -> notes.handleBack()
            3 -> sync.handleBack()
            4 -> share.handleBack()
            else -> chat.handleBack()
        }
        if (handled) return true
        if (history.isNotEmpty()) {
            val prev = history.removeAt(history.size - 1)
            switchTo(prev)
            return true
        }
        return false
    }

    override fun endInput() {
        files.endInput()
        vault.endInput()
        notes.endInput()
        sync.endInput()
        share.endInput()
        chat.endInput()
    }

    override fun dispose() {
        files.dispose()
        vault.dispose()
        notes.dispose()
        sync.dispose()
        share.dispose()
        chat.dispose()
        ShareServer.stop()
    }

    // ---------- tab ----------

    private fun select(i: Int) {
        if (i == active) return
        history.add(active)
        if (history.size > 10) history.removeAt(0)
        switchTo(i)
    }

    private fun switchTo(i: Int) {
        when (active) {
            0 -> files.onHide()
            1 -> vault.onHide()
            2 -> notes.onHide()
            3 -> sync.onHide()
            4 -> share.onHide()
            else -> chat.onHide()
        }
        tabs[active].content.visibility = View.GONE
        active = i
        tabs[active].content.visibility = View.VISIBLE
        if (active == 1) vault.refresh()
        if (active == 3) sync.onShow()
        if (active == 4) share.onShow()
        if (active == 5) chat.onShow()
        renderBar()
    }

    private fun round(color: Int, radius: Float): GradientDrawable {
        val g = GradientDrawable()
        g.setColor(color)
        g.cornerRadius = radius
        return g
    }

    private fun renderBar() {
        bar.removeAllViews()
        val back = TextView(ctx)
        back.text = "‹"
        back.gravity = Gravity.CENTER
        back.setTextColor(p.barFg)
        back.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
        back.isClickable = true
        back.setOnClickListener {
            endInput()
            handleBack()
        }
        bar.addView(back, LinearLayout.LayoutParams(dp(36), ViewGroup.LayoutParams.MATCH_PARENT))
        for (i in tabs.indices) {
            val t = tabs[i]
            val isActive = i == active

            val cell = LinearLayout(ctx)
            cell.orientation = LinearLayout.HORIZONTAL
            cell.gravity = Gravity.CENTER
            cell.isClickable = true
            cell.setOnClickListener { select(i) }
            if (isActive) cell.background = round(p.opBg, dp(18).toFloat())

            val ic = TextView(ctx)
            // titik = ada pesan chat yang belum dibaca
            ic.text = if (i == 5 && Chat.store(ctx).unreadTotal() > 0) t.icon + "•" else t.icon
            ic.gravity = Gravity.CENTER
            ic.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            ic.setTextColor(if (isActive) p.opFg else p.barFg)
            cell.addView(ic, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

            if (isActive) {
                val lb = TextView(ctx)
                lb.text = t.label
                lb.setTextColor(p.opFg)
                lb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                lb.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
                lb.maxLines = 1
                val llp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                llp.leftMargin = dp(6)
                cell.addView(lb, llp)
            }

            val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, if (isActive) 2.2f else 1f)
            lp.setMargins(dp(2), 0, dp(2), 0)
            bar.addView(cell, lp)
        }

    }

    private fun build(): View {
        val root = LinearLayout(ctx)
        root.orientation = LinearLayout.VERTICAL

        for (i in tabs.indices) {
            val c = tabs[i].content
            c.visibility = if (i == active) View.VISIBLE else View.GONE
            content.addView(c, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        root.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        bar.orientation = LinearLayout.HORIZONTAL
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.setPadding(dp(4), dp(4), dp(4), dp(4))
        bar.background = round(p.barBg, dp(22).toFloat())
        val blp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48))
        blp.topMargin = dp(4)
        root.addView(bar, blp)

        return root
    }
}
