package com.nikonst.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocalScreen(vm: MainViewModel, modifier: Modifier = Modifier) {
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
        TopAppBar(
            title = {
                Column {
                    Text("本地照片", fontWeight = FontWeight.SemiBold)
                    if (localMedia.isNotEmpty()) {
                        Text(
                            "共 ${localMedia.size} 个文件 · ${formatBytes(localMedia.sumOf { it.size })} · 图库/Pictures/NikonST",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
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

        if (loading) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 4.dp, end = 4.dp, bottom = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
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
                            modifier = Modifier.padding(start = 8.dp, top = 12.dp, bottom = 4.dp),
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
                        )
                    }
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
    thumb: ImageBitmap?,
    epoch: Int,
) {
    LaunchedEffect(local.id, epoch) { vm.requestLocalThumb(local) }
    val shape = RoundedCornerShape(12.dp)
    Box(
        Modifier
            .aspectRatio(1f)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(role = Role.Image, onClickLabel = "查看 ${local.displayName}") { vm.openLocalViewer(items, index) }
            .semantics { contentDescription = "本地照片 ${local.displayName}" },
    ) {
        if (thumb != null) {
            Image(
                bitmap = thumb,
                contentDescription = local.displayName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(
                Icons.Rounded.Image,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f),
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(34.dp),
            )
        }
        if (local.isVideo) {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = Color.Black.copy(alpha = 0.64f),
                contentColor = Color.White,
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
