package com.emrobinso.overlaycalc

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.content.ClipData
import android.content.ClipboardManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.VideoView
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.util.Locale

/** ImageView dengan pinch-zoom, geser, dan ketuk dua kali untuk reset. */
class ZoomImageView(context: Context) : ImageView(context) {
    private val m = Matrix()
    private var scale = 1f
    private var minScale = 1f
    private var lastX = 0f
    private var lastY = 0f

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val target = (scale * detector.scaleFactor).coerceIn(minScale, minScale * 8f)
                val f = target / scale
                m.postScale(f, f, detector.focusX, detector.focusY)
                scale = target
                clampAndApply()
                return true
            }
        }
    )

    private val gestures = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                fit()
                return true
            }
        }
    )

    init {
        scaleType = ScaleType.MATRIX
    }

    fun setBitmap(b: Bitmap) {
        setImageBitmap(b)
        fit()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        fit()
    }

    private fun fit() {
        val d = drawable ?: return
        if (width == 0 || height == 0) return
        val dw = d.intrinsicWidth.toFloat()
        val dh = d.intrinsicHeight.toFloat()
        if (dw <= 0f || dh <= 0f) return
        val s = minOf(width / dw, height / dh)
        minScale = s
        scale = s
        m.reset()
        m.postScale(s, s)
        m.postTranslate((width - dw * s) / 2f, (height - dh * s) / 2f)
        imageMatrix = m
    }

    private fun clampAndApply() {
        val d = drawable ?: return
        val v = FloatArray(9)
        m.getValues(v)
        val w = d.intrinsicWidth * v[Matrix.MSCALE_X]
        val h = d.intrinsicHeight * v[Matrix.MSCALE_Y]
        var tx = v[Matrix.MTRANS_X]
        var ty = v[Matrix.MTRANS_Y]
        tx = if (w <= width) (width - w) / 2f else tx.coerceIn(width - w, 0f)
        ty = if (h <= height) (height - h) / 2f else ty.coerceIn(height - h, 0f)
        v[Matrix.MTRANS_X] = tx
        v[Matrix.MTRANS_Y] = ty
        m.setValues(v)
        imageMatrix = m
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(e)
        gestures.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                lastX = e.x
                lastY = e.y
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val idx = if (e.actionIndex == 0) 1 else 0
                lastX = e.getX(idx)
                lastY = e.getY(idx)
            }
            MotionEvent.ACTION_MOVE -> {
                if (!scaleDetector.isInProgress && e.pointerCount == 1) {
                    m.postTranslate(e.x - lastX, e.y - lastY)
                    clampAndApply()
                }
                lastX = e.x
                lastY = e.y
            }
        }
        return true
    }
}

/**
 * Penampil file bawaan: teks, gambar (zoom), audio/video, dan hex untuk file biner.
 */
