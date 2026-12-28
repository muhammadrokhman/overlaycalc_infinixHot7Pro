package com.emrobinso.overlaycalc

import android.content.Context
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput

/** Lukis [Scene]: geser, cubit untuk zoom, ketuk node pohon untuk melipat. */
class DiagramCanvas(ctx: Context, private val p: Palette, private val onTap: (String) -> Unit) {
    private val density = ctx.resources.displayMetrics.density
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 12f * ctx.resources.displayMetrics.scaledDensity
        textAlign = Paint.Align.CENTER
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val dash = DashPathEffect(floatArrayOf(6 * density, 5 * density), 0f)
    val metrics = DiagramMetrics(density, textPaint.fontSpacing) { textPaint.measureText(it) }

    private var scene by mutableStateOf<Scene?>(null)
    private var scale by mutableStateOf(1f)
    private var pan by mutableStateOf(Offset.Zero)
    private var width = 0f
    private var height = 0f
    private var pending = false

    fun show(value: Scene?) {
        scene = value
    }

    /** Tampilan awal diatur saat ukuran layar sudah diketahui. */
    fun resetView() {
        pending = true
    }

    fun zoom(factor: Float) = zoomAt(Offset.Zero, factor)

    fun fit() = place(MIN_SCALE)

    /** Perbesaran pas layar, minimal [least]; bila tidak muat, mulai dari kiri atas. */
    private fun place(least: Float) {
        val s = scene ?: return
        if (width <= 0f || height <= 0f) return
        val (left, top, right, bottom) = s.bounds()
        val margin = 16 * density
        val w = right - left + 2 * margin
        val h = bottom - top + 2 * margin
        scale = minOf(width / w, height / h, 1f).coerceAtLeast(least)
        val x = if (w * scale <= width) -(left + right) / 2 * scale else -width / 2 - (left - margin) * scale
        val y = if (h * scale <= height) -(top + bottom) / 2 * scale else -height / 2 - (top - margin) * scale
        pan = Offset(x, y)
    }

    private fun zoomAt(focus: Offset, factor: Float) {
        val next = (scale * factor).coerceIn(MIN_SCALE, MAX_SCALE)
        pan = focus - (focus - pan) * (next / scale)
        scale = next
    }

    private fun tap(at: Offset) {
        val hit = scene?.shapes?.filterIsInstance<BoxShape>()?.firstOrNull {
            it.key != null && at.x >= it.x && at.x <= it.x + it.w && at.y >= it.y && at.y <= it.y + it.h
        }
        hit?.key?.let(onTap)
    }

