package com.dlna.tvplayer.dlna

import com.dlna.tvplayer.data.DeviceStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 管理发现轮次的生命周期：网络切换时取消旧轮次，重新开始扫描；
 * 扫描超时且无设备时进入排查态（任务 2.2 / 2.5）。
 */
class DeviceRepository(
    private val discovery: DeviceDiscovery,
    private val deviceStore: DeviceStore,
    private val scope: CoroutineScope,
    private val roundTimeoutMs: Long = SsdpDiscovery.DEFAULT_ROUND_TIMEOUT_MS,
) {

    private val _devices = MutableStateFlow<List<DlnaDevice>>(deviceStore.all().map { it.toDevice() })
    val devices: StateFlow<List<DlnaDevice>> = _devices.asStateFlow()

    private val _state = MutableStateFlow<DiscoveryState>(DiscoveryState.IDLE)
    val state: StateFlow<DiscoveryState> = _state.asStateFlow()

    private var scanJob: Job? = null

    /** 启动一轮扫描；已有扫描正在执行时先取消。 */
    fun startScan() {
        scanJob?.cancel()
        _state.value = DiscoveryState.SEARCHING
        scanJob = scope.launch {
            var found = false
            discovery.discover(
                roundTimeoutMs = roundTimeoutMs,
                onRoundFinished = { any -> found = any },
            ).collect { device ->
                found = true
                upsert(device)
            }
            finishRound(found)
        }
    }

    fun stopScan() {
        scanJob?.cancel()
        scanJob = null
        if (_state.value == DiscoveryState.SEARCHING) {
            _state.value = DiscoveryState.IDLE
        }
    }

    /** 手动添加：校验输入后解析描述地址。 */
    suspend fun addManual(input: String): ManualResult {
        return when (val result = ManualDeviceAddress.validate(input)) {
            is ManualDeviceAddress.Result.Invalid -> ManualResult.Invalid(result.message)
            is ManualDeviceAddress.Result.Valid -> {
                _state.value = DiscoveryState.VALIDATING
                runCatching { discovery.fromDescriptionUrl(result.descriptionUrl) }
                    .fold(
                        onSuccess = { device ->
                            upsert(device)
                            _state.value = DiscoveryState.READY
                            ManualResult.Success(device)
                        },
                        onFailure = { error ->
                            _state.value = DiscoveryState.TROUBLESHOOT
                            ManualResult.Failed(error.message ?: "无法读取设备描述")
                        },
                    )
            }
        }
    }

    private fun upsert(device: DlnaDevice) {
        val now = System.currentTimeMillis()
        val id = deviceStore.upsert(device.copy(lastSeenAt = now), now)
        if (id < 0) return
        val current = _devices.value.toMutableList()
        val index = current.indexOfFirst { it.udn == device.udn }
        val stored = device.copy(lastSeenAt = now)
        if (index >= 0) current[index] = stored else current.add(stored)
        _devices.value = current
    }

    /**
     * 首轮结束：有设备则就绪；无设备则进入排查态。
     * 不删除库中设备：删除设备会级联清空该设备的媒体、观看记录与字幕绑定，
     * 既丢失离线设备的缓存内容，也会让正在进行的索引扫描写入失败而中断。
     */
    private fun finishRound(found: Boolean) {
        val hasDevices = _devices.value.isNotEmpty()
        _state.value = when {
            hasDevices -> DiscoveryState.READY
            found -> DiscoveryState.READY
            else -> DiscoveryState.TROUBLESHOOT
        }
    }

    /** 超时态下的"重新扫描"入口。 */
    fun rescan() {
        startScan()
    }

    sealed class DiscoveryState {
        data object IDLE : DiscoveryState()
        data object SEARCHING : DiscoveryState()
        data object VALIDATING : DiscoveryState()
        data object READY : DiscoveryState()
        data object TROUBLESHOOT : DiscoveryState()
    }

    sealed class ManualResult {
        data class Success(val device: DlnaDevice) : ManualResult()
        data class Invalid(val message: String) : ManualResult()
        data class Failed(val message: String) : ManualResult()
    }

    private fun com.dlna.tvplayer.data.StoredDevice.toDevice() = DlnaDevice(
        udn = udn,
        friendlyName = friendlyName,
        descriptionUrl = descriptionUrl,
        controlUrl = controlUrl,
        modelName = modelName,
        lastSeenAt = lastSeenAt,
    )
}
