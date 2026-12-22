package com.dlna.tvplayer.ui.player

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.dlna.tvplayer.R

/**
 * 快进/快退 HUD 的进度轨（参考小米电视播放器）：
 * 底轨 + 从起跳点到目标的位移高亮 + 起跳点竖线标记 + 目标圆点。
 * 纯 Canvas 绘制，避免 API 22 上 ProgressBar 进度样式的差异。
 */
class SeekHudBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private var targetRatio = 0f
    private var baseRatio = 0f

    private val accentColor = ContextCompat.getColor(context, R.color.focus_stroke)
    private val trackColor = ContextCompat.getColor(context, R.color.text_primary)

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = TRACK_WIDTH_DP * density
        color = trackColor
        alpha = 0x33
    }
    private val rangePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = TRACK_WIDTH_DP * density
        color = accentColor
    }
    private val markerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        color = trackColor
        alpha = 0xB3
    }
    private val knobPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = trackColor
    }
    private val knobDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = accentColor
    }

    /** 目标位置与起跳位置在整片时长中的占比（0..1）。 */
    fun setRatios(targetRatio: Float, baseRatio: Float) {
        this.targetRatio = targetRatio.coerceIn(0f, 1f)
        this.baseRatio = baseRatio.coerceIn(0f, 1f)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val inset = KNOB_RADIUS_DP * density
        val centerY = height / 2f
        val startX = inset
        val endX = width - inset
        if (endX <= startX) return
        val span = endX - startX

        canvas.drawLine(startX, centerY, endX, centerY, trackPaint)

        val baseX = startX + span * baseRatio
        val targetX = startX + span * targetRatio
        if (baseX != targetX) canvas.drawLine(baseX, centerY, targetX, centerY, rangePaint)

        val markerHalf = MARKER_HALF_DP * density
        canvas.drawLine(baseX, centerY - markerHalf, baseX, centerY + markerHalf, markerPaint)
        canvas.drawCircle(targetX, centerY, KNOB_RADIUS_DP * density, knobPaint)
        canvas.drawCircle(targetX, centerY, KNOB_DOT_RADIUS_DP * density, knobDotPaint)
    }

    private companion object {
        const val TRACK_WIDTH_DP = 6f
        const val KNOB_RADIUS_DP = 7f
        const val KNOB_DOT_RADIUS_DP = 3.5f
        const val MARKER_HALF_DP = 8f
    }
}
