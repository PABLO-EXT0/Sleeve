package space.vortexmc.sleeve

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.os.Bundle
import android.util.LongSparseArray
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EdgeEffect
import android.widget.FrameLayout
import android.widget.OverScroller
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.customview.widget.ExploreByTouchHelper
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * A pile of big coloured cards. Cards further down are tilted and straighten as they rise. At the top they stop, and the next
 * card slides over them while they shrink away. A card taller than the screen scrolls to its end before it stops.
 *
 * This is one view that draws what is on screen and nothing else, so a day with a thousand photos costs no more than one with ten.
 */
@SuppressLint("ViewConstructor")
abstract class Stack(protected val s: Screen) : View(s) {
    /** Where the first card starts, and where cards stop at the top. */
    var head = 0; set(v) { if (field != v) { field = v; settle() } }
    var pin = 0; set(v) { if (field != v) { field = v; settle() } }
    /** What the bar at the bottom covers. [tail] is the same, but may grow for a while without moving any cards. */
    var foot = 0; set(v) { if (field != v) { field = v; settle() } }
    var tail = 0; set(v) { if (field != v) { field = v; settle() } }
    var scroll = 0; private set
    var onScroll: () -> Unit = {}
    /** True while a finger that came down on this view is still there. */
    var held = false; private set
    /** Shown in the middle when there are no cards. */
    open val note: View? = null

    protected val d = s.density
    protected val scale = s.resources.configuration.fontScale.coerceIn(1f, 1.5f)
    protected val side = 10 * d
    protected val cardWidth get() = width - 2 * side
    protected val rtl get() = layoutDirection == LAYOUT_DIRECTION_RTL
    private val gap = 16 * d
    private val round = 32 * d

    // The cards. Positions count from the top of the first card.
    protected var tops = IntArray(0); private set
    protected var heights = IntArray(0); private set
    /** Added to a card's number to get its colour, so cards keep their colour when others are added above. */
    protected var shift = 0
    protected var first = 0; private set
    protected var last = -1; private set
    protected abstract fun heightOf(i: Int): Int
    protected abstract fun keyOf(i: Int): Long
    /** The colours of card [i]. */
    protected open fun dressOf(i: Int) = Deck.cards[(i + shift) % Deck.cards.size]

    /** Draws what lies between [lo] and [hi] on card [i]. The canvas starts at the card's top left corner. */
    protected abstract fun drawCard(c: Canvas, i: Int, lo: Float, hi: Float, ink: Int)
    protected open fun beforeDraw() {}
    protected open fun afterDraw() {}

    // Things on cards that can be pressed. Each has a number of its own.
    protected abstract fun hit(card: Int, x: Float, y: Float): Int
    protected abstract fun visit(card: Int, see: (Int) -> Unit)
    protected abstract fun cardOf(id: Int): Int
    /** The place of [id] on its card. */
    protected abstract fun local(id: Int, out: RectF)
    protected abstract fun describe(id: Int, node: AccessibilityNodeInfoCompat)
    protected abstract fun tap(id: Int): Boolean
    /** A long press. True when the finger may go on to drag. */
    protected abstract fun hold(id: Int): Boolean
    protected open fun dragged(x: Float, y: Float) {}
    protected open fun pinched(factor: Float, x: Float, y: Float): Float = factor
    /** What the bubble beside the scroll handle says. */
    protected open fun where(): String? = null
    protected var pressed = -1; private set

    protected fun arrange(count: Int) {
        val t = IntArray(count); val h = IntArray(count)
        var y = 0
        for (i in 0 until count) { t[i] = y; h[i] = heightOf(i); y += h[i] + gap.toInt() }
        tops = t; heights = h
        settle()
    }

    private val limit get() = if (tops.isEmpty()) 0 else maxOf(0, head + tops.last() + heights.last() + maxOf(foot, tail) - height)
    private fun settle() { if (height > 0) to(scroll) else look(); invalidate() }

