package io.github.evilgenius79.spool

import android.content.Context
import android.graphics.Rect
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import kotlin.math.abs

/**
 * The screen's outer frame. It watches for one gesture: a sideways drag that starts in
 * the bottom strip of the screen, which scrubs through the reel.
 *
 * Everything else passes through untouched. A touch that starts in the strip goes to
 * the page as usual until it has plainly become a sideways drag; only then is the page
 * told the touch was cancelled and the drag taken over. So a tap on the bottom of the
 * reel still taps, and a swipe up from the bottom edge still goes to the next reel.
 *
 * It listens in dispatchTouchEvent, not onInterceptTouchEvent, because a child may ask
 * its parents not to intercept, and a WebView is free to do that.
 */
class SeekLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {

    interface Listener {
        /** A drag has reached [fraction] (0 to 1) of the reel; [last] when the finger lifts. */
        fun onSeek(fraction: Float, last: Boolean)
    }

    var listener: Listener? = null

    /** Whether there is a reel to scrub and the seek bar is switched on. */
    var seekEnabled = false
        set(value) {
            if (field == value) return
            field = value
            claimEdges()
        }

    /** The line that shows the position; told about the drag so it can draw it. */
    var strip: SeekStrip? = null

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val zone = (ZONE_DP * resources.displayMetrics.density).toInt()

    internal val zonePx: Int get() = zone

    private var watching = false
    private var seeking = false
    private var downX = 0f
    private var downY = 0f
    private var fraction = 0f

    val isSeeking: Boolean get() = seeking

    /** The strip a drag must start in: the bottom [ZONE_DP] of the page area. */
    private fun inZone(y: Float): Boolean {
        val floor = height - paddingBottom
        return y >= floor - zone && y <= height
    }

    /**
     * With gesture navigation, a sideways swipe from the left or right screen edge means
     * "back". While there is a reel to scrub, the strip's ends are kept for scrubbing, so
     * a drag can start right at the edge. (Android allows an app up to 200 dp of each edge.)
     */
    private fun claimEdges() {
        val floor = height - paddingBottom
        val mine = if (seekEnabled && width > 0 && floor > zone) {
            listOf(Rect(0, floor - zone, width, floor))
        } else {
            emptyList()
        }
        ViewCompat.setSystemGestureExclusionRects(this, mine)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        claimEdges()
    }

    private fun fractionAt(x: Float): Float {
        val room = (width - paddingLeft - paddingRight).toFloat()
        return if (room <= 0f) 0f else ((x - paddingLeft) / room).coerceIn(0f, 1f)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (seeking) {
            drag(event)
            return true
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                watching = seekEnabled && inZone(event.y)
                downX = event.x
                downY = event.y
            }

            MotionEvent.ACTION_POINTER_DOWN -> watching = false // two fingers: not a scrub

            MotionEvent.ACTION_MOVE -> if (watching) {
                val dx = abs(event.x - downX)
                val dy = abs(event.y - downY)
                if (dy > slop && dy * SIDEWAYS >= dx) {
                    watching = false // going up or down: the page's own swipe
                } else if (dx > slop && dx > dy * SIDEWAYS) {
                    watching = false
                    seeking = true
                    // The page has had this touch so far; tell it the touch is over.
                    val cancel = MotionEvent.obtain(event)
                    cancel.action = MotionEvent.ACTION_CANCEL
                    super.dispatchTouchEvent(cancel)
                    cancel.recycle()
                    drag(event)
                    return true
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> watching = false
        }
        return super.dispatchTouchEvent(event)
    }

    private fun drag(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                fraction = fractionAt(event.x)
                strip?.scrubTo(fraction)
                listener?.onSeek(fraction, last = false)
            }

            MotionEvent.ACTION_UP -> {
                fraction = fractionAt(event.x)
                seeking = false
                strip?.endScrub(fraction)
                listener?.onSeek(fraction, last = true)
            }

            MotionEvent.ACTION_CANCEL -> {
                seeking = false
                strip?.endScrub(null)
            }
        }
    }

    companion object {
        /** Height of the strip along the bottom in which a scrub may start. */
        const val ZONE_DP = 44

        /** How much more sideways than up-and-down a drag must be to count as a scrub. */
        private const val SIDEWAYS = 1.5f
    }
}
