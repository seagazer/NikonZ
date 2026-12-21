package com.nikonst.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nikonst.app.MainTab
import com.nikonst.app.MainViewModel
import com.nikonst.app.connection.CameraState
import com.nikonst.app.data.LocalMedia
import com.nikonst.app.protocol.MediaKind
import com.nikonst.app.transfer.TransferEngine
import com.nikonst.app.transfer.TransferStatus
import com.nikonst.app.transfer.TransferTask
import kotlin.math.roundToInt

private enum class QueueFilter(val label: String) { ALL("全部"), ACTIVE("进行中"), FAILED("未完成"), DONE("已完成") }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransferScreen(vm: MainViewModel, modifier: Modifier = Modifier) {
    val snapshot by vm.transferSnapshot.collectAsStateWithLifecycle()
    val sessionState by vm.sessionState.collectAsStateWithLifecycle()
    val localMedia by vm.localMedia.collectAsStateWithLifecycle()
    val localThumbs by vm.localThumbs.collectAsStateWithLifecycle()
    val cameraThumbs by vm.cameraThumbs.collectAsStateWithLifecycle()
    var filter by remember { mutableStateOf(QueueFilter.ALL) }

    val tasks = snapshot.tasks
    val activeTask = tasks.firstOrNull { it.isActive }
    val doneCount = tasks.count { it.status == TransferStatus.COMPLETED }
    val failedCount = tasks.count { it.status == TransferStatus.FAILED || it.status == TransferStatus.CANCELLED }
    val activeCount = tasks.count { it.isActive || it.status == TransferStatus.QUEUED }
    val finishedCount = tasks.count { it.isFinished }

    Column(modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                Column {
                    Text("传输", fontWeight = FontWeight.SemiBold)
                    if (tasks.isNotEmpty()) {
                        Text(
                            "$activeCount 个待处理 · $doneCount 个已完成" + if (failedCount > 0) " · $failedCount 个未完成" else "",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            actions = {
                if (failedCount > 0) {
                    IconButton(onClick = vm::retryAllFailed) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "重试全部失败")
                    }
                }
                if (finishedCount > 0) {
                    IconButton(onClick = vm::clearFinishedTasks) {
                        Icon(Icons.Rounded.DeleteSweep, contentDescription = "清除已结束")
                    }
                }
            },
        )

        if (tasks.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                val connected = sessionState is CameraState.Connected
                EmptyState(
                    icon = Icons.Rounded.SwapVert,
                    title = "暂无传输任务",
                    text = "在相机相册中勾选照片后点击「下载 (N)」，即可把原图直接下载到手机。下载支持分段续传与断线自动重连。",
                    actionLabel = if (connected) "去相机相册" else "去连接相机",
                    onAction = {
                        if (connected) vm.switchTab(MainTab.CAMERA) else {
                            vm.switchTab(MainTab.CONNECT)
                            vm.startScan(autoConnect = true)
                        }
                    },
                )
            }
            return@Column
        }

        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
        ) {
            TransferSummaryCard(snapshot, activeTask)
        }
        Spacer(Modifier.height(10.dp))

        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            QueueFilter.entries.forEach { option ->
                val count = when (option) {
                    QueueFilter.ALL -> tasks.size
                    QueueFilter.ACTIVE -> activeCount
                    QueueFilter.FAILED -> failedCount
                    QueueFilter.DONE -> doneCount
                }
                FilterChip(
                    selected = filter == option,
                    onClick = { filter = option },
                    label = { Text("${option.label} $count") },
                    leadingIcon = if (filter == option) {
                        { Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                    } else null,
                )
            }
        }
        Spacer(Modifier.height(4.dp))

        val visible = remember(tasks, filter) {
            val sorted = tasks.sortedWith(
                compareBy<TransferTask> { statusOrder(it.status) }
                    .thenByDescending { it.completedAt }
            )
            when (filter) {
                QueueFilter.ALL -> sorted
                QueueFilter.ACTIVE -> sorted.filter { it.isActive || it.status == TransferStatus.QUEUED }
                QueueFilter.FAILED -> sorted.filter { it.status == TransferStatus.FAILED || it.status == TransferStatus.CANCELLED }
                QueueFilter.DONE -> sorted.filter { it.status == TransferStatus.COMPLETED }
            }
        }

        if (visible.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    "「${filter.label}」分类下暂无任务",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(visible, key = { it.id }) { task ->
                    val local = localMedia.firstOrNull { it.id == task.localMediaId || it.uri.toString() == task.localUri }
                        ?: localMedia.firstOrNull { vm.matchesMedia(it, task.media) }
                    TaskCard(
                        vm = vm,
                        task = task,
                        local = local,
                        localThumb = local?.let { localThumbs[it.id] },
                        cameraThumb = cameraThumbs[vm.thumbKey(task.cameraKey, task.media)],
                    )
                }
            }
        }
    }
}

private fun statusOrder(status: TransferStatus): Int = when (status) {
    TransferStatus.DOWNLOADING, TransferStatus.PREPARING, TransferStatus.RETRYING, TransferStatus.PUBLISHING -> 0
    TransferStatus.QUEUED -> 1
    TransferStatus.FAILED -> 2
    TransferStatus.CANCELLED -> 3
    TransferStatus.COMPLETED -> 4
}

