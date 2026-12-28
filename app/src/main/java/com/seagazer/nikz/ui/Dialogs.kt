package com.seagazer.nikz.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seagazer.nikz.BuildConfig
import com.seagazer.nikz.MainViewModel
import com.seagazer.nikz.connection.CameraState
import com.seagazer.nikz.data.LocalGalleryRepository
import com.seagazer.nikz.data.ThemeMode
import com.seagazer.nikz.protocol.PairingPrompt
import kotlinx.coroutines.launch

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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(vm: MainViewModel) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val themeMode by vm.themeMode.collectAsStateWithLifecycle()
    val uriHandler = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    // Cache size and cache clearing touch the filesystem: keep them off the main thread.
    var cacheBytes by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(Unit) { cacheBytes = vm.thumbCacheBytes() }

    ModalBottomSheet(
        onDismissRequest = vm::closeSettings,
        sheetState = sheetState,
        // Sheet drag + nested scroll competes with the inner list on some devices (jitter while
        // swiping up); the fixed-height sheet only scrolls its content and closes via scrim/back/handle.
        sheetGesturesEnabled = false,
    ) {
        // Fixed sheet height with internal scrolling: a content-height sheet lets ModalBottomSheet
        // creep up over the status bar while the list scrolls, especially on shorter viewports.
        Column(
            Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.9f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 8.dp)
                .padding(bottom = 28.dp),
        ) {
            Text(
                "设置",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(horizontal = 16.dp),
            )

            SettingsSectionTitle("外观")
            SingleChoiceSegmentedButtonRow(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
            ) {
                ThemeMode.entries.forEachIndexed { index, mode ->
                    SegmentedButton(
                        selected = themeMode == mode,
                        onClick = { vm.setThemeMode(mode) },
                        shape = SegmentedButtonDefaults.itemShape(index = index, count = ThemeMode.entries.size),
                        icon = { SegmentedButtonDefaults.Icon(active = themeMode == mode) },
                        label = { Text(themeModeLabel(mode)) },
                    )
                }
            }

            SettingsSectionTitle("存储")
            ListItem(
                headlineContent = { Text("下载文件路径") },
                supportingContent = {
                    Text(
                        "内部存储/${LocalGalleryRepository.RELATIVE_DIR}",
                        fontFamily = FontFamily.Monospace,
                    )
                },
                leadingContent = { Icon(Icons.Rounded.Folder, contentDescription = null) },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            )
            ListItem(
                headlineContent = { Text("缓存管理") },
                supportingContent = { Text("缩略图缓存已占用 ${cacheBytes?.let(::formatBytes) ?: "…"}") },
                leadingContent = { Icon(Icons.Rounded.CleaningServices, contentDescription = null) },
                trailingContent = {
                    FilledTonalButton(
                        onClick = {
                            scope.launch {
                                vm.clearThumbCache()
                                cacheBytes = vm.thumbCacheBytes()
                            }
                        },
                    ) { Text("清理") }
                },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            )

            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                color = MaterialTheme.colorScheme.outlineVariant,
            )
            SettingsSectionTitle("关于")
            ListItem(
                headlineContent = {
                    Text("Z", style = MaterialTheme.typography.titleMedium)
                },
                supportingContent = { Text("版本 ${BuildConfig.VERSION_NAME}") },
                leadingContent = {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.size(40.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Rounded.PhotoCamera,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }
                },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            )
            ListItem(
                headlineContent = { Text("开发者") },
                supportingContent = { Text("seagazer") },
                leadingContent = { Icon(Icons.Rounded.Person, contentDescription = null) },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            )
            ListItem(
                headlineContent = { Text("主页") },
                supportingContent = { Text("github.com/seagazer") },
                leadingContent = { Icon(Icons.Rounded.Public, contentDescription = null) },
                trailingContent = {
                    Icon(
                        Icons.Rounded.OpenInNew,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                },
                modifier = Modifier.clickable { runCatching { uriHandler.openUri("https://github.com/seagazer") } },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            )
            ListItem(
                headlineContent = { Text("联系方式") },
                supportingContent = { Text("lifeflowon@gmail.com") },
                leadingContent = { Icon(Icons.Rounded.Email, contentDescription = null) },
                trailingContent = {
                    Icon(
                        Icons.Rounded.OpenInNew,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                },
                modifier = Modifier.clickable { runCatching { uriHandler.openUri("mailto:lifeflowon@gmail.com") } },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            )
            Text(
                "通过 PTP/IP 直连尼康相机，原图仅在手机与相机之间直接传输，不上传云端。\n\n本应用为独立第三方工具，与尼康公司无关；SnapBridge 是尼康公司的商标。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
        }
    }
}

private fun themeModeLabel(mode: ThemeMode): String = when (mode) {
    ThemeMode.SYSTEM -> "跟随系统"
    ThemeMode.LIGHT -> "浅色"
    ThemeMode.DARK -> "深色"
}

@Composable
private fun SettingsSectionTitle(text: String) {
    SectionTitle(
        text,
        Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 8.dp),
    )
}
