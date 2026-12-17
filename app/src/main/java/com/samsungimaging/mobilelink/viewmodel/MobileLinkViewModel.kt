package com.samsungimaging.mobilelink.viewmodel

import android.app.Application
import android.graphics.Bitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.samsungimaging.mobilelink.model.AppSettings
import com.samsungimaging.mobilelink.model.CameraDevice
import com.samsungimaging.mobilelink.model.ConnectionPhase
import com.samsungimaging.mobilelink.model.DownloadProgress
import com.samsungimaging.mobilelink.model.DownloadQuality
import com.samsungimaging.mobilelink.model.MediaFilter
import com.samsungimaging.mobilelink.model.MediaItem
import com.samsungimaging.mobilelink.model.RememberedCameraAp
import com.samsungimaging.mobilelink.model.SamsungCameraCatalog
import com.samsungimaging.mobilelink.model.ScannedCameraAp
import com.samsungimaging.mobilelink.model.WifiStatus
import com.samsungimaging.mobilelink.model.formatSpeed
import com.samsungimaging.mobilelink.network.AppLogger
import com.samsungimaging.mobilelink.network.CameraHttpClient
import com.samsungimaging.mobilelink.network.DemoCameraData
import com.samsungimaging.mobilelink.network.PushConnectResult
import com.samsungimaging.mobilelink.network.SamsungPushMode
import com.samsungimaging.mobilelink.network.SamsungPushReceiver
import com.samsungimaging.mobilelink.network.SmartCameraModeClient
import com.samsungimaging.mobilelink.network.SsdpClient
import com.samsungimaging.mobilelink.network.UpnpMediaClient
import com.samsungimaging.mobilelink.network.WifiNetworkManager
import com.samsungimaging.mobilelink.storage.MediaStorageManager
import com.samsungimaging.mobilelink.storage.SettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

data class MobileLinkUiState(
    val phase: ConnectionPhase = ConnectionPhase.IDLE,
    val statusDetail: String = "请先在相机开启 MobileLink，再点击下方按钮连接",
    val wifiStatus: WifiStatus = WifiStatus(),
    val connectedCamera: CameraDevice? = null,
    val connectedSinceMs: Long? = null,
    val browseLoadedCount: Int = 0,
    val mediaItems: List<MediaItem> = emptyList(),
    val localSavedItems: List<MediaItem> = emptyList(),
    val selectedIds: Set<String> = emptySet(),
    val activeFilter: MediaFilter = MediaFilter.ALL,
    val downloadProgress: DownloadProgress = DownloadProgress(),
    val sessionDownloadedCount: Int = 0,
    val sessionDownloadedBytes: Long = 0L,
    val sessionPeakSpeedBytesPerSec: Long = 0L,
    val availableStorageBytes: Long = -1L,
    val thumbnailCacheBytes: Long = 0L,
    val settings: AppSettings = AppSettings(),
    val isScanningCameraWifi: Boolean = false,
    val scannedCameraHotspots: List<ScannedCameraAp> = emptyList(),
    val rememberedCameras: List<RememberedCameraAp> = emptyList(),
    val needsLocationPermissionForScan: Boolean = false,
    val snackbarMessage: String? = null
) {
    val isShowingOfflineLocal: Boolean
        get() = connectedCamera == null && mediaItems.isEmpty()

    val displayedItems: List<MediaItem>
        get() {
            val base = if (isShowingOfflineLocal) localSavedItems else mediaItems
            return when (activeFilter) {
                MediaFilter.ALL -> base
                MediaFilter.PHOTOS -> base.filter { !it.isVideo }
                MediaFilter.VIDEOS -> base.filter { it.isVideo }
                MediaFilter.NOT_DOWNLOADED -> if (isShowingOfflineLocal) base else base.filter { !it.downloaded }
            }
        }

    val filteredItems: List<MediaItem>
        get() = displayedItems

    val selectedItems: List<MediaItem>
        get() = mediaItems.filter { it.id in selectedIds }

    val selectedTotalBytes: Long
        get() = selectedItems.sumOf { it.downloadSizeFor(settings.downloadQuality).coerceAtLeast(0L) }
}

class MobileLinkViewModel(application: Application) : AndroidViewModel(application) {
    private val settingsStore = SettingsStore(application)
    private val wifiManager = WifiNetworkManager(application)
    private val ssdpClient = SsdpClient(application)
    private val storageManager = MediaStorageManager(application)

    private val _uiState = MutableStateFlow(
        MobileLinkUiState(
            settings = settingsStore.load(),
            rememberedCameras = settingsStore.loadRememberedCameras(),
            availableStorageBytes = storageManager.getAvailableStorageBytes(),
            thumbnailCacheBytes = storageManager.getThumbnailCacheSizeBytes()
        )
    )
    val uiState: StateFlow<MobileLinkUiState> = _uiState.asStateFlow()

    private val httpClient = CameraHttpClient(
        networkProvider = { wifiManager.activeWifiNetwork },
        userAgentProvider = { _uiState.value.settings.fullUserAgent }
    )
    private val upnpClient = UpnpMediaClient(httpClient)
    private val modeClient = SmartCameraModeClient(
        networkProvider = { wifiManager.activeWifiNetwork }
    )
    private val pushReceiver = SamsungPushReceiver(
        networkProvider = { wifiManager.activeWifiNetwork },
        storageManager = storageManager
    )
    private val stableClientMac: String = settingsStore.getOrCreateClientMac()
    @Volatile
    private var lastModeControlCameraIp: String? = null

    private var connectionJob: Job? = null
    private var scanWifiJob: Job? = null
    private var prewarmJob: Job? = null
    private var byeByeJob: Job? = null
    private var downloadJob: Job? = null
    private val cancelDownloadFlag = AtomicBoolean(false)
    private val isDownloadingActive = MutableStateFlow(false)
    private val thumbSemaphore = Semaphore(6)
    @Volatile
    private var suppressAutoConnect: Boolean = false

    init {
        AppLogger.init(application)
        AppLogger.i("Core", "MobileLink 2.2 初始化完成 (UA=${_uiState.value.settings.fullUserAgent}, ClientMAC=$stableClientMac)")
        wifiManager.startMonitoring {
            val cam = _uiState.value.connectedCamera
            if (cam != null && !cam.isDemo) {
                AppLogger.w("Core", "Wi-Fi 连接已断开，自动结束当前相机会话")
                disconnectCamera("Wi-Fi 已断开")
            }
        }
        viewModelScope.launch {
            wifiManager.status.collect { status ->
                _uiState.update { it.copy(wifiStatus = status) }
            }
        }
        refreshLocalLibrary()
        scanNearbyCameraHotspots(autoConnectIfRemembered = true)
    }

    fun refreshLocalLibrary() {
        viewModelScope.launch(Dispatchers.IO) {
            val folder = _uiState.value.settings.folderName
            val locals = storageManager.loadAllLocalSavedMedia(folder)
            _uiState.update { it.copy(localSavedItems = locals) }
        }
    }

    fun refreshEnvironment() {
        wifiManager.refreshPassiveState()
        refreshLocalLibrary()
        _uiState.update {
            it.copy(
                availableStorageBytes = storageManager.getAvailableStorageBytes(),
                thumbnailCacheBytes = storageManager.getThumbnailCacheSizeBytes(),
                rememberedCameras = settingsStore.loadRememberedCameras(),
                needsLocationPermissionForScan = !wifiManager.hasWifiScanPermission()
            )
        }
        val phase = _uiState.value.phase
        if ((phase == ConnectionPhase.IDLE || phase == ConnectionPhase.ERROR) &&
            _uiState.value.connectedCamera == null
        ) {
            scanNearbyCameraHotspots(autoConnectIfRemembered = !suppressAutoConnect)
        }
    }

