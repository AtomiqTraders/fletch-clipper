package studio.fletch.clipper.render

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.LruCache
import android.util.Size
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

object ThumbnailHelper {
    private val cache = object : LruCache<String, Bitmap>(24) {}

    suspend fun loadFileThumbnail(file: File): Bitmap? = withContext(Dispatchers.IO) {
        val key = "file:${file.absolutePath}:${file.lastModified()}"
        cache.get(key)?.let { return@withContext it }

        val retriever = MediaMetadataRetriever()
        val bmp = try {
            retriever.setDataSource(file.absolutePath)
            val durMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            val candidatesUs = buildList {
                if (durMs > 10_000L) {
                    add((durMs * 0.15).toLong().coerceIn(3_000L, 45_000L) * 1000L)
                    add((durMs * 0.35).toLong().coerceIn(6_000L, 90_000L) * 1000L)
                } else if (durMs > 2_000L) {
                    add((durMs / 3L) * 1000L)
                }
                add(2_000_000L)
                add(1_000_000L)
                add(0L)
            }
            var fallback: Bitmap? = null
            var picked: Bitmap? = null
            for (us in candidatesUs) {
                val frame = retriever.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: continue
                if (fallback == null) fallback = frame
                if (!isMostlyBlack(frame)) {
                    picked = frame
                    break
                }
            }
            picked ?: fallback
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
        }
        val scaled = bmp?.let { scaleDown(it, 360) }
        if (scaled != null) cache.put(key, scaled)
        scaled
    }

    suspend fun loadUriThumbnail(context: Context, uri: Uri): Bitmap? = withContext(Dispatchers.IO) {
        val key = "uri:$uri"
        cache.get(key)?.let { return@withContext it }

        val bmp = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                context.contentResolver.loadThumbnail(uri, Size(360, 480), null)
            } else {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(context, uri)
                    retriever.getFrameAtTime(2_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                } finally {
                    runCatching { retriever.release() }
                }
            }
        } catch (_: Throwable) {
            null
        }
        val scaled = bmp?.let { scaleDown(it, 360) }
        if (scaled != null) cache.put(key, scaled)
        scaled
    }

    private fun isMostlyBlack(bmp: Bitmap): Boolean {
        val w = bmp.width.coerceAtLeast(1)
        val h = bmp.height.coerceAtLeast(1)
        var sum = 0L
        var count = 0
        for (gx in 1..6) {
            for (gy in 1..6) {
                val px = bmp.getPixel((w * gx) / 7, (h * gy) / 7)
                val lum = (Color.red(px) * 299 + Color.green(px) * 587 + Color.blue(px) * 114) / 1000
                sum += lum
                count++
            }
        }
        return count > 0 && (sum / count) < 16
    }

    private fun scaleDown(src: Bitmap, maxDim: Int): Bitmap {
        val w = src.width
        val h = src.height
        if (w <= maxDim && h <= maxDim) return src
        val ratio = maxDim.toFloat() / maxOf(w, h).toFloat()
        val nw = (w * ratio).toInt().coerceAtLeast(1)
        val nh = (h * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(src, nw, nh, true)
    }
}
