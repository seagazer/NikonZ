package com.seagazer.nikz.ui

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.ui.Modifier

/** Stable shared-element key for a local photo, matching the grid cell with the viewer image. */
fun localPhotoSharedKey(id: Long): String = "local-photo-$id"

/**
 * Carries the [SharedTransitionScope] and the [AnimatedVisibilityScope] of the root content switch so
 * the grid cell and the viewer image can participate in the same shared-bounds transition.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Stable
class SharedPhotoHost(
    val sharedScope: SharedTransitionScope,
    val visibilityScope: AnimatedVisibilityScope,
)

/**
 * Marks a photo as a shared element between the local grid cell and the full-screen viewer.
 *
 * [SharedTransitionScope.ResizeMode.RemeasureToBounds] re-measures the photo content at the morphed
 * bounds every frame. Both sides are plain `Image(ContentScale.Crop)` of the full photo, so the
 * cropped framing stays continuous in both directions (no zoom/crop jump, no letterboxing): the
 * square grid crop opens up to the fitted photo, and the fitted photo collapses back into the
 * square cell. [boundsTransform] follows the MD3 emphasized-decelerate motion.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun Modifier.sharedPhotoBounds(host: SharedPhotoHost?, key: Any): Modifier {
    if (host == null) return this
    return with(host.sharedScope) {
        this@sharedPhotoBounds.sharedBounds(
            sharedContentState = rememberSharedContentState(key),
            animatedVisibilityScope = host.visibilityScope,
            boundsTransform = { _, _ ->
                tween(durationMillis = 320, easing = AppMotion.EmphasizedDecelerateEasing)
            },
            resizeMode = SharedTransitionScope.ResizeMode.RemeasureToBounds,
        )
    }
}
