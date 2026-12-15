package com.samsungimaging.mobilelink.network

import android.util.Xml
import com.samsungimaging.mobilelink.model.CameraDevice
import com.samsungimaging.mobilelink.model.MediaItem
import com.samsungimaging.mobilelink.model.SamsungCameraCatalog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import java.net.URL

/**
 * Clean-room UPnP MediaServer / ContentDirectory:1 client implementing
 * the exact protocol reversed from Samsung MobileLink 1.7.13.
 */
class UpnpMediaClient(private val httpClient: CameraHttpClient) {

    /**
     * Fetches the UPnP device description XML at [locationUrl] using Samsung's
     * `SEC_DSC_*` User-Agent header and extracts the MediaServer + ContentDirectory service.
     */
    suspend fun inspectDevice(locationUrl: String, currentSsid: String?): CameraDevice? =
        withContext(Dispatchers.IO) {
            val xml = try {
                httpClient.getString(locationUrl, timeoutMs = 6_000)
            } catch (e: Exception) {
                AppLogger.w("UPnP", "拉取设备描述失败 $locationUrl: ${e.message}")
                return@withContext null
            }

            if (!xml.contains("<device", ignoreCase = true) && !xml.contains("root", ignoreCase = true)) {
                AppLogger.w("UPnP", "跳过非 UPnP 描述响应 $locationUrl (预览=${xml.take(120).replace('\n', ' ')})")
                return@withContext null
            }

            val parsed = try {
                parseDeviceDescription(locationUrl, sanitizeLooseXml(xml), currentSsid)
            } catch (e: Exception) {
                AppLogger.w("UPnP", "解析设备描述失败 $locationUrl: ${e.message} (预览=${xml.take(180).replace('\n', ' ')})")
                null
            }
            if (parsed != null) {
                AppLogger.i(
                    "UPnP",
                    "识别到 MediaServer: ${parsed.friendlyName} (${parsed.modelName}), controlURL=${parsed.contentDirectoryControlUrl}"
                )
            }
            parsed
        }

    /**
     * Browses root container ("0") -> child containers -> media items in pages of 20,
     * up to [maxItems], matching BrowseManager.java + Item.java from MobileLink.
     */
    suspend fun browseAllMedia(
        device: CameraDevice,
        maxItems: Int = 2000,
        onProgress: (loadedCount: Int) -> Unit = {}
    ): List<MediaItem> = withContext(Dispatchers.IO) {
        val resultItems = mutableListOf<MediaItem>()
        val rootResult = browseContainerPage(device, objectId = "0", startIndex = 0, requestedCount = 100)
        val containers = rootResult.containers
        resultItems.addAll(rootResult.items)
        onProgress(resultItems.size)

        AppLogger.i("UPnP", "根目录返回 ${containers.size} 个子文件夹, ${rootResult.items.size} 个直接文件")

        for (containerId in containers) {
            if (resultItems.size >= maxItems) break
            var startIndex = 0
            while (resultItems.size < maxItems) {
                val remain = maxItems - resultItems.size
                val requestCount = minOf(50, remain)
                val page = browseContainerPage(
                    device = device,
                    objectId = containerId,
                    startIndex = startIndex,
                    requestedCount = requestCount
                )
                if (page.items.isEmpty()) break
                resultItems.addAll(page.items)
                onProgress(resultItems.size)
                val returned = page.numberReturned.coerceAtLeast(page.items.size)
                startIndex += returned
                if (returned == 0 || (page.totalMatches > 0 && startIndex >= page.totalMatches)) break
                if (page.totalMatches <= 0 && returned < minOf(20, requestCount)) break
            }
        }

        AppLogger.i("UPnP", "目录浏览完成，共获取 ${resultItems.size} 个媒体文件")
        resultItems
    }

    private data class BrowsePage(
        val containers: List<String>,
        val items: List<MediaItem>,
        val numberReturned: Int,
        val totalMatches: Int
    )