    /**
     * Scans nearby Wi-Fi networks filtered STRICTLY to Samsung camera prefixes (`AP_SSC_`, `NX`,
     * `WB`, `DV`, `ST`, `EX2`, `MV900`, `QF30`, `GC_`).
     *
     * - If [autoConnectIfRemembered] is true and a previously approved camera `(SSID, BSSID)`
     *   is detected while idle, connects directly via exact `(SSID, BSSID)` without prompting!
     * - Otherwise updates [MobileLinkUiState.scannedCameraHotspots] so the UI displays ONLY the
     *   discovered Samsung camera(s) for 1-tap confirmation.
     */
    fun scanNearbyCameraHotspots(
        autoConnectIfRemembered: Boolean = false,
        triggerFreshScan: Boolean = true
    ) {
        if (_uiState.value.isScanningCameraWifi) return
        scanWifiJob?.cancel()
        scanWifiJob = viewModelScope.launch {
            val rememberedList = settingsStore.loadRememberedCameras()
            val rememberedBySsid = rememberedList.associateBy { it.ssid.lowercase() }
            _uiState.update {
                it.copy(
                    isScanningCameraWifi = true,
                    rememberedCameras = rememberedList
                )
            }
            val outcome = wifiManager.scanNearbyCameraHotspots(
                rememberedSsids = rememberedBySsid.keys,
                triggerFreshScan = triggerFreshScan
            )
            _uiState.update {
                it.copy(
                    isScanningCameraWifi = false,
                    scannedCameraHotspots = outcome.cameras,
                    needsLocationPermissionForScan = !outcome.hasScanPermission
                )
            }

            if (autoConnectIfRemembered &&
                !suppressAutoConnect &&
                _uiState.value.connectedCamera == null &&
                (_uiState.value.phase == ConnectionPhase.IDLE || _uiState.value.phase == ConnectionPhase.ERROR)
            ) {
                // Already on a Samsung camera Wi-Fi? Connect directly without re-requesting Wi-Fi!
                val currentWifi = wifiManager.status.value
                if (isAlreadyOnCameraWifi(currentWifi)) {
                    AppLogger.i("WiFi", "当前已连接相机热点 (${currentWifi.ssid ?: currentWifi.gatewayIp})，自动开始握手")
                    startDiscoveryAndConnect(allowAutoScanHotspot = false)
                    return@launch
                }

                // Found a previously connected/remembered camera broadcasting nearby? Auto-connect silently!
                val matched = outcome.cameras.firstOrNull { it.isRemembered }
                if (matched != null) {
                    val saved = rememberedBySsid[matched.ssid.lowercase()]
                    AppLogger.i("WiFi", "扫描到已记住的相机热点 ${matched.ssid} (${matched.bssid})，自动直连免确认")
                    connectCameraHotspotDirectly(
                        ssidInput = matched.ssid,
                        passphrase = saved?.passphrase,
                        isPrefix = false,
                        bssid = matched.bssid.ifBlank { saved?.bssid }
                    )
                }
            }
        }
    }

    fun connectScannedCameraHotspot(ap: ScannedCameraAp, passphrase: String? = null) {
        suppressAutoConnect = false
        val saved = settingsStore.loadRememberedCameras()
            .firstOrNull { it.ssid.equals(ap.ssid, ignoreCase = true) }
        connectCameraHotspotDirectly(
            ssidInput = ap.ssid,
            passphrase = passphrase ?: saved?.passphrase,
            isPrefix = false,
            bssid = ap.bssid.ifBlank { saved?.bssid }
        )
    }

    fun connectRememberedCamera(cam: RememberedCameraAp) {
        suppressAutoConnect = false
        connectCameraHotspotDirectly(
            ssidInput = cam.ssid,
            passphrase = cam.passphrase,
            isPrefix = false,
            bssid = cam.bssid.takeIf { it.isNotBlank() }
        )
    }

    fun forgetRememberedCamera(ssid: String) {
        val updated = settingsStore.forgetRememberedCamera(ssid)
        _uiState.update { state ->
            state.copy(
                rememberedCameras = updated,
                scannedCameraHotspots = state.scannedCameraHotspots.map {
                    if (it.ssid.equals(ssid, ignoreCase = true)) it.copy(isRemembered = false) else it
                },
                snackbarMessage = "已取消记住相机：$ssid"
            )
        }
    }

    private fun isAlreadyOnCameraWifi(wifi: WifiStatus): Boolean {
        if (!wifi.isWifiConnected) return false
        if (wifi.isCameraSsidLikely) return true
        val cClass = wifi.gatewayIp?.split('.')?.getOrNull(2)
        return cClass in setOf("101", "102", "103", "104", "107", "16")
    }

