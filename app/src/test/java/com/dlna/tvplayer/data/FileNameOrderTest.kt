package com.dlna.tvplayer.data

import org.junit.Assert.assertEquals
import org.junit.Test

class FileNameOrderTest {

    @Test
    fun `数字段按数值升序而不是字典序`() {
        val names = listOf("剧名.第10集", "剧名.第2集", "剧名.第1集", "剧名.第20集")
        assertEquals(
            listOf("剧名.第1集", "剧名.第2集", "剧名.第10集", "剧名.第20集"),
            names.sortedWith(FileNameOrder.comparatorOf { it }),
        )
    }

    @Test
    fun `字母与数字混合的季集编号按数值比较`() {
        val names = listOf("Show.S01E10", "Show.S01E2", "Show.S01E1", "show.s01e3")
        assertEquals(
            listOf("Show.S01E1", "Show.S01E2", "show.s01e3", "Show.S01E10"),
            names.sortedWith(FileNameOrder.comparatorOf { it }),
        )
    }

    @Test
    fun `前导零不影响数值顺序且顺序稳定`() {
        assertEquals(true, FileNameOrder.compare("E01", "E1") < 0)
        assertEquals(true, FileNameOrder.compare("E002", "E10") < 0)
        assertEquals(0, FileNameOrder.compare("同名", "同名"))
    }
}
