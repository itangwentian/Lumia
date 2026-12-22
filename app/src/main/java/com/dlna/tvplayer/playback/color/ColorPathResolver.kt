package com.dlna.tvplayer.playback.color

import com.dlna.tvplayer.playback.format.DolbyVisionCompatBase
import com.dlna.tvplayer.playback.format.DolbyVisionProfile
import com.dlna.tvplayer.playback.format.FormatClassification
import com.dlna.tvplayer.playback.format.VideoFormatClassifier
import com.dlna.tvplayer.playback.format.VideoFormatInfo
import com.dlna.tvplayer.playback.format.VideoFormatKind

/** 电视端「画面 → 色彩输出」可选模式。 */
enum class ColorOutputMode(val storageKey: String, val label: String) {
    AUTO("auto", "自动（默认）"),
    NATIVE("native", "原生输出"),
    FORCE_SDR("force_sdr", "强制 SDR"),
    HDR10_COMPAT("hdr10_compat", "HDR10 兼容模式"),
    DV_COMPAT("dv_compat", "杜比视界兼容模式");

    companion object {
        fun fromStorageKey(key: String?): ColorOutputMode =
            entries.firstOrNull { it.storageKey == key } ?: AUTO
    }
}

enum class TargetOutput { MATCH_SOURCE, SDR_BT709, NATIVE_PASSTHROUGH, HDR10_BASE, HLG_BASE }

enum class ProcessingMethod {
    DIRECT,
    PQ_TO_SDR_TONEMAP,
    HLG_TO_SDR_TONEMAP,
    HDR10_BASE_PASSTHROUGH,
    HLG_BASE_PASSTHROUGH,
    DV_P5_RECONSTRUCT_TO_SDR,
    DV_NATIVE_PASSTHROUGH,
    BLOCKED,
}

enum class EngineId { NONE, LIBVLC, MPV_PLACEBO, FFMPEG_PLACEBO }

enum class PlanReason {
    OK_SDR_DIRECT,
    OK_HDR10_NATIVE,
    OK_HDR10_TONEMAP,
    OK_HLG_NATIVE,
    OK_HLG_TONEMAP,
    OK_DV_NATIVE,
    OK_DV_P5_RECONSTRUCT,
    OK_DV_P7_BASE,
    OK_DV_P8_1_BASE,
    OK_DV_P8_4_BASE,
    OK_DV_OTHER_BASE,
    OK_FORCE_SDR,
    OK_UNKNOWN_SAFE,
    OK_CONFLICT_SAFE,
    BLOCKED_DV_P5_NO_VERIFIED_PATH,
    BLOCKED_DV_BASE_UNCONFIRMED,
    BLOCKED_DV_PROFILE_UNSUPPORTED,
    BLOCKED_NO_VERIFIED_PATH,
    FALLBACK_OVERRIDE_UNAVAILABLE,
}

/**
 * 已验证的引擎/色彩路径能力表。
 *
 * 默认值对应现有 LibVLC 基线方案（SDR 直通、PQ/HLG→SDR、原生标记透传）；
 * 这些路径的真机颜色正确性以 G0 记录为准。杜比视界重建路径默认关闭，
 * 只有 G1 真机准入通过并登记对应 Profile 后才会开启。
 */
data class VerifiedEngineCapabilities(
    val engine: EngineId = EngineId.LIBVLC,
    val sdrPassthrough: Boolean = true,
    val hdr10NativePassthrough: Boolean = true,
    val hdr10ToSdrToneMap: Boolean = true,
    val hlgNativePassthrough: Boolean = true,
    val hlgToSdrToneMap: Boolean = true,
    val dvNativePassthrough: Boolean = false,
    val dvReconstructEngine: EngineId? = null,
    val dvReconstructProfiles: Set<DolbyVisionProfile> = emptySet(),
) {
    fun canReconstructDv(profile: DolbyVisionProfile): Boolean =
        dvReconstructEngine != null && profile in dvReconstructProfiles
}

data class ColorOptionAvailability(
    val mode: ColorOutputMode,
    val available: Boolean,
    val reason: String? = null,
)

/** 独立决策函数的输出：目标输出、处理方式、候选引擎、原因与选项可用性。 */
data class PlaybackPlan(
    val requestedMode: ColorOutputMode,
    val effectiveMode: ColorOutputMode,
    val targetOutput: TargetOutput,
    val processingMethod: ProcessingMethod,
    val candidateEngine: EngineId,
    val reason: PlanReason,
    val reasonText: String,
    val optionAvailability: Map<ColorOutputMode, ColorOptionAvailability>,
    val notes: List<String>,
    val actualPathLabel: String,
    val userMessage: String?,
    val formatKind: VideoFormatKind,
) {
    val blocked: Boolean get() = processingMethod == ProcessingMethod.BLOCKED
    val needsSecondKernel: Boolean
        get() = candidateEngine == EngineId.MPV_PLACEBO || candidateEngine == EngineId.FFMPEG_PLACEBO
    val usesDvReconstruct: Boolean get() = processingMethod == ProcessingMethod.DV_P5_RECONSTRUCT_TO_SDR
}

/**
 * 纯函数色彩路径决策器：输入片源格式、设备能力、已验证引擎能力与用户请求模式，
 * 输出完整 [PlaybackPlan]。不依赖 Android 类型，可逐分支单测。
 */
object ColorPathResolver {

    const val FALLBACK_MESSAGE = "当前设备无法正确显示此片源，请选择 SDR 或 HDR10 兼容版本"

    private data class CorePlan(
        val targetOutput: TargetOutput,
        val processingMethod: ProcessingMethod,
        val candidateEngine: EngineId,
        val reason: PlanReason,
        val reasonText: String,
        val actualPathLabel: String,
        val notes: List<String> = emptyList(),
        val userMessage: String? = null,
    )

