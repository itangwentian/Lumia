package com.dlna.tvplayer.ui.home

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PrioritySemaphoreTest {

    @Test
    fun `高优先级先获得许可同优先级按请求顺序`() = runTest {
        val semaphore = PrioritySemaphore(1)
        semaphore.acquire(0L)
        val order = mutableListOf<String>()
        launch { semaphore.acquire(5L); order += "mid-1"; semaphore.release() }
        launch { semaphore.acquire(1L); order += "low"; semaphore.release() }
        launch { semaphore.acquire(10L); order += "high"; semaphore.release() }
        launch { semaphore.acquire(5L); order += "mid-2"; semaphore.release() }
        runCurrent()
        assertEquals(emptyList<String>(), order)

        semaphore.release()
        advanceUntilIdle()
        assertEquals(listOf("high", "mid-1", "mid-2", "low"), order)
    }

    @Test
    fun `取消等待中的请求不会阻塞后续请求`() = runTest {
        val semaphore = PrioritySemaphore(1)
        semaphore.acquire(0L)
        val order = mutableListOf<String>()
        val high = launch {
            semaphore.acquire(10L)
            order += "high"
            semaphore.release()
        }
        launch {
            semaphore.acquire(1L)
            order += "low"
            semaphore.release()
        }
        runCurrent()
        high.cancel()
        runCurrent()

        semaphore.release()
        advanceUntilIdle()
        assertEquals(listOf("low"), order)
    }

    @Test
    fun `取消已获许可但尚未恢复的请求会归还许可`() = runTest {
        val semaphore = PrioritySemaphore(1)
        semaphore.acquire(0L)
        val order = mutableListOf<String>()
        val high = launch {
            semaphore.acquire(10L)
            order += "high"
            semaphore.release()
        }
        runCurrent()
        // release 已把许可转交给 high，但 high 尚未恢复执行前就被取消。
        semaphore.release()
        high.cancel()
        runCurrent()

        // 许可仍可被后续请求获取，不会永久卡死。
        val acquired = launch {
            semaphore.acquire(0L)
            order += "next"
            semaphore.release()
        }
        acquired.join()
        advanceUntilIdle()
        assertEquals(listOf("next"), order)
    }
}
