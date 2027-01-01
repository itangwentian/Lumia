package com.dlna.tvplayer.ui.home

import com.dlna.tvplayer.data.AdultDirectory
import com.dlna.tvplayer.data.ContinueItem
import com.dlna.tvplayer.data.FileNameOrder
import com.dlna.tvplayer.data.MediaStore
import com.dlna.tvplayer.data.PlaylistDirectoryPolicy
import com.dlna.tvplayer.data.StoredMedia
import com.dlna.tvplayer.data.WatchStore
import com.dlna.tvplayer.data.directoryKey

sealed interface HomeListItem {
    val key: String

    data class Header(
        override val key: String,
        val title: String,
        /** 是否为成人隐藏分组；用于解锁后定位滚动位置。 */
        val hidden: Boolean = false,
    ) : HomeListItem

    data class Poster(
        val media: StoredMedia,
        val refreshToken: Int = 0,
        val cover: MediaCoverRef? = null,
        /** 片名解析结果（片名/年份/别名），装配时计算一次，绑定与局部刷新复用，避免每次绑定重复解析。 */
        val request: CoverRequest? = null,
    ) : HomeListItem {
        override val key: String get() = "poster-${media.id}"
    }

    data class ContinueRow(
        val items: List<ContinueItem>,
        val covers: Map<Long, MediaCoverRef> = emptyMap(),
    ) : HomeListItem {
        override val key: String get() = "continue-row"
    }

    data class Message(override val key: String, val title: String, val detail: String? = null) : HomeListItem
}

/** 首页影片分组：一个目录一组，目录即分组依据。 */
data class DirectoryGroup(
    val key: String,
    val title: String,
    val videos: List<StoredMedia>,
    /** 成人向隐藏分组：默认不展示，固定在列表最下方，解锁后只在本次进程内常显。 */
    val hidden: Boolean = false,
)

/**
 * 首页列表装配：整行 header + 6 列海报 + 继续观看横排。
 * 继续观看之后整体按影片所在目录分组，每组以目录名为标题；不使用“最近加入/全部影片”分区。
 * 纯函数，便于单元测试；空数据时给出说明性一行而不是空白页。
 */
object HomeListBuilder {

    const val COLUMNS = 6
    const val GROUP_KEY_PREFIX = "header-dir-"
    private const val ROOT_PARENT_ID = "0"
    private const val ROOT_DIRECTORY_TITLE = "根目录"
    private const val UNKNOWN_DIRECTORY_TITLE = "未分类"
    /** 分组影片数不超过该值即视为小分组，需要向上合并。 */
    private const val SMALL_GROUP_MAX_VIDEOS = 4

    /** 目录名命中即视为文件夹浏览入口容器（忽略大小写与首尾空白），不作为分组标题的一级。 */
    private val BROWSE_FOLDERS_ENTRY_TITLES = setOf("browse folders", "browse folder")

    fun isHiddenDirectoryTitle(title: String?): Boolean = AdultDirectory.isAdultTitle(title)

    /** 当前是否存在被锁定的隐藏分组，用于决定列表底部是否响应连按解锁。 */
    data class BuiltList(
        val items: List<HomeListItem>,
        val hasLockedHiddenGroup: Boolean,
    )

    fun hasLockedHiddenGroup(state: HomeUiState): Boolean =
        !state.adultUnlocked && directoryGroups(state).any { it.hidden }

    fun build(state: HomeUiState): List<HomeListItem> = buildDetailed(state).items

