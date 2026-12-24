package com.emrobinso.overlaycalc

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.TextUtils
import android.util.LruCache
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Penjelajah isi HP sumber di tab Sinkron, mirip tab Brankas: filter, urutan, grup, cari,
 * daftar/grid, thumbnail, pratinjau, pilih banyak, info, dan salin yang bisa dilanjutkan.
 * Hanya membaca; tidak ada aksi yang mengubah data di HP sumber.
 */
class SyncBrowser(
    private val ctx: Context,
    private val p: Palette,
    private val setWindowFocusable: (Boolean) -> Unit,
    private val onDisconnect: () -> Unit
) {
    private class Folder(val key: String, val label: String, val count: Int)

    private val handler = Handler(Looper.getMainLooper())
    private val density = ctx.resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * density).toInt()
    private val dateFmt = SimpleDateFormat("dd MMM yy HH:mm", Locale.getDefault())

    private val sortLabels = arrayOf("Terbaru", "Terlama", "Nama ↑", "Nama ↓", "Ukuran ↓", "Ukuran ↑", "Sumber", "Tipe")
    private val typeLabels = arrayOf("Semua", "Gambar", "Video", "Audio", "Dokumen", "Lainnya")
    private val groupLabels = arrayOf("Tanpa", "Folder", "Sumber", "Bulan", "Koleksi")
    private val viewLabels = arrayOf("☰ Daftar", "▦ Grid 3", "▦ Grid 5")
    private val viewCols = intArrayOf(1, 3, 5)
    private val imageExt = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic")
    private val videoExt = setOf("mp4", "mkv", "3gp", "webm", "mov", "avi")
    private val audioExt = setOf("mp3", "wav", "ogg", "m4a", "aac", "flac", "opus")
    private val docExt = setOf(
        "txt", "md", "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "csv", "rtf", "json", "xml", "html", "htm"
    )

    private val partDir = File(ctx.filesDir, "sync_part")
    private val previewDir = File(ctx.cacheDir, "sync_preview")
    private val thumbDir = File(ctx.cacheDir, "sync_thumbs")

    var active = false
        private set

    @Volatile
    var busy = false
        private set

    private var disposed = false
    private var client: SyncClient? = null

    @Volatile
    private var thumbClient: SyncClient? = null
    private val cancel = AtomicBoolean(false)
    private var all: List<SyncClient.Item> = emptyList()
    private var shown: List<SyncClient.Item> = emptyList()
    private var rows: List<Any> = emptyList()
    private val selected = LinkedHashSet<String>()
    private val doneSet: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private var viewMode = Prefs.sp(ctx).getInt("sync_view", 0).coerceIn(0, 2)
    private var sortMode = Prefs.sp(ctx).getInt("sync_sort", 0).coerceIn(0, 7)
    private var typeFilter = 0
    private var groupBy = 0
    private var groupValue: String? = null
    private var onlyNew = false
    private var query = ""

    private val cache = object : LruCache<String, Bitmap>(6 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }
    private var exec = Executors.newSingleThreadExecutor()
    private val noThumb: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private val summaryView = TextView(ctx)
    private val toolbar = ChipBar(ctx)
    private val barHost = LinearLayout(ctx)
    private val grid = GridView(ctx)
    private val emptyText = TextView(ctx)
    private val statusView = TextView(ctx)
    private val adapter = ItemAdapter()
    private val viewer = FileViewer(ctx, p, { hidePreview() }, { f -> FileOps.openExternal(ctx, f) })
    private val previewBox = LinearLayout(ctx)
    private val previewBar = LinearLayout(ctx)
    private val main = LinearLayout(ctx)
    private var previewItem: SyncClient.Item? = null
    private var inputView: EditText? = null
    private var inputActive = false

    val view: View = build()

    // ---------- siklus hidup ----------

    fun start(c: SyncClient, items: List<SyncClient.Item>) {
        client = c
        all = items
        doneSet.clear()
        doneSet.addAll(SyncClient.loadDone(ctx))
        selected.clear()
        noThumb.clear()
        query = ""
        typeFilter = 0
        groupValue = null
        onlyNew = false
        active = true
        hidePreview()
        hideBar()
        status(
            "Folder \"${c.shareLabel}\" · ketuk: pratinjau · tekan lama: pilih" +
                if (c.truncated) " · daftar dibatasi ${items.size} file" else ""
        )
        refilter()
        Thread {
            // buang sisa transfer yang tidak pernah dilanjutkan
            val old = System.currentTimeMillis() - 7L * 24 * 3600 * 1000
            partDir.listFiles()?.forEach { if (it.lastModified() < old) it.delete() }
            previewDir.deleteRecursively()
        }.start()
    }

    fun stop() {
        active = false
        cancel.set(true)
        hidePreview()
        hideBar()
        val a = client
        val b = thumbClient
        client = null
        thumbClient = null
        cache.evictAll()
        Thread {
            a?.close()
            b?.close()
        }.start()
        all = emptyList()
        shown = emptyList()
        rows = emptyList()
        selected.clear()
        adapter.notifyDataSetChanged()
    }

    fun dispose() {
        stop()
        disposed = true
        handler.removeCallbacksAndMessages(null)
        exec.shutdownNow()
        viewer.dispose()
    }

    fun onHide() {
        endInput()
        viewer.pause()
    }

    fun handleBack(): Boolean {
        if (inputActive || barHost.visibility == View.VISIBLE) {
            hideBar()
        } else if (busy) {
            status("Ketuk ■ Batal untuk menghentikan transfer")
        } else if (previewBox.visibility == View.VISIBLE) {
            hidePreview()
        } else if (selected.isNotEmpty()) {
            selected.clear()
            refilter()
        } else if (groupValue != null) {
            groupValue = null
            refilter()
        } else {
            onDisconnect()
        }
        return true
    }

    fun status(msg: String) {
        statusView.text = msg
    }

    // ---------- data ----------

    private fun extOf(name: String): String = name.substringAfterLast('.', "").lowercase()

    private fun typeOf(name: String): Int {
        val e = extOf(name)
        return when {
            e in imageExt -> 1
            e in videoExt -> 2
            e in audioExt -> 3
            e in docExt -> 4
            else -> 5
        }
    }

    private fun glyph(name: String): String = when (typeOf(name)) {
        1 -> "🖼"
        2 -> "🎬"
        3 -> "🎵"
        4 -> "📄"
        else -> if (extOf(name) == "apk") "📦" else "▫"
    }

    private fun keyOf(it: SyncClient.Item): String =
        (client?.serverId ?: "") + "|" + it.rel + "|" + it.size + "|" + it.mtime

    private fun isDone(it: SyncClient.Item): Boolean = keyOf(it) in doneSet

    private fun groupKey(e: SyncClient.Item): String = when (groupBy) {
        1 -> e.rel.substringBeforeLast('/', "")
        2 -> e.src
        3 -> SimpleDateFormat("yyyy-MM", Locale.US).format(Date(e.mtime))
        4 -> e.coll
        else -> ""
    }

    private fun groupLabel(key: String): String = when {
        key.isNotEmpty() -> key
        groupBy == 1 -> "(folder utama)"
        groupBy == 4 -> "(Tanpa koleksi)"
        else -> "(lainnya)"
    }

    private fun refilter() {
        if (!active) return
        val q = query.trim().lowercase()
        val base = all.filter { e ->
            (typeFilter == 0 || typeOf(e.name) == typeFilter) &&
                (!onlyNew || !isDone(e)) &&
                (q.isEmpty() || e.name.lowercase().contains(q) || e.src.lowercase().contains(q) ||
                    e.coll.lowercase().contains(q) || e.tags.any { it.contains(q) })
        }
        val gv = groupValue
        val folderMode = groupBy != 0 && gv == null
        val l = if (gv != null) base.filter { groupKey(it) == gv } else base
        val sorted = when (sortMode) {
            0 -> l.sortedByDescending { it.mtime }
            1 -> l.sortedBy { it.mtime }
            2 -> l.sortedBy { it.name.lowercase() }
            3 -> l.sortedByDescending { it.name.lowercase() }
            4 -> l.sortedByDescending { it.size }
            5 -> l.sortedBy { it.size }
            6 -> l.sortedWith(compareBy<SyncClient.Item>({ it.src.lowercase() }, { it.name.lowercase() }))
            else -> l.sortedWith(compareBy<SyncClient.Item>({ typeOf(it.name) }, { it.name.lowercase() }))
        }
        shown = sorted.filter { it.fav } + sorted.filter { !it.fav }
        rows = if (folderMode) {
            base.groupingBy { groupKey(it) }.eachCount()
                .map { Folder(it.key, groupLabel(it.key), it.value) }
                .let { f -> if (groupBy == 3) f.sortedByDescending { it.key } else f.sortedBy { it.label.lowercase() } }
        } else {
            shown
        }
        grid.numColumns = viewCols[viewMode]
        adapter.notifyDataSetChanged()

        val sb = StringBuilder("📥 ${client?.serverName ?: ""} · ${all.size} file (${FileOps.formatSize(all.sumOf { it.size })})")
        sb.append(" · ${all.count { !isDone(it) }} belum disalin")
        if (gv != null) sb.append(" · 📂 ").append(groupLabel(gv))
        if (selected.isNotEmpty()) sb.append(" · ${selected.size} dipilih")
        summaryView.text = sb.toString()

        emptyText.text = if (all.isEmpty()) "Folder sumber kosong." else "Tidak ada file yang cocok dengan filter."
        emptyText.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
        grid.visibility = if (rows.isEmpty()) View.GONE else View.VISIBLE
        updateChrome()
    }

    private fun updateChrome() {
        toolbar.removeAllViews()
        fun add(label: String, accent: Boolean = false, action: () -> Unit) {
            toolbar.addView(chip(label, accent) {
                hideBar()
                action()
            }, chipLp())
        }
        if (busy) {
            add("■ Batal", true) {
                cancel.set(true)
                val c = client
                Thread { c?.close() }.start()
            }
        } else if (selected.isNotEmpty()) {
            add("⤓ Salin (${selected.size})", true) { copyItems(all.filter { it.rel in selected }) }
            add("Info") { showInfo(all.filter { it.rel in selected }) }
            add("Semua") {
                shown.forEach { selected.add(it.rel) }
                refilter()
            }
            add("Batal pilih") {
                selected.clear()
                refilter()
            }
        } else {
            add("⤓ Salin semua baru", true) { copyItems(shown.filter { !isDone(it) }) }
            add("Jenis: ${typeLabels[typeFilter]}") {
                typeFilter = (typeFilter + 1) % typeLabels.size
                refilter()
            }
            add("Urut: ${sortLabels[sortMode]}") {
                sortMode = (sortMode + 1) % sortLabels.size
                Prefs.sp(ctx).edit().putInt("sync_sort", sortMode).apply()
                refilter()
            }
            add("Grup: ${groupLabels[groupBy]}") {
                groupBy = (groupBy + 1) % groupLabels.size
                groupValue = null
                refilter()
            }
            add(viewLabels[viewMode]) {
                viewMode = (viewMode + 1) % viewLabels.size
                Prefs.sp(ctx).edit().putInt("sync_view", viewMode).apply()
                grid.adapter = adapter
                refilter()
            }
            add(if (onlyNew) "Hanya yang baru" else "Semua file", onlyNew) {
                onlyNew = !onlyNew
                refilter()
            }
            add(if (query.isEmpty()) "🔍" else "🔍 \"$query\"") { showSearch() }
            add("↻") { reload() }
            add("Putus") { onDisconnect() }
        }
    }

    // ---------- aksi ----------

    private fun reload() {
        val c = client ?: return
        busy = true
        cancel.set(false)
        status("Memuat ulang daftar…")
        updateChrome()
        Thread {
            var err: String? = null
            var items: List<SyncClient.Item> = emptyList()
            try {
                items = c.list()
            } catch (e: Exception) {
                err = e.message ?: e.javaClass.simpleName
            }
            handler.post {
                busy = false
                if (!disposed && active && client === c) {
                    if (err != null) {
                        status("Gagal: $err")
                    } else {
                        all = items
                        selected.retainAll(items.map { it.rel }.toSet())
                        noThumb.clear()
                        status("Folder \"${c.shareLabel}\" · ${items.size} file")
                    }
                    refilter()
                }
            }
        }.start()
    }

    private fun uniqueFile(dir: File, name: String): File {
        var f = File(dir, name)
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 2
        while (f.exists()) f = File(dir, "$base (${i++})$ext")
        return f
    }

    private fun previewFile(item: SyncClient.Item): File =
        File(File(previewDir, Resume.key(keyOf(item))), Vault.sanitize(item.name))

    private fun progress(head: String): (Long, Long) -> Unit {
        var last = 0L
        return { done, total ->
            val now = System.currentTimeMillis()
            if (now - last > 250 || done == total) {
                last = now
                val pct = if (total > 0) (done * 100 / total).toInt() else 100
                handler.post { if (!disposed && busy) status("$head · $pct%") }
            }
        }
    }

    /** Jalankan [work] di latar; status akhirnya dari nilai balik atau kesalahannya. */
    private fun task(work: () -> String, after: () -> Unit = {}) {
        busy = true
        cancel.set(false)
        updateChrome()
        Thread {
            var ok = false
            val msg = try {
                work().also { ok = true }
            } catch (e: Cancelled) {
                "Dibatalkan. Bagian yang sudah diterima disimpan untuk dilanjutkan."
            } catch (e: Exception) {
                "Gagal: ${e.message ?: e.javaClass.simpleName}"
            }
            handler.post {
                busy = false
                if (!disposed && active) {
                    refilter()
                    status(msg)
                    if (ok) after()
                }
            }
        }.start()
    }

    private fun copyItems(list: List<SyncClient.Item>) {
        val c = client ?: return
        if (busy) return
        if (list.isEmpty()) {
            status("Tidak ada file untuk disalin")
            return
        }
        selected.clear()
        refilter()
        val label = "Sinkron " + c.serverName
        var ok = 0
        task({
            try {
                for ((i, item) in list.withIndex()) {
                    if (cancel.get()) throw Cancelled()
                    val dir = Vault.sourceDir(ctx, label)
                    if (dir.usableSpace < item.size + 20L * 1024 * 1024) throw SyncError("Ruang penyimpanan kurang")
                    val target = uniqueFile(dir, Vault.sanitize(item.name))
                    val head = "Menyalin ${i + 1}/${list.size}: ${item.name}"
                    handler.post { if (!disposed) status(head) }
                    val ready = previewFile(item)
                    if (ready.isFile && ready.length() == item.size) {
                        ready.copyTo(target)
                    } else {
                        c.fetch(item, partDir, target, progress(head), cancel)
                    }
                    val rel = Vault.relOf(ctx, target)
                    Vault.record(ctx, rel, label, "sync", System.currentTimeMillis())
                    if (item.mtime > 0) target.setLastModified(item.mtime)
                    if (item.tags.isNotEmpty() || item.coll.isNotEmpty() || item.fav) {
                        VaultMeta.put(ctx, rel, VaultMeta.Attr(item.tags, item.coll, item.fav))
                    }
                    val key = keyOf(item)
                    SyncClient.markDone(ctx, key)
                    doneSet.add(key)
                    ok++
                }
            } catch (e: Cancelled) {
                throw e
            } catch (e: Exception) {
                throw SyncError("setelah $ok file: ${e.message ?: e.javaClass.simpleName}")
            }
            "Selesai: $ok file disalin ke Brankas"
        })
    }

    private fun preview(item: SyncClient.Item) {
        val c = client ?: return
        if (busy) return
        val dest = previewFile(item)
        if (dest.isFile && dest.length() == item.size) {
            showPreview(item, dest)
            return
        }
        val load = {
            val head = "Memuat pratinjau: ${item.name}"
            status(head)
            task({
                dest.parentFile?.mkdirs()
                if ((dest.parentFile?.usableSpace ?: 0L) < item.size + 20L * 1024 * 1024) throw SyncError("Ruang penyimpanan kurang")
                dest.delete()
                c.fetch(item, partDir, dest, progress(head), cancel)
                ""
            }) { showPreview(item, dest) }
        }
        if (item.size > 30L * 1024 * 1024) {
            confirm("Pratinjau perlu mengunduh ${FileOps.formatSize(item.size)} dulu. Lanjut?", "Unduh") { load() }
        } else {
            load()
        }
    }

    private fun showPreview(item: SyncClient.Item, f: File) {
        previewItem = item
        main.visibility = View.GONE
        previewBox.visibility = View.VISIBLE
        previewBar.removeAllViews()
        previewBar.addView(chip(if (isDone(item)) "⤓ Salin lagi" else "⤓ Salin ke Brankas", true) {
            hidePreview()
            copyItems(listOf(item))
        }, chipLp())
        previewBar.addView(chip("Info", false) {
            hidePreview()
            showInfo(listOf(item))
        }, chipLp())
        viewer.open(f)
    }

    private fun hidePreview() {
        if (previewItem != null) viewer.stopAll()
        previewItem = null
        previewBox.visibility = View.GONE
        main.visibility = View.VISIBLE
    }

    private fun showInfo(items: List<SyncClient.Item>) {
        if (items.isEmpty()) return
        val text = if (items.size == 1) {
            val e = items[0]
            "${e.name}\nUkuran: ${FileOps.formatSize(e.size)} (${e.size} B)\nDiubah: ${dateFmt.format(Date(e.mtime))}" +
                "\nJenis: ${typeLabels[typeOf(e.name)]}\nSumber: ${e.src}\nLokasi di sumber: ${e.rel}" +
                (if (e.coll.isNotEmpty()) "\nKoleksi: ${e.coll}" else "") +
                (if (e.tags.isNotEmpty()) "\nTag: " + e.tags.joinToString(" ") { "#$it" } else "") +
                (if (e.fav) "\n★ Favorit" else "") +
                (if (isDone(e)) "\n✓ Sudah disalin" else "\nBelum disalin")
        } else {
            "${items.size} file · ${FileOps.formatSize(items.sumOf { it.size })}\n" +
                "${items.count { !isDone(it) }} belum disalin"
        }
        openBar()
        val sc = ScrollView(ctx)
        val tv = TextView(ctx)
        tv.text = text
        tv.setTextColor(p.display)
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        sc.addView(tv)
        barHost.addView(sc, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(110)))
        val row = LinearLayout(ctx)
        row.addView(chip("Tutup", false) { hideBar() }, chipLp())
        barHost.addView(row)
    }

    // ---------- bar sebaris ----------

    private fun openBar() {
        hideBar()
        barHost.visibility = View.VISIBLE
    }

    private fun hideBar() {
        endInput()
        inputView = null
        barHost.removeAllViews()
        barHost.visibility = View.GONE
    }

    private fun confirm(msg: String, okLabel: String, ok: () -> Unit) {
        openBar()
        val tv = TextView(ctx)
        tv.text = msg
        tv.setTextColor(p.display)
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        barHost.addView(tv)
        val row = LinearLayout(ctx)
        row.addView(chip(okLabel, true) {
            hideBar()
            ok()
        }, chipLp())
        row.addView(chip("Batal", false) { hideBar() }, chipLp())
        barHost.addView(row)
    }

    private fun showSearch() {
        openBar()
        val row = LinearLayout(ctx)
        row.gravity = Gravity.CENTER_VERTICAL
        val et = EditText(ctx)
        et.hint = "Nama, sumber, koleksi, tag"
        et.setHintTextColor(p.displaySub)
        et.setText(query)
        et.setSelection(query.length)
        et.setTextColor(p.digitFg)
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        et.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        et.imeOptions = EditorInfo.IME_ACTION_DONE
        et.setPadding(dp(10), 0, dp(10), 0)
        et.background = round(p.digitBg, dp(10).toFloat())
        et.setOnTouchListener { _, ev ->
            if (ev.action == MotionEvent.ACTION_DOWN) beginInput()
            false
        }
        val submit = {
            query = et.text.toString().trim()
            hideBar()
            refilter()
        }
        et.setOnEditorActionListener { _, id, _ ->
            if (id == EditorInfo.IME_ACTION_DONE) submit()
            id == EditorInfo.IME_ACTION_DONE
        }
        inputView = et
        row.addView(et, LinearLayout.LayoutParams(0, dp(34), 1f))
        row.addView(chip("OK", true) { submit() }, chipLp())
        row.addView(chip("Hapus", false) {
            et.setText("")
            submit()
        }, chipLp())
        barHost.addView(row)
        beginInput()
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

    // ---------- thumbnail ----------

    /** Satu sambungan terpisah khusus thumbnail; hanya dipakai di thread [exec]. */
    private fun loadThumb(src: SyncClient, item: SyncClient.Item, key: String): Bitmap? {
        val id = Resume.key(key)
        val file = File(thumbDir, "$id.jpg")
        if (!file.isFile) {
            var c = thumbClient
            if (c == null) {
                c = SyncClient(ctx, src.host, src.port)
                c.connect {}
                if (client !== src) {
                    c.close()
                    return null
                }
                thumbClient = c
            }
            val bytes = c.thumb(item.rel, 256)
            if (bytes == null) {
                noThumb.add(key)
                return null
            }
            thumbDir.mkdirs()
            file.writeBytes(bytes)
        }
        return BitmapFactory.decodeFile(file.path)
    }

    private fun bindThumb(fl: FrameLayout, e: SyncClient.Item) {
        val gl = fl.getChildAt(0) as TextView
        val iv = fl.getChildAt(1) as ImageView
        val ck = fl.getChildAt(2) as TextView
        gl.text = glyph(e.name)
        gl.visibility = View.VISIBLE
        iv.setImageDrawable(null)
        ck.visibility = if (selected.isNotEmpty()) View.VISIBLE else View.GONE
        ck.text = if (e.rel in selected) "✓" else ""
        ck.alpha = if (e.rel in selected) 1f else 0.35f
        val key = keyOf(e)
        iv.tag = key
        if (typeOf(e.name) > 3) return
        val cached = cache.get(key)
        if (cached != null) {
            iv.setImageBitmap(cached)
            gl.visibility = View.GONE
            return
        }
        val c = client ?: return
        if (key in noThumb) return
        try {
            exec.execute {
                if (iv.tag != key || client !== c) return@execute
                val b = try {
                    loadThumb(c, e, key)
                } catch (ex: Exception) {
                    null
                } ?: return@execute
                cache.put(key, b)
                handler.post {
                    if (!disposed && iv.tag == key) {
                        iv.setImageBitmap(b)
                        gl.visibility = View.GONE
                    }
                }
            }
        } catch (ex: Exception) {
        }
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

    private fun text(size: Float, lines: Int, ell: TextUtils.TruncateAt): TextView {
        val t = TextView(ctx)
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        t.maxLines = lines
        t.ellipsize = ell
        return t
    }

    private fun wrap(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    private fun thumbDp(): Int = when (viewMode) {
        0 -> 46
        1 -> 72
        else -> 48
    }

    private fun thumbView(): FrameLayout {
        val fl = FrameLayout(ctx)
        fl.background = round(p.funcBg, dp(8).toFloat())
        fl.clipToOutline = true
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        val gl = TextView(ctx)
        gl.gravity = Gravity.CENTER
        gl.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (viewMode == 2) 16f else 22f)
        fl.addView(gl, FrameLayout.LayoutParams(match, match))
        val iv = ImageView(ctx)
        iv.scaleType = ImageView.ScaleType.CENTER_CROP
        fl.addView(iv, FrameLayout.LayoutParams(match, match))
        val ck = TextView(ctx)
        ck.gravity = Gravity.CENTER
        ck.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        ck.setTextColor(p.opFg)
        ck.background = round(p.opBg, dp(9).toFloat())
        fl.addView(ck, FrameLayout.LayoutParams(dp(18), dp(18), Gravity.TOP or Gravity.END))
        return fl
    }

    /** Sel: [thumbnail, judul, keterangan]; daftar mendatar, grid menurun. */
    private fun makeCell(): LinearLayout {
        val cell = LinearLayout(ctx)
        cell.setPadding(dp(3), dp(3), dp(3), dp(3))
        val col = LinearLayout(ctx)
        col.orientation = LinearLayout.VERTICAL
        col.addView(text(if (viewMode == 0) 13f else if (viewMode == 1) 10f else 8f, 1, TextUtils.TruncateAt.MIDDLE), wrap())
        col.addView(text(if (viewMode == 0) 10f else 8f, if (viewMode == 0) 2 else 1, TextUtils.TruncateAt.END), wrap())
        if (viewMode == 0) {
            cell.gravity = Gravity.CENTER_VERTICAL
            cell.addView(thumbView(), LinearLayout.LayoutParams(dp(thumbDp()), dp(thumbDp())))
            val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            lp.leftMargin = dp(8)
            cell.addView(col, lp)
        } else {
            cell.orientation = LinearLayout.VERTICAL
            cell.addView(thumbView(), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(thumbDp())))
            (col.getChildAt(0) as TextView).gravity = Gravity.CENTER
            (col.getChildAt(1) as TextView).gravity = Gravity.CENTER
            cell.addView(col, wrap())
        }
        return cell
    }

    private inner class ItemAdapter : BaseAdapter() {
        override fun getCount(): Int = rows.size
        override fun getItem(position: Int): Any = rows[position]
        override fun getItemId(position: Int): Long = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            // sel dibuat untuk tampilan tertentu; yang berasal dari tampilan lain dibuang
            val cell = (convertView as? LinearLayout)?.takeIf { it.tag == viewMode } ?: makeCell().also { it.tag = viewMode }
            val thumb = cell.getChildAt(0) as FrameLayout
            val col = cell.getChildAt(1) as LinearLayout
            val t1 = col.getChildAt(0) as TextView
            val t2 = col.getChildAt(1) as TextView
            t1.setTextColor(p.display)
            t2.setTextColor(p.displaySub)
            val row = rows[position]
            if (row is Folder) {
                (thumb.getChildAt(0) as TextView).apply {
                    text = "📂"
                    visibility = View.VISIBLE
                }
                (thumb.getChildAt(1) as ImageView).apply {
                    tag = null
                    setImageDrawable(null)
                }
                thumb.getChildAt(2).visibility = View.GONE
                t1.text = row.label
                t2.text = "${row.count} file"
                cell.setBackgroundColor(0)
                return cell
            }
            val e = row as SyncClient.Item
            bindThumb(thumb, e)
            t1.text = (if (e.fav) "★ " else "") + e.name
            val info = StringBuilder()
            if (isDone(e)) info.append("✓ ")
            info.append(FileOps.formatSize(e.size))
            if (viewMode == 0) {
                info.append(" · ").append(e.src).append(" · ").append(dateFmt.format(Date(e.mtime)))
                if (e.coll.isNotEmpty()) info.append(" · 📂 ").append(e.coll)
                if (e.tags.isNotEmpty()) info.append(" · ").append(e.tags.joinToString(" ") { "#$it" })
            }
            t2.text = info.toString()
            cell.setBackgroundColor(if (e.rel in selected) p.funcBg else 0)
            return cell
        }
    }

    private fun toggle(rel: String) {
        if (!selected.remove(rel)) selected.add(rel)
        refilter()
    }

    private fun build(): View {
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        val wrapH = ViewGroup.LayoutParams.WRAP_CONTENT
        main.orientation = LinearLayout.VERTICAL
        summaryView.setTextColor(p.displaySub)
        summaryView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        summaryView.maxLines = 2
        summaryView.ellipsize = TextUtils.TruncateAt.END
        summaryView.setPadding(dp(4), 0, dp(4), 0)
        main.addView(summaryView, LinearLayout.LayoutParams(match, wrapH))
        main.addView(toolbar, LinearLayout.LayoutParams(match, wrapH))
        barHost.orientation = LinearLayout.VERTICAL
        barHost.visibility = View.GONE
        barHost.setPadding(dp(4), dp(2), dp(4), dp(2))
        main.addView(barHost, LinearLayout.LayoutParams(match, wrapH))
        emptyText.gravity = Gravity.CENTER
        emptyText.setTextColor(p.displaySub)
        emptyText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        main.addView(emptyText, LinearLayout.LayoutParams(match, 0, 1f))
        grid.verticalSpacing = dp(4)
        grid.horizontalSpacing = dp(4)
        grid.stretchMode = GridView.STRETCH_COLUMN_WIDTH
        grid.selector = ColorDrawable(0x00000000)
        grid.overScrollMode = View.OVER_SCROLL_NEVER
        grid.adapter = adapter
        grid.setOnItemClickListener { _, _, pos, _ ->
            val row = rows.getOrNull(pos)
            if (row is Folder) {
                groupValue = row.key
                refilter()
            } else if (row is SyncClient.Item && !busy) {
                if (selected.isNotEmpty()) toggle(row.rel) else preview(row)
            }
        }
        grid.setOnItemLongClickListener { _, _, pos, _ ->
            val row = rows.getOrNull(pos)
            if (row is SyncClient.Item && !busy) toggle(row.rel)
            true
        }
        main.addView(grid, LinearLayout.LayoutParams(match, 0, 1f))

        statusView.gravity = Gravity.CENTER
        statusView.setTextColor(p.displaySub)
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
        statusView.maxLines = 2
        statusView.ellipsize = TextUtils.TruncateAt.END

        previewBox.orientation = LinearLayout.VERTICAL
        previewBox.visibility = View.GONE
        previewBox.addView(viewer.view, LinearLayout.LayoutParams(match, 0, 1f))
        previewBar.gravity = Gravity.CENTER
        previewBox.addView(previewBar, LinearLayout.LayoutParams(match, wrapH))

        val body = FrameLayout(ctx)
        body.addView(main, FrameLayout.LayoutParams(match, match))
        body.addView(previewBox, FrameLayout.LayoutParams(match, match))
        val root = LinearLayout(ctx)
        root.orientation = LinearLayout.VERTICAL
        root.addView(body, LinearLayout.LayoutParams(match, 0, 1f))
        root.addView(statusView, LinearLayout.LayoutParams(match, wrapH))
        return root
    }
}
