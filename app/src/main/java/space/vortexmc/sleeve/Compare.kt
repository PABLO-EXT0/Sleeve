package space.vortexmc.sleeve

import android.annotation.SuppressLint
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.os.Bundle
import android.text.TextUtils
import android.text.format.DateUtils
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.OverScroller
import android.widget.TextView
import androidx.core.view.ViewCompat
import com.davemorrissey.labs.subscaleview.ImageSource
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import kotlin.math.abs

/** What is looked at: how much bigger than the whole photo, and which point of it is in the middle, from 0 to 1 each way. */
data class Sight(val zoom: Float = 1f, val u: Float = 0.5f, val v: Float = 0.5f)

/** A photo of [w] by [h] in a space of [across] by [down]. The same [Sight] shows the same part of any photo, whatever its size. */
class Fit(val w: Float, val h: Float, val across: Float, val down: Float) {
    /** Screen pixels for each pixel of the photo when all of it is seen. */
    val whole = minOf(across / w, down / h)
    /** Close enough to count pixels. */
    val most = maxOf(4f, 3f / whole)

    /** How far the middle has to stay away from the edges. Half means that this side fits as a whole and can't move. */
    private fun rim(space: Float, side: Float, zoom: Float) = minOf(0.5f, space / (2 * side * whole * zoom))
    private fun hold(at: Float, rim: Float) = at.coerceIn(rim, 1 - rim)

    /** What this photo shows of [s]: it never leaves its edges behind. */
    fun seen(s: Sight) = Sight(s.zoom, hold(s.u, rim(across, w, s.zoom)), hold(s.v, rim(down, h, s.zoom)))

    /** A side that fits as a whole has nothing to say about where the other photo is. */
    private fun keep(was: Sight, u: Float, v: Float, zoom: Float): Sight {
        val a = rim(across, w, zoom); val b = rim(down, h, zoom)
        return Sight(zoom, if (a >= 0.5f) was.u else hold(u, a), if (b >= 0.5f) was.v else hold(v, b))
    }

    /** Dragged by [dx] and [dy] pixels on this photo. */
    fun pan(s: Sight, dx: Float, dy: Float): Sight {
        val now = seen(s); val k = whole * s.zoom
        return keep(s, now.u - dx / (w * k), now.v - dy / (h * k), s.zoom)
    }

    /** Zoomed to [to] around a point that is [x] and [y] pixels from the middle of the space. That point of the photo stays where it is. */
    fun zoom(s: Sight, to: Float, x: Float, y: Float): Sight {
        val now = seen(s); val k = whole * s.zoom; val next = whole * to
        return keep(s, now.u + x / (w * k) - x / (w * next), now.v + y / (h * k) - y / (h * next), to)
    }
}

/** One of the two photos. It draws a preview until the full photo is there, which is read in tiles and stays sharp when zoomed in. */
@SuppressLint("ViewConstructor")
class Pane(private val s: Screen, val m: Media, private val sight: () -> Sight, private val change: (Pane, Sight) -> Unit) : FrameLayout(s) {
    private var shot: Bitmap? = Previews.peek(m)
    private var crisp = false
    private var w = maxOf(m.width, 1).toFloat()
    private var h = maxOf(m.height, 1).toFloat()
    var fit = Fit(1f, 1f, 1f, 1f); private set
    private val whole = RectF()
    private val clip = Path()
    private val ink = Paint(Paint.FILTER_BITMAP_FLAG)
    private val z = object : SubsamplingScaleImageView(s) { override fun onTouchEvent(e: MotionEvent) = false }

    init {
        setWillNotDraw(false)
        contentDescription = "Photo, ${m.name}"
        z.orientation = SubsamplingScaleImageView.ORIENTATION_USE_EXIF
        z.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        z.setPanLimit(SubsamplingScaleImageView.PAN_LIMIT_OUTSIDE)
        z.maxScale = 1000f
        var second = false
        z.setOnImageEventListener(object : SubsamplingScaleImageView.DefaultOnImageEventListener() {
            override fun onReady() { if (z.appliedOrientation % 180 == 0) measured(z.sWidth, z.sHeight) else measured(z.sHeight, z.sWidth) }
            override fun onImageLoaded() { crisp = true; place() }
            override fun onImageLoadError(e: Exception) = simple()
            override fun onTileLoadError(e: Exception) = simple()
            /** Some kinds of files can't be read in parts. */
            private fun simple() {
                if (second) return
                second = true
                Previews.slow.execute {
                    val b = Edits.decode(s, m.uri, 4000)
                    post {
                        if (s.isDestroyed) return@post
                        if (b == null) { removeView(z); if (shot == null) s.notice("${m.name} can't be opened") }
                        else { z.orientation = SubsamplingScaleImageView.ORIENTATION_0; z.setImage(ImageSource.bitmap(b)) }
                    }
                }
            }
        })
        addView(z, LayoutParams(-1, -1))
        z.setImage(ImageSource.uri(m.uri))
        if (shot == null) Previews.load(s, m, m.uri) { b -> post { shot = b; if (b != null && m.width <= 0 && !crisp) measured(b.width, b.height); invalidate() } }
    }

