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
import java.io.BufferedOutputStream
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import android.media.MediaMetadataRetriever
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Tab Brankas: semua file di memori internal aplikasi, dengan atribut aplikasi pengirim.
 * Tampilan daftar/grid, thumbnail, sortir, filter tipe & sumber, cari, pilih ganda,
 * tag, koleksi, favorit, folder virtual, duplikat, sampah 7 hari, hapus aman, dan penampil bawaan.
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

    private val sortLabels = arrayOf("Terbaru", "Terlama", "Nama ↑", "Nama ↓", "Ukuran ↓", "Ukuran ↑", "Sumber", "Tipe")
    private val typeLabels = arrayOf("Semua", "Gambar", "Video", "Audio", "Dokumen", "Lainnya")
    private val imageExt = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic")
    private val videoExt = setOf("mp4", "mkv", "3gp", "webm", "mov", "avi")
    private val audioExt = setOf("mp3", "wav", "ogg", "m4a", "aac", "flac", "opus")
    private val docExt = setOf(
        "txt", "md", "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "csv", "rtf", "json", "xml", "html", "htm"
    )

    private class Folder(val key: String, val label: String, val count: Int)

    private val groupLabels = arrayOf("Tanpa", "Sumber", "Bulan", "Koleksi")
    private val viewLabels = arrayOf("☰ Daftar", "▦ Grid 3", "▦ Grid 5", "▦ Grid 6")
    private val viewCols = intArrayOf(1, 3, 5, 6)

    private var all: List<Vault.Entry> = emptyList()
    private var shown: List<Vault.Entry> = emptyList()
    private var rows: List<Any> = emptyList()
    private val pageSizes = intArrayOf(50, 100, 200, 0)
    private var pageSize = Prefs.sp(ctx).getInt("bk_pagesize", 100).let { if (it in pageSizes) it else 100 }
    private var page = 0
    private var pageCount = 1
    private var totalRows = 0
    private var lastSig = ""
    private val pager = LinearLayout(ctx)
    private var viewMode = Prefs.bkView(ctx)
    private var sortMode = Prefs.bkSort(ctx)
    private var typeFilter = 0
    private var sourceFilter: String? = null
    private var tagFilter: String? = null
    private var favOnly = false
    var onShareFolder: ((File, String) -> Unit)? = null
    private var groupBy = 0
    private var groupValue: String? = null
    private var dupMode = false
    private var dupIndex: Map<String, Int> = emptyMap()
    private var trashMode = false
    private var privacy = false
    private var trashCount = 0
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
        Thread {
            try {
                VaultTrash.purgeExpired(ctx)
            } catch (e: Exception) {
            }
            handler.post {
                if (!disposed) refresh()
            }
        }.start()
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
        if (inputActive || barHost.visibility == View.VISIBLE) {
            hideBar()
            return true
        }
        if (selecting) {
            clearSelection()
            return true
        }
        if (groupValue != null) {
            groupValue = null
            refilter()
            return true
        }
        if (dupMode) {
            dupMode = false
            refilter()
            return true
        }
        if (trashMode) {
            setTrashMode(false)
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

    private fun setTrashMode(on: Boolean) {
        trashMode = on
        dupMode = false
        groupValue = null
        selecting = false
        selected.clear()
        sourceFilter = null
        tagFilter = null
        refresh()
    }

    fun refresh() {
        all = if (trashMode) {
            VaultTrash.list(ctx).map {
                Vault.Entry(
                    it.file, it.file.name, it.file.length(), it.file.lastModified(),
                    if (it.label.isEmpty()) Vault.NO_SOURCE else it.label, it.pkg, it.deletedAt,
                    it.attr?.tags ?: emptyList(), it.attr?.coll ?: "", it.attr?.fav ?: false
                )
            }
        } else {
            Vault.listAll(ctx)
        }
        trashCount = if (trashMode) all.size else try {
            VaultTrash.list(ctx).size
        } catch (e: Exception) {
            0
        }
        val rels = all.map { it.rel }.toSet()
        selected.retainAll { it in rels }
        if (selected.isEmpty()) selecting = false
        val sf = sourceFilter
        if (sf != null && all.none { it.source == sf }) sourceFilter = null
        val tf = tagFilter
        if (tf != null && all.none { tf in it.tags }) tagFilter = null
        refilter()
    }

    private fun groupKey(e: Vault.Entry): String = when (groupBy) {
        1 -> e.source
        2 -> SimpleDateFormat("yyyy-MM", Locale.US).format(Date(e.addedAt))
        3 -> e.coll
        else -> ""
    }

    private fun groupLabel(key: String): String = when (groupBy) {
        2 -> try {
            val d = SimpleDateFormat("yyyy-MM", Locale.US).parse(key)
            SimpleDateFormat("MMMM yyyy", Locale.getDefault()).format(d!!)
        } catch (e: Exception) {
            key
        }
        3 -> if (key.isEmpty()) "(Tanpa koleksi)" else key
        else -> key
    }

    private fun refilter() {
        val q = query.trim().lowercase()
        val sf = sourceFilter
        val tf = tagFilter
        val gv = groupValue

        // kelompok kembar yang masih punya >= 2 anggota
        val dupGroups = HashMap<Int, Int>()
        if (dupMode) {
            for (e in all) {
                val g = dupIndex[e.rel] ?: continue
                dupGroups[g] = (dupGroups[g] ?: 0) + 1
            }
        }

        var l = all.filter { e ->
            (typeFilter == 0 || typeOf(e.file) == typeFilter) &&
                (sf == null || e.source == sf) &&
                (tf == null || tf in e.tags) &&
                (!favOnly || e.fav) &&
                (q.isEmpty() || e.file.name.lowercase().contains(q) || e.source.lowercase().contains(q) ||
                    e.tags.any { it.contains(q) } || e.coll.lowercase().contains(q)) &&
                (!dupMode || ((dupIndex[e.rel] ?: -1) >= 0 && (dupGroups[dupIndex[e.rel] ?: -1] ?: 0) >= 2))
        }
        val folderMode = groupBy != 0 && gv == null && !dupMode && !trashMode
        val base = l
        if (gv != null && !dupMode && !trashMode) l = l.filter { groupKey(it) == gv }

        val sorted = when (sortMode) {
            0 -> l.sortedByDescending { it.addedAt }
            1 -> l.sortedBy { it.addedAt }
            2 -> l.sortedBy { it.file.name.lowercase() }
            3 -> l.sortedByDescending { it.file.name.lowercase() }
            4 -> l.sortedByDescending { it.size }
            5 -> l.sortedBy { it.size }
            6 -> l.sortedWith(compareBy<Vault.Entry>({ it.source.lowercase() }, { it.file.name.lowercase() }))
            else -> l.sortedWith(compareBy<Vault.Entry>({ typeOf(it.file) }, { it.file.name.lowercase() }))
        }
        shown = if (dupMode) {
            sorted.sortedWith(compareBy<Vault.Entry>({ dupIndex[it.rel] ?: 0 }, { it.addedAt }))
        } else if (trashMode) {
            sorted
        } else {
            // yang disematkan (favorit) tampil di atas
            sorted.filter { it.fav } + sorted.filter { !it.fav }
        }

        val fullRows: List<Any> = if (folderMode) {
            val groups = LinkedHashMap<String, Int>()
            for (e in base) {
                val k = groupKey(e)
                groups[k] = (groups[k] ?: 0) + 1
            }
            val fl = groups.map { Folder(it.key, groupLabel(it.key), it.value) }
            if (groupBy == 2) fl.sortedByDescending { it.key } else fl.sortedBy { it.label.lowercase() }
        } else {
            shown
        }
        val sig = listOf(query, typeFilter, sourceFilter, tagFilter, favOnly, groupBy, groupValue, sortMode, dupMode, trashMode).toString()
        if (sig != lastSig) {
            page = 0
            lastSig = sig
        }
        totalRows = fullRows.size
        pageCount = if (pageSize <= 0) 1 else maxOf(1, (totalRows + pageSize - 1) / pageSize)
        if (page >= pageCount) page = pageCount - 1
        if (page < 0) page = 0
        rows = if (pageSize <= 0) fullRows else fullRows.subList(page * pageSize, minOf(totalRows, (page + 1) * pageSize))

        grid.numColumns = viewCols[viewMode]
        adapter.notifyDataSetChanged()

        var total = 0L
        for (e in all) total += e.size
        val sources = all.map { it.source }.distinct().size
        val sb = StringBuilder()
        if (trashMode) {
            sb.append("🗑 Sampah: ${all.size} file · ${FileOps.formatSize(total)} · dihapus otomatis setelah ${VaultTrash.KEEP_DAYS} hari")
        } else {
            sb.append("${all.size} file · ${FileOps.formatSize(total)} · $sources sumber")
            if (gv != null) sb.append(" · 📂 ").append(groupLabel(gv))
            if (dupMode) sb.append(" · kembar: ${shown.size} file")
            else if (shown.size != all.size && !folderMode) sb.append(" · ${shown.size} tampil")
        }
        summaryView.text = sb.toString()
        val empty = rows.isEmpty()
        emptyText.text = when {
            trashMode -> "Sampah kosong."
            dupMode -> "Tidak ada file kembar."
            all.isEmpty() -> "Brankas kosong.\nBagikan file dari aplikasi lain ke \"Overlay Calc\",\natau salin dari tab File (→ Brankas)."
            else -> "Tidak ada file yang cocok dengan filter."
        }
        emptyText.visibility = if (empty) View.VISIBLE else View.GONE
        grid.visibility = if (empty) View.GONE else View.VISIBLE
        updatePager()
        updateChrome()
    }

    private fun updatePager() {
        pager.removeAllViews()
        if (totalRows <= pageSizes[0]) {
            pager.visibility = View.GONE
            return
        }
        pager.visibility = View.VISIBLE
        pager.addView(chip("⏮", false) { goPage(0) }, chipLp())
        pager.addView(chip("‹", false) { goPage(page - 1) }, chipLp())
        pager.addView(chip("Hal ${page + 1}/$pageCount", true) { }, chipLp())
        pager.addView(chip("›", false) { goPage(page + 1) }, chipLp())
        pager.addView(chip("⏭", false) { goPage(pageCount - 1) }, chipLp())
        pager.addView(chip(if (pageSize <= 0) "Semua/hal" else "$pageSize/hal", false) { cyclePageSize() }, chipLp())
    }

    private fun goPage(n: Int) {
        val t = n.coerceIn(0, pageCount - 1)
        if (t == page) return
        page = t
        refilter()
        grid.setSelection(0)
    }

    private fun cyclePageSize() {
        val i = pageSizes.indexOf(pageSize)
        pageSize = pageSizes[(i + 1) % pageSizes.size]
        Prefs.sp(ctx).edit().putInt("bk_pagesize", pageSize).apply()
        page = 0
        refilter()
        grid.setSelection(0)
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

    private fun onRowClick(row: Any) {
        endInput()
        if (row is Folder) {
            groupValue = row.key
            refilter()
            return
        }
        val e = row as Vault.Entry
        if (selecting) toggleSelect(e) else showViewer(e.file)
    }

    private fun onRowLong(row: Any) {
        endInput()
        if (row !is Vault.Entry) return
        selecting = true
        selected.add(row.rel)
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
        selecting = selected.isNotEmpty()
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

    /** Hapus biasa: pindah ke Sampah (7 hari). */
    private fun trashSelected() {
        val items = selectedEntries()
        if (items.isEmpty()) return
        runOp("Memindahkan ke Sampah") { onFile ->
            var fail = 0
            for (e in items) {
                onFile(e.file.name)
                val ok = VaultTrash.trash(
                    ctx, e.file, e.rel, e.source, e.pkg, e.addedAt, VaultMeta.Attr(e.tags, e.coll, e.fav)
                )
                if (ok) Vault.remove(ctx, listOf(e.rel)) else fail++
            }
            if (fail == 0) "${items.size} file ke Sampah (otomatis dihapus ${VaultTrash.KEEP_DAYS} hari)" else "$fail file gagal"
        }
    }

    /** Hapus aman: timpa isi dengan data acak lalu hapus permanen. */
    private fun askShred() {
        val items = selectedEntries()
        if (items.isEmpty()) return
        showConfirm("Hapus aman ${items.size} file? Isi ditimpa data acak dan TIDAK bisa dikembalikan.", "Hapus aman") {
            runOp("Hapus aman") { onFile ->
                if (trashMode) {
                    VaultTrash.purge(ctx, items.map { it.rel }, cancel)
                } else {
                    for (e in items) {
                        onFile(e.file.name)
                        VaultTrash.shred(e.file, cancel)
                    }
                    Vault.remove(ctx, items.map { it.rel })
                }
                "${items.size} file dihapus aman"
            }
        }
    }

    private fun restoreSelected() {
        val items = selectedEntries()
        if (items.isEmpty()) return
        runOp("Memulihkan") { onFile ->
            var ok = 0
            for (e in items) {
                onFile(e.file.name)
                if (VaultTrash.restore(ctx, e.rel) != null) ok++
            }
            "$ok dari ${items.size} file dipulihkan"
        }
    }

    private fun askEmptyTrash() {
        if (all.isEmpty()) return
        showConfirm("Kosongkan Sampah (${all.size} file) secara aman?", "Kosongkan") {
            val names = all.map { it.rel }
            runOp("Mengosongkan Sampah") { _ ->
                VaultTrash.purge(ctx, names, cancel)
                "Sampah dikosongkan"
            }
        }
    }

    private fun askRename() {
        val items = selectedEntries()
        val e = items.firstOrNull() ?: return
        if (items.size == 1) {
            showInput("Nama baru", e.file.name) { name -> doRename(e, name) }
        } else {
            showInput("Pola nama ${items.size} file: {sumber} {tanggal} {no} {nama}", "{sumber}_{no}") { pat ->
                doBulkRename(items, pat)
            }
        }
    }

    private fun doBulkRename(items: List<Vault.Entry>, pattern: String) {
        if (pattern.isBlank()) {
            setStatus("Pola kosong")
            return
        }
        val ordered = items.sortedBy { it.addedAt }
        val digits = maxOf(2, ordered.size.toString().length)
        runOp("Mengganti nama") { onFile ->
            var ok = 0
            val fmt = SimpleDateFormat("yyyyMMdd", Locale.US)
            for ((i, e) in ordered.withIndex()) {
                onFile(e.file.name)
                val ext = if (e.file.extension.isEmpty()) "" else "." + e.file.extension
                val base = pattern
                    .replace("{sumber}", e.source)
                    .replace("{tanggal}", fmt.format(Date(e.addedAt)))
                    .replace("{no}", (i + 1).toString().padStart(digits, '0'))
                    .replace("{nama}", e.file.nameWithoutExtension)
                val name = Vault.sanitize(base + ext)
                if (name == e.file.name) continue
                val dst = FileOps.uniqueTarget(e.file.parentFile ?: continue, name)
                val old = e.rel
                if (e.file.renameTo(dst)) {
                    Vault.rename(ctx, old, Vault.relOf(ctx, dst))
                    ok++
                }
            }
            "$ok dari ${ordered.size} file diganti nama"
        }
    }

    private fun doRename(e: Vault.Entry, newName: String) {
        val clean = Vault.sanitize(newName)
        if (newName.isEmpty()) {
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

    private fun askTags() {
        val items = selectedEntries()
        if (items.isEmpty()) return
        val rels = items.map { it.rel }
        if (items.size == 1) {
            showInput("Tag (pisahkan koma/spasi)", items[0].tags.joinToString(" ")) { t ->
                val tags = VaultMeta.parseTags(t)
                VaultMeta.update(ctx, rels) { a -> VaultMeta.Attr(tags, a.coll, a.fav) }
                clearSelection()
                refresh()
                setStatus(if (tags.isEmpty()) "Tag dihapus" else "Tag: " + tags.joinToString(" ") { "#$it" })
            }
        } else {
            showInput("Tambah tag ke ${items.size} file", "") { t ->
                val add = VaultMeta.parseTags(t)
                VaultMeta.update(ctx, rels) { a ->
                    VaultMeta.Attr((a.tags + add).distinct().take(12), a.coll, a.fav)
                }
                clearSelection()
                refresh()
                setStatus("Tag ditambahkan")
            }
        }
    }

    private fun askCollection() {
        val items = selectedEntries()
        if (items.isEmpty()) return
        val rels = items.map { it.rel }
        val initial = if (items.size == 1) items[0].coll else ""
        showInput("Koleksi (kosongkan untuk melepas)", initial) { name ->
            val c = name.trim()
            VaultMeta.update(ctx, rels) { a -> VaultMeta.Attr(a.tags, c, a.fav) }
            clearSelection()
            refresh()
            setStatus(if (c.isEmpty()) "Dilepas dari koleksi" else "Masuk koleksi: $c")
        }
    }

    private fun toggleFavSelected() {
        val items = selectedEntries()
        if (items.isEmpty()) return
        val makeFav = !items.all { it.fav }
        VaultMeta.update(ctx, items.map { it.rel }) { a -> VaultMeta.Attr(a.tags, a.coll, makeFav) }
        clearSelection()
        refresh()
        setStatus(if (makeFav) "Disematkan ★" else "Sematan dilepas")
    }

    private fun showInfoSelected() {
        val items = selectedEntries()
        if (items.isEmpty()) return
        val sb = StringBuilder()
        if (items.size == 1) {
            val e = items[0]
            val dirPart = if (trashMode) "Sampah" else
                "Brankas/" + (e.file.parentFile?.relativeTo(Vault.dir(ctx))?.path ?: "")
            sb.append("Nama: ${e.file.name}\n")
            sb.append("Lokasi: $dirPart\n")
            sb.append("Sumber: ${e.source}")
            if (e.pkg.isNotEmpty()) sb.append(" (${e.pkg})")
            sb.append("\n")
            sb.append("${if (trashMode) "Dihapus" else "Ditambahkan"}: ${dateFmt.format(Date(e.addedAt))}\n")
            sb.append("Diubah: ${dateFmt.format(Date(e.mtime))}\n")
            if (e.coll.isNotEmpty()) sb.append("Koleksi: ${e.coll}\n")
            if (e.tags.isNotEmpty()) sb.append("Tag: ${e.tags.joinToString(" ") { "#$it" }}\n")
            if (e.fav) sb.append("★ Disematkan\n")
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

    private fun cycleTag() {
        val tags = all.flatMap { it.tags }.distinct().sorted()
        if (tags.isEmpty()) {
            setStatus("Belum ada tag. Pilih file lalu ketuk 🏷 Tag.")
            return
        }
        val cur = tagFilter
        val idx = if (cur == null) -1 else tags.indexOf(cur)
        tagFilter = if (idx + 1 >= tags.size) null else tags[idx + 1]
        refilter()
    }

    private fun cycleGroup() {
        groupBy = (groupBy + 1) % groupLabels.size
        groupValue = null
        refilter()
    }

    private fun cycleView() {
        viewMode = (viewMode + 1) % viewLabels.size
        Prefs.setBkView(ctx, viewMode)
        grid.adapter = adapter
        refilter()
    }

    // ---------- fitur tambahan ----------

    private fun mediaOf(f: File): Boolean = typeOf(f) in 1..3

    private fun playAll() {
        val first = shown.firstOrNull { mediaOf(it.file) }
        if (first == null) {
            setStatus("Tidak ada gambar, video, atau audio untuk diputar")
            return
        }
        treeRoot?.visibility = View.GONE
        viewer.view.visibility = View.VISIBLE
        viewer.openAutoplay(first.file, shown.map { it.file })
    }

    private fun showStats() {
        val names = arrayOf("", "Gambar", "Video", "Audio", "Dokumen", "Lainnya")
        val cnt = IntArray(6)
        val sz = LongArray(6)
        var total = 0L
        for (e in all) {
            val t = typeOf(e.file)
            cnt[t]++
            sz[t] += e.size
            total += e.size
        }
        val sb = StringBuilder()
        sb.append("${all.size} file · ${FileOps.formatSize(total)}\n")
        for (t in 1..5) if (cnt[t] > 0) sb.append("${names[t]}: ${cnt[t]} (${FileOps.formatSize(sz[t])})\n")
        val bySource = all.groupBy { it.source }.map { Pair(it.key, it.value.sumOf { e -> e.size }) }
            .sortedByDescending { it.second }.take(4)
        if (bySource.isNotEmpty()) {
            sb.append("Sumber terbesar: ")
            sb.append(bySource.joinToString(", ") { "${it.first} ${FileOps.formatSize(it.second)}" })
            sb.append("\n")
        }
        val favs = all.count { it.fav }
        val tagged = all.count { it.tags.isNotEmpty() }
        sb.append("★ $favs · bertag $tagged · Sampah $trashCount")
        showInfo(sb.toString())
    }

    private fun showInfoFull() {
        val e = selectedEntries().firstOrNull() ?: return
        showInfoSelected()
        val base = infoView?.text?.toString() ?: return
        val tok = infoToken
        infoView?.text = base + "\nMenghitung hash…"
        try {
            exec.execute {
                val sb = StringBuilder()
                val f = e.file
                val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase())
                sb.append("Tipe: ${mime ?: "tidak diketahui"}\n")
                try {
                    val t = typeOf(f)
                    if (t == 1) {
                        val o = BitmapFactory.Options()
                        o.inJustDecodeBounds = true
                        BitmapFactory.decodeFile(f.absolutePath, o)
                        if (o.outWidth > 0) sb.append("Dimensi: ${o.outWidth}×${o.outHeight}\n")
                    } else if (t == 2 || t == 3) {
                        val mr = MediaMetadataRetriever()
                        try {
                            mr.setDataSource(f.absolutePath)
                            val d = mr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                            if (d != null) {
                                val s = d / 1000
                                sb.append("Durasi: ${s / 60}:${(s % 60).toString().padStart(2, '0')}\n")
                            }
                            val w = mr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                            val h = mr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                            if (w != null && h != null) sb.append("Dimensi: $w×$h\n")
                        } finally {
                            mr.release()
                        }
                    }
                } catch (ex: Exception) {
                }
                try {
                    if (f.length() <= 300L * 1024 * 1024) sb.append("SHA-256: ${sha256(f)}") else sb.append("SHA-256 dilewati (file besar)")
                } catch (ex: Exception) {
                    sb.append("SHA-256 gagal")
                }
                handler.post {
                    if (!disposed && tok == infoToken) infoView?.text = base + "\n" + sb.toString()
                }
            }
        } catch (ex: Exception) {
        }
    }

    private fun exportZip() {
        if (!FileOps.hasStorageAccess(ctx)) {
            setStatus("Butuh izin akses file untuk membuat ZIP. Ketuk lagi setelah memberi izin.")
            requestPermission()
            return
        }
        val items = selectedEntries()
        if (items.isEmpty()) return
        @Suppress("DEPRECATION")
        val destDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Brankas")
        runOp("Membuat ZIP") { onFile ->
            destDir.mkdirs()
            if (!destDir.isDirectory) throw IllegalStateException("Tidak bisa membuat ${destDir.absolutePath}")
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val zip = File(destDir, "brankas_$stamp.zip")
            val used = HashSet<String>()
            var n = 0
            try {
                ZipOutputStream(BufferedOutputStream(FileOutputStream(zip))).use { zo ->
                    val buf = ByteArray(64 * 1024)
                    for (e in items) {
                        if (cancel.get()) throw Cancelled()
                        if (!e.file.isFile) continue
                        onFile(e.file.name)
                        var entryName = e.source + "/" + e.file.name
                        var k = 1
                        while (!used.add(entryName)) {
                            entryName = e.source + "/" + e.file.nameWithoutExtension + "_" + k +
                                (if (e.file.extension.isEmpty()) "" else "." + e.file.extension)
                            k++
                        }
                        val ze = ZipEntry(entryName)
                        ze.time = e.mtime
                        zo.putNextEntry(ze)
                        FileInputStream(e.file).use { input ->
                            while (true) {
                                if (cancel.get()) throw Cancelled()
                                val r = input.read(buf)
                                if (r < 0) break
                                zo.write(buf, 0, r)
                            }
                        }
                        zo.closeEntry()
                        n++
                    }
                }
            } catch (c: Cancelled) {
                zip.delete()
                throw c
            }
            "$n file → Download/Brankas/${zip.name} (${FileOps.formatSize(zip.length())})"
        }
    }

    // ---------- duplikat ----------

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(f).use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                if (cancel.get()) throw Cancelled()
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { String.format(Locale.US, "%02x", it.toInt() and 0xFF) }
    }

    private fun scanDuplicates() {
        val list = all
        runOp("Memindai duplikat") { onFile ->
            val bySize = list.filter { it.size > 0 }.groupBy { it.size }.filter { it.value.size > 1 }
            val idx = HashMap<String, Int>()
            var groups = 0
            var files = 0
            for ((_, same) in bySize) {
                val byHash = HashMap<String, MutableList<Vault.Entry>>()
                for (e in same) {
                    onFile(e.file.name)
                    byHash.getOrPut(sha256(e.file)) { ArrayList() }.add(e)
                }
                for ((_, g) in byHash) {
                    if (g.size < 2) continue
                    for (e in g) idx[e.rel] = groups
                    groups++
                    files += g.size
                }
            }
            dupIndex = idx
            dupMode = groups > 0
            if (groups > 0) "$groups grup kembar ($files file). Ketuk \"Pilih kelebihan\" lalu hapus." else "Tidak ada duplikat"
        }
    }

    private fun selectExtras() {
        val byGroup = shown.groupBy { dupIndex[it.rel] ?: -1 }
        for ((g, members) in byGroup) {
            if (g < 0) continue
            val keep = members.minByOrNull { it.addedAt }
            for (m in members) if (m !== keep) selected.add(m.rel)
        }
        selecting = selected.isNotEmpty()
        refilter()
        setStatus("${selected.size} salinan dipilih (yang tertua dipertahankan)")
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
        fun add(label: String, accent: Boolean = false, action: () -> Unit) {
            toolbar.addView(chip(label, accent) {
                endInput()
                action()
            }, chipLp())
        }
        if (busy) {
            add("■ Batal") { cancel.set(true) }
        } else if (selecting && trashMode) {
            add("Info") { showInfoSelected() }
            add("↩ Pulihkan", true) { restoreSelected() }
            add("Hapus aman") { askShred() }
            add("Semua") { selectAll() }
            add("Batal") { clearSelection() }
        } else if (selecting) {
            add("Info") { showInfoSelected() }
            if (selected.size == 1) add("Info+") { showInfoFull() }
            add("Nama") { askRename() }
            add("🏷 Tag") { askTags() }
            add("📂 Koleksi") { askCollection() }
            add(if (selectedEntries().all { it.fav }) "☆ Lepas" else "★ Sematkan") { toggleFavSelected() }
            add("Keluarkan") { exportSelected(false) }
            add("Pindah keluar") { exportSelected(true) }
            add("ZIP") { exportZip() }
            add("Bagikan") { shareSelected() }
            add("Hapus") { trashSelected() }
            add("Hapus aman") { askShred() }
            add("Semua") { selectAll() }
            add("Batal") { clearSelection() }
        } else if (trashMode) {
            add("← Brankas", true) { setTrashMode(false) }
            add(viewLabels[viewMode]) { cycleView() }
            add("Urut: ${sortLabels[sortMode]}") { cycleSort() }
            add(if (query.isEmpty()) "🔍" else "🔍 \"$query\"") { showSearch() }
            add("Kosongkan") { askEmptyTrash() }
            add("↻") { refresh() }
        } else if (dupMode) {
            add("Pilih kelebihan", true) { selectExtras() }
            add(viewLabels[viewMode]) { cycleView() }
            add("Keluar duplikat") {
                dupMode = false
                refilter()
            }
        } else {
            if (groupValue != null) {
                add("← Folder", true) {
                    groupValue = null
                    refilter()
                }
            }
            add(viewLabels[viewMode]) { cycleView() }
            add("Urut: ${sortLabels[sortMode]}") { cycleSort() }
            add("Tipe: ${typeLabels[typeFilter]}") { cycleType() }
            val sf = sourceFilter
            add("Sumber: ${if (sf == null) "Semua" else if (sf.length > 10) sf.substring(0, 10) + "…" else sf}") { cycleSource() }
            val tf = tagFilter
            add("Tag: ${if (tf == null) "Semua" else "#$tf"}") { cycleTag() }
            add("Folder: ${groupLabels[groupBy]}", groupBy != 0) { cycleGroup() }
            add(if (favOnly) "★ Favorit" else "☆ Favorit", favOnly) {
                favOnly = !favOnly
                refilter()
            }
            add(if (query.isEmpty()) "🔍" else "🔍 \"$query\"") { showSearch() }
            add("▶ Putar") { playAll() }
            add("👁 Samar", privacy) {
                privacy = !privacy
                grid.adapter = adapter
                refilter()
                setStatus(if (privacy) "Mode samar: thumbnail dan nama disembunyikan" else "Mode samar dimatikan")
            }
            add("🌐 Bagikan") { shareFolder() }
            add("📊 Statistik") { showStats() }
            add("Duplikat") { scanDuplicates() }
            add("🗑 Sampah ($trashCount)") { setTrashMode(true) }
            add("↻") { refresh() }
        }
    }

    private fun shareFolder() {
        var d = Vault.dir(ctx)
        var name = "Brankas"
        val gv = groupValue
        if (groupBy == 1 && gv != null && gv.isNotEmpty()) {
            val sd = File(File(d, Vault.SHARED_DIR), Vault.sanitize(gv))
            if (sd.isDirectory) {
                d = sd
                name = gv
            }
        }
        onShareFolder?.invoke(d, name)
    }

    private fun build(): View {
        val root = LinearLayout(ctx)
        root.orientation = LinearLayout.VERTICAL

        summaryView.gravity = Gravity.CENTER_VERTICAL
        summaryView.setTextColor(p.displaySub)
        summaryView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        summaryView.maxLines = 2
        summaryView.ellipsize = TextUtils.TruncateAt.END
        summaryView.setPadding(dp(4), 0, dp(4), 0)
        root.addView(summaryView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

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

        grid.numColumns = viewCols[viewMode]
        grid.verticalSpacing = dp(4)
        grid.horizontalSpacing = dp(4)
        grid.stretchMode = GridView.STRETCH_COLUMN_WIDTH
        grid.selector = ColorDrawable(0x00000000)
        grid.overScrollMode = View.OVER_SCROLL_NEVER
        grid.adapter = adapter
        grid.setOnItemClickListener { _, _, pos, _ ->
            if (pos in rows.indices) onRowClick(rows[pos])
        }
        grid.setOnItemLongClickListener { _, _, pos, _ ->
            if (pos in rows.indices) onRowLong(rows[pos])
            true
        }
        root.addView(grid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        pager.orientation = LinearLayout.HORIZONTAL
        pager.gravity = Gravity.CENTER
        pager.visibility = View.GONE
        root.addView(pager, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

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
        gl.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (viewMode >= 2) 16f else 22f)
        fl.addView(gl, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val iv = ImageView(ctx)
        iv.scaleType = ImageView.ScaleType.CENTER_CROP
        fl.addView(iv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val ck = TextView(ctx)
        ck.gravity = Gravity.CENTER
        ck.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (viewMode >= 2) 12f else 16f)
        ck.setTextColor(p.opFg)
        val cs = if (viewMode >= 2) 16 else 20
        ck.background = round(p.opBg, dp(cs / 2).toFloat())
        val clp = FrameLayout.LayoutParams(dp(cs), dp(cs), Gravity.TOP or Gravity.END)
        clp.setMargins(0, dp(2), dp(2), 0)
        fl.addView(ck, clp)
        val st = TextView(ctx)
        st.text = "★"
        st.gravity = Gravity.CENTER
        st.setTextColor(0xFFFFC107.toInt())
        st.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (viewMode >= 2) 11f else 14f)
        val slp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START)
        slp.setMargins(dp(3), dp(1), 0, 0)
        fl.addView(st, slp)
        return fl
    }

    private fun bindThumb(fl: FrameLayout, e: Vault.Entry, px: Int, isSel: Boolean) {
        val gl = fl.getChildAt(0) as TextView
        val iv = fl.getChildAt(1) as ImageView
        val ck = fl.getChildAt(2) as TextView
        val st = fl.getChildAt(3) as TextView
        st.visibility = if (e.fav) View.VISIBLE else View.GONE
        gl.text = glyph(e.file)
        gl.visibility = View.VISIBLE
        iv.setImageDrawable(null)
        val t = typeOf(e.file)
        val key = e.file.absolutePath + "|" + e.mtime
        iv.tag = key
        if ((t == 1 || t == 2) && !privacy) {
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

    // ---------- sel daftar / grid / folder ----------

    private fun tv(size: Float, lines: Int, ell: TextUtils.TruncateAt): TextView {
        val t = TextView(ctx)
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        t.maxLines = lines
        t.ellipsize = ell
        return t
    }

    private fun wrap(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    private fun makeListCell(): View {
        val row = LinearLayout(ctx)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(dp(4), dp(4), dp(4), dp(4))
        row.addView(makeThumbView(), LinearLayout.LayoutParams(dp(46), dp(46)))
        val col = LinearLayout(ctx)
        col.orientation = LinearLayout.VERTICAL
        col.addView(tv(13f, 1, TextUtils.TruncateAt.MIDDLE), wrap())
        col.addView(tv(10f, 1, TextUtils.TruncateAt.END), wrap())
        col.addView(tv(10f, 1, TextUtils.TruncateAt.END), wrap())
        val clp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        clp.leftMargin = dp(8)
        row.addView(col, clp)
        return row
    }

    private fun gridThumbDp(): Int = when (viewMode) {
        1 -> 72
        2 -> 48
        else -> 40
    }

    private fun makeGridCell(): View {
        val col = LinearLayout(ctx)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(dp(2), dp(2), dp(2), dp(2))
        col.addView(makeThumbView(), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(gridThumbDp())))
        val small = viewMode >= 2
        val name = tv(if (small) 8f else 10f, if (small) 1 else 2, if (small) TextUtils.TruncateAt.END else TextUtils.TruncateAt.MIDDLE)
        name.gravity = Gravity.CENTER
        col.addView(name, wrap())
        val src = tv(9f, 1, TextUtils.TruncateAt.END)
        src.gravity = Gravity.CENTER
        src.visibility = if (small) View.GONE else View.VISIBLE
        col.addView(src, wrap())
        return col
    }

    private fun makeFolderCell(): View {
        if (viewMode == 0) {
            val row = LinearLayout(ctx)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.setPadding(dp(8), dp(8), dp(8), dp(8))
            val ic = TextView(ctx)
            ic.text = "📂"
            ic.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            row.addView(ic, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            val col = LinearLayout(ctx)
            col.orientation = LinearLayout.VERTICAL
            col.addView(tv(14f, 1, TextUtils.TruncateAt.END), wrap())
            col.addView(tv(10f, 1, TextUtils.TruncateAt.END), wrap())
            val clp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            clp.leftMargin = dp(10)
            row.addView(col, clp)
            return row
        }
        val col = LinearLayout(ctx)
        col.orientation = LinearLayout.VERTICAL
        col.gravity = Gravity.CENTER_HORIZONTAL
        col.setPadding(dp(2), dp(2), dp(2), dp(2))
        val ic = TextView(ctx)
        ic.text = "📂"
        ic.gravity = Gravity.CENTER
        ic.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (viewMode >= 2) 20f else 30f)
        col.addView(ic, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(gridThumbDp())))
        val small = viewMode >= 2
        val name = tv(if (small) 8f else 10f, 1, TextUtils.TruncateAt.END)
        name.gravity = Gravity.CENTER
        col.addView(name, wrap())
        val cnt = tv(9f, 1, TextUtils.TruncateAt.END)
        cnt.gravity = Gravity.CENTER
        cnt.visibility = if (small) View.GONE else View.VISIBLE
        col.addView(cnt, wrap())
        return col
    }

    private fun dispName(n: String): String {
        if (!privacy) return n
        val dot = n.lastIndexOf('.')
        return n.take(1) + "•••" + (if (dot > 0) n.substring(dot) else "")
    }

    private fun shortName(n: String): String {
        val d = dispName(n)
        return if (d.length > 6) d.substring(0, 5) + "…" else d
    }

    private inner class ItemAdapter : BaseAdapter() {
        override fun getCount(): Int = rows.size
        override fun getItem(position: Int): Any = rows[position]
        override fun getItemId(position: Int): Long = position.toLong()
        override fun getViewTypeCount(): Int = 3
        override fun getItemViewType(position: Int): Int =
            if (rows[position] is Folder) 2 else if (viewMode == 0) 0 else 1

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val row = rows[position]
            val small = viewMode >= 2
            if (row is Folder) {
                val v = (convertView ?: makeFolderCell()) as LinearLayout
                if (viewMode == 0) {
                    val col = v.getChildAt(1) as LinearLayout
                    val n = col.getChildAt(0) as TextView
                    val c = col.getChildAt(1) as TextView
                    n.text = row.label
                    n.setTextColor(p.display)
                    c.text = "${row.count} file"
                    c.setTextColor(p.displaySub)
                } else {
                    val n = v.getChildAt(1) as TextView
                    val c = v.getChildAt(2) as TextView
                    n.text = if (small) shortName(row.label) else row.label
                    n.setTextColor(p.display)
                    c.text = "${row.count} file"
                    c.setTextColor(p.displaySub)
                }
                return v
            }
            val e = row as Vault.Entry
            val isSel = e.rel in selected
            val bgColor = if (isSel) p.funcBg else 0
            if (viewMode != 0) {
                val v = (convertView ?: makeGridCell()) as LinearLayout
                v.setBackgroundColor(bgColor)
                bindThumb(v.getChildAt(0) as FrameLayout, e, dp(gridThumbDp()), isSel)
                val name = v.getChildAt(1) as TextView
                val src = v.getChildAt(2) as TextView
                name.text = if (small) shortName(e.file.name) else dispName(e.file.name)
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
            name.text = dispName(e.file.name)
            name.setTextColor(p.display)
            val dg = dupIndex[e.rel]
            meta.text = FileOps.formatSize(e.size) + " · " + dateFmt.format(Date(e.addedAt)) +
                (if (trashMode) " (dihapus)" else "") + (if (dupMode && dg != null) " · kembar #${dg + 1}" else "")
            meta.setTextColor(p.displaySub)
            val extra = StringBuilder("dari: ${e.source}")
            if (e.coll.isNotEmpty()) extra.append(" · 📂 ").append(e.coll)
            if (e.tags.isNotEmpty()) extra.append(" · ").append(e.tags.joinToString(" ") { "#$it" })
            src.text = extra.toString()
            src.setTextColor(p.funcFg)
            return v
        }
    }
}
