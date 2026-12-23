package space.vortexmc.sleeve

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import java.util.concurrent.Executors
import kotlin.math.hypot

/**
 * Shows the photo with its edit applied. One finger belongs to the open tool, two fingers zoom and move the picture.
 * The slow part of the edit runs in the background and only the newest request counts, so sliders never queue up work.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class EditorView(private val ed: EditorActivity) : View(ed) {
    /** The upright original at preview size. */
    var photo: Bitmap? = null; private set
    /** The original with mosaic and colour applied. */
    private var pixels: Bitmap? = null
    /** The newest picture there is, for a tool that draws it itself. */
    val shown: Bitmap? get() = pixels ?: photo
    private var pixelsOf: Pair<Look, List<Mark>>? = null
    /** Shows the untouched photo while the compare button is held. */
    var plain = false; set(v) { field = v; invalidate() }

    /** From pixels of [photo] to pixels of this view, and back. Up to date after every draw. */
    val toView = Matrix()
    val toPhoto = Matrix()
    /** Where the finished picture (without its frame) sits in this view. */
    val picture = RectF()
    /** View pixels per photo unit, for turning a brush size on screen into a mark's width. */
    val unit: Float get() = photo?.let { toView.mapRadius(maxOf(it.width, it.height).toFloat()) } ?: 1f

    private var zoom = 1f
    private var panX = 0f
    private var panY = 0f
    private val smooth = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    fun show(b: Bitmap) { photo = b; pixels = null; pixelsOf = null; refresh() }

    /** Call after the edit changed. */
    fun refresh() {
        invalidate()
        val src = photo ?: return
        val e = ed.edit
        val key = e.look.copy(vignette = 0f, own = "", amount = 1f) to e.marks.filterIsInstance<Mark.Mosaic>()
        if (key == pixelsOf) { asked = null; latest++; return }
        if (key == asked) return
        asked = key
        val turn = ++latest
        worker.execute {
            if (turn != latest) return@execute
            val out = try { Render.pixels(src, e) } catch (x: OutOfMemoryError) { null }
            main.post {
                if (asked == null) return@post // Meanwhile the edit went back to what is already on screen.
                if (out == null) { asked = null; return@post }
                // An older result still shows while a newer one is on its way, so a dragged slider moves the picture all the time.
                pixels = out; pixelsOf = key
                if (asked == key) asked = null
                invalidate()
            }
        }
    }
    private var asked: Pair<Look, List<Mark>>? = null
    /** False while the picture still shows an older edit. */
    val settled get() = asked == null
    @Volatile private var latest = 0

    fun resetZoom() { zoom = 1f; panX = 0f; panY = 0f; invalidate() }

    override fun onDraw(c: Canvas) {
        val src = photo ?: return
        val e = if (plain) Edit(shape = ed.edit.shape) else ed.edit
        val b = if (plain) src else pixels ?: src
        if (ed.tool?.ownsCanvas == true && !plain) { ed.tool?.draw(c); return }
        val (w, h) = Render.size(b.width, b.height, e)
        val pad = dp(14).toFloat()
        val fit = minOf((width - 2 * pad) / w, (height - 2 * pad) / h) * zoom
        c.save()
        c.translate((width - w * fit) / 2 + panX, (height - h * fit) / 2 + panY)
        c.scale(fit, fit)
        Render.draw(c, b, e, smooth)
        c.restore()
        // The same placement, for the tools.
        val inner = Frames.place(e.shape.outWidth(b.width, b.height), e.shape.outHeight(b.width, b.height), e.frame)
        toView.set(e.shape.matrix(b.width, b.height))
        toView.postTranslate(inner.left, inner.top)
        toView.postScale(fit, fit)
        toView.postTranslate((width - w * fit) / 2 + panX, (height - h * fit) / 2 + panY)
        toView.invert(toPhoto)
        picture.set(inner)
        Matrix().apply { postScale(fit, fit); postTranslate((width - w * fit) / 2 + panX, (height - h * fit) / 2 + panY) }.mapRect(picture)
        if (!plain) ed.tool?.draw(c)
    }

    private var two = false
    private var lastX = 0f
    private var lastY = 0f
    private var lastGap = 0f

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (photo == null || ed.busy) return false
        val tool = ed.tool
        if (tool != null && (tool.ownsCanvas || !two && tool.wantsTwoFingers)) return tool.touch(e)
        if (e.actionMasked == MotionEvent.ACTION_POINTER_DOWN && e.pointerCount == 2) {
            // A second finger means zoom, so whatever the first one had begun is dropped.
            if (!two) MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }.let { tool?.touch(it); it.recycle() }
            two = true; pair(e)
            return true
        }
        if (two) {
            when (e.actionMasked) {
                MotionEvent.ACTION_MOVE -> if (e.pointerCount >= 2) {
                    val x = lastX; val y = lastY; val gap = lastGap
                    pair(e)
                    val next = (zoom * lastGap / maxOf(1f, gap)).coerceIn(1f, 8f)
                    val k = next / zoom
                    zoom = next
                    panX = (lastX - width / 2f) - (x - width / 2f - panX) * k
                    panY = (lastY - height / 2f) - (y - height / 2f - panY) * k
                    hold(); invalidate()
                }
                MotionEvent.ACTION_POINTER_UP -> if (e.pointerCount <= 2) lastGap = 0f else pair(e)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> two = false
            }
            return true
        }
        return tool?.touch(e) ?: true
    }

    private fun pair(e: MotionEvent) {
        lastX = (e.getX(0) + e.getX(1)) / 2; lastY = (e.getY(0) + e.getY(1)) / 2
        lastGap = hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1))
    }

    private fun hold() {
        val x = width * (zoom - 1) / 2; val y = height * (zoom - 1) / 2
        panX = panX.coerceIn(-x, x); panY = panY.coerceIn(-y, y)
    }

    private companion object {
        val worker = Executors.newSingleThreadExecutor()
        val main = Handler(Looper.getMainLooper())
    }
}
