package com.dlna.tvplayer.ui

import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import android.annotation.SuppressLint
import android.app.Dialog
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.doOnLayout
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.dlna.tvplayer.R
import com.dlna.tvplayer.TvPlayerApp
import com.dlna.tvplayer.databinding.ActivityMainBinding
import com.dlna.tvplayer.databinding.ViewMiniPlayerBinding
import com.dlna.tvplayer.data.ContinueItem
import com.dlna.tvplayer.data.StoredMedia
import com.dlna.tvplayer.dlna.DeviceRepository
import com.dlna.tvplayer.ui.detail.DetailActivity
import com.dlna.tvplayer.ui.home.ContinueAdapter
import com.dlna.tvplayer.ui.home.CoverQuery
import com.dlna.tvplayer.ui.home.HomeAdapter
import com.dlna.tvplayer.ui.home.HomeBackdrop
import com.dlna.tvplayer.ui.home.HomeEvent
import com.dlna.tvplayer.ui.home.HomeListItem
import com.dlna.tvplayer.ui.home.HomeListBuilder
import com.dlna.tvplayer.ui.home.HomeListPatch
import com.dlna.tvplayer.ui.home.HomeUiState
import com.dlna.tvplayer.ui.home.HomeUnlockPolicy
import com.dlna.tvplayer.ui.home.HomeViewModel
import com.dlna.tvplayer.ui.home.PosterLoader
import com.dlna.tvplayer.ui.library.LibraryActivity
import com.dlna.tvplayer.ui.player.PlayerActivity
import com.dlna.tvplayer.ui.settings.SettingsActivity
import com.dlna.tvplayer.ui.widget.ColumnGridLayoutManager
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var homeAdapter: HomeAdapter
    private lateinit var viewModel: HomeViewModel
    private lateinit var miniPlayerHost: MiniPlayerHost
    private lateinit var posterLoader: PosterLoader
    private val container by lazy { (application as TvPlayerApp).container }
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** 详情页左右键切换影片后返回：回传当前查看的影片 id，用于定位首页海报。 */
    private val detailLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode != RESULT_OK) return@registerForActivityResult
        val viewedId = result.data?.getLongExtra(DetailActivity.RESULT_MEDIA_ID, 0L) ?: 0L
        if (viewedId > 0L) focusViewedMedia(viewedId)
    }

    private var savedScrollPosition = 0
    private var initialContentHandled = false
    private var lastGridFocused: View? = null
    private var scrollPaused = false
    private var hiddenContentLocked = false
    private var adultUnlockPresses = 0
    private var lastAdultUnlockPressAt = 0L
    private var adultUnlockHintToast: Toast? = null
    private var pendingScrollToUnlocked = false
    private var lastBackPressAt = 0L
    /** 上次装配列表时使用的状态；用于跳过只影响状态栏的扫描进度更新，避免扫描期间反复重建整页。 */
    private var renderedState: HomeUiState? = null
    /** 后台装配列表任务：装配期间收到的封面/元数据补丁先排队，装配完成后依次应用。 */
    private var listBuildJob: Job? = null
    private var buildGeneration = 0
    private var buildingList = false
    private val pendingPatches = ArrayList<HomeListPatch>()
    /** 首页选中影片的模糊背景：只保留最新焦点请求，旧加载任务在切换焦点时取消。 */
    private var backdropJob: Job? = null
    private var backdropToken = 0
    private var loadedBackdropUrl: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyImmersiveMode()
        miniPlayerHost = MiniPlayerHost(
            activity = this,
            binding = ViewMiniPlayerBinding.bind(binding.root.findViewById(R.id.mini_player)),
            session = (application as TvPlayerApp).container.playback,
        )

        posterLoader = PosterLoader(
            cache = container.mediaCache,
            metadataRepository = container.mediaMetadata,
            coverStore = container.coverStore,
        )
        viewModel = ViewModelProvider(this)[HomeViewModel::class.java]
        setupGrid()
        setupActions()
        setupBackToExit()
        observeState()
        observeEvents()

        savedScrollPosition = savedInstanceState?.getInt(KEY_SCROLL_POSITION) ?: 0

        if (LocalNetworkAccess.isRequired() && !LocalNetworkAccess.isGranted(this)) {
            LocalNetworkAccess.request(this, REQUEST_LOCAL_NETWORK)
        } else {
            onLocalNetworkReady()
        }
    }

    private fun setupGrid() {
        homeAdapter = HomeAdapter(
            posterLoader = posterLoader,
            titleResolver = MediaTitleResolver(container.mediaMetadata),
            onMediaClick = { media -> openMedia(media) },
            onContinueClick = { item -> openMedia(item.media) },
            onPosterFocused = ::ensureFocusedPosterVisible,
            onMediaLongPress = { media -> showOptionsMenu(mediaOverride = media) },
            onContinueLongPress = { item -> showOptionsMenu(continueOverride = item) },
            onCoverVisible = { mediaId -> viewModel.onCoverVisible(mediaId) },
        )
        val layoutManager = ColumnGridLayoutManager(this, HomeListBuilder.COLUMNS)
        layoutManager.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int {
                val item = homeAdapter.currentList.getOrNull(position)
                return if (item is HomeListItem.Poster) 1 else HomeListBuilder.COLUMNS
            }
        }
        layoutManager.initialPrefetchItemCount = PREFETCH_ITEM_COUNT
        binding.homeGrid.layoutManager = layoutManager
        binding.homeGrid.adapter = homeAdapter
        binding.homeGrid.itemAnimator = null
        // 固定条目尺寸 + 提高离屏缓存与回收池容量：6 列海报快速滚动时复用条目视图，减少反复创建/绑定。
        binding.homeGrid.setHasFixedSize(true)
        binding.homeGrid.setItemViewCacheSize(ITEM_VIEW_CACHE_SIZE)
        homeAdapter.configureRecycledViewPool(binding.homeGrid.recycledViewPool)
        binding.homeGrid.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                val paused = newState != RecyclerView.SCROLL_STATE_IDLE
                if (paused == scrollPaused) return
                scrollPaused = paused
                container.coverEngine.setScrollPaused(paused)
            }
        })
        binding.homeGrid.viewTreeObserver.addOnGlobalFocusChangeListener { old, new ->
            fun info(v: View?): String {
                if (v == null) return "null"
                val direct = binding.homeGrid.findContainingItemView(v) ?: v
                val pos = if (direct.parent === binding.homeGrid) {
                    binding.homeGrid.getChildAdapterPosition(direct)
                } else {
                    RecyclerView.NO_POSITION
                }
                val lp = direct.layoutParams as? GridLayoutManager.LayoutParams
                return "${v.javaClass.simpleName} pos=$pos span=${lp?.spanIndex}/${lp?.spanSize} top=${direct.top}"
            }
            android.util.Log.i("FocusDbg", "globalFocus old=${info(old)} new=${info(new)}")
            updateBackdropForFocusedMedia()
        }
    }

    /**
     * 聚焦海报会按 [HomeAdapter.FOCUS_SCALE] 放大，滚动时把放大后的完整可见范围（含上下安全间距）
     * 纳入视口，避免焦点框在网格顶部或底部被裁切。
     */
    private fun ensureFocusedPosterVisible(view: View) {
        val grid = binding.homeGrid
        val margin = (resources.displayMetrics.density * 8f).toInt()
        grid.post {
            if (!view.isFocused || view.parent !== grid) return@post
            val centerY = (view.top + view.bottom) / 2f
            val halfHeight = (view.bottom - view.top) / 2f * HomeAdapter.FOCUS_SCALE
            val scaledTop = centerY - halfHeight
            val scaledBottom = centerY + halfHeight
            val visibleTop = margin
            val visibleBottom = grid.height - margin
            val dy = when {
                scaledTop < visibleTop -> (scaledTop - visibleTop).toInt()
                scaledBottom > visibleBottom -> (scaledBottom - visibleBottom).toInt()
                else -> 0
            }
            if (dy != 0) {
                grid.stopScroll()
                grid.smoothScrollBy(0, dy)
            }
        }
    }

    private fun setupActions() {
        binding.homeStatus.setOnClickListener { showDevicePicker() }
    }

    /** 首页按遥控器返回键：首次仅提示，[EXIT_BACK_INTERVAL_MS] 内再次按下才退出应用。 */
    private fun setupBackToExit() {
        onBackPressedDispatcher.addCallback(this) {
            val now = SystemClock.uptimeMillis()
            if (now - lastBackPressAt <= EXIT_BACK_INTERVAL_MS) {
                finish()
            } else {
                lastBackPressAt = now
                Toast.makeText(this@MainActivity, R.string.home_exit_hint, Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** 设置开启且有封面与简介的影视先进入介绍页，在该页面按“立即播放”开始播放；否则保持直接播放。 */
    private fun openMedia(media: StoredMedia) {
        val request = viewModel.requestFor(media)
        val meta = request?.let { container.mediaMetadata.peek(it) }
        val hasLocalCover = !media.albumArtUrl.isNullOrBlank()
        if (container.settings.detailPageEnabled &&
            request != null &&
            meta != null &&
            meta.isDetailReady(hasLocalCover)
        ) {
            detailLauncher.launch(
                DetailActivity.createIntent(
                    this,
                    media.id,
                    request.cacheKey,
                    meta.title.ifBlank { media.title },
                    media.title,
                    media.durationMs,
                    media.albumArtUrl,
                ),
            )
        } else {
            PlayerActivity.start(this, media.id)
        }
    }

    /**
     * 首页按遥控器“选项”键（菜单键）弹出媒体源、重新扫描、设置等入口；
     * 顶栏不再放置操作按钮。
     * 网格到顶后向上进入顶栏状态区（仅多设备可切换时可聚焦），顶栏向下回到网格。
     * RecyclerView 在最顶/最底无法继续滚动时 focusSearch 返回 null，需要在这里接管边界焦点。
     */
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_MENU -> {
                    resetAdultUnlockPresses()
                    showOptionsMenu()
                    return true
                }

                KeyEvent.KEYCODE_DPAD_UP -> {
                    resetAdultUnlockPresses()
                    if (binding.homeGrid.hasFocus() && isAtTopFocusableRow()) {
                        if (binding.homeStatus.isFocusable) {
                            lastGridFocused = binding.homeGrid.findFocus()
                            return binding.homeStatus.requestFocus()
                        }
                    }
                }

                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (currentFocus?.id == R.id.home_status) {
                        if (restoreGridFocus()) return true
                    }
                    if (canTriggerAdultUnlock()) {
                        // 只统计连续点按：长按产生的重复事件既不计数也不透传。
                        if (event.repeatCount == 0) countAdultUnlockPress()
                        return true
                    }
                    resetAdultUnlockPresses()
                }

                else -> resetAdultUnlockPresses()
            }
        }
        return super.dispatchKeyEvent(event)
    }

    /** 列表已滑到底部且仍存在未解锁的成人分组时，焦点位于第一列才计入下键连按解锁。 */
    private fun canTriggerAdultUnlock(): Boolean =
        hiddenContentLocked &&
            !viewModel.uiState.value.adultUnlocked &&
            binding.homeGrid.hasFocus() &&
            isAtBottomFocusableRow() &&
            isFocusOnFirstColumn()

    /** 获焦项是否位于海报网格第一列；整行标题、继续观看横排等整行条目不视为第一列。 */
    private fun isFocusOnFirstColumn(): Boolean {
        val layoutParams = focusedGridChild()?.layoutParams as? GridLayoutManager.LayoutParams
            ?: return false
        return HomeUnlockPolicy.isFirstColumn(layoutParams.spanIndex, layoutParams.spanSize)
    }

    /**
     * 列表底部快速连按 [ADULT_UNLOCK_HINT_PRESS_COUNT] 次下键先提示继续按，再多按
     * [ADULT_UNLOCK_CONFIRM_PRESS_COUNT] 次才解锁隐藏分组，类似安卓开发者模式的开启动效；
     * 相邻两次点按间隔超过 [ADULT_UNLOCK_PRESS_INTERVAL_MS] 时重新计数。
     */
    private fun countAdultUnlockPress() {
        val now = SystemClock.uptimeMillis()
        if (now - lastAdultUnlockPressAt > ADULT_UNLOCK_PRESS_INTERVAL_MS) {
            adultUnlockPresses = 0
            cancelAdultUnlockHint()
        }
        lastAdultUnlockPressAt = now
        adultUnlockPresses++
        val unlockPressCount = ADULT_UNLOCK_HINT_PRESS_COUNT + ADULT_UNLOCK_CONFIRM_PRESS_COUNT
        if (adultUnlockPresses < unlockPressCount) {
            // 达到提示次数后保持提示常显，覆盖后续继续点按的间隔。
            if (adultUnlockPresses >= ADULT_UNLOCK_HINT_PRESS_COUNT) showAdultUnlockHint()
            return
        }
        adultUnlockPresses = 0
        cancelAdultUnlockHint()
        hiddenContentLocked = false
        pendingScrollToUnlocked = true
        viewModel.unlockAdult()
        Toast.makeText(this, R.string.home_adult_unlocked, Toast.LENGTH_SHORT).show()
    }

    private fun showAdultUnlockHint() {
        adultUnlockHintToast?.cancel()
        adultUnlockHintToast = Toast.makeText(
            this,
            R.string.home_adult_unlock_continue,
            Toast.LENGTH_SHORT,
        ).also { it.show() }
    }

    private fun cancelAdultUnlockHint() {
        adultUnlockHintToast?.cancel()
        adultUnlockHintToast = null
    }

    private fun resetAdultUnlockPresses() {
        adultUnlockPresses = 0
        cancelAdultUnlockHint()
    }

    /** 当前焦点若位于“继续观看”横排卡片上，返回对应条目。 */
    private fun focusedContinueItem(): ContinueItem? {
        val focused = currentFocus ?: return null
        var parent: View? = focused
        while (parent != null && parent.id != R.id.continue_list) {
            parent = parent.parent as? View
        }
        val list = parent as? RecyclerView ?: return null
        val itemView = list.findContainingItemView(focused) ?: return null
        val position = list.getChildAdapterPosition(itemView)
        if (position == RecyclerView.NO_POSITION) return null
        val adapter = list.adapter as? ContinueAdapter ?: return null
        return adapter.itemAt(position)
    }

    /** 当前焦点所在的视频（继续观看卡片或海报卡片）。 */
    private fun focusedMedia(): StoredMedia? {
        focusedContinueItem()?.let { return it.media }
        val focused = currentFocus ?: return null
        val itemView = binding.homeGrid.findContainingItemView(focused) ?: return null
        val position = binding.homeGrid.getChildAdapterPosition(itemView)
        if (position == RecyclerView.NO_POSITION) return null
        return (homeAdapter.currentList.getOrNull(position) as? HomeListItem.Poster)?.media
    }

    /** 遥控器选项键菜单：媒体源、重新扫描、设置；未发现设备且超时时附带手动添加；选中视频时附带更新元数据。 */
    private fun showOptionsMenu(
        mediaOverride: StoredMedia? = null,
        continueOverride: ContinueItem? = null,
    ) {
        val state = viewModel.uiState.value
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        val continueItem = continueOverride ?: focusedContinueItem()
        if (continueItem != null) {
            actions += getString(R.string.home_remove_watch_record) to {
                viewModel.removeWatchRecord(continueItem.media.id)
            }
        }
        val media = mediaOverride ?: continueOverride?.media ?: focusedMedia()
        media?.let {
            val updating = it.id in state.coversUpdating
            actions += if (updating) {
                getString(R.string.cover_update_in_progress) to {}
            } else {
                getString(R.string.cover_update_action) to { viewModel.refreshCover(it) }
            }
            actions += getString(R.string.home_update_meta_current) to {
                viewModel.refreshMetadata(it)
            }
        }
        actions += getString(R.string.home_library) to { viewModel.openLibrary() }
        if (state.devices.isEmpty() && state.discovery == DeviceRepository.DiscoveryState.TROUBLESHOOT) {
            actions += getString(R.string.home_manual_add) to { showManualAddDialog() }
        }
        actions += getString(R.string.home_rescan) to { viewModel.rescan() }
        if (visibleGroupHeaders().size >= MIN_GROUP_SORT_COUNT) {
            actions += getString(R.string.home_group_sort) to { showGroupSortDialog() }
        }
        actions += getString(R.string.home_settings) to { SettingsActivity.start(this) }
        showActionMenu(actions)
    }

    /**
     * 选项菜单弹窗：自绘深色圆角卡片与金色焦点框（原生列表弹窗在电视上既无焦点反馈、字号也偏小），
     * 选中后先关闭菜单再执行动作；按返回键直接关闭，因此不再放置取消按钮。
     */
    private fun showActionMenu(actions: List<Pair<String, () -> Unit>>) {
        if (actions.isEmpty()) return
        val content = layoutInflater.inflate(R.layout.dialog_options_menu, null)
        val list = content.findViewById<LinearLayout>(R.id.options_menu_list)
        val dialog = Dialog(this, R.style.Theme_TvPlayer_Dialog)
        actions.forEach { (label, action) ->
            val row = layoutInflater.inflate(R.layout.item_options_menu_row, list, false)
            row.findViewById<TextView>(R.id.option_row_title).text = label
            row.setOnClickListener {
                dialog.dismiss()
                action()
            }
            list.addView(row)
        }
        dialog.setContentView(content)
        dialog.setCanceledOnTouchOutside(true)
        dialog.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                dialog.dismiss()
                true
            } else {
                false
            }
        }
        dialog.setOnShowListener { list.getChildAt(0)?.requestFocus() }
        dialog.show()
    }

    /** 当前首页实际展示的目录分组标题（隐藏分组仅解锁后才在列表中）。 */
    private fun visibleGroupHeaders(): List<HomeListItem.Header> =
        homeAdapter.currentList
            .filterIsInstance<HomeListItem.Header>()
            .filter { it.key.startsWith(HomeListBuilder.GROUP_KEY_PREFIX) }

    /**
     * 分组排序弹窗：上下选择分组，确定键选中；选中后上下调整顺序，再次确定完成一次排序；
     * 返回键或关闭弹窗时自动保存排序。只调整分组顺序，不改变组内影片顺序。
     */
    private fun showGroupSortDialog() {
        val headers = visibleGroupHeaders()
        if (headers.size < MIN_GROUP_SORT_COUNT) return
        val entries = headers.map { GroupSortEntry(it.key, it.title) }.toMutableList()
        val initialOrder = entries.map { it.key }
        val content = layoutInflater.inflate(R.layout.dialog_group_sort, null)
        content.findViewById<TextView>(R.id.group_sort_title).text = getString(R.string.home_group_sort)
        content.findViewById<TextView>(R.id.group_sort_hint).text = getString(R.string.home_group_sort_hint)
        val scroll = content.findViewById<ScrollView>(R.id.group_sort_scroll)
        val list = content.findViewById<LinearLayout>(R.id.group_sort_list)
        val pickedSuffix = getString(R.string.home_group_sort_picked)
        val rows = ArrayList<View>(entries.size)
        entries.forEach { _ ->
            val row = layoutInflater.inflate(R.layout.item_options_menu_row, list, false)
            row.setBackgroundResource(R.drawable.option_row_sort_bg)
            rows += row
            list.addView(row)
        }
        var focusIndex = 0
        var pickedIndex: Int? = null
        val dialog = Dialog(this, R.style.Theme_TvPlayer_Dialog)

        fun updateRows() {
            entries.forEachIndexed { index, entry ->
                val title = rows[index].findViewById<TextView>(R.id.option_row_title)
                title.text = if (pickedIndex == index) entry.title + pickedSuffix else entry.title
                rows[index].isSelected = pickedIndex == index
            }
            rows.getOrNull(focusIndex)?.let { row ->
                if (!row.isFocused) row.requestFocus()
            }
        }

        fun togglePick(index: Int) {
            focusIndex = index
            pickedIndex = if (pickedIndex == null) index else null
            updateRows()
        }

        fun movePicked(delta: Int) {
            val from = pickedIndex ?: return
            val to = (from + delta).coerceIn(0, entries.lastIndex)
            if (to == from) return
            entries.add(to, entries.removeAt(from))
            pickedIndex = to
            focusIndex = to
            updateRows()
        }

        fun moveFocus(delta: Int) {
            focusIndex = (focusIndex + delta).coerceIn(0, entries.lastIndex)
            updateRows()
        }

        rows.forEachIndexed { index, row ->
            row.setOnClickListener { togglePick(index) }
        }
        dialog.setOnKeyListener { _, keyCode, event ->
            val down = event.action == KeyEvent.ACTION_DOWN
            when (keyCode) {
                KeyEvent.KEYCODE_BACK -> {
                    if (event.action == KeyEvent.ACTION_UP) dialog.dismiss()
                    true
                }

                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (down) {
                        val delta = if (keyCode == KeyEvent.KEYCODE_DPAD_UP) -1 else 1
                        if (pickedIndex != null) movePicked(delta) else moveFocus(delta)
                    }
                    true
                }

                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    if (down) togglePick(focusIndex)
                    true
                }

                else -> false
            }
        }
        dialog.setContentView(content)
        dialog.setCanceledOnTouchOutside(true)
        var saved = false
        dialog.setOnDismissListener {
            if (saved) return@setOnDismissListener
            saved = true
            val order = entries.map { it.key }
            if (order != initialOrder) viewModel.saveGroupOrder(order)
        }
        dialog.setOnShowListener {
            val maxHeight = (resources.displayMetrics.heightPixels * MAX_GROUP_SORT_HEIGHT_RATIO).toInt()
            if (scroll.height > maxHeight) {
                scroll.layoutParams = scroll.layoutParams.apply { height = maxHeight }
            }
            updateRows()
        }
        dialog.show()
    }

    private fun restoreGridFocus(): Boolean {
        val previous = lastGridFocused
        if (previous != null && previous.isAttachedToWindow && previous.visibility == View.VISIBLE &&
            previous.requestFocus()
        ) {
            return true
        }
        val grid = binding.homeGrid
        for (i in 0 until grid.childCount) {
            val child = grid.getChildAt(i) ?: continue
            if (focusFirstFocusableView(child)) return true
        }
        return false
    }

    private fun focusFirstFocusableView(view: View): Boolean {
        if (view.visibility != View.VISIBLE) return false
        // RecyclerView 容器本身不可聚焦，继续寻找其内部的卡片。
        if (view is RecyclerView) {
            for (i in 0 until view.childCount) {
                val child = view.getChildAt(i) ?: continue
                if (focusFirstFocusableView(child)) return true
            }
            return false
        }
        if (view.isFocusable && view.requestFocus()) return true
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                val child = view.getChildAt(i) ?: continue
                if (focusFirstFocusableView(child)) return true
            }
        }
        return false
    }

    /** 从网格内获焦视图向上找到网格的直接子项（整张条目视图），找不到时返回 null。 */
    private fun focusedGridChild(): View? {
        var direct = binding.homeGrid.findFocus() ?: return null
        while (direct.parent !== binding.homeGrid) {
            direct = direct.parent as? View ?: return null
        }
        return direct
    }

    /** 列表已到底且当前获焦项位于网格最下方的一行可聚焦条目上。 */
    private fun isAtBottomFocusableRow(): Boolean {
        val grid = binding.homeGrid
        val layoutManager = grid.layoutManager as? GridLayoutManager ?: return false
        val lastPosition = (grid.adapter?.itemCount ?: 0) - 1
        // 底部 padding 可能残留少量可滚动距离，不能只依赖 canScrollVertically；
        // 只要最后一个条目已进入可视区域，且焦点位于最下方一行即可触发。
        if (lastPosition < 0 || layoutManager.findLastVisibleItemPosition() < lastPosition) return false
        val direct = focusedGridChild() ?: return false
        var bottomMost = Int.MIN_VALUE
        for (i in 0 until binding.homeGrid.childCount) {
            val child = binding.homeGrid.getChildAt(i) ?: continue
            if (child.visibility == View.VISIBLE && containsFocusable(child)) {
                bottomMost = maxOf(bottomMost, child.bottom)
            }
        }
        return bottomMost != Int.MIN_VALUE && direct.bottom >= bottomMost - 1
    }

    /** 当前获焦项是否位于网格最上方的一行可聚焦条目上。 */
    private fun isAtTopFocusableRow(): Boolean {
        val direct = focusedGridChild() ?: return false
        var topMost = Int.MAX_VALUE
        for (i in 0 until binding.homeGrid.childCount) {
            val child = binding.homeGrid.getChildAt(i) ?: continue
            if (child.visibility == View.VISIBLE && containsFocusable(child)) {
                topMost = minOf(topMost, child.top)
            }
        }
        return topMost != Int.MAX_VALUE && direct.top <= topMost + 1
    }

    private fun containsFocusable(view: View): Boolean {
        if (view.visibility != View.VISIBLE) return false
        if (view is RecyclerView) {
            for (i in 0 until view.childCount) {
                val child = view.getChildAt(i) ?: continue
                if (containsFocusable(child)) return true
            }
            return false
        }
        if (view.isFocusable) return true
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                val child = view.getChildAt(i) ?: continue
                if (containsFocusable(child)) return true
            }
        }
        return false
    }

    private fun showDevicePicker() {
        val devices = viewModel.uiState.value.devices
        if (devices.size < 2) return
        val selected = devices.indexOfFirst { it.udn == viewModel.uiState.value.selectedDevice?.udn }
        android.app.AlertDialog.Builder(this)
            .setTitle(R.string.home_select_device_title)
            .setSingleChoiceItems(devices.map { it.friendlyName }.toTypedArray(), selected) { dialog, index ->
                viewModel.selectDevice(devices[index])
                dialog.dismiss()
            }
            .setNegativeButton(R.string.home_manual_add_cancel, null)
            .show()
    }

    private fun showManualAddDialog() {
        val input = EditText(this).apply {
            hint = getString(R.string.home_manual_add_hint)
            setSingleLine()
        }
        val container = FrameLayout(this).apply {
            setPadding(48, 24, 48, 0)
            addView(input)
        }
        android.app.AlertDialog.Builder(this)
            .setTitle(R.string.home_manual_add_title)
            .setView(container)
            .setPositiveButton(R.string.home_manual_add_confirm) { _, _ ->
                viewModel.addManualDevice(input.text.toString())
            }
            .setNegativeButton(R.string.home_manual_add_cancel, null)
            .show()
    }

    private fun observeState() {
        uiScope.launch {
            viewModel.uiState.collect { state -> render(state) }
        }
        uiScope.launch {
            viewModel.patches.collect { patch -> onPatch(patch) }
        }
    }

    /** 局部补丁：只刷新对应海报/标题，不重建整张列表；列表正在后台装配时先排队。 */
    private fun onPatch(patch: HomeListPatch) {
        when (patch) {
            is HomeListPatch.MetaVersions -> {
                patch.updates.keys.forEach { posterLoader.invalidate(it) }
                val focusedKey = focusedMedia()?.let { viewModel.requestFor(it)?.cacheKey }
                if (focusedKey != null && focusedKey in patch.updates) updateBackdropForFocusedMedia()
            }
            is HomeListPatch.Covers -> {
                val focusedId = focusedMedia()?.id
                if (focusedId != null && focusedId in patch.updates) updateBackdropForFocusedMedia()
            }
        }
        if (buildingList) {
            pendingPatches += patch
            return
        }
        homeAdapter.applyPatch(patch)
    }

    /**
     * 刷新当前选中影片的首页背景：有元数据横版海报（TMDB backdrop）时展示模糊虚化后的版本，
     * 没有海报或仅有本地截帧封面时回退到应用默认背景。元数据可能从磁盘读取，全部在后台完成。
     */
    private fun updateBackdropForFocusedMedia() {
        if (!container.settings.homeBackdropEnabled) {
            resetBackdrop()
            return
        }
        val request = focusedMedia()?.let { viewModel.requestFor(it) }
        if (request == null) {
            resetBackdrop()
            return
        }
        backdropToken++
        val token = backdropToken
        backdropJob?.cancel()
        backdropJob = uiScope.launch {
            val url = withContext(Dispatchers.IO) {
                runCatching { HomeBackdrop.backdropUrl(container.mediaMetadata.peek(request)) }.getOrNull()
            }
            if (token != backdropToken) return@launch
            if (url == null) {
                clearBackdrop()
                return@launch
            }
            if (url == loadedBackdropUrl && binding.homeBackground.drawable != null) return@launch
            // 新海报加载完成前保留旧背景，避免先清空露出默认背景再淡入造成闪烁。
            val bitmap = withContext(Dispatchers.IO) {
                posterLoader.load(url, BACKDROP_LOAD_W, BACKDROP_LOAD_H, BACKDROP_PRIORITY)
            }
            if (token != backdropToken) return@launch
            val blurred = bitmap?.let { source ->
                withContext(Dispatchers.Default) {
                    runCatching { HomeBackdrop.blur(source) }.getOrNull()
                }
            }
            if (token != backdropToken) return@launch
            if (blurred == null) clearBackdrop() else showBackdrop(blurred, url)
        }
    }

    private fun resetBackdrop() {
        backdropToken++
        backdropJob?.cancel()
        backdropJob = null
        clearBackdrop()
    }

    private fun clearBackdrop() {
        loadedBackdropUrl = null
        val view = binding.homeBackground
        view.animate().cancel()
        view.setImageDrawable(null)
        view.alpha = 1f
    }

    private fun showBackdrop(bitmap: Bitmap, url: String) {
        loadedBackdropUrl = url
        val view = binding.homeBackground
        view.animate().cancel()
        val replacing = view.drawable != null
        view.setImageBitmap(bitmap)
        if (replacing) {
            // 已有背景时直接替换，避免清空透明度淡入时透出默认背景。
            view.alpha = BACKDROP_IMAGE_ALPHA
        } else {
            view.alpha = 0f
            view.animate().alpha(BACKDROP_IMAGE_ALPHA).setDuration(BACKDROP_FADE_MS).start()
        }
    }

    private fun observeEvents() {
        uiScope.launch {
            viewModel.events.collect { event ->
                when (event) {
                    is HomeEvent.Message -> Toast.makeText(this@MainActivity, event.text, Toast.LENGTH_LONG).show()
                    is HomeEvent.OpenLibrary ->
                        LibraryActivity.start(this@MainActivity, event.device.udn, event.device.controlUrl)

                    is HomeEvent.ChooseCandidate -> showCandidateMenu(event)
                }
            }
        }
    }

    /**
     * 手动更新命中多个匹配时的候选菜单：每项显示《片名》（英文名）年份，
     * 选择后应用并固定该结果，直到用户再次手动更新；返回键直接关闭不改动原内容。
     */
    private fun showCandidateMenu(event: HomeEvent.ChooseCandidate) {
        val content = layoutInflater.inflate(R.layout.dialog_options_menu, null)
        content.findViewById<TextView>(R.id.options_menu_title).text = getString(R.string.manual_match_title)
        val list = content.findViewById<LinearLayout>(R.id.options_menu_list)
        val dialog = Dialog(this, R.style.Theme_TvPlayer_Dialog)
        var firstRow: View? = null
        event.candidates.forEach { candidate ->
            val row = layoutInflater.inflate(R.layout.item_options_menu_row, list, false)
            row.findViewById<TextView>(R.id.option_row_title).apply {
                text = candidate.displayLabel()
                maxLines = 2
            }
            row.setOnClickListener {
                dialog.dismiss()
                viewModel.applyManualCandidate(event.media, event.action, candidate)
            }
            list.addView(row)
            if (firstRow == null) firstRow = row
        }
        dialog.setContentView(content)
        dialog.setCanceledOnTouchOutside(true)
        dialog.setOnKeyListener { _, keyCode, eventKey ->
            if (keyCode == KeyEvent.KEYCODE_BACK && eventKey.action == KeyEvent.ACTION_UP) {
                dialog.dismiss()
                true
            } else {
                false
            }
        }
        dialog.setOnShowListener { firstRow?.requestFocus() }
        dialog.show()
    }

    private fun render(state: HomeUiState) {
        val statusText = when {
            state.scanning?.running == true ->
                getString(R.string.home_scanning, state.scanning.indexed)

            state.selectedDevice != null && state.devices.size > 1 ->
                getString(
                    R.string.home_device_label_multiple,
                    state.selectedDevice.friendlyName,
                    state.devices.size,
                )
            state.selectedDevice != null -> getString(R.string.home_device_label, state.selectedDevice.friendlyName)
            state.discovery == DeviceRepository.DiscoveryState.SEARCHING -> getString(R.string.home_searching)
            else -> getString(R.string.home_no_device)
        }
        // 封面/元数据等状态刷新也会触发 render；内容未变时跳过赋值，避免无谓的 requestLayout 打断网格布局。
        if (binding.homeStatus.text.toString() != statusText) binding.homeStatus.text = statusText
        val statusFocusable = state.devices.size > 1
        if (binding.homeStatus.isFocusable != statusFocusable) binding.homeStatus.isFocusable = statusFocusable
        if (binding.homeStatus.isClickable != statusFocusable) binding.homeStatus.isClickable = statusFocusable
        if (!shouldRebuildList(state)) return
        renderedState = state
        // 海量列表的索引/分组装配放到后台线程，避免主线程卡顿；被更新的装配取消时丢弃旧结果。
        buildGeneration++
        val generation = buildGeneration
        buildingList = true
        listBuildJob?.cancel()
        listBuildJob = uiScope.launch {
            val built = withContext(Dispatchers.Default) { HomeListBuilder.buildDetailed(state) }
            val items = built.items
            if (generation != buildGeneration) return@launch
            hiddenContentLocked = built.hasLockedHiddenGroup
            if (!hiddenContentLocked) resetAdultUnlockPresses()
            buildingList = false
            val queuedPatches = pendingPatches.toList()
            pendingPatches.clear()
            homeAdapter.submitList(items) {
                if (pendingScrollToUnlocked) {
                    pendingScrollToUnlocked = false
                    val unlockedIndex = homeAdapter.currentList
                        .indexOfFirst { it is HomeListItem.Header && it.hidden }
                    if (unlockedIndex >= 0) binding.homeGrid.smoothScrollToPosition(unlockedIndex)
                }
                // 滚动位置与初始焦点只在首屏内容就绪时处理一次；后续扫描进度、元数据刷新等状态更新
                // 不能重新提交列表或抢走焦点，否则正在上下浏览时黄色焦点框会被拉回旧卡片。
                if (initialContentHandled) return@submitList
                val hasCards = homeAdapter.currentList.any {
                    it is HomeListItem.Poster || it is HomeListItem.ContinueRow
                }
                if (!hasCards) return@submitList
                initialContentHandled = true
                if (savedScrollPosition > 0) {
                    binding.homeGrid.scrollToPosition(savedScrollPosition)
                } else {
                    binding.homeGrid.doOnLayout { selectFirstFocusable() }
                }
            }
            queuedPatches.forEach { homeAdapter.applyPatch(it) }
        }
    }

    /** 只有影响列表结构的字段变化时才重新装配列表；封面/元数据版本变化走局部补丁，扫描进度等变化不重建。 */
    private fun shouldRebuildList(state: HomeUiState): Boolean {
        val previous = renderedState ?: return true
        if (previous === state) return false
        if (previous.adultUnlocked != state.adultUnlocked) return true
        if (previous.allVideos !== state.allVideos) return true
        if (previous.groupOrder != state.groupOrder) return true
        if (previous.continueWatching !== state.continueWatching) return true
        if (previous.directoryTitles !== state.directoryTitles) return true
        if (previous.directoryParents !== state.directoryParents) return true
        if (previous.devices != state.devices) return true
        if (previous.discovery != state.discovery && state.allVideos.isEmpty()) return true
        // 列表为空时首页只显示一条说明行，其文案随扫描进度变化；已有影片快照后扫描进度不再重建列表，
        // 封面/元数据版本更新走局部补丁。
        if (previous.scanning != state.scanning) {
            return state.allVideos.isEmpty() && homeAdapter.currentList.none {
                it is HomeListItem.Poster || it is HomeListItem.ContinueRow
            }
        }
        return false
    }

    /**
     * 详情页左右键切换到同分组其他影片后返回：在主列表中定位该影片的海报，
     * 滚动使其进入视口并选中聚焦；未找到对应海报时保持原焦点。
     */
    private fun focusViewedMedia(mediaId: Long) {
        val position = homeAdapter.currentList.indexOfFirst {
            it is HomeListItem.Poster && it.media.id == mediaId
        }
        if (position < 0) return
        val grid = binding.homeGrid
        grid.stopScroll()
        grid.scrollToPosition(position)
        focusGridPositionWhenReady(position, FOCUS_POSITION_ATTEMPTS)
    }

    /** RecyclerView 滚动后目标条目可能尚未完成布局绑定，逐帧重试直到海报视图可聚焦。 */
    private fun focusGridPositionWhenReady(position: Int, attempts: Int) {
        val grid = binding.homeGrid
        val layoutManager = grid.layoutManager as? GridLayoutManager ?: return
        val itemView = layoutManager.findViewByPosition(position)
        if (itemView != null && focusFirstFocusableView(itemView)) return
        if (attempts <= 0) return
        grid.post {
            if (layoutManager.findViewByPosition(position) == null) grid.scrollToPosition(position)
            focusGridPositionWhenReady(position, attempts - 1)
        }
    }

    /** TV 焦点初始落在首个可聚焦条目（优先继续观看卡片），已有焦点时不抢焦点。 */
    private fun selectFirstFocusable() {
        if (binding.homeGrid.findFocus() != null) return
        val grid = binding.homeGrid
        for (i in 0 until grid.childCount) {
            val child = grid.getChildAt(i) ?: continue
            if (focusFirstFocusableView(child)) return
        }
    }

    private fun onLocalNetworkReady() {
        viewModel.startDiscovery()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_LOCAL_NETWORK) return
        val granted = grantResults.isNotEmpty() &&
            grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (granted) {
            onLocalNetworkReady()
        } else {
            Toast.makeText(this, R.string.home_network_permission_denied, Toast.LENGTH_LONG).show()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val manager = binding.homeGrid.layoutManager as? GridLayoutManager
        outState.putInt(KEY_SCROLL_POSITION, manager?.findFirstVisibleItemPosition() ?: 0)
    }

    override fun onStart() {
        super.onStart()
        miniPlayerHost.onStart()
    }

    override fun onResume() {
        super.onResume()
        miniPlayerHost.onResume()
        viewModel.onForeground()
        binding.homeGrid.post { homeAdapter.scrollContinueToStart() }
        // 从设置页返回时开关可能变化，立即应用或恢复默认背景。
        updateBackdropForFocusedMedia()
    }

    override fun onPause() {
        super.onPause()
        resetAdultUnlockPresses()
        lastBackPressAt = 0L
        miniPlayerHost.onPause()
    }

    override fun onStop() {
        super.onStop()
        viewModel.onBackground()
        miniPlayerHost.onStop()
    }

    override fun onDestroy() {
        if (scrollPaused) {
            scrollPaused = false
            container.coverEngine.setScrollPaused(false)
        }
        uiScope.cancel()
        super.onDestroy()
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

    private data class GroupSortEntry(val key: String, val title: String)

    private companion object {
        const val REQUEST_LOCAL_NETWORK = 1001
        const val KEY_SCROLL_POSITION = "scroll_position"

        /** 可见分组数量大于 1（至少 2 个分组）时才在选项菜单显示分组排序。 */
        const val MIN_GROUP_SORT_COUNT = 2
        /** 分组排序弹窗列表最多占屏幕高度的比例，超出后滚动。 */
        const val MAX_GROUP_SORT_HEIGHT_RATIO = 0.62f

        /** 列表底部连按几次下键后提示“继续按开启”，实际解锁还需再按的确认次数。 */
        const val ADULT_UNLOCK_HINT_PRESS_COUNT = 8
        const val ADULT_UNLOCK_CONFIRM_PRESS_COUNT = 4

        /** 相邻两次点按的最大间隔，超过即重新计数。 */
        const val ADULT_UNLOCK_PRESS_INTERVAL_MS = 1000L

        /** 首页退出确认：两次返回键的最大间隔。 */
        const val EXIT_BACK_INTERVAL_MS = 2000L

        /** 离屏条目缓存数量与预取数量：配合回收池降低 6 列网格快速滚动时的创建/绑定开销。 */
        const val ITEM_VIEW_CACHE_SIZE = 18
        const val PREFETCH_ITEM_COUNT = 12

        /** 详情页返回定位目标海报时等待其布局完成的最大逐帧重试次数。 */
        const val FOCUS_POSITION_ATTEMPTS = 12

        /** 首页选中影片背景：按缩小尺寸解码后模糊，避免整屏大图模糊的计算与内存开销。 */
        const val BACKDROP_LOAD_W = 480
        const val BACKDROP_LOAD_H = 270
        const val BACKDROP_PRIORITY = 1_000_000L
        const val BACKDROP_FADE_MS = 300L
        /** 背景图整体透明度：压低存在感，避免抢过前景海报与文字。 */
        const val BACKDROP_IMAGE_ALPHA = 0.45f
    }
}
