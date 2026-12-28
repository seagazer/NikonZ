package com.seagazer.nikz.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seagazer.nikz.MainTab
import com.seagazer.nikz.MainViewModel
import com.seagazer.nikz.connection.CameraState
import com.seagazer.nikz.data.LocalMedia
import kotlinx.coroutines.launch

private sealed interface LocalEntry {
    data class Header(val label: String, val key: String) : LocalEntry
    data class Cell(val local: LocalMedia, val index: Int) : LocalEntry
}

private val DateHeaderTopPadding = 14.dp
private val DateHeaderBottomPadding = 6.dp

@Composable
fun LocalScreen(
    vm: MainViewModel,
    gridState: LazyGridState,
    modifier: Modifier = Modifier,
    photoHost: SharedPhotoHost? = null,
    sharedCellIdState: State<Long?>? = null,
    onOpenLocal: ((List<LocalMedia>, Int) -> Unit)? = null,
) {
    // Hold the State object without reading its value here: each cell derives its own entry, so one
    // thumbnail arriving only recomposes that cell instead of the whole screen and grid.
    val thumbsState = vm.localThumbs.collectAsStateWithLifecycle()
    val loading by vm.localLoading.collectAsStateWithLifecycle()
    val sessionState by vm.sessionState.collectAsStateWithLifecycle()
    val thumbEpoch by vm.thumbEpoch.collectAsStateWithLifecycle()

    val localMedia by vm.localMedia.collectAsStateWithLifecycle()
    val timeline by vm.localTimeline.collectAsStateWithLifecycle()
    val entries = remember(localMedia, timeline) {
        buildList<LocalEntry> {
            if (!timeline) {
                localMedia.forEachIndexed { index, local -> add(LocalEntry.Cell(local, index)) }
                return@buildList
            }
            val labeler = DateLabeler()
            var last: String? = null
            var headerOrdinal = 0
            localMedia.forEachIndexed { index, local ->
                val label = labeler.label(local.dateMillis)
                if (label != last) {
                    add(LocalEntry.Header(label, "lh:${headerOrdinal++}:$label"))
                    last = label
                }
                add(LocalEntry.Cell(local, index))
            }
        }
    }
    val totalBytes = remember(localMedia) { localMedia.sumOf { it.size } }
    val headerFlags = remember(entries) { entries.map { it is LocalEntry.Header } }
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val headerTextStyle = MaterialTheme.typography.titleSmall
    val headerHeightPx = remember(density, headerTextStyle, textMeasurer) {
        val textHeight = listOf("今天", "12月25日 星期五").maxOf { sample ->
            textMeasurer.measure(sample, style = headerTextStyle, maxLines = 1).size.height
        }
        textHeight + with(density) { (DateHeaderTopPadding + DateHeaderBottomPadding).roundToPx() }
    }
    val gridGapPx = remember(density) { with(density) { AppDimens.GridGap.roundToPx() } }
    val scope = rememberCoroutineScope()
    var pullRefreshing by remember { mutableStateOf(false) }
    LaunchedEffect(loading) { if (!loading) pullRefreshing = false }
    val showInitialLoading = loading && localMedia.isEmpty() && !pullRefreshing
    val pullState = rememberPullToRefreshState()

    Column(modifier.fillMaxSize()) {
        AppTopBar(
            title = "本地照片",
            subtitle = if (localMedia.isNotEmpty()) {
                "共 ${localMedia.size} 个文件 · ${formatBytes(totalBytes)} · 图库/Pictures/NikonST"
            } else {
                null
            },
            onTitleDoubleTap = if (localMedia.isNotEmpty()) {
                {
                    scope.launch {
                        val cellSizePx = gridState.layoutInfo.visibleItemsInfo
                            .firstOrNull { (it.key as? String)?.startsWith("lc:") == true }
                            ?.size
                            ?.height
                        if (cellSizePx != null) {
                            LocalGalleryScroll.animateScrollToTop(
                                state = gridState,
                                isHeader = headerFlags,
                                cellSizePx = cellSizePx,
                                headerHeightPx = headerHeightPx,
                                gapPx = gridGapPx,
                                density = density,
                            )
                        } else {
                            gridState.animateScrollToItem(0)
                        }
                    }
                }
            } else {
                null
            },
        )
        if (localMedia.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .toggleable(
                        value = timeline,
                        role = Role.Switch,
                        onValueChange = { vm.setLocalTimeline(it) },
                    )
                    .padding(horizontal = AppDimens.PageHorizontal),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "时间线",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Switch(checked = timeline, onCheckedChange = null)
            }
        }
        if (showInitialLoading) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            return@Column
        }
        PullToRefreshBox(
            isRefreshing = loading,
            onRefresh = {
                pullRefreshing = true
                vm.refreshLocalWithLoading()
            },
            state = pullState,
            modifier = Modifier.fillMaxSize(),
            indicator = {
                PullToRefreshDefaults.Indicator(
                    state = pullState,
                    isRefreshing = loading,
                    modifier = Modifier.align(Alignment.TopCenter),
                    color = MaterialTheme.colorScheme.primary,
                )
            },
        ) {
            if (localMedia.isEmpty()) {
                LazyColumn(Modifier.fillMaxSize()) {
                    item {
                        Box(Modifier.fillParentMaxSize(), contentAlignment = Alignment.Center) {
                            val connected = sessionState is CameraState.Connected
                            EmptyState(
                                icon = Icons.Rounded.PhotoLibrary,
                                title = "还没有本地照片",
                                text = "从相机下载的原图会保存到系统图库 Pictures/NikonST，并汇总显示在这里。",
                                actionLabel = if (connected) "去相机相册" else "去连接相机",
                                onAction = {
                                    if (connected) vm.switchTab(MainTab.CAMERA) else {
                                        vm.switchTab(MainTab.CONNECT)
                                        vm.startScan(autoConnect = true)
                                    }
                                },
                            )
                        }
                    }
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
                            span = { entry -> if (entry is LocalEntry.Header) GridItemSpan(maxLineSpan) else GridItemSpan(1) },
                            key = { entry ->
                                when (entry) {
                                    is LocalEntry.Header -> entry.key
                                    is LocalEntry.Cell -> "lc:${entry.local.id}"
                                }
                            },
                            contentType = { entry -> if (entry is LocalEntry.Header) "lh" else "lc" },
                        ) { entry ->
                            when (entry) {
                                is LocalEntry.Header -> {
                                    Text(
                                        entry.label,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(
                                            start = 4.dp,
                                            top = DateHeaderTopPadding,
                                            bottom = DateHeaderBottomPadding,
                                        ),
                                    )
                                }
                                is LocalEntry.Cell -> {
                                    LocalCell(
                                        vm = vm,
                                        local = entry.local,
                                        index = entry.index,
                                        items = localMedia,
                                        thumbsState = thumbsState,
                                        epoch = thumbEpoch,
                                        photoHost = photoHost,
                                        sharedCellIdState = sharedCellIdState,
                                        onOpenLocal = onOpenLocal,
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
}

@Composable
private fun LocalCell(
    vm: MainViewModel,
    local: LocalMedia,
    index: Int,
    items: List<LocalMedia>,
    thumbsState: State<Map<Long, ImageBitmap>>,
    epoch: Int,
    photoHost: SharedPhotoHost?,
    sharedCellIdState: State<Long?>?,
    onOpenLocal: ((List<LocalMedia>, Int) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val thumb by remember(local.id) { derivedStateOf { thumbsState.value[local.id] } }
    val sharedKey = remember(local.id) { localPhotoSharedKey(local.id) }
    // sharedBounds records the content into a GraphicsLayer on every draw; only arm it for the cell that is
    // actually morphing into/out of the viewer, never for all visible grid cells during normal scrolling.
    // The id is read through a per-cell derived state so a tap/swipe toggles only the two cells involved
    // instead of recomposing the whole screen and every visible cell.
    val sharedActive by remember(local.id, photoHost) {
        derivedStateOf {
            photoHost != null && !local.isVideo && sharedCellIdState?.value == local.id
        }
    }
    LaunchedEffect(local.id, epoch) { vm.requestLocalThumb(local) }
    Box(
        modifier
            .aspectRatio(1f)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(role = Role.Image, onClickLabel = "查看 ${local.displayName}") {
                if (onOpenLocal != null) onOpenLocal(items, index) else vm.openLocalViewer(items, index)
            }
            .semantics { contentDescription = "本地照片 ${local.displayName}" },
    ) {
        // Decoded thumbnails keep the photo's true aspect ratio; Crop fills the square cell edge to edge
        // (no letterboxing / black bars). The shared-bounds modifier morphs this photo into the viewer.
        FadeInThumbnail(
            bitmap = thumb,
            modifier = Modifier
                .fillMaxSize()
                .sharedPhotoBounds(
                    host = if (sharedActive) photoHost else null,
                    key = sharedKey,
                ),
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
        if (local.isVideo) {
            Surface(
                shape = AppShapes.badge,
                color = AppOverlays.badge,
                contentColor = AppOverlays.onOverlay,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(6.dp),
            ) {
                Text(
                    "视频",
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}
