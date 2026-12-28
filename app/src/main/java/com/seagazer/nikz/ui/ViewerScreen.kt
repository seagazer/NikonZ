package com.seagazer.nikz.ui

import android.net.Uri
import android.os.SystemClock
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seagazer.nikz.CameraViewerState
import com.seagazer.nikz.LocalViewerState
import com.seagazer.nikz.MainTab
import com.seagazer.nikz.MainViewModel
import com.seagazer.nikz.ViewerImage
import com.seagazer.nikz.ViewerState
import com.seagazer.nikz.data.LocalMedia
import com.seagazer.nikz.protocol.CameraMedia
import com.seagazer.nikz.protocol.MediaKind
import com.seagazer.nikz.protocol.PhotoExif
import com.seagazer.nikz.transfer.TransferEngine
import com.seagazer.nikz.transfer.TransferSnapshot
import com.seagazer.nikz.transfer.TransferStatus
import com.seagazer.nikz.transfer.TransferTask
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
fun ViewerScreen(
    vm: MainViewModel,
    viewer: ViewerState,
    modifier: Modifier = Modifier,
    photoHost: SharedPhotoHost? = null,
) {
    when (viewer) {
        is ViewerState.Camera -> CameraViewer(vm, viewer.state, modifier)
        is ViewerState.Local -> LocalViewer(vm, viewer.state, modifier, photoHost)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CameraViewer(vm: MainViewModel, state: CameraViewerState, modifier: Modifier = Modifier) {
    val items = state.items
    if (items.isEmpty()) return
    val snapshotState = vm.transferSnapshot.collectAsStateWithLifecycle()
    val localMediaState = vm.localMedia.collectAsStateWithLifecycle()
    val imagesState = vm.viewerImages.collectAsStateWithLifecycle()
    val pagerState = rememberPagerState(initialPage = state.index.coerceIn(0, items.lastIndex), pageCount = { items.size })
    var zoomed by remember { mutableStateOf(false) }
    val sheetState = rememberViewerInfoSheetState()
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.currentPage }.distinctUntilChanged().drop(1).collect { page ->
            zoomed = false
            sheetState.reset()
            vm.setViewerIndex(page)
        }
    }
    val currentIndex = pagerState.currentPage.coerceIn(0, items.lastIndex)
    val current = items[currentIndex]
    val currentKey = vm.cameraViewerKey(state.cameraKey, current)
    // The image state is read per leaf below (pager page, histogram, info rows) instead of at the viewer
    // root: bitmap/progress arrivals then recompose only that leaf, not the pager or the info sheet.
    val taskId = remember(state.cameraKey, current) { TransferEngine.taskId(state.cameraKey, current) }
    val completedTaskIds by remember {
        derivedStateOf {
            snapshotState.value.tasks.asSequence()
                .filter { it.status == TransferStatus.COMPLETED }
                .map { it.id }
                .toSet()
        }
    }
    val localMedia = localMediaState.value
    val downloaded = remember(current, localMedia, completedTaskIds) {
        vm.localCopyOf(current) != null || taskId in completedTaskIds
    }
    val infoPills = remember(current) {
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
    }
    val windowHeight = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
    val maxSheetHeight = remember(windowHeight) { viewerMaxSheetHeight(windowHeight) }

    Box(
        modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .fillMaxSize()
                .padding(top = 64.dp, bottom = 196.dp),
            userScrollEnabled = !zoomed && !sheetState.expanded,
            key = { page -> items[page].let { "${it.handle}:${it.size}" } },
        ) { page ->
            val media = items[page]
            val key = vm.cameraViewerKey(state.cameraKey, media)
            val pageImage by remember(key) { derivedStateOf { imagesState.value[key] } }
            val image = pageImage
            ZoomableImage(
                itemKey = key,
                bitmap = image?.bitmap,
                hdBitmap = image?.hdBitmap,
                thumb = image?.thumb,
                loading = image == null || image.loading,
                progress = image?.progress,
                upgrading = image?.upgrading == true,
                upgradeProgress = image?.upgradeProgress,
                error = image?.error,
                description = "相机照片 ${media.fileName}",
                onZoomed = { z -> if (page == pagerState.currentPage) zoomed = z },
                onRetry = { vm.retryViewerImage(key) },
            )
        }

        // Histogram overlay in the top-right corner (photos only, never for videos).
        if (current.kind != MediaKind.VIDEO) {
            ViewerHistogram(
                imagesState = imagesState,
                imageKey = currentKey,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(top = 60.dp, end = 12.dp),
            )
        }

        InfoSheetScrim(sheetState, Modifier.fillMaxSize())

        Row(
            Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = vm::closeViewer) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回", tint = AppOverlays.onOverlay)
            }
            Column(Modifier.weight(1f)) {
                Text(
                    current.fileName,
                    style = MaterialTheme.typography.titleMedium,
                    color = AppOverlays.onOverlay,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "${currentIndex + 1} / ${items.size}",
                    style = MaterialTheme.typography.bodySmall,
                    color = AppOverlays.onOverlayMuted,
                )
            }
        }

        ViewerInfoSheet(
            state = sheetState,
            maxSheetHeight = maxSheetHeight,
            title = current.fileName,
            sizeLabel = formatBytes(current.size),
            pills = infoPills,
            rows = { cameraInfoRows(current, imagesState.value[currentKey], downloaded) },
            modifier = Modifier.align(Alignment.BottomCenter),
            actions = { CameraViewerActions(vm, current, taskId, snapshotState, downloaded) },
        )
    }
}

