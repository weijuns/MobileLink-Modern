package com.samsungimaging.mobilelink.storage

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import android.util.LruCache
import android.webkit.MimeTypeMap
import com.samsungimaging.mobilelink.model.MediaItem
import com.samsungimaging.mobilelink.network.AppLogger
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream

/**
 * Android 8 - Android 17 Scoped Storage & thumbnail cache manager.
 * - Thumbnails live strictly in app-private cacheDir (no permissions required).
 * - Photos & videos are written directly to MediaStore on Android 10+ (API 29+)
 *   using IS_PENDING atomic commits, eliminating legacy /sdcard/MobileLink EACCES crashes.
 */
class MediaStorageManager(context: Context) {
    private val appContext = context.applicationContext
    // Store persistent camera thumbnails under filesDir (instead of cacheDir) so OEM cleaners
    // like ColorOS Phone Manager don't wipe cached camera thumbnails between sessions.
    private val thumbCacheDir = File(appContext.filesDir, "thumb_cache").apply { mkdirs() }

    private val memoryCache: LruCache<String, Bitmap> = object : LruCache<String, Bitmap>(
        ((Runtime.getRuntime().maxMemory() / 1024L) / 6L).toInt().coerceIn(16 * 1024, 64 * 1024)
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    fun getAvailableStorageBytes(): Long {
        return try {
            val target = Environment.getExternalStorageDirectory() ?: appContext.filesDir
            StatFs(target.path).availableBytes
        } catch (_: Exception) {
            -1L
        }
    }

    fun getMemoryCachedThumbnail(cacheKey: String): Bitmap? {
        return memoryCache.get(cacheKey)
    }

    fun getMemoryCachedPreview(cacheKey: String): Bitmap? {
        return memoryCache.get("preview:$cacheKey")
    }

    fun getCachedThumbnail(cacheKey: String, resolutionHint: String = ""): Bitmap? {
        memoryCache.get(cacheKey)?.let { return it }
        val diskFile = File(thumbCacheDir, "th2_${cacheKey.hashCode()}.jpg")
        if (diskFile.exists() && diskFile.length() > 0) {
            val decoded = decodeSampledBitmap(diskFile.readBytes(), maxEdge = 360, resolutionHint = resolutionHint)
            if (decoded != null) {
                memoryCache.put(cacheKey, decoded)
                return decoded
            }
        }
        return null
    }

    fun getCachedPreview(cacheKey: String, resolutionHint: String = ""): Bitmap? {
        val previewKey = "preview:$cacheKey"
        memoryCache.get(previewKey)?.let { return it }
        val diskFile = File(thumbCacheDir, "pv2_${cacheKey.hashCode()}.jpg")
        if (diskFile.exists() && diskFile.length() > 0) {
            val decoded = decodeSampledBitmap(diskFile.readBytes(), maxEdge = 1600, resolutionHint = resolutionHint)
            if (decoded != null) {
                memoryCache.put(previewKey, decoded)
                return decoded
            }
        }
        return null
    }

    fun putCachedPreview(cacheKey: String, rawBytes: ByteArray, resolutionHint: String = ""): Bitmap? {
        val previewKey = "preview:$cacheKey"
        val decoded = decodeSampledBitmap(rawBytes, maxEdge = 1600, resolutionHint = resolutionHint) ?: return null
        memoryCache.put(previewKey, decoded)
        try {
            val diskFile = File(thumbCacheDir, "pv2_${cacheKey.hashCode()}.jpg")
            FileOutputStream(diskFile).use { it.write(rawBytes) }
        } catch (_: Exception) {
        }
        return decoded
    }

    private val savedUriMap = java.util.concurrent.ConcurrentHashMap<String, Uri>()

    /**
     * Loads a fast 360px thumbnail for an already-saved local MediaStore photo or video.
     */
    fun loadLocalMediaThumbnail(uriStr: String, isVideo: Boolean): Bitmap? {
        val cacheKey = "localthumb:$uriStr"
        memoryCache.get(cacheKey)?.let { return it }
        val uri = try {
            Uri.parse(uriStr)
        } catch (_: Exception) {
            return null
        }

        val bmp = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                appContext.contentResolver.loadThumbnail(uri, android.util.Size(360, 360), null)
            } else if (!isVideo) {
                appContext.contentResolver.openInputStream(uri)?.use { inp ->
                    decodeSampledBitmap(inp.readBytes(), maxEdge = 360)
                }
            } else {
                null
            }
        } catch (_: Exception) {
            if (!isVideo) {
                try {
                    appContext.contentResolver.openInputStream(uri)?.use { inp ->
                        decodeSampledBitmap(inp.readBytes(), maxEdge = 360)
                    }
                } catch (_: Exception) {
                    null
                }
            } else {
                null
            }
        }

