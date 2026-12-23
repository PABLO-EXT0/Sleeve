package space.vortexmc.sleeve

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.LruCache
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Drawings, shapes and text. */
object Marks {
    /** Paths are kept at this many pixels per photo unit, because lines get rough when a whole photo is only 1 wide. */
    const val GRAIN = 4096f
    /** Text is laid out at this size and then scaled, so its lines break the same in the preview and in the saved photo. */
    const val EM = 100f
    /** How much of the color a highlighter puts on the photo. */
    const val SHEER = 0x73000000

    val fonts by lazy { listOf(Fonts.gothic, Fonts.bold, Typeface.create("serif", Typeface.BOLD), Typeface.create("monospace", Typeface.NORMAL), Typeface.create("cursive", Typeface.NORMAL)) }
    private val rub = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    private val blocks = LruCache<Mark.Words, Block>(60)

    /** The canvas is already in pixels of the upright photo. One photo unit is [unit] pixels. */
    fun draw(c: Canvas, e: Edit, unit: Float) {
        if (e.marks.isEmpty()) return
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        c.save()
        c.scale(unit / GRAIN, unit / GRAIN)
        // The eraser needs a layer of its own to leave the photo alone. It only has to be as big as the drawings.
        val layer = e.marks.any { it is Mark.Stroke && it.pen == Mark.Pen.ERASER }
        if (layer) c.saveLayer(RectF().also { r -> e.marks.forEach { if (drawing(it)) r.union(bounds(it)) } }, null)
        p.style = Paint.Style.STROKE
        for (m in e.marks) when (m) {
            is Mark.Stroke -> {
                p.strokeWidth = m.width * GRAIN
                p.color = if (m.pen == Mark.Pen.HIGHLIGHTER) m.color and 0xFFFFFF or SHEER else m.color
                p.xfermode = if (m.pen == Mark.Pen.ERASER) rub else null
                if (m.points.size == 2) c.drawPoint(m.points[0] * GRAIN, m.points[1] * GRAIN, p) else c.drawPath(m.path, p)
            }
            is Mark.Figure -> { p.strokeWidth = m.width * GRAIN; p.color = m.color; p.xfermode = null; c.drawPath(m.path, p) }
            else -> {}
        }
        p.xfermode = null
        if (layer) c.restore()
        c.restore()
        p.style = Paint.Style.FILL
        for (w in e.marks) if (w is Mark.Words) {
            val b = block(w)
            c.save()
            c.concat(place(Matrix(), w, unit, e.shape.mirrored))
            if (w.back != 0 && !w.outline) { p.color = w.back; c.drawRoundRect(-b.x, -b.y, b.x, b.y, EM * 0.24f, EM * 0.24f, p) }
            c.translate(-b.fill.width / 2f, -b.fill.height / 2f)
            b.edge?.draw(c)
            b.fill.draw(c)
            c.restore()
        }
    }

    /** True for what the eraser can rub out. */
    fun drawing(m: Mark) = m is Mark.Figure || m is Mark.Stroke && m.pen != Mark.Pen.ERASER

    /** The space a line or shape takes up, in [GRAIN] pixels. */
    fun bounds(m: Mark) = RectF().apply {
        val width = when (m) {
            is Mark.Stroke -> { m.path.computeBounds(this, true); m.width }
            is Mark.Figure -> { m.path.computeBounds(this, true); m.width }
            else -> return@apply
        }
        (-width / 2 * GRAIN - 2).let { inset(it, it) }
    }

    fun path(s: Mark.Stroke) = Path().apply {
        val p = s.points
        fun at(i: Int) = p[i] * GRAIN
        moveTo(at(0), at(1))
        for (i in 2 until p.size - 2 step 2) quadTo(at(i), at(i + 1), (at(i) + at(i + 2)) / 2, (at(i + 1) + at(i + 3)) / 2)
        lineTo(at(p.size - 2), at(p.size - 1))
    }

    fun path(f: Mark.Figure) = Path().apply {
        val x1 = f.x1 * GRAIN; val y1 = f.y1 * GRAIN; val x2 = f.x2 * GRAIN; val y2 = f.y2 * GRAIN
        val box = RectF(x1, y1, x2, y2).apply { sort() }
        when (f.kind) {
            Mark.Kind.LINE -> { moveTo(x1, y1); lineTo(x2, y2) }
            Mark.Kind.ARROW -> {
                val head = minOf(f.width * GRAIN * 4.2f, hypot(x2 - x1, y2 - y1) * 0.6f)
                val back = atan2(y1 - y2, x1 - x2)
                moveTo(x1, y1); lineTo(x2, y2)
                moveTo(x2 + head * cos(back - SPREAD), y2 + head * sin(back - SPREAD))
                lineTo(x2, y2)
                lineTo(x2 + head * cos(back + SPREAD), y2 + head * sin(back + SPREAD))
            }
            Mark.Kind.BOX -> addRect(box, Path.Direction.CW)
            Mark.Kind.OVAL -> addOval(box, Path.Direction.CW)
        }
        if (f.angle != 0f) transform(Matrix().apply { setRotate(f.angle, box.centerX(), box.centerY()) })
    }
    private const val SPREAD = 0.7f

    /** Adds the way from pixels of a text, with 0, 0 in its middle, to pixels of the photo. A mirrored photo mirrors it back. */
    fun place(m: Matrix, w: Mark.Words, unit: Float, mirrored: Boolean) = m.apply {
        preTranslate(w.x * unit, w.y * unit)
        preRotate(w.angle)
        val s = w.size * unit / EM
        preScale(if (mirrored) -s else s, s)
    }

    /** A text that is only moved, turned or resized keeps its layout. */
    fun block(w: Mark.Words): Block = w.copy(x = 0f, y = 0f, size = 0f, angle = 0f).let { k -> blocks[k] ?: Block(k).also { blocks.put(k, it) } }

    /** A text laid out at [EM] pixels. [x] and [y] are half its width and height, with some room around it. */
    class Block(w: Mark.Words) {
        val fill = layout(w, TextPaint(FLAGS).apply { color = w.color })
        /** What goes behind the letters for an outline. */
        val edge = if (!w.outline) null else layout(w, TextPaint(FLAGS).apply {
            color = w.back; style = Paint.Style.STROKE; strokeWidth = EM * 0.13f; strokeJoin = Paint.Join.ROUND
        })
        val x = (0 until fill.lineCount).maxOf { fill.getLineMax(it) } / 2 + EM * 0.3f
        val y = fill.height / 2f + EM * 0.14f

        private fun layout(w: Mark.Words, p: TextPaint): StaticLayout {
            p.textSize = EM; p.typeface = fonts.getOrElse(w.font) { fonts[0] }
            return StaticLayout.Builder.obtain(w.text, 0, w.text.length, p, maxOf(1, (w.wrap * EM).toInt()))
                .setAlignment(Layout.Alignment.ALIGN_CENTER).setIncludePad(false).setUseLineSpacingFromFallbacks(true).build()
        }
    }
    private const val FLAGS = Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG
}

/** The angle on the photo that looks straight on screen. */
val Shape.level get() = if (mirrored) tilt - turns * 90f else -tilt - turns * 90f
