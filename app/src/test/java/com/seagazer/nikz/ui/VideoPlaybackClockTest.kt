package com.seagazer.nikz.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoPlaybackClockTest {
    @Test
    fun predictedPositionAdvancesWithElapsedTime() {
        val clock = VideoPlaybackClock()
        clock.reset(1000, nowMs = 5000)
        assertEquals(1000, clock.predictedMs(5000))
        assertEquals(1016, clock.predictedMs(5016))
        assertEquals(1250, clock.predictedMs(5250))
    }

    @Test
    fun smallDriftIsNudgedNotJumped() {
        val clock = VideoPlaybackClock()
        clock.reset(1000, nowMs = 0)
        // 1000 ms elapsed -> predicted 2000; player reports 2010 (10 ms drift).
        clock.sync(2010, nowMs = 1000)
        assertEquals(2008, clock.predictedMs(1000))
        // The remaining 2 ms drift is absorbed on the next poll without overshooting.
        clock.sync(2010, nowMs = 1000)
        assertEquals(2010, clock.predictedMs(1000))
    }

    @Test
    fun largeForwardDriftSnapsToPlayerPosition() {
        val clock = VideoPlaybackClock()
        clock.reset(0, nowMs = 0)
        clock.sync(1000, nowMs = 100_000)
        assertEquals(1000, clock.predictedMs(100_000))
    }

    @Test
    fun pauseThenResumeSnapsBackToPlayerPosition() {
        val clock = VideoPlaybackClock()
        clock.reset(5000, nowMs = 0)
        // While paused the anchor stays; after resuming the prediction is far ahead of the player.
        assertEquals(55_000, clock.predictedMs(50_000))
        clock.sync(5000, nowMs = 50_000)
        assertEquals(5000, clock.predictedMs(50_000))
    }

    @Test
    fun negativeActualIsClampedToZero() {
        val clock = VideoPlaybackClock()
        clock.reset(300, nowMs = 0)
        clock.sync(-50, nowMs = 0)
        assertEquals(0, clock.predictedMs(0))
    }

    @Test
    fun seekResetContinuesFromNewAnchor() {
        val clock = VideoPlaybackClock()
        clock.reset(2000, nowMs = 1000)
        clock.reset(12_000, nowMs = 5000)
        assertEquals(12_500, clock.predictedMs(5500))
    }

    @Test
    fun pollCadenceIsThrottledToInterval() {
        val clock = VideoPlaybackClock()
        clock.reset(0, nowMs = 1000)
        assertFalse(clock.shouldPoll(1100))
        assertTrue(clock.shouldPoll(1250))
        clock.markPolled(1250)
        assertFalse(clock.shouldPoll(1400))
        assertTrue(clock.shouldPoll(1500))
    }
}
