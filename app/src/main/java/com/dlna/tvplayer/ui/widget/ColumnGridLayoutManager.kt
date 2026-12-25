package com.dlna.tvplayer.ui.widget

import android.content.Context
import android.view.View
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.abs

/**
 * 上下方向键保持列号，并保证焦点子项始终落在视口内。
 *
 * RecyclerView 1.3.2 的 [GridLayoutManager.onFocusSearchFailed] 用子视图下标当作 adapter 位置
 * 计算 span 行号，导致按上/下键滚动、需要补齐尚未布局的新行时会偶发跳到其它列。
 * 这里先交给父类沿焦点方向补齐新行，再在方向上的最近可聚焦行内优先返回同列（同 span）子项；
 * 目标行数据不足时在该行内取列位置最接近的一项。
 *
 * 另外，新行补出来时焦点会先落到视口外的新行，再等待 RecyclerView 的平滑滚动进入视口；
 * 若这期间外部触发整页布局（如首页状态刷新），LinearLayoutManager 以视口外的焦点子项为锚点
 * 重新布局会把它回收掉，表现为焦点丢失或跳到其它列/行。因此焦点落到子项时先同步滚入视口。
 */
class ColumnGridLayoutManager(
    context: Context,
    spanCount: Int,
) : GridLayoutManager(context, spanCount) {

    override fun onRequestChildFocus(
        parent: RecyclerView,
        state: RecyclerView.State,
        child: View,
        focused: View?,
    ): Boolean {
        keepChildInViewport(parent, child)
        return false
    }

    private fun keepChildInViewport(parent: RecyclerView, child: View) {
        if (orientation != RecyclerView.VERTICAL || parent.isComputingLayout) return
        val topBound = parent.paddingTop
        val bottomBound = parent.height - parent.paddingBottom
        if (bottomBound <= topBound) return
        val dy = when {
            child.top < topBound -> child.top - topBound
            child.bottom > bottomBound -> child.bottom - bottomBound
            else -> 0
        }
        if (dy != 0) {
            parent.stopScroll()
            parent.scrollBy(0, dy)
        }
    }

    override fun onFocusSearchFailed(
        focused: View,
        direction: Int,
        recycler: RecyclerView.Recycler,
        state: RecyclerView.State,
    ): View? {
        if (orientation != RecyclerView.VERTICAL ||
            (direction != View.FOCUS_UP && direction != View.FOCUS_DOWN)
        ) {
            return super.onFocusSearchFailed(focused, direction, recycler, state)
        }
        val prevChild = findContainingItemView(focused)
        val prevPos = if (prevChild != null) getPosition(prevChild) else RecyclerView.NO_POSITION
        val beforeCount = childCount
        val beforeLast = if (beforeCount > 0) getPosition(getChildAt(beforeCount - 1)!!) else -9
        // 父类负责补齐焦点方向上的新行；其返回值仅作兜底（如最近一行是不可聚焦的整行条目）。
        val fallback = super.onFocusSearchFailed(focused, direction, recycler, state) ?: return null
        if (prevChild == null || prevPos == RecyclerView.NO_POSITION) return fallback
        val match = findColumnMatch(focused, prevChild, prevPos, direction == View.FOCUS_DOWN)
        fun info(v: View?): String {
            if (v == null) return "null"
            val lp = v.layoutParams as LayoutParams
            return "pos=${getPosition(v)} span=${lp.spanIndex}/${lp.spanSize} top=${v.top} bottom=${v.bottom}"
        }
        val rowInfo = (0 until childCount).mapNotNull { i ->
            val c = getChildAt(i) ?: return@mapNotNull null
            val p = getPosition(c)
            val lp = c.layoutParams as LayoutParams
            "$p(${lp.spanIndex}/${lp.spanSize},${c.top}..${c.bottom},h=${c.height},f=${c.hasFocusable()})"
        }
        android.util.Log.i(
            "FocusDbg",
            "focusFail dir=$direction prev=${info(prevChild)} match=${info(match)} fallback=${info(fallback)} " +
                "before=$beforeCount/$beforeLast after=$childCount items=${state.itemCount} " +
                "children=[${rowInfo.joinToString(" ")}]",
        )
        return match ?: fallback
    }

    private fun findColumnMatch(
        focused: View,
        prevChild: View,
        prevPos: Int,
        goingDown: Boolean,
    ): View? {
        val prevLp = prevChild.layoutParams as? LayoutParams ?: return null
        // 同一行的子项 top 相同；用纵向位置与 adapter 位置共同确定方向上的最近可聚焦行。
        var targetTop = if (goingDown) Int.MAX_VALUE else Int.MIN_VALUE
        for (i in 0 until childCount) {
            val child = getChildAt(i) ?: continue
            if (!child.hasFocusable()) continue
            val pos = getPosition(child)
            if (pos == RecyclerView.NO_POSITION) continue
            if (goingDown) {
                if (pos <= prevPos || child.top <= prevChild.top) continue
                if (child.top < targetTop) targetTop = child.top
            } else {
                if (pos >= prevPos || child.top >= prevChild.top) continue
                if (child.top > targetTop) targetTop = child.top
            }
        }
        if (targetTop == Int.MAX_VALUE || targetTop == Int.MIN_VALUE) return null

        val row = ArrayList<View>()
        for (i in 0 until childCount) {
            val child = getChildAt(i) ?: continue
            if (!child.hasFocusable()) continue
            if (abs(child.top - targetTop) <= ROW_TOLERANCE) row += child
        }
        if (row.isEmpty()) return null

        if (prevLp.spanSize < spanCount) {
            val sameSpan = row.firstOrNull {
                val lp = it.layoutParams as LayoutParams
                lp.spanIndex == prevLp.spanIndex && lp.spanSize == prevLp.spanSize
            }
            if (sameSpan != null) return sameSpan
            // 目标行数据不足（分组末行）：留在该行内列位置最接近的项。
            return row.minByOrNull { abs((it.layoutParams as LayoutParams).spanIndex - prevLp.spanIndex) }
        }
        // 焦点来自整行条目（如继续观看横排卡片）：按最接近焦点水平中心的位置落点。
        val focusedCenter = horizontalCenter(focused)
        return row.minByOrNull { abs(horizontalCenter(it) - focusedCenter) }
    }

    private fun horizontalCenter(view: View): Int {
        val location = IntArray(2)
        view.getLocationInWindow(location)
        return location[0] + view.width / 2
    }

    private companion object {
        const val ROW_TOLERANCE = 1
    }
}
