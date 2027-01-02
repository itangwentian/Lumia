package com.dlna.tvplayer.ui.home

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.dlna.tvplayer.R
import com.dlna.tvplayer.data.ContinueItem
import com.dlna.tvplayer.data.StoredMedia
import com.dlna.tvplayer.ui.MediaTitleResolver
import com.dlna.tvplayer.ui.MediaTitleUi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 首页单列表：整行 header、海报格、继续观看横排与说明行。
 *
 * 类似游戏背包的对象复用：海报 ViewHolder 由 RecyclerView 回收池复用，绑定路径只做同步内存查询；
 * 封面/元数据更新不重建整张列表，而是按 mediaId/片名缓存键索引到具体位置做局部通知。
 * 列表结构变化时 DiffUtil 放到后台线程计算，避免海量内容下阻塞主线程。
 */
class HomeAdapter(
    private val posterLoader: PosterLoader,
    private val titleResolver: MediaTitleResolver,
    private val onMediaClick: (StoredMedia) -> Unit,
    private val onContinueClick: (ContinueItem) -> Unit,
    private val onPosterFocused: (View) -> Unit = {},
    private val onMediaLongPress: (StoredMedia) -> Unit = {},
    private val onContinueLongPress: (ContinueItem) -> Unit = {},
    private val onCoverVisible: (Long) -> Unit = {},
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var items: MutableList<HomeListItem> = ArrayList()

    /** 当前列表快照，供 spanSizeLookup / 焦点判断读取。 */
    val currentList: List<HomeListItem> get() = items

    private val posterPositionsById = HashMap<Long, MutableList<Int>>()
    private val posterPositionsByCacheKey = HashMap<String, MutableList<Int>>()
    private var continueRowIndex = -1
    private var continueHolder: ContinueHolder? = null

    private var diffJob: Job? = null
    private var diffing = false
    private var queuedSubmit: List<HomeListItem>? = null
    private val pendingCallbacks = ArrayList<() -> Unit>()
    private val pendingPatches = ArrayList<HomeListPatch>()

    override fun getItemCount(): Int = items.size

    override fun getItemViewType(position: Int): Int = when (items[position]) {
        is HomeListItem.Header -> TYPE_HEADER
        is HomeListItem.Poster -> TYPE_POSTER
        is HomeListItem.ContinueRow -> TYPE_CONTINUE
        is HomeListItem.Message -> TYPE_MESSAGE
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_HEADER -> HeaderHolder(inflater.inflate(R.layout.item_home_header, parent, false))
            TYPE_POSTER -> PosterHolder(
                inflater.inflate(R.layout.item_home_poster, parent, false),
                posterLoader,
                titleResolver,
                scope,
                onMediaClick,
                onMediaLongPress,
                onCoverVisible,
                onPosterFocused,
            )
            TYPE_CONTINUE -> ContinueHolder(
                inflater.inflate(R.layout.item_home_continue_row, parent, false),
                posterLoader,
                titleResolver,
                scope,
                onContinueClick,
                onContinueLongPress,
                onCoverVisible,
            ).also { continueHolder = it }
            else -> MessageHolder(inflater.inflate(R.layout.item_home_message, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val item = items.getOrNull(position)) {
            is HomeListItem.Header -> (holder as HeaderHolder).title.text = item.title
            is HomeListItem.Poster -> (holder as PosterHolder).bind(
                item.media,
                item.refreshToken,
                item.request?.adult == true,
                position,
                item.cover,
            )
            is HomeListItem.ContinueRow -> (holder as ContinueHolder).bind(item.items, item.covers)
            is HomeListItem.Message -> (holder as MessageHolder).bind(item)
            null -> Unit
        }
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        when (holder) {
            is PosterHolder -> holder.recycle()
            is ContinueHolder -> holder.recycle()
        }
    }

    /** 回收池容量调优：6 列海报快速滚动时避免频繁销毁/重建条目视图。 */
    fun configureRecycledViewPool(pool: RecyclerView.RecycledViewPool) {
        pool.setMaxRecycledViews(TYPE_POSTER, MAX_POSTER_POOL)
    }

    /** 返回首页时历史栏始终从最新记录（最左侧）开始显示。 */
    fun scrollContinueToStart() {
        continueHolder?.scrollToStart()
    }

    /**
     * 提交新结构列表：DiffUtil 在后台计算；计算期间收到的新提交与局部补丁会排队，
     * 在列表落地后按顺序应用，保证补丁不会丢失或作用到旧位置。
     */
    fun submitList(newItems: List<HomeListItem>, onApplied: (() -> Unit)? = null) {
        if (diffing) {
            queuedSubmit = newItems
            if (onApplied != null) pendingCallbacks += onApplied
            return
        }
        if (newItems === items) {
            onApplied?.invoke()
            return
        }
        if (items.isEmpty() || newItems.isEmpty()) {
            items = ArrayList(newItems)
            rebuildIndexes()
            notifyDataSetChanged()
            applyPendingPatchesLocked()
            onApplied?.invoke()
            return
        }
        startDiff(newItems, onApplied)
    }

    /** 局部补丁：封面版本/元数据版本变化时只通知对应位置重绑，不重建整表。 */
    fun applyPatch(patch: HomeListPatch) {
        if (patch.isEmpty) return
        if (diffing) {
            pendingPatches += patch
            return
        }
        applyPatchLocked(patch)
    }

    private fun startDiff(targetItems: List<HomeListItem>, onApplied: (() -> Unit)?) {
        val old = items
        val target = ArrayList(targetItems)
        diffing = true
        queuedSubmit = null
        if (onApplied != null) pendingCallbacks += onApplied
        diffJob?.cancel()
        diffJob = scope.launch {
            val diff = withContext(Dispatchers.Default) {
                DiffUtil.calculateDiff(ContentDiff(old, target), true)
            }
            items = target
            rebuildIndexes()
            diff.dispatchUpdatesTo(this@HomeAdapter)
            applyPendingPatchesLocked()
            diffing = false
            val queued = queuedSubmit
            queuedSubmit = null
            if (queued != null && queued !== items) {
                startDiff(queued, null)
                return@launch
            }
            val callbacks = pendingCallbacks.toList()
            pendingCallbacks.clear()
            callbacks.forEach { it() }
        }
    }

    private fun applyPendingPatchesLocked() {
        if (pendingPatches.isEmpty()) return
        val patches = pendingPatches.toList()
        pendingPatches.clear()
        patches.forEach { applyPatchLocked(it) }
    }

    private fun applyPatchLocked(patch: HomeListPatch) {
        when (patch) {
            is HomeListPatch.Covers -> applyCoverPatch(patch.updates)
            is HomeListPatch.MetaVersions -> applyMetaPatch(patch.updates)
        }
    }

    private fun applyCoverPatch(updates: Map<Long, MediaCoverRef>) {
        if (updates.isEmpty()) return
        val changedPosters = ArrayList<Int>()
        updates.forEach { (id, ref) ->
            posterPositionsById[id]?.forEach { pos ->
                val item = items.getOrNull(pos) as? HomeListItem.Poster ?: return@forEach
                val existing = item.cover
                // 同一封面键只接受更高版本，避免旧补丁回退已显示的封面。
                if (existing != null && existing.mediaKey == ref.mediaKey && existing.version >= ref.version) {
                    return@forEach
                }
                items[pos] = item.copy(cover = ref)
                changedPosters += pos
            }
        }
        if (continueRowIndex in items.indices) {
            val row = items[continueRowIndex] as? HomeListItem.ContinueRow
            if (row != null) {
                val rowIds = row.items.mapTo(HashSet()) { it.media.id }
                val newCovers = HashMap(row.covers)
                var changed = false
                updates.forEach { (id, ref) ->
                    if (id !in rowIds) return@forEach
                    val existing = newCovers[id]
                    if (existing == null || existing.mediaKey != ref.mediaKey || existing.version < ref.version) {
                        newCovers[id] = ref
                        changed = true
                    }
                }
                if (changed) {
                    items[continueRowIndex] = row.copy(covers = newCovers)
                    notifyItemChanged(continueRowIndex)
                }
            }
        }
        changedPosters.forEach { notifyItemChanged(it) }
    }

    private fun applyMetaPatch(updates: Map<String, Int>) {
        if (updates.isEmpty()) return
        val changed = ArrayList<Int>()
        updates.forEach { (cacheKey, version) ->
            posterPositionsByCacheKey[cacheKey]?.forEach { pos ->
                val item = items.getOrNull(pos) as? HomeListItem.Poster ?: return@forEach
                // 版本只增不减，旧补丁忽略，避免标题回退到旧元数据。
                if (item.refreshToken >= version) return@forEach
                items[pos] = item.copy(refreshToken = version)
                changed += pos
            }
        }
        changed.forEach { notifyItemChanged(it) }
    }

    private fun rebuildIndexes() {
        posterPositionsById.clear()
        posterPositionsByCacheKey.clear()
        continueRowIndex = -1
        items.forEachIndexed { index, item ->
            when (item) {
                is HomeListItem.Poster -> {
                    posterPositionsById.getOrPut(item.media.id) { ArrayList(1) } += index
                    val key = item.request?.cacheKey
                    if (key != null) {
                        posterPositionsByCacheKey.getOrPut(key) { ArrayList(1) } += index
                    }
                }
                is HomeListItem.ContinueRow -> continueRowIndex = index
                else -> Unit
            }
        }
    }

    private class ContentDiff(
        private val oldList: List<HomeListItem>,
        private val newList: List<HomeListItem>,
    ) : DiffUtil.Callback() {
        override fun getOldListSize(): Int = oldList.size
        override fun getNewListSize(): Int = newList.size
        override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
            oldList[oldItemPosition].key == newList[newItemPosition].key

        override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
            oldList[oldItemPosition] == newList[newItemPosition]
    }

    private class HeaderHolder(view: View) : RecyclerView.ViewHolder(view) {
        val title: TextView = view.findViewById(R.id.header_title)
    }

    private class MessageHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val title: TextView = view.findViewById(R.id.message_title)
        private val detail: TextView = view.findViewById(R.id.message_detail)

        fun bind(item: HomeListItem.Message) {
            title.text = item.title
            detail.text = item.detail ?: ""
            detail.visibility = if (item.detail.isNullOrBlank()) View.GONE else View.VISIBLE
        }
    }

    private class PosterHolder(
        view: View,
        private val posterLoader: PosterLoader,
        private val titleResolver: MediaTitleResolver,
        private val scope: CoroutineScope,
        private val onClick: (StoredMedia) -> Unit,
        private val onLongClick: (StoredMedia) -> Unit,
        private val onVisible: (Long) -> Unit,
        private val onFocused: (View) -> Unit,
    ) : RecyclerView.ViewHolder(view) {
        private val image: ImageView = view.findViewById(R.id.poster)
        private val title: TextView = view.findViewById(R.id.poster_title)
        private val file: TextView = view.findViewById(R.id.poster_file)
        private val meta: TextView = view.findViewById(R.id.poster_meta)
        private var boundMedia: StoredMedia? = null
        private var boundMediaKey: String? = null
        private var boundCoverKey: String? = null
        private var boundTitleKey: String? = null
        private var coverJob: Job? = null
        private var titleJob: Job? = null

        init {
            view.setOnClickListener { boundMedia?.let(onClick) }
            view.setOnLongClickListener {
                val media = boundMedia ?: return@setOnLongClickListener false
                onLongClick(media)
                true
            }
            view.setOnFocusChangeListener { _, focused ->
                view.animate()
                    .scaleX(if (focused) FOCUS_SCALE else 1f)
                    .scaleY(if (focused) FOCUS_SCALE else 1f)
                    .setDuration(FOCUS_ANIM_MS)
                    .start()
                if (focused) onFocused(view)
            }
        }

        fun bind(
            media: StoredMedia,
            refreshToken: Int,
            adult: Boolean,
            position: Int,
            cover: MediaCoverRef?,
        ) {
            boundMedia = media
            val mediaKey = "${media.id}|${media.albumArtUrl.orEmpty()}|${media.title}"
            val mediaChanged = mediaKey != boundMediaKey
            if (mediaChanged) {
                resetFocusVisual()
                onVisible(media.id)
            }
            val line = MediaFormat.metaLine(media.date, media.durationMs, media.resolution)
            if (meta.text != line) meta.text = line
            boundMediaKey = mediaKey

            // 封面：先同步查内存缓存立即显示，未命中再走限并发的后台读取解码。
            val coverKey = cover?.let { "${it.mediaKey}@${it.version}" }.orEmpty()
            if (mediaChanged || coverKey != boundCoverKey) {
                boundCoverKey = coverKey
                coverJob?.cancel()
                coverJob = null
                if (cover == null || cover.version <= 0) {
                    image.setImageDrawable(null)
                } else {
                    val cached = posterLoader.peekSaved(
                        cover.mediaKey,
                        cover.version,
                        POSTER_TARGET_W,
                        POSTER_TARGET_H,
                    )
                    if (cached != null) {
                        image.setImageBitmap(cached)
                    } else {
                        if (mediaChanged) image.setImageDrawable(null)
                        val key = coverKey
                        coverJob = scope.launch {
                            // 界面只读本地已保存封面，不发网络请求、不同步等待；无封面时保持占位。
                            val bitmap = posterLoader.loadSaved(
                                cover.mediaKey,
                                cover.version,
                                POSTER_TARGET_W,
                                POSTER_TARGET_H,
                                priority = PosterLoader.posterPriority(position),
                            )
                            if (boundCoverKey == key && bitmap != null) image.setImageBitmap(bitmap)
                        }
                    }
                }
            }

            // 标题：元数据仅走内存缓存，未命中先显示文件名解析名并异步读本地磁盘缓存（不联网）。
            val titleKey = "$adult|$refreshToken|${media.title}|${media.durationMs}"
            if (titleKey != boundTitleKey) {
                boundTitleKey = titleKey
                titleJob?.cancel()
                titleJob = null
                val cached = titleResolver.cached(media.title, media.durationMs, refreshToken, adult)
                if (cached != null) {
                    MediaTitleUi.show(title, file, cached)
                } else {
                    MediaTitleUi.show(title, file, MediaTitleUi.Display(media.title, null))
                    titleJob = scope.launch {
                        val display = titleResolver.resolveLocal(media.title, media.durationMs, refreshToken, adult)
                        if (boundTitleKey == titleKey) MediaTitleUi.show(title, file, display)
                    }
                }
            }
        }

        fun recycle() {
            coverJob?.cancel()
            coverJob = null
            titleJob?.cancel()
            titleJob = null
            boundMedia = null
            boundMediaKey = null
            boundCoverKey = null
            boundTitleKey = null
            image.setImageDrawable(null)
            resetFocusVisual()
        }

        /** 复用条目时取消残留的缩放动画，避免焦点框跟随旧卡片缩放/停留。 */
        private fun resetFocusVisual() {
            itemView.animate().cancel()
            val scale = if (itemView.isFocused) FOCUS_SCALE else 1f
            itemView.scaleX = scale
            itemView.scaleY = scale
        }

        private companion object {
            const val POSTER_TARGET_W = 320
            const val POSTER_TARGET_H = 480
        }
    }

    private class ContinueHolder(
        view: View,
        private val posterLoader: PosterLoader,
        private val titleResolver: MediaTitleResolver,
        private val scope: CoroutineScope,
        private val onClick: (ContinueItem) -> Unit,
        private val onLongClick: (ContinueItem) -> Unit,
        private val onCoverVisible: (Long) -> Unit,
    ) : RecyclerView.ViewHolder(view) {

        private val list: RecyclerView = view.findViewById(R.id.continue_list)
        private var continueRowFocused = false
        private val adapter = ContinueAdapter(
            posterLoader,
            titleResolver,
            scope,
            onClick,
            onLongClick,
            onCoverVisible,
            onContinueFocusChanged = { focused ->
                if (focused) {
                    if (!continueRowFocused) {
                        continueRowFocused = true
                        scrollToStart()
                    }
                } else {
                    list.post {
                        if (list.findFocus() == null) continueRowFocused = false
                    }
                }
            },
        )
        private var firstItemId: Long? = null

        init {
            list.layoutManager = LinearLayoutManager(itemView.context, RecyclerView.HORIZONTAL, false)
            list.adapter = adapter
        }

        fun bind(items: List<ContinueItem>, covers: Map<Long, MediaCoverRef>) {
            val cards = items.map { item -> ContinueCard(item, covers[item.media.id]) }
            val newFirstId = items.firstOrNull()?.media?.id
            if (newFirstId != null && newFirstId != firstItemId) {
                firstItemId = newFirstId
                // 最新播放的条目移至最左侧后，滚动到最左端让它始终可见。
                adapter.submitList(cards) { list.scrollToPosition(0) }
            } else {
                adapter.submitList(cards)
            }
        }

        fun scrollToStart() {
            list.stopScroll()
            list.scrollToPosition(0)
        }

        fun recycle() {
            adapter.submitList(emptyList())
        }
    }

    companion object {
        private const val TYPE_HEADER = 1
        private const val TYPE_POSTER = 2
        private const val TYPE_CONTINUE = 3
        private const val TYPE_MESSAGE = 4
        private const val MAX_POSTER_POOL = 24
        const val FOCUS_SCALE = 1.06f
        private const val FOCUS_ANIM_MS = 150L
    }
}