    /** Works out which cards are in view: one or two on their way out at the top, up to the last one that peeks in. */
    private fun look() {
        first = 0; last = -1
        if (height == 0 || tops.isEmpty()) return
        val i = tops.binarySearch(scroll + pin - head).let { if (it < 0) -it - 2 else it }
        first = (i - if (glide > 0f) 2 else 1).coerceIn(0, tops.size - 1)
        last = first
        while (last < tops.size - 1 && head + tops[last + 1] - scroll < height + 24 * d) last++
    }

    fun to(y: Int) {
        val v = y.coerceIn(0, limit)
        if (v != scroll) {
            scroll = v; wake()
            if (readers.isEnabled) { removeCallbacks(tell); postDelayed(tell, 150) }
        }
        look(); onScroll(); invalidate()
    }

    fun toTop() {
        stop()
        if (scroll > height * 3) to(height * 3)
        scroller.startScroll(0, scroll, 0, -scroll, 420)
        postInvalidateOnAnimation()
    }

    override fun canScrollVertically(direction: Int) = if (direction < 0) scroll > 0 else scroll < limit

    // Where a card is drawn: a point on the card that sits at [at] on the screen, with the card turned and scaled about it.

    private var at = 0f
    private var pivot = 0f
    private var size = 1f
    private var turn = 0f
    private var fade = 1f
    private var calm = false

    private fun room() = maxOf(height - foot - pin, height / 3)
    /** The top of a card in this view if cards never stopped. While the layout changes, it glides to its new place. */
    protected fun flat(i: Int): Float {
        val to = (head + tops[i]).toFloat()
        return (if (glide > 0f) from[keyOf(i)]?.let { to + (it - to) * glide } ?: to else to) - scroll
    }

    protected fun place(i: Int): Boolean {
        val top = flat(i)
        val extra = maxOf(0, heights[i] - room()).toFloat()
        val past = pin - extra - top
        if (past > 0) {
            val k = past / (minOf(heights[i], room()) + gap)
            if (k >= 1.1f) return false
            pivot = extra; at = pin - 4 * d * k; size = 1 - 0.12f * k; turn = 0f
            fade = 1 - ((k - 0.8f) / 0.3f).coerceIn(0f, 1f)
        } else {
            if (top > height + 24 * d) return false
            val k = ((top - pin) / height).coerceIn(0f, 1f)
            pivot = 0f; at = top; fade = 1f; size = 1 - 0.03f * k
            // On a wide screen the same angle would throw the corners much further.
            turn = if (calm) 0f else (if ((i + shift) % 2 == 0) -7f else 7f) * k * minOf(1f, 420 * d / width)
        }
        return true
    }

    /** Card [i]'s own coordinates to the screen. Call [place] first. */
    private fun out(x: Float, y: Float, to: RectF) {
        val a = Math.toRadians(turn.toDouble()); val dx = (x - cardWidth / 2) * size; val dy = (y - pivot) * size
        to.union(width / 2f + (dx * cos(a) - dy * sin(a)).toFloat(), at + (dx * sin(a) + dy * cos(a)).toFloat())
    }

