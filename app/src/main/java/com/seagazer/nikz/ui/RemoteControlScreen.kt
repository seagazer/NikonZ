package com.seagazer.nikz.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Exposure
import androidx.compose.material.icons.rounded.Iso
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SettingsRemote
import androidx.compose.material.icons.rounded.ShutterSpeed
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seagazer.nikz.MainTab
import com.seagazer.nikz.MainViewModel
import com.seagazer.nikz.connection.CameraState
import com.seagazer.nikz.protocol.NormalizedRect
import com.seagazer.nikz.protocol.RemoteChoice
import com.seagazer.nikz.protocol.RemotePropertyState
import com.seagazer.nikz.remote.RemotePhase
import com.seagazer.nikz.remote.RemoteUiState
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Remote-control ("遥控") tab: live view finder with tap-to-focus, shutter / AF / movie controls and
 * Lumia-style horizontal parameter dials (shooting mode, shutter, aperture, ISO, exposure compensation, white balance).
 * Live view starts when the tab becomes visible and stops when it is left.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RemoteControlScreen(vm: MainViewModel, state: CameraState, modifier: Modifier = Modifier) {
    val remote by vm.remoteState.collectAsStateWithLifecycle()
    // Live-view frames are held in their own State so 10 fps frame updates do not recompose this screen.
    val frameState = vm.remoteFrame.collectAsStateWithLifecycle()

    if (state !is CameraState.Connected) {
        Column(modifier.fillMaxSize()) {
            AppTopBar(title = "遥控拍摄")
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                EmptyState(
                    icon = Icons.Rounded.SettingsRemote,
                    title = "尚未连接相机",
                    text = "通过 Wi-Fi 或 USB 数据线连接相机后，可在这里实时取景、遥控快门并调整曝光参数。",
                    actionLabel = "去连接相机",
                    onAction = {
                        vm.switchTab(MainTab.CONNECT)
                        vm.startScan(autoConnect = true)
                    },
                )
            }
        }
        return
    }

    Column(modifier.fillMaxSize()) {
        AppTopBar(
            title = "遥控拍摄",
            subtitle = "${state.cameraName} · ${if (remote.phase == RemotePhase.LIVE) "实时取景中" else "遥控相机"}",
            actions = {
                IconButton(
                    onClick = vm::refreshRemoteProperties,
                    enabled = remote.phase == RemotePhase.LIVE && !remote.propertiesLoading,
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "刷新拍摄参数")
                }
            },
        )
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = AppDimens.PageHorizontal)
                .padding(bottom = AppDimens.PageBottom),
        ) {
            ViewfinderCard(vm, remote, frameState)
            Spacer(Modifier.height(14.dp))
            RemoteShutterRow(vm, remote)
            Spacer(Modifier.height(10.dp))
            RemoteQuickChips(vm, remote)
            Spacer(Modifier.height(14.dp))
            ExposurePanel(vm, remote)
        }
    }
}

