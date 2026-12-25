package space.vortexmc.sleeve

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.widget.SeekBar
import androidx.core.view.ViewCompat
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** The strip of small pictures: one block for each piece, a white line for where the video is, and yellow ends to pull on the chosen piece. */
@SuppressLint("ViewConstructor")
class Reel(private val s: Screen, private val on: Listener) : View(s) {
    interface Listener {
        /** The white line was moved to [t]. */
        fun seek(t: Long, done: Boolean)
        /** An end of a piece was pulled to [to], a time in the original. */
        fun pull(i: Int, first: Boolean, to: Long, done: Boolean)
        fun pick(i: Int)
        /** A finger is on the strip, and one dot stands for [step] milliseconds. */
        fun held(yes: Boolean, step: Float)
    }

    var film = Film(listOf(Piece(0, 1000))); set(v) { field = v; describe(); invalidate() }
    var whole = 1000L
    var chosen = -1; set(v) { field = v; guard(); invalidate() }
    var time = 0L; set(v) { field = v; describe(); invalidate() }
    /** Small pictures at even steps through the original. */
    var pictures = arrayOfNulls<Bitmap>(0); set(v) { field = v; invalidate() }

    private val side = dp(26).toFloat()
    private val gap = dp(4).toFloat()
    private val grip = dp(20).toFloat()
    private val high = dp(56).toFloat()
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val path = Path()
    private val from = Rect()
    private val to = RectF()

    // While a finger is down.
    private var hold = 0
    private var scale = 0f
    private var firstFrom = 0L
    private var lastX = 0f
    private var lastY = 0f
    private var downX = 0f
    private var far = false
    private var at = 0f

