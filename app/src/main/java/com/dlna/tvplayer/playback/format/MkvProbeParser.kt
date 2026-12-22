package com.dlna.tvplayer.playback.format

/**
 * MKV EBML 元数据解析：Segment → Tracks → TrackEntry（CodecID/CodecPrivate/Video/Colour、
 * BlockAdditionMapping 的 dvcC/dvvC 等）。字段不足时保持未知；未读取到的码流不做猜测。
 */
object MkvProbeParser {

    const val DEFAULT_BUDGET_BYTES = 512 * 1024

    private const val ID_EBML = 0x1A45DFA3L
    private const val ID_SEGMENT = 0x18538067L
    private const val ID_TRACKS = 0x1654AE6BL
    private const val ID_TRACK_ENTRY = 0xAEL
    private const val ID_TRACK_TYPE = 0x83L
    private const val ID_CODEC_ID = 0x86L
    private const val ID_CODEC_PRIVATE = 0x63A2L
    private const val ID_VIDEO = 0xE0L
    private const val ID_COLOUR = 0x55B0L
    private const val ID_MATRIX = 0x55B1L
    private const val ID_BITS_PER_CHANNEL = 0x55B2L
    private const val ID_RANGE = 0x55B9L
    private const val ID_TRANSFER = 0x55BAL
    private const val ID_PRIMARIES = 0x55BBL
    private const val ID_BLOCK_ADDITION_MAPPING = 0x41E4L
    private const val ID_BLOCK_ADD_ID_NAME = 0x41A4L
    private const val ID_BLOCK_ADD_ID_TYPE = 0x41E7L
    private const val ID_BLOCK_ADD_ID_EXTRA = 0x41EDL

    private const val DVCC_FOURCC = 0x64766343L
    private const val DVVC_FOURCC = 0x64767643L
    private const val ITUT_T35_TYPE = 4L

    private class VideoTrackState {
        var codec: VideoCodec = VideoCodec.UNKNOWN
        var bitDepth: Int? = null
        var chromaFormat: Int? = null
        var primaries: ColorPrimaries = ColorPrimaries.UNKNOWN
        var matrix: MatrixCoefficients = MatrixCoefficients.UNKNOWN
        var transfer: TransferCharacteristics = TransferCharacteristics.UNKNOWN
        var range: ColorRange = ColorRange.UNKNOWN
        var dvConfig: DolbyVisionConfig? = null
        var hdr10Plus: Presence = Presence.UNKNOWN
        val conflicts = mutableListOf<String>()
    }

    private data class Element(val id: Long, val dataStart: Int, val dataEnd: Int)

    fun parse(source: ByteRangeSource): VideoFormatInfo {
        val head = source.read(0, DEFAULT_BUDGET_BYTES)
        return parseBytes(head, source.totalLength)
    }

    fun parseBytes(bytes: ByteArray, totalLength: Long? = bytes.size.toLong()): VideoFormatInfo {
        if (bytes.size < 4 || bytes.u32(0) != ID_EBML) {
            return VideoFormatInfo(
                container = ContainerFormat.MKV,
                status = ProbeStatus.UNKNOWN_FORMAT,
                sources = setOf(ProbeSource.MKV_EBML),
                error = "缺少 EBML 头",
            )
        }
        val tracks = mutableListOf<VideoTrackState>()
        var foundTracks = false
        forEachElement(bytes, 0, bytes.size) { top ->
            if (top.id != ID_SEGMENT) return@forEachElement
            forEachElement(bytes, top.dataStart, top.dataEnd) { child ->
                if (child.id == ID_TRACKS) {
                    foundTracks = true
                    forEachElement(bytes, child.dataStart, child.dataEnd) { entry ->
                        if (entry.id == ID_TRACK_ENTRY) {
                            parseTrackEntry(bytes, entry.dataStart, entry.dataEnd)?.let { tracks += it }
                        }
                    }
                }
            }
        }
        if (!foundTracks || tracks.isEmpty()) {
            return VideoFormatInfo(
                container = ContainerFormat.MKV,
                status = ProbeStatus.UNKNOWN_FORMAT,
                sources = setOf(ProbeSource.MKV_EBML),
                error = if (!foundTracks) "未在探测预算内找到 Tracks" else "未找到视频轨",
            )
        }
        val info = mergeTracks(tracks)
        // 字段不足时在已读取的预算字节内做有界码流扫描，寻找 RPU/增强层 NAL 信号；
        // 未扫描到不代表不存在，保持未知，绝不由缺失字段猜测格式。
        if (info.dvProfile == DolbyVisionProfile.UNKNOWN && info.codec == VideoCodec.HEVC) {
            val scanEnd = minOf(bytes.size, DEFAULT_BUDGET_BYTES)
            val (rpuFound, elFound) = scanHevcNalSignals(bytes, 0, scanEnd)
            if (rpuFound || elFound) {
                return info.copy(
                    rpu = if (rpuFound) Presence.PRESENT else info.rpu,
                    enhancementLayer = if (elFound) Presence.PRESENT else info.enhancementLayer,
                )
            }
        }
        return info
    }

