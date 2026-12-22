package com.dlna.tvplayer.playback.format

class ProbeParseException(message: String) : Exception(message)

/**
 * MP4/MOV 封装元数据解析：按 box 结构流式定位 moov 与视频轨的 stsd 采样条目，
 * 读取 hvcC/av1C/colr/dvcC/dvvC 等字段。未读取到的字段保持未知。
 *
 * 真实片源常把 moov 放在文件末尾且体积很大（含超大采样表），
 * 因此这里按 box 头跳读，只读取需要的少量字节，绝不整块下载 moov。
 */
object Mp4ProbeParser {

    private const val MAX_TOP_LEVEL_BOXES = 512
    private const val MAX_CHILD_BOXES = 512
    private const val MAX_STSD_BYTES = 256 * 1024
    private const val HEADER_WINDOW_BYTES = 512

    private data class BoxHeader(val type: String, val start: Long, val bodyStart: Long, val end: Long) {
        val bodyLength: Long get() = end - bodyStart
    }

    private class VideoTrackState {
        var codec: VideoCodec = VideoCodec.UNKNOWN
        var bitDepth: Int? = null
        var chromaFormat: Int? = null
        var primaries: ColorPrimaries = ColorPrimaries.UNKNOWN
        var matrix: MatrixCoefficients = MatrixCoefficients.UNKNOWN
        var transfer: TransferCharacteristics = TransferCharacteristics.UNKNOWN
        var range: ColorRange = ColorRange.UNKNOWN
        var dvConfig: DolbyVisionConfig? = null
        var dvConfigType: String? = null
        var hdr10Plus: Presence = Presence.UNKNOWN
        val conflicts = mutableListOf<String>()
    }

    /**
     * 带小窗口预读的范围读取器：把相邻小 box 的多次头部读取合并为少量 Range 请求，
     * 大 box 仍按需直接读取，不会被窗口额外消耗预算。
     */
    private class WindowReader(private val source: ByteRangeSource) {
        private var windowStart = 0L
        private var window = ByteArray(0)

        fun read(offset: Long, length: Int): ByteArray {
            if (offset < 0 || length <= 0) return ByteArray(0)
            val start = offset - windowStart
            if (start >= 0 && start + length <= window.size) {
                return window.copyOfRange(start.toInt(), (start + length).toInt())
            }
            if (length >= HEADER_WINDOW_BYTES) {
                return source.read(offset, length)
            }
            val data = source.read(offset, HEADER_WINDOW_BYTES)
            if (data.size < length) return data
            windowStart = offset
            window = data
            return data.copyOfRange(0, length)
        }
    }

    fun parse(source: ByteRangeSource): VideoFormatInfo {
        val reader = WindowReader(source)
        val limit = source.totalLength ?: Long.MAX_VALUE
        var offset = 0L
        var container = ContainerFormat.UNKNOWN
        var moovTracks: List<VideoTrackState>? = null
        var boxes = 0
        while (boxes++ < MAX_TOP_LEVEL_BOXES) {
            val header = readBoxHeader(reader, offset, limit) ?: break
            if (header.type == "ftyp") container = ContainerFormat.MP4
            if (header.type == "moov") {
                container = ContainerFormat.MP4
                moovTracks = parseMoov(reader, header.bodyStart, header.end)
                break
            }
            if (header.end <= offset) break
            offset = header.end
        }
        val tracks = moovTracks
            ?: return VideoFormatInfo(
                container = if (container == ContainerFormat.UNKNOWN) ContainerFormat.MP4 else container,
                status = ProbeStatus.UNKNOWN_FORMAT,
                sources = setOf(ProbeSource.MP4_BOXES),
                error = "未找到 moov box",
            )
        if (tracks.isEmpty()) {
            return VideoFormatInfo(
                container = ContainerFormat.MP4,
                status = ProbeStatus.UNKNOWN_FORMAT,
                sources = setOf(ProbeSource.MP4_BOXES),
                error = "未找到视频轨",
            )
        }
        return mergeTracks(tracks)
    }

    private fun parseMoov(reader: WindowReader, start: Long, end: Long): List<VideoTrackState> {
        val tracks = mutableListOf<VideoTrackState>()
        var pos = start
        var guard = 0
        while (pos + 8 <= end && guard++ < MAX_CHILD_BOXES) {
            val header = readBoxHeader(reader, pos, end) ?: break
            if (header.type == "trak") {
                parseTrak(reader, header.bodyStart, header.end)?.let { tracks += it }
            }
            if (header.end <= pos) break
            pos = header.end
        }
        return tracks
    }

