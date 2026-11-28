package com.emrobinso.overlaycalc

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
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
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged

class AppItem(
    val label: String,
    val pkg: String,
    val icon: Drawable,
    val installTime: Long,
    val isSystem: Boolean
)

/**
 * Panel rahasia: grid aplikasi (3 atau 5 kolom) dengan sembunyikan, sortir, filter, dan cari.
 * Ketuk = buka aplikasi. Tekan lama = sembunyikan / tampilkan lagi.
 */
class SecretPanel(
    private val ctx: Context,
    private val p: Palette,
    private val setWindowFocusable: (Boolean) -> Unit,
    private val onExit: () -> Unit
) {
    private val handler = Handler(Looper.getMainLooper())
    private val density = ctx.resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * density).toInt()

    private val sortLabels = arrayOf("A–Z", "Z–A", "Terbaru", "Terlama")
    private val filterLabels = arrayOf("Semua", "Pengguna", "Sistem", "Tersembunyi")

    private var all: List<AppItem> = emptyList()
    private var shown: List<AppItem> = emptyList()
    private var query = ""
    private var filter = 0
    private var sort = Prefs.secretSort(ctx)
    private var cols = Prefs.secretCols(ctx)
    private var searching = false
    private var disposed = false
    private var loaded = false

    private val grid = GridView(ctx)
    private val search = EditText(ctx)
    private val colsBtn = chip()
    private val sortBtn = chip()
    private val filterBtn = chip()
    private val status = TextView(ctx)
    private val adapter = Adapter()

    val view: View = build()

    init {
        setStatus("Memuat aplikasi…")
        load()
    }

    // ---------- siklus hidup ----------

    fun dispose() {
        disposed = true
        handler.removeCallbacksAndMessages(null)
        if (searching) {
            searching = false
            try {
                val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.hideSoftInputFromWindow(search.windowToken, 0)
            } catch (e: Exception) {
            }
        }
    }

    fun handleBack(): Boolean {
        if (searching) {
            endSearch()
            return true
        }
        return false
    }

    private fun beginSearch() {
        if (searching) return
        searching = true
        setWindowFocusable(true)
        handler.postDelayed({
            if (searching && !disposed) {
                search.requestFocus()
                val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showSoftInput(search, InputMethodManager.SHOW_IMPLICIT)
            }
        }, 150)
    }

    fun endSearch() {
        if (!searching) return
        searching = false
        try {
            val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.hideSoftInputFromWindow(search.windowToken, 0)
        } catch (e: Exception) {
        }
        search.clearFocus()
        setWindowFocusable(false)
    }

    // ---------- data ----------

    private fun load() {
        Thread {
            val pm = ctx.packageManager
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            @Suppress("DEPRECATION")
            val list = pm.queryIntentActivities(intent, 0)
            val items = ArrayList<AppItem>()
            val seen = HashSet<String>()
            for (ri in list) {
                val ai = ri.activityInfo ?: continue
                val pkg = ai.packageName
                if (pkg == ctx.packageName || !seen.add(pkg)) continue
                val label = try {
                    ri.loadLabel(pm).toString()
                } catch (e: Exception) {
                    pkg
                }
                val icon = try {
                    ri.loadIcon(pm)
                } catch (e: Exception) {
                    pm.defaultActivityIcon
                }
                val t = try {
                    pm.getPackageInfo(pkg, 0).firstInstallTime
                } catch (e: Exception) {
                    0L
                }
                val sys = (ai.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                items.add(AppItem(label, pkg, icon, t, sys))
            }
            handler.post {
                if (!disposed) {
                    all = items
                    loaded = true
                    refilter()
                }
            }
        }.start()
    }

    private fun refilter() {
        val hidden = Prefs.hiddenApps(ctx)
        val q = query.trim().lowercase()
        var list = all.filter { a ->
            val isHidden = a.pkg in hidden
            val okFilter = when (filter) {
                0 -> !isHidden
                1 -> !isHidden && !a.isSystem
                2 -> !isHidden && a.isSystem
                else -> isHidden
            }
            okFilter && (q.isEmpty() || a.label.lowercase().contains(q) || a.pkg.lowercase().contains(q))
        }
        list = when (sort) {
            0 -> list.sortedBy { it.label.lowercase() }
            1 -> list.sortedByDescending { it.label.lowercase() }
            2 -> list.sortedByDescending { it.installTime }
            else -> list.sortedBy { it.installTime }
        }
        shown = list
        grid.numColumns = cols
        colsBtn.text = "▦ $cols"
        sortBtn.text = sortLabels[sort]
        filterBtn.text = filterLabels[filter]
        adapter.notifyDataSetChanged()
        if (loaded) {
            setStatus("${shown.size} aplikasi · tekan lama: sembunyikan/tampilkan")
        }
    }

    private fun setStatus(msg: String) {
        status.text = msg
    }

    private fun launch(a: AppItem) {
        endSearch()
        val i = ctx.packageManager.getLaunchIntentForPackage(a.pkg)
        if (i == null) {
            setStatus("Tidak bisa membuka ${a.label}")
            return
        }
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            ctx.startActivity(i)
        } catch (e: Exception) {
            setStatus("Gagal membuka ${a.label}")
        }
    }

    private fun toggleHidden(a: AppItem) {
        endSearch()
        val nowHidden = a.pkg !in Prefs.hiddenApps(ctx)
        Prefs.setHidden(ctx, a.pkg, nowHidden)
        refilter()
        setStatus(if (nowHidden) "${a.label} disembunyikan" else "${a.label} ditampilkan lagi")
    }

    // ---------- UI ----------

    private fun round(color: Int, radius: Float): GradientDrawable {
        val g = GradientDrawable()
        g.setColor(color)
        g.cornerRadius = radius
        return g
    }

    private fun chip(): TextView {
        val tv = TextView(ctx)
        tv.gravity = Gravity.CENTER
        tv.setTextColor(p.funcFg)
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        tv.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        tv.maxLines = 1
        tv.background = round(p.funcBg, dp(10).toFloat())
        tv.isClickable = true
        return tv
    }

    private fun build(): View {
        val root = LinearLayout(ctx)
        root.orientation = LinearLayout.VERTICAL

        // baris 1: cari + keluar
        val row1 = LinearLayout(ctx)
        row1.orientation = LinearLayout.HORIZONTAL
        row1.gravity = Gravity.CENTER_VERTICAL

        search.hint = "Cari aplikasi"
        search.setHintTextColor(p.displaySub)
        search.setTextColor(p.digitFg)
        search.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        search.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        search.imeOptions = EditorInfo.IME_ACTION_DONE
        search.setPadding(dp(12), 0, dp(12), 0)
        search.background = round(p.digitBg, dp(10).toFloat())
        search.doAfterTextChanged {
            query = it?.toString() ?: ""
            refilter()
        }
        search.setOnTouchListener { _, e ->
            if (e.action == MotionEvent.ACTION_DOWN) beginSearch()
            false
        }
        search.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                endSearch()
                true
            } else {
                false
            }
        }
        row1.addView(search, LinearLayout.LayoutParams(0, dp(34), 1f))

        val exit = chip()
        exit.text = "✕ Keluar"
        exit.setOnClickListener {
            endSearch()
            onExit()
        }
        val lpx = LinearLayout.LayoutParams(dp(78), dp(34))
        lpx.leftMargin = dp(4)
        row1.addView(exit, lpx)
        root.addView(row1, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // baris 2: kolom, sortir, filter
        val row2 = LinearLayout(ctx)
        row2.orientation = LinearLayout.HORIZONTAL
        colsBtn.setOnClickListener {
            endSearch()
            cols = if (cols == 3) 5 else 3
            Prefs.setSecretCols(ctx, cols)
            refilter()
        }
        sortBtn.setOnClickListener {
            endSearch()
            sort = (sort + 1) % 4
            Prefs.setSecretSort(ctx, sort)
            refilter()
        }
        filterBtn.setOnClickListener {
            endSearch()
            filter = (filter + 1) % 4
            refilter()
        }
        for (b in listOf(colsBtn, sortBtn, filterBtn)) {
            val lpb = LinearLayout.LayoutParams(0, dp(32), 1f)
            lpb.setMargins(dp(2), dp(4), dp(2), dp(4))
            row2.addView(b, lpb)
        }
        root.addView(row2, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // grid
        grid.numColumns = cols
        grid.verticalSpacing = dp(6)
        grid.stretchMode = GridView.STRETCH_COLUMN_WIDTH
        grid.isVerticalScrollBarEnabled = false
        grid.overScrollMode = View.OVER_SCROLL_NEVER
        grid.selector = ColorDrawable(0x00000000)
        grid.adapter = adapter
        grid.setOnTouchListener { _, e ->
            if (e.action == MotionEvent.ACTION_DOWN) endSearch()
            false
        }
        grid.setOnItemClickListener { _, _, pos, _ ->
            if (pos in shown.indices) launch(shown[pos])
        }
        grid.setOnItemLongClickListener { _, _, pos, _ ->
            if (pos in shown.indices) toggleHidden(shown[pos])
            true
        }
        root.addView(grid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // status
        status.gravity = Gravity.CENTER
        status.setTextColor(p.displaySub)
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
        status.maxLines = 1
        status.ellipsize = TextUtils.TruncateAt.END
        root.addView(status, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        return root
    }

    private fun makeCell(): View {
        val l = LinearLayout(ctx)
        l.orientation = LinearLayout.VERTICAL
        l.gravity = Gravity.CENTER_HORIZONTAL
        l.setPadding(dp(2), dp(6), dp(2), dp(4))
        val img = ImageView(ctx)
        img.scaleType = ImageView.ScaleType.FIT_CENTER
        l.addView(img, LinearLayout.LayoutParams(dp(44), dp(44)))
        val tv = TextView(ctx)
        tv.gravity = Gravity.CENTER
        tv.setTextColor(p.display)
        tv.maxLines = 2
        tv.ellipsize = TextUtils.TruncateAt.END
        l.addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return l
    }

    private inner class Adapter : BaseAdapter() {
        override fun getCount(): Int = shown.size
        override fun getItem(position: Int): Any = shown[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val a = shown[position]
            val v = convertView ?: makeCell()
            val l = v as LinearLayout
            val img = l.getChildAt(0) as ImageView
            val tv = l.getChildAt(1) as TextView
            val sz = if (cols == 5) dp(30) else dp(44)
            val ilp = img.layoutParams as LinearLayout.LayoutParams
            if (ilp.width != sz) {
                ilp.width = sz
                ilp.height = sz
                img.layoutParams = ilp
            }
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (cols == 5) 9f else 11f)
            img.setImageDrawable(a.icon)
            tv.text = a.label
            return v
        }
    }
}
