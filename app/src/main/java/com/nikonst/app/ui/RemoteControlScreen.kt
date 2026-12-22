package com.nikonst.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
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
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nikonst.app.MainTab
import com.nikonst.app.MainViewModel
import com.nikonst.app.connection.CameraState
import com.nikonst.app.protocol.RemotePropertyState
import com.nikonst.app.remote.RemotePhase
import com.nikonst.app.remote.RemoteUiState

/**
 * Remote-control ("遥控") tab: live view finder with tap-to-focus, shutter / AF / movie controls and
 * exposure property pickers (shooting mode, shutter, aperture, ISO, exposure compensation, white balance).
 * Live view starts when the tab becomes visible and stops when it is left.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RemoteControlScreen(vm: MainViewModel, state: CameraState, modifier: Modifier = Modifier) {
    val remote by vm.remoteState.collectAsStateWithLifecycle()
    var pickerCode by rememberSaveable { mutableStateOf<Int?>(null) }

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

    val pickerProperty = pickerCode?.let { code -> remote.properties.firstOrNull { it.code == code } }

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
            ExposurePanel(vm, remote, onPick = { pickerCode = it })
        }
    }

    if (pickerProperty != null) {
        PropertyPickerSheet(
            prop = pickerProperty,
            busy = remote.busyProperty == pickerProperty.code,
            onDismiss = { pickerCode = null },
            onPick = { value ->
                pickerCode = null
                vm.setRemoteProperty(pickerProperty.code, value)
            },
        )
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
            if (frame != null) {
                Image(
                    bitmap = frame,
                    contentDescription = "实时取景画面",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(remote.phase, remote.capturing) {
                            detectTapGestures { offset ->
                                if (live && !remote.capturing) {
                                    val w = size.width.coerceAtLeast(1).toFloat()
                                    val h = size.height.coerceAtLeast(1).toFloat()
                                    vm.tapRemoteFocus(offset.x / w, offset.y / h)
                                }
                            }
                        },
                )
            }
            remote.focusPoint?.let { pt ->
                val boxSize = 44.dp
                val x = (maxWidth * pt.x) - boxSize / 2
                val y = (maxHeight * pt.y) - boxSize / 2
                Box(
                    Modifier
                        .offset(x, y)
                        .size(boxSize)
                        .border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(6.dp)),
                )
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
private fun ExposurePanel(vm: MainViewModel, remote: RemoteUiState, onPick: (Int) -> Unit) {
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
                        PropertyRow(
                            title = prop.title,
                            value = prop.valueText,
                            writable = prop.writable,
                            busy = remote.busyProperty == prop.code,
                            enabled = remote.phase == RemotePhase.LIVE && remote.busyProperty == null &&
                                !remote.capturing && prop.choices.isNotEmpty(),
                            onClick = { onPick(prop.code) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PropertyRow(
    title: String,
    value: String,
    writable: Boolean,
    busy: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .clickable(enabled = enabled && writable) { onClick() }
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.titleMedium)
        }
        when {
            !writable -> {
                Icon(
                    Icons.Rounded.Lock,
                    contentDescription = "只读",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text("只读", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            busy -> CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.5.dp)
            enabled -> Icon(
                Icons.Rounded.ChevronRight,
                contentDescription = "调整",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PropertyPickerSheet(
    prop: RemotePropertyState,
    busy: Boolean,
    onDismiss: () -> Unit,
    onPick: (Long) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
        ) {
            Text(prop.title, style = MaterialTheme.typography.titleLarge)
            Text(
                "当前：${prop.valueText}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            if (prop.choices.isEmpty()) {
                Text(
                    "相机未提供可选值",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 440.dp)) {
                    items(prop.choices, key = { it.value }) { choice ->
                        val selected = choice.value == prop.valueRaw
                        ListItem(
                            headlineContent = { Text(choice.label) },
                            leadingContent = { RadioButton(selected = selected, onClick = null, enabled = !busy) },
                            trailingContent = if (selected) {
                                { Icon(Icons.Rounded.Check, contentDescription = "当前", tint = MaterialTheme.colorScheme.primary) }
                            } else null,
                            colors = ListItemDefaults.colors(
                                containerColor = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                            ),
                            modifier = Modifier.clickable(enabled = !busy) { onPick(choice.value) },
                        )
                    }
                }
            }
        }
    }
}
