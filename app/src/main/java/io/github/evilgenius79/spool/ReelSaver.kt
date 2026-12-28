package io.github.evilgenius79.spool

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import java.net.MalformedURLException
import java.net.URL
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Saves the reel on screen to the phone's shared Movies/Spool folder, where the gallery
 * and file manager show it.
 *
 * Android 10 and newer only: there an app may add its own files to the media store with
 * no storage permission, so Spool still asks for nothing but the internet. Each file is
 * added as "pending", written, then released; a failed one is removed again. (Android's
 * DownloadManager was the other candidate; Android's own security guidance advises
 * against it.)
 */
class ReelSaver(
    context: Context,
    private val userAgent: () -> String,
    private val listener: Listener,
    private val worker: ExecutorService = Executors.newSingleThreadExecutor(),
) {
    interface Listener {
        /** [waiting] saves are queued or running; [fraction] is null while the size is unknown. */
        fun onSaveProgress(waiting: Int, fraction: Float?)
        fun onSaved(name: String, bytes: Long)
        fun onSaveFailed(reason: String)
    }

    enum class Start { STARTED, ALREADY_SAVED, ALREADY_SAVING, BAD_ADDRESS }

    private val resolver: ContentResolver = context.applicationContext.contentResolver
    private val main = Handler(Looper.getMainLooper())
    private val collection: Uri
        @RequiresApi(Build.VERSION_CODES.Q)
        get() = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    private val saving = HashSet<String>() // file names queued or running; main thread only

    @Volatile
    private var closed = false

    /** Main thread. [fileUrl] must already have passed [Links.isCastable]. */
    @RequiresApi(Build.VERSION_CODES.Q)
    fun save(fileUrl: String, id: String?): Start {
        val url = try {
            URL(fileUrl)
        } catch (e: MalformedURLException) {
            return Start.BAD_ADDRESS
        }
        val name = ReelFetch.fileName(id)
        if (name in saving) return Start.ALREADY_SAVING
        if (id != null && isSaved(name)) return Start.ALREADY_SAVED
        saving += name
        val agent = userAgent()
        listener.onSaveProgress(saving.size, null)
        worker.execute { run(url, name, agent) }
        return Start.STARTED
    }

    /** Lets a save that is under way finish, and reports nothing more. */
    fun close() {
        closed = true
        worker.shutdown()
    }

    /** Whether Spool has already put a file of this name in the media store. */
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun isSaved(name: String): Boolean = try {
        resolver.query(
            collection,
            arrayOf(MediaStore.Video.Media._ID),
            "${MediaStore.Video.Media.DISPLAY_NAME} = ?",
            arrayOf(name),
            null,
        )?.use { it.count > 0 } ?: false
    } catch (e: RuntimeException) {
        false
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun run(url: URL, name: String, agent: String) {
        var item: Uri? = null
        var lastShown = 0L
        val outcome = try {
            ReelFetch.copy(
                url = url,
                userAgent = agent,
                open = {
                    val values = ContentValues().apply {
                        put(MediaStore.Video.Media.DISPLAY_NAME, name)
                        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                        put(MediaStore.Video.Media.RELATIVE_PATH, FOLDER)
                        put(MediaStore.Video.Media.IS_PENDING, 1)
                    }
                    val created = resolver.insert(collection, values) ?: throw java.io.IOException("no media store entry")
                    item = created
                    resolver.openOutputStream(created) ?: throw java.io.IOException("no stream")
                },
                onProgress = { done, total ->
                    val now = System.currentTimeMillis()
                    if (total > 0 && now - lastShown >= PROGRESS_EVERY_MS) {
                        lastShown = now
                        val fraction = done.toFloat() / total
                        main.post { if (!closed) listener.onSaveProgress(saving.size, fraction) }
                    }
                },
            )
        } catch (e: RuntimeException) { // the media store refusing, a full disk
            ReelFetch.Outcome.Failed(ReelFetch.CANNOT_WRITE)
        }
        val uri = item
        val result = if (outcome is ReelFetch.Outcome.Done && uri != null) {
            try {
                val release = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                resolver.update(uri, release, null, null)
                outcome
            } catch (e: RuntimeException) {
                ReelFetch.Outcome.Failed(ReelFetch.CANNOT_WRITE)
            }
        } else {
            outcome
        }
        if (result is ReelFetch.Outcome.Failed && uri != null) {
            try {
                resolver.delete(uri, null, null)
            } catch (e: RuntimeException) {
                // Left pending; the media store clears abandoned pending files itself.
            }
        }
        main.post {
            saving -= name
            if (closed) return@post
            when (result) {
                is ReelFetch.Outcome.Done -> listener.onSaved(name, result.bytes)
                is ReelFetch.Outcome.Failed -> listener.onSaveFailed(result.reason)
            }
            listener.onSaveProgress(saving.size, null)
        }
    }

    companion object {
        /** Shown to the person in "Saved to …"; the media store wants it without a leading slash. */
        val FOLDER: String = Environment.DIRECTORY_MOVIES + "/Spool"
        private const val PROGRESS_EVERY_MS = 120L
    }
}
