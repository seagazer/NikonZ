package com.nikonst.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nikonst.app.MainTab
import com.nikonst.app.MainViewModel
import com.nikonst.app.connection.CameraState
import com.nikonst.app.data.LocalMedia

private sealed interface LocalEntry {
    data class Header(val label: String) : LocalEntry
    data class Cell(val local: LocalMedia, val index: Int) : LocalEntry
}

@Composable
fun LocalScreen(
    vm: MainViewModel,
    gridState: LazyGridState,
    modifier: Modifier = Modifier,
    photoHost: SharedPhotoHost? = null,
) {
    val localMedia by vm.localMedia.collectAsStateWithLifecycle()
    val loading by vm.localLoading.collectAsStateWithLifecycle()
    val thumbs by vm.localThumbs.collectAsStateWithLifecycle()
    val sessionState by vm.sessionState.collectAsStateWithLifecycle()
    val thumbEpoch by vm.thumbEpoch.collectAsStateWithLifecycle()

    val entries = remember(localMedia) {
        buildList<LocalEntry> {
            var last: String? = null
            localMedia.forEachIndexed { index, local ->
                val label = formatDateLabel(local.dateMillis)
                if (label != last) {
                    add(LocalEntry.Header(label))
                    last = label
                }
                add(LocalEntry.Cell(local, index))
            }
        }
    }

    Column(modifier.fillMaxSize()) {
        AppTopBar(
            title = "本地照片",
            subtitle = if (localMedia.isNotEmpty()) {
                "共 ${localMedia.size} 个文件 · ${formatBytes(localMedia.sumOf { it.size })} · 图库/Pictures/NikonST"
            } else {
                null
            },
            actions = {
                IconButton(onClick = vm::refreshLocal) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "刷新本地相册")
                }
            },
        )
        if (loading && localMedia.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            return@Column
        }
        if (localMedia.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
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
            return@Column
        }

        AnimatedVisibility(
            visible = loading,
            enter = fadeIn(tween(AppMotion.Short3)),
            exit = fadeOut(tween(AppMotion.Short3)),
        ) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        Box(Modifier.fillMaxSize()) {
            LazyVerticalGrid(
                state = gridState,
                columns = GridCells.Fixed(3),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = AppDimens.GridEdge,
                    end = AppDimens.GridEdge,
                    top = 4.dp,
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
                            is LocalEntry.Header -> "lh:${entry.label}"
                            is LocalEntry.Cell -> "lc:${entry.local.id}"
                        }
                    },
                ) { entry ->
                    when (entry) {
                        is LocalEntry.Header -> {
                            Text(
                                entry.label,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 4.dp, top = 14.dp, bottom = 6.dp),
                            )
                        }
                        is LocalEntry.Cell -> {
                            LocalCell(
                                vm = vm,
                                local = entry.local,
                                index = entry.index,
                                items = localMedia,
                                thumb = thumbs[entry.local.id],
                                epoch = thumbEpoch,
                                photoHost = photoHost,
                                modifier = Modifier.animateItem(),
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

@Composable
private fun LocalCell(
    vm: MainViewModel,
    local: LocalMedia,
    index: Int,
    items: List<LocalMedia>,
    thumb: ImageBitmap?,
    epoch: Int,
    photoHost: SharedPhotoHost?,
    modifier: Modifier = Modifier,
) {
    LaunchedEffect(local.id, epoch) { vm.requestLocalThumb(local) }
    Box(
        modifier
            .aspectRatio(1f)
            .clip(AppShapes.cell)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(role = Role.Image, onClickLabel = "查看 ${local.displayName}") { vm.openLocalViewer(items, index) }
            .semantics { contentDescription = "本地照片 ${local.displayName}" },
    ) {
        Crossfade(
            targetState = thumb,
            animationSpec = tween(durationMillis = AppMotion.Short4, easing = AppMotion.StandardEasing),
            label = "localThumb",
        ) { bitmap ->
            if (bitmap != null) {
                // Decoded thumbnails keep the photo's true aspect ratio; Crop fills the square cell edge to edge
                // (no letterboxing / black bars). The shared-bounds modifier morphs this photo into the viewer.
                Image(
                    bitmap = bitmap,
                    contentDescription = local.displayName,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .sharedPhotoBounds(
                            host = if (local.isVideo) null else photoHost,
                            key = localPhotoSharedKey(local.id),
                        )
                        .clip(AppShapes.cell),
                )
            } else {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Rounded.Image,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f),
                        modifier = Modifier.size(34.dp),
                    )
                }
            }
        }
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
