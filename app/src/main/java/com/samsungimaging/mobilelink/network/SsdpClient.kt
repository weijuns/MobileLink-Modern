package com.samsungimaging.mobilelink.network

import android.content.Context
import android.net.Network
import android.net.wifi.WifiManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean

data class SsdpDiscoveryResult(
    val location: String,
    val usn: String,
    val st: String,
    val server: String,
    val sourceIp: String
)

/**
 * Rock-solid Android 8-17 SSDP discoverer.
 * Key fixes for modern Android (dual 5G + Wi-Fi + VPN/FlClash + ColorOS/MIUI):
 * 1. Uses MulticastSocket with explicit `wifiNetwork.bindSocket()` + `networkInterface = wlan0` + TTL=4
 *    so M-SEARCH packets ALWAYS leave over wlan0 instead of cellular or tun0 VPN.
 * 2. Sends BOTH multicast (239.255.255.250:1900) AND direct unicast M-SEARCH to the camera
 *    gateway IP (e.g. 192.168.16.1:1900) with both `ssdp:all` and `upnp:rootdevice`.
 * 3. Simultaneously listens on 239.255.255.250:1900 for camera `ssdp:alive` broadcasts.
 */
class SsdpClient(context: Context) {
    private val wifiManager =
        context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager

    companion object {
        private const val SSDP_ADDRESS = "239.255.255.250"
        private const val SSDP_PORT = 1900
        private const val RECV_BUFFER_SIZE = 4096
    }

