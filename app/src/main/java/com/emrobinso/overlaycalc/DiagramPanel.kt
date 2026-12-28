package com.emrobinso.overlaycalc

import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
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
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.compose.ui.platform.ComposeView
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import java.io.File

/** Tab Diagram: sub tab Diagram, Galeri, dan Tempel (JSON/YAML, gitGraph, stateDiagram). */
class DiagramPanel(
    private val ctx: Context,
    private val p: Palette,
    private val setWindowFocusable: (Boolean) -> Unit,
    private val minimize: () -> Unit
) : Panel {

    private companion object {
        const val K_ACTIVE = "diagram_active"
        const val TAB_VIEW = 0
        const val TAB_GALLERY = 1
        const val TAB_PASTE = 2
    }

    private val handler = Handler(Looper.getMainLooper())
    private val store = MindStore(File(ctx.filesDir, "diagram"), ".txt", "Diagram")
    private val owner = OverlayOwner()

    private var tab = TAB_VIEW
    private var name = Prefs.sp(ctx).getString(K_ACTIVE, "") ?: ""
    private var diagram: Diagram? = null
    private val folded = HashSet<String>()
    private var draft = ""
    private var editing = ""
    private var error = ""
    private var inputView: EditText? = null
    private var inputActive = false
    private var disposed = false

    private val root = LinearLayout(ctx)
    private val tabRow = LinearLayout(ctx)
    private val barHost = LinearLayout(ctx)
    private val body = LinearLayout(ctx)
    private val status = TextView(ctx)
    private val canvas = DiagramCanvas(ctx, p) { fold(it) }
    private val compose = ComposeView(ctx).apply { setContent { canvas.Content() } }

    override val view: View get() = root

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            if (!disposed && tab == TAB_GALLERY) render()
        }
    }

    init {
        root.orientation = LinearLayout.VERTICAL
        tabRow.orientation = LinearLayout.HORIZONTAL
        barHost.orientation = LinearLayout.VERTICAL
        body.orientation = LinearLayout.VERTICAL
        status.setTextColor(p.displaySub)
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        status.gravity = Gravity.CENTER
        status.maxLines = 2
        root.addView(tabRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34)))
        root.addView(barHost, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(status, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        try {
            val f = IntentFilter(MindmapTransferActivity.ACTION_CHANGED)
            if (Build.VERSION.SDK_INT >= 33) {
                ctx.registerReceiver(receiver, f, Context.RECEIVER_NOT_EXPORTED)
            } else {
                ctx.registerReceiver(receiver, f)
            }
        } catch (e: Exception) {
        }

        if (store.exists(name)) load(name)
        render()
    }

    /** Dipasang pada view akar jendela sebelum jendela ditampilkan. */
    fun installOwners(windowRoot: View) {
        windowRoot.setViewTreeLifecycleOwner(owner)
        windowRoot.setViewTreeSavedStateRegistryOwner(owner)
    }

    private fun dp(v: Int): Int = (v * ctx.resources.displayMetrics.density).toInt()

    // ---------- siklus hidup ----------

    override fun handleBack(): Boolean {
        if (barHost.childCount > 0) {
            closeBar()
            return true
        }
        if (tab == TAB_VIEW) return false
        switchTab(TAB_VIEW)
        return true
    }

    override fun endInput() {
        if (!inputActive) return
        inputActive = false
        inputView?.let {
            val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.hideSoftInputFromWindow(it.windowToken, 0)
            it.clearFocus()
        }
        setWindowFocusable(false)
    }

    override fun dispose() {
        disposed = true
        endInput()
        handler.removeCallbacksAndMessages(null)
        try {
            ctx.unregisterReceiver(receiver)
        } catch (e: Exception) {
        }
        compose.disposeComposition()
        owner.destroy()
    }

    private fun beginInput(target: EditText) {
        inputView = target
        if (!inputActive) {
            inputActive = true
            setWindowFocusable(true)
        }
        handler.postDelayed({
            if (inputActive && !disposed) {
                target.requestFocus()
                val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showSoftInput(target, InputMethodManager.SHOW_IMPLICIT)
            }
        }, 150)
    }

    // ---------- data ----------

    private fun setActive(v: String) {
        name = v
        Prefs.sp(ctx).edit().putString(K_ACTIVE, v).apply()
    }

    private fun load(target: String): Boolean {
        try {
            val loaded = Diagrams.parse(store.read(target))
            val scene = loaded.scene(canvas.metrics)
            diagram = loaded
            folded.clear()
            setActive(target)
            canvas.show(scene)
            canvas.resetView()
        } catch (e: Exception) {
            flash("Gagal membuka $target: ${e.message}")
            return false
        }
        return true
    }

    private fun open(target: String) {
        if (load(target)) switchTab(TAB_VIEW)
    }

    private fun redraw() {
        val d = diagram ?: return
        canvas.show(d.scene(canvas.metrics, folded))
    }

    private fun fold(key: String) {
        closeBar()
        if (!folded.remove(key)) folded.add(key)
        redraw()
    }

    // ---------- UI dasar ----------

    private fun round(color: Int, radius: Float): GradientDrawable {
        val g = GradientDrawable()
        g.setColor(color)
        g.cornerRadius = radius
        return g
    }

    private fun label(t: String, size: Float, color: Int): TextView {
        val tv = TextView(ctx)
        tv.text = t
        tv.setTextColor(color)
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        return tv
    }

    private fun chip(t: String, accent: Boolean, onClick: () -> Unit): TextView {
        val tv = label(t, 12f, if (accent) p.opFg else p.funcFg)
        tv.gravity = Gravity.CENTER
        tv.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        tv.maxLines = 1
        tv.setPadding(dp(10), 0, dp(10), 0)
        tv.background = round(if (accent) p.opBg else p.funcBg, dp(10).toFloat())
        tv.setOnClickListener { onClick() }
        return tv
    }

    private fun chipLp(weight: Float = 0f): LinearLayout.LayoutParams {
        val w = if (weight > 0f) 0 else ViewGroup.LayoutParams.WRAP_CONTENT
        val lp = LinearLayout.LayoutParams(w, dp(30), weight)
        lp.setMargins(dp(2), dp(2), dp(2), dp(2))
        return lp
    }

    private fun flash(msg: String) {
        status.text = msg
        handler.postDelayed({ status.text = "" }, 2500)
    }

    private fun closeBar() {
        if (barHost.childCount == 0) return
        endInput()
        inputView = null
        barHost.removeAllViews()
    }

    private fun askText(hint: String, initial: String, submit: (String) -> Unit) {
        closeBar()
        val et = field(hint)
        et.setText(initial)
        et.setSelection(et.text.length)
        et.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        et.imeOptions = EditorInfo.IME_ACTION_DONE
        val ok = {
            val v = et.text.toString().trim()
            closeBar()
            if (v.isNotEmpty()) submit(v)
        }
        et.setOnEditorActionListener { _, id, _ ->
            if (id == EditorInfo.IME_ACTION_DONE) ok()
            id == EditorInfo.IME_ACTION_DONE
        }
        val row = LinearLayout(ctx)
        row.gravity = Gravity.CENTER_VERTICAL
        row.addView(et, LinearLayout.LayoutParams(0, dp(34), 1f))
        row.addView(chip("OK", true) { ok() }, chipLp())
        row.addView(chip("Batal", false) { closeBar() }, chipLp())
        barHost.addView(row)
        beginInput(et)
    }

    private fun confirm(question: String, submit: () -> Unit) {
        closeBar()
        val row = LinearLayout(ctx)
        row.gravity = Gravity.CENTER_VERTICAL
        val tv = label(question, 12f, p.display)
        tv.maxLines = 2
        tv.ellipsize = TextUtils.TruncateAt.END
        row.addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(chip("Hapus", true) {
            closeBar()
            submit()
        }, chipLp())
        row.addView(chip("Batal", false) { closeBar() }, chipLp())
        barHost.addView(row)
    }

    private fun field(hint: String): EditText {
        val et = EditText(ctx)
        et.hint = hint
        et.setHintTextColor(p.displaySub)
        et.setTextColor(p.digitFg)
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        et.setPadding(dp(10), dp(4), dp(10), dp(4))
        et.background = round(p.digitBg, dp(10).toFloat())
        et.setOnTouchListener { v, e ->
            if (e.action == MotionEvent.ACTION_DOWN) beginInput(et)
            // biar isi kotak bisa digulir di dalam ScrollView
            v.parent?.requestDisallowInterceptTouchEvent(true)
            false
        }
        return et
    }

    private fun switchTab(target: Int) {
        closeBar()
        endInput()
        inputView = null
        tab = target
        status.text = ""
        render()
    }

    private fun render() {
        tabRow.removeAllViews()
        listOf("Diagram", "Galeri", "Tempel").forEachIndexed { i, t ->
            tabRow.addView(chip(t, i == tab) { switchTab(i) }, chipLp(1f))
        }
        body.removeAllViews()
        when (tab) {
            TAB_GALLERY -> renderGallery()
            TAB_PASTE -> renderPaste()
            else -> renderView()
        }
    }

    private fun scrollBody(): LinearLayout {
        val box = LinearLayout(ctx)
        box.orientation = LinearLayout.VERTICAL
        val scroll = ScrollView(ctx)
        scroll.addView(box, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        body.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        return box
    }

    private fun LinearLayout.addRow(v: View, height: Int = ViewGroup.LayoutParams.WRAP_CONTENT) {
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height)
        lp.setMargins(dp(2), dp(3), dp(2), dp(3))
        addView(v, lp)
    }

    // ---------- sub tab Diagram ----------

    private fun renderView() {
        val d = diagram
        if (d == null || !store.exists(name)) {
            diagram = null
            val box = scrollBody()
            val tv = label("Belum ada diagram yang dibuka.", 12f, p.displaySub)
            tv.gravity = Gravity.CENTER
            box.addRow(tv)
            box.addRow(chip("+ Buat dari contoh", true) { newDiagram() }, dp(34))
            box.addRow(chip("Tempel JSON / YAML / mermaid", false) { switchTab(TAB_PASTE) }, dp(34))
            return
        }
        val title = label("$name · ${d.kind}", 11f, p.displaySub)
        title.gravity = Gravity.CENTER
        title.maxLines = 1
        title.ellipsize = TextUtils.TruncateAt.END
        body.addView(title)
        (compose.parent as? ViewGroup)?.removeView(compose)
        body.addView(compose, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val row = LinearLayout(ctx)
        row.addView(chip("⧉ Salin semua", true) { copyAll() }, chipLp())
        row.addView(chip("✎ Sumber", false) { editSource() }, chipLp())
        if (d is DataTree) row.addView(chip("Buka semua", false) {
            folded.clear()
            redraw()
        }, chipLp())
        row.addView(chip(" − ", false) { canvas.zoom(0.8f) }, chipLp())
        row.addView(chip(" + ", false) { canvas.zoom(1.25f) }, chipLp())
        row.addView(chip("⌖ Pas", false) { canvas.fit() }, chipLp())
        body.addView(ChipBar.fromRow(ctx, row))
    }

    private fun copyAll() {
        try {
            copy(store.read(name), "Sumber diagram disalin ✓")
        } catch (e: Exception) {
            flash("Gagal membaca diagram")
        }
    }

    private fun editSource() {
        try {
            draft = store.read(name)
        } catch (e: Exception) {
            return flash("Gagal membaca diagram")
        }
        editing = name
        error = ""
        switchTab(TAB_PASTE)
    }

    private fun copy(text: String, done: String) {
        try {
            clipboard().setPrimaryClip(ClipData.newPlainText("diagram", text))
            flash(done)
        } catch (e: Exception) {
            flash("Gagal menyalin")
        }
    }

    // ---------- sub tab Galeri ----------

    private fun newDiagram() {
        closeBar()
        val row = LinearLayout(ctx)
        for (t in DiagramTemplates.all) {
            row.addView(chip(t.kind, true) {
                closeBar()
                try {
                    open(store.create(t.kind, t.sample))
                } catch (e: Exception) {
                    flash("Gagal membuat diagram")
                }
            }, chipLp())
        }
        row.addView(chip("Batal", false) { closeBar() }, chipLp())
        barHost.addView(ChipBar.fromRow(ctx, row))
    }

    private fun transfer(export: String?) {
        closeBar()
        try {
            val i = Intent(ctx, MindmapTransferActivity::class.java)
            i.putExtra("diagram", true)
            if (export != null) i.putExtra("export", export)
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(i)
            // jendela melayang diperkecil supaya tidak menutupi penjelajah file
            minimize()
        } catch (e: Exception) {
            flash("Gagal membuka penjelajah file")
        }
    }

    private fun renderGallery() {
        val head = LinearLayout(ctx)
        head.addView(chip("+ Baru", true) { newDiagram() }, chipLp(1f))
        head.addView(chip("📥 Impor file", false) { transfer(null) }, chipLp(1f))
        body.addView(head)

        val box = scrollBody()
        val names = store.list()
        if (names.isEmpty()) {
            val tv = label("Galeri masih kosong", 12f, p.displaySub)
            tv.gravity = Gravity.CENTER
            box.addRow(tv)
            return
        }
        for (n in names) {
            val row = LinearLayout(ctx)
            row.gravity = Gravity.CENTER_VERTICAL
            val tv = label((if (n == name) "● " else "") + n, 13f, p.digitFg)
            tv.maxLines = 2
            tv.ellipsize = TextUtils.TruncateAt.END
            tv.gravity = Gravity.CENTER_VERTICAL
            tv.setPadding(dp(8), 0, dp(8), 0)
            tv.background = round(p.digitBg, dp(8).toFloat())
            tv.setOnClickListener { open(n) }
            row.addView(tv, LinearLayout.LayoutParams(0, dp(38), 1f))
            row.addView(chip("✎", false) { renameDiagram(n) }, chipLp())
            row.addView(chip("📤", false) { transfer(n) }, chipLp())
            row.addView(chip("🗑", false) { deleteDiagram(n) }, chipLp())
            box.addRow(row)
        }
    }

    private fun renameDiagram(old: String) {
        askText("Nama baru", old) {
            try {
                val renamed = store.rename(old, it)
                if (old == name) setActive(renamed)
                if (old == editing) editing = renamed
                render()
            } catch (e: Exception) {
                flash("Gagal mengganti nama")
            }
        }
    }

    private fun deleteDiagram(target: String) {
        confirm("Hapus diagram \"$target\"?") {
            store.delete(target)
            if (target == editing) editing = ""
            if (target == name) {
                setActive("")
                diagram = null
                canvas.show(null)
            }
            render()
        }
    }

    // ---------- sub tab Tempel ----------

    private fun clipboard(): ClipboardManager =
        ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    private fun renderPaste() {
        val box = scrollBody()
        val prompts = LinearLayout(ctx)
        for (t in DiagramTemplates.all) {
            prompts.addView(chip("📋 ${t.kind}", false) {
                copy(t.prompt, "Prompt ${t.kind} disalin ✓ — ganti [TOPIK]")
            }, chipLp())
        }
        box.addView(label("Salin prompt untuk AI:", 11f, p.displaySub))
        box.addView(ChipBar.fromRow(ctx, prompts))

        val et = field("Tempel JSON, YAML, gitGraph, atau stateDiagram di sini")
        et.setText(draft)
        et.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        et.gravity = Gravity.TOP or Gravity.START
        val message = label(error, 12f, 0xFFEF5350.toInt())
        message.gravity = Gravity.CENTER
        message.visibility = if (error.isEmpty()) View.GONE else View.VISIBLE
        et.doAfterTextChanged { draft = it?.toString() ?: "" }
        box.addRow(et, dp(140))

        val tools = LinearLayout(ctx)
        tools.addView(chip("📥 Tempel", false) { pasteInto(et) }, chipLp(1f))
        tools.addView(chip("Bersihkan", false) {
            draft = ""
            editing = ""
            error = ""
            render()
        }, chipLp(1f))
        box.addRow(tools)
        if (editing.isNotEmpty() && store.exists(editing)) {
            box.addRow(chip("Simpan ke \"${editing.take(24)}\"", true) { showDraft(message, editing) }, dp(36))
            box.addRow(chip("Simpan sebagai baru", false) { showDraft(message, "") }, dp(34))
        } else {
            box.addRow(chip("Tampilkan", true) { showDraft(message, "") }, dp(36))
        }
        box.addRow(message)
    }

    /** Android 10+ hanya mengizinkan baca clipboard saat jendela punya fokus. */
    private fun pasteInto(target: EditText) {
        setWindowFocusable(true)
        flash("Membaca clipboard…")
        handler.postDelayed({
            if (disposed) return@postDelayed
            val text = try {
                clipboard().primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString()
            } catch (e: Exception) {
                null
            }
            if (!inputActive) setWindowFocusable(false)
            if (text.isNullOrBlank()) {
                flash("Clipboard kosong")
            } else {
                target.setText(text)
                flash("Ditempel")
            }
        }, 350)
    }

    /** [target] kosong = simpan sebagai diagram baru. Sumber disimpan apa adanya. */
    private fun showDraft(message: TextView, target: String) {
        endInput()
        try {
            val parsed = Diagrams.parse(draft)
            parsed.scene(canvas.metrics)
            val saved = if (target.isEmpty()) {
                store.create(DiagramTemplates.title(draft) ?: parsed.kind, draft)
            } else {
                store.write(target, draft)
                target
            }
            draft = ""
            editing = ""
            error = ""
            open(saved)
        } catch (e: Exception) {
            error = if (e is IllegalArgumentException) e.message ?: "Teks tidak valid" else "Gagal menyimpan"
            message.text = error
            message.visibility = View.VISIBLE
        }
    }
}