    private val DV_KINDS = setOf(
        VideoFormatKind.DV_P5,
        VideoFormatKind.DV_P7,
        VideoFormatKind.DV_P8_1,
        VideoFormatKind.DV_P8_4,
        VideoFormatKind.DV_OTHER,
    )

    fun resolve(
        info: VideoFormatInfo,
        capabilities: DeviceColorCapabilities,
        engineCapabilities: VerifiedEngineCapabilities,
        requestedMode: ColorOutputMode,
    ): PlaybackPlan {
        val classification = VideoFormatClassifier.classify(info)
        val kind = classification.kind
        val availability = buildAvailability(kind, info, capabilities, engineCapabilities)

        var effectiveMode = requestedMode
        var fallbackText: String? = null
        if (requestedMode != ColorOutputMode.AUTO) {
            val option = availability[requestedMode]
            if (option == null || !option.available) {
                fallbackText = "所选模式「${requestedMode.label}」不可用：${option?.reason ?: "不支持"}，已回退自动"
                effectiveMode = ColorOutputMode.AUTO
            }
        }

        val core = resolveCore(kind, info, classification, capabilities, engineCapabilities, effectiveMode)
        val notes = buildList {
            addAll(classification.notes)
            addAll(core.notes)
            if (fallbackText != null) add(fallbackText)
        }.distinct()
        return PlaybackPlan(
            requestedMode = requestedMode,
            effectiveMode = effectiveMode,
            targetOutput = core.targetOutput,
            processingMethod = core.processingMethod,
            candidateEngine = core.candidateEngine,
            reason = if (fallbackText != null) PlanReason.FALLBACK_OVERRIDE_UNAVAILABLE else core.reason,
            reasonText = if (fallbackText != null) "$fallbackText；${core.reasonText}" else core.reasonText,
            optionAvailability = availability,
            notes = notes,
            actualPathLabel = core.actualPathLabel,
            userMessage = core.userMessage,
            formatKind = kind,
        )
    }

    private fun resolveCore(
        kind: VideoFormatKind,
        info: VideoFormatInfo,
        classification: FormatClassification,
        caps: DeviceColorCapabilities,
        engine: VerifiedEngineCapabilities,
        mode: ColorOutputMode,
    ): CorePlan = when (kind) {
        VideoFormatKind.SDR_BT709 -> CorePlan(
            targetOutput = TargetOutput.SDR_BT709,
            processingMethod = ProcessingMethod.DIRECT,
            candidateEngine = engine.engine,
            reason = if (mode == ColorOutputMode.FORCE_SDR) PlanReason.OK_FORCE_SDR else PlanReason.OK_SDR_DIRECT,
            reasonText = "SDR/BT.709 片源按原路径直接输出，不进入 HDR 映射",
            actualPathLabel = "SDR → 直通",
        )

        VideoFormatKind.HDR10, VideoFormatKind.HDR10_PLUS ->
            resolveHdr10Family(kind, caps, engine, mode)

        VideoFormatKind.HLG -> resolveHlgFamily(caps, engine, mode)

        VideoFormatKind.DV_P5 -> resolveDvP5(info, caps, engine, mode)

        VideoFormatKind.DV_P7 -> resolveDvHdr10Base(kind, "P7", DolbyVisionProfile.P7, info, caps, engine, mode)
        VideoFormatKind.DV_P8_1 -> resolveDvHdr10Base(kind, "P8.1", DolbyVisionProfile.P8_1, info, caps, engine, mode)
        VideoFormatKind.DV_P8_4 -> resolveDvHlgBase(info, caps, engine, mode)

        VideoFormatKind.DV_OTHER -> resolveDvOther(info, caps, engine, mode)

        VideoFormatKind.UNKNOWN -> CorePlan(
            targetOutput = TargetOutput.MATCH_SOURCE,
            processingMethod = ProcessingMethod.DIRECT,
            candidateEngine = engine.engine,
            reason = PlanReason.OK_UNKNOWN_SAFE,
            reasonText = "片源色彩元数据未知，按安全直通播放并保留诊断；不自动套用 P5 转换",
            actualPathLabel = "未知格式 → 安全直通",
            notes = classification.notes + "格式信息未知，可手动选择色彩输出模式",
        )

        VideoFormatKind.CONFLICT -> CorePlan(
            targetOutput = TargetOutput.MATCH_SOURCE,
            processingMethod = ProcessingMethod.DIRECT,
            candidateEngine = engine.engine,
            reason = PlanReason.OK_CONFLICT_SAFE,
            reasonText = "元数据冲突（${(info.conflicts + classification.conflicts).distinct().joinToString("；")}），禁止自动套用 P5 转换，按安全直通播放，请手动确认色彩输出模式",
            actualPathLabel = "格式冲突 → 安全直通",
            notes = listOf("元数据冲突，保留诊断并允许手动选择色彩输出模式"),
        )
    }

