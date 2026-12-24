package com.dlna.tvplayer.ui.library

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dlna.tvplayer.AppContainer
import com.dlna.tvplayer.TvPlayerApp
import com.dlna.tvplayer.dlna.BrowsePager
import com.dlna.tvplayer.dlna.DidlEntry
import com.dlna.tvplayer.dlna.ResourceSelector
import com.dlna.tvplayer.data.AdultDirectory
import com.dlna.tvplayer.R
import com.dlna.tvplayer.ui.home.MediaFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 面包屑中的一级目录。 */
data class LibraryCrumb(val objectId: String, val title: String)

/** 浏览页中的一行：容器（文件夹）或可直接播放的视频。 */
data class LibraryRow(
    val objectId: String,
    val title: String,
    val isContainer: Boolean,
    val subtitle: String?,
    val durationMs: Long? = null,
    /** 位于 ADULT 目录或其子目录下：名称只显示原始文件名。 */
    val rawTitleOnly: Boolean = false,
)

data class LibraryUiState(
    val loading: Boolean = false,
    val rows: List<LibraryRow> = emptyList(),
    val crumbs: List<LibraryCrumb> = emptyList(),
)

sealed interface LibraryEvent {
    data class OpenPlayer(val mediaId: Long) : LibraryEvent
    data class Message(val text: String) : LibraryEvent
}

/**
 * 媒体源浏览（任务 4.5）：直接按设备目录树实时 Browse，不依赖索引是否完成；
 * 浏览结果同步写入媒体库，以便选中视频后立即以 mediaId 播放。
 */
class LibraryViewModel(application: Application) : AndroidViewModel(application) {

    private val container: AppContainer = (application as TvPlayerApp).container

    private val _uiState = MutableStateFlow(LibraryUiState())
    val uiState: StateFlow<LibraryUiState> = _uiState.asStateFlow()

    private val _events = MutableSharedFlow<LibraryEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<LibraryEvent> = _events.asSharedFlow()

    private var deviceId: Long? = null
    private var controlUrl: String? = null
    private var browseJob: Job? = null

    private val app = getApplication<Application>()

    /** 首页选中设备后调用；同一设备重复进入只保留一次初始化。 */
    fun attach(udn: String, controlUrl: String) {
        if (this.controlUrl == controlUrl) return
        this.controlUrl = controlUrl
        viewModelScope.launch {
            val stored = withContext(Dispatchers.IO) { container.deviceStore.findByUdn(udn) }
            if (stored == null) {
                _events.tryEmit(LibraryEvent.Message(app.getString(R.string.library_no_device)))
                return@launch
            }
            deviceId = stored.id
            browse(ROOT_OBJECT_ID, listOf(LibraryCrumb(ROOT_OBJECT_ID, stored.friendlyName)))
        }
    }

    /** 打开一行：文件夹进入下一级，视频直接播放。 */
    fun open(row: LibraryRow) {
        if (row.isContainer) {
            val trail = _uiState.value.crumbs + LibraryCrumb(row.objectId, row.title)
            browse(row.objectId, trail)
        } else {
            play(row)
        }
    }

    /** 返回上一级；已在根目录时返回 false 由界面退出。 */
    fun back(): Boolean {
        val crumbs = _uiState.value.crumbs
        if (crumbs.size <= 1) return false
        val trail = crumbs.dropLast(1)
        browse(trail.last().objectId, trail)
        return true
    }

    fun refresh() {
        val crumbs = _uiState.value.crumbs
        if (crumbs.isNotEmpty()) browse(crumbs.last().objectId, crumbs)
    }

    private fun browse(objectId: String, trail: List<LibraryCrumb>) {
        val device = deviceId ?: return
        val control = controlUrl ?: return
        browseJob?.cancel()
        _uiState.value = LibraryUiState(loading = true, crumbs = trail)
        browseJob = viewModelScope.launch {
            val rows = mutableListOf<LibraryRow>()
            val seenObjectIds = HashSet<String>()
            val rawTitleOnly = trail.any { AdultDirectory.isAdultTitle(it.title) }
            try {
                val generation = System.currentTimeMillis()
                val pager = BrowsePager(
                    loadPage = { startIndex, count ->
                        container.contentDirectory.browseChildren(control, objectId, startIndex, count)
                    },
                )
                pager.collect { entries ->
                    withContext(Dispatchers.IO) {
                        container.mediaStore.upsertDirectory(device, objectId, entries, generation)
                    }
                    entries.mapTo(seenObjectIds) { it.objectId }
                    entries.filter(::isVisible).mapTo(rows) { it.toRow(rawTitleOnly) }
                    _uiState.value = _uiState.value.copy(rows = rows.toList())
                }
                // 目录已完整读完：清理服务端已移除的缓存项，避免首页继续展示旧分组与影片信息。
                withContext(Dispatchers.IO) {
                    container.mediaStore.pruneDirectory(device, objectId, seenObjectIds)
                }
                _uiState.value = _uiState.value.copy(loading = false, rows = rows.toList())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _uiState.value = _uiState.value.copy(loading = false, rows = emptyList())
                val reason = e.message ?: app.getString(R.string.library_unknown_error)
                _events.tryEmit(LibraryEvent.Message(app.getString(R.string.library_read_failed, reason)))
            }
        }
    }

    private fun play(row: LibraryRow) {
        val device = deviceId ?: return
        viewModelScope.launch {
            val mediaId = withContext(Dispatchers.IO) {
                container.mediaStore.byObjectId(device, row.objectId)?.id
            }
            if (mediaId != null) {
                _events.tryEmit(LibraryEvent.OpenPlayer(mediaId))
            } else {
                _events.tryEmit(LibraryEvent.Message(app.getString(R.string.library_not_indexed)))
            }
        }
    }

    /** 文件夹与视频都展示；音频/图片等非视频条目跳过。 */
    private fun isVisible(entry: DidlEntry): Boolean {
        if (entry.isContainer) return true
        val upnpClass = entry.upnpClass?.lowercase()
        if (upnpClass != null && upnpClass.contains("video")) return true
        if (upnpClass != null && (upnpClass.contains("audio") || upnpClass.contains("image"))) return false
        return entry.resources.any { it.isHttp }
    }

    private fun DidlEntry.toRow(rawTitleOnly: Boolean): LibraryRow {
        val best = if (isContainer) null else ResourceSelector.selectBest(resources)
        val subtitle = if (isContainer) {
            childCount?.let { app.getString(R.string.library_folder_count, it) }
                ?: app.getString(R.string.library_folder)
        } else {
            MediaFormat.metaLine(null, best?.durationMs, best?.resolution).ifBlank { null }
        }
        return LibraryRow(
            objectId = objectId,
            title = title,
            isContainer = isContainer,
            subtitle = subtitle,
            durationMs = best?.durationMs,
            rawTitleOnly = rawTitleOnly && !isContainer,
        )
    }

    private companion object {
        const val ROOT_OBJECT_ID = "0"
    }
}
