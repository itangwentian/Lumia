package com.dlna.tvplayer.dlna

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

class LanHttpClientTest {

    private data class Response(
        val status: String = "200 OK",
        val headers: Map<String, String> = emptyMap(),
        val body: ByteArray = ByteArray(0),
    )

    private fun startServer(handler: (String) -> Response): Pair<ServerSocket, Int> {
        val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true, name = "lan-http-test") {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                runCatching { socket.use { serve(it, handler) } }
            }
        }
        return server to server.localPort
    }

    private fun serve(socket: Socket, handler: (String) -> Response) {
        val input = socket.getInputStream()
        val request = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) break
            request.write(b)
            if (request.toByteArray().toString(Charsets.ISO_8859_1).endsWith("\r\n\r\n")) break
        }
        val requestLine = request.toByteArray().toString(Charsets.ISO_8859_1).lineSequence().firstOrNull().orEmpty()
        val path = requestLine.split(' ').getOrNull(1) ?: "/"
        val response = handler(path)
        val head = buildString {
            append("HTTP/1.1 ").append(response.status).append("\r\n")
            response.headers.forEach { (key, value) -> append(key).append(": ").append(value).append("\r\n") }
            append("Content-Length: ").append(response.body.size).append("\r\n")
            append("Connection: close\r\n\r\n")
        }
        val out = socket.getOutputStream()
        out.write(head.toByteArray(Charsets.ISO_8859_1))
        out.write(response.body)
        out.flush()
    }

    @Test
    fun `getBytes 按原样返回二进制图片`() {
        val payload = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0xFF.toByte(), 0xFE.toByte(), 0x80.toByte(), 0xC3.toByte(),
        )
        val (server, port) = startServer {
            Response(headers = mapOf("Content-Type" to "image/png"), body = payload)
        }
        try {
            val bytes = LanHttpClient().getBytes("http://127.0.0.1:$port/cover.png")
            assertArrayEquals(payload, bytes)
        } finally {
            server.close()
        }
    }

    @Test
    fun `超过大小上限时拒绝二进制响应`() {
        val (server, port) = startServer {
            Response(headers = mapOf("Content-Type" to "image/jpeg"), body = ByteArray(64) { 1 })
        }
        try {
            val result = runCatching { LanHttpClient(maxBytes = 16).getBytes("http://127.0.0.1:$port/big.jpg") }
            assertTrue(result.isFailure)
            assertTrue(result.exceptionOrNull() is IOException)
        } finally {
            server.close()
        }
    }

    @Test
    fun `关闭局域网明文后拒绝 HTTP 图片地址`() {
        val result = runCatching {
            LanHttpClient().getBytes("http://example.com/cover.jpg", allowCleartextLan = false)
        }
        assertTrue(result.isFailure)
    }
}
