package com.emrobinso.overlaycalc

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Tab Server (mode rahasia): bagikan satu folder ke browser di jaringan yang sama.
 * Memuat status, kontrol, persetujuan perangkat baru, dan log akses.
 */
class SharePanel(
    private val ctx: Context,
    private val p: Palette
) : ShareServer.Listener {
    var onAttention: (() -> Unit)? = null

    private val density = ctx.resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * density).toInt()
    private val handler = Handler(Looper.getMainLooper())
    private var disposed = false
    private var shown = false

    private var candidate: File? = null
    private var candidateLabel = ""

    private val box = LinearLayout(ctx)
    private val scroll = ScrollView(ctx)
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    val view: View = build()

    private val tick = object : Runnable {
        override fun run() {
            if (disposed || !shown) return
            if (ShareServer.running) render()
            handler.postDelayed(this, 2000)
        }
    }

    init {
        ShareServer.listener = this
        render()
    }

    // ---------- Listener ----------

    override fun onChanged() {
        handler.post { if (!disposed) render() }
    }

    override fun onPending() {
        handler.post { if (!disposed) onAttention?.invoke() }
    }

    // ---------- siklus hidup ----------

    fun onShow() {
        shown = true
        render()
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, 2000)
    }

    fun onHide() {
        shown = false
        handler.removeCallbacks(tick)
    }

    fun endInput() {}

    fun dispose() {
        disposed = true
        handler.removeCallbacksAndMessages(null)
        if (ShareServer.listener === this) ShareServer.listener = null
    }

    fun handleBack(): Boolean {
        if (candidate != null) {
            candidate = null
            render()
            return true
        }
        return false
    }

    /** Diminta dari tab Brankas / File: tampilkan konfirmasi sebelum membagikan folder [dir]. */
    fun offer(dir: File, label: String) {
        candidate = dir
        candidateLabel = label
        render()
    }

    // ---------- tampilan ----------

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

    private fun line(t: String, size: Float, color: Int, bold: Boolean = false, mono: Boolean = false): TextView {
        val tv = TextView(ctx)
        tv.text = t
        tv.setTextColor(color)
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        if (bold) tv.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        if (mono) tv.typeface = Typeface.MONOSPACE
        tv.setPadding(dp(4), dp(2), dp(4), dp(2))
        return tv
    }

    private fun link(text: String, url: String): TextView {
        val tv = line(text, 14f, p.display, true, text.startsWith("http"))
        tv.paintFlags = tv.paintFlags or Paint.UNDERLINE_TEXT_FLAG
        tv.isClickable = true
        tv.setOnClickListener {
            try {
                val i = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
                i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(i)
            } catch (e: Exception) {
                android.widget.Toast.makeText(ctx, "Tidak ada browser untuk membuka tautan", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
        return tv
    }

    private fun chipRow(vararg chips: TextView): View {
        val bar = ChipBar(ctx)
        for (c in chips) bar.addView(c, chipLp())
        return bar
    }

    private fun startNow() {
        val r = ShareServer.root
        if (r == null) {
            render()
            return
        }
        ShareServer.start(ctx)
    }

    private fun render() {
        box.removeAllViews()
        val running = ShareServer.running
        val starting = ShareServer.starting
        val root = ShareServer.root

        // status
        val title = when {
            starting -> "🌐 Server: memulai…"
            running -> "🌐 Server: HIDUP"
            else -> "🌐 Server: mati"
        }
        box.addView(line(title, 15f, p.display, true))
        if (running) {
            box.addView(link("🔗 Buka di browser (HP ini)", "http://127.0.0.1:${ShareServer.port}/"))
            val addrs = ShareServer.addresses()
            if (addrs.isEmpty()) {
                box.addView(line("Tidak ada alamat jaringan. Sambungkan ke Wi-Fi atau nyalakan hotspot.", 12f, p.displaySub))
            } else {
                box.addView(line("Alamat untuk perangkat lain (ketuk untuk membuka):", 11f, p.displaySub))
                for (a in addrs) box.addView(link(a, a + "/"))
            }
            val left = ((ShareServer.deadline - System.currentTimeMillis()) / 60000L).coerceAtLeast(0)
            box.addView(line("Folder: ${ShareServer.rootLabel} · berhenti otomatis ±$left mnt bila tidak dipakai", 11f, p.displaySub))
            box.addView(line("Lalu lintas HTTP tidak terenkripsi. Pakai Wi-Fi rumah atau hotspot sendiri.", 11f, p.displaySub))
        } else if (root != null) {
            box.addView(line("Folder terpilih: ${ShareServer.rootLabel}\n${root.absolutePath}", 11f, p.displaySub))
        } else {
            box.addView(line("Belum ada folder. Pilih dari tab Brankas atau File (🌐 Bagikan), atau ketuk Brankas (semua).", 12f, p.displaySub))
        }
        if (ShareServer.lastError.isNotEmpty()) {
            box.addView(line("Galat: ${ShareServer.lastError}", 11f, p.displaySub))
        }

        val shared = ShareServer.notes.size
        if (running && shared > 0) {
            box.addView(line("Catatan dibagikan ke browser: $shared (halaman /n)", 12f, p.display, true))
            box.addView(
                chipRow(
                    chip("Berhenti bagikan catatan", false) {
                        ShareServer.notes = emptyList()
                        render()
                    }
                )
            )
        }

        // konfirmasi folder baru
        val cand = candidate
        if (cand != null) {
            box.addView(
                line(
                    "Bagikan \"$candidateLabel\"?\n${cand.absolutePath}\nSemua perangkat di jaringan ini yang kamu setujui bisa melihat dan mengunduh isinya.",
                    12f, p.display
                )
            )
            box.addView(
                chipRow(
                    chip("Mulai bagikan", true) {
                        candidate = null
                        if (ShareServer.running) ShareServer.stop()
                        ShareServer.root = cand
                        ShareServer.rootLabel = candidateLabel
                        startNow()
                        render()
                    },
                    chip("Batal", false) {
                        candidate = null
                        render()
                    }
                )
            )
        }

        // kontrol
        val startStop = if (running || starting) {
            chip("■ Hentikan", true) {
                ShareServer.stop()
                render()
            }
        } else {
            chip("▶ Mulai", root != null) { startNow() }
        }
        box.addView(
            chipRow(
                startStop,
                chip(if (ShareServer.allowUpload) "Unggah: Ya" else "Unggah: Tdk", ShareServer.allowUpload) {
                    ShareServer.allowUpload = !ShareServer.allowUpload
                    render()
                },
                chip(if (ShareServer.approveNew) "Setujui perangkat baru: Ya" else "Setujui perangkat baru: Tdk", !ShareServer.approveNew) {
                    ShareServer.approveNew = !ShareServer.approveNew
                    render()
                },
                chip("Brankas (semua)", false) { offer(Vault.dir(ctx), "Brankas") }
            )
        )
        if (!ShareServer.approveNew) {
            box.addView(line("⚠ Persetujuan dimatikan: siapa pun di jaringan ini bisa mengakses folder.", 11f, p.display, true))
        }
        if (ShareServer.allowUpload) {
            box.addView(line("Unggahan masuk ke subfolder \"Masuk\" dan tidak menimpa file yang ada.", 11f, p.displaySub))
        }

        // permintaan masuk
        for (pd in ShareServer.pending.toList()) {
            box.addView(line("${pd.ip} ingin mengakses folder. Izinkan?", 13f, p.display, true))
            box.addView(
                chipRow(
                    chip("Izinkan", true) { ShareServer.resolvePending(pd, true) },
                    chip("Tolak", false) { ShareServer.resolvePending(pd, false) }
                )
            )
        }

        // perangkat disetujui
        val ap = ShareServer.approvedList()
        if (ap.isNotEmpty()) {
            box.addView(line("Perangkat diizinkan:", 12f, p.displaySub, true))
            for (ip in ap) {
                box.addView(
                    chipRow(
                        chip(ip, false) {},
                        chip("Blokir", false) {
                            ShareServer.block(ip)
                            render()
                        }
                    )
                )
            }
        }

        // log
        box.addView(
            chipRow(
                chip("Kosongkan log", false) { ShareServer.clearLog() }
            )
        )
        val entries = ShareServer.log.toList()
        if (entries.isEmpty()) {
            box.addView(line("Log kosong.", 11f, p.displaySub))
        } else {
            val sb = StringBuilder()
            for (e in entries.takeLast(80).reversed()) {
                sb.append(timeFmt.format(Date(e.time))).append(' ').append(e.ip).append(' ').append(e.action)
                if (e.path.isNotEmpty()) sb.append(' ').append(e.path)
                if (e.bytes > 0) sb.append(" (").append(FileOps.formatSize(e.bytes)).append(')')
                sb.append(" → ").append(e.result).append('\n')
            }
            box.addView(line(sb.toString().trimEnd(), 10f, p.displaySub, false, true))
        }
    }

    private fun build(): View {
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(4), dp(4), dp(4), dp(4))
        scroll.addView(box, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return scroll
    }
}
