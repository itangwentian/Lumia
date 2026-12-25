package com.dlna.tvplayer.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaSchemaTest {

    @Test
    fun `数据库版本与清理阈值符合持久化策略`() {
        assertEquals(10, MediaSchema.VERSION)
        assertEquals(50, MediaSchema.CACHE_MISS_CLEANUP_THRESHOLD)
    }

    @Test
    fun `v9 升级只新增未命中计数表且不删除封面数据`() {
        val sql = MediaSchema.cacheMissMigration(8)
        assertNotNull(sql)
        assertTrue(sql!!.contains(MediaSchema.TABLE_CACHE_MISSES))
        assertFalse(sql.contains("DELETE", ignoreCase = true))
        assertFalse(sql.contains("DROP", ignoreCase = true))
        assertFalse(Regex("\\bcovers\\b").containsMatchIn(sql))
        assertNull(MediaSchema.cacheMissMigration(9))
    }

    @Test
    fun `封面索引不依赖媒体表外键因而重扫不会级联删除`() {
        assertFalse(MediaSchema.CREATE_COVERS.contains("REFERENCES", ignoreCase = true))
    }

    @Test
    fun `封面索引包含横版图与整帧签名字段`() {
        assertTrue(MediaSchema.CREATE_COVERS.contains("landscape_file_name"))
        assertTrue(MediaSchema.CREATE_COVERS.contains("frame_signature"))
    }
}
