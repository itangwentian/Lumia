package com.dlna.tvplayer.dlna

/**
 * ContentDirectory 分页遍历的终止规则：
 * 服务端 `TotalMatches` 不可信，因此同时用空页、重复页与页数上限兜底。
 */
class BrowsePager(
    private val loadPage: suspend (startIndex: Int, count: Int) -> BrowseResult,
    private val pageSize: Int = ContentDirectoryClient.PAGE_SIZE,
    private val maxPages: Int = MAX_PAGES,
) {

    /** @return 实际取得的条目总数。 */
    suspend fun collect(
        onPage: suspend (entries: List<DidlEntry>) -> Unit = {},
    ): Int {
        var startIndex = 0
        var total = 0
        var pages = 0
        var previousIds: Set<String> = emptySet()

        while (pages < maxPages) {
            val page = loadPage(startIndex, pageSize)
            pages++

            if (page.entries.isEmpty() || page.numberReturned <= 0) break

            val currentIds = page.entries.map { it.objectId }.toSet()
            if (currentIds.isNotEmpty() && currentIds == previousIds) break
            previousIds = currentIds

            onPage(page.entries)
            total += page.entries.size

            val advanced = if (page.numberReturned > 0) page.numberReturned else page.entries.size
            startIndex += advanced

            if (page.totalMatches > 0 && startIndex >= page.totalMatches) break
            if (currentIds.any { it.isEmpty() }) break
        }
        return total
    }

    companion object {
        /** 5000 条 / 50 条一页。 */
        const val MAX_PAGES = 100
    }
}