    private fun resolveHdr10Family(
        kind: VideoFormatKind,
        caps: DeviceColorCapabilities,
        engine: VerifiedEngineCapabilities,
        mode: ColorOutputMode,
    ): CorePlan {
        val plus = kind == VideoFormatKind.HDR10_PLUS
        val baseNotes = if (plus) listOf("未应用 HDR10+ 动态元数据，按兼容 HDR10 信号处理") else emptyList()
        val nativeOk = nativeHdr10Available(caps, engine)
        val native = CorePlan(
            targetOutput = TargetOutput.NATIVE_PASSTHROUGH,
            processingMethod = ProcessingMethod.DIRECT,
            candidateEngine = engine.engine,
            reason = PlanReason.OK_HDR10_NATIVE,
            reasonText = "设备显示链路与当前内核支持 HDR10 原生输出，保持源标记",
            actualPathLabel = if (plus) "HDR10+ → 原生输出" else "HDR10 → 原生输出",
            notes = baseNotes,
        )
        val toSdr = CorePlan(
            targetOutput = TargetOutput.SDR_BT709,
            processingMethod = ProcessingMethod.PQ_TO_SDR_TONEMAP,
            candidateEngine = engine.engine,
            reason = if (mode == ColorOutputMode.FORCE_SDR) PlanReason.OK_FORCE_SDR else PlanReason.OK_HDR10_TONEMAP,
            reasonText = "按 PQ 传递函数执行一次 HDR ↔ SDR 映射，输出 SDR/BT.709",
            actualPathLabel = if (plus) "HDR10+ → SDR" else "HDR10 → SDR",
            notes = baseNotes,
        )
        return when (mode) {
            ColorOutputMode.NATIVE -> if (nativeOk) native else blockedNoPath("设备或当前内核未确认支持 HDR10 原生输出")
            ColorOutputMode.FORCE_SDR -> if (engine.hdr10ToSdrToneMap) toSdr else blockedNoPath("当前内核未验证 HDR10 → SDR 色调映射")
            ColorOutputMode.HDR10_COMPAT -> hdr10BasePlan(
                labelPrefix = if (plus) "HDR10+" else "HDR10",
                reason = PlanReason.OK_HDR10_TONEMAP,
                caps = caps,
                engine = engine,
                notes = baseNotes + "仅输出 HDR10 兼容基础层",
                nativeLabel = if (plus) "HDR10+ → HDR10 基础层" else "HDR10 → HDR10 基础层",
                sdrLabel = if (plus) "HDR10+ → SDR" else "HDR10 → SDR",
            )
            ColorOutputMode.AUTO -> when {
                nativeOk -> native
                engine.hdr10ToSdrToneMap -> toSdr.copy(
                    reason = PlanReason.OK_HDR10_TONEMAP,
                    reasonText = "设备未启用 HDR10 原生输出，执行一次 PQ → SDR 色调映射并输出 SDR/BT.709",
                )
                else -> blockedNoPath("缺少已验证的 HDR10 处理路径")
            }
            else -> blockedNoPath("当前模式不适用于 HDR10 片源")
        }
    }

    private fun resolveHlgFamily(
        caps: DeviceColorCapabilities,
        engine: VerifiedEngineCapabilities,
        mode: ColorOutputMode,
    ): CorePlan {
        val nativeOk = nativeHlgAvailable(caps, engine)
        val native = CorePlan(
            targetOutput = TargetOutput.NATIVE_PASSTHROUGH,
            processingMethod = ProcessingMethod.DIRECT,
            candidateEngine = engine.engine,
            reason = PlanReason.OK_HLG_NATIVE,
            reasonText = "设备显示链路与当前内核支持 HLG 原生输出",
            actualPathLabel = "HLG → 原生输出",
        )
        val toSdr = CorePlan(
            targetOutput = TargetOutput.SDR_BT709,
            processingMethod = ProcessingMethod.HLG_TO_SDR_TONEMAP,
            candidateEngine = engine.engine,
            reason = if (mode == ColorOutputMode.FORCE_SDR) PlanReason.OK_FORCE_SDR else PlanReason.OK_HLG_TONEMAP,
            reasonText = "按 HLG 传递函数执行一次 HLG → SDR 映射，输出 SDR/BT.709",
            actualPathLabel = "HLG → SDR",
        )
        return when (mode) {
            ColorOutputMode.NATIVE -> if (nativeOk) native else blockedNoPath("设备或当前内核未确认支持 HLG 原生输出")
            ColorOutputMode.FORCE_SDR -> if (engine.hlgToSdrToneMap) toSdr else blockedNoPath("当前内核未验证 HLG → SDR 映射")
            ColorOutputMode.AUTO -> when {
                nativeOk -> native
                engine.hlgToSdrToneMap -> toSdr
                else -> blockedNoPath("缺少已验证的 HLG 处理路径")
            }
            else -> blockedNoPath("当前模式不适用于 HLG 片源")
        }
    }

    private fun resolveDvP5(
        info: VideoFormatInfo,
        caps: DeviceColorCapabilities,
        engine: VerifiedEngineCapabilities,
        mode: ColorOutputMode,
    ): CorePlan {
        val nativeOk = dvNativeAvailable(VideoFormatKind.DV_P5, caps, engine)
        val reconstructOk = engine.canReconstructDv(DolbyVisionProfile.P5)
        return when (mode) {
            ColorOutputMode.NATIVE -> if (nativeOk) dvNativeCore("P5", engine) else dvP5Blocked()
            ColorOutputMode.DV_COMPAT -> if (reconstructOk) dvReconstructCore("P5", engine) else dvP5Blocked()
            ColorOutputMode.FORCE_SDR -> if (reconstructOk) dvReconstructCore("P5", engine) else dvP5Blocked()
            ColorOutputMode.HDR10_COMPAT -> blocked(
                reason = PlanReason.BLOCKED_DV_P5_NO_VERIFIED_PATH,
                text = "杜比视界 P5 无 HDR10 兼容基础层，禁止剥离元数据按 HDR10 播放",
                label = "杜比视界 P5 → 不可用",
                message = FALLBACK_MESSAGE,
            )
            ColorOutputMode.AUTO -> when {
                nativeOk -> dvNativeCore("P5", engine)
                reconstructOk -> dvReconstructCore("P5", engine)
                else -> dvP5Blocked()
            }
        }
    }