@Composable
private fun ViewfinderCard(vm: MainViewModel, remote: RemoteUiState, frameState: State<ImageBitmap?>) {
    val live = remote.phase == RemotePhase.LIVE
    Surface(
        shape = RectangleShape,
        color = Color.Black,
        contentColor = Color.White,
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(1.5f),
    ) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val boxW = constraints.maxWidth.toFloat()
            val boxH = constraints.maxHeight.toFloat()
            // Only frame dimensions (changing rarely) are read here; the bitmap itself is read inside
            // LiveFrameImage so the overlays and the rest of the screen skip per-frame recomposition.
            val frameSize by remember { derivedStateOf { frameState.value?.let { it.width to it.height } } }
            // Displayed image rect under ContentScale.Fit: taps are normalized inside this rect only, so
            // letterbox bars of non-3:2 frames never skew the AF coordinate sent to the camera.
            val fit = remember(frameSize, constraints.maxWidth, constraints.maxHeight) {
                fitRect(boxW, boxH, frameSize?.first ?: 0, frameSize?.second ?: 0)
            }
            LiveFrameImage(vm, frameState, live, remote.capturing)
            // The camera-reported AF area (frame header readback) takes precedence so the drawn box follows
            // where the camera actually focused; the raw tap point is only a fallback for bodies/frames
            // without an AF block.
            val density = LocalDensity.current
            val cameraAf = remote.cameraAfArea
            if (frameSize != null && cameraAf != null) {
                AfBoxOverlay(cameraAf, fit)
            } else if (frameSize != null) {
                remote.focusPoint?.let { pt ->
                    val boxPx = with(density) { 44.dp.toPx() }
                    val centerX = fit.left + pt.x * fit.width
                    val centerY = fit.top + pt.y * fit.height
                    val x = (centerX - boxPx / 2f).coerceIn(fit.left, (fit.right - boxPx).coerceAtLeast(fit.left))
                    val y = (centerY - boxPx / 2f).coerceIn(fit.top, (fit.bottom - boxPx).coerceAtLeast(fit.top))
                    Box(
                        Modifier
                            .offset(with(density) { x.toDp() }, with(density) { y.toDp() })
                            .size(44.dp)
                            .border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(6.dp)),
                    )
                }
            }
            Row(
                Modifier
                    .align(Alignment.TopStart)
                    .padding(10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                when {
                    remote.recording -> ViewfinderChip("REC 录制中", AppOverlays.recording)
                    remote.countdown != null -> ViewfinderChip("自拍倒计时", MaterialTheme.colorScheme.primary)
                    remote.capturing -> ViewfinderChip("拍摄中…", MaterialTheme.colorScheme.primary)
                    live -> ViewfinderChip("实时取景", MaterialTheme.colorScheme.primary)
                }
            }
            if (remote.focusing && live) {
                Box(Modifier.align(Alignment.BottomStart).padding(10.dp)) {
                    ViewfinderChip("正在对焦…", MaterialTheme.colorScheme.primary)
                }
            }
            remote.countdown?.let { n ->
                Box(Modifier.align(Alignment.Center), contentAlignment = Alignment.Center) {
                    Surface(
                        shape = CircleShape,
                        color = AppOverlays.panel,
                        contentColor = AppOverlays.onOverlay,
                        modifier = Modifier.size(96.dp),
                    ) {
                        AnimatedContent(
                            targetState = n,
                            transitionSpec = {
                                (
                                    fadeIn(tween(durationMillis = AppMotion.Short3)) +
                                        androidx.compose.animation.scaleIn(
                                            initialScale = 0.8f,
                                            animationSpec = tween(AppMotion.Short4, easing = AppMotion.EmphasizedDecelerateEasing),
                                        )
                                    ) togetherWith fadeOut(tween(durationMillis = AppMotion.Short2))
                            },
                            label = "countdownNumber",
                        ) { number ->
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text("$number", style = MaterialTheme.typography.headlineMedium)
                            }
                        }
                    }
                }
            }
            if (!live) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(AppOverlays.viewport)
                        .padding(20.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        when (remote.phase) {
                            RemotePhase.STARTING -> {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(34.dp),
                                    strokeWidth = 3.dp,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                Spacer(Modifier.height(12.dp))
                                Text(
                                    remote.message ?: "正在开启实时取景…",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = AppOverlays.onOverlay,
                                    textAlign = TextAlign.Center,
                                )
                            }
                            RemotePhase.ERROR -> {
                                Icon(
                                    Icons.Rounded.ErrorOutline,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(34.dp),
                                )
                                Spacer(Modifier.height(10.dp))
                                Text(
                                    remote.message ?: "实时取景不可用",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = AppOverlays.onOverlay,
                                    textAlign = TextAlign.Center,
                                )
                                Spacer(Modifier.height(12.dp))
                                Button(
                                    onClick = vm::startRemoteLiveView,
                                    shape = MaterialTheme.shapes.large,
                                    modifier = Modifier.height(AppDimens.ButtonHeight),
                                ) {
                                    Text("重试")
                                }
                            }
                            else -> {
                                Text(
                                    remote.message ?: "实时取景未开启",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = AppOverlays.onOverlay,
                                    textAlign = TextAlign.Center,
                                )
                                Spacer(Modifier.height(12.dp))
                                Button(
                                    onClick = vm::startRemoteLiveView,
                                    shape = MaterialTheme.shapes.large,
                                    modifier = Modifier.height(AppDimens.ButtonHeight),
                                ) {
                                    Text("开启实时取景")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    Spacer(Modifier.height(6.dp))
    Text(
        if (live) "点击实时取景画面可移动对焦点并自动对焦" else "实时取景开启后可遥控快门、对焦与曝光参数",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** Draws the latest live-view frame; only this leaf recomposes when a new frame arrives. */
@Composable
private fun LiveFrameImage(
    vm: MainViewModel,
    frameState: State<ImageBitmap?>,
    live: Boolean,
    capturing: Boolean,
) {
    val frame = frameState.value
    if (frame == null) return
    Image(
        bitmap = frame,
        contentDescription = "实时取景画面",
        contentScale = ContentScale.Fit,
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(live, capturing, frame.width, frame.height) {
                detectTapGestures { offset ->
                    if (!live || capturing) return@detectTapGestures
                    val tap = normalizeTap(size.width.toFloat(), size.height.toFloat(), frame.width, frame.height, offset)
                    if (tap != null) vm.tapRemoteFocus(tap.x, tap.y)
                }
            },
    )
}

/** Pixel rectangle of the live-view image as drawn by ContentScale.Fit inside the fixed 3:2 frame. */
private data class FitRect(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
) {
    val right: Float get() = left + width
    val bottom: Float get() = top + height
}

private fun fitRect(boxW: Float, boxH: Float, imageW: Int, imageH: Int): FitRect {
    if (boxW <= 0f || boxH <= 0f || imageW <= 0 || imageH <= 0) {
        return FitRect(0f, 0f, boxW.coerceAtLeast(0f), boxH.coerceAtLeast(0f))
    }
    val scale = minOf(boxW / imageW, boxH / imageH)
    val w = imageW * scale
    val h = imageH * scale
    return FitRect((boxW - w) / 2f, (boxH - h) / 2f, w, h)
}

/** Normalizes a tap to the displayed image content (0..1); taps on letterbox bars return null. */
private fun normalizeTap(boxW: Float, boxH: Float, imageW: Int, imageH: Int, offset: Offset): Offset? {
    val fit = fitRect(boxW, boxH, imageW, imageH)
    if (fit.width <= 0f || fit.height <= 0f) return null
    if (offset.x < fit.left || offset.x > fit.right || offset.y < fit.top || offset.y > fit.bottom) return null
    return Offset(
        ((offset.x - fit.left) / fit.width).coerceIn(0f, 1f),
        ((offset.y - fit.top) / fit.height).coerceIn(0f, 1f),
    )
}

@Composable
private fun AfBoxOverlay(area: NormalizedRect, fit: FitRect) {
    val density = LocalDensity.current
    val minBoxPx = with(density) { 36.dp.toPx() }
    val centerX = fit.left + area.centerX * fit.width
    val centerY = fit.top + area.centerY * fit.height
    val w = (area.width * fit.width).coerceIn(minBoxPx, fit.width.coerceAtLeast(minBoxPx))
    val h = (area.height * fit.height).coerceIn(minBoxPx, fit.height.coerceAtLeast(minBoxPx))
    val x = (centerX - w / 2f).coerceIn(fit.left, (fit.right - w).coerceAtLeast(fit.left))
    val y = (centerY - h / 2f).coerceIn(fit.top, (fit.bottom - h).coerceAtLeast(fit.top))
    Box(
        Modifier
            .offset(with(density) { x.toDp() }, with(density) { y.toDp() })
            .size(with(density) { w.toDp() }, with(density) { h.toDp() })
            .border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(6.dp)),
    )
}

@Composable
private fun ViewfinderChip(text: String, dotColor: Color) {
    Surface(
        shape = AppShapes.pill,
        color = AppOverlays.chip,
        contentColor = AppOverlays.onOverlay,
    ) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
            Spacer(Modifier.width(6.dp))
            Text(text, style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun RemoteShutterRow(vm: MainViewModel, remote: RemoteUiState) {
    val live = remote.phase == RemotePhase.LIVE
    // Parameter writes are queued behind the manager's operation lock, so busyProperty must not
    // disable these controls (they would blink grey for the duration of every dial write).
    val busy = remote.capturing || remote.focusing || remote.movieBusy || remote.countdown != null
    val canShoot = live && !busy
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ControlColumn("对焦") {
            FilledTonalIconButton(
                onClick = vm::remoteAfDrive,
                enabled = live && !busy,
                modifier = Modifier.size(56.dp),
            ) {
                Icon(Icons.Rounded.CenterFocusStrong, contentDescription = "对焦")
            }
        }
        ControlColumn(if (remote.capturing) "拍摄中…" else "快门") {
            Surface(
                onClick = vm::captureRemote,
                enabled = canShoot,
                shape = CircleShape,
                color = if (canShoot) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest,
                contentColor = if (canShoot) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                border = BorderStroke(4.dp, MaterialTheme.colorScheme.surfaceContainerLow),
                modifier = Modifier.size(88.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    if (remote.capturing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(30.dp),
                            strokeWidth = 3.dp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        Icon(
                            Icons.Rounded.PhotoCamera,
                            contentDescription = "快门",
                            modifier = Modifier.size(36.dp),
                        )
                    }
                }
            }
        }
        ControlColumn(if (remote.recording) "停止" else "录制") {
            Surface(
                onClick = vm::toggleRemoteRecording,
                enabled = live && !remote.capturing && !remote.movieBusy,
                shape = CircleShape,
                color = if (remote.recording) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = if (remote.recording) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(56.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    if (remote.movieBusy) {
                        CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp)
                    } else {
                        Icon(
                            if (remote.recording) Icons.Rounded.Stop else Icons.Rounded.Videocam,
                            contentDescription = if (remote.recording) "停止录制" else "开始录制",
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ControlColumn(label: String, content: @Composable () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        content()
        Spacer(Modifier.height(5.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RemoteQuickChips(vm: MainViewModel, remote: RemoteUiState) {
    val live = remote.phase == RemotePhase.LIVE
    val timerBusy = remote.capturing || remote.countdown != null
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilterChip(
            selected = remote.shutterAutoFocus,
            onClick = vm::toggleRemoteAutoFocus,
            enabled = live && !timerBusy,
            label = { Text("快门自动对焦") },
            leadingIcon = if (remote.shutterAutoFocus) {
                { Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
            } else null,
        )
        AssistChip(
            onClick = vm::cycleRemoteSelfTimer,
            enabled = live && !timerBusy,
            label = { Text(if (remote.selfTimerSeconds == 0) "自拍: 关" else "自拍: ${remote.selfTimerSeconds}s") },
            leadingIcon = { Icon(Icons.Rounded.Timer, contentDescription = null, modifier = Modifier.size(16.dp)) },
        )
    }
}

@Composable
private fun ExposurePanel(vm: MainViewModel, remote: RemoteUiState) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = AppDimens.CardPadding, vertical = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text("拍摄参数", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                when {
                    remote.propertiesLoading -> CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.5.dp)
                    remote.phase == RemotePhase.LIVE && remote.propertiesLoaded -> {
                        TextButton(onClick = vm::refreshRemoteProperties) { Text("刷新") }
                    }
                }
            }
            when {
                remote.phase != RemotePhase.LIVE && !remote.propertiesLoading -> {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "开启实时取景后可读取并调整相机曝光参数。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                remote.propertiesLoaded && remote.properties.isEmpty() -> {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "当前相机未提供可远程调整的曝光参数（相机可能不支持或处于只读模式）。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                else -> {
                    var selectedCode by remember { mutableStateOf<Int?>(null) }
                    val selected = remote.properties.firstOrNull { it.code == selectedCode } ?: remote.properties.firstOrNull()
                    if (selected == null) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .padding(vertical = 18.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.5.dp)
                        }
                    } else {
                        val enabled = remote.phase == RemotePhase.LIVE && remote.busyProperty == null && !remote.capturing
                        Spacer(Modifier.height(8.dp))
                        ParameterDialRow(
                            properties = remote.properties,
                            selectedCode = selected.code,
                            busyCode = remote.busyProperty,
                            onSelect = { selectedCode = it },
                        )
                        Spacer(Modifier.height(6.dp))
                        AnimatedContent(
                            targetState = selected.code,
                            transitionSpec = {
                                val forward = targetState > initialState
                                val enter = fadeIn(tween(durationMillis = AppMotion.Short4, easing = AppMotion.StandardEasing)) +
                                    slideInHorizontally(
                                        tween(durationMillis = AppMotion.Medium1, easing = AppMotion.EmphasizedDecelerateEasing),
                                    ) { full -> if (forward) full / 10 else -full / 10 }
                                val exit = fadeOut(tween(durationMillis = AppMotion.Short3)) +
                                    slideOutHorizontally(
                                        tween(durationMillis = AppMotion.Short4, easing = AppMotion.StandardAccelerateEasing),
                                    ) { full -> if (forward) -full / 14 else full / 14 }
                                enter togetherWith exit
                            },
                            label = "parameterDial",
                        ) { code ->
                            val prop = remote.properties.firstOrNull { it.code == code } ?: selected
                            key(code) {
                                ParameterDial(
                                    prop = prop,
                                    busy = remote.busyProperty == code,
                                    enabled = enabled,
                                    onPick = { value -> vm.setRemoteProperty(code, value) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Horizontal row of miniature parameter knobs (one per exposure property), Lumia-camera style selection. */
@Composable
private fun ParameterDialRow(
    properties: List<RemotePropertyState>,
    selectedCode: Int,
    busyCode: Int?,
    onSelect: (Int) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        properties.forEach { prop ->
            val selected = prop.code == selectedCode
            val knobColor by animateColorAsState(
                targetValue = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
                animationSpec = tween(AppMotion.Short4, easing = AppMotion.StandardEasing),
                label = "knobContainer",
            )
            val knobBorder by animateColorAsState(
                targetValue = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
                animationSpec = tween(AppMotion.Short4, easing = AppMotion.StandardEasing),
                label = "knobBorder",
            )
            val knobIcon by animateColorAsState(
                targetValue = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                animationSpec = tween(AppMotion.Short4, easing = AppMotion.StandardEasing),
                label = "knobIcon",
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(14.dp))
                    .clickable(role = Role.Tab, onClickLabel = "选择${prop.title}") { onSelect(prop.code) }
                    .padding(vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(Modifier.size(46.dp), contentAlignment = Alignment.Center) {
                    Surface(
                        shape = CircleShape,
                        color = knobColor,
                        border = BorderStroke(if (selected) 2.dp else 1.dp, knobBorder),
                        modifier = Modifier.size(42.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            if (busyCode == prop.code) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(
                                    propertyIcon(prop.code),
                                    contentDescription = null,
                                    tint = knobIcon,
                                    modifier = Modifier.size(19.dp),
                                )
                            }
                        }
                    }
                    if (!prop.writable) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .size(16.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Rounded.Lock,
                                    contentDescription = prop.lockReason ?: "只读",
                                    modifier = Modifier.size(10.dp),
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    compactDialValue(prop),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    prop.title,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Lumia-style horizontal dial for the selected property: tick marks ride a shallow arc, the centered detent
 * shows the value under a fixed gold pointer. Drag horizontally to revolve the dial; releasing snaps to the
 * nearest detent and writes once if the choice moved. Tapping a tick jumps straight to it. Values are written
 * through [onPick] only when the dial settles on a choice that differs from the camera-reported value.
 */
@Composable
private fun ParameterDial(
    prop: RemotePropertyState,
    busy: Boolean,
    enabled: Boolean,
    onPick: (Long) -> Unit,
) {
    val rawIndex = prop.choices.indexOfFirst { it.value == prop.valueRaw }
    val choices = remember(prop.choices, prop.valueRaw, prop.valueText, rawIndex) {
        if (rawIndex >= 0 || prop.choices.isEmpty()) prop.choices
        else listOf(RemoteChoice(prop.valueRaw, prop.valueText)) + prop.choices
    }
    val currentIndex = if (rawIndex >= 0) rawIndex else 0
    val lastIndex = (choices.size - 1).coerceAtLeast(0)
    val interactive = enabled && prop.writable && choices.size > 1 && !busy
    val posState = remember(prop.code) { mutableFloatStateOf(currentIndex.toFloat().coerceIn(0f, lastIndex.toFloat())) }
    var dragging by remember(prop.code) { mutableStateOf(false) }
    var settleJob by remember(prop.code) { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()

    fun settleTo(target: Float) {
        settleJob?.cancel()
        settleJob = scope.launch {
            animate(
                initialValue = posState.floatValue,
                targetValue = target,
                animationSpec = spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow),
            ) { value, _ ->
                posState.floatValue = value
            }
        }
    }

    // Camera-reported value changed from outside (refresh, or a rejected write rolled back): re-center.
    LaunchedEffect(currentIndex, busy, choices.size) {
        if (busy || dragging) return@LaunchedEffect
        val target = currentIndex.coerceIn(0, lastIndex).toFloat()
        if (abs(posState.floatValue - target) > 0.001f) settleTo(target)
    }

    val nearest by remember(prop.code) { derivedStateOf { posState.floatValue.roundToInt() } }
    val shownIndex = nearest.coerceIn(0, lastIndex)
    val shownLabel = choices.getOrNull(shownIndex)?.label ?: prop.valueText
    val primary = MaterialTheme.colorScheme.primary
    val onSurfaceVariant = MaterialTheme.colorScheme.onSurfaceVariant
    val outlineVariant = MaterialTheme.colorScheme.outlineVariant

    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(prop.title, style = MaterialTheme.typography.labelLarge, color = onSurfaceVariant)
            Spacer(Modifier.weight(1f))
            if (busy) {
                CircularProgressIndicator(modifier = Modifier.size(13.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(6.dp))
                Text("写入中…", style = MaterialTheme.typography.labelSmall, color = onSurfaceVariant)
            } else if (!prop.writable) {
                Icon(Icons.Rounded.Lock, contentDescription = null, tint = onSurfaceVariant, modifier = Modifier.size(13.dp))
                Spacer(Modifier.width(4.dp))
                Text(
                    prop.lockReason ?: "只读",
                    style = MaterialTheme.typography.labelSmall,
                    color = onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(DIAL_HEIGHT)
                .semantics { contentDescription = "${prop.title} 当前 $shownLabel" }
                .pointerInput(interactive, choices, currentIndex, prop.valueRaw) {
                    if (!interactive) return@pointerInput
                    val slotPx = DIAL_SLOT_DRAG.toPx()
                    detectHorizontalDragGestures(
                        onDragStart = {
                            settleJob?.cancel()
                            dragging = true
                        },
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            val next = (posState.floatValue - dragAmount / slotPx).coerceIn(0f, lastIndex.toFloat())
                            posState.floatValue = next
                        },
                        onDragEnd = {
                            dragging = false
                            val target = posState.floatValue.roundToInt().coerceIn(0, lastIndex)
                            settleTo(target.toFloat())
                            val choice = choices.getOrNull(target)
                            if (target != currentIndex && choice != null && choice.value != prop.valueRaw) onPick(choice.value)
                        },
                        onDragCancel = {
                            dragging = false
                            settleTo(currentIndex.coerceIn(0, lastIndex).toFloat())
                        },
                    )
                }
                .pointerInput(interactive, choices, currentIndex, prop.valueRaw) {
                    if (!interactive) return@pointerInput
                    val radiusPx = DIAL_RADIUS.toPx()
                    val stepRad = Math.toRadians(DIAL_STEP_DEG.toDouble()).toFloat()
                    detectTapGestures { tap ->
                        val cx = size.width / 2f
                        val cy = size.height - 4.dp.toPx()
                        val dx = tap.x - cx
                        val dy = tap.y - cy
                        val dist = hypot(dx, dy)
                        if (dist < radiusPx * 0.55f || dist > radiusPx + 36.dp.toPx()) return@detectTapGestures
                        val angle = Math.atan2(dx.toDouble(), (-dy).toDouble()).toFloat()
                        if (abs(angle) > Math.toRadians(DIAL_HALF_SWEEP.toDouble())) return@detectTapGestures
                        val target = (posState.floatValue + angle / stepRad).roundToInt().coerceIn(0, lastIndex)
                        if (target != currentIndex) {
                            settleTo(target.toFloat())
                            val choice = choices.getOrNull(target)
                            if (choice != null && choice.value != prop.valueRaw) onPick(choice.value)
                        }
                    }
                },
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val cx = size.width / 2f
                val cy = size.height - 4.dp.toPx()
                val r = DIAL_RADIUS.toPx()
                val pos = posState.floatValue
                val halfSlots = DIAL_HALF_SWEEP / DIAL_STEP_DEG
                drawArc(
                    color = outlineVariant.copy(alpha = 0.55f),
                    startAngle = -90f - DIAL_HALF_SWEEP,
                    sweepAngle = DIAL_HALF_SWEEP * 2f,
                    useCenter = false,
                    topLeft = Offset(cx - r, cy - r),
                    size = Size(r * 2f, r * 2f),
                    style = Stroke(width = 1.4.dp.toPx()),
                )
                drawArc(
                    color = primary.copy(alpha = 0.9f),
                    startAngle = -90f - DIAL_STEP_DEG * 0.6f,
                    sweepAngle = DIAL_STEP_DEG * 1.2f,
                    useCenter = false,
                    topLeft = Offset(cx - r, cy - r),
                    size = Size(r * 2f, r * 2f),
                    style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round),
                )
                if (choices.isNotEmpty()) {
                    val first = floor(pos - halfSlots).toInt().coerceAtLeast(0)
                    val last = ceil(pos + halfSlots).toInt().coerceAtMost(choices.lastIndex)
                    val minorLen = 5.dp.toPx()
                    val majorLen = 9.dp.toPx()
                    val focusLen = 13.dp.toPx()
                    for (i in first..last) {
                        val delta = i - pos
                        val rad = Math.toRadians((delta * DIAL_STEP_DEG).toDouble()).toFloat()
                        val dirX = sin(rad)
                        val dirY = -cos(rad)
                        val dist = abs(delta)
                        val near = dist < 0.5f
                        val alpha = when {
                            near -> 1f
                            dist < 1.5f -> 0.78f
                            dist < 2.5f -> 0.5f
                            dist < 3.5f -> 0.34f
                            else -> 0.2f
                        }
                        val len = if (near) focusLen else majorLen * (1f - (dist.coerceAtMost(3f) / 6f))
                        drawLine(
                            color = if (near) primary else onSurfaceVariant.copy(alpha = alpha),
                            start = Offset(cx + dirX * r, cy + dirY * r),
                            end = Offset(cx + dirX * (r + len), cy + dirY * (r + len)),
                            strokeWidth = if (near) 2.6.dp.toPx() else 1.5.dp.toPx(),
                            cap = StrokeCap.Round,
                        )
                        if (i < choices.lastIndex) {
                            for (k in 1..2) {
                                val frac = i + k / 3f - pos
                                if (abs(frac) > halfSlots) continue
                                val mRad = Math.toRadians((frac * DIAL_STEP_DEG).toDouble()).toFloat()
                                val mx = sin(mRad)
                                val my = -cos(mRad)
                                drawLine(
                                    color = onSurfaceVariant.copy(alpha = 0.26f),
                                    start = Offset(cx + mx * r, cy + my * r),
                                    end = Offset(cx + mx * (r + minorLen), cy + my * (r + minorLen)),
                                    strokeWidth = 1.2.dp.toPx(),
                                    cap = StrokeCap.Round,
                                )
                            }
                        }
                    }
                }
                val apexY = cy - r
                val pointer = Path().apply {
                    moveTo(cx - 5.dp.toPx(), apexY - 24.dp.toPx())
                    lineTo(cx + 5.dp.toPx(), apexY - 24.dp.toPx())
                    lineTo(cx, apexY - 14.dp.toPx())
                    close()
                }
                drawPath(pointer, color = primary)
                drawCircle(color = primary, radius = 2.6.dp.toPx(), center = Offset(cx, apexY))
            }
            Text(
                text = shownLabel,
                style = MaterialTheme.typography.headlineSmall,
                color = if (prop.writable) primary else onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(start = 40.dp, end = 40.dp, bottom = 20.dp),
            )
        }
    }
}

private fun propertyIcon(code: Int): ImageVector = when (code) {
    0x500E -> Icons.Rounded.PhotoCamera
    0x500D -> Icons.Rounded.ShutterSpeed
    0x5007 -> Icons.Rounded.CameraAlt
    0x500F -> Icons.Rounded.Iso
    0x5010 -> Icons.Rounded.Exposure
    0x5005 -> Icons.Rounded.WbSunny
    else -> Icons.Rounded.Tune
}

/** Compact value for the small knobs: mode shows just its letter (A/P/S/M), everything else keeps its label. */
private fun compactDialValue(prop: RemotePropertyState): String {
    val text = prop.valueText
    val first = text.substringBefore(' ')
    return if (first.length <= 2 && text.contains(' ')) first else text
}

private const val DIAL_STEP_DEG = 14f
private const val DIAL_HALF_SWEEP = 60f
private val DIAL_HEIGHT = 156.dp
private val DIAL_RADIUS = 108.dp
private val DIAL_SLOT_DRAG = 26.dp
