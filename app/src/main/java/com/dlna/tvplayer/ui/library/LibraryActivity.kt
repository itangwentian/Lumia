package com.dlna.tvplayer.ui.library

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.dlna.tvplayer.R
import com.dlna.tvplayer.TvPlayerApp
import com.dlna.tvplayer.databinding.ActivityLibraryBinding
import com.dlna.tvplayer.databinding.ViewMiniPlayerBinding
import com.dlna.tvplayer.ui.MediaTitleResolver
import com.dlna.tvplayer.ui.MiniPlayerHost
import com.dlna.tvplayer.ui.player.PlayerActivity
import kotlinx.coroutines.launch

/**
 * 媒体源浏览页（任务 4.5）：按设备目录树实时浏览，不等待扫描完成即可播放。
 */
class LibraryActivity : ComponentActivity() {

    private lateinit var binding: ActivityLibraryBinding
    private lateinit var miniPlayerHost: MiniPlayerHost
    private val viewModel: LibraryViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLibraryBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyImmersiveMode()
        miniPlayerHost = MiniPlayerHost(
            activity = this,
            binding = ViewMiniPlayerBinding.bind(binding.root.findViewById(R.id.mini_player)),
            session = (application as TvPlayerApp).container.playback,
        )

        val adapter = LibraryAdapter(
            titleResolver = MediaTitleResolver((application as TvPlayerApp).container.mediaMetadata),
            scope = lifecycleScope,
        ) { row -> viewModel.open(row) }
        binding.libraryList.layoutManager = LinearLayoutManager(this)
        binding.libraryList.adapter = adapter

        binding.libraryBackBtn.setOnClickListener {
            if (!viewModel.back()) finish()
        }
        binding.libraryRefreshBtn.setOnClickListener { viewModel.refresh() }
        onBackPressedDispatcher.addCallback(this) {
            if (!viewModel.back()) finish()
        }

        observeState(adapter)
        observeEvents()

        val udn = intent.getStringExtra(EXTRA_UDN)
        val controlUrl = intent.getStringExtra(EXTRA_CONTROL_URL)
        if (udn == null || controlUrl == null) {
            finish()
            return
        }
        viewModel.attach(udn, controlUrl)
    }

    private fun observeState(adapter: LibraryAdapter) {
        lifecycleScope.launch {
            viewModel.uiState.collect { state ->
                adapter.submitList(state.rows)
                binding.libraryCrumbs.text = state.crumbs.joinToString("  ›  ") { it.title }
                binding.libraryStatus.text = when {
                    state.loading -> getString(R.string.library_loading)
                    state.rows.isEmpty() -> getString(R.string.library_empty)
                    else -> ""
                }
                if (!state.loading && state.rows.isNotEmpty()) focusFirstRowIfIdle()
            }
        }
    }

    private fun observeEvents() {
        lifecycleScope.launch {
            viewModel.events.collect { event ->
                when (event) {
                    is LibraryEvent.OpenPlayer -> PlayerActivity.start(this@LibraryActivity, event.mediaId)
                    is LibraryEvent.Message ->
                        Toast.makeText(this@LibraryActivity, event.text, Toast.LENGTH_LONG).show()
                }
            }
        }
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

    /** 列表尚未获得焦点时把焦点放到首行，避免遥控器方向键落空。 */
    private fun focusFirstRowIfIdle() {
        val list = binding.libraryList
        if (list.findFocus() != null) return
        list.post {
            list.getChildAt(0)?.requestFocus()
        }
    }

    private fun applyImmersiveMode() {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let { controller ->
                controller.hide(WindowInsets.Type.systemBars())
                controller.systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                )
        }
    }

    companion object {
        private const val EXTRA_UDN = "extra_udn"
        private const val EXTRA_CONTROL_URL = "extra_control_url"

        fun start(context: Context, udn: String, controlUrl: String) {
            context.startActivity(
                Intent(context, LibraryActivity::class.java)
                    .putExtra(EXTRA_UDN, udn)
                    .putExtra(EXTRA_CONTROL_URL, controlUrl),
            )
        }
    }
}
