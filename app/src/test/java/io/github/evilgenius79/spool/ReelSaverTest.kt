package io.github.evilgenius79.spool

import android.app.Application
import android.content.ContentResolver
import android.net.Uri
import android.os.Looper
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.TimeUnit

/**
 * [ReelSaver] with Robolectric's stand-in media store: what is asked of the store and in
 * what order. Whether a real phone's gallery then shows the file is not tested here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReelSaverTest {

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val resolver: ContentResolver = app.contentResolver
    private val collection: Uri = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    private val video = ByteArray(200_000) { (it * 7).toByte() }
    private lateinit var server: HttpServer

    private val events = ArrayList<String>()
    private val listener = object : ReelSaver.Listener {
        override fun onSaveProgress(waiting: Int, fraction: Float?) {
            if (fraction == null) events += "waiting $waiting"
        }
        override fun onSaved(name: String, bytes: Long) { events += "saved $name $bytes" }
        override fun onSaveFailed(reason: String) { events += "failed $reason" }
    }

    /** Runs each save at once on the calling thread. */
    private val sameThread = object : AbstractExecutorService() {
        override fun execute(command: Runnable) = command.run()
        override fun shutdown() = Unit
        override fun shutdownNow(): MutableList<Runnable> = mutableListOf()
        override fun isShutdown() = false
        override fun isTerminated() = false
        override fun awaitTermination(timeout: Long, unit: TimeUnit) = true
    }

    @Before
    fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/reel.mp4") {
            it.responseHeaders.add("Content-Type", "video/mp4")
            it.sendResponseHeaders(200, video.size.toLong())
            it.responseBody.write(video)
            it.close()
        }
        server.createContext("/gone.mp4") { it.sendResponseHeaders(403, -1); it.close() }
        server.createContext("/short.mp4") {
            it.responseHeaders.add("Content-Type", "video/mp4")
            it.sendResponseHeaders(200, video.size.toLong())
            it.responseBody.write(video, 0, 500)
            it.close()
        }
        server.start()
    }

    @After
    fun stop() = server.stop(0)

    private fun address(path: String) = "http://127.0.0.1:${server.address.port}$path"
    private fun saver() = ReelSaver(app, { "TestAgent/1" }, listener, sameThread)
    private fun settle() = shadowOf(Looper.getMainLooper()).idle()

    @Test
    fun `a reel is added as pending in Movies-Spool, written, then released`() {
        val written = ByteArrayOutputStream()
        val item = Uri.parse("$collection/1") // the stand-in store numbers its entries from 1
        shadowOf(resolver).registerOutputStream(item, written)

        assertEquals(ReelSaver.Start.STARTED, saver().save(address("/reel.mp4"), "1234567890123456"))
        settle()

        val insert = shadowOf(resolver).insertStatements.single()
        assertEquals(collection, insert.uri)
        assertEquals("reel-1234567890123456.mp4", insert.contentValues.getAsString(MediaStore.Video.Media.DISPLAY_NAME))
        assertEquals("video/mp4", insert.contentValues.getAsString(MediaStore.Video.Media.MIME_TYPE))
        assertEquals("Movies/Spool", insert.contentValues.getAsString(MediaStore.Video.Media.RELATIVE_PATH))
        assertEquals(1, insert.contentValues.getAsInteger(MediaStore.Video.Media.IS_PENDING))
        assertArrayEquals(video, written.toByteArray())
        val update = shadowOf(resolver).updateStatements.single()
        assertEquals(item, update.uri)
        assertEquals(0, update.contentValues.getAsInteger(MediaStore.Video.Media.IS_PENDING))
        assertTrue(shadowOf(resolver).deleteStatements.isEmpty())
        assertEquals(listOf("waiting 1", "saved reel-1234567890123456.mp4 ${video.size}", "waiting 0"), events)
    }

    @Test
    fun `a refusal from the server makes no entry at all`() {
        assertEquals(ReelSaver.Start.STARTED, saver().save(address("/gone.mp4"), "1234567890123456"))
        settle()
        assertTrue(shadowOf(resolver).insertStatements.isEmpty())
        assertEquals(listOf("waiting 1", "failed server said 403", "waiting 0"), events)
    }

    @Test
    fun `a download that breaks off removes its half-written entry`() {
        assertEquals(ReelSaver.Start.STARTED, saver().save(address("/short.mp4"), "1234567890123456"))
        settle()
        assertEquals(1, shadowOf(resolver).insertStatements.size)
        assertTrue(shadowOf(resolver).updateStatements.isEmpty())
        assertEquals(Uri.parse("$collection/1"), shadowOf(resolver).deleteStatements.single().uri)
        assertEquals("failed", events[1].substringBefore(' '))
    }

    @Test
    fun `a reel already in the store is not fetched again`() {
        shadowOf(resolver).registerOutputStream(Uri.parse("$collection/1"), ByteArrayOutputStream())
        val saver = saver()
        assertEquals(ReelSaver.Start.STARTED, saver.save(address("/reel.mp4"), "1234567890123456"))
        settle()
        events.clear()

        assertEquals(ReelSaver.Start.ALREADY_SAVED, saver.save(address("/reel.mp4"), "1234567890123456"))
        settle()
        assertEquals(1, shadowOf(resolver).insertStatements.size)
        assertTrue(events.isEmpty())
        // A different reel still goes through.
        shadowOf(resolver).registerOutputStream(Uri.parse("$collection/2"), ByteArrayOutputStream())
        assertEquals(ReelSaver.Start.STARTED, saver.save(address("/reel.mp4"), "9999999999999999"))
    }

    @Test
    fun `an address that is no address is turned away`() {
        assertEquals(ReelSaver.Start.BAD_ADDRESS, saver().save("not an address", null))
        assertTrue(events.isEmpty())
    }
}