    /** Where [id] is on the screen right now. False when its card isn't. */
    protected fun bounds(id: Int, out: RectF): Boolean {
        val i = cardOf(id)
        if (i !in tops.indices || !place(i)) return false
        local(id, out)
        val l = out.left; val t = out.top; val r = out.right; val b = out.bottom
        out.set(Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
        out(l, t, out); out(r, t, out); out(l, b, out); out(r, b, out)
        return true
    }

    private val spot = FloatArray(2)
    /** The card under a point on the screen, with the point on that card in [spot]. */
    protected fun cardAt(x: Float, y: Float): Int {
        for (i in last downTo first) {
            if (!place(i)) continue
            val a = Math.toRadians(-turn.toDouble()); val dx = x - width / 2f; val dy = y - at
            spot[0] = (dx * cos(a) - dy * sin(a)).toFloat() / size + cardWidth / 2
            spot[1] = (dx * sin(a) + dy * cos(a)).toFloat() / size + pivot
            if (spot[0] in 0f..cardWidth && spot[1] in 0f..heights[i].toFloat()) return i
        }
        return -1
    }
    protected val spotX get() = spot[0]
    protected val spotY get() = spot[1]

    protected fun hitAt(x: Float, y: Float): Int = cardAt(x, y).let { if (it < 0) -1 else hit(it, spot[0], spot[1]) }

    // Gliding from one layout to the next

    private val from = HashMap<Long, Float>()
    protected var glide = 0f; private set
    private var gliding: ValueAnimator? = null

    /** Notes where the visible cards are. Call it before changing the layout, and [startGlide] after. */
    protected open fun remember() {
        val now = (first..last).filter { it in tops.indices }.associate { keyOf(it) to flat(it) }
        from.clear(); from += now
    }

    protected open fun startGlide() {
        gliding?.cancel()
        if (calm || from.isEmpty()) return
        for (e in from) e.setValue(e.value + scroll)
        glide = 1f
        gliding = ValueAnimator.ofFloat(1f, 0f).setDuration(260).apply {
            interpolator = android.view.animation.DecelerateInterpolator(2f)
            addUpdateListener { glide = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    // Dealing the cards when a stack is opened

    /** From 1, still on their way, to 0, in their place. */
    private var deal = 0f
    private var dealing: ValueAnimator? = null

    /** The cards slide up into their places. Everything can be seen and touched from the first moment. */
    fun deal() {
        dealing?.cancel(); deal = 0f
        if (!ValueAnimator.areAnimatorsEnabled()) return
        deal = 1f
        dealing = ValueAnimator.ofFloat(1f, 0f).setDuration(420).apply {
            interpolator = android.view.animation.DecelerateInterpolator(2.2f)
            addUpdateListener { deal = it.animatedValue as Float; invalidate() }
            start()
        }
    }
    /** Lower cards come from further away, so they spread out as they arrive. */
    private fun lift(i: Int) = if (deal == 0f) 0f else deal * d * (36 + 44 * (i - first).coerceIn(0, 5))
    private fun spin(i: Int) = if (deal == 0f) 0f else deal * (if ((i + shift) % 2 == 0) -2.5f else 2.5f) * minOf(1f, 420 * d / width)

    // Drawing

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shades = Paint()
    private var shadow: Bitmap? = null
    private val shadowPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val shadowBox = RectF()
    private val ring = RectF()
    private var zoom = 1f
    private var zoomX = 0f
    private var zoomY = 0f

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        if (w == 0 || h == 0) return
        calm = !ValueAnimator.areAnimatorsEnabled()
        top.setSize(w, h); low.setSize(w, h)
        if (w != ow) {
            // The soft shadow over a card's top edge, drawn small once and stretched.
            val k = 0.25f; val soft = 30 * d * k
            shadow = Bitmap.createBitmap((w * k).toInt(), (SHADOW * d * k).toInt(), Bitmap.Config.ALPHA_8).also {
                val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { alpha = 105; maskFilter = BlurMaskFilter(soft / 1.6f, BlurMaskFilter.Blur.NORMAL) }
                Canvas(it).drawRoundRect(side * k, soft, w * k - side * k, 1000f, round * k, round * k, p)
            }
            shadowBox.set(-side, -40 * d, w - side, (SHADOW - 40) * d)
        }
        resized(w != ow)
        settle()
    }

    protected abstract fun resized(wider: Boolean)

    override fun onWindowVisibilityChanged(v: Int) {
        super.onWindowVisibilityChanged(v)
        if (v == VISIBLE) { calm = !ValueAnimator.areAnimatorsEnabled(); invalidate() } else stop()
    }

    override fun onDraw(c: Canvas) {
        if (tops.isNotEmpty()) {
            c.save()
            if (zoom != 1f) c.scale(zoom, zoom, zoomX, zoomY)
            look()
            beforeDraw()
            for (j in first..last) if (place(j)) card(c, j)
            afterDraw()
            c.restore()
        } else { beforeDraw(); afterDraw() }
        veil(c)
        val f = helper.keyboardFocusedVirtualViewId
        if (f >= 0 && isFocused && bounds(f, ring)) {
            paint.color = s.colors.mark; paint.style = Paint.Style.STROKE; paint.strokeWidth = 4 * d
            c.drawRoundRect(ring, 16 * d, 16 * d, paint); paint.style = Paint.Style.FILL
        }
        if (!top.isFinished && top.draw(c)) postInvalidateOnAnimation()
        if (!low.isFinished) {
            c.save(); c.rotate(180f, width / 2f, height / 2f)
            if (low.draw(c)) postInvalidateOnAnimation()
            c.restore()
        }
        handle(c)
    }

    private fun card(c: Canvas, i: Int) {
        val (back, ink) = dressOf(i)
        val lean = abs(sin(Math.toRadians(turn.toDouble()))).toFloat() * width / 2 + 2 * d
        val end = if (i < last) minOf(height.toFloat(), maxOf(flat(i + 1), pin.toFloat()) + round + 24 * d + lift(i + 1)) else height.toFloat()
        val lo = maxOf(0f, pivot - at / size - lean)
        val hi = minOf(heights[i].toFloat(), pivot + (end - at) / size + lean)
        if (hi <= lo) return
        val w = cardWidth
        c.save()
        c.translate(width / 2f, at + lift(i))
        if (turn + spin(i) != 0f) c.rotate(turn + spin(i))
        c.scale(size, size)
        c.translate(-w / 2, -pivot)
        if (i > first && lo < round) shadow?.let { c.drawBitmap(it, null, shadowBox, shadowPaint) }
        paint.color = back
        // A long card is only drawn as far as it can be seen, with its round corners kept out of sight.
        val t = maxOf(0f, lo - round); val b = minOf(heights[i].toFloat(), hi + round)
        c.drawRoundRect(0f, t, w, b, round, round, paint)
        drawCard(c, i, lo, hi, ink)
        if (fade < 1f) {
            paint.color = s.colors.back; paint.alpha = ((1 - fade) * 255).toInt()
            c.drawRoundRect(-d, t - d, w + d, b + d, round, round, paint)
        }
        c.restore()
    }

    private var veilTop: Shader? = null
    private var veilLow: Shader? = null
    private var veilFor = 0
    /** Keeps the status bar and the bottom of the screen readable when photos pass behind them. */
    private fun veil(c: Canvas) {
        val key = (pin * 31 + foot) * 31 + height
        if (veilFor != key) {
            veilFor = key
            val g = s.colors.back and 0xFFFFFF
            veilTop = LinearGradient(0f, 0f, 0f, maxOf(1f, pin.toFloat()), intArrayOf(g or (0xE0 shl 24), g or (0xA0 shl 24), g), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
            veilLow = LinearGradient(0f, height - foot.toFloat(), 0f, maxOf(1f, height.toFloat()), g, g or (0xB0 shl 24), Shader.TileMode.CLAMP)
        }
        shades.shader = veilTop; c.drawRect(0f, 0f, width.toFloat(), pin.toFloat(), shades)
        shades.shader = veilLow; c.drawRect(0f, height - foot.toFloat(), width.toFloat(), height.toFloat(), shades)
    }

    /** Text as big as [size], or smaller when that is what it takes to fit in [room]. */
    protected fun fitted(p: Paint, text: String, size: Float, room: Float): Paint {
        p.textSize = size
        val w = p.measureText(text)
        if (w > room) p.textSize = maxOf(size * 0.5f, size * room / w)
        return p
    }

    // Touch

    private val scroller = OverScroller(s)
    private val top = EdgeEffect(s)
    private val low = EdgeEffect(s)
    private var caught = false
    private var dragging = false
    private var many = false
    private var fresh = false
    private var spare = 0f
    private var x = 0f
    private var y = 0f
    private var speed = 0

    private val taps = GestureDetector(s, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean { fresh = true; return true }
        override fun onShowPress(e: MotionEvent) { if (!caught) { pressed = hitAt(e.x, e.y); invalidate() } }
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            val id = if (caught) -1 else hitAt(e.x, e.y)
            if (id >= 0 && tap(id)) playSoundEffect(android.view.SoundEffectConstants.CLICK)
            return true
        }
        override fun onLongPress(e: MotionEvent) {
            val id = hitAt(e.x, e.y)
            if (caught || id < 0) return
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            dragging = hold(id)
        }
        override fun onScroll(a: MotionEvent?, b: MotionEvent, dx: Float, dy: Float): Boolean {
            release()
            // The first report includes the distance that told a drag from a tap. Without it the cards don't jump.
            val slop = if (fresh) ViewConfiguration.get(s).scaledTouchSlop.toFloat() else 0f
            fresh = false
            drag(if (dy > 0) maxOf(0f, dy - slop) else minOf(0f, dy + slop), b.x / width)
            return true
        }
        override fun onFling(a: MotionEvent?, b: MotionEvent, vx: Float, vy: Float): Boolean {
            if (abs(vy) < ViewConfiguration.get(s).scaledMinimumFlingVelocity || top.distance() > 0 || low.distance() > 0) return false
            scroller.fling(0, scroll, 0, -vy.toInt(), 0, 0, 0, limit)
            postInvalidateOnAnimation()
            return true
        }
    })

    private fun EdgeEffect.distance() = if (Build.VERSION.SDK_INT >= 31) distance else 0f
    private fun EdgeEffect.pull(by: Float, x: Float) = if (Build.VERSION.SDK_INT >= 31) onPullDistance(by, x) else { onPull(by, x); by }

    private fun drag(by: Float, across: Float) {
        var dy = by
        // Pulling back first lets go of the stretch at the edge.
        if (dy > 0 && top.distance() > 0) dy -= -top.pull(-dy / height, across) * height
        if (dy < 0 && low.distance() > 0) dy += -low.pull(dy / height, 1 - across) * height
        spare += dy
        val whole = spare.toInt(); spare -= whole
        val want = scroll + whole
        to(want)
        if (limit > 0 || top.distance() > 0) {
            if (want < 0) { top.pull(-want / height.toFloat(), across); postInvalidateOnAnimation() }
            if (want > limit) { low.pull((want - limit) / height.toFloat(), 1 - across); postInvalidateOnAnimation() }
        }
    }

    private val pinch = ScaleGestureDetector(s, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        private var factor = 1f
        override fun onScaleBegin(e: ScaleGestureDetector): Boolean { factor = 1f; zoomX = e.focusX; zoomY = e.focusY; return true }
        override fun onScale(e: ScaleGestureDetector): Boolean {
            factor = pinched(factor * e.scaleFactor, e.focusX, e.focusY)
            zoom = factor.coerceIn(0.85f, 1.2f)
            invalidate()
            return true
        }
        override fun onScaleEnd(e: ScaleGestureDetector) {
            ValueAnimator.ofFloat(zoom, 1f).setDuration(160).apply { addUpdateListener { zoom = it.animatedValue as Float; invalidate() }; start() }
        }
    }).apply { isQuickScaleEnabled = false }

    private fun release() { if (pressed >= 0) { pressed = -1; invalidate() } }

    private fun stop() { scroller.forceFinished(true); speed = 0 }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (grip(e)) return true
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                caught = !scroller.isFinished && abs(scroller.currVelocity) > 60 * d
                held = true; dragging = false; many = false; spare = 0f
                stop()
            }
            MotionEvent.ACTION_POINTER_DOWN -> if (!dragging && !many) {
                // A second finger always means a pinch, so it calls off the tap or long press that had begun.
                many = true; release()
                MotionEvent.obtain(e).let { it.action = MotionEvent.ACTION_CANCEL; taps.onTouchEvent(it); it.recycle() }
            }
        }
        if (dragging) follow(e) else {
            pinch.onTouchEvent(e)
            if (!many) taps.onTouchEvent(e)
        }
        if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) {
            held = false; dragging = false; speed = 0
            release(); top.onRelease(); low.onRelease(); invalidate()
        }
        return true
    }

    /** Selecting by dragging, which scrolls near the top and bottom of the screen. */
    private fun follow(e: MotionEvent) {
        if (e.actionMasked != MotionEvent.ACTION_MOVE) return
        x = e.x; y = e.y
        val edge = 96 * d
        val a = pin + edge; val b = height - maxOf(foot, tail) - edge
        val was = speed
        speed = ((if (y < a) y - a else if (y > b) y - b else 0f) / edge * 16 * d).toInt().coerceIn((-22 * d).toInt(), (22 * d).toInt())
        if (was == 0 && speed != 0) postOnAnimation(creep)
        dragged(x, y)
    }

    private val creep = object : Runnable {
        override fun run() {
            if (!dragging || speed == 0) return
            to(scroll + speed); dragged(x, y)
            postOnAnimation(this)
        }
    }

    override fun computeScroll() {
        if (!scroller.computeScrollOffset()) return
        val want = scroller.currY
        to(want)
        if (scroller.finalY != scroller.startY && scroller.currVelocity > 0 && (scroll == 0 && scroller.finalY <= 0 || scroll == limit && scroller.finalY >= limit) && !scroller.isFinished) {
            val v = scroller.currVelocity.toInt()
            if (scroll == 0) top.onAbsorb(v) else low.onAbsorb(v)
            scroller.forceFinished(true)
        }
        if (Build.VERSION.SDK_INT >= 35) frameContentVelocity = scroller.currVelocity
        postInvalidateOnAnimation()
    }

    // The handle on the right edge

    private var shown = 0f
    private var gripped = false
    private var grab = 0f
    private var showing: ValueAnimator? = null
    private val bar = 52 * d
    private val hide = Runnable { showTo(0f) }
    private val words = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.bold; textSize = 15 * d * scale }

    private fun useful() = limit > height * 2
    private fun track() = height - pin - maxOf(foot, tail) - bar - 16 * d
    private fun handleTop() = pin + 8 * d + track() * scroll / maxOf(1, limit)

    private fun wake() {
        if (!useful()) return
        if (shown < 1f) showTo(1f)
        removeCallbacks(hide)
        if (!gripped) postDelayed(hide, 1200)
    }

    private fun showTo(v: Float) {
        if (showing?.isRunning == true && v == 1f) return
        showing?.cancel()
        showing = ValueAnimator.ofFloat(shown, v).setDuration(140).apply { addUpdateListener { shown = it.animatedValue as Float; invalidate() }; start() }
    }

    private fun grip(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val t = handleTop()
                if (shown < 0.5f || !useful() || (if (rtl) e.x > 44 * d else e.x < width - 44 * d) || e.y !in t - 8 * d..t + bar + 8 * d) return false
                gripped = true; held = true; grab = e.y - t
                stop(); wake()
            }
            MotionEvent.ACTION_MOVE -> if (gripped) to(((e.y - grab - pin - 8 * d) / track() * limit).toInt())
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (gripped) { gripped = false; held = false; wake(); invalidate(); return true }
        }
        return gripped
    }

    private fun handle(c: Canvas) {
        if (shown == 0f || !useful()) return
        val t = handleTop()
        val w = (if (gripped) 8 else 6) * d
        val x = if (rtl) 4 * d else width - 4 * d - w
        paint.color = s.colors.ink; paint.alpha = (shown * 110).toInt()
        c.drawRoundRect(x - 1.5f * d, t - 1.5f * d, x + w + 1.5f * d, t + bar + 1.5f * d, w, w, paint)
        paint.color = if (gripped) s.colors.mark else s.colors.cream; paint.alpha = (shown * 255).toInt()
        c.drawRoundRect(x, t, x + w, t + bar, w / 2, w / 2, paint)
        val label = (if (gripped) where() else null) ?: return
        val wide = words.measureText(label) + 32 * d
        val l = if (rtl) 32 * d else width - 32 * d - wide
        val mid = t + bar / 2; val r = 20 * d * scale
        c.drawRoundRect(l, mid - r, l + wide, mid + r, r, r, paint)
        words.color = s.colors.onMark
        c.drawText(label, l + 16 * d, mid - (words.ascent() + words.descent()) / 2, words)
    }

    // Screen readers and keyboards see every photo as a button of its own.

    private val helper = object : ExploreByTouchHelper(this) {
        private val box = RectF()
        override fun getVirtualViewAt(x: Float, y: Float) = hitAt(x, y).let { if (it < 0) INVALID_ID else it }
        override fun getVisibleVirtualViews(ids: MutableList<Int>) {
            for (i in first..last) visit(i) { if (bounds(it, box) && box.centerY() < height && hitAt(box.centerX(), box.centerY()) == it) ids += it }
        }
        override fun onPopulateNodeForVirtualView(id: Int, node: AccessibilityNodeInfoCompat) {
            node.contentDescription = ""
            val on = bounds(id, box)
            if (on) describe(id, node)
            @Suppress("DEPRECATION")
            node.setBoundsInParent(if (on) Rect().also(box::roundOut).also { it.intersect(0, 0, width, height) } else Rect(0, 0, 1, 1))
        }
        override fun onPerformActionForVirtualView(id: Int, action: Int, args: Bundle?): Boolean = when (action) {
            AccessibilityNodeInfo.ACTION_CLICK -> tap(id)
            AccessibilityNodeInfo.ACTION_LONG_CLICK -> { hold(id); true }
            else -> false
        }
    }

    init { ViewCompat.setAccessibilityDelegate(this, helper); isFocusable = true; defaultFocusHighlightEnabled = false }

    private val readers = s.getSystemService(AccessibilityManager::class.java)
    private val tell = Runnable { helper.invalidateRoot() }

    /** Tells screen readers that things look different now. */
    protected fun changed() { invalidate(); helper.invalidateRoot() }

    override fun dispatchHoverEvent(e: MotionEvent) = helper.dispatchHoverEvent(e) || super.dispatchHoverEvent(e)
    override fun onFocusChanged(on: Boolean, direction: Int, from: Rect?) { super.onFocusChanged(on, direction, from); helper.onFocusChanged(on, direction, from) }
    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (helper.dispatchKeyEvent(e)) return true
        val by = when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_DOWN -> height / 3; KeyEvent.KEYCODE_DPAD_UP -> -height / 3
            KeyEvent.KEYCODE_PAGE_DOWN -> room(); KeyEvent.KEYCODE_PAGE_UP -> -room()
            else -> 0
        }
        if (by == 0 || e.action != KeyEvent.ACTION_DOWN || !canScrollVertically(by)) return super.dispatchKeyEvent(e)
        page(by)
        return true
    }

    private fun page(by: Int) { stop(); scroller.startScroll(0, scroll, 0, by.coerceIn(-scroll, limit - scroll), 250); postInvalidateOnAnimation() }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.isScrollable = limit > 0
        if (canScrollVertically(1)) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        if (canScrollVertically(-1)) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
    }

    override fun performAccessibilityAction(action: Int, args: Bundle?): Boolean {
        val by = when (action) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> room() * 3 / 4
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> -room() * 3 / 4
            else -> return super.performAccessibilityAction(action, args)
        }
        if (!canScrollVertically(by)) return false
        to(scroll + by)
        return true
    }

    private companion object { const val SHADOW = 100 }
}