@Composable
private fun CameraViewerActions(
    vm: MainViewModel,
    current: CameraMedia,
    taskId: String,
    snapshotState: State<TransferSnapshot>,
    downloaded: Boolean,
) {
    // Task progress lives in its own derivation so 80 ms transfer ticks only recompose the action area,
    // not the pager, info sheet or histogram.
    val taskState by remember(taskId) {
        derivedStateOf { snapshotState.value.tasks.firstOrNull { it.id == taskId } }
    }
    val task = taskState
    val actionState = when {
        task != null && (task.isActive || task.status == TransferStatus.QUEUED) -> "active"
        task != null && task.status == TransferStatus.PAUSED && !downloaded -> "paused"
        task != null && task.status == TransferStatus.FAILED && !downloaded -> "failed"
        downloaded -> "downloaded"
        else -> "idle"
    }
    AnimatedContent(
        targetState = actionState,
        transitionSpec = {
            fadeIn(
                tween(durationMillis = AppMotion.Short4, delayMillis = 60, easing = AppMotion.StandardEasing),
            ) togetherWith fadeOut(tween(durationMillis = 120, easing = AppMotion.StandardEasing))
        },
        label = "viewerActions",
    ) { state ->
        val t = task
        // AnimatedContent lays out sibling children on top of each other; the action branches emit
        // multiple rows/progress/buttons, so they must live in a Column to stack vertically.
        Column(Modifier.fillMaxWidth()) {
        when (state) {
            "active" -> if (t != null) {
                val label = when (t.status) {
                    TransferStatus.QUEUED -> "排队中…"
                    TransferStatus.PREPARING -> "正在准备下载…"
                    TransferStatus.RETRYING -> t.error ?: "正在重连并续传…"
                    TransferStatus.PUBLISHING -> "正在保存到系统图库…"
                    else -> "下载中 ${(t.progress * 100).roundToInt()}% · ${formatSpeed(t.speedBps)}"
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${(t.progress * 100).roundToInt()}%", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                }
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { t.progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "${formatBytes(t.bytesDone)} / ${formatBytes(t.totalBytes)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (t.status != TransferStatus.PUBLISHING) {
                        TextButton(onClick = { vm.pauseTask(t.id) }) {
                            Icon(Icons.Rounded.Pause, contentDescription = null, modifier = Modifier.size(AppDimens.IconSmall))
                            Spacer(Modifier.width(4.dp))
                            Text("暂停")
                        }
                    }
                    TextButton(onClick = { vm.cancelTask(t.id) }) { Text("取消下载") }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { vm.closeViewer(); vm.switchTab(MainTab.TRANSFER) }) { Text("传输队列") }
                }
            }
            "paused" -> if (t != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "已暂停 · 已下载 ${formatBytes(t.bytesDone)} / ${formatBytes(t.totalBytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    Text("${(t.progress * 100).roundToInt()}%", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                }
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { t.progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp),
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        onClick = { vm.resumeTask(t.id) },
                        modifier = Modifier
                            .weight(1f)
                            .height(AppDimens.ButtonHeight),
                        shape = MaterialTheme.shapes.large,
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(AppDimens.ButtonIcon))
                        Spacer(Modifier.width(8.dp))
                        Text("继续下载")
                    }
                    OutlinedButton(
                        onClick = { vm.cancelTask(t.id) },
                        modifier = Modifier.height(AppDimens.ButtonHeight),
                        shape = MaterialTheme.shapes.large,
                    ) { Text("取消") }
                    TextButton(onClick = { vm.closeViewer(); vm.switchTab(MainTab.TRANSFER) }) { Text("队列") }
                }
            }
            "failed" -> if (t != null) {
                Text(
                    t.error ?: "下载失败，点击重试可续传",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = { vm.retryTask(t.id) },
                        modifier = Modifier
                            .weight(1f)
                            .height(AppDimens.ButtonHeight),
                        shape = MaterialTheme.shapes.large,
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(AppDimens.ButtonIcon))
                        Spacer(Modifier.width(8.dp))
                        Text(if (t.bytesDone > 0) "继续下载" else "重试下载")
                    }
                    OutlinedButton(
                        onClick = { vm.closeViewer(); vm.switchTab(MainTab.TRANSFER) },
                        modifier = Modifier.height(AppDimens.ButtonHeight),
                        shape = MaterialTheme.shapes.large,
                    ) { Text("传输队列") }
                }
            }
            "downloaded" -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(AppDimens.ButtonIcon))
                    Spacer(Modifier.width(6.dp))
                    Text("已保存到本地图库", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                }
                Spacer(Modifier.height(10.dp))
                FilledTonalButton(
                    onClick = { vm.openLocalCopyOf(current) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(AppDimens.ButtonHeight),
                    shape = MaterialTheme.shapes.large,
                ) {
                    Icon(Icons.Rounded.PhotoLibrary, contentDescription = null, modifier = Modifier.size(AppDimens.ButtonIcon))
                    Spacer(Modifier.width(8.dp))
                    Text("查看本地原图")
                }
            }
            else -> {
                Button(
                    onClick = { vm.downloadSingle(current) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(AppDimens.ButtonHeight),
                    shape = MaterialTheme.shapes.large,
                ) {
                    Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(AppDimens.ButtonIcon))
                    Spacer(Modifier.width(8.dp))
                    Text("下载原图 (${formatBytes(current.size)})")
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
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LocalViewer(
    vm: MainViewModel,
    state: LocalViewerState,
    modifier: Modifier = Modifier,
    photoHost: SharedPhotoHost? = null,
) {
    val context = LocalContext.current
    val items = state.items
    if (items.isEmpty()) return
    val imagesState = vm.viewerImages.collectAsStateWithLifecycle()
    val pagerState = rememberPagerState(initialPage = state.index.coerceIn(0, items.lastIndex), pageCount = { items.size })
    var zoomed by remember { mutableStateOf(false) }
    val sheetState = rememberViewerInfoSheetState()
    var confirmDelete by remember { mutableStateOf(false) }
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.currentPage }.distinctUntilChanged().drop(1).collect { page ->
            zoomed = false
            sheetState.reset()
            vm.setViewerIndex(page)
        }
    }
    val currentIndex = pagerState.currentPage.coerceIn(0, items.lastIndex)
    val current = items[currentIndex]
    val currentKey = vm.localViewerKey(current)
    val infoPills = remember(current) {
        listOfNotNull(
            when {
                current.isVideo -> "视频"
                current.isRaw -> "RAW 原片"
                else -> "照片"
            },
            formatDateTime(current.dateMillis).takeIf { it != "时间未知" },
            formatDimensions(current.width, current.height).takeIf { it.isNotBlank() },
        )
    }
    val windowHeight = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
    val maxSheetHeight = remember(windowHeight) { viewerMaxSheetHeight(windowHeight) }

    Box(
        modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .fillMaxSize()
                .padding(top = 64.dp, bottom = 196.dp),
            userScrollEnabled = !zoomed && !sheetState.expanded,
            key = { page -> items[page].let { "${it.id}:${it.size}" } },
        ) { page ->
            val local = items[page]
            if (local.isVideo) {
                LocalVideoPage(
                    uri = local.uri,
                    videoWidth = local.width,
                    videoHeight = local.height,
                    active = page == pagerState.currentPage && !sheetState.expanded && !confirmDelete,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                val key = vm.localViewerKey(local)
                val localImage by remember(key) { derivedStateOf { imagesState.value[key] } }
                val image = localImage
                ZoomableImage(
                    itemKey = key,
                    bitmap = image?.bitmap,
                    hdBitmap = image?.hdBitmap,
                    thumb = image?.thumb,
                    loading = image == null || image.loading,
                    progress = image?.progress,
                    upgrading = image?.upgrading == true,
                    upgradeProgress = image?.upgradeProgress,
                    error = image?.error,
                    description = "本地照片 ${local.displayName}",
                    onZoomed = { z -> if (page == pagerState.currentPage) zoomed = z },
                    onRetry = { vm.retryViewerImage(key) },
                    // Only the current page participates in the shared-element match. Neighbour pages
                    // are composed lazily on swipe (data is prefetched in the ViewModel), so adjacent
                    // photos can never share keys with their grid cells during a transition.
                    sharedHost = if (page == currentIndex) photoHost else null,
                    sharedKey = localPhotoSharedKey(local.id),
                )
            }
        }

        // Histogram overlay in the top-right corner (photos only, never for video pages).
        if (!current.isVideo) {
            ViewerHistogram(
                imagesState = imagesState,
                imageKey = currentKey,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(top = 60.dp, end = 12.dp),
            )
        }

        InfoSheetScrim(sheetState, Modifier.fillMaxSize())

        Row(
            Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = vm::closeViewer) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回", tint = AppOverlays.onOverlay)
            }
            Column(Modifier.weight(1f)) {
                Text(
                    current.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    color = AppOverlays.onOverlay,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "${currentIndex + 1} / ${items.size}",
                    style = MaterialTheme.typography.bodySmall,
                    color = AppOverlays.onOverlayMuted,
                )
            }
        }

        ViewerInfoSheet(
            state = sheetState,
            maxSheetHeight = maxSheetHeight,
            title = current.displayName,
            sizeLabel = formatBytes(current.size),
            pills = infoPills,
            rows = { localInfoRows(current, imagesState.value[currentKey]) },
            modifier = Modifier.align(Alignment.BottomCenter),
            actions = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { runCatching { context.startActivity(vm.viewIntentFor(current)) } },
                        modifier = Modifier
                            .weight(1f)
                            .height(AppDimens.ButtonHeight),
                        shape = MaterialTheme.shapes.large,
                    ) {
                        Icon(Icons.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(AppDimens.ButtonIcon))
                        Spacer(Modifier.width(6.dp))
                        Text("打开")
                    }
                    FilledTonalButton(
                        onClick = { runCatching { context.startActivity(vm.shareIntentFor(current)) } },
                        modifier = Modifier
                            .weight(1f)
                            .height(AppDimens.ButtonHeight),
                        shape = MaterialTheme.shapes.large,
                    ) {
                        Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(AppDimens.ButtonIcon))
                        Spacer(Modifier.width(6.dp))
                        Text("分享")
                    }
                    OutlinedButton(
                        onClick = { confirmDelete = true },
                        modifier = Modifier
                            .weight(1f)
                            .height(AppDimens.ButtonHeight),
                        shape = MaterialTheme.shapes.large,
                    ) {
                        Icon(Icons.Rounded.Delete, contentDescription = null, modifier = Modifier.size(AppDimens.ButtonIcon))
                        Spacer(Modifier.width(6.dp))
                        Text("删除")
                    }
                }
            },
        )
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
private fun LocalVideoPage(
    uri: Uri,
    videoWidth: Int,
    videoHeight: Int,
    active: Boolean,
    modifier: Modifier = Modifier,
) {
    val activeState = rememberUpdatedState(active)
    var videoView by remember(uri) { mutableStateOf<VideoView?>(null) }
    var prepared by remember(uri) { mutableStateOf(false) }
    var playing by remember(uri) { mutableStateOf(false) }
    var durationMs by remember(uri) { mutableIntStateOf(0) }
    // Held as a State object and read only inside the time label and scrubber: a 16 ms progress tick
    // recomposes those two leaves instead of the whole video page (BoxWithConstraints, AndroidView, overlays).
    val positionState = remember(uri) { mutableIntStateOf(0) }
    var seeking by remember(uri) { mutableStateOf(false) }
    var ended by remember(uri) { mutableStateOf(false) }
    var playbackError by remember(uri) { mutableStateOf<String?>(null) }
    val clock = remember(uri) { VideoPlaybackClock() }

    DisposableEffect(uri) {
        onDispose {
            videoView?.stopPlayback()
        }
    }
    LaunchedEffect(active) {
        if (!active && playing) {
            videoView?.pause()
            playing = false
        }
    }
    // Drive the progress bar every frame from an anchored monotonic clock and re-sync with the
    // player's real position every 250 ms, so the thumb glides instead of stepping on poll ticks.
    LaunchedEffect(playing, prepared) {
        if (!playing || !prepared) return@LaunchedEffect
        while (playing) {
            val now = SystemClock.elapsedRealtime()
            if (!seeking) {
                val vv = videoView
                if (vv != null && clock.shouldPoll(now)) {
                    clock.sync(vv.currentPosition, now)
                    clock.markPolled(now)
                }
                val cap = if (durationMs > 0) durationMs else Int.MAX_VALUE
                val next = clock.predictedMs(now).coerceIn(0, cap)
                if (next != positionState.intValue) positionState.intValue = next
            }
            delay(VIDEO_PROGRESS_TICK_MS)
        }
    }

    val togglePlayback: () -> Unit = {
        val vv = videoView
        if (vv != null && prepared && playbackError == null) {
            if (playing) {
                vv.pause()
                playing = false
            } else {
                if (ended || (durationMs > 0 && positionState.intValue >= durationMs - 300)) {
                    vv.seekTo(0)
                    positionState.intValue = 0
                    clock.reset(0, SystemClock.elapsedRealtime())
                    ended = false
                }
                vv.start()
                playing = true
            }
        }
    }
    val toggleState = rememberUpdatedState(togglePlayback)

    val ratio = if (videoWidth > 0 && videoHeight > 0) videoWidth.toFloat() / videoHeight else 16f / 9f
    BoxWithConstraints(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val availHeight = (maxHeight - 58.dp).coerceAtLeast(120.dp)
        val fitWidth = minOf(maxWidth, availHeight * ratio)
        val fitHeight = fitWidth / ratio
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                Modifier
                    .size(fitWidth, fitHeight)
                    .background(Color.Black),
                contentAlignment = Alignment.Center,
            ) {
                AndroidView(
                    factory = { ctx ->
                        VideoView(ctx).also { vv ->
                            vv.setOnPreparedListener { mp ->
                                prepared = true
                                durationMs = mp.duration.coerceAtLeast(0)
                                clock.reset(0, SystemClock.elapsedRealtime())
                                positionState.intValue = 0
                                if (activeState.value) {
                                    vv.start()
                                    playing = true
                                }
                            }
                            vv.setOnCompletionListener {
                                playing = false
                                ended = true
                                positionState.intValue = durationMs
                                clock.reset(durationMs, SystemClock.elapsedRealtime())
                            }
                            vv.setOnErrorListener { _, _, _ ->
                                playbackError = "无法播放该视频"
                                playing = false
                                true
                            }
                            vv.setVideoURI(uri)
                            videoView = vv
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
                Box(
                    Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) { detectTapGestures { toggleState.value() } },
                )
                when {
                    playbackError != null -> Text(
                        playbackError.orEmpty(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(16.dp),
                    )
                    !prepared -> CircularProgressIndicator(
                        color = MaterialTheme.colorScheme.primary,
                        strokeWidth = 3.dp,
                        modifier = Modifier.size(32.dp),
                    )
                    !playing -> Surface(
                        onClick = { togglePlayback() },
                        shape = CircleShape,
                        color = AppOverlays.chip,
                        contentColor = AppOverlays.onOverlay,
                        modifier = Modifier.size(64.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                if (ended) Icons.Rounded.Replay else Icons.Rounded.PlayArrow,
                                contentDescription = if (ended) "重新播放" else "播放",
                                modifier = Modifier.size(36.dp),
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            if (prepared && playbackError == null) {
                VideoPlaybackControls(
                    playing = playing,
                    ended = ended,
                    positionState = positionState,
                    durationMs = durationMs,
                    onTogglePlayback = togglePlayback,
                    onSeek = {
                        seeking = true
                        positionState.intValue = it
                    },
                    onSeekFinished = {
                        // Read the state here (never from a captured parameter) so a tap on the
                        // track seeks to the freshly updated value even before recomposition runs.
                        val target = positionState.intValue
                        seeking = false
                        clock.reset(target, SystemClock.elapsedRealtime())
                        videoView?.seekTo(target)
                        if (ended && target < durationMs) ended = false
                    },
                    modifier = Modifier.width(fitWidth),
                )
            }
        }
    }
}

private const val VIDEO_PROGRESS_TICK_MS = 16L

@Composable
private fun VideoPlaybackControls(
    playing: Boolean,
    ended: Boolean,
    positionState: State<Int>,
    durationMs: Int,
    onTogglePlayback: () -> Unit,
    onSeek: (Int) -> Unit,
    onSeekFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier.padding(horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onTogglePlayback, modifier = Modifier.size(36.dp)) {
            Icon(
                when {
                    ended -> Icons.Rounded.Replay
                    playing -> Icons.Rounded.Pause
                    else -> Icons.Rounded.PlayArrow
                },
                contentDescription = when {
                    ended -> "重新播放"
                    playing -> "暂停"
                    else -> "播放"
                },
                tint = AppOverlays.onOverlay,
                modifier = Modifier.size(22.dp),
            )
        }
        Spacer(Modifier.width(2.dp))
        PositionTimeLabel(positionState, alignEnd = true)
        VideoProgressSlider(
            positionState = positionState,
            durationMs = durationMs,
            onSeek = onSeek,
            onSeekFinished = onSeekFinished,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 2.dp),
        )
        VideoTimeLabel(formatVideoTime(durationMs), alignEnd = false)
    }
}

/** Reads the per-tick playback clock only here so the surrounding controls row stays stable. */
@Composable
private fun PositionTimeLabel(positionState: State<Int>, alignEnd: Boolean) {
    VideoTimeLabel(formatVideoTime(positionState.value), alignEnd = alignEnd)
}

@Composable
private fun VideoTimeLabel(text: String, alignEnd: Boolean) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
        color = AppOverlays.onOverlay.copy(alpha = 0.92f),
        maxLines = 1,
        textAlign = if (alignEnd) TextAlign.End else TextAlign.Start,
        modifier = Modifier.widthIn(min = 34.dp),
    )
}

/** Slim video scrubber: 3 dp track and a 12 dp dot thumb (scales up slightly while dragging). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VideoProgressSlider(
    positionState: State<Int>,
    durationMs: Int,
    onSeek: (Int) -> Unit,
    onSeekFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val activeColor = MaterialTheme.colorScheme.primary
    val inactiveColor = AppOverlays.onOverlay.copy(alpha = 0.24f)
    val safeDuration = durationMs.coerceAtLeast(1)
    val positionMs = positionState.value
    Slider(
        value = positionMs.coerceIn(0, safeDuration).toFloat(),
        onValueChange = { onSeek(it.roundToInt()) },
        onValueChangeFinished = { onSeekFinished() },
        valueRange = 0f..safeDuration.toFloat(),
        enabled = durationMs > 0,
        modifier = modifier,
        thumb = { sliderState ->
            val scale by animateFloatAsState(
                targetValue = if (sliderState.isDragging) 1.35f else 1f,
                animationSpec = tween(durationMillis = AppMotion.Short3, easing = AppMotion.StandardEasing),
                label = "videoThumbScale",
            )
            Box(
                Modifier
                    .size(12.dp)
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                    }
                    .background(activeColor, CircleShape),
            )
        },
        track = { sliderState ->
            val fraction = sliderState.coercedValueAsFraction.coerceIn(0f, 1f)
            Canvas(
                Modifier
                    .fillMaxWidth()
                    .height(3.dp),
            ) {
                val centerY = size.height / 2f
                val stroke = size.height
                drawLine(inactiveColor, Offset(0f, centerY), Offset(size.width, centerY), strokeWidth = stroke, cap = StrokeCap.Round)
                if (fraction > 0f) {
                    val endX = (size.width * fraction).coerceAtLeast(stroke / 2f)
                    drawLine(activeColor, Offset(0f, centerY), Offset(endX, centerY), strokeWidth = stroke, cap = StrokeCap.Round)
                }
            }
        },
    )
}

@Composable
private fun ZoomableImage(
    itemKey: String,
    bitmap: ImageBitmap?,
    hdBitmap: ImageBitmap?,
    thumb: ImageBitmap?,
    loading: Boolean,
    progress: Float?,
    upgrading: Boolean,
    upgradeProgress: Float?,
    error: String?,
    description: String,
    onZoomed: (Boolean) -> Unit,
    onRetry: () -> Unit,
    sharedHost: SharedPhotoHost? = null,
    sharedKey: Any? = null,
) {
    var scale by remember(itemKey) { mutableFloatStateOf(1f) }
    var offset by remember(itemKey) { mutableStateOf(Offset.Zero) }
    var container by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    var zoomJob: Job? by remember(itemKey) { mutableStateOf(null) }
    DisposableEffect(itemKey) {
        onDispose { zoomJob?.cancel() }
    }
    LaunchedEffect(scale) { onZoomed(scale > 1.001f) }

    // Double-tap zoom animates with the MD3 standard easing (medium1) instead of jumping.
    fun animateZoom(targetScale: Float, targetOffset: Offset) {
        zoomJob?.cancel()
        val fromScale = scale
        val fromOffset = offset
        zoomJob = scope.launch {
            animate(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = tween(durationMillis = AppMotion.Medium1, easing = AppMotion.StandardEasing),
            ) { fraction, _ ->
                scale = fromScale + (targetScale - fromScale) * fraction
                offset = Offset(
                    fromOffset.x + (targetOffset.x - fromOffset.x) * fraction,
                    fromOffset.y + (targetOffset.y - fromOffset.y) * fraction,
                )
            }
        }
    }

    val transformState = rememberTransformableState { zoomChange, panChange, _ ->
        zoomJob?.cancel()
        val newScale = (scale * zoomChange).coerceIn(1f, 5f)
        val maxX = container.width * (newScale - 1f) / 2f
        val maxY = container.height * (newScale - 1f) / 2f
        offset = if (newScale > 1.001f) {
            Offset(
                (offset.x + panChange.x).coerceIn(-maxX, maxX),
                (offset.y + panChange.y).coerceIn(-maxY, maxY),
            )
        } else {
            Offset.Zero
        }
        scale = newScale
    }
    val base = bitmap ?: thumb
    // Use the full-resolution decode only once zooming would upscale the base bitmap, so the fitted view
    // keeps the clean downsample and detail appears exactly when zoomed in.
    val showHd = hdBitmap != null && bitmap != null && container.width > 0 && container.height > 0 && run {
        val fit = minOf(container.width.toFloat() / bitmap.width, container.height.toFloat() / bitmap.height)
        val baseLong = maxOf(bitmap.width, bitmap.height).toFloat()
        baseLong * fit * scale > baseLong * 0.98f
    }
    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { container = it },
        contentAlignment = Alignment.Center,
    ) {
        if (base != null) {
            // Fitted photo rect (same geometry as ContentScale.Fit inside the page). The photo lives in its own
            // aspect-correct box so the shared-bounds element is exactly the visible image; gestures remain on
            // the full container above it, so double tap and pan work anywhere as before.
            val containerW = container.width
            val containerH = container.height
            val imgAspect = base.width.coerceAtLeast(1).toFloat() / base.height.coerceAtLeast(1)
            val containerAspect = if (containerH > 0) containerW.toFloat() / containerH else imgAspect
            val fitW: Int
            val fitH: Int
            if (containerW <= 0 || containerH <= 0) {
                fitW = 0
                fitH = 0
            } else if (imgAspect >= containerAspect) {
                fitW = containerW
                fitH = (containerW / imgAspect).roundToInt().coerceAtLeast(1)
            } else {
                fitH = containerH
                fitW = (containerH * imgAspect).roundToInt().coerceAtLeast(1)
            }
            val sharedModifier = if (sharedHost != null && sharedKey != null) {
                Modifier.sharedPhotoBounds(sharedHost, sharedKey)
            } else {
                Modifier
            }
            Box(
                Modifier
                    .fillMaxSize()
                    .pointerInput(itemKey, container) {
                        detectTapGestures(
                            onDoubleTap = { tap ->
                                if (scale > 1.001f) {
                                    animateZoom(1f, Offset.Zero)
                                } else {
                                    val target = 2.5f
                                    val cx = container.width / 2f
                                    val cy = container.height / 2f
                                    val maxX = container.width * (target - 1f) / 2f
                                    val maxY = container.height * (target - 1f) / 2f
                                    val targetOffset = Offset(
                                        (-(tap.x - cx) * (target - 1f)).coerceIn(-maxX, maxX),
                                        (-(tap.y - cy) * (target - 1f)).coerceIn(-maxY, maxY),
                                    )
                                    animateZoom(target, targetOffset)
                                }
                            },
                        )
                    }
                    .transformable(transformState, canPan = { scale > 1.001f }),
                contentAlignment = Alignment.Center,
            ) {
                if (fitW > 0 && fitH > 0) {
                    Box(
                        modifier = Modifier
                            .size(with(density) { fitW.toDp() }, with(density) { fitH.toDp() })
                            .then(sharedModifier)
                            .graphicsLayer {
                                scaleX = scale
                                scaleY = scale
                                translationX = offset.x
                                translationY = offset.y
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        // Crop: at rest the box has the exact photo aspect (Crop == Fit); while the
                        // shared bounds are being remeasured to the grid cell's square bounds it
                        // fills the morphed rect the same way the grid thumbnail does.
                        Image(
                            bitmap = if (showHd) hdBitmap ?: base else base,
                            contentDescription = description,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
            when {
                loading -> ViewerStatusChip(
                    text = if (progress != null) "正在加载原图 ${(progress.coerceIn(0f, 1f) * 100).roundToInt()}%" else "正在加载预览…",
                    progress = progress,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 12.dp),
                )
                upgrading -> ViewerStatusChip(
                    text = if (upgradeProgress != null) "正在加载原图 ${(upgradeProgress.coerceIn(0f, 1f) * 100).roundToInt()}%" else "正在加载原图…",
                    progress = upgradeProgress,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 12.dp),
                )
                error != null && bitmap == null -> RetryBadge(
                    message = error,
                    onRetry = onRetry,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 12.dp),
                )
            }
        } else if (loading) {
            ViewerStatusChip(
                text = if (progress != null) "正在加载原图 ${(progress.coerceIn(0f, 1f) * 100).roundToInt()}%" else "正在加载预览…",
                progress = progress,
            )
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    Icons.Rounded.Image,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.4f),
                    modifier = Modifier.size(64.dp),
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    error ?: "暂时无法生成预览",
                    style = MaterialTheme.typography.titleSmall,
                    color = Color.White.copy(alpha = 0.85f),
                )
                Spacer(Modifier.height(12.dp))
                FilledTonalButton(onClick = onRetry, shape = MaterialTheme.shapes.large) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(AppDimens.ButtonIcon))
                    Spacer(Modifier.width(6.dp))
                    Text("重试")
                }
            }
        }
    }
}

@Composable
private fun ViewerStatusChip(text: String, progress: Float?, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = AppShapes.pill,
        color = AppOverlays.panel,
        contentColor = AppOverlays.onOverlay,
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (progress != null) {
                CircularProgressIndicator(
                    progress = { progress.coerceIn(0f, 1f) },
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = Color.White.copy(alpha = 0.2f),
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(14.dp),
                )
            } else {
                CircularProgressIndicator(
                    color = MaterialTheme.colorScheme.primary,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(14.dp),
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(text, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun RetryBadge(message: String, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        color = AppOverlays.panel,
        contentColor = AppOverlays.onOverlay,
    ) {
        Row(
            Modifier.padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(message, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f, fill = false))
            TextButton(onClick = onRetry) { Text("重试", color = MaterialTheme.colorScheme.primary) }
        }
    }
}

@Stable
private class ViewerInfoSheetState(private val scope: CoroutineScope) {
    var progress by mutableFloatStateOf(0f)
        private set
    var expanded by mutableStateOf(false)
        private set
    private var settleJob: Job? = null

    fun onDragStart() {
        settleJob?.cancel()
    }

    fun onDragBy(dragDeltaY: Float, rangePx: Float) {
        apply(ViewerInfoPanelMotion.progressAfterDrag(progress, dragDeltaY, rangePx))
    }

    /** Consumes a vertical drag towards sheet travel; returns the consumed delta for nested scroll. */
    fun consumeDrag(availableY: Float, rangePx: Float): Float {
        val consumed = ViewerInfoPanelMotion.consumeDragDelta(availableY, progress, rangePx)
        if (consumed == 0f) return 0f
        onDragStart()
        apply(ViewerInfoPanelMotion.progressAfterDrag(progress, consumed, rangePx))
        return consumed
    }

    fun onDragStop(velocityY: Float, flingThresholdPx: Float) {
        settle(ViewerInfoPanelMotion.settleTarget(progress, velocityY, flingThresholdPx))
    }

    fun collapse() {
        if (progress > 0f || expanded) settle(0f)
    }

    fun reset() {
        settleJob?.cancel()
        apply(0f)
    }

    private fun settle(target: Float) {
        settleJob?.cancel()
        val from = progress
        if (from == target) {
            apply(target)
            return
        }
        settleJob = scope.launch {
            animate(
                initialValue = from,
                targetValue = target,
                animationSpec = if (target > from) {
                    tween(durationMillis = AppMotion.Medium2, easing = AppMotion.EmphasizedDecelerateEasing)
                } else {
                    tween(durationMillis = AppMotion.Medium1, easing = AppMotion.StandardEasing)
                },
            ) { value, _ -> apply(value) }
        }
    }

    private fun apply(value: Float) {
        progress = value
        expanded = value > 0.001f
    }
}

