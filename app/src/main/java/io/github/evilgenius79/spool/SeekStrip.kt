package io.github.evilgenius79.spool

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import java.util.Locale

/**
 * The thin line along the bottom of the screen showing how far through the reel
 * playback is. It only draws; the dragging is [SeekLayout]'s business, so that taps
 * and upward swipes that start on the line still reach the page.
 *
 * The page reports the position a few times a second (see "seek bar" in spool.js);
 * between reports the line moves on by the clock, so it runs smoothly.
 */
class SeekStrip @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val density = resources.displayMetrics.density
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x55FFFFFF }
    private val done = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.accent)
    }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        textSize = 14 * resources.displayMetrics.scaledDensity
        textAlign = Paint.Align.CENTER
        setShadowLayer(4 * density, 0f, 0f, 0xCC000000.toInt())
    }

    private var position = 0f
    private var duration = 0f
    private var playing = false
    private var rate = 1f
    private var reportedAt = 0L

    /** While a finger is dragging: where it is, 0 to 1. Null otherwise. */
    private var scrub: Float? = null

    /** Milliseconds since boot; replaced in tests. */
    internal var clock: () -> Long = { SystemClock.uptimeMillis() }

    val hasReel: Boolean get() = duration > 0f

    /** What the page last said. A [duration] of zero means there is no reel to show. */
    fun report(position: Float, duration: Float, playing: Boolean, rate: Float) {
        this.duration = if (duration.isFinite() && duration > 0f) duration else 0f
        this.position = if (position.isFinite()) position.coerceIn(0f, this.duration) else 0f
        this.playing = playing
        this.rate = if (rate.isFinite() && rate > 0f) rate else 1f
        reportedAt = clock()
        invalidate()
    }

    /** How far through the reel playback is now, 0 to 1. */
    fun fraction(): Float {
        if (duration <= 0f) return 0f
        val since = if (playing) (clock() - reportedAt) / 1000f * rate else 0f
        return ((position + since) / duration).coerceIn(0f, 1f)
    }

    fun scrubTo(fraction: Float) {
        scrub = fraction.coerceIn(0f, 1f)
        invalidate()
    }

    /** The drag is over; [landed] is where playback was sent, if anywhere. */
    fun endScrub(landed: Float?) {
        scrub = null
        if (landed != null) {
            // Show the new place at once, without waiting for the page to report it.
            position = landed.coerceIn(0f, 1f) * duration
            reportedAt = clock()
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (duration <= 0f) return
        val dragging = scrub
        val at = dragging ?: fraction()
        val thick = (if (dragging != null) 5f else 2.5f) * density
        val bottom = height.toFloat()
        val x = width * at
        canvas.drawRect(0f, bottom - thick, width.toFloat(), bottom, track)
        canvas.drawRect(0f, bottom - thick, x, bottom, done)
        if (dragging != null) {
            canvas.drawCircle(x.coerceIn(7 * density, width - 7 * density), bottom - thick / 2, 7 * density, done)
            canvas.drawText(
                clockTime(at * duration) + " / " + clockTime(duration),
                width / 2f,
                bottom - 22 * density,
                label,
            )
        } else if (playing) {
            postInvalidateOnAnimation()
        }
    }

    companion object {
        /** 75.4 seconds as "1:15". */
        fun clockTime(seconds: Float): String {
            val whole = if (seconds.isFinite() && seconds > 0f) seconds.toInt() else 0
            return String.format(Locale.US, "%d:%02d", whole / 60, whole % 60)
        }
    }
}