/** One picture on a card, with its round corners cut by the GPU. */
class Pic(private val host: View) : Thumbs.Target {
    @Volatile override var wanted: Thumbs.Key? = null
    var media: Media? = null; private set
    var length = ""; private set
    private var bitmap: Bitmap? = null
    private var shader: BitmapShader? = null
    private var born = 0L
    private var fitW = 0f
    private var fitH = 0f
    /** Counts up from 0 to 1 while the photo becomes selected. */
    var picked = 0f; private set
    private var clock = 0L
    var frame = 0
    // Where it was last drawn, in the grid's own coordinates, and where it glides from.
    var x = 0f; var y = 0f; var size = 0f
    var fromX = 0f; var fromY = 0f; var fromSize = 0f

    fun bind(m: Media, px: Int) {
        val old = media
        if (old === m && wanted?.px == px) return
        if (old?.id != m.id || old.modified != m.modified) { clear(); length = if (m.video) clock(m.duration) else "" }
        media = m
        Thumbs.load(host.context, m, px, this)
    }

    fun clear() { wanted = null; media = null; bitmap = null; shader = null; picked = 0f; clock = 0; size = 0f; fromSize = 0f }

    override fun show(b: Bitmap, instant: Boolean) {
        // A sharper copy of what is already there needs no fading in.
        born = if (instant || bitmap != null) 0 else System.nanoTime()
        bitmap = b
        shader = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { if (Build.VERSION.SDK_INT >= 33) filterMode = BitmapShader.FILTER_MODE_LINEAR }
        fitW = 0f
        if (!instant) host.invalidate()
    }

