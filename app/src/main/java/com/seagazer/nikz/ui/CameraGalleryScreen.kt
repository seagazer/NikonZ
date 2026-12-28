package com.seagazer.nikz.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seagazer.nikz.MainTab
import com.seagazer.nikz.MainViewModel
import com.seagazer.nikz.MediaFilter
import com.seagazer.nikz.connection.CameraState
import com.seagazer.nikz.protocol.AccessMode
import com.seagazer.nikz.protocol.CameraMedia
import com.seagazer.nikz.protocol.MediaKind
import com.seagazer.nikz.transfer.TransferStatus

private sealed interface GalleryEntry {
    data class Header(val label: String, val key: String) : GalleryEntry
    data class Cell(val media: CameraMedia, val index: Int) : GalleryEntry
}

@Composable
fun CameraGalleryScreen(
    vm: MainViewModel,
    state: CameraState,
    gridState: LazyGridState,
    modifier: Modifier = Modifier,
) {
    if (state !is CameraState.Connected) {
        Column(modifier.fillMaxSize()) {
            AppTopBar(title = "相机相册")
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                EmptyState(
                    icon = Icons.Rounded.PhotoLibrary,
                    title = "尚未连接相机",
                    text = "通过 Wi-Fi 或 USB 数据线连接相机后，即可在这里预览相机中的照片并勾选下载。",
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

    val transferSnapshotState = vm.transferSnapshot.collectAsStateWithLifecycle()
    val thumbsState = vm.cameraThumbs.collectAsStateWithLifecycle()
    val localMedia by vm.localMedia.collectAsStateWithLifecycle()
    val filter by vm.mediaFilter.collectAsStateWithLifecycle()
    val selection by vm.selection.collectAsStateWithLifecycle()
    val thumbEpoch by vm.thumbEpoch.collectAsStateWithLifecycle()
    var menuOpen by remember { mutableStateOf(false) }

    val all = state.listing.items
    val visible = remember(all, filter) { vm.filteredMedia(all, filter) }
    // Derived set: progress ticks during a transfer keep the same completed IDs, so this only invalidates when
    // a task actually finishes instead of recomposing the screen ~12 times a second.
    val completedTaskIds by remember {
        derivedStateOf {
            transferSnapshotState.value.tasks.asSequence()
                .filter { it.status == TransferStatus.COMPLETED }
                .map { it.id }
                .toSet()
        }
    }
    val selectableCount = remember(visible, localMedia, completedTaskIds) {
        visible.count { media -> !vm.isDownloaded(state.cameraKey, media, completedTaskIds) }
    }
    val kindCounts = remember(all) { all.groupingBy { it.kind }.eachCount() }
    val entries = remember(visible) {
        buildList<GalleryEntry> {
            val labeler = DateLabeler()
            var lastLabel: String? = null
            var headerOrdinal = 0
            visible.forEachIndexed { index, media ->
                val label = labeler.label(media.captureTimeMillis)
                if (label != lastLabel) {
                    add(GalleryEntry.Header(label, "h:${headerOrdinal++}:$label"))
                    lastLabel = label
                }
                add(GalleryEntry.Cell(media, index))
            }
        }
    }

    Column(modifier.fillMaxSize()) {
        AppTopBar(
            title = "",
            subtitle = "${modeLabel(state.mode)} · ${all.size} 个文件 · ${formatBytes(state.listing.totalBytes)}",
            titleContent = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        state.cameraName,
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            },
            actions = {
                IconButton(onClick = vm::refreshCamera, enabled = !state.refreshing) {
                    AnimatedContent(
                        targetState = state.refreshing,
                        transitionSpec = { fadeIn(tween(AppMotion.Short3)) togetherWith fadeOut(tween(AppMotion.Short3)) },
                        label = "refreshIcon",
                    ) { refreshing ->
                        if (refreshing) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Rounded.Refresh, contentDescription = "刷新相机相册")
                        }
                    }
                }
                Box {
                    IconButton(onClick = { menuOpen = true }) {
                        Icon(Icons.Rounded.MoreVert, contentDescription = "更多操作")
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text("重新配对相机") },
                            onClick = {
                                menuOpen = false
                                vm.toast("如相机需要重新配对，请在相机上重建配置文件后按提示操作")
                                vm.rePair()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("断开连接") },
                            onClick = {
                                menuOpen = false
                                vm.disconnect()
                            },
                        )
                    }
                }
            },
        )

        if (all.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                EmptyState(
                    icon = Icons.Rounded.PhotoLibrary,
                    title = "没有可显示的照片",
                    text = if (state.mode == AccessMode.UNKNOWN)
                        "相机没有返回可读取的文件。请确认已插入存储卡，并点击右上角刷新。"
                    else "相机存储卡内没有照片或视频。拍摄后点击右上角刷新即可。",
                    actionLabel = "刷新",
                    onAction = vm::refreshCamera,
                )
            }
            return@Column
        }

        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = AppDimens.PageHorizontal),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MediaFilter.entries.forEach { option ->
                val count = when (option) {
                    MediaFilter.ALL -> all.size
                    MediaFilter.PHOTO -> kindCounts[MediaKind.PHOTO] ?: 0
                    MediaFilter.RAW -> kindCounts[MediaKind.RAW] ?: 0
                    MediaFilter.VIDEO -> kindCounts[MediaKind.VIDEO] ?: 0
                }
                FilterChip(
                    selected = filter == option,
                    onClick = { vm.setFilter(option) },
                    label = { Text("${option.label} $count") },
                    leadingIcon = if (filter == option) {
                        { Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(AppDimens.IconSmall)) }
                    } else null,
                )
            }
            TextButton(onClick = { vm.selectAll(visible) }, enabled = selectableCount > 0) {
                Icon(Icons.Rounded.FilterList, contentDescription = null, modifier = Modifier.size(AppDimens.IconSmall))
                Spacer(Modifier.width(4.dp))
                Text("全选")
            }
        }

        if (visible.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    "「${filter.label}」分类下暂无文件",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            Box(Modifier.fillMaxSize()) {
                LazyVerticalGrid(
                    state = gridState,
                    columns = GridCells.Fixed(3),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = AppDimens.GridEdge,
                        end = AppDimens.GridEdge,
                        top = AppDimens.ContentTop,
                        bottom = AppDimens.GridBottom,
                    ),
                    horizontalArrangement = Arrangement.spacedBy(AppDimens.GridGap),
                    verticalArrangement = Arrangement.spacedBy(AppDimens.GridGap),
                ) {
                    items(
                        items = entries,
                        span = { entry -> if (entry is GalleryEntry.Header) GridItemSpan(maxLineSpan) else GridItemSpan(1) },
                        key = { entry ->
                            when (entry) {
                                is GalleryEntry.Header -> entry.key
                                is GalleryEntry.Cell -> "c:${entry.media.handle}:${entry.media.size}"
                            }
                        },
                        contentType = { entry -> if (entry is GalleryEntry.Header) "gh" else "gc" },
                    ) { entry ->
                        when (entry) {
                            is GalleryEntry.Header -> {
                                Text(
                                    entry.label,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(start = 4.dp, top = 14.dp, bottom = 6.dp),
                                )
                            }
                            is GalleryEntry.Cell -> {
                                val key = vm.thumbKey(state.cameraKey, entry.media)
                                val downloaded = vm.isDownloaded(state.cameraKey, entry.media, completedTaskIds)
                                CameraCell(
                                    vm = vm,
                                    cameraKey = state.cameraKey,
                                    key = key,
                                    media = entry.media,
                                    index = entry.index,
                                    visible = visible,
                                    thumbsState = thumbsState,
                                    selected = entry.media.handle in selection && !downloaded,
                                    downloaded = downloaded,
                                    epoch = thumbEpoch,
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
                androidx.compose.animation.AnimatedVisibility(
                    visible = state.refreshing,
                    enter = fadeIn(tween(AppMotion.Short3)),
                    exit = fadeOut(tween(AppMotion.Short3)),
                    modifier = Modifier.align(Alignment.TopCenter),
                ) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                AutoHideScrollbar(
                    state = gridState,
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .fillMaxHeight()
                        .padding(top = 6.dp, bottom = AppDimens.GridBottom + 6.dp, end = 3.dp)
                        .width(GridScrollbarWidth),
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CameraCell(
    vm: MainViewModel,
    cameraKey: String,
    key: String,
    media: CameraMedia,
    index: Int,
    visible: List<CameraMedia>,
    thumbsState: State<Map<String, ImageBitmap>>,
    selected: Boolean,
    downloaded: Boolean,
    epoch: Int,
    modifier: Modifier = Modifier,
) {
    val thumb by remember(key) { derivedStateOf { thumbsState.value[key] } }
    LaunchedEffect(key, epoch) { vm.requestThumb(media) }
    val scrimAlpha by animateFloatAsState(
        targetValue = if (downloaded) 1f else 0f,
        animationSpec = tween(AppMotion.Short4, easing = AppMotion.StandardEasing),
        label = "downloadedScrim",
    )
    val circleFill by androidx.compose.animation.animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.primary else AppOverlays.unselectedFill,
        animationSpec = tween(AppMotion.Short3, easing = AppMotion.StandardEasing),
        label = "selectFill",
    )
    val circleBorder by androidx.compose.animation.animateColorAsState(
        targetValue = if (selected) Color.Transparent else AppOverlays.focusRing,
        animationSpec = tween(AppMotion.Short3, easing = AppMotion.StandardEasing),
        label = "selectBorder",
    )
    Box(
        modifier
            .aspectRatio(1f)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .combinedClickable(
                role = Role.Image,
                onClickLabel = "预览 ${media.fileName}",
                onLongClickLabel = if (downloaded) null else "选择 ${media.fileName}",
                onClick = { vm.openCameraViewer(visible, index) },
                onLongClick = if (downloaded) ({}) else ({ vm.toggleSelect(media) }),
            ),
    ) {
        FadeInThumbnail(
            bitmap = thumb,
            modifier = Modifier.fillMaxSize(),
            contentDescription = media.fileName,
            placeholder = {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Rounded.Image,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f),
                        modifier = Modifier.size(34.dp),
                    )
                }
            },
        )

        // Grey-black scrim marks already-downloaded photos; their download checkbox is hidden while local copies exist.
        if (scrimAlpha > 0.001f) {
            Box(
                Modifier
                    .matchParentSize()
                    .background(AppOverlays.scrim.copy(alpha = AppOverlays.scrim.alpha * scrimAlpha)),
            )
        }

        val kindLabel = when (media.kind) {
            MediaKind.RAW -> "RAW"
            MediaKind.VIDEO -> "视频"
            MediaKind.OTHER -> "文件"
            MediaKind.PHOTO -> null
        }
        if (kindLabel != null) {
            Surface(
                shape = AppShapes.badge,
                color = AppOverlays.badge,
                contentColor = AppOverlays.onOverlay,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(6.dp),
            ) {
                Text(
                    kindLabel,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        AnimatedVisibility(
            visible = downloaded,
            enter = fadeIn(tween(AppMotion.Short3)) +
                scaleIn(initialScale = 0.5f, animationSpec = tween(AppMotion.Short4, easing = AppMotion.EmphasizedDecelerateEasing)),
            exit = fadeOut(tween(AppMotion.Short2)) + scaleOut(targetScale = 0.6f, animationSpec = tween(AppMotion.Short2)),
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(6.dp),
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(24.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.Check, contentDescription = "已下载", modifier = Modifier.size(15.dp))
                }
            }
        }

        val selectDesc = if (selected) "取消选择 ${media.fileName}" else "选择 ${media.fileName}"
        // Locally downloaded photos keep their scrim/badge but cannot be selected for a duplicate download.
        if (!downloaded) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(5.dp)
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(circleFill)
                    .border(BorderStroke(1.5.dp, circleBorder), CircleShape)
                    .clickable(role = Role.Checkbox, onClick = { vm.toggleSelect(media) })
                    .semantics { contentDescription = selectDesc },
                contentAlignment = Alignment.Center,
            ) {
                AnimatedVisibility(
                    visible = selected,
                    enter = fadeIn(tween(AppMotion.Short3)) +
                        scaleIn(initialScale = 0.4f, animationSpec = tween(AppMotion.Short4, easing = AppMotion.EmphasizedDecelerateEasing)),
                    exit = fadeOut(tween(AppMotion.Short2)) + scaleOut(targetScale = 0.6f, animationSpec = tween(AppMotion.Short2)),
                ) {
                    Icon(
                        Icons.Rounded.Check,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

fun modeLabel(mode: AccessMode): String = when (mode) {
    AccessMode.DIRECT -> "尼康直读 · 0x9431"
    AccessMode.STANDARD -> "标准 PTP 对象模式"
    AccessMode.UNKNOWN -> "等待刷新"
}