    private fun mergeTracks(tracks: List<VideoTrackState>): VideoFormatInfo {
        val primary = tracks.firstOrNull { it.dvConfig != null } ?: tracks.first()
        val conflicts = tracks.flatMap { it.conflicts }.toMutableList()
        val dvConfigs = tracks.mapNotNull { it.dvConfig }
        val distinctProfiles = dvConfigs.map { it.profile to it.compatId }.distinct()
        if (distinctProfiles.size > 1) {
            conflicts += "多个视频轨的 Dolby Vision 配置不一致: $distinctProfiles"
        }
        val dvConfig = primary.dvConfig
        val dvProfile = if (dvConfig != null) {
            ColorMetadataMapping.dolbyVisionProfile(dvConfig.profile, dvConfig.compatId)
        } else {
            DolbyVisionProfile.UNKNOWN
        }
        val dvCompatBase = if (dvConfig != null) {
            ColorMetadataMapping.dolbyVisionCompatBase(dvConfig.compatId)
        } else {
            DolbyVisionCompatBase.UNKNOWN
        }
        val rpu = if (dvConfig != null) {
            if (dvConfig.rpuPresent) Presence.PRESENT else Presence.ABSENT
        } else {
            Presence.UNKNOWN
        }
        val enhancementLayer = if (dvConfig != null) {
            when {
                dvConfig.elPresent -> Presence.PRESENT
                tracks.size > 1 -> Presence.PRESENT
                else -> Presence.ABSENT
            }
        } else {
            Presence.UNKNOWN
        }
        val hdr10Plus = if (tracks.any { it.hdr10Plus == Presence.PRESENT }) {
            Presence.PRESENT
        } else {
            Presence.UNKNOWN
        }
        val hdr10CompatibleBase = when {
            dvConfig == null -> null
            dvCompatBase == DolbyVisionCompatBase.HDR10 -> true
            dvCompatBase == DolbyVisionCompatBase.UNKNOWN -> null
            else -> false
        }
        return VideoFormatInfo(
            container = ContainerFormat.MP4,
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
            hdr10CompatibleBase = hdr10CompatibleBase,
            conflicts = conflicts.distinct(),
            sources = setOf(ProbeSource.MP4_BOXES),
        )
    }

    private fun parseTrak(reader: WindowReader, start: Long, end: Long): VideoTrackState? {
        val mdia = findChildBox(reader, start, end, "mdia") ?: return null
        val hdlr = findChildBox(reader, mdia.bodyStart, mdia.end, "hdlr") ?: return null
        if (hdlr.bodyLength < 12) return null
        val handlerBytes = reader.read(hdlr.bodyStart + 8, 4)
        if (handlerBytes.size < 4 || handlerBytes.fourCc(0) != "vide") return null
        val minf = findChildBox(reader, mdia.bodyStart, mdia.end, "minf") ?: return null
        val stbl = findChildBox(reader, minf.bodyStart, minf.end, "stbl") ?: return null
        val stsd = findChildBox(reader, stbl.bodyStart, stbl.end, "stsd") ?: return null
        val stsdLength = stsd.bodyLength
        if (stsdLength <= 0 || stsdLength > MAX_STSD_BYTES) return null
        val stsdBytes = reader.read(stsd.bodyStart, stsdLength.toInt())
        if (stsdBytes.size.toLong() != stsdLength) return null
        return parseStsd(stsdBytes, 0, stsdBytes.size)
    }

    private fun parseStsd(bytes: ByteArray, start: Int, end: Int): VideoTrackState? {
        if (end - start < 8) return null
        val entryCount = bytes.u32(start + 4).toInt()
        val state = VideoTrackState()
        var pos = start + 8
        var parsed = 0
        while (parsed++ < entryCount && pos + 8 <= end) {
            val size = bytes.u32(pos)
            if (size < 8 || pos + size > end) break
            val fourcc = bytes.fourCc(pos + 4)
            val bodyStart = pos + 8
            val boxEnd = pos + size.toInt()
            applySampleEntry(bytes, fourcc, bodyStart, boxEnd, state)
            pos = boxEnd
        }
        return state
    }

    private fun applySampleEntry(
        bytes: ByteArray,
        fourcc: String,
        bodyStart: Int,
        boxEnd: Int,
        state: VideoTrackState,
    ) {
        state.codec = codecFromFourCc(fourcc)
        if (boxEnd - bodyStart < 78) return
        val childStart = bodyStart + 78
        forEachBox(bytes, childStart, boxEnd) { type, start, end ->
            when (type) {
                "hvcC" -> HevcConfigParser.parse(bytes, start, end - start)?.let { hvc ->
                    if (state.codec == VideoCodec.UNKNOWN) state.codec = VideoCodec.HEVC
                    state.bitDepth = hvc.bitDepth
                    state.chromaFormat = hvc.chromaFormat
                } ?: run {
                    state.conflicts += "hvcC 配置记录长度不足"
                }

                "av1C" -> Av1ConfigParser.parse(bytes, start, end - start)?.let { av1 ->
                    if (state.codec == VideoCodec.UNKNOWN) state.codec = VideoCodec.AV1
                    state.bitDepth = av1.bitDepth
                    state.chromaFormat = av1.chromaFormat
                } ?: run {
                    state.conflicts += "av1C 配置记录长度不足"
                }

                "colr" -> parseColr(bytes, start, end, state)
                "dvcC", "dvvC" -> {
                    val config = DolbyVisionConfigParser.parse(bytes, start, end - start)
                    if (config == null) {
                        state.conflicts += "$type 配置记录长度不足"
                    } else {
                        if (state.dvConfig != null && state.dvConfig != config) {
                            state.conflicts += "同一视频轨声明了多个不一致的 Dolby Vision 配置"
                        }
                        state.dvConfig = config
                        state.dvConfigType = type
                    }
                }

                "SmDm", "CoDi" -> state.hdr10Plus = Presence.PRESENT
            }
        }
    }

