package space.vortexmc.sleeve

import android.app.Dialog
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.view.WindowCompat
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt

class TextTool(ed: EditorActivity) : Tool(ed, R.drawable.ic_text, "Text") {
    /** What the fingers are doing. TAP is a finger that hasn't moved yet, OVER a gesture that ended before the last finger left. */
    private enum class Hold { NONE, TAP, MOVE, TURN, PINCH, OVER }

    /** Pixels per dp. */
    private val px = ed.density
    /** Where the selected text is in the marks, -1 for none. */
    private var at = -1
    private val words get() = ed.edit.marks.getOrNull(at) as? Mark.Words
    private lateinit var styles: Choices
    private lateinit var fonts: Choices
    private lateinit var swatches: Swatches

    private var hold = Hold.NONE
    private var base: Edit? = null
    /** The text under the first finger, and the handle: 0 delete, 1 edit, 2 turn and resize, -1 none. */
    private var target = -1
    private var handle = -1
    /** The text when this part of the gesture began, and where its middle was on screen. */
    private var from: Mark.Words? = null
    private var fromX = 0f
    private var fromY = 0f
    private var startX = 0f
    private var startY = 0f
    private var startGap = 0f
    private var startAngle = 0f
    /** The softly held positions: middle of the picture across and down, and straight. */
    private var midX = false
    private var midY = false
    private var straight = false

    override val wantsTwoFingers get() = words != null || target >= 0