class FileViewer(
    private val ctx: Context,
    private val p: Palette,
    private val onClose: () -> Unit,
    private val onOpenExternal: (File) -> Unit
) {
    private val handler = Handler(Looper.getMainLooper())
    private val density = ctx.resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * density).toInt()

    private val textLimit = 200 * 1024
    private val hexLimit = 8 * 1024

    private val textExt = setOf(
        "txt", "md", "json", "xml", "html", "htm", "css", "js", "kt", "java", "py", "c", "h", "cpp",
        "sh", "log", "csv", "tsv", "ini", "conf", "cfg", "yml", "yaml", "toml", "gradle", "kts",
        "properties", "srt", "vtt", "svg", "sql", "bat"
    )
    private val imageExt = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp")
    private val videoExt = setOf("mp4", "mkv", "3gp", "webm", "mov", "avi")
    private val audioExt = setOf("mp3", "wav", "ogg", "m4a", "aac", "flac", "opus")

    private val titleView = TextView(ctx)
    private val infoView = TextView(ctx)
    private val body = FrameLayout(ctx)

    private var current: File? = null
    private var list: List<File> = emptyList()
    private var idx = 0
    private var lastText = ""
    private var lastInfo = ""
    private var htmlMode = false
    private var web: WebView? = null
    private val navLabel = TextView(ctx)
    private lateinit var prevBtn: TextView
    private lateinit var nextBtn: TextView
    private lateinit var copyBtn: TextView
    private lateinit var htmlBtn: TextView
    private lateinit var autoBtn: TextView
    private lateinit var intervalBtn: TextView
    private var autoPlay = false
    private val intervals = intArrayOf(2, 3, 5, 10)
    private var intervalIdx = 1
    private val advanceRun = Runnable { advance() }
    private var token = 0
    private var disposed = false

    private var video: VideoView? = null
    private var seek: SeekBar? = null
    private var timeView: TextView? = null
    private var playBtn: TextView? = null
    private var tick: Runnable? = null

    val view: View = build()

    // ---------- API ----------

    fun open(f: File, siblings: List<File> = emptyList()) {
        val i = siblings.indexOf(f)
        if (i >= 0) {
            list = siblings
            idx = i
        } else {
            list = listOf(f)
            idx = 0
        }
        load(f)
    }

    /** Buka lalu langsung putar berurutan (gambar/video/audio berikutnya). */
    fun openAutoplay(f: File, siblings: List<File>) {
        autoPlay = true
        open(f, siblings)
    }

    private fun step(d: Int) {
        val n = idx + d
        if (n < 0 || n >= list.size) return
        idx = n
        load(list[n])
    }

    private fun updateNav() {
        navLabel.text = "${idx + 1} / ${list.size}"
        prevBtn.alpha = if (idx > 0) 1f else 0.35f
        nextBtn.alpha = if (idx < list.size - 1) 1f else 0.35f
    }

    private fun isMedia(f: File): Boolean {
        val e = f.extension.lowercase()
        return e in imageExt || e in videoExt || e in audioExt
    }

    private fun updateAutoUi() {
        val f = current
        val show = f != null && isMedia(f)
        autoBtn.visibility = if (show) View.VISIBLE else View.GONE
        val isImg = f != null && f.extension.lowercase() in imageExt
        intervalBtn.visibility = if (show && isImg) View.VISIBLE else View.GONE
        autoBtn.text = if (autoPlay) "⏸ Henti" else "▶ Putar"
        intervalBtn.text = "${intervals[intervalIdx]}s"
    }

    private fun toggleAuto() {
        autoPlay = !autoPlay
        handler.removeCallbacks(advanceRun)
        updateAutoUi()
        if (autoPlay) {
            val f = current
            if (f == null || !isMedia(f)) {
                advance()
            } else if (f.extension.lowercase() in imageExt) {
                handler.postDelayed(advanceRun, intervals[intervalIdx] * 1000L)
            } else {
                // video/audio: lanjut otomatis saat selesai; mulai jika sedang berhenti
                val v = video
                if (v != null && !v.isPlaying) {
                    v.start()
                    playBtn?.text = "❚❚"
                }
            }
        }
    }

    private fun advance() {
        if (!autoPlay || disposed) return
        var n = idx + 1
        while (n < list.size && !isMedia(list[n])) n++
        if (n >= list.size) {
            autoPlay = false
            updateAutoUi()
            infoView.text = "Putar berurutan selesai"
            return
        }
        idx = n
        load(list[n])
    }

    private fun load(f: File) {
        handler.removeCallbacks(advanceRun)
        stopMedia()
        htmlMode = false
        lastText = ""
        copyBtn.visibility = View.GONE
        htmlBtn.visibility = View.GONE
        updateNav()
        current = f
        updateAutoUi()
        titleView.text = f.name
        body.removeAllViews()
        val my = ++token
        infoView.text = FileOps.formatSize(f.length())
        val ext = f.extension.lowercase()
        when {
            ext in imageExt -> loadImage(f, my)
            ext in videoExt -> showMedia(f, false)
            ext in audioExt -> showMedia(f, true)
            ext in textExt -> loadText(f, my, false)
            else -> loadText(f, my, true)
        }
    }

    /** Tutup tampilan dan hentikan media. */
    fun stopAll() {
        autoPlay = false
        handler.removeCallbacks(advanceRun)
        token++
        stopMedia()
        body.removeAllViews()
    }

    fun pause() {
        try {
            video?.pause()
        } catch (e: Exception) {
        }
        playBtn?.text = "▶"
    }

    fun dispose() {
        disposed = true
        handler.removeCallbacksAndMessages(null)
        stopMedia()
    }

    // ---------- UI dasar ----------

    private fun round(color: Int, radius: Float): GradientDrawable {
        val g = GradientDrawable()
        g.setColor(color)
        g.cornerRadius = radius
        return g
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

    private fun chipLp(): LinearLayout.LayoutParams {
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(30))
        lp.setMargins(dp(2), dp(2), dp(2), dp(2))
        return lp
    }

    private fun build(): View {
        val root = LinearLayout(ctx)
        root.orientation = LinearLayout.VERTICAL

        val head = LinearLayout(ctx)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL
        head.addView(chip("← Kembali", true) { onClose() }, chipLp())
        titleView.setTextColor(p.display)
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        titleView.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        titleView.maxLines = 1
        titleView.ellipsize = TextUtils.TruncateAt.MIDDLE
        titleView.gravity = Gravity.CENTER_VERTICAL
        titleView.setPadding(dp(6), 0, dp(6), 0)
        head.addView(titleView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(chip("↗ Luar", false) {
            val f = current
            if (f != null) onOpenExternal(f)
        }, chipLp())
        root.addView(head, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(36)))

        val nav = LinearLayout(ctx)
        nav.orientation = LinearLayout.HORIZONTAL
        nav.gravity = Gravity.CENTER_VERTICAL
        prevBtn = chip("‹", false) { step(-1) }
        nextBtn = chip("›", false) { step(1) }
        navLabel.setTextColor(p.display)
        navLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        navLabel.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        navLabel.gravity = Gravity.CENTER
        navLabel.minWidth = dp(54)
        nav.addView(prevBtn, chipLp())
        nav.addView(navLabel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        nav.addView(nextBtn, chipLp())
        nav.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
        copyBtn = chip("Salin", false) { copyText() }
        copyBtn.visibility = View.GONE
        nav.addView(copyBtn, chipLp())
        htmlBtn = chip("🌐", false) { toggleHtml() }
        htmlBtn.visibility = View.GONE
        nav.addView(htmlBtn, chipLp())
        autoBtn = chip("▶ Putar", false) { toggleAuto() }
        autoBtn.visibility = View.GONE
        nav.addView(autoBtn, chipLp())
        intervalBtn = chip("3s", false) {
            intervalIdx = (intervalIdx + 1) % intervals.size
            updateAutoUi()
            if (autoPlay) {
                handler.removeCallbacks(advanceRun)
                val cf = current
                if (cf != null && cf.extension.lowercase() in imageExt) {
                    handler.postDelayed(advanceRun, intervals[intervalIdx] * 1000L)
                }
            }
        }
        intervalBtn.visibility = View.GONE
        nav.addView(intervalBtn, chipLp())
        root.addView(nav, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34)))

        root.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        infoView.setTextColor(p.displaySub)
        infoView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
        infoView.gravity = Gravity.CENTER
        infoView.maxLines = 1
        infoView.ellipsize = TextUtils.TruncateAt.END
        root.addView(infoView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return root
    }

    private fun showMessage(msg: String) {
        body.removeAllViews()
        val tv = TextView(ctx)
        tv.text = msg
        tv.gravity = Gravity.CENTER
        tv.setTextColor(p.displaySub)
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        body.addView(tv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun copyText() {
        if (lastText.isEmpty()) return
        try {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("teks", lastText))
            infoView.text = "Tersalin ke clipboard (${lastText.length} karakter)"
        } catch (e: Exception) {
            infoView.text = "Gagal menyalin"
        }
    }

    private fun toggleHtml() {
        if (lastText.isEmpty()) return
        htmlMode = !htmlMode
        if (htmlMode) showHtml() else showMono(lastText, lastInfo, true)
    }

    private fun showHtml() {
        val f = current ?: return
        destroyWeb()
        body.removeAllViews()
        val w = WebView(ctx)
        w.settings.javaScriptEnabled = false
        w.settings.allowFileAccess = true
        w.settings.allowContentAccess = false
        w.setBackgroundColor(0xFFFFFFFF.toInt())
        val base = "file://" + (f.parentFile?.absolutePath ?: "") + "/"
        w.loadDataWithBaseURL(base, lastText, "text/html", "UTF-8", null)
        web = w
        val lp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        lp.setMargins(dp(2), dp(2), dp(2), dp(2))
        body.addView(w, lp)
        infoView.text = "Tampilan HTML (tanpa JavaScript) · 🌐 untuk kembali ke teks"
    }

    private fun destroyWeb() {
        val w = web ?: return
        web = null
        try {
            (w.parent as? ViewGroup)?.removeView(w)
            w.stopLoading()
            w.destroy()
        } catch (e: Exception) {
        }
    }

    private fun showMono(text: String, info: String, copyable: Boolean) {
        destroyWeb()
        body.removeAllViews()
        lastText = if (copyable) text else ""
        lastInfo = info
        copyBtn.visibility = if (copyable) View.VISIBLE else View.GONE
        val ext = current?.extension?.lowercase() ?: ""
        htmlBtn.visibility = if (copyable && (ext == "html" || ext == "htm")) View.VISIBLE else View.GONE
        val sv = ScrollView(ctx)
        sv.background = round(p.digitBg, dp(10).toFloat())
        val tv = TextView(ctx)
        tv.typeface = Typeface.MONOSPACE
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        tv.setTextColor(p.digitFg)
        tv.setPadding(dp(8), dp(6), dp(8), dp(6))
        tv.text = text
        sv.addView(tv, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val lp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        lp.setMargins(dp(2), dp(2), dp(2), dp(2))
        body.addView(sv, lp)
        infoView.text = info
    }

    // ---------- teks & hex ----------

    private fun hexDump(b: ByteArray, n: Int): String {
        val sb = StringBuilder()
        var i = 0
        while (i < n) {
            sb.append(String.format(Locale.US, "%06X  ", i))
            val end = minOf(i + 16, n)
            for (j in i until i + 16) {
                if (j < end) {
                    sb.append(String.format(Locale.US, "%02X ", b[j].toInt() and 0xFF))
                } else {
                    sb.append("   ")
                }
            }
            sb.append(' ')
            for (j in i until end) {
                val c = b[j].toInt() and 0xFF
                sb.append(if (c in 32..126) c.toChar() else '.')
            }
            sb.append('\n')
            i += 16
        }
        return sb.toString()
    }

    private fun loadText(f: File, my: Int, sniff: Boolean) {
        showMessage("Memuat…")
        Thread {
            var data = ByteArray(0)
            var count = 0
            var error: String? = null
            try {
                FileInputStream(f).use { input ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(16 * 1024)
                    var total = 0
                    while (total < textLimit) {
                        val n = input.read(buf, 0, minOf(buf.size, textLimit - total))
                        if (n < 0) break
                        out.write(buf, 0, n)
                        total += n
                    }
                    data = out.toByteArray()
                    count = total
                }
            } catch (e: Exception) {
                error = e.message ?: "Gagal membaca file"
            }
            val size = f.length()
            val truncated = size > textLimit
            var binary = false
            if (sniff) {
                val lim = minOf(count, 4096)
                for (i in 0 until lim) {
                    if (data[i].toInt() == 0) {
                        binary = true
                        break
                    }
                }
            }
            val err = error
            val canCopy = err == null && !binary && count > 0
            val text: String
            val info: String
            if (err != null) {
                text = ""
                info = err
            } else if (count == 0) {
                text = "(file kosong)"
                info = "0 B"
            } else if (binary) {
                text = hexDump(data, minOf(count, hexLimit))
                info = "Hex · ${FileOps.formatSize(minOf(count, hexLimit).toLong())} pertama dari ${FileOps.formatSize(size)}"
            } else {
                val s = String(data, 0, count, Charsets.UTF_8)
                var lines = 1
                for (ch in s) if (ch == '\n') lines++
                text = s
                info = "${FileOps.formatSize(size)} · $lines baris" + if (truncated) " · dipotong (200 KB pertama)" else ""
            }
            handler.post {
                if (!disposed && my == token) {
                    if (err != null) showMessage("Gagal membuka: $err") else showMono(text, info, canCopy)
                }
            }
        }.start()
    }

    // ---------- gambar ----------

    private fun loadImage(f: File, my: Int) {
        showMessage("Memuat gambar…")
        Thread {
            var bmp: Bitmap? = null
            var w = 0
            var h = 0
            try {
                val o1 = BitmapFactory.Options()
                o1.inJustDecodeBounds = true
                BitmapFactory.decodeFile(f.absolutePath, o1)
                w = o1.outWidth
                h = o1.outHeight
                var sample = 1
                while (w / sample > 1600 || h / sample > 1600) sample *= 2
                val o2 = BitmapFactory.Options()
                o2.inSampleSize = sample
                bmp = BitmapFactory.decodeFile(f.absolutePath, o2)
            } catch (e: Throwable) {
                bmp = null
            }
            val result = bmp
            val fw = w
            val fh = h
            handler.post {
                if (!disposed && my == token) {
                    if (result == null) {
                        showMessage("Gagal memuat gambar.\nCoba tombol ↗ Luar.")
                        if (autoPlay) handler.postDelayed(advanceRun, 1500)
                    } else {
                        body.removeAllViews()
                        val iv = ZoomImageView(ctx)
                        body.addView(iv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                        iv.setBitmap(result)
                        infoView.text = "${FileOps.formatSize(f.length())} · $fw×$fh · cubit untuk zoom, ketuk 2× reset"
                        if (autoPlay) {
                            handler.removeCallbacks(advanceRun)
                            handler.postDelayed(advanceRun, intervals[intervalIdx] * 1000L)
                        }
                    }
                }
            }
        }.start()
    }

    // ---------- audio / video ----------

    private fun fmtTime(ms: Int): String {
        val s = if (ms < 0) 0 else ms / 1000
        return String.format(Locale.US, "%d:%02d", s / 60, s % 60)
    }

    private fun showMedia(f: File, audio: Boolean) {
        body.removeAllViews()
        val col = LinearLayout(ctx)
        col.orientation = LinearLayout.VERTICAL

        val vv = VideoView(ctx)
        video = vv
        if (audio) {
            val tv = TextView(ctx)
            tv.text = "🎵\n${f.name}"
            tv.gravity = Gravity.CENTER
            tv.setTextColor(p.display)
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            col.addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            col.addView(vv, LinearLayout.LayoutParams(1, 1))
        } else {
            val box = FrameLayout(ctx)
            box.addView(vv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER))
            col.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }

        val ctl = LinearLayout(ctx)
        ctl.orientation = LinearLayout.HORIZONTAL
        ctl.gravity = Gravity.CENTER_VERTICAL
        val play = chip("❚❚", true) { }
        playBtn = play
        play.setOnClickListener {
            val v = video
            if (v != null) {
                if (v.isPlaying) {
                    v.pause()
                    play.text = "▶"
                } else {
                    v.start()
                    play.text = "❚❚"
                }
            }
        }
        ctl.addView(play, chipLp())
        val sb = SeekBar(ctx)
        seek = sb
        sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) video?.seekTo(progress)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        ctl.addView(sb, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val tm = TextView(ctx)
        timeView = tm
        tm.setTextColor(p.displaySub)
        tm.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
        tm.text = "0:00 / 0:00"
        ctl.addView(tm, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        col.addView(ctl, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(38)))

        body.addView(col, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        vv.setOnPreparedListener {
            sb.max = if (vv.duration > 0) vv.duration else 0
            vv.start()
            play.text = "❚❚"
            startTick()
        }
        vv.setOnCompletionListener {
            play.text = "▶"
            if (autoPlay) advance()
        }
        vv.setOnErrorListener { _, _, _ ->
            showMessage("Gagal memutar file ini.\nCoba tombol ↗ Luar.")
            if (autoPlay) handler.postDelayed(advanceRun, 1500)
            true
        }
        vv.setVideoPath(f.absolutePath)
        infoView.text = FileOps.formatSize(f.length())
    }

    private fun startTick() {
        val r = object : Runnable {
            override fun run() {
                val vv = video ?: return
                if (disposed) return
                val dur = vv.duration
                val pos = vv.currentPosition
                seek?.max = if (dur > 0) dur else 0
                seek?.progress = pos
                timeView?.text = "${fmtTime(pos)} / ${fmtTime(dur)}"
                handler.postDelayed(this, 500)
            }
        }
        tick = r
        handler.postDelayed(r, 500)
    }

    private fun stopMedia() {
        destroyWeb()
        val r = tick
        if (r != null) handler.removeCallbacks(r)
        tick = null
        try {
            video?.stopPlayback()
        } catch (e: Exception) {
        }
        video = null
        seek = null
        timeView = null
        playBtn = null
    }
}
