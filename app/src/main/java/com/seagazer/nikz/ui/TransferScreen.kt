package com.seagazer.nikz.ui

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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seagazer.nikz.MainTab
import com.seagazer.nikz.MainViewModel
import com.seagazer.nikz.connection.CameraState
import com.seagazer.nikz.data.LocalMedia
import com.seagazer.nikz.transfer.TransferSnapshot
import com.seagazer.nikz.transfer.TransferStatus
import com.seagazer.nikz.transfer.TransferTask
import kotlin.math.roundToInt

private enum class QueueFilter(val label: String) { ALL("全部"), ACTIVE("进行中"), FAILED("未完成"), DONE("已完成") }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransferScreen(vm: MainViewModel, modifier: Modifier = Modifier) {
    val snapshot by vm.transferSnapshot.collectAsStateWithLifecycle()
    val sessionState by vm.sessionState.collectAsStateWithLifecycle()
    val localMedia by vm.localMedia.collectAsStateWithLifecycle()
    // Per-key thumbnail reads happen inside TaskCard via derivedStateOf so a thumbnail arriving for one task
    // does not recompose the whole queue.
    val localThumbsState = vm.localThumbs.collectAsStateWithLifecycle()
    val cameraThumbsState = vm.cameraThumbs.collectAsStateWithLifecycle()
    val localById = remember(localMedia) { localMedia.associateBy { it.id } }
    val localByUri = remember(localMedia) { localMedia.associateBy { it.uri.toString() } }
    var filter by remember { mutableStateOf(QueueFilter.ALL) }

    val tasks = snapshot.tasks
    val activeTask = tasks.firstOrNull { it.isActive }
    val batchTasks = snapshot.batchTasks
    val batchDone = batchTasks.count { it.status == TransferStatus.COMPLETED }
    val doneCount = tasks.count { it.status == TransferStatus.COMPLETED }
    val failedCount = tasks.count { it.status == TransferStatus.FAILED }
    val pendingCount = tasks.count { it.isActive || it.status == TransferStatus.QUEUED || it.status == TransferStatus.PAUSED }
    val finishedCount = tasks.count { it.isFinished }

    Column(modifier.fillMaxSize()) {
        AppTopBar(
            title = "传输",
            subtitle = if (batchTasks.isNotEmpty()) "本次传输 $batchDone / ${batchTasks.size} 项" else null,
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
                    text = "在相机相册中勾选照片后点击「下载 (N)」，即可把原图直接下载到手机。下载支持暂停、分段续传与断线自动重连。",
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

        if (batchTasks.isNotEmpty()) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = AppDimens.PageHorizontal),
            ) {
                TransferSummaryCard(snapshot, activeTask)
            }
            Spacer(Modifier.height(AppDimens.ItemGap))
        }

        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = AppDimens.PageHorizontal),
            horizontalArrangement = Arrangement.spacedBy(AppDimens.GridGap),
        ) {
            QueueFilter.entries.forEach { option ->
                val count = when (option) {
                    QueueFilter.ALL -> tasks.size
                    QueueFilter.ACTIVE -> pendingCount
                    QueueFilter.FAILED -> failedCount
                    QueueFilter.DONE -> doneCount
                }
                FilterChip(
                    selected = filter == option,
                    onClick = { filter = option },
                    label = { Text("${option.label} $count") },
                    leadingIcon = if (filter == option) {
                        { Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(AppDimens.IconSmall)) }
                    } else null,
                )
            }
        }
        Spacer(Modifier.height(AppDimens.ContentTop))

        val visible = remember(tasks, filter) {
            val sorted = tasks.sortedWith(
                compareBy<TransferTask> { statusOrder(it.status) }
                    .thenByDescending { it.completedAt }
            )
            when (filter) {
                QueueFilter.ALL -> sorted
                QueueFilter.ACTIVE -> sorted.filter { it.isActive || it.status == TransferStatus.QUEUED || it.status == TransferStatus.PAUSED }
                QueueFilter.FAILED -> sorted.filter { it.status == TransferStatus.FAILED }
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
                contentPadding = PaddingValues(
                    start = AppDimens.PageHorizontal,
                    end = AppDimens.PageHorizontal,
                    top = AppDimens.ContentTop,
                    bottom = AppDimens.PageBottom,
                ),
                verticalArrangement = Arrangement.spacedBy(AppDimens.GridGap),
            ) {
                items(visible, key = { it.id }) { task ->
                    val local = task.localMediaId?.let(localById::get)
                        ?: task.localUri?.let(localByUri::get)
                        ?: vm.localCopyOf(task.media)
                    TaskCard(
                        vm = vm,
                        task = task,
                        local = local,
                        localThumbsState = localThumbsState,
                        cameraThumbsState = cameraThumbsState,
                        modifier = Modifier.animateItem(
                            fadeInSpec = null,
                            placementSpec = AppMotion.ItemPlacementSpec,
                            fadeOutSpec = null,
                        ),
                    )
                }
            }
        }
    }
}

private fun statusOrder(status: TransferStatus): Int = when (status) {
    TransferStatus.DOWNLOADING, TransferStatus.PREPARING, TransferStatus.RETRYING, TransferStatus.PUBLISHING -> 0
    TransferStatus.QUEUED -> 1
    TransferStatus.PAUSED -> 2
    TransferStatus.FAILED -> 3
    TransferStatus.COMPLETED -> 4
}