    private fun dvP5Core(): CorePlan = blocked(
        reason = PlanReason.BLOCKED_DV_P5_NO_VERIFIED_PATH,
        text = "杜比视界 P5 需要经真机验证的 DV 元数据解析与颜色重建路径；当前未验证该路径，拒绝剥离元数据按 HDR10 或普通 PQ 色调映射输出",
        label = "杜比视界 P5 → 不可用",
        message = FALLBACK_MESSAGE,
    )

    private fun dvP5Blocked(): CorePlan = dvP5Core()

    private fun resolveDvHdr10Base(
        kind: VideoFormatKind,
        profileName: String,
        profile: DolbyVisionProfile,
        info: VideoFormatInfo,
        caps: DeviceColorCapabilities,
        engine: VerifiedEngineCapabilities,
        mode: ColorOutputMode,
    ): CorePlan {
        if (info.dvCompatBase != DolbyVisionCompatBase.HDR10) {
            return blocked(
                reason = PlanReason.BLOCKED_DV_BASE_UNCONFIRMED,
                text = "杜比视界 $profileName 未确认 HDR10 兼容基础层，拒绝按 HDR10 基础层或普通色调映射处理",
                label = "杜比视界 $profileName → 不可用",
                message = FALLBACK_MESSAGE,
            )
        }
        val notes = listOf(
            "按 HDR10 兼容基础层处理",
            if (kind == VideoFormatKind.DV_P7) "已忽略 P7 增强层，仅使用 HDR10 基础层" else "按 HDR10 兼容基础层处理，忽略杜比视界动态层",
        )
        val reasonBase = if (kind == VideoFormatKind.DV_P7) PlanReason.OK_DV_P7_BASE else PlanReason.OK_DV_P8_1_BASE
        val nativeDv = dvNativeAvailable(kind, caps, engine)
        val nativeBaseLabel = "杜比视界 $profileName → HDR10 基础层"
        val sdrLabel = "杜比视界 $profileName → SDR"
        return when (mode) {
            ColorOutputMode.NATIVE -> if (nativeDv) dvNativeCore(profileName, engine) else blockedNoPath("设备或当前内核未确认支持杜比视界 $profileName 原生输出")
            ColorOutputMode.DV_COMPAT -> if (engine.canReconstructDv(profile)) dvReconstructCore(profileName, engine) else blockedNoPath("尚无已验证的杜比视界 $profileName 颜色重建路径")
            ColorOutputMode.FORCE_SDR -> if (engine.hdr10ToSdrToneMap) {
                CorePlan(
                    targetOutput = TargetOutput.SDR_BT709,
                    processingMethod = ProcessingMethod.PQ_TO_SDR_TONEMAP,
                    candidateEngine = engine.engine,
                    reason = PlanReason.OK_FORCE_SDR,
                    reasonText = "按 HDR10 兼容基础层执行一次 PQ → SDR 映射，输出 SDR/BT.709",
                    actualPathLabel = sdrLabel,
                    notes = notes,
                )
            } else {
                blockedNoPath("当前内核未验证 HDR10 → SDR 色调映射")
            }
            ColorOutputMode.HDR10_COMPAT -> hdr10BasePlan(
                labelPrefix = "杜比视界 $profileName",
                reason = reasonBase,
                caps = caps,
                engine = engine,
                notes = notes,
                nativeLabel = nativeBaseLabel,
                sdrLabel = sdrLabel,
            )
            ColorOutputMode.AUTO -> when {
                nativeDv -> dvNativeCore(profileName, engine)
                nativeHdr10Available(caps, engine) -> CorePlan(
                    targetOutput = TargetOutput.HDR10_BASE,
                    processingMethod = ProcessingMethod.HDR10_BASE_PASSTHROUGH,
                    candidateEngine = engine.engine,
                    reason = reasonBase,
                    reasonText = "按 HDR10 兼容基础层原生输出",
                    actualPathLabel = nativeBaseLabel,
                    notes = notes,
                )
                engine.hdr10ToSdrToneMap -> CorePlan(
                    targetOutput = TargetOutput.SDR_BT709,
                    processingMethod = ProcessingMethod.PQ_TO_SDR_TONEMAP,
                    candidateEngine = engine.engine,
                    reason = reasonBase,
                    reasonText = "按 HDR10 兼容基础层执行一次 PQ → SDR 映射，输出 SDR/BT.709",
                    actualPathLabel = sdrLabel,
                    notes = notes,
                )
                else -> blockedNoPath("缺少已验证的 HDR10 基础层处理路径")
            }
        }
    }