/** 继续观看卡片：携带本地封面引用，版本变化时仅刷新对应卡片。 */
data class ContinueCard(
    val item: ContinueItem,
    val cover: MediaCoverRef? = null,
)

/** 继续观看横排卡片（条目上限很小，保留 ListAdapter 即可）。 */
class ContinueAdapter(
    private val posterLoader: PosterLoader,
    private val titleResolver: MediaTitleResolver,
    private val scope: CoroutineScope,
    private val onClick: (ContinueItem) -> Unit,
    private val onLongClick: (ContinueItem) -> Unit = {},
    private val onCoverVisible: (Long) -> Unit = {},
    private val onContinueFocusChanged: (Boolean) -> Unit = {},
) : ListAdapter<ContinueCard, ContinueAdapter.Holder>(Diff) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_continue_card, parent, false))

    fun itemAt(position: Int): ContinueItem? = currentList.getOrNull(position)?.item

    override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(getItem(position), position)

    override fun onViewRecycled(holder: Holder) = holder.recycle()

    inner class Holder(view: View) : RecyclerView.ViewHolder(view) {
        private val image: ImageView = view.findViewById(R.id.card_backdrop)
        private val title: TextView = view.findViewById(R.id.card_title)
        private val file: TextView = view.findViewById(R.id.card_file)
        private val meta: TextView = view.findViewById(R.id.card_meta)
        private val progress: ProgressBar = view.findViewById(R.id.card_progress)
        private var loadedKey: String? = null
        private var boundMedia: ContinueItem? = null
        private var coverJob: Job? = null
        private var titleJob: Job? = null

        init {
            view.setOnClickListener { boundMedia?.let(onClick) }
            view.setOnLongClickListener {
                val item = boundMedia ?: return@setOnLongClickListener false
                onLongClick(item)
                true
            }
            view.setOnFocusChangeListener { _, focused ->
                onContinueFocusChanged(focused)
                view.animate()
                    .scaleX(if (focused) 1.06f else 1f)
                    .scaleY(if (focused) 1.06f else 1f)
                    .setDuration(150L)
                    .start()
            }
        }

        fun bind(card: ContinueCard, position: Int) {
            val item = card.item
            val media = item.media
            boundMedia = item
            meta.text = MediaFormat.remaining(item.watch.positionMs, item.watch.durationMs) ?: ""
            progress.progress = MediaFormat.progressPercent(item.watch.positionMs, item.watch.durationMs)
            resetFocusVisual()
            onCoverVisible(media.id)
            val cover = card.cover
            val coverKey = cover?.let { "${it.mediaKey}@${it.version}" }.orEmpty()
            val mediaKey = "${media.albumArtUrl.orEmpty()}|${media.title}|${media.durationMs}"
            val key = "$mediaKey|$coverKey"
            if (key != loadedKey) {
                loadedKey = key
                val mediaChanged = mediaKey != boundMediaKey
                boundMediaKey = mediaKey
                titleJob?.cancel()
                titleJob = null
                val cachedTitle = titleResolver.cached(media.title, media.durationMs)
                if (cachedTitle != null) {
                    MediaTitleUi.show(title, file, cachedTitle)
                } else {
                    MediaTitleUi.show(title, file, MediaTitleUi.Display(media.title, null))
                    titleJob = scope.launch {
                        val display = titleResolver.resolveLocal(media.title, media.durationMs)
                        if (loadedKey == key) MediaTitleUi.show(title, file, display)
                    }
                }
                coverJob?.cancel()
                coverJob = null
                if (cover == null || cover.version <= 0) {
                    image.setImageDrawable(null)
                    val coverBindingKey = key
                    coverJob = scope.launch {
                        // 封面尚未持久化时，先直接使用 DLNA/元数据封面，避免必须重启首页才显示。
                        val bitmap = posterLoader.loadForMedia(
                            title = media.title,
                            url = media.albumArtUrl,
                            targetWidth = 480,
                            targetHeight = 270,
                            durationMs = media.durationMs,
                            priority = PosterLoader.continuePriority(position),
                        )
                        if (loadedKey == coverBindingKey && bitmap != null) image.setImageBitmap(bitmap)
                    }
                } else {
                    val cached = posterLoader.peekSaved(cover.mediaKey, cover.version, 480, 270)
                    if (cached != null) {
                        image.setImageBitmap(cached)
                    } else {
                        if (mediaChanged) image.setImageDrawable(null)
                        val coverBindingKey = key
                        coverJob = scope.launch {
                            val bitmap = posterLoader.loadSaved(
                                cover.mediaKey,
                                cover.version,
                                480,
                                270,
                                priority = PosterLoader.continuePriority(position),
                            )
                            if (loadedKey == coverBindingKey && bitmap != null) image.setImageBitmap(bitmap)
                        }
                    }
                }
            }
        }

        fun recycle() {
            coverJob?.cancel()
            coverJob = null
            titleJob?.cancel()
            titleJob = null
            loadedKey = null
            boundMedia = null
            boundMediaKey = null
            image.setImageDrawable(null)
            resetFocusVisual()
        }

        private var boundMediaKey: String? = null

        private fun resetFocusVisual() {
            itemView.animate().cancel()
            val scale = if (itemView.isFocused) 1.06f else 1f
            itemView.scaleX = scale
            itemView.scaleY = scale
        }
    }

    companion object {
        private val Diff = object : DiffUtil.ItemCallback<ContinueCard>() {
            override fun areItemsTheSame(oldItem: ContinueCard, newItem: ContinueCard): Boolean =
                oldItem.item.media.id == newItem.item.media.id

            override fun areContentsTheSame(oldItem: ContinueCard, newItem: ContinueCard): Boolean =
                oldItem == newItem
        }
    }
}
