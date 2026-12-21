package com.nikonst.app.ui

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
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
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nikonst.app.DiscoveryUiState
import com.nikonst.app.MainTab
import com.nikonst.app.MainViewModel
import com.nikonst.app.connection.CameraEndpoint
import com.nikonst.app.connection.CameraState
import com.nikonst.app.discovery.LocalSubnet
import com.nikonst.app.protocol.AccessMode

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectScreen(
    vm: MainViewModel,
    state: CameraState,
    discovery: DiscoveryUiState,
    lastEndpoint: CameraEndpoint?,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("连接相机", fontWeight = FontWeight.SemiBold) },
            actions = {
                IconButton(onClick = vm::openSettings) {
                    Icon(Icons.Rounded.Settings, contentDescription = "设置")
                }
            },
        )
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 28.dp),
        ) {
            Text(
                "让手机连接相机 Wi-Fi",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "相机直连 · 原图快传 · 断点续传",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(18.dp))

            when (state) {
                is CameraState.Connected -> ConnectedCard(vm, state)
                is CameraState.Connecting -> BusyCard("正在连接相机", state.message, showPairingHint = false)
                is CameraState.Reconnecting -> BusyCard("正在重新连接", state.message, showPairingHint = false)
                is CameraState.PairingConfirming -> BusyCard("正在完成配对", state.message, showPairingHint = true)
                is CameraState.Failed -> FailedCard(vm, state, lastEndpoint)
                else -> Unit
            }

            if (state !is CameraState.Connected) {
                Spacer(Modifier.height(18.dp))
                val busy = state is CameraState.Connecting || state is CameraState.Reconnecting ||
                    state is CameraState.PairingConfirming || state is CameraState.PairingRequired
                Button(
                    onClick = { vm.startScan(autoConnect = true) },
                    enabled = !busy && !discovery.scanning,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp),
                    shape = MaterialTheme.shapes.large,
                ) {
                    if (discovery.scanning) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                        Spacer(Modifier.width(10.dp))
                        Text("正在搜索…", style = MaterialTheme.typography.titleMedium)
                    } else {
                        Icon(Icons.Rounded.Search, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("搜索相机", style = MaterialTheme.typography.titleMedium)
                    }
                }
                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = vm::openManualIpDialog,
                    enabled = !busy,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    shape = MaterialTheme.shapes.large,
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("手动输入相机 IP")
                }

                if (lastEndpoint != null && discovery.found.none { it.host == lastEndpoint.host && it.port == lastEndpoint.port }) {
                    Spacer(Modifier.height(12.dp))
                    OutlinedCard(
                        onClick = { vm.connectFound(lastEndpoint) },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.large,
                    ) {
                        Row(
                            Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "上次连接：${lastEndpoint.displayName ?: lastEndpoint.host}",
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    "${lastEndpoint.host}:${lastEndpoint.port}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Text(
                                "快速连接",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }

                if (discovery.found.isNotEmpty()) {
                    Spacer(Modifier.height(18.dp))
                    Text("发现的设备", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(8.dp))
                    discovery.found.forEach { endpoint ->
                        FoundCameraCard(endpoint, enabled = !busy) { vm.connectFound(endpoint) }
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
                GuideCard()
            } else {
                Spacer(Modifier.height(16.dp))
                Text(
                    "提示：传输期间请保持手机连接相机 Wi-Fi（勿切回移动数据），并让相机保持开机；靠近相机可减少干扰。",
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
        Column(Modifier.padding(18.dp)) {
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
                            append(" · ").append(state.endpoint.host)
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
                        .height(46.dp),
                    shape = MaterialTheme.shapes.large,
                ) {
                    Icon(Icons.Rounded.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("进入相册")
                }
                OutlinedButton(
                    onClick = vm::disconnect,
                    modifier = Modifier.height(46.dp),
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
            Modifier.padding(18.dp),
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
private fun FailedCard(vm: MainViewModel, state: CameraState.Failed, lastEndpoint: CameraEndpoint?) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        ),
    ) {
        Column(Modifier.padding(18.dp)) {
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
                val hasEndpoint = vm.session.lastEndpoint != null || lastEndpoint != null
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (hasEndpoint) {
                        Button(
                            onClick = vm::retryLastOrScan,
                            modifier = Modifier.weight(1f),
                            shape = MaterialTheme.shapes.large,
                        ) { Text("重试连接") }
                        OutlinedButton(
                            onClick = vm::rePairFailed,
                            modifier = Modifier.weight(1f),
                            shape = MaterialTheme.shapes.large,
                        ) { Text("重新配对") }
                    } else {
                        Button(
                            onClick = { vm.startScan(autoConnect = true) },
                            modifier = Modifier.weight(1f),
                            shape = MaterialTheme.shapes.large,
                        ) { Text("重新搜索") }
                    }
                }
                if (hasEndpoint) {
                    TextButton(
                        onClick = { vm.startScan(autoConnect = true) },
                        modifier = Modifier.align(Alignment.End),
                    ) { Text("重新搜索", color = MaterialTheme.colorScheme.onErrorContainer) }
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
                    "IP ${endpoint.host}:${endpoint.port} · ${sourceLabel(endpoint.source)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                "连接",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

private fun sourceLabel(source: String): String = when (source) {
    "scan" -> "Wi-Fi 扫描"
    "mdns" -> "mDNS"
    "manual" -> "手动输入"
    "recent" -> "上次连接"
    else -> source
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
private fun GuideCard() {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.padding(18.dp)) {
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
            GuideStep("3", "打开 NikonSpeed 自动连接", "回到本 App 会自动发现并连接相机（常见地址 192.168.1.1:15740）。若未自动发现，点击「搜索相机」或手动输入该 IP。")
            HorizontalDivider(
                modifier = Modifier.padding(vertical = 12.dp),
                color = MaterialTheme.colorScheme.outlineVariant,
            )
            Text(
                "不同机型/固件的菜单名称略有差异。兼容「连接到计算机 / 连接到 PC」STA 模式或同一局域网：首次按弹窗输入 4 位配对码即可；相机机身热点较慢（如 Z6II 仅 2.4 GHz）时，可让相机改用该模式接入手机 5 GHz 热点以提升速度。若找不到相机，可手动输入其 IP 地址。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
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