    /** Moves [picked] towards [on]. A photo that has just scrolled into view takes its place at once. */
    fun pick(on: Boolean, now: Long): Float {
        val goal = if (on) 1f else 0f
        if (clock == 0L) picked = goal
        else if (picked != goal) {
            val step = ((now - clock) / 120e6f).coerceAtMost(0.2f)
            picked = if (goal > picked) minOf(goal, picked + step) else maxOf(goal, picked - step)
            if (picked != goal) host.postInvalidateOnAnimation()
        }
        clock = now
        return picked
    }

    fun draw(c: Canvas, w: Float, h: Float, radius: Float, empty: Int) {
        val sh = shader
        val alpha = if (born == 0L) 255 else ((System.nanoTime() - born) / 140e6f * 255).toInt().coerceIn(0, 255)
        if (sh == null || alpha < 255) { fill.color = empty; c.drawRoundRect(0f, 0f, w, h, radius, radius, fill) }
        if (sh == null) return
        if (fitW != w || fitH != h) {
            val b = bitmap!!
            val k = maxOf(w / b.width, h / b.height)
            matrix.setScale(k, k); matrix.postTranslate((w - b.width * k) / 2, (h - b.height * k) / 2)
            sh.setLocalMatrix(matrix); fitW = w; fitH = h
        }
        image.shader = sh; image.alpha = alpha
        c.drawRoundRect(0f, 0f, w, h, radius, radius, image)
        if (alpha < 255) host.postInvalidateOnAnimation() else born = 0
    }

