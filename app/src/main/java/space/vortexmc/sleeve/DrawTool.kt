package space.vortexmc.sleeve

import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

class DrawTool(ed: EditorActivity) : Tool(ed, R.drawable.ic_draw, "Draw") {
    /** Each one keeps its last [size] (in dp on screen) and [color] while the app runs. */
    private enum class Brush(val icon: Int, val label: String, val pen: Mark.Pen?, val kind: Mark.Kind?, var size: Float, var color: Int) {
        PEN(R.drawable.ic_pen, "Pen", Mark.Pen.PEN, null, 6f, RED),
        HIGHLIGHTER(R.drawable.ic_highlighter, "Highlighter", Mark.Pen.HIGHLIGHTER, null, 22f, 0xFFFFC93A.toInt()),
        LINE(R.drawable.ic_line, "Line", null, Mark.Kind.LINE, 5f, RED),
        ARROW(R.drawable.ic_arrow, "Arrow", null, Mark.Kind.ARROW, 6f, RED),
        BOX(R.drawable.ic_box, "Box", null, Mark.Kind.BOX, 5f, RED),
        OVAL(R.drawable.ic_oval, "Oval", null, Mark.Kind.OVAL, 5f, RED),
        ERASER(R.drawable.ic_eraser, "Eraser", Mark.Pen.ERASER, null, 26f, 0),
    }

    private lateinit var buttons: LinearLayout
    private lateinit var swatches: Swatches
    private lateinit var size: Slide
    private val dot = Dot()

    /** The recipe before the line that is being drawn, null when there is none. */
    private var base: Edit? = null
    /** Photo units. [endX] and [endY] are where the finger is, which may be too close to the last point to keep. */
    private val points = ArrayList<Float>()
    private var endX = 0f
    private var endY = 0f
    private val at = FloatArray(2)
    private var startX = 0f
    private var startY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var fingerX = 0f
    private var fingerY = 0f
    private var long = false
    /** Whether any of it touched the picture. */
    private var seen = false

    override fun panel(): View {
        buttons = LinearLayout(ed).apply { setPadding(dp(8), 0, dp(8), 0) }
        for (b in Brush.entries) buttons.addView(ed.tool(b.icon, b.label) { choose(b) }, LinearLayout.LayoutParams(0, ed.dp(58), if (b == Brush.HIGHLIGHTER) 1.45f else 1f))
        swatches = Swatches(ed) {
            // Picking a color with the eraser in hand means drawing again.
            if (brush == Brush.ERASER) choose(last)
            brush.color = it; dot.invalidate()
        }
        size = Slide(ed, "Size", 2f, 48f, 8f, { it.roundToInt().toString() }) { v, _ -> brush.size = v; dot.invalidate() }
        val low = ed.row(dot, size)
        dot.layoutParams = LinearLayout.LayoutParams(ed.dp(52), ed.dp(58)).apply { marginStart = ed.dp(16) }
        size.layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        choose(brush)
        return LinearLayout(ed).apply { orientation = LinearLayout.VERTICAL; addView(buttons); addView(swatches); addView(low) }
    }

    private fun choose(b: Brush) {
        brush = b
        if (b != Brush.ERASER) last = b
        Brush.entries.forEachIndexed { i, x ->
            val v = buttons.getChildAt(i) as LinearLayout; val on = x == b
            val tint = if (on) ed.colors.onMark else ed.colors.text
            v.isSelected = on
            v.background = ed.ripple(if (on) ed.colors.mark else null, 16)
            (v.getChildAt(0) as ImageView).imageTintList = ColorStateList.valueOf(tint)
            (v.getChildAt(1) as TextView).setTextColor(tint)
        }
        swatches.chosen = last.color
        size.value = b.size
        dot.invalidate()
    }

    /** Undo in the middle of a line: the line is gone too. */
    override fun sync() { base = null }
    override fun closed() = drop()

    private fun drop() { base?.let { base = null; ed.preview(it) } }

