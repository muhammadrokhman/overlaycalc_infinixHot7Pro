package com.emrobinso.overlaycalc

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Icon
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

class OverlayService : Service() {

    companion object {
        const val ACTION_STOP = "com.emrobinso.overlaycalc.STOP"
        const val ACTION_SHOW = "com.emrobinso.overlaycalc.SHOW"
        private const val CHANNEL_ID = "overlaycalc"
        private const val NOTIF_ID = 1
        private const val SECRET_CODE = "39393939"

        @Volatile
        var running = false
    }

    private lateinit var wm: WindowManager
    private lateinit var lp: WindowManager.LayoutParams
    private var rootView: View? = null
    private var exprView: TextView? = null
    private var resultView: TextView? = null
    private var builtTheme = -1
    private val handler = Handler(Looper.getMainLooper())
    private var secretMode = false
    private var panel: Panel? = null

    // bubble
    private var calcVisible = true
    private var bubbleView: View? = null
    private var bubbleLp: WindowManager.LayoutParams? = null
    private var bubbleX = -1
    private var bubbleY = -1

    // state kalkulator (bertahan saat tema diganti)
    private var expr = ""
    private var lastExpr = ""
    private var justEvaluated = false
    private var error = false

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        handler.post {
            when (key) {
                Prefs.K_THEME -> rebuild()
                Prefs.K_W, Prefs.K_H -> applySize()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        startAsForeground()
        running = true
        Prefs.sp(this).registerOnSharedPreferenceChangeListener(prefListener)
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        try {
            lp = WindowManager.LayoutParams(
                targetW(), targetH(),
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
                PixelFormat.TRANSLUCENT
            )
            lp.gravity = Gravity.TOP or Gravity.START
            lp.x = (screenW() - lp.width) / 2
            lp.y = (screenH() - lp.height) / 2
            clampPos()
            buildView()
            wm.addView(rootView, lp)
        } catch (e: Exception) {
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
        } else if (intent?.action == ACTION_SHOW) {
            if (!calcVisible) showCalc()
        }
        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (rootView != null) applySize()
    }

    override fun onDestroy() {
        running = false
        panel?.dispose()
        panel = null
        SyncServer.stop()
        ShareServer.stop()
        Prefs.sp(this).unregisterOnSharedPreferenceChangeListener(prefListener)
        handler.removeCallbacksAndMessages(null)
        cancelVibration()
        try {
            bubbleView?.let { wm.removeView(it) }
        } catch (e: Exception) {
        }
        bubbleView = null
        try {
            if (calcVisible) rootView?.let { wm.removeView(it) }
        } catch (e: Exception) {
        }
        rootView = null
        super.onDestroy()
    }

    // ---------- notifikasi ----------

    private fun startAsForeground() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Overlay Calc", NotificationManager.IMPORTANCE_LOW)
        )
        val openPi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopPi = PendingIntent.getService(
            this, 1, Intent(this, OverlayService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopAction = Notification.Action.Builder(
            Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
            "Tutup", stopPi
        ).build()
        val showPi = PendingIntent.getService(
            this, 2, Intent(this, OverlayService::class.java).setAction(ACTION_SHOW),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val showAction = Notification.Action.Builder(
            Icon.createWithResource(this, android.R.drawable.ic_menu_view),
            "Tampilkan", showPi
        ).build()
        val n = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_calc)
            .setContentTitle("Overlay Calc aktif")
            .setContentText("Kalkulator melayang sedang tampil")
            .setContentIntent(openPi)
            .addAction(showAction)
            .addAction(stopAction)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    // ---------- ukuran & posisi ----------

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun screenW(): Int = resources.displayMetrics.widthPixels
    private fun screenH(): Int = resources.displayMetrics.heightPixels

    private fun targetW(): Int =
        (screenW() * Prefs.widthPct(this) / 100f).toInt().coerceIn(dp(120), screenW())

    private fun targetH(): Int =
        (screenH() * Prefs.heightPct(this) / 100f).toInt().coerceIn(dp(200), screenH())

    private fun clampPos() {
        lp.x = lp.x.coerceIn(0, maxOf(0, screenW() - lp.width))
        lp.y = lp.y.coerceIn(0, maxOf(0, screenH() - lp.height))
    }

    private fun applySize() {
        val v = rootView ?: return
        lp.width = targetW()
        lp.height = targetH()
        clampPos()
        if (!calcVisible) return
        try {
            wm.updateViewLayout(v, lp)
        } catch (e: Exception) {
        }
        bubbleLp?.let { clampBubble(it) }
        updateBubble()
    }

    private fun rebuild() {
        val old = rootView ?: return
        if (calcVisible) {
            try {
                wm.removeView(old)
            } catch (e: Exception) {
            }
        }
        lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        buildView()
        if (calcVisible) {
            try {
                wm.addView(rootView, lp)
            } catch (e: Exception) {
                stopSelf()
            }
        }
        if (bubbleView != null) rebuildBubble()
    }

    // ---------- bubble ----------

    private fun minimizeToBubble() {
        panel?.endInput()
        hideCalc()
        showBubble()
    }

    private fun hideCalc() {
        if (!calcVisible) return
        calcVisible = false
        try {
            rootView?.let { wm.removeView(it) }
        } catch (e: Exception) {
        }
    }

    private fun showCalc() {
        if (calcVisible) return
        val v = rootView ?: return
        lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        clampPos()
        try {
            wm.addView(v, lp)
            calcVisible = true
        } catch (e: Exception) {
        }
    }

    private fun toggleCalc() {
        if (calcVisible) {
            panel?.endInput()
            hideCalc()
        } else {
            showCalc()
        }
    }

    private fun bubbleSize(): Int = dp(52)

    private fun clampBubble(b: WindowManager.LayoutParams) {
        b.x = b.x.coerceIn(0, maxOf(0, screenW() - bubbleSize()))
        b.y = b.y.coerceIn(0, maxOf(0, screenH() - bubbleSize()))
    }

    private fun updateBubble() {
        val v = bubbleView ?: return
        val b = bubbleLp ?: return
        try {
            wm.updateViewLayout(v, b)
        } catch (e: Exception) {
        }
    }

    private fun rebuildBubble() {
        try {
            bubbleView?.let { wm.removeView(it) }
        } catch (e: Exception) {
        }
        bubbleView = null
        showBubble()
    }

    private fun closeBubble() {
        cancelVibration()
        try {
            bubbleView?.let { wm.removeView(it) }
        } catch (e: Exception) {
        }
        bubbleView = null
        if (!calcVisible) stopSelf()
    }

    private fun cancelVibration() {
        try {
            (getSystemService(VIBRATOR_SERVICE) as Vibrator).cancel()
        } catch (e: Exception) {
        }
    }

    private fun vibrateLong() {
        try {
            val vib = getSystemService(VIBRATOR_SERVICE) as Vibrator
            vib.vibrate(VibrationEffect.createOneShot(2000, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (e: Exception) {
        }
    }

    private fun showBubble() {
        if (bubbleView != null) return
        val p = Themes.get(Prefs.theme(this))
        val size = bubbleSize()
        val bg = GradientDrawable()
        bg.shape = GradientDrawable.OVAL
        bg.setColor(p.opBg)
        bg.setStroke(dp(2), p.barBg)

        val iv = ImageView(this)
        iv.setImageResource(R.drawable.ic_stat_calc)
        iv.setColorFilter(p.opFg)
        iv.scaleType = ImageView.ScaleType.FIT_CENTER
        iv.setPadding(dp(13), dp(13), dp(13), dp(13))
        iv.background = bg
        iv.elevation = dp(6).toFloat()

        val b = WindowManager.LayoutParams(
            size, size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        b.gravity = Gravity.TOP or Gravity.START
        if (bubbleX < 0) {
            bubbleX = screenW() - size
            bubbleY = (screenH() * 0.3f).toInt()
        }
        b.x = bubbleX
        b.y = bubbleY
        clampBubble(b)

        val slop = ViewConfiguration.get(this).scaledTouchSlop
        val holdMs = 500L
        val closeMs = 2500L
        val normal = p.opBg
        iv.setOnTouchListener(object : View.OnTouchListener {
            var sx = 0f
            var sy = 0f
            var ox = 0
            var oy = 0
            var downAt = 0L
            var moved = false
            var armed = false
            val armRun = Runnable {
                armed = true
                bg.setColor(Color.RED)
                vibrateLong()
            }
            val closeRun = Runnable { closeBubble() }

            private fun stopTimers() {
                handler.removeCallbacks(armRun)
                handler.removeCallbacks(closeRun)
                if (armed) {
                    armed = false
                    cancelVibration()
                    bg.setColor(normal)
                }
            }

            override fun onTouch(v: View, e: MotionEvent): Boolean {
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> {
                        sx = e.rawX
                        sy = e.rawY
                        ox = b.x
                        oy = b.y
                        downAt = System.currentTimeMillis()
                        moved = false
                        armed = false
                        handler.postDelayed(armRun, holdMs)
                        handler.postDelayed(closeRun, closeMs)
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = e.rawX - sx
                        val dy = e.rawY - sy
                        if (!moved && (Math.abs(dx) > slop || Math.abs(dy) > slop)) {
                            moved = true
                            stopTimers()
                        }
                        if (moved) {
                            b.x = ox + dx.toInt()
                            b.y = oy + dy.toInt()
                            clampBubble(b)
                            bubbleX = b.x
                            bubbleY = b.y
                            try {
                                wm.updateViewLayout(v, b)
                            } catch (ex: Exception) {
                            }
                        }
                    }
                    MotionEvent.ACTION_UP -> {
                        val wasArmed = armed
                        stopTimers()
                        if (moved) {
                            b.x = if (b.x + bubbleSize() / 2 < screenW() / 2) 0 else screenW() - bubbleSize()
                            bubbleX = b.x
                            bubbleY = b.y
                            try {
                                wm.updateViewLayout(v, b)
                            } catch (ex: Exception) {
                            }
                        } else if (!wasArmed && System.currentTimeMillis() - downAt < holdMs) {
                            toggleCalc()
                        }
                    }
                    MotionEvent.ACTION_CANCEL -> stopTimers()
                }
                return true
            }
        })

        try {
            wm.addView(iv, b)
            bubbleView = iv
            bubbleLp = b
        } catch (e: Exception) {
            if (!calcVisible) showCalc()
        }
    }

    // ---------- mode rahasia ----------

    private fun enterSecret() {
        secretMode = true
        handler.post { rebuild() }
    }

    private fun exitSecret() {
        secretMode = false
        handler.post { rebuild() }
    }

    private fun setWindowFocusable(on: Boolean) {
        val v = rootView ?: return
        lp.flags = if (on) {
            lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        } else {
            lp.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        }
        try {
            wm.updateViewLayout(v, lp)
        } catch (e: Exception) {
        }
    }

    private fun openPermission() {
        val i = Intent(this, PermissionActivity::class.java)
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            startActivity(i)
        } catch (e: Exception) {
        }
    }

    // ---------- UI ----------

    private fun round(color: Int, radius: Float): GradientDrawable {
        val g = GradientDrawable()
        g.setColor(color)
        g.cornerRadius = radius
        return g
    }

    private fun key(label: String, bg: Int, fg: Int, p: Palette): TextView {
        val tv = TextView(this)
        tv.text = label
        tv.gravity = Gravity.CENTER
        tv.setTextColor(fg)
        tv.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        tv.maxLines = 1
        tv.setAutoSizeTextTypeUniformWithConfiguration(10, 32, 1, TypedValue.COMPLEX_UNIT_SP)
        val r = dp(p.cornerDp) * 0.8f
        tv.background = RippleDrawable(
            ColorStateList.valueOf(p.ripple),
            round(bg, r),
            round(0xFFFFFFFF.toInt(), r)
        )
        tv.isClickable = true
        tv.setOnClickListener { press(label) }
        return tv
    }

    private fun buildView() {
        panel?.dispose()
        panel = null
        exprView = null
        resultView = null
        val themeId = Prefs.theme(this)
        builtTheme = themeId
        val p = Themes.get(themeId)
        val corner = dp(p.cornerDp).toFloat()
        val m = dp(3)

        val col = OverlayRoot(this)
        col.orientation = LinearLayout.VERTICAL
        col.background = round(p.bg, corner)
        col.setPadding(dp(8), dp(8), dp(8), dp(4))
        col.onBack = { panel?.handleBack() ?: false }
        col.setOnTouchListener { _, e ->
            if (e.action == MotionEvent.ACTION_OUTSIDE) panel?.endInput()
            false
        }

        // title bar (drag handle)
        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.background = round(p.barBg, corner * 0.7f)
        bar.setPadding(dp(12), 0, dp(4), 0)

        val modeNow = Prefs.mode(this)
        if (secretMode) {
            val title = TextView(this)
            title.text = "🔒 Rahasia"
            title.setTextColor(p.barFg)
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            title.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            title.gravity = Gravity.CENTER_VERTICAL
            bar.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        } else {
            // toggle dua keadaan: Kalkulator <-> Support (tab lain lewat navigasi bawah)
            val support = modeNow != 0
            val seg = LinearLayout(this)
            seg.orientation = LinearLayout.HORIZONTAL
            seg.gravity = Gravity.CENTER_VERTICAL
            seg.background = round(p.opBg, dp(14).toFloat())
            seg.setPadding(dp(10), 0, dp(10), 0)
            seg.isClickable = true
            val label = TextView(this)
            label.text = if (support) "🧰 Support" else "🧮 Kalkulator"
            label.setTextColor(p.opFg)
            label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            label.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            label.maxLines = 1
            seg.addView(label, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            val dots = TextView(this)
            dots.text = if (support) "○●" else "●○"
            dots.setTextColor(p.opFg)
            dots.alpha = 0.8f
            dots.setTextSize(TypedValue.COMPLEX_UNIT_SP, 7f)
            val dlp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            dlp.leftMargin = dp(8)
            seg.addView(dots, dlp)
            seg.setOnClickListener {
                if (support) {
                    Prefs.setSupportTab(this, modeNow)
                    switchMode(0)
                } else {
                    switchMode(Prefs.supportTab(this))
                }
            }
            val slp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(28))
            bar.addView(seg, slp)
            bar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        }

        val minBtn = barButton("–", p.barFg)
        minBtn.setOnClickListener { minimizeToBubble() }
        bar.addView(minBtn, LinearLayout.LayoutParams(dp(40), ViewGroup.LayoutParams.MATCH_PARENT))

        val themeBtn = barButton("◐", p.barFg)
        themeBtn.setOnClickListener {
            Prefs.setTheme(this, (Prefs.theme(this) + 1) % Themes.COUNT)
        }
        bar.addView(themeBtn, LinearLayout.LayoutParams(dp(40), ViewGroup.LayoutParams.MATCH_PARENT))

        // tombol ✕ hanya di mode rahasia (kembali ke kalkulator). Menutup aplikasi: tahan bubble
        // atau tombol "Hentikan kalkulator" di aplikasi utama.
        if (secretMode) {
            val closeBtn = barButton("✕", p.barFg)
            closeBtn.setOnClickListener {
                panel?.endInput()
                exitSecret()
            }
            bar.addView(closeBtn, LinearLayout.LayoutParams(dp(40), ViewGroup.LayoutParams.MATCH_PARENT))
        }

        bar.setOnTouchListener(object : View.OnTouchListener {
            var sx = 0f
            var sy = 0f
            var ox = 0
            var oy = 0
            override fun onTouch(v: View, e: MotionEvent): Boolean {
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> {
                        sx = e.rawX
                        sy = e.rawY
                        ox = lp.x
                        oy = lp.y
                    }
                    MotionEvent.ACTION_MOVE -> {
                        lp.x = ox + (e.rawX - sx).toInt()
                        lp.y = oy + (e.rawY - sy).toInt()
                        clampPos()
                        try {
                            rootView?.let { wm.updateViewLayout(it, lp) }
                        } catch (ex: Exception) {
                        }
                    }
                }
                return true
            }
        })
        col.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(36)))

        if (secretMode) {
            val secret = SecretHost(this, p, { on -> setWindowFocusable(on) }, { openPermission() })
            panel = secret
            col.addView(secret.view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 7f))
        } else if (modeNow == 1) {
            val clock = ClockPanel(this, p)
            panel = clock
            col.addView(clock.view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 7f))
        } else if (modeNow == 3) {
            val vol = VolumePanel(this, p)
            panel = vol
            col.addView(vol.view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 7f))
        } else if (modeNow == 4) {
            val bat = BatteryPanel(this, p)
            panel = bat
            col.addView(bat.view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 7f))
        } else if (modeNow == 5) {
            val claude = ClaudePanel(this, p, { on -> setWindowFocusable(on) })
            panel = claude
            col.addView(claude.view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 7f))
        } else if (modeNow == 6) {
            val mind = MindmapPanel(this, p, { on -> setWindowFocusable(on) }, { minimizeToBubble() })
            mind.installOwners(col)
            panel = mind
            col.addView(mind.view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 7f))
        } else if (modeNow == 7 || modeNow == 8) {
            val host: ComposePanel = if (modeNow == 7) {
                KanbanPanel(this, p) { on -> setWindowFocusable(on) }
            } else {
                AiPanel(this, p) { on -> setWindowFocusable(on) }
            }
            host.installOwners(col)
            panel = host
            col.addView(host.view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 7f))
        } else if (modeNow == 9) {
            val about = AboutPanel(this, p) { minimizeToBubble() }
            panel = about
            col.addView(about.view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 7f))
        } else if (modeNow == 10) {
            val diagram = DiagramPanel(this, p, { on -> setWindowFocusable(on) }, { minimizeToBubble() })
            diagram.installOwners(col)
            panel = diagram
            col.addView(diagram.view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 7f))
        } else if (modeNow == 2) {
            DocsSeed.seedPrompt(this)
            val clip = ClipPanel(this, p, { on -> setWindowFocusable(on) })
            panel = clip
            col.addView(clip.view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 7f))
        } else {
        // display
        val disp = LinearLayout(this)
        disp.orientation = LinearLayout.VERTICAL
        disp.setPadding(dp(8), dp(4), dp(8), dp(4))

        val top = TextView(this)
        top.gravity = Gravity.END or Gravity.CENTER_VERTICAL
        top.setTextColor(p.displaySub)
        top.maxLines = 1
        top.ellipsize = TextUtils.TruncateAt.START
        top.setAutoSizeTextTypeUniformWithConfiguration(10, 20, 1, TypedValue.COMPLEX_UNIT_SP)
        disp.addView(top, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val big = TextView(this)
        big.gravity = Gravity.END or Gravity.CENTER_VERTICAL
        big.setTextColor(p.display)
        big.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        big.maxLines = 1
        big.ellipsize = TextUtils.TruncateAt.START
        big.setAutoSizeTextTypeUniformWithConfiguration(16, 64, 1, TypedValue.COMPLEX_UNIT_SP)
        disp.addView(big, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 2f))

        exprView = top
        resultView = big
        col.addView(disp, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 2f))

        // tombol
        val grid = LinearLayout(this)
        grid.orientation = LinearLayout.VERTICAL
        val rows = listOf(
            listOf("C", "⌫", "%", "÷"),
            listOf("7", "8", "9", "×"),
            listOf("4", "5", "6", "−"),
            listOf("1", "2", "3", "+"),
            listOf("±", "0", ".", "=")
        )
        for (r in rows) {
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            for (label in r) {
                val bg: Int
                val fg: Int
                when {
                    label == "=" -> { bg = p.eqBg; fg = p.eqFg }
                    label in listOf("+", "−", "×", "÷") -> { bg = p.opBg; fg = p.opFg }
                    label in listOf("C", "⌫", "%", "±") -> { bg = p.funcBg; fg = p.funcFg }
                    else -> { bg = p.digitBg; fg = p.digitFg }
                }
                val lpk = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                lpk.setMargins(m, m, m, m)
                row.addView(key(label, bg, fg, p), lpk)
            }
            grid.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        col.addView(grid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 5f))
        }

        if (!secretMode && modeNow != 0) {
            val nlp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44))
            nlp.topMargin = dp(4)
            col.addView(supportBar(p, modeNow), nlp)
        }

        // handle resize (kanan bawah)
        val foot = LinearLayout(this)
        foot.orientation = LinearLayout.HORIZONTAL
        foot.gravity = Gravity.END or Gravity.CENTER_VERTICAL
        val handle = TextView(this)
        handle.text = "◢"
        handle.gravity = Gravity.CENTER
        handle.setTextColor(p.displaySub)
        handle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        handle.setOnTouchListener(object : View.OnTouchListener {
            var sx = 0f
            var sy = 0f
            var sw = 0
            var sh = 0
            override fun onTouch(v: View, e: MotionEvent): Boolean {
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> {
                        sx = e.rawX
                        sy = e.rawY
                        sw = lp.width
                        sh = lp.height
                    }
                    MotionEvent.ACTION_MOVE -> {
                        lp.width = (sw + (e.rawX - sx).toInt())
                            .coerceIn(dp(120), maxOf(dp(120), screenW() - lp.x))
                        lp.height = (sh + (e.rawY - sy).toInt())
                            .coerceIn(dp(200), maxOf(dp(200), screenH() - lp.y))
                        try {
                            rootView?.let { wm.updateViewLayout(it, lp) }
                        } catch (ex: Exception) {
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        val wp = Math.round(lp.width * 100f / screenW())
                        val hp = Math.round(lp.height * 100f / screenH())
                        Prefs.setSize(this@OverlayService, wp, hp)
                    }
                }
                return true
            }
        })
        foot.addView(handle, LinearLayout.LayoutParams(dp(40), ViewGroup.LayoutParams.MATCH_PARENT))
        col.addView(foot, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(24)))

        rootView = col
        refresh()
    }

    private fun switchMode(to: Int) {
        panel?.endInput()
        // meninggalkan mode Jam: timer otomatis nonaktif
        if (Prefs.mode(this) == 1 && to != 1) Prefs.setClockRun(this, false, Prefs.clockFps(this))
        Prefs.setMode(this, to)
        handler.post { rebuild() }
    }

    /** Navigasi bawah grup Support: tab aktif = ikon + nama, tab lain = ikon saja. */
    private fun supportBar(p: Palette, active: Int): View {
        // urutan = nomor mode 1..10
        val tabs = listOf(
            "🕐" to "Jam", "📋" to "Klip", "🔊" to "Volume", "🔋" to "Baterai", "🤖" to "claudeculator",
            "🧠" to "Mindmap", "🗂" to "Kanban", "✨" to "AI", "ℹ️" to "About", "📊" to "Diagram"
        )
        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.gravity = Gravity.CENTER_VERTICAL
        var current: View? = null
        tabs.forEachIndexed { i, (icon, name) ->
            val mode = i + 1
            val on = mode == active
            val cell = TextView(this)
            cell.text = if (on) "$icon $name" else icon
            cell.gravity = Gravity.CENTER
            cell.maxLines = 1
            cell.setTextColor(if (on) p.opFg else p.barFg)
            cell.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (on) 12f else 15f)
            cell.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            cell.minWidth = dp(26)
            cell.setPadding(dp(if (on) 8 else 2), 0, dp(if (on) 8 else 2), 0)
            if (on) {
                cell.background = round(p.opBg, dp(18).toFloat())
                current = cell
            }
            cell.isClickable = true
            cell.setOnClickListener {
                if (!on) {
                    Prefs.setSupportTab(this, mode)
                    switchMode(mode)
                }
            }
            bar.addView(cell, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        }
        val scroll = HorizontalScrollView(this)
        scroll.isFillViewport = true
        scroll.isHorizontalScrollBarEnabled = false
        scroll.background = round(p.barBg, dp(22).toFloat())
        scroll.setPadding(dp(4), dp(4), dp(4), dp(4))
        scroll.addView(bar, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // layar sempit: pastikan tab aktif terlihat
        scroll.post { current?.let { scroll.scrollTo(maxOf(0, it.left - (scroll.width - it.width) / 2), 0) } }
        return scroll
    }

    private fun barButton(label: String, fg: Int): TextView {
        val tv = TextView(this)
        tv.text = label
        tv.gravity = Gravity.CENTER
        tv.setTextColor(fg)
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        tv.isClickable = true
        return tv
    }

    // ---------- logika kalkulator ----------

    private fun press(k: String) {
        error = false
        when (k) {
            "C" -> {
                expr = ""
                lastExpr = ""
                justEvaluated = false
            }
            "⌫" -> {
                if (justEvaluated) {
                    expr = ""
                    justEvaluated = false
                } else {
                    expr = expr.dropLast(1)
                }
            }
            "=" -> equalsKey()
            "±" -> negate()
            "%" -> percent()
            "+", "−", "×", "÷" -> operator(k)
            "." -> dot()
            else -> digit(k)
        }
        refresh()
    }

    private fun trailingNumber(): String {
        var i = expr.length
        while (i > 0 && (expr[i - 1].isDigit() || expr[i - 1] == '.')) i--
        return expr.substring(i)
    }

    private fun digit(d: String) {
        if (justEvaluated) {
            expr = ""
            justEvaluated = false
        }
        if (expr.endsWith("%")) return
        if (trailingNumber() == "0") expr = expr.dropLast(1)
        expr += d
    }

    private fun dot() {
        if (justEvaluated) {
            expr = "0."
            justEvaluated = false
            return
        }
        if (expr.endsWith("%")) return
        val n = trailingNumber()
        if (n.contains('.')) return
        expr += if (n.isEmpty()) "0." else "."
    }

    private fun operator(op: String) {
        justEvaluated = false
        if (expr.isEmpty()) {
            if (op == "−") expr = "−"
            return
        }
        if (expr == "−") return
        val last = expr.last()
        expr = if (last in "+−×÷") expr.dropLast(1) + op else expr + op
    }

    private fun percent() {
        justEvaluated = false
        if (expr.isNotEmpty() && (expr.last().isDigit() || expr.last() == '%')) expr += "%"
    }

    private fun negate() {
        justEvaluated = false
        if (expr.isEmpty()) return
        var i = expr.length
        while (i > 0 && (expr[i - 1].isDigit() || expr[i - 1] == '.')) i--
        if (i == expr.length) return
        val unary = i > 0 && expr[i - 1] == '−' && (i - 1 == 0 || expr[i - 2] in "+−×÷")
        expr = if (unary) {
            expr.removeRange(i - 1, i)
        } else {
            expr.substring(0, i) + "−" + expr.substring(i)
        }
    }

    private fun equalsKey() {
        if (expr == SECRET_CODE) {
            expr = ""
            lastExpr = ""
            justEvaluated = false
            enterSecret()
            return
        }
        if (expr.isEmpty() || justEvaluated) return
        val body = expr.trimEnd('+', '−', '×', '÷')
        if (body.isEmpty()) return
        val v = Calc.eval(body)
        if (v == null) {
            error = true
            return
        }
        val f = Calc.format(v)
        if (f == "Error") {
            error = true
            return
        }
        lastExpr = body
        expr = f
        justEvaluated = true
    }

    private fun refresh() {
        val top: String
        val bottom: String
        if (error) {
            top = expr
            bottom = "Error"
        } else if (justEvaluated) {
            top = "$lastExpr ="
            bottom = expr
        } else {
            val hasOp = expr.any { it in "+−×÷%" }
            top = if (hasOp) expr else ""
            val preview: String? =
                if (hasOp) Calc.eval(expr.trimEnd('+', '−', '×', '÷'))?.let { Calc.format(it) } else null
            bottom = preview ?: expr.ifEmpty { "0" }
        }
        exprView?.text = top
        resultView?.text = bottom
    }
}