    suspend fun discoverCameras(
        wifiNetwork: Network?,
        localIpv4: String?,
        gatewayIpv4: String?,
        userAgent: String? = null,
        ssdpPorts: List<Int> = listOf(1900, 1901),
        timeoutMs: Long = 20_000L,
        onFound: suspend (SsdpDiscoveryResult) -> Boolean
    ) = withContext(Dispatchers.IO) {
        val lock = wifiManager.createMulticastLock("MobileLink_SSDP").apply {
            setReferenceCounted(false)
            try {
                acquire()
            } catch (e: Exception) {
                AppLogger.w("SSDP", "申请 MulticastLock 失败: ${e.message}")
            }
        }

        val targetPorts = ssdpPorts.distinct().ifEmpty { listOf(SSDP_PORT) }
        val seenLocations = HashSet<String>()
        val foundTarget = AtomicBoolean(false)
        val deadline = System.currentTimeMillis() + timeoutMs
        val groupAddress = InetAddress.getByName(SSDP_ADDRESS)
        val gatewayAddress = gatewayIpv4?.let {
            runCatching { InetAddress.getByName(it) }.getOrNull()
        }
        val localAddr = resolveLocalIpv4Address(localIpv4)
        val networkInterface = localAddr?.let { NetworkInterface.getByInetAddress(it) }

        AppLogger.i(
            "SSDP",
            "开始 SSDP 搜索 (接口=${networkInterface?.name ?: "default"}, 本机=${localAddr?.hostAddress ?: "?"}, 相机网关=${gatewayIpv4 ?: "?"}, 端口=${targetPorts.joinToString(",")})"
        )

        var searchSocket: MulticastSocket? = null
        val multicastSockets = mutableListOf<Pair<Int, MulticastSocket>>()

        try {
            searchSocket = MulticastSocket(null).apply {
                reuseAddress = true
                bind(InetSocketAddress(0))
                wifiNetwork?.let { net ->
                    try {
                        net.bindSocket(this)
                    } catch (e: Exception) {
                        AppLogger.w("SSDP", "searchSocket bindSocket 警告: ${e.message}")
                    }
                }
                if (networkInterface != null) {
                    try {
                        this.networkInterface = networkInterface
                    } catch (e: Exception) {
                        AppLogger.w("SSDP", "设置 IP_MULTICAST_IF 失败: ${e.message}")
                    }
                }
                try {
                    timeToLive = 4
                } catch (_: Exception) {
                }
                soTimeout = 1000
            }

            // Listen on 239.255.255.250:<port> (1900 & 1901) for proactive ssdp:alive announcements
            for (port in targetPorts) {
                try {
                    val mSock = MulticastSocket(null).apply {
                        reuseAddress = true
                        bind(InetSocketAddress(port))
                        wifiNetwork?.let { net ->
                            try {
                                net.bindSocket(this)
                            } catch (_: Exception) {
                            }
                        }
                        if (networkInterface != null) {
                            joinGroup(InetSocketAddress(groupAddress, port), networkInterface)
                        } else {
                            @Suppress("DEPRECATION")
                            joinGroup(groupAddress)
                        }
                        soTimeout = 1000
                    }
                    multicastSockets.add(port to mSock)
                } catch (e: Exception) {
                    AppLogger.w("SSDP", "组播监听 $port 绑定跳过 (仅使用单播响应): ${e.message}")
                }
            }

            val mSearchPacketsByPort = targetPorts.associateWith { port ->
                buildMSearch("ssdp:all", port, userAgent) to buildMSearch("upnp:rootdevice", port, userAgent)
            }

            // Sender coroutine: bursts multicast + unicast gateway M-SEARCH across 1900 & 1901 every 1.2s
            val senderJob = launch {
                var round = 0
                while (isActive && !foundTarget.get() && System.currentTimeMillis() < deadline) {
                    round++
                    try {
                        for ((port, pair) in mSearchPacketsByPort) {
                            val (mSearchAll, mSearchRoot) = pair
                            // 1. Standard SSDP multicast (ssdp:all + upnp:rootdevice)
                            searchSocket.send(DatagramPacket(mSearchAll, mSearchAll.size, groupAddress, port))
                            searchSocket.send(DatagramPacket(mSearchRoot, mSearchRoot.size, groupAddress, port))

                            // 2. Direct unicast M-SEARCH to camera gateway (bypasses multicast drops!)
                            if (gatewayAddress != null) {
                                searchSocket.send(DatagramPacket(mSearchAll, mSearchAll.size, gatewayAddress, port))
                                searchSocket.send(DatagramPacket(mSearchRoot, mSearchRoot.size, gatewayAddress, port))
                            }
                        }

                        if (round == 1 || round % 3 == 0) {
                            AppLogger.i("SSDP", "已发送第 $round 轮 M-SEARCH (端口=${targetPorts.joinToString(",")}, 组播 + 单播 ${gatewayIpv4 ?: "无"})")
                        }
                    } catch (e: Exception) {
                        AppLogger.w("SSDP", "发送 M-SEARCH 异常: ${e.message}")
                    }
                    delay(1200L)
                }
            }

            // Multicast NOTIFY listener coroutines (for both 1900 and 1901)
            val notifyJobs = multicastSockets.map { (port, mSock) ->
                launch {
                    val buf = ByteArray(RECV_BUFFER_SIZE)
                    while (isActive && !foundTarget.get() && System.currentTimeMillis() < deadline) {
                        try {
                            val dp = DatagramPacket(buf, buf.size)
                            mSock.receive(dp)
                            val parsed = parseSsdpPacket(dp)
                            if (parsed != null && synchronized(seenLocations) { seenLocations.add(parsed.location) }) {
                                AppLogger.i("SSDP", "收到组播通告 (:$port): ${parsed.location} (ST=${parsed.st})")
                                if (onFound(parsed)) {
                                    foundTarget.set(true)
                                }
                            }
                        } catch (_: SocketTimeoutException) {
                        } catch (_: Exception) {
                            break
                        }
                    }
                }
            }

            // Unicast M-SEARCH response receive loop
            val recvBuf = ByteArray(RECV_BUFFER_SIZE)
            while (currentCoroutineContext().isActive && !foundTarget.get() && System.currentTimeMillis() < deadline) {
                try {
                    val dp = DatagramPacket(recvBuf, recvBuf.size)
                    searchSocket.receive(dp)
                    val parsed = parseSsdpPacket(dp)
                    if (parsed != null && synchronized(seenLocations) { seenLocations.add(parsed.location) }) {
                        AppLogger.i("SSDP", "收到相机响应: ${parsed.location} (Server=${parsed.server})")
                        if (onFound(parsed)) {
                            foundTarget.set(true)
                        }
                    }
                } catch (_: SocketTimeoutException) {
                } catch (e: Exception) {
                    if (currentCoroutineContext().isActive && !foundTarget.get()) {
                        AppLogger.w("SSDP", "接收 SSDP 异常: ${e.message}")
                    }
                    break
                }
            }

            senderJob.cancel()
            notifyJobs.forEach { it.cancel() }
        } finally {
            try {
                searchSocket?.close()
            } catch (_: Exception) {
            }
            for ((port, mSock) in multicastSockets) {
                try {
                    if (networkInterface != null) {
                        mSock.leaveGroup(InetSocketAddress(groupAddress, port), networkInterface)
                    } else {
                        @Suppress("DEPRECATION")
                        mSock.leaveGroup(groupAddress)
                    }
                    mSock.close()
                } catch (_: Exception) {
                }
            }
            try {
                if (lock.isHeld) lock.release()
            } catch (_: Exception) {
            }
        }
    }

