package com.dlna.tvplayer.ui.home

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeUnlockPolicyTest {

    @Test
    fun `第一列海报计入解锁`() {
        assertTrue(HomeUnlockPolicy.isFirstColumn(spanIndex = 0, spanSize = 1))
    }

    @Test
    fun `非第一列海报不计入解锁`() {
        assertFalse(HomeUnlockPolicy.isFirstColumn(spanIndex = 1, spanSize = 1))
        assertFalse(HomeUnlockPolicy.isFirstColumn(spanIndex = 5, spanSize = 1))
    }

    @Test
    fun `整行条目不视为第一列`() {
        assertFalse(HomeUnlockPolicy.isFirstColumn(spanIndex = 0, spanSize = HomeListBuilder.COLUMNS))
        assertFalse(HomeUnlockPolicy.isFirstColumn(spanIndex = 0, spanSize = 0))
    }
}