    private fun resolveDvHlgBase(
        info: VideoFormatInfo,
        caps: DeviceColorCapabilities,
        engine: VerifiedEngineCapabilities,
        mode: ColorOutputMode,
    ): CorePlan {
        if (info.dvCompatBase != DolbyVisionCompatBase.HLG) {
            return blocked(
                reason = PlanReason.BLOCKED_DV_BASE_UNCONFIRMED,
                text = "杜比视界 P8.4 未确认 HLG 兼容基础层，拒绝按 HLG 基础层处理",
                label = "杜比视界 P8.4 → 不可用",
                message = FALLBACK_MESSAGE,
            )
        }
        val notes = listOf("按 HLG 兼容基础层处理，忽略杜比视界动态层")
        val nativeDv = dvNativeAvailable(VideoFormatKind.DV_P8_4, caps, engine)
        val nativeBaseLabel = "杜比视界 P8.4 → HLG 基础层"
        val sdrLabel = "杜比视界 P8.4 → SDR"
        return when (mode) {
            ColorOutputMode.NATIVE -> if (nativeDv) dvNativeCore("P8.4", engine) else blockedNoPath("设备或当前内核未确认支持杜比视界 P8.4 原生输出")
            ColorOutputMode.DV_COMPAT -> if (engine.canReconstructDv(DolbyVisionProfile.P8_4)) dvReconstructCore("P8.4", engine) else blockedNoPath("尚无已验证的杜比视界 P8.4 颜色重建路径")
            ColorOutputMode.FORCE_SDR -> if (engine.hlgToSdrToneMap) {
                CorePlan(
                    targetOutput = TargetOutput.SDR_BT709,
                    processingMethod = ProcessingMethod.HLG_TO_SDR_TONEMAP,
                    candidateEngine = engine.engine,
                    reason = PlanReason.OK_FORCE_SDR,
                    reasonText = "按 HLG 兼容基础层执行一次 HLG → SDR 映射，输出 SDR/BT.709",
                    actualPathLabel = sdrLabel,
                    notes = notes,
                )
            } else {
                blockedNoPath("当前内核未验证 HLG → SDR 映射")
            }
            ColorOutputMode.HDR10_COMPAT -> blockedNoPath("杜比视界 P8.4 使用 HLG 兼容基础层，不支持 HDR10 兼容模式")
            ColorOutputMode.AUTO -> when {
                nativeDv -> dvNativeCore("P8.4", engine)
                nativeHlgAvailable(caps, engine) -> CorePlan(
                    targetOutput = TargetOutput.HLG_BASE,
                    processingMethod = ProcessingMethod.HLG_BASE_PASSTHROUGH,
                    candidateEngine = engine.engine,
                    reason = PlanReason.OK_DV_P8_4_BASE,
                    reasonText = "按 HLG 兼容基础层原生输出",
                    actualPathLabel = nativeBaseLabel,
                    notes = notes,
                )
                engine.hlgToSdrToneMap -> CorePlan(
                    targetOutput = TargetOutput.SDR_BT709,
                    processingMethod = ProcessingMethod.HLG_TO_SDR_TONEMAP,
                    candidateEngine = engine.engine,
                    reason = PlanReason.OK_DV_P8_4_BASE,
                    reasonText = "按 HLG 兼容基础层执行一次 HLG → SDR 映射，输出 SDR/BT.709",
                    actualPathLabel = sdrLabel,
                    notes = notes,
                )
                else -> blockedNoPath("缺少已验证的 HLG 基础层处理路径")
            }
        }
    }

    private fun resolveDvOther(
        info: VideoFormatInfo,
        caps: DeviceColorCapabilities,
        engine: VerifiedEngineCapabilities,
        mode: ColorOutputMode,
    ): CorePlan {
        return when (info.dvCompatBase) {
            DolbyVisionCompatBase.HDR10 -> {
                val notes = listOf("按 HDR10 兼容基础层处理，忽略杜比视界动态层")
                when (mode) {
                    ColorOutputMode.FORCE_SDR, ColorOutputMode.HDR10_COMPAT -> hdr10BasePlan(
                        labelPrefix = "杜比视界其他配置",
                        reason = PlanReason.OK_DV_OTHER_BASE,
                        caps = caps,
                        engine = engine,
                        notes = notes,
                        nativeLabel = "杜比视界 → HDR10 基础层",
                        sdrLabel = "杜比视界 → SDR",
                    )
                    ColorOutputMode.AUTO -> when {
                        nativeHdr10Available(caps, engine) -> CorePlan(
                            targetOutput = TargetOutput.HDR10_BASE,
                            processingMethod = ProcessingMethod.HDR10_BASE_PASSTHROUGH,
                            candidateEngine = engine.engine,
                            reason = PlanReason.OK_DV_OTHER_BASE,
                            reasonText = "按 HDR10 兼容基础层原生输出",
                            actualPathLabel = "杜比视界 → HDR10 基础层",
                            notes = notes,
                        )
                        engine.hdr10ToSdrToneMap -> CorePlan(
                            targetOutput = TargetOutput.SDR_BT709,
                            processingMethod = ProcessingMethod.PQ_TO_SDR_TONEMAP,
                            candidateEngine = engine.engine,
                            reason = PlanReason.OK_DV_OTHER_BASE,
                            reasonText = "按 HDR10 兼容基础层执行一次 PQ → SDR 映射",
                            actualPathLabel = "杜比视界 → SDR",
                            notes = notes,
                        )
                        else -> blockedNoPath("缺少已验证的 HDR10 基础层处理路径")
                    }
                    else -> blockedNoPath("该杜比视界配置不支持当前模式")
                }
            }
            DolbyVisionCompatBase.HLG -> {
                val notes = listOf("按 HLG 兼容基础层处理，忽略杜比视界动态层")
                when (mode) {
                    ColorOutputMode.FORCE_SDR -> if (engine.hlgToSdrToneMap) {
                        CorePlan(
                            targetOutput = TargetOutput.SDR_BT709,
                            processingMethod = ProcessingMethod.HLG_TO_SDR_TONEMAP,
                            candidateEngine = engine.engine,
                            reason = PlanReason.OK_FORCE_SDR,
                            reasonText = "按 HLG 兼容基础层执行一次 HLG → SDR 映射",
                            actualPathLabel = "杜比视界 → SDR",
                            notes = notes,
                        )
                    } else {
                        blockedNoPath("当前内核未验证 HLG → SDR 映射")
                    }
                    ColorOutputMode.AUTO -> when {
                        nativeHlgAvailable(caps, engine) -> CorePlan(
                            targetOutput = TargetOutput.HLG_BASE,
                            processingMethod = ProcessingMethod.HLG_BASE_PASSTHROUGH,
                            candidateEngine = engine.engine,
                            reason = PlanReason.OK_DV_OTHER_BASE,
                            reasonText = "按 HLG 兼容基础层原生输出",
                            actualPathLabel = "杜比视界 → HLG 基础层",
                            notes = notes,
                        )
                        engine.hlgToSdrToneMap -> CorePlan(
                            targetOutput = TargetOutput.SDR_BT709,
                            processingMethod = ProcessingMethod.HLG_TO_SDR_TONEMAP,
                            candidateEngine = engine.engine,
                            reason = PlanReason.OK_DV_OTHER_BASE,
                            reasonText = "按 HLG 兼容基础层执行一次 HLG → SDR 映射",
                            actualPathLabel = "杜比视界 → SDR",
                            notes = notes,
                        )
                        else -> blockedNoPath("缺少已验证的 HLG 基础层处理路径")
                    }
                    else -> blockedNoPath("该杜比视界配置不支持当前模式")
                }
            }
            else -> blocked(
                reason = PlanReason.BLOCKED_DV_PROFILE_UNSUPPORTED,
                text = "该杜比视界配置未确认兼容基础层，且没有已验证的颜色重建路径",
                label = "杜比视界 → 不可用",
                message = FALLBACK_MESSAGE,
            )
        }
    }

