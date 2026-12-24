package space.vortexmc.sleeve

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-420dpi")
class FrameTest {
    private val green = 0xFF00FF00.toInt()

    @Test fun sizeAndPlaceAgreeWithWhatIsDrawn() {
        for ((w, h) in listOf(300 to 400, 400 to 300, 1200 to 200)) for (style in Frame.Style.entries) for (size in listOf(0f, 0.3f, 1f)) {
            val f = Frame(style, Color.RED, size)
            val out = Render.photo(Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(green) }, Edit(frame = f))
            val (fw, fh) = Frames.size(w.toFloat(), h.toFloat(), f); val at = Frames.place(w.toFloat(), h.toFloat(), f)
            assertEquals(fw.toInt(), out.width); assertEquals(fh.toInt(), out.height)
            assertEquals(w.toFloat(), at.width(), 0f); assertEquals(h.toFloat(), at.height(), 0f)
            val mx = at.centerX().toInt(); val my = at.centerY().toInt()
            val left = (0 until out.width).first { out.getPixel(it, my) != Color.RED }; val right = (0 until out.width).last { out.getPixel(it, my) != Color.RED }
            val top = (0 until out.height).first { out.getPixel(mx, it) != Color.RED }; val bottom = (0 until out.height).last { out.getPixel(mx, it) != Color.RED }
            assertEquals(listOf(at.left, at.top, at.right, at.bottom).map { it.toInt() }, listOf(left, top, right + 1, bottom + 1))
            if (style == Frame.Style.BORDER) assertEquals(at.left, fh - at.bottom, 0f)
            if (style == Frame.Style.ROUNDED) { assertEquals(Color.RED, out.getPixel(left, top)); if (size == 0f) assertEquals(w, out.width) }
            if (style == Frame.Style.POLAROID) assertTrue(fh - at.bottom > 2.5f * at.left)
        }
    }

    @Test fun previewLooksLikeTheFile() {
        val full = Shots.sample(1500, 2000)
        val e = Edit(Shape(1, tilt = 4f, left = 0.1f, right = 0.9f), frame = Frame(Frame.Style.POLAROID, 0xFF2A44D8.toInt(), 0.5f, "A long day at the sea with everyone from the whole family, and the dog"))
        val file = Bitmap.createScaledBitmap(Render.photo(full, e), 500, 400, true)
        val small = Bitmap.createScaledBitmap(full, 750, 1000, true)
        val (w, h) = Render.size(750, 1000, e)
        val shown = Bitmap.createBitmap(500, 400, Bitmap.Config.ARGB_8888).also { val c = Canvas(it); c.scale(500 / w, 400 / h); Render.draw(c, small, e) }
        var sum = 0L
        for (y in 0 until 400) for (x in 0 until 500) sum += abs(Color.green(file.getPixel(x, y)) - Color.green(shown.getPixel(x, y)))
        assertTrue("differs by ${sum / 200_000f}", sum < 200_000 * 3)
    }

    @Test fun controlsFollowUndo() {
        val a = Shots.editor("Frame")
        Shots.screen(a, "frame_none")
        Shots.tap(a, "Polaroid"); assertEquals(Frame.Style.POLAROID, a.edit.frame.style)
        Shots.tap(a, "Color #E5342B")
        Shots.tap(a, "None"); assertTrue(a.edit.untouched)
        Shots.tap(a, "Border"); assertEquals(Frame(Frame.Style.BORDER, 0xFFE5342B.toInt()), a.edit.frame)
        repeat(3) { Shots.tap(a, "Undo") }
        assertEquals(Frame(Frame.Style.POLAROID), a.edit.frame)
        val swatches = Shots.find(a.window.decorView) { it is Swatches } as Swatches
        assertEquals(Color.WHITE, swatches.chosen)
        a.commit(a.edit.copy(frame = a.edit.frame.copy(caption = "Our summer by the sea"))); a.tool!!.sync()
        Shots.screen(a, "frame_polaroid")
        // A tap on the space under the picture writes the caption, with any signs in it.
        val x = a.view.picture.centerX(); val y = a.view.picture.bottom + 60
        Shots.drag(a.view, x, y, x, y)
        val d = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
        (Shots.find(d.window!!.decorView) { it is android.widget.EditText } as android.widget.EditText).setText(" Where: \"home\"? ")
        d.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick(); Shots.settle(2)
        assertEquals("Where: \"home\"?", a.edit.frame.caption)
        Shots.tap(a, "Color #000000"); Shots.tap(a, "Rounded"); Shots.screen(a, "frame_rounded")
    }

    @Test fun pictures() {
        val shots = listOf(Shots.sample(900, 1200), Shots.sample(1200, 900), Shots.sample(1800, 500))
        val captions = listOf("Our summer by the sea 🌊", "A very long day at the sea with everyone from the whole family, the neighbours, their cousins and the dog", "صيفنا على شاطئ البحر ☀️")
        val colors = listOf(Color.WHITE, Color.BLACK, 0xFFFFC93A.toInt())
        val sheet = Bitmap.createBitmap(1500, 1950, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF161210.toInt()) }
        val c = Canvas(sheet)
        for ((n, style) in listOf(Frame.Style.BORDER, Frame.Style.ROUNDED, Frame.Style.POLAROID).withIndex()) for ((i, color) in colors.withIndex()) {
            val b = shots[if (style == Frame.Style.POLAROID) i else (n + i) % 3]
            val out = Render.photo(b, Edit(frame = Frame(style, color, if (style == Frame.Style.POLAROID) 0.6f else listOf(0.3f, 0f, 0.6f)[(n + i) % 3], captions[i])))
            val k = 460f / maxOf(out.width, out.height)
            c.save(); c.translate(i * 500 + 20f, n * 650 + 20f); c.scale(k, k); c.drawBitmap(out, 0f, 0f, android.graphics.Paint(2)); c.restore()
        }
        Shots.save(sheet, "frames")
    }
}
