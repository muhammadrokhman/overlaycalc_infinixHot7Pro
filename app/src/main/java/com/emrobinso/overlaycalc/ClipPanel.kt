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
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Mode Klip: pengelola clipboard + catatan. Ketuk kartu untuk menyalin,
 * tekan lama untuk edit/hapus. Disimpan sebagai .txt di filesDir/klip.
 */
class ClipPanel(
    private val ctx: Context,
    private val p: Palette,
    private val setWindowFocusable: (Boolean) -> Unit
) : Panel {
    private class Clip(val file: File, val text: String, val mtime: Long)

    private val handler = Handler(Looper.getMainLooper())
    private val density = ctx.resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * density).toInt()

    private val dir = File(ctx.filesDir, "klip")
    private val dateFmt = SimpleDateFormat("dd MMM HH:mm", Locale.getDefault())

    private var items: List<Clip> = emptyList()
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
    private val adapter = ClipAdapter()

    override val view: View = build()

    init {
        dir.mkdirs()
        reload()
    }

    // ---------- siklus hidup ----------

    override fun dispose() {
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

    override fun handleBack(): Boolean {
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
            if (inputActive && !disposed && editing != null) {
                editor.requestFocus()
                val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT)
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
        setWindowFocusable(false)
    }

    // ---------- data ----------

    private fun reload() {
        val out = ArrayList<Clip>()
        val files = dir.listFiles()
        if (files != null) {
            for (f in files) {
                if (!f.isFile || !f.name.endsWith(".txt")) continue
                val t = try {
                    f.readText()
                } catch (e: Exception) {
                    ""
                }
                out.add(Clip(f, t, f.lastModified()))
            }
        }
        items = out.sortedByDescending { it.mtime }
        adapter.notifyDataSetChanged()
        titleView.text = "📋 Klip (${items.size})"
        val empty = items.isEmpty()
        emptyText.visibility = if (empty) View.VISIBLE else View.GONE
        list.visibility = if (empty) View.GONE else View.VISIBLE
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
            "Ketuk kartu = salin · tahan = menu"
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
                    flash("Klip disimpan")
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
        editing = null
        editPane.visibility = View.GONE
        listPane.visibility = View.VISIBLE
        updateCount()
        reload()
    }

    private fun showActions(c: Clip) {
        hideBar()
        barHost.visibility = View.VISIBLE
        val row = LinearLayout(ctx)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.addView(chip("Edit", true) {
            hideBar()
            openEditor(c.file)
        }, chipLp())
        row.addView(chip("Salin", false) {
            hideBar()
            copyClip(c)
        }, chipLp())
        row.addView(chip("Hapus", false) {
            hideBar()
            c.file.delete()
            reload()
        }, chipLp())
        row.addView(chip("Batal", false) { hideBar() }, chipLp())
        barHost.addView(row)
    }

    private fun askClearAll() {
        hideBar()
        if (items.isEmpty()) return
        barHost.visibility = View.VISIBLE
        val row = LinearLayout(ctx)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        val tv = TextView(ctx)
        tv.text = "Hapus semua ${items.size} klip?"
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
        head.addView(chip("✎", false) { openEditor(null) }, chipLp())
        head.addView(chip("🗑", false) { askClearAll() }, chipLp())
        listPane.addView(head, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(36)))

        emptyText.text = "Belum ada klip.\nSalin teks di aplikasi lain, lalu ketuk 📥 Ambil.\nAtau ketuk ✎ untuk menulis."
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
            if (pos in items.indices) copyClip(items[pos])
        }
        list.setOnItemLongClickListener { _, _, pos, _ ->
            if (pos in items.indices) showActions(items[pos])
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
        eh.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
        eh.addView(chip("Hapus", false) { askDeleteCurrent() }, chipLp())
        editPane.addView(eh, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(36)))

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
            if (e.action == MotionEvent.ACTION_DOWN) beginInput()
            false
        }
        editPane.addView(editor, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        root.addView(listPane, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(editPane, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        countView.gravity = Gravity.CENTER
        countView.setTextColor(p.displaySub)
        countView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
        countView.text = "Ketuk kartu = salin · tahan = menu"
        root.addView(countView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return root
    }

    private inner class ClipAdapter : BaseAdapter() {
        override fun getCount(): Int = items.size
        override fun getItem(position: Int): Any = items[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val c = items[position]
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
                val m = TextView(ctx)
                m.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                card.addView(m, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            } else {
                card = convertView as LinearLayout
            }
            val t = card.getChildAt(0) as TextView
            val m = card.getChildAt(1) as TextView
            t.text = c.text.trim().ifEmpty { "(kosong)" }
            t.setTextColor(p.digitFg)
            m.text = dateFmt.format(Date(c.mtime)) + " · ${c.text.length} karakter"
            m.setTextColor(p.displaySub)
            return card
        }
    }
}