    override fun panel(): View {
        styles = Choices(ed, listOf("Plain", "Filled", "Outline")) { style = it; dress() }
        fonts = Choices(ed, listOf("Poster", "Bold", "Serif", "Typewriter", "Script")) { font = it; dress() }
        // Every name is written in its own font.
        (fonts.getChildAt(0) as LinearLayout).let { l -> l.isBaselineAligned = false; for (i in 0 until l.childCount) (l.getChildAt(i) as TextView).apply { typeface = Marks.fonts[i]; if (i == 0) textSize = 18f } }
        swatches = Swatches(ed) { color = it; dress() }
        val add = ed.button("Add text") { write(null) }.apply { setPadding(dp(18), 0, dp(18), 0) }
        val top = ed.row(add, styles)
        add.layoutParams = LinearLayout.LayoutParams(-2, ed.dp(48)).apply { marginStart = ed.dp(16) }
        styles.layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        return LinearLayout(ed).apply {
            orientation = LinearLayout.VERTICAL
            for (v in listOf(top, fonts, swatches)) addView(v, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        }
    }

    /** The controls show the selected text, or what the next one will look like. */
    override fun sync() {
        hold = Hold.NONE; base = null; target = -1
        if (words == null || count != ed.edit.marks.size) at = -1
        show()
    }

    private fun show() {
        words?.let { font = it.font; color = it.color; style = if (it.outline) 2 else if (it.back != 0) 1 else 0 }
        styles.chosen = style; fonts.chosen = font; swatches.chosen = color
        ed.view.invalidate()
    }

    /** How many marks there were when [at] was set. With any other number it may point at something else. */
    private var count = 0
    private fun select(i: Int) { at = i; count = ed.edit.marks.size; show() }

    override fun closed() {
        base?.let { ed.preview(it) }
        hold = Hold.NONE; base = null; target = -1; at = -1
        ed.view.invalidate()
    }

    override fun back(): Boolean = (words != null).also { if (it) select(-1) }

    private fun Mark.Words.dressed() = copy(font = TextTool.font, color = TextTool.color, outline = style == 2,
        back = if (style == 0) 0 else if (ColorUtils.calculateLuminance(TextTool.color) > 0.3) ed.colors.deep else Color.WHITE)

    private fun dress() { words?.let { ed.commit(with(it.dressed())) } }

    private fun with(w: Mark.Words) = ed.edit.copy(marks = ed.edit.marks.toMutableList().also { it[at] = w })

    // Writing

    /** Opens the field for a new text, or for the words of [old]. Everything but Cancel keeps what was typed. */
    private fun write(old: Mark.Words?) {
        if (ed.view.photo == null || ed.busy) return
        val v = ed.view
        val visible = RectF(v.picture).apply { if (!intersect(0f, 0f, v.width.toFloat(), v.height.toFloat())) set(v.picture) }
        val room = visible.width() * 0.88f / v.unit; val high = visible.height() * 0.8f / v.unit
        val middle = floatArrayOf(visible.centerX(), visible.centerY()).also(v.toPhoto::mapPoints)
        val long = v.photo!!.let { maxOf(it.width, it.height) }.toFloat()
        var keep = true
        val field = EditText(ed).apply {
            setText(old?.text ?: ""); setSelection(text.length)
            hint = "Your text"; contentDescription = null
            textSize = 20f; typeface = Fonts.bold; setTextColor(ed.colors.text); setHintTextColor(ed.colors.soft)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            filters = arrayOf(InputFilter.LengthFilter(1000))
            minLines = 2; maxLines = 5; gravity = Gravity.TOP or Gravity.START
            background = shape(ed.colors.back, 16); setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        val dialog = Dialog(ed, android.R.style.Theme_DeviceDefault_Dialog_NoActionBar)
        val cancel = ed.text("Cancel", 15f, font = Fonts.bold).apply {
            gravity = Gravity.CENTER; background = ed.ripple(null); setPadding(dp(20), 0, dp(20), 0); isFocusable = true
            setOnClickListener { keep = false; dialog.dismiss() }
        }
        val done = ed.button("Done") { dialog.dismiss() }.apply { setPadding(dp(24), 0, dp(24), 0) }
        val low = LinearLayout(ed).apply { gravity = Gravity.END; for (b in listOf(cancel, done)) addView(b, LinearLayout.LayoutParams(-2, dp(48))) }
        val card = LinearLayout(ed).apply {
            orientation = LinearLayout.VERTICAL; isClickable = true
            background = GradientDrawable().apply { setColor(ed.colors.raised); val r = dp(20).toFloat(); cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f) }
            addView(field, LinearLayout.LayoutParams(-1, -2))
            addView(low, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
            insets { l, _, r, b -> setPadding(dp(14) + l, dp(14), dp(14) + r, dp(10) + b) }
        }
        dialog.setContentView(FrameLayout(ed).apply {
            setOnClickListener { dialog.dismiss() }
            addView(card, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        })
        dialog.setOnDismissListener {
            val t = field.text.toString().trim()
            if (!keep || ed.isDestroyed) return@setOnDismissListener
            when {
                old != null -> if (words == old) {
                    if (t.isEmpty()) delete() else ed.commit(with(old.copy(text = t, wrap = if (t == old.text) old.wrap else minOf(old.wrap, room / old.size))))
                }
                t.isNotEmpty() -> {
                    var w = Mark.Words(t, middle[0] / long, middle[1] / long, minOf(visible.width(), visible.height()) * 0.12f / v.unit, ed.edit.shape.level, color).dressed()
                    fun fit() { w = w.copy(wrap = room / w.size) }
                    fit()
                    while (w.size > MIN && Marks.block(w).fill.height / Marks.EM * w.size > high) { w = w.copy(size = w.size * 0.85f); fit() }
                    ed.commit(ed.edit.copy(marks = ed.edit.marks + w))
                    select(ed.edit.marks.size - 1)
                }
            }
        }
        dialog.window!!.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(-1, -1)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            WindowCompat.setDecorFitsSystemWindows(this, false)
        }
        dialog.show()
        field.requestFocus()
    }

    private fun delete() {
        val i = at
        select(-1)
        ed.commit(ed.edit.copy(marks = ed.edit.marks.filterIndexed { n, _ -> n != i }))
    }

    // Touch

    override fun touch(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                base = ed.edit; hold = Hold.TAP
                startX = e.x; startY = e.y
                handle = words?.let { handleAt(it, e.x, e.y) } ?: -1
                target = if (handle >= 0) at else textAt(e.x, e.y)
            }
            MotionEvent.ACTION_POINTER_DOWN -> if (e.pointerCount == 2 && hold != Hold.NONE) {
                if (target >= 0 && target != at) select(target)
                hold = Hold.PINCH; pair(e, -1)
            }
            MotionEvent.ACTION_MOVE -> when (hold) {
                Hold.TAP -> if (hypot(e.x - startX, e.y - startY) > ViewConfiguration.get(ed).scaledTouchSlop) {
                    if (target < 0 || handle in 0..1) hold = Hold.OVER
                    else {
                        if (target != at) select(target)
                        begin()
                        hold = if (handle == 2) Hold.TURN else Hold.MOVE
                        startGap = hypot(startX - fromX, startY - fromY); startAngle = degrees(startX - fromX, startY - fromY)
                        follow(e)
                    }
                }
                Hold.MOVE, Hold.TURN, Hold.PINCH -> follow(e)
                else -> {}
            }
            MotionEvent.ACTION_POINTER_UP -> if (hold == Hold.PINCH) { if (e.pointerCount > 2) pair(e, e.actionIndex) else { hold = Hold.OVER; calm() } }
            MotionEvent.ACTION_UP -> {
                val tapped = hold == Hold.TAP; val i = target; val selected = at
                val changed = base != null && base != ed.edit
                hold = Hold.NONE; base = null; target = -1; calm()
                if (changed) ed.commit()
                else if (tapped) when {
                    handle == 0 -> delete()
                    handle == 1 || handle < 0 && i >= 0 && i == selected -> write(words)
                    handle < 0 && i != selected -> select(i)
                }
            }
            MotionEvent.ACTION_CANCEL -> { base?.let(ed::preview); hold = Hold.NONE; base = null; target = -1; calm() }
        }
        return true
    }