    fun startDiscoveryAndConnect(allowAutoScanHotspot: Boolean = true) {
        if (_uiState.value.phase == ConnectionPhase.DISCOVERING ||
            _uiState.value.phase == ConnectionPhase.BROWSING
        ) {
            return
        }

        suppressAutoConnect = false
        connectionJob?.cancel()
        scanWifiJob?.cancel()
        prewarmJob?.cancel()
        byeByeJob?.cancel()

        connectionJob = viewModelScope.launch {
            wifiManager.refreshPassiveState()
            val wifi = wifiManager.status.value
            if (!isAlreadyOnCameraWifi(wifi)) {
                if (allowAutoScanHotspot) {
                    // Smart in-app camera Wi-Fi discovery instead of forcing user to system Wi-Fi settings!
                    _uiState.update {
                        it.copy(
                            phase = ConnectionPhase.CONNECTING_WIFI,
                            isScanningCameraWifi = true,
                            statusDetail = "正在扫描附近三星相机 Wi-Fi（AP_SSC_ / NX / WB）..."
                        )
                    }
                    val rememberedList = settingsStore.loadRememberedCameras()
                    val rememberedBySsid = rememberedList.associateBy { it.ssid.lowercase() }
                    val outcome = wifiManager.scanNearbyCameraHotspots(
                        rememberedSsids = rememberedBySsid.keys,
                        triggerFreshScan = true
                    )
                    _uiState.update {
                        it.copy(
                            isScanningCameraWifi = false,
                            scannedCameraHotspots = outcome.cameras,
                            rememberedCameras = rememberedList,
                            needsLocationPermissionForScan = !outcome.hasScanPermission
                        )
                    }

                    if (!outcome.wifiEnabled) {
                        _uiState.update {
                            it.copy(
                                phase = ConnectionPhase.ERROR,
                                statusDetail = "手机 Wi-Fi 未开启，请先打开 Wi-Fi 开关后重试。"
                            )
                        }
                        return@launch
                    }

                    // 1) Remembered camera found -> silent direct reconnect!
                    val matchedRemembered = outcome.cameras.firstOrNull { it.isRemembered }
                    if (matchedRemembered != null) {
                        val saved = rememberedBySsid[matchedRemembered.ssid.lowercase()]
                        connectCameraHotspotDirectly(
                            ssidInput = matchedRemembered.ssid,
                            passphrase = saved?.passphrase,
                            isPrefix = false,
                            bssid = matchedRemembered.bssid.ifBlank { saved?.bssid }
                        )
                        return@launch
                    }

                    // 2) New Samsung camera(s) found -> show right inside Dashboard for 1-tap confirmation!
                    if (outcome.cameras.isNotEmpty()) {
                        val names = outcome.cameras.joinToString("、") { it.ssid }
                        _uiState.update {
                            it.copy(
                                phase = ConnectionPhase.IDLE,
                                statusDetail = "已发现附近三星相机：$names。点击上方相机热点即可确认连接（首次连接后将自动记住）。"
                            )
                        }
                        return@launch
                    }

                    // 3) No scan results (e.g. location permission not granted or throttled):
                    //    If user already has a remembered camera, try direct silent reconnect to it;
                    //    otherwise open Android's filtered AP_SSC_ specifier picker in-app!
                    val lastRemembered = rememberedList.firstOrNull()
                    if (lastRemembered != null) {
                        AppLogger.i("WiFi", "未从扫描列表获取结果，尝试直接连接上次记住的相机 ${lastRemembered.ssid}")
                        connectCameraHotspotDirectly(
                            ssidInput = lastRemembered.ssid,
                            passphrase = lastRemembered.passphrase,
                            isPrefix = false,
                            bssid = lastRemembered.bssid.takeIf { it.isNotBlank() }
                        )
                        return@launch
                    }

                    AppLogger.i("WiFi", "扫描列表未发现相机，唤起系统 AP_SSC_ 相机前缀直连面板")
                    connectCameraHotspotDirectly(
                        ssidInput = "AP_SSC_",
                        passphrase = null,
                        isPrefix = true
                    )
                    return@launch
                }

                if (!wifi.isWifiConnected) {
                    _uiState.update {
                        it.copy(
                            phase = ConnectionPhase.ERROR,
                            statusDetail = "当前未连接任何 Wi-Fi，请确认相机 Wi-Fi 已开启后重试。"
                        )
                    }
                    AppLogger.w("Core", "启动搜索失败：未连接 Wi-Fi")
                    return@launch
                }
            }

            if (_uiState.value.settings.strictSamsungPrefixFilter &&
                wifi.ssid != null &&
                !SamsungCameraCatalog.isSamsungCameraSsid(wifi.ssid)
            ) {
                _uiState.update {
                    it.copy(
                        phase = ConnectionPhase.ERROR,
                        statusDetail = "当前 Wi-Fi (${wifi.ssid}) 非三星相机前缀，可在设置中关闭「仅匹配三星前缀」"
                    )
                }
                return@launch
            }

            wifiManager.bindProcessToWifi()
            wifiManager.acquireHighPerformanceLocks(
                enableWifiLock = _uiState.value.settings.highPerfWifiLock,
                enableCpuWakeLock = false
            )

            _uiState.update {
                it.copy(
                    phase = ConnectionPhase.DISCOVERING,
                    statusDetail = "正在局域网搜索三星相机 (SSDP M-SEARCH)...",
                    connectedCamera = null,
                    mediaItems = emptyList(),
                    selectedIds = emptySet(),
                    browseLoadedCount = 0
                )
            }

            var foundDevice: CameraDevice? = null
            val currentWifi = wifiManager.status.value
            val activeNet = wifiManager.activeWifiNetwork
            val gatewayIp = currentWifi.gatewayIp
            val localIp = currentWifi.ipAddress
            val macNoColons = stableClientMac.replace(":", "").uppercase()
            val cClass = gatewayIp?.split('.')?.getOrNull(2)

            AppLogger.i("Core", "开始连接相机: SSID=${currentWifi.ssid ?: "?"}, LocalIP=${localIp ?: "?"}, GW=${gatewayIp ?: "?"}, CClass=${cClass ?: "?"}")

            // Samsung SMART CAMERA App subnet-based mode detection (CMUtil.getAppTypeFromCamera):
            // 101 = MobileLink (PullService, SSDP port 1901)
            // 102 = Remote Viewfinder (LiveShutter)
            // 103 = AutoShare (PushService S2L, camera TCP 801..803 -> phone TCP 1801)
            // 104 = SelectivePush (PushService SP, camera TCP 8100..8103 -> phone TCP 18100)
            // 107 = ModeManager (SEC Mode Server TCP 7788)
            if (cClass == "103" && !gatewayIp.isNullOrBlank() && !localIp.isNullOrBlank()) {
                connectPushMode(SamsungPushMode.AUTO_SHARE, gatewayIp, localIp, currentWifi.ssid)
                return@launch
            }
            if (cClass == "104" && !gatewayIp.isNullOrBlank() && !localIp.isNullOrBlank()) {
                connectPushMode(SamsungPushMode.SELECTIVE_PUSH, gatewayIp, localIp, currentWifi.ssid)
                return@launch
            }
            if (cClass == "102") {
                wifiManager.releaseHighPerformanceLocks()
                _uiState.update {
                    it.copy(
                        phase = ConnectionPhase.ERROR,
                        statusDetail = "检测到相机当前处于「遥控取景器 (Remote Viewfinder, $gatewayIp)」模式。请在相机 Wi-Fi 菜单切换至 MobileLink、AutoShare 或选择发送模式后再连接。"
                    )
                }
                return@launch
            }

            // Step 1: Samsung SMART CAMERA 3.0 (192.168.107.1 or unknown newer firmware) port 7788 handshake
            var modeDefaultUrl: String? = null
            var preferNewMlPrefix = currentWifi.ssid?.contains("AP_SSC_", ignoreCase = true) == true && cClass != "101"
            val callbackUrlSignal = java.util.concurrent.atomic.AtomicReference<String?>(null)

            val shouldTryMode7788 = !gatewayIp.isNullOrBlank() && !localIp.isNullOrBlank() &&
                cClass != "101" && cClass != "16"

            if (shouldTryMode7788) {
                _uiState.update {
                    it.copy(
                        statusDetail = "正在握手相机（若相机屏幕弹出连接确认，请点击「允许」）..."
                    )
                }
                val cbPort = modeClient.startCallbackServer(localIp!!, gatewayIp!!) { mode, url ->
                    if (!url.isNullOrBlank()) {
                        callbackUrlSignal.set(url)
                    }
                    if (mode == "byebye") {
                        viewModelScope.launch {
                            disconnectCamera("相机端已断开连接 (Mode Server byebye)")
                        }
                    }
                }

                val modeReply = modeClient.sendModeControl(
                    cameraIp = gatewayIp,
                    localIpv4 = localIp,
                    clientMacWithColons = stableClientMac,
                    nts = "alive",
                    callbackPort = cbPort,
                    maxAttempts = if (cClass == "107") 6 else 1
                )

                if (modeReply != null) {
                    if (modeReply.statusCode == 401) {
                        modeClient.stopCallbackServer()
                        wifiManager.releaseHighPerformanceLocks()
                        _uiState.update {
                            it.copy(
                                phase = ConnectionPhase.ERROR,
                                statusDetail = "相机拒绝了连接 (HTTP 401)：请在相机屏幕弹出提示时点击「允许」，或重启相机 Wi-Fi 后重试。"
                            )
                        }
                        return@launch
                    }
                    if (modeReply.statusCode == 503) {
                        modeClient.stopCallbackServer()
                        wifiManager.releaseHighPerformanceLocks()
                        _uiState.update {
                            it.copy(
                                phase = ConnectionPhase.ERROR,
                                statusDetail = "相机正忙或已连接其他手机 (HTTP 503)，请重启相机 Wi-Fi 后重试。"
                            )
                        }
                        return@launch
                    }
                    if (modeReply.isSecModeServer) {
                        lastModeControlCameraIp = gatewayIp
                        val opLower = modeReply.operationMode.lowercase()
                        AppLogger.i(
                            "Core",
                            "识别为新版 Samsung SMART CAMERA App 固件 (Mode=${modeReply.operationMode}, MVERSION=${modeReply.mVersion ?: "-"})"
                        )
                        if (opLower.contains("autoshare")) {
                            connectPushMode(SamsungPushMode.AUTO_SHARE, gatewayIp, localIp, currentWifi.ssid)
                            return@launch
                        }
                        if (opLower.contains("selectivepush") || opLower.contains("groupshare") || opLower.contains("mobilebackup")) {
                            connectPushMode(SamsungPushMode.SELECTIVE_PUSH, gatewayIp, localIp, currentWifi.ssid)
                            return@launch
                        }
                        modeDefaultUrl = modeReply.defaultUrl ?: callbackUrlSignal.get()
                        preferNewMlPrefix = !modeReply.mVersion.isNullOrBlank()
                        if (modeDefaultUrl == null) {
                            delay(600L)
                            modeDefaultUrl = callbackUrlSignal.get()
                        }
                    } else {
                        modeClient.stopCallbackServer()
                    }
                } else {
                    modeClient.stopCallbackServer()
                }
            }

            // Build prioritized pairing User-Agent list supporting BOTH classic/AP_SSC MobileLink (SEC_DSC_) and Smart Camera 3.0 (SEC_RVF_ML_)
            val pairingUserAgents = if (preferNewMlPrefix) {
                listOf(
                    "SEC_RVF_ML_$macNoColons",
                    _uiState.value.settings.fullUserAgent,
                    "SEC_ML_$macNoColons",
                    "SEC_DSC_$macNoColons"
                ).distinct()
            } else {
                listOf(
                    _uiState.value.settings.fullUserAgent,
                    "SEC_RVF_ML_$macNoColons",
                    "SEC_ML_$macNoColons",
                    "SEC_DSC_$macNoColons"
                ).distinct()
            }

            // Upgraded NX1000 MobileLink (192.168.101.1) uses SSDP port 1901! Search BOTH 1901 and 1900.
            val ssdpPorts = if (cClass == "101") listOf(1901, 1900) else listOf(1900, 1901)

            // Step 2: Try advertised Default-Url or last known working camera URL first (instant ~0.3s reconnect!)
            val lastKnownUrl = gatewayIp?.let { settingsStore.loadLastCameraLocationUrl(it) }
            val fastUrl = modeDefaultUrl ?: callbackUrlSignal.get() ?: lastKnownUrl
            if (!fastUrl.isNullOrBlank()) {
                _uiState.update {
                    it.copy(statusDetail = "正在快速连接相机服务 ($fastUrl)...")
                }
                foundDevice = upnpClient.inspectDevice(
                    locationUrl = fastUrl,
                    currentSsid = currentWifi.ssid,
                    pairingUserAgents = pairingUserAgents,
                    readTimeoutMs = if (fastUrl == lastKnownUrl) 3_000 else 35_000
                )
            }

            // Step 3: Parallel SSDP (1900 + 1901) + immediate Direct Gateway UPnP probe (0ms delay!)
            if (foundDevice == null) {
                _uiState.update {
                    it.copy(statusDetail = "正在局域网搜索三星相机 (SSDP 1900/1901 + 网关探测)...")
                }
                try {
                    coroutineScope {
                        var directProbeJob: Job? = null
                        val ssdpJob = launch {
                            ssdpClient.discoverCameras(
                                wifiNetwork = activeNet,
                                localIpv4 = currentWifi.ipAddress,
                                gatewayIpv4 = gatewayIp,
                                userAgent = pairingUserAgents.firstOrNull(),
                                ssdpPorts = ssdpPorts,
                                timeoutMs = 18_000L
                            ) { ssdp ->
                                val candidate = upnpClient.inspectDevice(
                                    locationUrl = ssdp.location,
                                    currentSsid = currentWifi.ssid,
                                    pairingUserAgents = pairingUserAgents
                                )
                                if (candidate != null) {
                                    foundDevice = candidate
                                    directProbeJob?.cancel()
                                    true
                                } else {
                                    false
                                }
                            }
                        }

                        // Parallel direct-gateway probe starts immediately (200ms) with short 3.0s timeout
                        directProbeJob = if (!gatewayIp.isNullOrBlank()) {
                            launch(Dispatchers.IO) {
                                delay(200L)
                                if (foundDevice != null) return@launch

                                val cbUrl = callbackUrlSignal.get()
                                val candidateUrls = buildList {
                                    if (!cbUrl.isNullOrBlank()) add(cbUrl)
                                    if (!lastKnownUrl.isNullOrBlank()) add(lastKnownUrl)
                                    add("http://$gatewayIp:7676/smp_6_")
                                    add("http://$gatewayIp:7676/smp_2_")
                                    add("http://$gatewayIp:7676/smp_3_")
                                    add("http://$gatewayIp:7676/smp_4_")
                                    add("http://$gatewayIp:7676/smp_5_")
                                    add("http://$gatewayIp:7676/smp_7_")
                                    add("http://$gatewayIp:7676/smp_8_")
                                    add("http://$gatewayIp:7676/smp_10_")
                                    add("http://$gatewayIp:7676/smp_1_")
                                    add("http://$gatewayIp:7676/DeviceDescription.xml")
                                    add("http://$gatewayIp:52235/dmr/SamsungMRDesc.xml")
                                    add("http://$gatewayIp:80/description.xml")
                                    add("http://$gatewayIp:49152/description.xml")
                                }.distinct()
                                AppLogger.i("UPnP", "并行探测相机网关描述地址 ($gatewayIp)...")
                                for (url in candidateUrls) {
                                    if (!isActive || foundDevice != null) break
                                    val candidate = try {
                                        upnpClient.inspectDevice(
                                            locationUrl = url,
                                            currentSsid = currentWifi.ssid,
                                            pairingUserAgents = pairingUserAgents,
                                            readTimeoutMs = 3_000
                                        )
                                    } catch (e: Exception) {
                                        AppLogger.w("UPnP", "探测 $url 异常: ${e.message}")
                                        null
                                    }
                                    if (candidate != null) {
                                        AppLogger.i("UPnP", "直连网关探测成功: $url")
                                        foundDevice = candidate
                                        ssdpJob.cancel()
                                        break
                                    }
                                }
                            }
                        } else null

                        ssdpJob.join()
                        directProbeJob?.cancel()
                    }
                } catch (e: Exception) {
                    if (foundDevice == null) {
                        AppLogger.e("SSDP", "搜索过程异常", e)
                    }
                }
            }

            val device = foundDevice
            if (device == null) {
                if (!gatewayIp.isNullOrBlank()) {
                    modeClient.scanOpenPorts(gatewayIp)
                }
                wifiManager.releaseHighPerformanceLocks()
                _uiState.update {
                    it.copy(
                        phase = ConnectionPhase.ERROR,
                        statusDetail = "未发现相机服务。请确认相机处于 MobileLink 等待连接界面，且手机已连上相机热点。"
                    )
                }
                return@launch
            }

            if (!gatewayIp.isNullOrBlank() && device.locationUrl.startsWith("http://", ignoreCase = true)) {
                settingsStore.saveLastCameraLocationUrl(gatewayIp, device.locationUrl)
            }
            browseConnectedCamera(device)
        }
    }