    private companion object {
        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        val image = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val matrix = Matrix()
    }
}

/** The pictures in use, by photo. Those that weren't asked for between [begin] and [end] are used again for others. */
class Pics(private val host: View) {
    private val live = LongSparseArray<Pic>()
    private val spare = ArrayList<Pic>()
    private var frame = 0

    fun begin() { frame++ }
    fun get(m: Media, px: Int): Pic {
        val p = live[m.id] ?: (spare.removeLastOrNull() ?: Pic(host)).also { live.put(m.id, it) }
        p.frame = frame
        p.bind(m, px)
        return p
    }
    fun end() {
        for (i in live.size() - 1 downTo 0) live.valueAt(i).let { if (it.frame != frame) { it.clear(); live.removeAt(i); if (spare.size < 60) spare += it } }
    }
    fun each(block: (Pic) -> Unit) { for (i in 0 until live.size()) block(live.valueAt(i)) }
}

/** A stack of cards with its heading. The heading scrolls away with the cards, unless it is [fixed]. */
@SuppressLint("ViewConstructor")
class Tab(s: Screen, val stack: Stack, private val lid: View, private val fixed: Boolean = false) : FrameLayout(s) {
    private val slop = ViewConfiguration.get(s).scaledTouchSlop
    private var down: MotionEvent? = null
    private var ceiling = 0

