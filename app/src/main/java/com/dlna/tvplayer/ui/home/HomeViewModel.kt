package com.dlna.tvplayer.ui.home

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dlna.tvplayer.AppContainer
import com.dlna.tvplayer.R
import com.dlna.tvplayer.TvPlayerApp
import com.dlna.tvplayer.cover.CoverOutcome
import com.dlna.tvplayer.cover.CoverTarget
import com.dlna.tvplayer.cover.CoverTargets
import com.dlna.tvplayer.data.ContinueItem
import com.dlna.tvplayer.data.StoredMedia
import com.dlna.tvplayer.dlna.DeviceRepository
import com.dlna.tvplayer.dlna.DlnaDevice
import com.dlna.tvplayer.library.MediaScanner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

data class ScanProgress(
    val deviceName: String,
    val indexed: Int,
    val running: Boolean,
)

/** 已保存封面的卡片引用：稳定 mediaKey + 本地文件版本（0 表示暂无有效封面，显示占位）。 */
data class MediaCoverRef(val mediaKey: String, val version: Int)

/** 首页局部补丁：封面/元数据版本变化时按索引刷新，避免为单条更新重建整张列表。 */
sealed interface HomeListPatch {
    val isEmpty: Boolean

    data class Covers(val updates: Map<Long, MediaCoverRef>) : HomeListPatch {
        override val isEmpty: Boolean get() = updates.isEmpty()
    }

    data class MetaVersions(val updates: Map<String, Int>) : HomeListPatch {
        override val isEmpty: Boolean get() = updates.isEmpty()
    }
}

data class HomeUiState(
    val discovery: DeviceRepository.DiscoveryState = DeviceRepository.DiscoveryState.IDLE,
    val devices: List<DlnaDevice> = emptyList(),
    val selectedDevice: DlnaDevice? = null,
    val scanning: ScanProgress? = null,
    val continueWatching: List<ContinueItem> = emptyList(),
    val allVideos: List<StoredMedia> = emptyList(),
    /** 目录标题映射，key 见 [com.dlna.tvplayer.data.directoryKey]。 */
    val directoryTitles: Map<String, String> = emptyMap(),
    /** 目录父级映射：key 为子目录、value 为父目录的 [com.dlna.tvplayer.data.directoryKey]。 */
    val directoryParents: Map<String, String> = emptyMap(),
    /** 元数据版本映射：key 为 [com.dlna.tvplayer.ui.home.CoverQuery] 的缓存键，仅对应影片需要刷新海报。 */
    val metaVersions: Map<String, Int> = emptyMap(),
    /** 卡片封面版本：mediaId → 本地已保存封面引用；后台封面完成时仅递增对应条目的版本令牌。 */
    val covers: Map<Long, MediaCoverRef> = emptyMap(),
    /** 正在手动「更新封面」的媒体 id，用于禁用重复点击。 */
    val coversUpdating: Set<Long> = emptySet(),
    /** 本次进程内已解锁成人分组；仅存内存，重启应用后恢复默认隐藏。 */
    val adultUnlocked: Boolean = false,
)

sealed class HomeEvent {
    data class Message(val text: String) : HomeEvent()
    data class OpenLibrary(val device: DlnaDevice) : HomeEvent()
}

class HomeViewModel(application: Application) : AndroidViewModel(application) {

    private val container: AppContainer = (application as TvPlayerApp).container

    private val _uiState = MutableStateFlow(HomeUiState())
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

    private val _events = MutableSharedFlow<HomeEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<HomeEvent> = _events.asSharedFlow()

    /** 局部刷新补丁流：合并节流后发出，界面按条目索引刷新，不触发整表重建。 */
    private val _patches = MutableSharedFlow<HomeListPatch>(extraBufferCapacity = 64)
    val patches: SharedFlow<HomeListPatch> = _patches.asSharedFlow()