    fun connectCameraHotspotDirectly(
        ssidInput: String,
        passphrase: String?,
        isPrefix: Boolean,
        bssid: String? = null
    ) {
        suppressAutoConnect = false
        connectionJob?.cancel()
        _uiState.update {
            it.copy(
                phase = ConnectionPhase.CONNECTING_WIFI,
                statusDetail = if (isPrefix) {
                    "正在匹配三星相机热点「$ssidInput*」..."
                } else {
                    "正在直连相机热点「$ssidInput」..."
                }
            )
        }
        wifiManager.requestCameraHotspot(
            ssidInput = ssidInput,
            passphrase = passphrase,
            isPrefixPattern = isPrefix,
            bssid = bssid,
            onConnected = { _, resolvedSsid, resolvedBssid ->
                viewModelScope.launch {
                    val finalSsid = resolvedSsid?.takeIf { it.isNotBlank() }
                        ?: if (!isPrefix) ssidInput.trim() else null
                    val finalBssid = resolvedBssid ?: bssid
                    if (!finalSsid.isNullOrBlank()) {
                        val updated = settingsStore.rememberCamera(finalSsid, finalBssid, passphrase)
                        _uiState.update { state ->
                            state.copy(
                                rememberedCameras = updated,
                                scannedCameraHotspots = state.scannedCameraHotspots.map {
                                    if (it.ssid.equals(finalSsid, ignoreCase = true)) it.copy(isRemembered = true) else it
                                }
                            )
                        }
                        AppLogger.i("WiFi", "已记住相机热点：$finalSsid (${finalBssid ?: "-"})，下次将自动免选直连")
                    }
                    delay(650L) // Allow camera DHCP + UPnP daemon to settle
                    startDiscoveryAndConnect(allowAutoScanHotspot = false)
                }
            },
            onFailed = { reason ->
                _uiState.update {
                    it.copy(
                        phase = ConnectionPhase.IDLE,
                        statusDetail = reason,
                        snackbarMessage = reason
                    )
                }
            }
        )
    }

    fun startDemoMode() {
        connectionJob?.cancel()
        scanWifiJob?.cancel()
        prewarmJob?.cancel()
        byeByeJob?.cancel()
        AppLogger.i("Demo", "启动演示模式（模拟 Samsung NX210 相机）")
        val demoDevice = DemoCameraData.createDemoDevice()
        val demoItems = DemoCameraData.createDemoItems()
        _uiState.update {
            it.copy(
                phase = ConnectionPhase.CONNECTED,
                statusDetail = "已进入演示模式，可完整体验相册浏览、缩放与高速并发保存流程",
                connectedCamera = demoDevice,
                connectedSinceMs = System.currentTimeMillis(),
                mediaItems = demoItems,
                browseLoadedCount = demoItems.size,
                selectedIds = emptySet(),
                snackbarMessage = "演示模式已连接：${demoDevice.friendlyName}"
            )
        }
    }

