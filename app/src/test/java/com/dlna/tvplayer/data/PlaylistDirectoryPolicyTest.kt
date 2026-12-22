package com.dlna.tvplayer.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaylistDirectoryPolicyTest {

    private fun media(
        id: Long,
        deviceId: Long = 1L,
        parentId: String,
        resourceUrl: String? = "http://nas/$id.mp4",
    ) = StoredMedia(
        id = id,
        deviceId = deviceId,
        objectId = "o$id",
        parentId = parentId,
        title = "t$id",
        isContainer = false,
        upnpClass = "object.item.videoItem",
        date = null,
        durationMs = null,
        resolution = null,
        sizeBytes = null,
        resourceUrl = resourceUrl,
        albumArtUrl = null,
        scanGeneration = 1L,
    )

    /** 聚合目录（All Video）中的播放行应解析到同一资源的真实目录。 */
    @Test
    fun resolvesRealDirectoryFromAggregateCandidate() {
        val titles = mapOf(
            "1:2" to "Video",
            "1:2\$8" to "All Video",
            "1:64" to "Browse Folders",
            "1:64\$1" to "电影",
        )
        val parents = mapOf("1:2\$8" to "1:2", "1:2" to "1:0", "1:64\$1" to "1:64", "1:64" to "1:0")
        val current = media(1, parentId = "2\$8")
        val realCopy = media(2, parentId = "64\$1")

        val resolved = PlaylistDirectoryPolicy.resolveRealParentId(
            1L,
            listOf(current, realCopy),
            titles,
            parents,
        )

        assertEquals("64\$1", resolved)
    }

    /** 多个真实目录候选时优先有标题、层级更浅的目录。 */
    @Test
    fun prefersNamedShallowerDirectory() {
        val titles = mapOf(
            "1:2" to "Video",
            "1:2\$15" to "Folders",
            "1:2\$15\$1" to "电影",
            "1:64" to "Browse Folders",
            "1:64\$1" to "电影",
        )
        val parents = mapOf(
            "1:2\$15\$1" to "1:2\$15",
            "1:2\$15" to "1:2",
            "1:2" to "1:0",
            "1:64\$1" to "1:64",
            "1:64" to "1:0",
        )
        val deepCopy = media(1, parentId = "2\$15\$1")
        val shallowCopy = media(2, parentId = "64\$1")

        val resolved = PlaylistDirectoryPolicy.resolveRealParentId(
            1L,
            listOf(deepCopy, shallowCopy),
            titles,
            parents,
        )

        assertEquals("64\$1", resolved)
    }

    /** 只有聚合目录候选时返回 null，不回退到聚合目录展示整库内容。 */
    @Test
    fun returnsNullWhenOnlyAggregateDirectoriesExist() {
        val titles = mapOf("1:2" to "Video", "1:2\$8" to "All Video")
        val parents = mapOf("1:2\$8" to "1:2", "1:2" to "1:0")

        val resolved = PlaylistDirectoryPolicy.resolveRealParentId(
            1L,
            listOf(media(1, parentId = "2\$8")),
            titles,
            parents,
        )

        assertNull(resolved)
    }

    /** 普通真实目录保持不变。 */
    @Test
    fun keepsRealDirectory() {
        val titles = mapOf("1:64" to "Browse Folders", "1:64\$1" to "电影")
        val parents = mapOf("1:64\$1" to "1:64", "1:64" to "1:0")

        val resolved = PlaylistDirectoryPolicy.resolveRealParentId(
            1L,
            listOf(media(1, parentId = "64\$1")),
            titles,
            parents,
        )

        assertEquals("64\$1", resolved)
    }

    /** 聚合目录子树中的目录同样不视为真实目录。 */
    @Test
    fun treatsVirtualSubtreeAsAggregate() {
        val titles = mapOf("1:2" to "Video", "1:2\$8" to "All Video", "1:2\$8\$1" to "子目录")
        val parents = mapOf("1:2\$8\$1" to "1:2\$8", "1:2\$8" to "1:2", "1:2" to "1:0")

        val resolved = PlaylistDirectoryPolicy.resolveRealParentId(
            1L,
            listOf(media(1, parentId = "2\$8\$1")),
            titles,
            parents,
        )

        assertNull(resolved)
    }
}
