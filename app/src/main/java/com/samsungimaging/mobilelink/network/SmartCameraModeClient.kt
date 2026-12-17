package com.samsungimaging.mobilelink.network

import android.net.Network
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean

data class ModeControlReply(
    val statusCode: Int,
    val server: String,
    val operationMode: String,
    val defaultUrl: String?,
    val mVersion: String?,
    val rawHeaders: Map<String, String>
) {
    val isSecModeServer: Boolean
        get() = server.contains("sec mode", ignoreCase = true) ||
            operationMode.isNotBlank() ||
            !defaultUrl.isNullOrBlank() ||
            !mVersion.isNullOrBlank()
}

/**
 * Implements Samsung SMART CAMERA App (`com.samsungimaging.connectionmanager`)
 * port 7788 `/mode/control` ("SEC Mode Server") registration, mode change callback
 * listener (port 7789 `/eventCallback`), and clean `NTS: byebye` teardown.
 *
 * Fully backward-compatible: 2012 firmware without port 7788 fails fast within 2.5s
 * and seamlessly falls back to classic SSDP / UPnP discovery.
 */
class SmartCameraModeClient(
    private val networkProvider: () -> Network?
) {
    companion object {
        const val MODE_PORT = 7788
        const val DEFAULT_CALLBACK_PORT = 7789
    }

    private var callbackServer: ServerSocket? = null
    private val callbackRunning = AtomicBoolean(false)

    @Volatile
    var activeCallbackPort: Int = DEFAULT_CALLBACK_PORT
        private set

    fun startCallbackServer(
        localIpv4: String?,
        cameraIp: String,
        onModeEvent: (mode: String, defaultUrl: String?) -> Unit
    ): Int {
        stopCallbackServer()
        val bindAddr = localIpv4?.let { runCatching { InetAddress.getByName(it) }.getOrNull() }
        val server = try {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(bindAddr, DEFAULT_CALLBACK_PORT))
                soTimeout = 1500
            }
        } catch (_: Exception) {
            try {
                ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(bindAddr, 0))
                    soTimeout = 1500
                }
            } catch (e: Exception) {
                AppLogger.w("Mode7788", "本地回调端口绑定跳过: ${e.message}")
                return DEFAULT_CALLBACK_PORT
            }
        }

        callbackServer = server
        activeCallbackPort = server.localPort
        callbackRunning.set(true)

        Thread({
            AppLogger.i("Mode7788", "已启动事件回调服务 ${localIpv4 ?: "0.0.0.0"}:$activeCallbackPort/eventCallback")
            while (callbackRunning.get()) {
                try {
                    val client = server.accept()
                    client.use { sock ->
                        sock.soTimeout = 4000
                        val remoteIp = sock.inetAddress?.hostAddress ?: ""
                        if (remoteIp == cameraIp || cameraIp.isBlank()) {
                            handleCallbackConnection(sock, onModeEvent)
                        }
                    }
                } catch (_: SocketTimeoutException) {
                } catch (_: Exception) {
                    if (callbackRunning.get()) break
                }
            }
        }, "ML-ModeCallback").apply {
            isDaemon = true
            start()
        }
        return activeCallbackPort
    }

    fun stopCallbackServer() {
        callbackRunning.set(false)
        try {
            callbackServer?.close()
        } catch (_: Exception) {
        }
        callbackServer = null
    }

    /**
     * Knocks `HEAD /mode/control HTTP/1.1` on port 7788 matching the exact wire format of
     * Samsung SMART CAMERA App (`ModeClient.java`), with optional retries for `192.168.107.1`.
     */
    suspend fun sendModeControl(
        cameraIp: String,
        localIpv4: String,
        clientMacWithColons: String,
        nts: String = "alive",
        callbackPort: Int = activeCallbackPort,
        maxAttempts: Int = 1
    ): ModeControlReply? = withContext(Dispatchers.IO) {
        val attempts = maxAttempts.coerceIn(1, 10)
        for (attempt in 1..attempts) {
            val reply = executeModeRequest(
                method = "HEAD",
                cameraIp = cameraIp,
                localIpv4 = localIpv4,
                clientMacWithColons = clientMacWithColons,
                nts = nts,
                callbackPort = callbackPort
            )
            if (reply != null) return@withContext reply
            if (attempt < attempts) {
                kotlinx.coroutines.delay(500L)
            }
        }
        null
    }

    private fun executeModeRequest(
        method: String,
        cameraIp: String,
        localIpv4: String,
        clientMacWithColons: String,
        nts: String,
        callbackPort: Int
    ): ModeControlReply? {
        val macUpper = clientMacWithColons.uppercase()
        val connectTimeoutMs = 2_500
        val readTimeoutMs = if (nts == "alive") 45_000 else 3_000

        val net = networkProvider()
        val socket = net?.socketFactory?.createSocket() ?: Socket()
        return try {
            socket.use { sock ->
                sock.soTimeout = readTimeoutMs
                sock.tcpNoDelay = true
                sock.connect(InetSocketAddress(cameraIp, MODE_PORT), connectTimeoutMs)

                val request = buildString {
                    append("$method /mode/control HTTP/1.1\r\n")
                    append("User-Agent: SEC_MODE_$macUpper\r\n")
                    append("Connection: Close\r\n")
                    append("NTS : $nts\r\n")
                    append("Content-Length: 0\r\n")
                    append("HOST-Mac : ${clientMacWithColons.lowercase()}\r\n")
                    append("HOST-Address : $localIpv4\r\n")
                    append("HOST-port : $MODE_PORT\r\n")
                    append("HOST-PNumber : none\r\n")
                    append("Access-Method : manual\r\n")
                    if (nts == "alive") {
                        append("CALLBACK: <http://$localIpv4:$callbackPort/eventCallback>\r\n")
                    }
                    append("\r\n")
                }

                AppLogger.i("Mode7788", "发送 $method /mode/control (NTS=$nts) -> $cameraIp:$MODE_PORT (UA=SEC_MODE_$macUpper, Local=$localIpv4:$callbackPort)")
                sock.getOutputStream().apply {
                    write(request.toByteArray(Charsets.US_ASCII))
                    flush()
                }

                val inp = sock.getInputStream()
                val headerText = readHeaderBlock(inp)
                val statusLine = headerText.lineSequence().firstOrNull() ?: ""
                val statusCode = statusLine.split(' ').getOrNull(1)?.toIntOrNull() ?: 0
                val headers = parseHeaders(headerText)

                val reply = ModeControlReply(
                    statusCode = statusCode,
                    server = headers["server"] ?: "",
                    operationMode = headers["operation-mode"] ?: "",
                    defaultUrl = headers["default-url"]?.trim()?.takeIf {
                        it.isNotBlank() && !it.equals("unavailable", ignoreCase = true)
                    },
                    mVersion = headers["mversion"]?.trim()?.takeIf { it.isNotBlank() },
                    rawHeaders = headers
                )
                AppLogger.i("Mode7788", "响应 [$statusLine] | headers=$headers")
                reply
            }
        } catch (e: Exception) {
            AppLogger.i("Mode7788", "7788 端口连接失败 ($cameraIp:$MODE_PORT): ${e.javaClass.simpleName}: ${e.message}")
            null
        }
    }

    /**
     * Quick diagnostic TCP port scan on the camera gateway (runs only if discovery fails)
     * so we immediately know which daemons are listening on upgraded firmware.
     */
    suspend fun scanOpenPorts(cameraIp: String): List<Int> = withContext(Dispatchers.IO) {
        val candidatePorts = listOf(80, 554, 801, 802, 803, 5000, 6000, 7676, 7678, 7679, 7788, 7789, 8080, 8100, 8101, 8102, 8103, 9000, 49152, 52235)
        val open = mutableListOf<Int>()
        val net = networkProvider()
        for (port in candidatePorts) {
            try {
                val sock = net?.socketFactory?.createSocket() ?: Socket()
                sock.use { s ->
                    s.connect(InetSocketAddress(cameraIp, port), 350)
                    open.add(port)
                }
            } catch (_: Exception) {
            }
        }
        AppLogger.i("Diag", "相机 $cameraIp 开放 TCP 端口扫描结果: ${if (open.isEmpty()) "无" else open.joinToString(", ")}")
        open
    }

    private fun handleCallbackConnection(
        sock: Socket,
        onModeEvent: (mode: String, defaultUrl: String?) -> Unit
    ) {
        val inp = sock.getInputStream()
        val headerText = readHeaderBlock(inp)
        val headers = parseHeaders(headerText)
        val contentLen = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 16384) ?: 0
        val bodyBytes = if (contentLen > 0) {
            val buf = ByteArray(contentLen)
            var off = 0
            while (off < contentLen) {
                val n = inp.read(buf, off, contentLen - off)
                if (n <= 0) break
                off += n
            }
            buf.copyOf(off)
        } else {
            ByteArray(0)
        }
        val body = bodyBytes.toString(Charsets.UTF_8)

        // Reply 200 OK immediately so camera proceeds cleanly
        try {
            sock.getOutputStream().apply {
                write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
                flush()
            }
        } catch (_: Exception) {
        }

        val modeFromXml = Regex("<(?:[A-Za-z0-9_]+:)?CurrentMode>(.*?)</", RegexOption.IGNORE_CASE)
            .find(body)?.groupValues?.get(1)?.trim()
        val mode = modeFromXml ?: headers["operation-mode"] ?: ""
        val urlFromXml = Regex("<(?:[A-Za-z0-9_]+:)?(?:DefaultUrl|Default-Url|DescriptionUrl)>(.*?)</", RegexOption.IGNORE_CASE)
            .find(body)?.groupValues?.get(1)?.trim()
        val defaultUrl = (urlFromXml ?: headers["default-url"])?.trim()?.takeIf {
            it.isNotBlank() && !it.equals("unavailable", ignoreCase = true)
        }

        if (mode.isNotBlank() || defaultUrl != null) {
            AppLogger.i("Mode7788", "收到相机模式回调: mode=$mode, url=${defaultUrl ?: "-"}")
            onModeEvent(mode.lowercase(), defaultUrl)
        }
    }

    private fun readHeaderBlock(input: InputStream): String {
        val out = ByteArrayOutputStream(512)
        var p3 = -1; var p2 = -1; var p1 = -1
        while (out.size() < 16 * 1024) {
            val b = input.read()
            if (b == -1) break
            out.write(b)
            if (p3 == '\r'.code && p2 == '\n'.code && p1 == '\r'.code && b == '\n'.code) break
            if (p1 == '\n'.code && b == '\n'.code) break
            p3 = p2; p2 = p1; p1 = b
        }
        return out.toString("ISO-8859-1")
    }

    private fun parseHeaders(headerText: String): Map<String, String> {
        val map = HashMap<String, String>()
        val lines = headerText.split("\r\n", "\n")
        for (i in 1 until lines.size) {
            val line = lines[i]
            val idx = line.indexOf(':')
            if (idx > 0) {
                map[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
            }
        }
        return map
    }
}
