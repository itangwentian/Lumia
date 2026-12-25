package com.dlna.tvplayer.metadata

import com.dlna.tvplayer.dlna.LanHttpClient
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** OpenSubtitles 文件指纹。只读取首尾两段，禁止退回整片下载。 */
internal object VideoFingerprint {
    const val BLOCK = 64 * 1024
    private val http = LanHttpClient(maxBytes = BLOCK, connectTimeoutMs = 3000, readTimeoutMs = 5000)

    fun fromDlna(url: String, size: Long): String? = compute(size) { offset ->
        val response = http.getRange(url, offset, BLOCK)
        response.bytes.takeIf { response.totalLength == size }
    }

    fun compute(size: Long, read: (Long) -> ByteArray?): String? {
        if (size < 2 * BLOCK) return null
        var sum = size
        for (offset in longArrayOf(0L, size - BLOCK)) {
            val bytes = read(offset)?.takeIf { it.size == BLOCK } ?: return null
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            while (buffer.hasRemaining()) sum += buffer.long
        }
        return java.lang.Long.toHexString(sum).padStart(16, '0')
    }
}
