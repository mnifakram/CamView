package com.camviewtv.ui

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import com.camviewtv.R
import com.camviewtv.layout.ScreenLayout
import kotlin.math.roundToInt

/** Positions its children according to the cells of a [ScreenLayout]: child i fills cell i. */
class TileGridView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : ViewGroup(context, attrs) {

    var screenLayout: ScreenLayout? = null
        set(value) {
            field = value
            requestLayout()
        }

    private val gap = resources.getDimensionPixelSize(R.dimen.tile_gap)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(width, height)
        for (i in 0 until childCount) {
            val rect = cellBounds(i, width, height)
            val child = getChildAt(i)
            if (rect == null) {
                child.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.EXACTLY))
            } else {
                child.measure(
                    MeasureSpec.makeMeasureSpec(rect[2] - rect[0], MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(rect[3] - rect[1], MeasureSpec.EXACTLY),
                )
            }
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val width = r - l
        val height = b - t
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            val rect = cellBounds(i, width, height)
            if (rect == null) child.layout(0, 0, 0, 0) else child.layout(rect[0], rect[1], rect[2], rect[3])
        }
    }

    /** Pixel bounds [left, top, right, bottom] of cell [index], with a hairline gap between tiles. */
    private fun cellBounds(index: Int, width: Int, height: Int): IntArray? {
        val cell = screenLayout?.cells?.getOrNull(index) ?: return null
        val half = gap / 2
        val left = (cell.left * width).roundToInt() + if (cell.left > 0f) half else 0
        val top = (cell.top * height).roundToInt() + if (cell.top > 0f) half else 0
        val right = (cell.right * width).roundToInt() - if (cell.right < 0.999f) half else 0
        val bottom = (cell.bottom * height).roundToInt() - if (cell.bottom < 0.999f) half else 0
        return intArrayOf(left, top, right, bottom)
    }

    override fun shouldDelayChildPressedState(): Boolean = false

    /** Tiles in cell order. */
    fun tiles(): List<TileView> = (0 until childCount).map { getChildAt(it) as TileView }

    fun indexOfTile(view: View?): Int = if (view == null) -1 else indexOfChild(view)
}
