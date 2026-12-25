package com.dlna.tvplayer.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistDirectoryPolicyTest {

    @Test
    fun `聚合索引目录标题忽略大小写与首尾空白`() {
        assertTrue(PlaylistDirectoryPolicy.isVirtualDirectoryTitle("All Video"))
        assertTrue(PlaylistDirectoryPolicy.isVirtualDirectoryTitle("  recently added videos "))
        assertFalse(PlaylistDirectoryPolicy.isVirtualDirectoryTitle("电影"))
        assertFalse(PlaylistDirectoryPolicy.isVirtualDirectoryTitle(null))
    }

    /** 聚合目录及其子树都不作为分组依据。 */
    @Test
    fun treatsVirtualSubtreeAsAggregate() {
        val titles = mapOf("1:2" to "Video", "1:2\$8" to "All Video", "1:2\$8\$1" to "子目录")
        val parents = mapOf("1:2\$8\$1" to "1:2\$8", "1:2\$8" to "1:2", "1:2" to "1:0")

        assertTrue(PlaylistDirectoryPolicy.isVirtualDirectoryKey("1:2\$8\$1", titles, parents))
        assertFalse(PlaylistDirectoryPolicy.isVirtualDirectoryKey("1:2", titles, parents))
    }

    @Test
    fun keepsRealDirectory() {
        val titles = mapOf("1:64" to "Browse Folders", "1:64\$1" to "电影")
        val parents = mapOf("1:64\$1" to "1:64", "1:64" to "1:0")

        assertFalse(PlaylistDirectoryPolicy.isVirtualDirectoryKey("1:64\$1", titles, parents))
    }
}