    /** 列表装配与隐藏分组判定共用一次目录分组结果，避免在主线程重复计算整库分组。 */
    fun buildDetailed(state: HomeUiState): BuiltList {
        val items = mutableListOf<HomeListItem>()
        val groups = directoryGroups(state)

        // 成人隐藏目录下的影片无论是否解锁都不进入继续观看横排。
        // 同一文件可能同时存在于聚合索引目录（如 All Video）与 ADULT 目录，观看记录的代表行可能落在
        // 聚合目录上导致单看该行判不出隐藏，因此按资源地址关联首页展示的其他副本一并判定。
        val hiddenResourceUrls = state.allVideos
            .filter { isInHiddenDirectory(state, it) }
            .mapNotNullTo(HashSet()) { it.resourceUrl?.takeIf(String::isNotBlank) }
        val continueItems = state.continueWatching.filterNot { item ->
            isInHiddenDirectory(state, item.media) ||
                item.media.resourceUrl?.takeIf(String::isNotBlank)?.let { it in hiddenResourceUrls } == true
        }
        if (continueItems.isNotEmpty()) {
            items += HomeListItem.Header("header-continue", "继续观看")
            val latestFirst = dedupeContinue(continueItems)
                .sortedByDescending { it.watch.updatedAt }
                .take(WatchStore.MAX_RECENT)
            val continueCovers = latestFirst
                .mapNotNull { item -> state.covers[item.media.id]?.let { item.media.id to it } }
                .toMap()
            items += HomeListItem.ContinueRow(latestFirst, continueCovers)
        }

        groups
            .filter { state.adultUnlocked || !it.hidden }
            .forEach { group ->
                items += HomeListItem.Header(group.key, group.title, hidden = group.hidden)
                items += group.videos.map {
                    // 在后台装配阶段生成索引键，首个补丁不再在主线程遍历解析全库。
                    val request = CoverQuery.fromTitle(it.title, it.durationMs, group.hidden)
                    HomeListItem.Poster(
                        media = it,
                        refreshToken = metaVersion(state, request),
                        cover = state.covers[it.id],
                        request = request,
                    )
                }
            }

        if (items.isEmpty()) {
            items += emptyState(state)
        }
        return BuiltList(
            items = items,
            hasLockedHiddenGroup = !state.adultUnlocked && groups.any { it.hidden },
        )
    }

    /** 该影片元数据是否更新过：只让对应海报重新加载，避免整页刷新闪烁。 */
    private fun metaVersion(state: HomeUiState, request: CoverRequest?): Int {
        val key = request?.cacheKey ?: return 0
        return state.metaVersions[key] ?: 0
    }

    /** 同一影片在重复目录树中可能对应多条媒体与观看记录，按资源地址归并，仅保留最近播放的一条。 */
    private fun dedupeContinue(items: List<ContinueItem>): List<ContinueItem> {
        val chosen = LinkedHashMap<String, ContinueItem>()
        items.forEach { item ->
            val key = item.media.resourceUrl?.takeIf { it.isNotBlank() } ?: "id:${item.media.id}"
            val existing = chosen[key]
            if (existing == null || item.watch.updatedAt > existing.watch.updatedAt) {
                chosen[key] = item
            }
        }
        return chosen.values.toList()
    }

    /** 某个影片所属目录或其任一级上级目录命中隐藏分组名。 */
    fun isInHiddenDirectory(state: HomeUiState, media: StoredMedia): Boolean =
        isHiddenDirectoryKey(state.directoryTitles, state.directoryParents, directoryKey(media.deviceId, media.parentId))

    private fun isHiddenDirectoryKey(
        directoryTitles: Map<String, String>,
        directoryParents: Map<String, String>,
        key: String,
    ): Boolean {
        var current: String? = key
        val visited = mutableSetOf<String>()
        while (current != null && visited.add(current)) {
            if (isHiddenDirectoryTitle(directoryTitles[current])) return true
            current = directoryParents[current]?.takeIf { it != current }
        }
        return false
    }