    private fun hdr10BasePlan(
        labelPrefix: String,
        reason: PlanReason,
        caps: DeviceColorCapabilities,
        engine: VerifiedEngineCapabilities,
        notes: List<String>,
        nativeLabel: String,
        sdrLabel: String,
    ): CorePlan {
        return when {
            nativeHdr10Available(caps, engine) -> CorePlan(
                targetOutput = TargetOutput.HDR10_BASE,
                processingMethod = ProcessingMethod.HDR10_BASE_PASSTHROUGH,
                candidateEngine = engine.engine,
                reason = reason,
                reasonText = "$labelPrefix：按 HDR10 兼容基础层原生输出",
                actualPathLabel = nativeLabel,
                notes = notes,
            )
            engine.hdr10ToSdrToneMap -> CorePlan(
                targetOutput = TargetOutput.SDR_BT709,
                processingMethod = ProcessingMethod.PQ_TO_SDR_TONEMAP,
                candidateEngine = engine.engine,
                reason = reason,
                reasonText = "$labelPrefix：按 HDR10 兼容基础层执行一次 PQ → SDR 映射",
                actualPathLabel = sdrLabel,
                notes = notes,
            )
            else -> blockedNoPath("缺少已验证的 HDR10 基础层处理路径")
        }
    }

    private fun dvNativeCore(profileName: String, engine: VerifiedEngineCapabilities): CorePlan = CorePlan(
        targetOutput = TargetOutput.NATIVE_PASSTHROUGH,
        processingMethod = ProcessingMethod.DV_NATIVE_PASSTHROUGH,
        candidateEngine = engine.engine,
        reason = PlanReason.OK_DV_NATIVE,
        reasonText = "设备与当前内核已确认支持杜比视界 $profileName 原生输出",
        actualPathLabel = "杜比视界 $profileName → 原生输出",
        notes = listOf("保持杜比视界源标记与元数据输出"),
    )

    private fun dvReconstructCore(profileName: String, engine: VerifiedEngineCapabilities): CorePlan = CorePlan(
        targetOutput = TargetOutput.SDR_BT709,
        processingMethod = ProcessingMethod.DV_P5_RECONSTRUCT_TO_SDR,
        candidateEngine = engine.dvReconstructEngine ?: EngineId.NONE,
        reason = PlanReason.OK_DV_P5_RECONSTRUCT,
        reasonText = "通过已验证的杜比视界 $profileName 颜色重建路径输出 SDR/BT.709（解析并保留 DV 元数据）",
        actualPathLabel = "杜比视界 $profileName → SDR",
        notes = listOf("使用 DV 元数据重建颜色，未剥离元数据按 HDR10 处理"),
    )

    private fun blocked(reason: PlanReason, text: String, label: String, message: String?): CorePlan = CorePlan(
        targetOutput = TargetOutput.SDR_BT709,
        processingMethod = ProcessingMethod.BLOCKED,
        candidateEngine = EngineId.NONE,
        reason = reason,
        reasonText = text,
        actualPathLabel = label,
        userMessage = message,
    )

    private fun blockedNoPath(text: String): CorePlan = blocked(
        reason = PlanReason.BLOCKED_NO_VERIFIED_PATH,
        text = text,
        label = "不可用",
        message = FALLBACK_MESSAGE,
    )

    private fun nativeHdr10Available(caps: DeviceColorCapabilities, engine: VerifiedEngineCapabilities): Boolean =
        caps.hdr10 == ColorCapabilityStatus.NATIVE && engine.hdr10NativePassthrough

    private fun nativeHlgAvailable(caps: DeviceColorCapabilities, engine: VerifiedEngineCapabilities): Boolean =
        caps.hlg == ColorCapabilityStatus.NATIVE && engine.hlgNativePassthrough

    private fun dvNativeAvailable(
        kind: VideoFormatKind,
        caps: DeviceColorCapabilities,
        engine: VerifiedEngineCapabilities,
    ): Boolean {
        if (caps.dolbyVision != ColorCapabilityStatus.NATIVE || !engine.dvNativePassthrough) return false
        val profile = when (kind) {
            VideoFormatKind.DV_P5 -> DolbyVisionProfile.P5
            VideoFormatKind.DV_P7 -> DolbyVisionProfile.P7
            VideoFormatKind.DV_P8_1 -> DolbyVisionProfile.P8_1
            VideoFormatKind.DV_P8_4 -> DolbyVisionProfile.P8_4
            else -> return false
        }
        return profile in caps.verifiedDolbyVisionProfiles
    }