    private fun calm() { midX = false; midY = false; ed.view.invalidate() }

    private fun begin() {
        val w = words ?: return
        val p = floatArrayOf(w.x, w.y).also { onScreen(it) }
        from = w; fromX = p[0]; fromY = p[1]
        val r = ed.view.picture
        midX = abs(fromX - r.centerX()) < 1; midY = abs(fromY - r.centerY()) < 1
        straight = abs(offStraight(lean(w))) < 0.1f
    }

    private fun pair(e: MotionEvent, skip: Int) {
        begin()
        val (a, b) = (0 until e.pointerCount).filter { it != skip }
        startX = (e.getX(a) + e.getX(b)) / 2; startY = (e.getY(a) + e.getY(b)) / 2
        startGap = hypot(e.getX(b) - e.getX(a), e.getY(b) - e.getY(a)); startAngle = degrees(e.getX(b) - e.getX(a), e.getY(b) - e.getY(a))
    }

    private fun follow(e: MotionEvent) {
        val w = from ?: return
        val wasX = midX; val wasY = midY; val wasStraight = straight
        val next = when (hold) {
            Hold.TURN -> turned(w, hypot(e.x - fromX, e.y - fromY), degrees(e.x - fromX, e.y - fromY))
            Hold.PINCH -> {
                if (e.pointerCount < 2) return
                val dx = e.getX(1) - e.getX(0); val dy = e.getY(1) - e.getY(0)
                moved(turned(w, hypot(dx, dy), degrees(dx, dy)), (e.getX(0) + e.getX(1)) / 2, (e.getY(0) + e.getY(1)) / 2)
            }
            else -> moved(w, e.x, e.y)
        }
        if (midX && !wasX || midY && !wasY || straight && !wasStraight) ed.view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        ed.preview(with(next))
    }

    private fun moved(w: Mark.Words, toX: Float, toY: Float): Mark.Words {
        val r = ed.view.picture
        val p = floatArrayOf((fromX + toX - startX).coerceIn(r.left, r.right), (fromY + toY - startY).coerceIn(r.top, r.bottom))
        midX = abs(p[0] - r.centerX()) < 6 * px; midY = abs(p[1] - r.centerY()) < 6 * px
        if (midX) p[0] = r.centerX()
        if (midY) p[1] = r.centerY()
        ed.view.toPhoto.mapPoints(p)
        val long = ed.view.photo!!.let { maxOf(it.width, it.height) }
        return w.copy(x = p[0] / long, y = p[1] / long)
    }

    private fun turned(w: Mark.Words, gap: Float, angle: Float): Mark.Words {
        var lean = lean(w) + angle - startAngle
        straight = abs(offStraight(lean)) < 4
        if (straight) lean -= offStraight(lean)
        val s = ed.edit.shape
        val a = s.level + if (s.mirrored) -lean else lean
        return w.copy(size = (w.size * gap / maxOf(1f, startGap)).coerceIn(MIN, MAX), angle = a - (a / 360).roundToInt() * 360)
    }

    /** How far a text is turned on screen, clockwise. */
    private fun lean(w: Mark.Words) = ed.edit.shape.let { if (it.mirrored) it.level - w.angle else w.angle - it.level }
    private fun offStraight(a: Float) = a - (a / 90).roundToInt() * 90
    private fun degrees(x: Float, y: Float) = Math.toDegrees(atan2(y, x).toDouble()).toFloat()

    /** From photo units to pixels of the view. */
    private fun onScreen(p: FloatArray) {
        val long = ed.view.photo?.let { maxOf(it.width, it.height) } ?: 1
        for (i in p.indices) p[i] *= long.toFloat()
        ed.view.toView.mapPoints(p)
    }

    // The outline

    private val way = Matrix()
    private val inverse = Matrix()
    private val corners = FloatArray(8)

