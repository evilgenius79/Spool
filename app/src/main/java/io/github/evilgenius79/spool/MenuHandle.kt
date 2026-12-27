package io.github.evilgenius79.spool

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.hypot

/**
 * The small floating button that opens the menu. It rests half-transparent against a
 * screen edge, can be dragged to either edge at any height, and remembers where it was put.
 */
class MenuHandle(
    val view: View,
    private val parent: View,
    private val prefs: Prefs,
    private val onTap: () -> Unit,
) {
    private val slop = ViewConfiguration.get(view.context).scaledTouchSlop
    private val margin = 8 * view.resources.displayMetrics.density
    private var downX = 0f
    private var downY = 0f
    private var startX = 0f
    private var startY = 0f
    private var dragging = false
    private val dim = Runnable { view.animate().alpha(IDLE_ALPHA).setDuration(400).start() }

    init {
        view.alpha = IDLE_ALPHA
        view.setOnClickListener { onTap() }
        setUpDragging()
        parent.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> if (!dragging) place() }
        view.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> if (!dragging) place() }
    }

    /** Room the button can move in, inside the parent's padding. */
    private val roomX get() =
        (parent.width - parent.paddingLeft - parent.paddingRight - view.width).toFloat()
    private val roomY get() =
        (parent.height - parent.paddingTop - parent.paddingBottom - view.height).toFloat()

    private fun restingX(): Float = if (prefs.handleOnRight) roomX - margin else margin

    private fun clampY(y: Float): Float = y.coerceIn(margin, maxOf(margin, roomY - margin))

    private fun place() {
        if (parent.width == 0 || view.width == 0) return
        view.translationX = restingX()
        view.translationY = clampY(prefs.handleY * roomY)
    }

    @SuppressLint("ClickableViewAccessibility") // performClick() is called for taps below
    private fun setUpDragging() {
        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = view.translationX
                    startY = view.translationY
                    view.removeCallbacks(dim)
                    view.animate().cancel()
                    view.alpha = 1f
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (!dragging && hypot(dx, dy) > slop) dragging = true
                    if (dragging) {
                        view.translationX = (startX + dx).coerceIn(0f, maxOf(0f, roomX))
                        view.translationY = clampY(startY + dy)
                    }
                }

                MotionEvent.ACTION_UP -> {
                    if (dragging) {
                        dragging = false
                        prefs.handleOnRight = view.translationX > roomX / 2
                        if (roomY > 0) prefs.handleY = view.translationY / roomY
                        view.animate().translationX(restingX()).setDuration(150).start()
                    } else {
                        view.performClick()
                    }
                    view.postDelayed(dim, DIM_AFTER_MS)
                }

                MotionEvent.ACTION_CANCEL -> {
                    dragging = false
                    place()
                    view.postDelayed(dim, DIM_AFTER_MS)
                }
            }
            true
        }
    }

    companion object {
        const val IDLE_ALPHA = 0.5f
        const val DIM_AFTER_MS = 2500L
    }
}