    @Composable
    fun Content() {
        Canvas(
            Modifier
                .fillMaxSize()
                .clipToBounds()
                .pointerInput(Unit) {
                    detectTransformGestures { centroid, move, factor, _ ->
                        zoomAt(centroid - Offset(size.width / 2f, size.height / 2f), factor)
                        pan += move
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures { at ->
                        tap((at - Offset(size.width / 2f, size.height / 2f) - pan) / scale)
                    }
                }
        ) {
            width = size.width
            height = size.height
            val current = scene
            if (pending && current != null) {
                pending = false
                place(0.6f)
            }
            val s = scale
            val o = pan
            drawIntoCanvas { canvas ->
                val c = canvas.nativeCanvas
                c.save()
                c.translate(size.width / 2 + o.x, size.height / 2 + o.y)
                c.scale(s, s)
                current?.shapes?.forEach { draw(c, it) }
                c.restore()
            }
        }
    }

    private fun branch(color: Int, fallback: Int): Int = if (color < 0) fallback else BRANCH[color % BRANCH.size]

    private fun outline(color: Int) {
        stroke.color = color
        stroke.strokeWidth = 1.5f * density
        stroke.pathEffect = null
    }

    private fun draw(c: android.graphics.Canvas, s: Shape) {
        when (s) {
            is BoxShape -> {
                val r = RectF(s.x, s.y, s.x + s.w, s.y + s.h)
                val corner = if (s.round) 7 * density else 1 * density
                val bg = when (s.fill) {
                    Fill.ACCENT -> branch(s.color, p.opBg)
                    Fill.NOTE -> p.funcBg
                    Fill.SOLID -> branch(s.color, p.display)
                    Fill.HOLLOW -> p.bg
                    Fill.GROUP -> 0
                    Fill.NODE -> p.digitBg
                }
                if (s.fill != Fill.GROUP) {
                    fill.color = bg
                    c.drawRoundRect(r, corner, corner, fill)
                }
                if (s.fill == Fill.GROUP || s.fill == Fill.NODE) {
                    outline(p.displaySub)
                    c.drawRoundRect(r, corner, corner, stroke)
                }
                val fg = when (s.fill) {
                    Fill.ACCENT -> if (s.color < 0) p.opFg else 0xFFFFFFFF.toInt()
                    Fill.NOTE -> p.funcFg
                    else -> p.digitFg
                }
                text(c, s.lines, s.x + s.w / 2, s.y + s.h / 2, fg)
            }
            is CircleShape -> {
                fill.color = if (s.fill == Fill.HOLLOW) p.bg else branch(s.color, p.display)
                c.drawCircle(s.cx, s.cy, s.r, fill)
                if (s.fill == Fill.HOLLOW) {
                    outline(branch(s.color, p.display))
                    c.drawCircle(s.cx, s.cy, s.r, stroke)
                }
            }
            is DiamondShape -> {
                val path = Path()
                path.moveTo(s.cx, s.cy - s.r)
                path.lineTo(s.cx + s.r, s.cy)
                path.lineTo(s.cx, s.cy + s.r)
                path.lineTo(s.cx - s.r, s.cy)
                path.close()
                fill.color = p.digitBg
                c.drawPath(path, fill)
                outline(p.display)
                c.drawPath(path, stroke)
            }
            is LineShape -> line(c, s)
            is TextShape -> {
                if (s.plate) {
                    val w = metrics.width(s.lines) / 2 + 2 * density
                    val h = s.lines.size * metrics.lineHeight / 2
                    fill.color = p.bg
                    c.drawRect(s.cx - w, s.cy - h, s.cx + w, s.cy + h, fill)
                }
                text(c, s.lines, s.cx, s.cy, branch(s.color, p.display))
            }
        }
    }

    private fun line(c: android.graphics.Canvas, s: LineShape) {
        val pts = s.points
        val path = Path()
        path.moveTo(pts[0].x, pts[0].y)
        when (pts.size) {
            3 -> path.quadTo(pts[1].x, pts[1].y, pts[2].x, pts[2].y)
            4 -> path.cubicTo(pts[1].x, pts[1].y, pts[2].x, pts[2].y, pts[3].x, pts[3].y)
            else -> for (i in 1 until pts.size) path.lineTo(pts[i].x, pts[i].y)
        }
        val color = branch(s.color, p.displaySub)
        outline(color)
        if (s.color >= 0) stroke.strokeWidth = 2f * density
        if (s.dashed) stroke.pathEffect = dash
        c.drawPath(path, stroke)
        stroke.pathEffect = null
        if (!s.arrow) return
        val end = pts.last()
        val from = pts[pts.size - 2]
        val angle = kotlin.math.atan2(end.y - from.y, end.x - from.x)
        val len = 7 * density
        val head = Path()
        head.moveTo(end.x, end.y)
        for (side in floatArrayOf(-0.45f, 0.45f)) {
            head.lineTo(end.x - len * kotlin.math.cos(angle + side), end.y - len * kotlin.math.sin(angle + side))
        }
        head.close()
        fill.color = color
        c.drawPath(head, fill)
    }

    private fun text(c: android.graphics.Canvas, lines: List<String>, cx: Float, cy: Float, color: Int) {
        textPaint.color = color
        var y = cy - lines.size * metrics.lineHeight / 2 - textPaint.fontMetrics.ascent
        for (l in lines) {
            c.drawText(l, cx, y, textPaint)
            y += metrics.lineHeight
        }
    }

    private companion object {
        const val MIN_SCALE = 0.2f
        const val MAX_SCALE = 4f
        val BRANCH = intArrayOf(
            0xFF3D7BE0.toInt(), 0xFF2E9E5B.toInt(), 0xFFD9772B.toInt(), 0xFF9B59B6.toInt(),
            0xFFD64560.toInt(), 0xFF1F9AAD.toInt(), 0xFF8D7B2F.toInt(), 0xFF6B7A8F.toInt()
        )
    }
}
