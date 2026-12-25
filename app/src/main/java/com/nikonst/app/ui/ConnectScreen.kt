package com.nikonst.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nikonst.app.DiscoveryUiState
import com.nikonst.app.MainTab
import com.nikonst.app.MainViewModel
import com.nikonst.app.connection.CameraEndpoint
import com.nikonst.app.connection.CameraState
import com.nikonst.app.discovery.LocalSubnet
import com.nikonst.app.protocol.AccessMode
import com.nikonst.app.usb.UsbCameraDevice

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectScreen(
    vm: MainViewModel,
    state: CameraState,
    modifier: Modifier = Modifier,
) {
    // Discovery / USB hot-plug state is collected here rather than at the navigation root so scan status
    // ticks and USB broadcasts only recompose the connect page while it is visible.
    val discovery by vm.discovery.collectAsStateWithLifecycle()
    val lastEndpoint by vm.lastEndpoint.collectAsStateWithLifecycle()
    val usbCameras by vm.usbCameras.collectAsStateWithLifecycle()
    val usbPendingDeviceId by vm.usbPendingDeviceId.collectAsStateWithLifecycle()
    val usbConnected = (state as? CameraState.Connected)?.endpoint?.isUsb == true
    val usbDetected = usbCameras.isNotEmpty()
    val usbOnly = usbConnected || usbDetected
    Column(modifier.fillMaxSize().statusBarsPadding()) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 28.dp),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "连接相机",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = vm::openSettings) {
                    Icon(Icons.Rounded.Settings, contentDescription = "设置")
                }
            }
            Text(
                if (usbOnly) {
                    "USB 高速传输 · 原图快传 · 断点续传"
                } else {
                    "Wi-Fi 无线直连 · USB 高速传输 · 原图快传 · 断点续传"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(AppDimens.SectionGap))

            // MD3 fade-through between connection states (Idle → Connecting → Connected / Failed).
            AnimatedContent(
                targetState = state,
                contentKey = { it::class },
                transitionSpec = {
                    (
                        fadeIn(tween(AppMotion.Short4, delayMillis = 90, easing = AppMotion.StandardEasing)) +
                            scaleIn(
                                initialScale = 0.92f,
                                animationSpec = tween(AppMotion.Short4, delayMillis = 90, easing = AppMotion.EmphasizedDecelerateEasing),
                            )
                        ) togetherWith (
                        fadeOut(tween(90, easing = AppMotion.StandardAccelerateEasing)) +
                            scaleOut(
                                targetScale = 0.92f,
                                animationSpec = tween(90, easing = AppMotion.StandardAccelerateEasing),
                            )
                        )
                },
                label = "connectionState",
            ) { current ->
                when (current) {
                    is CameraState.Connected -> ConnectedCard(vm, current)
                    is CameraState.Connecting -> BusyCard("正在连接相机", current.message, showPairingHint = false)
                    is CameraState.Reconnecting -> BusyCard("正在重新连接", current.message, showPairingHint = false)
                    is CameraState.PairingConfirming -> BusyCard("正在完成配对", current.message, showPairingHint = true)
                    is CameraState.Failed -> FailedCard(vm, current, lastEndpoint, usbDetected)
                    else -> Unit
                }
            }

            if (state !is CameraState.Connected) {
                Spacer(Modifier.height(AppDimens.SectionGap))
                val busy = state is CameraState.Connecting || state is CameraState.Reconnecting ||
                    state is CameraState.PairingConfirming || state is CameraState.PairingRequired
                Button(
                    onClick = { vm.startScan(autoConnect = true) },
                    enabled = !busy && !discovery.scanning && !usbDetected,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(AppDimens.QuickActionHeight),
                    shape = MaterialTheme.shapes.large,
                ) {
                    if (discovery.scanning) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(AppDimens.QuickActionIcon),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                        Spacer(Modifier.width(10.dp))
                        Text("正在搜索…", style = MaterialTheme.typography.titleMedium)
                    } else {
                        Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(AppDimens.QuickActionIcon))
                        Spacer(Modifier.width(8.dp))
                        Text("搜索相机", style = MaterialTheme.typography.titleMedium)
                    }
                }
                Spacer(Modifier.height(AppDimens.ItemGap))
                OutlinedButton(
                    onClick = { vm.connectUsb(null) },
                    enabled = !busy && usbPendingDeviceId == null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(AppDimens.QuickActionHeight),
                    shape = MaterialTheme.shapes.large,
                ) {
                    if (usbPendingDeviceId != null) {
                        CircularProgressIndicator(modifier = Modifier.size(AppDimens.ButtonIcon), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("等待 USB 授权…", style = MaterialTheme.typography.titleMedium)
                    } else {
                        Icon(Icons.Rounded.Usb, contentDescription = null, modifier = Modifier.size(AppDimens.QuickActionIcon))
                        Spacer(Modifier.width(8.dp))
                        Text("USB 连接相机", style = MaterialTheme.typography.titleMedium)
                    }
                }

                if (usbCameras.isNotEmpty()) {
                    Spacer(Modifier.height(AppDimens.SectionGap))
                    SectionTitle("USB 相机", Modifier.padding(bottom = 8.dp))
                    usbCameras.forEach { device ->
                        UsbCameraCard(
                            device = device,
                            enabled = !busy && usbPendingDeviceId == null,
                            pending = usbPendingDeviceId == device.deviceId,
                            onClick = { vm.connectUsb(device.deviceId) },
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                }

                val last = lastEndpoint
                if (last != null && discovery.found.none { it.host == last.host && it.port == last.port }) {
                    Spacer(Modifier.height(AppDimens.ItemGap))
                    val lastEnabled = !busy && !usbDetected
                    val lastAccent = if (lastEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                    OutlinedCard(
                        onClick = { vm.connectFound(last) },
                        enabled = lastEnabled,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(AppDimens.QuickActionHeight),
                        shape = MaterialTheme.shapes.large,
                    ) {
                        Row(
                            Modifier
                                .fillMaxSize()
                                .padding(horizontal = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.Rounded.History,
                                contentDescription = null,
                                tint = lastAccent,
                                modifier = Modifier.size(AppDimens.QuickActionIcon),
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                "上次连接：${last.displayName ?: "相机"}",
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "快速连接",
                                style = MaterialTheme.typography.labelLarge,
                                color = lastAccent,
                            )
                        }
                    }
                }

                if (discovery.found.isNotEmpty()) {
                    Spacer(Modifier.height(AppDimens.SectionGap))
                    SectionTitle("发现的设备", Modifier.padding(bottom = 8.dp))
                    discovery.found.forEach { endpoint ->
                        FoundCameraCard(endpoint, enabled = !busy && !usbDetected) { vm.connectFound(endpoint) }
                        Spacer(Modifier.height(8.dp))
                    }
                }

                if (discovery.scanning || discovery.status.isNotBlank()) {
                    Spacer(Modifier.height(14.dp))
                    if (discovery.scanning) {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = MaterialTheme.colorScheme.surfaceVariant,
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                    Text(
                        discovery.status,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (discovery.scanning && discovery.subnets.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Row(
                            Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            discovery.subnets.forEach { subnet -> SubnetChip(subnet) }
                        }
                    }
                }

                Spacer(Modifier.height(22.dp))
                GuideCard(usbOnly = usbDetected)
            } else {
                Spacer(Modifier.height(14.dp))
                Text(
                    if (usbConnected) {
                        "提示：传输期间请保持 USB 数据线连接，并让相机保持开机。"
                    } else {
                        "提示：传输期间请保持手机连接相机 Wi-Fi（勿切回移动数据），并让相机保持开机；靠近相机可减少干扰。若相机 Wi-Fi 较慢，可改用 USB 数据线连接。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ConnectedCard(vm: MainViewModel, state: CameraState.Connected) {
    val total = state.listing.items.size
    val bytes = state.listing.totalBytes
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(AppDimens.CardPadding)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(48.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Rounded.PhotoCamera,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(state.cameraName, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        buildString {
                            append(
                                when (state.mode) {
                                    AccessMode.DIRECT -> "尼康直读模式"
                                    AccessMode.STANDARD -> "标准 PTP 模式"
                                    AccessMode.UNKNOWN -> "连接模式待刷新"
                                }
                            )
                            if (state.endpoint.isUsb) append(" · USB 连接")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                ) {
                    Text(
                        "已连接",
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            Text(
                "存储卡内 $total 个文件 · 共 ${formatBytes(bytes)}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            state.info?.let { info ->
                val fw = info.deviceVersion.takeIf { it.isNotBlank() }
                if (fw != null) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "固件 $fw · ${info.model}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = { vm.switchTab(MainTab.CAMERA) },
                    modifier = Modifier
                        .weight(1f)
                        .height(AppDimens.ButtonHeight),
                    shape = MaterialTheme.shapes.large,
                ) {
                    Icon(Icons.Rounded.PhotoLibrary, contentDescription = null, modifier = Modifier.size(AppDimens.ButtonIcon))
                    Spacer(Modifier.width(8.dp))
                    Text("进入相册")
                }
                OutlinedButton(
                    onClick = vm::disconnect,
                    modifier = Modifier.height(AppDimens.ButtonHeight),
                    shape = MaterialTheme.shapes.large,
                ) {
                    Text("断开")
                }
            }
        }
    }
}

@Composable
private fun BusyCard(title: String, message: String, showPairingHint: Boolean) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Row(
            Modifier.padding(AppDimens.CardPadding),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 3.dp)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(2.dp))
                Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (showPairingHint) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "配对过程中请保持相机停留在配对/确认画面。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun FailedCard(vm: MainViewModel, state: CameraState.Failed, lastEndpoint: CameraEndpoint?, usbDetected: Boolean) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        ),
    ) {
        Column(Modifier.padding(AppDimens.CardPadding)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.ErrorOutline, contentDescription = null)
                Spacer(Modifier.width(10.dp))
                Text("连接未完成", style = MaterialTheme.typography.titleMedium)
            }
            Spacer(Modifier.height(8.dp))
            Text(state.message, style = MaterialTheme.typography.bodyMedium)
            state.hint?.let {
                Spacer(Modifier.height(6.dp))
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.85f),
                )
            }
            if (state.retryable) {
                Spacer(Modifier.height(12.dp))
                val lastEp = vm.session.lastEndpoint ?: lastEndpoint
                val hasEndpoint = lastEp != null
                val usbLast = lastEp?.isUsb == true
                val wifiLocked = usbDetected && !usbLast
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (hasEndpoint) {
                        Button(
                            onClick = vm::retryLastOrScan,
                            enabled = !wifiLocked,
                            modifier = Modifier
                                .weight(1f)
                                .height(AppDimens.ButtonHeight),
                            shape = MaterialTheme.shapes.large,
                        ) { Text("重试连接") }
                        if (!usbLast) {
                            OutlinedButton(
                                onClick = vm::rePairFailed,
                                enabled = !wifiLocked,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(AppDimens.ButtonHeight),
                                shape = MaterialTheme.shapes.large,
                            ) { Text("重新配对") }
                        }
                    } else {
                        Button(
                            onClick = { vm.startScan(autoConnect = true) },
                            enabled = !usbDetected,
                            modifier = Modifier
                                .weight(1f)
                                .height(AppDimens.ButtonHeight),
                            shape = MaterialTheme.shapes.large,
                        ) { Text("重新搜索") }
                    }
                }
                if (hasEndpoint && !usbLast) {
                    TextButton(
                        onClick = { vm.startScan(autoConnect = true) },
                        enabled = !usbDetected,
                        modifier = Modifier.align(Alignment.End),
                    ) {
                        Text(
                            "重新搜索",
                            color = if (usbDetected) {
                                MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.38f)
                            } else {
                                MaterialTheme.colorScheme.onErrorContainer
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FoundCameraCard(endpoint: CameraEndpoint, enabled: Boolean, onClick: () -> Unit) {
    ElevatedCard(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
    ) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier.size(40.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Rounded.Router,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    endpoint.displayName ?: "发现相机",
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    sourceLabel(endpoint.source),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                "连接",
                style = MaterialTheme.typography.labelLarge,
                color = if (enabled) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                },
            )
        }
    }
}

private fun sourceLabel(source: String): String = when (source) {
    "scan" -> "Wi-Fi 扫描"
    "mdns" -> "mDNS"
    "recent" -> "上次连接"
    "usb" -> "USB 连接"
    else -> source
}

@Composable
private fun UsbCameraCard(device: UsbCameraDevice, enabled: Boolean, pending: Boolean, onClick: () -> Unit) {
    ElevatedCard(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
    ) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.size(40.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Rounded.Usb,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    device.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (pending) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                Text(
                    "等待授权…",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(
                    "USB 连接",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@Composable
private fun SubnetChip(subnet: LocalSubnet) {
    AssistChip(
        onClick = { },
        label = {
            Text(
                "${subnet.iface} · ${subnet.cidr}",
                style = MaterialTheme.typography.labelMedium,
            )
        },
    )
}

@Composable
private fun GuideCard(usbOnly: Boolean) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.padding(AppDimens.CardPadding)) {
            if (!usbOnly) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.size(34.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Rounded.PhoneAndroid,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                    }
                    Spacer(Modifier.width(10.dp))
                    Text("三步连接相机", style = MaterialTheme.typography.titleMedium)
                }
                Spacer(Modifier.height(14.dp))
                GuideStep("1", "相机开启 Wi-Fi 连接", "在相机菜单进入 连接至智能设备 → Wi-Fi 连接 → 建立 Wi-Fi 连接（与智能设备建立 Wi-Fi 连接），相机屏幕会显示 SSID 与密码。")
                GuideStep("2", "手机连接相机 Wi-Fi", "打开手机 设置 → WLAN/Wi-Fi，选择相机屏幕显示的 SSID 并输入密码。若提示“无互联网连接”，请选择保持连接。")
                GuideStep("3", "在 NikonSpeed 中点击「搜索相机」", "回到 App 并确认手机仍连接相机 Wi-Fi 后，点击「搜索相机」，App 会直接发现并连接相机。")
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 12.dp),
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(34.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Rounded.Usb,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                }
                Spacer(Modifier.width(10.dp))
                Text("USB 有线连接（更快）", style = MaterialTheme.typography.titleMedium)
            }
            Spacer(Modifier.height(10.dp))
            Text(
                "Z6II 等老机型相机 Wi-Fi 上限较低，用 USB 数据线直连通常明显更快，相册、预览、下载与本地图库功能完全一致。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            GuideStep("1", "连接数据线", "使用支持数据传输的 USB-C 数据线连接相机与手机（手机需支持 USB OTG）；部分机型需要 USB-C 转接。")
            GuideStep("2", "打开相机电源", "打开相机；若相机菜单中有「USB」或「USB 数据连接」选项，请选择「MTP/PTP」。")
            GuideStep("3", "在 App 中授权连接", "回到 NikonSpeed 点击「USB 连接相机」（或上方检测到的 USB 相机卡片），在系统弹窗中允许访问，即可浏览和下载。")
            if (!usbOnly) {
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 12.dp),
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
                Text(
                    "不同机型/固件的菜单名称略有差异。兼容「连接到计算机 / 连接到 PC」STA 模式或同一局域网：首次按弹窗输入 4 位配对码即可；相机机身热点较慢（如 Z6II 仅 2.4 GHz）时，可让相机改用该模式接入手机 5 GHz 热点，或直接使用 USB 连接。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun GuideStep(number: String, title: String, body: String) {
    Row(Modifier.padding(bottom = 12.dp)) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
            modifier = Modifier.size(26.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    number,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(2.dp))
            Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
