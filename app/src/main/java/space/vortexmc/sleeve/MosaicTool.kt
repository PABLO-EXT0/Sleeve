package space.vortexmc.sleeve

import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.hypot

/** Brush or box. The squares show under the finger at once, and stay as a stand-in until the picture itself has caught up. */
class MosaicTool(ed: EditorActivity) : Tool(ed, R.drawable.ic_mosaic, "Mosaic") {
    private enum class Doing { NOTHING, BRUSH, NEW, MOVE, RESIZE }

    private var boxes = false
    /** Both from 0 to 1, as on the sliders. */
    private var brush = 0.35f
    private var square = 0f
    /** The place of the selected box in the list of marks, or -1. */
    private var picked = -1

    private lateinit var brushButton: LinearLayout
    private lateinit var boxButton: LinearLayout
    private lateinit var remove: View
    private lateinit var removeAll: View
    private lateinit var brushSlide: Slide
    private lateinit var squareSlide: Slide

    private var doing = Doing.NOTHING
    private var before = Edit()
    private val points = ArrayList<Float>()
    private var layer: Layer? = null
    private val waiting = ArrayList<Layer>()
    private var startX = 0f
    private var startY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var moved = false
    private var seen = false
    private var corner = 0
    /** Corners in view pixels: the box when the gesture began, and as it is now. */
    private val from = FloatArray(8)
    private val box = FloatArray(8)
    private val point = FloatArray(2)
    /** A size being chosen, in view pixels, shown in the middle of the photo. */
    private var sample = 0f
    private var sampleRound = true

