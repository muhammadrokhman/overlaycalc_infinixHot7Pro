package com.emrobinso.overlaycalc

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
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
import android.widget.HorizontalScrollView
import androidx.core.widget.doAfterTextChanged
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Papan teks bersama untuk mode Klip (biasa) dan tab Catatan (rahasia).
 * Fitur sama: tag, cari, sematkan, duplikat, bagikan, urut, editor. Beda hanya
 * lokasi simpan (filesDir/<dirName>) dan tampilan judul.
 * Ketuk kartu = edit, tahan = menu.
 */
class ClipPanel(
    private val ctx: Context,
    private val p: Palette,
    private val setWindowFocusable: (Boolean) -> Unit,
    private val dirName: String = "klip",
    private val icon: String = "📋",
    private val label: String = "Klip",
    private val noun: String = "klip"
) : Panel {
    private class Clip(val file: File, val text: String, val mtime: Long, val allTags: List<String>, val ownTitle: String) {
        val title: String get() = ownTitle.ifEmpty { NotesTransfer.defaultTitle(text) }
        val pinned: Boolean get() = PIN in allTags
        val tags: List<String> get() = allTags.filter { it != PIN }
    }

    private val sortLabels = arrayOf("Terbaru", "Terlama", "Judul", "Panjang")
    private var sortMode = 0

    private companion object {
        const val PIN = "!pin"
    }

    private val handler = Handler(Looper.getMainLooper())
    private val density = ctx.resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * density).toInt()

    private val dir = File(ctx.filesDir, dirName)
    private val dateFmt = SimpleDateFormat("dd MMM HH:mm", Locale.getDefault())

    private var items: List<Clip> = emptyList()
    private var shown: List<Clip> = emptyList()
    private var tagFilter: String? = null
    private var query = ""
    private var activeName: String? = null
    private val picked = LinkedHashSet<String>()
    private var discovery: SyncDiscovery? = null
    private var sending: SyncClient? = null
    private var shownPush: SyncServer.NotePush? = null
    private var inputView: EditText? = null
    private val tagFile = File(ctx.filesDir, "$dirName.tags")
    private val tagRow = ChipBar(ctx)
    private var editing: File? = null
    private var inputActive = false
    private var disposed = false

    private val barHost = LinearLayout(ctx)
    private val listPane = LinearLayout(ctx)
    private val editPane = LinearLayout(ctx)
    private val titleView = TextView(ctx)
    private val emptyText = TextView(ctx)
    private val list = ListView(ctx)
    private val countView = TextView(ctx)
    private val editor = EditText(ctx)
    private val titleEdit = EditText(ctx)
    private var editTarget: EditText = editor
    private val adapter = ClipAdapter()

    override val view: View = build()

    /** Di mode biasa (papan "Klip") kiriman masuk ditanyakan di sini; di mode rahasia lewat tab Sinkron. */
    private val pushPoll = object : Runnable {
        override fun run() {
            if (disposed) return
            val push = SyncServer.pushes.firstOrNull()
            if (push != null && push !== shownPush && editing == null) showPush(push)
            if (push == null && shownPush != null) hideBar()
            handler.postDelayed(this, 1000)
        }
    }

    private val changedReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context?, i: android.content.Intent?) {
            if (disposed || i?.getStringExtra("dir") != dirName) return
            if (editing == null) reload()
        }
    }

    init {
        try {
            val f = android.content.IntentFilter(NotesTransfer.ACTION_CHANGED)
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                ctx.registerReceiver(changedReceiver, f, Context.RECEIVER_NOT_EXPORTED)
            } else {
                ctx.registerReceiver(changedReceiver, f)
            }
        } catch (e: Exception) {
        }
    }

    fun onHide() {
        endInput()
    }

    init {
        dir.mkdirs()
        reload()
        if (dirName == "klip") handler.post(pushPoll)
    }

    // ---------- siklus hidup ----------

    override fun dispose() {
        disposed = true
        try {
            ctx.unregisterReceiver(changedReceiver)
        } catch (e: Exception) {
        }
        saveCurrent()
        handler.removeCallbacksAndMessages(null)
        stopDiscovery()
        sending?.let { c -> Thread { c.close() }.start() }
        sending = null
        // mode terima hanya berlaku selama papan ini terbuka
        if (SyncServer.notesOnly) SyncServer.stop()
        if (inputActive) {
            inputActive = false
            try {
                val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.hideSoftInputFromWindow(editor.windowToken, 0)
            } catch (e: Exception) {
            }
        }
    }

    override fun handleBack(): Boolean {
        if (barHost.visibility == View.VISIBLE) {
            hideBar()
            return true
        }
        if (editing != null) {
            saveAndClose()
            return true
        }
        if (picked.isNotEmpty()) {
            clearPicked()
            return true
        }
        return false
    }

    private fun beginInput() {
        if (inputActive) return
        inputActive = true
        setWindowFocusable(true)
        handler.postDelayed({
            val target: EditText? = inputView ?: (if (editing != null) editTarget else null)
            if (inputActive && !disposed && target != null) {
                target.requestFocus()
                val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showSoftInput(target, InputMethodManager.SHOW_IMPLICIT)
            }
        }, 150)
    }

    override fun endInput() {
        if (!inputActive) return
        inputActive = false
        try {
            val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.hideSoftInputFromWindow(editor.windowToken, 0)
        } catch (e: Exception) {
        }
        editor.clearFocus()
        titleEdit.clearFocus()
        inputView?.clearFocus()
        setWindowFocusable(false)
    }

    // ---------- tag ----------

    private fun readTags(): MutableMap<String, List<String>> {
        val m = LinkedHashMap<String, List<String>>()
        try {
            if (tagFile.exists()) {
                for (line in tagFile.readLines()) {
                    val k = line.indexOf('\t')
                    if (k <= 0) continue
                    val tags = line.substring(k + 1).split(',').map { it.trim() }.filter { it.isNotEmpty() }
                    if (tags.isNotEmpty()) m[line.substring(0, k)] = tags
                }
            }
        } catch (e: Exception) {
        }
        return m
    }

    private fun writeTags(m: Map<String, List<String>>) {
        try {
            val sb = StringBuilder()
            for ((k, v) in m) {
                if (v.isNotEmpty()) sb.append(k).append('\t').append(v.joinToString(",")).append('\n')
            }
            tagFile.writeText(sb.toString())
        } catch (e: Exception) {
        }
    }

    private fun parseTags(raw: String): List<String> =
        raw.split(',', ' ', ';', '\n', '\t')
            .map { it.trim().trimStart('#').lowercase() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(8)

    private fun setTags(name: String, tags: List<String>) {
        val m = readTags()
        if (tags.isEmpty()) m.remove(name) else m[name] = tags
        writeTags(m)
    }

    private fun showTagInput(f: File) {
        hideBar()
        barHost.visibility = View.VISIBLE
        val cap = TextView(ctx)
        cap.text = "Tag (pisahkan dengan koma atau spasi)"
        cap.setTextColor(p.displaySub)
        cap.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        barHost.addView(cap)
        val row = LinearLayout(ctx)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        val et = EditText(ctx)
        val curAll = readTags()[f.name] ?: emptyList()
        val cur = curAll.filter { it != PIN }
        val initial = cur.joinToString(" ")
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
            val tags = parseTags(et.text.toString())
            hideBar()
            setTags(f.name, if (PIN in curAll) tags + PIN else tags)
            reload()
            flash(if (tags.isEmpty()) "Tag dihapus" else "Tag: " + tags.joinToString(" ") { "#$it" })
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
        et.hint = "Cari isi atau tag"
        et.setHintTextColor(p.displaySub)
        et.setText(query)
        et.setSelection(query.length)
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
        et.doAfterTextChanged {
            query = it?.toString() ?: ""
            applyFilter()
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
            applyFilter()
        }, chipLp())
        barHost.addView(row)
        beginInput()
    }

    private fun renderTagRow() {
        tagRow.removeAllViews()
        val counts = LinkedHashMap<String, Int>()
        for (c in items) for (t in c.tags) counts[t] = (counts[t] ?: 0) + 1
        val tfNow = tagFilter
        if (tfNow != null && !counts.containsKey(tfNow)) tagFilter = null
        tagRow.visibility = View.VISIBLE
        tagRow.addView(chip("Urut: ${sortLabels[sortMode]}", false) {
            sortMode = (sortMode + 1) % sortLabels.size
            applyFilter()
        }, chipLp())
        tagRow.addView(chip("Semua", tagFilter == null) {
            tagFilter = null
            applyFilter()
        }, chipLp())
        for ((t, n) in counts.entries.sortedBy { it.key }) {
            tagRow.addView(chip("#$t ($n)", tagFilter == t) {
                tagFilter = if (tagFilter == t) null else t
                applyFilter()
            }, chipLp())
        }
    }

    private fun applyFilter() {
        val tf = tagFilter
        val q = query.trim().lowercase()
        val filtered = items.filter { c ->
            (tf == null || tf in c.tags) &&
                (q.isEmpty() || c.text.lowercase().contains(q) || c.title.lowercase().contains(q) || c.tags.any { it.contains(q) })
        }
        val sorted = when (sortMode) {
            1 -> filtered.sortedBy { it.mtime }
            2 -> filtered.sortedBy { it.title.lowercase() }
            3 -> filtered.sortedByDescending { it.text.length }
            else -> filtered.sortedByDescending { it.mtime }
        }
        shown = sorted.filter { it.pinned } + sorted.filter { !it.pinned }
        renderTagRow()
        adapter.notifyDataSetChanged()
        titleView.text = if (tf == null) "$icon $label (${items.size})" else "$icon #$tf (${shown.size})"
        val empty = shown.isEmpty()
        emptyText.text = if (items.isEmpty()) {
            "Belum ada $noun.\nSalin teks di aplikasi lain, lalu ketuk 📥 Ambil.\nAtau ketuk ✎ untuk menulis."
        } else {
            "Tidak ada $noun yang cocok."
        }
        emptyText.visibility = if (empty) View.VISIBLE else View.GONE
        list.visibility = if (empty) View.GONE else View.VISIBLE
    }

    // ---------- data ----------

    private fun reload() {
        val out = ArrayList<Clip>()
        val tagMap = readTags()
        val titles = NotesTransfer.readTitles(ctx, dirName)
        val files = dir.listFiles()
        if (files != null) {
            for (f in files) {
                if (!f.isFile || !f.name.endsWith(".txt")) continue
                val t = try {
                    f.readText()
                } catch (e: Exception) {
                    ""
                }
                out.add(Clip(f, t, f.lastModified(), tagMap[f.name] ?: emptyList(), titles[f.name] ?: ""))
            }
        }
        items = out.sortedByDescending { it.mtime }
        // buang tag milik file yang sudah tidak ada
        val names = items.map { it.file.name }.toSet()
        if (tagMap.keys.any { it !in names }) {
            tagMap.keys.retainAll(names)
            writeTags(tagMap)
        }
        if (titles.keys.retainAll(names)) NotesTransfer.writeTitles(ctx, dirName, titles)
        applyFilter()
    }

    private fun newFile(): File {
        var id = System.currentTimeMillis()
        var f = File(dir, "$id.txt")
        while (f.exists()) {
            id++
            f = File(dir, "$id.txt")
        }
        return f
    }

    private fun clipboard(): ClipboardManager =
        ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    private fun flash(msg: String) {
        countView.text = msg
        handler.postDelayed({
            if (!disposed) updateCount()
        }, 1600)
    }

    private fun updateCount() {
        countView.text = if (editing != null) {
            "${editor.text.length} karakter"
        } else {
            "Ketuk = edit · tahan = menu"
        }
    }

    // ---------- aksi ----------

    private fun copyClip(c: Clip) {
        try {
            clipboard().setPrimaryClip(ClipData.newPlainText("klip", c.text))
            flash("Disalin ✓")
        } catch (e: Exception) {
            flash("Gagal menyalin")
        }
    }

    /** Ambil isi clipboard sistem jadi klip baru (butuh fokus jendela). */
    private fun pasteFromClipboard() {
        hideBar()
        setWindowFocusable(true)
        flash("Membaca clipboard…")
        handler.postDelayed({
            if (disposed) return@postDelayed
            var txt = ""
            try {
                val clip = clipboard().primaryClip
                if (clip != null && clip.itemCount > 0) {
                    txt = clip.getItemAt(0).coerceToText(ctx).toString()
                }
            } catch (e: Exception) {
            }
            if (!inputActive) setWindowFocusable(false)
            if (txt.isBlank()) {
                flash("Clipboard kosong")
            } else if (items.isNotEmpty() && items[0].text == txt) {
                flash("Sudah tersimpan (sama dengan terbaru)")
            } else {
                try {
                    newFile().writeText(txt)
                    flash("Tersimpan")
                } catch (e: Exception) {
                    flash("Gagal menyimpan")
                }
                reload()
            }
        }, 350)
    }

    private fun openEditor(file: File?) {
        hideBar()
        val f = file ?: newFile()
        editing = f
        val text = if (file != null) {
            try {
                file.readText()
            } catch (e: Exception) {
                ""
            }
        } else {
            ""
        }
        editor.setText(text)
        editor.setSelection(text.length)
        titleEdit.setText(NotesTransfer.readTitles(ctx, dirName)[f.name] ?: "")
        titleEdit.hint = NotesTransfer.defaultTitle(text).ifEmpty { "Judul" }
        editTarget = editor
        updateCount()
        listPane.visibility = View.GONE
        editPane.visibility = View.VISIBLE
        if (file == null) beginInput()
    }

    private fun saveCurrent() {
        val f = editing ?: return
        val t = editor.text.toString()
        val title = NotesTransfer.cleanTitle(titleEdit.text.toString())
        try {
            if (t.isBlank() && title.isEmpty()) {
                if (f.exists()) f.delete()
            } else {
                if (!f.exists() || f.readText() != t) f.writeText(t)
                setTitle(f.name, title)
            }
        } catch (e: Exception) {
        }
    }

    private fun setTitle(name: String, title: String) {
        val m = NotesTransfer.readTitles(ctx, dirName)
        if ((m[name] ?: "") == title) return
        if (title.isEmpty()) m.remove(name) else m[name] = title
        NotesTransfer.writeTitles(ctx, dirName, m)
    }

    private fun saveAndClose() {
        endInput()
        saveCurrent()
        editing = null
        editPane.visibility = View.GONE
        listPane.visibility = View.VISIBLE
        updateCount()
        reload()
    }

    private fun showActions(c: Clip) {
        hideBar()
        activeName = c.file.name
        adapter.notifyDataSetChanged()
        barHost.visibility = View.VISIBLE
        val row = LinearLayout(ctx)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.addView(chip("Edit", true) {
            hideBar()
            openEditor(c.file)
        }, chipLp())
        row.addView(chip("🏷 Tag", false) { showTagInput(c.file) }, chipLp())
        row.addView(chip("Salin", false) {
            hideBar()
            copyClip(c)
        }, chipLp())
        row.addView(chip(if (c.pinned) "📌 Lepas" else "📌 Sematkan", false) {
            hideBar()
            val m = readTags()
            val cur = m[c.file.name] ?: emptyList()
            m[c.file.name] = if (PIN in cur) cur.filter { it != PIN } else cur + PIN
            writeTags(m)
            reload()
        }, chipLp())
        row.addView(chip("Duplikat", false) {
            hideBar()
            duplicate(c)
        }, chipLp())
        row.addView(chip("Bagikan", false) {
            hideBar()
            shareText(c.text)
        }, chipLp())
        row.addView(chip("📤 Kirim ke HP", false) { chooseTarget(listOf(c)) }, chipLp())
        if (ShareServer.running) {
            row.addView(chip("🌐 Di browser", false) { showInBrowser(listOf(c)) }, chipLp())
        }
        row.addView(chip("☑ Pilih", false) {
            hideBar()
            togglePick(c.file.name)
        }, chipLp())
        row.addView(chip("Hapus", false) {
            hideBar()
            c.file.delete()
            reload()
        }, chipLp())
        row.addView(chip("Batal", false) { hideBar() }, chipLp())
        barHost.addView(ChipBar.fromRow(ctx, row))
    }

    private fun duplicate(c: Clip) {
        try {
            val f = newFile()
            f.writeText(c.text)
            val tags = c.tags
            if (tags.isNotEmpty()) setTags(f.name, tags)
            if (c.ownTitle.isNotEmpty()) setTitle(f.name, c.ownTitle)
            reload()
            flash("Diduplikat")
        } catch (e: Exception) {
            flash("Gagal menduplikat")
        }
    }

    // ---------- pilih banyak & kirim ke HP lain ----------

    private fun togglePick(name: String) {
        if (!picked.remove(name)) picked.add(name)
        if (picked.isEmpty()) clearPicked() else showPickBar()
        adapter.notifyDataSetChanged()
    }

    private fun clearPicked() {
        picked.clear()
        hideBar()
        adapter.notifyDataSetChanged()
    }

    private fun pickedClips(): List<Clip> = items.filter { it.file.name in picked }

    private fun showPickBar() {
        hideBar()
        barHost.visibility = View.VISIBLE
        val row = LinearLayout(ctx)
        row.addView(chip("📤 Kirim ke HP (${picked.size})", true) { chooseTarget(pickedClips()) }, chipLp())
        if (ShareServer.running) {
            row.addView(chip("🌐 Di browser", false) { showInBrowser(pickedClips()) }, chipLp())
        }
        row.addView(chip("Semua", false) {
            shown.forEach { picked.add(it.file.name) }
            showPickBar()
            adapter.notifyDataSetChanged()
        }, chipLp())
        row.addView(chip("Batal pilih", false) { clearPicked() }, chipLp())
        barHost.addView(ChipBar.fromRow(ctx, row))
    }

    private fun toNote(c: Clip): NotesTransfer.Note {
        val stem = c.file.name.removeSuffix(".txt")
        return NotesTransfer.Note(
            stem, c.text, c.tags, c.pinned, stem.toLongOrNull() ?: c.mtime, c.mtime, c.ownTitle
        )
    }

    private fun showInBrowser(list: List<Clip>) {
        ShareServer.notes = list.map { toNote(it) }
        picked.clear()
        hideBar()
        adapter.notifyDataSetChanged()
        flash("${list.size} $noun bisa dibuka di alamat Server + /n")
    }

    private fun stopDiscovery() {
        val d = discovery ?: return
        discovery = null
        try {
            d.stop()
        } catch (e: Exception) {
        }
    }

    private fun note(text: String): TextView {
        val tv = TextView(ctx)
        tv.text = text
        tv.setTextColor(p.display)
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        tv.setPadding(dp(4), dp(2), dp(4), dp(2))
        return tv
    }

    private fun chooseTarget(list: List<Clip>) {
        hideBar()
        if (list.isEmpty()) return
        if (list.size > SyncServer.MAX_PUSH_NOTES) {
            flash("Maksimal ${SyncServer.MAX_PUSH_NOTES} sekali kirim")
            return
        }
        val json = NotesTransfer.toJson(dirName, list.map { toNote(it) }, "")
        if (json.toByteArray(Charsets.UTF_8).size > SyncServer.MAX_PUSH_BYTES) {
            flash("Terlalu besar, kirim lebih sedikit")
            return
        }
        barHost.visibility = View.VISIBLE
        barHost.addView(note("Kirim ${list.size} $noun ke HP yang sedang menerima atau mengaktifkan Sinkron:"))
        val row = LinearLayout(ctx)
        val devices = ChipBar(ctx)
        val d = SyncDiscovery(ctx) {
            handler.post {
                val cur = discovery ?: return@post
                devices.removeAllViews()
                for (f in cur.snapshot()) {
                    devices.addView(chip("📱 ${f.label}", true) { send(f.host, f.port, json) }, chipLp())
                }
            }
        }
        discovery = d
        d.start()
        row.addView(chip("Masukkan IP", false) { askTargetIp(json) }, chipLp())
        row.addView(chip("Batal", false) { hideBar() }, chipLp())
        barHost.addView(devices)
        barHost.addView(row)
    }

    private fun askTargetIp(json: String) {
        hideBar()
        barHost.visibility = View.VISIBLE
        val row = LinearLayout(ctx)
        row.gravity = Gravity.CENTER_VERTICAL
        val et = EditText(ctx)
        et.hint = "Alamat HP tujuan, mis. 192.168.1.5"
        et.setHintTextColor(p.displaySub)
        et.setTextColor(p.digitFg)
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        et.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        et.setPadding(dp(10), 0, dp(10), 0)
        et.background = round(p.digitBg, dp(10).toFloat())
        et.setOnTouchListener { _, e ->
            if (e.action == MotionEvent.ACTION_DOWN) beginInput()
            false
        }
        inputView = et
        row.addView(et, LinearLayout.LayoutParams(0, dp(34), 1f))
        row.addView(chip("Kirim", true) {
            val parts = et.text.toString().trim().split(":")
            val port = parts.getOrNull(1)?.trim()?.toIntOrNull() ?: SyncServer.PORT
            if (parts[0].isNotBlank()) send(parts[0].trim(), port, json)
        }, chipLp())
        row.addView(chip("Batal", false) { hideBar() }, chipLp())
        barHost.addView(row)
        beginInput()
    }

    private fun send(host: String, port: Int, json: String) {
        picked.clear()
        hideBar()
        adapter.notifyDataSetChanged()
        if (sending != null) {
            flash("Masih mengirim…")
            return
        }
        val c = SyncClient(ctx, host, port)
        sending = c
        countView.text = "Menyambung ke $host…"
        Thread {
            val msg = try {
                val r = c.push(json) { code ->
                    handler.post { if (!disposed) countView.text = "Menunggu diterima di HP tujuan · kode $code" }
                }
                "Terkirim: ${r.first} ditambahkan" + if (r.second > 0) ", ${r.second} sudah ada" else ""
            } catch (e: Exception) {
                "Gagal: ${e.message ?: "tidak tersambung"}"
            }
            handler.post {
                sending = null
                if (!disposed) countView.text = msg
            }
        }.start()
    }

    private fun showPush(push: SyncServer.NotePush) {
        hideBar()
        shownPush = push
        barHost.visibility = View.VISIBLE
        val titles = push.notes.take(3).joinToString(", ") {
            it.title.ifEmpty { NotesTransfer.defaultTitle(it.text) }
        }
        barHost.addView(note("${push.name} mengirim ${push.notes.size} catatan (kode ${push.code}): $titles"))
        val row = LinearLayout(ctx)
        row.addView(chip("Terima", true) {
            push.resolve(dirName)
            hideBar()
        }, chipLp())
        row.addView(chip("Tolak", false) {
            push.resolve(null)
            hideBar()
        }, chipLp())
        barHost.addView(row)
    }

    private fun toggleReceive() {
        hideBar()
        if (SyncServer.running || SyncServer.starting) {
            if (SyncServer.notesOnly) {
                SyncServer.stop()
                flash("Berhenti menerima")
            } else {
                flash("Sinkron sudah hidup, kiriman bisa diterima")
            }
            return
        }
        SyncServer.start(ctx, receiveOnly = true)
        val ip = SyncServer.addresses().firstOrNull() ?: "belum ada jaringan"
        flash("Siap menerima sebagai ${SyncId.name(ctx)} · $ip")
    }

    private fun shareText(text: String) {
        try {
            val i = android.content.Intent(android.content.Intent.ACTION_SEND)
            i.type = "text/plain"
            i.putExtra(android.content.Intent.EXTRA_TEXT, text)
            val ch = android.content.Intent.createChooser(i, "Bagikan teks")
            ch.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(ch)
        } catch (e: Exception) {
            flash("Gagal membuka menu bagikan")
        }
    }

    // ---------- ekspor / impor ----------

    private fun showTransfer() {
        hideBar()
        barHost.visibility = View.VISIBLE
        val scoped = tagFilter != null || query.isNotEmpty()
        val src = if (scoped) shown else items
        val row = LinearLayout(ctx)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        val tag = if (scoped) "terfilter ${src.size}" else "semua ${src.size}"
        if (dirName != "catatan") {
            val on = SyncServer.running && SyncServer.notesOnly
            row.addView(chip(if (on) "📥 Terima dari HP: HIDUP" else "📥 Terima dari HP", on) { toggleReceive() }, chipLp())
        }
        row.addView(chip("Ekspor → Download ($tag)", true) { exportAsk(src, false) }, chipLp())
        row.addView(chip("Ekspor → Bagikan", false) { exportAsk(src, true) }, chipLp())
        row.addView(chip("Impor", false) {
            hideBar()
            try {
                val i = android.content.Intent(ctx, NotesImportActivity::class.java)
                i.putExtra("dir", dirName)
                i.putExtra("label", label)
                i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(i)
            } catch (e: Exception) {
                flash("Gagal membuka impor")
            }
        }, chipLp())
        row.addView(chip("Batal", false) { hideBar() }, chipLp())
        barHost.addView(ChipBar.fromRow(ctx, row))
    }

    private fun exportAsk(src: List<Clip>, share: Boolean) {
        hideBar()
        if (src.isEmpty()) {
            flash("Tidak ada $noun untuk diekspor")
            return
        }
        if (dirName != "catatan") {
            doExport(src, share)
            return
        }
        barHost.visibility = View.VISIBLE
        val msg = TextView(ctx)
        msg.text = "Ekspor keluar dari area privat? Berkas JSON tidak terenkripsi."
        msg.setTextColor(p.displaySub)
        msg.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        msg.setPadding(dp(4), dp(2), dp(4), dp(2))
        barHost.addView(msg)
        val row = LinearLayout(ctx)
        row.orientation = LinearLayout.HORIZONTAL
        row.addView(chip("Lanjut ekspor", true) {
            hideBar()
            doExport(src, share)
        }, chipLp())
        row.addView(chip("Batal", false) { hideBar() }, chipLp())
        barHost.addView(row)
    }

    private fun doExport(src: List<Clip>, share: Boolean) {
        try {
            val notes = src.map {
                NotesTransfer.Note(
                    it.file.name.removeSuffix(".txt"), it.text, it.tags, it.pinned,
                    it.file.name.removeSuffix(".txt").toLongOrNull() ?: it.mtime, it.mtime, it.ownTitle
                )
            }.sortedBy { it.createdAt }
            val ver = try {
                ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: ""
            } catch (e: Exception) {
                ""
            }
            val json = NotesTransfer.toJson(dirName, notes, ver)
            if (share) {
                if (json.length > 200_000) {
                    flash("Terlalu besar untuk Bagikan, pakai Ekspor → Download")
                    return
                }
                shareText(json)
                return
            }
            @Suppress("DEPRECATION")
            val out = File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS), "OverlayCalc")
            out.mkdirs()
            if (!out.isDirectory) throw IllegalStateException("folder")
            val f = File(out, "$dirName-${NotesTransfer.stamp()}.json")
            f.writeText(json)
            flash("${notes.size} $noun → Download/OverlayCalc/${f.name}")
        } catch (e: Exception) {
            flash("Ekspor gagal")
        }
    }

    private fun askClearAll() {
        hideBar()
        if (items.isEmpty()) return
        barHost.visibility = View.VISIBLE
        val row = LinearLayout(ctx)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        val tv = TextView(ctx)
        tv.text = "Hapus semua ${items.size} $noun?"
        tv.setTextColor(p.display)
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        row.addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(chip("Hapus", true) {
            hideBar()
            for (c in items) c.file.delete()
            reload()
        }, chipLp())
        row.addView(chip("Batal", false) { hideBar() }, chipLp())
        barHost.addView(row)
    }

    private fun askDeleteCurrent() {
        val f = editing ?: return
        endInput()
        editing = null
        editor.setText("")
        f.delete()
        editPane.visibility = View.GONE
        listPane.visibility = View.VISIBLE
        updateCount()
        reload()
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

    private fun hideBar() {
        stopDiscovery()
        shownPush = null
        if (activeName != null) {
            activeName = null
            adapter.notifyDataSetChanged()
        }
        if (inputView != null) {
            inputView = null
            if (editing == null) endInput()
        }
        barHost.removeAllViews()
        barHost.visibility = View.GONE
    }

    private fun build(): View {
        val root = LinearLayout(ctx)
        root.orientation = LinearLayout.VERTICAL

        barHost.orientation = LinearLayout.VERTICAL
        barHost.visibility = View.GONE
        barHost.setPadding(dp(4), dp(2), dp(4), dp(2))
        root.addView(barHost, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // daftar
        listPane.orientation = LinearLayout.VERTICAL
        val head = LinearLayout(ctx)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL
        titleView.setTextColor(p.display)
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        titleView.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        titleView.setPadding(dp(4), 0, 0, 0)
        head.addView(titleView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(chip("📥 Ambil", true) { pasteFromClipboard() }, chipLp())
        head.addView(chip(if (query.isEmpty()) "🔍" else "🔍 …", query.isNotEmpty()) { showSearch() }, chipLp())
        head.addView(chip("✎", false) { openEditor(null) }, chipLp())
        head.addView(chip("⇅", false) { showTransfer() }, chipLp())
        head.addView(chip("🗑", false) { askClearAll() }, chipLp())
        listPane.addView(head, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(36)))

        tagRow.visibility = View.GONE
        listPane.addView(tagRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        emptyText.text = "Belum ada $noun.\nSalin teks di aplikasi lain, lalu ketuk 📥 Ambil.\nAtau ketuk ✎ untuk menulis."
        emptyText.gravity = Gravity.CENTER
        emptyText.setTextColor(p.displaySub)
        emptyText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        listPane.addView(emptyText, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        list.divider = ColorDrawable(0x00000000)
        list.dividerHeight = dp(6)
        list.selector = ColorDrawable(0x00000000)
        list.overScrollMode = View.OVER_SCROLL_NEVER
        list.adapter = adapter
        list.setOnItemClickListener { _, _, pos, _ ->
            if (pos in shown.indices) {
                if (picked.isNotEmpty()) togglePick(shown[pos].file.name) else openEditor(shown[pos].file)
            }
        }
        list.setOnItemLongClickListener { _, _, pos, _ ->
            if (pos in shown.indices) showActions(shown[pos])
            true
        }
        listPane.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // editor
        editPane.orientation = LinearLayout.VERTICAL
        editPane.visibility = View.GONE
        val eh = LinearLayout(ctx)
        eh.orientation = LinearLayout.HORIZONTAL
        eh.gravity = Gravity.CENTER_VERTICAL
        eh.addView(chip("← Simpan", true) { saveAndClose() }, chipLp())
        eh.addView(chip("Salin", false) {
            val t = editor.text.toString()
            if (t.isEmpty()) {
                flash("Tidak ada teks")
            } else {
                try {
                    clipboard().setPrimaryClip(ClipData.newPlainText("klip", t))
                    flash("Disalin ✓")
                } catch (e: Exception) {
                    flash("Gagal menyalin")
                }
            }
        }, chipLp())
        eh.addView(chip("Tempel", false) {
            try {
                val clip = clipboard().primaryClip
                val txt = if (clip != null && clip.itemCount > 0) clip.getItemAt(0).coerceToText(ctx).toString() else ""
                if (txt.isEmpty()) {
                    flash("Clipboard kosong")
                } else {
                    val s = editor.selectionStart.coerceAtLeast(0)
                    val e = editor.selectionEnd.coerceAtLeast(s)
                    editor.text.replace(s, e, txt)
                    flash("Ditempel")
                }
            } catch (ex: Exception) {
                flash("Gagal menempel")
            }
        }, chipLp())
        eh.addView(chip("🏷 Tag", false) {
            val f = editing
            if (f != null) {
                saveCurrent()
                if (f.exists()) showTagInput(f) else flash("Tulis isi dulu")
            }
        }, chipLp())
        eh.addView(chip("Hapus", false) { askDeleteCurrent() }, chipLp())
        editPane.addView(ChipBar.fromRow(ctx, eh), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        titleEdit.setHintTextColor(p.displaySub)
        titleEdit.setTextColor(p.digitFg)
        titleEdit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        titleEdit.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        titleEdit.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        titleEdit.imeOptions = EditorInfo.IME_ACTION_DONE
        titleEdit.setPadding(dp(10), 0, dp(10), 0)
        titleEdit.background = round(p.digitBg, dp(10).toFloat())
        titleEdit.setOnTouchListener { _, e ->
            if (e.action == MotionEvent.ACTION_DOWN) {
                editTarget = titleEdit
                beginInput()
            }
            false
        }
        val titleLp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34))
        titleLp.setMargins(0, dp(2), 0, dp(4))
        editPane.addView(titleEdit, titleLp)

        editor.hint = "Tulis atau tempel teks…"
        editor.setHintTextColor(p.displaySub)
        editor.setTextColor(p.digitFg)
        editor.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        editor.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        editor.gravity = Gravity.TOP or Gravity.START
        editor.setPadding(dp(10), dp(8), dp(10), dp(8))
        editor.background = round(p.digitBg, dp(12).toFloat())
        editor.setOnTouchListener { _, e ->
            if (e.action == MotionEvent.ACTION_DOWN) {
                editTarget = editor
                beginInput()
            }
            false
        }
        editPane.addView(editor, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        root.addView(listPane, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(editPane, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        countView.gravity = Gravity.CENTER
        countView.setTextColor(p.displaySub)
        countView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
        countView.text = "Ketuk = edit · tahan = menu"
        root.addView(countView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return root
    }

    private inner class ClipAdapter : BaseAdapter() {
        override fun getCount(): Int = shown.size
        override fun getItem(position: Int): Any = shown[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val c = shown[position]
            val card: LinearLayout
            if (convertView == null) {
                card = LinearLayout(ctx)
                card.orientation = LinearLayout.VERTICAL
                card.setPadding(dp(10), dp(8), dp(10), dp(8))
                card.background = round(p.digitBg, dp(12).toFloat())
                val t = TextView(ctx)
                t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                t.maxLines = 4
                t.ellipsize = TextUtils.TruncateAt.END
                card.addView(t, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                val g = TextView(ctx)
                g.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                g.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
                g.maxLines = 1
                g.ellipsize = TextUtils.TruncateAt.END
                card.addView(g, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                val m = TextView(ctx)
                m.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                card.addView(m, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            } else {
                card = convertView as LinearLayout
            }
            val hot = c.file.name == activeName || c.file.name in picked
            val t = card.getChildAt(0) as TextView
            val g = card.getChildAt(1) as TextView
            val m = card.getChildAt(2) as TextView
            g.text = c.tags.joinToString(" ") { "#$it" }
            g.setTextColor(if (hot) p.opFg else p.opBg)
            g.visibility = if (c.tags.isEmpty()) View.GONE else View.VISIBLE
            card.background = round(if (hot) p.opBg else p.digitBg, dp(12).toFloat())
            val body = c.text.trim().ifEmpty { "(kosong)" }
            val head = (if (c.pinned) "📌 " else "") + c.title
            val sp = android.text.SpannableString(if (head.isEmpty()) body else "$head\n$body")
            sp.setSpan(android.text.style.StyleSpan(Typeface.BOLD), 0, head.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sp.setSpan(android.text.style.RelativeSizeSpan(1.1f), 0, head.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            t.text = sp
            t.setTextColor(if (hot) p.opFg else p.digitFg)
            m.text = dateFmt.format(Date(c.mtime)) + " · ${c.text.length} karakter"
            m.setTextColor(if (hot) p.opFg else p.displaySub)
            return card
        }
    }
}
