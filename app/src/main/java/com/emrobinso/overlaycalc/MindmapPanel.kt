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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import org.w3c.dom.Element
import java.io.File

/** Compose di jendela overlay butuh pemilik lifecycle sendiri (tidak ada Activity). */
internal class OverlayOwner : LifecycleOwner, SavedStateRegistryOwner {
    private val registry = LifecycleRegistry(this)
    private val saved = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry

    init {
        saved.performRestore(null)
        registry.currentState = Lifecycle.State.RESUMED
    }

    fun destroy() {
        registry.currentState = Lifecycle.State.DESTROYED
    }
}

/** Tab Mindmap: sub tab Mindmap, Galeri, dan Tempel. */
class MindmapPanel(
    private val ctx: Context,
    private val p: Palette,
    private val setWindowFocusable: (Boolean) -> Unit,
    private val minimize: () -> Unit
) : Panel {

    private companion object {
        const val K_ACTIVE = "mindmap_active"
        const val K_FAV = "mindmap_template_fav"
        const val K_CATEGORY = "mindmap_template_category"
        const val TAB_MAP = 0
        const val TAB_GALLERY = 1
        const val TAB_PASTE = 2
    }

    private val handler = Handler(Looper.getMainLooper())
    private val store = MindStore(File(ctx.filesDir, "mindmap"))
    private val owner = OverlayOwner()

    private var tab = TAB_MAP
    private var name = Prefs.sp(ctx).getString(K_ACTIVE, "") ?: ""
    private var map: MindMap? = null
    private var selected: Element? = null
    private var draft = ""
    private var error = ""
    private var inputView: EditText? = null
    private var inputActive = false
    private var disposed = false

    private val root = LinearLayout(ctx)
    private val tabRow = LinearLayout(ctx)
    private val barHost = LinearLayout(ctx)
    private val body = LinearLayout(ctx)
    private val status = TextView(ctx)
    private val canvas = MindCanvas(ctx, p, { select(it) }, { fold(it) })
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

        if (store.exists(name)) load(name) else canvas.show(null, null)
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
        if (tab == TAB_MAP) return false
        switchTab(TAB_MAP)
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
        val loaded = try {
            MindMap.parse(store.read(target))
        } catch (e: Exception) {
            flash("Gagal membuka $target: ${e.message}")
            return false
        }
        map = loaded
        selected = null
        setActive(target)
        canvas.resetView()
        canvas.show(loaded, null)
        return true
    }

    private fun open(target: String) {
        if (load(target)) switchTab(TAB_MAP)
    }

    /** Simpan otomatis setelah setiap perubahan. */
    private fun changed() {
        val m = map ?: return
        try {
            store.write(name, m.toXml())
        } catch (e: Exception) {
            flash("Gagal menyimpan")
        }
        canvas.show(m, selected)
    }

    private fun select(node: Element?) {
        closeBar()
        selected = node
        canvas.show(map, node)
    }

    private fun fold(node: Element) {
        closeBar()
        val m = map ?: return
        m.toggleFold(node)
        selected = node
        changed()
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
        listOf("Mindmap", "Galeri", "Tempel").forEachIndexed { i, t ->
            tabRow.addView(chip(t, i == tab) { switchTab(i) }, chipLp(1f))
        }
        body.removeAllViews()
        when (tab) {
            TAB_GALLERY -> renderGallery()
            TAB_PASTE -> renderPaste()
            else -> renderMap()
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

    // ---------- sub tab Mindmap ----------

    private fun renderMap() {
        if (map == null || !store.exists(name)) {
            map = null
            val box = scrollBody()
            val tv = label("Belum ada mindmap yang dibuka.", 12f, p.displaySub)
            tv.gravity = Gravity.CENTER
            box.addRow(tv)
            box.addRow(chip("+ Buat mindmap baru", true) { newMap() }, dp(34))
            box.addRow(chip("Tempel hasil AI", false) { switchTab(TAB_PASTE) }, dp(34))
            return
        }
        val title = label(name, 11f, p.displaySub)
        title.gravity = Gravity.CENTER
        title.maxLines = 1
        title.ellipsize = TextUtils.TruncateAt.END
        body.addView(title)
        (compose.parent as? ViewGroup)?.removeView(compose)
        body.addView(compose, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val row = LinearLayout(ctx)
        row.addView(chip("+ Anak", true) { addNode() }, chipLp())
        row.addView(chip("✎ Ubah", false) { editNode() }, chipLp())
        row.addView(chip("⧉ Salin", false) { copyNode(false) }, chipLp())
        row.addView(chip("⧉ Salin +anak", false) { copyNode(true) }, chipLp())
        row.addView(chip("⧉ Salin semua", false) { copyAll() }, chipLp())
        row.addView(chip("🗑", false) { deleteNode() }, chipLp())
        row.addView(chip("Lipat/Buka", false) { selected?.let { fold(it) } ?: flash("Ketuk node dulu") }, chipLp())
        row.addView(chip(" − ", false) { canvas.zoom(0.8f) }, chipLp())
        row.addView(chip(" + ", false) { canvas.zoom(1.25f) }, chipLp())
        row.addView(chip("⌖ Pas", false) { canvas.fit() }, chipLp())
        body.addView(ChipBar.fromRow(ctx, row))
    }

    private fun addNode() {
        val m = map ?: return
        val parent = selected ?: m.root
        askText("Anak dari: " + m.text(parent).take(30), "") {
            m.addChild(parent, it)
            // pilihan tetap di induk supaya bisa menambah beberapa anak berturut-turut
            selected = parent
            changed()
        }
    }

    private fun editNode() {
        val m = map ?: return
        val node = selected ?: return flash("Ketuk node dulu")
        askText("Teks node", m.text(node)) {
            if (it != m.text(node)) {
                m.setText(node, it)
                changed()
            }
        }
    }

    private fun copyNode(withChildren: Boolean) {
        val m = map ?: return
        val node = selected ?: return flash("Ketuk node dulu")
        val count = m.children(node).size
        copy(m.copyText(node, withChildren), if (withChildren) "Node + $count anak disalin ✓" else "Teks node disalin ✓")
    }

    private fun copyAll() {
        val m = map ?: return
        copy(m.outline(), "Seluruh mindmap disalin ✓")
    }

    private fun copy(text: String, done: String) {
        try {
            clipboard().setPrimaryClip(ClipData.newPlainText("mindmap", text))
            flash(done)
        } catch (e: Exception) {
            flash("Gagal menyalin")
        }
    }

    private fun deleteNode() {
        val m = map ?: return
        val node = selected ?: return flash("Ketuk node dulu")
        if (node === m.root) return flash("Node akar tidak bisa dihapus")
        val sub = if (m.children(node).isEmpty()) "" else " beserta cabangnya"
        confirm("Hapus \"${m.text(node).take(30)}\"$sub?") {
            m.remove(node)
            selected = null
            changed()
        }
    }

    // ---------- sub tab Galeri ----------

    private fun newMap() {
        askText("Nama mindmap baru", "") {
            try {
                open(store.create(it, MindMap.blank(it).toXml()))
            } catch (e: Exception) {
                flash("Gagal membuat mindmap")
            }
        }
    }

    private fun transfer(export: String?) {
        closeBar()
        try {
            val i = Intent(ctx, MindmapTransferActivity::class.java)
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
        head.addView(chip("+ Baru", true) { newMap() }, chipLp(1f))
        head.addView(chip("📥 Impor .mm", false) { transfer(null) }, chipLp(1f))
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
            row.addView(chip("✎", false) { renameMap(n) }, chipLp())
            row.addView(chip("📤", false) { transfer(n) }, chipLp())
            row.addView(chip("🗑", false) { deleteMap(n) }, chipLp())
            box.addRow(row)
        }
    }

    private fun renameMap(old: String) {
        askText("Nama baru", old) {
            try {
                val renamed = store.rename(old, it)
                if (old == name) setActive(renamed)
                render()
            } catch (e: Exception) {
                flash("Gagal mengganti nama")
            }
        }
    }

    private fun deleteMap(target: String) {
        confirm("Hapus mindmap \"$target\"?") {
            store.delete(target)
            if (target == name) {
                setActive("")
                map = null
                selected = null
                canvas.show(null, null)
            }
            render()
        }
    }

    // ---------- sub tab Tempel ----------

    private fun clipboard(): ClipboardManager =
        ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    private fun renderPaste() {
        val box = scrollBody()
        renderTemplates(box)

        val et = field("Tempel hasil AI (.mm) di sini")
        et.setText(draft)
        et.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        et.gravity = Gravity.TOP or Gravity.START
        val message = label(error, 12f, 0xFFEF5350.toInt())
        message.gravity = Gravity.CENTER
        message.visibility = if (error.isEmpty()) View.GONE else View.VISIBLE
        et.doAfterTextChanged { draft = it?.toString() ?: "" }
        box.addRow(et, dp(110))

        val tools = LinearLayout(ctx)
        tools.addView(chip("📥 Tempel", false) { pasteInto(et) }, chipLp(1f))
        tools.addView(chip("Bersihkan", false) {
            et.setText("")
            error = ""
            message.visibility = View.GONE
        }, chipLp(1f))
        box.addRow(tools)
        box.addRow(chip("Tampilkan", true) { showDraft(message) }, dp(36))
        box.addRow(message)
    }

    private fun favorites(): List<String> =
        (Prefs.sp(ctx).getString(K_FAV, "") ?: "").split(',').filter { MindTemplates.byId(it) != null }

    private fun toggleFavorite(id: String) {
        val old = favorites()
        val new = MindTemplates.toggleFavorite(old, id)
        if (new == old) return flash("Favorit maksimal ${MindTemplates.MAX_FAVORITES}. Lepas salah satu dulu")
        Prefs.sp(ctx).edit().putString(K_FAV, new.joinToString(",")).apply()
        render()
    }

    private fun renderTemplates(box: LinearLayout) {
        val fav = favorites()
        val category = Prefs.sp(ctx).getString(K_CATEGORY, null)
            ?.takeIf { it == MindTemplates.FAVORITES || it in MindTemplates.categories }
            ?: MindTemplates.categories.first()
        val chips = LinearLayout(ctx)
        for (c in listOf(MindTemplates.FAVORITES) + MindTemplates.categories) {
            val t = if (c == MindTemplates.FAVORITES) "★ $c (${fav.size}/${MindTemplates.MAX_FAVORITES})" else c
            chips.addView(chip(t, c == category) {
                Prefs.sp(ctx).edit().putString(K_CATEGORY, c).apply()
                render()
            }, chipLp())
        }
        box.addView(ChipBar.fromRow(ctx, chips))

        val list = if (category == MindTemplates.FAVORITES) {
            fav.mapNotNull { MindTemplates.byId(it) }
        } else {
            MindTemplates.all.filter { it.category == category }
        }
        if (list.isEmpty()) {
            val tv = label("Belum ada favorit. Ketuk ☆ pada template.", 12f, p.displaySub)
            tv.gravity = Gravity.CENTER
            box.addRow(tv)
        }
        for (t in list) {
            val row = LinearLayout(ctx)
            row.gravity = Gravity.CENTER_VERTICAL
            row.background = round(p.digitBg, dp(8).toFloat())
            row.setPadding(dp(8), dp(4), dp(4), dp(4))
            val col = LinearLayout(ctx)
            col.orientation = LinearLayout.VERTICAL
            val head = label(t.title, 13f, p.digitFg)
            head.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            col.addView(head)
            val preview = label(t.text.substringBefore('\n'), 11f, p.displaySub)
            preview.maxLines = 2
            preview.ellipsize = TextUtils.TruncateAt.END
            col.addView(preview)
            row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(chip(if (t.id in fav) "★" else "☆", false) { toggleFavorite(t.id) }, chipLp())
            row.addView(chip("📋", true) {
                val hint = if (t.video) "tempel ke wan2-2-fp8da-aoti-preview" else "ganti [TOPIK]"
                copy(t.text, "${t.title} disalin ✓ — $hint")
            }, chipLp())
            box.addRow(row)
        }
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

    private fun showDraft(message: TextView) {
        endInput()
        try {
            val parsed = MindMap.parse(draft)
            val saved = store.create(parsed.text(parsed.root), parsed.toXml())
            draft = ""
            error = ""
            open(saved)
        } catch (e: Exception) {
            error = if (e is IllegalArgumentException) e.message ?: "Teks tidak valid" else "Gagal menyimpan"
            message.text = error
            message.visibility = View.VISIBLE
        }
    }
}
