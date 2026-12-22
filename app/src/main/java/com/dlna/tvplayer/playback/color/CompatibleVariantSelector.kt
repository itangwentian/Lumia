package com.dlna.tvplayer.playback.color

import com.dlna.tvplayer.dlna.DidlResource
import com.dlna.tvplayer.playback.format.VideoFormatClassifier
import com.dlna.tvplayer.playback.format.VideoFormatInfo
import com.dlna.tvplayer.playback.format.VideoFormatKind

/** 同一影片在 DLNA 服务端已存在的兼容版本（不创建转码，只识别）。 */
data class CompatibleVariant(
    val url: String,
    val label: String,
    val kind: VideoFormatKind,
    val resolution: String? = null,
    val bitrate: Long? = null,
    val protocolInfo: String? = null,
)

/**
 * 从现有 DLNA 资源列表中识别已有 SDR/HDR10 兼容版本。
 * 仅接受经受限探测确认为兼容格式的资源；探测失败/未知或杜比视界资源不列入，避免误判。
 */
object CompatibleVariantSelector {

    private val COMPATIBLE_KINDS = setOf(
        VideoFormatKind.SDR_BT709,
        VideoFormatKind.HDR10,
        VideoFormatKind.HDR10_PLUS,
        VideoFormatKind.HLG,
    )

    fun select(
        resources: List<DidlResource>,
        excludeUrl: String?,
        probed: Map<String, VideoFormatInfo>,
    ): List<CompatibleVariant> =
        resources
            .filter { it.isHttp && it.url != excludeUrl }
            .mapNotNull { resource ->
                val info = probed[resource.url] ?: return@mapNotNull null
                val kind = VideoFormatClassifier.classify(info).kind
                if (kind !in COMPATIBLE_KINDS) return@mapNotNull null
                CompatibleVariant(
                    url = resource.url,
                    label = labelFor(kind, resource),
                    kind = kind,
                    resolution = resource.resolution,
                    bitrate = resource.bitrate?.toLong(),
                    protocolInfo = resource.protocolInfo,
                )
            }
            .sortedWith(
                compareBy<CompatibleVariant>(
                    { variantOrder(it.kind) },
                    { -(it.bitrate ?: 0L) },
                ),
            )

    fun kindLabel(kind: VideoFormatKind): String = when (kind) {
        VideoFormatKind.SDR_BT709 -> "SDR 兼容版本"
        VideoFormatKind.HDR10 -> "HDR10 兼容版本"
        VideoFormatKind.HDR10_PLUS -> "HDR10+ 兼容版本"
        VideoFormatKind.HLG -> "HLG 兼容版本"
        else -> "兼容版本"
    }

    private fun variantOrder(kind: VideoFormatKind): Int = when (kind) {
        VideoFormatKind.SDR_BT709 -> 0
        VideoFormatKind.HDR10 -> 1
        VideoFormatKind.HDR10_PLUS -> 2
        VideoFormatKind.HLG -> 3
        else -> 9
    }

    private fun labelFor(kind: VideoFormatKind, resource: DidlResource): String = buildString {
        append(kindLabel(kind))
        resource.resolution?.takeIf { it.isNotBlank() }?.let {
            append(" · ")
            append(it)
        }
        resource.bitrate?.takeIf { it > 0 }?.let {
            append(" · ")
            append(it / 1000)
            append(" kbps")
        }
    }
}
