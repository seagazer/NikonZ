package com.seagazer.nikz.ui

import kotlin.math.abs

/**
 * Pure drag/settle math for the expandable photo info sheet. Dragging maps pixel deltas 1:1 to the
 * reveal fraction (0f collapsed .. 1f expanded); releasing snaps by fling direction first, then by
 * the half-way threshold when the release is slow.
 */
object ViewerInfoPanelMotion {
    const val EXPAND_THRESHOLD = 0.5f
    const val FLING_THRESHOLD_DP = 125f

    fun progressAfterDrag(current: Float, dragDeltaY: Float, rangePx: Float): Float {
        if (rangePx <= 0f) return current.coerceIn(0f, 1f)
        return (current - dragDeltaY / rangePx).coerceIn(0f, 1f)
    }

    /**
     * Consumes a vertical drag delta (finger direction: negative upwards) towards expanding or
     * collapsing the sheet, clamped to the remaining travel of [rangePx]. Returns the consumed
     * delta in the same direction so nested-scroll callers can hand any leftover to the details list.
     */
    fun consumeDragDelta(availableY: Float, progress: Float, rangePx: Float): Float {
        if (rangePx <= 0f || availableY == 0f) return 0f
        val current = progress.coerceIn(0f, 1f)
        val remaining = if (availableY < 0f) (1f - current) * rangePx else current * rangePx
        val magnitude = minOf(abs(availableY), remaining)
        if (magnitude <= 0f) return 0f
        return if (availableY < 0f) -magnitude else magnitude
    }

    fun settleTarget(progress: Float, velocityY: Float, flingThresholdPx: Float): Float = when {
        velocityY < -flingThresholdPx -> 1f
        velocityY > flingThresholdPx -> 0f
        progress >= EXPAND_THRESHOLD -> 1f
        else -> 0f
    }
}
