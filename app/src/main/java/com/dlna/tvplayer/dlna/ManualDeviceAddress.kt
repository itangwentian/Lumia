package com.dlna.tvplayer.dlna

import java.net.URI

/**
 * 手动添加设备时的输入校验。
 *
 * 只输入 IP 时给出"通常缺少端口与路径"的明确提示，而不是直接把输入当响应地址使用。
 */
object ManualDeviceAddress {

    sealed class Result {
        data class Valid(val descriptionUrl: String) : Result()
        data class Invalid(val message: String) : Result()
    }

    private const val IP_V4_BODY = "(25[0-5]|2[0-4]\\d|1\\d\\d|\\d{1,3})\\.(25[0-5]|2[0-4]\\d|1\\d\\d|\\d{1,3})" +
        "\\.(25[0-5]|2[0-4]\\d|1\\d\\d|\\d{1,3})\\.(25[0-5]|2[0-4]\\d|1\\d\\d|\\d{1,3})"

    private val ipOnly = Regex("^$IP_V4_BODY$")
    private val ipWithPort = Regex("^$IP_V4_BODY:\\d{1,5}(/.*)?$")

    fun validate(raw: String): Result {
        val input = raw.trim()
        if (input.isEmpty()) {
            return Result.Invalid("请输入设备描述地址")
        }
        if (ipOnly.matches(input)) {
            return Result.Invalid("仅输入 IP 通常缺少端口与路径，请填写完整描述地址，例如 http://$input:8200/rootDesc.xml")
        }
        if (ipWithPort.matches(input)) {
            return Result.Invalid("缺少描述文档路径，请填写完整描述地址，例如 http://$input/rootDesc.xml")
        }
        if (!input.contains("://")) {
            return Result.Invalid("地址需包含 http:// 或 https:// 前缀")
        }
        val uri = runCatching { URI(input) }.getOrNull()
            ?: return Result.Invalid("地址格式无法解析")
        if (uri.host.isNullOrBlank()) {
            return Result.Invalid("地址缺少主机部分")
        }
        if (uri.path.isNullOrBlank() || uri.path == "/") {
            return Result.Invalid("地址缺少描述文档路径，例如 /rootDesc.xml")
        }
        return Result.Valid(input)
    }
}
