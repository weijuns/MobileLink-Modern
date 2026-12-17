package com.samsungimaging.mobilelink.network

import android.net.Network
import android.net.Uri
import com.samsungimaging.mobilelink.model.MediaItem
import com.samsungimaging.mobilelink.storage.MediaStorageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

enum class SamsungPushMode(
    val displayName: String,
    val cameraPorts: IntRange,
    val localServerPort: Int
) {
    AUTO_SHARE("AutoShare 自动分享", 801..803, 1801),
    SELECTIVE_PUSH("相机选图推送 (SelectivePush)", 8100..8103, 18100)
}

sealed class PushConnectResult {
    data class Connected(val mode: SamsungPushMode, val cameraPort: Int) : PushConnectResult()
    data class Rejected(val reason: String) : PushConnectResult()
    data class Busy(val reason: String) : PushConnectResult()
    data class Failed(val reason: String) : PushConnectResult()
}

/**
 * Clean-room receiver for Samsung SMART CAMERA App Push protocols:
 * - **AutoShare (S2L, 192.168.103.1)**:
 *   Handshakes camera TCP 801..803 with `S2L/1.0 Request`, receives pushed photos on local TCP 1801,
 *   and replies `S2L/1.0 Result_OK`.
 * - **SelectivePush (SP, 192.168.104.1)**:
 *   Handshakes camera TCP 8100..8103 with `HEAD /sp/control HTTP/1.1`, receives pushed photos on
 *   local TCP 18100 (`HTTP/1.1 100 Continue` -> body -> `HTTP/1.1 200 OK`).
 */