@Composable
private fun TransferSummaryCard(snapshot: com.nikonst.app.transfer.TransferSnapshot, activeTask: TransferTask?) {
    val tasks = snapshot.tasks
    val done = tasks.count { it.status == TransferStatus.COMPLETED }
    val failed = tasks.count { it.status == TransferStatus.FAILED || it.status == TransferStatus.CANCELLED }
    val active = snapshot.activeCount > 0
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.Bottom) {
                Column(Modifier.weight(1f)) {
                    Text(
                        when {
                            activeTask != null -> formatSpeed(snapshot.speedBps)
                            active -> "准备中…"
                            snapshot.hasQueued -> "等待相机…"
                            failed > 0 && done == 0 -> "任务未完成"
                            failed > 0 -> "部分完成"
                            else -> "全部完成"
                        },
                        style = MaterialTheme.typography.headlineMedium,
                        color = if (activeTask != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        when {
                            activeTask != null -> "实时传输速度 · 分段续传已启用"
                            active -> "正在准备下一个文件"
                            snapshot.hasQueued -> "队列中还有 ${tasks.count { it.status == TransferStatus.QUEUED }} 个文件"
                            failed > 0 -> "$failed 个未完成，可在列表中点击重试"
                            else -> "已全部保存到系统图库 Pictures/NikonST"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (active) {
                    CircularProgressIndicator(modifier = Modifier.size(26.dp), strokeWidth = 3.dp)
                } else {
                    Surface(
                        shape = CircleShape,
                        color = if (failed > 0) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primaryContainer,
                        contentColor = if (failed > 0) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(36.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                if (failed > 0) Icons.Rounded.Close else Icons.Rounded.Check,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            LinearProgressIndicator(
                progress = { snapshot.overallProgress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "已完成 $done / ${tasks.size} 项 · ${formatBytes(snapshot.overallBytesDone)} / ${formatBytes(snapshot.overallTotalBytes)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "${(snapshot.overallProgress * 100).roundToInt()}%",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            activeTask?.let {
                Spacer(Modifier.height(6.dp))
                Text(
                    "正在下载：${it.media.fileName}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun TaskCard(
    vm: MainViewModel,
    task: TransferTask,
    local: LocalMedia?,
    localThumb: ImageBitmap?,
    cameraThumb: ImageBitmap?,
) {
    val completed = task.status == TransferStatus.COMPLETED && local != null
    LaunchedEffect(local?.id, completed) {
        if (completed && local != null) vm.requestLocalThumb(local)
    }
    val shape = MaterialTheme.shapes.large
    val base = Modifier
        .fillMaxWidth()
        .clip(shape)
        .background(MaterialTheme.colorScheme.surfaceContainerLow)
    val clickableModifier = if (completed) base.clickable { vm.openTaskLocal(task) } else base
    Row(
        clickableModifier.padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(56.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            val bmp = if (completed) (localThumb ?: cameraThumb) else cameraThumb
            if (bmp != null) {
                Image(
                    bitmap = bmp,
                    contentDescription = task.media.fileName,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(
                    when (task.media.kind) {
                        MediaKind.VIDEO -> Icons.Rounded.Image
                        else -> Icons.Rounded.Image
                    },
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                    modifier = Modifier.size(26.dp),
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                task.media.fileName,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            val (statusLine, isError) = statusLine(task)
            Text(
                statusLine,
                style = MaterialTheme.typography.bodySmall,
                color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (task.isActive || task.status == TransferStatus.DOWNLOADING || task.status == TransferStatus.RETRYING || task.status == TransferStatus.PUBLISHING) {
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { task.progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant,
                )
                if (task.totalBytes > 0) {
                    Spacer(Modifier.height(4.dp))
                    Row(Modifier.fillMaxWidth()) {
                        Text(
                            "${formatBytes(task.bytesDone)} / ${formatBytes(task.totalBytes)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            "${(task.progress * 100).roundToInt()}%",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.width(4.dp))
        when (task.status) {
            TransferStatus.QUEUED, TransferStatus.PREPARING, TransferStatus.DOWNLOADING, TransferStatus.RETRYING, TransferStatus.PUBLISHING -> {
                IconButton(onClick = { vm.cancelTask(task.id) }) {
                    Icon(Icons.Rounded.Close, contentDescription = "取消 ${task.media.fileName}")
                }
            }
            TransferStatus.FAILED, TransferStatus.CANCELLED -> {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ) {
                    IconButton(onClick = { vm.retryTask(task.id) }) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "重试 ${task.media.fileName}")
                    }
                }
            }
            TransferStatus.COMPLETED -> {
                IconButton(onClick = { vm.removeTask(task.id) }) {
                    Icon(Icons.Rounded.Delete, contentDescription = "移除记录 ${task.media.fileName}")
                }
            }
        }
    }
}

private fun statusLine(task: TransferTask): Pair<String, Boolean> = when (task.status) {
    TransferStatus.QUEUED -> "排队中 · ${formatBytes(task.totalBytes)}" to false
    TransferStatus.PREPARING -> "正在准备下载…" to false
    TransferStatus.DOWNLOADING -> {
        val eta = if (task.speedBps > 100 && task.totalBytes > task.bytesDone) {
            " · 剩余 ${formatEta((task.totalBytes - task.bytesDone) / task.speedBps)}"
        } else ""
        "下载中 ${(task.progress * 100).roundToInt()}% · ${formatSpeed(task.speedBps)}$eta" to false
    }
    TransferStatus.RETRYING -> (task.error ?: "正在重试…") to true
    TransferStatus.PUBLISHING -> "正在保存到系统图库…" to false
    TransferStatus.COMPLETED -> "已完成 · ${formatBytes(task.totalBytes)} · 点击查看" to false
    TransferStatus.FAILED -> (task.error ?: "下载失败，可点击重试") to true
    TransferStatus.CANCELLED -> "已取消，已下载的部分会保留，点击重试可续传" to false
}
