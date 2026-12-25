package space.vortexmc.sleeve

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.view.GestureDetector
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.SeekBar
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign

/**
 * Crop, turn, mirror and straighten. The box fills the screen and the photo lies under it. While a corner is dragged the photo holds
 * still, and once the finger lifts the kept part glides to fill the space again.
 */
class CropTool(ed: EditorActivity) : Tool(ed, R.drawable.ic_crop, "Crop") {
    override val ownsCanvas get() = true

    /** What part of the crop plane is on the screen: pixels per photo unit, and the point in the middle. */
    private class Sight(val k: Double, val x: Double, val y: Double) {
        fun to(o: Sight, t: Double) = Sight(k + (o.k - k) * t, x + (o.x - x) * t, y + (o.y - y) * t)
    }

    private lateinit var presets: Choices
    private lateinit var dial: Dial
    private lateinit var reset: View

    private var photo: Bitmap? = null
    private var math: CropMath? = null
    private val shape get() = ed.edit.shape
    /** The last box and preset someone chose by hand. Tilts and presets start from it, so taking them back brings it back. */
    private var chosen = Box(0.0, 0.0, 0.0, 0.0)
    private var ratio = 0f
    /** The shape that box came from, given back as it was so rounding never counts as a change. */
    private var taken: Shape? = null
    /** The shape this tool made last. Anything else came from undo, redo or opening the photo. */
    private var made: Shape? = null