    /**
     * 以每部影片直接所属的目录（DLNA 父容器）为分组依据，按完整目录结构分组；服务端聚合索引目录
     * （如 All Video）不参与分组，同一影片在重复目录树中的副本只保留一次。
     * 目录内视频不超过 [SMALL_GROUP_MAX_VIDEOS] 个时整体并入上一级目录；合并后仍不超过则继续向上一级合并，
     * 直到达到数量或没有上级目录，分组标题为从顶级目录到最终合并级目录的完整路径（用 " - " 拼接）；
     * 顶层目录与根目录不再向根容器合并。
     * 成人隐藏目录只在隐藏子树内向上合并，不并入普通目录分组。
     * 组顺序按影片原排序首次出现，组内按文件名自然升序（数字按数值比较）；每个视频只出现一次。
     */
    fun directoryGroups(state: HomeUiState): List<DirectoryGroup> {
        val videos = homeVideos(state.allVideos, state.directoryTitles, state.directoryParents)
        if (videos.isEmpty()) return emptyList()

        val parents = state.directoryParents
        val chains = mutableMapOf<String, List<String>>()
        fun chainOf(key: String): List<String> =
            chains.getOrPut(key) { directoryChain(parents, key) }

        val anchors = videos.map { media ->
            media to directoryKey(media.deviceId, media.parentId)
        }

        val counts = mutableMapOf<String, Int>()
        val candidates = mutableSetOf<String>()
        anchors.forEach { (_, directKey) ->
            counts[directKey] = (counts[directKey] ?: 0) + 1
            candidates += directKey
            candidates += chainOf(directKey)
        }

        // 由深到浅逐级判断：目录数量不足阈值时把自身及已并入的影片整体挂到上一级目录，
        // 上一级目录随后按合并后的总数继续判断，直到达到阈值或没有上级目录。
        val mergedTo = mutableMapOf<String, String>()
        val processed = mutableSetOf<String>()
        candidates
            .sortedWith(compareByDescending<String> { chainOf(it).size }.thenBy { it })
            .forEach { key ->
                processed += key
                val count = counts[key] ?: 0
                if (count == 0 || count > SMALL_GROUP_MAX_VIDEOS) return@forEach
                val parent = chainOf(key).getOrNull(1) ?: return@forEach
                // 成人隐藏目录不能并入普通目录，避免隐藏内容混入可见分组。
                if (isHiddenDirectoryKey(state.directoryTitles, state.directoryParents, key) &&
                    !isHiddenDirectoryKey(state.directoryTitles, state.directoryParents, parent)
                ) {
                    return@forEach
                }
                // 父链存在环时父目录可能已被处理，跳过合并避免形成归并环。
                if (parent in processed) return@forEach
                counts[parent] = (counts[parent] ?: 0) + count
                counts[key] = 0
                mergedTo[key] = parent
            }

        fun finalTarget(key: String): String {
            var current = key
            val visited = mutableSetOf<String>()
            while (visited.add(current)) {
                current = mergedTo[current] ?: return current
            }
            return current
        }

        val merged = LinkedHashMap<String, MutableList<StoredMedia>>()
        anchors.forEach { (media, directKey) ->
            val targetKey = finalTarget(directKey)
            merged.getOrPut(targetKey) { mutableListOf() }.add(media)
        }
        val groupOrder = HashMap<String, Int>(state.groupOrder.size)
        state.groupOrder.forEachIndexed { index, key ->
            if (key !in groupOrder) groupOrder[key] = index
        }
        return merged.map { (key, videos) ->
            DirectoryGroup(
                key = "$GROUP_KEY_PREFIX$key",
                title = directoryGroupTitle(state, key),
                videos = videos.sortedWith(FileNameOrder.comparatorOf { it.title }),
                hidden = isHiddenDirectoryKey(state.directoryTitles, state.directoryParents, key),
            )
        }.sortedWith(
            compareBy<DirectoryGroup> { groupOrder[it.key] ?: Int.MAX_VALUE }
                .thenBy { it.hidden }
        )
    }

    /**
     * 当前影片所在分组的可播放影片列表，分组规则与首页完全一致（含小分组向上合并与隐藏分组），
     * 组内按文件名自然升序。当前影片行可能来自聚合索引目录等未在首页展示的副本，
     * 此时按资源地址定位所属分组，并把组内对应的展示行替换回当前行；找不到所属分组时仅返回当前影片。
     */
    fun groupVideosOf(
        allVideos: List<StoredMedia>,
        directoryTitles: Map<String, String>,
        directoryParents: Map<String, String>,
        current: StoredMedia,
    ): List<StoredMedia> {
        val groups = directoryGroups(
            HomeUiState(
                allVideos = allVideos,
                directoryTitles = directoryTitles,
                directoryParents = directoryParents,
            ),
        )
        val resourceUrl = current.resourceUrl?.takeIf { it.isNotBlank() }
        val group = groups.firstOrNull { group ->
            group.videos.any { it.id == current.id || (resourceUrl != null && it.resourceUrl == resourceUrl) }
        } ?: return listOf(current)
        return group.videos.map { video ->
            if (video.id == current.id || (resourceUrl != null && video.resourceUrl == resourceUrl)) {
                current
            } else {
                video
            }
        }
    }

    /** 从媒体库读取当前影片所属分组的可播放影片列表。 */
    fun groupVideosOf(mediaStore: MediaStore, mediaId: Long): List<StoredMedia> {
        val media = mediaStore.byId(mediaId) ?: return emptyList()
        return groupVideosOf(mediaStore, media)
    }

