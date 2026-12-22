package com.dlna.tvplayer.ui.widget

import android.content.Context
import android.graphics.Canvas
import android.util.AttributeSet
import androidx.recyclerview.widget.RecyclerView

/**
 * 把子视图的绘制硬裁剪在自身边界内。
 * 用于首页海报网格：卡片聚焦放大时可能越过网格底边，
 * 越界像素落在网格可视区之外不会被后续滚动重绘，形成残留线条。
 */
class BoundsClipRecyclerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : RecyclerView(context, attrs, defStyleAttr) {

    companion object {
        // 裁剪矩形与 View 自身边界完全重合时会被渲染管线当作冗余裁剪忽略，需向内收 1~2px。
        private const val CLIP_INSET = 2
    }

    override fun dispatchDraw(canvas: Canvas) {
        val save = canvas.save()
        canvas.clipRect(CLIP_INSET, CLIP_INSET, width - CLIP_INSET, height - CLIP_INSET)
        super.dispatchDraw(canvas)
        canvas.restoreToCount(save)
    }
}
