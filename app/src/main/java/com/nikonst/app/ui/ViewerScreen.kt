package com.nikonst.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nikonst.app.CameraViewerState
import com.nikonst.app.LocalViewerState
import com.nikonst.app.MainTab
import com.nikonst.app.MainViewModel
import com.nikonst.app.data.LocalMedia
import com.nikonst.app.ViewerState
import com.nikonst.app.protocol.CameraMedia
import com.nikonst.app.protocol.MediaKind
import com.nikonst.app.transfer.TransferEngine
import com.nikonst.app.transfer.TransferStatus
import com.nikonst.app.transfer.TransferTask
import kotlin.math.roundToInt

@Composable
fun ViewerScreen(vm: MainViewModel, viewer: ViewerState, modifier: Modifier = Modifier) {
    when (viewer) {
        is ViewerState.Camera -> CameraViewer(vm, viewer.state, modifier)
        is ViewerState.Local -> LocalViewer(vm, viewer.state, modifier)
    }
}

@Composable
private fun CameraViewer(vm: MainViewModel, state: CameraViewerState, modifier: Modifier = Modifier) {
    val snapshot by vm.transferSnapshot.collectAsStateWithLifecycle()
    val completedIds by vm.completedIds.collectAsStateWithLifecycle()
    val localMedia by vm.localMedia.collectAsStateWithLifecycle()
    val current = state.current
    val taskId = TransferEngine.taskId(state.cameraKey, current)
    val task = snapshot.tasks.firstOrNull { it.id == taskId }
    val downloaded = taskId in completedIds || localMedia.any { vm.matchesMedia(it, current) }

    ViewerScaffold(
        vm = vm,
        title = current.fileName,
        indexText = "${state.index + 1} / ${state.items.size}",
        hasPrev = state.index > 0,
        hasNext = state.index < state.items.lastIndex,
        modifier = modifier,
    ) {
        ZoomablePreview(
            bitmap = state.preview,
            loading = state.loading,
            itemKey = "${state.cameraKey}:${current.handle}:${current.size}",
            description = "相机照片 ${current.fileName}",
        )
    }

    Box(Modifier.fillMaxSize()) {
        Surface(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth(),
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(top = 18.dp, bottom = 16.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        current.fileName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(formatBytes(current.size), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                }
                Spacer(Modifier.height(8.dp))
                InfoPills(
                    listOfNotNull(
                        when (current.kind) {
                            MediaKind.RAW -> "RAW 原片"
                            MediaKind.VIDEO -> "视频"
                            MediaKind.OTHER -> "文件"
                            MediaKind.PHOTO -> "JPEG 照片"
                        },
                        formatDateTime(current.captureTimeMillis).takeIf { it != "时间未知" },
                        formatDimensions(current.width, current.height).takeIf { it.isNotBlank() },
                    )
                )
                Spacer(Modifier.height(14.dp))
                CameraViewerActions(vm, state, current, task, downloaded)
            }
        }
    }
}