@Composable
private fun rememberViewerInfoSheetState(): ViewerInfoSheetState {
    val scope = rememberCoroutineScope()
    return remember(scope) { ViewerInfoSheetState(scope) }
}

@Stable
private class ViewerInfoSheetMetrics {
    var handleHeightPx by mutableIntStateOf(0)
    var summaryHeightPx by mutableIntStateOf(0)
    var contentHeightPx by mutableIntStateOf(0)

    val collapsedHeightPx: Int
        get() = handleHeightPx + summaryHeightPx

    /**
     * Height reached at progress 1. While the details are not composed (collapsed) the sheet is
     * sized to its collapsed height, so the first drag maps against the maximum travel and then
     * settles onto the measured content height as soon as the details are laid out.
     */
    fun expandedHeightPx(detailsVisible: Boolean, maxSheetHeightPx: Int): Int {
        val collapsed = collapsedHeightPx
        if (!detailsVisible || contentHeightPx <= summaryHeightPx) {
            return maxSheetHeightPx.coerceAtLeast(collapsed)
        }
        return (handleHeightPx + contentHeightPx).coerceAtMost(maxSheetHeightPx).coerceAtLeast(collapsed)
    }

    fun rangePx(detailsVisible: Boolean, maxSheetHeightPx: Int): Float =
        (expandedHeightPx(detailsVisible, maxSheetHeightPx) - collapsedHeightPx).coerceAtLeast(0).toFloat()
}

