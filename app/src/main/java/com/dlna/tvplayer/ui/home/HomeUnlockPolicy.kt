package com.dlna.tvplayer.ui.home

/**
 * 首页隐藏目录下键连按解锁的触发判定（纯逻辑，便于单元测试）。
 *
 * 只有焦点落在海报网格第一列（最左列单列海报）时才计入解锁；
 * 整行标题、继续观看横排等整行条目虽然 spanIndex 为 0，但 spanSize 占满整行，不视为第一列。
 */
object HomeUnlockPolicy {

    fun isFirstColumn(spanIndex: Int, spanSize: Int): Boolean =
        spanSize == 1 && spanIndex == 0
}