        if (bmp != null) {
            memoryCache.put(cacheKey, bmp)
        }
        return bmp
    }

    /**
     * Queries all photos and videos previously saved into Pictures/<folderName> and
     * Movies/<folderName> so users can browse and view them offline when no camera is connected.
     */
    fun loadAllLocalSavedMedia(folderName: String): List<MediaItem> {
        val cleanFolder = folderName.trim().ifBlank { "MobileLink" }
            .replace(Regex("[\\\\/:*?\"<>|]"), "_")
        val result = mutableListOf<Pair<Long, MediaItem>>()
        val sdf = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = appContext.contentResolver
            val queries = listOf(
                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to false,
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to true
            )
            val projection = arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.WIDTH,
                MediaStore.MediaColumns.HEIGHT,
                MediaStore.MediaColumns.DATE_ADDED,
                MediaStore.MediaColumns.MIME_TYPE
            )
            for ((collectionUri, isVideo) in queries) {
                try {
                    resolver.query(
                        collectionUri,
                        projection,
                        "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? AND ${MediaStore.MediaColumns.IS_PENDING} = 0",
                        arrayOf("%$cleanFolder%"),
                        "${MediaStore.MediaColumns.DATE_ADDED} DESC"
                    )?.use { cursor ->
                        val idIdx = cursor.getColumnIndex(MediaStore.MediaColumns._ID)
                        val nameIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                        val sizeIdx = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
                        val wIdx = cursor.getColumnIndex(MediaStore.MediaColumns.WIDTH)
                        val hIdx = cursor.getColumnIndex(MediaStore.MediaColumns.HEIGHT)
                        val dateIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_ADDED)
                        val mimeIdx = cursor.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE)

                        while (cursor.moveToNext()) {
                            val id = if (idIdx >= 0) cursor.getLong(idIdx) else continue
                            val name = if (nameIdx >= 0) cursor.getString(nameIdx)?.trim() else null
                            if (name.isNullOrBlank()) continue
                            val size = if (sizeIdx >= 0) cursor.getLong(sizeIdx) else 0L
                            if (size <= 0L) continue
                            val w = if (wIdx >= 0) cursor.getInt(wIdx) else 0
                            val h = if (hIdx >= 0) cursor.getInt(hIdx) else 0
                            val dateSec = if (dateIdx >= 0) cursor.getLong(dateIdx) else 0L
                            val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx) ?: "" else ""

                            val contentUri = android.content.ContentUris.withAppendedId(collectionUri, id)
                            val uriStr = contentUri.toString()
                            val lower = name.lowercase()
                            savedUriMap[lower] = contentUri
                            val base = name.replace(Regex("\\s*\\(\\d+\\)(?=\\.[^.]+$)"), "").lowercase()
                            savedUriMap.putIfAbsent(base, contentUri)

                            val item = MediaItem(
                                id = "local_$uriStr",
                                title = name,
                                date = if (dateSec > 0) sdf.format(java.util.Date(dateSec * 1000L)) else "",
                                album = cleanFolder,
                                isVideo = isVideo,
                                sizeBytes = size,
                                resolution = if (w > 0 && h > 0) "${w}x${h}" else "",
                                originalUrl = uriStr,
                                mediumUrl = uriStr,
                                mediumSizeBytes = size,
                                thumbUrl = uriStr,
                                protocolInfo = mime,
                                downloaded = true
                            )
                            result.add(dateSec to item)
                        }
                    }
                } catch (e: Exception) {
                    AppLogger.w("Storage", "读取本地媒体库失败: ${e.message}")
                }
            }
        } else {
            @Suppress("DEPRECATION")
            val dirs = listOf(
                File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), cleanFolder) to false,
                File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), cleanFolder) to true
            )
            for ((dir, isVideo) in dirs) {
                dir.listFiles()?.forEach { file ->
                    if (file.isFile && file.length() > 0) {
                        val fileUri = Uri.fromFile(file)
                        val uriStr = fileUri.toString()
                        savedUriMap[file.name.lowercase()] = fileUri
                        val tsSec = file.lastModified() / 1000L
                        val item = MediaItem(
                            id = "local_$uriStr",
                            title = file.name,
                            date = if (tsSec > 0) sdf.format(java.util.Date(file.lastModified())) else "",
                            album = cleanFolder,
                            isVideo = isVideo,
                            sizeBytes = file.length(),
                            resolution = "",
                            originalUrl = uriStr,
                            mediumUrl = uriStr,
                            mediumSizeBytes = file.length(),
                            thumbUrl = uriStr,
                            protocolInfo = if (isVideo) "video/mp4" else "image/jpeg",
                            downloaded = true
                        )
                        result.add(tsSec to item)
                    }
                }
            }
        }

        return result.sortedByDescending { it.first }.map { it.second }
    }

    /**
     * Fast local thumbnail lookup for an already-downloaded camera item (zero camera Wi-Fi traffic).
     */
    fun loadLocalThumbnailForSavedItem(item: MediaItem): Bitmap? {
        val uri = savedUriMap[item.safeFileName.lowercase()] ?: savedUriMap[item.title.lowercase()] ?: return null
        val bmp = loadLocalMediaThumbnail(uri.toString(), item.isVideo)
        if (bmp != null) {
            memoryCache.put(item.stableMediaKey, bmp)
        }
        return bmp
    }

    /**
     * Loads the local saved original photo directly from phone storage / MediaStore
     * (zero camera Wi-Fi traffic, razor-sharp up to 2400px for smooth 5x pinch zoom).
     */
    fun loadLocalSavedPhoto(item: MediaItem, folderName: String, maxEdge: Int = 2400): Bitmap? {
        if (item.isVideo) return null
        val directUri = if (item.originalUrl.startsWith("content://") || item.originalUrl.startsWith("file://")) {
            runCatching { Uri.parse(item.originalUrl) }.getOrNull()
        } else null
        val key1 = item.safeFileName.lowercase()
        val key2 = item.title.lowercase()
        var uri = directUri ?: savedUriMap[key1] ?: savedUriMap[key2]
        if (uri == null) {
            scanExistingSavedFileNames(folderName)
            uri = savedUriMap[key1] ?: savedUriMap[key2]
        }
        val targetUri = uri ?: return null

        return try {
            val resolver = appContext.contentResolver
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(targetUri)?.use { inp ->
                BitmapFactory.decodeStream(inp, null, bounds)
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            var inSampleSize = 1
            val longest = maxOf(bounds.outWidth, bounds.outHeight)
            while (longest / inSampleSize > maxEdge * 2) {
                inSampleSize *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply {
                this.inSampleSize = inSampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = resolver.openInputStream(targetUri)?.use { inp ->
                BitmapFactory.decodeStream(inp, null, decodeOpts)
            } ?: return null

            val rotation = try {
                resolver.openInputStream(targetUri)?.use { inp ->
                    when (android.media.ExifInterface(inp).getAttributeInt(
                        android.media.ExifInterface.TAG_ORIENTATION,
                        android.media.ExifInterface.ORIENTATION_NORMAL
                    )) {
                        android.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                        android.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                        android.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                        else -> 0f
                    }
                } ?: 0f
            } catch (_: Exception) {
                0f
            }

            if (rotation != 0f) {
                val matrix = android.graphics.Matrix().apply { postRotate(rotation) }
                Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
            } else {
                decoded
            }
        } catch (e: Exception) {
            savedUriMap.remove(key1)
            AppLogger.w("Storage", "读取本地已保存原图失败 (${item.safeFileName}): ${e.message}")
            null
        }
    }

    /**
     * Scans existing files saved by this app in MediaStore (Pictures/<folder> and Movies/<folder>)
     * so previously downloaded photos are automatically recognized even across reinstalls or
     * before persistent history existed. Also caches their local content Uris for instant local
     * full-resolution viewing.
     */
    fun scanExistingSavedFileNames(folderName: String): Set<String> {
        val found = HashSet<String>()
        val cleanFolder = folderName.trim().ifBlank { "MobileLink" }
            .replace(Regex("[\\\\/:*?\"<>|]"), "_")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = appContext.contentResolver
            val collections = listOf(
                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            )
            val projection = arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.RELATIVE_PATH
            )
            for (collectionUri in collections) {
                try {
                    resolver.query(
                        collectionUri,
                        projection,
                        "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
                        arrayOf("%$cleanFolder%"),
                        "${MediaStore.MediaColumns.DATE_ADDED} DESC"
                    )?.use { cursor ->
                        val idIdx = cursor.getColumnIndex(MediaStore.MediaColumns._ID)
                        val nameIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                        if (idIdx >= 0 && nameIdx >= 0) {
                            while (cursor.moveToNext()) {
                                val id = cursor.getLong(idIdx)
                                val name = cursor.getString(nameIdx)?.trim()
                                if (!name.isNullOrBlank()) {
                                    val contentUri = android.content.ContentUris.withAppendedId(collectionUri, id)
                                    val lower = name.lowercase()
                                    found.add(lower)
                                    savedUriMap.putIfAbsent(lower, contentUri)
                                    val base = name.replace(Regex("\\s*\\(\\d+\\)(?=\\.[^.]+$)"), "").lowercase()
                                    found.add(base)
                                    savedUriMap.putIfAbsent(base, contentUri)
                                }
                            }
                        }
                    }
                } catch (_: Exception) {
                }
            }
        } else {
            @Suppress("DEPRECATION")
            val dirs = listOf(
                File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), cleanFolder),
                File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), cleanFolder)
            )
            for (dir in dirs) {
                dir.listFiles()?.forEach { file ->
                    if (file.isFile && file.length() > 0) {
                        val lower = file.name.lowercase()
                        found.add(lower)
                        savedUriMap[lower] = Uri.fromFile(file)
                    }
                }
            }
        }
        return found
    }

    fun putCachedThumbnail(cacheKey: String, rawBytes: ByteArray, resolutionHint: String = ""): Bitmap? {
        val decoded = decodeSampledBitmap(rawBytes, maxEdge = 360, resolutionHint = resolutionHint) ?: return null
        memoryCache.put(cacheKey, decoded)
        try {
            val diskFile = File(thumbCacheDir, "th2_${cacheKey.hashCode()}.jpg")
            FileOutputStream(diskFile).use { it.write(rawBytes) }
        } catch (_: Exception) {
        }
        return decoded
    }

    fun putCachedBitmap(cacheKey: String, bitmap: Bitmap) {
        memoryCache.put(cacheKey, bitmap)
    }

    fun clearThumbnailCache() {
        memoryCache.evictAll()
        try {
            thumbCacheDir.listFiles()?.forEach { it.delete() }
        } catch (_: Exception) {
        }
    }

    fun getThumbnailCacheSizeBytes(): Long {
        return try {
            thumbCacheDir.listFiles()?.sumOf { it.length() } ?: 0L
        } catch (_: Exception) {
            0L
        }
    }

    /**
     * Opens an atomic output stream to save [item] into the system Gallery (`Pictures/<folder>`
     * or `Movies/<folder>`), automatically handling cleanup if download fails or is cancelled.
     */
    fun saveMediaToGallery(
        item: MediaItem,
        folderName: String,
        writer: (OutputStream) -> Unit
    ): Uri {
        val cleanFolder = folderName.trim().ifBlank { "MobileLink" }
            .replace(Regex("[\\\\/:*?\"<>|]"), "_")
        val fileName = item.safeFileName
        val mimeType = resolveMimeType(item)

        val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveViaMediaStore(item, cleanFolder, fileName, mimeType, writer)
        } else {
            saveViaLegacyExternalDir(item, cleanFolder, fileName, mimeType, writer)
        }
        savedUriMap[item.safeFileName.lowercase()] = uri
        savedUriMap[item.title.lowercase()] = uri
        return uri
    }

    private fun saveViaMediaStore(
        item: MediaItem,
        folderName: String,
        fileName: String,
        mimeType: String,
        writer: (OutputStream) -> Unit
    ): Uri {
        val resolver = appContext.contentResolver
        val collection = if (item.isVideo) {
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }
        val relativeDir = if (item.isVideo) {
            "${Environment.DIRECTORY_MOVIES}/$folderName"
        } else {
            "${Environment.DIRECTORY_PICTURES}/$folderName"
        }

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativeDir)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }

        val uri = resolver.insert(collection, values)
            ?: throw IOException("无法在系统相册中创建媒体条目: $fileName")

        try {
            resolver.openOutputStream(uri)?.use { out ->
                writer(out)
                out.flush()
            } ?: throw IOException("无法打开输出流: $uri")

            val doneValues = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }
            resolver.update(uri, doneValues, null, null)
            AppLogger.i("Storage", "已保存至系统相册: $relativeDir/$fileName")
            return uri
        } catch (e: Throwable) {
            try {
                resolver.delete(uri, null, null)
            } catch (_: Exception) {
            }
            throw e
        }
    }

    @Suppress("DEPRECATION")
    private fun saveViaLegacyExternalDir(
        item: MediaItem,
        folderName: String,
        fileName: String,
        mimeType: String,
        writer: (OutputStream) -> Unit
    ): Uri {
        val baseDir = Environment.getExternalStoragePublicDirectory(
            if (item.isVideo) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES
        )
        val dir = File(baseDir, folderName).apply { mkdirs() }
        val target = resolveUniqueFile(dir, fileName)
        try {
            FileOutputStream(target).use { out ->
                writer(out)
                out.flush()
            }
            MediaScannerConnection.scanFile(
                appContext,
                arrayOf(target.absolutePath),
                arrayOf(mimeType),
                null
            )
            AppLogger.i("Storage", "已保存文件: ${target.absolutePath}")
            return Uri.fromFile(target)
        } catch (e: Throwable) {
            if (target.exists()) target.delete()
            throw e
        }
    }

    private fun resolveUniqueFile(dir: File, fileName: String): File {
        var candidate = File(dir, fileName)
        if (!candidate.exists()) return candidate
        val dot = fileName.lastIndexOf('.')
        val base = if (dot > 0) fileName.substring(0, dot) else fileName
        val ext = if (dot > 0) fileName.substring(dot) else ""
        var index = 1
        while (candidate.exists()) {
            candidate = File(dir, "${base}_$index$ext")
            index++
        }
        return candidate
    }

    private fun resolveMimeType(item: MediaItem): String {
        val ext = item.fileExtension
        val guessed = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
        return guessed ?: if (item.isVideo) "video/mp4" else "image/jpeg"
    }

    private fun decodeSampledBitmap(
        bytes: ByteArray,
        maxEdge: Int,
        resolutionHint: String = ""
    ): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var inSampleSize = 1
            val longest = maxOf(bounds.outWidth, bounds.outHeight)
            while (longest / inSampleSize > maxEdge * 2) {
                inSampleSize *= 2
            }
            val opts = BitmapFactory.Options().apply {
                this.inSampleSize = inSampleSize
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
            applyExifOrientation(raw, bytes, resolutionHint)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Rotates portrait/sideways camera JPEGs upright using embedded EXIF Orientation
     * (e.g., Samsung NX1000 sets Orientation=6 -> +90° clockwise on portrait shots),
     * with a smart fallback to UPnP resolution metadata when a camera thumbnail strips EXIF.
     */
    private fun applyExifOrientation(
        bitmap: Bitmap,
        bytes: ByteArray,
        resolutionHint: String
    ): Bitmap {
        val orientation = try {
            android.media.ExifInterface(java.io.ByteArrayInputStream(bytes)).getAttributeInt(
                android.media.ExifInterface.TAG_ORIENTATION,
                android.media.ExifInterface.ORIENTATION_UNDEFINED
            )
        } catch (_: Exception) {
            android.media.ExifInterface.ORIENTATION_UNDEFINED
        }

        val matrix = android.graphics.Matrix()
        var needsTransform = true
        when (orientation) {
            android.media.ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            android.media.ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            android.media.ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            android.media.ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            android.media.ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            android.media.ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            android.media.ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            else -> {
                // Fallback: if thumbnail stripped EXIF Orientation, check UPnP resolution (e.g. 3648x5472)
                if (isPortraitResolution(resolutionHint) && bitmap.width > bitmap.height) {
                    matrix.postRotate(90f)
                } else {
                    needsTransform = false
                }
            }
        }

        if (!needsTransform) return bitmap
        return try {
            val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            if (rotated != bitmap) {
                bitmap.recycle()
            }
            rotated
        } catch (_: Exception) {
            bitmap
        }
    }

    private fun isPortraitResolution(resolution: String): Boolean {
        val parts = resolution.lowercase().split('x')
        if (parts.size != 2) return false
        val w = parts[0].trim().toIntOrNull() ?: return false
        val h = parts[1].trim().toIntOrNull() ?: return false
        return w in 1 until h
    }
}
