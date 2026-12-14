package com.emrobinso.overlaycalc

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout

/**
 * Baris tombol yang menyusun diri:
 * - lebar cukup: satu baris;
 * - sempit: dibungkus ke 2 baris (maks [maxRows]);
 * - masih tidak muat: tetap [maxRows] baris dan bisa digeser horizontal.
 * Mode [exact]: selalu tepat [maxRows] baris (dibagi rata), geser horizontal bila lebar tidak cukup.
 * Anak ditambah seperti LinearLayout (addView dengan LayoutParams ber-margin).
 */
class ChipBar(ctx: Context, private val maxRows: Int = 2, private val exact: Boolean = false) :
    HorizontalScrollView(ctx) {

    private val flow = Flow(ctx, maxRows, exact)

    init {
        isHorizontalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
        // pakai versi dengan index: super.addView(child, params) memanggil override di bawah (flow masuk ke dirinya sendiri)
        super.addView(flow, -1, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    override fun addView(child: View) {
        flow.addView(child)
    }

    override fun addView(child: View, index: Int) {
        flow.addView(child, index)
    }

    override fun addView(child: View, params: ViewGroup.LayoutParams) {
        flow.addView(child, params)
    }

    override fun addView(child: View, index: Int, params: ViewGroup.LayoutParams) {
        flow.addView(child, index, params)
    }

    override fun addView(child: View, width: Int, height: Int) {
        flow.addView(child, width, height)
    }

    override fun removeAllViews() {
        flow.removeAllViews()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        flow.avail = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) 0 else w - paddingLeft - paddingRight
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private class Flow(ctx: Context, private val maxRows: Int, private val exact: Boolean) : ViewGroup(ctx) {
        var avail = 0
        private var rowOf = IntArray(0)
        private var rowH = IntArray(0)
        private var widths = IntArray(0)
        private var heights = IntArray(0)

        private fun rowsNeeded(limit: Int): Int {
            var rows = 1
            var cur = 0
            for (w in widths) {
                if (w == 0) continue
                if (cur > 0 && cur + w > limit) {
                    rows++
                    cur = 0
                }
                cur += w
            }
            return rows
        }

        /** Lebar minimum agar susunan greedy muat dalam [k] baris. */
        private fun minWidthFor(k: Int): Int {
            var lo = 0
            var hi = 0
            for (w in widths) {
                if (w > lo) lo = w
                hi += w
            }
            while (lo < hi) {
                val mid = (lo + hi) / 2
                if (rowsNeeded(mid) <= k) hi = mid else lo = mid + 1
            }
            return lo
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val n = childCount
            widths = IntArray(n)
            heights = IntArray(n)
            var total = 0
            var visible = 0
            for (i in 0 until n) {
                val c = getChildAt(i)
                if (c.visibility == GONE) continue
                val lp = c.layoutParams as MarginLayoutParams
                val hSpec = if (lp.height > 0) MeasureSpec.makeMeasureSpec(lp.height, MeasureSpec.EXACTLY)
                else MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                c.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), hSpec)
                widths[i] = c.measuredWidth + lp.leftMargin + lp.rightMargin
                heights[i] = c.measuredHeight + lp.topMargin + lp.bottomMargin
                total += widths[i]
                visible++
            }
            val a = if (avail <= 0) Int.MAX_VALUE / 4 else avail
            var limit: Int
            var contentW: Int
            if (visible == 0) {
                limit = a
                contentW = 0
            } else if (exact) {
                val k = minOf(maxRows, visible)
                val need = minWidthFor(k)
                limit = need
                contentW = if (avail > 0) maxOf(avail, need) else need
            } else if (total <= a) {
                limit = a
                contentW = if (avail > 0) avail else total
            } else {
                val needed = rowsNeeded(a)
                if (needed <= maxRows) {
                    limit = a
                    contentW = a
                } else {
                    limit = minWidthFor(maxRows)
                    contentW = maxOf(avail, limit)
                }
            }
            // tetapkan baris tiap anak
            rowOf = IntArray(n)
            var row = 0
            var cur = 0
            for (i in 0 until n) {
                val w = widths[i]
                if (getChildAt(i).visibility == GONE) continue
                if (cur > 0 && cur + w > limit) {
                    row++
                    cur = 0
                }
                rowOf[i] = row
                cur += w
            }
            val rows = if (visible == 0) 0 else row + 1
            rowH = IntArray(maxOf(rows, 1))
            for (i in 0 until n) {
                if (getChildAt(i).visibility == GONE) continue
                if (heights[i] > rowH[rowOf[i]]) rowH[rowOf[i]] = heights[i]
            }
            var th = 0
            for (r in 0 until rows) th += rowH[r]
            setMeasuredDimension(
                resolveSize(contentW + paddingLeft + paddingRight, widthMeasureSpec),
                th + paddingTop + paddingBottom
            )
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            var x = paddingLeft
            var y = paddingTop
            var lastRow = 0
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                if (c.visibility == GONE) continue
                if (rowOf[i] != lastRow) {
                    for (k in lastRow until rowOf[i]) y += rowH[k]
                    lastRow = rowOf[i]
                    x = paddingLeft
                }
                val lp = c.layoutParams as MarginLayoutParams
                val cx = x + lp.leftMargin
                val cy = y + lp.topMargin
                c.layout(cx, cy, cx + c.measuredWidth, cy + c.measuredHeight)
                x += widths[i]
            }
        }

        override fun generateLayoutParams(attrs: android.util.AttributeSet?): LayoutParams = MarginLayoutParams(context, attrs)
        override fun generateDefaultLayoutParams(): LayoutParams = MarginLayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        override fun generateLayoutParams(p: LayoutParams): LayoutParams =
            if (p is MarginLayoutParams) MarginLayoutParams(p) else MarginLayoutParams(p)

        override fun checkLayoutParams(p: LayoutParams?): Boolean = p is MarginLayoutParams
    }

    companion object {
        /** Pindahkan semua anak [row] ke ChipBar baru. */
        fun fromRow(ctx: Context, row: LinearLayout, maxRows: Int = 2, exact: Boolean = false): ChipBar {
            val bar = ChipBar(ctx, maxRows, exact)
            val kids = ArrayList<View>()
            for (i in 0 until row.childCount) kids.add(row.getChildAt(i))
            row.removeAllViews()
            for (k in kids) bar.addView(k, k.layoutParams)
            return bar
        }
    }
}