    /** Puts [way] on [w] and returns how big one of its layout pixels is on screen. */
    private fun aim(w: Mark.Words): Float {
        val b = ed.view.photo ?: return 1f
        way.set(ed.view.toView)
        Marks.place(way, w, maxOf(b.width, b.height).toFloat(), ed.edit.shape.mirrored)
        return way.mapRadius(1f)
    }

    /** Sets [corners] to the outline on screen: top left, top right, bottom right, bottom left as the text reads. */
    private fun outline(w: Mark.Words) {
        val s = aim(w); val b = Marks.block(w)
        val x = maxOf(b.x + 6 * px / s, 34 * px / s); val y = maxOf(b.y + 6 * px / s, 24 * px / s)
        corners[0] = -x; corners[1] = -y; corners[2] = x; corners[3] = -y; corners[4] = x; corners[5] = y; corners[6] = -x; corners[7] = y
        way.mapPoints(corners)
    }

    /** Handles stay in reach when a corner is off the screen. */
    private fun handleX(i: Int) = corners[i * 2].coerceIn(16 * px, ed.view.width - 16 * px)
    private fun handleY(i: Int) = corners[i * 2 + 1].coerceIn(16 * px, ed.view.height - 16 * px)

    private fun handleAt(w: Mark.Words, x: Float, y: Float): Int {
        outline(w)
        return (0..2).minBy { hypot(x - handleX(it), y - handleY(it)) }.takeIf { hypot(x - handleX(it), y - handleY(it)) < 24 * px } ?: -1
    }

    /** The text at this place. One right under the finger wins over one that is merely close, then the selected one, then the topmost. */
    private fun textAt(x: Float, y: Float): Int {
        val p = FloatArray(2)
        fun hit(i: Int, near: Boolean): Boolean {
            val w = ed.edit.marks[i] as? Mark.Words ?: return false
            val s = aim(w); val b = Marks.block(w)
            if (!way.invert(inverse)) return false
            p[0] = x; p[1] = y; inverse.mapPoints(p)
            val least = if (near) 24 * px / s else 0f
            return abs(p[0]) <= maxOf(b.x, least) && abs(p[1]) <= maxOf(b.y, least)
        }
        val order = listOf(at) + ed.edit.marks.indices.reversed()
        for (near in listOf(false, true)) order.firstOrNull { it in ed.edit.marks.indices && hit(it, near) }?.let { return it }
        return -1
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeJoin = Paint.Join.ROUND }
    private val path = Path()
    private val icons = listOf(R.drawable.ic_close, R.drawable.ic_edit, R.drawable.ic_resize).map { ed.getDrawable(it)!!.mutate().apply { setTint(ed.colors.ink) } }

    override fun draw(c: Canvas) {
        val w = words ?: return
        val moving = hold == Hold.MOVE || hold == Hold.PINCH || hold == Hold.TURN
        val r = ed.view.picture
        paint.style = Paint.Style.STROKE
        if (moving) {
            paint.color = ed.colors.mark; paint.strokeWidth = 1.5f * px
            if (midX) c.drawLine(r.centerX(), r.top, r.centerX(), r.bottom, paint)
            if (midY) c.drawLine(r.left, r.centerY(), r.right, r.centerY(), paint)
        }
        outline(w)
        path.rewind()
        path.moveTo(corners[0], corners[1])
        for (i in 2..6 step 2) path.lineTo(corners[i], corners[i + 1])
        path.close()
        // Dark under light, to be seen on any photo.
        paint.color = ed.colors.ink; paint.alpha = 120; paint.strokeWidth = 3 * px; c.drawPath(path, paint)
        paint.color = ed.colors.light; paint.strokeWidth = 1.5f * px; c.drawPath(path, paint)
        if (hold == Hold.MOVE || hold == Hold.PINCH) return
        paint.style = Paint.Style.FILL
        for (i in 0..2) if (hold != Hold.TURN || i == 2) {
            val x = handleX(i); val y = handleY(i); val half = (8 * px).toInt()
            paint.color = ed.colors.ink; c.drawCircle(x, y, 14 * px, paint)
            paint.color = if (i == 2) ed.colors.mark else ed.colors.light; c.drawCircle(x, y, 13 * px, paint)
            icons[i].setBounds(x.toInt() - half, y.toInt() - half, x.toInt() + half, y.toInt() + half)
            icons[i].draw(c)
        }
    }

    private companion object {
        /** The look of the next text. */
        var font = 0
        var color = Color.WHITE
        var style = 1
        const val MIN = 0.012f
        const val MAX = 1.2f
    }
}