private fun viewerMaxSheetHeight(windowHeight: Dp): Dp =
    minOf(windowHeight - 152.dp, 800.dp).coerceAtLeast(minOf(360.dp, windowHeight - 56.dp))

/**
 * Bottom panel of the viewer built as one nested-scrolling surface: the summary + actions block
 * and the photo info rows live in the same scroll column. Dragging up grows the sheet so the
 * summary and actions travel up with the top edge until it reaches [maxSheetHeight], then the
 * same gesture continues scrolling into the info rows; dragging down scrolls the rows back to the
 * top before collapsing the sheet. The info rows are only composed while expanded so opening and
 * closing the viewer keeps the collapsed panel light.
 */
@Composable
private fun ViewerInfoSheet(
    state: ViewerInfoSheetState,
    maxSheetHeight: Dp,
    title: String,
    sizeLabel: String,
    pills: List<String>,
    rows: () -> List<Pair<String, String>>,
    modifier: Modifier = Modifier,
    actions: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val metrics = remember { ViewerInfoSheetMetrics() }
    val scrollState = rememberScrollState()
    val maxSheetHeightPx = remember(density, maxSheetHeight) { with(density) { maxSheetHeight.roundToPx() } }
    val flingThresholdPx = with(density) { ViewerInfoPanelMotion.FLING_THRESHOLD_DP.dp.toPx() }
    val handleDragState = rememberDraggableState { delta ->
        state.onDragBy(delta, metrics.rangePx(state.expanded, maxSheetHeightPx))
    }
    val handleDragModifier = Modifier.draggable(
        state = handleDragState,
        orientation = Orientation.Vertical,
        onDragStarted = { state.onDragStart() },
        onDragStopped = { velocity -> state.onDragStop(velocity, flingThresholdPx) },
    )
    val nestedScrollConnection = remember(state, scrollState, metrics, flingThresholdPx) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput) return Offset.Zero
                val range = metrics.rangePx(state.expanded, maxSheetHeightPx)
                if (range <= 0f) return Offset.Zero
                val consumed = when {
                    available.y < 0f -> state.consumeDrag(available.y, range)
                    available.y > 0f && scrollState.value == 0 -> state.consumeDrag(available.y, range)
                    else -> 0f
                }
                return Offset(0f, consumed)
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput || available.y == 0f) return Offset.Zero
                val range = metrics.rangePx(state.expanded, maxSheetHeightPx)
                if (range <= 0f) return Offset.Zero
                return Offset(0f, state.consumeDrag(available.y, range))
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (state.progress > 0f && state.progress < 1f) {
                    state.onDragStop(available.y, flingThresholdPx)
                    return available
                }
                return Velocity.Zero
            }
        }
    }
    val expanded = state.expanded
    BackHandler(enabled = expanded) {
        scope.launch {
            launch { if (scrollState.value != 0) scrollState.animateScrollTo(0) }
            state.collapse()
        }
    }
    LaunchedEffect(expanded) {
        if (!expanded) scrollState.scrollTo(0)
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .nestedScroll(nestedScrollConnection)
            .layout { measurable, constraints ->
                val collapsed = metrics.collapsedHeightPx
                if (collapsed <= 0) {
                    val placeable = measurable.measure(constraints)
                    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                } else {
                    val target = metrics.expandedHeightPx(expanded, maxSheetHeightPx)
                    val height = (collapsed + (target - collapsed) * state.progress)
                        .roundToInt()
                        .coerceIn(0, constraints.maxHeight)
                    val placeable = measurable.measure(constraints.copy(minHeight = 0, maxHeight = height))
                    layout(placeable.width, height) { placeable.place(0, 0) }
                }
            },
        shape = AppShapes.viewerSheet,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(Modifier.fillMaxWidth()) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .then(handleDragModifier)
                    .onSizeChanged { metrics.handleHeightPx = it.height }
                    .padding(top = 8.dp, bottom = 2.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .size(width = 32.dp, height = 4.dp)
                        .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f), AppShapes.pill),
                )
            }
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(scrollState, overscrollEffect = null),
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .onSizeChanged { metrics.contentHeightPx = it.height },
                ) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .onSizeChanged { metrics.summaryHeightPx = it.height }
                            .padding(horizontal = 20.dp)
                            .padding(top = 6.dp, bottom = 16.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                title,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(sizeLabel, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        }
                        Spacer(Modifier.height(8.dp))
                        InfoPills(pills)
                        Spacer(Modifier.height(14.dp))
                        actions()
                        Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
                    }
                    if (expanded) {
                        PhotoInfoRows(rows = rows)
                        Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
                    }
                }
            }
        }
    }
}

