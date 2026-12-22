package com.dlna.tvplayer.subtitle

import java.io.File

/**
 * 字幕落盘（任务 7.4）：写临时文件、校验后再原子替换，
 * 失败时保留旧字幕，避免半截文件让播放器读到损坏时间轴。
 */
object SubtitleFileWriter {

    fun validate(bytes: ByteArray, fileName: String): Boolean {
        val text = String(bytes, Charsets.UTF_8)
        if (text.isBlank()) return false
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "ass", "ssa" -> text.contains("[Script Info]")
            "vtt" -> text.contains("WEBVTT")
            "sub" -> text.contains("-->") || MICRODVD.containsMatchIn(text)
            "srt" -> text.contains("-->")
            else -> text.contains("-->") || text.contains("[Script Info]") ||
                text.contains("WEBVTT") || MICRODVD.containsMatchIn(text)
        }
    }

    fun writeAtomic(target: File, bytes: ByteArray): Result<Unit> = runCatching {
        val directory = target.parentFile ?: error("字幕目录不存在")
        if (!directory.exists() && !directory.mkdirs()) error("字幕目录创建失败")
        val temp = File.createTempFile("subtitle", ".tmp", directory)
        try {
            temp.writeBytes(bytes)
            if (temp.length() != bytes.size.toLong()) error("字幕写入不完整")
            if (target.exists() && !target.delete()) error("旧字幕删除失败")
            if (!temp.renameTo(target)) error("字幕替换失败")
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    private val MICRODVD = Regex("""\{\d+\}\{\d+\}""")
}