    // The way to where the box fills the screen again.
    private var from: Sight? = null
    private var fromBox: Box? = null
    private var spin = 0f
    private var flip = 1f
    private var way = 1f
    private val glide = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 280; interpolator = DecelerateInterpolator(1.6f)
        addUpdateListener { way = it.animatedValue as Float; ed.view.invalidate() }
    }

    private var grab = 0
    private var moved = false
    private var tilting = false
    private var before = Shape()
    private var held: Sight? = null
    private var startBox = chosen
    private var startX = 0.0
    private var startY = 0.0
    private var lastX = 0f
    private var lastY = 0f
    private var gap = 0f

    private val pad = ed.dp(24).toFloat()
    private val slop = ViewConfiguration.get(ed).scaledTouchSlop
    private val dim = Paint().apply { color = ed.colors.back and 0xFFFFFF or 0xB8000000.toInt() }
    private val edge = Paint().apply { style = Paint.Style.STROKE; color = ed.colors.light; strokeWidth = 1.5f * ed.density }
    private val handle = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = ed.colors.mark; strokeWidth = 4 * ed.density; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val lines = Paint().apply { color = ed.colors.light and 0xFFFFFF or 0x80000000.toInt(); strokeWidth = ed.density }
    private val fine = Paint().apply { color = ed.colors.light and 0xFFFFFF or 0x40000000; strokeWidth = ed.density }
    private val path = Path()
    private val outline = Path()
    private var drawn: Edit? = null
    private var whole = Edit()

    override fun panel(): View {
        presets = Choices(ed, PRESETS.map { it.first }) { preset(PRESETS[it].second) }
        dial = Dial(ed) { v, done -> straighten(v, done) }
        reset = ed.tool(R.drawable.ic_restore, "Reset") { if (ready() != null) { change(Shape()); take() } }
        return LinearLayout(ed).apply {
            orientation = LinearLayout.VERTICAL
            addView(presets)
            addView(dial, LinearLayout.LayoutParams(-1, -2))
            // Reset sits between the others, so nothing moves under the thumb when it comes and goes.
            addView(ed.row(ed.tool(R.drawable.ic_rotate, "Rotate") { turn() }, reset, ed.tool(R.drawable.ic_flip, "Mirror") { mirror() }))
        }
    }

    // Changes

    /** The maths for the open photo, or null while it is still loading. */
    private fun ready(): CropMath? {
        val b = ed.view.photo ?: return null
        if (b !== photo) { photo = b; math = CropMath(b.width, b.height, max(ed.media.width, ed.media.height).takeIf { it > 0 } ?: max(b.width, b.height)); take() }
        return math
    }

    /** Remembers the box as it is now as the one someone chose. */
    private fun take() { math?.let { chosen = it.level(shape, it.box(shape)); ratio = shape.ratio; taken = shape; made = shape } }

    private fun show(s: Shape, done: Boolean) {
        made = s
        ed.edit.copy(shape = s).let { if (done) ed.commit(it) else ed.preview(it) }
        controls()
        if (done) guard()
    }

    /** A change made in one go. The picture glides there if it is still the same way up. */
    private fun change(s: Shape) {
        val old = shape; val sight = sight(); val box = box()
        show(s, true)
        settle(old, sight, box)
    }

    private fun settle(old: Shape, sight: Sight, box: Box) {
        if (old.turns == shape.turns && old.mirrored == shape.mirrored && old.tilt == shape.tilt) glide(sight, box) else { glide.cancel(); way = 1f }
    }

    private fun placed(m: CropMath, tilt: Float) = taken?.takeIf { it.tilt == tilt && it.ratio == ratio } ?: m.place(shape.copy(tilt = tilt), chosen, ratio)

    private fun preset(r: Float) {
        val m = ready() ?: return
        if (r == 0f) { chosen = m.cover(chosen, m.ratio(shape, ratio)); taken = null }
        ratio = r
        change(placed(m, shape.tilt))
    }

    private fun straighten(tilt: Float, done: Boolean) {
        val m = ready() ?: return
        glide.cancel(); way = 1f
        tilting = !done
        show(placed(m, tilt), done)
    }

    private fun turn() {
        ready() ?: return
        val s = sight(); val angle = spinNow() - 90 * sign(flipNow())
        chosen = chosen.turned(); ratio = CropMath.turn(ratio); taken = taken?.let(CropMath::turn)
        show(CropMath.turn(shape), true)
        glide(Sight(s.k, -s.y, s.x), null, angle, flipNow())
    }

    private fun mirror() {
        ready() ?: return
        val s = sight(); val f = -flipNow()
        chosen = chosen.mirrored(); taken = taken?.let(CropMath::mirror)
        show(CropMath.mirror(shape), true)
        glide(Sight(s.k, -s.x, s.y), null, spinNow(), f)
    }

    override fun sync() {
        grab = 0; held = null; tilting = false
        if (ready() != null && shape != made) {
            // Undo and redo glide too, from the box that was there to the one that came back.
            val old = made
            val sight = old?.let { sight(it) }; val box = old?.let { box(it) }
            take()
            if (old != null) settle(old, sight!!, box!!)
        }
        controls(); guard()
        ed.view.invalidate()
    }

    private fun controls() {
        val s = shape
        val on = PRESETS.indexOfFirst { abs(it.second - s.ratio) < 0.001f }
        if (on != presets.chosen) {
            presets.chosen = on
            (presets.getChildAt(0) as ViewGroup).getChildAt(on)?.let { v -> v.post { v.requestRectangleOnScreen(Rect(-v.dp(24), 0, v.width + v.dp(24), v.height)) } }
        }
        dial.value = s.tilt
        reset.visibility = if (s.copy(ratio = 0f) == Shape()) View.INVISIBLE else View.VISIBLE
    }

    override fun closed() {
        if (grab != 0) finish()
        glide.cancel(); way = 1f
        ed.view.systemGestureExclusionRects = emptyList()
    }

    /** Keeps the back gesture from taking the drags that start on the box's own handles. */
    private fun guard() = ed.view.post {
        val m = math ?: return@post
        if (ed.tool !== this) return@post
        val t = target(m.box(shape)); val v = ed.view; val side = v.dp(48)
        val high = (m.box(shape).b * t.k).toInt()
        v.systemGestureExclusionRects = listOf(-high, 0, high).map { v.height / 2 + it }.flatMap { y ->
            listOf(Rect(0, y - v.dp(32), side, y + v.dp(32)), Rect(v.width - side, y - v.dp(32), v.width, y + v.dp(32)))
        }
    }

    // Where things are on the screen

    private fun target(b: Box) = Sight(max(1.0, min((ed.view.width - 2 * pad) / (2 * b.a), (ed.view.height - 2 * pad) / (2 * b.b))), b.x, b.y)
    private fun sight(s: Shape = shape): Sight {
        val t = target(math!!.box(s))
        return held ?: if (way < 1f) from?.to(t, way.toDouble()) ?: t else t
    }
    private fun box(s: Shape = shape): Box {
        val b = math!!.box(s)
        return if (way < 1f) fromBox?.let { CropMath.between(it, b, way.toDouble()) } ?: b else b
    }
    private fun spinNow() = if (way < 1f) spin * (1 - way) else 0f
    private fun flipNow() = if (way < 1f) flip + (1 - flip) * way else 1f

    private fun glide(sight: Sight, box: Box?, turned: Float = 0f, mirrored: Float = 1f) {
        glide.cancel()
        from = sight; fromBox = box; spin = turned; flip = mirrored; way = 0f
        glide.start()
    }

    override fun draw(c: Canvas) {
        ready() ?: return
        val b = ed.view.shown ?: return
        val e = ed.edit
        val long = max(b.width, b.height).toFloat()
        if (e !== drawn) {
            // The whole tilted photo and not just the crop, so the parts outside can be seen as well.
            val x = 0.75f * long / e.shape.turnedWidth(b.width, b.height); val y = 0.75f * long / e.shape.turnedHeight(b.width, b.height)
            drawn = e
            whole = e.copy(shape = e.shape.copy(left = 0.5f - x, top = 0.5f - y, right = 0.5f + x, bottom = 0.5f + y))
            outline.reset(); outline.addRect(-1f, -1f, b.width + 1f, b.height + 1f, Path.Direction.CW)
            outline.transform(whole.shape.matrix(b.width, b.height))
        }
        val s = sight(); val box = box()
        c.save()
        c.translate(ed.view.width / 2f, ed.view.height / 2f)
        c.rotate(spinNow()); c.scale(flipNow(), 1f)
        c.save()
        val z = (s.k / long).toFloat()
        c.scale(z, z)
        c.translate((-s.x * long).toFloat() - 0.75f * long, (-s.y * long).toFloat() - 0.75f * long)
        c.clipPath(outline)
        Render.draw(c, b, whole, frame = false)
        c.restore()
        overlay(c, ((box.x - box.a - s.x) * s.k).toFloat(), ((box.y - box.b - s.y) * s.k).toFloat(), ((box.x + box.a - s.x) * s.k).toFloat(), ((box.y + box.b - s.y) * s.k).toFloat())
        c.restore()
    }

    private fun overlay(c: Canvas, l: Float, t: Float, r: Float, b: Float) {
        val far = 2f * (ed.view.width + ed.view.height)
        c.drawRect(-far, -far, far, t, dim); c.drawRect(-far, b, far, far, dim)
        c.drawRect(-far, t, l, b, dim); c.drawRect(r, t, far, b, dim)
        val w = r - l; val h = b - t
        if (tilting) for (i in 1..8) if (i % 3 != 0) { c.drawLine(l + w * i / 9, t, l + w * i / 9, b, fine); c.drawLine(l, t + h * i / 9, r, t + h * i / 9, fine) }
        if (tilting || moved) for (i in 1..2) { c.drawLine(l + w * i / 3, t, l + w * i / 3, b, lines); c.drawLine(l, t + h * i / 3, r, t + h * i / 3, lines) }
        c.drawRect(l, t, r, b, edge)
        val arm = min(ed.dp(20).toFloat(), min(w, h) / 3)
        val out = handle.strokeWidth / 4
        path.rewind()
        for (i in 0..3) {
            val right = i % 2 == 1; val low = i > 1
            val x = if (right) r + out else l - out; val y = if (low) b + out else t - out
            path.moveTo(if (right) x - arm else x + arm, y); path.lineTo(x, y); path.lineTo(x, if (low) y - arm else y + arm)
        }
        if (shape.ratio == 0f) {
            val x = (l + r) / 2; val y = (t + b) / 2; val half = arm * 0.6f
            if (w > 5 * arm) { path.moveTo(x - half, t - out); path.lineTo(x + half, t - out); path.moveTo(x - half, b + out); path.lineTo(x + half, b + out) }
            if (h > 5 * arm) { path.moveTo(l - out, y - half); path.lineTo(l - out, y + half); path.moveTo(r + out, y - half); path.lineTo(r + out, y + half) }
        }
        c.drawPath(path, handle)
    }

    // Fingers

    override fun touch(e: MotionEvent): Boolean {
        val m = ready() ?: return true
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { before = shape; moved = false; grab = hit(e.x, e.y); lastX = e.x; lastY = e.y }
            MotionEvent.ACTION_POINTER_DOWN -> if (grab != 0) {
                held?.let { held = null; glide(it, null) }
                grab = PINCH; moved = true; pair(e)
            }
            MotionEvent.ACTION_MOVE -> when {
                grab == 0 -> {}
                grab == PINCH -> pinch(m, e)
                // A tap that slips a little is not a drag.
                !moved && hypot(e.x - lastX, e.y - lastY) < slop -> {}
                else -> {
                    if (!moved) { moved = true; lastX = e.x; lastY = e.y; if (grab != MOVE) hold(m) }
                    if (grab == MOVE) {
                        val k = sight().k
                        show(m.with(shape, m.move(shape, m.box(shape), (lastX - e.x) / k, (lastY - e.y) / k)), false)
                    }
                    lastX = e.x; lastY = e.y
                    if (grab != MOVE) { drag(m); ed.view.removeCallbacks(push); ed.view.postOnAnimation(push) }
                }
            }
            MotionEvent.ACTION_POINTER_UP -> if (grab == PINCH) {
                if (e.pointerCount > 2) pair(e, e.actionIndex)
                else { grab = MOVE; (1 - e.actionIndex).let { lastX = e.getX(it); lastY = e.getY(it) } }
            }
            MotionEvent.ACTION_UP -> if (grab != 0) finish()
            MotionEvent.ACTION_CANCEL -> if (grab != 0) { held = null; show(before, false); finish() }
        }
        ed.view.invalidate()
        return true
    }

    private fun finish() {
        grab = 0; moved = false
        held?.let { held = null; glide(it, null) }
        if (shape != before) { show(shape, true); take() }
    }

    /** From here on the photo holds still under the finger. */
    private fun hold(m: CropMath) {
        held = sight(); glide.cancel(); way = 1f
        startBox = m.box(shape); startX = planeX(lastX); startY = planeY(lastY)
    }
    private fun planeX(x: Float) = held!!.let { it.x + (x - ed.view.width / 2f) / it.k }
    private fun planeY(y: Float) = held!!.let { it.y + (y - ed.view.height / 2f) / it.k }
    private fun drag(m: CropMath) = show(m.with(shape, m.drag(shape, startBox, grab, planeX(lastX) - startX, planeY(lastY) - startY)), false)

    /** A side held against the end of the screen makes the photo smaller, so the box can keep growing. */
    private val push: Runnable = object : Runnable {
        override fun run() {
            val m = math ?: return
            val s = held ?: return
            val b = m.box(shape)
            val over = max(max(b.x + b.a - s.x, s.x - b.x + b.a) * s.k - ed.view.width / 2f, max(b.y + b.b - s.y, s.y - b.y + b.b) * s.k - ed.view.height / 2f) + pad
            if (over < pad / 4) return
            held = s.to(target(b), min(0.08, over / ed.dp(500)))
            drag(m)
            ed.view.postOnAnimation(this)
        }
    }

    private fun pinch(m: CropMath, e: MotionEvent) {
        val x = lastX; val y = lastY; val was = gap
        pair(e)
        val k = sight().k; val s = shape; val b = m.box(s)
        val zoomed = m.zoom(s, b, (gap / was).toDouble(), b.x + (x - ed.view.width / 2f) / k, b.y + (y - ed.view.height / 2f) / k)
        val now = k * b.a / zoomed.a
        show(m.with(s, m.move(s, zoomed, (x - lastX) / now, (y - lastY) / now)), false)
    }

    private fun pair(e: MotionEvent, but: Int = -1) {
        val i = if (but == 0) 1 else 0
        val j = if (but == i + 1) i + 2 else i + 1
        lastX = (e.getX(i) + e.getX(j)) / 2; lastY = (e.getY(i) + e.getY(j)) / 2
        gap = max(ed.dp(24).toFloat(), hypot(e.getX(i) - e.getX(j), e.getY(i) - e.getY(j)))
    }

    /** What a finger at [x], [y] takes hold of. Inside the box less of the side counts, so a thin box can still be moved. */
    private fun hit(x: Float, y: Float): Int {
        val s = sight(); val b = box()
        val l = ((b.x - b.a - s.x) * s.k).toFloat() + ed.view.width / 2f; val r = l + (b.a * 2 * s.k).toFloat()
        val t = ((b.y - b.b - s.y) * s.k).toFloat() + ed.view.height / 2f; val d = t + (b.b * 2 * s.k).toFloat()
        val near = ed.dp(32)
        val sideX = if (abs(x - l) < abs(x - r)) CropMath.LEFT else CropMath.RIGHT
        val sideY = if (abs(y - t) < abs(y - d)) CropMath.TOP else CropMath.BOTTOM
        val dx = min(abs(x - l), abs(x - r)); val dy = min(abs(y - t), abs(y - d))
        if (hypot(dx, dy) < near * 1.2f) return sideX or sideY
        if (shape.ratio != 0f) return MOVE
        val inX = if (x in l..r) min(near.toFloat(), (r - l) / 4) else near.toFloat()
        val inY = if (y in t..d) min(near.toFloat(), (d - t) / 4) else near.toFloat()
        return if (dx < inX && y in t..d && dx <= dy) sideX else if (dy < inY && x in l..r) sideY else if (dx < inX && y in t..d) sideX else MOVE
    }

    companion object {
        /** The names, and width / height for each as [Shape.ratio] has it. */
        val PRESETS = listOf("Free" to 0f, "Original" to -1f, "1:1" to 1f, "3:4" to 3 / 4f, "4:3" to 4 / 3f, "16:9" to 16 / 9f, "9:16" to 9 / 16f)
        private const val MOVE = 16
        private const val PINCH = 32
    }
}

