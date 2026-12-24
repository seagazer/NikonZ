package com.nikonst.app.ui

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale

/** Stable shared-element key for a local photo, matching the grid cell with the viewer image. */
fun localPhotoSharedKey(id: Long): String = "local-photo-$id"

/**
 * Carries the [SharedTransitionScope] and the [AnimatedVisibilityScope] of the root content switch so
 * the grid cell and the viewer image can participate in the same shared-bounds transition.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
class SharedPhotoHost(
    val sharedScope: SharedTransitionScope,
    val visibilityScope: AnimatedVisibilityScope,
)

/**
 * Marks a photo as a shared element between the local grid cell and the full-screen viewer.
 * [SharedTransitionScope.ResizeMode.scaleToBounds] with [ContentScale.Crop] keeps the photo filling the
 * animated bounds (no distortion) while [boundsTransform] follows the MD3 emphasized-decelerate motion.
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
            resizeMode = SharedTransitionScope.ResizeMode.scaleToBounds(
                contentScale = ContentScale.Crop,
                alignment = Alignment.Center,
            ),
        )
    }
}
