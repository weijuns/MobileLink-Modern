package com.samsungimaging.mobilelink.ui.screens

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTransformGestures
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.samsungimaging.mobilelink.model.DownloadProgress
import com.samsungimaging.mobilelink.model.DownloadQuality
import com.samsungimaging.mobilelink.model.MediaFilter
import com.samsungimaging.mobilelink.model.MediaItem
import com.samsungimaging.mobilelink.model.formatBytes
import com.samsungimaging.mobilelink.model.formatSpeed
import com.samsungimaging.mobilelink.ui.components.FlCard
import com.samsungimaging.mobilelink.viewmodel.MobileLinkUiState

@Composable
fun GalleryScreen(
    uiState: MobileLinkUiState,
    onSetFilter: (MediaFilter) -> Unit,
    onSetDownloadQuality: (DownloadQuality) -> Unit,
    onToggleSelect: (String) -> Unit,
    onSelectAll: () -> Unit,
    onClearSelection: () -> Unit,
    onRefresh: () -> Unit,
    onDownloadSelected: () -> Unit,
    onDownloadSingle: (MediaItem) -> Unit,
    onCancelDownload: () -> Unit,
    onGoToDashboard: () -> Unit,
    getInstantThumbnail: (MediaItem) -> Bitmap?,
    loadThumbnail: suspend (MediaItem) -> Bitmap?,
    loadFastHdPreview: suspend (MediaItem) -> Pair<Bitmap?, Boolean>,
    modifier: Modifier = Modifier
) {
    var previewItem by remember { mutableStateOf<MediaItem?>(null) }
    val isOfflineLocalMode = uiState.isShowingOfflineLocal && uiState.localSavedItems.isNotEmpty()

    Box(modifier = modifier.fillMaxSize()) {
        if (uiState.isShowingOfflineLocal && uiState.localSavedItems.isEmpty()) {
            // Empty disconnected state (no camera & no local downloaded photos yet)
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Surface(
                    shape = RoundedCornerShape(28.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PhotoLibrary,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .padding(22.dp)
                            .size(44.dp)
                    )
                }
                Spacer(modifier = Modifier.height(18.dp))
                Text(
                    text = "尚未连接相机",
                    style = MaterialTheme.typography.titleLarge
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "请先在仪表盘连接三星相机（或开启演示模式），下载后的照片也会保存在本地供离线随时查看。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(20.dp))
                FilledTonalButton(
                    onClick = onGoToDashboard,
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Text("返回仪表盘连接")
                }
            }
        } else {
            Column(modifier = Modifier.fillMaxSize()) {
                // Offline local album status banner
                if (isOfflineLocalMode) {
                    FlCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                        containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.48f)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "离线本地相册 · 共 ${uiState.localSavedItems.size} 项",
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Text(
                                    text = "已保存至 ${uiState.settings.folderName}，未连相机也能随时查看原图",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            FilledTonalButton(
                                onClick = onGoToDashboard,
                                shape = RoundedCornerShape(14.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Text("连相机", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }

                // Filter chips + Quick actions bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val filters = if (isOfflineLocalMode) {
                        listOf(MediaFilter.ALL, MediaFilter.PHOTOS, MediaFilter.VIDEOS)
                    } else {
                        MediaFilter.entries
                    }
                    LazyRow(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(filters) { filter ->
                            FilterChip(
                                selected = uiState.activeFilter == filter,
                                onClick = { onSetFilter(filter) },
                                label = { Text(filter.label) }
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    if (!isOfflineLocalMode) {
                        FilledTonalIconButton(onClick = onSelectAll) {
                            Icon(Icons.Rounded.SelectAll, contentDescription = "全选")
                        }
                    }
                    FilledTonalIconButton(onClick = onRefresh) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "刷新")
                    }
                }

                val itemsList = uiState.filteredItems
                if (itemsList.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(32.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "当前筛选条件下没有媒体文件",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 112.dp),
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = 12.dp,
                            end = 12.dp,
                            top = 4.dp,
                            bottom = if (uiState.selectedIds.isNotEmpty()) 116.dp else 24.dp
                        ),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(itemsList, key = { it.id }) { item ->
                            val isSelected = item.id in uiState.selectedIds
                            MediaGridTile(
                                item = item,
                                isSelected = isSelected,
                                isOfflineLocal = isOfflineLocalMode,
                                hasActiveSelection = uiState.selectedIds.isNotEmpty(),
                                getInstantThumbnail = getInstantThumbnail,
                                loadThumbnail = loadThumbnail,
                                onClick = {
                                    if (!isOfflineLocalMode && uiState.selectedIds.isNotEmpty()) {
                                        onToggleSelect(item.id)
                                    } else {
                                        previewItem = item
                                    }
                                },
                                onLongClick = {
                                    if (!isOfflineLocalMode) onToggleSelect(item.id)
                                },
                                onToggleCheckbox = {
                                    if (!isOfflineLocalMode) onToggleSelect(item.id) else previewItem = item
                                }
                            )
                        }
                    }
                }
            }
        }

        // Floating Material 3 Selection Dock
        AnimatedVisibility(
            visible = uiState.selectedIds.isNotEmpty(),
            enter = slideInVertically { it },
            exit = slideOutVertically { it },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 16.dp, vertical = 14.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                tonalElevation = 6.dp,
                shadowElevation = 6.dp,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = onClearSelection) {
                            Icon(Icons.Rounded.Close, contentDescription = "清除选择")
                        }
                        Column {
                            Text(
                                text = "已选 ${uiState.selectedIds.size} 项",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = formatBytes(uiState.selectedTotalBytes),
                                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val isFast = uiState.settings.downloadQuality == DownloadQuality.FAST_MEDIUM
                        FilledTonalButton(
                            onClick = {
                                onSetDownloadQuality(
                                    if (isFast) DownloadQuality.ORIGINAL else DownloadQuality.FAST_MEDIUM
                                )
                            },
                            shape = RoundedCornerShape(14.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                        ) {
                            Text(
                                text = if (isFast) "快速图" else "原图",
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                        Button(
                            onClick = onDownloadSelected,
                            shape = RoundedCornerShape(16.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Download,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("保存")
                        }
                    }
                }
            }
        }
    }

    // Download Progress Dialog
    if (uiState.downloadProgress.isRunning) {
        DownloadProgressDialog(
            progress = uiState.downloadProgress,
            onCancel = onCancelDownload
        )
    }

    // Full-Screen Instant Zoomable Preview Dialog
    previewItem?.let { item ->
        FullScreenMediaPreviewDialog(
            item = item,
            isOfflineLocal = isOfflineLocalMode,
            downloadQuality = uiState.settings.downloadQuality,
            getInstantThumbnail = getInstantThumbnail,
            loadThumbnail = loadThumbnail,
            loadFastHdPreview = loadFastHdPreview,
            onDismiss = { previewItem = null },
            onSave = {
                previewItem = null
                onDownloadSingle(item)
            }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MediaGridTile(
    item: MediaItem,
    isSelected: Boolean,
    isOfflineLocal: Boolean,
    hasActiveSelection: Boolean,
    getInstantThumbnail: (MediaItem) -> Bitmap?,
    loadThumbnail: suspend (MediaItem) -> Bitmap?,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onToggleCheckbox: () -> Unit
) {
    val instantBmp = remember(item.stableMediaKey, item.thumbUrl) { getInstantThumbnail(item) }
    val thumb by produceState<Bitmap?>(initialValue = instantBmp, key1 = item.stableMediaKey, key2 = item.thumbUrl) {
        if (value == null) {
            value = loadThumbnail(item)
        }
    }
    val scale by animateFloatAsState(if (isSelected) 0.93f else 1f, label = "tile_scale")

    Surface(
        modifier = Modifier
            .aspectRatio(1f)
            .scale(scale)
            .clip(RoundedCornerShape(16.dp))
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            ),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = if (isSelected) {
            BorderStroke(2.5.dp, MaterialTheme.colorScheme.primary)
        } else {
            BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
        }
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            val bmp = thumb
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = item.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }

            // Selection scrim
            if (isSelected) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.22f))
                )
            }

            // Top-right Selection / Downloaded Indicator (hide redundant badge in offline local album)
            if (!isOfflineLocal) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                ) {
                    Surface(
                        onClick = onToggleCheckbox,
                        shape = CircleShape,
                        color = when {
                            isSelected -> MaterialTheme.colorScheme.primary
                            item.downloaded -> Color(0xFF1E8E3E)
                            else -> Color.Black.copy(alpha = 0.36f)
                        },
                        border = if (!isSelected && !item.downloaded) {
                            BorderStroke(1.2.dp, Color.White.copy(alpha = 0.85f))
                        } else null
                    ) {
                        Box(
                            modifier = Modifier.size(24.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            when {
                                isSelected -> Icon(
                                    Icons.Rounded.Check,
                                    contentDescription = "已选中",
                                    tint = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.size(15.dp)
                                )
                                item.downloaded -> Icon(
                                    Icons.Rounded.CloudDone,
                                    contentDescription = "已下载",
                                    tint = Color.White,
                                    modifier = Modifier.size(14.dp)
                                )
                                hasActiveSelection -> Unit
                            }
                        }
                    }
                }
            }

            // Bottom metadata badges (Video / Size)
            Row(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.35f))
                    .padding(horizontal = 6.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                if (item.isVideo) {
                    Icon(
                        imageVector = Icons.Rounded.Videocam,
                        contentDescription = "视频",
                        tint = Color.White,
                        modifier = Modifier.size(14.dp)
                    )
                } else {
                    Spacer(modifier = Modifier.width(1.dp))
                }
                Text(
                    text = if (item.sizeBytes > 0) formatBytes(item.sizeBytes) else item.title,
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun DownloadProgressDialog(
    progress: DownloadProgress,
    onCancel: () -> Unit
) {
    AlertDialog(
        onDismissRequest = {},
        shape = RoundedCornerShape(26.dp),
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("正在保存至相册", style = MaterialTheme.typography.titleLarge)
                Text(
                    text = "${progress.currentIndex}/${progress.totalCount}",
                    style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.primary
                )
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = progress.currentFileName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                // Current file progress
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("当前文件", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            "${formatBytes(progress.currentFileBytes)} / ${formatBytes(progress.currentFileTotalBytes)}",
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    LinearProgressIndicator(
                        progress = { progress.currentFileFraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(50))
                    )
                }

                // Total progress + live speed & peak speed
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = if (progress.activeWorkers > 1) {
                                "总进度 · ${progress.activeWorkers} 路并发"
                            } else {
                                "总进度 · 单通道"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            formatSpeed(progress.speedBytesPerSec),
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    LinearProgressIndicator(
                        progress = { progress.totalFraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(50))
                    )
                    if (progress.peakSpeedBytesPerSec > 0) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "已传输 ${formatBytes(progress.totalDownloadedBytes)}",
                                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "峰值 ${formatSpeed(progress.peakSpeedBytesPerSec)}",
                                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onCancel) {
                Text("取消传输")
            }
        }
    )
}

@Composable
private fun FullScreenMediaPreviewDialog(
    item: MediaItem,
    isOfflineLocal: Boolean,
    downloadQuality: DownloadQuality,
    getInstantThumbnail: (MediaItem) -> Bitmap?,
    loadThumbnail: suspend (MediaItem) -> Bitmap?,
    loadFastHdPreview: suspend (MediaItem) -> Pair<Bitmap?, Boolean>,
    onDismiss: () -> Unit,
    onSave: () -> Unit
) {
    val context = LocalContext.current
    // 0ms instant display from already-cached grid thumbnail or HD cache!
    var displayedBmp by remember(item.id) { mutableStateOf(getInstantThumbnail(item)) }
    var isUpgradingHd by remember(item.id) { mutableStateOf(false) }
    var isLocalOriginal by remember(item.id) { mutableStateOf(false) }

    LaunchedEffect(item.id, item.downloaded) {
        if (displayedBmp == null && !item.downloaded) {
            displayedBmp = loadThumbnail(item)
        }
        if (!item.isVideo && (item.downloaded || item.mediumUrl.isNotBlank())) {
            isUpgradingHd = true
            val (hd, fromLocal) = loadFastHdPreview(item)
            if (hd != null) {
                displayedBmp = hd
                isLocalOriginal = fromLocal
            } else if (displayedBmp == null) {
                displayedBmp = loadThumbnail(item)
            }
            isUpgradingHd = false
        } else if (displayedBmp == null) {
            displayedBmp = loadThumbnail(item)
        }
    }

    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
        ) {
            val bmp = displayedBmp
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = item.title,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                val nextScale = (scale * zoom).coerceIn(1f, 5f)
                                scale = nextScale
                                offset = if (nextScale > 1f) offset + pan else Offset.Zero
                            }
                        }
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            translationX = offset.x
                            translationY = offset.y
                        }
                )
            } else {
                CircularProgressIndicator(
                    color = Color.White,
                    modifier = Modifier.align(Alignment.Center)
                )
            }

            // Top overlay bar
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.55f))
                    .padding(horizontal = 12.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = "关闭", tint = Color.White)
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.safeFileName,
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = buildString {
                            if (item.resolution.isNotBlank()) append("${item.resolution} · ")
                            append(formatBytes(item.sizeBytes))
                            if (item.date.isNotBlank()) append(" · ${item.date}")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.78f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (isLocalOriginal) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = Color(0xFF1E8E3E).copy(alpha = 0.85f)
                    ) {
                        Text(
                            text = "本地原图",
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                } else if (isUpgradingHd) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = Color.White.copy(alpha = 0.16f)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            CircularProgressIndicator(
                                color = Color.White,
                                strokeWidth = 1.8.dp,
                                modifier = Modifier.size(12.dp)
                            )
                            Text("高清预览", color = Color.White, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }

            // Bottom action bar
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.6f))
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (item.downloaded) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = Color(0xFF81C995),
                            modifier = Modifier.size(18.dp)
                        )
                        Text("已保存至相册", color = Color(0xFF81C995), style = MaterialTheme.typography.labelLarge)
                    }
                } else {
                    Text(
                        text = "双指捏合缩放 · ${downloadQuality.label}",
                        color = Color.White.copy(alpha = 0.75f),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                if (isOfflineLocal && (item.originalUrl.startsWith("content://") || item.originalUrl.startsWith("file://"))) {
                    Button(
                        onClick = {
                            try {
                                val uri = Uri.parse(item.originalUrl)
                                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = if (item.isVideo) "video/*" else "image/*"
                                    putExtra(Intent.EXTRA_STREAM, uri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                context.startActivity(Intent.createChooser(shareIntent, "分享照片"))
                            } catch (_: Exception) {
                            }
                        },
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("分享")
                    }
                } else {
                    Button(
                        onClick = onSave,
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            when {
                                item.downloaded -> "重新保存"
                                downloadQuality == DownloadQuality.FAST_MEDIUM && !item.isVideo -> "保存快速图"
                                else -> "保存原文件"
                            }
                        )
                    }
                }
            }
        }
    }
}
