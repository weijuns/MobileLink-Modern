package com.samsungimaging.mobilelink.storage

import android.content.Context
import android.os.Build
import com.samsungimaging.mobilelink.model.AccentPalette
import com.samsungimaging.mobilelink.model.AppSettings
import com.samsungimaging.mobilelink.model.DownloadQuality
import com.samsungimaging.mobilelink.model.ThemeMode
import java.util.UUID

class SettingsStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(
        "mobilelink_modern_prefs",
        Context.MODE_PRIVATE
    )

    fun getOrCreateClientMac(): String {
        val saved = prefs.getString("stable_client_mac", null)
        if (!saved.isNullOrBlank()) return saved
        // Generate a stable locally-administered MAC (02:xx:xx:xx:xx:xx) once per installation
        // so Samsung SMART CAMERA firmware remembers our paired phone across sessions!
        val rand = java.security.SecureRandom()
        val bytes = ByteArray(6).apply {
            rand.nextBytes(this)
            this[0] = ((this[0].toInt() and 0xFE) or 0x02).toByte()
        }
        val mac = bytes.joinToString(":") { "%02x".format(it) }
        prefs.edit().putString("stable_client_mac", mac).apply()
        return mac
    }

    fun loadDownloadedKeys(): Set<String> {
        return prefs.getStringSet("downloaded_media_keys", emptySet())?.toSet() ?: emptySet()
    }

    fun markDownloaded(fileName: String, sizeBytes: Long) {
        val current = loadDownloadedKeys().toMutableSet()
        val lower = fileName.lowercase()
        current.add(lower)
        if (sizeBytes > 0L) {
            current.add("$lower|$sizeBytes")
        }
        prefs.edit().putStringSet("downloaded_media_keys", current).apply()
    }

    fun clearDownloadedHistory() {
        prefs.edit().remove("downloaded_media_keys").apply()
    }

    fun load(): AppSettings {
        val savedUa = prefs.getString("user_agent_id", null) ?: run {
            val modelToken = Build.MODEL
                .replace(Regex("[^A-Za-z0-9]"), "")
                .take(10)
                .ifBlank { UUID.randomUUID().toString().replace("-", "").take(8).uppercase() }
            prefs.edit().putString("user_agent_id", modelToken).apply()
            modelToken
        }

        val themeMode = runCatching {
            ThemeMode.valueOf(prefs.getString("theme_mode", ThemeMode.SYSTEM.name) ?: ThemeMode.SYSTEM.name)
        }.getOrDefault(ThemeMode.SYSTEM)

        val palette = runCatching {
            AccentPalette.valueOf(
                prefs.getString("accent_palette", AccentPalette.GOOGLE_BLUE.name)
                    ?: AccentPalette.GOOGLE_BLUE.name
            )
        }.getOrDefault(AccentPalette.GOOGLE_BLUE)

        val quality = runCatching {
            DownloadQuality.valueOf(
                prefs.getString("download_quality", DownloadQuality.ORIGINAL.name)
                    ?: DownloadQuality.ORIGINAL.name
            )
        }.getOrDefault(DownloadQuality.ORIGINAL)

        return AppSettings(
            themeMode = themeMode,
            pureBlackDark = prefs.getBoolean("pure_black_dark", false),
            dynamicColor = prefs.getBoolean("dynamic_color", true),
            accentPalette = palette,
            userAgentId = savedUa,
            folderName = prefs.getString("folder_name", "MobileLink") ?: "MobileLink",
            forceHttp10Fallback = prefs.getBoolean("force_http10", false),
            strictSamsungPrefixFilter = prefs.getBoolean("strict_prefix", false),
            maxBrowseItems = prefs.getInt("max_browse_items", 2000),
            keepScreenOn = prefs.getBoolean("keep_screen_on", true),
            downloadConcurrency = prefs.getInt("download_concurrency", 1).coerceIn(1, 4),
            highPerfWifiLock = prefs.getBoolean("high_perf_wifi_lock", true),
            downloadQuality = quality
        )
    }

    fun save(settings: AppSettings) {
        prefs.edit()
            .putString("theme_mode", settings.themeMode.name)
            .putBoolean("pure_black_dark", settings.pureBlackDark)
            .putBoolean("dynamic_color", settings.dynamicColor)
            .putString("accent_palette", settings.accentPalette.name)
            .putString("user_agent_id", settings.userAgentId)
            .putString("folder_name", settings.folderName)
            .putBoolean("force_http10", settings.forceHttp10Fallback)
            .putBoolean("strict_prefix", settings.strictSamsungPrefixFilter)
            .putInt("max_browse_items", settings.maxBrowseItems)
            .putBoolean("keep_screen_on", settings.keepScreenOn)
            .putInt("download_concurrency", settings.downloadConcurrency.coerceIn(1, 4))
            .putBoolean("high_perf_wifi_lock", settings.highPerfWifiLock)
            .putString("download_quality", settings.downloadQuality.name)
            .apply()
    }
}
