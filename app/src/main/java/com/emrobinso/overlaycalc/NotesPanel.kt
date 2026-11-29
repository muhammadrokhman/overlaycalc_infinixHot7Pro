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
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Tab Catatan: daftar catatan + editor. Tiap catatan disimpan sebagai file .txt
 * di memori internal aplikasi (filesDir/catatan). Baris pertama menjadi judul.
 */
class NotesPanel(
    private val ctx: Context,
    private val p: Palette,
    private val setWindowFocusable: (Boolean) -> Unit
) {
    private class NoteItem(val file: File, val title: String, val preview: String, val mtime: Long)

    private val handler = Handler(Looper.getMainLooper())
    private val density = ctx.resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * density).toInt()

    private val dir = File(ctx.filesDir, "catatan")
    private val dateFmt = SimpleDateFormat("dd MMM yy HH:mm", Locale.getDefault())

    private var items: List<NoteItem> = emptyList()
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
    private val adapter = NoteAdapter()

    val view: View = build()

    init {
        dir.mkdirs()
        reload()
    }

    // ---------- siklus hidup ----------

    /** Dipanggil saat tab ini ditinggalkan. */
    fun onHide() {
        endInput()
        saveCurrent()
        hideBar()
    }

    fun dispose() {
        disposed = true
        saveCurrent()
        handler.removeCallbacksAndMessages(null)
        if (inputActive) {
            inputActive = false
            try {
                val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.hideSoftInputFromWindow(editor.windowToken, 0)
            } catch (e: Exception) {
            }
        }
    }

    fun handleBack(): Boolean {
        if (barHost.visibility == View.VISIBLE) {
            hideBar()
            return true
        }
        if (editing != null) {
            saveAndClose()
            return true
        }
        return false
    }

    private fun beginInput() {
        if (inputActive) return
        inputActive = true
        setWindowFocusable(true)
        handler.postDelayed({
            if (inputActive && !disposed) {
                editor.requestFocus()
                val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT)
            }
        }, 150)
    }

    fun endInput() {
        if (!inputActive) return
        inputActive = false
        try {
            val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.hideSoftInputFromWindow(editor.windowToken, 0)
        } catch (e: Exception) {
        }
        editor.clearFocus()
        setWindowFocusable(false)
    }

    // ---------- data ----------

    private fun reload() {
        val files = dir.listFiles()
        val out = ArrayList<NoteItem>()
        if (files != null) {
            for (f in files) {
                if (!f.isFile || !f.name.endsWith(".txt")) continue
                val t = try {
                    f.readText()
                } catch (e: Exception) {
                    ""
                }
                val lines = t.lines().map { it.trim() }.filter { it.isNotEmpty() }
                val title = if (lines.isNotEmpty()) lines[0] else "(kosong)"
                val preview = if (lines.size > 1) lines[1] else ""
                out.add(NoteItem(f, title, preview, f.lastModified()))
            }
        }
        items = out.sortedByDescending { it.mtime }
        adapter.notifyDataSetChanged()
        titleView.text = "Catatan (${items.size})"
        val empty = items.isEmpty()
        emptyText.visibility = if (empty) View.VISIBLE else View.GONE
        list.visibility = if (empty) View.GONE else View.VISIBLE
    }

    private fun openEditor(file: File?) {
        hideBar()
        val f = file ?: File(dir, "${System.currentTimeMillis()}.txt")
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
        updateCount()
        listPane.visibility = View.GONE
        editPane.visibility = View.VISIBLE
        if (file == null) beginInput()
    }

    private fun saveCurrent() {
        val f = editing ?: return
        val t = editor.text.toString()
        try {
            if (t.isBlank()) {
                if (f.exists()) f.delete()
            } else if (!f.exists() || f.readText() != t) {
                f.writeText(t)
            }
        } catch (e: Exception) {
        }
    }

    private fun saveAndClose() {
        endInput()
        saveCurrent()
        closeEditor()
    }

    private fun closeEditor() {
        editing = null
        editPane.visibility = View.GONE
        listPane.visibility = View.VISIBLE
        reload()
    }

    private fun askDeleteCurrent() {
        val f = editing ?: return
        endInput()
        if (editor.text.toString().isBlank() && !f.exists()) {
            closeEditor()
            return
        }
        showConfirm("Hapus catatan ini?", "Hapus") {
            f.delete()
            closeEditor()
        }
    }

    private fun askDeleteItem(n: NoteItem) {
        showConfirm("Hapus \"${n.title}\"?", "Hapus") {
            n.file.delete()
            reload()
        }
    }

    // ---------- salin, tempel, duplikat ----------

    private fun flash(msg: String) {
        countView.text = msg
        handler.postDelayed({
            if (!disposed) updateCount()
        }, 1500)
    }

    private fun clipboard(): ClipboardManager =
        ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    private fun copyText() {
        val full = editor.text.toString()
        val s = minOf(editor.selectionStart, editor.selectionEnd)
        val e = maxOf(editor.selectionStart, editor.selectionEnd)
        val hasSel = s >= 0 && e > s
        val txt = if (hasSel) full.substring(s, e) else full
        if (txt.isEmpty()) {
            flash("Tidak ada teks")
            return
        }
        clipboard().setPrimaryClip(ClipData.newPlainText("catatan", txt))
        flash(if (hasSel) "Pilihan disalin" else "Semua teks disalin")
    }

    private fun pasteText() {
        if (editing == null) return
        // clipboard hanya bisa dibaca saat jendela memegang fokus
        if (!inputActive) beginInput()
        handler.postDelayed({
            if (!disposed && editing != null) {
                val clip = clipboard().primaryClip
                val txt = if (clip != null && clip.itemCount > 0) {
                    clip.getItemAt(0).coerceToText(ctx).toString()
                } else {
                    ""
                }
                if (txt.isEmpty()) {
                    flash("Clipboard kosong")
                } else {
                    val s = maxOf(0, minOf(editor.selectionStart, editor.selectionEnd))
                    val e = maxOf(0, maxOf(editor.selectionStart, editor.selectionEnd))
                    editor.text.replace(s, e, txt)
                    flash("Ditempel")
                }
            }
        }, 300)
    }

    private fun duplicateFile(src: File): File? {
        return try {
            val lines = src.readText().split("\n").toMutableList()
            val i = lines.indexOfFirst { it.isNotBlank() }
            if (i >= 0) lines[i] = lines[i] + " (salinan)"
            var id = System.currentTimeMillis()
            var f = File(dir, "$id.txt")
            while (f.exists()) {
                id++
                f = File(dir, "$id.txt")
            }
            f.writeText(lines.joinToString("\n"))
            f
        } catch (e: Exception) {
            null
        }
    }

    private fun duplicateCurrent() {
        val f = editing ?: return
        saveCurrent()
        if (!f.exists()) {
            flash("Catatan kosong")
            return
        }
        flash(if (duplicateFile(f) != null) "Digandakan" else "Gagal menggandakan")
    }

    private fun showActions(n: NoteItem) {
        hideBar()
        barHost.visibility = View.VISIBLE
        val tv = TextView(ctx)
        tv.text = "\"${n.title}\""
        tv.setTextColor(p.display)
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        tv.maxLines = 1
        tv.ellipsize = TextUtils.TruncateAt.END
        barHost.addView(tv)
        val row = LinearLayout(ctx)
        row.orientation = LinearLayout.HORIZONTAL
        row.addView(chip("Salin", false) {
            val t = try {
                n.file.readText()
            } catch (e: Exception) {
                ""
            }
            if (t.isNotEmpty()) clipboard().setPrimaryClip(ClipData.newPlainText("catatan", t))
            hideBar()
        }, chipLp())
        row.addView(chip("⧉ Duplikat", false) {
            duplicateFile(n.file)
            hideBar()
            reload()
        }, chipLp())
        row.addView(chip("Hapus", false) { askDeleteItem(n) }, chipLp())
        row.addView(chip("Batal", false) { hideBar() }, chipLp())
        barHost.addView(row)
    }

    private fun updateCount() {
        countView.text = "${editor.text.length} karakter"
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
        tv.maxLines = 2
        tv.ellipsize = TextUtils.TruncateAt.END
        row.addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(chip(okLabel, true) {
            hideBar()
            ok()
        }, chipLp())
        row.addView(chip("Batal", false) { hideBar() }, chipLp())
        barHost.addView(row)
    }

    private fun build(): View {
        val root = LinearLayout(ctx)
        root.orientation = LinearLayout.VERTICAL

        barHost.orientation = LinearLayout.VERTICAL
        barHost.visibility = View.GONE
        barHost.setPadding(dp(4), dp(2), dp(4), dp(2))
        root.addView(barHost, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // panel daftar
        listPane.orientation = LinearLayout.VERTICAL
        val head = LinearLayout(ctx)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL
        titleView.setTextColor(p.display)
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        titleView.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        titleView.setPadding(dp(4), 0, 0, 0)
        head.addView(titleView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(chip("＋ Baru", true) { openEditor(null) }, chipLp())
        listPane.addView(head, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(36)))

        emptyText.text = "Belum ada catatan.\nKetuk ＋ Baru untuk menulis."
        emptyText.gravity = Gravity.CENTER
        emptyText.setTextColor(p.displaySub)
        emptyText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        listPane.addView(emptyText, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        list.divider = ColorDrawable(p.funcBg)
        list.dividerHeight = dp(1)
        list.selector = ColorDrawable(0x00000000)
        list.overScrollMode = View.OVER_SCROLL_NEVER
        list.adapter = adapter
        list.setOnItemClickListener { _, _, pos, _ ->
            if (pos in items.indices) openEditor(items[pos].file)
        }
        list.setOnItemLongClickListener { _, _, pos, _ ->
            if (pos in items.indices) showActions(items[pos])
            true
        }
        listPane.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // panel editor
        editPane.orientation = LinearLayout.VERTICAL
        editPane.visibility = View.GONE
        val eh = LinearLayout(ctx)
        eh.orientation = LinearLayout.HORIZONTAL
        eh.gravity = Gravity.CENTER_VERTICAL
        eh.addView(chip("← Simpan", true) { saveAndClose() }, chipLp())
        countView.gravity = Gravity.CENTER
        countView.setTextColor(p.displaySub)
        countView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        eh.addView(countView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        eh.addView(chip("Hapus", false) { askDeleteCurrent() }, chipLp())
        editPane.addView(eh, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(36)))

        val tools = LinearLayout(ctx)
        tools.orientation = LinearLayout.HORIZONTAL
        tools.addView(chip("Salin", false) { copyText() }, chipLp())
        tools.addView(chip("Tempel", false) { pasteText() }, chipLp())
        tools.addView(chip("Pilih semua", false) { editor.selectAll() }, chipLp())
        tools.addView(chip("⧉ Duplikat", false) { duplicateCurrent() }, chipLp())
        val toolsScroll = HorizontalScrollView(ctx)
        toolsScroll.isHorizontalScrollBarEnabled = false
        toolsScroll.addView(tools, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        editPane.addView(toolsScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(36)))

        editor.hint = "Tulis catatan…"
        editor.setHintTextColor(p.displaySub)
        editor.setTextColor(p.digitFg)
        editor.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        editor.inputType = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        editor.gravity = Gravity.TOP or Gravity.START
        editor.setPadding(dp(10), dp(8), dp(10), dp(8))
        editor.background = round(p.digitBg, dp(12).toFloat())
        editor.doAfterTextChanged { updateCount() }
        editor.setOnTouchListener { _, e ->
            if (e.action == MotionEvent.ACTION_DOWN) beginInput()
            false
        }
        val elp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        elp.setMargins(dp(2), dp(2), dp(2), dp(2))
        editPane.addView(editor, elp)

        root.addView(listPane, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(editPane, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        return root
    }

    private inner class NoteAdapter : BaseAdapter() {
        override fun getCount(): Int = items.size
        override fun getItem(position: Int): Any = items[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val n = items[position]
            val row: LinearLayout
            if (convertView == null) {
                row = LinearLayout(ctx)
                row.orientation = LinearLayout.VERTICAL
                row.setPadding(dp(8), dp(7), dp(8), dp(7))
                val t = TextView(ctx)
                t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                t.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
                t.maxLines = 1
                t.ellipsize = TextUtils.TruncateAt.END
                row.addView(t, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                val pv = TextView(ctx)
                pv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                pv.maxLines = 1
                pv.ellipsize = TextUtils.TruncateAt.END
                row.addView(pv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                val d = TextView(ctx)
                d.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                row.addView(d, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            } else {
                row = convertView as LinearLayout
            }
            val t = row.getChildAt(0) as TextView
            val pv = row.getChildAt(1) as TextView
            val d = row.getChildAt(2) as TextView
            t.text = n.title
            t.setTextColor(p.display)
            pv.text = n.preview
            pv.setTextColor(p.displaySub)
            pv.visibility = if (n.preview.isEmpty()) View.GONE else View.VISIBLE
            d.text = dateFmt.format(Date(n.mtime))
            d.setTextColor(p.displaySub)
            return row
        }
    }
}