    private var scanningUdn: String? = null
    private var lastScannedUdn: String? = null
    private var lastScannedControlUrl: String? = null
    private var lastScanFailedAt = 0L
    @Volatile
    private var lastScanProgressAt = 0L
    /** 扫描期间增量刷新首页的节流时间，避免每页都重建列表。 */
    @Volatile
    private var lastScanRefreshAt = 0L
    /** 本次进程内自动封面入队时间：避免扫描/刷新反复为排队中的条目重复查询与入队。 */
    private val autoEnqueuedAt = HashMap<String, Long>()
    private var backfillJob: Job? = null
    /** 本次进程内已尝试过补全的片名，避免每次刷新首页都重复请求同一部影片。 */
    private val backfillAttempted = mutableSetOf<String>()
    private var lastMetaRefreshAt = 0L
    private val pendingMetaKeys = mutableSetOf<String>()
    /** 当前列表条目的封面目标（主线程访问）；用于手动更新与可见卡片优先级提升。 */
    private val coverTargets = HashMap<Long, Pair<String, CoverTarget>>()
    /** 首页是否在前台；全屏播放时进度每 15 秒保存一次，后台无需跟着刷新列表。 */
    private var homeActive = false
    /** 最近一次列表刷新任务；新刷新会取消旧任务，避免较早读取的旧进度覆盖刚保存的进度。 */
    private var refreshJob: Job? = null
    private var refreshQueued = false
    /** mediaKey → 关联 mediaId 索引，后台封面完成时 O(1) 定位对应条目。 */
    private val coverIdsByKey = HashMap<String, MutableSet<Long>>()
    /** 待合并的封面版本更新：mediaKey → 最高版本；按窗口批量提交。 */
    private val pendingCoverUpdates = LinkedHashMap<String, Int>()
    private var coverBatchJob: Job? = null
    /** 可见项封面优先级提升节流：避免绑定/滚动时对同一影片重复入队。 */
    private val visibleCoverRequestedAt = HashMap<Long, Long>()

    init {
        viewModelScope.launch {
            container.deviceRepository.devices.collect { devices ->
                val selected = resolveSelected(devices)
                _uiState.value = _uiState.value.copy(
                    devices = devices,
                    selectedDevice = selected,
                )
                // 自动发现到设备后直接开始索引，无需用户手动输入地址。
                if (selected != null && scanningUdn == null && needsScan(selected)) {
                    launchScan(selected)
                }
            }
        }
        viewModelScope.launch {
            container.deviceRepository.state.collect { state ->
                _uiState.value = _uiState.value.copy(discovery = state)
            }
        }
        // 播放进度变化（退出全屏、小窗播放、移除记录）后刷新首页继续观看，确保最新播放排在最左侧。
        // 仅首页可见时刷新，避免全屏播放期间定时保存进度反复重建列表造成卡顿；回到前台时 onForeground 会兜底刷新。
        viewModelScope.launch {
            container.watchStore.changes.collect { if (homeActive) refreshLibrary() }
        }
        // 后台封面完成后仅通过版本令牌通知对应卡片刷新，不重载列表、不改滚动位置。
        viewModelScope.launch {
            container.coverEngine.updates.collect { update ->
                queueCoverUpdate(update.mediaKey, update.version)
            }
        }
        refreshLibrary()
    }

    /** 首页启动：先展示缓存，再发起发现。 */
    fun startDiscovery() {
        container.deviceRepository.startScan()
    }

    fun rescan() {
        container.deviceRepository.startScan()
        val device = _uiState.value.selectedDevice ?: return
        if (scanningUdn == null) {
            lastScannedUdn = null
            lastScannedControlUrl = null
            lastScanFailedAt = 0
            launchScan(device, incremental = false)
        }
    }

    /**
     * 回到前台时刷新本地缓存并增量同步一次：
     * 进程存活期间设备若在后台被移除内容，仅依赖启动时的设备发现不会再次扫描，旧分组会一直残留。
     */
    fun onForeground() {
        homeActive = true
        refreshLibrary()
        val device = _uiState.value.selectedDevice ?: return
        if (scanningUdn == null) {
            launchScan(device, incremental = true)
        }
    }

    /** 首页退到后台（例如进入全屏播放）时停止监听进度变更。 */
    fun onBackground() {
        homeActive = false
    }

    /** 首页底部连按解锁成人分组（仅在当前进程内常显）。 */
    fun unlockAdult() {
        if (_uiState.value.adultUnlocked) return
        _uiState.value = _uiState.value.copy(adultUnlocked = true)
    }

