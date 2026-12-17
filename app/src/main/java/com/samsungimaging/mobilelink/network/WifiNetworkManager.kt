package com.samsungimaging.mobilelink.network

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.MacAddress
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.PatternMatcher
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.samsungimaging.mobilelink.model.SamsungCameraCatalog
import com.samsungimaging.mobilelink.model.ScannedCameraAp
import com.samsungimaging.mobilelink.model.WifiStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import kotlin.coroutines.resume

data class CameraWifiScanOutcome(
    val cameras: List<ScannedCameraAp>,
    val wifiEnabled: Boolean,
    val hasScanPermission: Boolean
)

/**
 * Modern Android 8 - Android 17 Wi-Fi manager.
 * Replaces deprecated WifiManager.startScan()/addNetwork()/enableNetwork() with
 * ConnectivityManager.NetworkCallback, bindProcessToNetwork(), and WifiNetworkSpecifier (API 29+).
 */
class WifiNetworkManager(context: Context) {
    private val appContext = context.applicationContext
    private val connectivityManager =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val wifiManager =
        appContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val powerManager =
        appContext.getSystemService(Context.POWER_SERVICE) as PowerManager

    private var wifiPerfLock: WifiManager.WifiLock? = null
    private var cpuWakeLock: PowerManager.WakeLock? = null

    private val _status = MutableStateFlow(WifiStatus())
    val status: StateFlow<WifiStatus> = _status.asStateFlow()

    @Volatile
    var activeWifiNetwork: Network? = null
        private set

    private var passiveCallback: ConnectivityManager.NetworkCallback? = null
    private var specifierCallback: ConnectivityManager.NetworkCallback? = null
    private var onWifiLostListener: (() -> Unit)? = null

