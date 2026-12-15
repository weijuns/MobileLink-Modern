package com.samsungimaging.mobilelink.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.samsungimaging.mobilelink.model.AccentPalette
import com.samsungimaging.mobilelink.model.AppSettings
import com.samsungimaging.mobilelink.model.DownloadQuality
import com.samsungimaging.mobilelink.model.LogLevel
import com.samsungimaging.mobilelink.model.ThemeMode
import com.samsungimaging.mobilelink.model.formatBytes
import com.samsungimaging.mobilelink.network.AppLogger
import com.samsungimaging.mobilelink.ui.components.FlCard
import com.samsungimaging.mobilelink.ui.components.FlSectionHeader
import com.samsungimaging.mobilelink.viewmodel.MobileLinkUiState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    uiState: MobileLinkUiState,
    onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit,
    onClearCache: () -> Unit,
    onClearDownloadHistory: () -> Unit,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val settings = uiState.settings
    val logs by AppLogger.logs.collectAsState()

    var showEditUaDialog by remember { mutableStateOf(false) }
    var showEditFolderDialog by remember { mutableStateOf(false) }
    var showLogsSheet by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 36.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. Appearance (FlClash Material You signature section)
        item {
            FlSectionHeader(title = "外观与主题")
            Spacer(modifier = Modifier.height(4.dp))
            FlCard(modifier = Modifier.fillMaxWidth()) {
                Text("主题模式", style = MaterialTheme.typography.titleMedium)
                Spacer(modifier = Modifier.height(10.dp))
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    ThemeMode.entries.forEachIndexed { index, mode ->
                        SegmentedButton(
                            selected = settings.themeMode == mode,
                            onClick = { onUpdateSettings { it.copy(themeMode = mode) } },
                            shape = SegmentedButtonDefaults.itemShape(
                                index = index,
                                count = ThemeMode.entries.size
                            ),
                            label = { Text(mode.label) }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    SettingSwitchRow(
                        title = "动态取色 (Material You)",
                        subtitle = "跟随系统壁纸自动生成莫奈配色",
                        checked = settings.dynamicColor,
                        onCheckedChange = { enabled ->
                            onUpdateSettings { it.copy(dynamicColor = enabled) }
                        }
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                }

                SettingSwitchRow(
                    title = "纯黑深色模式",
                    subtitle = "在 OLED 屏幕上使用纯黑背景（FlClash 风格）",
                    checked = settings.pureBlackDark,
                    onCheckedChange = { enabled ->
                        onUpdateSettings { it.copy(pureBlackDark = enabled) }
                    }
                )

                if (!settings.dynamicColor || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    Spacer(modifier = Modifier.height(12.dp))
                    Text("主题色", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        AccentPalette.entries.forEach { palette ->
                            val selected = settings.accentPalette == palette
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .background(Color(palette.seedHex))
                                    .clickable {
                                        onUpdateSettings { it.copy(accentPalette = palette) }
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                if (selected) {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = palette.label,
                                        tint = Color.White,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 2. Protocol & Camera Compatibility
        item {
            FlSectionHeader(title = "相机协议与传输")
            Spacer(modifier = Modifier.height(4.dp))
            FlCard(modifier = Modifier.fillMaxWidth()) {
                SettingClickableRow(
                    title = "握手 User-Agent",
                    subtitle = settings.fullUserAgent,
                    trailingIcon = Icons.Rounded.Edit,
                    onClick = { showEditUaDialog = true }
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                SettingClickableRow(
                    title = "相册保存文件夹",
                    subtitle = "Pictures/${settings.folderName} · Movies/${settings.folderName}",
                    trailingIcon = Icons.Rounded.Edit,
                    onClick = { showEditFolderDialog = true }
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                SettingSwitchRow(
                    title = "强制 HTTP/1.0 兼容模式",
                    subtitle = "针对三星 QF30 / EX2 等早期固件使用裸 Socket 兼容读取缩略图",
                    checked = settings.forceHttp10Fallback,
                    onCheckedChange = { enabled ->
                        onUpdateSettings { it.copy(forceHttp10Fallback = enabled) }
                    }
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                SettingSwitchRow(
                    title = "仅匹配三星相机热点前缀",
                    subtitle = "关闭后可兼容所有三星新旧机型及通用 UPnP 相机",
                    checked = settings.strictSamsungPrefixFilter,
                    onCheckedChange = { enabled ->
                        onUpdateSettings { it.copy(strictSamsungPrefixFilter = enabled) }
                    }
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                SettingSwitchRow(
                    title = "连接时保持屏幕常亮",
                    subtitle = "防止批量传图过程中息屏导致相机热点休眠",
                    checked = settings.keepScreenOn,
                    onCheckedChange = { enabled ->
                        onUpdateSettings { it.copy(keepScreenOn = enabled) }
                    }
                )
            }
        }

        // 2.5 Speed & Throughput Acceleration
        item {
            FlSectionHeader(title = "画质与传输引擎")
            Spacer(modifier = Modifier.height(4.dp))
            FlCard(modifier = Modifier.fillMaxWidth()) {
                Text("照片下载画质", style = MaterialTheme.typography.titleMedium)
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "「社交快速图」拉取相机内置中等分辨率图（约 300~500KB，约 2~3 秒/张）；后期精修选「全尺寸原图」",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(10.dp))
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    DownloadQuality.entries.forEachIndexed { index, q ->
                        SegmentedButton(
                            selected = settings.downloadQuality == q,
                            onClick = { onUpdateSettings { it.copy(downloadQuality = q) } },
                            shape = SegmentedButtonDefaults.itemShape(
                                index = index,
                                count = DownloadQuality.entries.size
                            ),
                            label = { Text(q.label) }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                Spacer(modifier = Modifier.height(12.dp))

                Text("并发下载通道数", style = MaterialTheme.typography.titleMedium)
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "NX1000 等 2012 年老相机推荐「1路」顺序读取 SD 卡最稳、单张落盘最快；较新相机可尝试 2~3 路",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(10.dp))
                val concurrencyOptions = listOf(1, 2, 3, 4)
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    concurrencyOptions.forEachIndexed { index, count ->
                        SegmentedButton(
                            selected = settings.downloadConcurrency == count,
                            onClick = { onUpdateSettings { it.copy(downloadConcurrency = count) } },
                            shape = SegmentedButtonDefaults.itemShape(
                                index = index,
                                count = concurrencyOptions.size
                            ),
                            label = { Text("${count}路") }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                SettingSwitchRow(
                    title = "高速低延迟 Wi-Fi 性能锁",
                    subtitle = "连接相机时禁用安卓 Wi-Fi 省电休眠（PSM），配合 32KB 小窗裸 Socket 稳定跑满相机上限",
                    checked = settings.highPerfWifiLock,
                    onCheckedChange = { enabled ->
                        onUpdateSettings { it.copy(highPerfWifiLock = enabled) }
                    }
                )
            }
        }

        // 3. Storage & Live Protocol Logs
        item {
            FlSectionHeader(title = "存储与调试")
            Spacer(modifier = Modifier.height(4.dp))
            FlCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("缩略图缓存", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "当前占用 ${formatBytes(uiState.thumbnailCacheBytes)}（位于应用私有缓存目录）",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    FilledTonalButton(
                        onClick = onClearCache,
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text("清理")
                    }
                }

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 10.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("已下载标记记录", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "重连相机时自动对比相册与本地记录标记已下载文件",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    FilledTonalButton(
                        onClick = onClearDownloadHistory,
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text("重置")
                    }
                }

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 10.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                )

                SettingClickableRow(
                    title = "实时协议日志",
                    subtitle = "已记录 ${logs.size} 条 SSDP / UPnP / HTTP 通信日志",
                    trailingIcon = Icons.Rounded.Terminal,
                    onClick = { showLogsSheet = true }
                )
            }
        }

        // 4. About card
        item {
            FlSectionHeader(title = "关于")
            Spacer(modifier = Modifier.height(4.dp))
            FlCard(modifier = Modifier.fillMaxWidth()) {
                Text("MobileLink 2.0 (Material You)", style = MaterialTheme.typography.titleMedium)
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "基于三星 MobileLink 1.7.13（2013）逆向协议完全原生重构。采用 Jetpack Compose Material 3 与现代 Android 8–17 网络/分区存储框架，彻底解决旧版闪退、扫描限频与存储权限失效问题。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    if (showEditUaDialog) {
        var value by remember { mutableStateOf(settings.userAgentId) }
        AlertDialog(
            onDismissRequest = { showEditUaDialog = false },
            shape = RoundedCornerShape(24.dp),
            title = { Text("自定义握手标识") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "完整请求头：SEC_DSC_${value.ifBlank { "ANDROID" }}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    OutlinedTextField(
                        value = value,
                        onValueChange = { value = it.replace(Regex("[^A-Za-z0-9_-]"), "").take(24) },
                        label = { Text("设备标识后缀") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp)
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onUpdateSettings { it.copy(userAgentId = value.ifBlank { "ANDROID" }) }
                        showEditUaDialog = false
                    }
                ) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { showEditUaDialog = false }) { Text("取消") }
            }
        )
    }

    if (showEditFolderDialog) {
        var value by remember { mutableStateOf(settings.folderName) }
        AlertDialog(
            onDismissRequest = { showEditFolderDialog = false },
            shape = RoundedCornerShape(24.dp),
            title = { Text("相册保存目录") },
            text = {
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it.take(32) },
                    label = { Text("子文件夹名称") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp)
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onUpdateSettings { it.copy(folderName = value.trim().ifBlank { "MobileLink" }) }
                        showEditFolderDialog = false
                    }
                ) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { showEditFolderDialog = false }) { Text("取消") }
            }
        )
    }

    if (showLogsSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showLogsSheet = false },
            sheetState = sheetState,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(520.dp)
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 20.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("实时协议日志", style = MaterialTheme.typography.titleLarge)
                    Row {
                        IconButton(onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("MobileLink Logs", AppLogger.exportText()))
                            onShowMessage("日志已复制到剪贴板")
                        }) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = "复制日志")
                        }
                        IconButton(onClick = { AppLogger.clear() }) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = "清空日志")
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                ) {
                    if (logs.isEmpty()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text("暂无日志", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    } else {
                        LazyColumn(
                            contentPadding = PaddingValues(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            items(logs.asReversed()) { entry ->
                                val tagColor = when (entry.level) {
                                    LogLevel.INFO -> MaterialTheme.colorScheme.primary
                                    LogLevel.WARN -> Color(0xFFEF6C00)
                                    LogLevel.ERROR -> MaterialTheme.colorScheme.error
                                }
                                Column {
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(
                                            text = entry.formattedTime(),
                                            fontSize = 11.sp,
                                            fontFamily = FontFamily.Monospace,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Text(
                                            text = "[${entry.tag}]",
                                            fontSize = 11.sp,
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold,
                                            color = tagColor
                                        )
                                    }
                                    Text(
                                        text = entry.message,
                                        fontSize = 12.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun SettingClickableRow(
    title: String,
    subtitle: String,
    trailingIcon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Icon(
            imageVector = trailingIcon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
