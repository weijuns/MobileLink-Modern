package com.samsungimaging.mobilelink.model

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class ConnectionPhase {
    IDLE,
    CONNECTING_WIFI,
    DISCOVERING,
    BROWSING,
    CONNECTED,
    ERROR
}

enum class ThemeMode(val label: String) {
    SYSTEM("跟随系统"),
    LIGHT("浅色"),
    DARK("深色")
}

enum class AccentPalette(val label: String, val seedHex: Long) {
    GOOGLE_BLUE("Google 蓝", 0xFF1A73E8),
    TEAL("青碧", 0xFF00796B),
    INDIGO("靛紫", 0xFF5C6BC0),
    GREEN("森林绿", 0xFF2E7D32),
    ROSE("绯红", 0xFFC2185B),
    AMBER("琥珀", 0xFFEF6C00)
}

enum class MediaFilter(val label: String) {
    ALL("全部"),
    PHOTOS("照片"),
    VIDEOS("视频"),
    NOT_DOWNLOADED("未下载")
}

enum class DownloadQuality(val label: String) {
    ORIGINAL("全尺寸原图"),
    FAST_MEDIUM("社交快速图")
}

data class CameraDevice(
    val friendlyName: String,
    val modelName: String,
    val manufacturer: String,
    val udn: String,
    val locationUrl: String,
    val host: String,
    val port: Int,
    val contentDirectoryControlUrl: String,
    val contentDirectoryServiceType: String = "urn:schemas-upnp-org:service:ContentDirectory:1",
    val isLegacyCompatDevice: Boolean = false,
    val isDemo: Boolean = false
)

data class MediaItem(
    val id: String,
    val title: String,
    val date: String,
    val album: String,
    val isVideo: Boolean,
    val sizeBytes: Long,
    val resolution: String,
    val originalUrl: String,
    val mediumUrl: String = "",
    val mediumSizeBytes: Long = 0L,
    val thumbUrl: String,
    val protocolInfo: String,
    val downloaded: Boolean = false,
    val demoSeed: Int = 0
) {
    fun downloadUrlFor(quality: DownloadQuality): String {
        if (isVideo || quality == DownloadQuality.ORIGINAL) return originalUrl
        return mediumUrl.ifBlank { originalUrl }
    }

    fun downloadSizeFor(quality: DownloadQuality): Long {
        if (isVideo || quality == DownloadQuality.ORIGINAL) return sizeBytes
        return if (mediumUrl.isNotBlank() && mediumSizeBytes > 0L) mediumSizeBytes else sizeBytes
    }
    val fileExtension: String
        get() {
            val fromTitle = title.substringAfterLast('.', "")
            if (fromTitle.isNotBlank() && fromTitle.length <= 5) return fromTitle.lowercase(Locale.US)
            val fromUrl = originalUrl.substringBefore('?').substringAfterLast('.', "")
            if (fromUrl.isNotBlank() && fromUrl.length <= 5) return fromUrl.lowercase(Locale.US)
            return if (isVideo) "mp4" else "jpg"
        }

    val safeFileName: String
        get() {
            val clean = title.replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "IMG_$id" }
            return if (clean.contains('.')) clean else "$clean.$fileExtension"
        }

    /**
     * Session-independent cache key so cached thumbnails & previews survive across reconnects,
     * subnet changes (192.168.16.1 vs 192.168.101.1), and UPnP object ID renumbering.
     */
    val stableMediaKey: String
        get() = "cam_${safeFileName.lowercase(Locale.US)}_${sizeBytes}_${date.trim()}"
}

data class WifiStatus(
    val isWifiEnabled: Boolean = false,
    val isWifiConnected: Boolean = false,
    val ssid: String? = null,
    val bssid: String? = null,
    val ipAddress: String? = null,
    val gatewayIp: String? = null,
    val isProcessBound: Boolean = false,
    val isCameraSsidLikely: Boolean = false
)

