package com.seagazer.nikz.ui

/**
 * Pure thumb geometry for the photo-grid scrollbar. [heightFraction] is the visible share of the
 * scrollable items (clamped to a minimum so the thumb stays visible); [scrollFraction] is where the
 * thumb sits along its travel (0 = top, 1 = bottom).
 */
object GridScrollbarGeometry {
    const val MIN_THUMB_FRACTION = 0.08f

    data class Thumb(val heightFraction: Float, val scrollFraction: Float)

    fun thumb(
        totalItems: Int,
        visibleItems: Int,
        firstVisibleIndex: Int,
        firstVisibleOffset: Int,
        firstVisibleSize: Int,
    ): Thumb? {
        if (totalItems <= 0 || visibleItems <= 0 || visibleItems >= totalItems) return null
        val heightFraction = (visibleItems.toFloat() / totalItems).coerceIn(MIN_THUMB_FRACTION, 1f)
        val scrollable = totalItems - visibleItems
        val offsetFraction = if (firstVisibleSize > 0) {
            (firstVisibleOffset.toFloat() / firstVisibleSize).coerceIn(0f, 1f)
        } else {
            0f
        }
        val scrollFraction = ((firstVisibleIndex + offsetFraction) / scrollable).coerceIn(0f, 1f)
        return Thumb(heightFraction, scrollFraction)
    }
}
