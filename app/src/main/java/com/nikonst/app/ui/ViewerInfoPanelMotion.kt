package com.nikonst.app.ui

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

    fun settleTarget(progress: Float, velocityY: Float, flingThresholdPx: Float): Float = when {
        velocityY < -flingThresholdPx -> 1f
        velocityY > flingThresholdPx -> 0f
        progress >= EXPAND_THRESHOLD -> 1f
        else -> 0f
    }
}
