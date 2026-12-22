package com.dlna.tvplayer.dlna

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ManualDeviceAddressTest {

    @Test
    fun `只输入 IP 时提示缺少端口与路径`() {
        val result = ManualDeviceAddress.validate("192.168.1.10")
        assertTrue(result is ManualDeviceAddress.Result.Invalid)
        val message = (result as ManualDeviceAddress.Result.Invalid).message
        assertTrue(message.contains("端口与路径"))
        assertTrue(message.contains("rootDesc.xml"))
    }

    @Test
    fun `输入 IP 与端口仍提示缺少路径`() {
        val result = ManualDeviceAddress.validate("192.168.1.10:8200")
        val message = (result as ManualDeviceAddress.Result.Invalid).message
        assertTrue(message.contains("描述文档路径"))
    }

    @Test
    fun `完整描述地址通过校验`() {
        val result = ManualDeviceAddress.validate("http://192.168.1.10:8200/rootDesc.xml")
        assertEquals("http://192.168.1.10:8200/rootDesc.xml", (result as ManualDeviceAddress.Result.Valid).descriptionUrl)
    }

    @Test
    fun `缺少协议前缀被拒绝`() {
        val result = ManualDeviceAddress.validate("nas.local:8200/desc.xml")
        assertTrue(result is ManualDeviceAddress.Result.Invalid)
    }

    @Test
    fun `空白输入被拒绝`() {
        val result = ManualDeviceAddress.validate("   ")
        assertTrue(result is ManualDeviceAddress.Result.Invalid)
    }
}