@Composable
private fun CameraViewerActions(
    vm: MainViewModel,
    state: CameraViewerState,
    current: CameraMedia,
    task: TransferTask?,
    downloaded: Boolean,
) {
    when {
        task != null && (task.isActive || task.status == TransferStatus.QUEUED) -> {
            val label = when (task.status) {
                TransferStatus.QUEUED -> "排队中…"
                TransferStatus.PREPARING -> "正在准备下载…"
                TransferStatus.RETRYING -> task.error ?: "正在重连并续传…"
                TransferStatus.PUBLISHING -> "正在保存到系统图库…"
                else -> "下载中 ${(task.progress * 100).roundToInt()}% · ${formatSpeed(task.speedBps)}"
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${(task.progress * 100).roundToInt()}%", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { task.progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp),
            )
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "${formatBytes(task.bytesDone)} / ${formatBytes(task.totalBytes)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { vm.cancelTask(task.id) }) { Text("取消下载") }
                TextButton(onClick = { vm.closeViewer(); vm.switchTab(MainTab.TRANSFER) }) { Text("传输队列") }
            }
        }
        task != null && (task.status == TransferStatus.FAILED || task.status == TransferStatus.CANCELLED) && !downloaded -> {
            Text(
                task.error ?: "下载已取消，已下载的部分会保留，可继续续传",
                style = MaterialTheme.typography.bodySmall,
                color = if (task.status == TransferStatus.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = { vm.retryTask(task.id) },
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp),
                    shape = MaterialTheme.shapes.large,
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (task.bytesDone > 0) "继续下载" else "重试下载")
                }
                OutlinedButton(
                    onClick = { vm.closeViewer(); vm.switchTab(MainTab.TRANSFER) },
                    modifier = Modifier.height(48.dp),
                    shape = MaterialTheme.shapes.large,
                ) { Text("传输队列") }
            }
        }
        downloaded -> {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("已保存到本地图库", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            }
            Spacer(Modifier.height(10.dp))
            FilledTonalButton(
                onClick = { vm.openLocalCopyOf(current) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
                shape = MaterialTheme.shapes.large,
            ) {
                Icon(Icons.Rounded.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("查看本地原图")
            }
        }
        else -> {
            Button(
                onClick = { vm.downloadSingle(current) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                shape = MaterialTheme.shapes.large,
            ) {
                Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text("下载原图 (${formatBytes(current.size)})", style = MaterialTheme.typography.titleMedium)
            }
            if (current.kind == MediaKind.RAW) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "预览为机身内嵌 JPEG；下载将得到原始 NEF 文件。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun LocalViewer(vm: MainViewModel, state: LocalViewerState, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val current = state.current
    var confirmDelete by remember { mutableStateOf(false) }

    ViewerScaffold(
        vm = vm,
        title = current.displayName,
        indexText = "${state.index + 1} / ${state.items.size}",
        hasPrev = state.index > 0,
        hasNext = state.index < state.items.lastIndex,
        modifier = modifier,
    ) {
        ZoomablePreview(
            bitmap = state.preview,
            loading = state.loading,
            itemKey = "local:${current.id}",
            description = "本地照片 ${current.displayName}",
        )
    }

    Box(Modifier.fillMaxSize()) {
        Surface(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth(),
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(top = 18.dp, bottom = 16.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        current.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(formatBytes(current.size), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                }
                Spacer(Modifier.height(8.dp))
                InfoPills(
                    listOfNotNull(
                        when {
                            current.isVideo -> "视频"
                            current.isRaw -> "RAW 原片"
                            else -> "照片"
                        },
                        formatDateTime(current.dateMillis),
                        formatDimensions(current.width, current.height).takeIf { it.isNotBlank() },
                        "Pictures/NikonST",
                    )
                )
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { runCatching { context.startActivity(vm.viewIntentFor(current)) } },
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                        shape = MaterialTheme.shapes.large,
                    ) {
                        Icon(Icons.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("打开")
                    }
                    FilledTonalButton(
                        onClick = { runCatching { context.startActivity(vm.shareIntentFor(current)) } },
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                        shape = MaterialTheme.shapes.large,
                    ) {
                        Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("分享")
                    }
                    OutlinedButton(
                        onClick = { confirmDelete = true },
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                        shape = MaterialTheme.shapes.large,
                    ) {
                        Icon(Icons.Rounded.Delete, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("删除")
                    }
                }
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("删除本地文件？") },
            text = { Text("将从手机图库中删除 ${current.displayName}。相机存储卡中的原文件不受影响。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDelete = false
                        vm.deleteLocal(current)
                    },
                ) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun ViewerScaffold(
    vm: MainViewModel,
    title: String,
    indexText: String,
    hasPrev: Boolean,
    hasNext: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Box(
        modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        content()
        Row(
            Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = vm::closeViewer) {
                Icon(
                    Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "返回",
                    tint = Color.White,
                )
            }
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    indexText,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.72f),
                )
            }
            Spacer(Modifier.width(48.dp))
        }
        if (hasPrev) {
            Surface(
                shape = CircleShape,
                color = Color.Black.copy(alpha = 0.45f),
                contentColor = Color.White,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 8.dp),
            ) {
                IconButton(onClick = vm::viewerPrev) {
                    Icon(Icons.Rounded.ChevronLeft, contentDescription = "上一张")
                }
            }
        }
        if (hasNext) {
            Surface(
                shape = CircleShape,
                color = Color.Black.copy(alpha = 0.45f),
                contentColor = Color.White,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 8.dp),
            ) {
                IconButton(onClick = vm::viewerNext) {
                    Icon(Icons.Rounded.ChevronRight, contentDescription = "下一张")
                }
            }
        }
    }
}

@Composable
private fun ZoomablePreview(
    bitmap: ImageBitmap?,
    loading: Boolean,
    itemKey: String,
    description: String,
) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    LaunchedEffect(itemKey) {
        scale = 1f
        offset = Offset.Zero
    }
    val transformState = rememberTransformableState { zoomChange, panChange, _ ->
        val newScale = (scale * zoomChange).coerceIn(1f, 5f)
        val maxPan = 700f * (newScale - 1f)
        offset = if (newScale > 1f) {
            Offset(
                (offset.x + panChange.x).coerceIn(-maxPan, maxPan),
                (offset.y + panChange.y).coerceIn(-maxPan, maxPan),
            )
        } else Offset.Zero
        scale = newScale
    }
    Box(
        Modifier
            .fillMaxSize()
            .padding(top = 64.dp, bottom = 176.dp, start = 8.dp, end = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = description,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                    }
                    .transformable(transformState),
            )
        } else if (loading) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.height(12.dp))
                Text("正在加载预览…", style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.75f))
            }
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    Icons.Rounded.Image,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.4f),
                    modifier = Modifier.size(64.dp),
                )
                Spacer(Modifier.height(10.dp))
                Text("暂时无法生成预览", style = MaterialTheme.typography.titleSmall, color = Color.White.copy(alpha = 0.85f))
                Text("仍可下载原文件后用系统应用查看", style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.6f))
            }
        }
    }
}

@Composable
private fun InfoPills(items: List<String>) {
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        items.forEach { item ->
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            ) {
                Text(
                    item,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
    }
}
