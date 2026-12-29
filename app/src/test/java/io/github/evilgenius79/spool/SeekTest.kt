package io.github.evilgenius79.spool

import android.app.Application
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The seek bar: which touches become a scrub, and what the line shows. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SeekTest {

    private val app: Application = ApplicationProvider.getApplicationContext()
    private lateinit var layout: SeekLayout
    private lateinit var page: RecordingView
    private lateinit var strip: SeekStrip
    private val seeks = ArrayList<Pair<Float, Boolean>>()

    /** Stands in for the WebView: takes every touch and remembers what it was given. */
    private class RecordingView(context: android.content.Context) : View(context) {
        val actions = ArrayList<Int>()
        override fun onTouchEvent(event: MotionEvent): Boolean {
            actions += event.actionMasked
            return true
        }
    }

    @Before
    fun build() {
        app.setTheme(R.style.Theme_Spool)
        layout = SeekLayout(app)
        page = RecordingView(app)
        strip = SeekStrip(app)
        layout.addView(page, 400, 800)
        layout.strip = strip
        layout.listener = object : SeekLayout.Listener {
            override fun onSeek(fraction: Float, last: Boolean) { seeks += fraction to last }
        }
        layout.measure(
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY),
        )
        layout.layout(0, 0, 400, 800)
        layout.seekEnabled = true
        strip.report(position = 5f, duration = 20f, playing = false, rate = 1f)
    }

    private fun touch(action: Int, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, action, x, y, 0)
        layout.dispatchTouchEvent(event)
        event.recycle()
    }

    private fun drag(fromX: Float, fromY: Float, toX: Float, toY: Float, steps: Int = 8) {
        touch(MotionEvent.ACTION_DOWN, fromX, fromY)
        for (i in 1..steps) {
            touch(MotionEvent.ACTION_MOVE, fromX + (toX - fromX) * i / steps, fromY + (toY - fromY) * i / steps)
        }
        touch(MotionEvent.ACTION_UP, toX, toY)
    }

    @Test
    fun `a sideways drag along the bottom scrubs, and the page is told its touch is over`() {
        drag(100f, 790f, 300f, 785f)
        assertTrue(seeks.isNotEmpty())
        assertEquals(0.75f to true, seeks.last()) // the finger lifted three quarters of the way across
        assertTrue(seeks.dropLast(1).all { !it.second })
        assertEquals(MotionEvent.ACTION_DOWN, page.actions.first())
        assertEquals(MotionEvent.ACTION_CANCEL, page.actions.last())
        assertFalse(MotionEvent.ACTION_UP in page.actions)
        assertFalse(layout.isSeeking)
        // The line shows the new place straight away.
        assertEquals(0.75f, strip.fraction(), 0.001f)
    }

    @Test
    fun `a swipe up from the bottom edge is the page's, untouched`() {
        drag(200f, 790f, 215f, 400f)
        assertTrue(seeks.isEmpty())
        assertEquals(MotionEvent.ACTION_UP, page.actions.last())
        assertFalse(MotionEvent.ACTION_CANCEL in page.actions)
    }

    @Test
    fun `a tap on the bottom edge is the page's too`() {
        touch(MotionEvent.ACTION_DOWN, 200f, 790f)
        touch(MotionEvent.ACTION_UP, 201f, 790f)
        assertTrue(seeks.isEmpty())
        assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP), page.actions)
    }

    @Test
    fun `a sideways drag higher up the screen does nothing`() {
        drag(100f, 400f, 300f, 400f)
        assertTrue(seeks.isEmpty())
        assertEquals(MotionEvent.ACTION_UP, page.actions.last())
    }

    @Test
    fun `a diagonal drag is not taken for a scrub`() {
        drag(100f, 790f, 220f, 690f)
        assertTrue(seeks.isEmpty())
    }

    @Test
    fun `with no reel or the bar switched off nothing scrubs`() {
        layout.seekEnabled = false
        drag(100f, 790f, 300f, 790f)
        assertTrue(seeks.isEmpty())
        assertEquals(MotionEvent.ACTION_UP, page.actions.last())
    }

    @Test
    fun `the drag is measured inside the screen's padding`() {
        layout.setPadding(0, 40, 0, 60) // status bar above, navigation bar below
        layout.measure(
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY),
        )
        layout.layout(0, 0, 400, 800)
        drag(100f, 735f, 200f, 735f) // just above the navigation bar
        assertEquals(0.5f to true, seeks.last())
        seeks.clear()
        drag(100f, 640f, 200f, 640f) // well above the strip
        assertTrue(seeks.isEmpty())
    }

    @Test
    fun `the line runs on by the clock between reports, and stands still when paused`() {
        var now = 1_000L
        strip.clock = { now }
        strip.report(position = 5f, duration = 20f, playing = true, rate = 1f)
        assertEquals(0.25f, strip.fraction(), 0.001f)
        now += 2_000
        assertEquals(0.35f, strip.fraction(), 0.001f)
        now += 60_000
        assertEquals(1f, strip.fraction(), 0.001f) // never past the end
        strip.report(position = 5f, duration = 20f, playing = false, rate = 1f)
        now += 5_000
        assertEquals(0.25f, strip.fraction(), 0.001f)
    }

    @Test
    fun `nonsense from the page is not drawn`() {
        strip.report(Float.NaN, Float.POSITIVE_INFINITY, playing = true, rate = Float.NaN)
        assertFalse(strip.hasReel)
        assertEquals(0f, strip.fraction(), 0f)
        strip.report(position = 99f, duration = 10f, playing = false, rate = -3f)
        assertEquals(1f, strip.fraction(), 0f)
        strip.report(position = 0f, duration = 0f, playing = false, rate = 1f)
        assertFalse(strip.hasReel)
    }

    @Test
    fun `times read as minutes and seconds`() {
        assertEquals("0:00", SeekStrip.clockTime(0f))
        assertEquals("0:07", SeekStrip.clockTime(7.9f))
        assertEquals("1:15", SeekStrip.clockTime(75.4f))
        assertEquals("0:00", SeekStrip.clockTime(Float.NaN))
    }

    @Test
    fun `the seek command is plain numbers whatever the phone's language`() {
        java.util.Locale.setDefault(java.util.Locale.GERMANY) // decimal comma
        assertEquals("window.__spool&&window.__spool.seek(0.2500)", PageScript.seek(0.25f))
        assertEquals("window.__spool&&window.__spool.seek(1.0000)", PageScript.seek(7f))
        assertEquals("window.__spool&&window.__spool.seek(0.0000)", PageScript.seek(-1f))
        java.util.Locale.setDefault(java.util.Locale.US)
    }

    @Test
    fun `while there is a reel the strip's ends are kept from the back gesture`() {
        assertEquals(listOf(android.graphics.Rect(0, 800 - layout.zonePx, 400, 800)), layout.systemGestureExclusionRects)
        layout.seekEnabled = false
        assertTrue(layout.systemGestureExclusionRects.isEmpty())
    }
}
