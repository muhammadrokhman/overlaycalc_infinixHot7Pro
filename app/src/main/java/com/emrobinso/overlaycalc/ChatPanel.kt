package com.emrobinso.overlaycalc

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Tab Chat (mode rahasia): satu percakapan per perangkat, lewat Sinkron (HP) atau Server (browser). */
class ChatPanel(
    private val ctx: Context,
    private val p: Palette,
    private val setWindowFocusable: (Boolean) -> Unit
) {
    /** Dipanggil saat jumlah pesan belum dibaca mungkin berubah. */
    var onUnread: (() -> Unit)? = null

    private val store = Chat.store(ctx)
    private val handler = Handler(Looper.getMainLooper())
    private val density = ctx.resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * density).toInt()
    private val timeFmt = SimpleDateFormat("dd MMM HH:mm", Locale.getDefault())

    private var disposed = false
    private var shown = false
    private var open: String? = null
    private var confirmDelete = false
    private var inputActive = false
    private var lastDrawn = ""

    private val worker = Executors.newSingleThreadExecutor()
    private val syncing = AtomicBoolean(false)
    private val reachable = ConcurrentHashMap<String, Boolean>()
    private var discovery: SyncDiscovery? = null

    private val head = LinearLayout(ctx)
    private val title = TextView(ctx)
    private val info = TextView(ctx)
    private val box = LinearLayout(ctx)
    private val scroll = ScrollView(ctx)
    private val inputRow = LinearLayout(ctx)
    private val input = EditText(ctx)

    val view: View = build()

    private val tick = object : Runnable {
        override fun run() {
            if (disposed) return
            sync()
            if (shown) renderInfo()
            handler.postDelayed(this, if (shown) 3000L else 10000L)
        }
    }

    init {
        store.onChange = { handler.post { if (!disposed) changed() } }
        handler.post(tick)
    }

    // ---------- siklus hidup ----------

    fun onShow() {
        shown = true
        startDiscovery()
        handler.removeCallbacks(tick)
        handler.post(tick)
        changed()
    }

    fun onHide() {
        shown = false
        endInput()
        stopDiscovery()
    }

    fun endInput() {
        if (!inputActive) return
        inputActive = false
        try {
            val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.hideSoftInputFromWindow(input.windowToken, 0)
        } catch (e: Exception) {
        }
        input.clearFocus()
        setWindowFocusable(false)
    }

    private fun beginInput() {
        if (inputActive) return
        inputActive = true
        setWindowFocusable(true)
        handler.postDelayed({
            if (inputActive && !disposed) {
                input.requestFocus()
                val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
            }
        }, 150)
    }

    fun handleBack(): Boolean {
        if (inputActive) {
            endInput()
            return true
        }
        if (open != null) {
            openConvo(null)
            return true
        }
        return false
    }

    fun dispose() {
        disposed = true
        handler.removeCallbacksAndMessages(null)
        store.onChange = null
        stopDiscovery()
        endInput()
        worker.shutdownNow()
    }

    // ---------- jaringan ----------

    private fun startDiscovery() {
        if (discovery != null) return
        val d = SyncDiscovery(ctx) { handler.post { if (!disposed) learnAddresses() } }
        discovery = d
        d.start()
    }

    private fun stopDiscovery() {
        val d = discovery ?: return
        discovery = null
        try {
            d.stop()
        } catch (e: Exception) {
        }
    }

    private fun learnAddresses() {
        val found = discovery?.snapshot() ?: return
        for ((sid, name) in SyncClient.peers(ctx)) {
            val f = found.firstOrNull { sid.replace("-", "").startsWith(it.sid8) } ?: continue
            store.touchConvo("hp:$sid", name, f.host, f.port)
        }
    }

    /** Hubungi HP yang pernah menyetujui HP ini dan alamatnya diketahui. */
    private fun sync() {
        if (!syncing.compareAndSet(false, true)) return
        try {
            worker.execute {
                try {
                    val known = store.convos().associateBy { it.key }
                    for ((sid, _) in SyncClient.peers(ctx)) {
                        val c = known["hp:$sid"] ?: continue
                        if (c.host.isEmpty()) continue
                        reachable[c.key] = try {
                            Chat.exchange(ctx, sid, c.host, c.port)
                            true
                        } catch (e: Exception) {
                            false
                        }
                    }
                } finally {
                    syncing.set(false)
                }
            }
        } catch (e: Exception) {
            syncing.set(false)
        }
    }

    // ---------- tampilan ----------

    private fun round(color: Int, radius: Float): GradientDrawable {
        val g = GradientDrawable()
        g.setColor(color)
        g.cornerRadius = radius
        return g
    }

    private fun text(t: String, size: Float, color: Int, bold: Boolean = false): TextView {
        val tv = TextView(ctx)
        tv.text = t
        tv.setTextColor(color)
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        if (bold) tv.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        return tv
    }

    private fun chip(label: String, accent: Boolean, onClick: () -> Unit): TextView {
        val tv = text(label, 12f, if (accent) p.opFg else p.funcFg, true)
        tv.gravity = Gravity.CENTER
        tv.setPadding(dp(10), 0, dp(10), 0)
        tv.background = round(if (accent) p.opBg else p.funcBg, dp(10).toFloat())
        tv.isClickable = true
        tv.setOnClickListener { onClick() }
        return tv
    }

    private fun chipLp(): LinearLayout.LayoutParams {
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(30))
        lp.setMargins(dp(2), dp(2), dp(2), dp(2))
        return lp
    }

    private fun openConvo(key: String?) {
        endInput()
        open = key
        confirmDelete = false
        input.setText("")
        lastDrawn = ""
        changed()
    }

    private fun changed() {
        val key = open
        if (shown && key != null) store.markRead(key)
        if (shown) render()
        onUnread?.invoke()
    }

    /** Semua perangkat yang bisa diajak chat: tepercaya (dua arah) dan yang sudah punya percakapan. */
    private fun entries(): List<ChatStore.Convo> {
        val map = LinkedHashMap<String, ChatStore.Convo>()
        for (c in store.convos()) map[c.key] = c
        fun add(id: String, name: String) {
            val k = "hp:$id"
            if (k !in map) map[k] = ChatStore.Convo(k, name, "", 0, 0)
        }
        for (t in SyncServer.trusted(ctx)) add(t.id, t.name)
        for ((sid, name) in SyncClient.peers(ctx)) add(sid, name)
        return map.values.sortedByDescending { it.unread }
    }

    private fun statusOf(key: String): String = when {
        key.startsWith("web:") ->
            if (ShareServer.running) "Browser: aktif selama halaman /chat terbuka"
            else "Server mati. Pesan menunggu."
        reachable[key] == true -> "Tersambung"
        SyncServer.running -> "Menunggu HP itu menjemput pesan"
        else -> "HP itu belum terjangkau. Nyalakan Sinkron di salah satu HP."
    }

    private fun renderInfo() {
        val key = open
        info.text = if (key != null) {
            statusOf(key) + " · riwayat tidak dienkripsi"
        } else if (!SyncServer.running && !ShareServer.running) {
            "Chat dengan browser perlu Server hidup; dengan HP lain perlu Sinkron hidup."
        } else {
            "Ketuk perangkat untuk membuka percakapan."
        }
    }

    private fun render() {
        val key = open
        head.removeAllViews()
        renderInfo()
        if (key == null) {
            inputRow.visibility = View.GONE
            title.text = "💬 Chat"
            head.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            box.removeAllViews()
            val list = entries()
            if (list.isEmpty()) {
                box.addView(text("Belum ada perangkat. Pasangkan HP lewat tab Sinkron, atau buka alamat Server + /chat di browser.", 12f, p.displaySub))
            }
            for (c in list) {
                val mark = if (c.unread > 0) "  • ${c.unread} baru" else ""
                val icon = if (c.key.startsWith("web:")) "🌐" else "📱"
                val row = text("$icon ${c.name}$mark", 13f, p.funcFg, true)
                row.setPadding(dp(10), dp(10), dp(10), dp(10))
                row.background = round(p.funcBg, dp(12).toFloat())
                row.isClickable = true
                row.setOnClickListener {
                    store.touchConvo(c.key, c.name)
                    openConvo(c.key)
                }
                val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                lp.setMargins(0, dp(3), 0, dp(3))
                box.addView(row, lp)
            }
            lastDrawn = ""
            return
        }
        inputRow.visibility = View.VISIBLE
        title.text = store.convo(key)?.name ?: "Chat"
        head.addView(chip("‹", false) { openConvo(null) }, chipLp())
        head.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(chip(if (confirmDelete) "Ketuk lagi: hapus" else "Hapus", confirmDelete) {
            if (confirmDelete) {
                store.delete(key)
                openConvo(null)
            } else {
                confirmDelete = true
                render()
            }
        }, chipLp())
        drawMessages(key)
    }

    private fun drawMessages(key: String) {
        val list = store.messages(key)
        val sig = list.joinToString(",") { it.id.take(8) + if (it.sent) "1" else "0" }
        if (sig.isNotEmpty() && sig == lastDrawn) return
        lastDrawn = sig
        box.removeAllViews()
        if (list.isEmpty()) box.addView(text("Belum ada pesan.", 12f, p.displaySub))
        for (m in list.takeLast(100)) {
            val state = if (!m.mine) "" else if (m.sent) " · terkirim" else " · menunggu"
            val b = text(m.text + "\n" + timeFmt.format(Date(m.time)) + state, 13f, if (m.mine) p.opFg else p.digitFg)
            b.setPadding(dp(10), dp(6), dp(10), dp(6))
            b.background = round(if (m.mine) p.opBg else p.digitBg, dp(10).toFloat())
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.gravity = if (m.mine) Gravity.END else Gravity.START
            lp.setMargins(if (m.mine) dp(32) else 0, dp(2), if (m.mine) 0 else dp(32), dp(2))
            box.addView(b, lp)
        }
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun submit() {
        val key = open ?: return
        if (store.send(key, input.text.toString()) != null) {
            input.setText("")
            sync()
        }
    }

    private fun build(): View {
        val root = LinearLayout(ctx)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(4), 0, dp(4), 0)

        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL
        title.setTextColor(p.display)
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        title.maxLines = 1
        title.setPadding(dp(4), 0, dp(4), 0)
        root.addView(head)

        info.setTextColor(p.displaySub)
        info.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
        root.addView(info)

        box.orientation = LinearLayout.VERTICAL
        scroll.addView(box, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        inputRow.orientation = LinearLayout.HORIZONTAL
        inputRow.gravity = Gravity.CENTER_VERTICAL
        inputRow.visibility = View.GONE
        input.setTextColor(p.digitFg)
        input.setHintTextColor(p.displaySub)
        input.hint = "Tulis pesan…"
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        input.imeOptions = EditorInfo.IME_ACTION_SEND
        input.filters = arrayOf(InputFilter.LengthFilter(ChatStore.MAX_LEN))
        input.setPadding(dp(10), 0, dp(10), 0)
        input.background = round(p.digitBg, dp(10).toFloat())
        input.setOnTouchListener { _, e ->
            if (e.action == MotionEvent.ACTION_DOWN) beginInput()
            false
        }
        input.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                submit()
                true
            } else {
                false
            }
        }
        inputRow.addView(input, LinearLayout.LayoutParams(0, dp(36), 1f))
        inputRow.addView(chip("Kirim", true) { submit() }, chipLp())
        root.addView(inputRow)

        return root
    }
}
