package com.dlna.tvplayer.dlna

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketTimeoutException

/**
 * SSDP 发现：向 239.255.255.250:1900 发送 M-SEARCH，收到响应即向上游推送，不等待整轮结束。
 *
 * 组播锁由调用方提供，只在一轮发现内持有，避免长期占用 Wi-Fi 组播。
 * 发送时按可用网络接口（Wi-Fi / 以太网）各开一个组播 socket，避免多网卡或默认路由不在局域网时收不到响应；
 * 所有搜索目标同时发出，并在首轮窗口内每 1.5 秒重发一次以降低 UDP 丢包影响。
 */
class SsdpDiscovery(
    private val multicastLock: LockProvider,
) {

    fun interface LockProvider {
        /** 获取组播锁，返回的 [AutoCloseable] 在发现轮次结束时关闭。 */
        fun acquire(): AutoCloseable
    }

    /**
     * @param targets 同时发出的搜索目标；首个目标为 MediaServer，必要时补搜 ssdp:all。
     * @param roundTimeoutMs 首轮等待响应的总时长。
     */
    fun discover(
        targets: List<String> = DEFAULT_TARGETS,
        roundTimeoutMs: Long = DEFAULT_ROUND_TIMEOUT_MS,
    ): Flow<SsdpResponse> = flow {
        val lock = multicastLock.acquire()
        val sockets = openSockets()
        try {
            if (sockets.isEmpty()) return@flow
            val group = InetAddress.getByName(SSDP_ADDRESS)
            val deadline = System.currentTimeMillis() + roundTimeoutMs
            var nextSendAt = 0L
            val seen = mutableSetOf<String>()
            while (true) {
                val now = System.currentTimeMillis()
                if (now >= deadline) break
                if (now >= nextSendAt) {
                    sendAll(sockets, group, targets)
                    nextSendAt = now + RESEND_INTERVAL_MS
                }
                for (socket in sockets) {
                    val buffer = ByteArray(4096)
                    val packet = DatagramPacket(buffer, buffer.size)
                    val text = receiveText(socket, packet) ?: continue
                    val response = SsdpResponse.parse(text) ?: continue
                    val key = response.usn ?: response.location
                    if (seen.add(key)) emit(response)
                }
            }
        } finally {
            sockets.forEach { runCatching { it.close() } }
            runCatching { lock.close() }
        }
    }.flowOn(Dispatchers.IO)

    private fun sendAll(sockets: List<DatagramSocket>, group: InetAddress, targets: List<String>) {
        targets.forEach { target ->
            val bytes = searchMessage(target).toByteArray(Charsets.UTF_8)
            sockets.forEach { socket ->
                repeat(SEARCH_REPEAT) {
                    runCatching { socket.send(DatagramPacket(bytes, bytes.size, group, SSDP_PORT)) }
                }
            }
        }
    }

    private fun receiveText(socket: DatagramSocket, packet: DatagramPacket): String? =
        try {
            socket.soTimeout = POLL_TIMEOUT_MS
            socket.receive(packet)
            String(packet.data, 0, packet.length, Charsets.UTF_8)
        } catch (e: SocketTimeoutException) {
            null
        } catch (e: IOException) {
            null
        }

    /** 每个可组播的非回环接口开一个 socket；都不可用时退回默认路由 socket。 */
    private fun openSockets(): List<DatagramSocket> {
        val result = mutableListOf<DatagramSocket>()
        val interfaces = runCatching {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                .filter { iface ->
                    iface.isUp && !iface.isLoopback && iface.supportsMulticast() &&
                        iface.inetAddresses.toList().any { it is Inet4Address && !it.isLoopbackAddress }
                }
        }.getOrDefault(emptyList())
        interfaces.forEach { iface ->
            runCatching {
                MulticastSocket(null).apply {
                    reuseAddress = true
                    bind(InetSocketAddress(0))
                    networkInterface = iface
                    broadcast = true
                    timeToLive = MULTICAST_TTL
                }
            }.onSuccess { result.add(it) }
        }
        if (result.isEmpty()) {
            runCatching { DatagramSocket().apply { broadcast = true } }.onSuccess { result.add(it) }
        }
        return result
    }

    private fun searchMessage(st: String): String = buildString {
        append("M-SEARCH * HTTP/1.1\r\n")
        append("HOST: 239.255.255.250:1900\r\n")
        append("MAN: \"ssdp:discover\"\r\n")
        append("MX: 3\r\n")
        append("ST: $st\r\n")
        append("\r\n")
    }

    companion object {
        const val SSDP_ADDRESS = "239.255.255.250"
        const val SSDP_PORT = 1900
        const val MEDIA_SERVER_TYPE = "urn:schemas-upnp-org:device:MediaServer:1"
        const val ALL_TARGET = "ssdp:all"
        const val DEFAULT_ROUND_TIMEOUT_MS = 5000L
        private const val SEARCH_REPEAT = 2
        private const val RESEND_INTERVAL_MS = 1500L
        private const val POLL_TIMEOUT_MS = 60
        private const val MULTICAST_TTL = 4
        val DEFAULT_TARGETS = listOf(MEDIA_SERVER_TYPE, ALL_TARGET)
    }
}

/** 一条 SSDP 响应。 */
data class SsdpResponse(
    val location: String,
    val server: String?,
    val st: String?,
    val usn: String?,
    val udn: String?,
) {
    companion object {
        fun parse(raw: String): SsdpResponse? {
            val lines = raw.split("\r\n", "\n").filter { it.isNotBlank() }
            if (lines.isEmpty() || !lines.first().uppercase().startsWith("HTTP/1.1")) return null
            val headers = lines.drop(1).mapNotNull { line ->
                val index = line.indexOf(':')
                if (index <= 0) null
                else line.substring(0, index).trim().lowercase() to line.substring(index + 1).trim()
            }.toMap()
            val location = headers["location"] ?: return null
            val usn = headers["usn"]
            // USN 形如 uuid:xxx::urn:...，UDN 只保留 uuid 部分用于去重。
            val udn = headers["udn"] ?: usn?.substringBefore("::")?.trim()
            return SsdpResponse(
                location = location,
                server = headers["server"],
                st = headers["st"],
                usn = usn,
                udn = udn?.takeIf { it.isNotBlank() },
            )
        }
    }
}
