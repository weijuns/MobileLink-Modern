package com.samsungimaging.mobilelink.storage

import android.content.Context
import android.os.Build
import com.samsungimaging.mobilelink.model.AccentPalette
import com.samsungimaging.mobilelink.model.AppSettings
import com.samsungimaging.mobilelink.model.DownloadQuality
import com.samsungimaging.mobilelink.model.RememberedCameraAp
import com.samsungimaging.mobilelink.model.ThemeMode
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

class SettingsStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(
        "mobilelink_modern_prefs",
        Context.MODE_PRIVATE
    )

    fun loadRememberedCameras(): List<RememberedCameraAp> {
        val raw = prefs.getString("remembered_camera_aps", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val ssid = obj.optString("ssid", "").trim()
                    if (ssid.isBlank()) continue
                    add(
                        RememberedCameraAp(
                            ssid = ssid,
                            bssid = obj.optString("bssid", "").trim(),
                            passphrase = obj.optString("passphrase", "").takeIf { it.isNotBlank() },
                            lastConnectedMs = obj.optLong("lastConnectedMs", 0L)
                        )
                    )
                }
            }.sortedByDescending { it.lastConnectedMs }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun rememberCamera(ssid: String, bssid: String?, passphrase: String? = null): List<RememberedCameraAp> {
        val cleanSsid = ssid.trim().trim('"')
        if (cleanSsid.isBlank() || cleanSsid.equals("<unknown ssid>", ignoreCase = true)) {
            return loadRememberedCameras()
        }
        val cleanBssid = bssid?.trim()?.lowercase()?.takeIf {
            it.isNotBlank() && it != "02:00:00:00:00:00"
        } ?: ""
        val existing = loadRememberedCameras().toMutableList()
        val prev = existing.firstOrNull { it.ssid.equals(cleanSsid, ignoreCase = true) }
        existing.removeAll { it.ssid.equals(cleanSsid, ignoreCase = true) }
        existing.add(
            0,
            RememberedCameraAp(
                ssid = cleanSsid,
                bssid = cleanBssid.ifBlank { prev?.bssid.orEmpty() },
                passphrase = passphrase ?: prev?.passphrase,
                lastConnectedMs = System.currentTimeMillis()
            )
        )
        saveRememberedCameras(existing.take(10))
        return loadRememberedCameras()
    }

    fun forgetRememberedCamera(ssid: String): List<RememberedCameraAp> {
        val next = loadRememberedCameras().filterNot { it.ssid.equals(ssid, ignoreCase = true) }
        saveRememberedCameras(next)
        return next
    }

    private fun saveRememberedCameras(list: List<RememberedCameraAp>) {
        val arr = JSONArray()
        for (cam in list) {
            arr.put(
                JSONObject().apply {
                    put("ssid", cam.ssid)
                    put("bssid", cam.bssid)
                    put("passphrase", cam.passphrase ?: "")
                    put("lastConnectedMs", cam.lastConnectedMs)
                }
            )
        }
        prefs.edit().putString("remembered_camera_aps", arr.toString()).apply()
    }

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

    fun loadLastCameraLocationUrl(gatewayIp: String): String? {
        return prefs.getString("last_location_url_$gatewayIp", null)?.takeIf { it.isNotBlank() }
    }

    fun saveLastCameraLocationUrl(gatewayIp: String, locationUrl: String) {
        if (gatewayIp.isBlank() || locationUrl.isBlank()) return
        prefs.edit().putString("last_location_url_$gatewayIp", locationUrl).apply()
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