    /** 进入媒体源浏览；未选中设备时提示。 */
    fun openLibrary() {
        val device = _uiState.value.selectedDevice
        if (device == null) {
            _events.tryEmit(
                HomeEvent.Message(getApplication<Application>().getString(R.string.home_no_device)),
            )
        } else {
            _events.tryEmit(HomeEvent.OpenLibrary(device))
        }
    }

    fun selectDevice(device: DlnaDevice) {
        _uiState.value = _uiState.value.copy(selectedDevice = device)
        launchScan(device, incremental = true)
    }

    /**
     * 后台补全元数据：首页数据就绪后汇总仍缺少封面与影视信息的视频并限量并发拉取，
     * 无需用户手动触发；已有完整元数据的视频保持不动，本次进程内已尝试过的片名不再重复请求。
     */
    private fun scheduleMetadataBackfill(videos: List<StoredMedia>) {
        if (backfillJob?.isActive == true) return
        backfillJob = viewModelScope.launch {
            // 片名解析与本地元数据判定都放在 IO，避免阻塞主线程。
            val missing = withContext(Dispatchers.IO) {
                val localCoverKeys = videos
                    .filter { !it.albumArtUrl.isNullOrBlank() }
                    .mapNotNull { CoverQuery.fromTitle(it.title, it.durationMs)?.cacheKey }
                    .toSet()
                videos
                    .mapNotNull { CoverQuery.fromTitle(it.title, it.durationMs) }
                    .distinctBy { it.cacheKey }
                    .filter { backfillAttempted.add(it.cacheKey) }
                    .map { it to (it.cacheKey in localCoverKeys) }
                    .filter { (request, hasLocalCover) ->
                        container.mediaMetadata.needsFetch(request, hasLocalCover)
                    }
            }
            if (missing.isEmpty()) return@launch
            val semaphore = Semaphore(METADATA_REFRESH_CONCURRENCY)
            coroutineScope {
                missing.forEach { (request, hasLocalCover) ->
                    launch {
                        val updated = semaphore.withPermit {
                            withContext(Dispatchers.IO) {
                                container.mediaMetadata.fetchIfMissing(request, hasLocalCover)
                            }
                        }
                        if (updated) requestMetaRefresh(request.cacheKey)
                    }
                }
            }
            flushMetaRefresh()
        }
    }

    /** 后台补全进度合并：最多每 [META_REFRESH_THROTTLE_MS] 刷新一批影片的海报版本，末尾再补一次。 */
    private fun requestMetaRefresh(cacheKey: String) {
        pendingMetaKeys += cacheKey
        if (System.currentTimeMillis() - lastMetaRefreshAt < META_REFRESH_THROTTLE_MS) return
        flushMetaRefresh()
    }

    private fun flushMetaRefresh() {
        if (pendingMetaKeys.isEmpty()) return
        val keys = pendingMetaKeys.toList()
        pendingMetaKeys.clear()
        lastMetaRefreshAt = System.currentTimeMillis()
        val current = _uiState.value.metaVersions
        val updates = keys.associateWith { (current[it] ?: 0) + 1 }
        _uiState.value = _uiState.value.copy(metaVersions = current + updates)
        _patches.tryEmit(HomeListPatch.MetaVersions(updates))
    }

    /** 选项菜单“更新当前视频元数据”：清除该影片的缓存并重新获取封面与影视信息。 */
    fun refreshMetadata(media: StoredMedia) {
        val request = CoverQuery.fromTitle(media.title, media.durationMs) ?: return
        viewModelScope.launch {
            _events.tryEmit(
                HomeEvent.Message(
                    getApplication<Application>().getString(R.string.home_update_meta_current_started),
                ),
            )
            withContext(Dispatchers.IO) { container.mediaMetadata.refresh(request) }
            pendingMetaKeys += request.cacheKey
            flushMetaRefresh()
        }
    }

