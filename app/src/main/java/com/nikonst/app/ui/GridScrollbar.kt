package com.nikonst.app.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

internal val GridScrollbarWidth = 4.dp

private const val SCROLLBAR_HIDE_DELAY_MS = 900L
private val MinThumbHeight = 28.dp

/**
 * Minimal overlay scrollbar for a photo grid: fades in while the grid scrolls and fades out shortly
 * after scrolling stops. Purely visual — it never intercepts touches.
 */
@Composable
fun AutoHideScrollbar(state: LazyGridState, modifier: Modifier = Modifier) {
    var active by remember { mutableStateOf(false) }
    LaunchedEffect(state) {
        var hideJob: Job? = null
        snapshotFlow {
            Triple(state.isScrollInProgress, state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset)
        }
            // The restored scroll position on first composition must not flash the bar.
            .drop(1)
            .collect {
                active = true
                hideJob?.cancel()
                hideJob = launch {
                    snapshotFlow { state.isScrollInProgress }.first { !it }
                    delay(SCROLLBAR_HIDE_DELAY_MS)
                    active = false
                }
            }
    }
    val alpha by animateFloatAsState(
        targetValue = if (active) 1f else 0f,
        animationSpec = tween(AppMotion.Short4, easing = AppMotion.StandardEasing),
        label = "gridScrollbarAlpha",
    )
    if (alpha <= 0.001f) return
    val thumbColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f * alpha)
    Canvas(modifier) {
        // Geometry is read in the draw phase so scrolling only invalidates drawing, not composition.
        val layout = state.layoutInfo
        val firstIndex = state.firstVisibleItemIndex
        val firstItem = layout.visibleItemsInfo.firstOrNull { it.index == firstIndex }
        val thumb = GridScrollbarGeometry.thumb(
            totalItems = layout.totalItemsCount,
            visibleItems = layout.visibleItemsInfo.size,
            firstVisibleIndex = firstIndex,
            firstVisibleOffset = state.firstVisibleItemScrollOffset,
            firstVisibleSize = firstItem?.size?.height ?: 0,
        ) ?: return@Canvas
        val thumbHeight = (size.height * thumb.heightFraction).coerceIn(MinThumbHeight.toPx(), size.height)
        val top = (size.height - thumbHeight) * thumb.scrollFraction
        drawRoundRect(
            color = thumbColor,
            topLeft = Offset(0f, top),
            size = Size(size.width, thumbHeight),
            cornerRadius = CornerRadius(size.width / 2f, size.width / 2f),
        )
    }
}