    suspend fun listenForByeBye(
        wifiNetwork: Network?,
        cameraHost: String,
        localIpv4: String?,
        onByeBye: () -> Unit
    ) = withContext(Dispatchers.IO) {
        val lock = wifiManager.createMulticastLock("MobileLink_ByeBye").apply {
            setReferenceCounted(false)
            try {
                acquire()
            } catch (_: Exception) {
            }
        }
        val groupAddress = InetAddress.getByName(SSDP_ADDRESS)
        val localAddr = resolveLocalIpv4Address(localIpv4)
        val networkInterface = localAddr?.let { NetworkInterface.getByInetAddress(it) }
        var mSock: MulticastSocket? = null
        try {
            mSock = MulticastSocket(null).apply {
                reuseAddress = true
                bind(InetSocketAddress(SSDP_PORT))
                wifiNetwork?.let { net ->
                    try {
                        net.bindSocket(this)
                    } catch (_: Exception) {
                    }
                }
                if (networkInterface != null) {
                    joinGroup(InetSocketAddress(groupAddress, SSDP_PORT), networkInterface)
                } else {
                    @Suppress("DEPRECATION")
                    joinGroup(groupAddress)
                }
                soTimeout = 2000
            }
            val buf = ByteArray(RECV_BUFFER_SIZE)
            while (currentCoroutineContext().isActive) {
                try {
                    val dp = DatagramPacket(buf, buf.size)
                    mSock.receive(dp)
                    val srcIp = dp.address?.hostAddress ?: continue
                    if (srcIp != cameraHost) continue
                    val raw = String(dp.data, dp.offset, dp.length, Charsets.UTF_8)
                    if (raw.contains("ssdp:byebye", ignoreCase = true) &&
                        raw.contains("ConnectionManager:1", ignoreCase = true)
                    ) {
                        AppLogger.w("SSDP", "收到相机 ssdp:byebye 离线通知 ($cameraHost)")
                        onByeBye()
                        break
                    }
                } catch (_: SocketTimeoutException) {
                } catch (_: Exception) {
                    break
                }
            }
        } catch (_: Exception) {
        } finally {
            try {
                mSock?.close()
            } catch (_: Exception) {
            }
            try {
                if (lock.isHeld) lock.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun buildMSearch(st: String, port: Int, userAgent: String? = null): ByteArray {
        return buildString {
            append("M-SEARCH * HTTP/1.1\r\n")
            append("HOST: $SSDP_ADDRESS:$port\r\n")
            append("MAN: \"ssdp:discover\"\r\n")
            append("MX: 3\r\n")
            append("ST: $st\r\n")
            if (!userAgent.isNullOrBlank()) {
                append("User-Agent: $userAgent\r\n")
                append("Access-Method: manual\r\n")
            }
            append("\r\n")
        }.toByteArray(Charsets.US_ASCII)
    }

    private fun parseSsdpPacket(dp: DatagramPacket): SsdpDiscoveryResult? {
        val raw = String(dp.data, dp.offset, dp.length, Charsets.UTF_8)
        val lines = raw.split("\r\n", "\n")
        val headers = HashMap<String, String>()
        for (i in 1 until lines.size) {
            val line = lines[i]
            val idx = line.indexOf(':')
            if (idx > 0) {
                val key = line.substring(0, idx).trim().lowercase()
                val value = line.substring(idx + 1).trim()
                headers[key] = value
            }
        }
        val nts = headers["nts"] ?: ""
        if (nts.equals("ssdp:byebye", ignoreCase = true)) return null
        val location = headers["location"] ?: return null
        if (!location.startsWith("http://", ignoreCase = true)) return null
        return SsdpDiscoveryResult(
            location = location,
            usn = headers["usn"] ?: "",
            st = headers["st"] ?: headers["nt"] ?: "",
            server = headers["server"] ?: "",
            sourceIp = dp.address?.hostAddress ?: ""
        )
    }

    private fun resolveLocalIpv4Address(preferredIp: String?): InetAddress? {
        if (!preferredIp.isNullOrBlank()) {
            try {
                return InetAddress.getByName(preferredIp)
            } catch (_: Exception) {
            }
        }
        return try {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return null
            for (iface in ifaces.asSequence()) {
                if (!iface.isUp || iface.isLoopback) continue
                val name = iface.name.lowercase()
                if (name.startsWith("wlan") || name.startsWith("wifi")) {
                    val addr = iface.inetAddresses.asSequence()
                        .firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
                    if (addr != null) return addr
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }
}