    private fun buildAvailability(
        kind: VideoFormatKind,
        info: VideoFormatInfo,
        caps: DeviceColorCapabilities,
        engine: VerifiedEngineCapabilities,
    ): Map<ColorOutputMode, ColorOptionAvailability> {
        val map = LinkedHashMap<ColorOutputMode, ColorOptionAvailability>()
        map[ColorOutputMode.AUTO] = ColorOptionAvailability(
            ColorOutputMode.AUTO, true, "根据片源、设备能力与已验证内核路径自动选择",
        )
        map[ColorOutputMode.NATIVE] = nativeAvailability(kind, info, caps, engine)
        map[ColorOutputMode.FORCE_SDR] = forceSdrAvailability(kind, info, engine)
        map[ColorOutputMode.HDR10_COMPAT] = hdr10CompatAvailability(kind, info)
        map[ColorOutputMode.DV_COMPAT] = dvCompatAvailability(kind, info, engine)
        return map
    }

    private fun nativeAvailability(
        kind: VideoFormatKind,
        info: VideoFormatInfo,
        caps: DeviceColorCapabilities,
        engine: VerifiedEngineCapabilities,
    ): ColorOptionAvailability {
        fun unavailable(reason: String) = ColorOptionAvailability(ColorOutputMode.NATIVE, false, reason)
        fun available(reason: String) = ColorOptionAvailability(ColorOutputMode.NATIVE, true, reason)
        return when (kind) {
            VideoFormatKind.SDR_BT709 -> available("SDR 片源直接输出")
            VideoFormatKind.HDR10, VideoFormatKind.HDR10_PLUS -> when {
                caps.hdr10 == ColorCapabilityStatus.UNKNOWN -> unavailable("设备 HDR10 显示能力未知")
                caps.hdr10 == ColorCapabilityStatus.UNSUPPORTED -> unavailable("设备显示链路不支持 HDR10")
                !engine.hdr10NativePassthrough -> unavailable("当前内核未验证 HDR10 原生输出")
                else -> available("设备显示链路支持 HDR10 且内核可原生输出")
            }
            VideoFormatKind.HLG -> when {
                caps.hlg == ColorCapabilityStatus.UNKNOWN -> unavailable("设备 HLG 显示能力未知")
                caps.hlg == ColorCapabilityStatus.UNSUPPORTED -> unavailable("设备显示链路不支持 HLG")
                !engine.hlgNativePassthrough -> unavailable("当前内核未验证 HLG 原生输出")
                else -> available("设备显示链路支持 HLG 且内核可原生输出")
            }
            VideoFormatKind.DV_P5, VideoFormatKind.DV_P7, VideoFormatKind.DV_P8_1, VideoFormatKind.DV_P8_4,
            VideoFormatKind.DV_OTHER -> {
                if (kind == VideoFormatKind.DV_OTHER) return unavailable("未验证的杜比视界配置不支持原生输出")
                val baseOk = when (kind) {
                    VideoFormatKind.DV_P7, VideoFormatKind.DV_P8_1 -> info.dvCompatBase == DolbyVisionCompatBase.HDR10
                    VideoFormatKind.DV_P8_4 -> info.dvCompatBase == DolbyVisionCompatBase.HLG
                    else -> true
                }
                when {
                    !baseOk -> unavailable("未确认兼容基础层，无法按原生杜比视界输出")
                    caps.dolbyVision == ColorCapabilityStatus.UNKNOWN -> unavailable("设备杜比视界显示能力未知")
                    caps.dolbyVision == ColorCapabilityStatus.UNSUPPORTED -> unavailable("设备显示链路不支持杜比视界")
                    !engine.dvNativePassthrough -> unavailable("当前内核未验证可原生透传杜比视界")
                    !dvNativeAvailable(kind, caps, engine) -> unavailable("设备未验证支持该杜比视界配置的原生显示")
                    else -> available("设备与内核已确认支持该杜比视界配置原生输出")
                }
            }
            VideoFormatKind.UNKNOWN -> unavailable("片源格式未知，无法确认原生输出能力")
            VideoFormatKind.CONFLICT -> unavailable("片源元数据冲突，无法确认原生输出能力")
        }
    }