    fun groupVideosOf(mediaStore: MediaStore, current: StoredMedia): List<StoredMedia> {
        val (titles, parents) = mediaStore.directoryMaps(current.deviceId)
        return groupVideosOf(
            allVideos = mediaStore.videos(current.deviceId),
            directoryTitles = titles,
            directoryParents = parents,
            current = current,
        )
    }

    /**
     * 返回目录从自身到最高非根目录的父链；根目录（`parentId` 为 `"0"`）本身不计入，
     * 其直接子目录为一级目录。父链缺失时以最高可达目录作为一级基准，并带环检测。
     */
    private fun directoryChain(parents: Map<String, String>, key: String): List<String> {
        val chain = mutableListOf<String>()
        var current: String? = key
        val visited = mutableSetOf<String>()
        while (current != null && visited.add(current)) {
            if (isRootDirectoryKey(current)) break
            chain += current
            val next = parents[current]?.takeIf { it != current } ?: break
            if (isRootDirectoryKey(next)) break
            current = next
        }
        return chain
    }

    private fun isRootDirectoryKey(key: String): Boolean =
        key.substringAfter(':') == ROOT_PARENT_ID

    /**
     * 首页实际展示的影片：只保留视频，忽略聚合索引目录里的副本；
     * 同一影片在多套目录树中重复出现时只保留一处，优先有目录标题且层级更浅的目录。
     * 供列表装配与启动快照共用，保证只对首页真正展示的影片解析封面与队列。
     */
    fun homeVideos(
        allVideos: List<StoredMedia>,
        directoryTitles: Map<String, String>,
        directoryParents: Map<String, String>,
    ): List<StoredMedia> = selectDisplayed(
        allVideos,
        directoryTitles,
        directoryParents,
        idOf = { it.id },
        deviceIdOf = { it.deviceId },
        parentIdOf = { it.parentId },
        resourceUrlOf = { it.resourceUrl },
        upnpClassOf = { it.upnpClass },
    )

    /** 与 [homeVideos] 相同的筛选规则，用于轻量候选行先行去重，再只加载最终展示影片的完整字段。 */
    fun displayedVideoCandidates(
        candidates: List<com.dlna.tvplayer.data.VideoCandidate>,
        directoryTitles: Map<String, String>,
        directoryParents: Map<String, String>,
    ): List<com.dlna.tvplayer.data.VideoCandidate> = selectDisplayed(
        candidates,
        directoryTitles,
        directoryParents,
        idOf = { it.id },
        deviceIdOf = { it.deviceId },
        parentIdOf = { it.parentId },
        resourceUrlOf = { it.resourceUrl },
        upnpClassOf = { it.upnpClass },
    )

    private fun <T> selectDisplayed(
        allVideos: List<T>,
        directoryTitles: Map<String, String>,
        directoryParents: Map<String, String>,
        idOf: (T) -> Long,
        deviceIdOf: (T) -> Long,
        parentIdOf: (T) -> String,
        resourceUrlOf: (T) -> String?,
        upnpClassOf: (T) -> String?,
    ): List<T> {
        val chosen = LinkedHashMap<String, T>()
        // 同一目录会在上千条媒体行中反复出现，目录是否虚拟、层级深度按目录 key 缓存。
        val virtualCache = HashMap<String, Boolean>()
        val depthCache = HashMap<String, Int>()
        fun isVirtual(key: String): Boolean =
            virtualCache.getOrPut(key) { isInVirtualDirectory(key, directoryTitles, directoryParents) }
        fun depth(key: String): Int =
            depthCache.getOrPut(key) { directoryDepth(directoryParents, key) }
        allVideos.forEach { media ->
            if (!isVideoMedia(upnpClassOf(media))) return@forEach
            val key = directoryKey(deviceIdOf(media), parentIdOf(media))
            if (isVirtual(key)) return@forEach
            val dedupeKey = resourceUrlOf(media)?.takeIf { it.isNotBlank() } ?: "id:${idOf(media)}"
            val existing = chosen[dedupeKey]
            if (existing == null) {
                chosen[dedupeKey] = media
            } else {
                val currentKey = directoryKey(deviceIdOf(existing), parentIdOf(existing))
                val candidateHasTitle = directoryTitles[key]?.isNotBlank() == true
                val currentHasTitle = directoryTitles[currentKey]?.isNotBlank() == true
                val better = when {
                    candidateHasTitle != currentHasTitle -> candidateHasTitle
                    else -> {
                        val candidateDepth = depth(key)
                        val currentDepth = depth(currentKey)
                        if (candidateDepth != currentDepth) candidateDepth < currentDepth else key < currentKey
                    }
                }
                if (better) chosen[dedupeKey] = media
            }
        }
        return chosen.values.toList()
    }

