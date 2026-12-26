package com.dlna.tvplayer.subtitle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleFileNameTest {

    @Test
    fun `单集标题不混入剧名或年份且保留发布标签`() {
        val query = SubtitleFileName.parse("Example.Show.S03E07.Return.to.1999.1080p.BluRay.mkv")
        assertEquals("Example Show", query.title)
        assertTrue(query.aliases.isEmpty())
        assertEquals(null, query.year)
        assertEquals(3, query.season)
        assertEquals(7, query.episode)
        assertTrue("1080p" in query.releaseTags)
        assertTrue("bluray" in query.releaseTags)
    }

    @Test
    fun `季集号在开头时保留后置剧名`() {
        assertEquals("Example Show", SubtitleFileName.parse("S01E02.Example.Show.mkv").title)
    }

    @Test
    fun `中英混合剧集提取别名与季集`() {
        val query = SubtitleFileName.parse("绝命毒师.Breaking.Bad.S02E03.1080p.mkv")
        assertEquals("绝命毒师", query.title)
        assertEquals(listOf("Breaking Bad"), query.aliases)
        assertEquals(2, query.season)
        assertEquals(3, query.episode)
        assertTrue("1080p" in query.releaseTags)
    }

    @Test
    fun `英文片名保留发行标签与年份`() {
        val query = SubtitleFileName.parse("The.Stage.2025.2160p.WEB-DL.DV.H265.mkv")
        assertEquals("The Stage", query.title)
        assertEquals(2025, query.year)
        assertTrue("2160p" in query.releaseTags)
        assertTrue("webdl" in query.releaseTags)
        assertTrue("dv" in query.releaseTags)
    }

    @Test
    fun `中文集号从文件名提取`() {
        val query = SubtitleFileName.parse("三体/第03集.mp4")
        assertEquals("三体", query.title)
        assertEquals(3, query.episode)
        assertEquals(null, query.season)
    }

    @Test
    fun `数字片名不被误判为年份`() {
        val query = SubtitleFileName.parse("1917.2019.1080p.BluRay.mkv")
        assertEquals("1917", query.title)
        assertEquals(2019, query.year)
        assertTrue("bluray" in query.releaseTags)
    }

    @Test
    fun `多词片名与年份分离`() {
        val query = SubtitleFileName.parse("2001.A.Space.Odyssey.1968.1080p.mkv")
        assertEquals("2001 A Space Odyssey", query.title)
        assertEquals(1968, query.year)
    }

    @Test
    fun `纯集号文件用父目录补剧名`() {
        val query = SubtitleFileName.parse("03.mkv", parentFolder = "三体")
        assertEquals("三体", query.title)
        assertEquals(3, query.episode)
    }

    @Test
    fun `年份后的发布组与音频声道标签不混入片名`() {
        val zootopia = SubtitleFileName.parse(
            "Zootopia.2016.2160p.BluRay.x264.8bit.SDR.TrueHD.7.1.Atmos-SWTYBLZ.mkv",
        )
        assertEquals("Zootopia", zootopia.title)
        assertEquals(2016, zootopia.year)
        assertTrue("sdr" in zootopia.releaseTags)
        assertTrue("truehd" in zootopia.releaseTags)
        assertTrue("atmos" in zootopia.releaseTags)

        val graduate = SubtitleFileName.parse("The.Graduate.1967.REMASTERED.1080p.BluRay.X264-AMIABLE.mkv")
        assertEquals("The Graduate", graduate.title)
        assertEquals(1967, graduate.year)
    }

    @Test
    fun `无年份文件名在首个发行标签处截断片名`() {
        val query = SubtitleFileName.parse("Zootopia.2160p.BluRay.x264-SWTYBLZ.mkv")
        assertEquals("Zootopia", query.title)
        assertEquals(null, query.year)
    }

    @Test
    fun `字幕文件名语言与格式标签被剔除`() {
        val query = SubtitleFileName.parse("The.Stage.2025.zh-CN.srt")
        assertEquals("The Stage", query.title)
        assertEquals(2025, query.year)
    }

    @Test
    fun `集数缩写不作为扩展名剔除`() {
        val query = SubtitleFileName.parse("胜者即是正义 Legal.High.Ep01")
        assertEquals("胜者即是正义", query.title)
        assertEquals(listOf("Legal High"), query.aliases)
        assertEquals(1, query.episode)
    }

    @Test
    fun `全方括号命名提取片名与季集并忽略发布组标签`() {
        val query = SubtitleFileName.parse(
            "[APPLE51320&KUNO-DIY][RAW][リーガル.ハイ2 2013 BD-BOX(Legal High2)][TV-ep01][BDRIP][1080P][X264-10bit_FLAC]",
        )
        assertEquals("リーガル ハイ", query.title)
        assertEquals(2013, query.year)
        assertEquals(2, query.season)
        assertEquals(1, query.episode)
    }
}