    /** 选项菜单“移除该条播放记录”：删除该影片的观看进度，由观看记录变更通知触发刷新首页继续观看。 */
    fun removeWatchRecord(mediaId: Long) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { container.watchStore.remove(mediaId) }
        }
    }

    /**
     * 选项菜单/长按菜单「更新封面」：跳过缓存命中判断强制刷新，保留旧图直到新图提交成功。
     * 更新中禁用重复点击；成功后仅刷新当前卡片，失败/重复时按是否有旧图提示。
     */
    fun refreshCover(media: StoredMedia) {
        val app = getApplication<Application>()
        if (media.id in _uiState.value.coversUpdating) return
        _uiState.update { it.copy(coversUpdating = it.coversUpdating + media.id) }
        _events.tryEmit(HomeEvent.Message(app.getString(R.string.cover_update_started)))
        viewModelScope.launch {
            try {
                val resolved = coverTargets[media.id]
                    ?: withContext(Dispatchers.IO) { resolveCoverTarget(media) }
                if (resolved == null) {
                    val hasOld = (_uiState.value.covers[media.id]?.version ?: 0) > 0
                    _events.tryEmit(
                        HomeEvent.Message(
                            app.getString(
                                if (hasOld) R.string.cover_update_failed_keep else R.string.cover_unavailable,
                            ),
                        ),
                    )
                    return@launch
                }
                val (key, target) = resolved
                coverTargets[media.id] = resolved
                when (val outcome = container.coverEngine.updateCover(target)) {
                    is CoverOutcome.Success -> {
                        applyCoverForMedia(media.id, key, outcome.record.version)
                        _events.tryEmit(HomeEvent.Message(app.getString(R.string.cover_updated)))
                    }

                    is CoverOutcome.NoDifferentFrame -> _events.tryEmit(
                        HomeEvent.Message(app.getString(R.string.cover_no_different)),
                    )

                    is CoverOutcome.Failure -> {
                        val hasOld = outcome.hadPrevious ||
                            (_uiState.value.covers[media.id]?.version ?: 0) > 0
                        _events.tryEmit(
                            HomeEvent.Message(
                                app.getString(
                                    if (hasOld) R.string.cover_update_failed_keep else R.string.cover_unavailable,
                                ),
                            ),
                        )
                    }
                }
            } finally {
                _uiState.update { it.copy(coversUpdating = it.coversUpdating - media.id) }
            }
        }
    }

    /** 可见卡片优先：滚动到该视频时提升其自动封面任务的优先级（已保存则跳过）。 */
    fun onCoverVisible(mediaId: Long) {
        val ref = _uiState.value.covers[mediaId] ?: return
        if (ref.version > 0) return
        val target = coverTargets[mediaId]?.second ?: return
        val now = System.currentTimeMillis()
        val last = visibleCoverRequestedAt[mediaId] ?: 0L
        if (now - last < COVER_VISIBLE_THROTTLE_MS) return
        if (visibleCoverRequestedAt.size > MAX_VISIBLE_THROTTLE_ENTRIES) visibleCoverRequestedAt.clear()
        visibleCoverRequestedAt[mediaId] = now
        container.coverEngine.enqueueAuto(target, PRIORITY_VISIBLE)
    }

    /** 后台封面完成：合并到批次窗口内提交，同一 mediaKey 只保留最高版本。 */
    private fun queueCoverUpdate(mediaKey: String, version: Int) {
        val previous = pendingCoverUpdates[mediaKey]
        if (previous == null || version > previous) pendingCoverUpdates[mediaKey] = version
        if (coverBatchJob?.isActive == true) return
        coverBatchJob = viewModelScope.launch {
            delay(COVER_PATCH_BATCH_MS)
            flushCoverUpdates()
        }
    }

    /** 批量应用封面版本更新：更新状态快照并发出局部补丁（只在最后发一次，避免逐条重建）。 */
    private fun flushCoverUpdates() {
        if (pendingCoverUpdates.isEmpty()) return
        val pending = LinkedHashMap(pendingCoverUpdates)
        pendingCoverUpdates.clear()
        val current = _uiState.value
        val newCovers = HashMap(current.covers)
        val updates = HashMap<Long, MediaCoverRef>()
        pending.forEach { (mediaKey, version) ->
            val ids = coverIdsByKey[mediaKey] ?: return@forEach
            ids.forEach { id ->
                val existing = newCovers[id] ?: return@forEach
                if (existing.mediaKey != mediaKey || existing.version >= version) return@forEach
                val ref = existing.copy(version = version)
                newCovers[id] = ref
                updates[id] = ref
            }
        }
        if (updates.isEmpty()) return
        _uiState.value = current.copy(covers = newCovers)
        _patches.tryEmit(HomeListPatch.Covers(updates))
    }

    private fun applyCoverForMedia(mediaId: Long, mediaKey: String, version: Int) {
        val current = _uiState.value
        val newCovers = HashMap(current.covers)
        val updates = HashMap<Long, MediaCoverRef>()
        fun apply(id: Long) {
            val existing = newCovers[id]
            if (existing != null && existing.mediaKey == mediaKey && existing.version >= version) return
            val ref = MediaCoverRef(mediaKey, version)
            newCovers[id] = ref
            updates[id] = ref
        }
        apply(mediaId)
        coverIdsByKey[mediaKey]?.forEach { apply(it) }
        if (updates.isEmpty()) return
        _uiState.value = current.copy(covers = newCovers)
        rebuildCoverIndex(newCovers)
        _patches.tryEmit(HomeListPatch.Covers(updates))
    }

    private fun rebuildCoverIndex(covers: Map<Long, MediaCoverRef>) {
        coverIdsByKey.clear()
        covers.forEach { (id, ref) ->
            coverIdsByKey.getOrPut(ref.mediaKey) { HashSet() } += id
        }
    }

    private fun resolveCoverTarget(media: StoredMedia): Pair<String, CoverTarget>? {
        val device = container.deviceStore.all().firstOrNull { it.id == media.deviceId } ?: return null
        val titles = container.mediaStore.directoryTitles(media.deviceId)
        val parents = container.mediaStore.directoryParents(media.deviceId)
        return CoverTargets.resolve(
            coverStore = container.coverStore,
            media = media,
            deviceUdn = device.udn,
            directoryTitles = titles,
            directoryParents = parents,
            controlUrl = device.controlUrl,
        )
    }

    fun addManualDevice(input: String) {
        viewModelScope.launch {
            when (val result = container.deviceRepository.addManual(input)) {
                is DeviceRepository.ManualResult.Success -> {
                    selectDevice(result.device)
                    _events.tryEmit(HomeEvent.Message("已添加 ${result.device.friendlyName}"))
                }
                is DeviceRepository.ManualResult.Invalid -> _events.tryEmit(HomeEvent.Message(result.message))
                is DeviceRepository.ManualResult.Failed -> _events.tryEmit(HomeEvent.Message(result.message))
            }
        }
    }

    private fun launchScan(device: DlnaDevice, incremental: Boolean = true) {
        val store = container.deviceStore
        scanningUdn = device.udn
        viewModelScope.launch {
            val deviceId = withContext(Dispatchers.IO) { store.findByUdn(device.udn)?.id }
            if (deviceId == null) {
                scanningUdn = null
                return@launch
            }
            val generation = System.currentTimeMillis()
            lastScanProgressAt = 0L
            lastScanRefreshAt = 0L
            _uiState.value = _uiState.value.copy(
                scanning = ScanProgress(device.friendlyName, 0, running = true),
            )
            val tScan = android.os.SystemClock.elapsedRealtime()
            android.util.Log.i("StartupPerf", "scan start")
            var outcome = scanOnce(deviceId, device, generation, incremental)
            android.util.Log.i("StartupPerf", "scan done ${android.os.SystemClock.elapsedRealtime() - tScan}ms indexed=${outcome.indexed} changed=${outcome.changed} success=${outcome.success}")
            var attempt = 1
            // 打开应用时网络或服务端可能尚未就绪，一条都读不到时稍等重试，避免扫描刚开始就中断。
            while (!outcome.success && outcome.indexed == 0 && attempt < MAX_SCAN_ATTEMPTS) {
                delay(SCAN_RETRY_DELAY_MS)
                outcome = scanOnce(deviceId, device, generation, incremental)
                attempt++
            }
            scanningUdn = null
            lastScannedUdn = device.udn
            lastScannedControlUrl = device.controlUrl
            lastScanFailedAt = if (outcome.success) 0L else System.currentTimeMillis()
            _uiState.value = _uiState.value.copy(
                scanning = ScanProgress(device.friendlyName, outcome.indexed, running = false),
            )
            if (outcome.changed || !outcome.success) refreshLibrary()
            if (!outcome.success) {
                _events.tryEmit(HomeEvent.Message("索引中断，失败目录已保留原有内容：${outcome.error?.message ?: "未知错误"}"))
            }
        }
    }

    private suspend fun scanOnce(
        deviceId: Long,
        device: DlnaDevice,
        generation: Long,
        incremental: Boolean,
    ): MediaScanner.ScanOutcome = container.scanner.scanDevice(
        deviceId = deviceId,
        controlUrl = device.controlUrl,
        generation = generation,
        incremental = incremental,
    ) { indexed ->
        // 每页都会回调，节流后避免扫描期间高频刷新界面造成卡顿。
        val now = System.currentTimeMillis()
        if (now - lastScanProgressAt >= SCAN_PROGRESS_THROTTLE_MS) {
            lastScanProgressAt = now
            _uiState.update { state ->
                state.copy(scanning = ScanProgress(device.friendlyName, indexed, running = true))
            }
        }
        // 扫描已写入的目录定期增量展示，首次无缓存或缓存未命中时无需等整库扫描完成才出内容。
        if (now - lastScanRefreshAt >= SCAN_REFRESH_THROTTLE_MS) {
            lastScanRefreshAt = now
            android.util.Log.i("StartupPerf", "scan indexed refresh indexed=$indexed")
            viewModelScope.launch { refreshLibrary() }
        }
    }

    /** 设备地址变化（如 DHCP 换了 IP）或扫描失败后设备被重新确认时重新索引。 */
    private fun needsScan(device: DlnaDevice): Boolean =
        lastScannedUdn != device.udn ||
            lastScannedControlUrl != device.controlUrl ||
            (lastScanFailedAt > 0 && device.lastSeenAt > lastScanFailedAt)

    private fun refreshLibrary() {
        android.util.Log.i("StartupPerf", "refreshLibrary called sel=${_uiState.value.selectedDevice?.udn}")
        // 运行中再次触发只标记待刷新：IO 里的 Kotlin 循环/SQLite 查询无法被立即取消，
        // 并发跑多份快照只会争抢 CPU；改为串行执行并在结束后补跑一次最新状态。
        if (refreshJob?.isActive == true) {
            refreshQueued = true
            return
        }
        refreshJob = viewModelScope.launch {
            try {
                do {
                    refreshQueued = false
                    val selectedUdn = _uiState.value.selectedDevice?.udn
                    val perfStart = android.os.SystemClock.elapsedRealtime()
                    android.util.Log.i("StartupPerf", "refresh scheduled $perfStart sel=$selectedUdn")
                    val snapshot = withContext(Dispatchers.IO) { buildLibrarySnapshot(selectedUdn) }
                    if (snapshot.selectedUdn != _uiState.value.selectedDevice?.udn) {
                        refreshQueued = true
                        continue
                    }
                    applyLibrarySnapshot(snapshot, perfStart)
                } while (refreshQueued)
            } finally {
                refreshJob = null
            }
        }
    }

    private fun applyLibrarySnapshot(snapshot: LibrarySnapshot, perfStart: Long) {
            android.util.Log.i("StartupPerf", "snapshot done ${android.os.SystemClock.elapsedRealtime() - perfStart}ms all=${snapshot.allVideos.size} displayed=${snapshot.displayedVideos.size}")
            val current = _uiState.value
            // 后台刚提交的新版本可能比快照更新，合并时保留较高版本，避免旧快照覆盖版本令牌。
            val mergedCovers = snapshot.covers.mapValues { (id, ref) ->
                val existing = current.covers[id]
                if (existing != null && existing.mediaKey == ref.mediaKey && existing.version > ref.version) {
                    existing
                } else {
                    ref
                }
            }
            // 回到前台等场景会重复刷新缓存；内容未变化时不替换列表对象，避免整页无谓重建。
            val changedCovers = HashMap<Long, MediaCoverRef>()
            mergedCovers.forEach { (id, ref) ->
                if (current.covers[id] != ref) changedCovers[id] = ref
            }
            if (current.continueWatching != snapshot.continueWatching ||
                current.allVideos != snapshot.allVideos ||
                current.directoryTitles != snapshot.directoryTitles ||
                current.directoryParents != snapshot.directoryParents ||
                changedCovers.isNotEmpty()
            ) {
                _uiState.value = current.copy(
                    continueWatching = snapshot.continueWatching,
                    allVideos = snapshot.allVideos,
                    directoryTitles = snapshot.directoryTitles,
                    directoryParents = snapshot.directoryParents,
                    covers = mergedCovers,
                )
                // 移除已不存在的条目后重建索引，界面只刷新发生变化的卡片。
                rebuildCoverIndex(mergedCovers)
                if (changedCovers.isNotEmpty()) {
                    _patches.tryEmit(HomeListPatch.Covers(changedCovers))
                }
                android.util.Log.i("StartupPerf", "state emitted ${android.os.SystemClock.elapsedRealtime() - perfStart}ms")
            }
            coverTargets.clear()
            coverTargets.putAll(snapshot.targets)
            val savedKeys = mergedCovers.values
                .filter { it.version > 0 }
                .mapTo(HashSet()) { it.mediaKey }
            // 启动时只为继续观看与首屏高优先级条目入队，其余由滚动可见时按可见优先级触达，避免上千协程争抢 IO。
            val now = System.currentTimeMillis()
            var enqueued = 0
            for ((target, priority) in snapshot.autoQueue) {
                if (enqueued >= MAX_AUTO_QUEUE_PER_REFRESH) break
                val key = target.mediaKey
                if (key in savedKeys) continue
                val last = autoEnqueuedAt[key]
                if (last != null && now - last < COVER_AUTO_REENQUEUE_MS) continue
                if (autoEnqueuedAt.size > MAX_AUTO_ENQUEUE_TRACKED) autoEnqueuedAt.clear()
                autoEnqueuedAt[key] = now
                enqueued++
                container.coverEngine.enqueueAuto(target, priority)
            }
            android.util.Log.i("StartupPerf", "enqueue done ${android.os.SystemClock.elapsedRealtime() - perfStart}ms enqueued=$enqueued autoQueue=${snapshot.autoQueue.size}")
            scheduleMetadataBackfill(snapshot.displayedVideos)
    }

    /** 在 IO 线程构建列表快照：解析每个视频的封面 mediaKey/版本，并收集需自动获取的缺失封面。 */
    private fun buildLibrarySnapshot(selectedUdn: String?): LibrarySnapshot {
        val tq0 = android.os.SystemClock.elapsedRealtime()
        val devices = container.deviceStore.all()
        val devicesById = devices.associateBy { it.id }
        val selectedDeviceId = selectedUdn?.let { udn -> devices.firstOrNull { it.udn == udn }?.id }
        val tq1 = android.os.SystemClock.elapsedRealtime()
        val continueItems = container.mediaStore.continueWatching()
        val tq2 = android.os.SystemClock.elapsedRealtime()
        val all = container.mediaStore.recentVideos(selectedDeviceId)
        val tq3 = android.os.SystemClock.elapsedRealtime()
        val titles = container.mediaStore.directoryTitles(selectedDeviceId)
        val tq4 = android.os.SystemClock.elapsedRealtime()
        val parents = container.mediaStore.directoryParents(selectedDeviceId)
        val tq5 = android.os.SystemClock.elapsedRealtime()
        android.util.Log.i("StartupPerf", "queries devices=${tq1 - tq0} continue=${tq2 - tq1} videos=${tq3 - tq2} titles=${tq4 - tq3} parents=${tq5 - tq4}")
        val dirCache = HashMap<Long, Pair<Map<String, String>, Map<String, String>>>()
        if (selectedDeviceId != null) dirCache[selectedDeviceId] = titles to parents
        fun dirsFor(deviceId: Long): Pair<Map<String, String>, Map<String, String>> =
            dirCache.getOrPut(deviceId) {
                container.mediaStore.directoryTitles(deviceId) to
                    container.mediaStore.directoryParents(deviceId)
            }

        // 只对首页实际展示的影片解析封面与队列，聚合目录副本/非视频条目不参与。
        val tFilter = android.os.SystemClock.elapsedRealtime()
        val displayed = HomeListBuilder.homeVideos(all, titles, parents)
        android.util.Log.i("StartupPerf", "filter ${android.os.SystemClock.elapsedRealtime() - tFilter}ms")
        // 一次性批量读取封面索引与失败记录，后续解析全部走内存，消除逐条 SQLite 查询的 N+1。
        val tCover = android.os.SystemClock.elapsedRealtime()
        val coverSnapshot = container.coverStore.snapshot()
        android.util.Log.i("StartupPerf", "cover snapshot ${android.os.SystemClock.elapsedRealtime() - tCover}ms")
        val targets = HashMap<Long, Pair<String, CoverTarget>>()
        val covers = HashMap<Long, MediaCoverRef>()
        val autoQueue = ArrayList<Pair<CoverTarget, Long>>()
        val seen = HashSet<Long>()
        fun consider(media: StoredMedia, priority: Long, autoEligible: Boolean = true) {
            if (!seen.add(media.id)) return
            val device = devicesById[media.deviceId] ?: return
            val (deviceTitles, deviceParents) = dirsFor(media.deviceId)
            val identity = CoverTargets.identityOf(media, device.udn, deviceTitles, deviceParents) ?: return
            val mediaKey = coverSnapshot.resolveMediaKey(identity)
            val target = CoverTargets.targetOf(media, identity, mediaKey, device.controlUrl)
            targets[media.id] = mediaKey to target
            val version = coverSnapshot.version(mediaKey)
            covers[media.id] = MediaCoverRef(mediaKey, version)
            if (autoEligible && version <= 0 && coverSnapshot.canAutoRetry(mediaKey)) {
                autoQueue += target to priority
            }
        }
        continueItems.forEachIndexed { index, item ->
            consider(item.media, PRIORITY_CONTINUE_BASE - index)
        }
        displayed.forEachIndexed { index, media ->
            // 只有继续观看与首屏前若干海报参与自动入队，其余由卡片可见时按可见优先级触达。
            consider(
                media = media,
                priority = PRIORITY_LIST_BASE - index,
                autoEligible = index < MAX_AUTO_QUEUE_PER_REFRESH,
            )
        }
        return LibrarySnapshot(
            selectedUdn = selectedUdn,
            continueWatching = continueItems,
            allVideos = all,
            displayedVideos = displayed,
            directoryTitles = titles,
            directoryParents = parents,
            covers = covers,
            targets = targets,
            autoQueue = autoQueue,
        )
    }

    private fun resolveSelected(devices: List<DlnaDevice>): DlnaDevice? {
        val current = _uiState.value.selectedDevice
        if (current != null && devices.any { it.udn == current.udn }) return current
        return devices.firstOrNull()
    }

    private data class LibrarySnapshot(
        val selectedUdn: String?,
        val continueWatching: List<ContinueItem>,
        val allVideos: List<StoredMedia>,
        val displayedVideos: List<StoredMedia>,
        val directoryTitles: Map<String, String>,
        val directoryParents: Map<String, String>,
        val covers: Map<Long, MediaCoverRef>,
        val targets: Map<Long, Pair<String, CoverTarget>>,
        val autoQueue: List<Pair<CoverTarget, Long>>,
    )

    private companion object {
        const val METADATA_REFRESH_CONCURRENCY = 2
        const val META_REFRESH_THROTTLE_MS = 2_000L
        const val MAX_SCAN_ATTEMPTS = 3
        const val SCAN_RETRY_DELAY_MS = 3_000L
        const val SCAN_PROGRESS_THROTTLE_MS = 500L
        /** 扫描期间增量刷新首页的节流间隔。 */
        const val SCAN_REFRESH_THROTTLE_MS = 1_500L
        /** 单次刷新最多自动入队的封面数；其余由卡片可见时按可见优先级触达。 */
        const val MAX_AUTO_QUEUE_PER_REFRESH = 36
        /** 同一 mediaKey 的自动入队最小间隔，避免扫描刷新期间重复查询排队中的条目。 */
        const val COVER_AUTO_REENQUEUE_MS = 60_000L
        const val MAX_AUTO_ENQUEUE_TRACKED = 2048
        const val PRIORITY_VISIBLE = 1_000_000L
        const val PRIORITY_CONTINUE_BASE = 200_000L
        const val PRIORITY_LIST_BASE = 100_000L
        const val COVER_PATCH_BATCH_MS = 200L
        const val COVER_VISIBLE_THROTTLE_MS = 3_000L
        const val MAX_VISIBLE_THROTTLE_ENTRIES = 2048
    }
}
