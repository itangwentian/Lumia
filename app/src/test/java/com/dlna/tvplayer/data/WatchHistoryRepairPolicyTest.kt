package com.dlna.tvplayer.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchHistoryRepairPolicyTest {

    private val candidateA = WatchHistoryRepairPolicy.Candidate(1876L, "http://nas/576.mp4")
    private val candidateB = WatchHistoryRepairPolicy.Candidate(2195L, "http://nas/581.mp4")

    @Test
    fun smallDurationDifferenceIsNotMismatch() {
        assertFalse(WatchHistoryRepairPolicy.isDurationMismatch(6_722_112L, 6_720_000L))
    }

    @Test
    fun largeDurationDifferenceIsMismatch() {
        assertTrue(WatchHistoryRepairPolicy.isDurationMismatch(6_722_112L, 10_822_187L))
    }

    @Test
    fun missingOrZeroDurationIsNotMismatch() {
        assertFalse(WatchHistoryRepairPolicy.isDurationMismatch(0L, 10_822_187L))
        assertFalse(WatchHistoryRepairPolicy.isDurationMismatch(6_722_112L, null))
        assertFalse(WatchHistoryRepairPolicy.isDurationMismatch(6_722_112L, 0L))
    }

    @Test
    fun uniqueCandidateRebindsWatchToRealFile() {
        val decision = WatchHistoryRepairPolicy.decideRepair(listOf(candidateA))
        assertEquals(
            WatchHistoryRepairPolicy.RepairDecision.Rebind(1876L, "http://nas/576.mp4"),
            decision,
        )
    }

    @Test
    fun ambiguousCandidatesDropCorruptedWatch() {
        assertEquals(
            WatchHistoryRepairPolicy.RepairDecision.Drop,
            WatchHistoryRepairPolicy.decideRepair(listOf(candidateA, candidateB)),
        )
        assertEquals(
            WatchHistoryRepairPolicy.RepairDecision.Drop,
            WatchHistoryRepairPolicy.decideRepair(emptyList()),
        )
    }
}
