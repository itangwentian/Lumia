package com.dlna.tvplayer.playback

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout

/**
 * 与引擎无关的视频输出宿主：页面只提供容器与尺寸/焦点，具体输出视图由引擎创建并挂载。
 *
 * 小窗/全屏切换只重新 attach 宿主，不重载媒体。引擎可在宿主内放置 VLCVideoLayout、
 * SurfaceView 或 TextureView，页面不直接依赖具体引擎视图类型。
 */
class VideoOutputHost @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr) {

    /** 由引擎调用：替换宿主内当前的输出视图。 */
    fun setOutputView(view: View?) {
        removeAllViews()
        if (view != null) {
            addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }
    }
}
