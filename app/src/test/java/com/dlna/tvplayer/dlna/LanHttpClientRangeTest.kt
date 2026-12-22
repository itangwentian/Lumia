package com.dlna.tvplayer.dlna

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import kotlin.concurrent.thread

class LanHttpClientRangeTest {

    private data class Request(val path: String, val headers: Map<String, String>)

    private data class Response(
        val status: String = "206 Partial Content",
        val headers: Map<String, String> = emptyMap(),
        val body: ByteArray = ByteArray(0),
        val delayMs: Long = 0L,
        val closeWithoutResponse: Boolean = false,
    )

    private fun startServer(handler: (Request) -> Response): Triple<ServerSocket, Int, MutableList<Request>> {
        val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val requests = Collections.synchronizedList(mutableListOf<Request>())
        thread(isDaemon = true, name = "lan-http-range-test") {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                runCatching { socket.use { serve(it, handler, requests) } }
            }
        }
        return Triple(server, server.localPort, requests)
    }

    private fun serve(socket: Socket, handler: (Request) -> Response, requests: MutableList<Request>) {
        val input = socket.getInputStream()
        val raw = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) break
            raw.write(b)
            if (raw.toByteArray().toString(Charsets.ISO_8859_1).endsWith("\r\n\r\n")) break
        }
        val lines = raw.toByteArray().toString(Charsets.ISO_8859_1).split("\r\n")
        val path = lines.firstOrNull()?.split(' ')?.getOrNull(1) ?: "/"
        val headers = lines.drop(1)
            .filter { it.contains(':') }
            .associate { line ->
                val key = line.substringBefore(':').trim().lowercase()
                val value = line.substringAfter(':').trim()
                key to value
            }
        requests += Request(path, headers)
        val response = handler(Request(path, headers))
        if (response.closeWithoutResponse) return
        if (response.delayMs > 0) Thread.sleep(response.delayMs)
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
    fun `getRange 发送 Range 头并解析 206 响应`() {
        val payload = ByteArray(10) { (it + 1).toByte() }
        val (server, port, requests) = startServer { request ->
            if (request.headers["range"] == "bytes=10-19") {
                Response(
                    headers = mapOf(
                        "Content-Range" to "bytes 10-19/100",
                        "Last-Modified" to "Wed, 01 Jan 2025 00:00:00 GMT",
                    ),
                    body = payload,
                )
            } else {
                Response(status = "416 Range Not Satisfiable", headers = mapOf("Content-Range" to "bytes */100"))
            }
        }
        try {
            val response = LanHttpClient().getRange("http://127.0.0.1:$port/media.mp4", 10L, 10)
            assertArrayEquals(payload, response.bytes)
            assertEquals(100L, response.totalLength)
            assertEquals("bytes 10-19/100", response.contentRange)
            assertEquals("bytes=10-19", requests.single().headers["range"])
        } finally {
            server.close()
        }
    }

    @Test
    fun `getRange 请求长度超过上限时快速失败`() {
        val called = Collections.synchronizedList(mutableListOf<Request>())
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                called += Request("unexpected", emptyMap())
                socket.close()
            }
        }
        try {
            val result = runCatching {
                LanHttpClient(maxBytes = 16).getRange("http://127.0.0.1:${server.localPort}/media.mp4", 0L, 32)
            }
            assertTrue(result.isFailure)
            assertTrue(result.exceptionOrNull() is IOException)
            assertTrue(called.isEmpty())
        } finally {
            server.close()
        }
    }

    @Test
    fun `getRange 对非 206 响应快速失败`() {
        val (server, port, _) = startServer {
            Response(status = "200 OK", headers = mapOf("Content-Type" to "video/mp4"), body = ByteArray(64))
        }
        try {
            val result = runCatching { LanHttpClient().getRange("http://127.0.0.1:$port/media.mp4", 0L, 16) }
            assertTrue(result.isFailure)
            assertTrue(result.exceptionOrNull() is IOException)
        } finally {
            server.close()
        }
    }

    @Test
    fun `getRange 逐跳校验重定向并在局域网内跟随`() {
        val payload = byteArrayOf(1, 2, 3, 4)
        val (server, port, requests) = startServer { request ->
            when (request.path) {
                "/redirect" -> Response(
                    status = "302 Found",
                    headers = mapOf("Location" to "/media.mp4"),
                )
                "/media.mp4" -> Response(
                    headers = mapOf("Content-Range" to "bytes 0-3/4"),
                    body = payload,
                )
                else -> Response(status = "404 Not Found")
            }
        }
        try {
            val response = LanHttpClient().getRange("http://127.0.0.1:$port/redirect", 0L, 4)
            assertArrayEquals(payload, response.bytes)
            assertEquals(listOf("/redirect", "/media.mp4"), requests.map { it.path })
            assertEquals("bytes=0-3", requests.last().headers["range"])
        } finally {
            server.close()
        }
    }

    @Test
    fun `getRange 拒绝重定向到非局域网地址`() {
        val (server, port, requests) = startServer {
            Response(status = "302 Found", headers = mapOf("Location" to "http://8.8.8.8/media.mp4"))
        }
        try {
            val result = runCatching { LanHttpClient().getRange("http://127.0.0.1:$port/redirect", 0L, 4) }
            assertTrue(result.isFailure)
            assertTrue(result.exceptionOrNull() is IOException)
            assertEquals(1, requests.size)
        } finally {
            server.close()
        }
    }

    @Test
    fun `getRange 拒绝非局域网地址`() {
        val result = runCatching { LanHttpClient().getRange("http://8.8.8.8/media.mp4", 0L, 4) }
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is IOException)
    }

    @Test
    fun `getRange 在读取超时时失败`() {
        val (server, port, _) = startServer { Response(delayMs = 600L, headers = mapOf("Content-Range" to "bytes 0-3/4"), body = ByteArray(4)) }
        try {
            val result = runCatching {
                LanHttpClient(readTimeoutMs = 200).getRange("http://127.0.0.1:$port/media.mp4", 0L, 4)
            }
            assertTrue(result.isFailure)
            assertTrue(result.exceptionOrNull() is IOException)
        } finally {
            server.close()
        }
    }
}
