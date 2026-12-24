package space.vortexmc.sleeve

import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.LinearLayout
import kotlin.math.hypot

class FrameTool(ed: EditorActivity) : Tool(ed, R.drawable.ic_frame, "Frame") {
    /** The last real frame, so its color and caption are still there after a look at the photo without one. */
    private var kept = Frame()
    private lateinit var styles: List<Style>
    private lateinit var caption: View
    private lateinit var swatches: Swatches
    private lateinit var size: Slide
    private var startX = 0f
    private var startY = 0f

    override fun panel(): View {
        styles = listOf(Frame.Style.NONE to "None", Frame.Style.BORDER to "Border", Frame.Style.ROUNDED to "Rounded", Frame.Style.POLAROID to "Polaroid").map { (s, n) -> Style(s, n) }
        caption = ed.tool(R.drawable.ic_text, "Caption") { write() }.apply { setPadding(0, dp(20), 0, 0) }
        swatches = Swatches(ed) { set(framed.copy(color = it)) }
        size = Slide(ed, "Size", 0f, 1f, 0.3f) { v, up -> set(framed.copy(size = v), up) }
        return LinearLayout(ed).apply {
            orientation = LinearLayout.VERTICAL
            addView(ed.row().apply {
                setPadding(dp(10), 0, dp(10), 0)
                for (v in styles + caption) addView(v, LinearLayout.LayoutParams(0, dp(78), 1f))
            }, LinearLayout.LayoutParams(-1, -2))
            addView(swatches, LinearLayout.LayoutParams(-1, -2))
            addView(size, LinearLayout.LayoutParams(-1, -2))
        }
    }

    /** The frame that color and size belong to. Touching those without a frame starts one. */
    private val framed get() = if (kept.style == Frame.Style.NONE) kept.copy(style = Frame.Style.BORDER) else kept

    private fun set(f: Frame, done: Boolean = true) {
        val e = ed.edit.copy(frame = f)
        if (done) ed.commit(e) else ed.preview(e)
        sync()
    }

    override fun sync() {
        val f = ed.edit.frame
        if (f.style != Frame.Style.NONE) kept = f
        for (s in styles) { s.isSelected = s.style == f.style; s.invalidate() }
        caption.visibility = if (f.style == Frame.Style.POLAROID) View.VISIBLE else View.INVISIBLE
        swatches.chosen = kept.color; size.value = kept.size
    }

    private fun write() = ed.askName("Caption", ed.edit.frame.caption, "Done", { it.trim().take(120) }) { set(ed.edit.frame.copy(caption = it)) }

    override fun touch(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) { startX = e.x; startY = e.y }
        val p = ed.view.picture
        if (e.actionMasked == MotionEvent.ACTION_UP && ed.edit.frame.style == Frame.Style.POLAROID && e.x in p.left..p.right && e.y > p.bottom &&
            hypot(e.x - startX, e.y - startY) < ViewConfiguration.get(ed).scaledTouchSlop) write()
        return true
    }

    /** A little landscape in the frame, in the chosen color. */
    private inner class Style(val style: Frame.Style, name: String) : View(ed) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Fonts.sans; textSize = 12 * resources.displayMetrics.scaledDensity }
        init {
            contentDescription = name; isFocusable = true; background = ed.ripple(null, 14)
            setOnClickListener { set(if (style == Frame.Style.NONE) Frame() else kept.copy(style = style)) }
        }

        override fun onDraw(c: Canvas) {
            val f = Frame(style, kept.color)
            val (w, h) = Frames.size(SCENE, SCENE, f)
            val k = dp(42) / maxOf(w, h)
            c.save()
            c.translate((width - w * k) / 2, dp(8) + (dp(42) - h * k) / 2); c.scale(k, k)
            Frames.draw(c, SCENE, SCENE, f) {
                c.save(); c.clipRect(0f, 0f, SCENE, SCENE)
                p.color = Deck.cards[3].first; c.drawRect(0f, 0f, SCENE, SCENE, p)
                p.color = ed.colors.mark; c.drawCircle(SCENE * 0.68f, SCENE * 0.34f, SCENE * 0.14f, p)
                p.color = Deck.cards[0].first; c.drawCircle(SCENE * 0.3f, SCENE * 1.25f, SCENE * 0.7f, p)
                c.restore()
            }
            c.restore()
            p.color = if (isSelected) ed.colors.mark else ed.colors.text
            c.drawText(contentDescription.toString(), width / 2f, dp(68).toFloat(), p)
            if (isSelected) {
                p.style = Paint.Style.STROKE; p.strokeWidth = dp(2).toFloat()
                c.drawRoundRect(dp(4).toFloat(), dp(1).toFloat(), width - dp(4).toFloat(), height - dp(1).toFloat(), dp(14).toFloat(), dp(14).toFloat(), p)
                p.style = Paint.Style.FILL
            }
        }
    }

    private companion object { const val SCENE = 300f }
}
