package com.dlna.tvplayer.dlna

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import java.io.IOException

/** 一台可用的 DLNA 媒体服务器。 */
data class DlnaDevice(
    val udn: String,
    val friendlyName: String,
    val descriptionUrl: String,
    val controlUrl: String,
    val modelName: String? = null,
    val lastSeenAt: Long = 0L,
)

/**
 * 组合 SSDP 响应与设备描述：按 UDN 去重，仅保留能定位到 ContentDirectory 的设备。
 */
class DeviceDiscovery(
    private val ssdp: SsdpDiscovery,
    private val http: LanHttpClient = LanHttpClient(),
) {

    /**
     * 收到首个有效响应即推送设备，不等待整轮搜索结束。
     *
     * @param onRoundFinished 首轮结束回调，用于上层切换"扫描超时/未发现设备"状态。
     */
    fun discover(
        roundTimeoutMs: Long = SsdpDiscovery.DEFAULT_ROUND_TIMEOUT_MS,
        targets: List<String> = SsdpDiscovery.DEFAULT_TARGETS,
        onRoundFinished: (foundAny: Boolean) -> Unit = {},
    ): Flow<DlnaDevice> = flow {
        val processedLocations = mutableSetOf<String>()
        val emitted = mutableSetOf<String>()
        var foundAny = false
        ssdp.discover(targets, roundTimeoutMs).collect { response ->
            if (!processedLocations.add(response.location)) return@collect
            val device = withContext(Dispatchers.IO) {
                runCatching { loadDevice(response.location, response.udn) }.getOrNull()
            } ?: return@collect
            if (emitted.add(device.udn)) {
                foundAny = true
                emit(device)
            }
        }
        onRoundFinished(foundAny)
    }

    /** 手动添加：解析用户输入的完整描述地址。 */
    suspend fun fromDescriptionUrl(descriptionUrl: String): DlnaDevice = withContext(Dispatchers.IO) {
        loadDevice(descriptionUrl, null)
    }

    private fun loadDevice(location: String, hintedUdn: String?): DlnaDevice {
        val xml = http.get(location)
        val description = DeviceDescriptionParser.parse(xml, location)
        if (!description.isMediaServer()) {
            throw IOException("描述文档未提供 ContentDirectory 服务")
        }
        val controlUrl = description.contentDirectory()?.controlUrl
            ?: throw IOException("描述文档缺少 ContentDirectory 的 controlURL")
        val udn = description.udn ?: hintedUdn ?: location
        return DlnaDevice(
            udn = udn,
            friendlyName = description.friendlyName?.takeIf { it.isNotBlank() } ?: location,
            descriptionUrl = location,
            controlUrl = controlUrl,
            modelName = description.modelName,
        )
    }
}