    /**
     * 在 [start, end) 范围内扫描 HEVC 起始码 + NAL 头：类型 62（RPU）与类型 63（增强层）。
     * 扫描受调用方传入的预算范围限制，不额外读取网络。
     */
    internal fun scanHevcNalSignals(bytes: ByteArray, start: Int, end: Int): Pair<Boolean, Boolean> {
        var rpu = false
        var el = false
        var i = start
        val last = minOf(end, bytes.size) - 5
        while (i <= last) {
            if (bytes[i] == 0.toByte() && bytes[i + 1] == 0.toByte() && bytes[i + 2] == 1.toByte()) {
                val first = bytes[i + 3].toInt() and 0xFF
                val second = bytes[i + 4].toInt() and 0xFF
                // 基础层 NAL 头的 layer_id 为 0 且 temporal_id_plus1 为 1（第二字节固定 0x01）；
                // MKV 中常见的 NAL 长度前缀（如 00 00 01 7C 04）会被误当作起始码，需严格校验。
                if (second == 0x01) {
                    if (first == 0x7C) rpu = true
                    if (first == 0x7E || first == 0x7F) el = true
                }
                i += 3
            } else {
                i++
            }
        }
        return rpu to el
    }

    private fun mergeTracks(tracks: List<VideoTrackState>): VideoFormatInfo {
        val primary = tracks.firstOrNull { it.dvConfig != null } ?: tracks.first()
        val conflicts = tracks.flatMap { it.conflicts }.toMutableList()
        val dvConfigs = tracks.mapNotNull { it.dvConfig }
        val distinct = dvConfigs.map { it.profile to it.compatId }.distinct()
        if (distinct.size > 1) conflicts += "多个视频轨的 Dolby Vision 配置不一致: $distinct"
        val dvConfig = primary.dvConfig
        val dvProfile = dvConfig?.let { ColorMetadataMapping.dolbyVisionProfile(it.profile, it.compatId) }
            ?: DolbyVisionProfile.UNKNOWN
        val dvCompatBase = dvConfig?.let { ColorMetadataMapping.dolbyVisionCompatBase(it.compatId) }
            ?: DolbyVisionCompatBase.UNKNOWN
        val rpu = when {
            dvConfig == null -> Presence.UNKNOWN
            dvConfig.rpuPresent -> Presence.PRESENT
            else -> Presence.ABSENT
        }
        val enhancementLayer = when {
            dvConfig == null -> Presence.UNKNOWN
            dvConfig.elPresent || tracks.size > 1 -> Presence.PRESENT
            else -> Presence.ABSENT
        }
        val hdr10Plus = if (tracks.any { it.hdr10Plus == Presence.PRESENT }) {
            Presence.PRESENT
        } else {
            Presence.UNKNOWN
        }
        return VideoFormatInfo(
            container = ContainerFormat.MKV,
            codec = primary.codec,
            bitDepth = primary.bitDepth,
            pixelFormat = ColorMetadataMapping.pixelFormat(primary.bitDepth, primary.chromaFormat),
            primaries = primary.primaries,
            matrix = primary.matrix,
            transfer = primary.transfer,
            range = primary.range,
            dvProfile = dvProfile,
            dvCompatBase = dvCompatBase,
            rpu = rpu,
            enhancementLayer = enhancementLayer,
            hdr10Plus = hdr10Plus,
            hdr10CompatibleBase = when {
                dvConfig == null -> null
                dvCompatBase == DolbyVisionCompatBase.HDR10 -> true
                dvCompatBase == DolbyVisionCompatBase.UNKNOWN -> null
                else -> false
            },
            conflicts = conflicts.distinct(),
            sources = setOf(ProbeSource.MKV_EBML),
        )
    }