class SamsungPushReceiver(
    private val networkProvider: () -> Network?,
    private val storageManager: MediaStorageManager
) {
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private val running = AtomicBoolean(false)

    @Volatile
    private var activeMode: SamsungPushMode? = null

    @Volatile
    private var activeCameraIp: String? = null

    @Volatile
    private var activeCameraPort: Int = -1

    @Volatile
    private var activeLocalIp: String? = null

    @Volatile
    private var activeClientMac: String? = null

    fun isRunning(): Boolean = running.get()

    suspend fun connectAndStart(
        mode: SamsungPushMode,
        cameraIp: String,
        localIp: String,
        clientMacWithColons: String,
        folderNameProvider: () -> String,
        onReceiveStart: (fileName: String, totalBytes: Long) -> Unit,
        onReceiveProgress: (fileName: String, receivedBytes: Long, totalBytes: Long, speedBps: Long) -> Unit,
        onPhotoSaved: (item: MediaItem, uri: Uri) -> Unit,
        onCameraByeBye: (reason: String) -> Unit
    ): PushConnectResult = withContext(Dispatchers.IO) {
        stop(sendByeBye = false)

        // Start local receiver ServerSocket FIRST so camera can connect immediately upon approval.
        // CRITICAL for Android 14-17 + 2012 Samsung RTOS TCP stacks (NX1000):
        // Set SO_RCVBUF = 24KB BEFORE bind() so the kernel negotiates TCP Window Scale = 0
        // (<= 64KB classic window) instead of Android 17's 8.8MB / wscale=8 default, which
        // causes NX1000 AutoShare TX to stall at ~15 KB/s and reset after 60s!
        val localPort = mode.localServerPort
        val bindAddr = runCatching { InetAddress.getByName(localIp) }.getOrNull()
        val srv = try {
            ServerSocket().apply {
                reuseAddress = true
                receiveBufferSize = 24 * 1024
                bind(InetSocketAddress(bindAddr, localPort))
                soTimeout = 1500
            }
        } catch (e: Exception) {
            AppLogger.e("Push", "无法监听本地接收端口 $localIp:$localPort", e)
            return@withContext PushConnectResult.Failed("无法打开本地接收端口 $localPort：${e.message}")
        }
        AppLogger.i("Push", "ServerSocket 已配置低窗缩放 SO_RCVBUF=${srv.receiveBufferSize} bytes (端口 $localPort)")

        serverSocket = srv
        activeMode = mode
        activeCameraIp = cameraIp
        activeLocalIp = localIp
        activeClientMac = clientMacWithColons.lowercase(Locale.US)
        running.set(true)

        startAcceptLoop(
            srv = srv,
            mode = mode,
            folderNameProvider = folderNameProvider,
            onReceiveStart = onReceiveStart,
            onReceiveProgress = onReceiveProgress,
            onPhotoSaved = onPhotoSaved,
            onCameraByeBye = onCameraByeBye
        )

        // Handshake camera on ports 801..803 (AutoShare) or 8100..8103 (SelectivePush)
        var lastErr = "相机未响应"
        for (port in mode.cameraPorts) {
            val res = when (mode) {
                SamsungPushMode.AUTO_SHARE -> handshakeAutoShare(cameraIp, port, localIp, clientMacWithColons)
                SamsungPushMode.SELECTIVE_PUSH -> handshakeSelectivePush(cameraIp, port, localIp, clientMacWithColons)
            }
            when (res) {
                is PushConnectResult.Connected -> {
                    activeCameraPort = port
                    AppLogger.i("Push", "${mode.displayName} 连接成功 ($cameraIp:$port -> 本机 $localIp:$localPort)")
                    return@withContext res
                }
                is PushConnectResult.Rejected, is PushConnectResult.Busy -> {
                    stop(sendByeBye = false)
                    return@withContext res
                }
                is PushConnectResult.Failed -> {
                    lastErr = res.reason
                }
            }
        }

        stop(sendByeBye = false)
        PushConnectResult.Failed(lastErr)
    }

    fun stop(sendByeBye: Boolean = true) {
        val prevMode = activeMode
        val prevIp = activeCameraIp
        val prevPort = activeCameraPort
        val prevLocal = activeLocalIp
        val prevMac = activeClientMac

        running.set(false)
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
        acceptThread?.interrupt()
        acceptThread = null
        activeMode = null
        activeCameraPort = -1

        if (sendByeBye && prevMode != null && !prevIp.isNullOrBlank() && prevPort > 0 && !prevLocal.isNullOrBlank()) {
            Thread({
                sendPushByeBye(prevMode, prevIp, prevPort, prevLocal, prevMac ?: "02:00:00:00:00:01")
            }, "ML-PushBye").start()
        }
    }

    private fun handshakeAutoShare(
        cameraIp: String,
        port: Int,
        localIp: String,
        clientMacWithColons: String
    ): PushConnectResult {
        val macLower = clientMacWithColons.lowercase(Locale.US)
        val request = buildString {
            append("S2L/1.0 Request\r\n")
            append("Host: SAMSUNG-S2L\r\n")
            append("Content-Type: text/xml;charset=utf-8\r\n")
            append("User-Agent: APP-TYPE\r\n")
            append("Content-Length: 0\r\n")
            append("HOST-Mac : $macLower\r\n")
            append("HOST-Address : $localIp\r\n")
            append("HOST-port : ${SamsungPushMode.AUTO_SHARE.localServerPort}\r\n")
            append("HOST-PNumber : none\r\n")
            append("Host-Gps : none\r\n")
            append("Access-Method : manual\r\n")
            append("\r\n")
        }

        val net = networkProvider()
        val sock = net?.socketFactory?.createSocket() ?: Socket()
        return try {
            sock.use { s ->
                s.tcpNoDelay = true
                s.soTimeout = 45_000 // Wait for user to tap "Allow" on camera LCD
                s.connect(InetSocketAddress(cameraIp, port), 2_000)
                AppLogger.i("Push", "发送 AutoShare (S2L) 注册 -> $cameraIp:$port (回调 $localIp:1801)")
                s.getOutputStream().apply {
                    write(request.toByteArray(Charsets.US_ASCII))
                    flush()
                }
                val resp = readHeaderText(s.getInputStream())
                AppLogger.i("Push", "AutoShare 相机响应: ${resp.replace("\r\n", " | ").take(240)}")
                when {
                    resp.contains("Result_OK", ignoreCase = true) || resp.contains("200 OK", ignoreCase = true) ->
                        PushConnectResult.Connected(SamsungPushMode.AUTO_SHARE, port)
                    resp.contains("Result_Reject", ignoreCase = true) || resp.contains("401", ignoreCase = true) ->
                        PushConnectResult.Rejected("相机拒绝了 AutoShare 连接，请在相机屏幕弹出提示时点击「允许」")
                    resp.contains("Result_Error", ignoreCase = true) || resp.contains("503", ignoreCase = true) ->
                        PushConnectResult.Busy("相机 AutoShare 正忙或已连接其他手机，请重启相机 Wi-Fi 后重试")
                    else ->
                        PushConnectResult.Failed("AutoShare 握手响应异常: ${resp.lineSequence().firstOrNull() ?: "空响应"}")
                }
            }
        } catch (e: Exception) {
            AppLogger.i("Push", "AutoShare 端口 $cameraIp:$port 未响应: ${e.message}")
            PushConnectResult.Failed("AutoShare 端口 $port 连接失败: ${e.message}")
        }
    }

    private fun handshakeSelectivePush(
        cameraIp: String,
        port: Int,
        localIp: String,
        clientMacWithColons: String
    ): PushConnectResult {
        val macLower = clientMacWithColons.lowercase(Locale.US)
        val localPort = SamsungPushMode.SELECTIVE_PUSH.localServerPort
        val request = buildString {
            append("HEAD /sp/control HTTP/1.1\r\n")
            append("Host: $cameraIp:$port\r\n")
            append("User-Agent: SEC_SP_$macLower\r\n")
            append("Data-Server : $localIp:$localPort\r\n")
            append("Data-Port : $localPort\r\n")
            append("NTS : alive\r\n")
            append("HOST-PNumber : none\r\n")
            append("Access-Method : manual\r\n")
            append("\r\n")
        }

        val net = networkProvider()
        val sock = net?.socketFactory?.createSocket() ?: Socket()
        return try {
            sock.use { s ->
                s.tcpNoDelay = true
                s.soTimeout = 45_000
                s.connect(InetSocketAddress(cameraIp, port), 2_000)
                AppLogger.i("Push", "发送 SelectivePush 注册 -> $cameraIp:$port (回调 $localIp:$localPort)")
                s.getOutputStream().apply {
                    write(request.toByteArray(Charsets.US_ASCII))
                    flush()
                }
                val resp = readHeaderText(s.getInputStream())
                AppLogger.i("Push", "SelectivePush 相机响应: ${resp.replace("\r\n", " | ").take(240)}")
                when {
                    resp.contains("200 OK", ignoreCase = true) ->
                        PushConnectResult.Connected(SamsungPushMode.SELECTIVE_PUSH, port)
                    resp.contains("401", ignoreCase = true) ->
                        PushConnectResult.Rejected("相机拒绝了推送连接 (401)，请在相机屏幕点击「允许」")
                    resp.contains("503", ignoreCase = true) ->
                        PushConnectResult.Busy("相机正忙或已连接其他设备 (503)，请重启相机 Wi-Fi 后重试")
                    else ->
                        PushConnectResult.Failed("SelectivePush 响应异常: ${resp.lineSequence().firstOrNull() ?: "空响应"}")
                }
            }
        } catch (e: Exception) {
            AppLogger.i("Push", "SelectivePush 端口 $cameraIp:$port 未响应: ${e.message}")
            PushConnectResult.Failed("SelectivePush 端口 $port 连接失败: ${e.message}")
        }
    }

    private fun sendPushByeBye(
        mode: SamsungPushMode,
        cameraIp: String,
        port: Int,
        localIp: String,
        macLower: String
    ) {
        val net = networkProvider()
        val sock = net?.socketFactory?.createSocket() ?: Socket()
        try {
            sock.use { s ->
                s.soTimeout = 2000
                s.connect(InetSocketAddress(cameraIp, port), 1500)
                val req = when (mode) {
                    SamsungPushMode.AUTO_SHARE -> buildString {
                        append("S2L/1.0 ByeBye\r\n")
                        append("Host: SAMSUNG-S2L\r\n")
                        append("Content-Length: 0\r\n")
                        append("HOST-Mac : $macLower\r\n")
                        append("HOST-Address : $localIp\r\n")
                        append("HOST-port : ${mode.localServerPort}\r\n")
                        append("Access-Method : manual\r\n\r\n")
                    }
                    SamsungPushMode.SELECTIVE_PUSH -> buildString {
                        append("HEAD /sp/control HTTP/1.1\r\n")
                        append("Host: $cameraIp:$port\r\n")
                        append("User-Agent: SEC_SP_$macLower\r\n")
                        append("Data-Server : $localIp:${mode.localServerPort}\r\n")
                        append("Data-Port : ${mode.localServerPort}\r\n")
                        append("NTS : byebye\r\n")
                        append("Access-Method : manual\r\n\r\n")
                    }
                }
                s.getOutputStream().apply {
                    write(req.toByteArray(Charsets.US_ASCII))
                    flush()
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun startAcceptLoop(
        srv: ServerSocket,
        mode: SamsungPushMode,
        folderNameProvider: () -> String,
        onReceiveStart: (String, Long) -> Unit,
        onReceiveProgress: (String, Long, Long, Long) -> Unit,
        onPhotoSaved: (MediaItem, Uri) -> Unit,
        onCameraByeBye: (String) -> Unit
    ) {
        val thread = Thread({
            AppLogger.i("Push", "已启动 ${mode.displayName} 接收服务端，监听端口 ${srv.localPort}")
            while (running.get() && !srv.isClosed) {
                try {
                    val client = srv.accept()
                    client.use { sock ->
                        sock.soTimeout = 20_000
                        sock.tcpNoDelay = true
                        handleIncomingPush(
                            sock = sock,
                            mode = mode,
                            folderName = folderNameProvider(),
                            onReceiveStart = onReceiveStart,
                            onReceiveProgress = onReceiveProgress,
                            onPhotoSaved = onPhotoSaved,
                            onCameraByeBye = onCameraByeBye
                        )
                    }
                } catch (_: SocketTimeoutException) {
                } catch (e: Exception) {
                    if (running.get()) {
                        AppLogger.w("Push", "接收循环异常: ${e.message}")
                    }
                    break
                }
            }
            AppLogger.i("Push", "${mode.displayName} 接收服务端已停止")
        }, "ML-PushServer")
        thread.isDaemon = true
        acceptThread = thread
        thread.start()
    }

    private fun handleIncomingPush(
        sock: Socket,
        mode: SamsungPushMode,
        folderName: String,
        onReceiveStart: (String, Long) -> Unit,
        onReceiveProgress: (String, Long, Long, Long) -> Unit,
        onPhotoSaved: (MediaItem, Uri) -> Unit,
        onCameraByeBye: (String) -> Unit
    ) {
        val inp = sock.getInputStream()
        val out = sock.getOutputStream()
        val headerText = readHeaderText(inp)
        if (headerText.isBlank()) return

        val lines = headerText.split("\r\n", "\n").filter { it.isNotBlank() }
        val firstLine = lines.firstOrNull().orEmpty()
        val headers = HashMap<String, String>()
        for (i in 1 until lines.size) {
            val idx = lines[i].indexOf(':')
            if (idx > 0) {
                headers[lines[i].substring(0, idx).trim().lowercase(Locale.US)] =
                    lines[i].substring(idx + 1).trim()
            }
        }

        // Check for ByeBye / Getout teardown commands from camera
        val reqVal = headers["request"].orEmpty()
        val cmdVal = headers["command"].orEmpty()
        if (reqVal.contains("bye", ignoreCase = true) ||
            firstLine.contains("byebye", ignoreCase = true) ||
            cmdVal.equals("Getout", ignoreCase = true)
        ) {
            AppLogger.i("Push", "收到相机结束推送通知: $firstLine ($reqVal $cmdVal)")
            try {
                if (mode == SamsungPushMode.SELECTIVE_PUSH) {
                    out.write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\nSub-ErrorCode: 0\r\n\r\n".toByteArray(Charsets.US_ASCII))
                } else {
                    out.write("S2L/1.0 Result_OK\r\nContent-length: 0\r\nSub-ErrorCode: 0\r\n\r\n".toByteArray(Charsets.US_ASCII))
                }
                out.flush()
            } catch (_: Exception) {
            }
            onCameraByeBye("相机已结束发送并断开连接")
            return
        }

        val contentLength = headers["content-length"]?.toLongOrNull() ?: 0L
        val fileName = extractFileName(firstLine)
        if (contentLength <= 0L) {
            AppLogger.w("Push", "忽略空内容推送头: $firstLine | headers=$headers")
            return
        }

        AppLogger.i("Push", "开始接收相机推送文件: $fileName ($contentLength bytes, rcvBuf=${sock.receiveBufferSize}, line0=$firstLine)")

        // SelectivePush expects `HTTP/1.1 100 Continue` before sending the JPEG body!
        if (mode == SamsungPushMode.SELECTIVE_PUSH &&
            (headers.containsKey("expect") || firstLine.startsWith("PUT", ignoreCase = true) || firstLine.startsWith("POST", ignoreCase = true))
        ) {
            out.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray(Charsets.US_ASCII))
            out.flush()
        }

        val lowerName = fileName.lowercase(Locale.US)
        val isVideo = lowerName.endsWith(".mp4") || lowerName.endsWith(".mov") || lowerName.endsWith(".avi")
        val nowStr = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())
        val item = MediaItem(
            id = "push_${System.currentTimeMillis()}_$fileName",
            title = fileName,
            date = nowStr,
            album = mode.displayName,
            isVideo = isVideo,
            sizeBytes = contentLength,
            resolution = "",
            originalUrl = "",
            thumbUrl = "",
            protocolInfo = if (isVideo) "video/mp4" else "image/jpeg",
            downloaded = true
        )

        onReceiveStart(fileName, contentLength)
        val startMs = System.currentTimeMillis()
        var totalReceived = 0L

        try {
            val savedUri = storageManager.saveMediaToGallery(item, folderName) { fileOut ->
                val bos = BufferedOutputStream(fileOut, 128 * 1024)
                val buf = ByteArray(64 * 1024)
                var lastReportMs = startMs
                while (totalReceived < contentLength) {
                    val toRead = minOf(buf.size.toLong(), contentLength - totalReceived).toInt()
                    val n = inp.read(buf, 0, toRead)
                    if (n <= 0) break
                    bos.write(buf, 0, n)
                    totalReceived += n
                    val now = System.currentTimeMillis()
                    if (now - lastReportMs >= 120 || totalReceived >= contentLength) {
                        val elapsedSec = ((now - startMs).coerceAtLeast(1L)) / 1000.0
                        val speed = (totalReceived / elapsedSec).toLong()
                        onReceiveProgress(fileName, totalReceived, contentLength, speed)
                        lastReportMs = now
                    }
                }
                bos.flush()
            }

            // Reply exact protocol ACK so camera marks transfer succeeded and advances to next photo!
            writeSuccessAck(out, mode, headers, contentLength)
            val elapsedSec = ((System.currentTimeMillis() - startMs).coerceAtLeast(1L)) / 1000.0
            val avgSpeed = (totalReceived / elapsedSec).toLong()
            AppLogger.i("Push", "推送接收完成: $fileName ($totalReceived/$contentLength bytes, 平均 ${avgSpeed / 1024} KB/s)")

            val savedItem = item.copy(
                originalUrl = savedUri.toString(),
                thumbUrl = savedUri.toString(),
                sizeBytes = totalReceived,
                downloaded = true
            )
            onPhotoSaved(savedItem, savedUri)
        } catch (e: Exception) {
            AppLogger.e("Push", "保存相机推送文件失败: $fileName", e)
            writeErrorAck(out, mode, headers, contentLength)
        }
    }

    private fun writeSuccessAck(
        out: OutputStream,
        mode: SamsungPushMode,
        headers: Map<String, String>,
        contentLength: Long
    ) {
        val resp = when (mode) {
            SamsungPushMode.AUTO_SHARE -> buildString {
                append("S2L/1.0 Result_OK\r\n")
                append("Host: ${headers["host"] ?: "SAMSUNG-S2L"}\r\n")
                append("Content-length: ${headers["content-length"] ?: contentLength.toString()}\r\n")
                append("Authorization: ${headers["authorization"] ?: "none"}\r\n")
                append("Sub-ErrorCode: 0\r\n\r\n")
            }
            SamsungPushMode.SELECTIVE_PUSH ->
                "HTTP/1.1 200 OK\r\nContent-Length: 0\r\nSub-ErrorCode: 0\r\n\r\n"
        }
        out.write(resp.toByteArray(Charsets.US_ASCII))
        out.flush()
    }

    private fun writeErrorAck(
        out: OutputStream,
        mode: SamsungPushMode,
        headers: Map<String, String>,
        contentLength: Long
    ) {
        try {
            val resp = when (mode) {
                SamsungPushMode.AUTO_SHARE -> buildString {
                    append("S2L/1.0 Result_Error\r\n")
                    append("Host: ${headers["host"] ?: "SAMSUNG-S2L"}\r\n")
                    append("Content-length: ${headers["content-length"] ?: contentLength.toString()}\r\n")
                    append("Authorization: ${headers["authorization"] ?: "none"}\r\n")
                    append("Sub-ErrorCode: 2502\r\n\r\n")
                }
                SamsungPushMode.SELECTIVE_PUSH ->
                    "HTTP/1.1 500 Internal Server Error\r\nSub-ErrorCode: 2502\r\n\r\n"
            }
            out.write(resp.toByteArray(Charsets.US_ASCII))
            out.flush()
        } catch (_: Exception) {
        }
    }

    private fun extractFileName(firstLine: String): String {
        val tokens = firstLine.split(' ').filter { it.isNotBlank() }
        val pathToken = tokens.lastOrNull { tok ->
            tok.contains('/') &&
                !tok.startsWith("S2L/", ignoreCase = true) &&
                !tok.startsWith("HTTP/", ignoreCase = true)
        } ?: firstLine
        val candidate = pathToken.substringAfterLast('/').substringBefore('?').trim()
        if (candidate.isNotBlank() && candidate.contains('.')) {
            return candidate
        }
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        return "SAM_$ts.JPG"
    }

    private fun readHeaderText(input: InputStream): String {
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
}
