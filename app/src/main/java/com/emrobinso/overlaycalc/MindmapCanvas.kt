package com.emrobinso.overlaycalc

import android.content.Context
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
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
import org.w3c.dom.Element

/** Gambar mindmap dengan Compose Canvas: geser, cubit untuk zoom, ketuk node. */
class MindCanvas(
    ctx: Context,
    private val p: Palette,
    private val onSelect: (Element?) -> Unit,
    private val onFold: (Element) -> Unit
) {
    private val density = ctx.resources.displayMetrics.density
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 13f * ctx.resources.displayMetrics.scaledDensity
        typeface = Typeface.DEFAULT
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val metrics = MindMetrics(
        textPaint.fontSpacing, 8 * density, 5 * density, 30 * density, 8 * density, 150 * density
    )
    private val handleRadius = 6 * density

    private var boxes by mutableStateOf<List<MindBox>>(emptyList())
    private var selected by mutableStateOf<Element?>(null)
    private var scale by mutableStateOf(1f)
    private var pan by mutableStateOf(Offset.Zero)
    private var width = 0f
    private var height = 0f

    fun show(map: MindMap?, sel: Element?) {
        boxes = if (map == null) emptyList() else MindLayout.layout(map, metrics) { textPaint.measureText(it) }
        selected = sel
    }

    fun resetView() {
        scale = 1f
        pan = Offset.Zero
    }

    fun zoom(factor: Float) = zoomAt(Offset.Zero, factor)

    /** Muat seluruh mindmap ke layar. */
    fun fit() {
        if (boxes.isEmpty() || width <= 0f || height <= 0f) return
        val left = boxes.minOf { it.x }
        val right = boxes.maxOf { it.x + it.w }
        val top = boxes.minOf { it.y }
        val bottom = boxes.maxOf { it.y + it.h }
        scale = minOf(width / (right - left + 2 * handleRadius), height / (bottom - top + 2 * handleRadius), 1f)
            .coerceAtLeast(MIN_SCALE)
        pan = Offset(-(left + right) / 2 * scale, -(top + bottom) / 2 * scale)
    }

    /** focus = titik yang tetap diam, relatif terhadap tengah layar. */
    private fun zoomAt(focus: Offset, factor: Float) {
        val next = (scale * factor).coerceIn(MIN_SCALE, MAX_SCALE)
        pan = focus - (focus - pan) * (next / scale)
        scale = next
    }

    private fun tap(world: Offset) {
        val reach = maxOf(handleRadius * 2, 14 * density / scale)
        val handle = boxes.firstOrNull {
            it.side != 0 && it.hasChildren && (world - Offset(handleX(it), it.centerY)).getDistance() <= reach
        }
        if (handle != null) {
            onFold(handle.node)
            return
        }
        val hit = boxes.firstOrNull { world.x >= it.x && world.x <= it.x + it.w && world.y >= it.y && world.y <= it.y + it.h }
        onSelect(hit?.node)
    }

    private fun handleX(b: MindBox): Float = if (b.side > 0) b.x + b.w else b.x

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
            val list = boxes
            val sel = selected
            val s = scale
            val o = pan
            drawIntoCanvas { canvas ->
                val c = canvas.nativeCanvas
                c.save()
                c.translate(size.width / 2 + o.x, size.height / 2 + o.y)
                c.scale(s, s)
                stroke.color = p.displaySub
                stroke.strokeWidth = 1.5f * density
                for (b in list) link(c, b)
                for (b in list) box(c, b, b.node === sel)
                c.restore()
            }
        }
    }

    private fun link(c: android.graphics.Canvas, b: MindBox) {
        val a = b.parent ?: return
        val x1 = if (b.side > 0) a.x + a.w else a.x
        val x2 = if (b.side > 0) b.x else b.x + b.w
        val mid = (x1 + x2) / 2
        val path = Path()
        path.moveTo(x1, a.centerY)
        path.cubicTo(mid, a.centerY, mid, b.centerY, x2, b.centerY)
        c.drawPath(path, stroke)
    }

    private fun box(c: android.graphics.Canvas, b: MindBox, isSelected: Boolean) {
        val r = RectF(b.x, b.y, b.x + b.w, b.y + b.h)
        val corner = 8 * density
        fill.color = if (b.side == 0) p.opBg else p.digitBg
        c.drawRoundRect(r, corner, corner, fill)
        if (isSelected) {
            val old = stroke.color
            stroke.color = p.eqBg
            stroke.strokeWidth = 3 * density
            c.drawRoundRect(r, corner, corner, stroke)
            stroke.color = old
            stroke.strokeWidth = 1.5f * density
        }
        textPaint.color = if (b.side == 0) p.opFg else p.digitFg
        var y = b.y + metrics.padY - textPaint.fontMetrics.ascent
        for (line in b.lines) {
            c.drawText(line, b.x + metrics.padX, y, textPaint)
            y += metrics.lineHeight
        }
        if (b.side != 0 && b.hasChildren) {
            // bulatan penuh = cabang terlipat
            fill.color = if (b.folded) p.eqBg else p.bg
            c.drawCircle(handleX(b), b.centerY, handleRadius, fill)
            c.drawCircle(handleX(b), b.centerY, handleRadius, stroke)
        }
    }

    private companion object {
        const val MIN_SCALE = 0.2f
        const val MAX_SCALE = 4f
    }
}
