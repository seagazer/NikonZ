package com.seagazer.nikz.ui

import android.app.Activity
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.SettingsRemote
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seagazer.nikz.MainTab
import com.seagazer.nikz.MainViewModel
import com.seagazer.nikz.ViewerState
import com.seagazer.nikz.connection.CameraState
import com.seagazer.nikz.data.LocalMedia
import com.seagazer.nikz.data.ThemeMode
import com.seagazer.nikz.protocol.CameraMedia
import com.seagazer.nikz.transfer.TransferStatus
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

private const val LOCAL_SHARED_CELL_LINGER_MS = 450L
/** Outlives the 320 ms shared-bounds morph so the leaving page is only disposed after the animation. */
private const val VIEWER_SWITCH_DISPOSE_HOLD_MS = 360

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun NikonStRoot(vm: MainViewModel) {
    val themeMode by vm.themeMode.collectAsStateWithLifecycle()
    val darkTheme = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    NikonStTheme(darkTheme = darkTheme) {
        // Only navigation-level state is collected at the root. Transfer progress, discovery status, USB
        // events and live-view frames are collected in the small composables that actually show them so a
        // high-frequency tick never recomposes the scaffold, the active tab or the other tabs' screens.
        val sessionState by vm.sessionState.collectAsStateWithLifecycle()
        val tab by vm.tab.collectAsStateWithLifecycle()
        val viewer by vm.viewer.collectAsStateWithLifecycle()
        val selection by vm.selection.collectAsStateWithLifecycle()
        val showSettings by vm.showSettings.collectAsStateWithLifecycle()
        val snackbarHostState = remember { SnackbarHostState() }
        // Hoisted above the viewer/tab switches so both grids keep their scroll position when a
        // full-screen viewer opens and closes (or when switching tabs).
        val cameraGridState = rememberLazyGridState()
        val localGridState = rememberLazyGridState()

        val view = LocalView.current
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val controller = WindowCompat.getInsetsController(window, view)
            val lightBars = viewer == null && !darkTheme
            controller.isAppearanceLightStatusBars = lightBars
            controller.isAppearanceLightNavigationBars = lightBars
        }

        KeepScreenOnEffect(vm)

        LaunchedEffect(Unit) {
            vm.uiMessages.collect { snackbarHostState.showSnackbar(it) }
        }
        LaunchedEffect(Unit) {
            vm.sessionMessages.collect { snackbarHostState.showSnackbar(it) }
        }

        val activeViewer = viewer
        // Only the grid cell that participates in the local photo container transform carries the shared-bounds
        // modifier. Attaching it to every cell made each thumbnail record into its own GraphicsLayer every
        // frame while scrolling; here it is armed on tap and kept briefly for the closing morph. The id is
        // handed to the grid as a State object so changing it does not recompose the screen or every cell.
        val localSharedCellIdState = remember { mutableStateOf<Long?>(null) }
        LaunchedEffect(activeViewer) {
            when (val v = activeViewer) {
                is ViewerState.Local -> localSharedCellIdState.value = v.state.current.id
                is ViewerState.Camera -> localSharedCellIdState.value = null
                null -> {
                    delay(LOCAL_SHARED_CELL_LINGER_MS)
                    localSharedCellIdState.value = null
                }
            }
        }
        val openLocalViewer = remember(vm) {
            { items: List<LocalMedia>, index: Int ->
                localSharedCellIdState.value = items.getOrNull(index)?.id
                vm.openLocalViewer(items, index)
            }
        }
        BackHandler(enabled = activeViewer != null) { vm.closeViewer() }
        BackHandler(enabled = activeViewer == null && tab == MainTab.CAMERA && selection.isNotEmpty()) { vm.clearSelection() }
        BackHandler(enabled = activeViewer == null && tab != MainTab.CONNECT && !(tab == MainTab.CAMERA && selection.isNotEmpty())) {
            vm.switchTab(MainTab.CONNECT)
        }

        // Shared element host for the local grid → full-screen viewer container transform. The root
        // AnimatedContent below switches between the main scaffold and the viewer; the shared photo is
        // rendered in SharedTransitionLayout's overlay while both contents exist during the transition.
        SharedTransitionLayout(Modifier.fillMaxSize()) {
            AnimatedContent(
                targetState = activeViewer,
                contentKey = { if (it != null) "viewer" else "main" },
                modifier = Modifier.fillMaxSize(),
                transitionSpec = {
                    val opening = targetState != null
                    // The shared photo performs the container transform; the surrounding pages only fade so
                    // the pager's neighbouring pages never peek in during the transition. Both pages hold
                    // their fully-transparent state until the 320 ms shared-bounds morph is over: AnimatedContent
                    // disposes the leaving page when its exit animation ends, and disposing the whole grid
                    // (18 cells, effects, lazy subcomposition) mid-morph dropped a frame ~120 ms in.
                    val enter = if (opening) {
                        fadeIn(tween(durationMillis = AppMotion.Short4, delayMillis = 60, easing = AppMotion.StandardEasing))
                    } else {
                        fadeIn(tween(durationMillis = 220, delayMillis = 60, easing = AppMotion.StandardEasing))
                    }
                    val exit = if (opening) {
                        fadeOut(
                            keyframes {
                                durationMillis = VIEWER_SWITCH_DISPOSE_HOLD_MS
                                1f at 0
                                0f at 120 using AppMotion.StandardAccelerateEasing
                            },
                        )
                    } else {
                        fadeOut(
                            keyframes {
                                durationMillis = VIEWER_SWITCH_DISPOSE_HOLD_MS
                                1f at 0
                                0f at 150 using AppMotion.StandardEasing
                            },
                        )
                    }
                    enter togetherWith exit
                },
                label = "viewerSwitch",
            ) { targetViewer ->
                val visibilityScope = this
                val photoHost = remember(visibilityScope) {
                    SharedPhotoHost(this@SharedTransitionLayout, visibilityScope)
                }
                if (targetViewer != null) {
                    ViewerScreen(
                        vm = vm,
                        viewer = targetViewer,
                        modifier = Modifier.fillMaxSize(),
                        photoHost = photoHost,
                    )
                } else {
                    Scaffold(
                        modifier = Modifier.fillMaxSize(),
                        containerColor = MaterialTheme.colorScheme.background,
                        // Each tab draws its own TopAppBar (which applies the status bar inset); avoiding the
                        // Scaffold's default system-bar padding here prevents a double top gap.
                        contentWindowInsets = WindowInsets(0, 0, 0, 0),
                        snackbarHost = { SnackbarHost(snackbarHostState) },
                        bottomBar = {
                            AppBottomBar(vm, tab, sessionState as? CameraState.Connected)
                        },
                    ) { padding ->
                        // MD3 shared-axis X between bottom-navigation tabs: content slides a short distance in
                        // the direction of travel while fading (incoming: emphasized-decelerate, outgoing:
                        // emphasized-accelerate; both limited to ~30 dp so the transition stays calm).
                        AnimatedContent(
                            targetState = tab,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(padding),
                            transitionSpec = {
                                val forward = targetState.ordinal > initialState.ordinal
                                val dir = if (forward) 1 else -1
                                val enter = fadeIn(tween(durationMillis = 210, delayMillis = 90)) +
                                    slideInHorizontally(
                                        tween(durationMillis = AppMotion.Medium2, easing = AppMotion.EmphasizedDecelerateEasing),
                                    ) { full -> (dir * full * 0.08f).roundToInt() }
                                val exit = fadeOut(tween(durationMillis = 90)) +
                                    slideOutHorizontally(
                                        tween(durationMillis = AppMotion.Medium2, easing = AppMotion.EmphasizedAccelerateEasing),
                                    ) { full -> (-dir * full * 0.08f).roundToInt() }
                                enter togetherWith exit
                            },
                            label = "tabSwitch",
                        ) { currentTab ->
                            when (currentTab) {
                                MainTab.CONNECT -> ConnectScreen(vm, sessionState)
                                MainTab.CAMERA -> CameraGalleryScreen(vm, sessionState, cameraGridState)
                                MainTab.REMOTE -> RemoteControlScreen(vm, sessionState)
                                MainTab.TRANSFER -> TransferScreen(vm)
                                MainTab.LOCAL -> LocalScreen(
                                    vm = vm,
                                    gridState = localGridState,
                                    photoHost = photoHost,
                                    sharedCellIdState = localSharedCellIdState,
                                    onOpenLocal = openLocalViewer,
                                )
                            }
                        }
                    }
                }
            }

            when (sessionState) {
                is CameraState.PairingRequired, is CameraState.PairingConfirming -> PairingDialog(vm, sessionState)
                else -> Unit
            }
            if (showSettings) SettingsSheet(vm)
        }
    }
}