    private fun measured(wide: Int, high: Int) { w = wide.toFloat(); h = high.toFloat(); arrange() }
    private fun arrange() { if (width > 0) { fit = Fit(w, h, width.toFloat(), height.toFloat()); place() } }

    override fun onSizeChanged(nw: Int, nh: Int, ow: Int, oh: Int) {
        super.onSizeChanged(nw, nh, ow, oh)
        clip.rewind(); clip.addRoundRect(0f, 0f, nw.toFloat(), nh.toFloat(), dp(24).toFloat(), dp(24).toFloat(), Path.Direction.CW)
        arrange()
    }

    fun place() {
        val at = fit.seen(sight())
        val k = fit.whole * at.zoom
        whole.set(0f, 0f, w * k, h * k); whole.offset(width / 2f - at.u * w * k, height / 2f - at.v * h * k)
        if (z.isReady) z.setScaleAndCenter(whole.width() / if (z.appliedOrientation % 180 == 0) z.sWidth else z.sHeight, PointF(at.u * across(), at.v * down()))
        invalidate()
    }
    /** The size that the tiles are read in. A photo that had to be made smaller to open differs from what the library says. */
    private fun across() = (if (z.appliedOrientation % 180 == 0) z.sWidth else z.sHeight).toFloat()
    private fun down() = (if (z.appliedOrientation % 180 == 0) z.sHeight else z.sWidth).toFloat()

    override fun dispatchDraw(c: Canvas) {
        c.save()
        c.clipPath(clip)
        c.drawColor(s.colors.raised)
        if (!crisp) shot?.let { c.drawBitmap(it, null, whole, ink) }
        super.dispatchDraw(c)
        c.restore()
    }

    // Touch

    private val glider = OverScroller(s)
    private var lastX = 0; private var lastY = 0
    private val glide = object : Runnable {
        override fun run() {
            if (!glider.computeScrollOffset()) return
            val dx = glider.currX - lastX; val dy = glider.currY - lastY
            lastX = glider.currX; lastY = glider.currY
            change(this@Pane, fit.pan(sight(), dx.toFloat(), dy.toFloat()))
            postOnAnimation(this)
        }
    }
    private val pinch = ScaleGestureDetector(s, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean { zoom(sight().zoom * d.scaleFactor, d.focusX, d.focusY); return true }
    }).apply { isQuickScaleEnabled = false }
    private val taps = GestureDetector(s, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onScroll(a: MotionEvent?, b: MotionEvent, dx: Float, dy: Float): Boolean { change(this@Pane, fit.pan(sight(), -dx, -dy)); return true }
        override fun onFling(a: MotionEvent?, b: MotionEvent, vx: Float, vy: Float): Boolean {
            lastX = 0; lastY = 0
            glider.fling(0, 0, vx.toInt(), vy.toInt(), -100_000, 100_000, -100_000, 100_000)
            postOnAnimation(glide)
            return true
        }
        override fun onDoubleTap(e: MotionEvent): Boolean {
            val from = sight().zoom
            val to = if (from > 1.01f) 1f else (1 / fit.whole).coerceIn(2.5f, fit.most)
            val x = e.x; val y = e.y
            android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 240
                addUpdateListener { zoom(from * Math.pow((to / from).toDouble(), (it.animatedValue as Float).toDouble()).toFloat(), x, y) }
                start()
            }
            return true
        }
    })

    private fun zoom(to: Float, x: Float, y: Float) = change(this, fit.zoom(sight(), to.coerceIn(1f, fit.most), x - width / 2f, y - height / 2f))

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) { glider.forceFinished(true); removeCallbacks(glide) }
        pinch.onTouchEvent(e)
        taps.onTouchEvent(e)
        return true
    }

    fun close() { glider.forceFinished(true); z.recycle() }
}

