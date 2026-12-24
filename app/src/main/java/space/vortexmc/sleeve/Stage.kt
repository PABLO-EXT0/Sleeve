package space.vortexmc.sleeve

import android.annotation.SuppressLint
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.widget.FrameLayout
import androidx.viewpager2.widget.ViewPager2
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Decides what a finger on the photo means. It sits above the pager, which would claim most touches: a sideways swipe is passed on,
 * and pulling, lifting, zooming, panning and tapping are handled here.
 */
@SuppressLint("ViewConstructor")
class Stage(private val v: ViewerActivity) : FrameLayout(v) {
    private enum class Hold { NOTHING, PULL, LIFT, PHOTO, OTHERS }

    private var hold = Hold.OTHERS
    private var tapping = false
    private var free = false
    private var x0 = 0f
    private var y0 = 0f
    /** Where the finger came down. */
    private var downY = 0f
    private var midX = 0f
    private var midY = 0f
    private var span = 0f
    private val slop = ViewConfiguration.get(v).scaledTouchSlop
    private var speed: VelocityTracker? = null
    private val taps = GestureDetector(v, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean { v.tap(); return true }
        override fun onDoubleTap(e: MotionEvent): Boolean { v.doubleTap(e.x, e.y); return true }
    })

    override fun onMeasure(w: Int, h: Int) { v.arrange(MeasureSpec.getSize(w), MeasureSpec.getSize(h)); super.onMeasure(w, h) }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) { super.onLayout(changed, l, t, r, b); v.placeAll() }

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (v.leaving || v.filing.busy) { hold = Hold.OTHERS; free = false; return true }
        if (v.filing.open) return overTray(e)
        val p = v.page() ?: return super.dispatchTouchEvent(e)
        val action = e.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            v.filing.hurry()
            speed?.recycle(); speed = VelocityTracker.obtain()
            x0 = e.x; y0 = e.y; downY = e.y
            free = !v.onBars(e.x, e.y) && v.pager.scrollState == ViewPager2.SCROLL_STATE_IDLE
            hold = if (free && !p.flying) Hold.NOTHING else Hold.OTHERS
            tapping = free && !p.onPlay(e.x, e.y)
            if (free && !p.flying) p.halt()
        }
        speed?.addMovement(e)
        if (tapping) taps.onTouchEvent(e)
        if (action == MotionEvent.ACTION_POINTER_DOWN && !p.flying &&
            (hold == Hold.NOTHING || hold == Hold.OTHERS && free && v.pager.scrollState == ViewPager2.SCROLL_STATE_IDLE)) take(Hold.PHOTO, e)
        if (action == MotionEvent.ACTION_MOVE && hold == Hold.NOTHING) decide(p, e)
        val end = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
        when (hold) {
            Hold.PULL -> if (end) dropped(p, e) else v.pull(x0, y0, e.x - x0, e.y - y0)
            Hold.LIFT -> if (end) {
                speed?.computeCurrentVelocity(1000)
                hold = Hold.OTHERS; free = false
                v.filing.drop(e.x, e.y, downY - e.y > 40 * v.density && (speed?.yVelocity ?: 0f) < -700 * v.density, action == MotionEvent.ACTION_UP)
            } else v.filing.move(e.x, e.y)
            Hold.PHOTO -> if (end) {
                speed?.computeCurrentVelocity(1000, 8000 * v.density)
                p.release(speed?.xVelocity ?: 0f, speed?.yVelocity ?: 0f, midX, midY)
            } else follow(p, e)
            else -> {
                val still = p.pos == 0f
                super.dispatchTouchEvent(e)
                if (end && hold == Hold.NOTHING && !p.zoomed) p.release(0f, 0f, e.x, e.y)
                // A flick can be over before the pager has moved at all, and then it would stay where it is.
                if (action == MotionEvent.ACTION_UP && hold == Hold.OTHERS && free && still) {
                    speed?.computeCurrentVelocity(1000)
                    val vx = speed?.xVelocity ?: 0f
                    if (abs(vx) > 300 * v.density && vx * (e.x - x0) > 0) post { if (p.pos == 0f) v.flick(vx > 0) }
                }
            }
        }
        if (end) { speed?.recycle(); speed = null }
        return true
    }

    private fun decide(p: Page, e: MotionEvent) {
        val dx = e.x - x0; val dy = e.y - y0
        if (p.zoomed) {
            if (hypot(dx, dy) > slop) if (abs(dx) > abs(dy) && p.atEdge(dx)) hold = Hold.OTHERS else take(Hold.PHOTO, e)
        } else if (abs(dx) > slop && abs(dx) >= abs(dy)) hold = Hold.OTHERS
        else if (abs(dy) > slop * 1.5f && abs(dy) > abs(dx) * 1.2f) {
            x0 = e.x; y0 = e.y
            if (dy < 0 && v.filing.fits(p)) { take(Hold.LIFT, e); v.filing.begin(p, x0, y0) } else take(Hold.PULL, e)
        }
    }

    private var onTray = false

    /** The tray is open with the photo above it. The photo can be dragged on, and a touch anywhere else closes the tray. */
    private fun overTray(e: MotionEvent): Boolean {
        val action = e.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            hold = Hold.NOTHING; free = false; x0 = e.x; y0 = e.y; downY = e.y; onTray = v.filing.tray.covers(e.y)
            speed?.recycle(); speed = VelocityTracker.obtain()
        }
        if (onTray) return super.dispatchTouchEvent(e)
        speed?.addMovement(e)
        if (action == MotionEvent.ACTION_MOVE && hypot(e.x - x0, e.y - y0) > slop && v.filing.onPhoto(x0, y0)) { hold = Hold.LIFT; v.filing.grab(e.x, e.y) }
        if (action == MotionEvent.ACTION_UP && hold == Hold.NOTHING) v.filing.back()
        return true
    }

    private fun take(h: Hold, e: MotionEvent) {
        hold = h
        val cancel = MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }
        super.dispatchTouchEvent(cancel)
        if (tapping) taps.onTouchEvent(cancel)
        tapping = false
        cancel.recycle()
        measure(e)
    }

    /** The middle of the fingers and how far they are apart, without a finger that is just leaving. */
    private fun measure(e: MotionEvent) {
        val gone = if (e.actionMasked == MotionEvent.ACTION_POINTER_UP) e.actionIndex else -1
        var a = -1; var b = -1
        for (i in 0 until e.pointerCount) if (i != gone) { if (a < 0) a = i else if (b < 0) b = i }
        if (b < 0) { midX = e.getX(a); midY = e.getY(a); span = 0f }
        else { midX = (e.getX(a) + e.getX(b)) / 2; midY = (e.getY(a) + e.getY(b)) / 2; span = hypot(e.getX(a) - e.getX(b), e.getY(a) - e.getY(b)) }
    }

    private fun follow(p: Page, e: MotionEvent) {
        if (e.actionMasked != MotionEvent.ACTION_MOVE) return measure(e)
        val x = midX; val y = midY; val s = span
        measure(e)
        if (s > 0 && span > 0) p.pinch(span / s, x, y)
        p.panBy(midX - x, midY - y)
    }

    private fun dropped(p: Page, e: MotionEvent) {
        speed?.computeCurrentVelocity(1000)
        val dy = e.y - y0
        val vy = speed?.yVelocity ?: 0f
        val up = e.actionMasked == MotionEvent.ACTION_UP
        val fast = 900 * v.density
        if (up && dy > 0 && vy > -fast / 3 && (dy > height / 8f || vy > fast)) v.letGo(p) else {
            v.settle()
            if (up && v.focus == 0f && !v.files && (dy < -height / 10f || vy < -fast)) v.details()
        }
    }
}