    private val slop = ViewConfiguration.get(ed).scaledTouchSlop
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeJoin = Paint.Join.ROUND }
    private val hard = Paint().apply { isFilterBitmap = false; isAntiAlias = false }
    private val path = Path()
    private val spot = RectF()

    override fun panel(): View {
        val show = { v: Float -> Math.round(1 + v * 99).toString() }
        brushSlide = Slide(ed, "Brush size", 0f, 1f, brush, show) { v, up -> brush = v; sample = if (up) 0f else brushSize; sampleRound = true; ed.view.invalidate() }
        squareSlide = Slide(ed, "Square size", 0f, 1f, 0f, show) { v, up ->
            square = v
            val m = chosen
            if (ed.view.photo == null) Unit else if (m == null) { sample = if (up) 0f else squareUnits * ed.view.unit; sampleRound = false; ed.view.invalidate() }
            else swap(m.copy(square = squareUnits)).let { if (up) ed.commit(it) else ed.preview(it) }
        }
        brushButton = mode(R.drawable.ic_mosaic_brush, "Brush", false)
        boxButton = mode(R.drawable.ic_mosaic_box, "Box", true)
        remove = action("Delete box") { picked.let { i -> picked = -1; ed.commit(ed.edit.copy(marks = ed.edit.marks.filterIndexed { n, _ -> n != i })) }; update() }
        removeAll = action("Remove all") { waiting.clear(); ed.commit(ed.edit.copy(marks = ed.edit.marks.filter { it !is Mark.Mosaic })); update() }
        return LinearLayout(ed).apply {
            orientation = LinearLayout.VERTICAL
            addView(ed.row().apply { for (s in listOf(brushSlide, squareSlide)) addView(s, LinearLayout.LayoutParams(0, -2, 1f)) }, LinearLayout.LayoutParams(-1, -2))
            addView(ed.row(brushButton, boxButton, View(ed), remove, removeAll).apply {
                setPadding(dp(14), dp(6), dp(14), 0)
                (getChildAt(2).layoutParams as LinearLayout.LayoutParams).apply { width = 0; height = 1; weight = 1f }
            }, LinearLayout.LayoutParams(-1, -2))
        }
    }

    private fun mode(icon: Int, name: String, on: Boolean) = ed.tool(icon, name) { boxes = on; picked = -1; update() }.apply {
        layoutParams = LinearLayout.LayoutParams(dp(76), dp(56)).apply { marginEnd = dp(6) }
    }

    private fun action(name: String, tap: () -> Unit) = ed.tool(R.drawable.ic_trash, name) { tap() }.apply {
        layoutParams = LinearLayout.LayoutParams(dp(88), dp(56))
    }

    /** Sets the buttons and sliders from what is chosen. */
    private fun update() {
        for ((b, on) in listOf(brushButton to !boxes, boxButton to boxes)) {
            b.isSelected = on
            b.background = ed.ripple(if (on) ed.colors.mark else ed.colors.raised, 16)
            val tint = if (on) ed.colors.onMark else ed.colors.text
            (b.getChildAt(0) as ImageView).imageTintList = ColorStateList.valueOf(tint)
            (b.getChildAt(1) as TextView).setTextColor(tint)
        }
        brushSlide.visibility = if (boxes) View.GONE else View.VISIBLE
        remove.visibility = if (picked >= 0) View.VISIBLE else View.GONE
        removeAll.visibility = if (picked < 0 && ed.edit.marks.any { it is Mark.Mosaic }) View.VISIBLE else View.GONE
        val b = ed.view.photo; val m = chosen
        if (b != null && m != null) {
            val least = Mosaics.least(b.width, b.height); val room = Mosaics.most(b.width, b.height) - least
            square = if (room > 0) ((m.square - least) / room).coerceIn(0f, 1f) else 0f
        }
        brushSlide.value = brush; squareSlide.value = square
        ed.view.invalidate()
    }

    override fun sync() { drop(); picked = -1; update() }
    override fun closed() { drop(); picked = -1; update() }
    override fun back() = (picked >= 0).also { if (it) { picked = -1; update() } }
    private fun drop() { doing = Doing.NOTHING; layer = null; waiting.clear(); sample = 0f }

    private val chosen get() = ed.edit.marks.getOrNull(picked) as? Mark.Mosaic
    private fun swap(m: Mark.Mosaic) = ed.edit.copy(marks = ed.edit.marks.mapIndexed { i, old -> if (i == picked) m else old })
    /** View pixels. */
    private val brushSize get() = ed.dp(12) + ed.dp(80) * brush
    private val squareUnits get() = ed.view.photo!!.let { b -> Mosaics.least(b.width, b.height).let { it + (Mosaics.most(b.width, b.height) - it) * square } }
    private val long get() = ed.view.photo!!.let { maxOf(it.width, it.height) }.toFloat()

    // Touch

    override fun touch(e: MotionEvent): Boolean {
        if (ed.view.photo == null) return true
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> down(e.x, e.y)
            MotionEvent.ACTION_MOVE -> {
                if (doing == Doing.BRUSH) for (i in 0 until e.historySize) paint(e.getHistoricalX(i), e.getHistoricalY(i), false)
                move(e.x, e.y)
            }
            MotionEvent.ACTION_UP -> { move(e.x, e.y); up(e.x, e.y) }
            MotionEvent.ACTION_CANCEL -> {
                if (doing == Doing.MOVE || doing == Doing.RESIZE) ed.preview(before)
                doing = Doing.NOTHING; layer = null
            }
        }
        ed.view.invalidate()
        return true
    }

    private fun down(x: Float, y: Float) {
        before = ed.edit; startX = x; startY = y; lastX = x; lastY = y; moved = false; seen = false; layer = null
        if (!boxes) {
            doing = Doing.BRUSH; points.clear(); layer = Layer(squareUnits)
            paint(x, y, true)
            return
        }
        doing = Doing.NEW
        val m = chosen ?: return
        toView(m, from)
        corner = (0..3).minBy { hypot(from[it * 2] - x, from[it * 2 + 1] - y) }
        val away = away(from, x, y)
        // In a small box most of the inside must stay free for moving it.
        val reach = if (away > 0) ed.dp(28).toFloat() else minOf(ed.dp(28).toFloat(), minOf(side(from, 0, 1), side(from, 0, 3)) / 3)
        if (hypot(from[corner * 2] - x, from[corner * 2 + 1] - y) <= reach) doing = Doing.RESIZE else if (away == 0f) doing = Doing.MOVE
    }

    private fun move(x: Float, y: Float) {
        lastX = x; lastY = y
        when (doing) {
            Doing.NOTHING -> return
            Doing.BRUSH -> return paint(x, y, false)
            else -> if (!moved) {
                val far = hypot(x - startX, y - startY)
                if (far < slop) return
                moved = true
                // An existing box starts without a jump: the way it took to count as a drag is left out.
                if (doing == Doing.NEW) picked = -1 else { startX += (x - startX) * slop / far; startY += (y - startY) * slop / far }
            }
        }
        val p = ed.view.picture
        val cx = x.coerceIn(p.left, p.right); val cy = y.coerceIn(p.top, p.bottom)
        when (doing) {
            Doing.NEW -> {
                val sx = startX.coerceIn(p.left, p.right); val sy = startY.coerceIn(p.top, p.bottom); val least = ed.dp(8)
                val ex = if (cx < sx) minOf(cx, sx - least) else maxOf(cx, sx + least)
                val ey = if (cy < sy) minOf(cy, sy - least) else maxOf(cy, sy + least)
                box[0] = sx; box[1] = sy; box[2] = ex; box[3] = sy; box[4] = ex; box[5] = ey; box[6] = sx; box[7] = ey
            }
            Doing.MOVE -> {
                val mx = (from[0] + from[4]) / 2; val my = (from[1] + from[5]) / 2
                val dx = (mx + x - startX).coerceIn(p.left, p.right) - mx; val dy = (my + y - startY).coerceIn(p.top, p.bottom) - my
                for (i in 0..3) { box[i * 2] = from[i * 2] + dx; box[i * 2 + 1] = from[i * 2 + 1] + dy }
            }
            else -> {
                // The opposite corner stays, and the sides keep their directions, also in a box that is turned.
                val o = (corner + 2) % 4; val a = (corner + 1) % 4; val b = (corner + 3) % 4
                val fx = (from[corner * 2] + x - startX).coerceIn(p.left, p.right) - from[o * 2]
                val fy = (from[corner * 2 + 1] + y - startY).coerceIn(p.top, p.bottom) - from[o * 2 + 1]
                from.copyInto(box)
                box[corner * 2] = from[o * 2]; box[corner * 2 + 1] = from[o * 2 + 1]
                for (n in intArrayOf(a, b)) {
                    val length = maxOf(1f, side(from, o, n))
                    val ux = (from[n * 2] - from[o * 2]) / length; val uy = (from[n * 2 + 1] - from[o * 2 + 1]) / length
                    val now = maxOf(fx * ux + fy * uy, minOf(length, ed.dp(20).toFloat()))
                    box[n * 2] = from[o * 2] + ux * now; box[n * 2 + 1] = from[o * 2 + 1] + uy * now
                    box[corner * 2] += ux * now; box[corner * 2 + 1] += uy * now
                }
            }
        }
        val m = Mark.Mosaic(toPhoto(box), 0f, chosen?.square ?: squareUnits)
        val l = layer ?: Layer(m.square).also { layer = it }
        l.squares.clear(); l.squares.cover(m); l.changed()
        if (doing != Doing.NEW) ed.preview(swap(m))
    }

    private fun up(x: Float, y: Float) {
        val was = doing
        doing = Doing.NOTHING
        val l = layer; layer = null
        when (was) {
            Doing.BRUSH -> if (seen && l != null && l.squares.any) { waiting += l; ed.commit(ed.edit.copy(marks = ed.edit.marks + Mark.Mosaic(points.toList(), brushSize / ed.view.unit, l.square))) }
            Doing.NEW -> if (moved && l != null) {
                waiting += l
                ed.commit(ed.edit.copy(marks = ed.edit.marks + Mark.Mosaic(toPhoto(box), 0f, l.square)))
                picked = ed.edit.marks.size - 1
            } else picked = ed.edit.marks.indices.lastOrNull { i ->
                val m = ed.edit.marks[i]
                m is Mark.Mosaic && m.width <= 0 && away(toView(m, from), x, y) <= ed.dp(10)
            } ?: -1
            Doing.MOVE, Doing.RESIZE -> if (moved && l != null) { waiting += l; ed.commit() }
            Doing.NOTHING -> return
        }
        update()
    }

    private fun paint(x: Float, y: Float, first: Boolean) {
        val l = layer ?: return
        point[0] = x; point[1] = y; ed.view.toPhoto.mapPoints(point)
        val px = point[0] / long; val py = point[1] / long
        val ax = if (first) px else points[points.size - 2]; val ay = if (first) py else points[points.size - 1]
        if (!first && hypot(px - ax, py - ay) * ed.view.unit < 1) return
        points += px; points += py
        val r = brushSize / 2; val p = ed.view.picture
        // A stroke in the dark next to the photo would be an undo step that does nothing.
        if (x + r > p.left && x - r < p.right && y + r > p.top && y - r < p.bottom) seen = true
        l.squares.line(ax, ay, px, py, brushSize / ed.view.unit); l.changed()
    }

    private fun toPhoto(p: FloatArray) = p.copyOf().also(ed.view.toPhoto::mapPoints).map { it / long }

    private fun toView(m: Mark.Mosaic, to: FloatArray): FloatArray {
        val p = Mosaics.corners(m.points)
        for (i in 0..7) to[i] = (p.getOrNull(i) ?: 0f) * long
        ed.view.toView.mapPoints(to)
        return to
    }

    private fun side(p: FloatArray, a: Int, b: Int) = hypot(p[b * 2] - p[a * 2], p[b * 2 + 1] - p[a * 2 + 1])

    /** How far a point is outside a box, 0 when it is inside. */
    private fun away(p: FloatArray, x: Float, y: Float): Float {
        fun along(n: Int): Float {
            val length = maxOf(1f, side(p, 0, n))
            val at = ((x - p[0]) * (p[n * 2] - p[0]) + (y - p[1]) * (p[n * 2 + 1] - p[1])) / length
            return maxOf(-at, at - length, 0f)
        }
        return hypot(along(1), along(3))
    }

    // Drawing

    /** The covered squares as a tiny picture, one pixel for each. */
    private inner class Layer(val square: Float) {
        private val src = ed.view.photo!!
        val squares = Mosaics.Squares(src.width, src.height, square)
        private val colors = averages(src, square)
        private val shown = IntArray(colors.size)
        private val image = Bitmap.createBitmap(squares.across, squares.down, Bitmap.Config.ARGB_8888)

        fun changed() {
            for (i in shown.indices) shown[i] = if (squares[i]) colors[i] else 0
            image.setPixels(shown, 0, squares.across, 0, 0, squares.across, squares.down)
        }

        fun draw(c: Canvas) {
            c.save()
            c.scale(src.width / squares.across.toFloat(), src.height / squares.down.toFloat())
            c.drawBitmap(image, 0f, 0f, hard)
            c.restore()
        }
    }

    private var known: Triple<Bitmap, Float, Look>? = null
    private var averages = IntArray(0)
    private fun averages(src: Bitmap, square: Float): IntArray {
        // Sharpening has nothing to do in flat squares.
        val key = Triple(src, square, ed.edit.look.copy(sharpness = 0f))
        if (key == known) return averages
        val all = Mosaics.Squares(src.width, src.height, square).apply { coverAll() }
        val plain = Bitmap.createBitmap(all.colors(src), all.across, all.down, Bitmap.Config.ARGB_8888)
        averages = IntArray(all.across * all.down).also { Tones.apply(plain, key.third).getPixels(it, 0, all.across, 0, 0, all.across, all.down) }
        known = key
        return averages
    }

    override fun draw(c: Canvas) {
        val b = ed.view.photo ?: return
        val p = ed.view.picture
        if (ed.view.settled) waiting.clear()
        if (layer != null || waiting.isNotEmpty()) {
            c.save()
            c.clipRect(p)
            c.concat(ed.view.toView)
            for (l in waiting) l.draw(c)
            layer?.draw(c)
            Marks.draw(c, ed.edit, long)
            c.restore()
        }
        when {
            doing == Doing.BRUSH -> ring(c, lastX, lastY, brushSize, true)
            sample > 0 -> ring(c, p.centerX(), p.centerY(), sample, sampleRound)
            doing == Doing.NEW && moved -> outline(c, box, false)
            else -> chosen?.let { outline(c, toView(it, box), true) }
        }
    }

    private inline fun twice(width: Float, stroke: () -> Unit) {
        line.style = Paint.Style.STROKE
        line.color = ed.colors.deep; line.strokeWidth = width * 2; stroke()
        line.color = ed.colors.light; line.strokeWidth = width; stroke()
    }

    private fun ring(c: Canvas, x: Float, y: Float, size: Float, round: Boolean) {
        val r = size / 2
        spot.set(x - r, y - r, x + r, y + r)
        twice(ed.dp(2).toFloat()) { if (round) c.drawOval(spot, line) else c.drawRect(spot, line) }
    }

    private fun outline(c: Canvas, q: FloatArray, handles: Boolean) {
        path.rewind()
        path.moveTo(q[0], q[1]); for (i in 1..3) path.lineTo(q[i * 2], q[i * 2 + 1]); path.close()
        twice(ed.dp(2).toFloat()) { c.drawPath(path, line) }
        if (!handles) return
        line.style = Paint.Style.FILL
        for (i in 0..3) {
            line.color = ed.colors.deep; c.drawCircle(q[i * 2], q[i * 2 + 1], ed.dp(9).toFloat(), line)
            line.color = ed.colors.mark; c.drawCircle(q[i * 2], q[i * 2 + 1], ed.dp(7).toFloat(), line)
        }
    }
}
