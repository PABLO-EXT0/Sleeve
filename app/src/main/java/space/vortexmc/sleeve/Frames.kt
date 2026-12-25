package space.vortexmc.sleeve

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.graphics.ColorUtils
import kotlin.math.roundToInt

object Frames {
    /** Everything is measured by the shorter side, so a frame is as strong on a panorama as on a square. Whole pixels keep the photo sharp. */
    private fun part(w: Float, h: Float, share: Float) = (minOf(w, h) * share).roundToInt().toFloat()

    private fun edge(w: Float, h: Float, f: Frame) = when (f.style) {
        Frame.Style.NONE -> 0f
        Frame.Style.BORDER -> maxOf(1f, part(w, h, 0.01f + 0.19f * f.size))
        Frame.Style.ROUNDED -> part(w, h, 0.2f * f.size)
        Frame.Style.POLAROID -> maxOf(1f, part(w, h, 0.03f + 0.1f * f.size))
    }

    private fun foot(w: Float, h: Float, f: Frame) = if (f.style == Frame.Style.POLAROID) part(w, h, 0.16f + 0.24f * f.size) else edge(w, h, f)

    /** The size of a [w] by [h] picture once the frame is around it. */
    fun size(w: Float, h: Float, f: Frame): Pair<Float, Float> = edge(w, h, f).let { w + 2 * it to h + it + foot(w, h, f) }

    /** Where the picture sits inside the framed one. */
    fun place(w: Float, h: Float, f: Frame) = edge(w, h, f).let { RectF(it, it, it + w, it + h) }

    /** Draws the frame and calls [inside] with the canvas moved and clipped to where the picture goes. */
    fun draw(c: Canvas, w: Float, h: Float, f: Frame, inside: () -> Unit) {
        if (f.style == Frame.Style.NONE) return inside()
        val (fw, fh) = size(w, h, f)
        val at = place(w, h, f)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = f.color }
        c.drawRect(0f, 0f, fw, fh, p)
        c.save()
        c.translate(at.left, at.top)
        inside()
        c.restore()
        if (f.style == Frame.Style.ROUNDED) {
            val r = minOf(w, h) * (0.07f + 0.05f * f.size)
            c.drawDoubleRoundRect(RectF(0f, 0f, fw, fh), 0f, 0f, at, r, r, p)
        }
        if (f.style == Frame.Style.POLAROID) {
            val thin = minOf(w, h) * 0.003f
            p.style = Paint.Style.STROKE; p.strokeWidth = thin; p.color = ColorUtils.setAlphaComponent(on(f.color), 36)
            c.drawRect(RectF(at).apply { inset(thin / 2, thin / 2) }, p)
            if (f.caption.isNotBlank()) caption(c, f, at, fh)
        }
    }

    /** Dark or light, whichever reads better on [color]. */
    private fun on(color: Int): Int {
        val back = ColorUtils.setAlphaComponent(color, 255)
        return listOf(colors.deep, colors.light).maxBy { ColorUtils.calculateContrast(it, back) }
    }
    private val colors = Colors()

    // The caption is laid out once at a fixed size and scaled, so it breaks off at the same letter in the preview and in the file.

    private const val EM = 100f
    private class Line(val text: String, val room: Int, val layout: StaticLayout)
    @Volatile private var last: Line? = null

    private fun caption(c: Canvas, f: Frame, at: RectF, bottom: Float) {
        val foot = bottom - at.bottom
        val text = f.caption.replace('\n', ' ').trim()
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).apply { textSize = EM; typeface = Typeface.create("cursive", Typeface.BOLD) }
        val room = at.width() * 0.94f
        val size = (EM * room / maxOf(1f, paint.measureText(text) + 2)).coerceIn(foot * 0.24f, foot * 0.46f)
        val width = maxOf(1, (room * EM / size).toInt())
        val line = last?.takeIf { it.text == text && it.room == width } ?: Line(
            text, width, StaticLayout.Builder.obtain(text, 0, text.length, paint, width).setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setMaxLines(1).setEllipsize(TextUtils.TruncateAt.END).setIncludePad(false).build(),
        ).also { last = it }
        c.save()
        c.translate(at.centerX(), at.bottom + foot / 2)
        c.scale(size / EM, size / EM)
        c.translate(-width / 2f, -line.layout.height / 2f)
        synchronized(line) { line.layout.paint.color = on(f.color); line.layout.draw(c) }
        c.restore()
    }
}
