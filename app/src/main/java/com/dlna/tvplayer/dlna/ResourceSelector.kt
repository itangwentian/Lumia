package com.dlna.tvplayer.dlna

/**
 * 同一影片多条 `res` 时选择播放地址：HTTP、可解码的视频 mime、原始清晰度优先。
 */
object ResourceSelector {

    private val nativeVideoMime = setOf(
        "video/mp4", "video/x-matroska", "video/mpeg", "video/x-msvideo",
        "video/x-flv", "video/webm", "video/3gpp", "video/quicktime",
    )

    fun selectBest(resources: List<DidlResource>): DidlResource? =
        resources
            .filter { it.isHttp && isDecodable(it.mimeFromProtocolInfo()) }
            .maxWithOrNull(
                compareBy<DidlResource>(
                    { it.pixelCount() },
                    { it.sizeBytes ?: 0L },
                ),
            )
            ?: resources.firstOrNull { it.isHttp }

    private fun isDecodable(mime: String?): Boolean {
        if (mime == null) return false
        val normalized = mime.lowercase()
        return normalized in nativeVideoMime || normalized.startsWith("video/")
    }

    private fun DidlResource.mimeFromProtocolInfo(): String? {
        val parts = protocolInfo?.split(':') ?: return null
        return parts.getOrNull(2)?.takeIf { it.isNotBlank() }
    }

    private fun DidlResource.pixelCount(): Long {
        val value = resolution ?: return 0L
        val parts = value.lowercase().split('x')
        val width = parts.getOrNull(0)?.toLongOrNull() ?: 0L
        val height = parts.getOrNull(1)?.toLongOrNull() ?: 0L
        return width * height
    }
}
