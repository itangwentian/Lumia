package com.dlna.tvplayer.playback.color

import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.view.Display
import android.hardware.display.DisplayManager
import com.dlna.tvplayer.playback.format.DolbyVisionProfile

enum class ColorCapabilityStatus { NATIVE, UNSUPPORTED, UNKNOWN }

enum class DecodeCapabilityStatus { SUPPORTED, UNSUPPORTED, UNKNOWN }

/** 系统 HDR 类型的领域枚举，避免在纯逻辑层依赖 Android 常量。 */
enum class SystemHdrType { DOLBY_VISION, HDR10, HDR10_PLUS, HLG }

/** 可注入的系统查询，便于 JVM 单测覆盖旧系统、仅解码支持与原生完整支持。 */
interface DeviceSystemQuery {
    val apiLevel: Int

    /** 返回 null 表示系统版本不支持或查询失败，无法判定显示链路能力。 */
    fun supportedHdrTypes(): Set<SystemHdrType>?

    /** profile 取值：HEVC_MAIN10 / AV1_MAIN10；返回 null 表示无法查询。 */
    fun hasDecoder(mime: String, profile: String): Boolean?

    fun displaySummary(): String?
}

/**
 * 设备与显示链路能力。
 * 明确区分“可硬解 HEVC Main10”与“可正确显示 Dolby Vision”，
 * 仅有解码能力不会把 Dolby Vision 标为 NATIVE。
 */
data class DeviceColorCapabilities(
    val apiLevel: Int = 22,
    val hdr10: ColorCapabilityStatus = ColorCapabilityStatus.UNKNOWN,
    val hdr10Plus: ColorCapabilityStatus = ColorCapabilityStatus.UNKNOWN,
    val hlg: ColorCapabilityStatus = ColorCapabilityStatus.UNKNOWN,
    val dolbyVision: ColorCapabilityStatus = ColorCapabilityStatus.UNKNOWN,
    /**
     * 经设备/真机确认支持原生显示的 Dolby Vision Profile 集合。
     * 系统 API 无法给出该信息，默认空集；未经确认不开放原生 DV 选项。
     */
    val verifiedDolbyVisionProfiles: Set<DolbyVisionProfile> = emptySet(),
    val hevcMain10Decode: DecodeCapabilityStatus = DecodeCapabilityStatus.UNKNOWN,
    val av1Decode: DecodeCapabilityStatus = DecodeCapabilityStatus.UNKNOWN,
    val displaySummary: String? = null,
    val notes: List<String> = emptyList(),
)

class DeviceCapabilitiesDetector(private val query: DeviceSystemQuery) {

    fun detect(): DeviceColorCapabilities {
        val apiLevel = query.apiLevel
        val notes = mutableListOf<String>()
        val hdrTypes: Set<SystemHdrType>? = if (apiLevel >= 24) {
            runCatching { query.supportedHdrTypes() }.getOrNull()
        } else {
            notes += "Android API $apiLevel 不提供 HDR 显示能力查询，相关能力保持未知"
            null
        }
        fun statusFor(type: SystemHdrType): ColorCapabilityStatus = when {
            hdrTypes == null -> ColorCapabilityStatus.UNKNOWN
            type in hdrTypes -> ColorCapabilityStatus.NATIVE
            else -> ColorCapabilityStatus.UNSUPPORTED
        }
        val hevcMain10 = when (runCatching { query.hasDecoder(MediaFormat.MIMETYPE_VIDEO_HEVC, "HEVC_MAIN10") }.getOrNull()) {
            true -> DecodeCapabilityStatus.SUPPORTED
            false -> DecodeCapabilityStatus.UNSUPPORTED
            null -> DecodeCapabilityStatus.UNKNOWN
        }
        val av1 = when (runCatching { query.hasDecoder(MediaFormat.MIMETYPE_VIDEO_AV1, "AV1_MAIN10") }.getOrNull()) {
            true -> DecodeCapabilityStatus.SUPPORTED
            false -> DecodeCapabilityStatus.UNSUPPORTED
            null -> DecodeCapabilityStatus.UNKNOWN
        }
        if (hevcMain10 == DecodeCapabilityStatus.SUPPORTED) {
            notes += "支持 HEVC Main10 硬解（不代表可正确显示 Dolby Vision）"
        }
        return DeviceColorCapabilities(
            apiLevel = apiLevel,
            hdr10 = statusFor(SystemHdrType.HDR10),
            // Android 公共 API 不单独暴露 HDR10+ 显示能力
            hdr10Plus = ColorCapabilityStatus.UNKNOWN,
            hlg = statusFor(SystemHdrType.HLG),
            dolbyVision = statusFor(SystemHdrType.DOLBY_VISION),
            verifiedDolbyVisionProfiles = emptySet(),
            hevcMain10Decode = hevcMain10,
            av1Decode = av1,
            displaySummary = runCatching { query.displaySummary() }.getOrNull(),
            notes = notes,
        )
    }
}

/** Android 系统查询实现；所有高版本 API 均做版本保护并捕获异常。 */
class AndroidDeviceSystemQuery(private val context: Context) : DeviceSystemQuery {

    override val apiLevel: Int
        get() = Build.VERSION.SDK_INT

    override fun supportedHdrTypes(): Set<SystemHdrType>? {
        if (Build.VERSION.SDK_INT < 24) return null
        return runCatching {
            val manager = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager ?: return null
            val display = manager.getDisplay(Display.DEFAULT_DISPLAY) ?: return null
            val types = display.hdrCapabilities?.supportedHdrTypes ?: return null
            val result = mutableSetOf<SystemHdrType>()
            for (type in types) {
                when (type) {
                    Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION -> result += SystemHdrType.DOLBY_VISION
                    Display.HdrCapabilities.HDR_TYPE_HDR10 -> result += SystemHdrType.HDR10
                    Display.HdrCapabilities.HDR_TYPE_HLG -> result += SystemHdrType.HLG
                }
            }
            result
        }.getOrNull()
    }

    override fun hasDecoder(mime: String, profile: String): Boolean? {
        return runCatching {
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            val decoders = list.filter { info ->
                !info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
            }
            if (decoders.isEmpty()) return false
            val targetProfile = when (profile) {
                "HEVC_MAIN10" -> listOfNotNull(
                    MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10,
                    if (Build.VERSION.SDK_INT >= 29) MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10 else null,
                )
                "AV1_MAIN10" -> listOf(MediaCodecInfo.CodecProfileLevel.AV1ProfileMain10)
                else -> emptyList()
            }
            decoders.any { info ->
                val capabilities = runCatching { info.getCapabilitiesForType(mime) }.getOrNull() ?: return@any false
                capabilities.profileLevels.any { level -> level.profile in targetProfile }
            }
        }.getOrNull()
    }

    override fun displaySummary(): String? {
        if (Build.VERSION.SDK_INT < 24) return "API ${Build.VERSION.SDK_INT}（无 HDR 显示能力查询）"
        return runCatching {
            val manager = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager ?: return null
            val display = manager.getDisplay(Display.DEFAULT_DISPLAY) ?: return null
            val types = display.hdrCapabilities?.supportedHdrTypes?.joinToString(",") ?: "none"
            "API ${Build.VERSION.SDK_INT} HDR types=[$types]"
        }.getOrNull()
    }
}