    private fun parseColr(bytes: ByteArray, start: Int, end: Int, state: VideoTrackState) {
        if (end - start < 10) return
        val colourType = bytes.fourCc(start)
        if (colourType != "nclx" && colourType != "nclc") return
        val primaries = bytes.u16(start + 4)
        val transfer = bytes.u16(start + 6)
        val matrix = bytes.u16(start + 8)
        if (state.primaries != ColorPrimaries.UNKNOWN && state.primaries != ColorMetadataMapping.primaries(primaries)) {
            state.conflicts += "多个 colr 原色声明不一致"
        }
        if (state.transfer != TransferCharacteristics.UNKNOWN && state.transfer != ColorMetadataMapping.transfer(transfer)) {
            state.conflicts += "多个 colr 传递函数声明不一致"
        }
        state.primaries = ColorMetadataMapping.primaries(primaries)
        state.transfer = ColorMetadataMapping.transfer(transfer)
        state.matrix = ColorMetadataMapping.matrix(matrix)
        if (colourType == "nclx" && end - start >= 11) {
            state.range = if ((bytes[start + 10].toInt() and 0x80) != 0) ColorRange.FULL else ColorRange.LIMITED
        }
    }

    private fun codecFromFourCc(fourcc: String): VideoCodec = when (fourcc) {
        "hvc1", "hev1", "dvhe", "dvh1" -> VideoCodec.HEVC
        "avc1", "avc3" -> VideoCodec.H264
        "av01" -> VideoCodec.AV1
        "vp09" -> VideoCodec.VP9
        "m2v1", "mp2v" -> VideoCodec.MPEG2
        else -> VideoCodec.UNKNOWN
    }

    /** 读取 box 头并按父容器范围校验；size32 为 0 时表示延伸到父容器末尾。 */
    private fun readBoxHeader(reader: WindowReader, offset: Long, limit: Long): BoxHeader? {
        val head = reader.read(offset, 8)
        if (head.size < 8) return null
        val size32 = head.u32(0)
        val type = head.fourCc(4)
        var headerSize = 8L
        val size = when (size32) {
            1L -> {
                val largeBytes = reader.read(offset + 8, 8)
                if (largeBytes.size < 8) return null
                headerSize = 16L
                largeBytes.u64(0)
            }
            0L -> {
                if (limit == Long.MAX_VALUE) return null
                limit - offset
            }
            else -> size32
        }
        if (size < headerSize) return null
        val end = offset + size
        if (end < offset || end > limit) return null
        return BoxHeader(type, offset, offset + headerSize, end)
    }

    private fun findChildBox(reader: WindowReader, start: Long, end: Long, target: String): BoxHeader? {
        var pos = start
        var guard = 0
        while (pos + 8 <= end && guard++ < MAX_CHILD_BOXES) {
            val header = readBoxHeader(reader, pos, end) ?: return null
            if (header.type == target) return header
            if (header.end <= pos) return null
            pos = header.end
        }
        return null
    }

    private fun forEachBox(
        bytes: ByteArray,
        start: Int,
        end: Int,
        onBox: (type: String, bodyStart: Int, bodyEnd: Int) -> Unit,
    ) {
        var pos = start
        var guard = 0
        while (pos + 8 <= end && guard++ < 4096) {
            val size32 = bytes.u32(pos)
            val type = bytes.fourCc(pos + 4)
            var headerSize = 8
            val size = when (size32) {
                1L -> {
                    if (pos + 16 > end) break
                    headerSize = 16
                    val large = bytes.u64(pos + 8)
                    if (large <= 0 || large > Int.MAX_VALUE) break
                    large.toInt()
                }
                0L -> end - pos
                else -> {
                    if (size32 > Int.MAX_VALUE) break
                    size32.toInt()
                }
            }
            if (size < headerSize || pos + size > end) break
            onBox(type, pos + headerSize, pos + size)
            pos += size
        }
    }
}
