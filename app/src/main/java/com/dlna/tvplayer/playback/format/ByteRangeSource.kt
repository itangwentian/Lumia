package com.dlna.tvplayer.playback.format

/** 可限定范围读取的字节源，供容器元数据解析与单测夹具复用。 */
interface ByteRangeSource {
    val totalLength: Long?
    val lastModified: String?
    fun read(offset: Long, length: Int): ByteArray
    fun close() = Unit
}

/** 内存字节夹具/已缓存数据源。 */
class ByteArrayRangeSource(
    private val data: ByteArray,
    override val lastModified: String? = null,
) : ByteRangeSource {
    override val totalLength: Long = data.size.toLong()

    override fun read(offset: Long, length: Int): ByteArray {
        if (offset < 0 || offset >= data.size || length <= 0) return ByteArray(0)
        val start = offset.toInt()
        val end = minOf(data.size, start + length)
        return data.copyOfRange(start, end)
    }
}

internal fun ByteArray.u16(offset: Int): Int =
    ((this[offset].toInt() and 0xFF) shl 8) or (this[offset + 1].toInt() and 0xFF)

internal fun ByteArray.u32(offset: Int): Long =
    ((this[offset].toLong() and 0xFF) shl 24) or
        ((this[offset + 1].toLong() and 0xFF) shl 16) or
        ((this[offset + 2].toLong() and 0xFF) shl 8) or
        (this[offset + 3].toLong() and 0xFF)

internal fun ByteArray.u64(offset: Int): Long {
    var value = 0L
    for (index in 0 until 8) {
        value = (value shl 8) or (this[offset + index].toLong() and 0xFF)
    }
    return value
}

internal fun ByteArray.fourCc(offset: Int): String =
    String(this, offset, 4, Charsets.ISO_8859_1)

/** 编码映射与 DV 配置解析，MP4/MKV 共用。 */
object ColorMetadataMapping {

    fun primaries(code: Int): ColorPrimaries = when (code) {
        1 -> ColorPrimaries.BT709
        9 -> ColorPrimaries.BT2020
        11, 12 -> ColorPrimaries.DCI_P3
        else -> ColorPrimaries.UNKNOWN
    }

    fun transfer(code: Int): TransferCharacteristics = when (code) {
        1 -> TransferCharacteristics.BT709
        16 -> TransferCharacteristics.PQ
        18 -> TransferCharacteristics.HLG
        else -> TransferCharacteristics.UNKNOWN
    }

    fun matrix(code: Int): MatrixCoefficients = when (code) {
        1 -> MatrixCoefficients.BT709
        9 -> MatrixCoefficients.BT2020_NCL
        10 -> MatrixCoefficients.BT2020_CL
        else -> MatrixCoefficients.UNKNOWN
    }

    fun dolbyVisionProfile(profile: Int, compatId: Int): DolbyVisionProfile = when (profile) {
        5 -> DolbyVisionProfile.P5
        7 -> DolbyVisionProfile.P7
        8 -> when (compatId) {
            1, 6 -> DolbyVisionProfile.P8_1
            4 -> DolbyVisionProfile.P8_4
            else -> DolbyVisionProfile.P8_OTHER
        }
        else -> DolbyVisionProfile.OTHER
    }

    fun dolbyVisionCompatBase(compatId: Int): DolbyVisionCompatBase = when (compatId) {
        0 -> DolbyVisionCompatBase.NONE
        1, 6 -> DolbyVisionCompatBase.HDR10
        2 -> DolbyVisionCompatBase.SDR
        4 -> DolbyVisionCompatBase.HLG
        else -> DolbyVisionCompatBase.UNKNOWN
    }

    fun pixelFormat(bitDepth: Int?, chromaFormat: Int?): String? {
        val depth = bitDepth ?: return null
        val chroma = when (chromaFormat) {
            1 -> "420"
            2 -> "422"
            3 -> "444"
            else -> return null
        }
        return if (depth == 8) "yuv${chroma}p" else "yuv${chroma}p${depth}le"
    }
}

/** dvcC/dvvC 的 DOVIDecoderConfigurationRecord（24 字节）。 */
data class DolbyVisionConfig(
    val profile: Int,
    val level: Int,
    val rpuPresent: Boolean,
    val elPresent: Boolean,
    val blPresent: Boolean,
    val compatId: Int,
)

object DolbyVisionConfigParser {

    /** 返回 null 表示记录长度不足或非法。 */
    fun parse(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size): DolbyVisionConfig? {
        if (length < 6 || offset < 0 || offset + length > bytes.size) return null
        val b2 = bytes[offset + 2].toInt() and 0xFF
        val b3 = bytes[offset + 3].toInt() and 0xFF
        val b4 = bytes[offset + 4].toInt() and 0xFF
        val profile = b2 ushr 1
        val level = ((b2 and 0x01) shl 5) or (b3 ushr 3)
        val rpuPresent = ((b3 ushr 2) and 0x01) == 1
        val elPresent = ((b3 ushr 1) and 0x01) == 1
        val blPresent = (b3 and 0x01) == 1
        val compatId = b4 ushr 4
        return DolbyVisionConfig(profile, level, rpuPresent, elPresent, blPresent, compatId)
    }

    fun parse(bytes: ByteArray, offset: Int = 0): DolbyVisionConfig? = parse(bytes, offset, bytes.size - offset)
}

/** HEVC hvcC（HEVCDecoderConfigurationRecord）关键字段。 */
data class HevcConfigInfo(
    val profileIdc: Int,
    val levelIdc: Int,
    val chromaFormat: Int,
    val bitDepth: Int,
)

object HevcConfigParser {

    fun parse(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): HevcConfigInfo? {
        if (length < 19 || offset < 0 || offset + length > bytes.size) return null
        val profileIdc = bytes[offset + 1].toInt() and 0x1F
        val levelIdc = bytes[offset + 12].toInt() and 0xFF
        val chromaFormat = bytes[offset + 16].toInt() and 0x03
        val lumaMinus8 = bytes[offset + 17].toInt() and 0x07
        val chromaMinus8 = bytes[offset + 18].toInt() and 0x07
        return HevcConfigInfo(profileIdc, levelIdc, chromaFormat, maxOf(lumaMinus8, chromaMinus8) + 8)
    }
}

/** AV1 av1C（AV1CodecConfigurationRecord）关键字段。 */
data class Av1ConfigInfo(
    val profile: Int,
    val bitDepth: Int,
    val chromaFormat: Int,
)

object Av1ConfigParser {

    fun parse(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): Av1ConfigInfo? {
        if (length < 4 || offset < 0 || offset + length > bytes.size) return null
        val b1 = bytes[offset + 1].toInt() and 0xFF
        val b2 = bytes[offset + 2].toInt() and 0xFF
        val profile = b1 ushr 5
        val highBitDepth = (b2 and 0x40) != 0
        val twelveBit = (b2 and 0x20) != 0
        val mono = (b2 and 0x10) != 0
        val subX = (b2 and 0x08) != 0
        val subY = (b2 and 0x04) != 0
        val bitDepth = when {
            !highBitDepth -> 8
            twelveBit -> 12
            else -> 10
        }
        val chromaFormat = when {
            mono -> 0
            subX && subY -> 1
            subX -> 2
            else -> 3
        }
        return Av1ConfigInfo(profile, bitDepth, chromaFormat)
    }
}
