package com.seagazer.nikz.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * Shared top app bar for all main tabs: one [MaterialTheme.typography.titleLarge] title (22 sp SemiBold)
 * and an optional [MaterialTheme.typography.bodySmall] subtitle in onSurfaceVariant, with identical insets
 * and action alignment. Tabs whose title is richer than plain text (e.g. the camera name with its status dot)
 * pass [titleContent]. The subtitle line is reserved even when absent so the title sits at the same top
 * offset on every tab and state. [onTitleDoubleTap] adds a gesture on the title/subtitle block only
 * (actions keep their own touch targets).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppTopBar(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    titleContent: (@Composable () -> Unit)? = null,
    onTitleDoubleTap: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val currentOnTitleDoubleTap by rememberUpdatedState(onTitleDoubleTap)
    val doubleTapModifier = if (onTitleDoubleTap != null) {
        Modifier.pointerInput(Unit) {
            detectTapGestures(onDoubleTap = { currentOnTitleDoubleTap?.invoke() })
        }
    } else {
        Modifier
    }
    TopAppBar(
        modifier = modifier,
        expandedHeight = AppDimens.TopBarHeight,
        title = {
            Column(doubleTapModifier) {
                if (titleContent != null) {
                    titleContent()
                } else {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.height(AppDimens.TitleSubtitleGap))
                if (!subtitle.isNullOrEmpty()) {
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    // Same style/maxLines as a real subtitle so the title block height (and thus the title's
                    // top offset inside the top bar) is identical whether or not a subtitle is shown.
                    Text(
                        "中",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.Transparent,
                        maxLines = 1,
                        modifier = Modifier.clearAndSetSemantics {},
                    )
                }
            }
        },
        actions = actions,
    )
}

/** Shared section label (settings groups, lists) — titleSmall in the single accent colour. */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier,
    )
}

@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    text: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 36.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.size(76.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(34.dp))
            }
        }
        Spacer(Modifier.height(18.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(20.dp))
            Button(
                onClick = onAction,
                shape = MaterialTheme.shapes.large,
                modifier = Modifier.height(AppDimens.ButtonHeight),
            ) {
                Text(actionLabel)
            }
        }
    }
}

/**
 * Square-cropped thumbnail that fades in when its bitmap arrives. Draws the bitmap directly with a paint
 * alpha rather than wrapping each cell in Crossfade: Crossfade keeps a Box with graphicsLayer (a RenderNode
 * layer) for every cell, which added a per-cell layer record + composite on every scroll frame. The fade
 * value is read only in the draw phase, so animating it never recomposes the cell.
 */
@Composable
fun FadeInThumbnail(
    bitmap: ImageBitmap?,
    placeholder: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
) {
    val alpha = animateFloatAsState(
        targetValue = if (bitmap != null) 1f else 0f,
        animationSpec = tween(AppMotion.Short4, easing = AppMotion.StandardEasing),
        label = "thumbnailAlpha",
    )
    val semanticModifier = if (contentDescription != null) {
        Modifier.semantics { this.contentDescription = contentDescription }
    } else {
        Modifier
    }
    Box(modifier.then(semanticModifier)) {
        placeholder()
        if (bitmap != null) {
            Canvas(Modifier.fillMaxSize()) {
                val a = alpha.value
                if (a <= 0.001f) return@Canvas
                val bw = bitmap.width
                val bh = bitmap.height
                if (bw <= 0 || bh <= 0) return@Canvas
                // ContentScale.Crop source window for the current (possibly shared-bounds morphing) size.
                val scale = maxOf(size.width / bw, size.height / bh)
                val srcW = (size.width / scale).roundToInt().coerceIn(1, bw)
                val srcH = (size.height / scale).roundToInt().coerceIn(1, bh)
                val srcX = ((bw - srcW) / 2f).roundToInt().coerceIn(0, bw - srcW)
                val srcY = ((bh - srcH) / 2f).roundToInt().coerceIn(0, bh - srcH)
                drawImage(
                    image = bitmap,
                    srcOffset = IntOffset(srcX, srcY),
                    srcSize = IntSize(srcW, srcH),
                    dstOffset = IntOffset.Zero,
                    dstSize = IntSize(
                        size.width.roundToInt().coerceAtLeast(1),
                        size.height.roundToInt().coerceAtLeast(1),
                    ),
                    alpha = a,
                    filterQuality = FilterQuality.Medium,
                )
            }
        }
    }
}
