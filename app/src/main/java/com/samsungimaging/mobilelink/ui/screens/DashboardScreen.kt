package com.samsungimaging.mobilelink.ui.screens

import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.DevicesOther
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.SettingsEthernet
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WifiFind
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.samsungimaging.mobilelink.model.ConnectionPhase
import com.samsungimaging.mobilelink.model.RememberedCameraAp
import com.samsungimaging.mobilelink.model.SamsungCameraCatalog
import com.samsungimaging.mobilelink.model.ScannedCameraAp
import com.samsungimaging.mobilelink.model.formatBytes
import com.samsungimaging.mobilelink.model.formatSpeed
import com.samsungimaging.mobilelink.ui.components.BentoMetricCard
import com.samsungimaging.mobilelink.ui.components.FlCard
import com.samsungimaging.mobilelink.ui.components.FlSectionHeader
import com.samsungimaging.mobilelink.ui.components.StatusPill
import com.samsungimaging.mobilelink.viewmodel.MobileLinkUiState
import kotlinx.coroutines.delay
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DashboardScreen(
    uiState: MobileLinkUiState,
    onOpenGallery: () -> Unit,
    onScanCameraHotspots: () -> Unit,
    onConnectScannedCamera: (ScannedCameraAp) -> Unit,
    onConnectRememberedCamera: (RememberedCameraAp) -> Unit,
    onForgetRememberedCamera: (String) -> Unit,
    onConnectDirectHotspot: (ssid: String, passphrase: String?, isPrefix: Boolean) -> Unit,
    onStartDemoMode: () -> Unit,
    onRefreshEnvironment: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var showHotspotSheet by remember { mutableStateOf(false) }

    // Live connection duration counter (FlClash dashboard signature!)
    var elapsedSeconds by remember(uiState.connectedSinceMs) { mutableLongStateOf(0L) }
    LaunchedEffect(uiState.connectedSinceMs) {
        val since = uiState.connectedSinceMs ?: return@LaunchedEffect
        while (true) {
            elapsedSeconds = ((System.currentTimeMillis() - since) / 1000L).coerceAtLeast(0L)
            delay(1000L)
        }
    }

    val openWifiSettings = {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Intent(Settings.Panel.ACTION_WIFI)
        } else {
            Intent(Settings.ACTION_WIFI_SETTINGS)
        }
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
            context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. Hero Connection Status Card (FlClash primary dashboard card)
        item {
            HeroCameraStatusCard(
                uiState = uiState,
                elapsedSeconds = elapsedSeconds,
                onOpenGallery = onOpenGallery
            )
        }

        // 1.5 Nearby / Remembered Samsung Camera Wi-Fi Auto-Discovery Card (zero system-WiFi jumping!)
        if (uiState.connectedCamera == null &&
            (uiState.scannedCameraHotspots.isNotEmpty() || uiState.rememberedCameras.isNotEmpty() || uiState.isScanningCameraWifi)
        ) {
            item {
                NearbyCameraHotspotsCard(
                    isScanning = uiState.isScanningCameraWifi,
                    scanned = uiState.scannedCameraHotspots,
                    remembered = uiState.rememberedCameras,
                    onRescan = onScanCameraHotspots,
                    onConnectScanned = onConnectScannedCamera,
                    onConnectRemembered = onConnectRememberedCamera,
                    onForgetRemembered = onForgetRememberedCamera
                )
            }
        }

        // 2. 2x2 Bento Metric Grid
        item {
            FlSectionHeader(title = "状态概览")
            Spacer(modifier = Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                val wifi = uiState.wifiStatus
                BentoMetricCard(
                    icon = if (wifi.isWifiConnected) Icons.Rounded.Wifi else Icons.Rounded.WifiOff,
                    title = "Wi-Fi 网络",
                    value = when {
                        !wifi.isWifiEnabled -> "未开启"
                        !wifi.isWifiConnected -> "未连接"
                        wifi.ssid != null -> wifi.ssid
                        else -> "已连接"
                    },
                    subtitle = when {
                        wifi.isProcessBound -> "已绑定路由 · ${wifi.ipAddress ?: "--"}"
                        wifi.ipAddress != null -> "IP ${wifi.ipAddress}"
                        else -> "点击打开系统 Wi-Fi"
                    },
                    accentTint = if (wifi.isWifiConnected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                    onClick = {
                        onRefreshEnvironment()
                        openWifiSettings()
                    },
                    modifier = Modifier.weight(1f)
                )

                val isConnected = uiState.connectedCamera != null
                val photoCount = if (isConnected) uiState.mediaItems.count { !it.isVideo } else uiState.localSavedItems.count { !it.isVideo }
                val videoCount = if (isConnected) uiState.mediaItems.count { it.isVideo } else uiState.localSavedItems.count { it.isVideo }
                val totalShown = if (isConnected) uiState.mediaItems.size else uiState.localSavedItems.size
                BentoMetricCard(
                    icon = Icons.Rounded.PhotoLibrary,
                    title = if (isConnected) "相机媒体" else "本地相册",
                    value = "$totalShown 项",
                    subtitle = when {
                        isConnected && totalShown > 0 -> "$photoCount 照片 · $videoCount 视频"
                        !isConnected && totalShown > 0 -> "点击离线浏览已保存原图"
                        else -> "连接后自动载入"
                    },
                    accentTint = MaterialTheme.colorScheme.tertiary,
                    onClick = if (totalShown > 0) onOpenGallery else null,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                BentoMetricCard(
                    icon = Icons.Rounded.CloudDownload,
                    title = "本次传输",
                    value = "${uiState.sessionDownloadedCount} 个",
                    subtitle = when {
                        uiState.sessionPeakSpeedBytesPerSec > 0 ->
                            "${formatBytes(uiState.sessionDownloadedBytes)} · 峰值 ${formatSpeed(uiState.sessionPeakSpeedBytesPerSec)}"
                        uiState.sessionDownloadedBytes > 0 ->
                            "已保存 ${formatBytes(uiState.sessionDownloadedBytes)}"
                        else ->
                            "${uiState.settings.downloadConcurrency}路并发 · ${uiState.settings.folderName}"
                    },
                    accentTint = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.weight(1f)
                )

                BentoMetricCard(
                    icon = Icons.Rounded.Storage,
                    title = "可用存储",
                    value = formatBytes(uiState.availableStorageBytes),
                    subtitle = "缓存 ${formatBytes(uiState.thumbnailCacheBytes)}",
                    accentTint = MaterialTheme.colorScheme.primary,
                    onClick = onRefreshEnvironment,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // 3. Connected Camera Hardware Card (when connected)
        uiState.connectedCamera?.let { cam ->
            item {
                FlSectionHeader(title = "已连接设备")
                Spacer(modifier = Modifier.height(4.dp))
                FlCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.primaryContainer
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CameraAlt,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier
                                    .padding(10.dp)
                                    .size(22.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = cam.friendlyName,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${cam.manufacturer} · ${cam.host}:${cam.port}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    Spacer(modifier = Modifier.height(10.dp))
                    InfoRow("协议引擎", "UPnP ContentDirectory v1")
                    InfoRow("握手 UA", uiState.settings.fullUserAgent)
                    InfoRow(
                        "传输引擎",
                        "小窗裸 Socket (32KB) · ${uiState.settings.downloadConcurrency}路 · ${uiState.settings.downloadQuality.label}"
                    )
                    InfoRow(
                        "传输兼容",
                        if (cam.isLegacyCompatDevice || uiState.settings.forceHttp10Fallback) {
                            "QF30/EX2 HTTP/1.0 兼容模式"
                        } else {
                            "标准 HTTP + 断点续传"
                        }
                    )
                }
            }
        }

        // 4. Quick Connect Actions Card (Android 10-17 modern Wi-Fi workflow)
        item {
            FlSectionHeader(title = "连接相机")
            Spacer(modifier = Modifier.height(4.dp))
            FlCard(modifier = Modifier.fillMaxWidth()) {
                ActionListItem(
                    icon = Icons.Rounded.WifiFind,
                    title = "扫描并直连相机热点（推荐）",
                    subtitle = "仅扫描三星相机前缀 Wi-Fi，首次确认后自动记住、下次免选直连",
                    onClick = {
                        showHotspotSheet = true
                        onScanCameraHotspots()
                    }
                )
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 10.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                )
                ActionListItem(
                    icon = Icons.Rounded.Router,
                    title = "打开系统 Wi-Fi 面板（备用）",
                    subtitle = "仅在手机 Wi-Fi 开关未打开时使用",
                    onClick = openWifiSettings
                )
                if (uiState.connectedCamera == null) {
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 10.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                    )
                    ActionListItem(
                        icon = Icons.Rounded.Science,
                        title = "进入演示模式",
                        subtitle = "无实体相机时模拟 Samsung NX210，体验相册与保存流程",
                        onClick = onStartDemoMode
                    )
                }
            }
        }

        // 5. Connection Guide Card
        item {
            FlSectionHeader(title = "使用步骤")
            Spacer(modifier = Modifier.height(4.dp))
            FlCard(modifier = Modifier.fillMaxWidth()) {
                StepRow("1", "在三星相机上打开 Wi-Fi → MobileLink，等待屏幕显示热点名称")
                Spacer(modifier = Modifier.height(8.dp))
                StepRow("2", "点击上方「相机热点直连」或到系统 Wi-Fi 连上相机热点（若提示无互联网请保持连接）")
                Spacer(modifier = Modifier.height(8.dp))
                StepRow("3", "点击右下角「搜索相机」按钮，自动完成 SSDP 发现并加载照片与视频")
            }
        }
    }

    if (showHotspotSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        var showManualPrefix by remember { mutableStateOf(false) }
        var ssidText by remember { mutableStateOf("AP_SSC_") }
        var passwordText by remember { mutableStateOf("") }
        var usePrefix by remember { mutableStateOf(true) }

        ModalBottomSheet(
            onDismissRequest = { showHotspotSheet = false },
            sheetState = sheetState,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "附近三星相机热点",
                        style = MaterialTheme.typography.titleLarge
                    )
                    FilledTonalButton(
                        onClick = onScanCameraHotspots,
                        enabled = !uiState.isScanningCameraWifi,
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        if (uiState.isScanningCameraWifi) {
                            CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("扫描中", style = MaterialTheme.typography.labelMedium)
                        } else {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("重新扫描", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }

                Text(
                    text = "已自动过滤仅显示三星相机 Wi-Fi（AP_SSC_ / NX / WB / ST / EX2 等）。点击确认连接后会自动记住该相机，下次打开免提示直连。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (uiState.needsLocationPermissionForScan) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "提示：应用内扫描周围 Wi-Fi 需要授予「精准位置」权限。未授权时也可点击下方「系统前缀匹配直连」直接连接。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }

                if (uiState.scannedCameraHotspots.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        uiState.scannedCameraHotspots.forEach { ap ->
                            CameraApRow(
                                ssid = ap.ssid,
                                subtitle = buildString {
                                    append("信号 ${ap.rssi} dBm")
                                    append(if (ap.isOpen) " · 开放热点" else " · 需密码")
                                    if (ap.isRemembered) append(" · 已记住")
                                },
                                buttonLabel = if (ap.isRemembered) "直接连接" else "确认连接",
                                onConnect = {
                                    showHotspotSheet = false
                                    onConnectScannedCamera(ap)
                                }
                            )
                        }
                    }
                } else if (!uiState.isScanningCameraWifi) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "暂未扫描到广播中的三星相机",
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = "请确认相机已开启 MobileLink / AutoShare，稍等 2 秒后点右上角「重新扫描」，或使用下方系统前缀直连。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                if (uiState.rememberedCameras.isNotEmpty()) {
                    val scannedLower = uiState.scannedCameraHotspots.map { it.ssid.lowercase() }.toSet()
                    val offlineRemembered = uiState.rememberedCameras.filterNot { it.ssid.lowercase() in scannedLower }
                    if (offlineRemembered.isNotEmpty()) {
                        Text(
                            text = "已记住的相机（下次免确认直连）",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary
                        )
                        offlineRemembered.forEach { cam ->
                            CameraApRow(
                                ssid = cam.ssid,
                                subtitle = "已记住设备${if (cam.bssid.isNotBlank()) " · ${cam.bssid}" else ""}",
                                buttonLabel = "直连",
                                onConnect = {
                                    showHotspotSheet = false
                                    onConnectRememberedCamera(cam)
                                },
                                onForget = { onForgetRememberedCamera(cam.ssid) }
                            )
                        }
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    TextButton(onClick = { showManualPrefix = !showManualPrefix }) {
                        Text(if (showManualPrefix) "收起手动前缀匹配" else "高级：按前缀或密码手动匹配")
                    }
                    if (!showManualPrefix) {
                        FilledTonalButton(
                            onClick = {
                                showHotspotSheet = false
                                onConnectDirectHotspot("AP_SSC_", null, true)
                            },
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Text("匹配 AP_SSC_*")
                        }
                    }
                }

                if (showManualPrefix) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        val quickPrefixes = listOf("AP_SSC_", "NX", "WB", "DV", "EX2", "ST200", "MV900", "QF30")
                        quickPrefixes.forEach { prefix ->
                            FilterChip(
                                selected = ssidText == prefix && usePrefix,
                                onClick = {
                                    ssidText = prefix
                                    usePrefix = true
                                },
                                label = { Text(prefix) }
                            )
                        }
                    }

                    OutlinedTextField(
                        value = ssidText,
                        onValueChange = { ssidText = it },
                        label = { Text(if (usePrefix) "相机热点前缀 (SSID Prefix)" else "完整热点名称 (SSID)") },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = passwordText,
                        onValueChange = { passwordText = it },
                        label = { Text("WPA2 密码（开放热点请留空）") },
                        placeholder = { Text("部分老机型默认密码为 qwertyui") },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                        trailingIcon = {
                            if (passwordText.isEmpty()) {
                                FilledTonalButton(
                                    onClick = { passwordText = "qwertyui" },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                                    modifier = Modifier.padding(end = 6.dp)
                                ) {
                                    Text("填默认", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("按前缀模糊匹配", style = MaterialTheme.typography.bodyMedium)
                        Switch(checked = usePrefix, onCheckedChange = { usePrefix = it })
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = { showHotspotSheet = false },
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("取消")
                        }
                        Button(
                            onClick = {
                                showHotspotSheet = false
                                onConnectDirectHotspot(
                                    ssidText,
                                    passwordText.ifBlank { null },
                                    usePrefix
                                )
                            },
                            enabled = ssidText.isNotBlank(),
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.weight(1.4f)
                        ) {
                            Text("连接并搜索相机")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NearbyCameraHotspotsCard(
    isScanning: Boolean,
    scanned: List<ScannedCameraAp>,
    remembered: List<RememberedCameraAp>,
    onRescan: () -> Unit,
    onConnectScanned: (ScannedCameraAp) -> Unit,
    onConnectRemembered: (RememberedCameraAp) -> Unit,
    onForgetRemembered: (String) -> Unit
) {
    FlCard(
        modifier = Modifier.fillMaxWidth(),
        containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.35f)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.WifiFind,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = if (scanned.isNotEmpty()) "发现附近三星相机" else "已记住的相机",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
            }
            TextButton(onClick = onRescan, enabled = !isScanning) {
                if (isScanning) {
                    CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(14.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("扫描中...")
                } else {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("扫描")
                }
            }
        }

        if (scanned.isNotEmpty()) {
            Spacer(modifier = Modifier.height(6.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                scanned.forEach { ap ->
                    CameraApRow(
                        ssid = ap.ssid,
                        subtitle = "信号 ${ap.rssi} dBm · ${if (ap.isRemembered) "已记住 · 自动免确认" else "点击确认连接并记住"}",
                        buttonLabel = if (ap.isRemembered) "直连" else "确认连接",
                        onConnect = { onConnectScanned(ap) }
                    )
                }
            }
        } else if (remembered.isNotEmpty()) {
            Spacer(modifier = Modifier.height(6.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                remembered.take(2).forEach { cam ->
                    CameraApRow(
                        ssid = cam.ssid,
                        subtitle = "开启相机 Wi-Fi 后点此直接连接，无需进系统设置",
                        buttonLabel = "直接连接",
                        onConnect = { onConnectRemembered(cam) },
                        onForget = { onForgetRemembered(cam.ssid) }
                    )
                }
            }
        }
    }
}

@Composable
private fun CameraApRow(
    ssid: String,
    subtitle: String,
    buttonLabel: String,
    onConnect: () -> Unit,
    onForget: (() -> Unit)? = null
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Wifi,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = ssid,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (onForget != null) {
                IconButton(onClick = onForget, modifier = Modifier.size(32.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "忘记相机",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
            Button(
                onClick = onConnect,
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
            ) {
                Text(buttonLabel, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun HeroCameraStatusCard(
    uiState: MobileLinkUiState,
    elapsedSeconds: Long,
    onOpenGallery: () -> Unit
) {
    val (pillLabel, dotColor, pillBg, pillFg) = when (uiState.phase) {
        ConnectionPhase.CONNECTED -> Quad(
            "已连接",
            Color(0xFF1E8E3E),
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer
        )
        ConnectionPhase.CONNECTING_WIFI, ConnectionPhase.DISCOVERING, ConnectionPhase.BROWSING -> Quad(
            "连接中",
            MaterialTheme.colorScheme.primary,
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.onSecondaryContainer
        )
        ConnectionPhase.ERROR -> Quad(
            "未就绪",
            MaterialTheme.colorScheme.error,
            MaterialTheme.colorScheme.errorContainer,
            MaterialTheme.colorScheme.onErrorContainer
        )
        ConnectionPhase.IDLE -> Quad(
            "待机",
            MaterialTheme.colorScheme.outline,
            MaterialTheme.colorScheme.surfaceContainerHigh,
            MaterialTheme.colorScheme.onSurfaceVariant
        )
    }

    FlCard(
        modifier = Modifier.fillMaxWidth(),
        containerColor = if (uiState.phase == ConnectionPhase.CONNECTED) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        }
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            StatusPill(
                label = pillLabel,
                dotColor = dotColor,
                containerColor = pillBg,
                contentColor = pillFg
            )
            if (uiState.phase == ConnectionPhase.CONNECTED) {
                Text(
                    text = formatDuration(elapsedSeconds),
                    style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.primary
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.SettingsEthernet,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        Text(
            text = uiState.connectedCamera?.friendlyName ?: when (uiState.phase) {
                ConnectionPhase.CONNECTING_WIFI -> "正在建立热点连接"
                ConnectionPhase.DISCOVERING -> "正在搜索三星相机"
                ConnectionPhase.BROWSING -> "正在加载媒体列表"
                ConnectionPhase.ERROR -> "未能连接到相机"
                else -> "MobileLink 已就绪"
            },
            style = MaterialTheme.typography.headlineMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )

        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = uiState.statusDetail,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        if (uiState.phase == ConnectionPhase.CONNECTING_WIFI ||
            uiState.phase == ConnectionPhase.DISCOVERING ||
            uiState.phase == ConnectionPhase.BROWSING
        ) {
            Spacer(modifier = Modifier.height(14.dp))
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(5.dp),
                trackColor = MaterialTheme.colorScheme.surfaceContainerHigh
            )
        }

        if (uiState.phase == ConnectionPhase.CONNECTED) {
            Spacer(modifier = Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                FilledTonalButton(
                    onClick = onOpenGallery,
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PhotoLibrary,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("浏览相机相册 (${uiState.mediaItems.size})")
                }
            }
        }
    }
}

@Composable
private fun ActionListItem(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        color = Color.Transparent,
        shape = RoundedCornerShape(14.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier
                        .padding(9.dp)
                        .size(20.dp)
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun StepRow(number: String, text: String) {
    Row(
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.primaryContainer
        ) {
            Text(
                text = number,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
            )
        }
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

private fun formatDuration(seconds: Long): String {
    val h = seconds / 3600
    val m = (seconds % 3600) / 60
    val s = seconds % 60
    return String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
}