    fun refreshCameraMedia() {
        val device = _uiState.value.connectedCamera
        if (device == null || device.contentDirectoryControlUrl.isBlank()) {
            refreshLocalLibrary()
            return
        }
        if (device.isDemo) {
            startDemoMode()
            return
        }
        connectionJob?.cancel()
        connectionJob = viewModelScope.launch {
            browseConnectedCamera(device)
        }
    }

    private suspend fun connectPushMode(
        mode: SamsungPushMode,
        cameraIp: String,
        localIp: String,
        ssid: String?
    ) {
        _uiState.update {
            it.copy(
                phase = ConnectionPhase.DISCOVERING,
                statusDetail = "正在握手 ${mode.displayName}（若相机屏幕弹出连接确认，请点击「允许」）..."
            )
        }

        val result = pushReceiver.connectAndStart(
            mode = mode,
            cameraIp = cameraIp,
            localIp = localIp,
            clientMacWithColons = stableClientMac,
            folderNameProvider = { _uiState.value.settings.folderName },
            onReceiveStart = { fileName, totalBytes ->
                _uiState.update { state ->
                    state.copy(
                        downloadProgress = DownloadProgress(
                            isRunning = true,
                            currentFileName = fileName,
                            currentIndex = state.sessionDownloadedCount + 1,
                            totalCount = state.sessionDownloadedCount + 1,
                            currentFileBytes = 0L,
                            currentFileTotalBytes = totalBytes,
                            totalBytes = totalBytes,
                            activeWorkers = 1
                        )
                    )
                }
            },
            onReceiveProgress = { fileName, received, total, speedBps ->
                _uiState.update { state ->
                    state.copy(
                        sessionPeakSpeedBytesPerSec = maxOf(state.sessionPeakSpeedBytesPerSec, speedBps),
                        downloadProgress = state.downloadProgress.copy(
                            isRunning = true,
                            currentFileName = fileName,
                            currentFileBytes = received,
                            currentFileTotalBytes = total,
                            totalDownloadedBytes = received,
                            totalBytes = total,
                            speedBytesPerSec = speedBps,
                            peakSpeedBytesPerSec = maxOf(state.downloadProgress.peakSpeedBytesPerSec, speedBps),
                            activeWorkers = 1
                        )
                    )
                }
            },
            onPhotoSaved = { savedItem, _ ->
                settingsStore.markDownloaded(savedItem.safeFileName, savedItem.sizeBytes)
                _uiState.update { state ->
                    val newCount = state.sessionDownloadedCount + 1
                    val newBytes = state.sessionDownloadedBytes + savedItem.sizeBytes
                    state.copy(
                        mediaItems = listOf(savedItem) + state.mediaItems,
                        localSavedItems = listOf(savedItem) + state.localSavedItems.filterNot { it.title == savedItem.title },
                        browseLoadedCount = state.mediaItems.size + 1,
                        sessionDownloadedCount = newCount,
                        sessionDownloadedBytes = newBytes,
                        statusDetail = "已连接 ${mode.displayName} · 本次已自动接收 $newCount 张照片",
                        downloadProgress = state.downloadProgress.copy(
                            isRunning = false,
                            completedCount = newCount,
                            lastFinishedMessage = "已接收 ${savedItem.title}"
                        ),
                        snackbarMessage = "已接收并保存到相册：${savedItem.title}"
                    )
                }
            },
            onCameraByeBye = { reason ->
                viewModelScope.launch {
                    disconnectCamera(reason)
                }
            }
        )

        when (result) {
            is PushConnectResult.Connected -> {
                wifiManager.acquireHighPerformanceLocks(
                    enableWifiLock = _uiState.value.settings.highPerfWifiLock,
                    enableCpuWakeLock = true
                )
                val modelLabel = ssid?.removePrefix("AP_SSC_")?.substringBefore('-')?.replace('_', ' ')
                    ?.ifBlank { "Samsung Smart Camera" } ?: "Samsung Smart Camera"
                val pushDevice = CameraDevice(
                    friendlyName = "$modelLabel (${mode.displayName})",
                    modelName = modelLabel,
                    manufacturer = "Samsung",
                    udn = "push:$cameraIp:${result.cameraPort}",
                    locationUrl = "http://$cameraIp:${result.cameraPort}",
                    host = cameraIp,
                    port = result.cameraPort,
                    contentDirectoryControlUrl = ""
                )
                val readyHint = if (mode == SamsungPushMode.AUTO_SHARE) {
                    "已连接 ${mode.displayName} · 相机每拍一张照片将自动传送到手机相册"
                } else {
                    "已连接 ${mode.displayName} · 请在相机屏幕上选择照片并点击发送"
                }
                _uiState.update {
                    it.copy(
                        phase = ConnectionPhase.CONNECTED,
                        connectedCamera = pushDevice,
                        connectedSinceMs = System.currentTimeMillis(),
                        mediaItems = emptyList(),
                        selectedIds = emptySet(),
                        browseLoadedCount = 0,
                        statusDetail = readyHint,
                        snackbarMessage = readyHint
                    )
                }
            }
            is PushConnectResult.Rejected -> {
                wifiManager.releaseHighPerformanceLocks()
                _uiState.update {
                    it.copy(phase = ConnectionPhase.ERROR, statusDetail = result.reason)
                }
            }
            is PushConnectResult.Busy -> {
                wifiManager.releaseHighPerformanceLocks()
                _uiState.update {
                    it.copy(phase = ConnectionPhase.ERROR, statusDetail = result.reason)
                }
            }
            is PushConnectResult.Failed -> {
                modeClient.scanOpenPorts(cameraIp)
                wifiManager.releaseHighPerformanceLocks()
                _uiState.update {
                    it.copy(phase = ConnectionPhase.ERROR, statusDetail = "连接 ${mode.displayName} 失败：${result.reason}")
                }
            }
        }
    }

    private suspend fun browseConnectedCamera(device: CameraDevice) {
        prewarmJob?.cancel()
        _uiState.update {
            it.copy(
                phase = ConnectionPhase.BROWSING,
                connectedCamera = device,
                statusDetail = "已找到 ${device.friendlyName}，正在高速读取媒体目录...",
                browseLoadedCount = 0
            )
        }

        try {
            // Load local saved history ONCE before streaming so every batch immediately flags downloaded photos
            val savedHistory = settingsStore.loadDownloadedKeys()
            val mediaStoreNames = withContext(Dispatchers.IO) {
                storageManager.scanExistingSavedFileNames(_uiState.value.settings.folderName)
            }
            fun markSaved(list: List<MediaItem>): List<MediaItem> = list.map { item ->
                val lowerName = item.safeFileName.lowercase()
                val lowerTitle = item.title.lowercase()
                val alreadySaved = lowerName in mediaStoreNames ||
                    lowerTitle in mediaStoreNames ||
                    "$lowerName|${item.sizeBytes}" in savedHistory ||
                    lowerName in savedHistory
                if (alreadySaved) item.copy(downloaded = true) else item
            }

            val rawItems = upnpClient.browseAllMedia(
                device = device,
                maxItems = _uiState.value.settings.maxBrowseItems,
                onProgress = { loaded ->
                    _uiState.update {
                        it.copy(
                            browseLoadedCount = loaded,
                            statusDetail = "正在读取相机文件列表 ($loaded 项)..."
                        )
                    }
                },
                onBatchAvailable = { batch ->
                    val reconciled = markSaved(batch)
                    _uiState.update {
                        it.copy(
                            phase = ConnectionPhase.CONNECTED,
                            connectedCamera = device,
                            connectedSinceMs = it.connectedSinceMs ?: System.currentTimeMillis(),
                            mediaItems = reconciled,
                            browseLoadedCount = reconciled.size,
                            statusDetail = "已连接 ${device.friendlyName} · 已载入 ${reconciled.size} 个文件..."
                        )
                    }
                }
            )

            val items = markSaved(rawItems)
            val alreadyCount = items.count { it.downloaded }
            AppLogger.i("Storage", "已自动匹配本地已下载文件：$alreadyCount / ${items.size} 项")

            _uiState.update {
                it.copy(
                    phase = ConnectionPhase.CONNECTED,
                    connectedCamera = device,
                    connectedSinceMs = it.connectedSinceMs ?: System.currentTimeMillis(),
                    mediaItems = items,
                    browseLoadedCount = items.size,
                    selectedIds = emptySet(),
                    statusDetail = "已连接 ${device.friendlyName} · 共 ${items.size} 个文件（已下载 $alreadyCount）",
                    snackbarMessage = if (alreadyCount > 0) {
                        "已加载 ${items.size} 个文件（其中 $alreadyCount 个已保存过）"
                    } else {
                        "已加载 ${items.size} 个文件"
                    }
                )
            }

            startByeByeWatcher(device)
            startThumbnailPrewarm(items)
        } catch (e: Exception) {
            AppLogger.e("UPnP", "读取相机目录失败", e)
            _uiState.update {
                it.copy(
                    phase = ConnectionPhase.ERROR,
                    statusDetail = "读取相机文件失败：${e.message ?: "网络异常"}"
                )
            }
        }
    }

