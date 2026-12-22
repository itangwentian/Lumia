package com.dlna.tvplayer.ui

import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.dlna.tvplayer.databinding.ViewMiniPlayerBinding
import com.dlna.tvplayer.playback.PlaybackMode
import com.dlna.tvplayer.playback.PlaybackSession
import com.dlna.tvplayer.playback.PlaybackUiState
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * 顶层页面的小窗承载：按会话模式显示右下角 16:9 小窗并接管视频输出。
 *
 * 小窗不可聚焦、不消费按键；输出绑定按 owner 互斥，页面 onPause/onStop 时卸载隐藏，
 * 避免页面切换时重复显示或旧页面误卸载新页面输出。
 */
class MiniPlayerHost(
    private val activity: ComponentActivity,
    private val binding: ViewMiniPlayerBinding,
    private val session: PlaybackSession,
) {

    private var started = false
    private var resumed = false
    private var messageJob: Job? = null

    init {
        configureView()
        activity.lifecycleScope.launch {
            session.state.collect { render(it) }
        }
    }

    fun onStart() {
        started = true
        startMessages()
        render(session.state.value)
    }

    fun onResume() {
        resumed = true
        render(session.state.value)
    }

    fun onPause() {
        resumed = false
        session.detachOutput(activity)
        hide()
    }

    fun onStop() {
        started = false
        session.detachOutput(activity)
        hide()
        messageJob?.cancel()
        messageJob = null
    }

    private fun configureView() {
        val root = binding.root
        root.isFocusable = false
        root.isFocusableInTouchMode = false
        root.isClickable = false
        root.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        val video = binding.miniPlayerVideo
        video.isFocusable = false
        video.isFocusableInTouchMode = false
        video.isClickable = false
        video.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS

        val screenWidth = activity.resources.displayMetrics.widthPixels
        val width = (screenWidth * WIDTH_RATIO).toInt().coerceAtLeast(1)
        val height = width * ASPECT_HEIGHT / ASPECT_WIDTH
        root.layoutParams = root.layoutParams.apply {
            this.width = width
            this.height = height
        }
    }

    private fun startMessages() {
        if (messageJob != null) return
        messageJob = activity.lifecycleScope.launch {
            session.messages.collect { message ->
                Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun render(state: PlaybackUiState) {
        val visible = started && resumed && state.mode == PlaybackMode.MINI
        if (visible) {
            binding.root.visibility = View.VISIBLE
            session.attachOutput(activity, binding.miniPlayerVideo)
        } else {
            hide()
            session.detachOutput(activity)
        }
    }

    private fun hide() {
        binding.root.visibility = View.GONE
    }

    private companion object {
        const val WIDTH_RATIO = 0.24f
        const val ASPECT_WIDTH = 16
        const val ASPECT_HEIGHT = 9
    }
}
