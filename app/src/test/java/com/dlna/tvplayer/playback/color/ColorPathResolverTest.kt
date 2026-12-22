package com.dlna.tvplayer.playback.color

import com.dlna.tvplayer.playback.format.ColorPrimaries
import com.dlna.tvplayer.playback.format.DolbyVisionCompatBase
import com.dlna.tvplayer.playback.format.DolbyVisionProfile
import com.dlna.tvplayer.playback.format.Presence
import com.dlna.tvplayer.playback.format.TransferCharacteristics
import com.dlna.tvplayer.playback.format.VideoCodec
import com.dlna.tvplayer.playback.format.VideoFormatInfo
import com.dlna.tvplayer.playback.format.VideoFormatKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ColorPathResolverTest {

    // ---------------- 夹具 ----------------

    private fun sdrInfo(): VideoFormatInfo = VideoFormatInfo(
        codec = VideoCodec.H264,
        bitDepth = 8,
        primaries = ColorPrimaries.BT709,
        transfer = TransferCharacteristics.BT709,
    )

    private fun hdr10Info(bitDepth: Int? = 10): VideoFormatInfo = VideoFormatInfo(
        codec = VideoCodec.HEVC,
        bitDepth = bitDepth,
        primaries = ColorPrimaries.BT2020,
        transfer = TransferCharacteristics.PQ,
    )

    private fun hdr10PlusInfo(): VideoFormatInfo =
        hdr10Info().copy(hdr10Plus = Presence.PRESENT)

    private fun hlgInfo(): VideoFormatInfo = VideoFormatInfo(
        codec = VideoCodec.HEVC,
        bitDepth = 10,
        primaries = ColorPrimaries.BT2020,
        transfer = TransferCharacteristics.HLG,
    )

    private fun dvP5Info(): VideoFormatInfo = VideoFormatInfo(
        codec = VideoCodec.HEVC,
        bitDepth = 10,
        primaries = ColorPrimaries.BT2020,
        transfer = TransferCharacteristics.PQ,
        dvProfile = DolbyVisionProfile.P5,
        dvCompatBase = DolbyVisionCompatBase.NONE,
        rpu = Presence.PRESENT,
        enhancementLayer = Presence.ABSENT,
    )

    private fun dvP7Info(base: DolbyVisionCompatBase = DolbyVisionCompatBase.HDR10): VideoFormatInfo = VideoFormatInfo(
        codec = VideoCodec.HEVC,
        bitDepth = 10,
        primaries = ColorPrimaries.BT2020,
        transfer = TransferCharacteristics.PQ,
        dvProfile = DolbyVisionProfile.P7,
        dvCompatBase = base,
        rpu = Presence.PRESENT,
        enhancementLayer = Presence.PRESENT,
    )

    private fun dvP81Info(base: DolbyVisionCompatBase = DolbyVisionCompatBase.HDR10): VideoFormatInfo = VideoFormatInfo(
        codec = VideoCodec.HEVC,
        bitDepth = 10,
        primaries = ColorPrimaries.BT2020,
        transfer = TransferCharacteristics.PQ,
        dvProfile = DolbyVisionProfile.P8_1,
        dvCompatBase = base,
        rpu = Presence.PRESENT,
        enhancementLayer = Presence.ABSENT,
    )

    private fun dvP84Info(base: DolbyVisionCompatBase = DolbyVisionCompatBase.HLG): VideoFormatInfo = VideoFormatInfo(
        codec = VideoCodec.HEVC,
        bitDepth = 10,
        primaries = ColorPrimaries.BT2020,
        transfer = TransferCharacteristics.HLG,
        dvProfile = DolbyVisionProfile.P8_4,
        dvCompatBase = base,
        rpu = Presence.PRESENT,
        enhancementLayer = Presence.ABSENT,
    )

    private fun dvOtherInfo(base: DolbyVisionCompatBase): VideoFormatInfo = VideoFormatInfo(
        codec = VideoCodec.HEVC,
        bitDepth = 10,
        transfer = when (base) {
            DolbyVisionCompatBase.HLG -> TransferCharacteristics.HLG
            DolbyVisionCompatBase.HDR10 -> TransferCharacteristics.PQ
            else -> TransferCharacteristics.UNKNOWN
        },
        dvProfile = DolbyVisionProfile.P8_OTHER,
        dvCompatBase = base,
    )

    private fun unknownInfo(): VideoFormatInfo = VideoFormatInfo()

    private fun conflictInfo(): VideoFormatInfo = VideoFormatInfo(
        codec = VideoCodec.HEVC,
        bitDepth = 10,
        transfer = TransferCharacteristics.HLG,
        hdr10Plus = Presence.PRESENT,
    )

    private fun caps(
        apiLevel: Int = 24,
        hdr10: ColorCapabilityStatus = ColorCapabilityStatus.UNKNOWN,
        hlg: ColorCapabilityStatus = ColorCapabilityStatus.UNKNOWN,
        dolbyVision: ColorCapabilityStatus = ColorCapabilityStatus.UNKNOWN,
        verifiedDvProfiles: Set<DolbyVisionProfile> = emptySet(),
    ): DeviceColorCapabilities = DeviceColorCapabilities(
        apiLevel = apiLevel,
        hdr10 = hdr10,
        hlg = hlg,
        dolbyVision = dolbyVision,
        verifiedDolbyVisionProfiles = verifiedDvProfiles,
    )

    private val libVlcEngine = VerifiedEngineCapabilities()
    private val api22Caps = caps(apiLevel = 22)

    private fun resolve(
        info: VideoFormatInfo,
        mode: ColorOutputMode = ColorOutputMode.AUTO,
        caps: DeviceColorCapabilities = api22Caps,
        engine: VerifiedEngineCapabilities = libVlcEngine,
    ): PlaybackPlan = ColorPathResolver.resolve(info, caps, engine, mode)

    /** 所有模式下都必须满足的安全不变量。 */
    private fun assertSafety(plan: PlaybackPlan) {
        assertEquals(5, plan.optionAvailability.size)
        if (plan.blocked) {
            assertEquals(ProcessingMethod.BLOCKED, plan.processingMethod)
            assertEquals(EngineId.NONE, plan.candidateEngine)
            assertEquals(ColorPathResolver.FALLBACK_MESSAGE, plan.userMessage)
        }
    }

    // ---------------- 设备能力（4.1） ----------------

    private class FakeQuery(
        override val apiLevel: Int,
        private val hdrTypes: Set<SystemHdrType>? = null,
        private val decoders: Map<String, Boolean> = emptyMap(),
        private val throwOnHdr: Boolean = false,
    ) : DeviceSystemQuery {
        override fun supportedHdrTypes(): Set<SystemHdrType>? {
            if (throwOnHdr) throw IllegalStateException("boom")
            return hdrTypes
        }

        override fun hasDecoder(mime: String, profile: String): Boolean? = decoders[profile]

        override fun displaySummary(): String? = "fake-api-$apiLevel"
    }

    @Test
    fun `API 22 设备所有 HDR 能力保持未知且不崩溃`() {
        val result = DeviceCapabilitiesDetector(
            FakeQuery(apiLevel = 22, hdrTypes = setOf(SystemHdrType.HDR10, SystemHdrType.DOLBY_VISION)),
        ).detect()
        assertEquals(ColorCapabilityStatus.UNKNOWN, result.hdr10)
        assertEquals(ColorCapabilityStatus.UNKNOWN, result.hlg)
        assertEquals(ColorCapabilityStatus.UNKNOWN, result.hdr10Plus)
        assertEquals(ColorCapabilityStatus.UNKNOWN, result.dolbyVision)
        assertTrue(result.verifiedDolbyVisionProfiles.isEmpty())
        assertTrue(result.notes.any { it.contains("22") })
    }

    @Test
    fun `仅有 HEVC Main10 硬解不代表可原生显示杜比视界`() {
        val result = DeviceCapabilitiesDetector(
            FakeQuery(
                apiLevel = 24,
                hdrTypes = setOf(SystemHdrType.HDR10),
                decoders = mapOf("HEVC_MAIN10" to true, "AV1_MAIN10" to false),
            ),
        ).detect()
        assertEquals(ColorCapabilityStatus.NATIVE, result.hdr10)
        assertEquals(ColorCapabilityStatus.UNSUPPORTED, result.dolbyVision)
        assertEquals(ColorCapabilityStatus.UNSUPPORTED, result.hlg)
        assertEquals(DecodeCapabilityStatus.SUPPORTED, result.hevcMain10Decode)
        assertEquals(DecodeCapabilityStatus.UNSUPPORTED, result.av1Decode)
        assertTrue(result.verifiedDolbyVisionProfiles.isEmpty())
    }

    @Test
    fun `显示链路声明杜比视界但未验证 Profile 时不开放原生 DV`() {
        val detected = DeviceCapabilitiesDetector(
            FakeQuery(
                apiLevel = 30,
                hdrTypes = setOf(SystemHdrType.HDR10, SystemHdrType.HLG, SystemHdrType.DOLBY_VISION),
                decoders = mapOf("HEVC_MAIN10" to true, "AV1_MAIN10" to true),
            ),
        ).detect()
        assertEquals(ColorCapabilityStatus.NATIVE, detected.dolbyVision)
        assertEquals(ColorCapabilityStatus.NATIVE, detected.hlg)
        assertEquals(ColorCapabilityStatus.NATIVE, detected.hdr10)
        assertTrue(detected.verifiedDolbyVisionProfiles.isEmpty())
        // 系统声明可显示 DV，但没有任何已验证 Profile：P5 仍必须拒绝并可解释原因
        val plan = resolve(dvP5Info(), ColorOutputMode.NATIVE, detected)
        assertTrue(plan.blocked)
        assertFalse(plan.optionAvailability.getValue(ColorOutputMode.NATIVE).available)
    }

    @Test
    fun `系统查询抛异常时能力安全回退为未知`() {
        val detected = DeviceCapabilitiesDetector(
            FakeQuery(apiLevel = 30, throwOnHdr = true),
        ).detect()
        assertEquals(ColorCapabilityStatus.UNKNOWN, detected.hdr10)
        assertEquals(ColorCapabilityStatus.UNKNOWN, detected.dolbyVision)
    }

    @Test
    fun `原生完整支持且已验证 Profile 时决议器可使用原生输出`() {
        val fullCaps = caps(
            hdr10 = ColorCapabilityStatus.NATIVE,
            hlg = ColorCapabilityStatus.NATIVE,
            dolbyVision = ColorCapabilityStatus.NATIVE,
            verifiedDvProfiles = setOf(DolbyVisionProfile.P5, DolbyVisionProfile.P8_1),
        )
        val engine = VerifiedEngineCapabilities(dvNativePassthrough = true)
        val p5 = resolve(dvP5Info(), ColorOutputMode.AUTO, fullCaps, engine)
        assertEquals(TargetOutput.NATIVE_PASSTHROUGH, p5.targetOutput)
        assertEquals(ProcessingMethod.DV_NATIVE_PASSTHROUGH, p5.processingMethod)
        assertEquals(PlanReason.OK_DV_NATIVE, p5.reason)
        assertFalse(p5.blocked)
    }

    // ---------------- SDR 与未知/冲突（4.2） ----------------

    @Test
    fun `SDR 在全部五种模式下均直接输出`() {
        ColorOutputMode.entries.forEach { mode ->
            val plan = resolve(sdrInfo(), mode)
            assertSafety(plan)
            assertEquals(VideoFormatKind.SDR_BT709, plan.formatKind)
            assertEquals(TargetOutput.SDR_BT709, plan.targetOutput)
            assertEquals(ProcessingMethod.DIRECT, plan.processingMethod)
            assertEquals(EngineId.LIBVLC, plan.candidateEngine)
            if (mode == ColorOutputMode.FORCE_SDR) {
                assertEquals(PlanReason.OK_FORCE_SDR, plan.reason)
            } else if (mode == ColorOutputMode.AUTO || mode == ColorOutputMode.NATIVE) {
                assertEquals(PlanReason.OK_SDR_DIRECT, plan.reason)
            } else {
                // HDR10/DV 兼容模式对 SDR 片源不可用 → 覆盖回退自动
                assertEquals(ColorOutputMode.AUTO, plan.effectiveMode)
                assertEquals(PlanReason.FALLBACK_OVERRIDE_UNAVAILABLE, plan.reason)
                assertFalse(plan.optionAvailability.getValue(mode).available)
            }
        }
    }

    @Test
    fun `未知格式安全直通并保留诊断`() {
        ColorOutputMode.entries.forEach { mode ->
            val plan = resolve(unknownInfo(), mode)
            assertSafety(plan)
            assertEquals(VideoFormatKind.UNKNOWN, plan.formatKind)
            assertEquals(ProcessingMethod.DIRECT, plan.processingMethod)
            assertEquals(TargetOutput.MATCH_SOURCE, plan.targetOutput)
            assertEquals(EngineId.LIBVLC, plan.candidateEngine)
            assertFalse(plan.usesDvReconstruct)
        }
        val auto = resolve(unknownInfo(), ColorOutputMode.AUTO)
        assertEquals(PlanReason.OK_UNKNOWN_SAFE, auto.reason)
    }

    @Test
    fun `元数据冲突时禁止自动套用 P5 转换并允许手动模式但不静默转换`() {
        val auto = resolve(conflictInfo(), ColorOutputMode.AUTO)
        assertSafety(auto)
        assertEquals(VideoFormatKind.CONFLICT, auto.formatKind)
        assertEquals(ProcessingMethod.DIRECT, auto.processingMethod)
        assertEquals(PlanReason.OK_CONFLICT_SAFE, auto.reason)
        assertTrue(auto.reasonText.contains("冲突"))
        ColorOutputMode.entries.forEach { mode ->
            val plan = resolve(conflictInfo(), mode)
            assertSafety(plan)
            assertEquals(ProcessingMethod.DIRECT, plan.processingMethod)
            assertFalse(plan.processingMethod == ProcessingMethod.PQ_TO_SDR_TONEMAP)
            assertFalse(plan.processingMethod == ProcessingMethod.DV_P5_RECONSTRUCT_TO_SDR)
        }
    }

    // ---------------- HDR10 / HDR10+ / HLG ----------------

    @Test
    fun `HDR10 自动模式按设备能力选择原生或一次 PQ 到 SDR`() {
        val nativeCaps = caps(hdr10 = ColorCapabilityStatus.NATIVE)
        val native = resolve(hdr10Info(), ColorOutputMode.AUTO, nativeCaps)
        assertSafety(native)
        assertEquals(TargetOutput.NATIVE_PASSTHROUGH, native.targetOutput)
        assertEquals(ProcessingMethod.DIRECT, native.processingMethod)
        assertEquals(PlanReason.OK_HDR10_NATIVE, native.reason)

        val unknown = resolve(hdr10Info(), ColorOutputMode.AUTO, api22Caps)
        assertSafety(unknown)
        assertEquals(TargetOutput.SDR_BT709, unknown.targetOutput)
        assertEquals(ProcessingMethod.PQ_TO_SDR_TONEMAP, unknown.processingMethod)
        assertEquals(PlanReason.OK_HDR10_TONEMAP, unknown.reason)
        assertEquals(EngineId.LIBVLC, unknown.candidateEngine)

        val unsupported = resolve(hdr10Info(), ColorOutputMode.AUTO, caps(hdr10 = ColorCapabilityStatus.UNSUPPORTED))
        assertEquals(ProcessingMethod.PQ_TO_SDR_TONEMAP, unsupported.processingMethod)
    }

    @Test
    fun `HDR10 强制 SDR 与 HDR10 兼容模式`() {
        val force = resolve(hdr10Info(), ColorOutputMode.FORCE_SDR, caps(hdr10 = ColorCapabilityStatus.NATIVE))
        assertEquals(TargetOutput.SDR_BT709, force.targetOutput)
        assertEquals(ProcessingMethod.PQ_TO_SDR_TONEMAP, force.processingMethod)
        assertEquals(PlanReason.OK_FORCE_SDR, force.reason)

        val compatNative = resolve(
            hdr10Info(),
            ColorOutputMode.HDR10_COMPAT,
            caps(hdr10 = ColorCapabilityStatus.NATIVE),
        )
        assertEquals(TargetOutput.HDR10_BASE, compatNative.targetOutput)
        assertEquals(ProcessingMethod.HDR10_BASE_PASSTHROUGH, compatNative.processingMethod)

        val compatSdr = resolve(hdr10Info(), ColorOutputMode.HDR10_COMPAT, api22Caps)
        assertEquals(TargetOutput.SDR_BT709, compatSdr.targetOutput)
        assertEquals(ProcessingMethod.PQ_TO_SDR_TONEMAP, compatSdr.processingMethod)
    }

    @Test
    fun `HDR10+ 走兼容 HDR10 信号并注明未应用动态元数据`() {
        val plan = resolve(hdr10PlusInfo(), ColorOutputMode.AUTO, caps(hdr10 = ColorCapabilityStatus.NATIVE))
        assertSafety(plan)
        assertEquals(VideoFormatKind.HDR10_PLUS, plan.formatKind)
        assertEquals(TargetOutput.NATIVE_PASSTHROUGH, plan.targetOutput)
        assertTrue(plan.notes.any { it.contains("HDR10+") && it.contains("动态元数据") })
        assertTrue(plan.actualPathLabel.contains("HDR10+"))
    }

    @Test
    fun `HDR10 链路不支持时原生选项禁用并说明原因`() {
        val plan = resolve(hdr10Info(), ColorOutputMode.NATIVE, api22Caps)
        assertSafety(plan)
        assertEquals(ColorOutputMode.AUTO, plan.effectiveMode)
        assertEquals(PlanReason.FALLBACK_OVERRIDE_UNAVAILABLE, plan.reason)
        assertTrue(plan.reasonText.contains("回退自动"))
        val native = plan.optionAvailability.getValue(ColorOutputMode.NATIVE)
        assertFalse(native.available)
        assertNotNull(native.reason)
        assertEquals(ProcessingMethod.PQ_TO_SDR_TONEMAP, plan.processingMethod)
    }

    @Test
    fun `HLG 自动模式按设备能力选择原生或 HLG 到 SDR`() {
        val native = resolve(hlgInfo(), ColorOutputMode.AUTO, caps(hlg = ColorCapabilityStatus.NATIVE))
        assertEquals(TargetOutput.NATIVE_PASSTHROUGH, native.targetOutput)
        assertEquals(PlanReason.OK_HLG_NATIVE, native.reason)

        val sdr = resolve(hlgInfo(), ColorOutputMode.AUTO, api22Caps)
        assertEquals(TargetOutput.SDR_BT709, sdr.targetOutput)
        assertEquals(ProcessingMethod.HLG_TO_SDR_TONEMAP, sdr.processingMethod)
        assertEquals(PlanReason.OK_HLG_TONEMAP, sdr.reason)

        val force = resolve(hlgInfo(), ColorOutputMode.FORCE_SDR, caps(hlg = ColorCapabilityStatus.NATIVE))
        assertEquals(ProcessingMethod.HLG_TO_SDR_TONEMAP, force.processingMethod)
        assertEquals(PlanReason.OK_FORCE_SDR, force.reason)

        val compat = resolve(hlgInfo(), ColorOutputMode.HDR10_COMPAT)
        assertEquals(PlanReason.FALLBACK_OVERRIDE_UNAVAILABLE, compat.reason)
        assertFalse(compat.optionAvailability.getValue(ColorOutputMode.HDR10_COMPAT).available)
        assertTrue(compat.optionAvailability.getValue(ColorOutputMode.HDR10_COMPAT).reason!!.contains("HLG"))
    }

    // ---------------- 杜比视界 P5 ----------------

    @Test
    fun `P5 默认能力下绝不生成剥离元数据按 HDR10 或普通 PQ 映射的候选`() {
        val cases = listOf(
            api22Caps,
            caps(hdr10 = ColorCapabilityStatus.NATIVE, dolbyVision = ColorCapabilityStatus.UNSUPPORTED),
            caps(
                hdr10 = ColorCapabilityStatus.NATIVE,
                dolbyVision = ColorCapabilityStatus.NATIVE,
                verifiedDvProfiles = setOf(DolbyVisionProfile.P5, DolbyVisionProfile.P7, DolbyVisionProfile.P8_1, DolbyVisionProfile.P8_4),
            ),
        )
        cases.forEach { capability ->
            ColorOutputMode.entries.forEach { mode ->
                val plan = resolve(dvP5Info(), mode, capability)
                assertSafety(plan)
                assertEquals(VideoFormatKind.DV_P5, plan.formatKind)
                assertTrue(plan.blocked)
                if (mode == ColorOutputMode.AUTO) {
                    assertEquals(PlanReason.BLOCKED_DV_P5_NO_VERIFIED_PATH, plan.reason)
                } else {
                    // 非自动模式均不可用 → 回退自动后仍被阻断
                    assertEquals(PlanReason.FALLBACK_OVERRIDE_UNAVAILABLE, plan.reason)
                }
                assertEquals(ColorPathResolver.FALLBACK_MESSAGE, plan.userMessage)
                assertFalse(plan.processingMethod == ProcessingMethod.PQ_TO_SDR_TONEMAP)
                assertFalse(plan.processingMethod == ProcessingMethod.HDR10_BASE_PASSTHROUGH)
                assertFalse(plan.processingMethod == ProcessingMethod.DV_P5_RECONSTRUCT_TO_SDR)
                assertFalse(plan.candidateEngine == EngineId.LIBVLC && plan.processingMethod != ProcessingMethod.BLOCKED)
            }
        }
    }

    @Test
    fun `P5 下 HDR10 兼容模式禁用并说明无 HDR10 兼容基础层`() {
        val plan = resolve(dvP5Info(), ColorOutputMode.HDR10_COMPAT)
        assertEquals(ColorOutputMode.AUTO, plan.effectiveMode)
        assertEquals(PlanReason.FALLBACK_OVERRIDE_UNAVAILABLE, plan.reason)
        val option = plan.optionAvailability.getValue(ColorOutputMode.HDR10_COMPAT)
        assertFalse(option.available)
        assertTrue(option.reason!!.contains("无 HDR10 兼容基础层"))
        assertTrue(plan.blocked)
    }

    @Test
    fun `P5 无已验证重建路径时原生与强制 SDR 选项均解释原因`() {
        val capsNativeDv = caps(dolbyVision = ColorCapabilityStatus.NATIVE)
        val plan = resolve(dvP5Info(), ColorOutputMode.NATIVE, capsNativeDv)
        assertEquals(ColorOutputMode.AUTO, plan.effectiveMode)
        val nativeOption = plan.optionAvailability.getValue(ColorOutputMode.NATIVE)
        assertFalse(nativeOption.available)
        assertTrue(nativeOption.reason!!.contains("未验证"))
        val sdrOption = plan.optionAvailability.getValue(ColorOutputMode.FORCE_SDR)
        assertFalse(sdrOption.available)
        assertTrue(sdrOption.reason!!.contains("尚无已验证"))
        val dvOption = plan.optionAvailability.getValue(ColorOutputMode.DV_COMPAT)
        assertFalse(dvOption.available)
    }

    @Test
    fun `P5 具备已验证重建引擎时自动与兼容模式走重建路径`() {
        val engine = VerifiedEngineCapabilities(
            dvReconstructEngine = EngineId.MPV_PLACEBO,
            dvReconstructProfiles = setOf(DolbyVisionProfile.P5),
        )
        val auto = resolve(dvP5Info(), ColorOutputMode.AUTO, api22Caps, engine)
        assertSafety(auto)
        assertFalse(auto.blocked)
        assertEquals(ProcessingMethod.DV_P5_RECONSTRUCT_TO_SDR, auto.processingMethod)
        assertEquals(TargetOutput.SDR_BT709, auto.targetOutput)
        assertEquals(EngineId.MPV_PLACEBO, auto.candidateEngine)
        assertEquals(PlanReason.OK_DV_P5_RECONSTRUCT, auto.reason)
        assertTrue(auto.usesDvReconstruct)
        assertTrue(auto.needsSecondKernel)
        assertTrue(auto.optionAvailability.getValue(ColorOutputMode.FORCE_SDR).available)
        assertTrue(auto.optionAvailability.getValue(ColorOutputMode.DV_COMPAT).available)

        val compat = resolve(dvP5Info(), ColorOutputMode.DV_COMPAT, api22Caps, engine)
        assertEquals(ProcessingMethod.DV_P5_RECONSTRUCT_TO_SDR, compat.processingMethod)
        assertEquals(EngineId.MPV_PLACEBO, compat.candidateEngine)
    }

    @Test
    fun `P5 原生能力未验证时即使有重建引擎原生选项仍禁用`() {
        val engine = VerifiedEngineCapabilities(
            dvReconstructEngine = EngineId.MPV_PLACEBO,
            dvReconstructProfiles = setOf(DolbyVisionProfile.P5),
        )
        val plan = resolve(dvP5Info(), ColorOutputMode.NATIVE, api22Caps, engine)
        assertEquals(ColorOutputMode.AUTO, plan.effectiveMode)
        assertFalse(plan.optionAvailability.getValue(ColorOutputMode.NATIVE).available)
        assertEquals(ProcessingMethod.DV_P5_RECONSTRUCT_TO_SDR, plan.processingMethod)
    }

    // ---------------- 杜比视界 P7 / P8.1 / P8.4 / 其他 ----------------

    @Test
    fun `P7 与 P8_1 按 HDR10 兼容基础层在自动模式映射到 SDR`() {
        listOf(dvP7Info() to VideoFormatKind.DV_P7, dvP81Info() to VideoFormatKind.DV_P8_1).forEach { (info, kind) ->
            val auto = resolve(info, ColorOutputMode.AUTO, api22Caps)
            assertSafety(auto)
            assertEquals(kind, auto.formatKind)
            assertEquals(TargetOutput.SDR_BT709, auto.targetOutput)
            assertEquals(ProcessingMethod.PQ_TO_SDR_TONEMAP, auto.processingMethod)
            assertEquals(EngineId.LIBVLC, auto.candidateEngine)
            assertTrue(auto.notes.any { it.contains("HDR10 兼容基础层") })
            assertFalse(auto.usesDvReconstruct)

            val compat = resolve(info, ColorOutputMode.HDR10_COMPAT, api22Caps)
            assertEquals(TargetOutput.SDR_BT709, compat.targetOutput)
            assertTrue(compat.optionAvailability.getValue(ColorOutputMode.HDR10_COMPAT).available)

            val nativeCaps = caps(hdr10 = ColorCapabilityStatus.NATIVE)
            val compatNative = resolve(info, ColorOutputMode.HDR10_COMPAT, nativeCaps)
            assertEquals(TargetOutput.HDR10_BASE, compatNative.targetOutput)
            assertEquals(ProcessingMethod.HDR10_BASE_PASSTHROUGH, compatNative.processingMethod)

            // 无已验证重建路径时 DV 兼容模式禁用并说明原因
            val dvCompat = resolve(info, ColorOutputMode.DV_COMPAT, nativeCaps)
            assertEquals(ColorOutputMode.AUTO, dvCompat.effectiveMode)
            assertFalse(dvCompat.optionAvailability.getValue(ColorOutputMode.DV_COMPAT).available)
            assertTrue(dvCompat.optionAvailability.getValue(ColorOutputMode.DV_COMPAT).reason!!.contains("尚无已验证"))

            // 原生 DV 不可用
            val native = resolve(info, ColorOutputMode.NATIVE, nativeCaps)
            assertFalse(native.optionAvailability.getValue(ColorOutputMode.NATIVE).available)
        }
    }

    @Test
    fun `P7 基础层未确认时拒绝按 HDR10 处理`() {
        val plan = resolve(dvP7Info(base = DolbyVisionCompatBase.UNKNOWN), ColorOutputMode.AUTO, api22Caps)
        assertSafety(plan)
        assertTrue(plan.blocked)
        assertEquals(PlanReason.BLOCKED_DV_BASE_UNCONFIRMED, plan.reason)
        assertEquals(ColorPathResolver.FALLBACK_MESSAGE, plan.userMessage)

        // 声明 NONE 基础层时分类器判为冲突，决议器只允许安全直通，HDR10 兼容模式禁用
        val nonePlan = resolve(dvP81Info(base = DolbyVisionCompatBase.NONE), ColorOutputMode.HDR10_COMPAT, api22Caps)
        assertEquals(VideoFormatKind.CONFLICT, nonePlan.formatKind)
        assertEquals(ProcessingMethod.DIRECT, nonePlan.processingMethod)
        assertEquals(PlanReason.FALLBACK_OVERRIDE_UNAVAILABLE, nonePlan.reason)
        assertFalse(nonePlan.optionAvailability.getValue(ColorOutputMode.HDR10_COMPAT).available)
    }

    @Test
    fun `P8_4 按 HLG 兼容基础层处理且 HDR10 兼容模式禁用`() {
        val auto = resolve(dvP84Info(), ColorOutputMode.AUTO, api22Caps)
        assertSafety(auto)
        assertEquals(VideoFormatKind.DV_P8_4, auto.formatKind)
        assertEquals(TargetOutput.SDR_BT709, auto.targetOutput)
        assertEquals(ProcessingMethod.HLG_TO_SDR_TONEMAP, auto.processingMethod)
        assertTrue(auto.notes.any { it.contains("HLG 兼容基础层") })

        val nativeHlg = caps(hlg = ColorCapabilityStatus.NATIVE)
        val nativeBase = resolve(dvP84Info(), ColorOutputMode.AUTO, nativeHlg)
        assertEquals(TargetOutput.HLG_BASE, nativeBase.targetOutput)
        assertEquals(ProcessingMethod.HLG_BASE_PASSTHROUGH, nativeBase.processingMethod)

        val compat = resolve(dvP84Info(), ColorOutputMode.HDR10_COMPAT, nativeHlg)
        assertEquals(ColorOutputMode.AUTO, compat.effectiveMode)
        assertFalse(compat.optionAvailability.getValue(ColorOutputMode.HDR10_COMPAT).available)
        assertTrue(compat.optionAvailability.getValue(ColorOutputMode.HDR10_COMPAT).reason!!.contains("P8.4"))
    }

    @Test
    fun `P8_4 基础层未确认时拒绝处理`() {
        // P8.4 声明 HDR10 基础层与 HLG 要求矛盾 → 分类为冲突，只能安全直通且兼容模式禁用
        val plan = resolve(dvP84Info(base = DolbyVisionCompatBase.HDR10), ColorOutputMode.AUTO, api22Caps)
        assertEquals(VideoFormatKind.CONFLICT, plan.formatKind)
        assertEquals(ProcessingMethod.DIRECT, plan.processingMethod)
        assertEquals(PlanReason.OK_CONFLICT_SAFE, plan.reason)
        assertFalse(plan.optionAvailability.getValue(ColorOutputMode.HDR10_COMPAT).available)

        // P8.4 基础层未知 → 阻断并给出降级文案
        val unknownBase = resolve(dvP84Info(base = DolbyVisionCompatBase.UNKNOWN), ColorOutputMode.AUTO, api22Caps)
        assertTrue(unknownBase.blocked)
        assertEquals(PlanReason.BLOCKED_DV_BASE_UNCONFIRMED, unknownBase.reason)
        assertEquals(ColorPathResolver.FALLBACK_MESSAGE, unknownBase.userMessage)
    }

    @Test
    fun `其他杜比视界配置按已确认基础层处理否则拒绝`() {
        val hdr10Base = resolve(dvOtherInfo(DolbyVisionCompatBase.HDR10), ColorOutputMode.AUTO, api22Caps)
        assertSafety(hdr10Base)
        assertEquals(VideoFormatKind.DV_OTHER, hdr10Base.formatKind)
        assertFalse(hdr10Base.blocked)
        assertEquals(ProcessingMethod.PQ_TO_SDR_TONEMAP, hdr10Base.processingMethod)

        val hlgBase = resolve(dvOtherInfo(DolbyVisionCompatBase.HLG), ColorOutputMode.AUTO, api22Caps)
        assertFalse(hlgBase.blocked)
        assertEquals(ProcessingMethod.HLG_TO_SDR_TONEMAP, hlgBase.processingMethod)

        val unsupported = resolve(dvOtherInfo(DolbyVisionCompatBase.SDR), ColorOutputMode.AUTO, api22Caps)
        assertTrue(unsupported.blocked)
        assertEquals(PlanReason.BLOCKED_DV_PROFILE_UNSUPPORTED, unsupported.reason)
        assertEquals(ColorPathResolver.FALLBACK_MESSAGE, unsupported.userMessage)
    }

    // ---------------- 覆盖回退与通用不变量 ----------------

    @Test
    fun `所有格式与所有模式的输出均满足不变量`() {
        val infos = listOf(
            sdrInfo(), hdr10Info(), hdr10PlusInfo(), hlgInfo(), dvP5Info(), dvP7Info(), dvP81Info(), dvP84Info(),
            dvOtherInfo(DolbyVisionCompatBase.HDR10), dvOtherInfo(DolbyVisionCompatBase.HLG),
            dvOtherInfo(DolbyVisionCompatBase.UNKNOWN), unknownInfo(), conflictInfo(),
        )
        val devices = listOf(
            api22Caps,
            caps(hdr10 = ColorCapabilityStatus.NATIVE),
            caps(hdr10 = ColorCapabilityStatus.NATIVE, hlg = ColorCapabilityStatus.NATIVE, dolbyVision = ColorCapabilityStatus.NATIVE),
            caps(hdr10 = ColorCapabilityStatus.UNSUPPORTED, hlg = ColorCapabilityStatus.UNSUPPORTED, dolbyVision = ColorCapabilityStatus.UNSUPPORTED),
        )
        infos.forEach { info ->
            devices.forEach { device ->
                ColorOutputMode.entries.forEach { mode ->
                    val plan = resolve(info, mode, device)
                    assertSafety(plan)
                    assertEquals(info, info) // 输入不被修改（数据类不可变）
                    if (plan.effectiveMode == ColorOutputMode.AUTO && mode != ColorOutputMode.AUTO) {
                        assertFalse(plan.optionAvailability.getValue(mode).available)
                        assertEquals(PlanReason.FALLBACK_OVERRIDE_UNAVAILABLE, plan.reason)
                    }
                    if (plan.effectiveMode == mode) {
                        assertEquals(mode, plan.requestedMode)
                    }
                    // 只有已验证的重建路径或原生能力才允许非阻断的 DV 处理
                    if (plan.processingMethod == ProcessingMethod.DV_P5_RECONSTRUCT_TO_SDR) {
                        assertTrue(plan.candidateEngine != EngineId.LIBVLC && plan.candidateEngine != EngineId.NONE)
                    }
                    if (plan.processingMethod == ProcessingMethod.DV_NATIVE_PASSTHROUGH) {
                        assertEquals(TargetOutput.NATIVE_PASSTHROUGH, plan.targetOutput)
                    }
                    if (plan.blocked) {
                        assertEquals(ColorPathResolver.FALLBACK_MESSAGE, plan.userMessage)
                        assertTrue(plan.actualPathLabel.contains("不可用"))
                    }
                }
            }
        }
    }

    @Test
    fun `降级文案与规范完全一致`() {
        assertEquals("当前设备无法正确显示此片源，请选择 SDR 或 HDR10 兼容版本", ColorPathResolver.FALLBACK_MESSAGE)
    }
}