    init {
        addView(stack, LayoutParams(-1, -1))
        stack.note?.let { addView(it, LayoutParams(-1, -1)) }
        addView(lid, LayoutParams(-1, -2))
        if (fixed) lid.setBackgroundColor(s.colors.back)
        else stack.onScroll = { lid.translationY = -stack.scroll.toFloat() }
    }

    /** [top] is the status bar, [foot] what the bar at the bottom covers and [tail] what it covers right now. */
    fun fit(left: Int, top: Int, right: Int, foot: Int, tail: Int) {
        ceiling = top
        setPadding(left, 0, right, 0)
        lid.setPadding(0, top, 0, 0)
        stack.foot = foot; stack.tail = tail
        requestLayout()
    }

    override fun onMeasure(w: Int, h: Int) {
        super.onMeasure(w, h)
        stack.pin = if (fixed) lid.measuredHeight else ceiling + dp(8)
        stack.head = lid.measuredHeight
    }

    /** A drag that starts on the heading still scrolls the cards. */
    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> down = MotionEvent.obtain(e)
            MotionEvent.ACTION_MOVE -> down?.let {
                if (stack.held || fixed || abs(e.y - it.y) < slop || abs(e.y - it.y) < abs(e.x - it.x)) return false
                stack.onTouchEvent(it)
                return true
            }
        }
        return false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent) = if (stack.held) stack.onTouchEvent(e) else super.onTouchEvent(e)
}