    init {
        isFocusable = true; contentDescription = "Video strip"
        ViewCompat.addAccessibilityAction(this, "Start this part here") { _, _ -> here(true) }
        ViewCompat.addAccessibilityAction(this, "End this part here") { _, _ -> here(false) }
    }
    private fun here(first: Boolean): Boolean { val (i, x) = film.at(time); on.pull(i, first, x, true); return true }
    private fun describe() { stateDescription = "${Film.time(time)} of ${Film.time(film.total)}" }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), high.toInt() + dp(14))
    override fun onLayout(c: Boolean, l: Int, t: Int, r: Int, b: Int) = guard()
    /** The ends are near the side of the screen, where a swipe would go back. */
    private fun guard() { systemGestureExclusionRects = if (chosen >= 0) listOf(Rect(0, 0, width, height)) else emptyList() }

    /** Dots for a millisecond. Everything always fits, and while an end is pulled inwards nothing else moves. */
    private fun dots(): Float {
        val fit = (width - 2 * side - gap * (film.pieces.size - 1)) / max(film.total, 2000)
        return if (scale > 0) min(scale, fit) else fit
    }
    private fun left(i: Int): Float {
        val k = dots()
        // The right side of the piece holds still while its left one is pulled.
        val shift = if (hold == FIRST && i >= chosen) max(0f, (film.pieces[chosen].from - firstFrom) * k) else 0f
        return side + film.begin(i) * k + gap * i + shift
    }

    override fun onDraw(c: Canvas) {
        val k = dots(); val top = dp(7).toFloat(); val r = dp(10).toFloat()
        for ((i, x) in film.pieces.withIndex()) {
            val a = left(i); val b = a + x.length * k
            c.save()
            path.rewind(); path.addRoundRect(a, top, b, top + high, r, r, Path.Direction.CW); c.clipPath(path)
            c.drawColor(s.colors.raised)
            if (pictures.isNotEmpty()) {
                val shape = pictures.firstNotNullOfOrNull { it }?.let { it.width / it.height.toFloat() } ?: 1f
                val cell = high * shape.coerceIn(0.5f, 2f)
                var y = a
                while (y < b) {
                    val n = ((x.from + (y + cell / 2 - a) / k) / whole * pictures.size).toInt().coerceIn(0, pictures.lastIndex)
                    pictures[n]?.let { m ->
                        // Very wide or tall pictures lose their ends.
                        val w = min(m.width.toFloat(), m.height * cell / high); val h = min(m.height.toFloat(), m.width * high / cell)
                        from.set(((m.width - w) / 2).toInt(), ((m.height - h) / 2).toInt(), ((m.width + w) / 2).toInt(), ((m.height + h) / 2).toInt())
                        to.set(y, top, y + cell, top + high); c.drawBitmap(m, from, to, p)
                    }
                    y += cell
                }
            }
            c.restore()
        }
        film.pieces.getOrNull(chosen)?.let { x ->
            val a = left(chosen); val b = a + x.length * k; val line = dp(3).toFloat()
            p.color = s.colors.mark
            path.rewind(); path.fillType = Path.FillType.EVEN_ODD
            path.addRoundRect(a - grip, top - line, b + grip, top + high + line, r, r, Path.Direction.CW); path.addRect(a, top, b, top + high, Path.Direction.CW)
            c.drawPath(path, p); path.fillType = Path.FillType.WINDING
            p.color = s.colors.onMark
            for (y in listOf(a - grip / 2, b + grip / 2)) c.drawRoundRect(y - line / 2, top + high / 2 - dp(10), y + line / 2, top + high / 2 + dp(10), line, line, p)
        }
        val (i, x) = film.at(time)
        val y = left(i) + (x - film.pieces[i].from) * k; val w = dp(3) / 2f
        p.color = s.colors.onMark; c.drawRoundRect(y - w - dp(1), 0f, y + w + dp(1), height.toFloat(), w, w, p)
        p.color = -1; c.drawRoundRect(y - w, dp(1).toFloat(), y + w, height - dp(1).toFloat(), w, w, p)
    }

    /** The time under [x], and the piece it is in. */
    private fun under(x: Float): Pair<Int, Long> {
        val k = dots()
        val i = film.pieces.indices.lastOrNull { x >= left(it) - gap / 2 } ?: 0
        return i to film.begin(i) + ((x - left(i)) / k).toLong().coerceIn(0, film.pieces[i].length)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent.requestDisallowInterceptTouchEvent(true)
                downX = e.x; lastX = e.x; lastY = e.y; far = false
                val x = film.pieces.getOrNull(chosen)
                val a = if (x != null) left(chosen) else 0f; val b = if (x != null) a + x.length * dots() else 0f
                val reach = dp(30)
                // Inside a short piece, the nearer end is meant.
                val in0 = min(dp(12).toFloat(), (b - a) / 3)
                hold = when { x == null -> LINE; e.x in a - reach..a + in0 -> FIRST; e.x in b - in0..b + reach -> LAST; else -> LINE }
                scale = dots()
                if (hold == LINE) { at = under(e.x).second.toFloat(); on.held(true, 1 / scale); on.seek(at.toLong(), false) }
                else { firstFrom = x!!.from; at = (if (hold == FIRST) x.from else x.to).toFloat(); on.held(true, 1 / scale) }
            }
            MotionEvent.ACTION_MOVE -> if (hold != 0) {
                if (!far && abs(e.x - downX) < dp(6)) return true
                if (!far) { far = true; lastX = e.x }
                step((e.x - lastX) / scale * slow(e.y)); lastX = e.x; lastY = e.y
                removeCallbacks(push); postOnAnimation(push)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (hold != 0) {
                removeCallbacks(push)
                val was = hold; val end = at.toLong(); val i = film.at(time).first
                scale = 0f; hold = 0
                if (was == LINE) { on.seek(end, true); if (!far && e.actionMasked == MotionEvent.ACTION_UP) on.pick(i) }
                else if (far) on.pull(chosen, was == FIRST, end, true) else on.pull(chosen, was == FIRST, if (was == FIRST) film.pieces[chosen].from else film.pieces[chosen].to, true)
                on.held(false, 0f); invalidate()
            }
        }
        return true
    }

    /** The higher the finger, the smaller the steps, so a long video can be cut exactly too. */
    private fun slow(y: Float) = if (y > -dp(40)) 1f else if (y > -dp(120)) 0.2f else 0.04f

    private fun step(ms: Float) {
        at += ms
        if (hold == LINE) { at = at.coerceIn(0f, film.total.toFloat()); on.seek(at.toLong(), false) }
        else {
            on.pull(chosen, hold == FIRST, at.toLong(), false)
            film.pieces[chosen].let { at = if (hold == FIRST) at.coerceIn(it.from.toFloat() , it.from + 1f) else at.coerceIn(it.to.toFloat(), it.to + 1f) }
        }
    }

    /** There is no room to pull an end further out than the side of the screen. Held there, it goes on by itself. */
    private val push = object : Runnable {
        override fun run() {
            val rate = film.total / 60f * slow(lastY)
            if (hold == FIRST && lastX < min(dp(16).toFloat(), downX - dp(5))) step(-rate)
            else if (hold == LAST && lastX > max(width - dp(16).toFloat(), downX + dp(5))) step(rate)
            else return
            postOnAnimation(this)
        }
    }

    override fun onInitializeAccessibilityNodeInfo(n: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(n)
        n.className = SeekBar::class.java.name
        n.addAction(AccessibilityAction.ACTION_SCROLL_FORWARD); n.addAction(AccessibilityAction.ACTION_SCROLL_BACKWARD)
    }
    override fun performAccessibilityAction(action: Int, args: Bundle?): Boolean {
        val by = when (action) { AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> 1; AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> -1; else -> return super.performAccessibilityAction(action, args) }
        on.seek((time + by * max(500, film.total / 40)).coerceIn(0, film.total), true)
        return true
    }

    private companion object { const val LINE = 1; const val FIRST = 2; const val LAST = 3 }
}

