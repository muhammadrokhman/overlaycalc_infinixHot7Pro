package com.emrobinso.overlaycalc

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Isi pesan: setinggi paling banyak [lines] baris, sisanya digulir di dalam gelembung. */
private class CappedScroll(ctx: Context, private val body: TextView, private val lines: Int) : ScrollView(ctx) {
    init {
        isVerticalFadingEdgeEnabled = true
        setFadingEdgeLength(body.lineHeight)
        addView(body)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(body.lineHeight * lines, MeasureSpec.AT_MOST))
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        // hanya pesan panjang yang mengambil alih geseran dari daftar pesan
        if (ev.action == MotionEvent.ACTION_DOWN && (canScrollVertically(1) || canScrollVertically(-1))) {
            parent?.requestDisallowInterceptTouchEvent(true)
        }
        return super.dispatchTouchEvent(ev)
    }
}

/** Tab Chat (mode rahasia): daftar sesi chat grup, lewat Sinkron (HP) atau Server (browser). */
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

    private class Open(val room: String, val sid: String)

    /** Apa yang sedang dilakukan kotak ketik. */
    private sealed class Mode {
        object Write : Mode()
        class Reply(val id: String) : Mode()
        class Edit(val id: String) : Mode()
        class Rename(val room: String, val sid: String) : Mode()
    }

    private var disposed = false
    private var shown = false
    private var open: Open? = null
    private var mode: Mode = Mode.Write
    private var inputActive = false
    private var lastDrawn = ""
    private var lastList = ""
    private var lastCount = 0
    private var pinIndex = 0
    private val rows = HashMap<String, View>()

    private val worker = Executors.newSingleThreadExecutor()
    private val syncing = AtomicBoolean(false)
    private val lastOk = ConcurrentHashMap<String, Long>()
    private val announced = HashSet<String>()
    private var discovery: SyncDiscovery? = null

    private val head = LinearLayout(ctx)
    private val title = TextView(ctx)
    private val info = TextView(ctx)
    private val pinBar = TextView(ctx)
    private val box = LinearLayout(ctx)
    private val scroll = ScrollView(ctx)
    private val modeRow = LinearLayout(ctx)
    private val modeText = TextView(ctx)
    private val inputRow = LinearLayout(ctx)
    private val input = EditText(ctx)
    private val scrim = FrameLayout(ctx)

    val view: View = build()

    private val tick = object : Runnable {
        override fun run() {
            if (disposed) return
            sync()
            if (shown) {
                if (open == null && mode is Mode.Write) renderList() else renderInfo()
                announce()
            }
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
        closeMenu()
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
        if (scrim.visibility == View.VISIBLE) {
            closeMenu()
            return true
        }
        if (inputActive) {
            endInput()
            return true
        }
        if (mode !is Mode.Write) {
            setMode(Mode.Write)
            return true
        }
        if (open != null) {
            openSession(null)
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
            store.touchRoom(sid, name, f.host, f.port)
        }
    }

    /** Hubungi HP pusat yang pernah menyetujui HP ini dan alamatnya diketahui. */
    private fun sync() {
        if (!syncing.compareAndSet(false, true)) return
        try {
            worker.execute {
                try {
                    for ((sid, _) in SyncClient.peers(ctx)) {
                        val r = store.room(sid) ?: continue
                        if (r.host.isEmpty()) continue
                        try {
                            Chat.exchange(ctx, sid, r.host, r.port)
                            lastOk[sid] = System.currentTimeMillis()
                        } catch (e: Exception) {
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

    private fun connected(room: String): Boolean =
        if (room == store.self) Chat.members().isNotEmpty()
        else System.currentTimeMillis() - (lastOk[room] ?: 0L) < 30_000L

    private fun roomName(room: String): String = when (room) {
        store.self -> "Grup HP ini"
        ChatStore.ARCHIVE -> "Arsip"
        else -> "Grup " + (SyncClient.peers(ctx).firstOrNull { it.first == room }?.second
            ?: store.room(room)?.name?.ifEmpty { null } ?: "HP lain")
    }

    /** Grup yang bisa dipakai membuat sesi: milik HP ini dan milik HP yang sudah menyetujui. */
    private fun myRooms(): List<String> = listOf(store.self) + SyncClient.peers(ctx).map { it.first }

    /** Saat sebuah grup baru tersambung, tawarkan lanjut chat lama atau sesi baru (sekali per sambungan). */
    private fun announce() {
        for (room in myRooms()) {
            if (!connected(room)) {
                // putus lebih dari semenit: sambungan berikutnya ditawarkan lagi
                if (System.currentTimeMillis() - (lastOk[room] ?: 0L) > 60_000L) announced.remove(room)
                continue
            }
            if (room == store.self) lastOk[room] = System.currentTimeMillis()
            if (room in announced || open != null || mode !is Mode.Write || scrim.visibility == View.VISIBLE) continue
            announced.add(room)
            askJoin(room)
        }
    }

    private fun askJoin(room: String) {
        val old = store.sessions().filter { it.room == room }.maxByOrNull { store.lastTime(it) }
        val items = ArrayList<Pair<String, () -> Unit>>()
        if (old != null) items.add("Lanjutkan: ${old.title}" to { openSession(Open(old.room, old.id)) })
        items.add("Chat sesi baru" to { newSession(room) })
        items.add("Lihat daftar chat" to {})
        showMenu("Tersambung ke ${roomName(room)}", items)
    }

    private fun newSession(room: String) {
        val sid = ChatStore.newId()
        val name = "Sesi " + timeFmt.format(Date())
        if (store.act(room, ChatStore.Op("s", sid, title = name), SyncId.name(ctx))) {
            openSession(Open(room, sid))
            sync()
        }
    }

    private fun chooseRoomForNew() {
        val rooms = myRooms()
        if (rooms.size == 1) {
            newSession(rooms[0])
            return
        }
        showMenu("Sesi baru di grup mana?", rooms.map { r -> roomName(r) to { newSession(r) } })
    }

    // ---------- menu di dalam panel ----------

    private fun showMenu(header: String, items: List<Pair<String, () -> Unit>>) {
        endInput()
        val card = LinearLayout(ctx)
        card.orientation = LinearLayout.VERTICAL
        card.setPadding(dp(8), dp(8), dp(8), dp(8))
        card.background = round(p.digitBg, dp(14).toFloat())
        card.isClickable = true
        val h = text(header, 12f, p.digitFg, true)
        h.setPadding(dp(8), dp(4), dp(8), dp(8))
        h.maxLines = 3
        card.addView(h)
        for ((label, action) in items) {
            val tv = chip(label, false) {
                closeMenu()
                action()
            }
            tv.maxLines = 1
            tv.ellipsize = TextUtils.TruncateAt.END
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(36))
            lp.setMargins(0, dp(2), 0, dp(2))
            card.addView(tv, lp)
        }
        val sv = ScrollView(ctx)
        sv.addView(card)
        val lp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER)
        lp.setMargins(dp(24), dp(8), dp(24), dp(8))
        scrim.removeAllViews()
        scrim.addView(sv, lp)
        scrim.visibility = View.VISIBLE
    }

    private fun closeMenu() {
        scrim.visibility = View.GONE
        scrim.removeAllViews()
    }

    private fun sessionMenu(s: ChatStore.Session) {
        val items = ArrayList<Pair<String, () -> Unit>>()
        items.add((if (s.pinned) "Lepas sematan" else "📌 Sematkan") to { store.pinSession(s.room, s.id, !s.pinned) })
        if (s.room != ChatStore.ARCHIVE) items.add("Ganti nama" to {
            setMode(Mode.Rename(s.room, s.id))
            input.setText(s.title)
            input.setSelection(input.text.length)
            beginInput()
        })
        if (s.unread > 0) items.add("Tandai dibaca" to { store.markRead(s.room, s.id) })
        items.add("Hapus" to {
            showMenu(
                "Hapus \"${s.title}\" dari HP ini? Riwayatnya tidak bisa dikembalikan.",
                listOf("Ya, hapus" to { store.deleteSession(s.room, s.id) }, "Batal" to {})
            )
        })
        showMenu(s.title, items)
    }

    private fun messageMenu(o: Open, m: ChatStore.Msg) {
        val items = ArrayList<Pair<String, () -> Unit>>()
        items.add("Salin" to {
            try {
                val cb = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cb.setPrimaryClip(ClipData.newPlainText("chat", m.text))
                info.text = "Disalin"
            } catch (e: Exception) {
                info.text = "Gagal menyalin"
            }
        })
        items.add((if (m.pinned) "Lepas sematan" else "📌 Sematkan") to { store.pinMessage(o.room, m.id, !m.pinned) })
        if (o.room != ChatStore.ARCHIVE) {
            items.add("↩ Balas" to {
                setMode(Mode.Reply(m.id))
                beginInput()
            })
            items.add("✎ Edit" to {
                setMode(Mode.Edit(m.id))
                input.setText(m.text)
                input.setSelection(input.text.length)
                beginInput()
            })
        }
        showMenu(m.text.replace('\n', ' ').take(60), items)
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

    private fun oneLine(tv: TextView): TextView {
        tv.maxLines = 1
        tv.ellipsize = TextUtils.TruncateAt.END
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

    private fun rowLp(): LinearLayout.LayoutParams {
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.setMargins(0, dp(3), 0, dp(3))
        return lp
    }

    private fun openSession(o: Open?) {
        endInput()
        open = o
        lastDrawn = ""
        lastList = ""
        lastCount = 0
        pinIndex = 0
        setMode(Mode.Write)
        changed()
    }

    private fun setMode(m: Mode) {
        val had = mode
        mode = m
        if (m is Mode.Write || had is Mode.Edit || had is Mode.Rename) input.setText("")
        renderCompose()
    }

    private fun renderCompose() {
        val o = open
        val m = mode
        modeRow.visibility = if (m is Mode.Write) View.GONE else View.VISIBLE
        modeText.text = when (m) {
            is Mode.Reply -> "↩ " + (o?.let { store.message(it.room, m.id) }?.let { it.name + ": " + it.text.replace('\n', ' ') } ?: "")
            is Mode.Edit -> "✎ Mengedit pesan"
            is Mode.Rename -> "Ganti nama sesi"
            else -> ""
        }
        val canType = m is Mode.Rename || (o != null && o.room != ChatStore.ARCHIVE)
        inputRow.visibility = if (canType) View.VISIBLE else View.GONE
        input.hint = if (m is Mode.Rename) "Nama baru…" else "Tulis pesan…"
    }

    private fun changed() {
        var o = open
        if (o != null && store.session(o.room, o.sid) == null) {
            open = null
            o = null
            setMode(Mode.Write)
        }
        if (shown && o != null) store.markRead(o.room, o.sid)
        if (shown) render()
        onUnread?.invoke()
    }

    private fun renderInfo() {
        val o = open
        info.text = if (o == null) {
            val m = Chat.members()
            when {
                m.isNotEmpty() -> "Di grup HP ini: " + m.joinToString(", ")
                !SyncServer.running && !ShareServer.running ->
                    "Nyalakan Sinkron (untuk HP) atau Server (untuk browser) supaya perangkat lain bisa masuk grup."
                else -> "Tahan sebuah chat untuk pilihan lain."
            }
        } else if (o.room == ChatStore.ARCHIVE) {
            "Arsip versi lama, hanya bisa dibaca."
        } else {
            val state = if (o.room != store.self) {
                if (connected(o.room)) "Tersambung" else "Belum terjangkau, pesan menunggu"
            } else {
                val m = Chat.members()
                if (m.isEmpty()) "Belum ada anggota aktif" else "${m.size + 1} perangkat: kamu, " + m.joinToString(", ")
            }
            "$state · tidak dienkripsi di penyimpanan"
        }
    }

    private fun render() {
        if (open == null) renderList() else renderSession()
        renderCompose()
    }

    private fun renderList() {
        if (open != null) return
        head.removeAllViews()
        title.text = "💬 Chat"
        head.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(chip("+ Sesi baru", true) { chooseRoomForNew() }, chipLp())
        renderInfo()
        pinBar.visibility = View.GONE
        // hanya gambar ulang bila berubah, supaya tahan-lama pada baris tidak terputus
        val online = myRooms().filter { connected(it) }
        val list = store.sessions()
        val sig = "$online" + list.joinToString("") { "$it${store.lastTime(it)}${store.messages(it.room, it.id).lastOrNull()}" }
        if (sig == lastList) return
        lastList = sig
        val y = scroll.scrollY
        box.removeAllViews()
        rows.clear()
        lastDrawn = ""
        for (room in online) {
            val b = oneLine(text("📡 ${roomName(room)} · tersambung", 12f, p.opFg, true))
            b.setPadding(dp(10), dp(8), dp(10), dp(8))
            b.background = round(p.opBg, dp(12).toFloat())
            b.setOnClickListener { askJoin(room) }
            box.addView(b, rowLp())
        }
        if (list.isEmpty()) {
            box.addView(text("Belum ada chat. Ketuk + Sesi baru.", 12f, p.displaySub))
        }
        for (s in list) {
            val row = LinearLayout(ctx)
            row.orientation = LinearLayout.VERTICAL
            row.setPadding(dp(10), dp(8), dp(10), dp(8))
            row.background = round(p.funcBg, dp(12).toFloat())
            val mark = (if (s.pinned) "📌 " else "") + s.title + (if (s.unread > 0) "  • ${s.unread} baru" else "")
            row.addView(oneLine(text(mark, 13f, p.funcFg, true)))
            val last = store.messages(s.room, s.id).lastOrNull()
            val snippet = if (last == null) "Belum ada pesan" else last.name + ": " + last.text.replace('\n', ' ')
            row.addView(oneLine(text(snippet, 11f, p.funcFg)))
            row.addView(oneLine(text(roomName(s.room) + " · " + timeFmt.format(Date(store.lastTime(s))), 10f, p.funcFg)))
            row.isClickable = true
            row.setOnClickListener { openSession(Open(s.room, s.id)) }
            row.setOnLongClickListener {
                sessionMenu(s)
                true
            }
            box.addView(row, rowLp())
        }
        scroll.post { scroll.scrollTo(0, y) }
    }

    private fun renderSession() {
        val o = open ?: return
        head.removeAllViews()
        title.text = store.session(o.room, o.sid)?.title ?: "Chat"
        head.addView(chip("‹", false) { openSession(null) }, chipLp())
        head.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        renderInfo()
        drawMessages(o)
    }

    private fun jump(id: String) {
        val v = rows[id] ?: return
        scroll.smoothScrollTo(0, v.top)
    }

    private fun showPin(pins: List<ChatStore.Msg>) {
        if (pins.isEmpty()) {
            pinBar.visibility = View.GONE
            return
        }
        val i = pinIndex % pins.size
        pinBar.visibility = View.VISIBLE
        pinBar.text = "📌 ${i + 1}/${pins.size}  " + pins[i].text.replace('\n', ' ')
        pinBar.setOnClickListener {
            jump(pins[i].id)
            pinIndex = i + 1
            showPin(pins)
        }
    }

    private fun drawMessages(o: Open) {
        val all = store.messages(o.room, o.sid)
        showPin(all.filter { it.pinned })
        val recent = all.takeLast(100).map { it.id }.toHashSet()
        val list = all.filter { it.pinned || it.id in recent }
        val sig = o.sid + list.joinToString(",") { "${it.id}:${it.seq}:${it.text.hashCode()}:${it.pending}:${it.pinned}" }
        if (sig == lastDrawn) return
        lastDrawn = sig
        val y = scroll.scrollY
        val grew = all.size > lastCount
        lastCount = all.size
        box.removeAllViews()
        rows.clear()
        if (list.isEmpty()) box.addView(text("Belum ada pesan.", 12f, p.displaySub))
        val byId = all.associateBy { it.id }
        for (m in list) {
            val mine = m.by == store.self
            val fg = if (mine) p.opFg else p.digitFg
            val bubble = LinearLayout(ctx)
            bubble.orientation = LinearLayout.VERTICAL
            bubble.setPadding(dp(10), dp(6), dp(10), dp(6))
            bubble.background = round(if (mine) p.opBg else p.digitBg, dp(10).toFloat())
            val hold = View.OnLongClickListener {
                messageMenu(o, m)
                true
            }
            bubble.setOnLongClickListener(hold)
            if (!mine) bubble.addView(oneLine(text(m.name, 10f, fg, true)))
            if (m.reply.isNotEmpty()) {
                val src = byId[m.reply]
                val q = text(
                    if (src == null) "↩ pesan tidak ada" else "↩ ${src.name}: ${src.text.replace('\n', ' ')}",
                    11f, fg
                )
                q.maxLines = 2
                q.ellipsize = TextUtils.TruncateAt.END
                q.alpha = 0.7f
                q.setOnClickListener { jump(m.reply) }
                q.setOnLongClickListener(hold)
                bubble.addView(q)
            }
            val body = text(m.text, 13f, fg)
            body.setOnLongClickListener(hold)
            bubble.addView(CappedScroll(ctx, body, 5))
            var foot = timeFmt.format(Date(m.time))
            if (m.editor.isNotEmpty()) foot += " · diedit " + m.editor
            if (m.pending) foot += " · menunggu"
            if (m.pinned) foot += " · 📌"
            val f = text(foot, 9f, fg)
            f.alpha = 0.7f
            bubble.addView(f)
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.gravity = if (mine) Gravity.END else Gravity.START
            lp.setMargins(if (mine) dp(32) else 0, dp(2), if (mine) 0 else dp(32), dp(2))
            box.addView(bubble, lp)
            rows[m.id] = bubble
        }
        scroll.post { if (grew) scroll.fullScroll(View.FOCUS_DOWN) else scroll.scrollTo(0, y) }
        // fullScroll bisa memindahkan fokus dari kotak ketik
        if (inputActive) handler.postDelayed({ if (inputActive) input.requestFocus() }, 50)
    }

    private fun submit() {
        val t = input.text.toString()
        val name = SyncId.name(ctx)
        val m = mode
        if (m is Mode.Rename) {
            if (t.isNotBlank()) store.act(m.room, ChatStore.Op("r", m.sid, title = t), name)
            endInput()
            setMode(Mode.Write)
            sync()
            return
        }
        val o = open ?: return
        if (ChatStore.clean(t).isEmpty()) return
        val op = if (m is Mode.Edit) {
            ChatStore.Op("e", o.sid, m.id, text = t)
        } else {
            ChatStore.Op("m", o.sid, ChatStore.newId(), text = t, reply = (m as? Mode.Reply)?.id ?: "")
        }
        store.act(o.room, op, name)
        setMode(Mode.Write)
        sync()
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
        oneLine(title)
        title.setPadding(dp(4), 0, dp(4), 0)
        root.addView(head)

        info.setTextColor(p.displaySub)
        info.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
        info.maxLines = 2
        root.addView(info)

        pinBar.setTextColor(p.funcFg)
        pinBar.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        pinBar.setPadding(dp(10), dp(4), dp(10), dp(4))
        pinBar.background = round(p.funcBg, dp(8).toFloat())
        pinBar.visibility = View.GONE
        oneLine(pinBar)
        root.addView(pinBar)

        box.orientation = LinearLayout.VERTICAL
        scroll.addView(box, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        modeRow.orientation = LinearLayout.HORIZONTAL
        modeRow.gravity = Gravity.CENTER_VERTICAL
        modeRow.visibility = View.GONE
        modeText.setTextColor(p.displaySub)
        modeText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        oneLine(modeText)
        modeRow.addView(modeText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        modeRow.addView(chip("✕", false) {
            endInput()
            setMode(Mode.Write)
        }, chipLp())
        root.addView(modeRow)

        inputRow.orientation = LinearLayout.HORIZONTAL
        inputRow.gravity = Gravity.CENTER_VERTICAL
        inputRow.visibility = View.GONE
        input.setTextColor(p.digitFg)
        input.setHintTextColor(p.displaySub)
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
            InputType.TYPE_TEXT_FLAG_MULTI_LINE
        input.maxLines = 4
        input.minHeight = dp(36)
        input.filters = arrayOf(InputFilter.LengthFilter(ChatStore.MAX_LEN))
        input.setPadding(dp(10), dp(6), dp(10), dp(6))
        input.background = round(p.digitBg, dp(10).toFloat())
        input.setOnTouchListener { _, e ->
            if (e.action == MotionEvent.ACTION_DOWN) beginInput()
            false
        }
        inputRow.addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        inputRow.addView(chip("Kirim", true) { submit() }, chipLp())
        root.addView(inputRow)

        val frame = FrameLayout(ctx)
        frame.addView(root, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        scrim.setBackgroundColor(0x99000000.toInt())
        scrim.isClickable = true
        scrim.setOnClickListener { closeMenu() }
        scrim.visibility = View.GONE
        frame.addView(scrim, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        return frame
    }
}
