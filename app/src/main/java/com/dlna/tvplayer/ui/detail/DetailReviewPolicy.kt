package com.dlna.tvplayer.ui.detail

import com.dlna.tvplayer.metadata.MediaReview

/** 影评网格中的方向移动。 */
enum class ReviewMove { UP, DOWN, LEFT, RIGHT }

/**
 * 影评瀑布流的纯逻辑规则：两列排版下的按键移动、列归属、稳定评论 ID 与去重合并。
 * 焦点由页面持有，网格只按选中索引滚动与高亮，规则集中在这里便于单元测试。
 */
object DetailReviewPolicy {

    /** 向上离开网格回到详情页。 */
    const val LEAVE_GRID = -1

    /** 卡片所在列：偶数为左列，奇数为右列。 */
    fun columnOf(index: Int): Int = index and 1

    /**
     * 按按键契约计算新的选中索引。
     * 按索引交替分列：左右在同索引行内切换列；上下跨两行移动，
     * 首行向上返回 [LEAVE_GRID]（回到详情），没有下一行时停在当前卡片。
     */
    fun move(index: Int, move: ReviewMove, count: Int): Int {
        if (count <= 0) return if (move == ReviewMove.UP) LEAVE_GRID else 0
        val current = index.coerceIn(0, count - 1)
        return when (move) {
            ReviewMove.UP -> if (current < 2) LEAVE_GRID else current - 2
            ReviewMove.DOWN -> if (current + 2 < count) current + 2 else current
            ReviewMove.LEFT -> if (current % 2 == 1) current - 1 else current
            ReviewMove.RIGHT -> if (current % 2 == 0 && current + 1 < count) current + 1 else current
        }
    }

    /** 稳定的评论标识：来源、作者、时间与正文一致时视为同一条，用于分页追加时去重。 */
    fun stableId(review: MediaReview): String {
        val raw = buildString {
            append(review.source.trim()).append('|')
            append(review.author.trim()).append('|')
            append(review.time.orEmpty().trim()).append('|')
            append(review.content.trim())
        }
        return raw.hashCode().toUInt().toString(16)
    }

    /** 合并影评：保留已有顺序，同 ID 用新内容覆盖，追加新的条目，过滤空正文。 */
    fun mergeReviews(existing: List<MediaReview>, incoming: List<MediaReview>): List<MediaReview> {
        val merged = LinkedHashMap<String, MediaReview>()
        (existing + incoming).forEach { review ->
            val normalized = review.copy(content = review.content.trim())
            if (normalized.content.isEmpty()) return@forEach
            merged[stableId(normalized)] = normalized
        }
        return merged.values.toList()
    }

    /** 片名过长时缩小字号：返回设计稿像素（1920 宽基准，100/84/64），按 CJK 记 2、其他字符记 1 估算宽度。 */
    fun titleDesignSizePx(title: String): Int {
        val width = title.sumOf { if (it.isCjk()) 2 else 1 }
        return when {
            width <= 16 -> 100
            width <= 26 -> 84
            else -> 64
        }
    }

    private fun Char.isCjk(): Boolean =
        code in 0x3400..0x9FFF || code in 0x3040..0x30FF || code in 0xAC00..0xD7AF
}
