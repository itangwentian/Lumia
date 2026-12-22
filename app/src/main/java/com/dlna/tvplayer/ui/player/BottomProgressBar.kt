package com.dlna.tvplayer.ui.player

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.dlna.tvplayer.R

/**
 * 全屏播放时贴在底部的轻量进度条：细轨道、暗蓝色已播放进度，当前位置用稍亮的小圆点提示。
 * 不遮挡画面也不抢焦点。
 */
class BottomProgressBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private var progress = 0f

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ContextCompat.getColor(context, R.color.text_primary)
        alpha = TRACK_ALPHA
    }
    private val progressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ContextCompat.getColor(context, R.color.player_progress_played)
    }
    private val knobPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ContextCompat.getColor(context, R.color.player_progress_knob)
    }

    /** 播放进度占比（0..1）。 */
    fun setProgress(ratio: Float) {
        val clamped = ratio.coerceIn(0f, 1f)
        if (clamped == progress) return
        progress = clamped
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val width = width.toFloat()
        val height = height.toFloat()
        if (width <= 0f || height <= 0f) return
        val barHeight = BAR_HEIGHT_DP * density
        val bottom = height
        val top = bottom - barHeight
        canvas.drawRect(0f, top, width, bottom, trackPaint)
        val endX = width * progress
        if (progress > 0f) {
            canvas.drawRect(0f, top, endX, bottom, progressPaint)
            val radius = KNOB_RADIUS_DP * density
            canvas.drawCircle(endX.coerceIn(radius, width - radius), height - radius, radius, knobPaint)
        }
    }

    private companion object {
        const val BAR_HEIGHT_DP = 3f
        const val KNOB_RADIUS_DP = 2.5f
        const val TRACK_ALPHA = 0x26
    }
}
