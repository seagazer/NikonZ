package com.nikonst.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SettingsRemote
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nikonst.app.MainTab
import com.nikonst.app.MainViewModel
import com.nikonst.app.connection.CameraState
import com.nikonst.app.protocol.NormalizedRect
import com.nikonst.app.protocol.RemoteChoice
import com.nikonst.app.protocol.RemotePropertyState
import com.nikonst.app.remote.RemotePhase
import com.nikonst.app.remote.RemoteUiState
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Remote-control ("遥控") tab: live view finder with tap-to-focus, shutter / AF / movie controls and
 * inline exposure wheels (shooting mode, shutter, aperture, ISO, exposure compensation, white balance).
 * Live view starts when the tab becomes visible and stops when it is left.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RemoteControlScreen(vm: MainViewModel, state: CameraState, modifier: Modifier = Modifier) {
    val remote by vm.remoteState.collectAsStateWithLifecycle()

    if (state !is CameraState.Connected) {
        Column(modifier.fillMaxSize()) {
            TopAppBar(title = { Text("遥控拍摄", fontWeight = FontWeight.SemiBold) })
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                EmptyState(
                    icon = Icons.Rounded.SettingsRemote,
                    title = "尚未连接相机",
                    text = "连接相机 Wi-Fi（或 USB 数据线）后，可在这里实时取景、遥控快门并调整曝光参数。",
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
        TopAppBar(
            title = {
                Column {
                    Text("遥控拍摄", fontWeight = FontWeight.SemiBold)
                    Text(
                        "${state.cameraName} · ${if (remote.phase == RemotePhase.LIVE) "实时取景中" else "遥控相机"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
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
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
        ) {
            ViewfinderCard(vm, remote)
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
private fun ViewfinderCard(vm: MainViewModel, remote: RemoteUiState) {
    val live = remote.phase == RemotePhase.LIVE
    Surface(
        shape = MaterialTheme.shapes.large,
        color = Color.Black,
        contentColor = Color.White,
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(1.5f),
    ) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val frame = remote.frame
            val boxW = constraints.maxWidth.toFloat()
            val boxH = constraints.maxHeight.toFloat()
            // Displayed image rect under ContentScale.Fit: taps are normalized inside this rect only, so
            // letterbox bars of non-3:2 frames never skew the AF coordinate sent to the camera.
            val fit = remember(frame?.width, frame?.height, constraints.maxWidth, constraints.maxHeight) {
                fitRect(boxW, boxH, frame?.width ?: 0, frame?.height ?: 0)
            }
            if (frame != null) {
                Image(
                    bitmap = frame,
                    contentDescription = "实时取景画面",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(live, remote.capturing, frame.width, frame.height) {
                            detectTapGestures { offset ->
                                if (!live || remote.capturing) return@detectTapGestures
                                val tap = normalizeTap(size.width.toFloat(), size.height.toFloat(), frame.width, frame.height, offset)
                                if (tap != null) vm.tapRemoteFocus(tap.x, tap.y)
                            }
                        },
                )
            }
            // The camera-reported AF area (frame header readback) takes precedence so the drawn box follows
            // where the camera actually focused; the raw tap point is only a fallback for bodies/frames
            // without an AF block.
            val density = LocalDensity.current
            val cameraAf = remote.cameraAfArea
            if (frame != null && cameraAf != null) {
                AfBoxOverlay(cameraAf, fit)
            } else if (frame != null) {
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
                    remote.recording -> ViewfinderChip("REC 录制中", Color(0xFFE53935))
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
                        color = Color.Black.copy(alpha = 0.62f),
                        contentColor = Color.White,
                        modifier = Modifier.size(96.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text("$n", style = MaterialTheme.typography.headlineMedium)
                        }
                    }
                }
            }
            if (!live) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.72f))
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
                                    color = Color.White,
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
                                    color = Color.White,
                                    textAlign = TextAlign.Center,
                                )
                                Spacer(Modifier.height(12.dp))
                                Button(onClick = vm::startRemoteLiveView, shape = MaterialTheme.shapes.large) {
                                    Text("重试")
                                }
                            }
                            else -> {
                                Text(
                                    remote.message ?: "实时取景未开启",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Color.White,
                                    textAlign = TextAlign.Center,
                                )
                                Spacer(Modifier.height(12.dp))
                                Button(onClick = vm::startRemoteLiveView, shape = MaterialTheme.shapes.large) {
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
        shape = RoundedCornerShape(50),
        color = Color.Black.copy(alpha = 0.55f),
        contentColor = Color.White,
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
    val busy = remote.capturing || remote.focusing || remote.movieBusy ||
        remote.busyProperty != null || remote.countdown != null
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
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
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
                    Text(
                        "开启实时取景后可读取并调整相机曝光参数。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                remote.propertiesLoaded && remote.properties.isEmpty() -> {
                    Text(
                        "当前相机未提供可远程调整的曝光参数（相机可能不支持或处于只读模式）。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                else -> {
                    remote.properties.forEachIndexed { index, prop ->
                        if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        key(prop.code) {
                            PropertyWheelRow(
                                prop = prop,
                                busy = remote.busyProperty == prop.code,
                                enabled = remote.phase == RemotePhase.LIVE && remote.busyProperty == null &&
                                    !remote.capturing,
                                onPick = { value -> vm.setRemoteProperty(prop.code, value) },
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * One exposure parameter row: title on the left, inline horizontal wheel on the right. Swiping the wheel
 * left/right centers a choice; the value is written to the camera once the wheel settles on a new choice
 * (read-only properties keep the lock label). A camera value outside the reported choices is shown as a
 * synthetic first wheel entry so the wheel still reflects the real current value.
 */
@Composable
private fun PropertyWheelRow(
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
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            prop.title,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(64.dp),
        )
        if (prop.writable && choices.isNotEmpty()) {
            Box(Modifier.weight(1f)) {
                ParameterWheel(
                    choices = choices,
                    currentIndex = currentIndex,
                    currentValue = prop.valueRaw,
                    enabled = enabled,
                    busy = busy,
                    onPick = onPick,
                )
                if (busy) {
                    CircularProgressIndicator(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .padding(end = 4.dp)
                            .size(16.dp),
                        strokeWidth = 2.dp,
                    )
                }
            }
        } else {
            Text(
                prop.valueText,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 10.dp),
            )
            if (!prop.writable) {
                Icon(
                    Icons.Rounded.Lock,
                    contentDescription = "只读",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text("只读", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/**
 * Inline horizontal wheel picker: fixed-width choices with the centered one highlighted; fling snaps to the
 * center. [onPick] fires only when scrolling settles on a choice whose value differs from [currentValue],
 * and the wheel re-centers when the camera-reported value changes from outside (refresh / rollback).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ParameterWheel(
    choices: List<RemoteChoice>,
    currentIndex: Int,
    currentValue: Long,
    enabled: Boolean,
    busy: Boolean,
    onPick: (Long) -> Unit,
) {
    val itemWidth = 104.dp
    val density = LocalDensity.current
    val itemWidthPx = with(density) { itemWidth.roundToPx() }
    val state = rememberLazyListState(
        initialFirstVisibleItemIndex = (currentIndex - 1).coerceAtLeast(0),
        initialFirstVisibleItemScrollOffset = if (currentIndex > 0) itemWidthPx else 0,
    )
    var viewportWidthPx by remember { mutableIntStateOf(0) }
    val centeredIndex by remember { derivedStateOf { state.centeredIndex(viewportWidthPx, itemWidthPx) } }
    val interactive = enabled && !busy
    val interactiveState by rememberUpdatedState(interactive)
    val currentValueState by rememberUpdatedState(currentValue)
    val choicesState by rememberUpdatedState(choices)
    val onPickState by rememberUpdatedState(onPick)
    val scope = rememberCoroutineScope()

    fun offsetFor(index: Int): Pair<Int, Int> =
        if (index > 0) (index - 1) to itemWidthPx else 0 to 0

    // Camera-reported value changed from outside (refresh, or a rejected write rolled back): re-center.
    LaunchedEffect(currentIndex, viewportWidthPx, busy) {
        if (busy || viewportWidthPx <= 0 || state.isScrollInProgress) return@LaunchedEffect
        val centered = state.centeredIndex(viewportWidthPx, itemWidthPx)
        if (centered != null && centered != currentIndex) {
            val (first, offset) = offsetFor(currentIndex)
            state.animateScrollToItem(first, offset)
        }
    }
    LaunchedEffect(state) {
        snapshotFlow { state.isScrollInProgress }.collect { scrolling ->
            if (scrolling) return@collect
            if (viewportWidthPx <= 0 || !interactiveState) return@collect
            val idx = state.centeredIndex(viewportWidthPx, itemWidthPx) ?: return@collect
            val choice = choicesState.getOrNull(idx) ?: return@collect
            if (choice.value != currentValueState) onPickState(choice.value)
        }
    }

    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .height(52.dp)
            .onSizeChanged { viewportWidthPx = it.width },
    ) {
        val sidePadding = ((maxWidth - itemWidth) / 2).coerceAtLeast(0.dp)
        LazyRow(
            state = state,
            userScrollEnabled = interactive,
            flingBehavior = rememberSnapFlingBehavior(state),
            contentPadding = PaddingValues(horizontal = sidePadding),
            modifier = Modifier.fillMaxSize(),
        ) {
            itemsIndexed(choices, key = { _, choice -> choice.value }) { index, choice ->
                val selected = index == centeredIndex
                Box(
                    Modifier
                        .width(itemWidth)
                        .fillParentMaxHeight()
                        .clickable(enabled = interactive) {
                            scope.launch {
                                val (first, offset) = offsetFor(index)
                                state.animateScrollToItem(first, offset)
                            }
                        }
                        .padding(horizontal = 3.dp, vertical = 5.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = if (selected) MaterialTheme.colorScheme.surfaceContainerHighest else Color.Transparent,
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        Box(Modifier.padding(horizontal = 4.dp), contentAlignment = Alignment.Center) {
                            Text(
                                choice.label,
                                style = if (selected) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium,
                                color = if (selected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f)
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * The wheel item centered in the viewport. LazyList item offsets are relative to the content start
 * (after content padding), so with symmetric center padding the centered item sits at offset 0 and
 * its center is at [itemWidthPx] / 2 in content coordinates.
 */
private fun LazyListState.centeredIndex(viewportWidthPx: Int, itemWidthPx: Int): Int? {
    if (viewportWidthPx <= 0) return null
    val target = itemWidthPx / 2f
    return layoutInfo.visibleItemsInfo.minByOrNull { abs(it.offset + it.size / 2f - target) }?.index
}
