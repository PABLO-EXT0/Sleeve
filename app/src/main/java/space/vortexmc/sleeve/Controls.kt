package space.vortexmc.sleeve

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.Bundle
import android.view.GestureDetector
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import kotlin.math.abs
import space.vortexmc.sleeve.Motion.springy

/**
 * A slider with its name and value above it. It starts from the middle when [min] is below zero, clicks softly at zero, and goes
 * back to [rest] on a double tap. [move] gets the value and whether the finger has been lifted.
 */
@SuppressLint("ViewConstructor")
class Slide(
    private val s: Screen, var label: String, private val min: Float, private val max: Float, private val rest: Float = 0f,
    private val show: (Float) -> String = { Math.round(it * 100).toString() }, private val move: (Float, Boolean) -> Unit,
) : View(s) {
    var value = rest; set(v) { field = v.coerceIn(min, max); contentDescription = label; stateDescription = show(field); invalidate() }
    private val words = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 14 * s.resources.displayMetrics.scaledDensity; typeface = Fonts.bold }
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; strokeWidth = dp(4).toFloat() }
    private val side = dp(24).toFloat()
    private val line get() = height - dp(20).toFloat()
    private var startX = 0f
    private var startValue = 0f
    private var sliding = false
    private val taps = GestureDetector(s, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onDoubleTap(e: MotionEvent): Boolean { value = rest; startValue = rest; sliding = false; move(value, true); return true }
    })

    init { value = rest; isFocusable = true; minimumHeight = dp(58) }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), dp(58))
    private fun x(v: Float) = side + (v - min) / (max - min) * (width - 2 * side)

    override fun onDraw(c: Canvas) {
        words.color = s.colors.text; words.textAlign = Paint.Align.LEFT
        c.drawText(label, side, dp(20).toFloat(), words)
        words.color = if (value == rest) s.colors.soft else s.colors.mark; words.textAlign = Paint.Align.RIGHT
        c.drawText(show(value), width - side, dp(20).toFloat(), words)
        bar.color = s.colors.line; c.drawLine(side, line, width - side, line, bar)
        val from = x(if (min < 0) 0f else min)
        bar.color = s.colors.mark; c.drawLine(from, line, x(value), line, bar)
        if (min < 0) { bar.color = s.colors.soft; c.drawCircle(from, line, dp(3).toFloat(), bar) }
        bar.color = s.colors.cream; c.drawCircle(x(value), line, dp(if (sliding) 12 else 10).toFloat(), bar)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (taps.onTouchEvent(e) && e.actionMasked != MotionEvent.ACTION_DOWN) return true
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // The thumb follows the finger's movement instead of jumping to it, so a light touch never changes anything by accident.
                startX = e.x; startValue = value; sliding = true; parent.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> if (sliding) {
                var v = (startValue + (e.x - startX) / (width - 2 * side) * (max - min)).coerceIn(min, max)
                if (min < 0 && abs(v) < (max - min) * 0.012f) v = 0f
                if (v != value) {
                    if (min < 0 && v == 0f) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    value = v; move(v, false)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (sliding) { sliding = false; if (value != startValue) move(value, true) }
        }
        invalidate()
        return true
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = SeekBar::class.java.name
        info.rangeInfo = AccessibilityNodeInfo.RangeInfo.obtain(AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_FLOAT, min, max, value)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD); info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
    }

    override fun performAccessibilityAction(action: Int, args: Bundle?): Boolean {
        val step = (max - min) / 20
        value += when (action) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> step
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> -step
            else -> return super.performAccessibilityAction(action, args)
        }
        move(value, true)
        return true
    }
}

/** A row of words to pick one from. Scrolls sideways when it doesn't fit. */
@SuppressLint("ViewConstructor")
class Choices(private val s: Screen, private val labels: List<String>, private val pick: (Int) -> Unit) : HorizontalScrollView(s) {
    private val line = LinearLayout(s).apply { setPadding(dp(14), dp(4), dp(14), dp(4)) }
    var chosen = -1
        set(v) {
            field = v
            for (i in 0 until line.childCount) (line.getChildAt(i) as TextView).let {
                it.isSelected = i == v
                it.setTextColor(if (i == v) s.colors.onMark else s.colors.text)
                it.background = s.ripple(if (i == v) s.colors.mark else s.colors.raised, 20)
            }
        }

    init {
        isHorizontalScrollBarEnabled = false
        isFillViewport = true
        labels.forEachIndexed { i, l ->
            line.addView(s.text(l, 14f, font = Fonts.bold).apply {
                gravity = Gravity.CENTER; setPadding(dp(15), 0, dp(15), 0); isFocusable = true
                setOnClickListener { chosen = i; pick(i) }
                springy(0.9f)
            }, LinearLayout.LayoutParams(-2, dp(40)).apply { marginEnd = dp(6) })
        }
        addView(line)
        chosen = -1
    }
}