/** When the words can be seen: a pink bar whose ends can be pulled, and which can be moved as a whole. */
@SuppressLint("ViewConstructor")
class Span(private val s: Screen, private val change: (from: Long, to: Long, done: Boolean) -> Unit) : View(s) {
    var total = 1L
    var from = 0L
    var to = 0L; set(v) { field = v; stateDescription = "${Film.time(from)} to ${Film.time(v)}"; invalidate() }
    private val side = dp(26).toFloat()
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 13 * s.resources.displayMetrics.scaledDensity; typeface = Fonts.bold }
    private var hold = 0
    private var x0 = 0f
    private var was = 0L to 0L

    init {
        isFocusable = true; contentDescription = "When the text is shown"
        for ((label, a, b) in listOf(Triple("Show later", 500, 500), Triple("Show earlier", -500, -500), Triple("Longer", 0, 500), Triple("Shorter", 0, -500)))
            ViewCompat.addAccessibilityAction(this, label) { _, _ -> was = from to to; move(if (a == 0) 1 else 2, b.toLong(), true); true }
    }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), dp(44))
    private fun x(t: Long) = side + (width - 2 * side) * t / total

    override fun onDraw(c: Canvas) {
        val r = dp(9).toFloat(); val top = dp(6).toFloat(); val low = height - top
        p.color = s.colors.raised; c.drawRoundRect(side, top, width - side, low, r, r, p)
        val a = x(from); val b = x(to)
        p.color = PINK; c.drawRoundRect(a, top, b, low, r, r, p)
        p.color = s.colors.onMark
        val w = p.measureText("Shown")
        if (b - a > w + dp(28)) c.drawText("Shown", (a + b - w) / 2, height / 2f - (p.ascent() + p.descent()) / 2, p)
        if (b - a > dp(16)) for (y in listOf(a + dp(6), b - dp(6))) c.drawRoundRect(y - dp(1), top + dp(9), y + dp(1), low - dp(9), dp(1).toFloat(), dp(1).toFloat(), p)
    }

    private fun move(end: Int, by: Long, done: Boolean) {
        val (a, b) = was; val least = min(Film.SHORT, total)
        when (end) {
            0 -> from = (a + by).coerceIn(0, max(0, b - least))
            1 -> to = (b + by).coerceIn(min(total, a + least), total)
            else -> by.coerceIn(-a, total - b).let { from = a + it; to = b + it }
        }
        to = to // Says it, and draws it.
        change(from, to, done)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent.requestDisallowInterceptTouchEvent(true)
                val a = x(from); val b = x(to); val near = min(dp(28).toFloat(), (b - a) / 3)
                hold = if (e.x < a + near && e.x > a - dp(24)) 0 else if (e.x > b - near && e.x < b + dp(24)) 1 else if (e.x in a..b) 2 else return false
                x0 = e.x; was = from to to
            }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> move(hold, ((e.x - x0) / (width - 2 * side) * total).toLong(), e.actionMasked != MotionEvent.ACTION_MOVE)
        }
        return true
    }

    companion object { val PINK = 0xFFF29AB2.toInt() }
}

/** What lies over the picture while it plays: the crop and the words. Both can be moved with a finger. */
@SuppressLint("ViewConstructor")
class Over(private val s: Screen, private val on: Listener) : View(s) {
    interface Listener {
        fun crop(shape: Shape, done: Boolean)
        fun words(x: Float, y: Float, done: Boolean)
        fun tapped()
    }

    var source: Source? = null; set(v) { field = v; math = v?.let { CropMath(it.width, it.height) }; invalidate() }
    var film: Film? = null; set(v) { field = v; invalidate() }
    var time = 0L; set(v) { field = v; invalidate() }
    /** The box has corners, and what is outside of it can still be seen. */
    var cropping = false; set(v) { field = v; invalidate() }
    /** Where the whole picture is in this view. */
    val frame = RectF()
    var math: CropMath? = null; private set
    var letters: Lettering? = null; private set
    private var lettersFor: Any? = null

    private val dim = Paint()
    private val edge = Paint().apply { style = Paint.Style.STROKE; color = s.colors.light; strokeWidth = dp(3) / 2f }
    private val corner = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = s.colors.mark; strokeWidth = dp(4).toFloat(); strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val path = Path()
    private var grab = 0
    private var far = false
    private var x0 = 0f
    private var y0 = 0f
    private var box = Box(0.0, 0.0, 0.0, 0.0)
    private var was: Caption? = null

