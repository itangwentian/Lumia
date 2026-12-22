package com.dlna.tvplayer.subtitle

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream

data class ExtractedSubtitle(val fileName: String, val bytes: ByteArray)

/**
 * 字幕压缩包解包（任务 6.3 / 7.1 / 7.2）。
 * 支持 `.gz`、`.zip` 与纯文本；限制单文件 10MB、解压总量 30MB、条目数 50，
 * 拒绝路径穿越、嵌套压缩与伪装成字幕的 HTML。
 */
object SubtitleArchive {

    const val MAX_FILE_BYTES = 10 * 1024 * 1024
    const val MAX_TOTAL_BYTES = 30 * 1024 * 1024
    const val MAX_ENTRIES = 50

    private val SUBTITLE_EXTENSIONS = setOf("srt", "ass", "ssa", "vtt", "sub")
    private val NESTED_ARCHIVE_EXTENSIONS = setOf("zip", "gz", "rar", "7z", "tar", "xz", "bz2")

    fun isSubtitleName(name: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase()
        return ext in SUBTITLE_EXTENSIONS
    }

    fun looksGzip(bytes: ByteArray): Boolean =
        bytes.size > 1 && bytes[0] == 0x1F.toByte() && bytes[1] == 0x8B.toByte()

    fun looksZip(bytes: ByteArray): Boolean =
        bytes.size > 3 &&
            bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte() &&
            bytes[2] == 0x03.toByte() && bytes[3] == 0x04.toByte()

    fun looksHtml(bytes: ByteArray): Boolean {
        val head = String(bytes, 0, minOf(bytes.size, 64), Charsets.UTF_8)
            .trimStart('\uFEFF', ' ', '\t', '\r', '\n')
            .lowercase()
        return head.startsWith("<html") || head.startsWith("<!doctype") || head.startsWith("<script") ||
            head.startsWith("<?xml")
    }

    fun extract(bytes: ByteArray, fileName: String): ExtractedSubtitle? =
        extractAll(bytes, fileName).maxByOrNull { it.bytes.size }

    fun extractAll(bytes: ByteArray, fileName: String): List<ExtractedSubtitle> {
        if (bytes.isEmpty() || bytes.size > MAX_FILE_BYTES) return emptyList()
        val innerName = fileName.removeSuffixIgnoreCase(".gz")
        val content = if (looksGzip(bytes)) {
            gunzip(bytes) ?: return emptyList()
        } else {
            bytes
        }
        if (looksHtml(content)) return emptyList()
        if (looksZip(content)) return extractZip(content)
        if (isSubtitleName(innerName) || looksSubtitleText(content)) {
            val name = if (isSubtitleName(innerName)) innerName else "$innerName.srt"
            return listOf(ExtractedSubtitle(name, content))
        }
        return emptyList()
    }

    private fun extractZip(bytes: ByteArray): List<ExtractedSubtitle> {
        val results = mutableListOf<ExtractedSubtitle>()
        var totalBytes = 0
        var entryCount = 0
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                entryCount++
                if (entryCount > MAX_ENTRIES) return emptyList()
                if (entry.isDirectory) continue
                val rawName = entry.name
                if (isUnsafeEntryName(rawName)) return emptyList()
                val baseName = rawName.substringAfterLast('/')
                if (isNestedArchive(baseName)) return emptyList()
                if (!isSubtitleName(baseName)) continue
                val budget = minOf(MAX_FILE_BYTES, MAX_TOTAL_BYTES - totalBytes)
                if (budget <= 0) return emptyList()
                val data = runCatching { zip.readLimited(budget) }.getOrNull() ?: return emptyList()
                totalBytes += data.size
                if (looksHtml(data)) continue
                results += ExtractedSubtitle(baseName, data)
            }
        }
        return results
    }

    /** 拒绝 `../`、绝对路径与带盘符的条目，防止解压到目录之外。 */
    private fun isUnsafeEntryName(rawName: String): Boolean {
        if (rawName.startsWith("/") || rawName.startsWith("\\") || rawName.contains(":")) return true
        return rawName.split('/', '\\').any { it == ".." }
    }

    private fun isNestedArchive(name: String): Boolean =
        name.substringAfterLast('.', "").lowercase() in NESTED_ARCHIVE_EXTENSIONS

    private fun looksSubtitleText(bytes: ByteArray): Boolean {
        val text = runCatching { String(bytes, Charsets.UTF_8) }.getOrDefault("")
        return text.contains("-->") || text.contains("[Script Info]") || text.contains("WEBVTT")
    }

    private fun gunzip(bytes: ByteArray): ByteArray? =
        runCatching { GZIPInputStream(ByteArrayInputStream(bytes)).use { it.readLimited(MAX_FILE_BYTES) } }
            .getOrNull()

    private fun java.io.InputStream.readLimited(limit: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            val read = read(buffer)
            if (read <= 0) break
            total += read
            if (total > limit) throw IllegalArgumentException("字幕文件超过大小上限")
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private fun String.removeSuffixIgnoreCase(suffix: String): String =
        if (endsWith(suffix, ignoreCase = true)) dropLast(suffix.length) else this
}