/** Round colour swatches. The last one opens a picker for any colour. [none] adds a "no colour" swatch in front, reported as 0. */
@SuppressLint("ViewConstructor")
class Swatches(private val s: Screen, private val none: Boolean = false, private val pick: (Int) -> Unit) : HorizontalScrollView(s) {
    private val line = LinearLayout(s).apply { setPadding(dp(14), dp(4), dp(14), dp(4)) }
    private val set = (if (none) listOf(0) else emptyList()) + COLORS
    private var own = 0
    var chosen = 0; set(v) { field = v; if (v !in set) own = v; for (i in 0 until line.childCount) line.getChildAt(i).invalidate() }

    init {
        isHorizontalScrollBarEnabled = false
        (set + null).forEach { c -> line.addView(Dot(c), LinearLayout.LayoutParams(dp(44), dp(44))) }
        addView(line)
    }

    private inner class Dot(val color: Int?) : View(s) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        init {
            isFocusable = true
            contentDescription = if (color == null) "Any color" else if (color == 0) "No color" else String.format("Color #%06X", color and 0xFFFFFF)
            setOnClickListener { if (color == null) s.anyColor(if (chosen == 0) Color.RED else chosen) { chosen = it; pick(it) } else { chosen = color; pick(color) } }
        }

        override fun onDraw(c: Canvas) {
            val x = width / 2f; val y = height / 2f; val r = dp(14).toFloat()
            val on = if (color == null) chosen !in set else chosen == color
            p.shader = null; p.style = Paint.Style.FILL
            when {
                color == null && !on -> { p.shader = android.graphics.SweepGradient(x, y, RAINBOW, null); c.drawCircle(x, y, r, p); p.shader = null }
                color == 0 -> { p.style = Paint.Style.STROKE; p.strokeWidth = dp(2).toFloat(); p.color = s.colors.soft; c.drawCircle(x, y, r, p); c.drawLine(x - r * 0.7f, y + r * 0.7f, x + r * 0.7f, y - r * 0.7f, p) }
                else -> { p.color = color ?: own; c.drawCircle(x, y, r, p) }
            }
            p.style = Paint.Style.STROKE
            if (color == Color.BLACK) { p.strokeWidth = dp(1).toFloat(); p.color = s.colors.soft; c.drawCircle(x, y, r, p) }
            if (on) { p.strokeWidth = dp(3).toFloat(); p.color = s.colors.mark; c.drawCircle(x, y, r + dp(4), p) }
        }
    }

    companion object {
        val COLORS = listOf(Color.WHITE, Color.BLACK, 0xFFE5342B.toInt(), 0xFFFF8A1F.toInt(), 0xFFFFC93A.toInt(), 0xFF3FB65F.toInt(), 0xFF1EA7C4.toInt(), 0xFF2A44D8.toInt(), 0xFF8E4FD0.toInt(), 0xFFFF9FB9.toInt(), 0xFF7A4A2B.toInt())
        val RAINBOW = intArrayOf(Color.RED, Color.YELLOW, Color.GREEN, Color.CYAN, Color.BLUE, Color.MAGENTA, Color.RED)
    }
}

/** Any colour at all: three strips for hue, strength and brightness. */
fun Screen.anyColor(start: Int, pick: (Int) -> Unit) {
    val hsv = FloatArray(3).also { Color.colorToHSV(start, it) }
    val sheet = Sheet(this, "Any color")
    val strips = ArrayList<View>()
    class Strip(val which: Int, name: String) : View(this) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val side = dp(30).toFloat()
        init { contentDescription = name }
        override fun onDraw(c: Canvas) {
            val r = dp(14).toFloat(); val y = height / 2f
            fun at(v: Float) = Color.HSVToColor(hsv.clone().also { it[which] = v })
            p.shader = LinearGradient(side, 0f, width - side, 0f, if (which == 0) Swatches.RAINBOW else intArrayOf(at(0f), at(1f)), null, Shader.TileMode.CLAMP)
            c.drawRoundRect(side - r, y - r, width - side + r, y + r, r, r, p)
            p.shader = null
            val x = side + (width - 2 * side) * (if (which == 0) hsv[0] / 360f else hsv[which])
            p.color = colors.ink; c.drawCircle(x, y, r + dp(3), p)
            p.color = Color.WHITE; c.drawCircle(x, y, r + dp(1), p)
            p.color = Color.HSVToColor(hsv); c.drawCircle(x, y, r - dp(3), p)
        }
        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            parent.requestDisallowInterceptTouchEvent(true)
            val v = ((e.x - side) / (width - 2 * side)).coerceIn(0f, 1f)
            hsv[which] = if (which == 0) v * 359.9f else v
            strips.forEach { it.invalidate() }
            return true
        }
    }
    listOf("Hue", "Strength", "Brightness").forEachIndexed { i, n -> sheet.list.addView(Strip(i, n).also(strips::add), LinearLayout.LayoutParams(-1, dp(52))) }
    sheet.item("Use this color", R.drawable.ic_check) { pick(Color.HSVToColor(hsv)) }
    sheet.show()
}