@Composable
private fun ViewerHistogram(
    imagesState: State<Map<String, ViewerImage>>,
    imageKey: String,
    modifier: Modifier = Modifier,
) {
    // Read the current image's display bitmap in this leaf only: bitmap upgrades recompose the histogram
    // panel without touching the viewer pager or info sheet.
    val bitmap by remember(imageKey) {
        derivedStateOf {
            imagesState.value[imageKey]?.let { it.bitmap ?: it.hdBitmap ?: it.thumb }
        }
    }
    PhotoHistogramPanel(bitmap = bitmap, imageKey = imageKey, modifier = modifier)
}

@Composable
private fun PhotoInfoRows(
    rows: () -> List<Pair<String, String>>,
    modifier: Modifier = Modifier,
) {
    val items = rows()
    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp),
    ) {
        Spacer(Modifier.height(4.dp))
        Text("照片信息", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(10.dp))
        items.forEachIndexed { index, (label, value) ->
            if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 10.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Text(
                    label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.width(88.dp),
                )
                Text(
                    value,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        Spacer(Modifier.height(6.dp))
    }
}

@Composable
private fun InfoSheetScrim(state: ViewerInfoSheetState, modifier: Modifier = Modifier) {
    Box(
        modifier.drawBehind {
            drawRect(Color.Black.copy(alpha = state.progress * 0.36f))
        },
    )
}

private fun cameraInfoRows(media: CameraMedia, image: ViewerImage?, downloaded: Boolean): List<Pair<String, String>> {
    val exif = image?.exif
    val rows = ArrayList<Pair<String, String>>()
    rows.add("文件名" to media.fileName)
    rows.add(
        "类型" to when (media.kind) {
            MediaKind.RAW -> "RAW 原片（${media.extension}）"
            MediaKind.VIDEO -> "视频（${media.extension}）"
            MediaKind.PHOTO -> "JPEG 照片"
            MediaKind.OTHER -> media.extension
        }
    )
    rows.add("大小" to formatBytes(media.size))
    orientedDimensions(exif, media.width, media.height)?.let { rows.add("分辨率" to it) }
    (formatExifDateTime(exif?.dateTimeOriginal, exif?.offsetTimeOriginal) ?: formatDateTime(media.captureTimeMillis).takeIf { it != "时间未知" })
        ?.let { rows.add("拍摄时间" to it) }
    appendExifRows(rows, exif)
    rows.add(
        "状态" to if (downloaded) "已下载到本机图库" else "位于相机存储卡"
    )
    return rows
}

private fun localInfoRows(media: LocalMedia, image: ViewerImage?): List<Pair<String, String>> {
    val exif = image?.exif
    val rows = ArrayList<Pair<String, String>>()
    rows.add("文件名" to media.displayName)
    rows.add(
        "类型" to when {
            media.isVideo -> "视频"
            media.isRaw -> "RAW 原片"
            else -> "照片"
        }
    )
    rows.add("大小" to formatBytes(media.size))
    orientedDimensions(exif, media.width, media.height)?.let { rows.add("分辨率" to it) }
    (formatExifDateTime(exif?.dateTimeOriginal, exif?.offsetTimeOriginal) ?: formatDateTime(media.dateMillis).takeIf { it != "时间未知" })
        ?.let { rows.add("拍摄时间" to it) }
    appendExifRows(rows, exif)
    rows.add("位置" to "Pictures/NikonST")
    return rows
}

/** Complete shooting details available from the file's EXIF (empty string rows are omitted). */
private fun appendExifRows(rows: MutableList<Pair<String, String>>, exif: PhotoExif?) {
    if (exif == null) return
    exif.cameraLabel?.let { rows.add("相机" to it) }
    exif.make?.takeIf { it != exif.cameraLabel }?.let { rows.add("厂商" to it) }
    exif.lens?.let { rows.add("镜头" to it) }
    formatExposureTime(exif.exposureTimeSeconds)?.let { rows.add("快门" to it) }
    formatAperture(exif.fNumber)?.let { rows.add("光圈" to it) }
    exif.iso?.let { rows.add("ISO" to "ISO $it") }
    formatExposureBias(exif.exposureBias)?.let { rows.add("曝光补偿" to it) }
    formatExposureProgram(exif.exposureProgram)?.let { rows.add("曝光程序" to it) }
    formatMeteringMode(exif.meteringMode)?.let { rows.add("测光模式" to it) }
    formatFlash(exif.flash)?.let { rows.add("闪光灯" to it) }
    formatWhiteBalance(exif.whiteBalance)?.let { rows.add("白平衡" to it) }
    formatFocalLength(exif.focalLengthMm)?.let { rows.add("焦距" to it) }
    exif.focalLength35mm?.let { rows.add("等效焦距" to "$it mm") }
    formatColorSpace(exif.colorSpace)?.let { rows.add("色彩空间" to it) }
    exif.software?.let { rows.add("固件/软件" to it) }
    formatGps(exif.gpsLatitude, exif.gpsLongitude, exif.gpsAltitude)?.let { rows.add("GPS 位置" to it) }
}

private fun orientedDimensions(exif: PhotoExif?, fallbackWidth: Int, fallbackHeight: Int): String? {
    val w = exif?.pixelWidth?.takeIf { it > 0 }
    val h = exif?.pixelHeight?.takeIf { it > 0 }
    if (w != null && h != null) {
        val swap = exif.orientation in 5..8
        val ow = if (swap) h else w
        val oh = if (swap) w else h
        val mp = formatMegapixels(ow, oh)
        return if (mp != null) "$ow × $oh · $mp" else "$ow × $oh"
    }
    if (fallbackWidth > 0 && fallbackHeight > 0) {
        val mp = formatMegapixels(fallbackWidth, fallbackHeight)
        return if (mp != null) "$fallbackWidth × $fallbackHeight · $mp" else "$fallbackWidth × $fallbackHeight"
    }
    return null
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
                shape = AppShapes.badge,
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
