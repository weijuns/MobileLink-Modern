package com.samsungimaging.mobilelink.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.PatternMatcher
import android.os.PowerManager
import com.samsungimaging.mobilelink.model.SamsungCameraCatalog
import com.samsungimaging.mobilelink.model.WifiStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.net.Inet4Address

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
        if (active != null && activeWifiNetwork == null) {
            activeWifiNetwork = active
        }
        val currentNet = activeWifiNetwork
        val lp = currentNet?.let { connectivityManager.getLinkProperties(it) }
        val caps = currentNet?.let { connectivityManager.getNetworkCapabilities(it) }
        val ssid = extractSsid(caps)
        val ip = extractIpv4(lp)
        val gw = extractGatewayIpv4(lp)
        _status.update {
            it.copy(
                isWifiEnabled = enabled,
                isWifiConnected = currentNet != null,
                ssid = ssid,
                ipAddress = ip,
                gatewayIp = gw,
                isCameraSsidLikely = SamsungCameraCatalog.isSamsungCameraSsid(ssid)
            )
        }
    }

    /**
     * Binds the process network to the active Wi-Fi network so traffic to a camera Soft-AP
     * (which has no Internet access) isn't silently routed over 4G/5G cellular data.
     */
    fun bindProcessToWifi(): Boolean {
        val net = activeWifiNetwork ?: findCurrentWifiNetwork()
        if (net == null) {
            AppLogger.w("WiFi", "未检测到已连接的 Wi-Fi 网络，无法绑定路由")
            return false
        }
        activeWifiNetwork = net
        val ok = try {
            connectivityManager.bindProcessToNetwork(net)
        } catch (e: Exception) {
            AppLogger.e("WiFi", "bindProcessToNetwork 失败", e)
            false
        }
        _status.update { it.copy(isProcessBound = ok) }
        AppLogger.i("WiFi", "已将进程网络绑定至 Wi-Fi (${_status.value.ipAddress ?: "unknown IP"}): $ok")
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
     * Wi-Fi connection to a Samsung camera Soft-AP via the native system picker dialog.
     */
    fun requestCameraHotspot(
        ssidInput: String,
        passphrase: String?,
        isPrefixPattern: Boolean,
        onConnected: (Network) -> Unit,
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
        }
        if (!passphrase.isNullOrBlank()) {
            specifierBuilder.setWpa2Passphrase(passphrase)
        }

        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifierBuilder.build())
            .build()

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                AppLogger.i("WiFi", "系统热点连接成功: $trimmed")
                activeWifiNetwork = network
                connectivityManager.bindProcessToNetwork(network)
                val lp = connectivityManager.getLinkProperties(network)
                val ip = extractIpv4(lp)
                val gw = extractGatewayIpv4(lp)
                _status.update {
                    it.copy(
                        isWifiEnabled = true,
                        isWifiConnected = true,
                        ssid = trimmed,
                        ipAddress = ip,
                        gatewayIp = gw,
                        isProcessBound = true,
                        isCameraSsidLikely = true
                    )
                }
                onConnected(network)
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

        specifierCallback = callback
        try {
            AppLogger.i("WiFi", "唤起系统 Wi-Fi 面板匹配相机热点: $trimmed (前缀=$isPrefixPattern)")
            connectivityManager.requestNetwork(request, callback)
        } catch (e: Exception) {
            AppLogger.e("WiFi", "requestNetwork 调用失败", e)
            onFailed("无法发起热点连接：${e.message}")
        }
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

    @Suppress("DEPRECATION")
    private fun findCurrentWifiNetwork(): Network? {
        return try {
            connectivityManager.allNetworks.firstOrNull { net ->
                val caps = connectivityManager.getNetworkCapabilities(net)
                caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            }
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
