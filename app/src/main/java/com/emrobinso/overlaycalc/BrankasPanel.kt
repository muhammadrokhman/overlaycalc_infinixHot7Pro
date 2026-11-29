package com.emrobinso.overlaycalc

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.media.ThumbnailUtils
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.InputType
import android.text.TextUtils
import android.util.LruCache
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Tab Brankas: semua file di memori internal aplikasi, dengan atribut aplikasi pengirim.
 * Tampilan daftar/grid, thumbnail, sortir, filter tipe & sumber, cari, pilih ganda,
 * keluarkan/pindah keluar, bagikan, ganti nama, info, hapus, dan penampil bawaan.
 */
class BrankasPanel(
    private val ctx: Context,
    private val p: Palette,
    private val setWindowFocusable: (Boolean) -> Unit,
    private val requestPermission: () -> Unit
) {
    private val handler = Handler(Looper.getMainLooper())
    private val density = ctx.resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * density).toInt()
    private val dateFmt = SimpleDateFormat("dd MMM yy HH:mm", Locale.getDefault())

    private val sortLabels = arrayOf("Terbaru", "Terlama", "Nama ↑", "Nama ↓", "Ukuran ↓", "Ukuran ↑", "Sumber")
    private val typeLabels = arrayOf("Semua", "Gambar", "Video", "Audio", "Dokumen", "Lainnya")
    private val imageExt = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic")
    private val videoExt = setOf("mp4", "mkv", "3gp", "webm", "mov", "avi")
    private val audioExt = setOf("mp3", "wav", "ogg", "m4a", "aac", "flac", "opus")
    private val docExt = setOf(
        "txt", "md", "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "csv", "rtf", "json", "xml", "html", "htm"
    )

    private var all: List<Vault.Entry> = emptyList()
    private var shown: List<Vault.Entry> = emptyList()
    private var gridMode = Prefs.bkGrid(ctx)
    private var sortMode = Prefs.bkSort(ctx)
    private var typeFilter = 0
    private var sourceFilter: String? = null
    private var query = ""
    private val selected = LinkedHashSet<String>()
    private var selecting = false
    private var busy = false
    private var inputActive = false
    private var disposed = false
    private var inputView: EditText? = null
    private var infoView: TextView? = null
    private var infoToken = 0
    private val cancel = AtomicBoolean(false)

    private val cache = object : LruCache<String, Bitmap>(8 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }
    private val exec = Executors.newFixedThreadPool(2)

    private val summaryView = TextView(ctx)
    private val toolbar = LinearLayout(ctx)
    private val barHost = LinearLayout(ctx)
    private val grid = GridView(ctx)
    private val emptyText = TextView(ctx)
    private val status = TextView(ctx)
    private val adapter = ItemAdapter()
    private val viewer = FileViewer(ctx, p, { hideViewer() }, { f -> FileOps.openExternal(ctx, f) })
    private var treeRoot: View? = null

    val view: View = build()

    init {
        refresh()
        setStatus("Ketuk: buka · tekan lama: pilih")
    }

    // ---------- siklus hidup ----------

    fun onHide() {
        endInput()
        viewer.pause()
    }

    fun dispose() {
        disposed = true
        handler.removeCallbacksAndMessages(null)
        viewer.dispose()
        exec.shutdownNow()
        if (inputActive) {
            inputActive = false
            try {
                val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.hideSoftInputFromWindow(inputView?.windowToken, 0)
            } catch (e: Exception) {
            }
        }
    }

    fun handleBack(): Boolean {
        if (viewer.view.visibility == View.VISIBLE) {
            hideViewer()
            return true
        }
        if (inputActive) {
            hideBar()
            return true
        }
        if (barHost.visibility == View.VISIBLE) {
            hideBar()
            return true
        }
        if (selecting) {
            clearSelection()
            return true
        }
        return false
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

    fun endInput() {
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

    // ---------- data ----------

    private fun typeOf(f: File): Int {
        val ext = f.extension.lowercase()
        return when {
            ext in imageExt -> 1
            ext in videoExt -> 2
            ext in audioExt -> 3
            ext in docExt -> 4
            else -> 5
        }
    }

    fun refresh() {
        all = Vault.listAll(ctx)
        val rels = all.map { it.rel }.toSet()
        selected.retainAll { it in rels }
        if (selected.isEmpty()) selecting = false
        val sf = sourceFilter
        if (sf != null && all.none { it.source == sf }) sourceFilter = null
        refilter()
    }

    private fun refilter() {
        val q = query.trim().lowercase()
        val sf = sourceFilter
        var l = all.filter { e ->
            (typeFilter == 0 || typeOf(e.file) == typeFilter) &&
                (sf == null || e.source == sf) &&
                (q.isEmpty() || e.file.name.lowercase().contains(q) || e.source.lowercase().contains(q))
        }
        l = when (sortMode) {
            0 -> l.sortedByDescending { it.addedAt }
            1 -> l.sortedBy { it.addedAt }
            2 -> l.sortedBy { it.file.name.lowercase() }
            3 -> l.sortedByDescending { it.file.name.lowercase() }
            4 -> l.sortedByDescending { it.size }
            5 -> l.sortedBy { it.size }
            else -> l.sortedWith(compareBy<Vault.Entry>({ it.source.lowercase() }, { it.file.name.lowercase() }))
        }
        shown = l
        grid.numColumns = if (gridMode) 3 else 1
        adapter.notifyDataSetChanged()

        var total = 0L
        for (e in all) total += e.size
        val sources = all.map { it.source }.distinct().size
        val filtered = shown.size != all.size
        summaryView.text = "${all.size} file · ${FileOps.formatSize(total)} · $sources sumber" +
            if (filtered) " · ${shown.size} tampil" else ""
        val empty = shown.isEmpty()
        emptyText.text = if (all.isEmpty()) {
            "Brankas kosong.\nBagikan file dari aplikasi lain ke \"Overlay Calc\",\natau salin dari tab File (→ Brankas)."
        } else {
            "Tidak ada file yang cocok dengan filter."
        }
        emptyText.visibility = if (empty) View.VISIBLE else View.GONE
        grid.visibility = if (empty) View.GONE else View.VISIBLE
        updateChrome()
    }

    private fun selectedEntries(): List<Vault.Entry> = all.filter { it.rel in selected }

    private fun glyph(f: File): String = when (typeOf(f)) {
        1 -> "🖼"
        2 -> "🎬"
        3 -> "🎵"
        4 -> "📄"
        else -> if (f.extension.lowercase() == "apk") "📦" else "▫"
    }

    // ---------- aksi ----------

    private fun onItemClick(e: Vault.Entry) {
        endInput()
        if (selecting) {
            toggleSelect(e)
        } else {
            showViewer(e.file)
        }
    }

    private fun onItemLong(e: Vault.Entry) {
        endInput()
        selecting = true
        selected.add(e.rel)
        refilter()
    }

    private fun toggleSelect(e: Vault.Entry) {
        if (!selected.remove(e.rel)) selected.add(e.rel)
        if (selected.isEmpty()) selecting = false
        refilter()
    }

    private fun clearSelection() {
        selecting = false
        selected.clear()
        refilter()
    }

    private fun selectAll() {
        for (e in shown) selected.add(e.rel)
        refilter()
    }

    private fun showViewer(f: File) {
        treeRoot?.visibility = View.GONE
        viewer.view.visibility = View.VISIBLE
        viewer.open(f, shown.map { it.file })
    }

    private fun hideViewer() {
        viewer.stopAll()
        viewer.view.visibility = View.GONE
        treeRoot?.visibility = View.VISIBLE
    }

    private fun runOp(title: String, work: ((String) -> Unit) -> String) {
        if (busy) return
        busy = true
        cancel.set(false)
        selecting = false
        selected.clear()
        setStatus("$title…")
        refilter()
        Thread {
            var msg = ""
            try {
                msg = work { name ->
                    handler.post {
                        if (!disposed) setStatus("$title: $name")
                    }
                }
            } catch (e: Cancelled) {
                msg = "Dibatalkan"
            } catch (e: Exception) {
                msg = "Gagal: ${e.message ?: e.javaClass.simpleName}"
            }
            handler.post {
                busy = false
                if (!disposed) {
                    refresh()
                    setStatus(msg)
                }
            }
        }.start()
    }

    private fun exportSelected(move: Boolean) {
        if (!FileOps.hasStorageAccess(ctx)) {
            setStatus("Butuh izin akses file untuk mengeluarkan. Ketuk lagi setelah memberi izin.")
            requestPermission()
            return
        }
        val items = selectedEntries()
        @Suppress("DEPRECATION")
        val dest = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Brankas")
        runOp(if (move) "Memindahkan keluar" else "Mengeluarkan") { onFile ->
            dest.mkdirs()
            if (!dest.isDirectory) throw IllegalStateException("Tidak bisa membuat ${dest.absolutePath}")
            var n = 0
            for (e in items) {
                if (!e.file.exists()) continue
                if (move) {
                    FileOps.moveTree(e.file, dest, cancel, onFile)
                    Vault.remove(ctx, listOf(e.rel))
                } else {
                    FileOps.copyTree(e.file, dest, cancel, onFile)
                }
                n++
            }
            "$n file ${if (move) "dipindah" else "disalin"} ke Download/Brankas"
        }
    }

    private fun shareSelected() {
        val files = selectedEntries().map { it.file }
        if (!FileOps.shareFiles(ctx, files)) setStatus("Gagal membuka menu bagikan")
    }

    private fun askDelete() {
        val items = selectedEntries()
        if (items.isEmpty()) return
        showConfirm("Hapus ${items.size} file dari Brankas secara permanen?", "Hapus") {
            runOp("Menghapus") { _ ->
                var fail = 0
                for (e in items) {
                    if (!FileOps.deleteTree(e.file)) fail++
                }
                Vault.remove(ctx, items.map { it.rel })
                if (fail == 0) "${items.size} file dihapus" else "$fail file gagal dihapus"
            }
        }
    }

    private fun askRename() {
        val e = selectedEntries().firstOrNull() ?: return
        showInput("Nama baru", e.file.name) { name -> doRename(e, name) }
    }

    private fun doRename(e: Vault.Entry, newName: String) {
        val clean = Vault.sanitize(newName)
        if (clean.isEmpty()) {
            setStatus("Nama tidak valid")
            return
        }
        val dst = File(e.file.parentFile, clean)
        if (dst.exists()) {
            setStatus("Sudah ada: $clean")
            return
        }
        if (e.file.renameTo(dst)) {
            Vault.rename(ctx, e.rel, Vault.relOf(ctx, dst))
            selecting = false
            selected.clear()
            refresh()
            setStatus("Diganti nama menjadi $clean")
        } else {
            setStatus("Gagal mengganti nama")
        }
    }

    private fun showInfoSelected() {
        val items = selectedEntries()
        if (items.isEmpty()) return
        val sb = StringBuilder()
        if (items.size == 1) {
            val e = items[0]
            val dirPart = e.file.parentFile?.relativeTo(Vault.dir(ctx))?.path ?: ""
            sb.append("Nama: ${e.file.name}\n")
            sb.append("Lokasi: Brankas/${dirPart}\n")
            sb.append("Sumber: ${e.source}")
            if (e.pkg.isNotEmpty()) sb.append(" (${e.pkg})")
            sb.append("\n")
            sb.append("Ditambahkan: ${dateFmt.format(Date(e.addedAt))}\n")
            sb.append("Diubah: ${dateFmt.format(Date(e.mtime))}\n")
            sb.append("Ukuran: ${FileOps.formatSize(e.size)}")
        } else {
            var total = 0L
            for (e in items) total += e.size
            val src = items.map { it.source }.distinct().size
            sb.append("${items.size} file dipilih\n")
            sb.append("Total: ${FileOps.formatSize(total)} · $src sumber")
        }
        showInfo(sb.toString())
    }

    private fun cycleSort() {
        sortMode = (sortMode + 1) % sortLabels.size
        Prefs.setBkSort(ctx, sortMode)
        refilter()
    }

    private fun cycleType() {
        typeFilter = (typeFilter + 1) % typeLabels.size
        refilter()
    }

    private fun cycleSource() {
        val sources = all.map { it.source }.distinct().sorted()
        if (sources.isEmpty()) return
        val cur = sourceFilter
        val idx = if (cur == null) -1 else sources.indexOf(cur)
        sourceFilter = if (idx + 1 >= sources.size) null else sources[idx + 1]
        refilter()
    }

    private fun toggleView() {
        gridMode = !gridMode
        Prefs.setBkGrid(ctx, gridMode)
        grid.adapter = adapter
        refilter()
    }

    // ---------- bar sebaris ----------

    private fun hideBar() {
        endInput()
        inputView = null
        infoView = null
        infoToken++
        barHost.removeAllViews()
        barHost.visibility = View.GONE
    }

    private fun showConfirm(msg: String, okLabel: String, ok: () -> Unit) {
        hideBar()
        barHost.visibility = View.VISIBLE
        val row = LinearLayout(ctx)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        val tv = TextView(ctx)
        tv.text = msg
        tv.setTextColor(p.display)
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        row.addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(chip(okLabel, true) {
            hideBar()
            ok()
        }, chipLp())
        row.addView(chip("Batal", false) { hideBar() }, chipLp())
        barHost.addView(row)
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

    private fun showSearch() {
        hideBar()
        barHost.visibility = View.VISIBLE
        val row = LinearLayout(ctx)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        val et = EditText(ctx)
        et.hint = "Cari nama file atau sumber"
        et.setHintTextColor(p.displaySub)
        et.setText(query)
        et.setSelection(query.length)
        styleInput(et)
        et.doAfterTextChanged {
            query = it?.toString() ?: ""
            refilter()
        }
        et.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                endInput()
                true
            } else {
                false
            }
        }
        inputView = et
        row.addView(et, LinearLayout.LayoutParams(0, dp(34), 1f))
        row.addView(chip("Tutup", false) {
            query = ""
            hideBar()
            refilter()
        }, chipLp())
        barHost.addView(row)
        beginInput()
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

    private fun showInfo(text: String) {
        hideBar()
        barHost.visibility = View.VISIBLE
        val row = LinearLayout(ctx)
        row.orientation = LinearLayout.HORIZONTAL
        val tv = TextView(ctx)
        tv.text = text
        tv.setTextColor(p.display)
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        infoView = tv
        row.addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(chip("Tutup", false) { hideBar() }, chipLp())
        barHost.addView(row)
    }

    // ---------- UI ----------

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

    private fun updateChrome() {
        toolbar.removeAllViews()
        fun add(label: String, action: () -> Unit) {
            toolbar.addView(chip(label, false) {
                endInput()
                action()
            }, chipLp())
        }
        if (busy) {
            add("■ Batal") { cancel.set(true) }
        } else if (selecting) {
            add("Info") { showInfoSelected() }
            if (selected.size == 1) add("Nama") { askRename() }
            add("Keluarkan") { exportSelected(false) }
            add("Pindah keluar") { exportSelected(true) }
            add("Bagikan") { shareSelected() }
            add("Hapus") { askDelete() }
            add("Semua") { selectAll() }
            add("Batal") { clearSelection() }
        } else {
            add(if (gridMode) "▦ Grid" else "☰ Daftar") { toggleView() }
            add("Urut: ${sortLabels[sortMode]}") { cycleSort() }
            add("Tipe: ${typeLabels[typeFilter]}") { cycleType() }
            val sf = sourceFilter
            add("Sumber: ${if (sf == null) "Semua" else if (sf.length > 10) sf.substring(0, 10) + "…" else sf}") { cycleSource() }
            add(if (query.isEmpty()) "🔍" else "🔍 \"$query\"") { showSearch() }
            add("↻") { refresh() }
        }
    }

    private fun build(): View {
        val root = LinearLayout(ctx)
        root.orientation = LinearLayout.VERTICAL

        summaryView.gravity = Gravity.CENTER_VERTICAL
        summaryView.setTextColor(p.displaySub)
        summaryView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        summaryView.maxLines = 1
        summaryView.ellipsize = TextUtils.TruncateAt.END
        summaryView.setPadding(dp(4), 0, dp(4), 0)
        root.addView(summaryView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(26)))

        val scroll = HorizontalScrollView(ctx)
        scroll.isHorizontalScrollBarEnabled = false
        toolbar.orientation = LinearLayout.HORIZONTAL
        scroll.addView(toolbar, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(36)))

        barHost.orientation = LinearLayout.VERTICAL
        barHost.visibility = View.GONE
        barHost.setPadding(dp(4), dp(2), dp(4), dp(2))
        root.addView(barHost, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        emptyText.gravity = Gravity.CENTER
        emptyText.setTextColor(p.displaySub)
        emptyText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        emptyText.visibility = View.GONE
        root.addView(emptyText, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        grid.numColumns = if (gridMode) 3 else 1
        grid.verticalSpacing = dp(4)
        grid.horizontalSpacing = dp(4)
        grid.stretchMode = GridView.STRETCH_COLUMN_WIDTH
        grid.selector = ColorDrawable(0x00000000)
        grid.overScrollMode = View.OVER_SCROLL_NEVER
        grid.adapter = adapter
        grid.setOnItemClickListener { _, _, pos, _ ->
            if (pos in shown.indices) onItemClick(shown[pos])
        }
        grid.setOnItemLongClickListener { _, _, pos, _ ->
            if (pos in shown.indices) onItemLong(shown[pos])
            true
        }
        root.addView(grid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        status.gravity = Gravity.CENTER
        status.setTextColor(p.displaySub)
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
        status.maxLines = 2
        status.ellipsize = TextUtils.TruncateAt.END
        root.addView(status, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        treeRoot = root
        val frame = FrameLayout(ctx)
        frame.addView(root, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        viewer.view.visibility = View.GONE
        frame.addView(viewer.view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        return frame
    }

    // ---------- thumbnail ----------

    private fun makeThumbView(): FrameLayout {
        val fl = FrameLayout(ctx)
        fl.background = round(p.funcBg, dp(8).toFloat())
        fl.outlineProvider = ViewOutlineProvider.BACKGROUND
        fl.clipToOutline = true
        val gl = TextView(ctx)
        gl.gravity = Gravity.CENTER
        gl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
        fl.addView(gl, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val iv = ImageView(ctx)
        iv.scaleType = ImageView.ScaleType.CENTER_CROP
        fl.addView(iv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val ck = TextView(ctx)
        ck.gravity = Gravity.CENTER
        ck.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        ck.setTextColor(p.opFg)
        ck.background = round(p.opBg, dp(9).toFloat())
        val clp = FrameLayout.LayoutParams(dp(20), dp(20), Gravity.TOP or Gravity.END)
        clp.setMargins(0, dp(3), dp(3), 0)
        fl.addView(ck, clp)
        return fl
    }

    private fun bindThumb(fl: FrameLayout, e: Vault.Entry, px: Int, isSel: Boolean) {
        val gl = fl.getChildAt(0) as TextView
        val iv = fl.getChildAt(1) as ImageView
        val ck = fl.getChildAt(2) as TextView
        gl.text = glyph(e.file)
        gl.visibility = View.VISIBLE
        iv.setImageDrawable(null)
        val t = typeOf(e.file)
        val key = e.file.absolutePath + "|" + e.mtime
        iv.tag = key
        if (t == 1 || t == 2) {
            val c = cache.get(key)
            if (c != null) {
                iv.setImageBitmap(c)
                gl.visibility = View.GONE
            } else {
                try {
                    exec.execute {
                        val b = makeThumbBitmap(e.file, t, px)
                        if (b != null) {
                            cache.put(key, b)
                            handler.post {
                                if (!disposed && iv.tag == key) {
                                    iv.setImageBitmap(b)
                                    gl.visibility = View.GONE
                                }
                            }
                        }
                    }
                } catch (ex: Exception) {
                }
            }
        }
        if (selecting) {
            ck.visibility = View.VISIBLE
            ck.text = if (isSel) "✓" else ""
            ck.alpha = if (isSel) 1f else 0.35f
        } else {
            ck.visibility = View.GONE
        }
    }

    private fun makeThumbBitmap(f: File, t: Int, px: Int): Bitmap? {
        return try {
            if (t == 1) {
                val o1 = BitmapFactory.Options()
                o1.inJustDecodeBounds = true
                BitmapFactory.decodeFile(f.absolutePath, o1)
                var sample = 1
                while (o1.outWidth / (sample * 2) >= px && o1.outHeight / (sample * 2) >= px) sample *= 2
                val o2 = BitmapFactory.Options()
                o2.inSampleSize = sample
                BitmapFactory.decodeFile(f.absolutePath, o2)
            } else {
                @Suppress("DEPRECATION")
                ThumbnailUtils.createVideoThumbnail(f.absolutePath, MediaStore.Images.Thumbnails.MINI_KIND)
            }
        } catch (e: Throwable) {
            null
        }
    }

    // ---------- sel daftar / grid ----------

    private fun makeListCell(): View {
        val row = LinearLayout(ctx)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(dp(4), dp(4), dp(4), dp(4))
        row.addView(makeThumbView(), LinearLayout.LayoutParams(dp(46), dp(46)))
        val col = LinearLayout(ctx)
        col.orientation = LinearLayout.VERTICAL
        val name = TextView(ctx)
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        name.maxLines = 1
        name.ellipsize = TextUtils.TruncateAt.MIDDLE
        col.addView(name, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val meta = TextView(ctx)
        meta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
        meta.maxLines = 1
        meta.ellipsize = TextUtils.TruncateAt.END
        col.addView(meta, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val src = TextView(ctx)
        src.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
        src.maxLines = 1
        src.ellipsize = TextUtils.TruncateAt.END
        col.addView(src, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val clp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        clp.leftMargin = dp(8)
        row.addView(col, clp)
        return row
    }

    private fun makeGridCell(): View {
        val col = LinearLayout(ctx)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(dp(3), dp(3), dp(3), dp(3))
        col.addView(makeThumbView(), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(72)))
        val name = TextView(ctx)
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
        name.maxLines = 2
        name.ellipsize = TextUtils.TruncateAt.MIDDLE
        name.gravity = Gravity.CENTER
        col.addView(name, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val src = TextView(ctx)
        src.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
        src.maxLines = 1
        src.ellipsize = TextUtils.TruncateAt.END
        src.gravity = Gravity.CENTER
        col.addView(src, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return col
    }

    private inner class ItemAdapter : BaseAdapter() {
        override fun getCount(): Int = shown.size
        override fun getItem(position: Int): Any = shown[position]
        override fun getItemId(position: Int): Long = position.toLong()
        override fun getViewTypeCount(): Int = 2
        override fun getItemViewType(position: Int): Int = if (gridMode) 1 else 0

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val e = shown[position]
            val isSel = e.rel in selected
            val bgColor = if (isSel) p.funcBg else 0
            if (gridMode) {
                val v = (convertView ?: makeGridCell()) as LinearLayout
                v.setBackgroundColor(bgColor)
                bindThumb(v.getChildAt(0) as FrameLayout, e, dp(72), isSel)
                val name = v.getChildAt(1) as TextView
                val src = v.getChildAt(2) as TextView
                name.text = e.file.name
                name.setTextColor(p.display)
                src.text = e.source
                src.setTextColor(p.displaySub)
                return v
            }
            val v = (convertView ?: makeListCell()) as LinearLayout
            v.setBackgroundColor(bgColor)
            bindThumb(v.getChildAt(0) as FrameLayout, e, dp(46), isSel)
            val col = v.getChildAt(1) as LinearLayout
            val name = col.getChildAt(0) as TextView
            val meta = col.getChildAt(1) as TextView
            val src = col.getChildAt(2) as TextView
            name.text = e.file.name
            name.setTextColor(p.display)
            meta.text = FileOps.formatSize(e.size) + " · " + dateFmt.format(Date(e.addedAt))
            meta.setTextColor(p.displaySub)
            src.text = "dari: ${e.source}"
            src.setTextColor(p.funcFg)
            return v
        }
    }
}
