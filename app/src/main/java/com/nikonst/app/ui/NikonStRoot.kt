package com.nikonst.app.ui

import android.app.Activity
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nikonst.app.MainTab
import com.nikonst.app.MainViewModel
import com.nikonst.app.MediaFilter
import com.nikonst.app.connection.CameraState
import com.nikonst.app.data.ThemeMode
import com.nikonst.app.protocol.CameraMedia
import com.nikonst.app.transfer.TransferSnapshot
import com.nikonst.app.transfer.TransferStatus
import kotlin.math.roundToInt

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
        val sessionState by vm.sessionState.collectAsStateWithLifecycle()
        val tab by vm.tab.collectAsStateWithLifecycle()
        val viewer by vm.viewer.collectAsStateWithLifecycle()
        val discovery by vm.discovery.collectAsStateWithLifecycle()
        val lastEndpoint by vm.lastEndpoint.collectAsStateWithLifecycle()
        val transferSnap by vm.transferSnapshot.collectAsStateWithLifecycle()
        val selection by vm.selection.collectAsStateWithLifecycle()
        val filter by vm.mediaFilter.collectAsStateWithLifecycle()
        val showSettings by vm.showSettings.collectAsStateWithLifecycle()
        val usbCameras by vm.usbCameras.collectAsStateWithLifecycle()
        val usbPendingDeviceId by vm.usbPendingDeviceId.collectAsStateWithLifecycle()
        val remoteState by vm.remoteState.collectAsStateWithLifecycle()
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

        val activity = view.context as? Activity
        val keepScreenOn = transferSnap.isTransferring || remoteState.liveViewActive || remoteState.recording
        DisposableEffect(keepScreenOn, activity) {
            if (keepScreenOn) {
                activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            onDispose {
                activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }

        LaunchedEffect(Unit) {
            vm.uiMessages.collect { snackbarHostState.showSnackbar(it) }
        }
        LaunchedEffect(Unit) {
            vm.sessionMessages.collect { snackbarHostState.showSnackbar(it) }
        }

        val activeViewer = viewer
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
                    // the pager's neighbouring pages never peek in during the transition.
                    val enter = if (opening) {
                        fadeIn(tween(durationMillis = AppMotion.Short4, delayMillis = 60, easing = AppMotion.StandardEasing))
                    } else {
                        fadeIn(tween(durationMillis = 220, delayMillis = 60, easing = AppMotion.StandardEasing))
                    }
                    val exit = if (opening) {
                        fadeOut(tween(durationMillis = 120, easing = AppMotion.StandardAccelerateEasing))
                    } else {
                        fadeOut(tween(durationMillis = 150, easing = AppMotion.StandardEasing))
                    }
                    enter togetherWith exit
                },
                label = "viewerSwitch",
            ) { targetViewer ->
                val visibilityScope = this
                val photoHost = SharedPhotoHost(this@SharedTransitionLayout, visibilityScope)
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
                            val connected = sessionState as? CameraState.Connected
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
                                    SelectionBottomBar(vm, connected, filter)
                                } else {
                                    AppNavigationBar(tab, transferSnap) { target -> vm.switchTab(target) }
                                }
                            }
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
                                MainTab.CONNECT -> ConnectScreen(vm, sessionState, discovery, lastEndpoint, usbCameras, usbPendingDeviceId)
                                MainTab.CAMERA -> CameraGalleryScreen(vm, sessionState, cameraGridState)
                                MainTab.REMOTE -> RemoteControlScreen(vm, sessionState)
                                MainTab.TRANSFER -> TransferScreen(vm)
                                MainTab.LOCAL -> LocalScreen(vm, localGridState, photoHost = photoHost)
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

private data class TabSpec(val tab: MainTab, val label: String, val icon: ImageVector)

private val TABS = listOf(
    TabSpec(MainTab.CONNECT, "连接", Icons.Rounded.WifiTethering),
    TabSpec(MainTab.CAMERA, "相机", Icons.Rounded.PhotoCamera),
    TabSpec(MainTab.REMOTE, "遥控", Icons.Rounded.SettingsRemote),
    TabSpec(MainTab.TRANSFER, "传输", Icons.Rounded.SwapVert),
    TabSpec(MainTab.LOCAL, "本地", Icons.Rounded.PhotoLibrary),
)

@Composable
private fun AppNavigationBar(tab: MainTab, snapshot: TransferSnapshot, onSelect: (MainTab) -> Unit) {
    val pendingTransfers = snapshot.tasks.count { it.isActive || it.status == TransferStatus.QUEUED }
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
private fun SelectionBottomBar(vm: MainViewModel, connected: CameraState.Connected, filter: MediaFilter) {
    val visible: List<CameraMedia> = remember(connected.listing.items, filter) {
        vm.filteredMedia(connected.listing.items, filter)
    }
    val localMedia by vm.localMedia.collectAsStateWithLifecycle()
    val transferSnapshot by vm.transferSnapshot.collectAsStateWithLifecycle()
    val selectable = remember(visible, localMedia, transferSnapshot) {
        visible.filterNot { media -> vm.isDownloaded(connected.cameraKey, media) }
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
