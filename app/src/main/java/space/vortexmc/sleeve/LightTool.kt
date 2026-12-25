package space.vortexmc.sleeve

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Paint
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout

class LightTool(ed: EditorActivity) : Tool(ed, R.drawable.ic_light, "Light") {
    private class Kind(val name: String, val icon: Int, val min: Float, val get: (Look) -> Float, val set: Look.(Float) -> Look)

    private val fix = Kind("Fix", R.drawable.ic_fix, 0f, { it.fix }) { copy(fix = it) }
    private val kinds = listOf(
        fix,
        Kind("Brightness", R.drawable.ic_light, -1f, { it.brightness }) { copy(brightness = it) },
        Kind("Contrast", R.drawable.ic_contrast, -1f, { it.contrast }) { copy(contrast = it) },
        Kind("Highlights", R.drawable.ic_highlights, -1f, { it.highlights }) { copy(highlights = it) },
        Kind("Shadows", R.drawable.ic_shadows, -1f, { it.shadows }) { copy(shadows = it) },
        Kind("Warmth", R.drawable.ic_warmth, -1f, { it.warmth }) { copy(warmth = it) },
        Kind("Tint", R.drawable.ic_tint, -1f, { it.tint }) { copy(tint = it) },
        Kind("Color", R.drawable.ic_color, -1f, { it.color }) { copy(color = it) },
        Kind("Fade", R.drawable.ic_fade, 0f, { it.fade }) { copy(fade = it) },
        Kind("Vignette", R.drawable.ic_vignette, 0f, { it.vignette }) { copy(vignette = it) },
        Kind("Sharpness", R.drawable.ic_sharpness, 0f, { it.sharpness }) { copy(sharpness = it) },
    )
    private var chosen = kinds[1]
    private lateinit var holder: FrameLayout
    private lateinit var slide: Slide
    private lateinit var line: LinearLayout
    private lateinit var strip: HorizontalScrollView

    override fun panel(): View {
        holder = FrameLayout(ed)
        line = LinearLayout(ed).apply { setPadding(dp(12), 0, dp(12), 0) }
        for (k in kinds) line.addView(Knob(k), LinearLayout.LayoutParams(ed.dp(76), ed.dp(84)))
        strip = HorizontalScrollView(ed).apply { isHorizontalScrollBarEnabled = false; addView(line) }
        pick(chosen)
        return LinearLayout(ed).apply {
            orientation = LinearLayout.VERTICAL
            addView(holder, LinearLayout.LayoutParams(-1, dp(58)))
            addView(strip, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        }
    }

    override fun sync() {
        slide.value = chosen.get(ed.edit.look)
        for (i in 0 until line.childCount) (line.getChildAt(i) as Knob).show()
    }

    private fun pick(k: Kind) {
        chosen = k
        slide = Slide(ed, k.name, k.min, 1f) { v, done -> set(k, v, done) }
        holder.removeAllViews()
        holder.addView(slide)
        sync()
    }

    private fun set(k: Kind, v: Float, done: Boolean) {
        val e = ed.edit.copy(look = ed.edit.look.copy(own = "", amount = 1f).let { k.set(it, v) })
        if (done) ed.commit(e) else ed.preview(e)
        (line.getChildAt(kinds.indexOf(k)) as Knob).show()
    }

    private fun tap(v: Knob) {
        v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        val k = v.kind
        val on = ed.edit.look.fix > 0
        // While another slider shows, a tap on a running fix only brings its strength back.
        if (k === fix && (!on || chosen === fix)) set(fix, if (on) 0f else 0.6f, true)
        if (k !== chosen) pick(k) else sync()
        strip.smoothScrollTo(v.left - (strip.width - v.width) / 2, 0)
    }

    /** A round button whose ring shows how far its slider is from the middle. */
    @SuppressLint("ViewConstructor")
    private inner class Knob(val kind: Kind) : View(ed) {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp(3).toFloat(); strokeCap = Paint.Cap.ROUND; color = ed.colors.mark }
        private val words = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12.5f * resources.displayMetrics.scaledDensity; typeface = Fonts.bold; textAlign = Paint.Align.CENTER }
        private val icon = ed.getDrawable(kind.icon)!!.mutate()
        private var value = 0f

        init { isFocusable = true; contentDescription = kind.name; setOnClickListener { tap(this) } }

        fun show() {
            value = kind.get(ed.edit.look); isSelected = kind === chosen
            stateDescription = Math.round(value * 100).toString()
            invalidate()
        }

        override fun getAccessibilityClassName(): CharSequence = Button::class.java.name

        override fun onDraw(c: Canvas) {
            val x = width / 2f; val y = dp(30).toFloat(); val r = dp(24).toFloat(); val o = r + dp(4)
            val lit = kind === fix && value > 0
            fill.color = if (lit) ed.colors.mark else if (isSelected) ed.colors.cream else ed.colors.raised
            c.drawCircle(x, y, r, fill)
            if (value != 0f) c.drawArc(x - o, y - o, x + o, y + o, -90f, value * 360, false, ring)
            val s = dp(12)
            icon.setTint(if (lit || isSelected) ed.colors.ink else ed.colors.text)
            icon.setBounds((x - s).toInt(), (y - s).toInt(), (x + s).toInt(), (y + s).toInt()); icon.draw(c)
            words.color = if (isSelected) ed.colors.text else ed.colors.soft
            c.drawText(kind.name, x, dp(76).toFloat(), words)
        }
    }
}
