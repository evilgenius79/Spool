package io.github.evilgenius79.spool

import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Fetches a reel's video file. Plain Java networking, no Android, so it can be tested on
 * the JVM against a local server.
 *
 * The file is the one the page itself plays or names (see `current()` in spool.js): one
 * MP4 with picture and sound, served by Facebook's CDN to anyone holding the signed
 * address, with no cookies (checked 28 December 2026 on both Facebook players: H.264
 * 720x1280 with AAC sound, 6.6 MB for 25 seconds). No cookies are sent here either.
 */
object ReelFetch {

    /** Far above any reel; a guard against being fed something that never ends. */
    const val MAX_BYTES = 400L * 1024 * 1024

    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000
    const val CANNOT_WRITE = "could not write the file"

    sealed interface Outcome {
        data class Done(val bytes: Long) : Outcome

        /** [reason] is a short fixed phrase fit for the log and for a toast. */
        data class Failed(val reason: String) : Outcome
    }

    /** `reel-<id>.mp4`, or a name from the clock when the page gave no usable id. */
    fun fileName(id: String?, now: Date = Date(), zone: TimeZone = TimeZone.getDefault()): String {
        if (id != null && id.length in 5..24 && id.all { it in '0'..'9' }) return "reel-$id.mp4"
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).apply { timeZone = zone }.format(now)
        return "reel-$stamp.mp4"
    }

    /**
     * Copies the file at [url] into the stream [open] returns. [open] is called only once
     * the server has answered with a video, so nothing is created for a refusal.
     * [onProgress] gets bytes so far and the total (-1 if the server did not say).
     */
    fun copy(
        url: URL,
        userAgent: String,
        open: () -> OutputStream,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
        maxBytes: Long = MAX_BYTES,
    ): Outcome {
        val connection = try {
            url.openConnection() as HttpURLConnection
        } catch (e: IOException) {
            return Outcome.Failed("no connection")
        }
        try {
            connection.instanceFollowRedirects = false // stay on the host that was checked
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.setRequestProperty("User-Agent", userAgent)
            connection.setRequestProperty("Accept-Encoding", "identity")
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) return Outcome.Failed("server said $code")
            val type = connection.contentType.orEmpty().lowercase(Locale.US)
            if (!type.startsWith("video/")) return Outcome.Failed("not a video file")
            val total = connection.contentLengthLong
            if (total > maxBytes) return Outcome.Failed("file too large")

            var done = 0L
            val output = try {
                open()
            } catch (e: IOException) {
                return Outcome.Failed(CANNOT_WRITE)
            }
            output.use {
                connection.inputStream.use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        done += read
                        if (done > maxBytes) return Outcome.Failed("file too large")
                        try {
                            output.write(buffer, 0, read)
                        } catch (e: IOException) {
                            return Outcome.Failed(CANNOT_WRITE)
                        }
                        onProgress(done, total)
                    }
                }
            }
            if (done == 0L) return Outcome.Failed("empty file")
            if (total >= 0 && done != total) return Outcome.Failed("download cut short")
            return Outcome.Done(done)
        } catch (e: IOException) {
            return Outcome.Failed("connection lost")
        } finally {
            connection.disconnect()
        }
    }
}