    private fun parseTrackEntry(bytes: ByteArray, start: Int, end: Int): VideoTrackState? {
        var trackType = 0L
        var codecId = ""
        var codecPrivate: ByteArray? = null
        val state = VideoTrackState()
        var pendingMappings = mutableListOf<Element>()
        forEachElement(bytes, start, end) { element ->
            when (element.id) {
                ID_TRACK_TYPE -> trackType = readUint(bytes, element.dataStart, element.dataEnd)
                ID_CODEC_ID -> codecId = String(
                    bytes, element.dataStart, element.dataEnd - element.dataStart, Charsets.US_ASCII,
                ).trimEnd('\u0000')
                ID_CODEC_PRIVATE -> codecPrivate = bytes.copyOfRange(element.dataStart, element.dataEnd)
                // Matroska 规范中 BlockAdditionMapping 是 TrackEntry 的直接子元素（mkvmerge 实际写在此处）
                ID_BLOCK_ADDITION_MAPPING -> pendingMappings += element
                ID_VIDEO -> parseVideo(bytes, element.dataStart, element.dataEnd, state, pendingMappings)
            }
        }
        if (trackType != 1L) return null
        state.codec = codecFromCodecId(codecId)
        val private = codecPrivate
        if (private != null && state.codec == VideoCodec.HEVC) {
            // CodecPrivate for HEVC in MKV 为 hvcC 记录
            HevcConfigParser.parse(private, 0, private.size)?.let { hvc ->
                state.bitDepth = hvc.bitDepth
                state.chromaFormat = hvc.chromaFormat
            }
        } else if (private != null && state.codec == VideoCodec.AV1) {
            Av1ConfigParser.parse(private, 0, private.size)?.let { av1 ->
                state.bitDepth = av1.bitDepth
                state.chromaFormat = av1.chromaFormat
            }
        }
        for (mapping in pendingMappings) {
            parseBlockAdditionMapping(bytes, mapping.dataStart, mapping.dataEnd, state)
        }
        return state
    }

    private fun parseVideo(
        bytes: ByteArray,
        start: Int,
        end: Int,
        state: VideoTrackState,
        pendingMappings: MutableList<Element>,
    ) {
        forEachElement(bytes, start, end) { element ->
            when (element.id) {
                ID_COLOUR -> parseColour(bytes, element.dataStart, element.dataEnd, state)
                ID_BLOCK_ADDITION_MAPPING -> pendingMappings += element
            }
        }
    }

    private fun parseColour(bytes: ByteArray, start: Int, end: Int, state: VideoTrackState) {
        forEachElement(bytes, start, end) { element ->
            when (element.id) {
                ID_PRIMARIES -> state.primaries = ColorMetadataMapping.primaries(
                    readUint(bytes, element.dataStart, element.dataEnd).toInt(),
                )
                ID_TRANSFER -> state.transfer = ColorMetadataMapping.transfer(
                    readUint(bytes, element.dataStart, element.dataEnd).toInt(),
                )
                ID_MATRIX -> state.matrix = ColorMetadataMapping.matrix(
                    readUint(bytes, element.dataStart, element.dataEnd).toInt(),
                )
                ID_RANGE -> state.range = when (readUint(bytes, element.dataStart, element.dataEnd).toInt()) {
                    1 -> ColorRange.LIMITED
                    2 -> ColorRange.FULL
                    else -> ColorRange.UNKNOWN
                }
                ID_BITS_PER_CHANNEL -> {
                    val bits = readUint(bytes, element.dataStart, element.dataEnd).toInt()
                    if (bits in 8..16) state.bitDepth = bits
                }
            }
        }
    }

