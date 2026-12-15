package com.samsungimaging.mobilelink.network

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import com.samsungimaging.mobilelink.model.CameraDevice
import com.samsungimaging.mobilelink.model.MediaItem

/**
 * Generates realistic demo camera metadata & crisp gradient sample photos so users can
 * explore and test the FlClash-style Material 3 gallery, zoom viewer, and MediaStore export
 * even when no physical Samsung camera is powered on nearby.
 */
object DemoCameraData {

    fun createDemoDevice(): CameraDevice = CameraDevice(
        friendlyName = "Samsung NX210 (演示模式)",
        modelName = "NX210",
        manufacturer = "Samsung Electronics",
        udn = "uuid:samsung-dsc-nx210-demo",
        locationUrl = "http://192.168.101.1:7676/smp_2_",
        host = "192.168.101.1",
        port = 7676,
        contentDirectoryControlUrl = "http://192.168.101.1:7676/smp_4_",
        isDemo = true
    )

    fun createDemoItems(): List<MediaItem> {
        val specs = listOf(
            Triple("SAM_0412.JPG", false, 4_820_412L),
            Triple("SAM_0413.JPG", false, 5_340_128L),
            Triple("SAM_0414.MP4", true, 28_910_540L),
            Triple("SAM_0415.JPG", false, 3_912_880L),
            Triple("SAM_0416.JPG", false, 6_102_334L),
            Triple("SAM_0417.JPG", false, 4_450_210L),
            Triple("SAM_0418.MP4", true, 41_205_000L),
            Triple("SAM_0419.JPG", false, 5_188_900L),
            Triple("SAM_0420.JPG", false, 4_770_120L),
            Triple("SAM_0421.JPG", false, 3_620_440L),
            Triple("SAM_0422.JPG", false, 5_891_200L),
            Triple("SAM_0423.JPG", false, 4_290_810L)
        )
        return specs.mapIndexed { idx, (name, isVideo, size) ->
            MediaItem(
                id = "demo_$idx",
                title = name,
                date = "2026-12-${14 - (idx / 4)} 1${idx % 9}:2${idx % 6}:00",
                album = "100PHOTO",
                isVideo = isVideo,
                sizeBytes = size,
                resolution = if (isVideo) "1920x1080" else "5472x3648",
                originalUrl = "demo://original/$idx",
                mediumUrl = if (isVideo) "" else "demo://medium/$idx",
                mediumSizeBytes = if (isVideo) 0L else 420_000L,
                thumbUrl = "demo://thumb/$idx",
                protocolInfo = if (isVideo) "http-get:*:video/mp4:*" else "http-get:*:image/jpeg:DLNA.ORG_PN=JPEG_LRG",
                demoSeed = idx
            )
        }
    }

    private val palettes = listOf(
        intArrayOf(0xFF1A73E8.toInt(), 0xFF64B5F6.toInt()),
        intArrayOf(0xFF00796B.toInt(), 0xFF80CBC4.toInt()),
        intArrayOf(0xFF3949AB.toInt(), 0xFF9FA8DA.toInt()),
        intArrayOf(0xFFE65100.toInt(), 0xFFFFB74D.toInt()),
        intArrayOf(0xFFAD1457.toInt(), 0xFFF48FB1.toInt()),
        intArrayOf(0xFF2E7D32.toInt(), 0xFFA5D6A7.toInt())
    )

    fun renderDemoBitmap(seed: Int, width: Int = 480, height: Int = 360): Bitmap {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val colors = palettes[seed % palettes.size]
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, width.toFloat(), height.toFloat(),
                colors[0], colors[1], Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

        // Subtle geometric photography motif (sun + mountain horizon)
        val sunPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x55FFFFFF
        }
        canvas.drawCircle(width * (0.28f + (seed % 4) * 0.14f), height * 0.30f, width * 0.11f, sunPaint)

        val hillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x33000000
        }
        canvas.drawCircle(width * 0.25f, height * 1.15f, width * 0.58f, hillPaint)
        canvas.drawCircle(width * 0.80f, height * 1.12f, width * 0.50f, hillPaint)
        return bmp
    }
}