    private fun forceSdrAvailability(
        kind: VideoFormatKind,
        info: VideoFormatInfo,
        engine: VerifiedEngineCapabilities,
    ): ColorOptionAvailability {
        fun unavailable(reason: String) = ColorOptionAvailability(ColorOutputMode.FORCE_SDR, false, reason)
        fun available(reason: String) = ColorOptionAvailability(ColorOutputMode.FORCE_SDR, true, reason)
        return when (kind) {
            VideoFormatKind.SDR_BT709 -> available("SDR 片源直接输出")
            VideoFormatKind.HDR10, VideoFormatKind.HDR10_PLUS ->
                if (engine.hdr10ToSdrToneMap) available("执行一次 PQ → SDR 色调映射") else unavailable("当前内核未验证 HDR10 → SDR 色调映射")
            VideoFormatKind.HLG ->
                if (engine.hlgToSdrToneMap) available("执行一次 HLG → SDR 映射") else unavailable("当前内核未验证 HLG → SDR 映射")
            VideoFormatKind.DV_P5 -> if (engine.canReconstructDv(DolbyVisionProfile.P5)) {
                available("使用已验证的杜比视界 P5 颜色重建路径输出 SDR")
            } else {
                unavailable("尚无已验证的杜比视界 P5 颜色重建路径，禁止剥离元数据按 HDR10 或普通色调映射输出")
            }
            VideoFormatKind.DV_P7, VideoFormatKind.DV_P8_1 -> when {
                info.dvCompatBase != DolbyVisionCompatBase.HDR10 -> unavailable("未确认 HDR10 兼容基础层，不能按兼容基础层转换为 SDR")
                engine.hdr10ToSdrToneMap -> available("按 HDR10 兼容基础层色调映射到 SDR（忽略增强层）")
                else -> unavailable("当前内核未验证 HDR10 → SDR 色调映射")
            }
            VideoFormatKind.DV_P8_4 -> when {
                info.dvCompatBase != DolbyVisionCompatBase.HLG -> unavailable("未确认 HLG 兼容基础层，不能按兼容基础层转换为 SDR")
                engine.hlgToSdrToneMap -> available("按 HLG 兼容基础层映射到 SDR（忽略增强层）")
                else -> unavailable("当前内核未验证 HLG → SDR 映射")
            }
            VideoFormatKind.DV_OTHER -> when (info.dvCompatBase) {
                DolbyVisionCompatBase.HDR10 -> if (engine.hdr10ToSdrToneMap) {
                    available("按 HDR10 兼容基础层色调映射到 SDR")
                } else {
                    unavailable("当前内核未验证 HDR10 → SDR 色调映射")
                }
                DolbyVisionCompatBase.HLG -> if (engine.hlgToSdrToneMap) {
                    available("按 HLG 兼容基础层映射到 SDR")
                } else {
                    unavailable("当前内核未验证 HLG → SDR 映射")
                }
                else -> unavailable("该杜比视界配置未确认兼容基础层，且没有已验证的颜色重建路径")
            }
            VideoFormatKind.UNKNOWN -> available("格式未知，无法确认转换路径，将保持安全直通播放")
            VideoFormatKind.CONFLICT -> available("元数据冲突，无法确认转换路径，将保持安全直通播放")
        }
    }

    private fun hdr10CompatAvailability(
        kind: VideoFormatKind,
        info: VideoFormatInfo,
    ): ColorOptionAvailability {
        fun unavailable(reason: String) = ColorOptionAvailability(ColorOutputMode.HDR10_COMPAT, false, reason)
        fun available(reason: String) = ColorOptionAvailability(ColorOutputMode.HDR10_COMPAT, true, reason)
        return when (kind) {
            VideoFormatKind.HDR10 -> available("按 HDR10 基础层输出")
            VideoFormatKind.HDR10_PLUS -> available("按 HDR10 基础层输出，不应用 HDR10+ 动态元数据")
            VideoFormatKind.DV_P5 -> unavailable("杜比视界 P5 无 HDR10 兼容基础层，禁止剥离元数据按 HDR10 播放")
            VideoFormatKind.DV_P7, VideoFormatKind.DV_P8_1 ->
                if (info.dvCompatBase == DolbyVisionCompatBase.HDR10) {
                    available("按 HDR10 兼容基础层输出（忽略杜比视界增强层与动态元数据）")
                } else {
                    unavailable("未确认 HDR10 兼容基础层")
                }
            VideoFormatKind.DV_P8_4 -> unavailable("杜比视界 P8.4 使用 HLG 兼容基础层，不支持 HDR10 兼容模式")
            VideoFormatKind.DV_OTHER ->
                if (info.dvCompatBase == DolbyVisionCompatBase.HDR10) {
                    available("按 HDR10 兼容基础层输出")
                } else {
                    unavailable("未确认 HDR10 兼容基础层")
                }
            VideoFormatKind.HLG -> unavailable("片源为 HLG，不支持 HDR10 兼容模式")
            VideoFormatKind.SDR_BT709 -> unavailable("片源已是 SDR，无需 HDR10 兼容模式")
            VideoFormatKind.UNKNOWN -> unavailable("片源格式未知，无法确认 HDR10 兼容基础层")
            VideoFormatKind.CONFLICT -> unavailable("元数据冲突，无法确认 HDR10 兼容基础层")
        }
    }

    private fun dvCompatAvailability(
        kind: VideoFormatKind,
        info: VideoFormatInfo,
        engine: VerifiedEngineCapabilities,
    ): ColorOptionAvailability {
        fun unavailable(reason: String) = ColorOptionAvailability(ColorOutputMode.DV_COMPAT, false, reason)
        fun available(reason: String) = ColorOptionAvailability(ColorOutputMode.DV_COMPAT, true, reason)
        if (kind !in DV_KINDS) return unavailable("片源不是杜比视界")
        val profile = when (kind) {
            VideoFormatKind.DV_P5 -> DolbyVisionProfile.P5
            VideoFormatKind.DV_P7 -> DolbyVisionProfile.P7
            VideoFormatKind.DV_P8_1 -> DolbyVisionProfile.P8_1
            VideoFormatKind.DV_P8_4 -> DolbyVisionProfile.P8_4
            else -> return unavailable("未验证的杜比视界配置，没有可用的颜色重建路径")
        }
        val baseConfirmed = when (kind) {
            VideoFormatKind.DV_P7, VideoFormatKind.DV_P8_1 -> info.dvCompatBase == DolbyVisionCompatBase.HDR10
            VideoFormatKind.DV_P8_4 -> info.dvCompatBase == DolbyVisionCompatBase.HLG
            else -> true
        }
        if (!baseConfirmed) return unavailable("未确认兼容基础层，无法选择杜比视界兼容模式")
        return if (engine.canReconstructDv(profile)) {
            available("使用已验证的杜比视界颜色重建路径")
        } else {
            unavailable("尚无已验证的杜比视界颜色重建路径（需完成第二内核真机准入验证）")
        }
    }
}
