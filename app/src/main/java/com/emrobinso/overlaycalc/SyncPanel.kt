package com.emrobinso.overlaycalc

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Tab Sinkron di mode rahasia.
 * - Sumber: sakelar "Izinkan HP lain" + persetujuan permintaan masuk + daftar perangkat tepercaya.
 * - Penyalin: cari HP sumber (atau ketik IP), lalu jelajahi dan salin lewat [SyncBrowser].
 */
class SyncPanel(
    private val ctx: Context,
    private val p: Palette,
    private val setWindowFocusable: (Boolean) -> Unit
) : SyncServer.Listener {

    var onAttention: (() -> Unit)? = null

    // folder yang menunggu konfirmasi "📡 Bagikan"
    private var candidate: File? = null
    private var candidateLabel = ""

    private val handler = Handler(Looper.getMainLooper())
    private val density = ctx.resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * density).toInt()

    private var disposed = false
    private var shown = false
    private var busy = false
    private val cancel = AtomicBoolean(false)

    // keadaan penjelajah
    private var client: SyncClient? = null

    private var discovery: SyncDiscovery? = null

    // tampilan
    private val summaryView = TextView(ctx)
    private val toolbar = ChipBar(ctx)
    private val barHost = LinearLayout(ctx)
    private val homeBox = LinearLayout(ctx)
    private val homeScroll = ScrollView(ctx)
    private val status = TextView(ctx)
    private val browser = SyncBrowser(ctx, p, setWindowFocusable) { disconnect() }
    private val home = LinearLayout(ctx)
    private var inputView: EditText? = null
    private var inputActive = false

    val view: View = build()

    private val tick = object : Runnable {
        override fun run() {
            if (disposed || !shown) return
            if (!browser.active && SyncServer.running && barHost.visibility != View.VISIBLE) renderHome()
            handler.postDelayed(this, 1000)
        }
    }

    init {
        SyncServer.listener = this
        render()
    }

    // ---------- Listener server ----------

    override fun onChanged() {
        handler.post { if (!disposed) render() }
    }

    override fun onPending() {
        handler.post {
            if (disposed) return@post
            if (browser.active) browser.status("Ada permintaan masuk dari HP lain: ketuk Putus untuk melihatnya")
            onAttention?.invoke()
        }
    }

    // ---------- siklus hidup ----------

    fun onShow() {
        shown = true
        handler.removeCallbacks(tick)
        handler.post(tick)
        render()
    }

    fun onHide() {
        shown = false
        handler.removeCallbacks(tick)
        endInput()
        stopDiscovery()
        browser.onHide()
    }

    /** Diminta dari tab Brankas / File: konfirmasi dulu sebelum folder [dir] dijadikan sumber. */
    fun offer(dir: File, label: String) {
        if (busy || browser.busy) {
            browser.status("Tunggu transfer selesai dulu")
            return
        }
        if (browser.active) disconnect()
        hideBar()
        if (!SyncServer.scopeOf(ctx, dir).valid) {
            setStatus("Folder ini tidak bisa dibagikan")
            return
        }
        candidate = dir
        candidateLabel = label
        render()
        homeScroll.scrollTo(0, 0)
    }

    private fun pushCard(push: SyncServer.NotePush): View {
        val card = LinearLayout(ctx)
        card.orientation = LinearLayout.VERTICAL
        card.setPadding(dp(10), dp(8), dp(10), dp(8))
        card.background = round(p.digitBg, dp(12).toFloat())
        val titles = push.notes.take(3).joinToString("\n") {
            "• " + it.title.ifEmpty { NotesTransfer.defaultTitle(it.text) }
        }
        val more = if (push.notes.size > 3) "\n… dan ${push.notes.size - 3} lagi" else ""
        card.addView(
            textLine(
                "${push.name} mengirim ${push.notes.size} catatan. Kode ${push.code}\n$titles$more",
                12f, p.digitFg, true
            )
        )
        val btns = ChipBar(ctx)
        fun add(label: String, accent: Boolean, board: String?) {
            btns.addView(chip(label, accent) {
                push.resolve(board)
                handler.postDelayed({ if (!disposed) render() }, 300)
            }, chipLp())
        }
        add("Terima ke Catatan", true, "catatan")
        add("Terima ke Klip biasa", false, "klip")
        add("Tolak", false, null)
        card.addView(btns)
        return card
    }

    private fun confirmCard(dir: File): View {
        val card = LinearLayout(ctx)
        card.orientation = LinearLayout.VERTICAL
        card.setPadding(dp(10), dp(8), dp(10), dp(8))
        card.background = round(p.digitBg, dp(12).toFloat())
        card.addView(
            textLine(
                "Bagikan \"$candidateLabel\" lewat Sinkron?\n${dir.absolutePath}\n" +
                    "HP yang kamu setujui (termasuk yang sudah tepercaya) bisa menyalin isi folder ini saja.",
                12f, p.digitFg, true
            )
        )
        val btns = LinearLayout(ctx)
        btns.orientation = LinearLayout.HORIZONTAL
        btns.addView(chip("Ya, bagikan", true) {
            candidate = null
            SyncServer.setShare(ctx, dir, candidateLabel)
            SyncServer.start(ctx)
            render()
        }, chipLp())
        btns.addView(chip("Batal", false) {
            candidate = null
            render()
        }, chipLp())
        card.addView(btns)
        return card
    }

    fun endInput() {
        browser.endInput()
        if (!inputActive) return
        inputActive = false
        try {
            val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.hideSoftInputFromWindow(inputView?.windowToken, 0)
        } catch (e: Exception) {
        }
        inputView?.clearFocus()
        setWindowFocusable(false)
    }

    private fun beginInput() {
        if (inputActive) return
        inputActive = true
        setWindowFocusable(true)
        handler.postDelayed({
            val iv = inputView
            if (inputActive && !disposed && iv != null) {
                iv.requestFocus()
                val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showSoftInput(iv, InputMethodManager.SHOW_IMPLICIT)
            }
        }, 150)
    }

    fun dispose() {
        disposed = true
        handler.removeCallbacksAndMessages(null)
        if (SyncServer.listener === this) SyncServer.listener = null
        stopDiscovery()
        cancel.set(true)
        browser.dispose()
        closeClient()
        endInput()
    }

    fun handleBack(): Boolean {
        if (browser.active) return browser.handleBack()
        if (inputActive || barHost.visibility == View.VISIBLE) {
            hideBar()
            return true
        }
        if (busy) return true
        if (candidate != null) {
            candidate = null
            render()
            return true
        }
        return false
    }

    private fun closeClient() {
        val c = client
        client = null
        if (c != null) Thread { c.close() }.start()
    }

    private fun stopDiscovery() {
        val d = discovery ?: return
        discovery = null
        try {
            d.stop()
        } catch (e: Exception) {
        }
    }

    // ---------- UI dasar ----------

    private fun round(color: Int, radius: Float): GradientDrawable {
        val g = GradientDrawable()
        g.setColor(color)
        g.cornerRadius = radius
        return g
    }

    private fun chipLp(): LinearLayout.LayoutParams {
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(30))
        lp.setMargins(dp(2), dp(2), dp(2), dp(2))
        return lp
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

    private fun setStatus(msg: String) {
        status.text = msg
    }

    private fun hideBar() {
        endInput()
        inputView = null
        barHost.removeAllViews()
        barHost.visibility = View.GONE
    }

    private fun styleInput(et: EditText) {
        et.setTextColor(p.digitFg)
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        et.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        et.imeOptions = EditorInfo.IME_ACTION_DONE
        et.setPadding(dp(10), 0, dp(10), 0)
        et.background = round(p.digitBg, dp(10).toFloat())
        et.setOnTouchListener { _, e ->
            if (e.action == MotionEvent.ACTION_DOWN) beginInput()
            false
        }
    }

    private fun showInput(label: String, initial: String, ok: (String) -> Unit) {
        hideBar()
        barHost.visibility = View.VISIBLE
        val cap = TextView(ctx)
        cap.text = label
        cap.setTextColor(p.displaySub)
        cap.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        barHost.addView(cap)
        val row = LinearLayout(ctx)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        val et = EditText(ctx)
        et.setText(initial)
        et.setSelection(initial.length)
        styleInput(et)
        val submit = {
            val t = et.text.toString().trim()
            hideBar()
            ok(t)
        }
        et.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                submit()
                true
            } else {
                false
            }
        }
        inputView = et
        row.addView(et, LinearLayout.LayoutParams(0, dp(34), 1f))
        row.addView(chip("OK", true) { submit() }, chipLp())
        row.addView(chip("Batal", false) { hideBar() }, chipLp())
        barHost.addView(row)
        beginInput()
    }

    private fun textLine(t: String, size: Float, color: Int, bold: Boolean = false): TextView {
        val tv = TextView(ctx)
        tv.text = t
        tv.setTextColor(color)
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        if (bold) tv.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        tv.setPadding(dp(6), dp(2), dp(6), dp(2))
        return tv
    }

    // ---------- render ----------

    private fun render() {
        updateChrome()
        home.visibility = if (browser.active) View.GONE else View.VISIBLE
        browser.view.visibility = if (browser.active) View.VISIBLE else View.GONE
        if (!browser.active) renderHome()
    }

    private fun renderHome() {
        homeBox.removeAllViews()
        summaryView.text = "📡 Sinkron antar HP"

        val cand = candidate
        if (cand != null) homeBox.addView(confirmCard(cand))

        for (push in SyncServer.pushes) homeBox.addView(pushCard(push))

        homeBox.addView(textLine("Jadikan HP ini sumber", 13f, p.display, true))
        val shared = SyncServer.shareDir(ctx)
        if (shared == null) {
            homeBox.addView(textLine("Sumber: seluruh Brankas", 12f, p.displaySub))
        } else {
            val gone = if (SyncServer.scopeOf(ctx, shared).valid) "" else "\n⚠ Folder sudah tidak ada; HP lain tidak bisa membaca apa pun."
            homeBox.addView(
                textLine(
                    "Sumber: folder \"${SyncServer.shareLabel(ctx)}\" saja\n${shared.absolutePath}$gone",
                    12f, p.display, true
                )
            )
            val back = LinearLayout(ctx)
            back.addView(chip("↩ Kembali ke Brankas", true) {
                SyncServer.setShare(ctx, null, "")
                render()
            }, chipLp())
            homeBox.addView(back)
        }
        if (SyncServer.running && SyncServer.notesOnly) {
            homeBox.addView(textLine("Sedang hanya menerima catatan. Ketuk \"Izinkan HP lain\" untuk berbagi file.", 12f, p.displaySub))
        } else if (SyncServer.running) {
            homeBox.addView(textLine("Nama: ${SyncId.name(ctx)}", 12f, p.displaySub))
            val addrs = SyncServer.addresses()
            val at = if (addrs.isEmpty()) {
                "Alamat: belum ada jaringan Wi-Fi atau hotspot"
            } else {
                "Alamat: " + addrs.joinToString(", ") { "$it:${SyncServer.port}" }
            }
            homeBox.addView(textLine(at, 12f, p.displaySub))
            val left = ((SyncServer.deadline - System.currentTimeMillis()) / 1000).coerceAtLeast(0)
            homeBox.addView(
                textLine(
                    String.format(Locale.US, "Mati otomatis jika tidak dipakai: %d:%02d · tersambung: %d", left / 60, left % 60, SyncServer.activeCount()),
                    12f, p.displaySub
                )
            )
            for (pd in SyncServer.pending) {
                val card = LinearLayout(ctx)
                card.orientation = LinearLayout.VERTICAL
                card.setPadding(dp(10), dp(8), dp(10), dp(8))
                card.background = round(p.digitBg, dp(12).toFloat())
                card.addView(
                    textLine(
                        "${pd.name} ingin menyalin dari \"${SyncServer.shareLabel(ctx)}\". Izinkan?\nKode ${pd.code} (harus sama dengan yang tampil di HP itu)",
                        12f, p.digitFg, true
                    )
                )
                val btns = LinearLayout(ctx)
                btns.orientation = LinearLayout.HORIZONTAL
                btns.addView(chip("Izinkan", true) {
                    pd.resolve(true)
                    handler.postDelayed({ if (!disposed) render() }, 200)
                }, chipLp())
                btns.addView(chip("Tolak", false) {
                    pd.resolve(false)
                    handler.postDelayed({ if (!disposed) render() }, 200)
                }, chipLp())
                card.addView(btns)
                val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                lp.setMargins(dp(4), dp(6), dp(4), dp(6))
                homeBox.addView(card, lp)
            }
        } else if (SyncServer.starting) {
            homeBox.addView(textLine("Menyalakan…", 12f, p.displaySub))
        } else {
            val err = SyncServer.lastError
            homeBox.addView(
                textLine(
                    if (err.isEmpty()) "Mati. Hidupkan agar HP lain bisa menyalin setelah kamu setujui. File sumber hanya dibaca, tidak diubah."
                    else "Gagal menyalakan: $err",
                    12f, p.displaySub
                )
            )
        }

        homeBox.addView(textLine(" ", 8f, p.displaySub))
        homeBox.addView(textLine("Salin dari HP lain", 13f, p.display, true))
        val d = discovery
        if (d == null) {
            homeBox.addView(textLine("Ketuk \"Cari perangkat\" atau \"Masukkan IP\". HP sumber harus menyalakan Izinkan dan satu jaringan (Wi-Fi atau hotspot).", 12f, p.displaySub))
        } else {
            val list = d.snapshot()
            if (list.isEmpty()) homeBox.addView(textLine("Mencari perangkat…", 12f, p.displaySub))
            for (f in list) {
                val trusted = SyncClient.knows(ctx, f.sid8)
                val row = LinearLayout(ctx)
                row.orientation = LinearLayout.VERTICAL
                row.setPadding(dp(10), dp(8), dp(10), dp(8))
                row.background = round(p.funcBg, dp(12).toFloat())
                row.isClickable = true
                row.addView(textLine("📱 ${f.label}", 13f, p.funcFg, true))
                row.addView(textLine("${f.host}:${f.port} · ${if (trusted) "Tepercaya" else "Baru, perlu persetujuan"}", 11f, p.funcFg))
                row.setOnClickListener { connectTo(f.host, f.port) }
                val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                lp.setMargins(dp(4), dp(3), dp(4), dp(3))
                homeBox.addView(row, lp)
            }
        }
    }

    private fun updateChrome() {
        toolbar.removeAllViews()
        fun add(label: String, accent: Boolean = false, action: () -> Unit) {
            toolbar.addView(chip(label, accent) {
                endInput()
                action()
            }, chipLp())
        }
        if (busy) {
            add("■ Batal", true) {
                cancel.set(true)
                client?.close()
            }
        } else {
            val on = (SyncServer.running || SyncServer.starting) && !SyncServer.notesOnly
            add(if (on) "Izinkan HP lain: HIDUP" else "Izinkan HP lain: MATI", on) { toggleServer() }
            add("Tepercaya (${SyncServer.trusted(ctx).size})") { showTrusted() }
            add(if (discovery == null) "🔍 Cari perangkat" else "■ Berhenti cari", discovery != null) { toggleDiscovery() }
            add("Masukkan IP") { askIp() }
        }
    }

    // ---------- sumber ----------

    private fun toggleServer() {
        if ((SyncServer.running || SyncServer.starting) && !SyncServer.notesOnly) SyncServer.stop() else SyncServer.start(ctx)
        render()
    }

    private fun showTrusted() {
        hideBar()
        barHost.visibility = View.VISIBLE
        val list = SyncServer.trusted(ctx)
        barHost.addView(
            textLine(
                if (list.isEmpty()) "Belum ada HP tepercaya." else "HP yang boleh menyalin tanpa bertanya lagi:",
                11f, p.displaySub
            )
        )
        for (t in list) {
            val row = LinearLayout(ctx)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            val tv = TextView(ctx)
            tv.text = t.name
            tv.setTextColor(p.display)
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            row.addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(chip("Cabut", false) {
                SyncServer.revoke(ctx, t.id)
                showTrusted()
            }, chipLp())
            barHost.addView(row)
        }
        val close = LinearLayout(ctx)
        close.orientation = LinearLayout.HORIZONTAL
        close.addView(chip("Tutup", false) { hideBar() }, chipLp())
        barHost.addView(close)
    }

    // ---------- penyalin ----------

    private fun toggleDiscovery() {
        if (discovery != null) {
            stopDiscovery()
        } else {
            val d = SyncDiscovery(ctx) { handler.post { if (!disposed && !browser.active) renderHome() } }
            discovery = d
            d.start()
        }
        render()
    }

    private fun askIp() {
        showInput("Alamat HP sumber, contoh 192.168.1.5 (port bawaan ${SyncServer.PORT})", "") { t ->
            if (t.isNotEmpty()) {
                val parts = t.split(":")
                val host = parts[0].trim()
                val port = if (parts.size > 1) parts[1].trim().toIntOrNull() ?: SyncServer.PORT else SyncServer.PORT
                if (host.isNotEmpty()) connectTo(host, port)
            }
        }
    }

    private fun connectTo(host: String, port: Int) {
        if (busy) return
        busy = true
        cancel.set(false)
        stopDiscovery()
        val c = SyncClient(ctx, host, port)
        client = c
        setStatus("Menyambung ke $host…")
        render()
        Thread {
            var err: String? = null
            var items: List<SyncClient.Item> = emptyList()
            try {
                c.connect { code ->
                    handler.post {
                        if (!disposed) setStatus("Menunggu persetujuan di HP sumber… Kode $code (harus sama di kedua layar)")
                    }
                }
                items = c.list()
            } catch (e: Exception) {
                err = if (cancel.get()) "Dibatalkan" else (e.message ?: e.javaClass.simpleName)
            }
            val done = SyncClient.loadDone(ctx)
            handler.post {
                busy = false
                if (disposed) {
                    c.close()
                } else if (err != null) {
                    c.close()
                    client = null
                    setStatus("Gagal: $err")
                    render()
                } else {
                    Chat.store(ctx).touchRoom(c.serverId, c.serverName, host, port)
                    setStatus("")
                    client = null
                    browser.start(c, items)
                    render()
                }
            }
        }.start()
    }

    private fun disconnect() {
        browser.stop()
        closeClient()
        setStatus("")
        render()
    }

    private fun build(): View {
        val root = home
        root.orientation = LinearLayout.VERTICAL

        summaryView.gravity = Gravity.CENTER_VERTICAL
        summaryView.setTextColor(p.displaySub)
        summaryView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        summaryView.maxLines = 2
        summaryView.ellipsize = TextUtils.TruncateAt.END
        summaryView.setPadding(dp(4), 0, dp(4), 0)
        root.addView(summaryView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        root.addView(toolbar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        barHost.orientation = LinearLayout.VERTICAL
        barHost.visibility = View.GONE
        barHost.setPadding(dp(4), dp(2), dp(4), dp(2))
        root.addView(barHost, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        homeBox.orientation = LinearLayout.VERTICAL
        homeBox.setPadding(dp(2), dp(4), dp(2), dp(4))
        homeScroll.addView(homeBox, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(homeScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        status.gravity = Gravity.CENTER
        status.setTextColor(p.displaySub)
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
        status.maxLines = 2
        status.ellipsize = TextUtils.TruncateAt.END
        root.addView(status, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val frame = FrameLayout(ctx)
        frame.addView(root, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        browser.view.visibility = View.GONE
        frame.addView(browser.view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        return frame
    }
}
