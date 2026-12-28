package com.seagazer.nikz.ui

import kotlin.math.abs

/**
 * Smooths the video progress position between sparse player polls: the slider is driven from a
 * monotonic anchor + elapsed milliseconds (updated every frame tick) while the player's real
 * position is polled every [POLL_INTERVAL_MS] to correct drift. Small drift is nudged by at most
 * [MAX_NUDGE_MS] per poll so the thumb never visibly jumps; large drift (seek, pause/resume,
 * buffering) re-anchors immediately.
 */
class VideoPlaybackClock {
    private var anchorPositionMs: Int = 0
    private var anchorAtMs: Long = 0L
    var lastPollAtMs: Long = 0L
        private set

    fun reset(positionMs: Int, nowMs: Long) {
        anchorPositionMs = positionMs.coerceAtLeast(0)
        anchorAtMs = nowMs
        lastPollAtMs = nowMs
    }

    fun predictedMs(nowMs: Long): Int {
        val elapsed = (nowMs - anchorAtMs).coerceAtLeast(0L)
        return (anchorPositionMs + elapsed).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    /**
     * Re-anchors against the player's reported [actualMs]. A delta within [RESYNC_THRESHOLD_MS] is
     * spread across polls (at most [MAX_NUDGE_MS] here) so progress stays smooth; anything larger
     * snaps straight to the player position.
     */
    fun sync(actualMs: Int, nowMs: Long) {
        val actual = actualMs.coerceAtLeast(0)
        val delta = actual - predictedMs(nowMs)
        if (abs(delta) > RESYNC_THRESHOLD_MS) {
            reset(actual, nowMs)
        } else {
            anchorPositionMs = (anchorPositionMs + delta.coerceIn(-MAX_NUDGE_MS, MAX_NUDGE_MS)).coerceAtLeast(0)
        }
    }

    fun shouldPoll(nowMs: Long): Boolean = nowMs - lastPollAtMs >= POLL_INTERVAL_MS

    fun markPolled(nowMs: Long) {
        lastPollAtMs = nowMs
    }

    companion object {
        const val POLL_INTERVAL_MS = 250L
        const val MAX_NUDGE_MS = 8
        const val RESYNC_THRESHOLD_MS = 150
    }
}
