package com.nikonst.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nikonst.app.MainViewModel
import com.nikonst.app.connection.CameraState
import com.nikonst.app.protocol.PairingPrompt

@Composable
fun PairingDialog(vm: MainViewModel, state: CameraState) {
    val confirming = state is CameraState.PairingConfirming
    val required = state as? CameraState.PairingRequired
    val error by vm.pairingError.collectAsStateWithLifecycle()
    val prompt = required?.prompt
    var code by rememberSaveable(prompt) { mutableStateOf("") }

    fun submit() {
        when (prompt) {
            is PairingPrompt.EnterCode -> if (code.length == prompt.code.length) vm.submitPairing(code)
            is PairingPrompt.CameraConfirm -> vm.submitPairing(null)
            null -> Unit
        }
    }

    Dialog(
        onDismissRequest = { if (required != null) vm.cancelPairing() },
        properties = DialogProperties(
            dismissOnBackPress = required != null,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
        ),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .widthIn(max = 460.dp),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface,
            tonalElevation = 6.dp,
        ) {
            Column(
                Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(56.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            if (confirming) Icons.Rounded.CheckCircle else Icons.Rounded.Lock,
                            contentDescription = null,
                            modifier = Modifier.size(28.dp),
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))

                when {
                    confirming -> {
                        val message = (state as CameraState.PairingConfirming).message
                        Text("正在完成主机配对", style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                        Spacer(Modifier.height(14.dp))
                        CircularProgressIndicator(modifier = Modifier.size(34.dp), strokeWidth = 3.dp)
                        Spacer(Modifier.height(14.dp))
                        Text(
                            message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "请勿关闭相机或断开相机 Wi-Fi，配对完成后会自动连接。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(10.dp))
                        TextButton(onClick = vm::cancelPairing) { Text("取消配对") }
                    }
                    required != null && prompt is PairingPrompt.EnterCode -> {
                        Text("输入相机配对码", style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            required.cameraName,
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(
                            "首次连接需要主机配对。请输入相机屏幕上显示的 ${prompt.code.length} 位数字验证码：",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(14.dp))
                        OutlinedTextField(
                            value = code,
                            onValueChange = { input ->
                                code = input.filter { it.isDigit() }.take(prompt.code.length)
                            },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("相机验证码") },
                            placeholder = { Text("•".repeat(prompt.code.length)) },
                            singleLine = true,
                            isError = error != null,
                            supportingText = {
                                Text(error ?: "配对成功后相机会记住本机，下次无需再次输入。")
                            },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { submit() }),
                            textStyle = MaterialTheme.typography.titleLarge.copy(textAlign = TextAlign.Center),
                        )
                        Spacer(Modifier.height(14.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            TextButton(
                                onClick = vm::cancelPairing,
                                modifier = Modifier.weight(1f),
                            ) { Text("取消") }
                            Button(
                                onClick = { submit() },
                                enabled = code.length == prompt.code.length,
                                modifier = Modifier.weight(1.4f),
                            ) { Text("确认配对") }
                        }
                    }
                    required != null && prompt is PairingPrompt.CameraConfirm -> {
                        Text("在相机上确认配对", style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            required.cameraName,
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.height(12.dp))
                        prompt.text?.takeIf { it.isNotBlank() }?.let { cameraText ->
                            Surface(
                                shape = MaterialTheme.shapes.medium,
                                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                            ) {
                                Text(
                                    cameraText,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontFamily = FontFamily.Monospace,
                                    textAlign = TextAlign.Center,
                                )
                            }
                            Spacer(Modifier.height(10.dp))
                        }
                        Text(
                            "相机要求在本机上确认。请在相机屏幕上确认允许本机连接，然后点击下方按钮。相机应用配置约需 9 秒，请保持相机开机。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(18.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            TextButton(
                                onClick = vm::cancelPairing,
                                modifier = Modifier.weight(1f),
                            ) { Text("取消") }
                            Button(
                                onClick = { submit() },
                                modifier = Modifier.weight(1.4f),
                            ) { Text("我已在相机确认") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ManualIpDialog(vm: MainViewModel) {
    val error by vm.manualIpError.collectAsStateWithLifecycle()
    val suggestion = remember { vm.lastEndpoint.value?.host ?: "192.168.1.1" }
    var host by rememberSaveable { mutableStateOf(suggestion) }
    var port by rememberSaveable { mutableStateOf("15740") }

    AlertDialog(
        onDismissRequest = vm::closeManualIpDialog,
        icon = { Icon(Icons.Rounded.Router, contentDescription = null) },
        title = { Text("手动输入相机 IP") },
        text = {
            Column {
                Text(
                    "输入相机在 Wi-Fi 中的 IPv4 地址。手机连接相机自身 Wi-Fi 时常见为 192.168.1.1；也可在相机的网络设置/连接信息中查看。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(14.dp))
                OutlinedTextField(
                    value = host,
                    onValueChange = { host = it.trim() },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("相机 IP 地址") },
                    placeholder = { Text("例如 192.168.1.1") },
                    singleLine = true,
                    isError = error != null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = port,
                    onValueChange = { port = it.filter { ch -> ch.isDigit() }.take(5) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("PTP/IP 端口") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { vm.submitManualIp(host, port) }),
                )
                if (error != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(error!!, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { vm.submitManualIp(host, port) }) { Text("连接") }
        },
        dismissButton = {
            TextButton(onClick = vm::closeManualIpDialog) { Text("取消") }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(vm: MainViewModel) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var hostName by rememberSaveable { mutableStateOf(vm.hostName()) }
    var confirmReset by remember { mutableStateOf(false) }
    var cacheBytes by remember { mutableStateOf(vm.thumbCacheBytes()) }

    ModalBottomSheet(
        onDismissRequest = vm::closeSettings,
        sheetState = sheetState,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 30.dp),
        ) {
            Text("设置", style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = hostName,
                    onValueChange = { hostName = it.take(24) },
                    modifier = Modifier.weight(1f),
                    label = { Text("本机名称") },
                    supportingText = { Text("显示在相机的配对/连接列表中，下次连接生效") },
                    singleLine = true,
                )
                Spacer(Modifier.width(10.dp))
                FilledTonalButton(
                    onClick = {
                        vm.updateHostName(hostName)
                        hostName = vm.hostName()
                    },
                    modifier = Modifier.padding(bottom = 20.dp),
                ) { Text("保存") }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "配对与连接",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(vertical = 6.dp),
            )
            SettingsRow(
                title = "本机配对身份 (GUID)",
                subtitle = vm.hostGuidHex(),
                monoSubtitle = true,
                actionLabel = "重置",
                onAction = { confirmReset = true },
            )
            SettingsRow(
                title = "连接方式",
                subtitle = "主路径：相机 Wi-Fi（相机 AP，标准 PTP）· 兼容：手机热点/局域网 STA + 直读与主机配对",
            )
            SettingsRow(
                title = "相机热点速度",
                subtitle = "Z6II 机身热点仅 2.4 GHz，实测约 2 MB/s；如需更快，可让相机改用「连接到计算机 / 连接到 PC」接入手机 5 GHz 热点（兼容模式）",
            )
            SettingsRow(
                title = "下载位置",
                subtitle = "系统图库 · Pictures/NikonST",
            )
            SettingsRow(
                title = "传输策略",
                subtitle = "自动识别：尼康直读 0x9431（8 MB 分段）或标准 PTP 0x101B/0x1009 · 失败降级 · 断点续传 · 断线重连",
            )
            SettingsRow(
                title = "缩略图缓存",
                subtitle = "已占用 ${formatBytes(cacheBytes)}",
                actionLabel = "清理",
                onAction = {
                    vm.clearThumbCache()
                    cacheBytes = vm.thumbCacheBytes()
                },
            )
            HorizontalDivider(Modifier.padding(vertical = 12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text("NikonST 1.0.0", style = MaterialTheme.typography.titleSmall)
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "通过 PTP/IP 直连尼康相机：主路径为手机连接相机 Wi-Fi（相机 AP，标准 PTP 对象模式）；同时兼容手机热点 / 同一局域网下「连接到计算机 / 连接到 PC」STA 直读模式。所有照片均在本机与相机之间直接传输，不上传云端。\n\n本应用为独立第三方工具，与尼康公司无关；SnapBridge 是尼康公司的商标。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text("重置配对身份？") },
            text = { Text("将生成新的主机 GUID 并忘记已配对的相机。相机上的旧主机配置也需要在相机菜单中删除并重新创建，之后才能重新配对。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmReset = false
                        vm.resetHostIdentity()
                    },
                ) { Text("重置", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmReset = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun SettingsRow(
    title: String,
    subtitle: String,
    monoSubtitle: Boolean = false,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(2.dp))
            Text(
                subtitle,
                style = if (monoSubtitle) MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace) else MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.width(10.dp))
            TextButton(onClick = onAction) { Text(actionLabel) }
        }
    }
}
