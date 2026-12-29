package com.capsule.recorder

import android.content.ContentValues
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import org.json.JSONArray
import java.io.File

data class RecordingItem(
    val uri: Uri,
    val name: String,
    val sizeBytes: Long,
    val durationMs: Long
)

/**
 * Recordings live in the public Movies/Screen Recorder folder, so Gallery and Files see them.
 * The app keeps its own list of URIs, so it needs no storage permission.
 */
object Recordings {
    private const val PREFS = "recordings_index"
    private const val KEY = "uris"
    private const val ALBUM = "Screen Recorder"
    private val RELATIVE_PATH = Environment.DIRECTORY_MOVIES + "/" + ALBUM
    private const val MIME = "video/mp4"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun listUris(context: Context): MutableList<String> {
        val raw = prefs(context).getString(KEY, "[]") ?: "[]"
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: JSONArray()
        val out = ArrayList<String>()
        for (i in 0 until arr.length()) {
            val s = arr.optString(i)
            if (s.isNotEmpty()) out.add(s)
        }
        return out
    }

    private fun saveUris(context: Context, list: List<String>) {
        prefs(context).edit().putString(KEY, JSONArray(list).toString()).apply()
    }

    /** Adds a finished recording to the top of the app list. */
    fun register(context: Context, uri: Uri) {
        val list = listUris(context)
        list.remove(uri.toString())
        list.add(0, uri.toString())
        saveUris(context, list)
    }

    private fun unregister(context: Context, uri: Uri) {
        val list = listUris(context)
        list.remove(uri.toString())
        saveUris(context, list)
    }

    /** Creates an empty, hidden MediaStore entry. Call publish() when writing is done. */
    fun createPending(context: Context, name: String): Uri? {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, MIME)
            put(MediaStore.Video.Media.RELATIVE_PATH, RELATIVE_PATH)
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        return runCatching {
            context.contentResolver.insert(
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values
            )
        }.getOrNull()
    }

    fun openFd(context: Context, uri: Uri): ParcelFileDescriptor? =
        runCatching { context.contentResolver.openFileDescriptor(uri, "rw") }.getOrNull()

    fun publish(context: Context, uri: Uri): Boolean {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.IS_PENDING, 0)
        }
        return runCatching {
            context.contentResolver.update(uri, values, null, null) > 0
        }.getOrDefault(false)
    }

    fun delete(context: Context, uri: Uri): Boolean {
        unregister(context, uri)
        return runCatching { context.contentResolver.delete(uri, null, null) > 0 }.getOrDefault(false)
    }

    fun sizeOf(context: Context, uri: Uri): Long {
        var size = -1L
        runCatching {
            context.contentResolver.query(
                uri, arrayOf(MediaStore.Video.Media.SIZE), null, null, null
            )?.use { c ->
                if (c.moveToFirst()) size = c.getLong(0)
            }
        }
        return size
    }

    /** Copies a private file into the public Movies album and registers it. */
    fun importFile(context: Context, file: File, name: String): Uri? {
        val uri = createPending(context, name) ?: return null
        val ok = runCatching {
            context.contentResolver.openOutputStream(uri)?.use { out ->
                file.inputStream().use { input -> input.copyTo(out, 256 * 1024) }
            } ?: throw IllegalStateException("No output stream")
            if (!publish(context, uri)) throw IllegalStateException("Could not publish")
        }.isSuccess
        if (!ok) {
            runCatching { context.contentResolver.delete(uri, null, null) }
            return null
        }
        register(context, uri)
        return uri
    }

    fun load(context: Context): List<RecordingItem> {
        migrateOldFiles(context)
        val result = ArrayList<RecordingItem>()
        val kept = ArrayList<String>()
        for (s in listUris(context)) {
            val uri = Uri.parse(s)
            val info = queryInfo(context, uri) ?: continue
            kept.add(s)
            result.add(info)
        }
        if (kept.size != listUris(context).size) saveUris(context, kept)
        return result
    }

    private fun queryInfo(context: Context, uri: Uri): RecordingItem? {
        var name: String? = null
        var size = 0L
        var duration = 0L
        runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(
                    MediaStore.Video.Media.DISPLAY_NAME,
                    MediaStore.Video.Media.SIZE,
                    MediaStore.Video.Media.DURATION
                ),
                null, null, null
            )?.use { c ->
                if (c.moveToFirst()) {
                    name = c.getString(0)
                    size = c.getLong(1)
                    duration = c.getLong(2)
                }
            }
        }
        if (name == null) return null
        if (duration <= 0L) duration = readDuration(context, uri)
        return RecordingItem(uri, name ?: "Recording", size.coerceAtLeast(0L), duration)
    }

    private fun readDuration(context: Context, uri: Uri): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (t: Throwable) {
            0L
        } finally {
            runCatching { retriever.release() }
        }
    }

    /** Moves recordings saved by older app versions out of the private folder. */
    private fun migrateOldFiles(context: Context) {
        val dir = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: return
        val files = dir.listFiles { f ->
            f.isFile && f.extension.equals("mp4", ignoreCase = true)
        } ?: return
        for (f in files) {
            if (importFile(context, f, f.name) != null) {
                runCatching { f.delete() }
            }
        }
    }
}
