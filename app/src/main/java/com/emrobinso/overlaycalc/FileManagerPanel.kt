package com.emrobinso.overlaycalc

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Environment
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
import android.webkit.MimeTypeMap
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

class FmNode(
    val file: File,
    val depth: Int,
    val isDir: Boolean,
    val size: Long,
    val mtime: Long,
    val title: String? = null,
    val isRoot: Boolean = false,
    val rootKey: String = "",
    val isFav: Boolean = false
) {
    var expanded = false
    var children: MutableList<FmNode>? = null
    val name: String get() = title ?: file.name
}

/**
 * File manager rahasia: tree view ala X-plore.
 * Akar: Memori internal, Brankas aplikasi (memori internal aplikasi), dan kartu SD bila ada.
 * Ketuk folder = buka/tutup, ketuk file = buka, tekan lama = mode pilih.
 */
class FileManagerPanel(
    private val ctx: Context,
    private val p: Palette,
    private val setWindowFocusable: (Boolean) -> Unit,
    private val requestPermission: () -> Unit
) {
    private val handler = Handler(Looper.getMainLooper())
    private val density = ctx.resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * density).toInt()

    private val sortLabels = arrayOf(
        "Nama ↑", "Nama ↓", "Ukuran ↓", "Ukuran ↑", "Tanggal ↓", "Tanggal ↑", "Tipe ↑", "Tipe ↓"
    )
    private val dateFmt = SimpleDateFormat("dd/MM/yy HH:mm", Locale.getDefault())
    private val hint = "Ketuk: buka/tutup folder · tekan lama: pilih"

    private val vaultDir: File = File(ctx.filesDir, "brankas")

    private var roots: MutableList<FmNode> = ArrayList()
    private var visible: List<FmNode> = emptyList()
    private val selected = LinkedHashSet<String>()
    private var selecting = false
    var onShareFolder: ((File) -> Unit)? = null
    private var currentDir: File? = null
    private var clip: List<File> = emptyList()
    private var clipCut = false
    private var sortMode = Prefs.fmSort(ctx)
    private var showHidden = Prefs.fmShowHidden(ctx)
    private var busy = false
    private var inputActive = false
    private var disposed = false
    private var inputView: EditText? = null
    private var infoView: TextView? = null
    private var infoToken = 0
    private val cancel = AtomicBoolean(false)

    private val pathView = TextView(ctx)
    private val toolbar = LinearLayout(ctx)
    private val barHost = LinearLayout(ctx)
    private val list = ListView(ctx)
    private val status = TextView(ctx)
    private val adapter = RowAdapter()
    private val viewer = FileViewer(ctx, p, { hideViewer() }, { f -> openFile(f) })
    private var treeRoot: View? = null

    val view: View = build()

    init {
        vaultDir.mkdirs()
        buildRoots()
        val first = if (hasStorageAccess()) roots[0] else roots[1]
        first.children = loadChildren(first)
        first.expanded = true
        rebuildVisible()
        setStatus(hint)
    }

    // ---------- siklus hidup ----------

    fun dispose() {
        disposed = true
        viewer.dispose()
        handler.removeCallbacksAndMessages(null)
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

    // ---------- izin & akar ----------

    private fun hasStorageAccess(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ctx.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED &&
                ctx.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun mkRoot(f: File, title: String): FmNode =
        FmNode(f, 0, true, 0L, 0L, title, true, "root:" + f.absolutePath)

    private fun buildRoots() {
        val out = ArrayList<FmNode>()
        out.add(mkRoot(Environment.getExternalStorageDirectory(), "Memori internal"))
        out.add(mkRoot(vaultDir, "Brankas aplikasi (memori internal app)"))
        try {
            val dirs = ctx.getExternalFilesDirs(null)
            for (i in 1 until dirs.size) {
                val d = dirs[i] ?: continue
                val path = d.absolutePath
                val idx = path.indexOf("/Android/data")
                if (idx > 0) {
                    val r = File(path.substring(0, idx))
                    if (r.exists() && r.canRead()) out.add(mkRoot(r, "Kartu SD (${r.name})"))
                }
            }
        } catch (e: Exception) {
        }
        for (path in Prefs.favorites(ctx)) {
            val f = File(path)
            if (f.isDirectory) {
                out.add(FmNode(f, 0, true, 0L, 0L, f.name.ifEmpty { path }, true, "fav:" + path, true))
            }
        }
        roots = out
    }

    // ---------- model pohon ----------

    private fun extOf(n: FmNode): String = n.file.extension.lowercase()

    private fun comparator(): Comparator<FmNode> = Comparator<FmNode> { a, b ->
        if (a.isDir != b.isDir) {
            if (a.isDir) -1 else 1
        } else {
            val r = when (sortMode) {
                0 -> a.name.lowercase().compareTo(b.name.lowercase())
                1 -> b.name.lowercase().compareTo(a.name.lowercase())
                2 -> b.size.compareTo(a.size)
                3 -> a.size.compareTo(b.size)
                4 -> b.mtime.compareTo(a.mtime)
                5 -> a.mtime.compareTo(b.mtime)
                6 -> extOf(a).compareTo(extOf(b))
                else -> extOf(b).compareTo(extOf(a))
            }
            if (r != 0) r else a.name.lowercase().compareTo(b.name.lowercase())
        }
    }

    private fun loadChildren(node: FmNode): MutableList<FmNode> {
        val out = ArrayList<FmNode>()
        val arr: Array<File>? = try {
            node.file.listFiles()
        } catch (e: Exception) {
            null
        }
        if (arr == null) return out
        for (f in arr) {
            val d = f.isDirectory
            out.add(FmNode(f, node.depth + 1, d, if (d) 0L else f.length(), f.lastModified(), null, false, node.rootKey))
        }
        out.sortWith(comparator())
        return out
    }

    private fun expKey(n: FmNode): String = n.rootKey + "|" + n.file.absolutePath

    private fun collectExpanded(nodes: List<FmNode>?, out: HashSet<String>) {
        if (nodes == null) return
        for (n in nodes) {
            if (n.expanded) {
                out.add(expKey(n))
                collectExpanded(n.children, out)
            }
        }
    }

    private fun reloadFrom(node: FmNode, exp: Set<String>) {
        val ch = loadChildren(node)
        node.children = ch
        for (c in ch) {
            if (c.isDir && expKey(c) in exp) {
                c.expanded = true
                reloadFrom(c, exp)
            }
        }
    }

    private fun refreshAll() {
        val exp = HashSet<String>()
        collectExpanded(roots, exp)
        buildRoots()
        for (r in roots) {
            if (expKey(r) in exp) {
                r.expanded = true
                reloadFrom(r, exp)
            }
        }
        selected.retainAll { File(it).exists() }
        if (selected.isEmpty()) selecting = false
        val cd = currentDir
        if (cd != null && !cd.exists()) currentDir = null
        rebuildVisible()
    }

    private fun sortRec(l: MutableList<FmNode>) {
        l.sortWith(comparator())
        for (c in l) {
            val ch = c.children
            if (ch != null) sortRec(ch)
        }
    }

    private fun rebuildVisible() {
        val out = ArrayList<FmNode>()
        fun walk(n: FmNode) {
            out.add(n)
            val ch = n.children
            if (n.expanded && ch != null) {
                for (c in ch) {
                    if (!showHidden && c.file.name.startsWith(".")) continue
                    walk(c)
                }
            }
        }
        for (r in roots) walk(r)
        visible = out
        adapter.notifyDataSetChanged()
        updateChrome()
    }

    private fun toggleExpand(n: FmNode) {
        if (!n.isDir) return
        if (n.expanded) {
            n.expanded = false
        } else {
            n.children = loadChildren(n)
            n.expanded = true
            val ch = n.children
            if (ch != null && ch.isEmpty() && !n.file.canRead()) {
                setStatus("Akses ditolak: ${n.name}")
            }
        }
        currentDir = n.file
        rebuildVisible()
    }

    // ---------- aksi baris ----------

    private fun onRowClick(n: FmNode) {
        endInput()
        if (selecting && !n.isRoot) {
            toggleSelect(n)
        } else if (n.isDir) {
            toggleExpand(n)
        } else {
            currentDir = n.file.parentFile
            rebuildVisible()
            showViewer(n.file)
        }
    }

    private fun onRowLong(n: FmNode) {
        if (n.isRoot) {
            if (n.isFav) askRemoveFavorite(n)
            return
        }
        endInput()
        selecting = true
        selected.add(n.file.absolutePath)
        rebuildVisible()
    }

    private fun toggleSelect(n: FmNode) {
        val path = n.file.absolutePath
        if (!selected.remove(path)) selected.add(path)
        if (selected.isEmpty()) selecting = false
        rebuildVisible()
    }

    private fun clearSelection() {
        selecting = false
        selected.clear()
        rebuildVisible()
    }

    private fun selectAll() {
        for (n in visible) {
            if (!n.isRoot) selected.add(n.file.absolutePath)
        }
        rebuildVisible()
    }

    private fun openFile(f: File) {
        try {
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", f)
            val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: "*/*"
            val i = Intent(Intent.ACTION_VIEW)
            i.setDataAndType(uri, mime)
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(i)
        } catch (e: Exception) {
            setStatus("Tidak ada aplikasi untuk membuka ${f.name}")
        }
    }

    // ---------- viewer & favorit ----------

    /** Dipanggil saat tab File ditinggalkan. */
    fun onHide() {
        endInput()
        viewer.pause()
    }

    private fun showViewer(f: File) {
        treeRoot?.visibility = View.GONE
        viewer.view.visibility = View.VISIBLE
        val sib = (f.parentFile?.listFiles() ?: emptyArray<File>())
            .filter { it.isFile && (showHidden || !it.name.startsWith(".")) }
            .sortedBy { it.name.lowercase() }
        viewer.open(f, sib)
    }

    private fun hideViewer() {
        viewer.stopAll()
        viewer.view.visibility = View.GONE
        treeRoot?.visibility = View.VISIBLE
    }

    private fun favLabel(): String {
        val favs = Prefs.favorites(ctx)
        val dirs = selected.filter { File(it).isDirectory }
        return if (dirs.isNotEmpty() && dirs.all { it in favs }) "★ Lepas" else "★ Favorit"
    }

    private fun toggleFavorites() {
        val dirs = selected.filter { File(it).isDirectory }
        if (dirs.isEmpty()) return
        val favs = Prefs.favorites(ctx).toMutableList()
        val allFav = dirs.all { it in favs }
        if (allFav) {
            favs.removeAll(dirs.toSet())
        } else {
            for (d in dirs) {
                if (d !in favs) favs.add(d)
            }
        }
        Prefs.setFavorites(ctx, favs)
        selecting = false
        selected.clear()
        refreshAll()
        setStatus(if (allFav) "Dihapus dari favorit" else "Ditambahkan ke favorit (muncul di deretan akar)")
    }

    private fun askRemoveFavorite(n: FmNode) {
        showConfirm("Hapus favorit \"${n.name}\"?", "Hapus") {
            val favs = Prefs.favorites(ctx).toMutableList()
            favs.remove(n.file.absolutePath)
            Prefs.setFavorites(ctx, favs)
            refreshAll()
            setStatus("Dihapus dari favorit")
        }
    }

    // ---------- operasi file ----------

    private fun runOp(title: String, work: ((String) -> Unit) -> String) {
        if (busy) return
        busy = true
        cancel.set(false)
        selecting = false
        selected.clear()
        setStatus("$title…")
        rebuildVisible()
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
                    refreshAll()
                    setStatus(msg)
                }
            }
        }.start()
    }

    private fun setClip(cut: Boolean) {
        val files = selected.map { File(it) }
        clip = files
        clipCut = cut
        selecting = false
        selected.clear()
        rebuildVisible()
        setStatus("${files.size} item ${if (cut) "dipotong" else "disalin"}. Pilih folder tujuan, lalu Tempel")
    }

    private fun paste() {
        val target = currentDir
        if (target == null || !target.isDirectory) {
            setStatus("Pilih folder tujuan dulu (ketuk sebuah folder)")
            return
        }
        val files = clip
        val cut = clipCut
        if (cut) clip = emptyList()
        runOp(if (cut) "Memindahkan" else "Menyalin") { onFile ->
            var n = 0
            for (f in files) {
                if (!f.exists()) continue
                if (cut) {
                    FileOps.moveTree(f, target, cancel, onFile)
                } else {
                    FileOps.copyTree(f, target, cancel, onFile)
                }
                n++
            }
            "$n item ${if (cut) "dipindahkan" else "disalin"} ke ${target.name}"
        }
    }

    private fun copyToVault() = toVault(false)

    private fun askMoveToVault() {
        val n = selected.size
        showConfirm(
            "Pindahkan $n item ke Brankas? File asli hilang dari lokasi semula, dan isi Brankas ikut hilang jika data aplikasi dihapus.",
            "Pindahkan"
        ) { toVault(true) }
    }

    /** Salin atau pindahkan ke Brankas, di folder sumber "File manager" (atribut sumber terisi). */
    private fun toVault(move: Boolean) {
        val files = selected.map { File(it) }
        val dest = Vault.sourceDir(ctx, "File manager")
        val vaultRoot = vaultDir.canonicalPath
        runOp(if (move) "Memindahkan ke brankas" else "Menyalin ke brankas") { onFile ->
            var n = 0
            var skipped = 0
            val now = System.currentTimeMillis()
            for (f in files) {
                if (!f.exists()) continue
                if (f.canonicalPath.startsWith(vaultRoot)) {
                    skipped++
                    continue
                }
                val out = if (move) FileOps.moveTree(f, dest, cancel, onFile) else FileOps.copyTree(f, dest, cancel, onFile)
                if (out.isFile) {
                    try {
                        Vault.record(ctx, Vault.relOf(ctx, out), "File manager", "", now)
                    } catch (e: Exception) {
                    }
                }
                n++
            }
            val msg = "$n item ${if (move) "dipindahkan" else "disalin"} ke Brankas › File manager"
            if (skipped > 0) "$msg ($skipped sudah di Brankas, dilewati)" else msg
        }
    }

    private fun askDelete() {
        val files = selected.map { File(it) }
        showConfirm("Hapus ${files.size} item secara permanen?", "Hapus") {
            runOp("Menghapus") { _ ->
                var fail = 0
                for (f in files) {
                    if (!FileOps.deleteTree(f)) fail++
                }
                if (fail == 0) "${files.size} item dihapus" else "$fail item gagal dihapus"
            }
        }
    }

    private fun askRename() {
        val path = selected.firstOrNull() ?: return
        val src = File(path)
        showInput("Nama baru", src.name) { newName -> doRename(src, newName) }
    }

    private fun doRename(src: File, newName: String) {
        if (newName.isEmpty() || newName.contains('/')) {
            setStatus("Nama tidak valid")
            return
        }
        val dst = File(src.parentFile, newName)
        if (dst.exists()) {
            setStatus("Sudah ada: $newName")
            return
        }
        if (src.renameTo(dst)) {
            selecting = false
            selected.clear()
            refreshAll()
            setStatus("Diganti nama menjadi $newName")
        } else {
            setStatus("Gagal mengganti nama")
        }
    }

    private fun askNewFolder() {
        val target = currentDir
        if (target == null || !target.isDirectory) {
            setStatus("Pilih folder induk dulu (ketuk sebuah folder)")
            return
        }
        showInput("Nama folder baru di ${target.name}", "") { name ->
            if (name.isEmpty() || name.contains('/')) {
                setStatus("Nama tidak valid")
            } else {
                val d = File(target, name)
                if (d.exists()) {
                    setStatus("Sudah ada: $name")
                } else if (d.mkdirs()) {
                    refreshAll()
                    setStatus("Folder dibuat: $name")
                } else {
                    setStatus("Gagal membuat folder")
                }
            }
        }
    }

    private fun showInfoSelected() {
        val files = selected.map { File(it) }
        val sb = StringBuilder()
        if (files.size == 1) {
            val f = files[0]
            sb.append("Nama: ${f.name}\n")
            sb.append("Lokasi: ${f.parent}\n")
            sb.append("Diubah: ${dateFmt.format(Date(f.lastModified()))}\n")
            sb.append("Izin: ${if (f.canRead()) "baca " else ""}${if (f.canWrite()) "tulis" else ""}\n")
        } else {
            sb.append("${files.size} item dipilih\n")
        }
        val head = sb.toString()
        val token = ++infoToken
        showInfo(head + "Ukuran: menghitung…")
        Thread {
            val st = FileOps.stats(files)
            handler.post {
                if (!disposed && token == infoToken) {
                    infoView?.text = head +
                        "Ukuran: ${FileOps.formatSize(st.bytes)} · ${st.files} file, ${st.dirs} folder"
                }
            }
        }.start()
    }

    private fun cycleSort() {
        sortMode = (sortMode + 1) % sortLabels.size
        Prefs.setFmSort(ctx, sortMode)
        for (r in roots) {
            val ch = r.children
            if (ch != null) sortRec(ch)
        }
        rebuildVisible()
    }

    private fun toggleHiddenFiles() {
        showHidden = !showHidden
        Prefs.setFmShowHidden(ctx, showHidden)
        rebuildVisible()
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
        pathView.text = if (selecting) {
            "${selected.size} dipilih"
        } else {
            currentDir?.absolutePath ?: "Ketuk folder untuk memilih tujuan"
        }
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
            add("Salin") { setClip(false) }
            add("Potong") { setClip(true) }
            add("Hapus") { askDelete() }
            if (selected.size == 1) add("Nama") { askRename() }
            add("Salin → Brankas") { copyToVault() }
            add("Pindah → Brankas") { askMoveToVault() }
            if (selected.size == 1 && File(selected.first()).isDirectory) {
                val sd = File(selected.first())
                add("🌐 Bagikan") { onShareFolder?.invoke(sd) }
            }
            if (selected.any { File(it).isDirectory }) add(favLabel()) { toggleFavorites() }
            add("Info") { showInfoSelected() }
            add("Semua") { selectAll() }
            add("Batal") { clearSelection() }
        } else {
            add("Urut: ${sortLabels[sortMode]}") { cycleSort() }
            add(if (showHidden) "Tersembunyi: Ya" else "Tersembunyi: Tdk") { toggleHiddenFiles() }
            add("＋ Folder") { askNewFolder() }
            val shareDir = currentDir
            if (shareDir != null) add("🌐 Bagikan") { onShareFolder?.invoke(shareDir) }
            if (clip.isNotEmpty()) add("Tempel (${clip.size})") { paste() }
            add("↻") { refreshAll() }
            if (!hasStorageAccess()) add("Beri izin") { requestPermission() }
        }
    }

    private fun build(): View {
        val root = LinearLayout(ctx)
        root.orientation = LinearLayout.VERTICAL

        // baris atas: path
        pathView.gravity = Gravity.CENTER_VERTICAL
        pathView.setTextColor(p.displaySub)
        pathView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        pathView.maxLines = 1
        pathView.ellipsize = TextUtils.TruncateAt.START
        pathView.setPadding(dp(4), 0, dp(4), 0)
        root.addView(pathView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(26)))

        // toolbar (geser horizontal)
        val scroll = HorizontalScrollView(ctx)
        scroll.isHorizontalScrollBarEnabled = false
        toolbar.orientation = LinearLayout.HORIZONTAL
        scroll.addView(toolbar, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(36)))

        // bar sebaris (input / konfirmasi / info)
        barHost.orientation = LinearLayout.VERTICAL
        barHost.visibility = View.GONE
        barHost.setPadding(dp(4), dp(2), dp(4), dp(2))
        root.addView(barHost, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // daftar pohon
        list.divider = null
        list.dividerHeight = 0
        list.selector = ColorDrawable(0x00000000)
        list.overScrollMode = View.OVER_SCROLL_NEVER
        list.adapter = adapter
        list.setOnItemClickListener { _, _, pos, _ ->
            if (pos in visible.indices) onRowClick(visible[pos])
        }
        list.setOnItemLongClickListener { _, _, pos, _ ->
            if (pos in visible.indices) onRowLong(visible[pos])
            true
        }
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // status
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

    // ---------- baris pohon ----------

    private fun glyph(n: FmNode): String {
        if (n.isFav) return "⭐"
        if (n.isDir) return "📁"
        return when (n.file.extension.lowercase()) {
            "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic" -> "🖼"
            "mp4", "mkv", "avi", "3gp", "mov", "webm" -> "🎬"
            "mp3", "wav", "ogg", "m4a", "flac", "aac", "opus" -> "🎵"
            "zip", "rar", "7z", "tar", "gz" -> "🗜"
            "apk" -> "📦"
            "pdf", "doc", "docx", "txt", "xls", "xlsx", "ppt", "pptx", "csv" -> "📄"
            else -> "▫"
        }
    }

    private fun makeRow(): View {
        val row = LinearLayout(ctx)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL

        val arrow = TextView(ctx)
        arrow.gravity = Gravity.CENTER
        arrow.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        row.addView(arrow, LinearLayout.LayoutParams(dp(18), ViewGroup.LayoutParams.WRAP_CONTENT))

        val gl = TextView(ctx)
        gl.gravity = Gravity.CENTER
        gl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        row.addView(gl, LinearLayout.LayoutParams(dp(26), ViewGroup.LayoutParams.WRAP_CONTENT))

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
        row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val check = TextView(ctx)
        check.gravity = Gravity.CENTER
        check.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        row.addView(check, LinearLayout.LayoutParams(dp(24), ViewGroup.LayoutParams.WRAP_CONTENT))
        return row
    }

    private inner class RowAdapter : BaseAdapter() {
        override fun getCount(): Int = visible.size
        override fun getItem(position: Int): Any = visible[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val n = visible[position]
            val v = convertView ?: makeRow()
            val row = v as LinearLayout
            val arrow = row.getChildAt(0) as TextView
            val gl = row.getChildAt(1) as TextView
            val col = row.getChildAt(2) as LinearLayout
            val name = col.getChildAt(0) as TextView
            val meta = col.getChildAt(1) as TextView
            val check = row.getChildAt(3) as TextView

            row.setPadding(dp(4) + n.depth * dp(12), dp(5), dp(4), dp(5))
            val isSel = n.file.absolutePath in selected
            val isCur = currentDir != null && n.file == currentDir
            row.setBackgroundColor(
                when {
                    isSel -> p.funcBg
                    isCur -> p.digitBg
                    else -> 0
                }
            )

            arrow.text = if (!n.isDir) "" else if (n.expanded) "▾" else "▸"
            arrow.setTextColor(p.displaySub)
            gl.text = glyph(n)
            name.text = n.name
            name.setTextColor(p.display)
            meta.setTextColor(p.displaySub)
            meta.text = when {
                n.isRoot -> n.file.absolutePath
                n.isDir -> {
                    val c = n.children
                    val count = if (c != null) "${c.size} item · " else ""
                    count + dateFmt.format(Date(n.mtime))
                }
                else -> FileOps.formatSize(n.size) + " · " + dateFmt.format(Date(n.mtime))
            }
            if (selecting && !n.isRoot) {
                check.visibility = View.VISIBLE
                check.text = if (isSel) "☑" else "☐"
                check.setTextColor(p.display)
            } else {
                check.visibility = View.GONE
            }
            return v
        }
    }
}