    fun lettering(): Lettering? {
        val f = film; val src = source; val c = f?.words
        if (c == null || src == null) return null
        val key = Triple(c.text, f.shape, src)
        if (key != lettersFor) { lettersFor = key; letters = Lettering(src, f.shape, c.text) }
        return letters
    }
    private fun Film.showsWords() = words?.let { time >= it.from && (time < it.to || it.to >= total) } == true
    private fun kept(f: Film) = RectF(frame.left + f.shape.left * frame.width(), frame.top + f.shape.top * frame.height(), frame.left + f.shape.right * frame.width(), frame.top + f.shape.bottom * frame.height())

    override fun onDraw(c: Canvas) {
        val f = film ?: return; val src = source ?: return
        if (f.showsWords()) lettering()?.let { l ->
            c.save(); c.clipRect(frame); c.translate(frame.left, frame.top); (frame.width() / src.width).let { c.scale(it, it) }
            l.draw(c, f.words!!); c.restore()
        }
        val r = kept(f)
        if (f.cropped || cropping) {
            dim.color = if (cropping) s.colors.back and 0xFFFFFF or 0xB8000000.toInt() else s.colors.back
            val w = width.toFloat(); val h = height.toFloat()
            c.drawRect(0f, 0f, w, r.top, dim); c.drawRect(0f, r.bottom, w, h, dim); c.drawRect(0f, r.top, r.left, r.bottom, dim); c.drawRect(r.right, r.top, w, r.bottom, dim)
        }
        if (!cropping) return
        c.drawRect(r, edge)
        val arm = min(dp(20).toFloat(), min(r.width(), r.height()) / 3)
        path.rewind()
        for (x in listOf(r.left, r.right)) for (y in listOf(r.top, r.bottom)) {
            path.moveTo(if (x == r.left) x + arm else x - arm, y); path.lineTo(x, y); path.lineTo(x, if (y == r.top) y + arm else y - arm)
        }
        if (f.shape.ratio == 0f) {
            val x = r.centerX(); val y = r.centerY(); val half = arm * 0.6f
            if (r.width() > 5 * arm) for (z in listOf(r.top, r.bottom)) { path.moveTo(x - half, z); path.lineTo(x + half, z) }
            if (r.height() > 5 * arm) for (z in listOf(r.left, r.right)) { path.moveTo(z, y - half); path.lineTo(z, y + half) }
        }
        c.drawPath(path, corner)
    }

    private fun hit(x: Float, y: Float): Int {
        val f = film!!; val r = kept(f); val near = dp(32).toFloat()
        val sideX = if (abs(x - r.left) < abs(x - r.right)) CropMath.LEFT else CropMath.RIGHT
        val sideY = if (abs(y - r.top) < abs(y - r.bottom)) CropMath.TOP else CropMath.BOTTOM
        val dx = min(abs(x - r.left), abs(x - r.right)); val dy = min(abs(y - r.top), abs(y - r.bottom))
        if (hypot(dx, dy) < near * 1.2f) return sideX or sideY
        if (f.shape.ratio == 0f) {
            if (dx < min(near, r.width() / 4) && y in r.top..r.bottom && dx <= dy) return sideX
            if (dy < min(near, r.height() / 4) && x in r.left..r.right) return sideY
        }
        return if (r.contains(x, y)) MOVE else 0
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val f = film ?: return false; val m = math ?: return false
        val dx = e.x - x0; val dy = e.y - y0
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                x0 = e.x; y0 = e.y; far = false; was = null
                grab = if (cropping) hit(e.x, e.y) else 0
                box = m.box(f.shape)
                if (!cropping && f.showsWords()) lettering()?.let { l ->
                    val k = frame.width() / source!!.width; val c = f.words!!
                    if (abs(e.x - frame.left - c.x * frame.width()) < max(dp(30).toFloat(), l.width * k / 2) && abs(e.y - frame.top - c.y * frame.height()) < max(dp(30).toFloat(), l.height * k / 2)) was = c
                }
                if (grab != 0 || was != null) parent.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                if (!far && hypot(dx, dy) < dp(6)) return true
                far = true; drag(m, f, dx, dy, false)
            }
            MotionEvent.ACTION_UP -> if (far) drag(m, f, dx, dy, true) else on.tapped()
            MotionEvent.ACTION_CANCEL -> if (far) drag(m, f, 0f, 0f, true)
        }
        return true
    }

    private fun drag(m: CropMath, f: Film, dx: Float, dy: Float, done: Boolean) {
        val c = was
        if (c != null) { val (x, y) = lettering()!!.place(c.x + dx / frame.width(), c.y + dy / frame.height()); return on.words(x, y, done) }
        if (grab == 0) return
        val k = max(frame.width(), frame.height()).toDouble()
        val b = if (grab == MOVE) m.move(f.shape, box, dx / k, dy / k) else m.drag(f.shape, box, grab, dx / k, dy / k)
        on.crop(m.with(f.shape, b), done)
    }

    private companion object { const val MOVE = 16 }
}
