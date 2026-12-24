package space.vortexmc.sleeve

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.SoundEffectConstants
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.widget.Scroller
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/** The row of small neighbors under the photo. Only the ones on screen exist, so its length doesn't matter. */
@SuppressLint("ViewConstructor")
class Strip(private val v: ViewerActivity) : View(v) {
    var list: List<Media> = emptyList()
        set(x) { field = x; cells.values.forEach { it.wanted = null }; cells.clear(); fill(); invalidate() }
    /** Which photo is in the middle. Between two photos while swiping. */
    var at = 0f; set(x) { field = x.coerceIn(0f, maxOf(0, list.size - 1).toFloat()); fill(); invalidate() }
    /** True while the finger, not the pager, decides what is in the middle. */
    var busy = false; private set

    private val cells = HashMap<Int, Cell>()
    private val w = dp(36).toFloat()
    private val h = dp(48).toFloat()
    private val step = dp(41).toFloat()
    private val gap = dp(7).toFloat()
    private val round = dp(10).toFloat()
    private val px = dp(54)
    private val slop = ViewConfiguration.get(v).scaledTouchSlop
    private val scroller = Scroller(v)
    private var speed: VelocityTracker? = null
    private var x0 = 0f
    private var at0 = 0f
    private var held = false
    private val side get() = if (layoutDirection == LAYOUT_DIRECTION_RTL) -1 else 1

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    private inner class Cell(m: Media) : Thumbs.Target {
        override var wanted: Thumbs.Key? = null
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { color = v.colors.empty }
        init { Thumbs.load(v, m, px, this) }
        override fun show(b: Bitmap, instant: Boolean) {
            paint.shader = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                val k = h / b.height
                setLocalMatrix(Matrix().apply { setScale(k, k); postTranslate(-b.width * k / 2, -h / 2) })
            }
            invalidate()
        }
    }

    /** Asks for what is on screen and forgets the rest. */
    private fun fill() {
        if (width == 0) return
        val reach = ceil(width / 2f / step).toInt() + 1
        val first = maxOf(0, at.toInt() - reach); val last = minOf(list.size - 1, at.toInt() + 1 + reach)
        val gone = cells.entries.iterator()
        while (gone.hasNext()) { val (i, c) = gone.next(); if (i < first || i > last) { c.wanted = null; gone.remove() } }
        for (i in first..last) if (i !in cells) cells[i] = Cell(list[i])
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { fill() }

    override fun onDraw(c: Canvas) {
        val y = height / 2f
        for ((i, cell) in cells) {
            val o = i - at
            val near = 1 - abs(o).coerceAtMost(1f)
            c.save()
            c.translate(width / 2f + side * (o * step + o.coerceIn(-1f, 1f) * gap), y)
            c.scale(1 + 0.12f * near, 1 + 0.12f * near)
            cell.paint.alpha = (255 * (0.7f + 0.3f * near)).toInt()
            c.drawRoundRect(-w / 2, -h / 2, w / 2, h / 2, round, round, cell.paint)
            c.restore()
        }
    }

    override fun computeScroll() {
        if (held || !busy) return
        if (scroller.computeScrollOffset()) { move(scroller.currX / step); postInvalidateOnAnimation() } else { busy = false; at = at.roundToInt().toFloat(); v.calm() }
    }

    private fun move(to: Float) {
        val was = at.roundToInt()
        at = to
        val now = at.roundToInt()
        if (now != was) { v.scrub(now); if (held) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
    }

    private fun slide(to: Int, ms: Int) {
        busy = true
        if (!v.lively) { scroller.startScroll((to * step).toInt(), 0, 0, 0, 0); return move(to.toFloat()).also { postInvalidateOnAnimation() } }
        scroller.startScroll((at * step).toInt(), 0, (to * step - at * step).toInt(), 0, ms)
        postInvalidateOnAnimation()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) speed = VelocityTracker.obtain()
        speed?.addMovement(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { x0 = e.x; at0 = at; held = busy; scroller.forceFinished(true) }
            MotionEvent.ACTION_MOVE -> {
                if (!held && abs(e.x - x0) > slop) { held = true; busy = true; x0 = e.x }
                if (held) move(at0 - side * (e.x - x0) / step)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (held) {
                    held = false
                    speed!!.computeCurrentVelocity(1000)
                    scroller.fling((at * step).toInt(), 0, (-side * speed!!.xVelocity).toInt(), 0, 0, ((list.size - 1) * step).toInt(), 0, 0)
                    val end = (scroller.finalX / step).roundToInt()
                    if (abs(end - at) < 1) slide(end, 160) else { scroller.finalX = (end * step).toInt(); postInvalidateOnAnimation() }
                } else if (e.actionMasked == MotionEvent.ACTION_UP) {
                    val o = side * (e.x - width / 2f)
                    val d = ((abs(o) - gap).coerceAtLeast(0f) / step).roundToInt() * if (o < 0) -1 else 1
                    val to = at.roundToInt() + d
                    if (d != 0 && to in list.indices) { playSoundEffect(SoundEffectConstants.CLICK); if (abs(d) == 1) v.turnTo(to) else slide(to, 220) }
                }
                speed?.recycle(); speed = null
            }
        }
        return true
    }
}
