package com.saschl.cameragps.debug

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import androidx.compose.ui.graphics.asImageBitmap
import com.sasch.cameragps.sharednew.remote.wifi.VirtualPhotoLibrary
import com.sasch.cameragps.sharednew.remote.wifi.WifiCameraPhoto
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class PhotoLibrarySize(val days: Int, val perDay: Int) {
    Off(0, 0), Small(3, 12), Large(14, 80),
}

internal class GeneratedPhotoLibrary(camera: VirtualCamera) : VirtualPhotoLibrary {
    override val cameraName = camera.name
    override val phaseDelayMs = camera.latencyMs.toLong().coerceIn(350, 2_000)
    private val colorOffset = camera.id % 360
    private val size = camera.photos
    override val photos = List(size.days * size.perDay) { index ->
        val number = index + 1
        val date = LocalDate.of(2026, 1, 14).minusDays((index / size.perDay).toLong())
        val minute = (59 - index % size.perDay / 2).toString().padStart(2, '0')
        val second = (59 - (index % size.perDay % 2)).toString()
        val (width, height) = when (index % 3) {
            0 -> 1200 to 800
            1 -> 800 to 1200
            else -> 1000 to 1000
        }
        WifiCameraPhoto(
            handle = number.toLong(),
            filename = "VIRTUAL_${number.toString().padStart(4, '0')}.jpg",
            size = 0,
            mimeType = "image/jpeg",
            capturedAt = "${date}T12:$minute:$second",
            downloadable = false,
            width = width,
            height = height,
        )
    }

    override suspend fun image(handle: Long, preview: Boolean) = withContext(Dispatchers.Default) {
        if (handle !in 1L..photos.size.toLong()) return@withContext null
        val photo = photos[handle.toInt() - 1]
        val scale = if (preview) 1 else 5
        val width = checkNotNull(photo.width) / scale
        val height = checkNotNull(photo.height) / scale
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val hue = ((handle * 47 + colorOffset) % 360).toFloat()
        val start = Color.HSVToColor(floatArrayOf(hue, 0.72f, 0.55f))
        val end = Color.HSVToColor(floatArrayOf((hue + 55f) % 360f, 0.62f, 0.9f))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, 0f, width.toFloat(), height.toFloat(), start, end, Shader.TileMode.CLAMP)
        }
        canvas.drawPaint(paint)
        paint.apply {
            shader = null
            color = Color.WHITE
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
            textSize = minOf(width, height) * 0.18f
            setShadowLayer(textSize * 0.08f, 0f, 0f, Color.BLACK)
        }
        canvas.drawText("#$handle", width / 2f, (height - paint.ascent() - paint.descent()) / 2f, paint)
        bitmap.asImageBitmap()
    }
}