    private fun browseContainerPage(
        device: CameraDevice,
        objectId: String,
        startIndex: Int,
        requestedCount: Int
    ): BrowsePage {
        val soapAction = "${device.contentDirectoryServiceType}#Browse"
        val soapEnvelope = """
            <?xml version="1.0" encoding="utf-8"?>
            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
              <s:Body>
                <u:Browse xmlns:u="${device.contentDirectoryServiceType}">
                  <ObjectID>${escapeXml(objectId)}</ObjectID>
                  <BrowseFlag>BrowseDirectChildren</BrowseFlag>
                  <Filter>*</Filter>
                  <StartingIndex>$startIndex</StartingIndex>
                  <RequestedCount>$requestedCount</RequestedCount>
                  <SortCriteria></SortCriteria>
                </u:Browse>
              </s:Body>
            </s:Envelope>
        """.trimIndent()

        val responseXml = httpClient.postSoap(
            urlStr = device.contentDirectoryControlUrl,
            soapAction = soapAction,
            soapBody = soapEnvelope
        )

        val (didlXml, numberReturned, totalMatches) = extractBrowseSoapResult(sanitizeLooseXml(responseXml))
        if (didlXml.isBlank()) {
            return BrowsePage(emptyList(), emptyList(), 0, totalMatches)
        }
        return parseDidlLite(sanitizeLooseXml(didlXml), numberReturned, totalMatches)
    }

    private fun parseDeviceDescription(
        locationUrl: String,
        xml: String,
        currentSsid: String?
    ): CameraDevice? {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(StringReader(xml))

        var deviceType = ""
        var friendlyName = ""
        var modelName = ""
        var manufacturer = ""
        var udn = ""

        var inService = false
        var currentServiceType = ""
        var currentControlUrl = ""
        var matchedControlUrl: String? = null
        var matchedServiceType = "urn:schemas-upnp-org:service:ContentDirectory:1"

        var currentTag = ""
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    currentTag = parser.name.substringAfter(':')
                    if (currentTag.equals("service", ignoreCase = true)) {
                        inService = true
                        currentServiceType = ""
                        currentControlUrl = ""
                    }
                }
                XmlPullParser.TEXT -> {
                    val text = parser.text?.trim() ?: ""
                    if (text.isNotEmpty()) {
                        if (inService) {
                            when {
                                currentTag.equals("serviceType", ignoreCase = true) -> currentServiceType = text
                                currentTag.equals("controlURL", ignoreCase = true) -> currentControlUrl = text
                            }
                        } else {
                            when {
                                currentTag.equals("deviceType", ignoreCase = true) && deviceType.isEmpty() ->
                                    deviceType = text
                                currentTag.equals("friendlyName", ignoreCase = true) && friendlyName.isEmpty() ->
                                    friendlyName = text
                                currentTag.equals("modelName", ignoreCase = true) && modelName.isEmpty() ->
                                    modelName = text
                                currentTag.equals("manufacturer", ignoreCase = true) && manufacturer.isEmpty() ->
                                    manufacturer = text
                                currentTag.equals("UDN", ignoreCase = true) && udn.isEmpty() ->
                                    udn = text
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    val endTag = parser.name.substringAfter(':')
                    if (endTag.equals("service", ignoreCase = true)) {
                        if (currentServiceType.contains("ContentDirectory", ignoreCase = true) &&
                            currentControlUrl.isNotBlank()
                        ) {
                            matchedServiceType = currentServiceType
                            matchedControlUrl = currentControlUrl
                        }
                        inService = false
                    }
                    currentTag = ""
                }
            }
            event = parser.next()
        }

        if (!deviceType.contains("MediaServer", ignoreCase = true) && matchedControlUrl == null) {
            return null
        }
        val controlUrlRaw = matchedControlUrl ?: return null
        val baseUrl = URL(locationUrl)
        val resolvedControlUrl = URL(baseUrl, controlUrlRaw).toString()
        val displayModel = modelName.ifBlank { friendlyName.ifBlank { "Samsung Smart Camera" } }
        val isLegacy = SamsungCameraCatalog.isLegacySocketModel(displayModel) ||
            SamsungCameraCatalog.isLegacySocketModel(currentSsid)

        return CameraDevice(
            friendlyName = friendlyName.ifBlank { displayModel },
            modelName = displayModel,
            manufacturer = manufacturer.ifBlank { "Samsung" },
            udn = udn,
            locationUrl = locationUrl,
            host = baseUrl.host,
            port = if (baseUrl.port > 0) baseUrl.port else 80,
            contentDirectoryControlUrl = resolvedControlUrl,
            contentDirectoryServiceType = matchedServiceType,
            isLegacyCompatDevice = isLegacy
        )
    }

