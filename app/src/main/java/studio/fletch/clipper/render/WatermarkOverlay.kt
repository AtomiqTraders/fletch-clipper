package studio.fletch.clipper.render

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import androidx.media3.common.OverlaySettings
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.StaticOverlaySettings
import java.io.File

@UnstableApi
class WatermarkOverlay(
    private val config: ExportConfig,
    frameWidth: Int
) : BitmapOverlay() {

    private val bitmap: Bitmap

    init {
        bitmap = when (config.watermarkMode) {
            WatermarkMode.SPONSOR_PNG -> loadSponsorBitmap(config.sponsorLogoPath, frameWidth)
            WatermarkMode.HANDLE -> renderHandleBitmap(config.watermarkHandle, frameWidth)
            WatermarkMode.OFF -> Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        }
    }

    private fun loadSponsorBitmap(path: String?, frameWidth: Int): Bitmap {
        if (path.isNullOrBlank()) return Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        val file = File(path)
        if (!file.exists()) return Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        val decoded = BitmapFactory.decodeFile(file.absolutePath)
            ?: return Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        val maxW = (frameWidth * 0.28f).toInt().coerceAtLeast(120)
        val ratio = maxW.toFloat() / decoded.width.coerceAtLeast(1).toFloat()
        val targetW = maxW
        val targetH = (decoded.height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(decoded, targetW, targetH, true)
    }

    private fun renderHandleBitmap(rawHandle: String, frameWidth: Int): Bitmap {
        val text = rawHandle.trim().ifBlank { return Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888) }
        val display = if (text.startsWith("@")) text else "@$text"
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = frameWidth * 0.036f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            color = Color.argb(175, 255, 255, 255)
            setShadowLayer(4f, 1f, 2f, Color.argb(180, 0, 0, 0))
        }
        val textW = paint.measureText(display).toInt() + 28
        val fm = paint.fontMetrics
        val textH = (fm.descent - fm.ascent).toInt() + 20
        val bmp = Bitmap.createBitmap(textW.coerceAtLeast(40), textH.coerceAtLeast(24), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawText(display, 14f, -fm.ascent + 10f, paint)
        return bmp
    }

    override fun getBitmap(presentationTimeUs: Long): Bitmap = bitmap

    override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings {
        val isLeft = config.watermarkCorner == WatermarkCorner.TOP_LEFT
        return StaticOverlaySettings.Builder()
            .setBackgroundFrameAnchor(if (isLeft) -0.88f else 0.88f, 0.86f)
            .setOverlayFrameAnchor(if (isLeft) -1f else 1f, 1f)
            .build()
    }
}