data class ScannedCameraAp(
    val ssid: String,
    val bssid: String,
    val rssi: Int,
    val isOpen: Boolean,
    val isRemembered: Boolean = false
) {
    val signalLevel: Int
        get() = when {
            rssi >= -55 -> 4
            rssi >= -67 -> 3
            rssi >= -78 -> 2
            else -> 1
        }
}

data class RememberedCameraAp(
    val ssid: String,
    val bssid: String,
    val passphrase: String? = null,
    val lastConnectedMs: Long = System.currentTimeMillis()
)

data class DownloadProgress(
    val isRunning: Boolean = false,
    val currentFileName: String = "",
    val currentIndex: Int = 0,
    val totalCount: Int = 0,
    val currentFileBytes: Long = 0L,
    val currentFileTotalBytes: Long = 0L,
    val totalDownloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val peakSpeedBytesPerSec: Long = 0L,
    val activeWorkers: Int = 0,
    val completedCount: Int = 0,
    val failedCount: Int = 0,
    val lastFinishedMessage: String? = null
) {
    val currentFileFraction: Float
        get() = if (currentFileTotalBytes > 0) {
            (currentFileBytes.toFloat() / currentFileTotalBytes.toFloat()).coerceIn(0f, 1f)
        } else 0f

    val totalFraction: Float
        get() = if (totalBytes > 0) {
            (totalDownloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
        } else if (totalCount > 0) {
            (completedCount.toFloat() / totalCount.toFloat()).coerceIn(0f, 1f)
        } else 0f
}

data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val pureBlackDark: Boolean = false,
    val dynamicColor: Boolean = true,
    val accentPalette: AccentPalette = AccentPalette.GOOGLE_BLUE,
    val userAgentId: String = "",
    val folderName: String = "MobileLink",
    val forceHttp10Fallback: Boolean = false,
    val strictSamsungPrefixFilter: Boolean = false,
    val maxBrowseItems: Int = 2000,
    val keepScreenOn: Boolean = true,
    val downloadConcurrency: Int = 1,
    val highPerfWifiLock: Boolean = true,
    val downloadQuality: DownloadQuality = DownloadQuality.ORIGINAL
) {
    val fullUserAgent: String
        get() = "SEC_DSC_${userAgentId.ifBlank { "ANDROID" }}"
}

enum class LogLevel { INFO, WARN, ERROR }

data class LogEntry(
    val timestampMs: Long = System.currentTimeMillis(),
    val level: LogLevel,
    val tag: String,
    val message: String
) {
    fun formattedTime(): String {
        val sdf = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
        return sdf.format(Date(timestampMs))
    }
}

object SamsungCameraCatalog {
    val classicPrefixes = listOf(
        "WB150", "DV300", "DV500", "WB300", "ST200", "WB850",
        "NX20", "NX210", "NX1000", "EX2", "MV900", "QF30"
    )

    val newerPrefixes = listOf(
        "AP_SSC_", "GC_", "NX300", "NX2000", "NX30", "WB250", "WB800", "WB350", "ST150"
    )

    fun isSamsungCameraSsid(ssid: String?): Boolean {
        if (ssid.isNullOrBlank()) return false
        val cleaned = ssid.trim('"')
        return classicPrefixes.any { cleaned.contains(it, ignoreCase = true) } ||
            newerPrefixes.any { cleaned.contains(it, ignoreCase = true) }
    }

    fun isLegacySocketModel(nameOrSsid: String?): Boolean {
        if (nameOrSsid.isNullOrBlank()) return false
        return nameOrSsid.contains("QF30", ignoreCase = true) ||
            nameOrSsid.contains("EX2", ignoreCase = true)
    }
}

fun formatBytes(bytes: Long): String {
    if (bytes < 0) return "--"
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return String.format(Locale.US, "%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024) return String.format(Locale.US, "%.2f MB", mb)
    val gb = mb / 1024.0
    return String.format(Locale.US, "%.2f GB", gb)
}

fun formatSpeed(bytesPerSec: Long): String {
    if (bytesPerSec <= 0) return "0 KB/s"
    return "${formatBytes(bytesPerSec)}/s"
}
