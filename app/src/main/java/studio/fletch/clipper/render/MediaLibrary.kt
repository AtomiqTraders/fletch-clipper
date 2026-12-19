package studio.fletch.clipper.render

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

object MediaLibrary {

    fun gameplayDir(context: Context): File =
        File(context.filesDir, "gameplay").apply { mkdirs() }

    fun sponsorDir(context: Context): File =
        File(context.filesDir, "sponsors").apply { mkdirs() }

    fun copySponsorLogo(context: Context, sourceUri: Uri): File {
        val outFile = File(sponsorDir(context), "sponsor_logo.png")
        context.contentResolver.openInputStream(sourceUri)?.use { input ->
            FileOutputStream(outFile).use { output -> input.copyTo(output) }
        } ?: throw IllegalStateException("Could not read selected logo image.")
        return outFile
    }

    fun getVideoDurationSec(file: File): Double {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val ms = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            ms / 1000.0
        } catch (_: Throwable) {
            0.0
        } finally {
            runCatching { retriever.release() }
        }
    }

    fun listGameplayAssets(context: Context): List<GameplayAsset> {
        val dir = gameplayDir(context)
        return dir.listFiles()
            ?.filter { it.isFile && it.length() > 0L && it.extension.lowercase() == "mp4" }
            ?.sortedByDescending { it.lastModified() }
            ?.map { f ->
                GameplayAsset(
                    file = f,
                    title = f.nameWithoutExtension.replace('_', ' '),
                    durationSec = getVideoDurationSec(f),
                    sizeMb = f.length() / (1024.0 * 1024.0)
                )
            }
            ?: emptyList()
    }

    fun deleteGameplayAsset(file: File): Boolean = runCatching { file.delete() }.getOrDefault(false)

    fun saveMp4ToGallery(context: Context, sourceMp4: File, fileName: String): Uri {
        val safeName = if (fileName.endsWith(".mp4")) fileName else "$fileName.mp4"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, safeName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/Fletch")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Failed to create MediaStore entry in Movies/Fletch.")

            resolver.openOutputStream(uri)?.use { out ->
                FileInputStream(sourceMp4).use { inp -> inp.copyTo(out) }
            } ?: throw IllegalStateException("Failed to write exported MP4 to Movies/Fletch.")

            val done = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
            return uri
        } else {
            @Suppress("DEPRECATION")
            val moviesDir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
                "Fletch"
            ).apply { mkdirs() }
            val dest = File(moviesDir, safeName)
            sourceMp4.copyTo(dest, overwrite = true)
            return Uri.fromFile(dest)
        }
    }

    fun listExportedClips(context: Context): List<ExportedClip> {
        val results = mutableListOf<ExportedClip>()
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.DATE_ADDED
        )
        val selection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            "${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?"
        } else {
            "${MediaStore.Video.Media.DATA} LIKE ?"
        }
        val selectionArgs = arrayOf("%Movies/Fletch%")
        val sortOrder = "${MediaStore.Video.Media.DATE_ADDED} DESC"

        runCatching {
            context.contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                sortOrder
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val uri = ContentUris.withAppendedId(
                        MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                        id
                    )
                    results.add(
                        ExportedClip(
                            id = id,
                            displayName = cursor.getString(nameCol) ?: "clip.mp4",
                            uri = uri,
                            sizeMb = cursor.getLong(sizeCol) / (1024.0 * 1024.0),
                            dateAddedSec = cursor.getLong(dateCol)
                        )
                    )
                }
            }
        }
        return results
    }
}