/** Keeps the screen awake while transferring or streaming live view without recomposing anything per tick. */
@Composable
private fun KeepScreenOnEffect(vm: MainViewModel) {
    val transferState = vm.transferSnapshot.collectAsStateWithLifecycle()
    val remoteState = vm.remoteState.collectAsStateWithLifecycle()
    val keepScreenOn by remember {
        derivedStateOf {
            val snap = transferState.value
            val remote = remoteState.value
            snap.isTransferring || remote.liveViewActive || remote.recording
        }
    }
    val view = LocalView.current
    val activity = view.context as? Activity
    DisposableEffect(keepScreenOn, activity) {
        if (keepScreenOn) {
            activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
}

@Composable
private fun AppBottomBar(vm: MainViewModel, tab: MainTab, connected: CameraState.Connected?) {
    val selection by vm.selection.collectAsStateWithLifecycle()
    val selectionActive = tab == MainTab.CAMERA && connected != null && selection.isNotEmpty()
    AnimatedContent(
        targetState = selectionActive,
        transitionSpec = {
            (
                fadeIn(tween(AppMotion.Short4)) +
                    slideInVertically(
                        tween(durationMillis = 260, easing = AppMotion.EmphasizedDecelerateEasing),
                    ) { height -> height / 3 }
                ) togetherWith (
                fadeOut(tween(AppMotion.Short2)) +
                    slideOutVertically(
                        tween(durationMillis = 180, easing = AppMotion.EmphasizedAccelerateEasing),
                    ) { height -> height / 3 }
                )
        },
        label = "bottomBar",
    ) { showSelection ->
        if (showSelection && connected != null) {
            SelectionBottomBar(vm, connected)
        } else {
            AppNavigationBar(vm, tab) { target -> vm.switchTab(target) }
        }
    }
}

private data class TabSpec(val tab: MainTab, val label: String, val icon: ImageVector)

private val TABS = listOf(
    TabSpec(MainTab.CONNECT, "连接", Icons.Rounded.WifiTethering),
    TabSpec(MainTab.CAMERA, "相机", Icons.Rounded.PhotoCamera),
    TabSpec(MainTab.REMOTE, "遥控", Icons.Rounded.SettingsRemote),
    TabSpec(MainTab.TRANSFER, "传输", Icons.Rounded.SwapVert),
    TabSpec(MainTab.LOCAL, "本地", Icons.Rounded.PhotoLibrary),
)

@Composable
private fun AppNavigationBar(vm: MainViewModel, tab: MainTab, onSelect: (MainTab) -> Unit) {
    val snapshotState = vm.transferSnapshot.collectAsStateWithLifecycle()
    val pendingTransfers by remember {
        derivedStateOf {
            snapshotState.value.tasks.count { it.isActive || it.status == TransferStatus.QUEUED }
        }
    }
    NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        TABS.forEach { spec ->
            NavigationBarItem(
                selected = tab == spec.tab,
                onClick = { onSelect(spec.tab) },
                icon = {
                    if (spec.tab == MainTab.TRANSFER && pendingTransfers > 0) {
                        BadgedBox(badge = { Badge { Text(if (pendingTransfers > 9) "9+" else "$pendingTransfers") } }) {
                            Icon(spec.icon, contentDescription = null)
                        }
                    } else {
                        Icon(spec.icon, contentDescription = null)
                    }
                },
                label = { Text(spec.label) },
            )
        }
    }
}

@Composable
private fun SelectionBottomBar(vm: MainViewModel, connected: CameraState.Connected) {
    val filter by vm.mediaFilter.collectAsStateWithLifecycle()
    val visible: List<CameraMedia> = remember(connected.listing.items, filter) {
        vm.filteredMedia(connected.listing.items, filter)
    }
    val localMedia by vm.localMedia.collectAsStateWithLifecycle()
    val snapshotState = vm.transferSnapshot.collectAsStateWithLifecycle()
    val completedTaskIds by remember {
        derivedStateOf {
            snapshotState.value.tasks.asSequence()
                .filter { it.status == TransferStatus.COMPLETED }
                .map { it.id }
                .toSet()
        }
    }
    val selectable = remember(visible, localMedia, completedTaskIds) {
        visible.filterNot { media -> vm.isDownloaded(connected.cameraKey, media, completedTaskIds) }
    }
    val selection by vm.selection.collectAsStateWithLifecycle()
    val selected = remember(visible, selection) { visible.filter { it.handle in selection } }
    val totalBytes = remember(selected) { selected.sumOf { it.size } }
    val allSelected = selectable.isNotEmpty() && selectable.all { it.handle in selection }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = 3.dp,
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = vm::clearSelection) {
                Icon(Icons.Rounded.Close, contentDescription = "取消选择")
            }
            Column(Modifier.weight(1f)) {
                Text(
                    "已选 ${selected.size} 项",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    formatBytes(totalBytes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(
                onClick = { if (allSelected) vm.clearSelection() else vm.selectAll(visible) },
                enabled = selectable.isNotEmpty(),
            ) {
                Text(if (allSelected) "取消全选" else "全选")
            }
            Spacer(Modifier.width(4.dp))
            Button(
                onClick = { vm.downloadSelected(visible) },
                enabled = selected.isNotEmpty(),
                shape = MaterialTheme.shapes.large,
            ) {
                Text("下载 (${selected.size})")
            }
        }
    }
}
