package com.dlna.tvplayer.ui.widget

import android.content.Context
import android.util.AttributeSet
import android.widget.ImageView
import com.dlna.tvplayer.R

/** 固定宽高比的图片视图，用于 2:3 海报与 16:9 横版卡片。 */
class RatioImageView(context: Context, attrs: AttributeSet?) : ImageView(context, attrs) {

    private var aspectRatio = DEFAULT_ASPECT

    init {
        val typed = context.obtainStyledAttributes(attrs, R.styleable.RatioImageView)
        aspectRatio = typed.getFloat(R.styleable.RatioImageView_aspectRatio, DEFAULT_ASPECT)
        typed.recycle()
        scaleType = ScaleType.CENTER_CROP
        clipToOutline = true
    }

    fun setAspect(ratio: Float) {
        if (ratio <= 0f || ratio == aspectRatio) return
        aspectRatio = ratio
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val width = measuredWidth
        if (width > 0) {
            val height = (width / aspectRatio).toInt()
            setMeasuredDimension(width, height)
        }
    }

    private companion object {
        const val DEFAULT_ASPECT = 2f / 3f
    }
}
