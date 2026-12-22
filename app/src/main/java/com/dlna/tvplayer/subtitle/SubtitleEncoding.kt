package com.dlna.tvplayer.subtitle

import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/** 解码结果：文本 + 实际使用的字符集，便于日志与界面提示。 */
data class DecodedSubtitle(val text: String, val charset: String, val hadBom: Boolean)

/**
 * 字幕编码识别与转码（任务 7.5）。
 * 顺序：BOM → 严格 UTF-8 → 严格 GB18030 → ISO-8859-1 兜底；
 * 写出时统一转为 UTF-8，保证播放器直接按 UTF-8 渲染中文不乱码。
 */
object SubtitleEncoding {

    private val UTF8_BOM = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
    private val UTF16_LE_BOM = byteArrayOf(0xFF.toByte(), 0xFE.toByte())
    private val UTF16_BE_BOM = byteArrayOf(0xFE.toByte(), 0xFF.toByte())

    fun decode(bytes: ByteArray): DecodedSubtitle {
        if (startsWith(bytes, UTF8_BOM)) {
            return DecodedSubtitle(decodeStrict(bytes.copyOfRange(3, bytes.size), "UTF-8") ?: "", "UTF-8", true)
        }
        if (startsWith(bytes, UTF16_LE_BOM)) {
            return DecodedSubtitle(decodeStrict(bytes.copyOfRange(2, bytes.size), "UTF-16LE") ?: "", "UTF-16LE", true)
        }
        if (startsWith(bytes, UTF16_BE_BOM)) {
            return DecodedSubtitle(decodeStrict(bytes.copyOfRange(2, bytes.size), "UTF-16BE") ?: "", "UTF-16BE", true)
        }

        decodeStrict(bytes, "UTF-8")?.let { return DecodedSubtitle(it, "UTF-8", false) }
        val gb = decodeStrict(bytes, "GB18030")
        val big5 = decodeStrict(bytes, "Big5")
        if (gb != null && big5 != null) {
            // GB18030 与 Big5 的字节范围高度重叠，用常用字命中率判断哪一种解码更可信。
            val gbScore = cjkHitScore(gb, SIMPLIFIED_COMMON)
            val big5Score = cjkHitScore(big5, TRADITIONAL_COMMON)
            return if (big5Score > gbScore + 20) {
                DecodedSubtitle(big5, "Big5", false)
            } else {
                DecodedSubtitle(gb, "GB18030", false)
            }
        }
        gb?.let { return DecodedSubtitle(it, "GB18030", false) }
        big5?.let { return DecodedSubtitle(it, "Big5", false) }
        return DecodedSubtitle(decodeLenient(bytes, "ISO-8859-1"), "ISO-8859-1", false)
    }

    /** 把任意编码的字幕内容标准化为 UTF-8 字节，返回 (字节, 字符集)。 */
    fun normalizeToUtf8(bytes: ByteArray): Pair<ByteArray, String> {
        val decoded = decode(bytes)
        val utf8 = decoded.text.toByteArray(Charsets.UTF_8)
        return utf8 to decoded.charset
    }

    private fun decodeStrict(bytes: ByteArray, charsetName: String): String? =
        runCatching {
            val decoder = Charset.forName(charsetName).newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        }.getOrNull()

    private fun decodeLenient(bytes: ByteArray, charsetName: String): String =
        runCatching { String(bytes, Charset.forName(charsetName)) }.getOrDefault("")

    private fun startsWith(bytes: ByteArray, prefix: ByteArray): Boolean {
        if (bytes.size < prefix.size) return false
        for (i in prefix.indices) {
            if (bytes[i] != prefix[i]) return false
        }
        return true
    }

    /** 常用汉字命中率（0–100），用于区分 GB18030 与 Big5 两种可能都解码成功的字节流。 */
    private fun cjkHitScore(text: String, common: Set<Char>): Int {
        var cjkCount = 0
        var hit = 0
        for (ch in text) {
            if (ch in CJK_RANGE) {
                cjkCount++
                if (ch in common) hit++
            }
        }
        return if (cjkCount == 0) 0 else hit * 100 / cjkCount
    }

    private val CJK_RANGE = '\u4E00'..'\u9FFF'

    private val SIMPLIFIED_COMMON = (
        "的一是不了人我在有他这为之大来以个中上们到说国和地也子时道出而要于就下得可你年生自会那后能对着事其里所去行过家十用发天如然作方成者多日都三小军二无同么经法当起与好看学进种将还分此心前面又定见只主没公从" +
            "文字幕测试档案体简视频播放下载文件时间片名导演演员剧集电视电影音乐声音画质高清网络地址服务器设备媒体目录列表搜索选择确认返回设置帮助信息错误成功完成开始结束暂停停止快进快退音量静音全屏退出菜单主页收藏喜欢推荐最新热门评分评论简介详情介绍内容类型地区年份语言分类排行历史记录缓存清理字幕校准偏移延迟提前延后重置保存删除编辑添加手动刷新扫描设备连接断开"
        ).toSet()

    private val TRADITIONAL_COMMON = (
        "的一是不了人我在有他這為之大來以個中上們到說國和地也子時道出而要於就下得可你年生自會那後能對著事其裡所去行過家十用發天如然作方成者多日都三小軍二無同麼經法當起與好看學進種將還分此心前面又定見只主沒公從" +
            "文字幕測試檔案體繁簡視頻播放下載文件時間片名導演演員劇集電視電影音樂聲音畫質高清網絡地址服務器設備媒體目錄列表搜索選擇確認返回設置幫助信息錯誤成功完成開始結束暫停停止快進快退音量靜音全屏退出菜單主頁收藏喜歡推薦最新熱門評分評論簡介詳情介紹內容類型地區年份語言分類排行歷史記錄緩存清理字幕校準偏移延遲提前延後重置保存刪除編輯添加手動刷新掃描設備連接斷開"
        ).toSet()
}
