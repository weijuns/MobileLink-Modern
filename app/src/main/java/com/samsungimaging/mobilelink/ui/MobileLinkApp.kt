package com.samsungimaging.mobilelink.ui

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.samsungimaging.mobilelink.model.ConnectionPhase
import com.samsungimaging.mobilelink.ui.screens.DashboardScreen
import com.samsungimaging.mobilelink.ui.screens.GalleryScreen
import com.samsungimaging.mobilelink.ui.screens.SettingsScreen
import com.samsungimaging.mobilelink.viewmodel.MobileLinkViewModel
import kotlinx.coroutines.launch

enum class AppTab(val label: String, val icon: ImageVector) {
    DASHBOARD("仪表盘", Icons.Rounded.Dashboard),
    GALLERY("相机相册", Icons.Rounded.PhotoLibrary),
    SETTINGS("设置", Icons.Rounded.Settings)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MobileLinkApp(
    viewModel: MobileLinkViewModel
) {
    val uiState by viewModel.uiState.collectAsState()
    var activeTab by rememberSaveable { mutableStateOf(AppTab.DASHBOARD) }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val configuration = LocalConfiguration.current
    val useNavigationRail = configuration.screenWidthDp >= 640

    LaunchedEffect(uiState.snackbarMessage) {
        val msg = uiState.snackbarMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.consumeSnackbar()
        }
    }

    val isBusy = uiState.phase == ConnectionPhase.CONNECTING_WIFI ||
        uiState.phase == ConnectionPhase.DISCOVERING ||
        uiState.phase == ConnectionPhase.BROWSING

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Text(
                        text = when (activeTab) {
                            AppTab.DASHBOARD -> "MobileLink"
                            AppTab.GALLERY -> if (uiState.isShowingOfflineLocal && uiState.localSavedItems.isNotEmpty()) "本地相册" else "相机相册"
                            AppTab.SETTINGS -> "设置"
                        },
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                },
                colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        },
        bottomBar = {
            if (!useNavigationRail) {
                NavigationBar(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    tonalElevation = 0.dp
                ) {
                    AppTab.entries.forEach { tab ->
                        NavigationBarItem(
                            selected = activeTab == tab,
                            onClick = { activeTab = tab },
                            icon = {
                                TabIconWithBadge(
                                    tab = tab,
                                    mediaCount = if (uiState.mediaItems.isNotEmpty()) uiState.mediaItems.size else uiState.localSavedItems.size
                                )
                            },
                            label = { Text(tab.label) }
                        )
                    }
                }
            }
        },
        floatingActionButton = {
            if (activeTab == AppTab.DASHBOARD) {
                // FlClash signature primary pill FAB on Dashboard
                when {
                    uiState.phase == ConnectionPhase.CONNECTED -> {
                        ExtendedFloatingActionButton(
                            onClick = { viewModel.disconnectCamera() },
                            shape = RoundedCornerShape(20.dp),
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer
                        ) {
                            Icon(Icons.Rounded.LinkOff, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("断开连接", fontWeight = FontWeight.SemiBold)
                        }
                    }
                    isBusy -> {
                        ExtendedFloatingActionButton(
                            onClick = { viewModel.disconnectCamera("已停止搜索") },
                            shape = RoundedCornerShape(20.dp),
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                        ) {
                            CircularProgressIndicator(
                                strokeWidth = 2.2.dp,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text("停止搜索", fontWeight = FontWeight.SemiBold)
                        }
                    }
                    else -> {
                        ExtendedFloatingActionButton(
                            onClick = { viewModel.startDiscoveryAndConnect() },
                            shape = RoundedCornerShape(20.dp),
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        ) {
                            Icon(Icons.Rounded.Radar, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("搜索相机", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (useNavigationRail) {
                NavigationRail(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                ) {
                    AppTab.entries.forEach { tab ->
                        NavigationRailItem(
                            selected = activeTab == tab,
                            onClick = { activeTab = tab },
                            icon = {
                                TabIconWithBadge(
                                    tab = tab,
                                    mediaCount = if (uiState.mediaItems.isNotEmpty()) uiState.mediaItems.size else uiState.localSavedItems.size
                                )
                            },
                            label = { Text(tab.label) }
                        )
                    }
                }
            }

            Box(modifier = Modifier.weight(1f)) {
                Crossfade(targetState = activeTab, label = "tab_crossfade") { tab ->
                    when (tab) {
                        AppTab.DASHBOARD -> DashboardScreen(
                            uiState = uiState,
                            onOpenGallery = { activeTab = AppTab.GALLERY },
                            onScanCameraHotspots = { viewModel.scanNearbyCameraHotspots(autoConnectIfRemembered = false) },
                            onConnectScannedCamera = { ap -> viewModel.connectScannedCameraHotspot(ap) },
                            onConnectRememberedCamera = { cam -> viewModel.connectRememberedCamera(cam) },
                            onForgetRememberedCamera = { ssid -> viewModel.forgetRememberedCamera(ssid) },
                            onConnectDirectHotspot = { ssid, pass, prefix ->
                                viewModel.connectCameraHotspotDirectly(ssid, pass, prefix)
                            },
                            onStartDemoMode = {
                                viewModel.startDemoMode()
                                activeTab = AppTab.GALLERY
                            },
                            onRefreshEnvironment = { viewModel.refreshEnvironment() }
                        )
                        AppTab.GALLERY -> GalleryScreen(
                            uiState = uiState,
                            onSetFilter = viewModel::setFilter,
                            onSetDownloadQuality = viewModel::setDownloadQuality,
                            onToggleSelect = viewModel::toggleSelect,
                            onSelectAll = viewModel::selectAllFiltered,
                            onClearSelection = viewModel::clearSelection,
                            onRefresh = viewModel::refreshCameraMedia,
                            onDownloadSelected = viewModel::downloadSelectedItems,
                            onDownloadSingle = viewModel::downloadSingleItem,
                            onCancelDownload = viewModel::cancelDownload,
                            onGoToDashboard = { activeTab = AppTab.DASHBOARD },
                            getInstantThumbnail = viewModel::getInstantCachedThumbnail,
                            loadThumbnail = viewModel::loadThumbnail,
                            loadFastHdPreview = viewModel::loadFastHdPreview
                        )
                        AppTab.SETTINGS -> SettingsScreen(
                            uiState = uiState,
                            onUpdateSettings = viewModel::updateSettings,
                            onClearCache = viewModel::clearThumbnailCache,
                            onClearDownloadHistory = viewModel::clearDownloadedHistory,
                            onShowMessage = { msg ->
                                scope.launch { snackbarHostState.showSnackbar(msg) }
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TabIconWithBadge(tab: AppTab, mediaCount: Int) {
    if (tab == AppTab.GALLERY && mediaCount > 0) {
        BadgedBox(
            badge = {
                Badge {
                    Text(if (mediaCount > 99) "99+" else mediaCount.toString())
                }
            }
        ) {
            Icon(tab.icon, contentDescription = tab.label)
        }
    } else {
        Icon(tab.icon, contentDescription = tab.label)
    }
}
