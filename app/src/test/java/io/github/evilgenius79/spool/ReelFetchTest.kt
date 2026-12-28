package io.github.evilgenius79.spool

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.URL
import java.util.Date
import java.util.TimeZone

/** [ReelFetch] against a real HTTP server on this machine. */
class ReelFetchTest {

    private lateinit var server: HttpServer
    private val video = ByteArray(300_000) { (it * 31).toByte() }
    private var seenAgent: String? = null
    private var seenCookie: String? = null

    @Before
    fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        fun route(path: String, answer: (HttpExchange) -> Unit) = server.createContext(path) { exchange ->
            seenAgent = exchange.requestHeaders.getFirst("User-Agent")
            seenCookie = exchange.requestHeaders.getFirst("Cookie")
            exchange.use(answer)
        }
        route("/reel.mp4") {
            it.responseHeaders.add("Content-Type", "video/mp4")
            it.sendResponseHeaders(200, video.size.toLong())
            it.responseBody.write(video)
        }
        route("/chunked.mp4") { // no length given
            it.responseHeaders.add("Content-Type", "video/mp4")
            it.sendResponseHeaders(200, 0)
            it.responseBody.write(video)
        }
        route("/page") {
            it.responseHeaders.add("Content-Type", "text/html; charset=utf-8")
            it.sendResponseHeaders(200, 5)
            it.responseBody.write("hello".toByteArray())
        }
        route("/gone") { it.sendResponseHeaders(403, -1) }
        route("/moved") {
            it.responseHeaders.add("Location", "/reel.mp4")
            it.sendResponseHeaders(302, -1)
        }
        route("/short.mp4") { // promises more than it sends
            it.responseHeaders.add("Content-Type", "video/mp4")
            it.sendResponseHeaders(200, video.size.toLong())
            it.responseBody.write(video, 0, 1000)
        }
        server.start()
    }

    @After
    fun stop() = server.stop(0)

    private fun url(path: String) = URL("http://127.0.0.1:${server.address.port}$path")

    private fun fetch(path: String, sink: OutputStream = ByteArrayOutputStream(), max: Long = ReelFetch.MAX_BYTES):
        Pair<ReelFetch.Outcome, Boolean> {
        var opened = false
        val outcome = ReelFetch.copy(url(path), "TestAgent/1", { opened = true; sink }, maxBytes = max)
        return outcome to opened
    }

    @Test
    fun `a video is copied whole, with the app's agent and no cookies`() {
        val sink = ByteArrayOutputStream()
        val progress = ArrayList<Pair<Long, Long>>()
        val outcome = ReelFetch.copy(url("/reel.mp4"), "TestAgent/1", { sink }, { done, total -> progress += done to total })
        assertEquals(ReelFetch.Outcome.Done(video.size.toLong()), outcome)
        assertArrayEquals(video, sink.toByteArray())
        assertEquals("TestAgent/1", seenAgent)
        assertEquals(null, seenCookie)
        assertEquals(video.size.toLong() to video.size.toLong(), progress.last())
        assertTrue(progress.zipWithNext().all { (a, b) -> a.first < b.first })
    }

    @Test
    fun `a video sent without a length is copied too`() {
        val sink = ByteArrayOutputStream()
        val (outcome, _) = fetch("/chunked.mp4", sink)
        assertEquals(ReelFetch.Outcome.Done(video.size.toLong()), outcome)
        assertArrayEquals(video, sink.toByteArray())
    }

    @Test
    fun `anything that is not a video is refused before a file is made`() {
        assertEquals(ReelFetch.Outcome.Failed("not a video file") to false, fetch("/page"))
        assertEquals(ReelFetch.Outcome.Failed("server said 403") to false, fetch("/gone"))
    }

    @Test
    fun `a redirect is not followed`() {
        assertEquals(ReelFetch.Outcome.Failed("server said 302") to false, fetch("/moved"))
    }

    @Test
    fun `a file over the limit is refused, by its stated length or as it arrives`() {
        assertEquals(ReelFetch.Outcome.Failed("file too large") to false, fetch("/reel.mp4", max = 1000))
        val (outcome, opened) = fetch("/chunked.mp4", max = 1000)
        assertEquals(ReelFetch.Outcome.Failed("file too large"), outcome)
        assertTrue(opened)
    }

    @Test
    fun `a download that stops early is a failure`() {
        val (outcome, _) = fetch("/short.mp4")
        assertTrue(outcome is ReelFetch.Outcome.Failed)
    }

    @Test
    fun `a file that cannot be written is reported as that`() {
        val full = object : OutputStream() {
            override fun write(b: Int) = throw IOException("disk full")
        }
        assertEquals(ReelFetch.Outcome.Failed(ReelFetch.CANNOT_WRITE), fetch("/reel.mp4", full).first)
        val refused = ReelFetch.copy(url("/reel.mp4"), "TestAgent/1", { throw IOException("no entry") })
        assertEquals(ReelFetch.Outcome.Failed(ReelFetch.CANNOT_WRITE), refused)
    }

    @Test
    fun `no server at all is a failure, not a crash`() {
        val port = server.address.port
        server.stop(0)
        val outcome = ReelFetch.copy(URL("http://127.0.0.1:$port/reel.mp4"), "TestAgent/1", { ByteArrayOutputStream() })
        assertTrue(outcome is ReelFetch.Outcome.Failed)
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0) // for stop()
    }

    @Test
    fun `files are named after the reel's id, or the clock when there is none`() {
        val utc = TimeZone.getTimeZone("UTC")
        assertEquals("reel-1234567890123456.mp4", ReelFetch.fileName("1234567890123456"))
        val at = Date(1_798_480_800_000L) // 2026-12-28 18:00:00 UTC
        assertEquals("reel-20261228-180000.mp4", ReelFetch.fileName(null, at, utc))
        assertEquals("reel-20261228-180000.mp4", ReelFetch.fileName("", at, utc))
        // Nothing but digits goes into a file name.
        assertEquals("reel-20261228-180000.mp4", ReelFetch.fileName("../../etc/passwd", at, utc))
        assertEquals("reel-20261228-180000.mp4", ReelFetch.fileName("12345678901234567890123456789", at, utc))
        assertFalse(ReelFetch.fileName("12 34").contains(' '))
    }
}
