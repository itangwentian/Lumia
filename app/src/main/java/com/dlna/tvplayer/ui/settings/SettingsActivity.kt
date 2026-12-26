package com.dlna.tvplayer.ui.settings

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.dlna.tvplayer.R
import com.dlna.tvplayer.TvPlayerApp
import com.dlna.tvplayer.settings.AppSettings
import com.dlna.tvplayer.databinding.ActivitySettingsBinding
import com.dlna.tvplayer.databinding.ViewMiniPlayerBinding
import com.dlna.tvplayer.ui.MiniPlayerHost
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 设置页（任务 6.6）：配置 OpenSubtitles 凭据；预填写入 SharedPreferences。 */
class SettingsActivity : ComponentActivity() {

    companion object {
        fun start(context: Context) {
            context.startActivity(Intent(context, SettingsActivity::class.java))
        }
    }

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var miniPlayerHost: MiniPlayerHost

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        miniPlayerHost = MiniPlayerHost(
            activity = this,
            binding = ViewMiniPlayerBinding.bind(binding.root.findViewById(R.id.mini_player)),
            session = (application as TvPlayerApp).container.playback,
        )
        val settings = AppSettings(this)
        buildMiniPlayerOptions(settings)
        buildDetailPageOptions(settings)
        buildPosterScreensaverOptions(settings)
        buildHomeBackdropOptions(settings)
        buildColorDefaultOptions(settings)

        lifecycleScope.launch {
            val key = withContext(Dispatchers.IO) {
                settings.openSubtitlesApiKey
            }
            binding.settingsApiKey.setText(key)
        }

        binding.settingsClearCacheBtn.setOnClickListener {
            lifecycleScope.launch {
                withContext(Dispatchers.IO) {
                    (application as TvPlayerApp).container.subtitleRepository.clearCache()
                }
                Toast.makeText(this@SettingsActivity, R.string.settings_cache_cleared, Toast.LENGTH_SHORT).show()
            }
        }

