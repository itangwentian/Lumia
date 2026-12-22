package com.dlna.tvplayer.ui.player

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.dlna.tvplayer.R
import com.dlna.tvplayer.TvPlayerApp
import com.dlna.tvplayer.databinding.ActivityPlaybackInfoBinding
import com.dlna.tvplayer.playback.PlaybackDiagnosticsFormatter
import kotlinx.coroutines.launch

/**
 * 「播放信息」页：展示输入格式、实际解码器、渲染后端、输出模式、回退原因与掉帧数。
 * 所有字段来自应用级播放会话状态；不可得的字段明确显示“未知”。
 */
class PlaybackInfoActivity : ComponentActivity() {

    companion object {
        fun intent(context: Context): Intent = Intent(context, PlaybackInfoActivity::class.java)
    }

    private lateinit var binding: ActivityPlaybackInfoBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPlaybackInfoBinding.inflate(layoutInflater)
        setContentView(binding.root)
        lifecycleScope.launch {
            (application as TvPlayerApp).container.playback.state.collect { state -> render(state) }
        }
        binding.root.post { binding.playbackInfoRows.requestFocus() }
    }

    private fun render(state: com.dlna.tvplayer.playback.PlaybackUiState) {
        val rows = if (state.mediaId <= 0L) emptyList() else PlaybackDiagnosticsFormatter.rows(state)
        binding.playbackInfoRows.removeAllViews()
        if (rows.isEmpty()) {
            addText(getString(R.string.playback_info_unavailable), 15f, R.color.text_secondary)
            return
        }
        rows.forEach { row ->
            addText(row.label, 13f, R.color.text_secondary)
            addText(row.value, 15f, R.color.text_primary).also {
                (it.layoutParams as LinearLayout.LayoutParams).bottomMargin = 10
            }
        }
    }

    private fun addText(text: String, sizeSp: Float, colorRes: Int): TextView {
        val view = TextView(this).apply {
            this.text = text
            textSize = sizeSp
            setTextColor(ContextCompat.getColor(this@PlaybackInfoActivity, colorRes))
            setPadding(0, if (sizeSp < 14f) 6 else 0, 0, 2)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        binding.playbackInfoRows.addView(view)
        return view
    }
}
