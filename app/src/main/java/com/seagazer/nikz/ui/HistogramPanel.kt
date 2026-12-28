package com.seagazer.nikz.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.seagazer.nikz.data.HistogramData
import com.seagazer.nikz.data.computeHistogram
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val HISTOGRAM_SAMPLES = 96

/**
 * Samples the displayed photo on a 96×96 grid and computes its RGB histogram off the main thread.
 * When the same photo upgrades from its thumbnail to the sharp decode, the previous curve stays on
 * screen until the new one is ready so the panel does not exit and re-enter mid-transition; a new
 * [imageKey] resets it instead of showing the previous photo's curve.
 */
@Composable
fun rememberHistogram(bitmap: ImageBitmap?, imageKey: Any? = null): HistogramData? {
    val data = remember(imageKey) { mutableStateOf<HistogramData?>(null) }
    LaunchedEffect(imageKey, bitmap) {
        val image = bitmap
        if (image == null) {
            data.value = null
            return@LaunchedEffect
        }
        data.value = withContext(Dispatchers.Default) {
            runCatching {
                val bmp = image.asAndroidBitmap()
                val w = bmp.width
                val h = bmp.height
                if (w <= 0 || h <= 0) return@runCatching null
                val pixels = IntArray(HISTOGRAM_SAMPLES * HISTOGRAM_SAMPLES)
                var i = 0
                // One bulk getPixels call per sampled row instead of 9216 individual getPixel JNI calls.
                val rowBuf = IntArray(w)
                for (row in 0 until HISTOGRAM_SAMPLES) {
                    val y = ((row + 0.5f) * h / HISTOGRAM_SAMPLES).toInt().coerceIn(0, h - 1)
                    bmp.getPixels(rowBuf, 0, w, 0, y, w, 1)
                    for (col in 0 until HISTOGRAM_SAMPLES) {
                        val x = ((col + 0.5f) * w / HISTOGRAM_SAMPLES).toInt().coerceIn(0, w - 1)
                        pixels[i++] = rowBuf[x]
                    }
                }
                computeHistogram(pixels)
            }.getOrNull()
        }
    }
    return data.value
}

/**
 * Translucent histogram panel shown in the top-right corner of the photo viewer. Renders R/G/B curves
 * with screen blending on a dark translucent surface; fades/scales in as soon as the bitmap is ready.
 */
@Composable
fun PhotoHistogramPanel(bitmap: ImageBitmap?, modifier: Modifier = Modifier, imageKey: Any? = null) {
    val histogram = rememberHistogram(bitmap, imageKey)
    AnimatedVisibility(
        visible = histogram != null,
        enter = fadeIn(tween(AppMotion.Short4, easing = AppMotion.StandardEasing)) +
            scaleIn(
                initialScale = 0.92f,
                animationSpec = tween(AppMotion.Short4, easing = AppMotion.EmphasizedDecelerateEasing),
            ),
        exit = fadeOut(tween(AppMotion.Short3)),
        modifier = modifier,
    ) {
        histogram?.let { data ->
            Surface(
                shape = AppShapes.cell,
                color = AppOverlays.panel,
                contentColor = AppOverlays.onOverlay,
                modifier = Modifier.size(AppDimens.HistogramWidth, AppDimens.HistogramHeight),
            ) {
                Canvas(
                    Modifier
                        .fillMaxSize()
                        .padding(8.dp)
                        .semantics { contentDescription = "照片直方图" },
                ) {
                    drawHistogram(data)
                }
            }
        }
    }
}

private val ChannelRed = Color(0xFFFF5A5F)
private val ChannelGreen = Color(0xFF4CD97B)
private val ChannelBlue = Color(0xFF4D8DFF)

private fun DrawScope.drawHistogram(data: HistogramData) {
    val width = size.width
    val height = size.height
    if (width <= 0f || height <= 0f) return
    val bins = HistogramData.BINS
    val stepX = width / (bins - 1).toFloat()
    val headroom = 1.dp.toPx()
    val usableHeight = (height - headroom).coerceAtLeast(1f)

    fun channelPath(values: FloatArray): Path {
        val path = Path()
        path.moveTo(0f, height)
        for (i in 0 until bins) {
            val x = i * stepX
            val y = height - values[i].coerceIn(0f, 1f) * usableHeight
            path.lineTo(x, y)
        }
        path.lineTo(width, height)
        path.close()
        return path
    }

    val channels = arrayOf(
        data.red to ChannelRed,
        data.green to ChannelGreen,
        data.blue to ChannelBlue,
    )
    for ((values, color) in channels) {
        drawPath(
            path = channelPath(values),
            color = color.copy(alpha = 0.6f),
            blendMode = BlendMode.Screen,
        )
    }
    drawLine(
        color = Color.White.copy(alpha = 0.16f),
        start = Offset(0f, height),
        end = Offset(width, height),
        strokeWidth = 0.5.dp.toPx(),
    )
}