    override fun touch(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                base = ed.edit; points.clear(); seen = false; long = false
                startX = e.x; startY = e.y
                ed.view.requestUnbufferedDispatch(e)
                add(e.x, e.y); show()
            }
            MotionEvent.ACTION_MOVE -> if (base != null) {
                for (i in 0 until e.historySize) add(e.getHistoricalX(i), e.getHistoricalY(i))
                add(e.x, e.y); show()
            }
            MotionEvent.ACTION_UP -> base?.let { b ->
                add(e.x, e.y)
                val m = mark(true)
                base = null
                if (m != null && seen && (brush != Brush.ERASER || rubs(b, m))) ed.commit(b.copy(marks = b.marks + m)) else ed.preview(b)
            }
            MotionEvent.ACTION_CANCEL -> drop()
        }
        return true
    }

    private fun add(x: Float, y: Float) {
        val v = ed.view; val src = v.photo ?: return
        val unit = maxOf(src.width, src.height).toFloat()
        at[0] = x; at[1] = y; v.toPhoto.mapPoints(at)
        // Five decimals are finer than a pixel of any photo.
        endX = (at[0] / unit * 1e5f).roundToInt() / 1e5f; endY = (at[1] / unit * 1e5f).roundToInt() / 1e5f
        fingerX = x; fingerY = y
        if (v.picture.contains(x, y)) seen = true
        if (hypot(x - startX, y - startY) > ed.dp(8)) long = true
        if (points.isEmpty() || hypot(x - lastX, y - lastY) >= 1.5f * ed.density) { points += endX; points += endY; lastX = x; lastY = y }
    }

    private fun show() {
        val b = base ?: return
        ed.preview(mark(false)?.let { b.copy(marks = b.marks + it) } ?: b)
    }

    /** Null while it is too small to be meant. */
    private fun mark(done: Boolean): Mark? {
        val dp = ed.density / ed.view.unit
        val width = brush.size * dp
        brush.kind?.let { k ->
            if (!long) return null
            // A box stands straight on screen, also on a turned photo.
            val angle = if (k == Mark.Kind.BOX || k == Mark.Kind.OVAL) ed.edit.shape.level else 0f
            if (angle == 0f) return Mark.Figure(k, points[0], points[1], endX, endY, brush.color, width)
            val mx = (points[0] + endX) / 2; val my = (points[1] + endY) / 2
            val r = Math.toRadians(angle.toDouble()); val cos = Math.cos(r).toFloat(); val sin = Math.sin(r).toFloat()
            val hx = (endX - mx) * cos + (endY - my) * sin; val hy = (endY - my) * cos - (endX - mx) * sin
            return Mark.Figure(k, mx - hx, my - hy, mx + hx, my + hy, brush.color, width, angle)
        }
        val line = ArrayList<Float>(points.size + 2).apply { addAll(points) }
        if (points[points.size - 2] != endX || points[points.size - 1] != endY) { line += endX; line += endY }
        return Mark.Stroke(brush.pen!!, if (done) thin(line, 0.3f * dp, 6 * dp) else line, brush.color, width)
    }

    /**
     * Leaves out points that lie on the way between their neighbors, give or take [slack]. Gaps stay under [gap], because the curve
     * cuts corners by a part of the distance between points and would visibly change when the finger lifts.
     */
    private fun thin(p: List<Float>, slack: Float, gap: Float): List<Float> {
        if (p.size <= 6) return p
        val out = ArrayList<Float>()
        var from = 0
        out += p[0]; out += p[1]
        for (i in 2 until p.size - 2 step 2) {
            val dx = p[i + 2] - p[from]; val dy = p[i + 3] - p[from + 1]; val far = hypot(dx, dy)
            val straight = far in 1e-6f..gap && (from + 2..i step 2).all { abs((p[it] - p[from]) * dy - (p[it + 1] - p[from + 1]) * dx) <= slack * far }
            if (!straight) { out += p[i]; out += p[i + 1]; from = i }
        }
        out += p[p.size - 2]; out += p[p.size - 1]
        return out
    }

    /** Rubbing where nothing is drawn shouldn't leave a step that undo seems to do nothing for. */
    private fun rubs(b: Edit, m: Mark) = Marks.bounds(m).let { r -> b.marks.any { Marks.drawing(it) && RectF.intersects(r, Marks.bounds(it)) } }

    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    /** The eraser has no color of its own, so a ring shows where it is. */
    override fun draw(c: Canvas) {
        if (base == null || brush != Brush.ERASER) return
        val r = brush.size * ed.density / 2
        ring.color = ed.colors.deep; ring.strokeWidth = 3 * ed.density; c.drawCircle(fingerX, fingerY, r, ring)
        ring.color = ed.colors.light; ring.strokeWidth = 1.5f * ed.density; c.drawCircle(fingerX, fingerY, r, ring)
    }

    /** The brush as big as it is on the photo. */
    private inner class Dot : View(ed) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c: Canvas) {
            val r = brush.size * ed.density / 2; val x = width / 2f; val y = height / 2f
            val rub = brush == Brush.ERASER
            p.style = Paint.Style.FILL
            p.color = if (brush == Brush.HIGHLIGHTER) brush.color and 0xFFFFFF or Marks.SHEER else brush.color
            if (!rub) c.drawCircle(x, y, r, p)
            if (rub || ColorUtils.calculateLuminance(brush.color) < 0.05) {
                p.style = Paint.Style.STROKE; p.strokeWidth = (if (rub) 2 else 1) * ed.density; p.color = if (rub) ed.colors.text else ed.colors.soft
                c.drawCircle(x, y, r, p)
            }
        }
    }

    private companion object {
        const val RED = 0xFFE5342B.toInt()
        var brush = Brush.PEN
        /** The one to go back to from the eraser. */
        var last = Brush.PEN
    }
}
