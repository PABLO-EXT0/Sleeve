package space.vortexmc.sleeve

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import kotlin.math.roundToInt

/**
 * Turns an original and its recipe into a picture. The editor's preview and the saved file go through the same steps:
 * mosaic, colour, shape (turn, tilt, crop), vignette, drawings and text, frame.
 */
object Render {
    private val smooth = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    /** The steps that change pixels, on the whole upright photo. Slow, so never on the main thread. Returns [src] itself if there is nothing to do. */
    fun pixels(src: Bitmap, e: Edit): Bitmap {
        val hidden = Mosaics.apply(src, e.marks.filterIsInstance<Mark.Mosaic>())
        val out = Tones.apply(hidden, e.look)
        if (out !== hidden && hidden !== src) hidden.recycle()
        return out
    }

    /**
     * Draws the cropped picture with its drawings and frame. The canvas is in pixels of the finished picture at the scale of
     * [pixels], which is what [size] gives.
     */
    fun draw(c: Canvas, pixels: Bitmap, e: Edit, paint: Paint = smooth, frame: Boolean = true) {
        val w = e.shape.outWidth(pixels.width, pixels.height)
        val h = e.shape.outHeight(pixels.width, pixels.height)
        val inside = {
            val m = e.shape.matrix(pixels.width, pixels.height)
            c.save()
            c.clipRect(0f, 0f, w, h)
            c.drawBitmap(pixels, m, paint)
            Tones.vignette(c, w, h, e.look.vignette)
            c.concat(m)
            Marks.draw(c, e, maxOf(pixels.width, pixels.height).toFloat())
            c.restore()
        }
        if (frame) Frames.draw(c, w, h, e.frame, inside) else inside()
    }

    /** Width and height of the finished picture, frame included. */
    fun size(w: Int, h: Int, e: Edit, frame: Boolean = true): Pair<Float, Float> {
        val x = e.shape.outWidth(w, h); val y = e.shape.outHeight(w, h)
        return if (frame) Frames.size(x, y, e.frame) else x to y
    }

    /** The finished picture, for saving. With [use], [src] is given up as soon as it can be, since a big photo fills a lot of memory. */
    fun photo(src: Bitmap, e: Edit, use: Boolean = false): Bitmap {
        val p = pixels(src, e)
        if (use && p !== src) src.recycle()
        val (w, h) = size(p.width, p.height, e)
        val out = Bitmap.createBitmap(maxOf(1, w.roundToInt()), maxOf(1, h.roundToInt()), Bitmap.Config.ARGB_8888, true, Tones.space(p))
        // Whole pixels only: a last row or column that is half covered would be saved as a dark line.
        draw(Canvas(out).apply { scale(out.width / w, out.height / h) }, p, e)
        if (use || p !== src) p.recycle()
        return out
    }
}
