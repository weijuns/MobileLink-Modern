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
import com.samsungimaging.mobilelink.model.SamsungCameraCatalog
import com.samsungimaging.mobilelink.model.WifiStatus
import com.samsungimaging.mobilelink.model.formatSpeed
import com.samsungimaging.mobilelink.network.AppLogger
import com.samsungimaging.mobilelink.network.CameraHttpClient
import com.samsungimaging.mobilelink.network.DemoCameraData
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
    private val stableClientMac: String = settingsStore.getOrCreateClientMac()
    @Volatile
    private var lastModeControlCameraIp: String? = null

    private var connectionJob: Job? = null
    private var byeByeJob: Job? = null
    private var downloadJob: Job? = null
    private val cancelDownloadFlag = AtomicBoolean(false)
    private val isDownloadingActive = MutableStateFlow(false)
    private val thumbSemaphore = Semaphore(4)

    init {
        AppLogger.i("Core", "MobileLink 2.0 初始化完成 (UA=${_uiState.value.settings.fullUserAgent})")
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
                thumbnailCacheBytes = storageManager.getThumbnailCacheSizeBytes()
            )
        }
    }

    fun startDiscoveryAndConnect() {
        if (_uiState.value.phase == ConnectionPhase.DISCOVERING ||
            _uiState.value.phase == ConnectionPhase.BROWSING
        ) {
            return
        }

        connectionJob?.cancel()
        byeByeJob?.cancel()

        connectionJob = viewModelScope.launch {
            wifiManager.refreshPassiveState()
            val wifi = wifiManager.status.value
            if (!wifi.isWifiConnected) {
                _uiState.update {
                    it.copy(
                        phase = ConnectionPhase.ERROR,
                        statusDetail = "当前未连接任何 Wi-Fi，请先连接三星相机热点，或使用「热点直连」面板"
                    )
                }
                AppLogger.w("Core", "启动搜索失败：未连接 Wi-Fi")
                return@launch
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

            // Step 1: Samsung SMART CAMERA App (2013+ / NX1000 updated firmware) port 7788 handshake
            var modeDefaultUrl: String? = null
            var preferNewMlPrefix = false
            val callbackUrlSignal = java.util.concurrent.atomic.AtomicReference<String?>(null)

            if (!gatewayIp.isNullOrBlank() && !localIp.isNullOrBlank()) {
                _uiState.update {
                    it.copy(
                        statusDetail = "正在握手相机（若相机屏幕弹出连接确认，请点击「允许」）..."
                    )
                }
                val cbPort = modeClient.startCallbackServer(localIp, gatewayIp) { mode, url ->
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
                    callbackPort = cbPort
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
                        modeDefaultUrl = modeReply.defaultUrl ?: callbackUrlSignal.get()
                        preferNewMlPrefix = !modeReply.mVersion.isNullOrBlank() ||
                            currentWifi.ssid?.contains("AP_SSC_", ignoreCase = true) == true
                        AppLogger.i(
                            "Core",
                            "识别为新版 Samsung SMART CAMERA App 固件 (Mode=${modeReply.operationMode}, MVERSION=${modeReply.mVersion ?: "-"})"
                        )
                        // Give the camera's MobileLink UPnP daemon a brief moment to spin up after /mode/control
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

            // Build prioritized pairing User-Agent list supporting BOTH classic MobileLink and SMART CAMERA App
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

            // Step 2: If /mode/control already gave us the exact Default-Url, connect directly!
            val advertisedUrl = modeDefaultUrl ?: callbackUrlSignal.get()
            if (!advertisedUrl.isNullOrBlank()) {
                _uiState.update {
                    it.copy(statusDetail = "正在读取相机服务信息 ($advertisedUrl)...")
                }
                foundDevice = upnpClient.inspectDevice(
                    locationUrl = advertisedUrl,
                    currentSsid = currentWifi.ssid,
                    pairingUserAgents = pairingUserAgents
                )
            }

            // Step 3: Parallel SSDP + Direct Gateway UPnP probe (covers both old & new firmware)
            if (foundDevice == null) {
                _uiState.update {
                    it.copy(statusDetail = "正在局域网搜索三星相机 (SSDP + 网关探测)...")
                }
                try {
                    coroutineScope {
                        val ssdpJob = launch {
                            ssdpClient.discoverCameras(
                                wifiNetwork = activeNet,
                                localIpv4 = currentWifi.ipAddress,
                                gatewayIpv4 = gatewayIp,
                                userAgent = pairingUserAgents.firstOrNull(),
                                timeoutMs = 18_000L
                            ) { ssdp ->
                                val candidate = upnpClient.inspectDevice(
                                    locationUrl = ssdp.location,
                                    currentSsid = currentWifi.ssid,
                                    pairingUserAgents = pairingUserAgents
                                )
                                if (candidate != null) {
                                    foundDevice = candidate
                                    true
                                } else {
                                    false
                                }
                            }
                        }

                        // Parallel direct-gateway probe (runs after 1.5s; includes /smp_6_ used by Smart Camera App!)
                        val directProbeJob = if (!gatewayIp.isNullOrBlank()) {
                            launch(Dispatchers.IO) {
                                delay(1500L)
                                if (foundDevice != null) return@launch

                                // Check if callback server received a Default-Url in the meantime
                                val cbUrl = callbackUrlSignal.get()
                                val candidateUrls = buildList {
                                    if (!cbUrl.isNullOrBlank()) add(cbUrl)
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
                                            pairingUserAgents = pairingUserAgents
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
                wifiManager.releaseHighPerformanceLocks()
                _uiState.update {
                    it.copy(
                        phase = ConnectionPhase.ERROR,
                        statusDetail = "未发现相机服务。请确认相机处于 MobileLink 等待连接界面，且手机已连上相机热点。"
                    )
                }
                return@launch
            }

            browseConnectedCamera(device)
        }
    }

    fun connectCameraHotspotDirectly(ssidInput: String, passphrase: String?, isPrefix: Boolean) {
        connectionJob?.cancel()
        _uiState.update {
            it.copy(
                phase = ConnectionPhase.CONNECTING_WIFI,
                statusDetail = "正在通过系统面板连接相机热点「$ssidInput」..."
            )
        }
        wifiManager.requestCameraHotspot(
            ssidInput = ssidInput,
            passphrase = passphrase,
            isPrefixPattern = isPrefix,
            onConnected = {
                viewModelScope.launch {
                    delay(650L) // Allow camera DHCP + UPnP daemon to settle
                    startDiscoveryAndConnect()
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
        if (device == null) {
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

    private suspend fun browseConnectedCamera(device: CameraDevice) {
        _uiState.update {
            it.copy(
                phase = ConnectionPhase.BROWSING,
                connectedCamera = device,
                statusDetail = "已找到 ${device.friendlyName}，正在高速读取媒体目录...",
                browseLoadedCount = 0
            )
        }

        try {
            val rawItems = upnpClient.browseAllMedia(
                device = device,
                maxItems = _uiState.value.settings.maxBrowseItems
            ) { loaded ->
                _uiState.update {
                    it.copy(
                        browseLoadedCount = loaded,
                        statusDetail = "正在读取相机文件列表 ($loaded 项)..."
                    )
                }
            }

            // Reconcile against both persisted download history and existing MediaStore files
            val savedHistory = settingsStore.loadDownloadedKeys()
            val mediaStoreNames = withContext(Dispatchers.IO) {
                storageManager.scanExistingSavedFileNames(_uiState.value.settings.folderName)
            }
            val items = rawItems.map { item ->
                val lowerName = item.safeFileName.lowercase()
                val lowerTitle = item.title.lowercase()
                val alreadySaved = lowerName in mediaStoreNames ||
                    lowerTitle in mediaStoreNames ||
                    "$lowerName|${item.sizeBytes}" in savedHistory ||
                    lowerName in savedHistory
                if (alreadySaved) item.copy(downloaded = true) else item
            }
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
        connectionJob?.cancel()
        byeByeJob?.cancel()
        cancelDownload()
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
        // Fast path: already cached in memory or local disk (zero network contention)
        storageManager.getCachedThumbnail(item.thumbUrl)?.let { return it }

        if (item.thumbUrl.startsWith("demo://")) {
            return withContext(Dispatchers.Default) {
                val bmp = DemoCameraData.renderDemoBitmap(item.demoSeed, 400, 400)
                storageManager.putCachedBitmap(item.thumbUrl, bmp)
                bmp
            }
        }

        // Yield 100% of camera Wi-Fi & SD card bandwidth to full-size file downloads while active!
        if (isDownloadingActive.value) {
            isDownloadingActive.first { !it }
        }

        return thumbSemaphore.withPermit {
            if (isDownloadingActive.value) {
                isDownloadingActive.first { !it }
            }
            storageManager.getCachedThumbnail(item.thumbUrl)?.let { return@withPermit it }
            withContext(Dispatchers.IO) {
                try {
                    val cam = _uiState.value.connectedCamera
                    val forceRaw = _uiState.value.settings.forceHttp10Fallback ||
                        (cam?.isLegacyCompatDevice == true)
                    val bytes = httpClient.getBytes(
                        urlStr = item.thumbUrl,
                        timeoutMs = 10_000,
                        forceRawHttp10 = forceRaw
                    )
                    val bmp = storageManager.putCachedThumbnail(item.thumbUrl, bytes)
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

        val previewUrl = item.mediumUrl.ifBlank { item.thumbUrl }
        storageManager.getCachedPreview(previewUrl)?.let { return it to false }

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
                val bmp = storageManager.putCachedPreview(previewUrl, bytes)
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

    fun getInstantCachedThumbnail(item: MediaItem): Bitmap? {
        if (item.thumbUrl.startsWith("content://") || item.thumbUrl.startsWith("file://")) {
            return storageManager.loadLocalMediaThumbnail(item.thumbUrl, item.isVideo)
        }
        return storageManager.getCachedPreview(item.mediumUrl.ifBlank { item.thumbUrl })
            ?: storageManager.getCachedThumbnail(item.thumbUrl)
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
        byeByeJob?.cancel()
        downloadJob?.cancel()
        modeClient.stopCallbackServer()
        wifiManager.stopMonitoring()
    }
}