@Composable
private fun TransferSummaryCard(snapshot: TransferSnapshot, activeTask: TransferTask?) {
    val batch = snapshot.batchTasks
    if (batch.isEmpty()) return
    val done = batch.count { it.status == TransferStatus.COMPLETED }
    val failed = batch.count { it.status == TransferStatus.FAILED }
    val paused = batch.count { it.status == TransferStatus.PAUSED }
    val queued = batch.count { it.status == TransferStatus.QUEUED }
    val running = batch.any { it.isActive }
    val pausedOnly = paused > 0 && !running && queued == 0
    val pausedTask = batch.firstOrNull { it.status == TransferStatus.PAUSED }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(AppDimens.CardPadding)) {
            Row(verticalAlignment = Alignment.Bottom) {
                Column(Modifier.weight(1f)) {
                    Text(
                        when {
                            activeTask != null -> formatSpeed(snapshot.speedBps)
                            running -> "准备中…"
                            pausedOnly -> "已暂停"
                            queued > 0 -> "等待相机…"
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
                            running -> "正在准备下一个文件"
                            pausedOnly -> "已暂停 $paused 项，在列表中点击继续即可恢复"
                            queued > 0 -> "队列中还有 $queued 个文件"
                            failed > 0 -> "$failed 个未完成，可在列表中点击重试"
                            else -> "本次传输已保存到系统图库"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (running) {
                    CircularProgressIndicator(modifier = Modifier.size(26.dp), strokeWidth = 3.dp)
                } else {
                    Surface(
                        shape = CircleShape,
                        color = when {
                            failed > 0 -> MaterialTheme.colorScheme.errorContainer
                            pausedOnly -> MaterialTheme.colorScheme.secondaryContainer
                            else -> MaterialTheme.colorScheme.primaryContainer
                        },
                        contentColor = when {
                            failed > 0 -> MaterialTheme.colorScheme.onErrorContainer
                            pausedOnly -> MaterialTheme.colorScheme.onSecondaryContainer
                            else -> MaterialTheme.colorScheme.onPrimaryContainer
                        },
                        modifier = Modifier.size(36.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                when {
                                    failed > 0 -> Icons.Rounded.Close
                                    pausedOnly -> Icons.Rounded.Pause
                                    else -> Icons.Rounded.Check
                                },
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            LinearProgressIndicator(
                progress = { snapshot.batchProgress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp),
            )
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "已完成 $done / ${batch.size} 项 · ${formatBytes(snapshot.batchBytesDone)} / ${formatBytes(snapshot.batchTotalBytes)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "${(snapshot.batchProgress * 100).roundToInt()}%",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            val current = activeTask ?: if (pausedOnly) pausedTask else null
            current?.let {
                Spacer(Modifier.height(6.dp))
                Text(
                    (if (activeTask != null) "正在下载：" else "已暂停：") + it.media.fileName,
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
    localThumbsState: State<Map<Long, ImageBitmap>>,
    cameraThumbsState: State<Map<String, ImageBitmap>>,
    modifier: Modifier = Modifier,
) {
    val completed = task.status == TransferStatus.COMPLETED && local != null
    val localForThumb = local.takeIf { completed }
    LaunchedEffect(localForThumb?.id) {
        if (localForThumb != null) vm.requestLocalThumb(localForThumb)
    }
    val thumbKey = remember(task.cameraKey, task.media) { vm.thumbKey(task.cameraKey, task.media) }
    val localThumb by remember(localForThumb?.id) {
        derivedStateOf { localForThumb?.let { localThumbsState.value[it.id] } }
    }
    val cameraThumb by remember(thumbKey) { derivedStateOf { cameraThumbsState.value[thumbKey] } }
    val shape = MaterialTheme.shapes.large
    val base = modifier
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
                    Icons.Rounded.Image,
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
            if (task.isActive || task.status == TransferStatus.PAUSED) {
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { task.progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp),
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
            TransferStatus.QUEUED, TransferStatus.PREPARING, TransferStatus.DOWNLOADING, TransferStatus.RETRYING -> {
                IconButton(onClick = { vm.pauseTask(task.id) }) {
                    Icon(Icons.Rounded.Pause, contentDescription = "暂停 ${task.media.fileName}")
                }
                IconButton(onClick = { vm.cancelTask(task.id) }) {
                    Icon(Icons.Rounded.Close, contentDescription = "取消并清理 ${task.media.fileName}")
                }
            }
            TransferStatus.PUBLISHING -> {
                IconButton(onClick = { vm.cancelTask(task.id) }) {
                    Icon(Icons.Rounded.Close, contentDescription = "取消并清理 ${task.media.fileName}")
                }
            }
            TransferStatus.PAUSED -> {
                IconButton(onClick = { vm.resumeTask(task.id) }) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = "继续 ${task.media.fileName}")
                }
                IconButton(onClick = { vm.cancelTask(task.id) }) {
                    Icon(Icons.Rounded.Close, contentDescription = "取消并清理 ${task.media.fileName}")
                }
            }
            TransferStatus.FAILED -> {
                IconButton(onClick = { vm.cancelTask(task.id) }) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "清除任务和已下载部分 ${task.media.fileName}")
                }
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
    TransferStatus.PAUSED -> "已暂停 · ${(task.progress * 100).roundToInt()}% · 点击继续可恢复" to false
    TransferStatus.COMPLETED -> "已完成 · ${formatBytes(task.totalBytes)} · 点击查看" to false
    TransferStatus.FAILED -> (task.error ?: "下载失败，可点击重试") to true
}