/** Two photos on one screen that zoom and move together, to find the better one. */
class CompareActivity : Screen() {
    private lateinit var body: LinearLayout
    private var panes: List<Pane> = emptyList()
    private val sights = arrayOf(Sight(), Sight())
    private var together = true
    /** The one that was touched last. The other takes its place when they move together again. */
    private var last = 0
    private lateinit var link: TextView
    private val refresh: () -> Unit = { update() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setUp()
        if (!mayRead()) return finish()
        link = pill("Together", R.drawable.ic_together) { join(!together) }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(row(
                iconButton(R.drawable.ic_back, "Back", colors.ink) { finish() }.apply { background = ripple(colors.cream, 24) },
                View(context), link, pill("Keep both", null) { finish() },
            ).apply {
                getChildAt(1).layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
                for (i in 2..3) getChildAt(i).layoutParams = LinearLayout.LayoutParams(-2, dp(48)).apply { marginStart = dp(8) }
                setPadding(dp(14), dp(8), dp(14), dp(8))
            })
        }
        body = LinearLayout(this).apply { isMotionEventSplittingEnabled = false }
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(FrameLayout(this).apply { addView(root) })
        root.insets { l, t, r, b -> root.setPadding(l, t, r, b + dp(4)) }
        turn(resources.configuration)
        join(true)
        Library.listen(refresh)
        if (Library.loaded) update() else Library.start()
    }

    private fun pill(label: String, icon: Int?, tap: () -> Unit) = text(label, 15f, colors.ink, Fonts.bold).apply {
        gravity = Gravity.CENTER; background = ripple(colors.cream, 24); isFocusable = true
        setPaddingRelative(dp(if (icon == null) 20 else 14), 0, dp(20), 0); compoundDrawablePadding = dp(7)
        if (icon != null) setCompoundDrawablesRelativeWithIntrinsicBounds(getDrawable(icon)!!.mutate(), null, null, null)
        setOnClickListener { tap() }
    }

    private fun join(on: Boolean) {
        together = on
        val ink = if (on) colors.onMark else colors.text
        link.background = ripple(if (on) colors.mark else colors.raised, 24)
        link.setTextColor(ink); link.compoundDrawablesRelative[0].setTint(ink)
        link.isSelected = on
        link.contentDescription = if (on) "Zoom both together, on" else "Zoom both together, off"
        if (on) { sights[1 - last] = sights[last]; panes.forEach { it.place() } }
    }

    private fun update() {
        if (!Library.loaded || isFinishing) return
        val ids = intent.getLongArrayExtra("ids") ?: return finish()
        val items = ids.toList().mapNotNull { id -> Library.all.firstOrNull { it.id == id } }
        if (items.size < 2) return finish()
        if (panes.isEmpty()) fill(items)
    }

    private fun fill(items: List<Media>) {
        panes = items.mapIndexed { i, m ->
            Pane(this, m, { sights[i] }) { p, s ->
                last = i; sights[i] = s
                if (together) { sights[1 - i] = s; panes.forEach { it.place() } } else p.place()
            }
        }
        items.forEachIndexed { i, m ->
            body.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(panes[i], LinearLayout.LayoutParams(-1, 0, 1f))
                addView(facts(m, items[1 - i]), LinearLayout.LayoutParams(-1, -2))
            }, LinearLayout.LayoutParams(0, 0, 1f))
        }
        turn(resources.configuration)
    }

    private fun facts(m: Media, other: Media): View {
        fun number(t: String, more: Boolean, less: Boolean) = text(t, 13f, if (more) colors.mark else colors.soft, if (more) Fonts.bold else Fonts.sans).apply {
            isSingleLine = true; contentDescription = t + if (more) ", larger" else if (less) ", smaller" else ""
        }
        fun line(t: TextView) = t.apply { isSingleLine = true; ellipsize = TextUtils.TruncateAt.MIDDLE }
        val area = m.width.toLong() * m.height; val beside = other.width.toLong() * other.height
        val words = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(line(text(m.name, 15f, font = Fonts.bold)))
            addView(line(text(DateUtils.formatDateTime(context, m.taken, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_ABBREV_ALL), 13f, colors.soft)).apply { setPadding(0, dp(4), 0, dp(4)) })
            addView(row(number(bytes(m.size), m.size > other.size, m.size < other.size), number("${m.width} x ${m.height}", area > beside, area < beside).apply { setPaddingRelative(dp(14), 0, 0, 0) }))
        }
        return row(words, button("Keep this one") { keep(m, other) }.apply { setPadding(dp(18), 0, dp(18), 0); contentDescription = "Keep ${m.name}" }).apply {
            setPadding(dp(6), dp(8), 0, dp(12))
            words.layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(10) }
            getChildAt(1).layoutParams = LinearLayout.LayoutParams(-2, dp(48))
        }
    }

    private fun keep(m: Media, other: Media) = actions.trash(listOf(other), { "Kept ${m.name}, the other one is in the trash" }) { finish() }

    /** One above the other, or next to each other on a screen that is wider than tall. */
    private fun turn(c: Configuration) {
        val wide = c.screenWidthDp > c.screenHeightDp
        body.orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        for (i in 0 until body.childCount) body.getChildAt(i).layoutParams =
            (if (wide) LinearLayout.LayoutParams(0, -1, 1f) else LinearLayout.LayoutParams(-1, 0, 1f)).apply { setMargins(dp(if (wide && i > 0) 6 else 14), 0, dp(if (wide && i == 0) 6 else 14), 0) }
    }

    override fun onConfigurationChanged(newConfig: Configuration) { super.onConfigurationChanged(newConfig); turn(newConfig) }

    override fun onDestroy() { Library.ignore(refresh); panes.forEach { it.close() }; super.onDestroy() }

    companion object {
        fun open(s: Screen, two: List<Media>) = s.startActivity(Intent(s, CompareActivity::class.java).putExtra("ids", LongArray(2) { two[it].id }))
    }
}
