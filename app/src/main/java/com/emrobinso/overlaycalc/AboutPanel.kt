package com.emrobinso.overlaycalc

import android.content.Context
import android.content.Intent
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Tab About: nama aplikasi, versi, dan tautan unduh APK terbaru. */
class AboutPanel(
    private val ctx: Context,
    private val p: Palette,
    private val onOpened: () -> Unit
) : Panel {
    companion object {
        /** Selalu mengarah ke APK di rilis GitHub terbaru. */
        const val UPDATE_URL =
            "https://github.com/muhammadrokhman/overlaycalc_infinixHot7Pro/releases/latest/download/overlaycalc.apk"
    }

    override val view: View = build()

    override fun handleBack(): Boolean = false
    override fun endInput() {}
    override fun dispose() {}

    private fun text(t: String, size: Float, color: Int): TextView {
        val tv = TextView(ctx)
        tv.text = t
        tv.gravity = Gravity.CENTER
        tv.setTextColor(color)
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        val pad = (6 * ctx.resources.displayMetrics.density).toInt()
        tv.setPadding(pad, pad, pad, pad)
        return tv
    }

    private fun build(): View {
        val version = try {
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "-"
        } catch (e: Exception) {
            "-"
        }
        val col = LinearLayout(ctx)
        col.orientation = LinearLayout.VERTICAL
        col.gravity = Gravity.CENTER

        val size = (72 * ctx.resources.displayMetrics.density).toInt()
        val logo = ImageView(ctx)
        logo.setImageDrawable(ctx.applicationInfo.loadIcon(ctx.packageManager))
        logo.contentDescription = "Logo aplikasi"
        col.addView(logo, LinearLayout.LayoutParams(size, size))

        val name = text(ctx.applicationInfo.loadLabel(ctx.packageManager).toString(), 20f, p.display)
        name.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        col.addView(name)
        col.addView(text("Versi $version", 13f, p.displaySub))

        val link = text("Update aplikasi (unduh APK terbaru)", 14f, p.display)
        link.paintFlags = link.paintFlags or Paint.UNDERLINE_TEXT_FLAG
        link.isClickable = true
        link.setOnClickListener {
            try {
                ctx.startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse(UPDATE_URL)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                onOpened()
            } catch (e: Exception) {
                link.text = "Tidak ada browser. Buka: $UPDATE_URL"
            }
        }
        col.addView(link)

        val scroll = ScrollView(ctx)
        scroll.isFillViewport = true
        scroll.addView(col, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return scroll
    }
}
