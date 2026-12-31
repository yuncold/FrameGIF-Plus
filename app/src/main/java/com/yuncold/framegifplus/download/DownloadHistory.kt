package com.yuncold.framegifplus.download

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import androidx.core.content.edit
import androidx.core.net.toUri
import com.yuncold.framegifplus.queue.ConversionQueue
import org.json.JSONObject

internal data class SavedDownload(
    val uri: Uri,
    val title: String,
    val filename: String,
    val mime: String,
    val bytes: Long,
    val width: Int,
    val height: Int,
    val durationMs: Long,
    val savedAt: Long,
) {
    val id get() = uri.toString()

    fun encode(): String = JSONObject().put("title", title).put("name", filename).put("mime", mime)
        .put("size", bytes).put("width", width).put("height", height)
        .put("duration", durationMs).put("saved", savedAt).toString()
}

internal class DownloadHistory(private val app: Context) {
    private val preferences by lazy { app.getSharedPreferences("saved-downloads", Context.MODE_PRIVATE) }

    suspend fun load(): List<SavedDownload> {
        if (!preferences.getBoolean("migrated", false)) {
            runCatching {
                val works = ConversionQueue.get(app).exportedUris()
                val originals = previousDownloads(works)
                preferences.edit {
                    for (item in originals) {
                        if (!preferences.contains(item.id)) putString(item.id, item.encode())
                    }
                    putBoolean("migrated", true)
                }
            }
        }
        return preferences.all.mapNotNull { (key, data) ->
            if (!key.startsWith("content://media/") || data !is String) return@mapNotNull null
            runCatching {
                val meta = JSONObject(data)
                SavedDownload(key.toUri(), meta.getString("title"), meta.getString("name"), meta.getString("mime"),
                    meta.getLong("size"), meta.getInt("width"), meta.getInt("height"),
                    meta.getLong("duration"), meta.getLong("saved"))
            }.getOrNull()
        }.sortedByDescending { it.savedAt }
    }

    fun add(item: SavedDownload) = preferences.edit { putString(item.id, item.encode()) }

    fun remove(item: SavedDownload) = preferences.edit { remove(item.id) }

    private fun previousDownloads(works: Set<Uri>): List<SavedDownload> = buildList {
        val volume = MediaStore.VOLUME_EXTERNAL_PRIMARY
        val collections = mapOf(
            MediaStore.Video.Media.getContentUri(volume) to "Movies/FrameGIF-Plus/",
            MediaStore.Images.Media.getContentUri(volume) to "Pictures/FrameGIF-Plus/",
        )
        val columns = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.WIDTH,
            MediaStore.MediaColumns.HEIGHT, MediaStore.MediaColumns.DATE_ADDED)
        val selection = "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND ${MediaStore.MediaColumns.OWNER_PACKAGE_NAME}=? AND " +
            "${MediaStore.MediaColumns.IS_PENDING}=0"
        for ((collection, folder) in collections) {
            val args = arrayOf(folder, app.packageName)
            val video = folder.startsWith("Movies/")
            val projection = if (video) columns + MediaStore.MediaColumns.DURATION else columns
            checkNotNull(app.contentResolver.query(collection, projection, selection, args, null)).use { cursor ->
                while (cursor.moveToNext()) {
                    val uri = ContentUris.withAppendedId(collection, cursor.getLong(0))
                    val name = cursor.getString(1) ?: continue
                    val mime = cursor.getString(2) ?: continue
                    val title = originalTitle(name, mime) ?: continue
                    if (uri in works || cursor.getLong(3) <= 0) continue
                    add(SavedDownload(uri, title, name, mime, cursor.getLong(3), cursor.getInt(4), cursor.getInt(5),
                        if (video) cursor.getLong(7) else 0L, cursor.getLong(6) * 1000L))
                }
            }
        }
    }
}

private val generatedName = Regex("""(.+)_[0-9a-f]{8}-[0-9a-f]{3}\.[a-z0-9]+""")

internal fun originalTitle(name: String, mime: String): String? {
    if (!mime.startsWith("video/") && mime != "image/gif") return null
    return generatedName.matchEntire(name)?.groupValues?.get(1)
}
