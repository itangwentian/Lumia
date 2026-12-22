package com.dlna.tvplayer.subtitle

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleLanguagesTest {

    @Test
    fun `仅接受简中与中英双语候选`() {
        assertTrue(SubtitleLanguages.isAcceptable(candidate("zh-cn", "movie.chs.srt")))
        assertTrue(SubtitleLanguages.isAcceptable(candidate("ze", "movie.chs&eng.srt")))
        assertFalse(SubtitleLanguages.isAcceptable(candidate("zh-tw", "movie.cht.srt")))
        assertFalse(SubtitleLanguages.isAcceptable(candidate("en", "movie.en.srt")))
        assertFalse(SubtitleLanguages.isAcceptable(candidate(null, "movie.srt")))
    }

    @Test
    fun `双语候选排除明确繁体文件`() {
        assertFalse(SubtitleLanguages.isAcceptable(candidate("ze", "movie.zh-tw&eng.srt")))
        assertFalse(SubtitleLanguages.isAcceptable(candidate("ze", "movie.繁体&eng.srt")))
        assertTrue(SubtitleLanguages.isAcceptable(candidate("ze", "movie.中英双语.srt")))
        assertTrue(SubtitleLanguages.isAcceptable(candidate("ze", "movie.chs&cht&eng.srt")))
    }

    @Test
    fun `默认搜索只请求简中与双语`() {
        val url = OpenSubtitlesQuery.searchUrl("test")
        assertTrue(url.contains("languages=zh-cn,ze"))
    }

    private fun candidate(language: String?, fileName: String) =
        SubtitleCandidate("1", language, fileName, null, 0)
}