    private fun extractBrowseSoapResult(soapXml: String): Triple<String, Int, Int> {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(StringReader(soapXml))

        var resultText = ""
        var numberReturned = 0
        var totalMatches = -1
        var currentTag = ""
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> currentTag = parser.name.substringAfter(':')
                XmlPullParser.TEXT -> {
                    val txt = parser.text ?: ""
                    when {
                        currentTag.equals("Result", ignoreCase = true) -> resultText += txt
                        currentTag.equals("NumberReturned", ignoreCase = true) ->
                            numberReturned = txt.trim().toIntOrNull() ?: numberReturned
                        currentTag.equals("TotalMatches", ignoreCase = true) ->
                            totalMatches = txt.trim().toIntOrNull() ?: totalMatches
                    }
                }
                XmlPullParser.END_TAG -> currentTag = ""
            }
            event = parser.next()
        }
        return Triple(resultText.trim(), numberReturned, totalMatches)
    }

    /**
     * Parses DIDL-Lite XML applying Samsung MobileLink's exact resource preference rules:
     * - Thumbnails: JPEG_TN > JPEG_SM > JPEG_MED > JPEG_LRG
     * - Originals: JPEG_LRG > JPEG_MED > JPEG_SM (or video/mp4)
     */
    private fun parseDidlLite(didlXml: String, numberReturned: Int, totalMatches: Int): BrowsePage {
        val containers = mutableListOf<String>()
        val items = mutableListOf<MediaItem>()

        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(StringReader(didlXml))

        var inItem = false
        var itemId = ""
        var title = ""
        var date = ""
        var album = ""
        var upnpClass = ""

        var origUrl = ""
        var origProto = ""
        var origSize = 0L
        var origResolution = ""
        var origPriority = -1

        var medUrl = ""
        var medSize = 0L
        var medPriority = -1

        var thumbUrl = ""
        var thumbPriority = -1

        var currentTag = ""
        var currentResProto = ""
        var currentResSize = 0L
        var currentResResolution = ""

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    val name = parser.name.substringAfter(':')
                    currentTag = name
                    when {
                        name.equals("container", ignoreCase = true) -> {
                            val id = parser.getAttributeValue(null, "id")
                            if (!id.isNullOrBlank()) containers.add(id)
                        }
                        name.equals("item", ignoreCase = true) -> {
                            inItem = true
                            itemId = parser.getAttributeValue(null, "id") ?: "${items.size}"
                            title = ""
                            date = ""
                            album = ""
                            upnpClass = ""
                            origUrl = ""
                            origProto = ""
                            origSize = 0L
                            origResolution = ""
                            origPriority = -1
                            medUrl = ""
                            medSize = 0L
                            medPriority = -1
                            thumbUrl = ""
                            thumbPriority = -1
                        }
                        inItem && name.equals("res", ignoreCase = true) -> {
                            currentResProto = parser.getAttributeValue(null, "protocolInfo") ?: ""
                            currentResSize = parser.getAttributeValue(null, "size")?.toLongOrNull() ?: 0L
                            currentResResolution = parser.getAttributeValue(null, "resolution") ?: ""
                        }
                    }
                }
                XmlPullParser.TEXT -> {
                    if (inItem) {
                        val txt = parser.text?.trim() ?: ""
                        if (txt.isNotEmpty()) {
                            when {
                                currentTag.equals("title", ignoreCase = true) -> title = txt
                                currentTag.equals("date", ignoreCase = true) -> date = txt
                                currentTag.equals("album", ignoreCase = true) -> album = txt
                                currentTag.equals("class", ignoreCase = true) -> upnpClass = txt
                                currentTag.equals("res", ignoreCase = true) -> {
                                    // Match Samsung MobileLink Item.java resource selection logic
                                    when {
                                        currentResProto.contains("JPEG_TN", ignoreCase = true) -> {
                                            if (thumbPriority < 4) {
                                                thumbUrl = txt
                                                thumbPriority = 4
                                            }
                                        }
                                        currentResProto.contains("JPEG_LRG", ignoreCase = true) -> {
                                            if (origPriority < 4) {
                                                origUrl = txt
                                                origProto = currentResProto
                                                origSize = currentResSize
                                                if (currentResResolution.isNotBlank()) origResolution = currentResResolution
                                                origPriority = 4
                                            }
                                            if (thumbPriority < 1) {
                                                thumbUrl = txt
                                                thumbPriority = 1
                                            }
                                        }
                                        currentResProto.contains("JPEG_MED", ignoreCase = true) -> {
                                            if (medPriority < 2) {
                                                medUrl = txt
                                                medSize = currentResSize
                                                medPriority = 2
                                            }
                                            if (origPriority < 3) {
                                                origUrl = txt
                                                origProto = currentResProto
                                                origSize = currentResSize
                                                if (currentResResolution.isNotBlank()) origResolution = currentResResolution
                                                origPriority = 3
                                            }
                                            if (thumbPriority < 2) {
                                                thumbUrl = txt
                                                thumbPriority = 2
                                            }
                                        }
                                        currentResProto.contains("JPEG_SM", ignoreCase = true) -> {
                                            if (medPriority < 1) {
                                                medUrl = txt
                                                medSize = currentResSize
                                                medPriority = 1
                                            }
                                            if (origPriority < 2) {
                                                origUrl = txt
                                                origProto = currentResProto
                                                origSize = currentResSize
                                                if (currentResResolution.isNotBlank()) origResolution = currentResResolution
                                                origPriority = 2
                                            }
                                            if (thumbPriority < 3) {
                                                thumbUrl = txt
                                                thumbPriority = 3
                                            }
                                        }
                                        currentResProto.contains("video/", ignoreCase = true) -> {
                                            origUrl = txt
                                            origProto = currentResProto
                                            origSize = currentResSize
                                            if (currentResResolution.isNotBlank()) origResolution = currentResResolution
                                            origPriority = 5
                                        }
                                        else -> {
                                            if (origUrl.isEmpty()) {
                                                origUrl = txt
                                                origProto = currentResProto
                                                origSize = currentResSize
                                                if (currentResResolution.isNotBlank()) origResolution = currentResResolution
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    val name = parser.name.substringAfter(':')
                    if (name.equals("item", ignoreCase = true) && inItem) {
                        inItem = false
                        if (origUrl.isNotBlank() || thumbUrl.isNotBlank()) {
                            val finalOrig = origUrl.ifBlank { thumbUrl }
                            val finalThumb = thumbUrl.ifBlank { finalOrig }
                            val isVideo = origProto.contains("video", ignoreCase = true) ||
                                upnpClass.contains("video", ignoreCase = true) ||
                                finalOrig.endsWith(".mp4", ignoreCase = true) ||
                                title.endsWith(".mp4", ignoreCase = true)
                            items.add(
                                MediaItem(
                                    id = itemId,
                                    title = title.ifBlank { "DSC_$itemId" },
                                    date = date,
                                    album = album,
                                    isVideo = isVideo,
                                    sizeBytes = origSize,
                                    resolution = origResolution,
                                    originalUrl = finalOrig,
                                    mediumUrl = medUrl,
                                    mediumSizeBytes = medSize,
                                    thumbUrl = finalThumb,
                                    protocolInfo = origProto
                                )
                            )
                        }
                    }
                    currentTag = ""
                }
            }
            event = parser.next()
        }

        return BrowsePage(containers, items, if (numberReturned > 0) numberReturned else items.size, totalMatches)
    }

    private fun escapeXml(input: String): String {
        return input
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")
    }

    /**
     * Escapes bare `&` characters and strips illegal XML control characters commonly emitted
     * by 2012-2015 Samsung camera firmware (prevents KXmlParser `unterminated entity ref`).
     */
    private fun sanitizeLooseXml(raw: String): String {
        val noCtrl = buildString(raw.length) {
            for (ch in raw) {
                if (ch == '\t' || ch == '\n' || ch == '\r' || ch.code >= 0x20) {
                    append(ch)
                }
            }
        }
        return noCtrl.replace(
            Regex("&(?!(?:amp|lt|gt|quot|apos|#\\d+|#x[0-9a-fA-F]+);)"),
            "&amp;"
        )
    }
}