    /**
     * Phase 1 (0ms Wi-Fi): Immediately loads previously cached thumbnails from persistent disk
     * cache into RAM so opening the gallery renders instantly with zero spinners.
     * Phase 2 (gentle background): Prefetches any uncached top-36 camera thumbnails while idle,
     * yielding immediately if the user starts downloading full-size photos.
     */
    private fun startThumbnailPrewarm(items: List<MediaItem>) {
        prewarmJob?.cancel()
        if (items.isEmpty()) return
        prewarmJob = viewModelScope.launch(Dispatchers.IO) {
            var diskHits = 0
            // 1. Fast disk -> RAM pre-warm (covers up to 120 items in ~40-80ms, zero camera traffic!)
            for (item in items.take(120)) {
                if (!isActive) return@launch
                if (storageManager.getMemoryCachedThumbnail(item.stableMediaKey) != null) continue
                val hit = if (item.downloaded) {
                    storageManager.loadLocalThumbnailForSavedItem(item)
                        ?: storageManager.getCachedThumbnail(item.stableMediaKey, item.resolution)
                } else {
                    storageManager.getCachedThumbnail(item.stableMediaKey, item.resolution)
                }
                if (hit != null) diskHits++
            }
            if (diskHits > 0) {
                AppLogger.i("Thumb", "已从本地持久化缓存秒速预热 $diskHits 张缩略图至内存")
            }

            // 2. Gently prefetch top 36 uncached thumbnails from camera in background
            val uncachedTop = items.take(36).filter {
                storageManager.getMemoryCachedThumbnail(it.stableMediaKey) == null &&
                    !it.thumbUrl.startsWith("content://") &&
                    !it.thumbUrl.startsWith("file://") &&
                    !it.thumbUrl.startsWith("demo://")
            }
            for (item in uncachedTop) {
                if (!isActive) return@launch
                if (isDownloadingActive.value) {
                    isDownloadingActive.first { !it }
                }
                loadThumbnail(item)
            }
        }
    }

    private fun startByeByeWatcher(device: CameraDevice) {
        byeByeJob?.cancel()
        if (device.isDemo) return
        byeByeJob = viewModelScope.launch {
            ssdpClient.listenForByeBye(
                wifiNetwork = wifiManager.activeWifiNetwork,
                cameraHost = device.host,
                localIpv4 = wifiManager.status.value.ipAddress
            ) {
                viewModelScope.launch {
                    disconnectCamera("相机端已主动断开连接 (ssdp:byebye)")
                }
            }
        }
    }

    fun disconnectCamera(reason: String = "已断开相机连接") {
        suppressAutoConnect = true
        connectionJob?.cancel()
        scanWifiJob?.cancel()
        prewarmJob?.cancel()
        byeByeJob?.cancel()
        cancelDownload()
        if (pushReceiver.isRunning()) {
            pushReceiver.stop(sendByeBye = true)
        }
        val modeIp = lastModeControlCameraIp
        val localIp = wifiManager.status.value.ipAddress
        lastModeControlCameraIp = null
        if (!modeIp.isNullOrBlank() && !localIp.isNullOrBlank()) {
            viewModelScope.launch(Dispatchers.IO) {
                modeClient.sendModeControl(
                    cameraIp = modeIp,
                    localIpv4 = localIp,
                    clientMacWithColons = stableClientMac,
                    nts = "byebye"
                )
                modeClient.stopCallbackServer()
            }
        } else {
            modeClient.stopCallbackServer()
        }
        wifiManager.releaseHighPerformanceLocks()
        wifiManager.unbindProcessFromWifi()
        wifiManager.releaseSpecifierNetwork()
        AppLogger.i("Core", reason)
        _uiState.update {
            it.copy(
                phase = ConnectionPhase.IDLE,
                connectedCamera = null,
                connectedSinceMs = null,
                mediaItems = emptyList(),
                selectedIds = emptySet(),
                browseLoadedCount = 0,
                statusDetail = reason
            )
        }
    }

    fun setFilter(filter: MediaFilter) {
        _uiState.update { it.copy(activeFilter = filter) }
    }

    fun toggleSelect(itemId: String) {
        _uiState.update { state ->
            val next = if (itemId in state.selectedIds) {
                state.selectedIds - itemId
            } else {
                state.selectedIds + itemId
            }
            state.copy(selectedIds = next)
        }
    }

    fun selectAllFiltered() {
        _uiState.update { state ->
            val visibleIds = state.filteredItems.filter { !it.downloaded }.map { it.id }.toSet()
            val fallbackIds = if (visibleIds.isEmpty()) state.filteredItems.map { it.id }.toSet() else visibleIds
            state.copy(selectedIds = state.selectedIds + fallbackIds)
        }
    }

    fun clearSelection() {
        _uiState.update { it.copy(selectedIds = emptySet()) }
    }

    suspend fun loadThumbnail(item: MediaItem): Bitmap? {
        if (item.thumbUrl.startsWith("content://") || item.thumbUrl.startsWith("file://")) {
            return withContext(Dispatchers.IO) {
                storageManager.loadLocalMediaThumbnail(item.thumbUrl, item.isVideo)
            }
        }
        val cacheKey = item.stableMediaKey

        // 1. Instant RAM cache hit (0ms)
        storageManager.getMemoryCachedThumbnail(cacheKey)?.let { return it }

        if (item.thumbUrl.startsWith("demo://")) {
            return withContext(Dispatchers.Default) {
                val bmp = DemoCameraData.renderDemoBitmap(item.demoSeed, 400, 400)
                storageManager.putCachedBitmap(cacheKey, bmp)
                bmp
            }
        }

        // 2. Fast local MediaStore / persistent disk cache hit on IO thread (zero camera Wi-Fi!)
        val localOrDisk = withContext(Dispatchers.IO) {
            if (item.downloaded) {
                storageManager.loadLocalThumbnailForSavedItem(item)
                    ?: storageManager.getCachedThumbnail(cacheKey, item.resolution)
            } else {
                storageManager.getCachedThumbnail(cacheKey, item.resolution)
            }
        }
        if (localOrDisk != null) return localOrDisk

        // Yield 100% of camera Wi-Fi & SD card bandwidth to full-size file downloads while active!
        if (isDownloadingActive.value) {
            isDownloadingActive.first { !it }
        }

        return thumbSemaphore.withPermit {
            if (isDownloadingActive.value) {
                isDownloadingActive.first { !it }
            }
            storageManager.getMemoryCachedThumbnail(cacheKey)?.let { return@withPermit it }
            withContext(Dispatchers.IO) {
                storageManager.getCachedThumbnail(cacheKey, item.resolution)?.let { return@withContext it }
                try {
                    val cam = _uiState.value.connectedCamera
                    val forceRaw = _uiState.value.settings.forceHttp10Fallback ||
                        (cam?.isLegacyCompatDevice == true)
                    val bytes = httpClient.getBytes(
                        urlStr = item.thumbUrl,
                        timeoutMs = 10_000,
                        forceRawHttp10 = forceRaw
                    )
                    val bmp = storageManager.putCachedThumbnail(cacheKey, bytes, item.resolution)
                    _uiState.update {
                        it.copy(thumbnailCacheBytes = storageManager.getThumbnailCacheSizeBytes())
                    }
                    bmp
                } catch (e: Exception) {
                    AppLogger.w("Thumb", "缩略图加载失败 ${item.title}: ${e.message}")
                    null
                }
            }
        }
    }

