package com.dlna.tvplayer.ui.detail

import com.dlna.tvplayer.metadata.MediaReview
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class DetailReviewPolicyTest {

    @Test
    fun `空列表向上回到详情，其余方向保持`() {
        assertEquals(DetailReviewPolicy.LEAVE_GRID, DetailReviewPolicy.move(0, ReviewMove.UP, 0))
        assertEquals(0, DetailReviewPolicy.move(0, ReviewMove.DOWN, 0))
        assertEquals(0, DetailReviewPolicy.move(0, ReviewMove.LEFT, 0))
        assertEquals(0, DetailReviewPolicy.move(0, ReviewMove.RIGHT, 0))
    }

    @Test
    fun `单条影评时方向键不越界`() {
        assertEquals(DetailReviewPolicy.LEAVE_GRID, DetailReviewPolicy.move(0, ReviewMove.UP, 1))
        assertEquals(0, DetailReviewPolicy.move(0, ReviewMove.DOWN, 1))
        assertEquals(0, DetailReviewPolicy.move(0, ReviewMove.LEFT, 1))
        assertEquals(0, DetailReviewPolicy.move(0, ReviewMove.RIGHT, 1))
    }

    @Test
    fun `三条影评时末行单卡与首行返回`() {
        assertEquals(1, DetailReviewPolicy.move(0, ReviewMove.RIGHT, 3))
        assertEquals(1, DetailReviewPolicy.move(1, ReviewMove.RIGHT, 3))
        assertEquals(0, DetailReviewPolicy.move(1, ReviewMove.LEFT, 3))
        // 瀑布流不换行：右列最后一张下面没有卡片，停在原地；左列可继续向下。
        assertEquals(1, DetailReviewPolicy.move(1, ReviewMove.DOWN, 3))
        assertEquals(2, DetailReviewPolicy.move(0, ReviewMove.DOWN, 3))
        assertEquals(2, DetailReviewPolicy.move(2, ReviewMove.DOWN, 3))
        assertEquals(0, DetailReviewPolicy.move(2, ReviewMove.UP, 3))
        assertEquals(DetailReviewPolicy.LEAVE_GRID, DetailReviewPolicy.move(1, ReviewMove.UP, 3))
    }

    @Test
    fun `六条影评时两列上下交替移动`() {
        val count = 6
        assertEquals(2, DetailReviewPolicy.move(0, ReviewMove.DOWN, count))
        assertEquals(3, DetailReviewPolicy.move(1, ReviewMove.DOWN, count))
        assertEquals(4, DetailReviewPolicy.move(2, ReviewMove.DOWN, count))
        assertEquals(5, DetailReviewPolicy.move(3, ReviewMove.DOWN, count))
        assertEquals(4, DetailReviewPolicy.move(4, ReviewMove.DOWN, count))
        assertEquals(5, DetailReviewPolicy.move(5, ReviewMove.DOWN, count))

        assertEquals(0, DetailReviewPolicy.move(2, ReviewMove.UP, count))
        assertEquals(1, DetailReviewPolicy.move(3, ReviewMove.UP, count))
        assertEquals(2, DetailReviewPolicy.move(4, ReviewMove.UP, count))
        assertEquals(3, DetailReviewPolicy.move(5, ReviewMove.UP, count))
        assertEquals(DetailReviewPolicy.LEAVE_GRID, DetailReviewPolicy.move(0, ReviewMove.UP, count))
        assertEquals(DetailReviewPolicy.LEAVE_GRID, DetailReviewPolicy.move(1, ReviewMove.UP, count))

        assertEquals(1, DetailReviewPolicy.move(0, ReviewMove.RIGHT, count))
        assertEquals(1, DetailReviewPolicy.move(1, ReviewMove.RIGHT, count))
        assertEquals(3, DetailReviewPolicy.move(2, ReviewMove.RIGHT, count))
        assertEquals(5, DetailReviewPolicy.move(4, ReviewMove.RIGHT, count))
        assertEquals(5, DetailReviewPolicy.move(5, ReviewMove.RIGHT, count))

        assertEquals(0, DetailReviewPolicy.move(1, ReviewMove.LEFT, count))
        assertEquals(2, DetailReviewPolicy.move(3, ReviewMove.LEFT, count))
        assertEquals(4, DetailReviewPolicy.move(5, ReviewMove.LEFT, count))
        assertEquals(0, DetailReviewPolicy.move(0, ReviewMove.LEFT, count))
    }

    @Test
    fun `奇数条影评时右列最后一卡向下停在原地`() {
        assertEquals(3, DetailReviewPolicy.move(3, ReviewMove.DOWN, 5))
        assertEquals(4, DetailReviewPolicy.move(4, ReviewMove.DOWN, 5))
        assertEquals(4, DetailReviewPolicy.move(2, ReviewMove.DOWN, 5))
        assertEquals(2, DetailReviewPolicy.move(4, ReviewMove.UP, 5))
        assertEquals(1, DetailReviewPolicy.move(3, ReviewMove.UP, 5))
        // 最后一卡在左列且无右侧邻居，右键保持。
        assertEquals(4, DetailReviewPolicy.move(4, ReviewMove.RIGHT, 5))
    }

    @Test
    fun `卡片按索引交替分列`() {
        assertEquals(0, DetailReviewPolicy.columnOf(0))
        assertEquals(1, DetailReviewPolicy.columnOf(1))
        assertEquals(0, DetailReviewPolicy.columnOf(2))
        assertEquals(1, DetailReviewPolicy.columnOf(3))
    }

    @Test
    fun `合并影评按稳定 ID 去重并保留已有顺序`() {
        val first = MediaReview(
            author = "南方信箱",
            content = "片头那声汽笛响了很久。",
            stars = 4,
            votes = 3,
            time = "2025-10-01",
            source = "豆瓣",
        )
        val firstUpdated = first.copy(votes = 9)
        val second = MediaReview(
            author = "不晚",
            content = "最动人的一场戏在厨房。",
            stars = 4,
            votes = 2,
            time = "2025-10-02",
            source = "猫眼",
        )
        val merged = DetailReviewPolicy.mergeReviews(listOf(first), listOf(firstUpdated, second, second))
        assertEquals(listOf(firstUpdated, second), merged)
    }

    @Test
    fun `合并时过滤空正文`() {
        val blank = MediaReview(author = "匿名", content = "   ")
        assertEquals(emptyList<MediaReview>(), DetailReviewPolicy.mergeReviews(emptyList(), listOf(blank)))
    }

    @Test
    fun `稳定评论 ID 对相同内容一致、对不同内容不同`() {
        val review = MediaReview(author = "A", content = "正文", time = "2025-01-01", source = "豆瓣")
        assertEquals(
            DetailReviewPolicy.stableId(review),
            DetailReviewPolicy.stableId(review.copy(content = " 正文 ")),
        )
        assertNotEquals(
            DetailReviewPolicy.stableId(review),
            DetailReviewPolicy.stableId(review.copy(content = "另一条")),
        )
    }

    @Test
    fun `长片名按显示宽度缩小字号`() {
        assertEquals(100, DetailReviewPolicy.titleDesignSizePx("雾海来信"))
        assertEquals(100, DetailReviewPolicy.titleDesignSizePx("Up"))
        assertEquals(84, DetailReviewPolicy.titleDesignSizePx("Letters from the Fog"))
        assertEquals(64, DetailReviewPolicy.titleDesignSizePx("Letters from the Fog and the Lighthouse"))
    }
}