    private fun isVideoMedia(upnpClass: String?): Boolean {
        val normalized = upnpClass?.trim()?.lowercase() ?: return true
        return normalized.isEmpty() || normalized.contains("video")
    }

    private fun isInVirtualDirectory(
        key: String,
        directoryTitles: Map<String, String>,
        directoryParents: Map<String, String>,
    ): Boolean = PlaylistDirectoryPolicy.isVirtualDirectoryKey(key, directoryTitles, directoryParents)

    /** 目录优先级：有标题的目录优先，其次层级越浅越优先，最后按目录 key 保证结果稳定。 */
    private fun isBetterDirectory(
        directoryTitles: Map<String, String>,
        directoryParents: Map<String, String>,
        candidate: String,
        current: String,
    ): Boolean {
        val candidateHasTitle = directoryTitles[candidate]?.isNotBlank() == true
        val currentHasTitle = directoryTitles[current]?.isNotBlank() == true
        if (candidateHasTitle != currentHasTitle) return candidateHasTitle
        val candidateDepth = directoryDepth(directoryParents, candidate)
        val currentDepth = directoryDepth(directoryParents, current)
        if (candidateDepth != currentDepth) return candidateDepth < currentDepth
        return candidate < current
    }

    private fun directoryDepth(parents: Map<String, String>, key: String): Int {
        var current = key
        val visited = mutableSetOf(key)
        var depth = 0
        while (true) {
            val parent = parents[current]?.takeIf { it != current } ?: break
            if (!visited.add(parent)) break
            depth++
            current = parent
        }
        return depth
    }

    /** 分组标题：从顶级目录到最终分组目录的完整路径，用 " - " 拼接；根目录直接影片显示"根目录"。 */
    private fun directoryGroupTitle(state: HomeUiState, key: String): String {
        if (isRootDirectoryKey(key)) return ROOT_DIRECTORY_TITLE
        val chain = directoryChain(state.directoryParents, key).asReversed()
        if (chain.isEmpty()) return directoryTitle(state, key)
        val titles = chain.map { level ->
            state.directoryTitles[level]?.trim()?.takeIf { it.isNotEmpty() } ?: UNKNOWN_DIRECTORY_TITLE
        }
        // 服务端的“Browse Folders”只是进入真实文件夹的入口容器，不作为分组标题的一级。
        val visible = titles.dropWhile { isBrowseFoldersEntryTitle(it) }
        return (visible.ifEmpty { titles }).joinToString(" - ")
    }

    /** 目录名命中即视为文件夹浏览入口容器（忽略大小写与首尾空白）。 */
    private fun isBrowseFoldersEntryTitle(title: String): Boolean =
        title.trim().lowercase() in BROWSE_FOLDERS_ENTRY_TITLES

    private fun directoryTitle(state: HomeUiState, key: String): String {
        state.directoryTitles[key]?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        val parentId = key.substringAfter(':')
        return if (parentId == ROOT_PARENT_ID) ROOT_DIRECTORY_TITLE else UNKNOWN_DIRECTORY_TITLE
    }

    private fun emptyState(state: HomeUiState): HomeListItem = when {
        state.devices.isEmpty() && state.discovery == com.dlna.tvplayer.dlna.DeviceRepository.DiscoveryState.SEARCHING ->
            HomeListItem.Message("empty-searching", "正在查找局域网媒体库")

        state.devices.isEmpty() ->
            HomeListItem.Message(
                "empty-troubleshoot",
                "没有发现可用的媒体库",
                "请确认与 NAS 在同一网段、未开启访客网络或 AP 隔离，并确认 DLNA 服务已开启",
            )

        state.scanning?.running == true ->
            HomeListItem.Message(
                "empty-scanning",
                "正在索引 ${state.scanning.deviceName}",
                "已收录 ${state.scanning.indexed} 个条目",
            )

        else ->
            HomeListItem.Message(
                "empty-library",
                "该媒体库暂无视频",
                "可进入媒体源按原始文件夹浏览",
            )
    }
}
