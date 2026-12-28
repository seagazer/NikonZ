package com.seagazer.nikz.ui

import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * Smooth scroll-to-top for the local photo grid. Compose's [LazyGridState.animateScrollToItem] covers long
 * distances in 2500 dp / 1500 dp spring chunks and estimates offscreen rows from the visible average line
 * height, which turns into visible stop-and-go segments once full-span date headers are mixed with square
 * photo rows. This computes the exact pixel distance from the grid's row layout and covers it in one tween.
 */
internal object LocalGalleryScroll {
    const val Columns = 3
    private const val MinDurationMs = 260
    private const val MaxDurationMs = 700
    private const val BaseDurationMs = 220f
    private const val MsPerDp = 0.04f

    fun distanceToTopPx(
        isHeader: List<Boolean>,
        firstVisibleIndex: Int,
        firstVisibleScrollOffset: Int,
        cellSizePx: Int,
        headerHeightPx: Int,
        gapPx: Int,
    ): Int {
        if (firstVisibleIndex <= 0) return firstVisibleScrollOffset.coerceAtLeast(0)
        var distance = 0
        var index = 0
        while (index < firstVisibleIndex && index < isHeader.size) {
            if (isHeader[index]) {
                distance += headerHeightPx + gapPx
                index++
            } else {
                var lineEnd = index
                while (
                    lineEnd < isHeader.size &&
                    lineEnd - index < Columns &&
                    !isHeader[lineEnd]
                ) {
                    lineEnd++
                }
                if (firstVisibleIndex < lineEnd) break
                distance += cellSizePx + gapPx
                index = lineEnd
            }
        }
        return distance + firstVisibleScrollOffset
    }

    fun durationMs(distancePx: Int, density: Density): Int {
        val distanceDp = distancePx / density.density
        return (BaseDurationMs + distanceDp * MsPerDp).roundToInt().coerceIn(MinDurationMs, MaxDurationMs)
    }

    suspend fun animateScrollToTop(
        state: LazyGridState,
        isHeader: List<Boolean>,
        cellSizePx: Int,
        headerHeightPx: Int,
        gapPx: Int,
        density: Density,
    ) {
        val distance = distanceToTopPx(
            isHeader = isHeader,
            firstVisibleIndex = state.firstVisibleItemIndex,
            firstVisibleScrollOffset = state.firstVisibleItemScrollOffset,
            cellSizePx = cellSizePx,
            headerHeightPx = headerHeightPx,
            gapPx = gapPx,
        )
        if (distance <= 0) return
        // Slight overshoot keeps the tween from stopping a few pixels short; scrollBy clamps at the top.
        val target = distance + with(density) { 2.dp.roundToPx() }
        state.animateScrollBy(
            value = -target.toFloat(),
            animationSpec = tween(
                durationMillis = durationMs(distance, density),
                easing = AppMotion.StandardEasing,
            ),
        )
        if (state.firstVisibleItemIndex != 0 || state.firstVisibleItemScrollOffset != 0) {
            state.scrollToItem(0)
        }
    }
}
