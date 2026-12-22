package com.dlna.tvplayer.ui.subtitle

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.ArrayAdapter
import androidx.activity.ComponentActivity
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.dlna.tvplayer.R
import com.dlna.tvplayer.databinding.ActivitySubtitleSearchBinding
import com.dlna.tvplayer.settings.AppSettings
import com.dlna.tvplayer.subtitle.QuerySuggestion
import com.dlna.tvplayer.subtitle.RankedSubtitle
import com.dlna.tvplayer.ui.settings.SettingsActivity
import kotlinx.coroutines.launch

/**
 * 字幕搜索页（任务 6.2/6.4–6.8）：首次隐私说明 → 预填片名 → 搜索/改词 → 选中下载，
 * 成功后以存储路径回传给播放页，由播放页动态挂载。
 */
class SubtitleSearchActivity : ComponentActivity() {

    companion object {
        private const val EXTRA_MEDIA_ID = "media_id"
        private const val EXTRA_TITLE = "title"
        const val RESULT_STORAGE_PATH = "storage_path"

        fun intent(context: Context, mediaId: Long, title: String): Intent =
            Intent(context, SubtitleSearchActivity::class.java)
                .putExtra(EXTRA_MEDIA_ID, mediaId)
                .putExtra(EXTRA_TITLE, title)
    }

    private lateinit var binding: ActivitySubtitleSearchBinding
    private val viewModel: SubtitleSearchViewModel by viewModels()
    private val adapter by lazy {
        ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, mutableListOf())
    }
    private val suggestionViews by lazy {
        listOf(binding.suggestion0, binding.suggestion1, binding.suggestion2)
    }
    private var matches: List<RankedSubtitle> = emptyList()
    private var suppressWatcher = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySubtitleSearchBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val mediaId = intent.getLongExtra(EXTRA_MEDIA_ID, 0L)
        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        suppressWatcher = true
        binding.searchQuery.setText(title)
        suppressWatcher = false

        binding.searchResults.adapter = adapter
        binding.searchResults.setOnItemClickListener { _, _, position, _ ->
            matches.getOrNull(position)?.let(viewModel::download)
        }
        binding.searchConfirm.setOnClickListener { viewModel.searchNow() }
        binding.searchSettings.setOnClickListener { SettingsActivity.start(this) }
        binding.searchQuery.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                viewModel.searchNow()
                true
            } else {
                false
            }
        }
        binding.searchQuery.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (!suppressWatcher) viewModel.onQueryChanged(s?.toString().orEmpty())
            }
        })
        suggestionViews.forEachIndexed { index, view ->
            view.setOnClickListener {
                val suggestion = viewModel.state.value.suggestions.getOrNull(index) ?: return@setOnClickListener
                suppressWatcher = true
                binding.searchQuery.setText(suggestion.text)
                suppressWatcher = false
                binding.searchQuery.setSelection(suggestion.text.length)
                viewModel.applySuggestion(index)
            }
        }

        observeState()
        if (AppSettings(this).subtitlePrivacyAccepted) {
            viewModel.init(mediaId, title)
        } else {
            showPrivacyDialog(mediaId, title)
        }
    }

    override fun onResume() {
        super.onResume()
        if (viewModel.state.value.needsKey && AppSettings(this).hasApiKey()) {
            viewModel.searchNow()
        }
    }

    private fun showPrivacyDialog(mediaId: Long, title: String) {
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.subtitle_privacy_title)
            .setMessage(R.string.subtitle_privacy_message)
            .setPositiveButton(R.string.subtitle_privacy_continue) { _, _ ->
                AppSettings(this@SubtitleSearchActivity).subtitlePrivacyAccepted = true
                viewModel.init(mediaId, title)
            }
            .setNegativeButton(R.string.subtitle_privacy_cancel) { _, _ -> finish() }
            .setCancelable(false)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                ?.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE)
                ?.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
        }
        dialog.show()
    }

    private fun observeState() {
        lifecycleScope.launch {
            viewModel.state.collect { state ->
                matches = state.matches
                val labels = state.matches.map { match ->
                    val name = match.candidate.fileName.orEmpty()
                    val language = match.candidate.language.orEmpty()
                    getString(R.string.subtitle_result_meta, "$language · $name", match.candidate.downloads, match.score)
                }
                adapter.clear()
                adapter.addAll(
                    labels.mapIndexed { index, label ->
                        if (state.matches[index].yearConflict) {
                            getString(R.string.subtitle_result_conflict, label)
                        } else {
                            label
                        }
                    },
                )
                adapter.notifyDataSetChanged()
                binding.searchStatus.text = state.status.orEmpty()
                binding.searchStatus.visibility =
                    if (state.status.isNullOrBlank()) View.GONE else View.VISIBLE
                binding.searchConfirm.isEnabled = !state.searching && !state.downloading
                bindSuggestions(state.suggestions)
            }
        }
        lifecycleScope.launch {
            viewModel.events.collect { event ->
                when (event) {
                    is SubtitleSearchEvent.Downloaded -> {
                        setResult(RESULT_OK, Intent().putExtra(RESULT_STORAGE_PATH, event.storagePath))
                        finish()
                    }

                    is SubtitleSearchEvent.ChoosePack -> showPackChooser(event.choices)
                }
            }
        }
    }

    /** 多文件字幕包：列出剩余候选让用户选择其一（任务 7.2）。 */
    private fun showPackChooser(choices: List<String>) {
        AlertDialog.Builder(this)
            .setTitle(R.string.subtitle_choose_pack_title)
            .setItems(choices.toTypedArray()) { _, which -> viewModel.choosePack(which) }
            .setNegativeButton(R.string.subtitle_privacy_cancel) { _, _ -> }
            .show()
    }

    private fun bindSuggestions(suggestions: List<QuerySuggestion>) {
        suggestionViews.forEachIndexed { index, view ->
            val suggestion = suggestions.getOrNull(index)
            if (suggestion == null) {
                view.visibility = View.GONE
            } else {
                view.visibility = View.VISIBLE
                view.text = suggestion.label
            }
        }
        binding.searchSuggestions.visibility =
            if (suggestions.isEmpty()) View.GONE else View.VISIBLE
    }
}