    /**
     * Progressive preview loader:
     * 1. If the photo is already downloaded locally on the phone, decodes the LOCAL full-resolution
     *    saved image directly from MediaStore (instant flash speed, zero camera Wi-Fi traffic!).
     * 2. Otherwise returns cached `JPEG_MED` or fetches compact `JPEG_MED` (~300-500KB, ~2s)
     *    instead of stalling 30s on the 5MB camera original.
     *
     * Returns Pair(bitmap, isLocalOriginal).
     */
    suspend fun loadFastHdPreview(item: MediaItem): Pair<Bitmap?, Boolean> {
        // Priority 1: Local saved original from phone storage!
        if (item.downloaded && !item.isVideo) {
            val localOriginal = withContext(Dispatchers.IO) {
                storageManager.loadLocalSavedPhoto(item, _uiState.value.settings.folderName)
            }
            if (localOriginal != null) {
                return localOriginal to true
            }
        }

        if (item.originalUrl.startsWith("demo://")) {
            val demoBmp = withContext(Dispatchers.Default) {
                DemoCameraData.renderDemoBitmap(item.demoSeed, 1280, 960)
            }
            return demoBmp to item.downloaded
        }
        if (item.isVideo) return loadThumbnail(item) to false

        val cacheKey = item.stableMediaKey
        val previewUrl = item.mediumUrl.ifBlank { item.thumbUrl }
        withContext(Dispatchers.IO) {
            storageManager.getCachedPreview(cacheKey, item.resolution)
        }?.let { return it to false }

        if (item.mediumUrl.isBlank()) {
            return loadThumbnail(item) to false
        }

        return withContext(Dispatchers.IO) {
            try {
                val cam = _uiState.value.connectedCamera
                val forceRaw = _uiState.value.settings.forceHttp10Fallback ||
                    (cam?.isLegacyCompatDevice == true)
                val bytes = httpClient.getBytes(
                    urlStr = previewUrl,
                    timeoutMs = 15_000,
                    forceRawHttp10 = forceRaw
                )
                val bmp = storageManager.putCachedPreview(cacheKey, bytes, item.resolution)
                _uiState.update {
                    it.copy(thumbnailCacheBytes = storageManager.getThumbnailCacheSizeBytes())
                }
                (bmp ?: loadThumbnail(item)) to false
            } catch (e: Exception) {
                AppLogger.w("Preview", "中等图预览失败，保持缩略图: ${e.message}")
                loadThumbnail(item) to false
            }
        }
    }

    /**
     * Non-blocking RAM-only lookup for Frame-1 zero-spinner rendering in MediaGridTile & preview sheet.
     */
    fun getInstantCachedThumbnail(item: MediaItem): Bitmap? {
        if (item.thumbUrl.startsWith("content://") || item.thumbUrl.startsWith("file://")) {
            return storageManager.getMemoryCachedThumbnail("localthumb:${item.thumbUrl}")
        }
        val cacheKey = item.stableMediaKey
        return storageManager.getMemoryCachedPreview(cacheKey)
            ?: storageManager.getMemoryCachedThumbnail(cacheKey)
    }

    fun clearDownloadedHistory() {
        settingsStore.clearDownloadedHistory()
        _uiState.update { state ->
            state.copy(
                mediaItems = state.mediaItems.map { it.copy(downloaded = false) },
                snackbarMessage = "已清空本地已下载标记（不会删除相册照片）"
            )
        }
    }

    fun downloadSelectedItems() {
        val items = _uiState.value.selectedItems
        if (items.isEmpty()) return
        downloadItems(items)
    }

    fun downloadSingleItem(item: MediaItem) {
        downloadItems(listOf(item))
    }

    /**
     * Multi-stream pipelined downloader:
     * - Pauses background thumbnail requests so 100% of camera bandwidth goes to full-size files.
     * - Acquires Wi-Fi low-latency lock + CPU wake lock.
     * - Runs up to [AppSettings.downloadConcurrency] parallel HTTP Keep-Alive workers with
     *   64KB/128KB buffered I/O and automatic retry if camera firmware drops a concurrent socket.
     */
    private fun downloadItems(items: List<MediaItem>) {
        if (_uiState.value.downloadProgress.isRunning) return
        cancelDownloadFlag.set(false)
        isDownloadingActive.value = true

        val settings = _uiState.value.settings
        val folderName = settings.folderName
        val quality = settings.downloadQuality
        val workerCount = settings.downloadConcurrency.coerceIn(1, 4).coerceAtMost(items.size)
        val totalBytesExpected = items.sumOf { it.downloadSizeFor(quality).coerceAtLeast(0L) }

        wifiManager.acquireHighPerformanceLocks(
            enableWifiLock = settings.highPerfWifiLock,
            enableCpuWakeLock = true
        )

        AppLogger.i("Download", "开始传输 ${items.size} 个文件 (${quality.label}, ${workerCount}路, 32KB小窗裸Socket)")

        downloadJob = viewModelScope.launch(Dispatchers.IO) {
            val totalDownloadedAtomic = AtomicLong(0L)
            val windowBytesAtomic = AtomicLong(0L)
            val completedAtomic = AtomicInteger(0)
            val failedAtomic = AtomicInteger(0)
            val startedCountAtomic = AtomicInteger(0)
            val activeFileName = AtomicReference(items.first().safeFileName)
            val activeFileBytes = AtomicLong(0L)
            val activeFileTotal = AtomicLong(items.first().downloadSizeFor(quality))
            val peakSpeedAtomic = AtomicLong(0L)
            val startTimeMs = System.currentTimeMillis()

            _uiState.update {
                it.copy(
                    downloadProgress = DownloadProgress(
                        isRunning = true,
                        currentFileName = items.first().safeFileName,
                        currentIndex = 1,
                        totalCount = items.size,
                        currentFileTotalBytes = items.first().downloadSizeFor(quality),
                        totalBytes = totalBytesExpected,
                        activeWorkers = workerCount
                    )
                )
            }

            try {
                coroutineScope {
                    // Dedicated telemetry ticker: smooth 250ms speed & progress sampling without locking workers
                    val tickerJob = launch {
                        var lastTickMs = System.currentTimeMillis()
                        var smoothedSpeed = 0L
                        while (isActive && !cancelDownloadFlag.get()) {
                            delay(250L)
                            val now = System.currentTimeMillis()
                            val elapsedMs = (now - lastTickMs).coerceAtLeast(1L)
                            lastTickMs = now
                            val delta = windowBytesAtomic.getAndSet(0L)
                            val instantSpeed = (delta * 1000L) / elapsedMs
                            smoothedSpeed = if (smoothedSpeed == 0L) {
                                instantSpeed
                            } else {
                                (smoothedSpeed * 6 + instantSpeed * 4) / 10
                            }
                            if (smoothedSpeed > peakSpeedAtomic.get()) {
                                peakSpeedAtomic.set(smoothedSpeed)
                            }
                            _uiState.update { st ->
                                st.copy(
                                    sessionPeakSpeedBytesPerSec = maxOf(
                                        st.sessionPeakSpeedBytesPerSec,
                                        peakSpeedAtomic.get()
                                    ),
                                    downloadProgress = st.downloadProgress.copy(
                                        currentFileName = activeFileName.get(),
                                        currentIndex = (completedAtomic.get() + 1).coerceAtMost(items.size),
                                        currentFileBytes = activeFileBytes.get(),
                                        currentFileTotalBytes = activeFileTotal.get(),
                                        totalDownloadedBytes = totalDownloadedAtomic.get(),
                                        speedBytesPerSec = smoothedSpeed,
                                        peakSpeedBytesPerSec = peakSpeedAtomic.get(),
                                        completedCount = completedAtomic.get(),
                                        failedCount = failedAtomic.get()
                                    )
                                )
                            }
                        }
                    }

                    val channel = Channel<MediaItem>(Channel.UNLIMITED)
                    items.forEach { channel.trySend(it) }
                    channel.close()

                    val workers = List(workerCount) { workerId ->
                        launch(Dispatchers.IO) {
                            for (item in channel) {
                                if (cancelDownloadFlag.get() || !isActive) break
                                startedCountAtomic.incrementAndGet()
                                if (workerId == 0 || workerCount == 1) {
                                    activeFileName.set(item.safeFileName)
                                    activeFileBytes.set(0L)
                                    activeFileTotal.set(item.downloadSizeFor(quality))
                                }

                                val ok = downloadSingleItemWithRetry(
                                    item = item,
                                    quality = quality,
                                    folderName = folderName,
                                    allowRetry = workerCount > 1,
                                    onBytes = { delta, fileRead, fileTotal ->
                                        totalDownloadedAtomic.addAndGet(delta.toLong())
                                        windowBytesAtomic.addAndGet(delta.toLong())
                                        if (workerId == 0 || workerCount == 1) {
                                            activeFileBytes.set(fileRead)
                                            if (fileTotal > 0) activeFileTotal.set(fileTotal)
                                        }
                                    }
                                )

                                if (ok) {
                                    completedAtomic.incrementAndGet()
                                    settingsStore.markDownloaded(item.safeFileName, item.sizeBytes)
                                    _uiState.update { state ->
                                        state.copy(
                                            mediaItems = state.mediaItems.map {
                                                if (it.id == item.id) it.copy(downloaded = true) else it
                                            },
                                            selectedIds = state.selectedIds - item.id,
                                            sessionDownloadedCount = state.sessionDownloadedCount + 1,
                                            sessionDownloadedBytes = state.sessionDownloadedBytes +
                                                item.downloadSizeFor(quality).coerceAtLeast(0L)
                                        )
                                    }
                                } else if (!cancelDownloadFlag.get()) {
                                    failedAtomic.incrementAndGet()
                                }
                            }
                        }
                    }

                    workers.forEach { it.join() }
                    tickerJob.cancel()
                }
            } finally {
                isDownloadingActive.value = false
                // Release CPU wake lock; keep Wi-Fi lock if camera is still connected
                if (_uiState.value.phase != ConnectionPhase.CONNECTED) {
                    wifiManager.releaseHighPerformanceLocks()
                } else {
                    wifiManager.acquireHighPerformanceLocks(
                        enableWifiLock = settings.highPerfWifiLock,
                        enableCpuWakeLock = false
                    )
                }

                val completed = completedAtomic.get()
                val failed = failedAtomic.get()
                val totalElapsedSec = ((System.currentTimeMillis() - startTimeMs) / 1000.0).coerceAtLeast(0.1)
                val avgSpeed = (totalDownloadedAtomic.get() / totalElapsedSec).toLong()
                val summary = when {
                    cancelDownloadFlag.get() -> "已取消下载（已完成 $completed/${items.size}）"
                    failed > 0 -> "保存完成：成功 $completed 个，失败 $failed 个 · 均速 ${formatSpeed(avgSpeed)}"
                    else -> "全部 $completed 个文件已保存至相册 ($folderName) · 均速 ${formatSpeed(avgSpeed)}"
                }
                AppLogger.i("Download", summary)

                _uiState.update { state ->
                    state.copy(
                        availableStorageBytes = storageManager.getAvailableStorageBytes(),
                        sessionPeakSpeedBytesPerSec = maxOf(
                            state.sessionPeakSpeedBytesPerSec,
                            peakSpeedAtomic.get()
                        ),
                        downloadProgress = DownloadProgress(
                            isRunning = false,
                            completedCount = completed,
                            failedCount = failed,
                            peakSpeedBytesPerSec = peakSpeedAtomic.get(),
                            lastFinishedMessage = summary
                        ),
                        snackbarMessage = summary
                    )
                }
                refreshLocalLibrary()
            }
        }
    }