        binding.settingsSaveBtn.setOnClickListener {
            lifecycleScope.launch {
                withContext(Dispatchers.IO) {
                    settings.openSubtitlesApiKey = binding.settingsApiKey.text.toString()
                }
                Toast.makeText(this@SettingsActivity, com.dlna.tvplayer.R.string.settings_saved, Toast.LENGTH_SHORT).show()
                finish()
            }
        }
    }

    /** 小窗播放开关，选择后立即持久化；关闭时收回正在播放的小窗会话。 */
    private fun buildMiniPlayerOptions(settings: AppSettings) {
        val container = binding.settingsMiniPlayerOptions
        fun render() {
            container.removeAllViews()
            val selected = settings.miniPlayerEnabled
            listOf(true to R.string.settings_mini_player_on, false to R.string.settings_mini_player_off)
                .forEach { (enabled, labelRes) ->
                    val isSelected = enabled == selected
                    val view = android.widget.TextView(this).apply {
                        text = (if (isSelected) "● " else "") + getString(labelRes)
                        textSize = 14f
                        setTextColor(
                            androidx.core.content.ContextCompat.getColor(
                                this@SettingsActivity,
                                if (isSelected) R.color.focus_stroke else R.color.text_primary,
                            ),
                        )
                        setBackgroundResource(R.drawable.top_bar_button_bg)
                        isFocusable = true
                        isClickable = true
                        setPadding(20, 14, 20, 14)
                        layoutParams = android.widget.LinearLayout.LayoutParams(
                            android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                            android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                        ).apply { marginEnd = 12 }
                        setOnClickListener {
                            settings.miniPlayerEnabled = enabled
                            if (!enabled) {
                                val playback = (application as TvPlayerApp).container.playback
                                if (playback.state.value.mode == com.dlna.tvplayer.playback.PlaybackMode.MINI) {
                                    playback.exitAndRelease()
                                }
                            }
                            Toast.makeText(
                                this@SettingsActivity,
                                R.string.settings_mini_player_saved,
                                Toast.LENGTH_SHORT,
                            ).show()
                            render()
                        }
                    }
                    container.addView(view)
                }
        }
        render()
    }

    /** 影视介绍页开关，选择后立即持久化；开启时抓取到封面与简介的影视点击先进入介绍页。 */
    private fun buildDetailPageOptions(settings: AppSettings) {
        val container = binding.settingsDetailPageOptions
        fun render() {
            container.removeAllViews()
            val selected = settings.detailPageEnabled
            listOf(true to R.string.settings_detail_page_on, false to R.string.settings_detail_page_off)
                .forEach { (enabled, labelRes) ->
                    val isSelected = enabled == selected
                    val view = android.widget.TextView(this).apply {
                        text = (if (isSelected) "● " else "") + getString(labelRes)
                        textSize = 14f
                        setTextColor(
                            androidx.core.content.ContextCompat.getColor(
                                this@SettingsActivity,
                                if (isSelected) R.color.focus_stroke else R.color.text_primary,
                            ),
                        )
                        setBackgroundResource(R.drawable.top_bar_button_bg)
                        isFocusable = true
                        isClickable = true
                        setPadding(20, 14, 20, 14)
                        layoutParams = android.widget.LinearLayout.LayoutParams(
                            android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                            android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                        ).apply { marginEnd = 12 }
                        setOnClickListener {
                            settings.detailPageEnabled = enabled
                            Toast.makeText(
                                this@SettingsActivity,
                                R.string.settings_detail_page_saved,
                                Toast.LENGTH_SHORT,
                            ).show()
                            render()
                        }
                    }
                    container.addView(view)
                }
        }
        render()
    }

    /** 海报屏保开关，选择后立即持久化；开启后影视详情页首屏无操作 5 分钟进入屏保。 */
    private fun buildPosterScreensaverOptions(settings: AppSettings) {
        val container = binding.settingsPosterScreensaverOptions
        fun render() {
            container.removeAllViews()
            val selected = settings.posterScreensaverEnabled
            listOf(true to R.string.settings_poster_screensaver_on, false to R.string.settings_poster_screensaver_off)
                .forEach { (enabled, labelRes) ->
                    val isSelected = enabled == selected
                    val view = android.widget.TextView(this).apply {
                        text = (if (isSelected) "● " else "") + getString(labelRes)
                        textSize = 14f
                        setTextColor(
                            androidx.core.content.ContextCompat.getColor(
                                this@SettingsActivity,
                                if (isSelected) R.color.focus_stroke else R.color.text_primary,
                            ),
                        )
                        setBackgroundResource(R.drawable.top_bar_button_bg)
                        isFocusable = true
                        isClickable = true
                        setPadding(20, 14, 20, 14)
                        layoutParams = android.widget.LinearLayout.LayoutParams(
                            android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                            android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                        ).apply { marginEnd = 12 }
                        setOnClickListener {
                            settings.posterScreensaverEnabled = enabled
                            Toast.makeText(
                                this@SettingsActivity,
                                R.string.settings_poster_screensaver_saved,
                                Toast.LENGTH_SHORT,
                            ).show()
                            render()
                        }
                    }
                    container.addView(view)
                }
        }
        render()
    }

    /** 主页预览影视海报开关，选择后立即持久化；默认开启，开启后以选中影片横版海报的模糊图作为主页背景。 */
    private fun buildHomeBackdropOptions(settings: AppSettings) {
        val container = binding.settingsHomeBackdropOptions
        fun render() {
            container.removeAllViews()
            val selected = settings.homeBackdropEnabled
            listOf(true to R.string.settings_home_backdrop_on, false to R.string.settings_home_backdrop_off)
                .forEach { (enabled, labelRes) ->
                    val isSelected = enabled == selected
                    val view = android.widget.TextView(this).apply {
                        text = (if (isSelected) "● " else "") + getString(labelRes)
                        textSize = 14f
                        setTextColor(
                            androidx.core.content.ContextCompat.getColor(
                                this@SettingsActivity,
                                if (isSelected) R.color.focus_stroke else R.color.text_primary,
                            ),
                        )
                        setBackgroundResource(R.drawable.top_bar_button_bg)
                        isFocusable = true
                        isClickable = true
                        setPadding(20, 14, 20, 14)
                        layoutParams = android.widget.LinearLayout.LayoutParams(
                            android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                            android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                        ).apply { marginEnd = 12 }
                        setOnClickListener {
                            settings.homeBackdropEnabled = enabled
                            Toast.makeText(
                                this@SettingsActivity,
                                R.string.settings_home_backdrop_saved,
                                Toast.LENGTH_SHORT,
                            ).show()
                            render()
                        }
                    }
                    container.addView(view)
                }
        }
        render()
    }

    /** 全局默认色彩输出（未做单片覆盖的影片使用），选择后立即持久化。 */
    private fun buildColorDefaultOptions(settings: AppSettings) {
        val container = binding.settingsColorOptions
        val modes = listOf(
            com.dlna.tvplayer.playback.color.ColorOutputMode.AUTO,
            com.dlna.tvplayer.playback.color.ColorOutputMode.NATIVE,
            com.dlna.tvplayer.playback.color.ColorOutputMode.FORCE_SDR,
            com.dlna.tvplayer.playback.color.ColorOutputMode.HDR10_COMPAT,
            com.dlna.tvplayer.playback.color.ColorOutputMode.DV_COMPAT,
        )
        fun render() {
            container.removeAllViews()
            val selected = settings.colorOutputDefault
            modes.forEach { mode ->
                val label = (if (mode == selected) "● " else "") + mode.label
                val view = android.widget.TextView(this).apply {
                    text = label
                    textSize = 14f
                    setTextColor(
                        androidx.core.content.ContextCompat.getColor(
                            this@SettingsActivity,
                            if (mode == selected) com.dlna.tvplayer.R.color.focus_stroke
                            else com.dlna.tvplayer.R.color.text_primary,
                        ),
                    )
                    setBackgroundResource(com.dlna.tvplayer.R.drawable.top_bar_button_bg)
                    isFocusable = true
                    isClickable = true
                    setPadding(20, 14, 20, 14)
                    layoutParams = android.widget.LinearLayout.LayoutParams(
                        android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                        android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { marginEnd = 12 }
                    setOnClickListener {
                        settings.colorOutputDefault = mode
                        Toast.makeText(
                            this@SettingsActivity,
                            com.dlna.tvplayer.R.string.settings_color_saved,
                            Toast.LENGTH_SHORT,
                        ).show()
                        render()
                    }
                }
                container.addView(view)
            }
        }
        render()
    }

    override fun onStart() {
        super.onStart()
        miniPlayerHost.onStart()
    }

    override fun onResume() {
        super.onResume()
        miniPlayerHost.onResume()
    }

    override fun onPause() {
        super.onPause()
        miniPlayerHost.onPause()
    }

    override fun onStop() {
        super.onStop()
        miniPlayerHost.onStop()
    }
}
