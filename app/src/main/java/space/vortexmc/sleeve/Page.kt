package space.vortexmc.sleeve

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.OverScroller
import com.davemorrissey.labs.subscaleview.ImageSource
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import java.util.concurrent.Future
import kotlin.math.abs

private fun mix(a: RectF, b: RectF, t: Float, out: RectF) = out.set(mix(a.left, b.left, t), mix(a.top, b.top, t), mix(a.right, b.right, t), mix(a.bottom, b.bottom, t))

/**
 * One photo or video. It fills the screen, but only shows the picture itself. Everything that can be on it (thumbnail, preview, tiles,
 * moving picture, video) is laid over the same rectangle, so resting, Focus, zooming, opening and closing are all one thing: moving that rectangle.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class Page(private val v: ViewerActivity) : FrameLayout(v) {
    var media: Media? = null; private set
    /** How many pages away from the middle this one is. */
    var pos = 0f
    /** Where the photo rests when it isn't zoomed. */
    val box = RectF()
    /** The part of the screen it covers right now, and how round that is. */
    val seen = RectF()
    var round = 0f; private set
    private val whole = RectF()
    private val scratch = RectF()
    private val card = RectF()
    private val clip = Path()
    private val map = Matrix()

    private var ratio = 1f
    private var thumb: Bitmap? = null
    private var shot: Bitmap? = null
    private var shotAlpha = 1f
    private var moving: AnimatedImageDrawable? = null
    private var tiles: SubsamplingScaleImageView? = null
    private var crisp = false
    private var asked = false
    /** What is showing is from before the file was changed. */
    private var stale = false
    private var texture: TextureView? = null
    private var job: Future<*>? = null
    private val ink = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    private val play = ImageView(v).apply {
        setImageResource(R.drawable.ic_play); imageTintList = ColorStateList.valueOf(v.colors.onMark)
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(v.colors.mark) }
        setPadding(dp(18), dp(18), dp(18), dp(18)); contentDescription = "Play"; visibility = GONE
        setOnClickListener { v.playback.toggle() }
    }

    init {
        layoutParams = ViewGroup.LayoutParams(-1, -1)
        addView(play, LayoutParams(dp(68), dp(68), Gravity.CENTER))
        // Only screen readers get here. Real taps go through the stage.
        setOnClickListener { v.tap() }
        defaultFocusHighlightEnabled = false
    }

    override fun onTouchEvent(e: MotionEvent) = true
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) { super.onLayout(changed, l, t, r, b); if (changed) rest(); place() }

    // Loading

    fun bind(m: Media) {
        val old = media
        media = m
        contentDescription = v.spoken(m)
        if (old != null && old.id == m.id && old.modified == m.modified && old.size == m.size) return
        // After a small edit such as a rotation, the old picture stays up until the new one is ready.
        if (old?.id != m.id) {
            clear(); media = m
            ratio = if (m.width > 0 && m.height > 0) m.width / m.height.toFloat() else 1f
            if (m.id != -1L) thumb = Thumbs.peek(m)
        } else stale = true
        play.visibility = if (m.video) VISIBLE else GONE
        job?.cancel(false)
        val ready = Previews.peek(m)
        if (ready != null) picture(ready) else job = Previews.load(v, m, v.uri(m)) { b ->
            post { if (media == m && !v.isDestroyed) { picture(b); v.calm() } }
        }
        place(); v.calm()
    }

    private fun picture(b: Bitmap?) {
        if (stale) { stale = false; dropTiles(); moving?.stop(); moving = null }
        if (b == null) return
        val was = thumb.takeIf { shot == null && isShown }
        shot = b
        shape(b.width / b.height.toFloat())
        if (was == null) { thumb = null; shotAlpha = 1f } else v.run(140, { thumb = null }) { shotAlpha = it; invalidate() }
        invalidate()
    }

    /** The true shape, for files the phone's library had wrong or didn't know. */
    fun shape(r: Float) { if (abs(r / ratio - 1) > 0.02f) { ratio = r; v.placeAll() } }

    /** Reads the full photo. Left until things are at rest, so it never costs a swipe a frame. */
    fun sharpen() {
        val m = media ?: return
        if (m.video || asked || flying) return
        asked = true
        if (!m.animated) return tile(m)
        Previews.slow.execute {
            val d: Drawable? = try {
                ImageDecoder.decodeDrawable(if (m.locked) Locked.source(m) else ImageDecoder.createSource(v.contentResolver, v.uri(m))) { d, i, _ -> if (!i.isAnimated) d.setTargetSize(1, 1) }
            } catch (e: Exception) { null }
            post {
                if (media != m || v.isDestroyed) return@post
                if (d is AnimatedImageDrawable) { shape(d.intrinsicWidth / d.intrinsicHeight.toFloat()); moving = d; d.callback = this; place(); awake(v.now() == m) } else tile(m)
            }
        }
    }

    /** Only the photo in front moves. */
    fun awake(on: Boolean) { moving?.let { if (on) it.start() else it.stop() } }
    override fun verifyDrawable(who: Drawable) = who === moving || super.verifyDrawable(who)

    /** The full photo, read in tiles, so even huge files zoom without using much memory. This view only draws; [place] tells it where. */
    private fun tile(m: Media) {
        val z = object : SubsamplingScaleImageView(v) { override fun onTouchEvent(e: MotionEvent) = false }
        z.orientation = SubsamplingScaleImageView.ORIENTATION_USE_EXIF
        if (m.locked) { z.setRegionDecoderFactory { LockedRegions(m) }; z.setBitmapDecoderFactory { LockedWhole(m) } }
        z.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        z.setMinimumTileDpi(160)
        z.setPanLimit(SubsamplingScaleImageView.PAN_LIMIT_OUTSIDE)
        z.maxScale = 1000f
        var second = false
        z.setOnImageEventListener(object : SubsamplingScaleImageView.DefaultOnImageEventListener() {
            override fun onReady() = place()
            override fun onImageLoaded() {
                if (tiles !== z) return
                crisp = true
                if (z.appliedOrientation % 180 == 0) shape(z.sWidth / z.sHeight.toFloat()) else shape(z.sHeight / z.sWidth.toFloat())
                place()
            }
            override fun onImageLoadError(e: Exception) = simple()
            override fun onTileLoadError(e: Exception) = simple()
            /** Some kinds of files can't be read in parts. */
            private fun simple() {
                if (second) return
                second = true
                Previews.slow.execute {
                    val b = if (m.locked) Locked.decode(m, 3000) else Edits.decode(v, v.uri(m), 3000)
                    post {
                        if (media != m || tiles !== z) return@post
                        if (b == null) { dropTiles(); if (shot == null && v.now() == m) v.notice("This file can't be opened") }
                        else { z.orientation = SubsamplingScaleImageView.ORIENTATION_0; z.setImage(ImageSource.bitmap(b)) }
                    }
                }
            }
        })
        tiles = z
        addView(z, 0, LayoutParams(-1, -1))
        place()
        if (!m.locked) return z.setImage(ImageSource.uri(v.uri(m)))
        // The view can only look up how a photo is turned in files it can open itself.
        Previews.slow.execute { val turn = Locked.turn(m); post { if (tiles === z) { z.orientation = turn; z.setImage(ImageSource.uri(v.uri(m))) } } }
    }

    private fun dropTiles() { tiles?.let { removeView(it); it.recycle() }; tiles = null; crisp = false; asked = false }

    fun clear() {
        job?.cancel(false)
        halt(); start = null; goal = null; zoom = 1f
        dropTiles(); videoGone()
        moving?.stop(); moving = null
        thumb = null; shot = null; media = null; stale = false
    }

    // Video

    fun surface(): TextureView = TextureView(v).also {
        texture?.let(::removeView)
        texture = it
        it.alpha = 0f; it.pivotX = 0f; it.pivotY = 0f
        addView(it, 0, LayoutParams(-1, -1))
        place()
    }

    fun videoReady() { texture?.alpha = 1f }
    fun videoGone() { if (texture == null) return showPlay(true); removeView(texture); texture = null; showPlay(true); place() }
    fun showPlay(on: Boolean) { play.visibility = if (on && media?.video == true) VISIBLE else GONE }
    fun onPlay(x: Float, y: Float) = play.visibility == VISIBLE && abs(x - seen.centerX()) < play.width / 2 && abs(y - seen.centerY()) < play.height / 2

    // Where it is

    var zoom = 1f; private set
    private var cx = 0f
    private var cy = 0f
    val zoomed get() = zoom > 1.01f
    /** 0 at rest, 1 once zoomed enough to have the screen to itself. */
    val alone get() = ((zoom - 1) / 0.35f).coerceIn(0f, 1f)

    /** While opening, closing or landing, the card is on its way from [start] to [goal], or to its normal place if there is no goal. */
    private var start: RectF? = null
    private var goal: RectF? = null
    private var startRound = 0f
    private var goalRound = 0f
    private var way = 1f
    val flying get() = start != null

    private fun fit(area: RectF, out: RectF) {
        val w = minOf(area.width(), area.height() * ratio)
        val h = w / ratio
        out.set(area.centerX() - w / 2, area.centerY() - h / 2, area.centerX() + w / 2, area.centerY() + h / 2)
    }

    /** The middle may move just enough to show every edge. While the photo is smaller than the screen, it drifts from the card's middle to the screen's. */
    private fun low(size: Float, rest: Float, middle: Float, screen: Int) = when {
        size > screen -> screen - size / 2
        size <= rest || rest >= screen -> middle
        else -> mix(middle, screen / 2f, (size - rest) / (screen - rest))
    }
    private fun high(size: Float, rest: Float, middle: Float, screen: Int) = if (size > screen) size / 2 else low(size, rest, middle, screen)

    fun place() {
        val m = media ?: return
        if (width == 0) return
        // A video that fills the screen covers all of it, and loses what doesn't fit at the sides or at top and bottom.
        val filling = m.video && texture != null && !flying && v.playback.filled
        if (filling) {
            val w = maxOf(width.toFloat(), height * ratio)
            box.set((width - w) / 2, (height - w / ratio) / 2, (width + w) / 2, (height + w / ratio) / 2)
            zoom = 1f; cx = box.centerX(); cy = box.centerY()
        } else {
            v.area(m, scratch); fit(scratch, box)
            if (v.focus > 0) { card.set(box); scratch.set(0f, 0f, width.toFloat(), height.toFloat()); fit(scratch, whole); mix(card, whole, v.focus, box) }
        }
        val w = box.width() * zoom; val h = box.height() * zoom
        cx = cx.coerceIn(low(w, box.width(), box.centerX(), width), high(w, box.width(), box.centerX(), width))
        cy = cy.coerceIn(low(h, box.height(), box.centerY(), height), high(h, box.height(), box.centerY(), height))
        whole.set(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2)
        round = 0f
        val from = start
        if (from == null) seen.set(whole) else {
            scratch.set(goal ?: whole)
            mix(from, scratch, way, seen)
            round = mix(startRound, if (goal == null) round else goalRound, way)
            // Like a thumbnail: always filled, and cut at the sides if the shape differs.
            val k = maxOf(seen.width() / ratio, seen.height()) / 2
            whole.set(seen.centerX() - k * ratio, seen.centerY() - k, seen.centerX() + k * ratio, seen.centerY() + k)
        }
        clip.rewind()
        clip.addRoundRect(seen, round, round, Path.Direction.CW)

        tiles?.let { z ->
            v.area(null, scratch)
            z.setPadding(scratch.left.toInt(), scratch.top.toInt(), width - scratch.right.toInt(), height - scratch.bottom.toInt())
            z.alpha = if (flying) 0f else 1f
            if (z.isReady && !flying) {
                val s = whole.width() / if (z.appliedOrientation % 180 == 0) z.sWidth else z.sHeight
                z.setScaleAndCenter(s, PointF((width / 2 - whole.left) / s, (height / 2 - whole.top) / s))
            }
        }
        texture?.let { it.scaleX = whole.width() / width; it.scaleY = whole.height() / height; it.translationX = whole.left; it.translationY = whole.top }
        moving?.setBounds(whole.left.toInt(), whole.top.toInt(), whole.right.toInt(), whole.bottom.toInt())
        play.translationX = seen.centerX() - width / 2f; play.translationY = seen.centerY() - height / 2f
        play.scaleX = (minOf(seen.width(), seen.height()) / dp(150)).coerceAtMost(1f); play.scaleY = play.scaleX
        invalidate()
        if (v.now() == m) v.zoomMoved(this)
    }

    override fun dispatchDraw(c: Canvas) {
        val n = c.save()
        c.clipPath(clip)
        c.drawColor(Color.BLACK)
        val d = moving
        if (d != null) d.draw(c)
        else if (!crisp || flying) {
            thumb?.let { b ->
                val k = maxOf(seen.width(), seen.height()) / b.width
                map.setScale(k, k); map.postTranslate(seen.centerX() - b.width * k / 2, seen.centerY() - b.height * k / 2)
                ink.alpha = 255; c.drawBitmap(b, map, ink)
            }
            shot?.let { ink.alpha = (shotAlpha * 255).toInt(); c.drawBitmap(it, null, whole, ink) }
        }
        super.dispatchDraw(c)
        c.restoreToCount(n)
    }

    // Moving it

    private var motion: ValueAnimator? = null
    private val glider = OverScroller(v)
    private val glide = object : Runnable {
        override fun run() { if (glider.computeScrollOffset()) { cx = glider.currX.toFloat(); cy = glider.currY.toFloat(); place(); postOnAnimation(this) } }
    }

    /** Stops zooming and gliding where they are. */
    fun halt() { motion?.cancel(); glider.forceFinished(true); removeCallbacks(glide) }
    fun rest() { if (zoom != 1f) { halt(); zoom = 1f; place() } }

    private fun most() = maxOf(5f, 1.2f * maxOf(width / box.width(), height / box.height()), 3f * (media?.width ?: 0) / box.width())
    /** True if the photo has nothing more to show in this direction, so the finger can go on to the next photo. */
    fun atEdge(dx: Float) = if (dx > 0) whole.left >= -1 else whole.right <= width + 1

    fun panBy(dx: Float, dy: Float) { cx += dx; cy += dy; place() }

    private fun aim(to: Float, x: Float, y: Float) { val k = to / zoom; cx = x + (cx - x) * k; cy = y + (cy - y) * k; zoom = to }
    fun pinch(by: Float, x: Float, y: Float) = aim((zoom * by).coerceIn(1f, most() * 1.3f), x, y)

    fun zoomTo(to: Float, x: Float = width / 2f, y: Float = height / 2f, done: () -> Unit = {}) {
        halt()
        val z0 = zoom; val x0 = cx; val y0 = cy
        aim(to, x, y); place()
        val x1 = cx; val y1 = cy
        zoom = z0; cx = x0; cy = y0
        motion = v.run(260, done) { zoom = mix(z0, to, it); cx = mix(x0, x1, it); cy = mix(y0, y1, it); place() }
    }

    fun doubleTap(x: Float, y: Float) = if (zoomed) zoomTo(1f) else zoomTo(maxOf(2.5f, width / box.width()).coerceAtMost(most()), x, y)

    /** The finger has let go. */
    fun release(vx: Float, vy: Float, x: Float, y: Float) {
        if (zoom < 1.05f) { if (zoom != 1f) zoomTo(1f) }
        else if (zoom > most()) zoomTo(most(), x, y)
        else {
            val w = whole.width(); val h = whole.height()
            glider.fling(cx.toInt(), cy.toInt(), vx.toInt(), vy.toInt(),
                low(w, box.width(), box.centerX(), width).toInt(), high(w, box.width(), box.centerX(), width).toInt(),
                low(h, box.height(), box.centerY(), height).toInt(), high(h, box.height(), box.centerY(), height).toInt())
            postOnAnimation(glide)
        }
    }

    fun fly(from: RectF, fromRound: Float, to: RectF?, toRound: Float, ms: Long, step: (Float) -> Unit = {}, done: () -> Unit) {
        start = RectF(from); startRound = fromRound; goal = to; goalRound = toRound; way = 0f
        place()
        v.run(ms, { if (to == null) { start = null; place() }; done() }) { way = it; place(); step(it) }
    }

    /** Where the photo is once its page is moved, turned and scaled by a drag. */
    fun dragged(by: View): RectF = RectF(seen).also { by.matrix.mapRect(it) }
}