    private suspend fun downloadSingleItemWithRetry(
        item: MediaItem,
        quality: DownloadQuality,
        folderName: String,
        allowRetry: Boolean,
        onBytes: (delta: Int, fileRead: Long, fileTotal: Long) -> Unit
    ): Boolean {
        val targetUrl = item.downloadUrlFor(quality)
        val targetSize = item.downloadSizeFor(quality)
        val maxTries = if (allowRetry) 2 else 1
        repeat(maxTries) { attempt ->
            if (cancelDownloadFlag.get()) return false
            try {
                if (targetUrl.startsWith("demo://")) {
                    val isFast = quality == DownloadQuality.FAST_MEDIUM
                    val bmp = DemoCameraData.renderDemoBitmap(
                        item.demoSeed,
                        if (isFast) 1080 else 1600,
                        if (isFast) 810 else 1200
                    )
                    val jpegBytes = ByteArrayOutputStream().use { baos ->
                        bmp.compress(Bitmap.CompressFormat.JPEG, if (isFast) 82 else 92, baos)
                        baos.toByteArray()
                    }
                    val demoPhotoItem = item.copy(
                        title = if (item.isVideo) item.title.replace(".MP4", ".JPG") else item.title,
                        isVideo = false
                    )
                    storageManager.saveMediaToGallery(demoPhotoItem, folderName) { out ->
                        val chunkSize = (jpegBytes.size / 8).coerceAtLeast(1)
                        var offset = 0
                        while (offset < jpegBytes.size) {
                            if (cancelDownloadFlag.get()) throw InterruptedException("Cancelled")
                            val len = minOf(chunkSize, jpegBytes.size - offset)
                            out.write(jpegBytes, offset, len)
                            offset += len
                            onBytes(len, offset.toLong(), jpegBytes.size.toLong())
                            Thread.sleep(25L)
                        }
                    }
                } else {
                    storageManager.saveMediaToGallery(item, folderName) { out ->
                        httpClient.downloadToStream(
                            urlStr = targetUrl,
                            expectedSize = targetSize,
                            outputStream = out,
                            isCancelled = { cancelDownloadFlag.get() }
                        ) { delta, fileRead ->
                            onBytes(delta, fileRead, targetSize)
                        }
                    }
                }
                return true
            } catch (_: InterruptedException) {
                AppLogger.w("Download", "用户取消下载：${item.safeFileName}")
                return false
            } catch (e: Exception) {
                if (attempt + 1 < maxTries && !cancelDownloadFlag.get()) {
                    AppLogger.w("Download", "并发通道遇到相机限流 (${item.safeFileName})，自动退避重试: ${e.message}")
                    delay(180L)
                } else {
                    AppLogger.e("Download", "保存失败 ${item.safeFileName}", e)
                    return false
                }
            }
        }
        return false
    }

    fun cancelDownload() {
        cancelDownloadFlag.set(true)
        downloadJob?.cancel()
    }

    fun clearThumbnailCache() {
        storageManager.clearThumbnailCache()
        _uiState.update {
            it.copy(
                thumbnailCacheBytes = 0L,
                snackbarMessage = "已清理缩略图缓存"
            )
        }
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        _uiState.update { state ->
            val updated = transform(state.settings)
            settingsStore.save(updated)
            if (state.phase == ConnectionPhase.CONNECTED) {
                if (updated.highPerfWifiLock) {
                    wifiManager.acquireHighPerformanceLocks(enableWifiLock = true, enableCpuWakeLock = false)
                } else {
                    wifiManager.releaseHighPerformanceLocks()
                }
            }
            state.copy(settings = updated)
        }
    }

    fun setDownloadQuality(quality: DownloadQuality) {
        updateSettings { it.copy(downloadQuality = quality) }
    }

    fun consumeSnackbar() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }

    override fun onCleared() {
        super.onCleared()
        connectionJob?.cancel()
        scanWifiJob?.cancel()
        prewarmJob?.cancel()
        byeByeJob?.cancel()
        downloadJob?.cancel()
        modeClient.stopCallbackServer()
        pushReceiver.stop(sendByeBye = false)
        wifiManager.stopMonitoring()
    }
}
