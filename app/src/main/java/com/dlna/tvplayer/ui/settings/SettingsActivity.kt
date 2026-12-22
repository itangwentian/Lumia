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
        buildColorDefaultOptions(settings)

        lifecycleScope.launch {
            val (key, user) = withContext(Dispatchers.IO) {
                settings.openSubtitlesApiKey to settings.openSubtitlesUser
            }
            binding.settingsApiKey.setText(key)
            binding.settingsUser.setText(user)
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
                    settings.openSubtitlesUser = binding.settingsUser.text.toString()
                }
                Toast.makeText(this@SettingsActivity, com.dlna.tvplayer.R.string.settings_saved, Toast.LENGTH_SHORT).show()
                finish()
            }
        }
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