    private fun parseBlockAdditionMapping(
        bytes: ByteArray,
        start: Int,
        end: Int,
        state: VideoTrackState,
    ) {
        var name: String? = null
        var type: Long? = null
        var extra: ByteArray? = null
        forEachElement(bytes, start, end) { element ->
            when (element.id) {
                ID_BLOCK_ADD_ID_NAME -> name = String(
                    bytes, element.dataStart, element.dataEnd - element.dataStart, Charsets.US_ASCII,
                ).trimEnd('\u0000')
                ID_BLOCK_ADD_ID_TYPE -> type = readUint(bytes, element.dataStart, element.dataEnd)
                ID_BLOCK_ADD_ID_EXTRA -> extra = bytes.copyOfRange(element.dataStart, element.dataEnd)
            }
        }
        val isDv = type == DVCC_FOURCC || type == DVVC_FOURCC ||
            name?.equals("dvcC", ignoreCase = true) == true || name?.equals("dvvC", ignoreCase = true) == true
        if (isDv) {
            val data = extra
            val config = data?.let { DolbyVisionConfigParser.parse(it) }
            if (config == null) {
                state.conflicts += "BlockAdditionMapping 中的 Dolby Vision 配置记录非法"
            } else {
                if (state.dvConfig != null && state.dvConfig != config) {
                    state.conflicts += "同一视频轨声明了多个不一致的 Dolby Vision 配置"
                }
                state.dvConfig = config
            }
        } else if (type == ITUT_T35_TYPE || name?.contains("HDR10+", ignoreCase = true) == true) {
            state.hdr10Plus = Presence.PRESENT
        }
    }

    private fun codecFromCodecId(codecId: String): VideoCodec = when (codecId.uppercase()) {
        "V_MPEGH/ISO/HEVC" -> VideoCodec.HEVC
        "V_MPEG4/ISO/AVC" -> VideoCodec.H264
        "V_AV1" -> VideoCodec.AV1
        "V_VP9" -> VideoCodec.VP9
        "V_MPEG2" -> VideoCodec.MPEG2
        else -> VideoCodec.UNKNOWN
    }

    private fun readUint(bytes: ByteArray, start: Int, end: Int): Long {
        var value = 0L
        for (index in start until minOf(end, start + 8)) {
            value = (value shl 8) or (bytes[index].toLong() and 0xFF)
        }
        return value
    }

    private fun forEachElement(
        bytes: ByteArray,
        start: Int,
        end: Int,
        action: (Element) -> Unit,
    ) {
        var pos = start
        var guard = 0
        while (pos < end && guard++ < 8192) {
            val id = readElementId(bytes, pos, end) ?: return
            val size = readElementSize(bytes, id.next, end) ?: return
            val dataStart = size.next
            val dataEnd = if (size.value < 0) end else {
                val candidate = dataStart.toLong() + size.value
                if (candidate > end || candidate < dataStart) end else candidate.toInt()
            }
            if (dataStart > end) return
            action(Element(id.value, dataStart, dataEnd))
            if (dataEnd <= pos) return
            pos = dataEnd
        }
    }

    private data class Vint(val value: Long, val next: Int)

    private fun readElementId(bytes: ByteArray, pos: Int, end: Int): Vint? {
        if (pos >= end) return null
        val first = bytes[pos].toInt() and 0xFF
        if (first == 0) return null
        val length = when {
            first and 0x80 != 0 -> 1
            first and 0x40 != 0 -> 2
            first and 0x20 != 0 -> 3
            first and 0x10 != 0 -> 4
            else -> return null
        }
        if (pos + length > end) return null
        var value = 0L
        for (i in 0 until length) value = (value shl 8) or (bytes[pos + i].toLong() and 0xFF)
        return Vint(value, pos + length)
    }

    /** 返回 value = -1 表示未知大小（全部数据位为 1）。 */
    private fun readElementSize(bytes: ByteArray, pos: Int, end: Int): Vint? {
        if (pos >= end) return null
        val first = bytes[pos].toInt() and 0xFF
        if (first == 0) return null
        var length = 1
        var mask = 0x80
        while (length <= 8 && (first and mask) == 0) {
            length++
            mask = mask shr 1
        }
        if (length > 8 || pos + length > end) return null
        var value = (first and (0x7F shr (length - 1))).toLong()
        var allOnes = value == ((0x7F shr (length - 1)).toLong())
        for (i in 1 until length) {
            val b = bytes[pos + i].toInt() and 0xFF
            value = (value shl 8) or b.toLong()
            if (b != 0xFF) allOnes = false
        }
        return Vint(if (allOnes) -1 else value, pos + length)
    }
}
