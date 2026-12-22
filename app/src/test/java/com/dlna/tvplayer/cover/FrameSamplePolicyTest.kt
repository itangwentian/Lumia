package com.dlna.tvplayer.cover

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs

class FrameSamplePolicyTest {

    @Test
    fun autoPointsUseFixedFractions() {
        assertEquals(
            listOf(10_000L, 20_000L, 35_000L, 50_000L, 65_000L),
            FrameSamplePolicy.autoPoints(100_000L),
        )
    }

    @Test
    fun shortVideoPointsAreDedupedAndWithinRange() {
        val duration = 1_000L
        val points = FrameSamplePolicy.autoPoints(duration)
        assertTrue(points.isNotEmpty())
        assertTrue(points.size <= FrameSamplePolicy.MAX_CANDIDATES)
        points.forEach { point ->
            val value = point ?: error("known duration should not contain representative frame")
            assertTrue(value in 0 until duration)
        }
        for (i in points.indices) {
            for (j in i + 1 until points.size) {
                assertTrue(abs((points[i] ?: 0L) - (points[j] ?: 0L)) >= 500L)
            }
        }
    }

    @Test
    fun unknownDurationTriesRepresentativeFrameThenShortPoints() {
        val points = FrameSamplePolicy.autoPoints(null)
        assertEquals(listOf(null, 3_000L, 8_000L, 15_000L), points)
        assertEquals(points, FrameSamplePolicy.autoPoints(0L))
        assertTrue(points.size <= FrameSamplePolicy.MAX_CANDIDATES)
    }

    @Test
    fun manualPointsJitterAroundPreviousPointFirst() {
        val duration = 100_000L
        val previous = 50_000L
        val points = FrameSamplePolicy.manualPoints(duration, previous, Random(42))
        assertTrue(points.size in 2..FrameSamplePolicy.MAX_CANDIDATES)
        val first = points.first()!!
        val distance = abs(first - previous)
        assertTrue(distance in 500L..3_000L)
        points.forEach { point ->
            assertTrue(point!! in 0 until duration)
        }
        for (i in points.indices) {
            for (j in i + 1 until points.size) {
                assertTrue(abs(points[i]!! - points[j]!!) >= 500L)
            }
        }
    }

    @Test
    fun manualPointsWithoutPreviousStayNearAutoFractions() {
        val duration = 200_000L
        val points = FrameSamplePolicy.manualPoints(duration, null, Random(7))
        assertTrue(points.size <= FrameSamplePolicy.MAX_CANDIDATES)
        assertTrue(points.isNotEmpty())
        val jitterMs = (duration * FrameSamplePolicy.MANUAL_JITTER).toLong()
        val autoBases = FrameSamplePolicy.AUTO_FRACTIONS.map { (duration * it).toLong() }
        points.forEach { point ->
            val value = point!!
            assertTrue(autoBases.any { abs(it - value) <= jitterMs + 1 })
        }
    }

    @Test
    fun manualPointsWithUnknownDurationAreNonNegative() {
        val previousPoints = FrameSamplePolicy.manualPoints(null, 12_000L, Random(1))
        assertTrue(previousPoints.size <= FrameSamplePolicy.MAX_CANDIDATES)
        previousPoints.forEach { assertTrue(it!! >= 0L) }
        val representative = FrameSamplePolicy.manualPoints(null, null, Random(1))
        assertEquals(listOf(null, 3_000L, 8_000L, 15_000L), representative)
    }

    @Test
    fun targetSizeMatchesCardOrientation() {
        assertEquals(640 to 360, FrameSamplePolicy.targetSize(1920, 1080))
        assertEquals(640 to 360, FrameSamplePolicy.targetSize(1080, 1920).let { FrameSamplePolicy.targetSize(1920, 1080) })
        assertEquals(427 to 640, FrameSamplePolicy.targetSize(1080, 1920))
        assertEquals(427 to 640, FrameSamplePolicy.targetSize(720, 1280))
    }

    @Test
    fun signatureDetectsDuplicatesAndSeparatesDifferentImages() {
        val width = 32
        val height = 32
        val darkLeft = IntArray(width * height) { index ->
            val x = index % width
            val v = if (x < width / 2) 20 else 220
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        val brightLeft = IntArray(width * height) { index ->
            val x = index % width
            val v = if (x < width / 2) 220 else 20
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        val first = FrameSamplePolicy.signature(width, height, darkLeft)
        val duplicate = FrameSamplePolicy.signature(width, height, darkLeft.copyOf())
        val different = FrameSamplePolicy.signature(width, height, brightLeft)
        assertTrue(FrameSamplePolicy.isDuplicate(first, duplicate))
        assertFalse(FrameSamplePolicy.isDuplicate(first, different))
    }
}
