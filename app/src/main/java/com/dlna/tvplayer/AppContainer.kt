package com.dlna.tvplayer

import android.content.Context
import android.util.Log
import com.dlna.tvplayer.cover.CoverEngine
import com.dlna.tvplayer.cover.CoverStore
import com.dlna.tvplayer.cover.SqliteCoverIndex
import com.dlna.tvplayer.data.CacheMissStore
import com.dlna.tvplayer.data.DeviceStore
import com.dlna.tvplayer.data.MediaDatabase
import com.dlna.tvplayer.data.MediaStore
import com.dlna.tvplayer.data.SqliteCacheMissStore
import com.dlna.tvplayer.data.SubtitleMediaKey
import com.dlna.tvplayer.data.SubtitleOffsetStore
import com.dlna.tvplayer.data.SubtitleStore
import com.dlna.tvplayer.data.WatchStore
import com.dlna.tvplayer.dlna.ContentDirectoryClient
import com.dlna.tvplayer.dlna.DeviceDiscovery
import com.dlna.tvplayer.dlna.DeviceRepository
import com.dlna.tvplayer.dlna.LanHttpClient
import com.dlna.tvplayer.dlna.NetworkMonitor
import com.dlna.tvplayer.dlna.SsdpDiscovery
import com.dlna.tvplayer.dlna.WifiMulticastLock
import com.dlna.tvplayer.library.MediaScanner
import com.dlna.tvplayer.metadata.CacheMaintenance
import com.dlna.tvplayer.metadata.CacheMissTracker
import com.dlna.tvplayer.metadata.MediaCache
import com.dlna.tvplayer.metadata.MediaMetadataRepository
import com.dlna.tvplayer.playback.AppPlaybackDependencies
import com.dlna.tvplayer.playback.PlaybackMode
import com.dlna.tvplayer.playback.PlaybackSession
import com.dlna.tvplayer.playback.format.MediaFormatProber
import com.dlna.tvplayer.settings.AppSettings
import com.dlna.tvplayer.settings.ColorOutputOverrideStore
import com.dlna.tvplayer.subtitle.SubtitleRepository
import com.dlna.tvplayer.ui.home.OnlineCoverFetcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** 手工依赖装配：单 Activity + 单 ViewModel，不引入 DI 框架。 */
class AppContainer(context: Context) {

    private val appContext = context.applicationContext

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val database = MediaDatabase(context)
    private val http = LanHttpClient()

    val deviceStore = DeviceStore(database.writableDatabase)
    val adultNames = com.dlna.tvplayer.metadata.AdultNameResolver()
    val mediaStore = MediaStore(database.writableDatabase, adultNames::display)
    val watchStore = WatchStore(database.writableDatabase)
    val subtitleStore = SubtitleStore(database.writableDatabase)
    val subtitleOffsetStore = SubtitleOffsetStore(database.writableDatabase)

    val settings = AppSettings(context)

    val colorOutputOverrides = ColorOutputOverrideStore(context)

    /** 本地持久化封面：filesDir/covers 下的确认文件 + SQLite 索引，独立于图片框架临时缓存。 */
    val coverStore = CoverStore(
        directory = java.io.File(appContext.filesDir, "covers"),
        index = SqliteCoverIndex(database.writableDatabase),
    )

    /** 封面自动获取/手动更新引擎：全局取帧并发 1，播放期间暂停取帧任务。 */
    val coverEngine: CoverEngine by lazy {
        CoverEngine(
            store = coverStore,
            metadataRepository = mediaMetadata,
            onlineFetcher = OnlineCoverFetcher(),
            scope = appScope,
            isPlaybackActive = { playback.state.value.mode != PlaybackMode.NONE },
            onTitleMatched = { titleKey -> cacheMissTracker.reset(titleKey) },
        )
    }

    /** 封面原图与影视元数据的本地磁盘缓存。 */
    val mediaCache = MediaCache(java.io.File(appContext.filesDir, "media_cache"))

    private val cacheMissStore: CacheMissStore = SqliteCacheMissStore(database.writableDatabase)

    /** 缓存回收：只清理连续未命中达到阈值且从未成功匹配的条目。 */
    val cacheMaintenance = CacheMaintenance(
        cache = mediaCache,
        misses = cacheMissStore,
        scope = appScope,
        purgeStaleCoverFailures = coverStore::purgeStaleFailures,
        logger = { message -> Log.i("CacheMaintenance", message) },
    )

    val cacheMissTracker = CacheMissTracker(
        store = cacheMissStore,
        onThresholdReached = { cacheMaintenance.request() },
    )

    init {
        cacheMaintenance.request()
    }

    /** 多来源影视元数据（豆瓣 + TMDB 基础资料，豆瓣/猫眼影评）缓存与抓取仓库。 */
    val mediaMetadata = MediaMetadataRepository(
        cache = mediaCache,
        scope = appScope,
        missTracker = cacheMissTracker,
    )

    /** 未配置 API Key 时返回 MissingKey 提示，不再回退离线调试字幕。 */
    val subtitleRepository: SubtitleRepository = SubtitleRepository(
        context = context,
        subtitleStore = subtitleStore,
        settings = settings,
        mediaKeyResolver = { mediaId ->
            SubtitleMediaKey.of(mediaId, mediaStore.byId(mediaId)?.resourceUrl)
        },
    )

    val contentDirectory = ContentDirectoryClient(http)
    val scanner = MediaScanner(contentDirectory, mediaStore, deviceStore)

    /** 起播前有界探测（仅 Range 206、字节预算、超时），复用局域网 HTTP 客户端。 */
    private val prober by lazy { MediaFormatProber.forLanHttp(http) }

    val networkMonitor = NetworkMonitor(context)

    private val ssdp = SsdpDiscovery(WifiMulticastLock(context))
    private val discovery = DeviceDiscovery(ssdp, http)

    val deviceRepository = DeviceRepository(
        discovery = discovery,
        deviceStore = deviceStore,
        scope = appScope,
    )

    /** 应用级唯一播放会话：持有引擎、播放状态、字幕上下文与全屏/小窗模式。 */
    val playback: PlaybackSession by lazy {
        PlaybackSession(
            dependencies = AppPlaybackDependencies(
                context = appContext,
                mediaStore = mediaStore,
                deviceStore = deviceStore,
                watchStore = watchStore,
                subtitleStore = subtitleStore,
                subtitleOffsetStore = subtitleOffsetStore,
                subtitleRepository = subtitleRepository,
                contentDirectory = contentDirectory,
                settings = settings,
                colorOverrides = colorOutputOverrides,
                prober = prober,
            ),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
        )
    }

    /** 网络变化时取消旧轮次并重新发现。 */
    fun startNetworkTracking() {
        appScope.launch {
            networkMonitor.changes().collect {
                deviceRepository.startScan()
            }
        }
    }
}
