package studio.fletch.clipper.render

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

object ThumbnailHelper {
    private val cache = object : LruCache<String, Bitmap>(24) {}

    suspend fun loadFileThumbnail(file: File): Bitmap? = withContext(Dispatchers.IO) {
        val key = "file:${file.absolutePath}:${file.lastModified()}"
        cache.get(key)?.let { return@withContext it }

        val retriever = MediaMetadataRetriever()
        val bmp = try {
            retriever.setDataSource(file.absolutePath)
            retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.getFrameAtTime(0L)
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
                    retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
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

    fun saveCoverThumbnailToGallery(context: Context, mp4File: File, baseName: String): Uri? {
        val retriever = MediaMetadataRetriever()
        val frame = try {
            retriever.setDataSource(mp4File.absolutePath)
            retriever.getFrameAtTime(1_500_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.getFrameAtTime(500_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.getFrameAtTime(0L)
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
        } ?: return null

        val safeJpg = "${baseName.removeSuffix(".mp4")}_cover.jpg"
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, safeJpg)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Fletch")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
                resolver.openOutputStream(uri)?.use { out ->
                    frame.compress(Bitmap.CompressFormat.JPEG, 92, out)
                }
                val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                resolver.update(uri, done, null, null)
                uri
            } else {
                @Suppress("DEPRECATION")
                val dir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                    "Fletch"
                ).apply { mkdirs() }
                val dest = File(dir, safeJpg)
                FileOutputStream(dest).use { out ->
                    frame.compress(Bitmap.CompressFormat.JPEG, 92, out)
                }
                Uri.fromFile(dest)
            }
        } catch (_: Throwable) {
            null
        }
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