/** A strip of degrees that slides under a fixed pointer, so a small move of the finger is a small angle. A double tap goes back to 0. */
@SuppressLint("ViewConstructor")
private class Dial(private val s: Screen, private val move: (Float, Boolean) -> Unit) : View(s) {
    var value = 0f; set(v) { field = v; words = String.format("%.1f°", v); stateDescription = words; invalidate() }
    private var words = ""
    private val degree = dp(9).toFloat()
    private val slop = ViewConfiguration.get(s).scaledTouchSlop / 2
    private val type = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 15 * s.resources.displayMetrics.scaledDensity; typeface = Fonts.bold; textAlign = Paint.Align.CENTER; fontFeatureSettings = "tnum" }
    private val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private var lastX = 0f
    private var start = 0f
    private var sliding = false
    private var twice = false
    /** The angle with the stretch around 0 where nothing happens still in it. */
    private var raw = 0f
    private val taps = GestureDetector(s, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onDoubleTap(e: MotionEvent): Boolean { twice = true; if (value != 0f) { click(); move(0f, true) }; return true }
    }).apply { setIsLongpressEnabled(false) }

    init { value = 0f; contentDescription = "Straighten"; isFocusable = true }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), dp(62))
    private fun click() = performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)

    override fun onDraw(c: Canvas) {
        val mid = width / 2f; val base = height - dp(12).toFloat()
        type.color = if (value == 0f) s.colors.soft else s.colors.mark
        c.drawText(words, mid, dp(20).toFloat(), type)
        for (i in -LIMIT..LIMIT) {
            val x = mid + (i - value) * degree
            if (x < 0 || x > width) continue
            val big = i % 5 == 0
            tick.color = if (big) s.colors.text else s.colors.soft
            tick.alpha = (255 * (1 - abs(x - mid) / mid) * (if (big) 1f else 0.7f)).toInt()
            tick.strokeWidth = dp(if (big) 2 else 1).toFloat()
            c.drawLine(x, base - dp(if (big) 12 else 8), x, base, tick)
            if (i == 0) c.drawCircle(x, base + dp(6), dp(2).toFloat(), tick)
        }
        tick.color = s.colors.mark; tick.strokeWidth = dp(3).toFloat()
        c.drawLine(mid, base - dp(18), mid, base, tick)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) { twice = false; sliding = false; start = value; lastX = e.x; parent.requestDisallowInterceptTouchEvent(true) }
        taps.onTouchEvent(e)
        if (!twice) when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                if (!sliding) {
                    if (abs(e.x - lastX) < slop) return true
                    sliding = true; lastX = e.x; raw = value + sign(value) * REST
                }
                raw = (raw - (e.x - lastX) / degree).coerceIn(-LIMIT - REST, LIMIT + REST)
                lastX = e.x
                val v = if (abs(raw) <= REST) 0f else Math.round((raw - sign(raw) * REST) * 10) / 10f
                if (v != value) {
                    if (v == 0f || v * value < 0) click()
                    move(v, false)
                }
            }
            MotionEvent.ACTION_UP -> { if (sliding) move(value, true); sliding = false }
            MotionEvent.ACTION_CANCEL -> { if (sliding) move(start, true); sliding = false }
        }
        return true
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = SeekBar::class.java.name
        info.rangeInfo = AccessibilityNodeInfo.RangeInfo.obtain(AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_FLOAT, -LIMIT.toFloat(), LIMIT.toFloat(), value)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD); info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
    }

    override fun performAccessibilityAction(action: Int, args: Bundle?): Boolean {
        val step = when (action) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> 1
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> -1
            else -> return super.performAccessibilityAction(action, args)
        }
        move((value + step).coerceIn(-LIMIT.toFloat(), LIMIT.toFloat()), true)
        return true
    }

    private companion object {
        const val LIMIT = 45
        /** How many degrees of finger the soft stop at 0 takes. */
        const val REST = 0.5f
    }
}
