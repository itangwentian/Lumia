package com.dlna.tvplayer.ui.home

import com.dlna.tvplayer.data.ContinueItem
import com.dlna.tvplayer.data.StoredMedia
import com.dlna.tvplayer.data.WatchState
import com.dlna.tvplayer.dlna.DeviceRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeListBuilderTest {

    private fun video(
        id: Long,
        title: String,
        date: String? = null,
        durationMs: Long? = 3_600_000L,
        parentId: String = "0",
        deviceId: Long = 1,
        resourceUrl: String = "http://192.168.1.10/media/$id.mkv",
        upnpClass: String? = "object.item.videoItem",
    ) = StoredMedia(
        id = id,
        deviceId = deviceId,
        objectId = "obj$id",
        parentId = parentId,
        title = title,
        isContainer = false,
        upnpClass = upnpClass,
        date = date,
        durationMs = durationMs,
        resolution = "1920x1080",
        sizeBytes = 1_000_000L,
        resourceUrl = resourceUrl,
        albumArtUrl = null,
        scanGeneration = 1,
    )

    private fun state(
        devices: List<String> = emptyList(),
        discovery: DeviceRepository.DiscoveryState = DeviceRepository.DiscoveryState.READY,
        all: List<StoredMedia> = emptyList(),
        directories: Map<String, String> = emptyMap(),
        directoryParents: Map<String, String> = emptyMap(),
        continueItems: List<ContinueItem> = emptyList(),
        scanning: ScanProgress? = null,
        adultUnlocked: Boolean = false,
        groupOrder: List<String> = emptyList(),
    ) = HomeUiState(
        discovery = discovery,
        devices = devices.map { name ->
            com.dlna.tvplayer.dlna.DlnaDevice(
                udn = "uuid:$name",
                friendlyName = name,
                descriptionUrl = "http://192.168.1.10:8200/rootDesc.xml",
                controlUrl = "http://192.168.1.10:8200/upnp/control/cd",
            )
        },
        scanning = scanning,
        continueWatching = continueItems,
        allVideos = all,
        directoryTitles = directories,
        directoryParents = directoryParents,
        adultUnlocked = adultUnlocked,
        groupOrder = groupOrder,
    )

    @Test
    fun `有继续观看时位于首屏且先于目录分组`() {
        val items = HomeListBuilder.build(
            state(
                devices = listOf("NAS"),
                all = listOf(video(2, "B", parentId = "10")),
                directories = mapOf("1:10" to "电影"),
                continueItems = listOf(ContinueItem(video(1, "A"), WatchState(1, 600_000, 3_600_000, 1000))),
            ),
        )
        assertTrue(items[0] is HomeListItem.Header)
        assertEquals("继续观看", (items[0] as HomeListItem.Header).title)
        assertTrue(items[1] is HomeListItem.ContinueRow)
        assertEquals("电影", (items[2] as HomeListItem.Header).title)
        assertTrue(items[3] is HomeListItem.Poster)
    }

    @Test
    fun `整体按目录分组且每部影片只出现一次`() {
        val items = HomeListBuilder.build(
            state(
                devices = listOf("NAS"),
                all = listOf(
                    video(1, "A", parentId = "10"),
                    video(2, "B", parentId = "11"),
                    video(3, "C", parentId = "10"),
                ),
                directories = mapOf("1:10" to "电影", "1:11" to "电视剧"),
            ),
        )
        val headers = items.filterIsInstance<HomeListItem.Header>()
        assertEquals(listOf("电影", "电视剧"), headers.map { it.title })
        // 同一目录的影片合并到同一组，组顺序按首次出现，组内保持原排序
        val sequence = items.map {
            when (it) {
                is HomeListItem.Header -> "H:${it.title}"
                is HomeListItem.Poster -> "P:${it.media.id}"
                else -> "O"
            }
        }
        assertEquals(listOf("H:电影", "P:1", "P:3", "H:电视剧", "P:2"), sequence)
        val posters = items.filterIsInstance<HomeListItem.Poster>()
        assertEquals(3, posters.map { it.media.id }.distinct().size)
    }

    @Test
    fun `分组内按文件名自然升序排列剧集且不受日期影响`() {
        val titles = listOf(
            "请回答1988.第10集", "请回答1988.第2集", "请回答1988.第20集", "请回答1988.第1集",
            "请回答1988.第11集", "请回答1988.第3集", "请回答1988.第19集", "请回答1988.第4集",
            "请回答1988.第12集", "请回答1988.第5集", "请回答1988.第18集", "请回答1988.第6集",
            "请回答1988.第13集", "请回答1988.第7集", "请回答1988.第17集", "请回答1988.第8集",
            "请回答1988.第14集", "请回答1988.第9集", "请回答1988.第16集", "请回答1988.第15集",
        )
        val all = titles.mapIndexed { index, title ->
            video(index + 1L, title, date = "2024-01-${(20 - index).toString().padStart(2, '0')}", parentId = "10")
        }
        val group = HomeListBuilder.directoryGroups(
            state(
                all = all,
                directories = mapOf("1:10" to "请回答1988"),
            ),
        ).single()
        assertEquals((1..20).map { "请回答1988.第${it}集" }, group.videos.map { it.title })
    }

    @Test
    fun `根目录与缺失目录名使用兜底标题`() {
        val items = HomeListBuilder.build(
            state(
                devices = listOf("NAS"),
                all = listOf(
                    video(1, "A", parentId = "0"),
                    video(2, "B", parentId = "99"),
                ),
            ),
        )
        val headers = items.filterIsInstance<HomeListItem.Header>()
        assertEquals(listOf("根目录", "未分类"), headers.map { it.title })
    }

    @Test
    fun `不超过4个视频的目录并入父目录并保持首次出现顺序`() {
        val groups = HomeListBuilder.directoryGroups(
            state(
                all = listOf(
                    video(1, "A", parentId = "11"),
                    video(2, "B", parentId = "10"),
                    video(3, "C", parentId = "12"),
                    video(4, "D", parentId = "12"),
                    video(5, "E", parentId = "12"),
                ),
                directories = mapOf("1:10" to "父目录", "1:11" to "子目录", "1:12" to "电影"),
                directoryParents = mapOf("1:11" to "1:10"),
            ),
        )
        assertEquals(listOf("header-dir-1:10", "header-dir-1:12"), groups.map { it.key })
        assertEquals(listOf("父目录", "电影"), groups.map { it.title })
        assertEquals(listOf(1L, 2L), groups[0].videos.map { it.id })
        assertEquals(listOf(3L, 4L, 5L), groups[1].videos.map { it.id })
    }

    @Test
    fun `合并后仍不超过4个继续向上一级合并`() {
        val groups = HomeListBuilder.directoryGroups(
            state(
                all = listOf(
                    video(1, "A", parentId = "11"),
                    video(2, "B", parentId = "10"),
                    video(3, "C", parentId = "12"),
                    video(4, "D", parentId = "12"),
                ),
                directories = mapOf("1:10" to "父目录", "1:11" to "子目录", "1:12" to "祖父目录"),
                directoryParents = mapOf("1:11" to "1:10", "1:10" to "1:12"),
            ),
        )
        val group = groups.single()
        assertEquals("header-dir-1:12", group.key)
        assertEquals("祖父目录", group.title)
        assertEquals(listOf(1L, 2L, 3L, 4L), group.videos.map { it.id })
    }

    @Test
    fun `中间父目录没有视频时继续向上合并`() {
        val groups = HomeListBuilder.directoryGroups(
            state(
                all = listOf(
                    video(1, "A", parentId = "11"),
                    video(2, "B", parentId = "12"),
                    video(3, "C", parentId = "12"),
                ),
                directories = mapOf("1:10" to "空父目录", "1:11" to "子目录", "1:12" to "祖父目录"),
                directoryParents = mapOf("1:11" to "1:10", "1:10" to "1:12"),
            ),
        )
        val group = groups.single()
        assertEquals("header-dir-1:12", group.key)
        assertEquals("祖父目录", group.title)
        assertEquals(listOf(1L, 2L, 3L), group.videos.map { it.id })
    }

    @Test
    fun `合并达到5个后不再向更上一级合并`() {
        val groups = HomeListBuilder.directoryGroups(
            state(
                all = listOf(
                    video(1, "A", parentId = "11"),
                    video(2, "B", parentId = "11"),
                    video(3, "C", parentId = "11"),
                    video(4, "D", parentId = "11"),
                    video(8, "E", parentId = "10"),
                    video(9, "F", parentId = "12"),
                    video(10, "G", parentId = "12"),
                    video(11, "H", parentId = "12"),
                    video(12, "I", parentId = "12"),
                    video(13, "J", parentId = "12"),
                    video(14, "K", parentId = "12"),
                ),
                directories = mapOf("1:10" to "父目录", "1:11" to "子目录", "1:12" to "祖父目录"),
                directoryParents = mapOf("1:11" to "1:10", "1:10" to "1:12"),
            ),
        )
        assertEquals(listOf("header-dir-1:10", "header-dir-1:12"), groups.map { it.key })
        assertEquals(listOf("祖父目录 - 父目录", "祖父目录"), groups.map { it.title })
        assertEquals(listOf(1L, 2L, 3L, 4L, 8L), groups[0].videos.map { it.id })
        assertEquals((9L..14L).toList(), groups[1].videos.map { it.id })
    }

    @Test
    fun `多个子目录合并后达到5个则停在父目录`() {
        val groups = HomeListBuilder.directoryGroups(
            state(
                all = listOf(
                    video(1, "A", parentId = "11"),
                    video(2, "B", parentId = "12"),
                    video(3, "C", parentId = "11"),
                    video(4, "D", parentId = "12"),
                    video(5, "E", parentId = "12"),
                ),
                directories = mapOf("1:10" to "父目录", "1:11" to "子目录甲", "1:12" to "子目录乙"),
                directoryParents = mapOf("1:11" to "1:10", "1:12" to "1:10", "1:10" to "1:0"),
            ),
        )
        val group = groups.single()
        assertEquals("header-dir-1:10", group.key)
        assertEquals("父目录", group.title)
        assertEquals((1L..5L).toList(), group.videos.map { it.id })
    }

    @Test
    fun `一级目录不超过4个保持独立且根目录影片单独成组`() {
        val groups = HomeListBuilder.directoryGroups(
            state(
                all = listOf(
                    video(1, "A", parentId = "10"),
                    video(2, "B", parentId = "0"),
                    video(3, "C", parentId = "0"),
                ),
                directories = mapOf("1:10" to "小目录"),
                directoryParents = mapOf("1:10" to "1:0"),
            ),
        )
        assertEquals(listOf("header-dir-1:10", "header-dir-1:0"), groups.map { it.key })
        assertEquals(listOf("小目录", "根目录"), groups.map { it.title })
        assertEquals(listOf(1L), groups[0].videos.map { it.id })
        assertEquals(listOf(2L, 3L), groups[1].videos.map { it.id })
    }

    @Test
    fun `按完整目录结构分组且深层目录超过4个时独立成组`() {
        val groups = HomeListBuilder.directoryGroups(
            state(
                all = (1L..8L).map { video(it, "D$it", parentId = "13") } +
                    (9L..16L).map { video(it, "S$it", parentId = "12") } +
                    video(17, "K", parentId = "10"),
                directories = mapOf(
                    "1:10" to "电影",
                    "1:11" to "动作",
                    "1:12" to "子分类",
                    "1:13" to "深层",
                ),
                directoryParents = mapOf(
                    "1:11" to "1:10",
                    "1:12" to "1:11",
                    "1:13" to "1:12",
                    "1:10" to "1:0",
                ),
            ),
        )
        assertEquals(
            listOf("header-dir-1:13", "header-dir-1:12", "header-dir-1:10"),
            groups.map { it.key },
        )
        assertEquals(
            listOf("电影 - 动作 - 子分类 - 深层", "电影 - 动作 - 子分类", "电影"),
            groups.map { it.title },
        )
        assertEquals((1L..8L).toList(), groups[0].videos.map { it.id })
        assertEquals((9L..16L).toList(), groups[1].videos.map { it.id })
        assertEquals(listOf(17L), groups[2].videos.map { it.id })
    }

    @Test
    fun `二级目录含深层影片后不超过4个并入一级目录`() {
        val groups = HomeListBuilder.directoryGroups(
            state(
                all = listOf(
                    video(1, "A", parentId = "12"),
                    video(2, "B", parentId = "11"),
                ),
                directories = mapOf("1:10" to "电影", "1:11" to "动作", "1:12" to "子分类"),
                directoryParents = mapOf("1:11" to "1:10", "1:12" to "1:11", "1:10" to "1:0"),
            ),
        )
        val group = groups.single()
        assertEquals("header-dir-1:10", group.key)
        assertEquals("电影", group.title)
        assertEquals(listOf(1L, 2L), group.videos.map { it.id })
    }

    @Test
    fun `隐藏目录位于深层时仍独立成组且固定在列表最下方`() {
        val groups = HomeListBuilder.directoryGroups(
            state(
                all = listOf(
                    video(1, "X", parentId = "12"),
                    video(2, "A", parentId = "11"),
                    video(3, "B", parentId = "11"),
                    video(4, "C", parentId = "11"),
                ),
                directories = mapOf("1:10" to "电影", "1:11" to "动作", "1:12" to "Adult"),
                directoryParents = mapOf("1:11" to "1:10", "1:12" to "1:11", "1:10" to "1:0"),
            ),
        )
        assertEquals(listOf("电影", "电影 - 动作 - Adult"), groups.map { it.title })
        assertEquals(listOf(2L, 3L, 4L), groups[0].videos.map { it.id })
        assertTrue(groups.last().hidden)
        assertEquals(listOf(1L), groups.last().videos.map { it.id })
    }

    @Test
    fun `隐藏子树内不超过4个的目录向隐藏父目录反复合并且不混入普通分组`() {
        val groups = HomeListBuilder.directoryGroups(
            state(
                all = listOf(
                    video(1, "A", parentId = "10"),
                    video(2, "B", parentId = "10"),
                    video(3, "C", parentId = "10"),
                    video(4, "D", parentId = "10"),
                    video(5, "E", parentId = "10"),
                    video(6, "X", parentId = "22"),
                    video(7, "Y", parentId = "21"),
                ),
                directories = mapOf(
                    "1:10" to "电影",
                    "1:20" to "Adult",
                    "1:21" to "演员",
                    "1:22" to "专辑",
                ),
                directoryParents = mapOf(
                    "1:20" to "1:10",
                    "1:21" to "1:20",
                    "1:22" to "1:21",
                ),
            ),
        )
        assertEquals(listOf("电影", "电影 - Adult"), groups.map { it.title })
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), groups[0].videos.map { it.id })
        assertEquals(listOf(6L, 7L), groups[1].videos.map { it.id })
        assertTrue(groups[1].hidden)
        assertEquals("header-dir-1:20", groups[1].key)
    }

    @Test
    fun `父目录父链存在环时不会死循环且影片不丢失`() {
        val groups = HomeListBuilder.directoryGroups(
            state(
                all = listOf(
                    video(1, "A", parentId = "10"),
                    video(2, "B", parentId = "11"),
                    video(3, "C", parentId = "12"),
                ),
                directories = mapOf("1:10" to "甲", "1:11" to "乙", "1:12" to "丙"),
                directoryParents = mapOf("1:10" to "1:11", "1:11" to "1:12", "1:12" to "1:10"),
            ),
        )
        assertEquals(listOf(1L, 2L, 3L), groups.flatMap { it.videos }.map { it.id }.sorted())
    }

    @Test
    fun `缺少上级目录信息时小目录保留自身分组`() {
        val groups = HomeListBuilder.directoryGroups(
            state(
                all = listOf(video(1, "A", parentId = "10")),
                directories = mapOf("1:10" to "单影片目录"),
            ),
        )
        val group = groups.single()
        assertEquals("header-dir-1:10", group.key)
        assertEquals("单影片目录", group.title)
    }

    @Test
    fun `All Video 聚合目录不参与分组且重复副本只在真实目录出现一次`() {
        val groups = HomeListBuilder.directoryGroups(
            state(
                all = listOf(
                    video(1, "A", parentId = "8", resourceUrl = "http://192.168.1.10/media/A.mkv"),
                    video(2, "A", parentId = "10", resourceUrl = "http://192.168.1.10/media/A.mkv"),
                    video(3, "B", parentId = "10"),
                    video(4, "C", parentId = "10"),
                    video(5, "D", parentId = "10"),
                    video(6, "E", parentId = "10"),
                    video(7, "F", parentId = "10"),
                    video(8, "G", parentId = "10"),
                    video(9, "H", parentId = "10"),
                ),
                directories = mapOf("1:8" to "All Video", "1:10" to "电影"),
                directoryParents = mapOf("1:8" to "1:2", "1:10" to "1:2"),
            ),
        )
        val group = groups.single()
        assertEquals("未分类 - 电影", group.title)
        assertEquals((2L..9L).toList(), group.videos.map { it.id })
    }

    @Test
    fun `同一影片在重复目录树中只保留有标题且层级更浅的目录`() {
        val groups = HomeListBuilder.directoryGroups(
            state(
                all = listOf(
                    video(1, "A", parentId = "2\$15\$1\$6", resourceUrl = "http://192.168.1.10/media/A.mkv"),
                    video(2, "A", parentId = "64\$1\$6", resourceUrl = "http://192.168.1.10/media/A.mkv"),
                    video(3, "B", parentId = "64\$1\$6"),
                    video(4, "C", parentId = "64\$1\$6"),
                    video(5, "D", parentId = "64\$1\$6"),
                    video(6, "E", parentId = "64\$1\$6"),
                    video(7, "F", parentId = "64\$1\$6"),
                    video(8, "G", parentId = "64\$1\$6"),
                    video(9, "H", parentId = "64\$1\$6"),
                ),
                directories = mapOf(
                    "1:2" to "Video",
                    "1:2\$15" to "Folders",
                    "1:2\$15\$1" to "合集",
                    "1:2\$15\$1\$6" to "精选",
                    "1:64" to "Browse Folders",
                    "1:64\$1" to "合集",
                    "1:64\$1\$6" to "精选",
                ),
                directoryParents = mapOf(
                    "1:2\$15\$1\$6" to "1:2\$15\$1",
                    "1:2\$15\$1" to "1:2\$15",
                    "1:2\$15" to "1:2",
                    "1:2" to "1:0",
                    "1:64\$1\$6" to "1:64\$1",
                    "1:64\$1" to "1:64",
                    "1:64" to "1:0",
                ),
            ),
        )
        val group = groups.single()
        assertEquals("header-dir-1:64\$1\$6", group.key)
        assertEquals("合集 - 精选", group.title)
        assertEquals((2L..9L).toList(), group.videos.map { it.id })
    }

    @Test
    fun `分组标题去掉 Browse Folders 入口容器`() {
        val groups = HomeListBuilder.directoryGroups(
            state(
                all = (1L..8L).map { video(it, "M$it", parentId = "64\$1\$6") },
                directories = mapOf(
                    "1:64" to "Browse Folders",
                    "1:64\$1" to "电影",
                    "1:64\$1\$6" to "Mosaic Japan",
                ),
                directoryParents = mapOf(
                    "1:64\$1\$6" to "1:64\$1",
                    "1:64\$1" to "1:64",
                    "1:64" to "1:0",
                ),
            ),
        )
        val group = groups.single()
        assertEquals("电影 - Mosaic Japan", group.title)
    }

    @Test
    fun `非视频条目不参与影片分组`() {
        val groups = HomeListBuilder.directoryGroups(
            state(
                all = listOf(
                    video(1, "A", parentId = "30", upnpClass = "object.item.imageItem.photo"),
                    video(2, "B", parentId = "10"),
                ),
                directories = mapOf("1:30" to "Screens", "1:10" to "电影"),
            ),
        )
        assertEquals(listOf("电影"), groups.map { it.title })
    }

    @Test
    fun `无记录时不出现继续观看分区`() {
        val items = HomeListBuilder.build(state(devices = listOf("NAS"), all = emptyList()))
        assertTrue(items.none { it is HomeListItem.ContinueRow })
        assertTrue(items.any { it is HomeListItem.Message })
    }

    @Test
    fun `发现中且无设备时提示正在查找`() {
        val items = HomeListBuilder.build(state(discovery = DeviceRepository.DiscoveryState.SEARCHING))
        val message = items.single() as HomeListItem.Message
        assertEquals("正在查找局域网媒体库", message.title)
    }

    @Test
    fun `超时无设备时给出排查提示`() {
        val items = HomeListBuilder.build(state(discovery = DeviceRepository.DiscoveryState.TROUBLESHOOT))
        val message = items.single() as HomeListItem.Message
        assertTrue(message.detail?.contains("AP 隔离") == true)
    }

    @Test
    fun `成人分组默认隐藏且解锁后固定在列表最下方`() {
        val all = listOf(
            video(1, "A", parentId = "10"),
            video(2, "B", parentId = "10"),
            video(3, "C", parentId = "10"),
            video(4, "X", parentId = "20"),
            video(5, "Y", parentId = "20"),
        )
        val directories = mapOf("1:10" to "电影", "1:20" to "Adult")

        val lockedState = state(all = all, directories = directories)
        val locked = HomeListBuilder.build(lockedState)
        assertEquals(listOf("电影"), locked.filterIsInstance<HomeListItem.Header>().map { it.title })
        assertTrue(locked.filterIsInstance<HomeListItem.Poster>().none { it.media.id >= 4 })
        assertTrue(HomeListBuilder.hasLockedHiddenGroup(lockedState))

        val unlockedState = state(all = all, directories = directories, adultUnlocked = true)
        val unlocked = HomeListBuilder.build(unlockedState)
        val headers = unlocked.filterIsInstance<HomeListItem.Header>()
        assertEquals(listOf("电影", "Adult"), headers.map { it.title })
        assertTrue(headers.last().hidden)
        assertTrue(HomeListBuilder.hasLockedHiddenGroup(lockedState))
        assertTrue(!HomeListBuilder.hasLockedHiddenGroup(unlockedState))
    }

    @Test
    fun `不区分大小写识别成人分组且小目录不会并入普通分组`() {
        val state = state(
            all = listOf(
                video(1, "A", parentId = "10"),
                video(2, "B", parentId = "10"),
                video(3, "C", parentId = "10"),
                video(4, "X", parentId = "20"),
            ),
            directories = mapOf("1:10" to "电影", "1:20" to "aDuLt"),
            directoryParents = mapOf("1:20" to "1:10"),
        )
        val groups = HomeListBuilder.directoryGroups(state)
        assertEquals(listOf("电影", "电影 - aDuLt"), groups.map { it.title })
        assertTrue(groups.last().hidden)
        assertEquals(listOf(4L), groups.last().videos.map { it.id })

        val locked = HomeListBuilder.build(state)
        assertEquals(listOf("电影"), locked.filterIsInstance<HomeListItem.Header>().map { it.title })
    }

    @Test
    fun `继续观看始终过滤成人分组影片`() {
        val adult = video(4, "X", parentId = "20")
        val normal = video(1, "A", parentId = "10")
        val continueItems = listOf(
            ContinueItem(normal, WatchState(1, 600_000, 3_600_000, 2000)),
            ContinueItem(adult, WatchState(2, 600_000, 3_600_000, 1000)),
        )
        val locked = HomeListBuilder.build(
            state(
                all = listOf(normal, adult),
                directories = mapOf("1:10" to "电影", "1:20" to "ADULT"),
                continueItems = continueItems,
            ),
        )
        val row = locked.filterIsInstance<HomeListItem.ContinueRow>().single()
        assertEquals(listOf(1L), row.items.map { it.media.id })

        val unlocked = HomeListBuilder.build(
            state(
                all = listOf(normal, adult),
                directories = mapOf("1:10" to "电影", "1:20" to "ADULT"),
                continueItems = continueItems,
                adultUnlocked = true,
            ),
        )
        val unlockedRow = unlocked.filterIsInstance<HomeListItem.ContinueRow>().single()
        assertEquals(listOf(1L), unlockedRow.items.map { it.media.id })
    }

    @Test
    fun `继续观看代表行落在聚合目录时仍按同地址隐藏副本过滤`() {
        val url = "http://192.168.1.10/media/secret.mkv"
        val aggregateCopy = video(1, "secret", parentId = "30", resourceUrl = url)
        val hiddenCopy = video(2, "secret", parentId = "20", resourceUrl = url)
        val normal = video(3, "A", parentId = "10")
        val items = HomeListBuilder.build(
            state(
                all = listOf(aggregateCopy, hiddenCopy, normal),
                directories = mapOf("1:10" to "电影", "1:20" to "ADULT", "1:30" to "All Video"),
                continueItems = listOf(
                    ContinueItem(aggregateCopy, WatchState(1, 600_000, 3_600_000, 2000)),
                    ContinueItem(normal, WatchState(3, 600_000, 3_600_000, 1000)),
                ),
            ),
        )
        val row = items.filterIsInstance<HomeListItem.ContinueRow>().single()
        assertEquals(listOf(3L), row.items.map { it.media.id })
    }

    @Test
    fun `同一影片的重复观看记录只保留最近一条`() {
        val first = video(1, "A", resourceUrl = "http://192.168.1.10/media/A.mkv")
        val copy = video(2, "A", resourceUrl = "http://192.168.1.10/media/A.mkv")
        val other = video(3, "B")
        val items = HomeListBuilder.build(
            state(
                continueItems = listOf(
                    ContinueItem(first, WatchState(1, 600_000, 3_600_000, 2000)),
                    ContinueItem(copy, WatchState(2, 900_000, 3_600_000, 3000)),
                    ContinueItem(other, WatchState(3, 600_000, 3_600_000, 1000)),
                ),
            ),
        )
        val row = items.filterIsInstance<HomeListItem.ContinueRow>().single()
        assertEquals(listOf(2L, 3L), row.items.map { it.media.id })
    }

    @Test
    fun `继续观看按最近播放时间倒序最新排在最左侧`() {
        val old = video(1, "A")
        val middle = video(2, "B")
        val latest = video(3, "C")
        val items = HomeListBuilder.build(
            state(
                continueItems = listOf(
                    ContinueItem(old, WatchState(1, 600_000, 3_600_000, 1000)),
                    ContinueItem(latest, WatchState(3, 600_000, 3_600_000, 3000)),
                    ContinueItem(middle, WatchState(2, 600_000, 3_600_000, 2000)),
                ),
            ),
        )
        val row = items.filterIsInstance<HomeListItem.ContinueRow>().single()
        assertEquals(listOf(3L, 2L, 1L), row.items.map { it.media.id })
    }

    @Test
    fun `继续观看最多显示10条且保留最近播放的记录`() {
        val continueItems = (1L..12L).map { id ->
            ContinueItem(video(id, "V$id"), WatchState(id, 600_000, 3_600_000, id * 1000))
        }
        val items = HomeListBuilder.build(state(continueItems = continueItems))
        val row = items.filterIsInstance<HomeListItem.ContinueRow>().single()
        assertEquals((12L downTo 3L).toList(), row.items.map { it.media.id })
    }

    @Test
    fun `分组播放列表跨目录合并小分组并按文件名排序`() {
        val all = listOf(
            video(1, "S2E2", parentId = "12"),
            video(2, "S1E2", parentId = "11"),
            video(3, "S2E1", parentId = "12"),
            video(4, "S1E1", parentId = "11"),
        )
        val directories = mapOf("1:1" to "剧集", "1:11" to "第一季", "1:12" to "第二季")
        val parents = mapOf("1:1" to "1:0", "1:11" to "1:1", "1:12" to "1:1")

        val playlist = HomeListBuilder.groupVideosOf(all, directories, parents, all[1])

        assertEquals(listOf(4L, 2L, 3L, 1L), playlist.map { it.id })
    }

    @Test
    fun `聚合目录播放行按资源地址归入所属分组`() {
        val real = listOf(
            video(1, "A", parentId = "10", resourceUrl = "http://nas/A.mkv"),
            video(2, "B", parentId = "10", resourceUrl = "http://nas/B.mkv"),
            video(3, "C", parentId = "10", resourceUrl = "http://nas/C.mkv"),
            video(4, "D", parentId = "10", resourceUrl = "http://nas/D.mkv"),
            video(5, "E", parentId = "20", resourceUrl = "http://nas/E.mkv"),
        )
        val aggregateCopy = video(99, "A", parentId = "2\$8", resourceUrl = "http://nas/A.mkv")
        val directories = mapOf(
            "1:2" to "Video",
            "1:2\$8" to "All Video",
            "1:10" to "电影",
            "1:20" to "纪录片",
        )
        val parents = mapOf("1:2" to "1:0", "1:2\$8" to "1:2", "1:10" to "1:0", "1:20" to "1:0")

        val playlist = HomeListBuilder.groupVideosOf(real + aggregateCopy, directories, parents, aggregateCopy)

        assertEquals(listOf(99L, 2L, 3L, 4L), playlist.map { it.id })
    }

    @Test
    fun `找不到所属分组时只返回当前影片`() {
        val aggregateCopy = video(99, "A", parentId = "2\$8", resourceUrl = "http://nas/A.mkv")
        val directories = mapOf("1:2" to "Video", "1:2\$8" to "All Video")
        val parents = mapOf("1:2" to "1:0", "1:2\$8" to "1:2")

        val playlist = HomeListBuilder.groupVideosOf(listOf(aggregateCopy), directories, parents, aggregateCopy)

        assertEquals(listOf(99L), playlist.map { it.id })
    }

    @Test
    fun `已保存的分组顺序优先展示且未排序的新分组排在后面`() {
        val all = listOf(
            1L, 2L, 3L, 4L, 5L,
            6L, 7L, 8L, 9L, 10L,
            11L, 12L, 13L, 14L, 15L,
        ).map { video(it, "V$it", parentId = if (it <= 5) "10" else if (it <= 10) "11" else "12") }
        val directories = mapOf("1:10" to "电影", "1:11" to "电视剧", "1:12" to "纪录片")

        val groups = HomeListBuilder.directoryGroups(
            state(
                all = all,
                directories = directories,
                groupOrder = listOf("header-dir-1:12", "header-dir-1:10"),
            ),
        )

        assertEquals(listOf("纪录片", "电影", "电视剧"), groups.map { it.title })
        assertEquals(listOf("header-dir-1:12", "header-dir-1:10", "header-dir-1:11"), groups.map { it.key })
        // 仅分组顺序变化，组内影片仍按文件名自然升序
        assertEquals((11L..15L).toList(), groups[0].videos.map { it.id })
    }

    @Test
    fun `隐藏分组解锁后按保存顺序参与排序且锁定时不出现在首页`() {
        val all = listOf(
            1L, 2L, 3L, 4L, 5L,
            6L, 7L, 8L, 9L, 10L,
            11L, 12L, 13L, 14L, 15L,
        ).map { video(it, "V$it", parentId = if (it <= 5) "10" else if (it <= 10) "11" else "20") }
        val directories = mapOf("1:10" to "电影", "1:11" to "电视剧", "1:20" to "Adult")
        val groupOrder = listOf("header-dir-1:20", "header-dir-1:10", "header-dir-1:11")

        val locked = HomeListBuilder.build(
            state(all = all, directories = directories, groupOrder = groupOrder),
        )
        assertEquals(
            listOf("电影", "电视剧"),
            locked.filterIsInstance<HomeListItem.Header>().map { it.title },
        )

        val unlocked = HomeListBuilder.build(
            state(all = all, directories = directories, groupOrder = groupOrder, adultUnlocked = true),
        )
        assertEquals(
            listOf("Adult", "电影", "电视剧"),
            unlocked.filterIsInstance<HomeListItem.Header>().map { it.title },
        )
        assertTrue(unlocked.filterIsInstance<HomeListItem.Header>().first().hidden)
    }
}
