package space.vortexmc.sleeve

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Bundle
import android.text.TextPaint
import android.text.TextUtils
import android.util.LongSparseArray
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.Future
import kotlin.math.abs
import kotlin.math.hypot

/** The pile of cards while cleaning up. The top one follows the finger: left to delete it, right to keep it. */
@SuppressLint("ViewConstructor")
class Swipes(private val s: Screen) : View(s) {
    var session: Cleanup? = null; set(v) { field = v; flights.clear(); refresh() }
    /** Something was decided, by a swipe or a button. */
    var onDecided: () -> Unit = {}
    var onOpen: (Media) -> Unit = {}

    private val d = resources.displayMetrics.density
    private val scale = resources.configuration.fontScale.coerceIn(1f, 1.3f)
    private val card = RectF()
    private val photo = RectF()
    private val title = 58 * d * scale
    private val pad = 12 * d
    private val slop = ViewConfiguration.get(s).scaledTouchSlop
    private val lively get() = ValueAnimator.areAnimatorsEnabled()

    private val ground = Paint(Paint.ANTI_ALIAS_FLAG).apply { setShadowLayer(14 * d, 0f, 3 * d, 0x50000000) }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val picture = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val large = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.gothic }
    private val small = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.bold; textSize = 15 * d * scale }
    private val clip = Path()
    private val map = Matrix()
    private val play = s.getDrawable(R.drawable.ic_play)!!.mutate().apply { setTint(s.colors.onMark) }

    init { isFocusable = true; defaultFocusHighlightEnabled = false }

    // What the cards show

    private inner class Face(val m: Media) : Thumbs.Target {
        override var wanted: Thumbs.Key? = null
        var thumb: Bitmap? = Thumbs.peek(m)
        var shot: Bitmap? = Previews.peek(m)
        var broken = false
        private var job: Future<*>? = null
        val date: String = Instant.ofEpochMilli(m.taken).atZone(ZoneId.systemDefault()).toLocalDate().let {
            DateTimeFormatter.ofPattern(if (it.year == LocalDate.now().year) MediaGrid.dates.day else MediaGrid.dates.dayYear).format(it)
        }
        val size = bytes(m.size)
        val length = clock(m.duration)

        override fun show(b: Bitmap, instant: Boolean) { thumb = b; invalidate() }

        /** The newest request is served first, so asking again brings a card forward. */
        fun load() {
            if (shot != null || broken) return
            job?.cancel(false)
            job = Previews.load(s, m, m.uri) { b -> post { if (b != null) { shot = b; thumb = null } else if (shot == null) broken = true; invalidate() } }
        }
        fun drop() { job?.cancel(false); wanted = null }
    }

    private val faces = LongSparseArray<Face>()
    private fun face(m: Media): Face = faces[m.id]?.takeIf { it.m == m } ?: Face(m).also { faces.put(m.id, it) }

    /** Keeps the cards around the top one ready, the nearest first, and lets go of the rest. */
    fun refresh() {
        val c = session
        val near = if (c == null) emptyList() else (-BEHIND..AHEAD).mapNotNull(c::card)
        val ids = near.mapTo(HashSet()) { it.id }.apply { flights.forEach { add(it.m.id) } }
        for (i in faces.size() - 1 downTo 0) faces.valueAt(i).let { if (it.m.id !in ids) { it.drop(); faces.removeAt(i) } }
        if (c != null) for (k in AHEAD downTo -BEHIND) c.card(k)?.let { m ->
            val fresh = faces[m.id]?.m != m
            val f = face(m)
            if (f.shot == null && f.thumb == null) Thumbs.load(s, m, dp(120), f)
            if (fresh || k in 0..1) f.load()
        }
        val top = c?.card(0)
        contentDescription = top?.let { (if (it.video) "Video" else "Photo") + ", ${face(it).date}, ${face(it).size}" }
        isClickable = top != null
        invalidate()
    }

    // Moving. The top card has an offset, and the ones below it rise when it has left.

    private class Flight(val m: Media, val color: Int, var x: Float, var y: Float, val bin: Boolean)

    private val flights = ArrayList<Flight>()
    private var x = 0f
    private var y = 0f
    /** How far the cards still are below their places. Below zero when one has come back on top of them. */
    private var rise = 0f
    private var riser: ValueAnimator? = null
    private var mover: ValueAnimator? = null
    val busy get() = flights.isNotEmpty()

    private fun run(ms: Long, done: () -> Unit = {}, step: (Float) -> Unit): ValueAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = if (lively) ms else 0
        interpolator = DecelerateInterpolator(1.6f)
        addUpdateListener { step(it.animatedValue as Float); invalidate() }
        addListener(object : AnimatorListenerAdapter() {
            private var stopped = false
            override fun onAnimationCancel(a: Animator) { stopped = true }
            override fun onAnimationEnd(a: Animator) { if (!stopped) done() }
        })
        start()
    }

    private fun lift(from: Float) { riser?.cancel(); rise = from; riser = run(220) { rise = from * (1 - it) } }

    fun decide(bin: Boolean, speed: Float = 0f) {
        val c = session ?: return
        val m = c.card(0) ?: return
        mover?.cancel()
        val f = Flight(m, c.decided, x, y, bin)
        flights += f
        val from = x
        val to = (if (bin) -1 else 1) * width * 1.35f
        val far = abs(to - from)
        run((far / maxOf(abs(speed), 3.2f * width) * 1000).toLong().coerceIn(120, 340), { flights -= f; refresh(); onDecided() }) { f.x = from + (to - from) * it }
        x = 0f; y = 0f
        c.decide(bin)
        lift(1f)
        refresh(); onDecided()
    }

    fun undo() {
        val c = session ?: return
        mover?.cancel()
        val bin = c.undo() ?: return
        // It may still be on its way out.
        val f = flights.lastOrNull { it.m.id == c.card(0)?.id }
        flights.clear()
        val fromX = f?.x ?: ((if (bin) -1 else 1) * width * 1.2f)
        val fromY = f?.y ?: 0f
        x = fromX; y = fromY
        mover = run(260) { x = fromX * (1 - it); y = fromY * (1 - it) }
        lift(-1f)
        refresh(); onDecided()
    }

    private fun settle() { val a = x; val b = y; mover?.cancel(); mover = run(240) { x = a * (1 - it); y = b * (1 - it) } }

    // Touch

    private var downX = 0f
    private var downY = 0f
    private var startX = 0f
    private var startY = 0f
    private var held = false
    private var dragging = false
    private var apart = 0f
    private var armed = 0
    private var speed: VelocityTracker? = null
    private val far get() = card.width() * 0.3f

    private fun spread(e: MotionEvent) = hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1))

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val m = session?.card(0)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (m == null || !card.contains(e.x, e.y)) return false
                mover?.cancel()
                downX = e.x; downY = e.y; startX = x; startY = y
                held = true; dragging = false; armed = 0
                speed = VelocityTracker.obtain()
            }
            MotionEvent.ACTION_POINTER_DOWN -> if (e.pointerCount == 2) { apart = spread(e); if (dragging) settle(); dragging = false }
            MotionEvent.ACTION_MOVE -> {
                if (!held) return true
                if (e.pointerCount > 1) {
                    // Spreading two fingers opens the photo, where it can be zoomed.
                    if (spread(e) > apart + 3 * slop) { held = false; m?.let(onOpen) }
                    return true
                }
                if (apart > 0) return true
                if (!dragging && hypot(e.x - downX, e.y - downY) > slop) { dragging = true; downX = e.x; downY = e.y; parent.requestDisallowInterceptTouchEvent(true) }
                if (dragging) {
                    x = startX + e.x - downX; y = startY + (e.y - downY) * 0.4f
                    val now = if (x > far) 1 else if (x < -far) -1 else 0
                    if (now != armed) { armed = now; if (now != 0) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                speed?.addMovement(e); speed?.computeCurrentVelocity(1000)
                val v = speed?.xVelocity ?: 0f
                speed?.recycle(); speed = null
                val lifted = e.actionMasked == MotionEvent.ACTION_UP
                val open = held && !dragging && apart == 0f && lifted && x == 0f
                val flicked = abs(v) > 700 * d && v * x > 0
                val gone = dragging && lifted && (flicked || abs(x) > far && (abs(v) < 300 * d || v * x > 0))
                held = false; dragging = false; apart = 0f
                if (gone) decide(x < 0, v) else if (open) performClick() else if (x != 0f || y != 0f) settle()
                return true
            }
        }
        speed?.addMovement(e)
        return true
    }

    override fun performClick(): Boolean { super.performClick(); session?.card(0)?.let(onOpen); return true }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = ImageView::class.java.name
        if (session?.card(0) == null) return
        info.addAction(AccessibilityNodeInfo.AccessibilityAction(R.id.swipe_delete, "Delete"))
        info.addAction(AccessibilityNodeInfo.AccessibilityAction(R.id.swipe_keep, "Keep"))
    }

    override fun performAccessibilityAction(action: Int, args: Bundle?): Boolean {
        if (action != R.id.swipe_delete && action != R.id.swipe_keep) return super.performAccessibilityAction(action, args)
        decide(action == R.id.swipe_delete)
        return true
    }

    /** Where the photo on top is in the window, so it can open from there. */
    fun spot(): ViewerActivity.Spot? {
        val f = session?.card(0)?.let(::face) ?: return null
        area(f, photo)
        val at = IntArray(2).also(::getLocationInWindow)
        return ViewerActivity.Spot(RectF(photo).apply { offset(at[0] + card.left, at[1] + card.top) }, 20 * d)
    }

    // Drawing

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        val room = h - 34 * d
        val wide = minOf(w - 28 * d, maxOf(room, 300 * d), 560 * d)
        card.set((w - wide) / 2, 6 * d, (w + wide) / 2, 6 * d + room)
    }

    /** Where the whole photo fits on its card. */
    private fun area(f: Face, out: RectF) {
        val b = f.shot
        val ratio = if (b != null) b.width / b.height.toFloat() else if (f.m.width > 0 && f.m.height > 0) f.m.width / f.m.height.toFloat() else 1f
        val h = card.height() - title - pad
        val wide = minOf(card.width() - 2 * pad, h * ratio)
        val high = wide / ratio
        out.set((card.width() - wide) / 2, title + (h - high) / 2, (card.width() + wide) / 2, title + (h + high) / 2)
    }

    override fun onDraw(c: Canvas) {
        val q = session ?: return
        // While a card comes back, the others go down, and one of them may already be out of sight.
        for (k in 2 downTo 1) q.card(k)?.let { m ->
            val deep = (k + rise).coerceIn(0f, 2.4f)
            c.save()
            c.translate(0f, 11 * d * deep)
            c.scale(1 - 0.045f * deep, 1 - 0.045f * deep, card.centerX(), card.bottom)
            c.rotate((if ((q.decided + k) % 2 == 0) 1.3f else -1.3f) * minOf(deep, 1f), card.centerX(), card.centerY())
            draw(c, face(m), q.decided + k)
            c.restore()
        }
        q.card(0)?.let { m ->
            val deep = maxOf(rise, 0f)
            c.save()
            c.translate(0f, 11 * d * deep)
            c.scale(1 - 0.045f * deep, 1 - 0.045f * deep, card.centerX(), card.bottom)
            c.rotate((if (q.decided % 2 == 0) 1.3f else -1.3f) * deep, card.centerX(), card.centerY())
            moved(c, face(m), q.decided, x, y, null)
            c.restore()
        }
        for (f in flights) moved(c, face(f.m), f.color, f.x, f.y, f.bin)
    }

    /** A card on its way, turned as if it were held at the bottom. [bin] is known once the finger has let go. */
    private fun moved(c: Canvas, f: Face, color: Int, x: Float, y: Float, bin: Boolean?) {
        c.save()
        c.translate(x, y)
        c.rotate(x / width * 16, card.centerX(), card.bottom)
        draw(c, f, color)
        val part = (abs(x) / far).coerceAtMost(1f)
        if (bin != null || part > 0.05f) stamp(c, bin ?: (x < 0), if (bin != null) 1f else part)
        c.restore()
    }

    private fun draw(c: Canvas, f: Face, color: Int) {
        val (back, ink) = Deck.cards[Math.floorMod(color, Deck.cards.size)]
        ground.color = back
        c.drawRoundRect(card, 30 * d, 30 * d, ground)
        c.save()
        c.translate(card.left, card.top)
        val mid = title / 2 + d
        val end = 20 * d
        small.color = ink
        val w = small.measureText(f.size)
        c.drawText(f.size, card.width() - end - w, mid - (small.ascent() + small.descent()) / 2, small)
        large.color = ink
        val room = card.width() - 3 * end - w
        large.textSize = 42 * d * scale
        large.textSize = (large.textSize * room / large.measureText(f.date)).coerceIn(24 * d, large.textSize)
        c.drawText(f.date, end, mid - (large.ascent() + large.descent()) / 2, large)

        area(f, photo)
        fill.color = ink and 0xFFFFFF or 0x24000000
        c.drawRoundRect(photo, 20 * d, 20 * d, fill)
        val shot = f.shot; val thumb = f.thumb
        if (shot != null || thumb != null) {
            c.save()
            clip.rewind(); clip.addRoundRect(photo, 20 * d, 20 * d, Path.Direction.CW)
            c.clipPath(clip)
            if (shot != null) c.drawBitmap(shot, null, photo, picture) else {
                val b = thumb!!
                val k = maxOf(photo.width(), photo.height()) / b.width
                map.setScale(k, k); map.postTranslate(photo.centerX() - b.width * k / 2, photo.centerY() - b.height * k / 2)
                c.drawBitmap(b, map, picture)
            }
            c.restore()
        } else if (f.broken) {
            val name = TextUtils.ellipsize(f.m.name, small, photo.width() - 2 * end, TextUtils.TruncateAt.MIDDLE).toString()
            c.drawText(name, photo.centerX() - small.measureText(name) / 2, photo.centerY() - 48 * d, small)
        }
        if (f.m.video) {
            fill.color = s.colors.mark
            c.drawCircle(photo.centerX(), photo.centerY(), 32 * d, fill)
            val r = 15 * d
            play.setBounds((photo.centerX() - r).toInt(), (photo.centerY() - r).toInt(), (photo.centerX() + r).toInt(), (photo.centerY() + r).toInt()); play.draw(c)
            val t = small.measureText(f.length)
            fill.color = 0x99000000.toInt(); small.color = -1
            c.drawRoundRect(photo.right - t - 32 * d, photo.bottom - 42 * d, photo.right - 10 * d, photo.bottom - 10 * d, 16 * d, 16 * d, fill)
            c.drawText(f.length, photo.right - t - 21 * d, photo.bottom - 26 * d - (small.ascent() + small.descent()) / 2, small)
        }
        c.restore()
    }

    /** The word that grows with the drag, on the side of the card that stays in view longest. */
    private fun stamp(c: Canvas, bin: Boolean, part: Float) {
        val word = if (bin) "Delete" else "Keep"
        large.textSize = 64 * d; large.color = s.colors.light
        val w = large.measureText(word) + 44 * d
        val h = 76 * d
        val mid = if (bin) card.right - w / 2 - 22 * d else card.left + w / 2 + 22 * d
        c.save()
        c.translate(mid, card.top + title + 58 * d)
        c.rotate(if (bin) 10f else -10f)
        val k = (0.45f + 0.55f * part) * if (part == 1f) 1.06f else 1f
        c.scale(k, k)
        val a = (255 * (part * 1.6f).coerceAtMost(1f)).toInt()
        fill.color = s.colors.light; fill.alpha = a
        c.drawRoundRect(-w / 2 - 4 * d, -h / 2 - 4 * d, w / 2 + 4 * d, h / 2 + 4 * d, 26 * d, 26 * d, fill)
        fill.color = if (bin) s.colors.bin else s.colors.keep; fill.alpha = a
        c.drawRoundRect(-w / 2, -h / 2, w / 2, h / 2, 22 * d, 22 * d, fill)
        large.alpha = a
        c.drawText(word, -w / 2 + 22 * d, -(large.ascent() + large.descent()) / 2, large)
        c.restore()
    }

    private companion object {
        /** Cards that are kept ready below and above the top one. */
        const val AHEAD = 5
        const val BEHIND = 1
    }
}