    fun startMonitoring(onWifiLost: () -> Unit) {
        onWifiLostListener = onWifiLost
        refreshPassiveState()

        if (passiveCallback != null) return

        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()

        val callback = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
                override fun onAvailable(network: Network) = handleNetworkAvailable(network)
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) =
                    handleCapabilitiesChanged(network, caps)
                override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) =
                    handleLinkPropertiesChanged(network, lp)
                override fun onLost(network: Network) = handleNetworkLost(network)
            }
        } else {
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = handleNetworkAvailable(network)
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) =
                    handleCapabilitiesChanged(network, caps)
                override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) =
                    handleLinkPropertiesChanged(network, lp)
                override fun onLost(network: Network) = handleNetworkLost(network)
            }
        }

        passiveCallback = callback
        try {
            connectivityManager.registerNetworkCallback(request, callback)
        } catch (e: Exception) {
            AppLogger.e("WiFi", "注册 Wi-Fi 监听失败", e)
        }
    }

    fun stopMonitoring() {
        releaseHighPerformanceLocks()
        unbindProcessFromWifi()
        releaseSpecifierNetwork()
        passiveCallback?.let { cb ->
            try {
                connectivityManager.unregisterNetworkCallback(cb)
            } catch (_: Exception) {
            }
        }
        passiveCallback = null
    }

    /**
     * Disables Android Wi-Fi power-save polling (PSM/DTIM sleep) and keeps CPU awake
     * during active camera sessions & transfers to maximize local Wi-Fi throughput.
     */
    @Suppress("DEPRECATION")
    fun acquireHighPerformanceLocks(enableWifiLock: Boolean, enableCpuWakeLock: Boolean) {
        if (enableWifiLock) {
            try {
                if (wifiPerfLock == null) {
                    val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                    } else {
                        WifiManager.WIFI_MODE_FULL_HIGH_PERF
                    }
                    wifiPerfLock = wifiManager.createWifiLock(mode, "MobileLink:HighPerfWifi").apply {
                        setReferenceCounted(false)
                    }
                }
                if (wifiPerfLock?.isHeld == false) {
                    wifiPerfLock?.acquire()
                    AppLogger.i("WiFi", "已启用高速低延迟 Wi-Fi 性能锁 (关闭网卡休眠)")
                }
            } catch (e: Exception) {
                AppLogger.w("WiFi", "申请 Wi-Fi 性能锁失败: ${e.message}")
            }
        }
        if (enableCpuWakeLock) {
            try {
                if (cpuWakeLock == null) {
                    cpuWakeLock = powerManager.newWakeLock(
                        PowerManager.PARTIAL_WAKE_LOCK,
                        "MobileLink:TransferCpuLock"
                    ).apply {
                        setReferenceCounted(false)
                    }
                }
                if (cpuWakeLock?.isHeld == false) {
                    cpuWakeLock?.acquire(30 * 60 * 1000L) // 30 min safety timeout
                }
            } catch (e: Exception) {
                AppLogger.w("WiFi", "申请 CPU 传输唤醒锁失败: ${e.message}")
            }
        }
    }

    fun releaseHighPerformanceLocks() {
        try {
            if (wifiPerfLock?.isHeld == true) {
                wifiPerfLock?.release()
                AppLogger.i("WiFi", "已释放高速 Wi-Fi 性能锁")
            }
        } catch (_: Exception) {
        }
        try {
            if (cpuWakeLock?.isHeld == true) {
                cpuWakeLock?.release()
            }
        } catch (_: Exception) {
        }
    }

    fun refreshPassiveState() {
        val enabled = try {
            wifiManager.isWifiEnabled
        } catch (_: Exception) {
            false
        }
        val active = findCurrentWifiNetwork()
        if (specifierCallback == null) {
            // Always prefer a real client wlan* network and discard stale hotspot (ap0) handles
            activeWifiNetwork = active
        } else if (activeWifiNetwork != null && !isClientWifiNetwork(activeWifiNetwork!!)) {
            activeWifiNetwork = active
        }
        val currentNet = activeWifiNetwork
        val lp = currentNet?.let { connectivityManager.getLinkProperties(it) }
        val caps = currentNet?.let { connectivityManager.getNetworkCapabilities(it) }
        val ssid = extractSsid(caps)
        val bssid = extractBssid(caps)
        val ip = extractIpv4(lp)
        val gw = extractGatewayIpv4(lp)
        _status.update {
            it.copy(
                isWifiEnabled = enabled,
                isWifiConnected = currentNet != null,
                ssid = ssid,
                bssid = bssid,
                ipAddress = ip,
                gatewayIp = gw,
                isCameraSsidLikely = SamsungCameraCatalog.isSamsungCameraSsid(ssid)
            )
        }
    }

    fun hasWifiScanPermission(): Boolean {
        val fineOk = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val nearbyOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.NEARBY_WIFI_DEVICES
            ) == PackageManager.PERMISSION_GRANTED
        } else true
        return fineOk && nearbyOk
    }

    /**
     * Triggers an active Wi-Fi scan (best-effort) and returns ONLY nearby Samsung camera hotspots
     * matching known Samsung prefixes (`AP_SSC_`, `NX`, `WB`, `DV`, `ST`, `EX2`, `MV900`, `QF30`, `GC_`),
     * sorted by signal strength.
     */
    @Suppress("DEPRECATION")
    suspend fun scanNearbyCameraHotspots(
        rememberedSsids: Set<String> = emptySet(),
        triggerFreshScan: Boolean = true
    ): CameraWifiScanOutcome = withContext(Dispatchers.IO) {
        val enabled = try {
            wifiManager.isWifiEnabled
        } catch (_: Exception) {
            false
        }
        if (!enabled) {
            return@withContext CameraWifiScanOutcome(emptyList(), wifiEnabled = false, hasScanPermission = hasWifiScanPermission())
        }
        val permOk = hasWifiScanPermission()
        if (!permOk) {
            AppLogger.w("WiFi", "缺少精准位置/附近 Wi-Fi 权限，无法应用内扫描周围相机热点")
            return@withContext CameraWifiScanOutcome(emptyList(), wifiEnabled = true, hasScanPermission = false)
        }

        if (triggerFreshScan) {
            withTimeoutOrNull(2_800L) {
                suspendCancellableCoroutine<Unit> { cont ->
                    val receiver = object : BroadcastReceiver() {
                        override fun onReceive(context: Context?, intent: Intent?) {
                            try {
                                appContext.unregisterReceiver(this)
                            } catch (_: Exception) {
                            }
                            if (cont.isActive) cont.resume(Unit)
                        }
                    }
                    try {
                        val filter = IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            appContext.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
                        } else {
                            appContext.registerReceiver(receiver, filter)
                        }
                        cont.invokeOnCancellation {
                            try {
                                appContext.unregisterReceiver(receiver)
                            } catch (_: Exception) {
                            }
                        }
                        val started = try {
                            wifiManager.startScan()
                        } catch (_: Exception) {
                            false
                        }
                        if (!started) {
                            try {
                                appContext.unregisterReceiver(receiver)
                            } catch (_: Exception) {
                            }
                            if (cont.isActive) cont.resume(Unit)
                        }
                    } catch (_: Exception) {
                        if (cont.isActive) cont.resume(Unit)
                    }
                }
            }
        }

        val rawList = try {
            wifiManager.scanResults ?: emptyList()
        } catch (e: SecurityException) {
            AppLogger.w("WiFi", "读取 Wi-Fi 扫描结果权限受限: ${e.message}")
            return@withContext CameraWifiScanOutcome(emptyList(), wifiEnabled = true, hasScanPermission = false)
        } catch (_: Exception) {
            emptyList()
        }

        val rememberedLower = rememberedSsids.map { it.lowercase() }.toSet()
        val dedup = LinkedHashMap<String, ScannedCameraAp>()
        for (sr in rawList.sortedByDescending { it.level }) {
            val ssid = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                sr.wifiSsid?.toString()?.trim('"')
            } else {
                sr.SSID?.trim('"')
            }.orEmpty()
            if (ssid.isBlank() || !SamsungCameraCatalog.isSamsungCameraSsid(ssid)) continue
            val bssid = sr.BSSID?.trim()?.lowercase().orEmpty()
            val caps = sr.capabilities.orEmpty().uppercase()
            val isOpen = !caps.contains("WPA") && !caps.contains("PSK") && !caps.contains("SAE") && !caps.contains("WEP")
            val key = ssid.lowercase()
            if (!dedup.containsKey(key)) {
                dedup[key] = ScannedCameraAp(
                    ssid = ssid,
                    bssid = bssid,
                    rssi = sr.level,
                    isOpen = isOpen,
                    isRemembered = key in rememberedLower
                )
            }
        }
        val list = dedup.values.toList()
        AppLogger.i(
            "WiFi",
            "扫描附近三星相机热点完成：共发现 ${list.size} 个 (${list.joinToString { "${it.ssid}[${it.rssi}dBm]" }})"
        )
        CameraWifiScanOutcome(cameras = list, wifiEnabled = true, hasScanPermission = true)
    }

    /**
     * Binds the process network to the active Wi-Fi network so traffic to a camera Soft-AP
     * (which has no Internet access) isn't silently routed over 4G/5G cellular data.
     */
    fun bindProcessToWifi(): Boolean {
        val net = activeWifiNetwork?.takeIf { isClientWifiNetwork(it) } ?: findCurrentWifiNetwork()
        if (net == null) {
            AppLogger.w("WiFi", "未检测到已连接的客户端 Wi-Fi (wlan) 网络，无法绑定路由")
            return false
        }
        activeWifiNetwork = net
        val lp = connectivityManager.getLinkProperties(net)
        val iface = lp?.interfaceName ?: "unknown"
        val ip = extractIpv4(lp) ?: _status.value.ipAddress
        val gw = extractGatewayIpv4(lp) ?: _status.value.gatewayIp
        val ok = try {
            connectivityManager.bindProcessToNetwork(net)
        } catch (e: Exception) {
            AppLogger.e("WiFi", "bindProcessToNetwork 失败", e)
            false
        }
        _status.update {
            it.copy(
                isWifiConnected = true,
                ipAddress = ip ?: it.ipAddress,
                gatewayIp = gw ?: it.gatewayIp,
                isProcessBound = ok
            )
        }
        AppLogger.i("WiFi", "已绑定客户端 Wi-Fi: iface=$iface, IP=${ip ?: "?"}, GW=${gw ?: "?"}, bound=$ok")
        return ok
    }

    fun unbindProcessFromWifi() {
        try {
            connectivityManager.bindProcessToNetwork(null)
        } catch (_: Exception) {
        }
        _status.update { it.copy(isProcessBound = false) }
    }

    /**
     * Uses Android 10+ (API 29+) WifiNetworkSpecifier to request a temporary peer-to-peer
     * Wi-Fi connection to a Samsung camera Soft-AP.
     *
     * When BOTH exact [ssidInput] (`isPrefixPattern = false`) and [bssid] are provided AND
     * the user has previously approved that exact `(SSID, BSSID)` pair, Android 10-17
     * bypasses the confirmation prompt and connects automatically!
     */
    fun requestCameraHotspot(
        ssidInput: String,
        passphrase: String?,
        isPrefixPattern: Boolean,
        bssid: String? = null,
        onConnected: (network: Network, resolvedSsid: String?, resolvedBssid: String?) -> Unit,
        onFailed: (String) -> Unit
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            onFailed("当前系统低于 Android 10，请在系统 Wi-Fi 设置中手动连接相机热点")
            return
        }

        releaseSpecifierNetwork()

        val trimmed = ssidInput.trim()
        if (trimmed.isEmpty()) {
            onFailed("请输入相机热点 SSID 或前缀")
            return
        }

        val specifierBuilder = WifiNetworkSpecifier.Builder()
        if (isPrefixPattern) {
            specifierBuilder.setSsidPattern(PatternMatcher(trimmed, PatternMatcher.PATTERN_PREFIX))
        } else {
            specifierBuilder.setSsid(trimmed)
            val cleanBssid = bssid?.trim()?.lowercase()
            if (!cleanBssid.isNullOrBlank() && cleanBssid != "02:00:00:00:00:00") {
                try {
                    specifierBuilder.setBssid(MacAddress.fromString(cleanBssid))
                } catch (_: Exception) {
                }
            }
        }
        if (!passphrase.isNullOrBlank()) {
            specifierBuilder.setWpa2Passphrase(passphrase)
        }

        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifierBuilder.build())
            .build()

        val callback = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
                override fun onAvailable(network: Network) =
                    handleSpecifierConnected(network, trimmed, bssid, isPrefixPattern, onConnected)

                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    val ssid = extractSsid(caps)
                    val mac = extractBssid(caps)
                    if (!ssid.isNullOrBlank() || !mac.isNullOrBlank()) {
                        _status.update {
                            it.copy(
                                ssid = ssid ?: it.ssid,
                                bssid = mac ?: it.bssid,
                                isCameraSsidLikely = true
                            )
                        }
                    }
                }

                override fun onUnavailable() {
                    AppLogger.w("WiFi", "系统热点连接取消或未找到匹配相机: $trimmed")
                    onFailed("未连接到相机热点（用户取消或附近未发现匹配热点）")
                }

                override fun onLost(network: Network) {
                    if (activeWifiNetwork == network) {
                        AppLogger.w("WiFi", "相机直连热点已断开")
                        unbindProcessFromWifi()
                        onWifiLostListener?.invoke()
                    }
                }
            }
        } else {
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) =
                    handleSpecifierConnected(network, trimmed, bssid, isPrefixPattern, onConnected)

                override fun onUnavailable() {
                    AppLogger.w("WiFi", "系统热点连接取消或未找到匹配相机: $trimmed")
                    onFailed("未连接到相机热点（用户取消或附近未发现匹配热点）")
                }

                override fun onLost(network: Network) {
                    if (activeWifiNetwork == network) {
                        AppLogger.w("WiFi", "相机直连热点已断开")
                        unbindProcessFromWifi()
                        onWifiLostListener?.invoke()
                    }
                }
            }
        }

        specifierCallback = callback
        try {
            AppLogger.i(
                "WiFi",
                "发起相机热点直连: ssid=$trimmed, bssid=${bssid ?: "any"}, 前缀=$isPrefixPattern"
            )
            connectivityManager.requestNetwork(request, callback)
        } catch (e: Exception) {
            AppLogger.e("WiFi", "requestNetwork 调用失败", e)
            onFailed("无法发起热点连接：${e.message}")
        }
    }

    private fun handleSpecifierConnected(
        network: Network,
        requestedSsid: String,
        requestedBssid: String?,
        wasPrefix: Boolean,
        onConnected: (Network, String?, String?) -> Unit
    ) {
        activeWifiNetwork = network
        connectivityManager.bindProcessToNetwork(network)
        val lp = connectivityManager.getLinkProperties(network)
        val caps = connectivityManager.getNetworkCapabilities(network)
        val resolvedSsid = extractSsid(caps) ?: if (!wasPrefix) requestedSsid else null
        val resolvedBssid = extractBssid(caps) ?: requestedBssid
        val ip = extractIpv4(lp)
        val gw = extractGatewayIpv4(lp)
        AppLogger.i(
            "WiFi",
            "相机热点直连成功: SSID=${resolvedSsid ?: requestedSsid}, BSSID=${resolvedBssid ?: "?"}, IP=${ip ?: "?"}, GW=${gw ?: "?"}"
        )
        _status.update {
            it.copy(
                isWifiEnabled = true,
                isWifiConnected = true,
                ssid = resolvedSsid ?: requestedSsid,
                bssid = resolvedBssid,
                ipAddress = ip,
                gatewayIp = gw,
                isProcessBound = true,
                isCameraSsidLikely = true
            )
        }
        onConnected(network, resolvedSsid, resolvedBssid)
    }

    fun releaseSpecifierNetwork() {
        specifierCallback?.let { cb ->
            try {
                connectivityManager.unregisterNetworkCallback(cb)
            } catch (_: Exception) {
            }
        }
        specifierCallback = null
    }

    private fun handleNetworkAvailable(network: Network) {
        if (specifierCallback != null) return // Dedicated camera network takes priority
        if (!isClientWifiNetwork(network)) return // Ignore phone hotspot (ap0 / LOCAL_NETWORK)
        activeWifiNetwork = network
        val lp = connectivityManager.getLinkProperties(network)
        val caps = connectivityManager.getNetworkCapabilities(network)
        val ssid = extractSsid(caps)
        val ip = extractIpv4(lp)
        val gw = extractGatewayIpv4(lp)
        _status.update {
            it.copy(
                isWifiEnabled = true,
                isWifiConnected = true,
                ssid = ssid ?: it.ssid,
                ipAddress = ip ?: it.ipAddress,
                gatewayIp = gw ?: it.gatewayIp,
                isCameraSsidLikely = SamsungCameraCatalog.isSamsungCameraSsid(ssid)
            )
        }
    }

    private fun handleCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
        if (activeWifiNetwork != null && activeWifiNetwork != network && specifierCallback != null) return
        if (!isClientWifiNetwork(network, caps)) return // Ignore phone hotspot (ap0 / LOCAL_NETWORK)
        activeWifiNetwork = network
        val ssid = extractSsid(caps)
        _status.update {
            it.copy(
                isWifiEnabled = true,
                isWifiConnected = true,
                ssid = ssid ?: it.ssid,
                isCameraSsidLikely = SamsungCameraCatalog.isSamsungCameraSsid(ssid ?: it.ssid)
            )
        }
    }

    private fun handleLinkPropertiesChanged(network: Network, lp: LinkProperties) {
        if (activeWifiNetwork != null && activeWifiNetwork != network && specifierCallback != null) return
        if (!isClientWifiNetwork(network, lpOverride = lp)) return // Ignore phone hotspot (ap0)
        activeWifiNetwork = network
        val ip = extractIpv4(lp)
        val gw = extractGatewayIpv4(lp)
        _status.update {
            it.copy(
                isWifiEnabled = true,
                isWifiConnected = true,
                ipAddress = ip,
                gatewayIp = gw ?: it.gatewayIp
            )
        }
    }

    private fun handleNetworkLost(network: Network) {
        if (activeWifiNetwork == network) {
            activeWifiNetwork = findCurrentWifiNetwork()
            val stillConnected = activeWifiNetwork != null
            if (!stillConnected) {
                unbindProcessFromWifi()
            }
            _status.update {
                it.copy(
                    isWifiConnected = stillConnected,
                    ssid = if (stillConnected) it.ssid else null,
                    ipAddress = if (stillConnected) it.ipAddress else null,
                    isCameraSsidLikely = false
                )
            }
            if (!stillConnected) {
                onWifiLostListener?.invoke()
            }
        }
    }

    /**
     * Distinguishes a real client Wi-Fi connection (`wlan0`, `wlan1`) from the phone's own
     * tethering Soft-AP hotspot (`ap0`, `swlan0`, `NET_CAPABILITY_LOCAL_NETWORK`), which
     * Android 16/17 also reports with `TRANSPORT_WIFI`.
     */
    private fun isClientWifiNetwork(
        network: Network,
        capsOverride: NetworkCapabilities? = null,
        lpOverride: LinkProperties? = null
    ): Boolean {
        return try {
            val caps = capsOverride ?: connectivityManager.getNetworkCapabilities(network) ?: return false
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return false
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return false
            // Android 15+ (API 35) NET_CAPABILITY_LOCAL_NETWORK = 36 (used for ap0 tethering hotspot)
            if (Build.VERSION.SDK_INT >= 35) {
                try {
                    if (caps.hasCapability(36)) return false
                } catch (_: Exception) {
                }
            }
            val lp = lpOverride ?: connectivityManager.getLinkProperties(network)
            val iface = lp?.interfaceName?.lowercase().orEmpty()
            if (iface.startsWith("ap") ||
                iface.startsWith("swlan") ||
                iface.startsWith("softap") ||
                iface.startsWith("p2p") ||
                iface.startsWith("wigig")
            ) {
                return false
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    @Suppress("DEPRECATION")
    private fun findCurrentWifiNetwork(): Network? {
        return try {
            val candidates = connectivityManager.allNetworks.filter { isClientWifiNetwork(it) }
            // Strongly prefer wlan0/wlan* over any unnamed or secondary interface
            candidates.firstOrNull { net ->
                val iface = connectivityManager.getLinkProperties(net)?.interfaceName?.lowercase().orEmpty()
                iface.startsWith("wlan")
            } ?: candidates.firstOrNull()
        } catch (_: Exception) {
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun extractSsid(caps: NetworkCapabilities?): String? {
        val fromCaps = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            (caps?.transportInfo as? WifiInfo)?.ssid
        } else null
        val raw = fromCaps ?: try {
            wifiManager.connectionInfo?.ssid
        } catch (_: Exception) {
            null
        }
        val cleaned = raw?.trim('"')
        return if (cleaned.isNullOrBlank() || cleaned.equals("<unknown ssid>", ignoreCase = true)) {
            null
        } else {
            cleaned
        }
    }

    @Suppress("DEPRECATION")
    private fun extractBssid(caps: NetworkCapabilities?): String? {
        val fromCaps = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            (caps?.transportInfo as? WifiInfo)?.bssid
        } else null
        val raw = fromCaps ?: try {
            wifiManager.connectionInfo?.bssid
        } catch (_: Exception) {
            null
        }
        val cleaned = raw?.trim()?.lowercase()
        return if (cleaned.isNullOrBlank() || cleaned == "02:00:00:00:00:00" || cleaned == "00:00:00:00:00:00") {
            null
        } else {
            cleaned
        }
    }

    private fun extractIpv4(lp: LinkProperties?): String? {
        return lp?.linkAddresses
            ?.map { it.address }
            ?.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
            ?.hostAddress
    }

    private fun extractGatewayIpv4(lp: LinkProperties?): String? {
        if (lp == null) return null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            lp.dhcpServerAddress?.hostAddress?.let { if (it.isNotBlank()) return it }
        }
        val fromRoute = lp.routes
            .mapNotNull { it.gateway }
            .firstOrNull { it is Inet4Address && !it.isAnyLocalAddress && !it.isLoopbackAddress }
            ?.hostAddress
        if (!fromRoute.isNullOrBlank()) return fromRoute
        // Derive .1 gateway from local IPv4 if needed (e.g. 192.168.16.20 -> 192.168.16.1)
        val localIp = extractIpv4(lp) ?: return null
        val prefix = localIp.substringBeforeLast('.', "")
        return if (prefix.isNotBlank()) "$prefix.1" else null
    }
}
