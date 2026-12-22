package com.dlna.tvplayer.playback.format

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class VideoFormatProbeTest {

    // ---------- 字节夹具构建工具 ----------

    private fun u32(value: Int): ByteArray = byteArrayOf(
        ((value ushr 24) and 0xFF).toByte(),
        ((value ushr 16) and 0xFF).toByte(),
        ((value ushr 8) and 0xFF).toByte(),
        (value and 0xFF).toByte(),
    )

    private fun u16(value: Int): ByteArray = byteArrayOf(((value ushr 8) and 0xFF).toByte(), (value and 0xFF).toByte())

    private fun box(type: String, body: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(u32(8 + body.size))
        out.write(type.toByteArray(Charsets.ISO_8859_1))
        out.write(body)
        return out.toByteArray()
    }

    private fun colr(primaries: Int, transfer: Int, matrix: Int, fullRange: Boolean = false): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("nclx".toByteArray(Charsets.ISO_8859_1))
        out.write(u16(primaries))
        out.write(u16(transfer))
        out.write(u16(matrix))
        out.write(if (fullRange) 0x80 else 0x00)
        return box("colr", out.toByteArray())
    }

    private fun hvcC(bitDepth: Int = 10, chromaFormat: Int = 1): ByteArray {
        val body = ByteArray(23)
        body[0] = 1
        body[1] = (2).toByte() // main10
        body[12] = 120 // level 4.0
        body[16] = chromaFormat.toByte()
        body[17] = (bitDepth - 8).toByte()
        body[18] = (bitDepth - 8).toByte()
        return box("hvcC", body)
    }

    private fun av1C(bitDepth: Int = 10): ByteArray {
        val body = ByteArray(4)
        body[0] = 0x81.toByte()
        body[1] = 0
        body[2] = (if (bitDepth > 8) 0x40 else 0).toByte()
        return box("av1C", body)
    }

    private fun dvConfig(
        profile: Int,
        compatId: Int,
        rpu: Boolean = true,
        el: Boolean = false,
        bl: Boolean = true,
        level: Int = 6,
    ): ByteArray {
        val body = ByteArray(24)
        body[0] = 1
        body[1] = 0
        body[2] = ((profile shl 1) or ((level ushr 5) and 0x01)).toByte()
        body[3] = (((level and 0x1F) shl 3) or (if (rpu) 4 else 0) or (if (el) 2 else 0) or (if (bl) 1 else 0)).toByte()
        body[4] = (compatId shl 4).toByte()
        return body
    }

    private fun mp4File(
        fourcc: String = "hvc1",
        children: ByteArray,
        videoTrackCount: Int = 1,
        extraTrak: ByteArray = ByteArray(0),
    ): ByteArray {
        val entry = box(fourcc, ByteArray(78) + children)
        val stsd = box("stsd", ByteArray(4) + u32(1) + entry)
        val stbl = box("stbl", stsd)
        val minf = box("minf", stbl)
        val hdlr = box("hdlr", ByteArray(8) + "vide".toByteArray(Charsets.ISO_8859_1) + ByteArray(12))
        val mdia = box("mdia", hdlr + minf)
        val trak = box("trak", mdia)
        val moov = box("moov", (0 until videoTrackCount).fold(ByteArray(0)) { acc, _ -> acc + trak + extraTrak })
        val ftyp = box("ftyp", "isom".toByteArray(Charsets.ISO_8859_1) + u32(0) + "isom".toByteArray(Charsets.ISO_8859_1))
        return ftyp + moov
    }

    private fun u64(value: Long): ByteArray = ByteArray(8) { index ->
        ((value ushr ((7 - index) * 8)) and 0xFF).toByte()
    }

    /**
     * 模拟真实片源结构：ftyp + free + 64 位 largesize 的 mdat + 末尾超大 moov
     * （moov 内 stbl 带 2MB 以上采样表，整体超过旧实现的 2MB moov 上限）。
     */
    private fun mp4FileWithTrailingMoov(
        fourcc: String = "hev1",
        children: ByteArray,
        stszPadding: Int = 2 * 1024 * 1024 + 4096,
    ): ByteArray {
        val entry = box(fourcc, ByteArray(78) + children)
        val stsd = box("stsd", ByteArray(4) + u32(1) + entry)
        val stsz = box("stsz", ByteArray(12) + ByteArray(stszPadding))
        val stbl = box("stbl", stsd + stsz)
        val minf = box("minf", stbl)
        val hdlr = box("hdlr", ByteArray(8) + "vide".toByteArray(Charsets.ISO_8859_1) + ByteArray(12))
        val mdia = box("mdia", hdlr + minf)
        val trak = box("trak", mdia)
        val moov = box("moov", box("mvhd", ByteArray(16)) + trak)
        val ftyp = box("ftyp", "isom".toByteArray(Charsets.ISO_8859_1) + u32(0) + "isom".toByteArray(Charsets.ISO_8859_1))
        val free = box("free", ByteArray(1024))
        val mdatBody = ByteArray(2048)
        val mdat = u32(1) + "mdat".toByteArray(Charsets.ISO_8859_1) +
            u64((16 + mdatBody.size).toLong()) + mdatBody
        return ftyp + free + mdat + moov
    }

    private fun parseMp4(bytes: ByteArray): VideoFormatInfo =
        Mp4ProbeParser.parse(ByteArrayRangeSource(bytes))

    private fun mkvElement(id: ByteArray, body: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(id)
        val size = body.size
        when {
            size < 0x7F -> out.write(0x80 or size)
            size < 0x3FFF -> {
                out.write(0x40 or (size ushr 8))
                out.write(size and 0xFF)
            }
            else -> {
                out.write(0x20 or (size ushr 16))
                out.write((size ushr 8) and 0xFF)
                out.write(size and 0xFF)
            }
        }
        out.write(body)
        return out.toByteArray()
    }

    private fun id(vararg bytes: Int): ByteArray = ByteArray(bytes.size) { bytes[it].toByte() }

    private fun mkvUint(value: Int): ByteArray {
        return when {
            value < 0x80 -> byteArrayOf(value.toByte())
            value < 0x8000 -> byteArrayOf(((value ushr 8) and 0xFF).toByte(), (value and 0xFF).toByte())
            else -> u32(value)
        }
    }

    private fun mkvFile(
        codecId: String = "V_MPEGH/ISO/HEVC",
        codecPrivate: ByteArray? = null,
        colourChildren: ByteArray = ByteArray(0),
        mappings: ByteArray = ByteArray(0),
        entryExtras: ByteArray = ByteArray(0),
    ): ByteArray {
        var entryBody = mkvElement(id(0x83), mkvUint(1)) + mkvElement(id(0x86), codecId.toByteArray(Charsets.US_ASCII))
        if (codecPrivate != null) entryBody += mkvElement(id(0x63, 0xA2), codecPrivate)
        val videoBody = colourChildren + mappings
        if (videoBody.isNotEmpty()) entryBody += mkvElement(id(0xE0), videoBody)
        if (entryExtras.isNotEmpty()) entryBody += entryExtras
        val trackEntry = mkvElement(id(0xAE), entryBody)
        val tracks = mkvElement(id(0x16, 0x54, 0xAE, 0x6B), trackEntry)
        val segment = mkvElement(id(0x18, 0x53, 0x80, 0x67), tracks)
        val ebml = mkvElement(id(0x1A, 0x45, 0xDF, 0xA3), ByteArray(0))
        return ebml + segment
    }

    private fun mkvColour(primaries: Int, transfer: Int, matrix: Int, range: Int = 1): ByteArray {
        val body = mkvElement(id(0x55, 0xBB), mkvUint(primaries)) +
            mkvElement(id(0x55, 0xBA), mkvUint(transfer)) +
            mkvElement(id(0x55, 0xB1), mkvUint(matrix)) +
            mkvElement(id(0x55, 0xB9), mkvUint(range))
        return mkvElement(id(0x55, 0xB0), body)
    }

    private fun mkvDvMapping(config: ByteArray, type: Int = 0x64766343): ByteArray {
        val body = mkvElement(id(0x41, 0xE7), u32(type)) + mkvElement(id(0x41, 0xED), config)
        return mkvElement(id(0x41, 0xE4), body)
    }

    private fun hvcCBytes(bitDepth: Int = 10): ByteArray {
        val body = ByteArray(23)
        body[0] = 1
        body[1] = 2
        body[12] = 120
        body[16] = 1
        body[17] = (bitDepth - 8).toByte()
        body[18] = (bitDepth - 8).toByte()
        return body
    }

    // ---------- MP4 解析与分类 ----------

    @Test
    fun `MP4 H_264 SDR 保留 BT_709 路径`() {
        val bytes = mp4File("avc1", colr(1, 1, 1))
        val info = parseMp4(bytes)
        assertEquals(VideoCodec.H264, info.codec)
        assertEquals(TransferCharacteristics.BT709, info.transfer)
        assertEquals(ColorPrimaries.BT709, info.primaries)
        assertEquals(DolbyVisionProfile.UNKNOWN, info.dvProfile)
        assertNull(info.bitDepth)
        assertEquals(VideoFormatKind.SDR_BT709, VideoFormatClassifier.classify(info).kind)
    }

    @Test
    fun `MP4 HEVC HDR10 解析 hvcC 与 colr`() {
        val info = parseMp4(mp4File("hvc1", hvcC(10) + colr(9, 16, 9)))
        assertEquals(VideoCodec.HEVC, info.codec)
        assertEquals(10, info.bitDepth)
        assertEquals("yuv420p10le", info.pixelFormat)
        assertEquals(ColorPrimaries.BT2020, info.primaries)
        assertEquals(TransferCharacteristics.PQ, info.transfer)
        assertEquals(MatrixCoefficients.BT2020_NCL, info.matrix)
        val classification = VideoFormatClassifier.classify(info)
        assertEquals(VideoFormatKind.HDR10, classification.kind)
    }

    @Test
    fun `MP4 HLG 与 HDR10+ 分类`() {
        val hlg = parseMp4(mp4File("hvc1", hvcC() + colr(9, 18, 9)))
        assertEquals(VideoFormatKind.HLG, VideoFormatClassifier.classify(hlg).kind)

        val hdr10Plus = parseMp4(mp4File("hvc1", hvcC() + colr(9, 16, 9) + box("SmDm", ByteArray(4))))
        assertEquals(Presence.PRESENT, hdr10Plus.hdr10Plus)
        assertEquals(VideoFormatKind.HDR10_PLUS, VideoFormatClassifier.classify(hdr10Plus).kind)
    }

    @Test
    fun `MP4 AV1 位深解析`() {
        val info = parseMp4(mp4File("av01", av1C(10) + colr(9, 16, 9)))
        assertEquals(VideoCodec.AV1, info.codec)
        assertEquals(10, info.bitDepth)
        assertEquals(VideoFormatKind.HDR10, VideoFormatClassifier.classify(info).kind)
    }

    @Test
    fun `MP4 Dolby Vision P5 P7 P8_1 P8_4 解析`() {
        val p5 = parseMp4(mp4File("dvhe", hvcC() + box("dvcC", dvConfig(5, 0))))
        assertEquals(DolbyVisionProfile.P5, p5.dvProfile)
        assertEquals(DolbyVisionCompatBase.NONE, p5.dvCompatBase)
        assertEquals(Presence.PRESENT, p5.rpu)
        assertEquals(Presence.ABSENT, p5.enhancementLayer)
        assertEquals(VideoFormatKind.DV_P5, VideoFormatClassifier.classify(p5).kind)

        val p7 = parseMp4(mp4File("dvhe", hvcC() + colr(9, 16, 9) + box("dvcC", dvConfig(7, 1, el = true))))
        assertEquals(DolbyVisionProfile.P7, p7.dvProfile)
        assertEquals(DolbyVisionCompatBase.HDR10, p7.dvCompatBase)
        assertEquals(Presence.PRESENT, p7.enhancementLayer)
        assertEquals(VideoFormatKind.DV_P7, VideoFormatClassifier.classify(p7).kind)

        val p81 = parseMp4(mp4File("dvhe", hvcC() + colr(9, 16, 9) + box("dvcC", dvConfig(8, 1))))
        assertEquals(DolbyVisionProfile.P8_1, p81.dvProfile)
        assertEquals(DolbyVisionCompatBase.HDR10, p81.dvCompatBase)
        assertEquals(VideoFormatKind.DV_P8_1, VideoFormatClassifier.classify(p81).kind)

        val p84 = parseMp4(mp4File("dvhe", hvcC() + colr(9, 18, 9) + box("dvvC", dvConfig(8, 4))))
        assertEquals(DolbyVisionProfile.P8_4, p84.dvProfile)
        assertEquals(DolbyVisionCompatBase.HLG, p84.dvCompatBase)
        assertEquals(VideoFormatKind.DV_P8_4, VideoFormatClassifier.classify(p84).kind)
    }

    @Test
    fun `MP4 字段缺失保持未知并拒绝按 DV 判定`() {
        val info = parseMp4(mp4File("hvc1", hvcC(10))).copy(probeHints = listOf("DV", "HEVC_MAIN10"))
        assertEquals(TransferCharacteristics.UNKNOWN, info.transfer)
        assertEquals(ColorPrimaries.UNKNOWN, info.primaries)
        assertEquals(DolbyVisionProfile.UNKNOWN, info.dvProfile)
        assertEquals(VideoFormatKind.UNKNOWN, VideoFormatClassifier.classify(info).kind)
        assertEquals(10, info.bitDepth)
    }

    @Test
    fun `MP4 元数据冲突时分类为 CONFLICT`() {
        // P8.1 兼容基础层为 HDR10，但 colr 声明为 BT.709 传递函数
        val conflict = parseMp4(mp4File("dvhe", hvcC() + colr(1, 1, 1) + box("dvcC", dvConfig(8, 1))))
        val classification = VideoFormatClassifier.classify(conflict)
        assertEquals(VideoFormatKind.CONFLICT, classification.kind)
        assertTrue(classification.conflicts.any { it.contains("P8.1") })
    }

    @Test
    fun `MP4 moov 位于文件末尾且体积超大时流式探测仍识别 DV P5`() {
        val bytes = mp4FileWithTrailingMoov("hev1", hvcC(10) + box("dvcC", dvConfig(5, 0)))
        // 夹具 moov 必须超过旧实现的 2MB 上限，确保回归覆盖真实失败条件
        assertTrue(bytes.size > 2 * 1024 * 1024)
        val info = parseMp4(bytes)
        assertEquals(ContainerFormat.MP4, info.container)
        assertEquals(ProbeStatus.OK, info.status)
        assertEquals(VideoCodec.HEVC, info.codec)
        assertEquals(10, info.bitDepth)
        assertEquals(DolbyVisionProfile.P5, info.dvProfile)
        assertEquals(DolbyVisionCompatBase.NONE, info.dvCompatBase)
        assertEquals(Presence.PRESENT, info.rpu)
        assertEquals(VideoFormatKind.DV_P5, VideoFormatClassifier.classify(info).kind)
    }

    @Test
    fun `MP4 末尾大 moov 探测读取量远小于预算`() = runBlocking {
        val bytes = mp4FileWithTrailingMoov("hev1", hvcC(10) + box("dvcC", dvConfig(5, 0)))
        val backing = ByteArrayRangeSource(bytes)
        var requested = 0L
        var calls = 0
        val counting = object : ByteRangeSource {
            override val totalLength: Long = bytes.size.toLong()
            override val lastModified: String? = null
            override fun read(offset: Long, length: Int): ByteArray {
                calls++
                requested += length
                return backing.read(offset, length)
            }
        }
        val prober = MediaFormatProber(
            sourceFactory = { counting },
            config = ProbeConfig(maxTotalBytes = 1024 * 1024, timeoutMs = 1000),
        )
        val outcome = prober.probe("http://127.0.0.1/646.mp4", listOf("DV"))
        assertFalse(outcome.failed)
        assertEquals(VideoFormatKind.DV_P5, VideoFormatClassifier.classify(outcome.info).kind)
        // 只按 box 头跳读并读取 stsd，远小于 moov 体积与 1MB 字节预算
        assertTrue("实际请求字节=$requested，调用=$calls", requested < 64 * 1024)
    }

    @Test
    fun `文件名线索提取但绝不写入格式字段`() {
        val hints = ProbeHintExtractor.extract("Movie.2024.DV.HEVC.Main10.HDR10+.mkv", null)
        assertTrue(hints.contains("DV"))
        assertTrue(hints.contains("HEVC_MAIN10"))
        assertTrue(hints.contains("HDR10_PLUS"))
        val sdrInfo = VideoFormatInfo(
            codec = VideoCodec.H264,
            transfer = TransferCharacteristics.BT709,
            primaries = ColorPrimaries.BT709,
            probeHints = hints,
        )
        assertEquals(VideoFormatKind.SDR_BT709, VideoFormatClassifier.classify(sdrInfo).kind)
        assertEquals(DolbyVisionProfile.UNKNOWN, sdrInfo.dvProfile)
    }

    // ---------- MKV 解析与分类 ----------

    @Test
    fun `MKV HDR10 解析 Colour 与 CodecPrivate`() {
        val bytes = mkvFile(
            codecPrivate = hvcCBytes(10),
            colourChildren = mkvColour(9, 16, 9),
        )
        val info = MkvProbeParser.parseBytes(bytes)
        assertEquals(ContainerFormat.MKV, info.container)
        assertEquals(VideoCodec.HEVC, info.codec)
        assertEquals(10, info.bitDepth)
        assertEquals(TransferCharacteristics.PQ, info.transfer)
        assertEquals(ColorPrimaries.BT2020, info.primaries)
        assertEquals(ColorRange.LIMITED, info.range)
        assertEquals(VideoFormatKind.HDR10, VideoFormatClassifier.classify(info).kind)
    }

    @Test
    fun `MKV HLG 与 SDR 分类`() {
        val hlg = MkvProbeParser.parseBytes(mkvFile(codecPrivate = hvcCBytes(), colourChildren = mkvColour(9, 18, 9)))
        assertEquals(VideoFormatKind.HLG, VideoFormatClassifier.classify(hlg).kind)

        val sdr = MkvProbeParser.parseBytes(
            mkvFile(codecId = "V_MPEG4/ISO/AVC", colourChildren = mkvColour(1, 1, 1, range = 2)),
        )
        assertEquals(VideoCodec.H264, sdr.codec)
        assertEquals(ColorRange.FULL, sdr.range)
        assertNull(sdr.bitDepth)
        assertEquals(VideoFormatKind.SDR_BT709, VideoFormatClassifier.classify(sdr).kind)
    }

    @Test
    fun `MKV Dolby Vision P5 P7 P8_4 解析`() {
        val p5 = MkvProbeParser.parseBytes(
            mkvFile(
                codecPrivate = hvcCBytes(),
                colourChildren = mkvColour(9, 16, 9),
                mappings = mkvDvMapping(dvConfig(5, 0), type = 0x64766343),
            ),
        )
        assertEquals(DolbyVisionProfile.P5, p5.dvProfile)
        assertEquals(DolbyVisionCompatBase.NONE, p5.dvCompatBase)
        assertEquals(Presence.PRESENT, p5.rpu)
        assertEquals(VideoFormatKind.DV_P5, VideoFormatClassifier.classify(p5).kind)

        val p7 = MkvProbeParser.parseBytes(
            mkvFile(
                codecPrivate = hvcCBytes(),
                colourChildren = mkvColour(9, 16, 9),
                mappings = mkvDvMapping(dvConfig(7, 1, el = true), type = 0x64767643),
            ),
        )
        assertEquals(DolbyVisionProfile.P7, p7.dvProfile)
        assertEquals(Presence.PRESENT, p7.enhancementLayer)
        assertEquals(VideoFormatKind.DV_P7, VideoFormatClassifier.classify(p7).kind)

        val p84 = MkvProbeParser.parseBytes(
            mkvFile(
                codecPrivate = hvcCBytes(),
                colourChildren = mkvColour(9, 18, 9),
                mappings = mkvDvMapping(dvConfig(8, 4)),
            ),
        )
        assertEquals(DolbyVisionProfile.P8_4, p84.dvProfile)
        assertEquals(DolbyVisionCompatBase.HLG, p84.dvCompatBase)
        assertEquals(VideoFormatKind.DV_P8_4, VideoFormatClassifier.classify(p84).kind)
    }

    @Test
    fun `MKV TrackEntry 直下的 BlockAdditionMapping 识别 DV P5`() {
        // 真实 mkvmerge 输出把 BlockAdditionMapping 写在 TrackEntry 直下，而非 Video 内
        val mapping = mkvDvMapping(dvConfig(5, 0), type = 0x64766343)
        val info = MkvProbeParser.parseBytes(
            mkvFile(
                codecPrivate = hvcCBytes(),
                colourChildren = mkvColour(9, 16, 9),
                entryExtras = mapping,
            ),
        )
        assertEquals(DolbyVisionProfile.P5, info.dvProfile)
        assertEquals(DolbyVisionCompatBase.NONE, info.dvCompatBase)
        assertEquals(Presence.PRESENT, info.rpu)
        assertEquals(VideoFormatKind.DV_P5, VideoFormatClassifier.classify(info).kind)
    }

    @Test
    fun `MKV HDR10+ BlockAdditionMapping 识别`() {
        val mapping = mkvElement(id(0x41, 0xE4), mkvElement(id(0x41, 0xE7), mkvUint(4)))
        val info = MkvProbeParser.parseBytes(
            mkvFile(codecPrivate = hvcCBytes(), colourChildren = mkvColour(9, 16, 9), mappings = mapping),
        )
        assertEquals(Presence.PRESENT, info.hdr10Plus)
        assertEquals(VideoFormatKind.HDR10_PLUS, VideoFormatClassifier.classify(info).kind)
    }

    @Test
    fun `MKV 缺少字段或预算内无法确定时返回未知`() {
        val missingColour = MkvProbeParser.parseBytes(mkvFile(codecPrivate = hvcCBytes()))
        assertEquals(TransferCharacteristics.UNKNOWN, missingColour.transfer)
        assertEquals(VideoFormatKind.UNKNOWN, VideoFormatClassifier.classify(missingColour).kind)

        val notMkv = MkvProbeParser.parseBytes(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8))
        assertEquals(ProbeStatus.UNKNOWN_FORMAT, notMkv.status)
        assertEquals(VideoFormatKind.UNKNOWN, VideoFormatClassifier.classify(notMkv).kind)

        // 超出预算截断：只有 EBML 头、没有 Tracks
        val truncated = mkvElement(id(0x1A, 0x45, 0xDF, 0xA3), ByteArray(0))
        val truncatedInfo = MkvProbeParser.parseBytes(truncated)
        assertEquals(ProbeStatus.UNKNOWN_FORMAT, truncatedInfo.status)
    }

    // ---------- 有界探测、超时与缓存 ----------

    @Test
    fun `探测成功附加线索且不改变格式字段，并支持缓存命中`() = runBlocking {
        val bytes = mp4File("hvc1", hvcC() + colr(9, 16, 9))
        val calls = AtomicInteger(0)
        val prober = MediaFormatProber(
            sourceFactory = {
                calls.incrementAndGet()
                ByteArrayRangeSource(bytes, lastModified = "2025-01-01")
            },
            config = ProbeConfig(timeoutMs = 1000),
        )
        val first = prober.probe("http://127.0.0.1/a.mp4", listOf("DV"))
        assertFalse(first.failed)
        assertFalse(first.fromCache)
        assertEquals(VideoFormatKind.HDR10, VideoFormatClassifier.classify(first.info).kind)
        assertEquals(listOf("DV"), first.info.probeHints)

        val second = prober.probe("http://127.0.0.1/a.mp4", listOf("DV"))
        assertTrue(second.fromCache)
        assertEquals(VideoFormatKind.HDR10, VideoFormatClassifier.classify(second.info).kind)
        assertEquals(1, calls.get())
    }

    @Test
    fun `探测失败不缓存且返回安全未知格式`() = runBlocking {
        val calls = AtomicInteger(0)
        val prober = MediaFormatProber(
            sourceFactory = {
                calls.incrementAndGet()
                throw IOException("模拟网络失败")
            },
            config = ProbeConfig(timeoutMs = 1000),
        )
        val first = prober.probe("http://127.0.0.1/fail.mp4", listOf("DV"))
        assertTrue(first.failed)
        assertEquals(ProbeStatus.FAILED, first.info.status)
        assertEquals(VideoFormatKind.UNKNOWN, VideoFormatClassifier.classify(first.info).kind)

        val second = prober.probe("http://127.0.0.1/fail.mp4", listOf("DV"))
        assertTrue(second.failed)
        assertFalse(second.fromCache)
        assertEquals(2, calls.get())
    }

    @Test
    fun `探测超时返回失败并标识未知格式`() = runBlocking {
        val slowSource = object : ByteRangeSource {
            override val totalLength: Long? = null
            override val lastModified: String? = null
            override fun read(offset: Long, length: Int): ByteArray {
                Thread.sleep(800)
                return ByteArray(0)
            }
        }
        val prober = MediaFormatProber(
            sourceFactory = { slowSource },
            config = ProbeConfig(timeoutMs = 120),
        )
        val outcome = prober.probe("http://127.0.0.1/slow.mp4")
        assertTrue(outcome.failed)
        assertTrue(outcome.error?.contains("超时") == true)
        assertEquals(VideoFormatKind.UNKNOWN, VideoFormatClassifier.classify(outcome.info).kind)
    }

    @Test
    fun `探测读取超出字节预算时失败而非无限下载`() = runBlocking {
        // 以 EBML 魔数开头，确保容器识别成功并继续读取 moov/Tracks 直到触发字节预算上限
        val big = mkvElement(id(0x1A, 0x45, 0xDF, 0xA3), ByteArray(4096) { 0x11 })
        val prober = MediaFormatProber(
            sourceFactory = { ByteArrayRangeSource(big) },
            config = ProbeConfig(maxTotalBytes = 64, timeoutMs = 1000),
        )
        val outcome = prober.probe("http://127.0.0.1/big.mkv")
        assertTrue(outcome.failed)
    }

    @Test
    fun `MKV 缺少 DV 配置时在预算内扫描到 RPU 信号不降级为普通格式`() {
        val rpuNal = byteArrayOf(0, 0, 1, 0x7C, 0x01, 0x10)
        val bytes = mkvFile(colourChildren = mkvColour(primaries = 9, transfer = 16, matrix = 9)) + rpuNal
        val info = MkvProbeParser.parseBytes(bytes)
        assertEquals(DolbyVisionProfile.UNKNOWN, info.dvProfile)
        assertEquals(Presence.PRESENT, info.rpu)
        val classification = VideoFormatClassifier.classify(info)
        assertEquals(VideoFormatKind.DV_OTHER, classification.kind)
        assertTrue(classification.notes.any { it.contains("RPU") })
    }

    @Test
    fun `MKV 中的 NAL 长度前缀不会被误判为 RPU`() {
        // 00 00 01 7C 可能是长度前缀（0x17C 字节）加普通 NAL 头，第二个字节并非 0x01
        val lengthPrefixedNal = byteArrayOf(0, 0, 1, 0x7C, 0x04, 0xFE.toByte(), 0x3E)
        val bytes = mkvFile(colourChildren = mkvColour(primaries = 9, transfer = 16, matrix = 9)) + lengthPrefixedNal
        val info = MkvProbeParser.parseBytes(bytes)
        assertEquals(Presence.UNKNOWN, info.rpu)
        assertEquals(VideoFormatKind.HDR10, VideoFormatClassifier.classify(info).kind)
    }

    @Test
    fun `预算内未扫描到 RPU 时 MKV 保持未知而不猜测`() {
        val info = MkvProbeParser.parseBytes(mkvFile(colourChildren = mkvColour(primaries = 9, transfer = 16, matrix = 9)))
        assertEquals(Presence.UNKNOWN, info.rpu)
        assertEquals(VideoFormatKind.HDR10, VideoFormatClassifier.classify(info).kind)
    }
}
