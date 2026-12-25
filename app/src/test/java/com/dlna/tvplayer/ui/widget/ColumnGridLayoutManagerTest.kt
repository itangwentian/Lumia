package com.dlna.tvplayer.ui.widget

import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ColumnGridLayoutManagerTest {

    private class PosterAdapter(private val count: Int) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val view = FrameLayout(parent.context).apply {
                isFocusable = true
                layoutParams = RecyclerView.LayoutParams(
                    RecyclerView.LayoutParams.MATCH_PARENT,
                    ROW_HEIGHT,
                )
            }
            return object : RecyclerView.ViewHolder(view) {}
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) = Unit

        override fun getItemCount(): Int = count
    }

    private fun buildGrid(manager: GridLayoutManager, visibleRows: Int = 3): RecyclerView {
        val rv = RecyclerView(RuntimeEnvironment.getApplication())
        rv.layoutManager = manager
        rv.adapter = PosterAdapter(36)
        rv.itemAnimator = null
        val width = COLUMNS * COLUMN_WIDTH
        val height = ROW_HEIGHT * visibleRows
        rv.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
        )
        rv.layout(0, 0, width, height)
        return rv
    }

    /** 焦点在已布局的最后一行按下键时，新行保持原列号（原生 GridLayoutManager 会跳到其它列）。 */
    @Test
    fun keepsColumnWhenScrollingDownToNewRow() {
        val context = RuntimeEnvironment.getApplication()
        val rv = buildGrid(ColumnGridLayoutManager(context, COLUMNS))
        val focused = rv.findViewHolderForAdapterPosition(2 * COLUMNS + 2)!!.itemView

        val next = rv.focusSearch(focused, View.FOCUS_DOWN)

        val nextPos = rv.getChildAdapterPosition(next!!)
        assertEquals(3 * COLUMNS + 2, nextPos)
    }

    /** 焦点落到新补齐的视口外行时同步滚入视口，避免随后的整页布局把焦点行回收掉。 */
    @Test
    fun scrollsNewFocusedRowIntoViewport() {
        val context = RuntimeEnvironment.getApplication()
        val rv = buildGrid(ColumnGridLayoutManager(context, COLUMNS))
        val focused = rv.findViewHolderForAdapterPosition(2 * COLUMNS + 2)!!.itemView
        val next = rv.focusSearch(focused, View.FOCUS_DOWN)!!
        val nextPos = 3 * COLUMNS + 2
        assertEquals(nextPos, rv.getChildAdapterPosition(next))
        assertTrue(next.bottom > rv.height)

        rv.requestChildFocus(next, next)

        assertTrue(next.top >= 0)
        assertTrue(next.bottom <= rv.height)
        assertEquals(nextPos, rv.getChildAdapterPosition(next))
    }

    /** 目标行数据不足（分组末行不足 6 项）时，留在该行内列位置最接近的一项。 */
    @Test
    fun clampsToLastColumnOfPartialRow() {
        val context = RuntimeEnvironment.getApplication()
        val manager = ColumnGridLayoutManager(context, COLUMNS)
        manager.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int =
                if (position == 0 || position >= 11) COLUMNS else 1
        }
        val rv = buildGrid(manager, visibleRows = 2)
        // 第 0 行整行条目；第 1 行 6 项（1..6）；第 2 行 4 项（7..10），其后是整行条目。
        // 焦点在第 1 行第 6 列，向下进入不足 6 项的第 2 行时取第 4 列。
        val focused = rv.findViewHolderForAdapterPosition(COLUMNS)!!.itemView

        val next = rv.focusSearch(focused, View.FOCUS_DOWN)

        val nextPos = rv.getChildAdapterPosition(next!!)
        assertEquals(1 + COLUMNS + 3, nextPos)
    }

    private companion object {
        const val COLUMNS = 6
        const val COLUMN_WIDTH = 100
        const val ROW_HEIGHT = 100
    }
}
