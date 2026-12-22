package com.dlna.tvplayer.ui.subtitle

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dlna.tvplayer.R
import com.dlna.tvplayer.TvPlayerApp
import com.dlna.tvplayer.subtitle.MediaQuery
import com.dlna.tvplayer.subtitle.QuerySuggestion
import com.dlna.tvplayer.subtitle.RankedSubtitle
import com.dlna.tvplayer.subtitle.SubtitleCandidate
import com.dlna.tvplayer.subtitle.SubtitleDownloadResult
import com.dlna.tvplayer.subtitle.SubtitleFileName
import com.dlna.tvplayer.subtitle.SubtitleQueryPlanner
import com.dlna.tvplayer.subtitle.SubtitleSearchResult
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** 字幕搜索页状态（任务 6.4–6.8）。 */
data class SubtitleSearchUiState(
    val query: String = "",
    val searching: Boolean = false,
    val downloading: Boolean = false,
    val matches: List<RankedSubtitle> = emptyList(),
    val suggestions: List<QuerySuggestion> = emptyList(),
    val status: String? = null,
    val needsKey: Boolean = false,
)

sealed interface SubtitleSearchEvent {
    data class Downloaded(val storagePath: String) : SubtitleSearchEvent

    /** 压缩包内有多个匹配字幕，需要用户选择（任务 7.2）。 */
    data class ChoosePack(val choices: List<String>) : SubtitleSearchEvent
}

class SubtitleSearchViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = (application as TvPlayerApp).container.subtitleRepository

    private val _state = MutableStateFlow(SubtitleSearchUiState())
    val state: StateFlow<SubtitleSearchUiState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<SubtitleSearchEvent>()
    val events: SharedFlow<SubtitleSearchEvent> = _events.asSharedFlow()

    private var mediaId = 0L
    private var media: MediaQuery? = null
    private var searchJob: Job? = null
    private var querySeq = 0
    private var pendingCandidate: SubtitleCandidate? = null

    /** 首次进入：解析片名并按“主查询→去年份→别名”自动检索。 */
    fun init(mediaId: Long, title: String) {
        if (this.mediaId != 0L) return
        this.mediaId = mediaId
        media = SubtitleFileName.parse(title)
        val query = media?.title.orEmpty()
        _state.value = _state.value.copy(query = query)
        searchNow()
    }

    /** 输入延迟 500 ms 后自动搜索，取消旧请求并用序号丢弃迟到响应（任务 6.6）。 */
    fun onQueryChanged(query: String) {
        _state.value = _state.value.copy(query = query)
        searchJob?.cancel()
        val seq = ++querySeq
        searchJob = viewModelScope.launch {
            delay(DEBOUNCE_MS)
            performSearch(seq, query)
        }
    }

    fun searchNow() {
        searchJob?.cancel()
        val seq = ++querySeq
        searchJob = viewModelScope.launch { performSearch(seq, _state.value.query) }
    }

    fun applySuggestion(index: Int) {
        val suggestion = _state.value.suggestions.getOrNull(index) ?: return
        _state.value = _state.value.copy(query = suggestion.text)
        searchNow()
    }

    private suspend fun performSearch(seq: Int, query: String) {
        val text = query.trim()
        if (text.isBlank() || seq != querySeq) return
        _state.value = _state.value.copy(
            searching = true,
            needsKey = false,
            status = getString(R.string.subtitle_search_loading),
        )
        val structured = media?.takeIf { it.title.equals(text, ignoreCase = true) || media?.titles?.contains(text) == true }
        val result = if (structured != null) repository.search(structured) else repository.search(text)
        if (seq != querySeq) return
        when (result) {
            is SubtitleSearchResult.Success -> {
                val suggestions = if (result.matches.isEmpty()) {
                    SubtitleQueryPlanner.suggestions(
                        media ?: SubtitleFileName.parse(text),
                        result.lastQuery.ifBlank { text },
                    )
                } else {
                    emptyList()
                }
                _state.value = _state.value.copy(
                    searching = false,
                    matches = result.matches,
                    suggestions = suggestions,
                    status = when {
                        result.matches.isNotEmpty() -> null
                        suggestions.isNotEmpty() -> getString(R.string.subtitle_search_empty)
                        else -> getString(R.string.subtitle_search_empty)
                    },
                )
            }

            SubtitleSearchResult.MissingKey -> _state.value = _state.value.copy(
                searching = false,
                needsKey = true,
                matches = emptyList(),
                suggestions = emptyList(),
                status = getString(R.string.subtitle_search_need_key),
            )

            is SubtitleSearchResult.Failure -> _state.value = _state.value.copy(
                searching = false,
                matches = emptyList(),
                status = getString(R.string.subtitle_search_failed, result.message),
            )
        }
    }

    fun download(match: RankedSubtitle) {
        if (_state.value.downloading) return
        pendingCandidate = match.candidate
        viewModelScope.launch {
            _state.value = _state.value.copy(
                downloading = true,
                status = getString(R.string.subtitle_downloading),
            )
            handleDownloadResult(repository.download(mediaId, match.candidate, media))
        }
    }

    /** 多候选字幕包：用户选择下标后复用已下载内容继续落地。 */
    fun choosePack(index: Int) {
        if (_state.value.downloading) return
        val candidate = pendingCandidate ?: return
        viewModelScope.launch {
            _state.value = _state.value.copy(
                downloading = true,
                status = getString(R.string.subtitle_downloading),
            )
            handleDownloadResult(repository.download(mediaId, candidate, media, selection = index))
        }
    }

    private suspend fun handleDownloadResult(result: SubtitleDownloadResult) {
        when (result) {
            is SubtitleDownloadResult.Success -> {
                _state.value = _state.value.copy(downloading = false, status = null)
                _events.emit(SubtitleSearchEvent.Downloaded(result.binding.storagePath.orEmpty()))
            }

            is SubtitleDownloadResult.NeedsChoice -> {
                _state.value = _state.value.copy(downloading = false, status = null)
                _events.emit(SubtitleSearchEvent.ChoosePack(result.choices))
            }

            is SubtitleDownloadResult.Failure -> _state.value = _state.value.copy(
                downloading = false,
                status = getString(R.string.subtitle_download_failed, result.message),
            )
        }
    }

    private fun getString(id: Int, vararg args: Any): String =
        getApplication<Application>().getString(id, *args)

    private companion object {
        const val DEBOUNCE_MS = 500L
    }
}
