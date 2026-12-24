package com.dlna.tvplayer.metadata

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class MediaMetadataReviewTest {

    @Test
    fun `增量合并保留既有顺序并把新影评追加到末尾`() {
        val existing = listOf(
            MediaReview(author = "A", content = "第一条"),
            MediaReview(author = "B", content = "第二条"),
        )
        val incoming = listOf(
            MediaReview(author = "C", content = "第三条"),
            MediaReview(author = "D", content = " 第四条 "),
        )
        val merged = appendReviews(existing, incoming)
        assertEquals(listOf("第一条", "第二条", "第三条", "第四条"), merged.map { it.content })
        assertEquals(listOf("A", "B", "C", "D"), merged.map { it.author })
    }

    @Test
    fun `增量合并按正文去重并过滤空正文`() {
        val existing = listOf(MediaReview(author = "A", content = "已有 内容"))
        val incoming = listOf(
            MediaReview(author = "X", content = "已有内容"),
            MediaReview(author = "Y", content = "   "),
            MediaReview(author = "Z", content = "新的内容"),
            MediaReview(author = "Z2", content = "新的内容"),
        )
        val merged = appendReviews(existing, incoming)
        assertEquals(listOf("已有 内容", "新的内容"), merged.map { it.content })
        assertEquals(listOf("A", "Z"), merged.map { it.author })
    }

    @Test
    fun `增量合并达到上限后截断`() {
        val existing = (0 until MediaMetadata.MAX_REVIEWS - 1).map {
            MediaReview(author = "A", content = "旧$it")
        }
        val merged = appendReviews(
            existing,
            listOf(
                MediaReview(author = "B", content = "新增一"),
                MediaReview(author = "B", content = "新增二"),
            ),
        )
        assertEquals(MediaMetadata.MAX_REVIEWS, merged.size)
        assertEquals("新增一", merged.last().content)
    }

    @Test
    fun `影评游标与到底标记随元数据持久化`() {
        val dir = Files.createTempDirectory("meta-test").toFile()
        val file = File(dir, "meta.json")
        val meta = MediaMetadata(
            key = "k",
            title = "测试影片",
            reviews = listOf(MediaReview(author = "A", content = "正文")),
            doubanReviewCursor = 24,
            doubanReviewsExhausted = true,
            maoyanId = "123456",
            maoyanReviewCursor = 36,
            maoyanReviewsExhausted = true,
            reviewsExhausted = true,
        )
        assertTrue(meta.writeTo(file))
        val restored = MediaMetadata.readFrom(file)
        assertEquals(24, restored?.doubanReviewCursor)
        assertEquals(true, restored?.doubanReviewsExhausted)
        assertEquals("123456", restored?.maoyanId)
        assertEquals(36, restored?.maoyanReviewCursor)
        assertEquals(true, restored?.maoyanReviewsExhausted)
        assertEquals(true, restored?.reviewsExhausted)
        assertEquals("正文", restored?.reviews?.firstOrNull()?.content)

        val legacy = MediaMetadata(key = "k", title = "旧缓存").toJson()
        assertFalse(legacy.contains("doubanReviewCursor\":24"))
        dir.deleteRecursively()
    }
}
